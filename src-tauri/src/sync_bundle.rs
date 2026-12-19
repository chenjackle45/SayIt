//! 同步包與頭碼含金鑰，只在記憶體處理，不記錄內容。
use crate::sync_lan::{self, SyncLan};
use flate2::{write::ZlibEncoder, Compression};
use ring::{
    aead,
    rand::{SecureRandom, SystemRandom},
};
use serde::Serialize;
use serde_json::json;
use std::{
    io::Write,
    net::{Ipv4Addr, SocketAddrV4},
    time::{Duration, SystemTime, UNIX_EPOCH},
};
use tauri::Emitter;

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
    sid: String,
    candidates: Vec<Ipv4Addr>,
    host: Option<Ipv4Addr>,
    expires_at: u64,
    header: String,
    slices: Vec<String>,
    len: usize,
    n: usize,
    compressed_bytes: usize,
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
    Ok(len.div_ceil(SLICE_BYTES))
}

fn compress(json: &str) -> Result<Vec<u8>, SyncError> {
    if json.len() > 8 * 1024 * 1024 {
        return Err(SyncError::TooLargePlaintext);
    }
    let mut encoder = ZlibEncoder::new(Vec::new(), Compression::default());
    encoder
        .write_all(json.as_bytes())
        .map_err(|_| SyncError::SessionFailed)?;
    encoder.finish().map_err(|_| SyncError::SessionFailed)
}

// 待命只估算加上 GCM tag 後的片數，絕不開入口。
#[tauri::command(async)]
pub fn estimate_sync_session(json: String) -> Result<usize, SyncError> {
    slice_count(compress(&json)?.len() + aead::AES_256_GCM.tag_len())
}

struct Sealed {
    k: [u8; 32],
    nonce: [u8; 12],
    sid: String,
    ciphertext: Vec<u8>,
}

fn seal_with(k: [u8; 32], nonce: [u8; 12], sid: u32, json: &str) -> Result<Sealed, SyncError> {
    let mut ciphertext = compress(json)?;
    let key =
        aead::UnboundKey::new(&aead::AES_256_GCM, &k).map_err(|_| SyncError::SessionFailed)?;
    aead::LessSafeKey::new(key)
        .seal_in_place_append_tag(
            aead::Nonce::assume_unique_for_key(nonce),
            aead::Aad::from(b"SAYIT2"),
            &mut ciphertext,
        )
        .map_err(|_| SyncError::SessionFailed)?;

    Ok(Sealed {
        k,
        nonce,
        sid: format!("{sid:08x}"),
        ciphertext,
    })
}

fn seal(json: &str) -> Result<Sealed, SyncError> {
    let rng = SystemRandom::new();
    let mut k = [0; 32];
    let mut nonce = [0; 12];
    let mut sid = [0; 4];
    rng.fill(&mut k).map_err(|_| SyncError::SessionFailed)?;
    rng.fill(&mut nonce).map_err(|_| SyncError::SessionFailed)?;
    rng.fill(&mut sid).map_err(|_| SyncError::SessionFailed)?;
    seal_with(k, nonce, u32::from_be_bytes(sid), json)
}

impl Sealed {
    fn session(
        &self,
        candidates: Vec<Ipv4Addr>,
        lan: Option<SocketAddrV4>,
        deadline: SystemTime,
    ) -> Result<SyncSession, SyncError> {
        let Self {
            sid,
            k,
            nonce,
            ciphertext,
        } = self;
        let len = ciphertext.len();
        let mut n = slice_count(len)?;
        if n > 60 {
            if lan.is_none() {
                return Err(SyncError::TooManySlicesNoLan { len });
            }
            n = 0;
        }
        let mut header =
            json!({"sid":sid, "n":n, "len":len, "nonce":base64url(nonce), "k":base64url(k)});
        if let Some(addr) = lan {
            header["lan"] = json!({"host":addr.ip(),"port":addr.port()});
        }
        let slices = ciphertext
            .chunks(SLICE_BYTES)
            .take(if lan.is_some() { 0 } else { n })
            .enumerate()
            .map(|(i, chunk)| format!("SAYIT2D:{sid}:{i}/{n}:{}", base64url(chunk)))
            .collect();
        Ok(SyncSession {
            header: format!(
                "SAYIT{}H:{}",
                if lan.is_some() { 3 } else { 2 },
                base64url(header.to_string().as_bytes())
            ),
            slices,
            len,
            n,
            compressed_bytes: len - aead::AES_256_GCM.tag_len(),
            sid: sid.clone(),
            host: lan.map(|addr| *addr.ip()),
            candidates,
            expires_at: deadline
                .duration_since(UNIX_EPOCH)
                .map_err(|_| SyncError::SessionFailed)?
                .as_millis() as u64,
        })
    }
}

fn sync_event(sid: &str, state: &str, pin: Option<&str>) -> (&'static str, serde_json::Value) {
    if state == "sent" {
        ("sync:sent", json!({"sid":sid}))
    } else {
        ("sync:progress", json!({"sid":sid,"state":state,"pin":pin}))
    }
}

#[tauri::command]
pub async fn create_sync_session(
    app: tauri::AppHandle,
    state: tauri::State<'_, SyncLan>,
    json: String,
    preferred: Option<Ipv4Addr>,
    multi: bool,
) -> Result<SyncSession, SyncError> {
    open_session(
        &state,
        || Ok((seal(&json)?, sync_lan::candidates())),
        preferred,
        multi,
        move |sid, state, pin| {
            let (event, payload) = sync_event(sid, state, pin);
            let _ = app.emit_to("main-window", event, payload);
        },
    )
    .await
}

async fn open_session(
    state: &SyncLan,
    prepare: impl FnOnce() -> Result<(Sealed, Vec<Ipv4Addr>), SyncError>,
    preferred: Option<Ipv4Addr>,
    multi: bool,
    notify: impl Fn(&str, &str, Option<&str>) + Send + Sync + 'static,
) -> Result<SyncSession, SyncError> {
    let (generation, stop) = {
        let mut entrance = state.lock().await;
        entrance.generation += 1;
        (entrance.generation, entrance.stop())
    };
    stop.await;
    let (sealed, hosts) = prepare()?;
    let wifi_only = slice_count(sealed.ciphertext.len())? > 60;
    let bound = if multi {
        None
    } else {
        sync_lan::Entrance::bind(&hosts, preferred, wifi_only, sync_lan::listen).await
    };
    let deadline = SystemTime::now() + Duration::from_secs(120);
    let session = sealed.session(hosts, bound.as_ref().map(|(addr, _)| *addr), deadline)?;
    // 鎖外封裝期間若已開始下一輪，晚回的結果不能覆蓋新入口。
    let mut entrance = state.lock().await;
    if entrance.generation != generation {
        return Err(SyncError::SessionFailed);
    }
    if let Some((_, listener)) = bound {
        let sid = sealed.sid;
        let rng = SystemRandom::new();
        // 捨去不能均分為一萬份的尾段。
        let pin = loop {
            let mut bytes = [0; 2];
            rng.fill(&mut bytes).map_err(|_| SyncError::SessionFailed)?;
            let value = u16::from_be_bytes(bytes);
            if value < 60000 {
                break format!("{:04}", value % 10000);
            }
        };
        let round = sync_lan::Round {
            sid: sid.clone(),
            pin,
            key: sealed.k,
            ciphertext: sealed.ciphertext,
        };
        entrance.start(
            sid.clone(),
            tokio::spawn(async move {
                let listener = std::sync::Arc::new(listener);
                sync_lan::serve(
                    move || {
                        let listener = listener.clone();
                        async move { listener.accept().await.map(|(stream, _)| stream) }
                    },
                    round,
                    deadline,
                    move |state, pin| notify(&sid, state, pin),
                )
                .await;
            }),
        );
    }
    Ok(session)
}

#[cfg(test)]
pub(super) mod tests {
    use super::*;
    use flate2::read::ZlibDecoder;
    use serde_json::Value;
    use std::{fs, io::Read, path::Path};

    #[test]
    fn sync_event_payloads() {
        assert_eq!(
            sync_event("a", "sent", None),
            ("sync:sent", json!({"sid":"a"}))
        );
        assert_eq!(
            sync_event("a", "pin", Some("0012")),
            (
                "sync:progress",
                json!({"sid":"a","state":"pin","pin":"0012"})
            )
        );
    }

    fn qr_session(json: String) -> Result<SyncSession, SyncError> {
        seal(&json)?.session(vec![], None, UNIX_EPOCH)
    }

    pub(crate) fn decode(text: &str) -> Vec<u8> {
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
        serde_json::from_slice(&decode(&session.header[8..])).unwrap()
    }

    #[test]
    fn fresh_session_and_authenticated_round_trip() {
        let original = r#"{"v":2,"keys":{"groq":"gsk_TEST"},"vocab":[{"t":"中文"}]}"#;
        let session = qr_session(original.into()).unwrap();
        assert_eq!(estimate_sync_session(original.into()).unwrap(), session.n);
        let h = header(&session);
        let other = header(&qr_session(original.into()).unwrap());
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

    fn fake_bundle(len: usize) -> Sealed {
        Sealed {
            sid: "0123abcd".into(),
            k: [0; 32],
            nonce: [0; 12],
            ciphertext: vec![7; len],
        }
    }

    #[tokio::test]
    async fn failed_replacement_stops_old_listener() {
        let state = SyncLan::default();
        let task = tokio::spawn(std::future::pending());
        let old = task.abort_handle();
        state.lock().await.start("old".into(), task);
        let oversized = "a".repeat(8 * 1024 * 1024 + 1);
        let result = open_session(
            &state,
            || Ok((seal(&oversized)?, vec![])),
            None,
            false,
            |_, _, _| {},
        )
        .await;
        assert!(matches!(result, Err(SyncError::TooLargePlaintext)));
        assert!(old.is_finished());
    }

    #[tokio::test]
    async fn prepare_runs_after_stop_without_lock() {
        let state = SyncLan::default();
        let task = tokio::spawn(std::future::pending());
        let old = task.abort_handle();
        state.lock().await.start("old".into(), task);
        open_session(
            &state,
            || {
                assert!(state.try_lock().is_ok());
                assert!(old.is_finished());
                Ok((seal("同步")?, vec![]))
            },
            None,
            false,
            |_, _, _| {},
        )
        .await
        .unwrap();
    }

    #[tokio::test]
    async fn later_creation_supersedes_pending_replacement() {
        let state = SyncLan::default();
        let task = tokio::spawn(std::future::pending());
        let old = task.abort_handle();
        state.lock().await.start("old".into(), task);
        // 即使兩輪都在等舊任務，狀態鎖仍可用，且只有最後一輪能生效。
        let (first, second) = tokio::join!(
            biased;
            open_session(&state, || Ok((seal("第一輪")?, vec![])), None, false, |_,_,_| {}),
            async {
                assert!(state.try_lock().is_ok());
                open_session(&state, || {
                    assert!(old.is_finished());
                    Ok((seal("第二輪")?, vec![]))
                }, None, false, |_,_,_| {}).await
            },
        );
        assert!(second.is_ok());
        assert!(matches!(first, Err(SyncError::SessionFailed)));
    }

    #[tokio::test]
    async fn multi_replaces_listener_and_changes_keys() {
        let state = SyncLan::default();
        let task = tokio::spawn(std::future::pending());
        let old = task.abort_handle();
        state.lock().await.start("old".into(), task);
        let session = open_session(
            &state,
            || Ok((seal("同步")?, vec![Ipv4Addr::LOCALHOST])),
            None,
            true,
            |_, _, _| {},
        )
        .await
        .unwrap();
        assert!(old.is_finished());
        assert!(session.header.starts_with("SAYIT2H:"));
        assert!(header(&session).get("lan").is_none());
        assert!(session.slices[0].starts_with("SAYIT2D:"));
        let next = qr_session("同步".into()).unwrap();
        assert_ne!(session.sid, next.sid);
        assert_ne!(header(&session)["k"], header(&next)["k"]);
    }

    #[tokio::test]
    async fn tcp_sends_exact_frame_then_closes() {
        use tokio::{
            io::{AsyncReadExt, AsyncWriteExt},
            net::TcpStream,
            sync::mpsc,
        };
        let state = SyncLan::default();
        let (tx, mut events) = mpsc::unbounded_channel();
        let sealed = seal("測試同步").unwrap();
        let ciphertext = sealed.ciphertext.clone();
        let k = sealed.k;
        let session = open_session(
            &state,
            || Ok((sealed, vec![Ipv4Addr::LOCALHOST])),
            None,
            false,
            move |_, state, pin| tx.send((state.to_owned(), pin.map(str::to_owned))).unwrap(),
        )
        .await
        .unwrap();
        let port = header(&session)["lan"]["port"]
            .as_u64()
            .expect("無法綁定本機 TCP") as u16;
        let mut client = TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .unwrap();
        client
            .write_all(format!("SAYIT3H{}", session.sid).as_bytes())
            .await
            .unwrap();
        let mut p = vec![];
        client.read_to_end(&mut p).await.unwrap();
        let pin = events.recv().await.unwrap().1.unwrap();
        assert_eq!(pin.len(), 4);
        let mac = ring::hmac::sign(
            &ring::hmac::Key::new(ring::hmac::HMAC_SHA256, &k),
            format!("{}{}", pin, session.sid).as_bytes(),
        );
        let mut client = TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .unwrap();
        client
            .write_all(format!("SAYIT3V{}", session.sid).as_bytes())
            .await
            .unwrap();
        client.write_all(mac.as_ref()).await.unwrap();
        let mut prefix = [0; 7];
        client.read_exact(&mut prefix).await.unwrap();
        assert_eq!(&prefix, b"SAYIT3O");
        assert_eq!(client.read_u32().await.unwrap(), session.len as u32);
        let mut received = vec![];
        client.read_to_end(&mut received).await.unwrap();
        assert_eq!(received, ciphertext);
        assert_eq!(events.recv().await.unwrap().0, "sending");
        assert_eq!(events.recv().await.unwrap().0, "sent");
        assert!(TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .is_err());
        let waiting = open_session(
            &state,
            || Ok((seal("等待確認")?, vec![Ipv4Addr::LOCALHOST])),
            None,
            false,
            |_, _, _| {},
        )
        .await
        .unwrap();
        let port = header(&waiting)["lan"]["port"].as_u64().unwrap() as u16;
        let mut client = TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .unwrap();
        client
            .write_all(format!("SAYIT3H{}", waiting.sid).as_bytes())
            .await
            .unwrap();
        let mut response = vec![];
        client.read_to_end(&mut response).await.unwrap();
        assert_eq!(&response[..7], b"SAYIT3P");
        let next = open_session(
            &state,
            || Ok((seal("下一輪")?, vec![Ipv4Addr::LOCALHOST])),
            None,
            true,
            |_, _, _| {},
        )
        .await
        .unwrap();
        assert!(next.header.starts_with("SAYIT2H:"));
        assert_eq!(next.slices.len(), 1);
        assert!(header(&next).get("lan").is_none());
        assert!(TcpStream::connect((Ipv4Addr::LOCALHOST, port))
            .await
            .is_err());
    }

    #[tokio::test]
    async fn no_hosts_produces_qr_or_size_error() {
        let state = SyncLan::default();
        let before = SystemTime::now();
        let session = open_session(
            &state,
            || Ok((fake_bundle(42000), vec![])),
            None,
            false,
            |_, _, _| {},
        )
        .await
        .unwrap();
        let expiry = UNIX_EPOCH + Duration::from_millis(session.expires_at);
        assert!(expiry >= before + Duration::from_millis(119999));
        assert!(expiry <= SystemTime::now() + Duration::from_secs(120));
        assert_eq!(session.n, 60);
        assert_eq!(session.host, None);
        assert!(matches!(
            open_session(
                &state,
                || Ok((fake_bundle(42001), vec![])),
                None,
                false,
                |_, _, _| {}
            )
            .await,
            Err(SyncError::TooManySlicesNoLan { len: 42001 })
        ));
    }

    #[test]
    fn channel_boundary_and_android_header() {
        let addr: SocketAddrV4 = "192.168.1.20:53122".parse().unwrap();
        for (len, n) in [(42000, 60), (42001, 0)] {
            let sealed = fake_bundle(len);
            let session = sealed
                .session(
                    vec![*addr.ip()],
                    Some(addr),
                    UNIX_EPOCH + Duration::from_secs(120),
                )
                .unwrap();
            let h = header(&session);
            assert_eq!(h["lan"], json!({"host":"192.168.1.20","port":53122}));
            assert_eq!(h["sid"], session.sid);
            assert_eq!(h["len"], len);
            assert_eq!(h["n"], n);
            assert!(session.header.starts_with("SAYIT3H:"));
            assert!(crate::qr_code::encode_qr_matrix(session.header.clone()).is_ok());
            assert!(session.slices.is_empty());
            assert_eq!(session.host, Some(*addr.ip()));
            assert_eq!(session.candidates, [*addr.ip()]);
            assert_eq!(session.expires_at, 120000);
        }
        let qr = fake_bundle(42000)
            .session(vec![], None, UNIX_EPOCH)
            .unwrap();
        assert!(header(&qr).get("lan").is_none());
        assert_eq!(qr.n, 60);
    }

    #[test]
    fn estimate_includes_tag_across_slice_boundary() {
        let text = (0..500).map(|i| format!("詞{i}")).collect::<String>();
        let sample = (250..500)
            .map(|i| text.chars().take(i * 4).collect::<String>())
            .find(|s| (685..=700).contains(&compress(s).unwrap().len()))
            .unwrap();
        assert_eq!(estimate_sync_session(sample).unwrap(), 2);
    }

    #[test]
    fn limits_and_slice_boundaries() {
        for (len, n) in [(699, 1), (700, 1), (701, 2), (42000, 60)] {
            assert_eq!(slice_count(len).unwrap(), n);
        }
        for len in [42001, 1048576] {
            assert_eq!(
                json!(fake_bundle(len)
                    .session(vec![], None, UNIX_EPOCH)
                    .err()
                    .unwrap()),
                json!({"code":"TOO_MANY_SLICES_NO_LAN","len":len})
            );
        }
        assert_eq!(
            json!(slice_count(1048577).unwrap_err()),
            json!({"code":"TOO_LARGE_CIPHERTEXT"})
        );
        let mut text = "é".repeat(4 * 1024 * 1024);
        assert!(qr_session(text.clone()).is_ok());
        text.push('a');
        assert_eq!(
            json!(qr_session(text).err().unwrap()),
            json!({"code":"TOO_LARGE_PLAINTEXT"})
        );
        let mut noise = vec![0; 1_100_000];
        SystemRandom::new().fill(&mut noise).unwrap();
        assert!(matches!(
            qr_session(base64url(&noise)),
            Err(SyncError::TooLargeCiphertext)
        ));
        assert!(matches!(
            qr_session(base64url(&noise[..50000])),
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
            let session = seal_with(k, nonce, sid, &json)
                .unwrap()
                .session(vec![], None, UNIX_EPOCH)
                .unwrap();
            assert!(if id == 1 {
                session.n == 1
            } else {
                session.n >= 3
            });
            assert_eq!(session.len, session.compressed_bytes + 16);
            let mut vector = json!(session);
            for field in ["candidates", "host", "expiresAt"] {
                vector.as_object_mut().unwrap().remove(field);
            }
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
            let mut expected: Value =
                serde_json::from_str(&fs::read_to_string(path).unwrap()).unwrap();
            // 跨端向量保留舊版顯示欄位，IPC 已移除。
            expected.as_object_mut().unwrap().remove("estimatedSeconds");
            assert_eq!(vector, expected);
        }
    }
}
