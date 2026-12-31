---
paths:
  - src-tauri/**
  - src/composables/useTauriEvents.ts
  - src/types/events.ts
---

# IPC 契約（Rust ↔ Vue）

> 2026-09-11 自 `CLAUDE.md` 搬入，內容未改。改 command／event 時同步更新本表，並用 `tauri-reviewer` subagent 審雙端一致性。新增 command 的步驟見 `docs/development-guide.md` §4.2。

## Tauri Commands（Frontend → Rust）

| Command | Rust 位置 | 前端呼叫點 | 參數 | 回傳 |
|---------|-----------|-----------|------|------|
| `set_file_logging_enabled` | `plugins/logging.rs` | useSettingsStore（logger.ts） | `enabled: bool, app: AppHandle` | `Result<(), String>`（關閉時清掉記錄檔） |
| `open_log_folder` | `plugins/logging.rs` | useSettingsStore（logger.ts） | `app: AppHandle` | `Result<(), String>` |
| `get_hotkey_recording_diagnostics` | `plugins/logging.rs` | SettingsView | — | `Vec<String>`（自訂鍵錄製診斷緩衝快照，只含 `[hotkey-listener]`／`[SettingsView] hotkey` 前綴的日誌；gh-30） |
| `get_api_key` | `api_key.rs` | useSettingsStore | `provider: groq / openai / anthropic / gemini` | `Result<KeyRead, String>`；`{status: available, value}` / `{status: missing}` / `{status: error, code: OSStatus}`；macOS 逐服務搬移；僅 macOS 註冊；Windows 前端分流沿用 JSON |
| `set_api_key` | `api_key.rs` | useSettingsStore | `provider, value: String` | `Result<(), String>`；macOS Update／Add、讀回相同才清 JSON；僅 macOS 註冊；Windows 前端分流沿用 JSON |
| `delete_api_key` | `api_key.rs` | useSettingsStore | `provider` | `Result<(), String>`；macOS 先移除 JSON 匯入來源、再刪鑰匙圈；僅 macOS 註冊；Windows 前端分流沿用 JSON |
| `build_ios_snapshot` | `ios_snapshot.rs` | 主視窗 useIosSnapshotStore | `input`（詞候選與整理設定）、`terms`（含新增時間）、`updatedAt`、兩項上次成功 identity | `{ snapshot, dictionary }` 各為 `{identity, error}`；Rust 格式化 Whisper 後去除 updatedAt 去重、64/48 KB、各自寫同步鑰匙圈；非 macOS 同簽名不寫入 |
| `encode_qr_matrix` | `qr_code.rs` | SyncView | `text: String`（1–2048 bytes；`SAYIT2H:` 頭碼或 `SAYIT2D:` 切片） | `Result<QrMatrix, String>`；`{ size, dark: boolean[] }` 逐列黑白格，前端畫成 SVG；不記日誌、不落檔；全平台註冊 |
| `estimate_sync_session` | `sync_bundle.rs` | useSyncStore 待命 | `json: String` | `Result<usize, SyncError>`，壓縮加標籤後的預估片數，可超過 60；不開入口 |
| `create_sync_session` | `sync_bundle.rs` | useSyncStore 顯示／換網 | `json: String, preferred?: IPv4` | `Result<SyncSession, SyncError>`，成功回 `{sid, candidates, host, expiresAt, header, slices, len, n, compressedBytes}`。host 為實際綁定位址或 null；expiresAt 為 Unix 毫秒；n=0 只有頭碼。失敗回 `{code, len?}`（無 LAN 超過 60 片附密文長度）。全平台，不記日誌、不落檔 |
| `close_sync_session` | `sync_lan.rs` | useSyncStore | `sid: String` | `Result<(), ()>`，只關閉符合 sid 的入口 |
| `request_app_restart` | `lib.rs` | main-window.ts | — | `()` |
| `update_hotkey_config` | `lib.rs` | useSettingsStore | `trigger_key: TriggerKey, trigger_mode: TriggerMode, cancel_key: { keycode: u16, modifiers: ModifierFlag[] }` | `Result<(), String>` |
| `get_hud_target_position` | `lib.rs` | — | `app: AppHandle` | `Result<HudTargetPosition, String>` |
| `get_os_theme` | `lib.rs` | lib/theme.ts | — | `Option<String>`（`"dark"` \| `"light"`，非 Windows 回 `null`） |
| `update_tray_recent` | `lib.rs` | useHistoryStore（主視窗） | `items: { id, text }[]`（最近 5 筆成功記錄，整理後優先）, `labels: { recentHint, openMain, quit }` | `Result<(), String>`（重建選單列選單；點最近某句＝以記錄 ID 找回完整文字寫剪貼簿） |
| `set_dock_icon_hidden` | `lib.rs` | useSettingsStore | `hidden: bool` | `Result<(), String>`（macOS 切換啟用策略 Accessory／Regular，其他平台不做事；gh-82） |
| `get_auto_start_enabled` | `plugins/autostart.rs` | useSettingsStore | `app: AppHandle`，僅 macOS 另有 `initialize?: bool`（首次預設開啟） | `Result<bool, String \| { code, legacyEnabled: bool }>`。macOS 13+ 打包版僅在新服務未註冊、舊 plist 獲准且尚未處理時遷移。待核准、找不到服務、註冊後仍未註冊分別拒絕並以 code 回傳 `requiresApproval`、`notFound`、`notRegistered`，legacyEnabled 表示舊項目是否仍獲准，供開關顯示及關閉。一般未註冊回 false。其他平台與舊版／開發模式沿用 plugin |
| `set_auto_start_enabled` | `plugins/autostart.rs` | useSettingsStore | `app: AppHandle, enabled: bool` | `Result<(), String \| { code, legacyEnabled: bool }>`。macOS 13+ 打包版確認 Enabled 才回報啟用並清理舊檔，啟用時狀態錯誤同上。關閉先清舊檔再取消註冊，失敗回傳錯誤。其他平台與舊版／開發模式沿用 plugin |
| `reassert_hud_topmost` | `lib.rs` | useVoiceFlowStore | `app: AppHandle` | `Result<(), String>`（Windows：HUD 每次顯示後 `SetWindowPos(HWND_TOPMOST)` 不搶焦點重排；前端只在 Windows 呼叫；其他平台不做事；gh-88） |
| `paste_text` | `plugins/clipboard_paste.rs` | useVoiceFlowStore | `text: String` | `Result<(), ClipboardError>` |
| `copy_to_clipboard` | `plugins/clipboard_paste.rs` | HistoryView | `text: String` | `Result<(), ClipboardError>` |
| `capture_target_window` | `plugins/clipboard_paste.rs` | useVoiceFlowStore | — | `()` |
| `get_permission_status` | `plugins/permission_health.rs` | usePermissionStatusStore、HUD microphonePermission | `app: AppHandle` | `{ accessibility, inputMonitoring, microphone: PermissionState, monitorsReady: bool }`；被動查詢，不跳授權窗；PermissionState＝granted／denied／notDetermined／restricted／unknown／notApplicable |
| `ensure_input_monitors` | `plugins/permission_health.rs` | usePermissionStatusStore、Rust 啟動與 start_correction_monitor | `app: AppHandle` | `Result<(), String>`；macOS 必要 tap 全部 enable 後才 Ok，2 秒逾時 Err，保留健康 tap；command(async) 背景執行，參數與回傳不變；恢復失敗不送 hotkey:error |
| `open_privacy_settings` | `plugins/permission_health.rs` | usePermissionStatusStore | `pane: accessibility / inputMonitoring / microphone` | `Result<(), String>`；Windows 僅 microphone |
| `check_accessibility_permission_command` | `plugins/hotkey_listener.rs` | 舊契約保留；Rust permission_health | — | `bool` |
| `open_accessibility_settings` | `plugins/hotkey_listener.rs` | 舊契約保留 | — | `Result<(), String>` |
| `reinitialize_hotkey_listener` | `plugins/hotkey_listener.rs` | 舊契約保留；轉接 ensure_input_monitors | `app: AppHandle` | `Result<(), String>` |
| `reset_hotkey_state` | `plugins/hotkey_listener.rs` | useVoiceFlowStore | `state: State<HotkeyListenerState>` | `()` |
| `start_quality_monitor` | `plugins/keyboard_monitor.rs` | useVoiceFlowStore | `app: AppHandle` | `()` |
| `start_correction_monitor` | `plugins/keyboard_monitor.rs` | useVoiceFlowStore | `app: AppHandle` | `Result<(), String>`；command(async) 背景執行；開始改字監聽前先 ensure，失敗回 Err |
| `read_focused_text_field` | `plugins/text_field_reader.rs` | useVoiceFlowStore | — | `Result<Option<String>, String>` |
| `read_selected_text` | `plugins/text_field_reader.rs` | useVoiceFlowStore | — | `Result<Option<String>, String>` |
| `read_selection_state` | `plugins/text_field_reader.rs` | useVoiceFlowStore | — | `SelectionState { kind, text }` |
| `read_window_context` | `plugins/window_context.rs` | useVoiceFlowStore（設定開啟、非 Windows、錄音開始，不 await） | — | `Option<String>`（前景視窗可見文字，最多 1,200 字；command(async)、獨立背景執行緒、忙就回 null；400 ms 發請求預算；密碼欄不讀；macOS 以外一律 null；v0.22） |
| `mute_system_audio` | `plugins/audio_control.rs` | useVoiceFlowStore | `state: State<AudioControlState>` | `Result<(), String>` |
| `restore_system_audio` | `plugins/audio_control.rs` | useVoiceFlowStore | `state: State<AudioControlState>` | `Result<(), String>` |
| `get_default_input_device_name` | `plugins/audio_recorder.rs` | SettingsView | — | `Option<String>` |
| `list_audio_input_devices` | `plugins/audio_recorder.rs` | SettingsView | — | `Vec<AudioInputDeviceInfo>` |
| `start_audio_preview` | `plugins/audio_recorder.rs` | SettingsView | `app: AppHandle, preview_state: State<AudioPreviewState>, device_name: String` | `Result<(), String>` |
| `stop_audio_preview` | `plugins/audio_recorder.rs` | SettingsView | `preview_state: State<AudioPreviewState>` | `()` |
| `start_recording` | `plugins/audio_recorder.rs` | useVoiceFlowStore | `app: AppHandle, state: State<AudioRecorderState>, device_name: String` | `Result<(), AudioRecorderError>` |
| `stop_recording` | `plugins/audio_recorder.rs` | useVoiceFlowStore | `state: State<AudioRecorderState>` | `Result<StopRecordingResult, AudioRecorderError>`（command(async) 背景執行，參數與回傳不變） |
| `save_recording_file` | `plugins/audio_recorder.rs` | useVoiceFlowStore | `id: String, app: AppHandle, state: State<AudioRecorderState>` | `Result<String, String>` |
| `read_recording_file` | `plugins/audio_recorder.rs` | HistoryView | `id: String, app: AppHandle` | `Result<Response, String>` |
| `delete_all_recordings` | `plugins/audio_recorder.rs` | SettingsView | `app: AppHandle` | `Result<u32, String>` |
| `cleanup_old_recordings` | `plugins/audio_recorder.rs` | main-window.ts | `days: u32, app: AppHandle` | `Result<Vec<String>, String>` |
| `transcribe_audio` | `plugins/transcription.rs` | useVoiceFlowStore | `state: State<AudioRecorderState>, transcription_state: State<TranscriptionState>, api_key: String, vocabulary_term_list: Option<Vec<String>>, model_id: Option<String>, language: Option<String>`；macOS 注入 `app: AppHandle`、每次 HTTP（含重試）重讀金鑰 | `Result<TranscriptionResult, TranscriptionError>` |
| `retranscribe_from_file` | `plugins/transcription.rs` | useVoiceFlowStore | `transcription_state: State<TranscriptionState>, file_path: String, api_key: String, vocabulary_term_list: Option<Vec<String>>, model_id: Option<String>, language: Option<String>`；macOS 另由 Tauri 注入 `app: AppHandle`、每次 HTTP（含重試）重讀金鑰 | `Result<TranscriptionResult, TranscriptionError>` |
| `test_whisper_connection` | `plugins/transcription.rs` | connectionTest（SettingsView／OnboardingDialog） | `api_key: String, model_id: Option<String>` | `Result<(), TranscriptionError>`；設定頁先從鑰匙圈即時讀取，首次引導測試尚未儲存的候選金鑰 |
| `play_start_sound` | `plugins/sound_feedback.rs` | useVoiceFlowStore | — | `()` |
| `play_stop_sound` | `plugins/sound_feedback.rs` | useVoiceFlowStore | — | `()` |
| `play_error_sound` | `plugins/sound_feedback.rs` | useVoiceFlowStore | — | `()` |
| `play_learned_sound` | `plugins/sound_feedback.rs` | NotchHud.vue | — | `()` |
| `start_hotkey_recording` | `plugins/hotkey_listener.rs` | SettingsView、OnboardingDialog | `state: State<HotkeyListenerState>, for_cancel: bool` | `Result<(), &'static str>`（按住觸發鍵或 Toggle 錄音中拒絕錄鍵，回 `hotkey_busy`） |
| `cancel_hotkey_recording` | `plugins/hotkey_listener.rs` | SettingsView | `state: State<HotkeyListenerState>` | `()` |

## Rust → Frontend Events

| Event | Rust 發送點 | 常量 | Payload |
|-------|------------|------|---------|
| `hotkey:pressed` | hotkey_listener.rs | `HOTKEY_PRESSED` | — |
| `hotkey:released` | hotkey_listener.rs | `HOTKEY_RELEASED` | — |
| `hotkey:toggled` | hotkey_listener.rs | `HOTKEY_TOGGLED` | `HotkeyEventPayload` |
| `hotkey:error` | hotkey_listener.rs、permission_health.rs（macOS 僅啟動失敗） | `HOTKEY_ERROR` | `HotkeyErrorPayload` |
| `hotkey:mode-toggle` | hotkey_listener.rs | `HOTKEY_MODE_TOGGLE` | `()` |
| `escape:pressed` | hotkey_listener.rs | `ESCAPE_PRESSED` | `()` |
| `hotkey:recording-captured` | hotkey_listener.rs | `HOTKEY_RECORDING_CAPTURED` | `RecordingCapturedPayload`（`keycode`、`modifiers`、`chordKeycodes`：≥2 顆＝純修飾鍵和弦，對應 `TriggerKey::Chord { keycodes }`；gh-30） |
| `hotkey:recording-rejected` | hotkey_listener.rs | `HOTKEY_RECORDING_REJECTED` | `RecordingRejectedPayload` |
| `quality-monitor:result` | keyboard_monitor.rs | `QUALITY_MONITOR_RESULT` | `QualityMonitorResultPayload` |
| `correction-monitor:result` | keyboard_monitor.rs | `CORRECTION_MONITOR_RESULT` | `CorrectionMonitorResultPayload` |
| `theme:os-changed` | lib.rs（Windows 輪詢登錄檔） | `THEME_OS_CHANGED` | `"dark"` \| `"light"` |
| `recording:time-limit` | audio_recorder.rs（600 秒封住樣本並同步重置熱鍵鎖存） | `RECORDING_TIME_LIMIT` | `()` |
| `audio:waveform` | audio_recorder.rs | `AUDIO_WAVEFORM` | `WaveformPayload { levels: [f32; 6] }` |
| `audio:preview-level` | audio_recorder.rs | `AUDIO_PREVIEW_LEVEL` | `AudioPreviewLevelPayload { level: f32 }` |
| `sync:progress` | sync_bundle.rs（僅主視窗，顯示確認碼、傳送中或本輪關閉） | `SYNC_PROGRESS` | `SyncProgressPayload`（`{ sid: string, state: "pin" 或 "sending" 或 "closed", pin: string 或 null }`） |
| `sync:sent` | sync_bundle.rs（僅主視窗，完整寫出長度與密文，不代表手機已套用） | `SYNC_SENT` | `SyncSentPayload`（`{ sid: string }`） |
| `main-window:visibility` | lib.rs（主視窗隱藏、最小化與恢復） | `MAIN_WINDOW_VISIBILITY` | `MainWindowVisibilityPayload`（boolean，false 關碼、true 恢復被中斷的待命摘要） |
| `main-window:navigate` | lib.rs（macOS 應用程式選單「Settings… ⌘,」，先 show 主視窗） | `MAIN_WINDOW_NAVIGATE` | `{ path: string }`（目前只送 `/settings`；前端不讀 payload，收到就進入設定模式） |

## Frontend-only Events（不經 Rust）

| Event | 常量 | 發送方 | 接收方 |
|-------|------|--------|--------|
| `voice-flow:state-changed` | `VOICE_FLOW_STATE_CHANGED` | HUD VoiceFlow | Dashboard |
| `voice-flow:progress-request` | `VOICE_FLOW_PROGRESS_REQUEST` | Dashboard（安裝更新前） | HUD VoiceFlow |
| `voice-flow:progress-reply` | `VOICE_FLOW_PROGRESS_REPLY` | HUD VoiceFlow（帶同一個 `requestId`） | Dashboard |
| `transcription:completed` | `TRANSCRIPTION_COMPLETED` | VoiceFlow；HistoryStore（錄音提示框重送又失敗、換了失敗原因時，只帶 `id`） | Main Window |
| `settings:updated` | `SETTINGS_UPDATED` | SettingsStore | All Windows（收到只 refresh；金鑰類只送 `{ key, value: null }`） |
| `history:changed` | `HISTORY_CHANGED` | HistoryStore（新增、刪除、重送與重新辨識改寫原文成功後） | Main Window useIosSnapshotStore（2 秒 debounce） |
| `quota:changed` | `QUOTA_CHANGED` | HistoryStore（用量寫入後、Groq 額度寫入後；無 payload） | RecordsView（重算額度列） |
| `vocabulary:changed` | `VOCABULARY_CHANGED` | VocabularyStore | All Windows |
| `vocabulary:learned` | `VOCABULARY_LEARNED` | VoiceFlowStore | HUD NotchHud |

## 規則

- **❌ 直接 import Tauri event API** → 一律經 `useTauriEvents.ts` 封裝；事件 payload 型別以 `*Payload` 後綴放 `src/types/events.ts`
- Rust 端不要 panic，回 `Result<T, E>` 或 `Result<T, String>`；平台特化用 `#[cfg(target_os = "...")]`
- API Key 不落 SQLite 也不落日誌；macOS 由鑰匙圈 commands 讀寫並在轉錄每次 HTTP 前重讀，Windows 維持 settings.json 與參數傳入

## Tauri v2 macOS 注意事項

- **IPC binary response**：`tauri::ipc::Response` raw bytes 在 macOS 走 JSON 序列化（`number[]`），非 `ArrayBuffer`。前端必須用 `new Uint8Array(raw)` 轉換
- **CSP 與 asset protocol**：`convertFileSrc` 在 macOS 產生 `asset://localhost/` URL，但 CSP `media-src` 需要 `http://asset.localhost`。Dev mode 不受 CSP 影響，production build 會被阻擋。偏好使用 Rust IPC + Blob URL 繞過
- **Dev vs Production 差異**：`pnpm tauri dev` 從 Vite dev server 載入，CSP 行為不同。安全性相關功能必須用 `pnpm tauri build --debug` 測試

## Subagent

- **tauri-reviewer** — 審查 Rust↔Vue IPC 一致性（Command 註冊、Event 名稱、Payload 型別）；改 IPC 後 commit 前必跑

## TranscriptionResult（VAD）

`transcribe_audio` 與 `retranscribe_from_file` 回傳 `sentAudioDurationMs: number`（Rust `sent_audio_duration_ms: f64`）：實際送出 WAV 的音訊毫秒數，本機 VAD 無人聲未送出為 0。初次送出的 Whisper 用量採此欄位；歷史錄音長度與能量維持原音。重送仍用原 WAV。

同一個結果另帶 `rateLimit: { limitRequests, remainingRequests, resetRequests, retryAfter } | null`（Rust `GroqRateLimit`，欄位都是 `string | null`）：Groq 回應標頭的原始文字，沒有送出時為 null。429 的錯誤字串是 `Groq API returned error (429): <同一份 JSON>`，不含回應原文。兩種都由 `src/lib/groqQuota.ts` 解析。
