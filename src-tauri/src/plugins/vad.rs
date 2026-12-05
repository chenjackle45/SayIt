//! Silero VAD v6.3，16 kHz；模型授權見 resources/silero_vad.LICENSE。
use std::{io::Cursor, sync::OnceLock};
use tract_onnx::prelude::*;
use tract_onnx::tract_core::internal::anyhow;

type Plan = TypedSimplePlan<TypedModel>;
#[cfg(test)]
static LOAD_COUNT: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
static MODEL: OnceLock<Result<Plan, String>> = OnceLock::new();

fn load_model() -> Result<Plan, String> {
    #[cfg(test)]
    LOAD_COUNT.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
    (|| -> TractResult<Plan> {
        tract_onnx::onnx()
            .model_for_read(&mut Cursor::new(include_bytes!(
                "../../resources/silero_vad.onnx"
            )))?
            .with_input_fact(0, f32::fact([1, 576]).into())?
            .with_input_fact(1, f32::fact([2, 1, 128]).into())?
            .with_input_fact(2, InferenceFact::from(tensor0(16000i64)))?
            .into_optimized()?
            .into_runnable()
    })()
    .map_err(|e| format!("VAD 模型載入失敗：{e}"))
}

pub fn speech_probabilities(samples_16k: &[f32]) -> Result<Vec<f32>, String> {
    let plan = MODEL
        .get_or_init(load_model)
        .as_ref()
        .map_err(Clone::clone)?;
    (|| -> TractResult<Vec<f32>> {
        let mut state = Tensor::zero::<f32>(&[2, 1, 128])?;
        let mut context = [0.0; 64];
        let mut probabilities = Vec::new();
        for chunk in samples_16k.chunks(512) {
            let mut input = vec![0.0f32; 576];
            input[..64].copy_from_slice(&context);
            input[64..64 + chunk.len()].copy_from_slice(chunk);
            context.copy_from_slice(&input[512..]);
            let output = plan.run(tvec!(
                Tensor::from_shape(&[1, 576], &input)?.into(),
                state.into(),
                tensor0(16000i64).into()
            ))?;
            let probability = output
                .first()
                .ok_or_else(|| anyhow!("缺少機率輸出"))?
                .as_slice::<f32>()?
                .first()
                .copied()
                .ok_or_else(|| anyhow!("機率輸出為空"))?;
            state = output
                .get(1)
                .ok_or_else(|| anyhow!("缺少 state 輸出"))?
                .clone()
                .into_tensor();
            probabilities.push(probability);
        }
        Ok(probabilities)
    })()
    .map_err(|e| format!("VAD 推論失敗：{e}"))
}

/// 先合併短停頓，再過濾短人聲；起訖為未加留白的毫秒數。
pub fn speech_segments(probs: &[f32]) -> Vec<(u32, u32)> {
    let mut segments: Vec<(u32, u32)> = Vec::new();
    let mut start = None;
    for (i, &p) in probs.iter().chain(std::iter::once(&0.0)).enumerate() {
        let time = i as u32 * 32;
        if start.is_none() && p >= 0.5 {
            start = Some(time);
        } else if p < 0.35 {
            if let Some(begin) = start.take() {
                if let Some(previous) = segments.last_mut().filter(|s| begin - s.1 < 1000) {
                    previous.1 = time;
                } else {
                    segments.push((begin, time));
                }
            }
        }
    }
    segments.retain(|(start, end)| end - start >= 250);
    segments
}

pub fn trim(samples: &[i16], segments: &[(u32, u32)]) -> Vec<i16> {
    let mut trimmed = Vec::new();
    for &(start, end) in segments {
        let start = start.saturating_sub(500) as usize * 16;
        let end = ((end as usize + 500) * 16).min(samples.len());
        if let Some(segment) = samples.get(start..end) {
            if !trimmed.is_empty() {
                trimmed.resize(trimmed.len() + 4800, 0);
            }
            trimmed.extend_from_slice(segment);
        }
    }
    trimmed
}

/// 僅供第一次送出使用；錯誤時逐 byte 保留原 WAV。
pub(super) fn prepare_wav(
    original: Vec<u8>,
    infer: impl FnOnce(&[f32]) -> Result<Vec<f32>, String>,
) -> Option<Vec<u8>> {
    let prepare = || -> Result<Option<Vec<u8>>, String> {
        let mut reader =
            hound::WavReader::new(Cursor::new(&original)).map_err(|e| e.to_string())?;
        let samples = reader
            .samples::<i16>()
            .collect::<Result<Vec<_>, _>>()
            .map_err(|e| e.to_string())?;
        let floats: Vec<_> = samples.iter().map(|&s| s as f32 / 32768.0).collect();
        let segments = speech_segments(&infer(&floats)?);
        if segments.is_empty() {
            return Ok(None);
        }
        super::audio_recorder::encode_wav(&trim(&samples, &segments), 16000)
            .map(Some)
            .map_err(|e| e.to_string())
    };
    match prepare() {
        Ok(wav) => wav,
        Err(error) => {
            log::warn!("[vad] 剪輯失敗，送原始 WAV：{error}");
            Some(original)
        }
    }
}

#[cfg(test)]
pub(super) mod tests {
    use super::*;
    #[test]
    fn segments_merge_before_filtering() {
        let mut p = vec![0.5; 7];
        p.push(0.0);
        p.extend([0.5; 7]);
        assert_eq!(speech_segments(&p), vec![(0, 480)]);
        assert!(speech_segments(&[0.9; 7]).is_empty());
        assert!(speech_segments(&[0.0; 100]).is_empty());
        assert_eq!(
            speech_segments(&[0.5, 0.4, 0.35, 0.4, 0.5, 0.4, 0.4, 0.4, 0.34]),
            vec![(0, 256)]
        );
    }
    #[test]
    fn gap_boundary() {
        for (gap, expected) in [(31, vec![(0, 1504)]), (32, vec![(0, 256), (1280, 1536)])] {
            let mut p = vec![0.9; 8];
            p.extend(vec![0.0; gap]);
            p.extend([0.9; 8]);
            assert_eq!(speech_segments(&p), expected);
        }
    }
    #[test]
    fn padding_and_seam() {
        let samples = vec![123; 48000];
        assert_eq!(trim(&samples, &[(0, 256)]), samples[..12096]);
        assert_eq!(trim(&samples, &[(2800, 3008)]), samples[36800..]);
        let output = trim(&samples, &[(0, 256), (2800, 3008)]);
        assert_eq!(output.len(), 12096 + 4800 + 11200);
        assert!(output[12096..16896].iter().all(|&s| s == 0));
    }
    #[test]
    fn trim_skips_out_of_bounds_segments() {
        let samples = vec![123; 48000];
        assert!(trim(&samples, &[(4000, 4500)]).is_empty());
        assert_eq!(trim(&samples, &[(4000, 4500), (0, 256)]), samples[..12096]);
        assert_eq!(trim(&samples, &[(0, 256), (4000, 4500)]), samples[..12096]);
    }
    #[test]
    fn golden_fixtures() {
        for (bytes, expected) in [
            (
                &include_bytes!("../../tests/fixtures/vad/noise.wav")[..],
                vec![],
            ),
            (
                &include_bytes!("../../tests/fixtures/vad/speech_padded.wav")[..],
                vec![(992u32, 2400u32)],
            ),
        ] {
            let mut reader = hound::WavReader::new(Cursor::new(bytes)).unwrap();
            let samples: Vec<_> = reader
                .samples::<i16>()
                .map(|s| s.unwrap() as f32 / 32768.0)
                .collect();
            let probabilities = speech_probabilities(&samples).unwrap();
            if !expected.is_empty() {
                // Python ONNX Runtime 以同模型、同 fixture 獨立產生，避免只驗段落漏掉 context/state 錯接。
                let reference: Vec<f32> = serde_json::from_str(include_str!(
                    "../../tests/fixtures/vad/speech_padded.probs.json"
                ))
                .unwrap();
                assert_eq!(probabilities.len(), reference.len());
                for (i, (p, expected)) in probabilities.iter().zip(reference).enumerate() {
                    assert!(
                        (p - expected).abs() <= 0.00001,
                        "frame {i}: {p} != {expected}"
                    );
                }
            }
            let segments = speech_segments(&probabilities);
            assert_eq!(segments.len(), expected.len());
            for (a, b) in segments.iter().zip(expected) {
                assert!(
                    a.0.abs_diff(b.0) <= 64 && a.1.abs_diff(b.1) <= 64,
                    "{segments:?}"
                );
            }
        }
    }
    #[test]
    fn model_is_loaded_once_and_state_resets() {
        let samples = vec![0.0; 1024];
        let first = speech_probabilities(&samples).unwrap();
        assert_eq!(first, speech_probabilities(&samples).unwrap());
        assert_eq!(LOAD_COUNT.load(std::sync::atomic::Ordering::SeqCst), 1);
    }
    pub(crate) fn log_messages() -> &'static std::sync::Mutex<Vec<String>> {
        struct TestLogger;
        static MESSAGES: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
        impl log::Log for TestLogger {
            fn enabled(&self, _: &log::Metadata<'_>) -> bool {
                true
            }
            fn log(&self, record: &log::Record<'_>) {
                MESSAGES.lock().unwrap().push(record.args().to_string());
            }
            fn flush(&self) {}
        }
        static INIT: std::sync::Once = std::sync::Once::new();
        INIT.call_once(|| {
            log::set_logger(&TestLogger).unwrap();
            log::set_max_level(log::LevelFilter::Warn);
        });
        &MESSAGES
    }

    #[test]
    fn preparation_fail_open_and_silence() {
        let messages = log_messages();
        let original = include_bytes!("../../tests/fixtures/vad/speech_padded.wav").to_vec();
        assert_eq!(
            prepare_wav(original.clone(), |samples| {
                let mut reader = hound::WavReader::new(Cursor::new(&original)).unwrap();
                let expected: Vec<_> = reader
                    .samples::<i16>()
                    .map(|s| s.unwrap() as f32 / 32768.0)
                    .collect();
                assert_eq!(samples, expected);
                Err("注入推論錯誤".into())
            }),
            Some(original.clone())
        );
        assert!(messages
            .lock()
            .unwrap()
            .iter()
            .any(|message| message == "[vad] 剪輯失敗，送原始 WAV：注入推論錯誤"));
        assert_eq!(prepare_wav(original.clone(), |_| Ok(vec![0.0; 100])), None);
        let wav = prepare_wav(original.clone(), |_| Ok(vec![0.9; 8])).unwrap();
        assert_ne!(wav, original);
        assert_eq!(
            hound::WavReader::new(Cursor::new(wav)).unwrap().duration(),
            12096
        );
    }
}
