//! Windows 按鍵測試：在真的 Windows 桌面上送按鍵，看 SayIt 的熱鍵外掛送出什麼事件。
//! 平常不跑，因為會真的往桌面送 Ctrl、Alt、Esc。要跑（只能在 Windows）：
//! `cargo test --lib windows_key_tests -- --ignored --test-threads=1`
//!
//! 監聽、濾記號、比對觸發鍵、送事件都是產品的程式：用 Tauri 的測試執行環境載入真的外掛。
//! 測試另外裝一個自己的鍵盤監聽，只用來確認這一條送的按鍵真的送達。
//! 失敗訊息開頭是「測試沒成立」的，代表環境建不起來或按鍵沒送達，產品對不對這次判斷不了。

use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Mutex, MutexGuard, OnceLock, PoisonError};
use std::time::{Duration, Instant};

use serde_json::{json, Value};
use tauri::test::{mock_builder, mock_context, noop_assets, MockRuntime};
use tauri::{AppHandle, Listener, Manager};
use windows::Win32::Foundation::{LPARAM, LRESULT, WPARAM};
use windows::Win32::UI::Input::KeyboardAndMouse::{
    SendInput, INPUT, INPUT_KEYBOARD, KEYBD_EVENT_FLAGS, KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP,
    VIRTUAL_KEY,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CallNextHookEx, DispatchMessageW, GetMessageW, SetWindowsHookExW, TranslateMessage,
    KBDLLHOOKSTRUCT, MSG, WH_KEYBOARD_LL, WM_KEYDOWN, WM_SYSKEYDOWN,
};

use super::clipboard_paste::SAYIT_INJECTED_EXTRA_INFO;
use super::hotkey_listener::{
    self, cancel_hotkey_recording, start_hotkey_recording, CancelKey, HotkeyListenerState,
    TriggerKey, TriggerMode,
};

const ESCAPE: u16 = 0x1B;
const F15: u16 = 0x7E;
/// Copilot 鍵送出的訊號
const F23: u16 = 0x86;
const LEFT_CTRL: u16 = 0xA2;
const RIGHT_CTRL: u16 = 0xA3;
const RIGHT_ALT: u16 = 0xA5;
/// 產品在放開 Alt 的時候送的遮罩鍵
const MENU_MASK: u16 = 0xE8;
const TAP: Duration = Duration::from_millis(50);

/// 測試自己的監聽看到的一個按鍵事件：(鍵碼, 是不是按下, 附帶的記號)
type SeenKey = (u16, bool, usize);
/// 產品送出的一個事件：(事件名, 內容的 JSON)
type ProductEvent = (&'static str, Value);

const EVENT_NAMES: [&str; 8] = [
    "hotkey:pressed",
    "hotkey:released",
    "hotkey:toggled",
    "hotkey:mode-toggle",
    "hotkey:error",
    "hotkey:recording-captured",
    "hotkey:recording-rejected",
    "escape:pressed",
];

static SEEN_KEYS: OnceLock<Sender<SeenKey>> = OnceLock::new();

unsafe extern "system" fn record_key(code: i32, w_param: WPARAM, l_param: LPARAM) -> LRESULT {
    if code >= 0 {
        let keyboard = *(l_param.0 as *const KBDLLHOOKSTRUCT);
        let message = w_param.0 as u32;
        let is_down = message == WM_KEYDOWN || message == WM_SYSKEYDOWN;
        if let Some(sender) = SEEN_KEYS.get() {
            let _ = sender.send((keyboard.vkCode as u16, is_down, keyboard.dwExtraInfo));
        }
    }
    CallNextHookEx(None, code, w_param, l_param)
}

fn send_key(key: u16, is_down: bool, extra_info: usize) -> Result<(), String> {
    let mut input: INPUT = unsafe { std::mem::zeroed() };
    input.r#type = INPUT_KEYBOARD;
    let mut flags = KEYBD_EVENT_FLAGS(0);
    // 真的鍵盤上，右邊的 Ctrl 和 Alt 都帶這個旗標
    if key == RIGHT_CTRL || key == RIGHT_ALT {
        flags |= KEYEVENTF_EXTENDEDKEY;
    }
    if !is_down {
        flags |= KEYEVENTF_KEYUP;
    }
    input.Anonymous.ki.wVk = VIRTUAL_KEY(key);
    input.Anonymous.ki.dwFlags = flags;
    input.Anonymous.ki.dwExtraInfo = extra_info;
    let sent = unsafe { SendInput(&[input], std::mem::size_of::<INPUT>() as i32) };
    if sent == 1 {
        Ok(())
    } else {
        Err(format!(
            "SendInput 回 {sent}（{}）",
            std::io::Error::last_os_error()
        ))
    }
}

/// 這一條按下、還沒放開的鍵。測試中途失敗時補放開：產品記著哪些修飾鍵還按著，卡住的鍵會拖累後面幾條
#[derive(Default)]
struct Keys(Vec<(u16, usize)>);

impl Keys {
    fn down(&mut self, key: u16, extra_info: usize) {
        if let Err(reason) = send_key(key, true, extra_info) {
            panic!("測試沒成立：送鍵失敗，{reason}");
        }
        self.0.push((key, extra_info));
    }

    fn up(&mut self, key: u16, extra_info: usize) {
        self.0.retain(|held| *held != (key, extra_info));
        if let Err(reason) = send_key(key, false, extra_info) {
            panic!("測試沒成立：送鍵失敗，{reason}");
        }
    }

    fn tap(&mut self, key: u16, extra_info: usize, hold: Duration) {
        self.down(key, extra_info);
        std::thread::sleep(hold);
        self.up(key, extra_info);
    }
}

impl Drop for Keys {
    fn drop(&mut self) {
        for (key, extra_info) in self.0.drain(..).rev() {
            let _ = send_key(key, false, extra_info);
        }
    }
}

/// 收到 `count` 個就回傳；等滿 `wait` 還不夠，就回傳已經收到的
fn collect<T>(receiver: &Receiver<T>, count: usize, wait: Duration) -> Vec<T> {
    let deadline = Instant::now() + wait;
    let mut items = Vec::new();
    while items.len() < count {
        match receiver.recv_timeout(deadline.saturating_duration_since(Instant::now())) {
            Ok(item) => items.push(item),
            Err(_) => break,
        }
    }
    items
}

/// 接產品印的記錄，用來知道產品的監聽什麼時候裝好
struct LogCapture;

static LOG_LINES: Mutex<Vec<String>> = Mutex::new(Vec::new());
static LOG_CAPTURE: LogCapture = LogCapture;

impl log::Log for LogCapture {
    fn enabled(&self, _metadata: &log::Metadata) -> bool {
        true
    }

    fn log(&self, record: &log::Record) {
        if let Ok(mut lines) = LOG_LINES.lock() {
            lines.push(record.args().to_string());
        }
    }

    fn flush(&self) {}
}

fn logged(text: &str) -> bool {
    LOG_LINES
        .lock()
        .map(|lines| lines.iter().any(|line| line.contains(text)))
        .unwrap_or(false)
}

/// 整個測試程序共用一份：產品的監聽在一個程序裡只能裝一次，第二次會讓每個按鍵被處理兩遍
struct Harness {
    app: AppHandle<MockRuntime>,
    seen_keys: Receiver<SeenKey>,
    events: Receiver<ProductEvent>,
}

static HARNESS: OnceLock<Result<Mutex<Harness>, String>> = OnceLock::new();

fn build_harness() -> Result<Mutex<Harness>, String> {
    let (seen_sender, seen_keys) = channel();
    SEEN_KEYS
        .set(seen_sender)
        .map_err(|_| "測試自己的監聽已經裝過一次")?;
    let (installed_sender, installed) = channel();
    std::thread::spawn(move || unsafe {
        match SetWindowsHookExW(WH_KEYBOARD_LL, Some(record_key), None, 0) {
            Ok(_hook) => {
                let _ = installed_sender.send(Ok(()));
                let mut message = MSG::default();
                while GetMessageW(&mut message, None, 0, 0).as_bool() {
                    let _ = TranslateMessage(&message);
                    DispatchMessageW(&message);
                }
            }
            Err(error) => {
                let _ = installed_sender.send(Err(error.to_string()));
            }
        }
    });
    match installed.recv_timeout(Duration::from_secs(5)) {
        Ok(Ok(())) => {}
        Ok(Err(error)) => return Err(format!("測試自己的監聽裝不上（{error}）")),
        Err(_) => return Err("等了 5 秒，測試自己的監聽沒有回報".into()),
    }

    log::set_logger(&LOG_CAPTURE).map_err(|_| "已經有別的記錄接收器，這組測試要單獨跑")?;
    log::set_max_level(log::LevelFilter::Info);
    let app = mock_builder()
        .plugin(hotkey_listener::init())
        .build(mock_context(noop_assets()))
        .map_err(|error| format!("測試執行環境建不起來（{error}）"))?;
    let deadline = Instant::now() + Duration::from_secs(5);
    while !logged("Windows keyboard hook installed") {
        if logged("Failed to install keyboard hook") {
            return Err("產品的監聽裝不上".into());
        }
        if Instant::now() > deadline {
            return Err("等了 5 秒，產品的監聽沒有回報裝好".into());
        }
        std::thread::sleep(Duration::from_millis(50));
    }

    let (event_sender, events) = channel();
    for name in EVENT_NAMES {
        let sender = event_sender.clone();
        app.listen(name, move |event| {
            let payload = serde_json::from_str(event.payload()).unwrap_or(Value::Null);
            let _ = sender.send((name, payload));
        });
    }
    let handle = app.handle().clone();
    // 測試程序結束前都要留著
    std::mem::forget(app);
    Ok(Mutex::new(Harness {
        app: handle,
        seen_keys,
        events,
    }))
}

/// 每一條的開頭：拿到共用的那一份（一次只給一條用），把產品設成這一條要的樣子，清掉前一條留下的東西
fn set_up(trigger: TriggerKey, cancel_key: CancelKey) -> MutexGuard<'static, Harness> {
    let harness = match HARNESS.get_or_init(build_harness) {
        Ok(harness) => harness.lock().unwrap_or_else(PoisonError::into_inner),
        Err(reason) => panic!("測試沒成立：{reason}"),
    };
    // 前一條若在錄自訂鍵的中途失敗，產品還停在錄鍵模式；改設定不會取消它
    cancel_hotkey_recording(harness.app.state());
    harness.app.state::<HotkeyListenerState>().update_config(
        trigger,
        TriggerMode::Hold,
        cancel_key,
    );
    while harness.seen_keys.try_recv().is_ok() {}
    while harness.events.try_recv().is_ok() {}
    harness
}

impl Harness {
    /// 產品在這一步送出的事件：等到 `expected` 個，再多等一下看有沒有多的
    fn product_events(&self, expected: usize) -> Vec<ProductEvent> {
        let mut events = collect(&self.events, expected, Duration::from_secs(2));
        events.extend(collect(
            &self.events,
            usize::MAX,
            Duration::from_millis(300),
        ));
        events
    }

    /// 這一條送的按鍵有沒有照樣送達。沒有就是測試沒成立，不算產品的問題。
    /// 回傳收到的全部按鍵，產品自己送的（遮罩鍵）也在裡面
    fn expect_arrived(&self, sent: &[SeenKey]) -> Vec<SeenKey> {
        // 產品自己送的鍵不知道有幾個，所以等固定的時間，不等個數
        let seen = collect(&self.seen_keys, usize::MAX, Duration::from_millis(500));
        println!("測試自己的監聽收到 {} 個按鍵事件：", seen.len());
        for (key, is_down, extra_info) in &seen {
            println!(
                "  鍵碼 0x{key:02X} {} 記號 0x{extra_info:X}",
                if *is_down { "按下" } else { "放開" }
            );
        }
        let own: Vec<SeenKey> = seen
            .iter()
            .filter(|key| key.0 != MENU_MASK)
            .copied()
            .collect();
        if own != sent {
            panic!("測試沒成立：送出的按鍵沒有照樣送達。送出 {sent:?}，收到 {own:?}");
        }
        seen
    }

    fn start_recording(&self) {
        if let Err(reason) = start_hotkey_recording(self.app.state(), false) {
            panic!("測試沒成立：產品不肯開始錄自訂鍵（{reason}）");
        }
    }
}

fn names(events: &[ProductEvent]) -> Vec<&'static str> {
    events.iter().map(|(name, _)| *name).collect()
}

fn mask_keys(seen: &[SeenKey]) -> Vec<SeenKey> {
    seen.iter()
        .filter(|key| key.0 == MENU_MASK)
        .copied()
        .collect()
}

/// v0.12.0 出過的問題：左 Ctrl 當觸發鍵時，按著它錄音，SayIt 自己送的 Ctrl 按下、放開被當成使用者放開了觸發鍵，
/// 每次錄音都被立刻停掉
#[test]
#[ignore = "會真的往桌面送按鍵"]
fn trigger_key_from_outside_fires_and_own_injected_keys_are_ignored() {
    let harness = set_up(TriggerKey::Control, CancelKey::default());
    let mut keys = Keys::default();

    keys.down(LEFT_CTRL, 0);
    let on_press = harness.product_events(1);
    keys.tap(LEFT_CTRL, SAYIT_INJECTED_EXTRA_INFO, TAP);
    let from_own = harness.product_events(0);
    keys.up(LEFT_CTRL, 0);
    let on_release = harness.product_events(1);

    harness.expect_arrived(&[
        (LEFT_CTRL, true, 0),
        (LEFT_CTRL, true, SAYIT_INJECTED_EXTRA_INFO),
        (LEFT_CTRL, false, SAYIT_INJECTED_EXTRA_INFO),
        (LEFT_CTRL, false, 0),
    ]);
    assert_eq!(
        names(&on_press),
        ["hotkey:pressed"],
        "外面送來的觸發鍵：按下左 Ctrl 應該開始"
    );
    assert_eq!(
        names(&from_own),
        Vec::<&str>::new(),
        "自家送的按鍵：帶 SayIt 記號的左 Ctrl 應該被忽略，按著觸發鍵時不能因此停止"
    );
    assert_eq!(
        names(&on_release),
        ["hotkey:released"],
        "外面送來的觸發鍵：放開左 Ctrl 應該停止"
    );
}

/// #70：單獨按右 Alt 當觸發鍵，放開後 Windows 會打開選單列，接下來貼上的 Ctrl+V 被選單吃掉。
/// 產品在放開的時候送一顆遮罩鍵，Windows 就不會當成「單獨按了 Alt」。規則寫明不能改成按下時送
#[test]
#[ignore = "會真的往桌面送按鍵"]
fn right_alt_trigger_sends_menu_mask_key_on_release() {
    let harness = set_up(TriggerKey::RightAlt, CancelKey::default());
    let mut keys = Keys::default();

    keys.down(RIGHT_ALT, 0);
    let on_press = harness.product_events(1);
    let seen_on_press = harness.expect_arrived(&[(RIGHT_ALT, true, 0)]);
    keys.up(RIGHT_ALT, 0);
    let on_release = harness.product_events(1);
    let seen_on_release = harness.expect_arrived(&[(RIGHT_ALT, false, 0)]);

    assert_eq!(
        names(&on_press),
        ["hotkey:pressed"],
        "右 Alt 當觸發鍵：按下應該開始"
    );
    assert_eq!(
        names(&on_release),
        ["hotkey:released"],
        "右 Alt 當觸發鍵：放開應該停止"
    );
    assert_eq!(
        mask_keys(&seen_on_press),
        [],
        "遮罩鍵：不能在按下右 Alt 的時候就送"
    );
    assert_eq!(
        mask_keys(&seen_on_release),
        [
            (MENU_MASK, true, SAYIT_INJECTED_EXTRA_INFO),
            (MENU_MASK, false, SAYIT_INJECTED_EXTRA_INFO),
        ],
        "遮罩鍵：放開右 Alt 時應該送一次按下、一次放開，都帶 SayIt 記號"
    );
}

/// 硬規則：Copilot 鍵的訊號一律放行，不能被收成自訂快捷鍵，否則會干擾 Windows 的 Copilot
#[test]
#[ignore = "會真的往桌面送按鍵"]
fn copilot_key_is_never_captured_as_a_custom_hotkey() {
    let harness = set_up(TriggerKey::RightAlt, CancelKey::default());
    let mut keys = Keys::default();

    harness.start_recording();
    keys.tap(F23, 0, TAP);
    let from_copilot = harness.product_events(0);
    keys.tap(F15, 0, TAP);
    let from_f15 = harness.product_events(1);

    harness.expect_arrived(&[
        (F23, true, 0),
        (F23, false, 0),
        (F15, true, 0),
        (F15, false, 0),
    ]);
    assert_eq!(
        from_copilot,
        [],
        "Copilot 鍵：錄自訂鍵時按它，產品不該有反應"
    );
    assert_eq!(
        from_f15,
        [(
            "hotkey:recording-captured",
            json!({ "keycode": F15, "modifiers": [], "chordKeycodes": [] })
        )],
        "Copilot 鍵之後按 F15：應該收到 F15"
    );
}

/// #30：錄自訂鍵時，收到的修飾鍵跟實際按著的不一樣
#[test]
#[ignore = "會真的往桌面送按鍵"]
fn recording_a_custom_hotkey_captures_the_held_modifier() {
    let harness = set_up(TriggerKey::RightAlt, CancelKey::default());
    let mut keys = Keys::default();

    harness.start_recording();
    keys.down(LEFT_CTRL, 0);
    std::thread::sleep(TAP);
    keys.tap(F15, 0, TAP);
    keys.up(LEFT_CTRL, 0);
    let events = harness.product_events(1);

    harness.expect_arrived(&[
        (LEFT_CTRL, true, 0),
        (F15, true, 0),
        (F15, false, 0),
        (LEFT_CTRL, false, 0),
    ]);
    assert_eq!(
        events,
        [(
            "hotkey:recording-captured",
            json!({ "keycode": F15, "modifiers": ["control"], "chordKeycodes": [] })
        )],
        "錄自訂鍵的組合：按著左 Ctrl 再按 F15，應該收到 Ctrl 加 F15"
    );
}

/// 取消錄音的按鍵：預設 Esc，也可以改成單獨一個修飾鍵（按下就取消）
#[test]
#[ignore = "會真的往桌面送按鍵"]
fn cancel_key_fires_for_escape_and_for_a_lone_modifier() {
    let harness = set_up(TriggerKey::RightAlt, CancelKey::default());
    let mut keys = Keys::default();
    keys.tap(ESCAPE, 0, TAP);
    let from_escape = harness.product_events(1);
    harness.expect_arrived(&[(ESCAPE, true, 0), (ESCAPE, false, 0)]);
    assert_eq!(
        names(&from_escape),
        ["escape:pressed"],
        "取消鍵：預設按 Esc 應該送出一次取消"
    );
    drop(harness);

    let lone_right_ctrl = serde_json::from_value(json!({ "keycode": RIGHT_CTRL, "modifiers": [] }))
        .expect("測試沒成立：建不出取消鍵的設定");
    let harness = set_up(TriggerKey::RightAlt, lone_right_ctrl);
    keys.tap(RIGHT_CTRL, 0, TAP);
    let from_right_ctrl = harness.product_events(1);
    harness.expect_arrived(&[(RIGHT_CTRL, true, 0), (RIGHT_CTRL, false, 0)]);
    assert_eq!(
        names(&from_right_ctrl),
        ["escape:pressed"],
        "取消鍵：改成單獨的右 Ctrl 之後，按它應該送出一次取消"
    );
}
