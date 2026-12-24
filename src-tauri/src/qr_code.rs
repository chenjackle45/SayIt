//! 把一段文字編成 QR 碼的黑白方格，給「同步到手機」頁畫出來。
//! 內容可能含 API 金鑰：這裡不記日誌、不落檔，只回傳方格。

use qrcode::{Color, EcLevel, QrCode};
use serde::Serialize;

const MAX_TEXT_BYTES: usize = 2048;

#[derive(Serialize)]
pub struct QrMatrix {
    /// 每邊格數
    pub size: usize,
    /// 逐列由左到右，true＝黑格；長度 size × size
    pub dark: Vec<bool>,
}

#[tauri::command]
pub fn encode_qr_matrix(text: String) -> Result<QrMatrix, String> {
    if text.is_empty() || text.len() > MAX_TEXT_BYTES {
        return Err("QR 內容長度不對".into());
    }
    let code = QrCode::with_error_correction_level(text.as_bytes(), EcLevel::M)
        .map_err(|e| e.to_string())?;
    let size = code.width();
    let dark = code
        .to_colors()
        .into_iter()
        .map(|c| c == Color::Dark)
        .collect();
    Ok(QrMatrix { size, dark })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_full_sync_slice() {
        let m = encode_qr_matrix(format!("SAYIT2D:01234567:59/60:{}", "a".repeat(934))).unwrap();
        assert_eq!(m.dark.len(), m.size * m.size);
        // 左上角定位圖案第一格一定是黑的
        assert!(m.dark[0]);
    }

    #[test]
    fn rejects_empty_and_too_long() {
        assert!(encode_qr_matrix(String::new()).is_err());
        assert!(encode_qr_matrix("a".repeat(MAX_TEXT_BYTES + 1)).is_err());
    }
}
