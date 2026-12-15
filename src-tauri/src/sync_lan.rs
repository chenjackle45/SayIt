//! 每輪只開一個入口。只寫密文，不讀請求、不等手機回執。
use std::{
    future::{poll_fn, Future},
    io,
    net::{IpAddr, Ipv4Addr, SocketAddrV4},
    sync::Arc,
    task::Poll,
    time::{Duration, SystemTime},
};
use tokio::{
    io::{AsyncWrite, AsyncWriteExt},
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

fn has_capacity(writes: &mut JoinSet<bool>, sent: &impl Fn()) -> bool {
    // accept 和寫入完成可能同時就緒，先歸還名額再判斷上限。
    while let Some(result) = writes.try_join_next() {
        if matches!(result, Ok(true)) {
            sent();
        }
    }
    writes.len() < 4
}

pub async fn serve<W: AsyncWrite + Unpin + Send + 'static, F: Future<Output = io::Result<W>>>(
    mut accept: impl FnMut() -> F,
    ciphertext: Vec<u8>,
    deadline: SystemTime,
    sent: impl Fn(),
) {
    let bytes = Arc::new(ciphertext);
    let mut writes = JoinSet::new();
    // 睡眠可能暫停單調時鐘，醒來後也要用絕對截止時間判斷。
    while let Ok(left) = deadline.duration_since(SystemTime::now()) {
        tokio::select! {
            _ = sleep(left.min(Duration::from_secs(1))) => {}
            Some(result) = writes.join_next() => {
                if matches!(result, Ok(true)) {
                    sent();
                }
            }
            accepted = accept() => {
                let Ok(mut stream) = accepted else {
                    // 排隊中的手機可能先中斷，保留入口供同一輪重試。
                    sleep(left.min(Duration::from_millis(50))).await;
                    continue;
                };
                if !has_capacity(&mut writes, &sent) {
                    continue;
                }
                let bytes = Arc::clone(&bytes);
                writes.spawn(async move {
                    let limit = Duration::from_secs(5);
                    let until = deadline.min(SystemTime::now() + limit);
                    let mut write = std::pin::pin!(async {
                        stream.write_u32(bytes.len() as u32).await?;
                        stream.write_all(&bytes).await
                    });
                    // timeout 醒來會先 poll 寫入；睡眠跨過截止時不能再送下一段。
                    timeout(limit, poll_fn(|cx| {
                        if SystemTime::now() >= until {
                            return Poll::Ready(false);
                        }
                        write.as_mut().poll(cx).map(|result| result.is_ok())
                    })).await.unwrap_or(false)
                });
            }
        }
    }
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

    fn start_server(
        entrance: &mut Entrance,
        id: &str,
        ttl: Duration,
    ) -> (
        mpsc::UnboundedSender<io::Result<DuplexStream>>,
        mpsc::UnboundedReceiver<()>,
    ) {
        let (incoming, rx) = mpsc::unbounded_channel();
        let rx = Mutex::new(rx);
        let (tx, events) = mpsc::unbounded_channel();
        let deadline = SystemTime::now() + ttl;
        entrance.start(
            id.into(),
            tokio::spawn(async move {
                serve(
                    || async {
                        rx.lock()
                            .await
                            .recv()
                            .await
                            .unwrap_or_else(|| Err(io::ErrorKind::BrokenPipe.into()))
                    },
                    vec![13; 701],
                    deadline,
                    || {
                        let _ = tx.send(());
                    },
                )
                .await;
            }),
        );
        (incoming, events)
    }

    #[tokio::test]
    async fn completed_writes_free_slots_before_admission() {
        let mut writes = JoinSet::new();
        for _ in 0..2 {
            writes.spawn(std::future::pending());
        }
        let failed = writes.spawn(async { false });
        let sent = writes.spawn(async { true });
        while !sent.is_finished() || !failed.is_finished() {
            tokio::task::yield_now().await;
        }
        let events = std::cell::Cell::new(0);
        assert!(has_capacity(&mut writes, &|| events.set(events.get() + 1)));
        assert_eq!(writes.len(), 2);
        assert_eq!(events.get(), 1);
    }

    #[tokio::test]
    async fn four_pending_writes_reject_fifth_then_allow_retries() {
        let mut entrance = Entrance::default();
        let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_secs(10));
        let mut clients = vec![];
        for _ in 0..4 {
            let (mut client, writer) = duplex(4);
            incoming.send(Ok(writer)).unwrap();
            assert_eq!(client.read_u32().await.unwrap(), 701);
            clients.push(client);
        }
        let (mut fifth, writer) = duplex(1024);
        incoming.send(Ok(writer)).unwrap();
        assert_eq!(fifth.read(&mut [0]).await.unwrap(), 0);
        assert!(events.try_recv().is_err());
        for mut client in clients {
            let mut body = vec![];
            client.read_to_end(&mut body).await.unwrap();
            assert_eq!(body, [13; 701]);
            assert_eq!(events.recv().await, Some(()));
        }
        for _ in 0..6 {
            let (mut client, writer) = duplex(32);
            incoming.send(Ok(writer)).unwrap();
            let mut bytes = vec![];
            client.read_to_end(&mut bytes).await.unwrap();
            assert_eq!(&bytes[..4], &701u32.to_be_bytes());
            assert_eq!(&bytes[4..], &[13; 701]);
            assert_eq!(events.recv().await, Some(()));
            assert!(events.try_recv().is_err());
        }
        entrance.stop().await;
    }

    #[tokio::test]
    async fn interrupted_accept_allows_same_session_retry() {
        let mut entrance = Entrance::default();
        let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_secs(1));
        incoming
            .send(Err(io::ErrorKind::ConnectionAborted.into()))
            .unwrap();
        let (mut client, writer) = duplex(1024);
        incoming.send(Ok(writer)).unwrap();
        assert_eq!(events.recv().await, Some(()));
        assert_eq!(client.read_u32().await.unwrap(), 701);
        let mut bytes = vec![];
        client.read_to_end(&mut bytes).await.unwrap();
        assert_eq!(bytes, [13; 701]);
        entrance.stop().await;
    }

    #[tokio::test]
    async fn writer_cannot_resume_past_session_deadline() {
        let mut entrance = Entrance::default();
        let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_millis(100));
        let (mut client, writer) = duplex(4);
        incoming.send(Ok(writer)).unwrap();
        assert_eq!(client.read_u32().await.unwrap(), 701);
        // 阻塞單執行緒 runtime 模擬睡眠，讓已可寫的工作先於計時器醒來。
        std::thread::sleep(Duration::from_millis(120));
        assert_eq!(client.read(&mut [0]).await.unwrap(), 0);
        assert_eq!(events.recv().await, None);
    }

    #[tokio::test]
    async fn idle_listener_rechecks_wall_clock_without_spinning() {
        let mut polls = 0;
        serve::<DuplexStream, _>(
            || {
                polls += 1;
                std::future::pending()
            },
            vec![],
            SystemTime::now() + Duration::from_millis(1250),
            || {},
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
            vec![],
            SystemTime::now() + Duration::from_millis(120),
            || {},
        )
        .await;
        assert!((1..=3).contains(&attempts));
        // 接近截止時，重試等待不得再拖完整的 50 ms。
        timeout(
            Duration::from_millis(40),
            serve::<DuplexStream, _>(
                || std::future::ready(Err(io::ErrorKind::ConnectionAborted.into())),
                vec![],
                SystemTime::now() + Duration::from_millis(5),
                || {},
            ),
        )
        .await
        .unwrap();
    }

    #[tokio::test]
    async fn stalled_write_times_out_without_event() {
        let mut entrance = Entrance::default();
        let (incoming, mut events) = start_server(&mut entrance, "a", Duration::from_secs(10));
        let mut clients = vec![];
        for _ in 0..4 {
            let (mut client, writer) = duplex(4);
            incoming.send(Ok(writer)).unwrap();
            assert_eq!(client.read_u32().await.unwrap(), 701);
            clients.push(client);
        }
        sleep(Duration::from_millis(5100)).await;
        assert!(matches!(
            events.try_recv(),
            Err(mpsc::error::TryRecvError::Empty)
        ));
        // 四個手機都還沒再讀，槽位也必須已經釋放。
        let (mut next, writer) = duplex(1024);
        incoming.send(Ok(writer)).unwrap();
        assert_eq!(next.read_u32().await.unwrap(), 701);
        for mut client in clients {
            assert_eq!(client.read(&mut [0; 4]).await.unwrap(), 4);
            assert_eq!(client.read(&mut [0]).await.unwrap(), 0);
        }
        entrance.stop().await;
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
