pub mod audio_control;
pub mod audio_recorder;
pub mod autostart;
pub mod clipboard_paste;
pub mod hotkey_listener;
pub mod keyboard_monitor;
#[cfg(target_os = "macos")]
pub mod legacy_migration;
pub mod logging;
pub mod sound_feedback;
pub mod text_field_reader;
pub mod transcription;

pub mod permission_health;

pub mod vad;
pub mod window_context;

#[cfg(all(test, target_os = "windows"))]
mod windows_key_tests;
