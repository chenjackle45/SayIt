//! 每輪只開一個入口。驗證確認碼後只傳一次，不等手機回執。
use ring::hmac;
use std::{
    future::{poll_fn, Future},
    io,
    net::{IpAddr, Ipv4Addr, SocketAddrV4},
    sync::Arc,
    task::Poll,
    time::{Duration, SystemTime},
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt},
    net::TcpListener,
    sync::Mutex,
    task::{JoinHandle, JoinSet},
    time::{sleep, timeout},
};

pub type SyncLan = Mutex<Entrance>;

#[derive(Default)]
pub struct Entrance {
    pub generation: u64,
    active: Option<(String, Arc<Mutex<JoinHandle<()>>>)>,
}

impl Entrance {
    pub async fn bind<T>(
        hosts: &[Ipv4Addr],
        preferred: Option<Ipv4Addr>,
        wifi_only: bool,
        mut listen: impl AsyncFnMut(Ipv4Addr) -> Option<(u16, T)>,
    ) -> Option<(SocketAddrV4, T)> {
        let first = preferred.filter(|ip| hosts.contains(ip));
        for host in first
            .into_iter()
            .chain(hosts.iter().copied().filter(|ip| Some(*ip) != first))
        {
            if let Some((port @ 1024.., listener)) = listen(host).await {
                return Some((SocketAddrV4::new(host, port), listener));
            }
            if !wifi_only {
                break;
            }
        }
        None
    }

    pub fn stop(&self) -> impl Future<Output = ()> {
        // 換網時 close 與下一輪建立可能重疊，兩者都要等同一個 listener 釋放。
        let active = self.active.as_ref().map(|(_, task)| Arc::clone(task));
        async move {
            if let Some(task) = active {
                let mut task = task.lock().await;
                if !task.is_finished() {
                    task.abort();
                    let _ = (&mut *task).await;
                }
            }
        }
    }

    pub fn start(&mut self, sid: String, task: JoinHandle<()>) {
        self.active = Some((sid, Arc::new(Mutex::new(task))));
    }
}

async fn close(state: &SyncLan, sid: &str) {
    let entrance = state.lock().await;
    if entrance.active.as_ref().is_some_and(|(id, _)| id == sid) {
        let stop = entrance.stop();
        drop(entrance);
        stop.await;
    }
}

#[tauri::command]
pub async fn close_sync_session(state: tauri::State<'_, SyncLan>, sid: String) -> Result<(), ()> {
    close(&state, &sid).await;
    Ok(())
}

fn private_hosts(interfaces: impl Iterator<Item = (String, IpAddr)>) -> Vec<Ipv4Addr> {
    let mut hosts = Vec::new();
    let mut vpn = Vec::new();
    for (name, addr) in interfaces {
        let IpAddr::V4(ip) = addr else { continue };
        if !ip.is_private() {
            continue;
        }
        let name = name.to_ascii_lowercase();
        if ["utun", "tun", "tap", "wg"]
            .iter()
            .any(|prefix| name.starts_with(prefix))
        {
            vpn.push(ip);
        } else {
            hosts.push(ip);
        }
    }
    hosts.extend(vpn);
    let mut seen = std::collections::HashSet::new();
    hosts.retain(|ip| seen.insert(*ip));
    hosts
}

pub fn candidates() -> Vec<Ipv4Addr> {
    private_hosts(
        if_addrs::get_if_addrs()
            .unwrap_or_default()
            .into_iter()
            .map(|iface| {
                let ip = iface.ip();
                (iface.name, ip)
            }),
    )
}

pub async fn listen(host: Ipv4Addr) -> Option<(u16, TcpListener)> {
    let listener = TcpListener::bind((host, 0)).await.ok()?;
    Some((listener.local_addr().ok()?.port(), listener))
}

pub struct Round {
    pub sid: String,
    pub pin: String,
    pub key: [u8; 32],
    pub ciphertext: Vec<u8>,
}

#[derive(Clone, Copy, PartialEq)]
enum Phase {
    Waiting,
    Shown(u8),
    Sending,
    Closed,
}

impl Round {
    fn reply(&self, phase: &mut Phase, request: &[u8], left: Duration) -> Vec<u8> {
        if &request[7..15] != self.sid.as_bytes() || left.as_millis() == 0 {
            return b"SAYIT3C".to_vec();
        }
        match (&request[..7], &mut *phase) {
            (b"SAYIT3H", Phase::Waiting | Phase::Shown(_)) => {
                if *phase == Phase::Waiting {
                    *phase = Phase::Shown(3);
                }
                [
                    b"SAYIT3P".as_slice(),
                    &(left.as_millis() as u32).to_be_bytes(),
                ]
                .concat()
            }
            (b"SAYIT3V", Phase::Shown(remaining)) => {
                let key = hmac::Key::new(hmac::HMAC_SHA256, &self.key);
                let message = format!("{}{}", self.pin, self.sid);
                if hmac::verify(&key, message.as_bytes(), &request[15..]).is_ok() {
                    *phase = Phase::Sending;
                    [
                        b"SAYIT3O".as_slice(),
                        &(self.ciphertext.len() as u32).to_be_bytes(),
                    ]
                    .concat()
                } else if *remaining == 1 {
                    *phase = Phase::Closed;
                    b"SAYIT3C".to_vec()
                } else {
                    *remaining -= 1;
                    [b"SAYIT3X".as_slice(), &[*remaining]].concat()
                }
            }
            _ => b"SAYIT3C".to_vec(),
        }
    }
}

pub async fn serve<
    W: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    F: Future<Output = io::Result<W>>,
>(
    mut accept: impl FnMut() -> F,
    round: Round,
    deadline: SystemTime,
    notify: impl Fn(&str, Option<&str>) + Send + Sync + 'static,
) {
    let round = Arc::new(round);
    let notify = Arc::new(notify);
    let phase = Arc::new(Mutex::new(Phase::Waiting));
    let mut jobs = JoinSet::new();
    // 取消入口會直接丟棄 serve 的 future，也要讓等待中的畫面收到終態。
    struct FinalEvent<'a> {
        notify: &'a (dyn Fn(&str, Option<&str>) + Sync),
        state: &'static str,
    }
    impl Drop for FinalEvent<'_> {
        fn drop(&mut self) {
            (self.notify)(self.state, None);
        }
    }
    let mut outcome = FinalEvent {
        notify: &*notify,
        state: "closed",
    };
    while let Ok(left) = deadline.duration_since(SystemTime::now()) {
        tokio::select! {
            biased;
            Some(result) = jobs.join_next() => {
                if let Ok(Some(ok)) = result {
                    if ok { outcome.state = "sent"; }
                    break;
                }
            }
            _ = sleep(left.min(Duration::from_secs(1))) => {}
            accepted = accept() => {
                let Ok(mut stream) = accepted else {
                    sleep(left.min(Duration::from_millis(50))).await;
                    continue;
                };
                if jobs.len() >= 4 { continue; }
                let (round, phase, notify) = (round.clone(), phase.clone(), notify.clone());
                jobs.spawn(async move {
                    let limit = Duration::from_secs(5);
                    let until = deadline.min(SystemTime::now() + limit);
                    let mut terminal = false;
                    let mut sending = false;
                    let ok = {
                        let mut exchange = std::pin::pin!(async {
                            let mut request = [0; 47];
                            stream.read_exact(&mut request[..15]).await?;
                            if &request[..7] == b"SAYIT3V" {
                                stream.read_exact(&mut request[15..]).await?;
                            }
                            let reply = {
                                let mut state = phase.lock().await;
                                let previous = *state;
                                let left = deadline.duration_since(SystemTime::now()).unwrap_or_default();
                                let reply = round.reply(&mut state, &request, left);
                                match (previous, *state) {
                                    (Phase::Waiting, Phase::Shown(_)) => notify("pin", Some(&round.pin)),
                                    (Phase::Shown(_), Phase::Sending) => {
                                        sending = true;
                                        terminal = true;
                                        notify("sending", None);
                                    }
                                    (Phase::Shown(_), Phase::Closed) => terminal = true,
                                    _ => {}
                                }
                                reply
                            };
                            stream.write_all(&reply).await?;
                            if sending { stream.write_all(&round.ciphertext).await?; }
                            Ok::<_, io::Error>(())
                        });
                        // 睡眠跨過截止時間，醒來也不能繼續寫。
                        timeout(limit, poll_fn(|cx| {
                            if SystemTime::now() >= until { return Poll::Ready(false); }
                            exchange.as_mut().poll(cx).map(|result| result.is_ok())
                        })).await.unwrap_or(false)
                    };
                    terminal.then_some(sending && ok)
                });
            }
        }
    }
    drop(accept);
    drop(outcome);
    // 已接入的請求仍可收到 C，入口不再接受新連線。
    while jobs.join_next().await.is_some() {}
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::{
        io::{duplex, AsyncReadExt, DuplexStream},
        sync::mpsc,
    };

    #[test]
    fn only_private_ipv4_with_vpn_last() {
        // 本機列舉可能失敗或沒有區網，仍須能走 QR。
        assert!(candidates().iter().all(Ipv4Addr::is_private));
        let hosts = private_hosts(
            [
                ("utun0", "10.1.0.2"),
                ("en0", "172.16.0.1"),
                ("Tun1", "172.31.255.255"),
                ("tap", "10.0.0.1"),
                ("WG0", "192.168.1.2"),
                ("en1", "192.168.0.1"),
                ("eth0", "172.15.0.1"),
                ("eth0", "172.32.0.1"),
                ("eth0", "192.169.0.1"),
                ("eth0", "169.254.1.1"),
                ("lo0", "127.0.0.1"),
                ("eth0", "8.8.8.8"),
                ("en1", "fd00::1"),
                ("en2", "192.168.0.1"),
            ]
            .into_iter()
            .map(|(name, ip)| (name.into(), ip.parse().unwrap())),
        );
        assert_eq!(
            hosts.iter().map(ToString::to_string).collect::<Vec<_>>(),
            [
                "172.16.0.1",
                "192.168.0.1",
                "10.1.0.2",
                "172.31.255.255",
                "10.0.0.1",
                "192.168.1.2"
            ]
        );
    }

    #[tokio::test]
    async fn bind_only_selected_unless_wifi_required() {
        let a = Ipv4Addr::new(10, 0, 0, 1);
        let b = Ipv4Addr::new(10, 0, 0, 2);
        let hosts = [a, b];
        let only_b = async |ip| (ip == b).then_some((1024, ()));
        assert!(Entrance::bind(&hosts, None, false, only_b).await.is_none());
        assert_eq!(
            Entrance::bind(&hosts, None, true, only_b).await.unwrap().0,
            SocketAddrV4::new(b, 1024)
        );
        assert_eq!(
            Entrance::bind(&hosts, Some(b), false, async |_| Some((65535, ())))
                .await
                .unwrap()
                .0,
            SocketAddrV4::new(b, 65535)
        );
        assert_eq!(
            Entrance::bind(&hosts, Some(Ipv4Addr::LOCALHOST), false, async |_| Some((
                1234,
                ()
            )))
            .await
            .unwrap()
            .0,
            SocketAddrV4::new(a, 1234)
        );
        assert!(
            Entrance::bind(&hosts, None, true, async |_| Some((1023, ())))
                .await
                .is_none()
        );
        let mut attempts = vec![];
        assert!(Entrance::bind(&hosts, Some(b), true, async |ip| {
            attempts.push(ip);
            None::<(u16, ())>
        })
        .await
        .is_none());
        assert_eq!(attempts, [b, a]);
    }

    fn vector() -> serde_json::Value {
        serde_json::from_str(include_str!("../../tests/fixtures/sync-v3.json")).unwrap()
    }

    fn bytes(name: &str) -> Vec<u8> {
        super::super::sync_bundle::tests::decode(vector()[name].as_str().unwrap())
    }

    fn round() -> Round {
        Round {
            sid: "0abc0001".into(),
            pin: "0073".into(),
            key: std::array::from_fn(|i| i as u8 + 1),
            ciphertext: bytes("O")[11..].to_vec(),
        }
    }

    #[test]
    fn v3_vectors_and_deadline() {
        let mut state = Phase::Waiting;
        let r = round();
        let mut ask = |data: Vec<u8>| r.reply(&mut state, &data, Duration::from_secs(5));
        assert_eq!(ask(bytes("V")), bytes("C"));
        let mut wrong = bytes("H");
        wrong[7] ^= 1;
        assert_eq!(ask(wrong), bytes("C"));
        assert_eq!(ask(bytes("H")), bytes("P"));
        assert_eq!(&bytes("V")[15..], bytes("mac"));
        let mut bad = bytes("V");
        bad[15] ^= 1;
        assert_eq!(ask(bad.clone()), bytes("X"));
        assert_eq!(ask(bytes("H")), bytes("P"));
        assert_eq!(ask(bad), b"SAYIT3X\x01");
        assert_eq!([ask(bytes("V")), r.ciphertext.clone()].concat(), bytes("O"));
        assert_eq!(ask(bytes("V")), bytes("C"));
        assert_eq!(ask(bytes("H")), bytes("C"));
        assert_eq!(
            r.reply(&mut Phase::Shown(3), &bytes("V"), Duration::ZERO),
            bytes("C")
        );
    }

    fn start_server(
        entrance: &mut Entrance,
        id: &str,
        ttl: Duration,
    ) -> (
        mpsc::UnboundedSender<io::Result<DuplexStream>>,
        mpsc::UnboundedReceiver<String>,
    ) {
        let (incoming, rx) = mpsc::unbounded_channel();
        let rx = Arc::new(Mutex::new(rx));
        let (tx, events) = mpsc::unbounded_channel();
        let deadline = SystemTime::now() + ttl;
        entrance.start(
            id.into(),
            tokio::spawn(async move {
                serve(
                    move || {
                        let rx = rx.clone();
                        async move {
                            rx.lock()
                                .await
                                .recv()
                                .await
                                .unwrap_or_else(|| Err(io::ErrorKind::BrokenPipe.into()))
                        }
                    },
                    round(),
                    deadline,
                    move |state, _| {
                        let _ = tx.send(state.to_owned());
                    },
                )
                .await;
            }),
        );
        (incoming, events)
    }

    async fn request(
        incoming: &mpsc::UnboundedSender<io::Result<DuplexStream>>,
        data: Vec<u8>,
        capacity: usize,
    ) -> DuplexStream {
        let (mut client, server) = duplex(capacity);
        incoming.send(Ok(server)).unwrap();
        client.write_all(&data).await.unwrap();
        client
    }

    #[tokio::test]
    async fn concurrent_verification() {
        for valid in [false, true] {
            let mut entrance = Entrance::default();
            let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_secs(10));
            incoming
                .send(Err(io::ErrorKind::ConnectionAborted.into()))
                .unwrap();
            let mut p = vec![];
            request(&incoming, bytes("H"), 64)
                .await
                .read_to_end(&mut p)
                .await
                .unwrap();
            assert_eq!(&p[..7], b"SAYIT3P");
            assert_eq!(events.recv().await.unwrap(), "pin");
            let mut v = bytes("V");
            if !valid {
                v[15] ^= 1;
            }
            let mut clients = vec![];
            for _ in 0..4 {
                clients.push(request(&incoming, v.clone(), 1024).await);
            }
            let mut replies = vec![];
            for mut client in clients {
                let mut response = vec![];
                client.read_to_end(&mut response).await.unwrap();
                replies.push(response);
            }
            replies.sort();
            if valid {
                assert_eq!(replies, [bytes("C"), bytes("C"), bytes("C"), bytes("O")]);
                assert_eq!(events.recv().await.unwrap(), "sending");
                assert_eq!(events.recv().await.unwrap(), "sent");
            } else {
                assert_eq!(
                    replies,
                    [bytes("C"), bytes("C"), b"SAYIT3X\x01".to_vec(), bytes("X")]
                );
                assert_eq!(events.recv().await.unwrap(), "closed");
            }
            incoming.closed().await;
        }
    }

    #[tokio::test]
    async fn interrupted_send_never_reports_sent() {
        for mode in ["broken", "expired", "cancel", "timeout"] {
            let mut entrance = Entrance::default();
            let ttl = if mode == "expired" {
                Duration::from_millis(100)
            } else {
                Duration::from_secs(10)
            };
            let (incoming, mut events) = start_server(&mut entrance, "a", ttl);
            let mut hello = request(&incoming, bytes("H"), 64).await;
            hello.read_to_end(&mut vec![]).await.unwrap();
            assert_eq!(events.recv().await.unwrap(), "pin");
            let mut client = request(&incoming, bytes("V"), 47).await;
            assert_eq!(events.recv().await.unwrap(), "sending");
            match mode {
                "broken" => drop(client),
                "expired" => {
                    std::thread::sleep(Duration::from_millis(120));
                    let mut data = vec![];
                    client.read_to_end(&mut data).await.unwrap();
                    assert_eq!(data.len(), 47);
                }
                "cancel" => {
                    entrance.stop().await;
                }
                _ => {}
            }
            assert_eq!(events.recv().await.unwrap(), "closed");
            incoming.closed().await;
        }
    }

    #[tokio::test]
    async fn pending_request_gets_closed_after_send() {
        let mut entrance = Entrance::default();
        let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_secs(10));
        let mut pending = request(&incoming, bytes("H")[..8].to_vec(), 64).await;
        request(&incoming, bytes("H"), 64)
            .await
            .read_to_end(&mut vec![])
            .await
            .unwrap();
        assert_eq!(events.recv().await.unwrap(), "pin");
        request(&incoming, bytes("V"), 1024)
            .await
            .read_to_end(&mut vec![])
            .await
            .unwrap();
        assert_eq!(events.recv().await.unwrap(), "sending");
        assert_eq!(events.recv().await.unwrap(), "sent");
        assert!(incoming.is_closed());
        pending.write_all(&bytes("H")[8..]).await.unwrap();
        let mut reply = vec![];
        pending.read_to_end(&mut reply).await.unwrap();
        assert_eq!(reply, bytes("C"));
    }

    #[tokio::test]
    async fn four_pending_reject_fifth() {
        let mut entrance = Entrance::default();
        let (incoming, _) = start_server(&mut entrance, "a", Duration::from_secs(10));
        let mut clients = vec![];
        for _ in 0..5 {
            clients.push(request(&incoming, vec![], 64).await);
        }
        assert_eq!(
            timeout(Duration::from_millis(200), clients[4].read(&mut [0]))
                .await
                .unwrap()
                .unwrap(),
            0
        );
        entrance.stop().await;
    }
    #[tokio::test]
    async fn idle_listener_rechecks_wall_clock_without_spinning() {
        let mut polls = 0;
        serve::<DuplexStream, _>(
            || {
                polls += 1;
                std::future::pending()
            },
            round(),
            SystemTime::now() + Duration::from_millis(1250),
            |_, _| {},
        )
        .await;
        assert_eq!(polls, 2);
    }

    #[tokio::test]
    async fn persistent_accept_errors_do_not_spin() {
        let mut attempts = 0;
        serve::<DuplexStream, _>(
            || {
                attempts += 1;
                std::future::ready(Err(io::ErrorKind::ConnectionAborted.into()))
            },
            round(),
            SystemTime::now() + Duration::from_millis(120),
            |_, _| {},
        )
        .await;
        assert!((1..=3).contains(&attempts));
        // 接近截止時，重試等待不得再拖完整的 50 ms。
        timeout(
            Duration::from_millis(40),
            serve::<DuplexStream, _>(
                || std::future::ready(Err(io::ErrorKind::ConnectionAborted.into())),
                round(),
                SystemTime::now() + Duration::from_millis(5),
                |_, _| {},
            ),
        )
        .await
        .unwrap();
    }

    #[tokio::test]
    async fn replacement_late_close_and_expiry() {
        let mut entrance = Entrance::default();
        let (old, _) = start_server(&mut entrance, "old", Duration::from_secs(120));
        entrance.stop().await;
        Entrance::bind(&[Ipv4Addr::LOCALHOST], None, false, async |_| {
            assert!(old.is_closed());
            Some((1234, ()))
        })
        .await
        .unwrap();
        let (new, _) = start_server(&mut entrance, "new", Duration::from_secs(120));
        assert!(old.is_closed());
        let state = SyncLan::new(entrance);
        close(&state, "old").await;
        assert!(!new.is_closed());
        tokio::join!(
            biased;
            async {
                close(&state, "new").await;
                assert!(new.is_closed());
            },
            async {
                let stop = state.try_lock().unwrap().stop();
                stop.await;
                assert!(new.is_closed());
            },
        );
        let mut entrance = state.into_inner();
        let (timed, _) = start_server(&mut entrance, "timed", Duration::from_millis(50));
        timeout(Duration::from_secs(1), timed.closed())
            .await
            .unwrap();
    }
}
