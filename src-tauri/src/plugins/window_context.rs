/// 讀前景視窗「畫面上看得到」的文字，給 AI 整理校正專有名詞（v0.22，計畫：
/// docs/plan-screen-context-feature.md）。只在設定開啟時由前端於錄音開始呼叫。
/// macOS：AX 走訪；其他平台一律回 None。
///
/// 契約：回傳最多 MAX_CONTEXT_CHARS 字；讀不到、忙碌、前景是 SayIt 自己都回 None。
/// 結果只存在記憶體，呼叫端不得寫入歷史或日誌。
#[tauri::command(async)]
pub async fn read_window_context() -> Option<String> {
    #[cfg(target_os = "macos")]
    {
        macos::read_window_context_impl().await
    }

    #[cfg(not(target_os = "macos"))]
    {
        None
    }
}

#[cfg(any(target_os = "macos", test))]
mod walker {
    use std::time::Duration;

    pub const MAX_CONTEXT_CHARS: usize = 1200;
    /// 發新 AX 請求的預算（不是呼叫端收到回覆的期限）
    pub const READ_BUDGET: Duration = Duration::from_millis(400);
    /// 剩餘預算低於此值就不再發請求
    pub const MIN_REMAINING: Duration = Duration::from_millis(50);

    /// 一次原生 AX 查詢的結果。Missing＝元素沒有這個屬性（或值不是要的型別）；
    /// Failed＝查詢本身失敗（逾時、無法溝通），呼叫端不能把它當成「沒有」
    #[derive(Debug, PartialEq)]
    pub enum Fetch<T> {
        Value(T),
        Missing,
        Failed,
    }

    #[derive(Debug, Clone, Copy, PartialEq)]
    pub struct Rect {
        pub x: f64,
        pub y: f64,
        pub width: f64,
        pub height: f64,
    }

    impl Rect {
        /// Chrome 把畫面外元素貼在視窗底邊、高度 0（2026-12-07 探針），零寬高一律算看不到
        pub fn is_visible_within(&self, window: &Rect) -> bool {
            self.width > 0.0
                && self.height > 0.0
                && self.x < window.x + window.width
                && window.x < self.x + self.width
                && self.y < window.y + window.height
                && window.y < self.y + self.height
        }
    }

    /// AX 來源抽象：正式版包 AXUIElement，測試用會記錄呼叫的替身。
    /// 除 set_timeout 外，每個方法恰好是一次原生 AX 查詢。
    pub trait AxSource {
        type Node;
        type Range;
        /// 在「實際接收下一次查詢的元素」上設定逾時；失敗回 false
        fn set_timeout(&mut self, node: &Self::Node, remaining: Duration) -> bool;
        fn focused_window(&mut self, app: &Self::Node) -> Fetch<Self::Node>;
        /// 字串屬性；值不是字串型別回 Missing
        fn string(&mut self, node: &Self::Node, name: &'static str) -> Fetch<String>;
        fn position(&mut self, node: &Self::Node) -> Fetch<(f64, f64)>;
        fn size(&mut self, node: &Self::Node) -> Fetch<(f64, f64)>;
        fn children(&mut self, node: &Self::Node) -> Fetch<Vec<Self::Node>>;
        fn visible_range(&mut self, node: &Self::Node) -> Fetch<Self::Range>;
        fn string_for_range(&mut self, node: &Self::Node, range: &Self::Range) -> Fetch<String>;
    }

    pub trait Clock {
        fn elapsed(&self) -> Duration;
    }

    struct Walker<'a, S: AxSource, C: Clock> {
        source: &'a mut S,
        clock: &'a C,
        window: Rect,
        out: String,
        char_count: usize,
        is_stopped: bool,
    }

    impl<S: AxSource, C: Clock> Walker<'_, S, C> {
        /// 每次查詢前檢查剩餘預算、在接收元素上設逾時；不能發就回 Failed
        fn query<T>(
            &mut self,
            node: &S::Node,
            request: impl FnOnce(&mut S, &S::Node) -> Fetch<T>,
        ) -> Fetch<T> {
            let remaining = READ_BUDGET.saturating_sub(self.clock.elapsed());
            if remaining < MIN_REMAINING {
                self.is_stopped = true;
                return Fetch::Failed;
            }
            if !self.source.set_timeout(node, remaining) {
                return Fetch::Failed;
            }
            request(self.source, node)
        }

        fn frame(&mut self, node: &S::Node) -> Fetch<Rect> {
            let (x, y) = match self.query(node, |s, n| s.position(n)) {
                Fetch::Value(point) => point,
                Fetch::Missing => return Fetch::Missing,
                Fetch::Failed => return Fetch::Failed,
            };
            let (width, height) = match self.query(node, |s, n| s.size(n)) {
                Fetch::Value(size) => size,
                Fetch::Missing => return Fetch::Missing,
                Fetch::Failed => return Fetch::Failed,
            };
            Fetch::Value(Rect {
                x,
                y,
                width,
                height,
            })
        }

        fn push_text(&mut self, text: &str) {
            let text = text.trim();
            if text.is_empty() {
                return;
            }
            if !self.out.is_empty() {
                self.out.push('\n');
                self.char_count += 1;
            }
            let room = MAX_CONTEXT_CHARS.saturating_sub(self.char_count);
            let taken: String = text.chars().take(room).collect();
            self.char_count += taken.chars().count();
            self.out.push_str(&taken);
            if self.char_count >= MAX_CONTEXT_CHARS {
                self.is_stopped = true;
            }
        }

        fn walk(&mut self, node: &S::Node) {
            // 角色讀不到就無法判斷是不是文字區，整個略過
            let Fetch::Value(role) = self.query(node, |s, n| s.string(n, "AXRole")) else {
                return;
            };
            // 密碼欄是 subrole；確定是密碼欄、或無法確定（查詢失敗）都整個子樹略過、連值都不讀
            match self.query(node, |s, n| s.string(n, "AXSubrole")) {
                Fetch::Failed => return,
                Fetch::Value(subrole) if subrole == "AXSecureTextField" => return,
                _ => {}
            }
            let window = self.window;
            // 沒有座標的元素不貢獻自己的文字，子元素各自證明可見；
            // 以下任何一次查詢失敗（含逾時設定失敗）都整個略過這個元素
            let is_visible = match self.frame(node) {
                Fetch::Value(frame) if !frame.is_visible_within(&window) => return,
                Fetch::Value(_) => true,
                Fetch::Missing => false,
                Fetch::Failed => return,
            };

            if role == "AXTextArea" || role == "AXTextField" {
                if !is_visible {
                    return;
                }
                if let Fetch::Value(range) = self.query(node, |s, n| s.visible_range(n)) {
                    if let Fetch::Value(text) =
                        self.query(node, |s, n| s.string_for_range(n, &range))
                    {
                        self.push_text(&text);
                    }
                }
                // 文字區的子節點是同一份內容，不再往下走；取不到可見範圍也絕不讀整份 AXValue
                return;
            }

            let children = match self.query(node, |s, n| s.children(n)) {
                Fetch::Value(children) => children,
                Fetch::Missing => Vec::new(),
                Fetch::Failed => return,
            };
            if is_visible {
                let mut text = self.query(node, |s, n| s.string(n, "AXValue"));
                // 有子節點的連結，標題就是子節點的文字，不讀以免重複
                if text == Fetch::Missing && (role != "AXLink" || children.is_empty()) {
                    text = self.query(node, |s, n| s.string(n, "AXTitle"));
                }
                if text == Fetch::Missing && role != "AXGroup" {
                    text = self.query(node, |s, n| s.string(n, "AXDescription"));
                }
                match text {
                    Fetch::Value(text) => self.push_text(&text),
                    Fetch::Missing => {}
                    Fetch::Failed => return,
                }
            }
            for child in &children {
                if self.is_stopped {
                    return;
                }
                self.walk(child);
            }
        }
    }

    /// 從 App 元素開始：聚焦視窗 → 視窗座標 → 走訪。沒收集到任何字回 None
    pub fn collect_visible_text<S: AxSource, C: Clock>(
        source: &mut S,
        clock: &C,
        app: &S::Node,
    ) -> Option<String> {
        let mut walker = Walker {
            source,
            clock,
            window: Rect {
                x: 0.0,
                y: 0.0,
                width: 0.0,
                height: 0.0,
            },
            out: String::new(),
            char_count: 0,
            is_stopped: false,
        };
        let Fetch::Value(window) = walker.query(app, |s, n| s.focused_window(n)) else {
            return None;
        };
        let Fetch::Value(window_frame) = walker.frame(&window) else {
            return None;
        };
        walker.window = window_frame;
        walker.walk(&window);
        (!walker.out.is_empty()).then_some(walker.out)
    }
}

#[cfg(target_os = "macos")]
mod macos {
    use super::walker::{collect_visible_text, AxSource, Clock, Fetch};
    use core_foundation::array::CFArray;
    use core_foundation::base::{CFType, CFTypeRef, TCFType};
    use core_foundation::string::CFString;
    use std::ffi::c_void;
    use std::os::raw::c_int;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::{Duration, Instant};

    type AXUIElementRef = CFTypeRef;
    type AXError = c_int;
    const K_AX_ERROR_SUCCESS: AXError = 0;
    const K_AX_ERROR_ATTRIBUTE_UNSUPPORTED: AXError = -25205;
    const K_AX_ERROR_NO_VALUE: AXError = -25212;
    const K_AX_ERROR_PARAMETERIZED_ATTRIBUTE_UNSUPPORTED: AXError = -25213;
    const K_AX_VALUE_CG_POINT_TYPE: u32 = 1;
    const K_AX_VALUE_CG_SIZE_TYPE: u32 = 2;

    extern "C" {
        fn AXUIElementCreateApplication(pid: i32) -> AXUIElementRef;
        fn AXUIElementCopyAttributeValue(
            element: AXUIElementRef,
            attribute: CFTypeRef,
            value: *mut CFTypeRef,
        ) -> AXError;
        fn AXUIElementCopyParameterizedAttributeValue(
            element: AXUIElementRef,
            attribute: CFTypeRef,
            parameter: CFTypeRef,
            value: *mut CFTypeRef,
        ) -> AXError;
        fn AXUIElementSetMessagingTimeout(element: AXUIElementRef, timeout_seconds: f32)
            -> AXError;
        fn AXValueGetValue(value: CFTypeRef, value_type: u32, value_ptr: *mut c_void) -> bool;
    }

    #[repr(C)]
    #[derive(Default)]
    struct CGPoint {
        x: f64,
        y: f64,
    }

    #[repr(C)]
    #[derive(Default)]
    struct CGSize {
        width: f64,
        height: f64,
    }

    /// 同時只跑一個讀取；忙就回 None，熱鍵連按不累積執行緒
    static IN_FLIGHT: AtomicBool = AtomicBool::new(false);

    fn to_fetch(err: AXError, value: CFTypeRef) -> Fetch<CFType> {
        match err {
            K_AX_ERROR_SUCCESS if !value.is_null() => {
                Fetch::Value(unsafe { CFType::wrap_under_create_rule(value) })
            }
            K_AX_ERROR_SUCCESS
            | K_AX_ERROR_ATTRIBUTE_UNSUPPORTED
            | K_AX_ERROR_NO_VALUE
            | K_AX_ERROR_PARAMETERIZED_ATTRIBUTE_UNSUPPORTED => Fetch::Missing,
            _ => Fetch::Failed,
        }
    }

    fn copy_attribute(element: &CFType, name: &str) -> Fetch<CFType> {
        let attribute = CFString::new(name);
        let mut value: CFTypeRef = std::ptr::null();
        let err = unsafe {
            AXUIElementCopyAttributeValue(
                element.as_CFTypeRef(),
                attribute.as_CFTypeRef(),
                &mut value,
            )
        };
        to_fetch(err, value)
    }

    fn map_value<T>(fetch: Fetch<CFType>, convert: impl FnOnce(CFType) -> Option<T>) -> Fetch<T> {
        match fetch {
            Fetch::Value(value) => convert(value).map_or(Fetch::Missing, Fetch::Value),
            Fetch::Missing => Fetch::Missing,
            Fetch::Failed => Fetch::Failed,
        }
    }

    /// 只接受字串型別；數值、布林等其他型別回 None（不可直接當 CFString 解讀）
    pub(super) fn as_string(value: CFType) -> Option<String> {
        value.downcast::<CFString>().map(|s| s.to_string())
    }

    fn read_ax_value<T: Default>(value: &CFType, value_type: u32) -> Option<T> {
        let mut out = T::default();
        let ok = unsafe {
            AXValueGetValue(
                value.as_CFTypeRef(),
                value_type,
                &mut out as *mut T as *mut c_void,
            )
        };
        ok.then_some(out)
    }

    struct AxElements;

    impl AxSource for AxElements {
        type Node = CFType;
        type Range = CFType;

        fn set_timeout(&mut self, node: &CFType, remaining: Duration) -> bool {
            let err = unsafe {
                AXUIElementSetMessagingTimeout(node.as_CFTypeRef(), remaining.as_secs_f32())
            };
            err == K_AX_ERROR_SUCCESS
        }

        fn focused_window(&mut self, app: &CFType) -> Fetch<CFType> {
            copy_attribute(app, "AXFocusedWindow")
        }

        fn string(&mut self, node: &CFType, name: &'static str) -> Fetch<String> {
            map_value(copy_attribute(node, name), as_string)
        }

        fn position(&mut self, node: &CFType) -> Fetch<(f64, f64)> {
            map_value(copy_attribute(node, "AXPosition"), |value| {
                read_ax_value::<CGPoint>(&value, K_AX_VALUE_CG_POINT_TYPE).map(|p| (p.x, p.y))
            })
        }

        fn size(&mut self, node: &CFType) -> Fetch<(f64, f64)> {
            map_value(copy_attribute(node, "AXSize"), |value| {
                read_ax_value::<CGSize>(&value, K_AX_VALUE_CG_SIZE_TYPE)
                    .map(|s| (s.width, s.height))
            })
        }

        fn children(&mut self, node: &CFType) -> Fetch<Vec<CFType>> {
            map_value(copy_attribute(node, "AXChildren"), |value| {
                let array = value.downcast::<CFArray<*const c_void>>()?;
                Some(
                    array
                        .iter()
                        .filter(|item| !item.is_null())
                        .map(|item| unsafe { CFType::wrap_under_get_rule(*item as CFTypeRef) })
                        .collect(),
                )
            })
        }

        fn visible_range(&mut self, node: &CFType) -> Fetch<CFType> {
            copy_attribute(node, "AXVisibleCharacterRange")
        }

        fn string_for_range(&mut self, node: &CFType, range: &CFType) -> Fetch<String> {
            let attribute = CFString::new("AXStringForRange");
            let mut value: CFTypeRef = std::ptr::null();
            let err = unsafe {
                AXUIElementCopyParameterizedAttributeValue(
                    node.as_CFTypeRef(),
                    attribute.as_CFTypeRef(),
                    range.as_CFTypeRef(),
                    &mut value,
                )
            };
            map_value(to_fetch(err, value), as_string)
        }
    }

    struct StartedAt(Instant);

    impl Clock for StartedAt {
        fn elapsed(&self) -> Duration {
            self.0.elapsed()
        }
    }

    fn frontmost_pid() -> Option<i32> {
        use objc::runtime::Object;
        use objc::{class, msg_send};
        let pid: i32 = unsafe {
            let workspace: *mut Object = msg_send![class!(NSWorkspace), sharedWorkspace];
            let app: *mut Object = msg_send![workspace, frontmostApplication];
            if app.is_null() {
                return None;
            }
            msg_send![app, processIdentifier]
        };
        (pid > 0).then_some(pid)
    }

    pub(super) fn read_blocking() -> Option<String> {
        let clock = StartedAt(Instant::now());
        let pid = frontmost_pid()?;
        if pid as u32 == std::process::id() {
            return None;
        }
        let app = unsafe { AXUIElementCreateApplication(pid) };
        if app.is_null() {
            return None;
        }
        let app = unsafe { CFType::wrap_under_create_rule(app) };
        collect_visible_text(&mut AxElements, &clock, &app)
    }

    pub async fn read_window_context_impl() -> Option<String> {
        if IN_FLIGHT.swap(true, Ordering::AcqRel) {
            return None;
        }
        // await 會等到背景工作結束，之後才放開旗標
        let result = tauri::async_runtime::spawn_blocking(read_blocking).await;
        IN_FLIGHT.store(false, Ordering::Release);
        result.ok().flatten()
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use core_foundation::number::CFNumber;

        #[test]
        fn non_string_value_is_not_converted() {
            let number = CFNumber::from(42).as_CFType();
            assert_eq!(as_string(number), None);
            let text = CFString::new("Kafka").as_CFType();
            assert_eq!(as_string(text).as_deref(), Some("Kafka"));
        }

        #[test]
        fn ax_errors_split_into_missing_and_failed() {
            assert_eq!(
                to_fetch(K_AX_ERROR_ATTRIBUTE_UNSUPPORTED, std::ptr::null()),
                Fetch::Missing
            );
            assert_eq!(
                to_fetch(K_AX_ERROR_NO_VALUE, std::ptr::null()),
                Fetch::Missing
            );
            // kAXErrorCannotComplete（逾時、無法溝通）
            assert_eq!(to_fetch(-25204, std::ptr::null()), Fetch::Failed);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::walker::*;
    use std::cell::Cell;
    use std::rc::Rc;
    use std::time::Duration;

    const WINDOW: Rect = Rect {
        x: 0.0,
        y: 0.0,
        width: 1000.0,
        height: 800.0,
    };
    const ON_SCREEN: Rect = Rect {
        x: 10.0,
        y: 10.0,
        width: 100.0,
        height: 20.0,
    };
    /// 節點 0 是 App，節點 1 是視窗
    const APP: usize = 0;

    struct FakeNode {
        role: Fetch<&'static str>,
        subrole: Fetch<&'static str>,
        frame: Option<Rect>,
        value: Option<&'static str>,
        title: Option<&'static str>,
        description: Option<&'static str>,
        visible_text: Option<&'static str>,
        /// 可見範圍查詢本身失敗（AX 通訊錯誤）
        visible_range_fails: bool,
        children: Vec<usize>,
    }

    impl Default for FakeNode {
        fn default() -> Self {
            Self {
                role: Fetch::Value("AXStaticText"),
                subrole: Fetch::Missing,
                frame: Some(ON_SCREEN),
                value: None,
                title: None,
                description: None,
                visible_text: None,
                visible_range_fails: false,
                children: Vec::new(),
            }
        }
    }

    /// 會記錄呼叫的 AX 替身；每次查詢讓假時鐘前進 cost_ms
    struct FakeAx {
        nodes: Vec<FakeNode>,
        time_ms: Rc<Cell<u64>>,
        cost_ms: u64,
        fail_timeout_on: Option<usize>,
        /// 只讓某節點的第 n 次逾時設定失敗（0 起算）
        fail_timeout_once: Option<(usize, usize)>,
        timeout_counts: std::collections::HashMap<usize, usize>,
        /// (節點, 查詢名稱, 查詢前在該節點設定的逾時)
        calls: Vec<(usize, &'static str, Duration)>,
        last_timeout: Option<(usize, Duration)>,
    }

    struct FakeClock(Rc<Cell<u64>>);

    impl Clock for FakeClock {
        fn elapsed(&self) -> Duration {
            Duration::from_millis(self.0.get())
        }
    }

    impl FakeAx {
        /// nodes[0] 是 App（聚焦視窗＝節點 1），nodes[1] 是視窗
        fn new(window_children: Vec<usize>, mut rest: Vec<FakeNode>) -> Self {
            let mut nodes = vec![
                FakeNode::default(),
                FakeNode {
                    role: Fetch::Value("AXWindow"),
                    frame: Some(WINDOW),
                    children: window_children,
                    ..Default::default()
                },
            ];
            nodes.append(&mut rest);
            Self {
                nodes,
                time_ms: Rc::new(Cell::new(0)),
                cost_ms: 0,
                fail_timeout_on: None,
                fail_timeout_once: None,
                timeout_counts: std::collections::HashMap::new(),
                calls: Vec::new(),
                last_timeout: None,
            }
        }
        fn record(&mut self, node: usize, name: &'static str) {
            let (timeout_node, timeout) = self.last_timeout.take().expect("查詢前必須設逾時");
            assert_eq!(timeout_node, node, "逾時要設在實際接收查詢的元素上");
            self.calls.push((node, name, timeout));
            self.time_ms.set(self.time_ms.get() + self.cost_ms);
        }
        fn called(&self, node: usize, name: &str) -> bool {
            self.calls.iter().any(|(n, c, _)| *n == node && *c == name)
        }
        fn collect(&mut self) -> Option<String> {
            let clock = FakeClock(self.time_ms.clone());
            collect_visible_text(self, &clock, &APP)
        }
    }

    fn opt(value: Option<&'static str>) -> Fetch<String> {
        value.map_or(Fetch::Missing, |v| Fetch::Value(v.to_string()))
    }

    impl AxSource for FakeAx {
        type Node = usize;
        type Range = ();
        fn set_timeout(&mut self, node: &usize, remaining: Duration) -> bool {
            if self.fail_timeout_on == Some(*node) {
                return false;
            }
            let count = self.timeout_counts.entry(*node).or_insert(0);
            let index = *count;
            *count += 1;
            if self.fail_timeout_once == Some((*node, index)) {
                return false;
            }
            self.last_timeout = Some((*node, remaining));
            true
        }
        fn focused_window(&mut self, app: &usize) -> Fetch<usize> {
            self.record(*app, "focused_window");
            Fetch::Value(1)
        }
        fn string(&mut self, node: &usize, name: &'static str) -> Fetch<String> {
            self.record(*node, name);
            let n = &self.nodes[*node];
            match name {
                "AXRole" => match &n.role {
                    Fetch::Value(v) => Fetch::Value(v.to_string()),
                    Fetch::Missing => Fetch::Missing,
                    Fetch::Failed => Fetch::Failed,
                },
                "AXSubrole" => match &n.subrole {
                    Fetch::Value(v) => Fetch::Value(v.to_string()),
                    Fetch::Missing => Fetch::Missing,
                    Fetch::Failed => Fetch::Failed,
                },
                "AXValue" => opt(n.value),
                "AXTitle" => opt(n.title),
                "AXDescription" => opt(n.description),
                _ => Fetch::Missing,
            }
        }
        fn position(&mut self, node: &usize) -> Fetch<(f64, f64)> {
            self.record(*node, "position");
            self.nodes[*node]
                .frame
                .map_or(Fetch::Missing, |f| Fetch::Value((f.x, f.y)))
        }
        fn size(&mut self, node: &usize) -> Fetch<(f64, f64)> {
            self.record(*node, "size");
            self.nodes[*node]
                .frame
                .map_or(Fetch::Missing, |f| Fetch::Value((f.width, f.height)))
        }
        fn children(&mut self, node: &usize) -> Fetch<Vec<usize>> {
            self.record(*node, "children");
            Fetch::Value(self.nodes[*node].children.clone())
        }
        fn visible_range(&mut self, node: &usize) -> Fetch<()> {
            self.record(*node, "visible_range");
            if self.nodes[*node].visible_range_fails {
                Fetch::Failed
            } else if self.nodes[*node].visible_text.is_some() {
                Fetch::Value(())
            } else {
                Fetch::Missing
            }
        }
        fn string_for_range(&mut self, node: &usize, _range: &()) -> Fetch<String> {
            self.record(*node, "string_for_range");
            opt(self.nodes[*node].visible_text)
        }
    }

    fn text(value: &'static str) -> FakeNode {
        FakeNode {
            value: Some(value),
            ..Default::default()
        }
    }

    #[test]
    fn zero_height_or_outside_is_not_visible() {
        let bottom_edge = Rect {
            x: 10.0,
            y: 800.0,
            width: 100.0,
            height: 0.0,
        };
        let outside = Rect {
            x: 10.0,
            y: 2000.0,
            width: 100.0,
            height: 20.0,
        };
        assert!(ON_SCREEN.is_visible_within(&WINDOW));
        assert!(!bottom_edge.is_visible_within(&WINDOW));
        assert!(!outside.is_visible_within(&WINDOW));
    }

    #[test]
    fn zero_width_or_zero_height_inside_window_is_skipped_with_subtree() {
        for frame in [
            Rect {
                x: 10.0,
                y: 10.0,
                width: 0.0,
                height: 20.0,
            },
            Rect {
                x: 10.0,
                y: 10.0,
                width: 100.0,
                height: 0.0,
            },
        ] {
            let zero = FakeNode {
                role: Fetch::Value("AXGroup"),
                frame: Some(frame),
                value: Some("ZERO-SIZE-MARK"),
                children: vec![3],
                ..Default::default()
            };
            let mut ax = FakeAx::new(vec![2], vec![zero, text("CHILD-MARK")]);
            assert_eq!(ax.collect(), None);
            assert!(!ax.called(2, "AXValue"));
            assert!(!ax.calls.iter().any(|(n, _, _)| *n == 3));
        }
    }

    #[test]
    fn collects_visible_text_and_skips_offscreen_subtree() {
        let offscreen = FakeNode {
            role: Fetch::Value("AXGroup"),
            // 寬高皆正、整個落在視窗外（零寬高另有測試）
            frame: Some(Rect {
                x: 0.0,
                y: 820.0,
                width: 100.0,
                height: 20.0,
            }),
            children: vec![4],
            ..Default::default()
        };
        let mut ax = FakeAx::new(
            vec![2, 3],
            vec![text("RabbitMQ"), offscreen, text("OFFSCREEN-MARK")],
        );
        assert_eq!(ax.collect().as_deref(), Some("RabbitMQ"));
        assert!(!ax.calls.iter().any(|(n, _, _)| *n == 4));
    }

    #[test]
    fn node_without_frame_contributes_no_text_but_children_still_prove_themselves() {
        let frameless = FakeNode {
            role: Fetch::Value("AXGroup"),
            frame: None,
            value: Some("NO-FRAME-MARK"),
            children: vec![3],
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2], vec![frameless, text("Kafka")]);
        assert_eq!(ax.collect().as_deref(), Some("Kafka"));
        assert!(!ax.called(2, "AXValue"));
    }

    #[test]
    fn secure_text_field_subtree_is_never_read() {
        let secure = FakeNode {
            role: Fetch::Value("AXTextField"),
            subrole: Fetch::Value("AXSecureTextField"),
            value: Some("PASSWORD-MARK"),
            visible_text: Some("PASSWORD-MARK"),
            children: vec![3],
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2], vec![secure, text("CHILD-MARK")]);
        assert_eq!(ax.collect(), None);
        let reads: Vec<_> = ax
            .calls
            .iter()
            .filter(|(n, name, _)| *n == 2 && *name != "AXRole" && *name != "AXSubrole")
            .collect();
        assert!(reads.is_empty(), "{reads:?}");
        assert!(!ax.calls.iter().any(|(n, _, _)| *n == 3));
    }

    #[test]
    fn failed_role_or_subrole_query_skips_whole_subtree() {
        for (role, subrole) in [
            (Fetch::Failed, Fetch::Missing),
            (Fetch::Value("AXTextArea"), Fetch::Failed),
        ] {
            let node = FakeNode {
                role,
                subrole,
                value: Some("FULL-TEXT-MARK"),
                visible_text: Some("FULL-TEXT-MARK"),
                children: vec![3],
                ..Default::default()
            };
            let mut ax = FakeAx::new(vec![2], vec![node, text("CHILD-MARK")]);
            assert_eq!(ax.collect(), None);
            assert!(!ax.called(2, "AXValue"));
            assert!(!ax.called(2, "string_for_range"));
            assert!(!ax.calls.iter().any(|(n, _, _)| *n == 3));
        }
    }

    #[test]
    fn text_field_or_area_without_visible_range_returns_nothing_and_never_reads_full_value() {
        // 單行欄與多行區 × 範圍「不存在」與「查詢失敗」：都不得退回讀整份 AXValue
        for role in ["AXTextField", "AXTextArea"] {
            for visible_range_fails in [false, true] {
                let field = FakeNode {
                    role: Fetch::Value(role),
                    value: Some("VISIBLE OFFSCREEN-MARK"),
                    title: Some("TITLE-MARK"),
                    visible_text: None,
                    visible_range_fails,
                    ..Default::default()
                };
                let mut ax = FakeAx::new(vec![2], vec![field]);
                assert_eq!(ax.collect(), None, "{role} fails={visible_range_fails}");
                assert!(
                    !ax.called(2, "AXValue"),
                    "{role} fails={visible_range_fails}"
                );
                assert!(
                    !ax.called(2, "AXTitle"),
                    "{role} fails={visible_range_fails}"
                );
            }
        }
    }

    #[test]
    fn text_field_or_area_uses_visible_range_only() {
        for role in ["AXTextField", "AXTextArea"] {
            let field = FakeNode {
                role: Fetch::Value(role),
                value: Some("VISIBLE-MARK OFFSCREEN-MARK"),
                visible_text: Some("VISIBLE-MARK"),
                ..Default::default()
            };
            let mut ax = FakeAx::new(vec![2], vec![field]);
            assert_eq!(ax.collect().as_deref(), Some("VISIBLE-MARK"), "{role}");
            assert!(!ax.called(2, "AXValue"), "{role}");
        }
    }

    #[test]
    fn link_with_children_does_not_duplicate_title() {
        let link = FakeNode {
            role: Fetch::Value("AXLink"),
            title: Some("Terraform"),
            children: vec![3],
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2], vec![link, text("Terraform")]);
        assert_eq!(ax.collect().as_deref(), Some("Terraform"));
    }

    #[test]
    fn every_query_sets_exact_remaining_budget_on_its_receiver() {
        let mut ax = FakeAx::new(vec![2], vec![text("Kafka")]);
        ax.cost_ms = 10;
        ax.collect();
        // 第 i 次查詢前已花 i×10 ms：逾時必須恰好是剩餘預算（固定 400 ms 的實作會失敗）
        for (i, (_, _, timeout)) in ax.calls.iter().enumerate() {
            assert_eq!(*timeout, READ_BUDGET - Duration::from_millis(i as u64 * 10));
        }
        assert_eq!(ax.calls[0].1, "focused_window");
    }

    #[test]
    fn failed_timeout_setting_skips_that_element() {
        let mut ax = FakeAx::new(vec![2, 3], vec![text("SKIPPED"), text("Kafka")]);
        ax.fail_timeout_on = Some(2);
        assert_eq!(ax.collect().as_deref(), Some("Kafka"));
        assert!(!ax.calls.iter().any(|(n, _, _)| *n == 2));
    }

    #[test]
    fn group_description_is_not_read() {
        let group = FakeNode {
            role: Fetch::Value("AXGroup"),
            description: Some("GROUP-DESC-MARK"),
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2], vec![group]);
        assert_eq!(ax.collect(), None);
        assert!(!ax.called(2, "AXDescription"));
    }

    #[test]
    fn failed_frame_or_value_query_skips_element_and_subtree() {
        // 節點 2 的逾時設定順序：0 AXRole、1 AXSubrole、2 position、3 size、4 children、5 AXValue
        for failing_index in [2, 3, 5] {
            let node = FakeNode {
                role: Fetch::Value("AXGroup"),
                value: Some("SHOULD-SKIP"),
                children: vec![3],
                ..Default::default()
            };
            let mut ax = FakeAx::new(vec![2], vec![node, text("CHILD-MARK")]);
            ax.fail_timeout_once = Some((2, failing_index));
            assert_eq!(ax.collect(), None, "index {failing_index}");
            assert!(
                !ax.calls.iter().any(|(n, _, _)| *n == 3),
                "index {failing_index}"
            );
        }
    }

    #[test]
    fn text_field_without_frame_is_skipped() {
        let field = FakeNode {
            role: Fetch::Value("AXTextField"),
            frame: None,
            visible_text: Some("FIELD-MARK"),
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2], vec![field]);
        assert_eq!(ax.collect(), None);
        assert!(!ax.called(2, "visible_range"));
    }

    #[test]
    fn single_failed_timeout_after_frame_skips_rest_of_element() {
        // 節點 2 的查詢順序：AXRole、AXSubrole、position、size、children、AXValue…
        // 讓第 5 次（children 前）設定失敗：不得再讀它的值，兄弟節點照常
        let node = FakeNode {
            role: Fetch::Value("AXStaticText"),
            value: Some("SHOULD-SKIP"),
            ..Default::default()
        };
        let mut ax = FakeAx::new(vec![2, 3], vec![node, text("Kafka")]);
        ax.fail_timeout_once = Some((2, 4));
        assert_eq!(ax.collect().as_deref(), Some("Kafka"));
        assert!(!ax.called(2, "AXValue"));
    }

    #[test]
    fn stops_when_remaining_below_minimum_after_a_query() {
        let mut ax = FakeAx::new(vec![2], vec![text("Kafka")]);
        // 第一次查詢（聚焦視窗）就花掉 351 ms：剩 49 ms，不得再發任何查詢
        ax.cost_ms = 351;
        assert_eq!(ax.collect(), None);
        assert_eq!(ax.calls.len(), 1);
    }

    #[test]
    fn truncates_at_max_chars() {
        let long: &'static str = Box::leak("字".repeat(2000).into_boxed_str());
        let mut ax = FakeAx::new(vec![2, 3], vec![text(long), text("AFTER")]);
        let out = ax.collect().unwrap();
        assert_eq!(out.chars().count(), MAX_CONTEXT_CHARS);
        assert!(!ax.calls.iter().any(|(n, _, _)| *n == 3));
    }
}
