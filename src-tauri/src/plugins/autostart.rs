//! 跨平台開機自動啟動控制：
//! - macOS 13+（正式 `.app` 打包）：使用原生 `SMAppService.mainApp`，讓項目直接以 `SayIt.app`
//!   顯示於「系統設定 → 一般 → 登入項目與延伸功能 → 在登入時打開」，而非以開發者名稱藏在
//!   「App 背景活動」底下；並於確認舊版 `~/Library/LaunchAgents/SayIt.plist` 獲准後遷移。
//! - macOS < 13、非 `.app` 開發模式（`pnpm tauri dev`）、Windows／Linux：沿用 `tauri-plugin-autostart`。

#[cfg(any(target_os = "macos", test))]
use std::path::Path;
use tauri::{AppHandle, Runtime};
use tauri_plugin_autostart::ManagerExt;

#[cfg(any(target_os = "macos", test))]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SmAppServiceStatus {
    NotRegistered,
    Enabled,
    RequiresApproval,
    NotFound,
}

#[cfg(any(target_os = "macos", test))]
impl SmAppServiceStatus {
    fn from_raw(raw: isize) -> Self {
        match raw {
            0 => Self::NotRegistered,
            1 => Self::Enabled,
            2 => Self::RequiresApproval,
            _ => Self::NotFound,
        }
    }
}

#[cfg(any(target_os = "macos", test))]
trait AutoStartOps {
    fn sm_status(&self) -> Result<SmAppServiceStatus, String>;
    fn sm_register(&self) -> Result<(), String>;
    fn sm_unregister(&self) -> Result<(), String>;
    fn legacy_status(&self) -> Result<Option<SmAppServiceStatus>, String>;
    fn migration_handled(&self) -> Result<bool, String>;
    fn mark_migration_handled(&self) -> Result<(), String>;
    fn legacy_disable(&self) -> Result<(), String>;
}

/// 判斷執行檔是否位於 macOS `.app` bundle 內（`.../Foo.app/Contents/MacOS/<bin>`）。
/// `SMAppService.mainApp` 僅支援 `.app` bundle；`pnpm tauri dev` 的裸執行檔需回退到舊機制。
#[cfg(any(target_os = "macos", test))]
fn is_bundled_macos_app(exe_path: &Path) -> bool {
    let macos_dir = match exe_path.parent() {
        Some(p) if p.file_name().and_then(|n| n.to_str()) == Some("MacOS") => p,
        _ => return false,
    };
    let contents_dir = match macos_dir.parent() {
        Some(p) if p.file_name().and_then(|n| n.to_str()) == Some("Contents") => p,
        _ => return false,
    };
    contents_dir
        .parent()
        .and_then(|p| p.extension())
        .and_then(|ext| ext.to_str())
        == Some("app")
}

/// 只有舊服務確實獲准時才遷移。首次安裝的預設開啟也不能蓋過系統停用。
#[cfg(any(target_os = "macos", test))]
fn get_enabled_with_migration(
    ops: &impl AutoStartOps,
    initialize: bool,
) -> Result<bool, serde_json::Value> {
    use SmAppServiceStatus::*;
    let status = ops.sm_status()?;
    if status == NotRegistered {
        match ops.legacy_status()? {
            // 刪除失敗時舊服務仍有效，讓使用者能重試關閉。
            Some(Enabled) if ops.migration_handled()? => return Ok(true),
            Some(NotFound) => return ensure_enabled(ops, NotFound),
            Some(RequiresApproval | NotRegistered) => return Ok(false),
            None if !initialize => return Ok(false),
            Some(Enabled) | None => {}
        }
    }
    ensure_enabled(ops, status)
}

#[cfg(any(target_os = "macos", test))]
fn ensure_enabled(
    ops: &impl AutoStartOps,
    mut status: SmAppServiceStatus,
) -> Result<bool, serde_json::Value> {
    use SmAppServiceStatus::*;
    if status == NotRegistered {
        // 即使註冊被拒，系統也可能已轉為待核准。
        let registration = ops.sm_register();
        status = ops.sm_status()?;
        if let Err(err) = registration {
            log::warn!("[autostart] 登入項目註冊失敗：{err}");
            if status == Enabled {
                return Err(err.into());
            }
        }
    }
    let code = match status {
        Enabled => {
            if let Err(err) = remove_legacy_plist(ops) {
                log::warn!("[autostart] 新登入項目已啟用，舊檔清理失敗：{err}");
            }
            return Ok(true);
        }
        RequiresApproval => "requiresApproval",
        NotFound => "notFound",
        NotRegistered => "notRegistered",
    };
    let legacy_enabled = ops.legacy_status()? == Some(Enabled);
    Err(serde_json::json!({ "code": code, "legacyEnabled": legacy_enabled }))
}

#[cfg(any(target_os = "macos", test))]
fn remove_legacy_plist(ops: &impl AutoStartOps) -> Result<(), String> {
    if ops.legacy_status()?.is_some() {
        // 只在確認新服務啟用或明確關閉時記錄，避免刪除失敗的殘檔觸發遷移。
        ops.mark_migration_handled()?;
        ops.legacy_disable()?;
    }
    Ok(())
}

#[cfg(any(target_os = "macos", test))]
fn set_enabled_with_sm(ops: &impl AutoStartOps, enabled: bool) -> Result<(), serde_json::Value> {
    use SmAppServiceStatus::*;
    let status = ops.sm_status()?;
    if enabled {
        ensure_enabled(ops, status)?;
    } else {
        remove_legacy_plist(ops)?;
        if matches!(status, Enabled | RequiresApproval) {
            ops.sm_unregister()?;
        }
    }
    Ok(())
}

#[cfg(target_os = "macos")]
mod macos_sm {
    use super::{is_bundled_macos_app, AutoStartOps, SmAppServiceStatus};
    use objc::rc::{autoreleasepool, StrongPtr};
    use objc::runtime::{Class, Object, BOOL, NO};
    use std::ffi::CStr;
    use std::os::raw::c_char;
    use std::sync::Once;
    use tauri::{AppHandle, Manager, Runtime};
    use tauri_plugin_store::StoreExt;

    const MIGRATION_KEY: &str = "hasHandledLegacyAutoStart";

    pub fn save_flag<R: Runtime>(app: &AppHandle<R>, key: &str) -> Result<(), String> {
        let store = app.store("settings.json").map_err(|err| err.to_string())?;
        store.set(key, true);
        store.save().map_err(|err| err.to_string())
    }

    // 接管 init 回傳的 +1，離開作用域時 release。
    unsafe fn ns_string(bytes: &[u8]) -> StrongPtr {
        let allocated: *mut Object = msg_send![class!(NSString), alloc];
        StrongPtr::new(
            msg_send![allocated, initWithBytes: bytes.as_ptr() length: bytes.len() encoding: 4_usize],
        )
    }

    fn sm_app_service_class() -> Option<&'static Class> {
        static LOAD_FRAMEWORK: Once = Once::new();
        LOAD_FRAMEWORK.call_once(|| {
            autoreleasepool(|| unsafe {
                const FRAMEWORK_PATH: &str =
                    "/System/Library/Frameworks/ServiceManagement.framework";
                let ns_path = ns_string(FRAMEWORK_PATH.as_bytes());
                if !ns_path.is_null() {
                    let bundle: *mut Object = msg_send![class!(NSBundle), bundleWithPath: *ns_path];
                    if !bundle.is_null() {
                        let _: BOOL = msg_send![bundle, load];
                    }
                }
            });
        });
        Class::get("SMAppService")
    }

    pub fn is_supported() -> bool {
        let bundled = std::env::current_exe()
            .map(|p| is_bundled_macos_app(&p))
            .unwrap_or(false);
        bundled && sm_app_service_class().is_some()
    }

    fn main_app_service() -> Result<*mut Object, String> {
        let cls = sm_app_service_class()
            .ok_or_else(|| "SMAppService is unavailable on this macOS version".to_string())?;
        let service: *mut Object = unsafe { msg_send![cls, mainAppService] };
        if service.is_null() {
            return Err("SMAppService.mainAppService returned nil".to_string());
        }
        Ok(service)
    }

    unsafe fn ns_error_description(error: *mut Object, fallback: &str) -> String {
        if error.is_null() {
            return fallback.to_string();
        }
        let desc: *mut Object = msg_send![error, localizedDescription];
        if desc.is_null() {
            return fallback.to_string();
        }
        let utf8: *const c_char = msg_send![desc, UTF8String];
        if utf8.is_null() {
            return fallback.to_string();
        }
        CStr::from_ptr(utf8).to_string_lossy().into_owned()
    }

    pub struct MacosAutoStartOps<'a, R: Runtime> {
        app: &'a AppHandle<R>,
        plist: std::path::PathBuf,
    }

    impl<'a, R: Runtime> MacosAutoStartOps<'a, R> {
        pub fn new(app: &'a AppHandle<R>) -> Result<Self, String> {
            let plist = app
                .path()
                .home_dir()
                .map_err(|err| err.to_string())?
                .join("Library/LaunchAgents/SayIt.plist");
            Ok(Self { app, plist })
        }
    }

    impl<R: Runtime> AutoStartOps for MacosAutoStartOps<'_, R> {
        fn sm_status(&self) -> Result<SmAppServiceStatus, String> {
            autoreleasepool(|| {
                let service = main_app_service()?;
                let raw: isize = unsafe { msg_send![service, status] };
                Ok(SmAppServiceStatus::from_raw(raw))
            })
        }

        fn sm_register(&self) -> Result<(), String> {
            autoreleasepool(|| {
                let service = main_app_service()?;
                let mut error: *mut Object = std::ptr::null_mut();
                let ok: BOOL = unsafe { msg_send![service, registerAndReturnError: &mut error] };
                if ok != NO {
                    Ok(())
                } else {
                    Err(unsafe {
                        ns_error_description(error, "Failed to register SMAppService.mainApp")
                    })
                }
            })
        }

        fn sm_unregister(&self) -> Result<(), String> {
            autoreleasepool(|| {
                let service = main_app_service()?;
                let mut error: *mut Object = std::ptr::null_mut();
                let ok: BOOL = unsafe { msg_send![service, unregisterAndReturnError: &mut error] };
                if ok != NO {
                    Ok(())
                } else {
                    Err(unsafe {
                        ns_error_description(error, "Failed to unregister SMAppService.mainApp")
                    })
                }
            })
        }

        fn legacy_status(&self) -> Result<Option<SmAppServiceStatus>, String> {
            if !self.plist.try_exists().map_err(|err| err.to_string())? {
                return Ok(None);
            }
            autoreleasepool(|| unsafe {
                let cls = sm_app_service_class().ok_or("SMAppService unavailable")?;
                let path = ns_string(self.plist.as_os_str().as_encoded_bytes());
                let url: *mut Object = msg_send![class!(NSURL), fileURLWithPath: *path];
                // Swift 的 statusForLegacyPlist(at:) 在 Objective-C 使用 statusForLegacyURL:。
                let raw: isize = msg_send![cls, statusForLegacyURL: url];
                Ok(Some(SmAppServiceStatus::from_raw(raw)))
            })
        }

        fn migration_handled(&self) -> Result<bool, String> {
            let store = self
                .app
                .store("settings.json")
                .map_err(|err| err.to_string())?;
            Ok(store.has(MIGRATION_KEY))
        }

        fn mark_migration_handled(&self) -> Result<(), String> {
            save_flag(self.app, MIGRATION_KEY)
        }

        fn legacy_disable(&self) -> Result<(), String> {
            std::fs::remove_file(&self.plist).map_err(|err| err.to_string())
        }
    }

    #[cfg(test)]
    pub fn probe_sm_class_available() -> bool {
        sm_app_service_class()
            .unwrap()
            .metaclass()
            .instance_method(sel!(statusForLegacyURL:))
            .is_some()
    }
}

#[cfg(any(target_os = "macos", test))]
fn initialize_auto_start(
    use_sm: bool,
    enable_plugin: impl FnOnce() -> Result<(), String>,
    save: impl FnOnce() -> Result<(), String>,
) -> Result<(), String> {
    // SMAppService 只預設開啟一次，舊機制則須啟用成功才記錄。
    if !use_sm {
        enable_plugin()?;
    }
    save()
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn get_auto_start_enabled<R: Runtime>(
    app: AppHandle<R>,
    initialize: Option<bool>,
) -> Result<bool, serde_json::Value> {
    let initialize = initialize.unwrap_or_default();
    let use_sm = macos_sm::is_supported();
    if initialize {
        initialize_auto_start(
            use_sm,
            || app.autolaunch().enable().map_err(|err| err.to_string()),
            || macos_sm::save_flag(&app, "hasInitAutoStart"),
        )?;
    }
    if use_sm {
        return get_enabled_with_migration(&macos_sm::MacosAutoStartOps::new(&app)?, initialize);
    }
    app.autolaunch()
        .is_enabled()
        .map_err(|err| err.to_string().into())
}

#[cfg(not(target_os = "macos"))]
#[tauri::command]
pub fn get_auto_start_enabled<R: Runtime>(app: AppHandle<R>) -> Result<bool, String> {
    app.autolaunch().is_enabled().map_err(|err| err.to_string())
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn set_auto_start_enabled<R: Runtime>(
    app: AppHandle<R>,
    enabled: bool,
) -> Result<(), serde_json::Value> {
    if macos_sm::is_supported() {
        return set_enabled_with_sm(&macos_sm::MacosAutoStartOps::new(&app)?, enabled);
    }
    set_plugin_enabled(app, enabled).map_err(Into::into)
}

#[cfg(not(target_os = "macos"))]
#[tauri::command]
pub fn set_auto_start_enabled<R: Runtime>(app: AppHandle<R>, enabled: bool) -> Result<(), String> {
    set_plugin_enabled(app, enabled)
}

fn set_plugin_enabled<R: Runtime>(app: AppHandle<R>, enabled: bool) -> Result<(), String> {
    let autolaunch = app.autolaunch();
    if enabled {
        autolaunch.enable().map_err(|err| err.to_string())
    } else {
        autolaunch.disable().map_err(|err| err.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::{Cell, RefCell};
    use std::path::PathBuf;

    struct FakeOps {
        sm_status: Cell<SmAppServiceStatus>,
        claimed: Cell<bool>,
        legacy_enabled: Cell<bool>,
        legacy_status: Cell<Result<SmAppServiceStatus, &'static str>>,
        after_register: Cell<SmAppServiceStatus>,
        register_err: RefCell<Option<String>>,
        unregister_err: RefCell<Option<String>>,
        legacy_disable_err: RefCell<Option<String>>,
        register_calls: Cell<usize>,
        unregister_calls: Cell<usize>,
        legacy_disable_calls: Cell<usize>,
    }

    impl FakeOps {
        fn new(sm_status: SmAppServiceStatus, legacy_enabled: bool) -> Self {
            Self {
                sm_status: Cell::new(sm_status),
                claimed: Cell::new(false),
                legacy_enabled: Cell::new(legacy_enabled),
                legacy_status: Cell::new(Ok(SmAppServiceStatus::Enabled)),
                after_register: Cell::new(SmAppServiceStatus::Enabled),
                register_err: RefCell::new(None),
                unregister_err: RefCell::new(None),
                legacy_disable_err: RefCell::new(None),
                register_calls: Cell::new(0),
                unregister_calls: Cell::new(0),
                legacy_disable_calls: Cell::new(0),
            }
        }
    }

    impl AutoStartOps for FakeOps {
        fn sm_status(&self) -> Result<SmAppServiceStatus, String> {
            Ok(self.sm_status.get())
        }

        fn sm_register(&self) -> Result<(), String> {
            self.register_calls.set(self.register_calls.get() + 1);
            self.sm_status.set(self.after_register.get());
            if let Some(err) = self.register_err.borrow().clone() {
                return Err(err);
            }
            Ok(())
        }

        fn sm_unregister(&self) -> Result<(), String> {
            self.unregister_calls.set(self.unregister_calls.get() + 1);
            if let Some(err) = self.unregister_err.borrow().clone() {
                return Err(err);
            }
            self.sm_status.set(SmAppServiceStatus::NotRegistered);
            Ok(())
        }

        fn legacy_status(&self) -> Result<Option<SmAppServiceStatus>, String> {
            self.legacy_enabled
                .get()
                .then_some(self.legacy_status.get())
                .transpose()
                .map_err(String::from)
        }

        fn migration_handled(&self) -> Result<bool, String> {
            Ok(self.claimed.get())
        }

        fn mark_migration_handled(&self) -> Result<(), String> {
            self.claimed.set(true);
            Ok(())
        }

        fn legacy_disable(&self) -> Result<(), String> {
            self.legacy_disable_calls
                .set(self.legacy_disable_calls.get() + 1);
            if let Some(err) = self.legacy_disable_err.borrow().clone() {
                return Err(err);
            }
            self.legacy_enabled.set(false);
            Ok(())
        }
    }

    #[test]
    fn sm_status_from_raw_maps_apple_enum_values() {
        assert_eq!(
            SmAppServiceStatus::from_raw(0),
            SmAppServiceStatus::NotRegistered
        );
        assert_eq!(SmAppServiceStatus::from_raw(1), SmAppServiceStatus::Enabled);
        assert_eq!(
            SmAppServiceStatus::from_raw(2),
            SmAppServiceStatus::RequiresApproval
        );
        assert_eq!(
            SmAppServiceStatus::from_raw(3),
            SmAppServiceStatus::NotFound
        );
        assert_eq!(
            SmAppServiceStatus::from_raw(99),
            SmAppServiceStatus::NotFound
        );
    }

    #[test]
    fn bundled_macos_app_detection() {
        assert!(is_bundled_macos_app(&PathBuf::from(
            "/Applications/SayIt.app/Contents/MacOS/sayit"
        )));
        assert!(is_bundled_macos_app(&PathBuf::from(
            "/Users/dev/SayIt/src-tauri/target/debug/bundle/macos/SayIt.app/Contents/MacOS/sayit"
        )));
        assert!(!is_bundled_macos_app(&PathBuf::from(
            "/Users/dev/SayIt/src-tauri/target/debug/sayit"
        )));
        assert!(!is_bundled_macos_app(&PathBuf::from(
            "/usr/local/bin/sayit"
        )));
    }

    use SmAppServiceStatus::*;

    #[test]
    fn only_sm_records_first_attempt_before_enabling() {
        let saved = Cell::new(false);
        let save = || {
            saved.set(true);
            Ok(())
        };
        let failed = || Err("plugin failed".to_string());
        assert_eq!(
            initialize_auto_start(false, failed, save).unwrap_err(),
            "plugin failed"
        );
        assert!(!saved.get());
        initialize_auto_start(false, || Ok(()), save).unwrap();
        assert!(saved.replace(false));
        initialize_auto_start(true, failed, save).unwrap();
        assert!(saved.get());
    }

    #[test]
    fn first_launch_respects_existing_legacy_settings() {
        let ops = FakeOps::new(NotRegistered, false);
        assert_eq!(get_enabled_with_migration(&ops, true), Ok(true));
        assert_eq!(ops.register_calls.get(), 1);
        let ops = FakeOps::new(NotRegistered, true);
        ops.legacy_status.set(Ok(RequiresApproval));
        assert_eq!(get_enabled_with_migration(&ops, true), Ok(false));
        ops.legacy_status.set(Ok(NotFound));
        assert_eq!(
            get_enabled_with_migration(&ops, true),
            Err(serde_json::json!({"code":"notFound","legacyEnabled":false}))
        );
        assert_eq!(ops.register_calls.get(), 0);
    }

    #[test]
    fn unreadable_plist_does_not_hide_enabled_service_or_allow_false_disable() {
        let ops = FakeOps::new(Enabled, true);
        ops.legacy_status.set(Err("Permission denied"));
        assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
        assert_eq!(
            set_enabled_with_sm(&ops, false).unwrap_err(),
            "Permission denied"
        );
        assert_eq!(ops.unregister_calls.get(), 0);
        ops.sm_status.set(NotRegistered);
        assert_eq!(
            get_enabled_with_migration(&ops, false).unwrap_err(),
            "Permission denied"
        );
        assert_eq!(ops.register_calls.get(), 0);
    }

    #[test]
    fn redundant_plist_cannot_restore_a_removed_login_item() {
        let ops = FakeOps::new(Enabled, true);
        *ops.legacy_disable_err.borrow_mut() = Some("Permission denied".into());
        assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
        ops.sm_status.set(NotRegistered);
        assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
        assert_eq!(ops.register_calls.get(), 0);
    }

    #[test]
    fn pending_or_missing_service_does_not_prevent_disabling_legacy() {
        for status in [RequiresApproval, NotFound] {
            let ops = FakeOps::new(status, true);
            set_enabled_with_sm(&ops, false).unwrap();
            assert!(!ops.legacy_enabled.get());
            assert_eq!(
                ops.unregister_calls.get(),
                usize::from(status == RequiresApproval)
            );
        }
    }

    #[test]
    fn disabled_legacy_is_not_migrated() {
        for status in [RequiresApproval, NotRegistered] {
            let ops = FakeOps::new(NotRegistered, true);
            ops.legacy_status.set(Ok(status));
            assert_eq!(get_enabled_with_migration(&ops, false), Ok(false));
            assert_eq!(ops.register_calls.get(), 0);
            assert!(ops.legacy_enabled.get());
        }
    }

    #[test]
    fn failed_disable_never_re_registers_from_leftovers() {
        for status in [Enabled, NotRegistered] {
            let ops = FakeOps::new(status, true);
            *ops.legacy_disable_err.borrow_mut() = Some("Permission denied".into());
            assert_eq!(
                set_enabled_with_sm(&ops, false).unwrap_err(),
                "Permission denied"
            );
            assert_eq!(ops.unregister_calls.get(), 0);
            for _ in 0..2 {
                assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
                assert_eq!(ops.register_calls.get(), 0);
            }
            ops.legacy_disable_err.borrow_mut().take();
            set_enabled_with_sm(&ops, false).unwrap();
            assert_eq!(get_enabled_with_migration(&ops, false), Ok(false));
        }
    }

    #[test]
    fn migration_waits_for_approval_before_cleanup() {
        let ops = FakeOps::new(NotRegistered, true);
        ops.after_register.set(RequiresApproval);
        assert_eq!(
            get_enabled_with_migration(&ops, false),
            Err(serde_json::json!({"code":"requiresApproval","legacyEnabled":true}))
        );
        assert!(ops.legacy_enabled.get());
        ops.sm_status.set(Enabled);
        assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn manual_enable_requires_confirmed_status() {
        for (status, error) in [
            (RequiresApproval, "requiresApproval"),
            (NotFound, "notFound"),
            (NotRegistered, "notRegistered"),
        ] {
            let ops = FakeOps::new(NotRegistered, true);
            ops.after_register.set(status);
            assert_eq!(
                set_enabled_with_sm(&ops, true),
                Err(serde_json::json!({"code":error,"legacyEnabled":true}))
            );
            assert!(ops.legacy_enabled.get());
        }
    }

    #[test]
    fn pending_and_missing_are_distinct_and_never_register_again() {
        for (status, error) in [
            (RequiresApproval, "requiresApproval"),
            (NotFound, "notFound"),
        ] {
            let ops = FakeOps::new(status, true);
            *ops.register_err.borrow_mut() = Some("denied".into());
            assert_eq!(
                get_enabled_with_migration(&ops, false),
                Err(serde_json::json!({"code":error,"legacyEnabled":true}))
            );
            assert_eq!(
                set_enabled_with_sm(&ops, true),
                Err(serde_json::json!({"code":error,"legacyEnabled":true}))
            );
            assert_eq!(ops.register_calls.get(), 0);
            assert!(ops.legacy_enabled.get());
        }
    }

    #[test]
    fn migration_registers_sm_and_removes_legacy_plist() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        let enabled = get_enabled_with_migration(&ops, false).unwrap();

        assert!(enabled);
        assert_eq!(ops.register_calls.get(), 1);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert_eq!(ops.sm_status.get(), SmAppServiceStatus::Enabled);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn migration_removes_redundant_legacy_plist_when_sm_already_enabled() {
        let ops = FakeOps::new(SmAppServiceStatus::Enabled, true);
        let enabled = get_enabled_with_migration(&ops, false).unwrap();

        assert!(enabled);
        assert_eq!(ops.register_calls.get(), 0);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn migration_retries_after_transient_registration_error() {
        let ops = FakeOps::new(NotRegistered, true);
        ops.after_register.set(NotRegistered);
        *ops.register_err.borrow_mut() = Some("temporarily unavailable".into());
        assert_eq!(
            get_enabled_with_migration(&ops, false),
            Err(serde_json::json!({"code":"notRegistered","legacyEnabled":true}))
        );
        assert!(ops.legacy_enabled.get());
        assert!(!ops.claimed.get());

        ops.register_err.borrow_mut().take();
        ops.after_register.set(Enabled);
        assert_eq!(get_enabled_with_migration(&ops, false), Ok(true));
        assert_eq!(ops.register_calls.get(), 2);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn first_launch_rechecks_approval_after_denial() {
        let ops = FakeOps::new(NotRegistered, false);
        ops.after_register.set(RequiresApproval);
        *ops.register_err.borrow_mut() = Some("kSMErrorLaunchDeniedByUser".into());
        assert_eq!(
            get_enabled_with_migration(&ops, true),
            Err(serde_json::json!({"code":"requiresApproval","legacyEnabled":false}))
        );
        assert_eq!(ops.register_calls.get(), 1);
    }

    #[test]
    fn manual_enable_rechecks_approval_after_denial() {
        let ops = FakeOps::new(NotRegistered, false);
        ops.after_register.set(RequiresApproval);
        *ops.register_err.borrow_mut() = Some("kSMErrorLaunchDeniedByUser".into());
        assert_eq!(
            set_enabled_with_sm(&ops, true),
            Err(serde_json::json!({"code":"requiresApproval","legacyEnabled":false}))
        );
        assert_eq!(ops.register_calls.get(), 1);
    }

    #[test]
    fn migration_rechecks_approval_after_denial() {
        let ops = FakeOps::new(NotRegistered, true);
        ops.after_register.set(RequiresApproval);
        *ops.register_err.borrow_mut() = Some("kSMErrorLaunchDeniedByUser".into());
        assert_eq!(
            get_enabled_with_migration(&ops, false),
            Err(serde_json::json!({"code":"requiresApproval","legacyEnabled":true}))
        );
        assert!(!ops.claimed.get());
        assert_eq!(ops.legacy_disable_calls.get(), 0);
    }

    #[test]
    fn registration_error_cannot_confirm_migration() {
        let ops = FakeOps::new(NotRegistered, true);
        *ops.register_err.borrow_mut() = Some("registration failed".into());
        assert_eq!(
            get_enabled_with_migration(&ops, false).unwrap_err(),
            "registration failed"
        );
        assert!(!ops.claimed.get());
        assert!(ops.legacy_enabled.get());
    }

    #[test]
    fn repeated_unregistered_status_keeps_migration_error() {
        let ops = FakeOps::new(NotRegistered, true);
        ops.after_register.set(NotRegistered);
        for _ in 0..2 {
            assert_eq!(
                get_enabled_with_migration(&ops, false),
                Err(serde_json::json!({"code":"notRegistered","legacyEnabled":true}))
            );
        }
        assert!(!ops.claimed.get());
        assert!(ops.legacy_enabled.get());
    }

    #[test]
    fn get_enabled_stays_false_after_migration_when_user_disables_in_system_settings() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, false);
        let enabled = get_enabled_with_migration(&ops, false).unwrap();

        assert!(!enabled);
        assert_eq!(ops.register_calls.get(), 0);
        assert_eq!(ops.legacy_disable_calls.get(), 0);
    }

    #[test]
    fn set_enabled_true_registers_sm_and_cleans_legacy() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        set_enabled_with_sm(&ops, true).unwrap();

        assert_eq!(ops.register_calls.get(), 1);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert_eq!(ops.sm_status.get(), SmAppServiceStatus::Enabled);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn set_enabled_true_is_idempotent_when_already_enabled() {
        let ops = FakeOps::new(SmAppServiceStatus::Enabled, false);
        set_enabled_with_sm(&ops, true).unwrap();

        assert_eq!(ops.register_calls.get(), 0);
        assert_eq!(ops.legacy_disable_calls.get(), 0);
    }

    #[test]
    fn set_enabled_false_unregisters_sm_and_cleans_legacy() {
        let ops = FakeOps::new(SmAppServiceStatus::Enabled, true);
        set_enabled_with_sm(&ops, false).unwrap();

        assert_eq!(ops.unregister_calls.get(), 1);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert_eq!(ops.sm_status.get(), SmAppServiceStatus::NotRegistered);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn set_enabled_false_disables_legacy_only_when_sm_not_registered() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        set_enabled_with_sm(&ops, false).unwrap();

        assert_eq!(ops.unregister_calls.get(), 0);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn set_enabled_false_propagates_legacy_disable_error_when_only_legacy_exists() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        *ops.legacy_disable_err.borrow_mut() = Some("Permission denied".into());

        let err = set_enabled_with_sm(&ops, false).unwrap_err();
        assert_eq!(err, "Permission denied");
    }

    #[test]
    fn set_enabled_false_propagates_sm_unregister_error() {
        let ops = FakeOps::new(SmAppServiceStatus::Enabled, false);
        *ops.unregister_err.borrow_mut() = Some("Unregister failed".into());

        let err = set_enabled_with_sm(&ops, false).unwrap_err();
        assert_eq!(ops.legacy_disable_calls.get(), 0);
        assert_eq!(err, "Unregister failed");
        assert_eq!(ops.unregister_calls.get(), 1);
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn sm_app_service_class_loads_on_macos_13_plus() {
        // CI macos-latest 與現代 macOS（>= 13）皆內建 ServiceManagement.framework 與 SMAppService
        assert!(macos_sm::probe_sm_class_available());
    }
}
