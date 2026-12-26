//! 被動查詢權限；監聽恢復只在 worker 啟用後才回報成功。
use serde::Serialize;
#[cfg(target_os = "macos")]
use tauri::Manager;
use tauri::{AppHandle, Runtime};

#[derive(Clone, Copy, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
#[allow(dead_code)] // 各平台僅產生契約中的一部分狀態。
pub enum PermissionState {
    Granted,
    Denied,
    NotDetermined,
    Restricted,
    Unknown,
    NotApplicable,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PermissionStatus {
    accessibility: PermissionState,
    input_monitoring: PermissionState,
    microphone: PermissionState,
    monitors_ready: bool,
}

#[cfg(any(target_os = "windows", test))]
fn windows_microphone(values: [Option<&str>; 2]) -> PermissionState {
    if values.contains(&Some("Deny")) {
        PermissionState::Denied
    } else {
        PermissionState::Unknown
    }
}

#[cfg(target_os = "windows")]
fn microphone_status() -> PermissionState {
    use windows::{
        core::PCWSTR,
        Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_SZ},
    };
    fn read(path: &str) -> Option<String> {
        let path: Vec<u16> = path.encode_utf16().chain(Some(0)).collect();
        let name: Vec<u16> = "Value\0".encode_utf16().collect();
        let mut data = [0u16; 256];
        let mut size = std::mem::size_of_val(&data) as u32;
        // REG_SZ 型別限制；缺值、其他型別與讀取失敗都不推論為已授權。
        let result = unsafe {
            RegGetValueW(
                HKEY_CURRENT_USER,
                PCWSTR(path.as_ptr()),
                PCWSTR(name.as_ptr()),
                RRF_RT_REG_SZ,
                None,
                Some(data.as_mut_ptr().cast()),
                Some(&mut size),
            )
        };
        if result.is_err() {
            return None;
        }
        let length = (size as usize / 2).min(data.len());
        Some(
            String::from_utf16_lossy(&data[..length])
                .trim_end_matches('\0')
                .to_owned(),
        )
    }
    let root = "Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\microphone";
    let a = read(root);
    let b = read(&format!("{root}\\NonPackaged"));
    windows_microphone([a.as_deref(), b.as_deref()])
}

#[cfg(target_os = "macos")]
fn microphone_status() -> PermissionState {
    use objc::{class, msg_send, sel, sel_impl};
    #[link(name = "AVFoundation", kind = "framework")]
    extern "C" {
        static AVMediaTypeAudio: *mut objc::runtime::Object;
    }
    let status: isize = unsafe {
        msg_send![class!(AVCaptureDevice), authorizationStatusForMediaType: AVMediaTypeAudio]
    };
    match status {
        0 => PermissionState::NotDetermined,
        1 => PermissionState::Restricted,
        2 => PermissionState::Denied,
        3 => PermissionState::Granted,
        _ => PermissionState::Unknown,
    }
}

#[tauri::command]
pub fn get_permission_status<R: Runtime>(app: AppHandle<R>) -> PermissionStatus {
    #[cfg(target_os = "macos")]
    {
        #[link(name = "ApplicationServices", kind = "framework")]
        extern "C" {
            fn CGPreflightListenEventAccess() -> bool;
        }
        extern "C" {
            fn AXIsProcessTrusted() -> bool;
        }
        let accessibility = if unsafe { AXIsProcessTrusted() } {
            PermissionState::Granted
        } else {
            PermissionState::Denied
        };
        if accessibility == PermissionState::Denied {
            app.state::<super::hotkey_listener::HotkeyListenerState>()
                .run_loop_ref
                .stop();
            app.state::<super::keyboard_monitor::KeyboardMonitorState>()
                .tap
                .stop();
        }
        let input_monitoring = if unsafe { CGPreflightListenEventAccess() } {
            PermissionState::Granted
        } else {
            PermissionState::Denied
        };
        PermissionStatus {
            accessibility,
            input_monitoring,
            microphone: microphone_status(),
            monitors_ready: app
                .state::<super::hotkey_listener::HotkeyListenerState>()
                .run_loop_ref
                .ready()
                && app
                    .state::<super::keyboard_monitor::KeyboardMonitorState>()
                    .tap
                    .ready(),
        }
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = app;
        #[cfg(target_os = "windows")]
        let microphone = microphone_status();
        #[cfg(not(target_os = "windows"))]
        let microphone = PermissionState::Unknown;
        PermissionStatus {
            accessibility: PermissionState::NotApplicable,
            input_monitoring: PermissionState::NotApplicable,
            microphone,
            monitors_ready: true,
        }
    }
}

#[tauri::command]
pub fn open_privacy_settings(pane: String) -> Result<(), String> {
    #[cfg(target_os = "macos")]
    let command = {
        let suffix = match pane.as_str() {
            "accessibility" => "Accessibility",
            "inputMonitoring" => "ListenEvent",
            "microphone" => "Microphone",
            _ => return Err("不支援的權限頁面".into()),
        };
        std::process::Command::new("open")
            .arg(format!(
                "x-apple.systempreferences:com.apple.preference.security?Privacy_{suffix}"
            ))
            .status()
    };
    #[cfg(target_os = "windows")]
    let command = {
        if pane != "microphone" {
            return Err("Windows 僅支援麥克風設定".into());
        }
        use std::os::windows::process::CommandExt;
        std::process::Command::new("cmd")
            .creation_flags(0x08000000) // CREATE_NO_WINDOW
            .args(["/C", "start", "", "ms-settings:privacy-microphone"])
            .status()
    };
    #[cfg(not(any(target_os = "macos", target_os = "windows")))]
    {
        let _ = pane;
        return Err("不支援的平台".into());
    }
    #[cfg(any(target_os = "macos", target_os = "windows"))]
    if command.map_err(|e| e.to_string())?.success() {
        Ok(())
    } else {
        Err("無法開啟系統設定".into())
    }
}

// 僅啟動路徑保留既有授權提示與叫出主視窗的事件。
#[cfg(target_os = "macos")]
pub fn start_input_monitors<R: Runtime>(app: AppHandle<R>) {
    if !super::hotkey_listener::check_accessibility_permission_command() {
        super::hotkey_listener::prompt_accessibility_permission();
    }
    let result = ensure_input_monitors(app.clone());
    use tauri::Emitter;
    report_startup_result(
        result,
        app.state::<super::hotkey_listener::HotkeyListenerState>()
            .run_loop_ref
            .ready(),
        |payload| {
            let _ = app.emit("hotkey:error", payload);
        },
    );
}

#[cfg(any(target_os = "macos", test))]
fn report_startup_result(
    result: Result<(), String>,
    hotkey_ready: bool,
    emit: impl FnOnce(serde_json::Value),
) {
    if let Err(error) = result {
        log::warn!("[permission-health] {error}");
        if !hotkey_ready {
            emit(serde_json::json!({
                "error": "accessibility_permission",
                "message": "CGEventTap creation failed. Grant Accessibility permission."
            }));
        }
    }
}

#[tauri::command(async)]
pub fn ensure_input_monitors<R: Runtime>(app: AppHandle<R>) -> Result<(), String> {
    #[cfg(target_os = "macos")]
    {
        use std::sync::Mutex;
        static RECOVERY: Mutex<()> = Mutex::new(());
        let _serial = RECOVERY.lock().map_err(|e| e.to_string())?;
        if !super::hotkey_listener::check_accessibility_permission_command() {
            return Err("輔助使用權限未開啟".into());
        }
        let hotkey = app.state::<super::hotkey_listener::HotkeyListenerState>();
        let keyboard = app.state::<super::keyboard_monitor::KeyboardMonitorState>();
        lifecycle::ensure_pair(
            &hotkey.run_loop_ref,
            &keyboard.tap,
            |ticket| {
                hotkey.prepare_tap_recovery();
                super::hotkey_listener::start_event_tap(app.clone(), hotkey.inner().clone(), ticket)
            },
            |ticket| super::keyboard_monitor::start_event_tap(&keyboard, ticket),
        )
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = app;
        Ok(())
    }
}

#[cfg(target_os = "macos")]
mod lifecycle {
    use core_foundation::runloop::CFRunLoop;
    use std::sync::{mpsc, Arc, Mutex};
    use std::time::Duration;
    struct State<H> {
        generation: u64,
        handle: Option<H>,
    }
    #[derive(Clone)]
    pub struct Slot<H>(Arc<Mutex<State<H>>>);
    impl<H> Default for Slot<H> {
        fn default() -> Self {
            Self(Arc::new(Mutex::new(State {
                generation: 0,
                handle: None,
            })))
        }
    }
    #[derive(Clone)]
    pub struct Ticket<H> {
        slot: Slot<H>,
        generation: u64,
        sender: mpsc::SyncSender<Result<(), String>>,
        #[cfg(test)]
        before_send: Option<Arc<dyn Fn() + Send + Sync>>,
    }
    impl<H: Clone> Slot<H> {
        pub fn ready(&self) -> bool {
            self.0.lock().unwrap().handle.is_some()
        }
        pub fn ensure(&self, start: impl FnOnce(Ticket<H>)) -> Result<(), String> {
            self.ensure_with_timeout(start, Duration::from_secs(2))
        }
        fn ensure_with_timeout(
            &self,
            start: impl FnOnce(Ticket<H>),
            timeout: Duration,
        ) -> Result<(), String> {
            let (sender, receiver) = mpsc::sync_channel(0);
            let generation = {
                let mut state = self.0.lock().map_err(|e| e.to_string())?;
                if state.handle.is_some() {
                    return Ok(());
                }
                state.generation += 1;
                state.generation
            };
            start(Ticket {
                slot: self.clone(),
                generation,
                sender,
                #[cfg(test)]
                before_send: None,
            });
            // 等 worker 時不持有發布鎖。
            let result = receiver
                .recv_timeout(timeout)
                .unwrap_or_else(|_| Err("按鍵監聽啟動逾時".into()));
            drop(receiver); // rendezvous worker 必先離開 send，才能取得發布鎖。
            if result.is_err() {
                let mut state = self.0.lock().map_err(|e| e.to_string())?;
                if state.generation == generation {
                    state.generation += 1;
                    state.handle = None;
                }
            }
            result
        }
    }
    pub fn ensure_pair<H: Clone>(
        hotkey: &Slot<H>,
        keyboard: &Slot<H>,
        start_hotkey: impl FnOnce(Ticket<H>),
        start_keyboard: impl FnOnce(Ticket<H>),
    ) -> Result<(), String> {
        let a = hotkey.ensure(start_hotkey);
        let b = keyboard.ensure(start_keyboard);
        a.and(b)?;
        if hotkey.ready() && keyboard.ready() {
            Ok(())
        } else {
            Err("按鍵監聽啟用後已停止".into())
        }
    }
    impl Slot<CFRunLoop> {
        pub fn stop(&self) {
            if let Ok(mut state) = self.0.lock() {
                state.generation += 1;
                if let Some(handle) = state.handle.take() {
                    handle.stop();
                }
            }
        }
    }
    impl<H> Ticket<H> {
        pub fn publish(&self, handle: H) -> bool {
            let mut state = self.slot.0.lock().unwrap();
            if state.generation != self.generation {
                return false;
            }
            #[cfg(test)]
            if let Some(hook) = &self.before_send {
                hook();
            }
            // 發布與完成回報在同一把鎖內，逾時後仍不可發布舊 handle。
            if self.sender.send(Ok(())).is_err() {
                return false;
            }
            state.handle = Some(handle);
            true
        }
        fn take_current(&self) -> Option<H> {
            let mut state = self.slot.0.lock().unwrap();
            if state.generation == self.generation {
                state.handle.take()
            } else {
                None
            }
        }
        pub fn finish(&self) {
            let _ = self.take_current();
        }
        pub fn fail(&self, message: &str) {
            let _ = self.sender.send(Err(message.into()));
        }
    }
    impl Ticket<CFRunLoop> {
        pub fn disabled(&self) {
            if let Some(run_loop) = self.take_current() {
                run_loop.stop();
            }
        }
    }
    pub type TapSlot = Slot<CFRunLoop>;
    pub type TapTicket = Ticket<CFRunLoop>;
    #[cfg(test)]
    mod tests {
        use super::*;
        fn publish_ready(ticket: &Ticket<u8>, handle: u8) {
            let ticket = ticket.clone();
            std::thread::spawn(move || {
                assert!(ticket.publish(handle));
            });
        }
        fn fail_ready(ticket: &Ticket<u8>, message: &'static str) {
            let ticket = ticket.clone();
            std::thread::spawn(move || ticket.fail(message));
        }
        #[test]
        fn revoked_permission_stops_both_slots_and_allows_rebuild() {
            let slots = [Slot::<CFRunLoop>::default(), Slot::default()];
            for slot in &slots {
                slot.ensure(|ticket| {
                    std::thread::spawn(move || {
                        ticket.publish(CFRunLoop::get_current());
                    });
                })
                .unwrap();
            }
            assert!(slots.iter().all(Slot::ready));
            for slot in &slots {
                slot.stop();
            }
            assert!(slots.iter().all(|slot| !slot.ready()));
            for slot in &slots {
                slot.ensure(|ticket| {
                    std::thread::spawn(move || {
                        ticket.publish(CFRunLoop::get_current());
                    });
                })
                .unwrap();
            }
            assert!(slots.iter().all(Slot::ready));
            for slot in &slots {
                slot.stop();
            }
        }
        #[test]
        fn failure_and_healthy_reuse() {
            let slot = Slot::<u8>::default();
            assert_eq!(
                slot.ensure(|t| fail_ready(&t, "建 tap 失敗")),
                Err("建 tap 失敗".into())
            );
            slot.ensure(|t| {
                publish_ready(&t, 1);
            })
            .unwrap();
            slot.ensure(|_| panic!("健康 tap 不重建")).unwrap();
        }
        #[test]
        fn worker_can_publish_without_waiting_for_timeout() {
            let slot = Slot::<u8>::default();
            slot.ensure(|t| {
                std::thread::spawn(move || {
                    publish_ready(&t, 2);
                });
            })
            .unwrap();
            assert!(slot.ready());
        }
        #[test]
        fn only_missing_tap_is_created() {
            for missing in [0, 1] {
                let slots = [Slot::<u8>::default(), Slot::<u8>::default()];
                slots[1 - missing]
                    .ensure(|t| {
                        publish_ready(&t, 9);
                    })
                    .unwrap();
                let mut starts = [0, 0];
                for (index, slot) in slots.iter().enumerate() {
                    slot.ensure(|t| {
                        starts[index] += 1;
                        publish_ready(&t, index as u8);
                    })
                    .unwrap();
                }
                assert_eq!(starts[missing], 1);
                assert_eq!(starts[1 - missing], 0);
            }
        }
        #[test]
        fn disabled_worker_is_not_healthy() {
            let slot = Slot::<u8>::default();
            let mut ticket = None;
            slot.ensure(|t| {
                publish_ready(&t, 1);
                ticket = Some(t);
            })
            .unwrap();
            assert_eq!(ticket.as_ref().unwrap().take_current(), Some(1));
            assert!(!slot.ready());
            slot.ensure(|t| {
                publish_ready(&t, 2);
            })
            .unwrap();
            assert_eq!(ticket.unwrap().take_current(), None);
            assert!(slot.ready());
        }
        #[test]
        fn expired_generation_cannot_publish_even_before_receiver_drops() {
            let slot = Slot::<u8>::default();
            let (sender, _receiver) = mpsc::sync_channel(0);
            let ticket = Ticket {
                slot: slot.clone(),
                generation: 0,
                sender,
                before_send: None,
            };
            slot.0.lock().unwrap().generation = 1;
            assert!(!ticket.publish(1));
            assert!(!slot.ready());
        }
        #[test]
        fn aggregate_requires_both_and_keeps_healthy_tap() {
            for missing in [0, 1] {
                let slots = [Slot::<u8>::default(), Slot::<u8>::default()];
                slots[1 - missing]
                    .ensure(|t| {
                        publish_ready(&t, 9);
                    })
                    .unwrap();
                assert_eq!(
                    ensure_pair(
                        &slots[0],
                        &slots[1],
                        |t| fail_ready(&t, "熱鍵建立失敗"),
                        |t| fail_ready(&t, "改字建立失敗")
                    ),
                    Err(if missing == 0 {
                        "熱鍵建立失敗"
                    } else {
                        "改字建立失敗"
                    }
                    .into())
                );
                assert!(slots[1 - missing].ready());
                ensure_pair(
                    &slots[0],
                    &slots[1],
                    |t| {
                        publish_ready(&t, 1);
                    },
                    |t| {
                        publish_ready(&t, 2);
                    },
                )
                .unwrap();
                assert!(slots.iter().all(Slot::ready));
            }
        }
        #[test]
        fn stopped_during_other_tap_creation_is_not_success() {
            let hotkey = Slot::<u8>::default();
            let keyboard = Slot::<u8>::default();
            let first = std::cell::RefCell::new(None);
            let result = ensure_pair(
                &hotkey,
                &keyboard,
                |t| {
                    publish_ready(&t, 1);
                    *first.borrow_mut() = Some(t);
                },
                |t| {
                    first.borrow_mut().take().unwrap().finish();
                    publish_ready(&t, 2);
                },
            );
            assert_eq!(result, Err("按鍵監聽啟用後已停止".into()));
        }
        #[test]
        fn timeout_expires_before_any_retry() {
            let slot = Slot::<u8>::default();
            let mut ticket = None;
            assert_eq!(
                slot.ensure_with_timeout(|t| ticket = Some(t), Duration::from_millis(1)),
                Err("按鍵監聽啟動逾時".into())
            );
            assert!(!ticket.unwrap().publish(1));
            assert!(!slot.ready());
        }
        #[test]
        fn disconnected_receiver_cannot_publish_before_generation_invalidation() {
            let slot = Slot::<u8>::default();
            let (sender, receiver) = mpsc::sync_channel(0);
            let ticket = Ticket {
                slot: slot.clone(),
                generation: 0,
                sender,
                before_send: None,
            };
            assert_eq!(
                receiver.recv_timeout(Duration::ZERO),
                Err(mpsc::RecvTimeoutError::Timeout)
            );
            drop(receiver);
            assert!(!ticket.publish(1));
            assert!(!slot.ready());
        }
        #[test]
        fn correction_entry_only_starts_after_missing_tap_is_recovered() {
            use crate::plugins::keyboard_monitor::start_after_ensure;
            let hotkey = Slot::<u8>::default();
            let keyboard = Slot::<u8>::default();
            hotkey
                .ensure(|t| {
                    publish_ready(&t, 1);
                })
                .unwrap();
            let started = std::cell::Cell::new(false);
            let result = start_after_ensure(
                || {
                    ensure_pair(
                        &hotkey,
                        &keyboard,
                        |_| panic!("healthy hotkey recreated"),
                        |t| fail_ready(&t, "correction failed"),
                    )
                },
                || started.set(true),
            );
            assert_eq!(result, Err("correction failed".into()));
            assert!(!started.get());
            start_after_ensure(
                || {
                    ensure_pair(
                        &hotkey,
                        &keyboard,
                        |_| panic!("healthy hotkey recreated"),
                        |t| {
                            publish_ready(&t, 2);
                        },
                    )
                },
                || {
                    assert!(hotkey.ready() && keyboard.ready());
                    started.set(true);
                },
            )
            .unwrap();
            assert!(started.get());
        }
        #[test]
        fn paused_publish_after_timeout_never_starts_worker() {
            let slot = Slot::<u8>::default();
            let (sender, receiver) = mpsc::sync_channel(0);
            let entered = Arc::new(std::sync::Barrier::new(2));
            let release = Arc::new(std::sync::Barrier::new(2));
            let enter_worker = entered.clone();
            let release_worker = release.clone();
            let ticket = Ticket {
                slot: slot.clone(),
                generation: 0,
                sender,
                before_send: Some(Arc::new(move || {
                    enter_worker.wait();
                    release_worker.wait();
                })),
            };
            let worker = std::thread::spawn(move || ticket.publish(1));
            entered.wait();
            assert_eq!(
                receiver.recv_timeout(Duration::ZERO),
                Err(mpsc::RecvTimeoutError::Timeout)
            );
            // timeout caller 尚未失效世代；先 drop receiver 才放行持有發布鎖的 worker。
            drop(receiver);
            release.wait();
            assert!(!worker.join().unwrap());
            assert!(!slot.ready());
        }
        #[test]
        fn immediate_publish_waits_for_receiver_and_does_not_deadlock() {
            let slot = Slot::<u8>::default();
            let (sender, receiver) = mpsc::sync_channel(0);
            let (done, completion) = mpsc::channel();
            let ticket = Ticket {
                slot: slot.clone(),
                generation: 0,
                sender,
                before_send: None,
            };
            let worker = std::thread::spawn(move || {
                done.send(ticket.publish(1)).unwrap();
            });
            assert_eq!(
                completion.recv_timeout(Duration::from_millis(20)),
                Err(mpsc::RecvTimeoutError::Timeout)
            );
            assert_eq!(receiver.recv_timeout(Duration::from_secs(2)), Ok(Ok(())));
            assert_eq!(completion.recv_timeout(Duration::from_secs(2)), Ok(true));
            worker.join().unwrap();
            assert!(slot.ready());
        }
        #[test]
        fn late_a_cannot_replace_or_clear_b() {
            let slot = Slot::<u8>::default();
            let mut a = None;
            assert!(slot
                .ensure_with_timeout(|t| a = Some(t), Duration::from_millis(1))
                .is_err());
            let mut b = None;
            slot.ensure(|t| {
                publish_ready(&t, 2);
                b = Some(t);
            })
            .unwrap();
            let a = a.unwrap();
            assert!(!a.publish(1));
            a.finish();
            assert_eq!(slot.0.lock().unwrap().handle, Some(2));
            b.unwrap().finish();
            assert!(!slot.ready());
        }
    }
}
#[cfg(target_os = "macos")]
pub(super) use lifecycle::{TapSlot, TapTicket};

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn startup_failure_emits_only_when_hotkey_is_missing() {
        let events = std::cell::RefCell::new(Vec::new());
        report_startup_result(Err("tap failed".into()), false, |p| {
            events.borrow_mut().push(p)
        });
        assert_eq!(
            *events.borrow(),
            vec![serde_json::json!({
                "error": "accessibility_permission",
                "message": "CGEventTap creation failed. Grant Accessibility permission."
            })]
        );
        report_startup_result(Ok(()), false, |_| panic!("成功不應送事件"));
        report_startup_result(Err("correction failed".into()), true, |_| {
            panic!("只有改字失敗不應送事件")
        });
    }
    #[test]
    fn windows_only_explicit_deny_counts() {
        for value in [None, Some("Allow"), Some(""), Some("Unexpected")] {
            assert_eq!(windows_microphone([value, None]), PermissionState::Unknown);
        }
        assert_eq!(
            windows_microphone([Some("Deny"), Some("Allow")]),
            PermissionState::Denied
        );
        assert_eq!(
            windows_microphone([None, Some("Deny")]),
            PermissionState::Denied
        );
    }
}
