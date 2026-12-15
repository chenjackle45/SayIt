// 只編譯桌機實際使用的組字，不需啟動 Tauri 或連線。
#[path = "../src-tauri/src/plugins/transcription/whisper_prompt.rs"]
mod whisper_prompt;

fn main() {
    let terms: Vec<String> = std::env::args().skip(1).collect();
    print!("{}", whisper_prompt::format_whisper_prompt(&terms));
}
