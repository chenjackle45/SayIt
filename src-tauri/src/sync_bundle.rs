//! 同步包與頭碼含金鑰，只在記憶體處理，不記錄內容。
use flate2::{write::ZlibEncoder, Compression};
use ring::{
    aead,
    rand::{SecureRandom, SystemRandom},
};
use serde::Serialize;
use serde_json::json;
use std::io::Write;

const SLICE_BYTES: usize = 700;
const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn base64url(bytes: &[u8]) -> String {
    let mut out = String::new();
    for chunk in bytes.chunks(3) {
        let mut block = [0; 4];
        block[..chunk.len()].copy_from_slice(chunk);
        let bits = u32::from_be_bytes(block);
        for shift in [26, 20, 14, 8].into_iter().take(chunk.len() + 1) {
            out.push(ALPHABET[((bits >> shift) & 63) as usize] as char);
        }
    }
    out
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncSession {
    header: String,
    slices: Vec<String>,
    len: usize,
    n: usize,
    compressed_bytes: usize,
    estimated_seconds: usize,
}

#[derive(Debug, Serialize)]
#[serde(tag = "code", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum SyncError {
    TooLargePlaintext,
    TooLargeCiphertext,
    TooManySlicesNoLan { len: usize },
    SessionFailed,
}

fn slice_count(len: usize) -> Result<usize, SyncError> {
    if len > 1024 * 1024 {
        return Err(SyncError::TooLargeCiphertext);
    }
    let n = len.div_ceil(SLICE_BYTES);
    // 手機拒收沒有 lan 的 n=0 頭碼。段 3 綁定成功後才能只走 Wi-Fi。
    if n > 60 {
        return Err(SyncError::TooManySlicesNoLan { len });
    }
    Ok(n)
}

fn seal_with(k: [u8; 32], nonce: [u8; 12], sid: u32, json: &str) -> Result<SyncSession, SyncError> {
    if json.len() > 8 * 1024 * 1024 {
        return Err(SyncError::TooLargePlaintext);
    }
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder
        .write_all(json.as_bytes())
        .map_err(|_| SyncError::SessionFailed)?;
    let mut ciphertext = encoder.finish().map_err(|_| SyncError::SessionFailed)?;
    let compressed_bytes = ciphertext.len();
    let key =
        aead::UnboundKey::new(&aead::AES_256_GCM, &k).map_err(|_| SyncError::SessionFailed)?;
    aead::LessSafeKey::new(key)
        .seal_in_place_append_tag(
            aead::Nonce::assume_unique_for_key(nonce),
            aead::Aad::from(b"SAYIT2"),
            &mut ciphertext,
        )
        .map_err(|_| SyncError::SessionFailed)?;

    let len = ciphertext.len();
    let n = slice_count(len)?;
    let sid = format!("{sid:08x}");
    let header = json!({"sid":sid, "n":n, "len":len, "nonce":base64url(&nonce), "k":base64url(&k)});
    let slices = ciphertext
        .chunks(SLICE_BYTES)
        .enumerate()
        .map(|(i, chunk)| format!("SAYIT2D:{sid}:{i}/{n}:{}", base64url(chunk)))
        .collect();
    Ok(SyncSession {
        header: format!("SAYIT2H:{}", base64url(header.to_string().as_bytes())),
        slices,
        len,
        n,
        compressed_bytes,
        // 每四片插一張頭碼，每秒五張，估一輪所需整秒。
        estimated_seconds: n.div_ceil(4),
    })
}

#[tauri::command(async)]
pub fn create_sync_session(json: String) -> Result<SyncSession, SyncError> {
    let rng = SystemRandom::new();
    let mut k = [0; 32];
    let mut nonce = [0; 12];
    let mut sid = [0; 4];
    rng.fill(&mut k).map_err(|_| SyncError::SessionFailed)?;
    rng.fill(&mut nonce).map_err(|_| SyncError::SessionFailed)?;
    rng.fill(&mut sid).map_err(|_| SyncError::SessionFailed)?;
    seal_with(k, nonce, u32::from_be_bytes(sid), &json)
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::read::ZlibDecoder;
    use serde_json::Value;
    use std::{fs, io::Read, path::Path};

    fn decode(text: &str) -> Vec<u8> {
        let mut bytes = Vec::new();
        let mut bits = 0u16;
        let mut count = 0;
        for ch in text.bytes() {
            let digit = ALPHABET.iter().position(|&x| x == ch).unwrap();
            bits = (bits << 6) | digit as u16;
            count += 6;
            if count >= 8 {
                count -= 8;
                bytes.push((bits >> count) as u8);
            }
        }
        bytes
    }

    fn header(session: &SyncSession) -> Value {
        serde_json::from_slice(&decode(session.header.strip_prefix("SAYIT2H:").unwrap())).unwrap()
    }

    #[test]
    fn fresh_session_and_authenticated_round_trip() {
        let original = r#"{"v":2,"keys":{"groq":"gsk_TEST"},"vocab":[{"t":"中文"}]}"#;
        let session = create_sync_session(original.into()).unwrap();
        let h = header(&session);
        let other = header(&create_sync_session(original.into()).unwrap());
        for field in ["sid", "nonce", "k"] {
            assert_ne!(h[field], other[field]);
        }
        let k = decode(h["k"].as_str().unwrap());
        let nonce: [u8; 12] = decode(h["nonce"].as_str().unwrap()).try_into().unwrap();
        let key = aead::LessSafeKey::new(aead::UnboundKey::new(&aead::AES_256_GCM, &k).unwrap());
        let open = |mut bytes: Vec<u8>| {
            key.open_in_place(
                aead::Nonce::assume_unique_for_key(nonce),
                aead::Aad::from(b"SAYIT2"),
                &mut bytes,
            )
            .map(|plain| plain.to_vec())
        };
        let bytes = decode(session.slices[0].rsplit(':').next().unwrap());
        let compressed = open(bytes.clone()).unwrap();
        assert_eq!(compressed.len(), session.compressed_bytes);
        let mut plain = String::new();
        ZlibDecoder::new(compressed.as_slice())
            .read_to_string(&mut plain)
            .unwrap();
        assert_eq!(plain, original);
        for i in 0..bytes.len() {
            let mut tampered = bytes.clone();
            tampered[i] ^= 1;
            assert!(open(tampered).is_err());
            assert!(open(bytes[..i].to_vec()).is_err());
        }
    }

    #[test]
    fn limits_and_slice_boundaries() {
        for (len, n) in [(699, 1), (700, 1), (701, 2), (42000, 60)] {
            assert_eq!(slice_count(len).unwrap(), n);
        }
        for len in [42001, 1048576] {
            assert_eq!(
                json!(slice_count(len).unwrap_err()),
                json!({"code":"TOO_MANY_SLICES_NO_LAN","len":len})
            );
        }
        assert_eq!(
            json!(slice_count(1048577).unwrap_err()),
            json!({"code":"TOO_LARGE_CIPHERTEXT"})
        );
        let mut text = "é".repeat(4 * 1024 * 1024);
        assert!(create_sync_session(text.clone()).is_ok());
        text.push('a');
        assert_eq!(
            json!(create_sync_session(text).err().unwrap()),
            json!({"code":"TOO_LARGE_PLAINTEXT"})
        );
        let mut noise = vec![0; 1_100_000];
        SystemRandom::new().fill(&mut noise).unwrap();
        assert!(matches!(
            create_sync_session(base64url(&noise)),
            Err(SyncError::TooLargeCiphertext)
        ));
        assert!(matches!(
            create_sync_session(base64url(&noise[..50000])),
            Err(SyncError::TooManySlicesNoLan { .. })
        ));
    }

    #[test]
    fn known_vectors() {
        let mut bundle = json!({
            "v":2,
            "keys":{"groq":"gsk_TEST1","openai":"gsk_TEST2","anthropic":"gsk_TEST3","gemini":"gsk_TEST4"},
            "settings":{"uiLocale":"zh-TW","whisperModel":"whisper-large-v3-turbo","transcriptionLocale":"auto",
                "llmProvider":"groq","llmModel":"openai/gpt-oss-20b","promptMode":"minimal",
                "customPrompt":"請保留專有名詞。","shortText":{"enabled":false,"chars":10},"theme":"system"},
            "vocab":[
                {"t":"臺北","w":5,"s":"manual","c":0,"wr":2,"r":[]},
                {"t":"語音","w":4,"s":"ai","c":0,"wr":null,"r":[]},
                {"t":"Tauri","w":3,"s":"ai","c":2,"wr":3,"r":["陶瑞","陶芮"]},
                {"t":"SayIt","w":2,"s":"manual","c":0,"wr":1,"r":[]},
                {"t":"同步","w":1,"s":"ai","c":1,"wr":4,"r":["同部"]}
            ]
        });
        for (name, id) in [("vector-1", 1u8), ("vector-multi", 2)] {
            if id == 2 {
                for i in 0..300 {
                    bundle["vocab"].as_array_mut().unwrap().push(json!({
                        "t":format!("測試詞{i}"),"w":1,"s":"ai","c":1,"wr":5+i,"r":[format!("測式{i}")]
                    }));
                }
            }
            let k = std::array::from_fn(|i| i as u8 + id);
            let nonce = [id; 12];
            let sid = 0xabc0000 + u32::from(id);
            let json = bundle.to_string();
            let session = seal_with(k, nonce, sid, &json).unwrap();
            assert!(if id == 1 {
                session.n == 1
            } else {
                session.n >= 3
            });
            assert_eq!(session.len, session.compressed_bytes + 16);
            let mut vector = json!(session);
            vector["k"] = json!(base64url(&k));
            vector["nonce"] = json!(base64url(&nonce));
            vector["sid"] = json!(format!("{sid:08x}"));
            vector["json"] = json!(json);
            let path = Path::new(env!("CARGO_MANIFEST_DIR"))
                .join(format!("../tests/fixtures/sync-v2/{name}.json"));
            if std::env::var("UPDATE_SYNC_VECTORS").as_deref() == Ok("1") {
                fs::write(
                    &path,
                    format!("{}\n", serde_json::to_string_pretty(&vector).unwrap()),
                )
                .unwrap();
            }
            assert_eq!(
                vector,
                serde_json::from_str::<Value>(&fs::read_to_string(path).unwrap()).unwrap()
            );
        }
    }
}
