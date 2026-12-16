//! 跨平台開機自動啟動控制：
//! - macOS 13+（正式 `.app` 打包）：使用原生 `SMAppService.mainApp`，讓項目直接以 `SayIt.app`
//!   顯示於「系統設定 → 一般 → 登入項目與延伸功能 → 在登入時打開」，而非以開發者名稱藏在
//!   「App 背景活動」底下；並於首次偵測到舊版 `~/Library/LaunchAgents/SayIt.plist` 時自動無痛遷移。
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
    #[cfg(any(target_os = "macos", test))]
    fn from_raw(raw: isize) -> Self {
        match raw {
            0 => Self::NotRegistered,
            1 => Self::Enabled,
            2 => Self::RequiresApproval,
            3 => Self::NotFound,
            _ => Self::NotFound,
        }
    }
}

#[cfg(any(target_os = "macos", test))]
trait AutoStartOps {
    fn sm_status(&self) -> Result<SmAppServiceStatus, String>;
    fn sm_register(&self) -> Result<(), String>;
    fn sm_unregister(&self) -> Result<(), String>;
    fn legacy_is_enabled(&self) -> Result<bool, String>;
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

/// macOS 13+ 讀取狀態並自動遷移舊版 LaunchAgent plist：
/// - 若舊版 LaunchAgent 存在且 `SMAppService` 尚未啟用，嘗試註冊 `SMAppService`；
///   **僅在註冊成功後**才移除舊 plist，避免失敗時遺失自動啟動。
/// - 若 `SMAppService` 已啟用（例如使用者手動加入登入項目）且舊 plist 仍在，移除冗餘舊 plist。
/// - 遷移完成後舊 plist 即不存在，天然冪等；後續使用者在系統設定手動關閉時不會被重新開啟。
#[cfg(any(target_os = "macos", test))]
fn get_enabled_with_migration(ops: &impl AutoStartOps) -> Result<bool, String> {
    let sm_status = ops.sm_status()?;
    let legacy_enabled = ops.legacy_is_enabled().unwrap_or(false);

    if legacy_enabled {
        if sm_status == SmAppServiceStatus::Enabled {
            if let Err(err) = ops.legacy_disable() {
                log::warn!("[autostart] Failed to remove redundant legacy LaunchAgent: {err}");
            } else {
                log::info!(
                    "[autostart] Removed redundant legacy LaunchAgent (SMAppService already enabled)"
                );
            }
            return Ok(true);
        }

        match ops.sm_register() {
            Ok(()) => {
                if let Err(err) = ops.legacy_disable() {
                    log::warn!(
                        "[autostart] Migrated to SMAppService, but failed to remove legacy LaunchAgent: {err}"
                    );
                } else {
                    log::info!(
                        "[autostart] Migrated legacy LaunchAgent to macOS SMAppService.mainApp"
                    );
                }
                return Ok(ops
                    .sm_status()
                    .map(|status| status == SmAppServiceStatus::Enabled)
                    .unwrap_or(true));
            }
            Err(err) => {
                log::warn!(
                    "[autostart] Failed to migrate LaunchAgent to SMAppService, keeping legacy plist: {err}"
                );
                return Ok(true);
            }
        }
    }

    Ok(sm_status == SmAppServiceStatus::Enabled)
}

#[cfg(any(target_os = "macos", test))]
fn set_enabled_with_sm(ops: &impl AutoStartOps, enabled: bool) -> Result<(), String> {
    let sm_status = ops.sm_status()?;
    let legacy_enabled = ops.legacy_is_enabled().unwrap_or(false);

    if enabled {
        if sm_status != SmAppServiceStatus::Enabled {
            ops.sm_register()?;
        }
        if legacy_enabled {
            if let Err(err) = ops.legacy_disable() {
                log::warn!(
                    "[autostart] Enabled SMAppService, but failed to remove legacy LaunchAgent: {err}"
                );
            }
        }
    } else {
        let sm_registered = matches!(
            sm_status,
            SmAppServiceStatus::Enabled | SmAppServiceStatus::RequiresApproval
        );
        if sm_registered {
            ops.sm_unregister()?;
            if legacy_enabled {
                if let Err(err) = ops.legacy_disable() {
                    log::warn!(
                        "[autostart] Unregistered SMAppService, but failed to remove legacy LaunchAgent: {err}"
                    );
                }
            }
        } else if legacy_enabled {
            ops.legacy_disable()?;
        }
    }

    Ok(())
}

#[cfg(target_os = "macos")]
mod macos_sm {
    use super::{is_bundled_macos_app, AutoStartOps, SmAppServiceStatus};
    use objc::rc::autoreleasepool;
    use objc::runtime::{Class, Object, BOOL, NO};
    use std::ffi::CStr;
    use std::os::raw::c_char;
    use std::sync::Once;
    use tauri::{AppHandle, Runtime};
    use tauri_plugin_autostart::ManagerExt;

    fn sm_app_service_class() -> Option<&'static Class> {
        static LOAD_FRAMEWORK: Once = Once::new();
        LOAD_FRAMEWORK.call_once(|| {
            autoreleasepool(|| unsafe {
                const FRAMEWORK_PATH: &str =
                    "/System/Library/Frameworks/ServiceManagement.framework";
                let ns_path: *mut Object = msg_send![
                    class!(NSString),
                    stringWithBytes: FRAMEWORK_PATH.as_ptr()
                    length: FRAMEWORK_PATH.len()
                    encoding: 4_usize
                ];
                if !ns_path.is_null() {
                    let bundle: *mut Object = msg_send![class!(NSBundle), bundleWithPath: ns_path];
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
    }

    impl<'a, R: Runtime> MacosAutoStartOps<'a, R> {
        pub fn new(app: &'a AppHandle<R>) -> Self {
            Self { app }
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

        fn legacy_is_enabled(&self) -> Result<bool, String> {
            self.app
                .autolaunch()
                .is_enabled()
                .map_err(|err| err.to_string())
        }

        fn legacy_disable(&self) -> Result<(), String> {
            self.app
                .autolaunch()
                .disable()
                .map_err(|err| err.to_string())
        }
    }

    #[cfg(test)]
    pub fn probe_sm_class_available() -> bool {
        sm_app_service_class().is_some()
    }
}

#[tauri::command]
pub fn get_auto_start_enabled<R: Runtime>(app: AppHandle<R>) -> Result<bool, String> {
    #[cfg(target_os = "macos")]
    {
        if macos_sm::is_supported() {
            let ops = macos_sm::MacosAutoStartOps::new(&app);
            return get_enabled_with_migration(&ops);
        }
    }

    app.autolaunch().is_enabled().map_err(|err| err.to_string())
}

#[tauri::command]
pub fn set_auto_start_enabled<R: Runtime>(app: AppHandle<R>, enabled: bool) -> Result<(), String> {
    #[cfg(target_os = "macos")]
    {
        if macos_sm::is_supported() {
            let ops = macos_sm::MacosAutoStartOps::new(&app);
            return set_enabled_with_sm(&ops, enabled);
        }
    }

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
        legacy_enabled: Cell<bool>,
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
                legacy_enabled: Cell::new(legacy_enabled),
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
            if let Some(err) = self.register_err.borrow().clone() {
                return Err(err);
            }
            self.sm_status.set(SmAppServiceStatus::Enabled);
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

        fn legacy_is_enabled(&self) -> Result<bool, String> {
            Ok(self.legacy_enabled.get())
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

    #[test]
    fn migration_registers_sm_and_removes_legacy_plist() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        let enabled = get_enabled_with_migration(&ops).unwrap();

        assert!(enabled);
        assert_eq!(ops.register_calls.get(), 1);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert_eq!(ops.sm_status.get(), SmAppServiceStatus::Enabled);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn migration_removes_redundant_legacy_plist_when_sm_already_enabled() {
        let ops = FakeOps::new(SmAppServiceStatus::Enabled, true);
        let enabled = get_enabled_with_migration(&ops).unwrap();

        assert!(enabled);
        assert_eq!(ops.register_calls.get(), 0);
        assert_eq!(ops.legacy_disable_calls.get(), 1);
        assert!(!ops.legacy_enabled.get());
    }

    #[test]
    fn migration_keeps_legacy_plist_when_sm_register_fails() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, true);
        *ops.register_err.borrow_mut() = Some("Operation not permitted".into());

        let enabled = get_enabled_with_migration(&ops).unwrap();

        assert!(enabled);
        assert_eq!(ops.register_calls.get(), 1);
        assert_eq!(ops.legacy_disable_calls.get(), 0);
        assert!(ops.legacy_enabled.get());
    }

    #[test]
    fn get_enabled_stays_false_after_migration_when_user_disables_in_system_settings() {
        let ops = FakeOps::new(SmAppServiceStatus::NotRegistered, false);
        let enabled = get_enabled_with_migration(&ops).unwrap();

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
