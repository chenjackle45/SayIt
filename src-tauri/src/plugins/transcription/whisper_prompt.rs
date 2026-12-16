pub(super) const MAX_WHISPER_PROMPT_TERMS: usize = 50;
/// Groq 的 prompt 上限（2026-11-27 實測：896 位元組過、993 位元組回 400）；超過整筆轉錄失敗
pub(super) const MAX_WHISPER_PROMPT_BYTES: usize = 896;
pub(super) const WHISPER_PROMPT_PREFIX: &str = "Important Vocabulary: ";

/// `term_list` 依優先度由高到低。Whisper 的 prompt 只看尾端（OpenAI 文件：最後 224 token），
/// 前段會被捨棄，所以取完名額後反轉，讓優先度最高的詞落在尾端（#84）。
/// 整段不超過 Groq 上限 `MAX_WHISPER_PROMPT_BYTES`：依優先度往下收，收不下的詞跳過、繼續試後面較短的詞。
pub(crate) fn format_whisper_prompt(term_list: &[String]) -> String {
    let mut total_bytes = WHISPER_PROMPT_PREFIX.len();
    let mut terms: Vec<&str> = Vec::new();
    for term in term_list {
        let separator_bytes = if terms.is_empty() { 0 } else { 2 };
        let next_bytes = total_bytes + separator_bytes + term.len();
        if next_bytes > MAX_WHISPER_PROMPT_BYTES {
            continue;
        }
        total_bytes = next_bytes;
        terms.push(term.as_str());
        if terms.len() == MAX_WHISPER_PROMPT_TERMS {
            break;
        }
    }
    terms.reverse();
    format!("{WHISPER_PROMPT_PREFIX}{}", terms.join(", "))
}
