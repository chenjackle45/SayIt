use std::time::Instant;

use tauri::{command, State};

use super::audio_recorder::AudioRecorderState;

mod whisper_prompt;
pub(crate) use whisper_prompt::format_whisper_prompt;

// ========== Constants ==========

const GROQ_API_URL: &str = "https://api.groq.com/openai/v1/audio/transcriptions";
const MINIMUM_AUDIO_SIZE: usize = 1000;
/// Groq free tier 上限 25MB
const MAX_AUDIO_FILE_SIZE: usize = 25 * 1024 * 1024;
const DEFAULT_WHISPER_MODEL_ID: &str = "whisper-large-v3";
const REQUEST_TIMEOUT_SECS: u64 = 120;
/// gh-10：429/5xx/連線失敗自動重試（初次 + 2 次重試）
const MAX_TRANSCRIPTION_ATTEMPTS: u32 = 3;
/// 各次重試前的固定等待秒數（無 Retry-After 提示時）
const RETRY_BACKOFF_SECS: [u64; 2] = [1, 2];
/// Retry-After 建議等待超過此上限就直接放棄——語音場景等太久不如早報錯
const MAX_RETRY_AFTER_WAIT_SECS: u64 = 10;

// ========== State ==========

pub struct TranscriptionState {
    client: reqwest::Client,
}

impl TranscriptionState {
    pub fn new() -> Self {
        let client = reqwest::Client::builder()
            .use_rustls_tls()
            .timeout(std::time::Duration::from_secs(REQUEST_TIMEOUT_SECS))
            .build()
            .expect("Failed to build HTTP client");
        Self { client }
    }
}

// ========== Error Type ==========

#[derive(Debug, thiserror::Error)]
pub enum TranscriptionError {
    #[error("No audio data available — call stop_recording first")]
    NoAudioData,
    #[error("Audio data too small ({0} bytes), recording may have failed")]
    AudioTooSmall(usize),
    #[error("Audio file too large ({size_mb:.1} MB, limit {limit_mb} MB). Please shorten your recording.")]
    FileTooLarge { size_mb: f64, limit_mb: usize },
    #[error("API key is missing")]
    ApiKeyMissing,
    #[error("Groq API request failed: {0}")]
    RequestFailed(String),
    #[error("Groq API returned error ({0}): {1}")]
    ApiError(u16, String),
    #[error("Failed to parse API response: {0}")]
    ParseError(String),
    #[cfg(target_os = "macos")]
    #[error("{0}")]
    KeychainRead(String),
    #[error("Lock poisoned")]
    LockPoisoned,
}

impl serde::Serialize for TranscriptionError {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        serializer.serialize_str(&self.to_string())
    }
}

// ========== Result Types ==========

/// Groq 額度標頭的原始文字，由前端 `groqQuota.ts` 解析；缺哪個就是 None。
#[derive(Clone, Debug, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct GroqRateLimit {
    pub limit_requests: Option<String>,
    pub remaining_requests: Option<String>,
    pub reset_requests: Option<String>,
    pub retry_after: Option<String>,
}

impl GroqRateLimit {
    fn from_headers(headers: &reqwest::header::HeaderMap) -> Self {
        let read = |name: &str| {
            headers
                .get(name)
                .and_then(|value| value.to_str().ok())
                .map(str::to_string)
        };
        Self {
            limit_requests: read("x-ratelimit-limit-requests"),
            remaining_requests: read("x-ratelimit-remaining-requests"),
            reset_requests: read("x-ratelimit-reset-requests"),
            retry_after: read("retry-after"),
        }
    }
}

#[derive(Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranscriptionResult {
    pub raw_text: String,
    /// 實際送出 WAV 的音訊毫秒數；本機無人聲未送出為 0。
    pub sent_audio_duration_ms: f64,
    pub transcription_duration_ms: f64,
    pub no_speech_probability: f64,
    // Peak/RMS energy (0.0..=1.0) of the source audio. Populated by
    // `retranscribe_from_file` (computed from the WAV) so the frontend
    // hallucination detector can run on history retries; the live
    // transcription path leaves these at 0.0 (it derives energy from the
    // recorder's StopRecordingResult instead).
    pub peak_energy_level: f32,
    pub rms_energy_level: f32,
    /// 本機判定無人聲、沒有送出時為 None
    pub rate_limit: Option<GroqRateLimit>,
}

// ========== Groq API Response ==========

#[derive(serde::Deserialize)]
struct WhisperVerboseResponse {
    text: String,
    segments: Vec<WhisperSegment>,
}

#[derive(serde::Deserialize)]
struct WhisperSegment {
    no_speech_prob: f64,
}

// ========== Retry Classification (gh-10) ==========

/// 單次嘗試的失敗分類——決定要不要重試
enum FailureKind {
    /// HTTP 429，帶 Retry-After 建議秒數（若可解析）
    RateLimited { retry_after_secs: Option<u64> },
    /// HTTP 5xx
    ServerError,
    /// 連線建立失敗（fail-fast 型，重試便宜）
    Connect,
    /// 4xx／timeout／parse 等——重試無意義或代價過高
    NoRetry,
}

struct AttemptFailure {
    error: TranscriptionError,
    kind: FailureKind,
}

fn failure_kind_label(kind: &FailureKind) -> &'static str {
    match kind {
        FailureKind::RateLimited { .. } => "rate-limited",
        FailureKind::ServerError => "server-error",
        FailureKind::Connect => "connect-failed",
        FailureKind::NoRetry => "no-retry",
    }
}

/// 只支援 Retry-After 的秒數格式；HTTP-date 格式解析失敗回 None（退回固定 backoff）
fn parse_retry_after_secs(value: Option<&str>) -> Option<u64> {
    value?.trim().parse::<u64>().ok()
}

/// 回傳 Some(等待秒數) = 該重試；None = 直接放棄。attempt 為剛失敗的嘗試序號（1-based）
fn retry_wait_secs(kind: &FailureKind, attempt: u32) -> Option<u64> {
    let backoff_index = (attempt as usize)
        .saturating_sub(1)
        .min(RETRY_BACKOFF_SECS.len() - 1);
    let backoff = RETRY_BACKOFF_SECS[backoff_index];
    match kind {
        FailureKind::RateLimited { retry_after_secs } => {
            let wait = retry_after_secs.unwrap_or(backoff);
            if wait > MAX_RETRY_AFTER_WAIT_SECS {
                None
            } else {
                Some(wait)
            }
        }
        FailureKind::ServerError | FailureKind::Connect => Some(backoff),
        FailureKind::NoRetry => None,
    }
}

// ========== Shared Transcription Logic ==========

/// 單次 API 嘗試：建 form → 送出 → 解析。回傳 (raw_text, no_speech_probability, 額度標頭)
async fn attempt_transcription_request(
    wav_data: Vec<u8>,
    transcription_state: &TranscriptionState,
    api_key: &str,
    vocabulary_term_list: Option<&[String]>,
    model: &str,
    language: Option<&str>,
) -> Result<(String, f64, GroqRateLimit), AttemptFailure> {
    let no_retry = |error: TranscriptionError| AttemptFailure {
        error,
        kind: FailureKind::NoRetry,
    };

    // Build multipart form
    let file_part = reqwest::multipart::Part::bytes(wav_data)
        .file_name("recording.wav")
        .mime_str("audio/wav")
        .map_err(|e| no_retry(TranscriptionError::RequestFailed(e.to_string())))?;

    let mut form = reqwest::multipart::Form::new()
        .part("file", file_part)
        .text("model", model.to_string())
        .text("response_format", "verbose_json");

    // Conditionally add language — None means auto-detect
    if let Some(lang) = language {
        form = form.text("language", lang.to_string());
    }

    if let Some(terms) = vocabulary_term_list {
        if !terms.is_empty() {
            let prompt = format_whisper_prompt(terms);
            form = form.text("prompt", prompt);
        }
    }

    // Send request (reuse shared client for connection pooling)
    let response = match transcription_state
        .client
        .post(GROQ_API_URL)
        .bearer_auth(api_key)
        .multipart(form)
        .send()
        .await
    {
        Ok(response) => response,
        Err(e) => {
            // timeout 不重試：120 秒才超時的請求再試兩次是災難
            let kind = if e.is_connect() {
                FailureKind::Connect
            } else {
                FailureKind::NoRetry
            };
            return Err(AttemptFailure {
                error: TranscriptionError::RequestFailed(e.to_string()),
                kind,
            });
        }
    };

    let rate_limit = GroqRateLimit::from_headers(response.headers());

    if !response.status().is_success() {
        let status = response.status().as_u16();
        let retry_after_secs = parse_retry_after_secs(rate_limit.retry_after.as_deref());
        let body = if status == 429 {
            // 429 只往前端傳額度標頭，不傳回應原文
            serde_json::to_string(&rate_limit).unwrap_or_default()
        } else {
            response
                .text()
                .await
                .unwrap_or_else(|_| "Failed to read error body".to_string())
        };
        let kind = match status {
            429 => FailureKind::RateLimited { retry_after_secs },
            // 5xx 刻意不採用 Retry-After，固定短 backoff 即可
            500..=599 => FailureKind::ServerError,
            _ => FailureKind::NoRetry,
        };
        return Err(AttemptFailure {
            error: TranscriptionError::ApiError(status, body),
            kind,
        });
    }

    // Parse response
    let json: WhisperVerboseResponse = response
        .json()
        .await
        .map_err(|e| no_retry(TranscriptionError::ParseError(e.to_string())))?;

    let raw_text = json.text.trim().to_string();
    // Use MIN: if any segment detects speech (low NSP), trust it — real speech
    // always produces at least one low-NSP segment, while pure noise/hallucination
    // keeps all segments high.
    let no_speech_probability = json
        .segments
        .iter()
        .map(|s| s.no_speech_prob)
        .fold(1.0_f64, f64::min);
    // If no segments, treat as full silence
    let no_speech_probability = if json.segments.is_empty() {
        1.0
    } else {
        no_speech_probability
    };

    Ok((raw_text, no_speech_probability, rate_limit))
}

async fn send_transcription_request(
    wav_data: Vec<u8>,
    transcription_state: &TranscriptionState,
    api_key: String,
    vocabulary_term_list: Option<Vec<String>>,
    model_id: Option<String>,
    language: Option<String>,
    #[cfg(target_os = "macos")] app: tauri::AppHandle,
) -> Result<TranscriptionResult, TranscriptionError> {
    let sent_audio_duration_ms = wav_duration_ms(&wav_data);
    #[cfg(target_os = "macos")]
    let _ = api_key;
    if wav_data.len() < MINIMUM_AUDIO_SIZE {
        return Err(TranscriptionError::AudioTooSmall(wav_data.len()));
    }

    if wav_data.len() > MAX_AUDIO_FILE_SIZE {
        let size_mb = wav_data.len() as f64 / (1024.0 * 1024.0);
        let limit_mb = MAX_AUDIO_FILE_SIZE / (1024 * 1024);
        return Err(TranscriptionError::FileTooLarge { size_mb, limit_mb });
    }

    let model = model_id.unwrap_or_else(|| DEFAULT_WHISPER_MODEL_ID.to_string());

    log::info!(
        "[transcription] Sending {} bytes WAV to Groq API (model={})",
        wav_data.len(),
        model
    );

    // 計時涵蓋重試等待——維持「使用者感受時長」語意
    let start_time = Instant::now();
    let mut wav_data = Some(wav_data);

    for attempt in 1..=MAX_TRANSCRIPTION_ATTEMPTS {
        #[cfg(target_os = "macos")]
        let api_key =
            crate::api_key::request_key(app.clone()).map_err(TranscriptionError::KeychainRead)?;
        // 最後一次嘗試 move 原始資料，clone 只發生在還有重試機會時
        let data = if attempt < MAX_TRANSCRIPTION_ATTEMPTS {
            wav_data.as_ref().expect("wav_data taken early").clone()
        } else {
            wav_data.take().expect("wav_data taken early")
        };

        match attempt_transcription_request(
            data,
            transcription_state,
            &api_key,
            vocabulary_term_list.as_deref(),
            &model,
            language.as_deref(),
        )
        .await
        {
            Ok((raw_text, no_speech_probability, rate_limit)) => {
                // 成功時只計 HTTP（含重試等待）；無人聲時則計入 VAD 耗時。
                let transcription_duration_ms = start_time.elapsed().as_secs_f64() * 1000.0;
                log::info!(
                    "[transcription] Response in {transcription_duration_ms:.0}ms (attempt {attempt}): \"{raw_text}\" (noSpeechProb={no_speech_probability:.3})"
                );
                return Ok(TranscriptionResult {
                    raw_text,
                    sent_audio_duration_ms,
                    transcription_duration_ms,
                    no_speech_probability,
                    // Live path doesn't compute energy here; retranscribe_from_file fills these in.
                    peak_energy_level: 0.0,
                    rms_energy_level: 0.0,
                    rate_limit: Some(rate_limit),
                });
            }
            Err(failure) => {
                if attempt < MAX_TRANSCRIPTION_ATTEMPTS {
                    if let Some(wait) = retry_wait_secs(&failure.kind, attempt) {
                        log::warn!(
                            "[transcription] Attempt {attempt} failed ({}): {}; retrying in {wait}s",
                            failure_kind_label(&failure.kind),
                            failure.error
                        );
                        tokio::time::sleep(std::time::Duration::from_secs(wait)).await;
                        continue;
                    }
                }
                log::error!(
                    "[transcription] Attempt {attempt} failed ({}), giving up: {}",
                    failure_kind_label(&failure.kind),
                    failure.error
                );
                return Err(failure.error);
            }
        }
    }

    unreachable!("retry loop always returns within MAX_TRANSCRIPTION_ATTEMPTS")
}

/// Locate the byte offset of the PCM samples (start of the "data" sub-chunk body)
/// in a RIFF/WAVE buffer. Returns None if the buffer is not a recognizable WAV.
fn find_wav_data_offset(wav_data: &[u8]) -> Option<usize> {
    if wav_data.len() < 12 || &wav_data[0..4] != b"RIFF" || &wav_data[8..12] != b"WAVE" {
        return None;
    }
    let mut pos = 12;
    while pos + 8 <= wav_data.len() {
        let chunk_id = &wav_data[pos..pos + 4];
        let chunk_size = u32::from_le_bytes([
            wav_data[pos + 4],
            wav_data[pos + 5],
            wav_data[pos + 6],
            wav_data[pos + 7],
        ]) as usize;
        let body = pos + 8;
        if chunk_id == b"data" {
            return Some(body);
        }
        // Sub-chunks are word-aligned (padded to an even byte count).
        pos = body + chunk_size + (chunk_size & 1);
    }
    None
}

/// Compute peak & RMS energy (0.0..=1.0) from a 16-bit mono PCM WAV byte buffer.
/// Mirrors the live-recording formula in `audio_recorder.rs` so the hallucination
/// detector can run on re-transcribed history recordings.
fn compute_wav_energy(wav_data: &[u8]) -> (f32, f32) {
    let data_offset = find_wav_data_offset(wav_data).unwrap_or(44);
    let pcm = match wav_data.get(data_offset..) {
        Some(slice) => slice,
        None => return (0.0, 0.0),
    };
    let sample_count = pcm.len() / 2;
    if sample_count == 0 {
        return (0.0, 0.0);
    }
    let mut peak = 0.0_f32;
    let mut sum_squares = 0.0_f64;
    for frame in pcm.as_chunks::<2>().0 {
        let s = i16::from_le_bytes(*frame);
        let abs_normalized = (s as f32).abs() / i16::MAX as f32;
        peak = peak.max(abs_normalized);
        let norm_f64 = s as f64 / i16::MAX as f64;
        sum_squares += norm_f64 * norm_f64;
    }
    let rms = (sum_squares / sample_count as f64).sqrt() as f32;
    (peak, rms)
}

/// 解析失敗仍送原音；估算沿用錄音器的 16-bit mono 16 kHz 格式。
fn wav_duration_ms(wav_data: &[u8]) -> f64 {
    match hound::WavReader::new(std::io::Cursor::new(wav_data)) {
        Ok(reader) => reader.duration() as f64 * 1000.0 / reader.spec().sample_rate as f64,
        Err(error) => {
            log::warn!("[transcription] WAV 長度解析失敗，改用位元組估算並照送：{error}");
            wav_data.len().saturating_sub(44) as f64 / 32.0
        }
    }
}

async fn transcribe_wav<
    F: std::future::Future<Output = Result<TranscriptionResult, TranscriptionError>>,
>(
    original: Vec<u8>,
    infer: impl FnOnce(&[f32]) -> Result<Vec<f32>, String> + Send + 'static,
    sender: impl FnOnce(Vec<u8>) -> F,
) -> Result<TranscriptionResult, TranscriptionError> {
    let start_time = Instant::now();
    let wav_data = original.clone();
    let prepared =
        tokio::task::spawn_blocking(move || super::vad::prepare_wav(wav_data, infer)).await;
    let wav_data = match prepared {
        Ok(wav_data) => wav_data,
        Err(error) => {
            log::warn!("[vad] 背景剪輯失敗，送原始 WAV：{error}");
            Some(original)
        }
    };
    let Some(wav_data) = wav_data else {
        return Ok(TranscriptionResult {
            raw_text: String::new(),
            sent_audio_duration_ms: 0.0,
            transcription_duration_ms: start_time.elapsed().as_secs_f64() * 1000.0,
            no_speech_probability: 1.0,
            peak_energy_level: 0.0,
            rms_energy_level: 0.0,
            rate_limit: None,
        });
    };
    sender(wav_data).await
}

// ========== Commands ==========

#[command]
pub async fn transcribe_audio(
    // #[command] 巨集不認參數上的 #[cfg]（Windows 仍會傳 7 個引數），所以一律接收；非 macOS 不使用
    app: tauri::AppHandle,
    state: State<'_, AudioRecorderState>,
    transcription_state: State<'_, TranscriptionState>,
    api_key: String,
    vocabulary_term_list: Option<Vec<String>>,
    model_id: Option<String>,
    language: Option<String>,
) -> Result<TranscriptionResult, TranscriptionError> {
    #[cfg(not(target_os = "macos"))]
    let _ = app;
    if api_key.trim().is_empty() {
        return Err(TranscriptionError::ApiKeyMissing);
    }

    // Take WAV data from shared state (consume it)
    let wav_data = {
        let mut guard = state
            .wav_buffer
            .lock()
            .map_err(|_| TranscriptionError::LockPoisoned)?;
        guard.take().ok_or(TranscriptionError::NoAudioData)?
    };

    transcribe_wav(wav_data, super::vad::speech_probabilities, |wav_data| {
        send_transcription_request(
            wav_data,
            &transcription_state,
            api_key,
            vocabulary_term_list,
            model_id,
            language,
            #[cfg(target_os = "macos")]
            app,
        )
    })
    .await
}

#[cfg(not(target_os = "macos"))]
#[command]
pub async fn retranscribe_from_file(
    transcription_state: State<'_, TranscriptionState>,
    file_path: String,
    api_key: String,
    vocabulary_term_list: Option<Vec<String>>,
    model_id: Option<String>,
    language: Option<String>,
) -> Result<TranscriptionResult, TranscriptionError> {
    if api_key.trim().is_empty() {
        return Err(TranscriptionError::ApiKeyMissing);
    }

    // 注意：std::fs::read 是同步 I/O，但 WAV 檔案通常很小（< 1MB），
    // 在 Tauri command 的 async context 中可接受。
    let wav_data = std::fs::read(&file_path)
        .map_err(|e| TranscriptionError::RequestFailed(format!("Failed to read WAV file: {e}")))?;

    log::info!(
        "[transcription] Retranscribing from file: {} ({} bytes)",
        file_path,
        wav_data.len()
    );

    // Compute energy from the WAV before the bytes are moved into the request,
    // so the frontend hallucination detector can run on this history retry.
    let (peak_energy_level, rms_energy_level) = compute_wav_energy(&wav_data);

    let mut result = send_transcription_request(
        wav_data,
        &transcription_state,
        api_key,
        vocabulary_term_list,
        model_id,
        language,
        #[cfg(target_os = "macos")]
        app,
    )
    .await?;
    result.peak_energy_level = peak_energy_level;
    result.rms_energy_level = rms_energy_level;
    Ok(result)
}

#[cfg(target_os = "macos")]
#[command]
pub async fn retranscribe_from_file(
    app: tauri::AppHandle,
    transcription_state: State<'_, TranscriptionState>,
    file_path: String,
    api_key: String,
    vocabulary_term_list: Option<Vec<String>>,
    model_id: Option<String>,
    language: Option<String>,
) -> Result<TranscriptionResult, TranscriptionError> {
    if api_key.trim().is_empty() {
        return Err(TranscriptionError::ApiKeyMissing);
    }

    let file_path = {
        use tauri::Manager;
        let app_data = app.path().app_data_dir().map_err(|error| {
            TranscriptionError::RequestFailed(format!("無法取得錄音資料夾：{error}"))
        })?;
        super::legacy_migration::resolve_recording_path(std::path::Path::new(&file_path), &app_data)
    };

    // 注意：std::fs::read 是同步 I/O，但 WAV 檔案通常很小（< 1MB），
    // 在 Tauri command 的 async context 中可接受。
    let wav_data = std::fs::read(&file_path)
        .map_err(|e| TranscriptionError::RequestFailed(format!("Failed to read WAV file: {e}")))?;

    log::info!(
        "[transcription] Retranscribing from file: {} ({} bytes)",
        std::path::Path::new(&file_path).display(),
        wav_data.len()
    );

    // 送出前計算 WAV 能量，讓前端幻覺偵測也能套用到歷史重試。
    let (peak_energy_level, rms_energy_level) = compute_wav_energy(&wav_data);

    let mut result = send_transcription_request(
        wav_data,
        &transcription_state,
        api_key,
        vocabulary_term_list,
        model_id,
        language,
        #[cfg(target_os = "macos")]
        app,
    )
    .await?;
    result.peak_energy_level = peak_energy_level;
    result.rms_energy_level = rms_energy_level;
    Ok(result)
}

#[command]
pub async fn test_whisper_connection(
    transcription_state: State<'_, TranscriptionState>,
    api_key: String,
    model_id: Option<String>,
) -> Result<(), TranscriptionError> {
    if api_key.trim().is_empty() {
        return Err(TranscriptionError::ApiKeyMissing);
    }

    // 1 秒 16kHz silence ≈ 32044 bytes，遠超過 MINIMUM_AUDIO_SIZE 的 1000 byte 下限。
    let silence_samples = vec![0i16; 16_000];
    let wav_data = super::audio_recorder::encode_wav(&silence_samples, 16_000)
        .map_err(|e| TranscriptionError::RequestFailed(e.to_string()))?;

    let model = model_id.unwrap_or_else(|| DEFAULT_WHISPER_MODEL_ID.to_string());

    // 設定頁先即時讀鑰匙圈；首次引導則傳尚未儲存的候選金鑰。
    // 連線測試走單次嘗試——要的就是即時真實結果，不重試
    attempt_transcription_request(wav_data, &transcription_state, &api_key, None, &model, None)
        .await
        .map(|_| ())
        .map_err(|failure| failure.error)
}

// ========== Tests ==========

#[cfg(test)]
mod tests {
    #[cfg(target_os = "macos")]
    #[test]
    fn keychain_read_error_ipc_preserves_status_and_missing() {
        for message in [
            "KEYCHAIN_READ_ERROR (-25308)",
            "KEYCHAIN_READ_ERROR (-34018)",
            "API_KEY_MISSING",
        ] {
            let error = super::TranscriptionError::KeychainRead(message.into());
            assert_eq!(error.to_string(), message);
            assert_eq!(
                serde_json::to_value(error).unwrap(),
                serde_json::json!(message)
            );
        }
    }

    use super::*;
    use whisper_prompt::{
        MAX_WHISPER_PROMPT_BYTES, MAX_WHISPER_PROMPT_TERMS, WHISPER_PROMPT_PREFIX,
    };

    #[test]
    fn test_format_whisper_prompt_basic() {
        let terms = vec!["Tauri".to_string(), "Rust".to_string(), "Vue".to_string()];
        let result = format_whisper_prompt(&terms);
        assert_eq!(result, "Important Vocabulary: Vue, Rust, Tauri");
    }

    #[test]
    fn test_format_whisper_prompt_empty() {
        let terms: Vec<String> = vec![];
        let result = format_whisper_prompt(&terms);
        assert_eq!(result, "Important Vocabulary: ");
    }

    #[test]
    fn test_format_whisper_prompt_exceeds_max() {
        let terms: Vec<String> = (0..100).map(|i| format!("term{i}")).collect();
        let result = format_whisper_prompt(&terms);
        // 只取優先度最高的前 MAX 個，反轉後最高優先度在尾端
        let parts: Vec<&str> = result
            .strip_prefix("Important Vocabulary: ")
            .unwrap()
            .split(", ")
            .collect();
        assert_eq!(parts.len(), MAX_WHISPER_PROMPT_TERMS);
        assert_eq!(parts[0], format!("term{}", MAX_WHISPER_PROMPT_TERMS - 1));
        assert_eq!(parts[MAX_WHISPER_PROMPT_TERMS - 1], "term0");
    }

    #[test]
    fn test_format_whisper_prompt_caps_bytes_keeping_top_priority_at_end() {
        // 日文長片假名 50 個（每個 24 位元組以上）遠超 Groq 896 位元組上限
        let terms: Vec<String> = (0..50).map(|i| format!("アクセシビリティ{i:02}")).collect();
        let result = format_whisper_prompt(&terms);
        assert!(
            result.len() <= MAX_WHISPER_PROMPT_BYTES,
            "len={}",
            result.len()
        );
        let parts: Vec<&str> = result
            .strip_prefix(WHISPER_PROMPT_PREFIX)
            .unwrap()
            .split(", ")
            .collect();
        // 優先度最高的在尾端，收不下的是優先度低的
        assert_eq!(*parts.last().unwrap(), "アクセシビリティ00");
        assert!(parts.len() < 50);
        // 再多收一個就會超過上限
        let next_term = &terms[parts.len()];
        assert!(result.len() + 2 + next_term.len() > MAX_WHISPER_PROMPT_BYTES);
    }

    #[test]
    fn test_format_whisper_prompt_skips_oversized_term_and_keeps_later_ones() {
        let too_long = "a".repeat(MAX_WHISPER_PROMPT_BYTES);
        let terms = vec![too_long, "Tauri".to_string(), "Vue".to_string()];
        assert_eq!(
            format_whisper_prompt(&terms),
            "Important Vocabulary: Vue, Tauri"
        );
    }

    #[test]
    fn test_format_whisper_prompt_tries_terms_after_fifty_oversized_ones() {
        let mut terms = vec!["a".repeat(MAX_WHISPER_PROMPT_BYTES); MAX_WHISPER_PROMPT_TERMS];
        terms.push("Tauri".to_string());
        assert_eq!(format_whisper_prompt(&terms), "Important Vocabulary: Tauri");
    }

    #[test]
    fn test_format_whisper_prompt_exactly_at_byte_cap_is_kept() {
        let filler_len = MAX_WHISPER_PROMPT_BYTES - WHISPER_PROMPT_PREFIX.len();
        let terms = vec!["a".repeat(filler_len)];
        assert_eq!(
            format_whisper_prompt(&terms).len(),
            MAX_WHISPER_PROMPT_BYTES
        );
        let too_long = vec!["a".repeat(filler_len + 1)];
        assert_eq!(format_whisper_prompt(&too_long), WHISPER_PROMPT_PREFIX);
    }

    #[test]
    fn test_transcription_result_serialization() {
        let result = TranscriptionResult {
            raw_text: "hello".to_string(),
            sent_audio_duration_ms: 1000.0,
            transcription_duration_ms: 320.5,
            no_speech_probability: 0.01,
            peak_energy_level: 0.5,
            rms_energy_level: 0.1,
            rate_limit: None,
        };
        let json = serde_json::to_string(&result).unwrap();
        assert!(json.contains("\"rawText\""));
        assert!(json.contains("\"sentAudioDurationMs\":1000.0"));
        assert!(json.contains("\"transcriptionDurationMs\""));
        assert!(json.contains("\"noSpeechProbability\""));
        assert!(json.contains("\"peakEnergyLevel\""));
        assert!(json.contains("\"rmsEnergyLevel\""));
    }

    fn sent_result(duration: f64) -> TranscriptionResult {
        TranscriptionResult {
            raw_text: "測試轉錄".into(),
            sent_audio_duration_ms: duration,
            transcription_duration_ms: 123.0,
            no_speech_probability: 0.01,
            peak_energy_level: 0.0,
            rms_energy_level: 0.0,
            rate_limit: None,
        }
    }

    #[test]
    fn duration_16k() {
        let wav = super::super::audio_recorder::encode_wav(&vec![0; 20000], 16000).unwrap();
        assert_eq!(wav_duration_ms(&wav), 1250.0);
    }

    #[test]
    fn duration_48k() {
        let wav = super::super::audio_recorder::encode_wav(&vec![0; 60000], 48000).unwrap();
        assert_eq!(wav_duration_ms(&wav), 1250.0);
    }

    #[test]
    fn invalid_wav_uses_estimated_duration() {
        let messages = super::super::vad::tests::log_messages();
        for (length, expected) in [(3244, 100.0), (12, 0.0)] {
            assert_eq!(wav_duration_ms(&vec![7; length]), expected);
        }
        assert!(messages.lock().unwrap().iter().any(|message| message ==
            "[transcription] WAV 長度解析失敗，改用位元組估算並照送：Ill-formed WAVE file: no RIFF tag found"));
    }

    #[tokio::test]
    async fn vad_real_model_trims_speech_and_skips_noise() {
        let speech = include_bytes!("../../tests/fixtures/vad/speech_padded.wav").to_vec();
        let mut calls = 0;
        transcribe_wav(
            speech.clone(),
            super::super::vad::speech_probabilities,
            |bytes| {
                calls += 1;
                assert_ne!(bytes, speech);
                let reader = hound::WavReader::new(std::io::Cursor::new(&bytes)).unwrap();
                let sample_count = reader.duration() as i64;
                let expected_samples = (2400 + 500 - (992 - 500)) * 16;
                assert!((sample_count - expected_samples).abs() <= 64 * 16);
                std::future::ready(Ok(sent_result(wav_duration_ms(&bytes))))
            },
        )
        .await
        .unwrap();
        assert_eq!(calls, 1);

        let noise = include_bytes!("../../tests/fixtures/vad/noise.wav").to_vec();
        calls = 0;
        let result = transcribe_wav(noise, super::super::vad::speech_probabilities, |_| {
            calls += 1;
            std::future::ready(Ok(sent_result(1000.0)))
        })
        .await
        .unwrap();
        assert_eq!(calls, 0);
        assert_eq!(result.raw_text, "");
    }

    #[tokio::test]
    async fn vad_silence_skips_sender_and_preserves_elapsed_time() {
        let original = make_test_wav(&vec![0; 48000]);
        let mut called = false;
        let result = transcribe_wav(
            original,
            |_| {
                std::thread::sleep(std::time::Duration::from_millis(10));
                Ok(vec![0.0; 100])
            },
            |_| {
                called = true;
                std::future::ready(Ok(sent_result(1000.0)))
            },
        )
        .await
        .unwrap();
        assert!(!called);
        assert_eq!(result.raw_text, "");
        assert_eq!(result.no_speech_probability, 1.0);
        assert_eq!(result.sent_audio_duration_ms, 0.0);
        assert!(result.transcription_duration_ms >= 10.0);
    }

    #[tokio::test]
    async fn vad_speech_sends_trimmed_wav_on_blocking_thread() {
        let original = make_test_wav(&vec![123; 48000]);
        let expected = super::super::audio_recorder::encode_wav(&vec![123; 12096], 16000).unwrap();
        let caller_thread = std::thread::current().id();
        let mut called = false;
        let result = transcribe_wav(
            original,
            move |_| {
                assert_ne!(std::thread::current().id(), caller_thread);
                Ok(vec![0.9; 8])
            },
            |bytes| {
                called = true;
                assert_eq!(bytes, expected);
                std::future::ready(Ok(sent_result(756.0)))
            },
        )
        .await
        .unwrap();
        assert!(called);
        assert_eq!(result.transcription_duration_ms, 123.0);
    }

    #[tokio::test]
    async fn vad_error_sends_original_wav() {
        let original = make_test_wav(&vec![123; 48000]);
        let mut called = false;
        transcribe_wav(
            original.clone(),
            |_| Err("注入推論錯誤".into()),
            |bytes| {
                called = true;
                assert_eq!(bytes, original);
                std::future::ready(Ok(sent_result(3000.0)))
            },
        )
        .await
        .unwrap();
        assert!(called);
    }

    #[tokio::test]
    async fn vad_join_error_sends_original_wav() {
        let messages = super::super::vad::tests::log_messages();
        // 測試 profile 為 unwind，僅用 panic 製造 JoinError；release panic=abort 不可恢復。
        let original = make_test_wav(&vec![123; 48000]);
        let mut called = false;
        transcribe_wav(
            original.clone(),
            |_| panic!("注入背景工作失敗"),
            |bytes| {
                called = true;
                assert_eq!(bytes, original);
                std::future::ready(Ok(sent_result(3000.0)))
            },
        )
        .await
        .unwrap();
        assert!(called);
        assert!(messages.lock().unwrap().iter().any(|message| message
            .starts_with("[vad] 背景剪輯失敗，送原始 WAV：")
            && message.contains("注入背景工作失敗")));
    }

    /// Build a minimal mono 16-bit PCM WAV around the given samples.
    fn make_test_wav(samples: &[i16]) -> Vec<u8> {
        let mut v = Vec::new();
        v.extend_from_slice(b"RIFF");
        v.extend_from_slice(&0u32.to_le_bytes()); // chunk size (ignored by parser)
        v.extend_from_slice(b"WAVE");
        v.extend_from_slice(b"fmt ");
        v.extend_from_slice(&16u32.to_le_bytes());
        v.extend_from_slice(&1u16.to_le_bytes()); // PCM
        v.extend_from_slice(&1u16.to_le_bytes()); // mono
        v.extend_from_slice(&16000u32.to_le_bytes()); // sample rate
        v.extend_from_slice(&32000u32.to_le_bytes()); // byte rate
        v.extend_from_slice(&2u16.to_le_bytes()); // block align
        v.extend_from_slice(&16u16.to_le_bytes()); // bits per sample
        v.extend_from_slice(b"data");
        v.extend_from_slice(&((samples.len() * 2) as u32).to_le_bytes());
        for &s in samples {
            v.extend_from_slice(&s.to_le_bytes());
        }
        v
    }

    #[test]
    fn test_compute_wav_energy() {
        // Silence → (0, 0)
        let (peak, rms) = compute_wav_energy(&make_test_wav(&[0i16; 8]));
        assert!(peak < 1e-6, "peak={peak}");
        assert!(rms < 1e-6, "rms={rms}");

        // Full-scale square wave → peak ≈ 1.0, rms ≈ 1.0
        let (peak, rms) =
            compute_wav_energy(&make_test_wav(&[i16::MAX, -i16::MAX, i16::MAX, -i16::MAX]));
        assert!((peak - 1.0).abs() < 1e-3, "peak={peak}");
        assert!(rms > 0.9, "rms={rms}");

        // Empty data chunk → (0, 0), no panic
        let (peak, rms) = compute_wav_energy(&make_test_wav(&[]));
        assert_eq!(peak, 0.0);
        assert_eq!(rms, 0.0);

        // Non-WAV / too short → (0, 0), no panic
        let (peak, rms) = compute_wav_energy(&[1u8, 2, 3]);
        assert_eq!(peak, 0.0);
        assert_eq!(rms, 0.0);
    }

    // ========== Retry classification (gh-10) ==========

    #[test]
    fn test_groq_rate_limit_reads_headers_and_tolerates_missing() {
        let mut headers = reqwest::header::HeaderMap::new();
        headers.insert("x-ratelimit-limit-requests", "100".parse().unwrap());
        headers.insert("x-ratelimit-remaining-requests", "0".parse().unwrap());
        headers.insert("x-ratelimit-reset-requests", "14m24s".parse().unwrap());
        headers.insert("retry-after", "864".parse().unwrap());
        // 前端 groqQuota.ts 解析的就是這串文字；改欄位名兩邊要一起改
        assert_eq!(
            serde_json::to_string(&GroqRateLimit::from_headers(&headers)).unwrap(),
            r#"{"limitRequests":"100","remainingRequests":"0","resetRequests":"14m24s","retryAfter":"864"}"#
        );
        assert_eq!(
            GroqRateLimit::from_headers(&reqwest::header::HeaderMap::new()),
            GroqRateLimit {
                limit_requests: None,
                remaining_requests: None,
                reset_requests: None,
                retry_after: None,
            }
        );
    }

    #[test]
    fn test_parse_retry_after_secs() {
        assert_eq!(parse_retry_after_secs(Some("3")), Some(3));
        assert_eq!(parse_retry_after_secs(Some(" 5 ")), Some(5));
        assert_eq!(parse_retry_after_secs(Some("0")), Some(0));
        // HTTP-date 格式不支援 → 退回固定 backoff
        assert_eq!(
            parse_retry_after_secs(Some("Wed, 21 Oct 2026 07:28:00 GMT")),
            None
        );
        assert_eq!(parse_retry_after_secs(None), None);
    }

    #[test]
    fn test_retry_wait_rate_limited_honors_retry_after() {
        let kind = FailureKind::RateLimited {
            retry_after_secs: Some(3),
        };
        assert_eq!(retry_wait_secs(&kind, 1), Some(3));
    }

    #[test]
    fn test_retry_wait_rate_limited_over_cap_gives_up() {
        let kind = FailureKind::RateLimited {
            retry_after_secs: Some(MAX_RETRY_AFTER_WAIT_SECS + 1),
        };
        assert_eq!(retry_wait_secs(&kind, 1), None);
    }

    #[test]
    fn test_retry_wait_rate_limited_without_hint_uses_backoff() {
        let kind = FailureKind::RateLimited {
            retry_after_secs: None,
        };
        assert_eq!(retry_wait_secs(&kind, 1), Some(RETRY_BACKOFF_SECS[0]));
        assert_eq!(retry_wait_secs(&kind, 2), Some(RETRY_BACKOFF_SECS[1]));
    }

    #[test]
    fn test_retry_wait_server_error_and_connect_use_backoff() {
        assert_eq!(
            retry_wait_secs(&FailureKind::ServerError, 1),
            Some(RETRY_BACKOFF_SECS[0])
        );
        assert_eq!(
            retry_wait_secs(&FailureKind::ServerError, 2),
            Some(RETRY_BACKOFF_SECS[1])
        );
        assert_eq!(
            retry_wait_secs(&FailureKind::Connect, 1),
            Some(RETRY_BACKOFF_SECS[0])
        );
    }

    #[test]
    fn test_retry_wait_no_retry_kind_gives_up() {
        assert_eq!(retry_wait_secs(&FailureKind::NoRetry, 1), None);
    }

    #[test]
    fn test_retry_wait_attempt_beyond_backoff_table_clamps() {
        // 防未來調大 MAX_TRANSCRIPTION_ATTEMPTS 時越界
        assert_eq!(
            retry_wait_secs(&FailureKind::ServerError, 99),
            Some(RETRY_BACKOFF_SECS[RETRY_BACKOFF_SECS.len() - 1])
        );
    }
}
