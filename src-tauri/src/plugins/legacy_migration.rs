//! macOS 舊身分資料遷移：在 sql、store 與 WebView 開檔前完成。
use objc::{rc::StrongPtr, runtime::Object};
use serde_json::{json, Value};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tauri::{plugin::TauriPlugin, Manager, Runtime};

const MARKER: &str = ".migrated-from-com.sayit.app";

#[derive(Debug, PartialEq)]
pub enum MigrationResult {
    Migrated,
    SkippedIdentifier(String),
    SkippedNoLegacy,
    SkippedTargetHasData,
    SkippedMarker,
    Failed(String),
}

/// 只有正式打包（非 debug）且識別碼為正式值時才搬：`pnpm tauri dev` 的識別碼也是
/// `tw.jackle.sayit`，若在 dev 搬了，之後正式更新會因新資料夾已有資料而跳過、用到舊快照。
/// 鑰匙圈實驗打包（`sayit_keychain_exp`）走 release 設定、識別碼相同，呼叫端一併排除。
fn migrate_for_identifier(
    identifier: &str,
    is_release_build: bool,
    migrate: impl FnOnce() -> MigrationResult,
) -> MigrationResult {
    if is_release_build && identifier == "tw.jackle.sayit" {
        migrate()
    } else {
        MigrationResult::SkippedIdentifier(identifier.into())
    }
}

fn path_with_suffix(target: &Path, suffix: &str) -> PathBuf {
    let mut path = target.as_os_str().to_os_string();
    path.push(suffix);
    PathBuf::from(path)
}

fn skip_reason(legacy: &Path, target: &Path) -> std::io::Result<Option<MigrationResult>> {
    if target.join(MARKER).try_exists()? {
        return Ok(Some(MigrationResult::SkippedMarker));
    }
    if target.join("settings.json").try_exists()? || target.join("app.db").try_exists()? {
        return Ok(Some(MigrationResult::SkippedTargetHasData));
    }
    if !legacy.join("settings.json").try_exists()? && !legacy.join("app.db").try_exists()? {
        return Ok(Some(MigrationResult::SkippedNoLegacy));
    }
    Ok(None)
}

fn copy_entry(source: &Path, target: &Path, files: &mut Vec<Value>) -> std::io::Result<()> {
    if source.is_dir() {
        fs::create_dir(target)?;
        for entry in fs::read_dir(source)? {
            let entry = entry?;
            copy_entry(&entry.path(), &target.join(entry.file_name()), files)?;
        }
    } else {
        let size = fs::copy(source, target).map_err(|error| {
            std::io::Error::new(
                error.kind(),
                format!("複製 {} 失敗：{error}", source.display()),
            )
        })?;
        files.push(json!({ "path": source, "bytes": size }));
    }
    Ok(())
}

/// 僅依賴傳入路徑；不存取 AppHandle、真實家目錄或使用者偏好。
/// 完整資料與旗標先落在同層 staging，最後只用一次 rename 發布。
fn migrate_legacy(legacy: &Path, target: &Path) -> MigrationResult {
    let staging = path_with_suffix(target, ".migrating");
    let migrate = || -> Result<MigrationResult, Box<dyn std::error::Error>> {
        if let Some(reason) = skip_reason(legacy, target)? {
            return Ok(reason);
        }
        if staging.try_exists()? {
            fs::remove_dir_all(&staging)?;
        }
        fs::create_dir(&staging)?;
        let mut files = Vec::new();
        for name in [
            "app.db",
            "app.db-wal",
            "app.db-shm",
            "settings.json",
            "recordings",
        ] {
            let source = legacy.join(name);
            if source.try_exists()? {
                copy_entry(&source, &staging.join(name), &mut files)?;
            }
        }
        let settings_path = staging.join("settings.json");
        let mut settings: Value = if settings_path.try_exists()? {
            serde_json::from_slice(&fs::read(&settings_path)?)?
        } else {
            json!({})
        };
        let settings = settings
            .as_object_mut()
            .ok_or("settings.json 必須是 JSON 物件")?;
        settings.insert("migrationNoticePending".into(), json!(true));
        settings.insert("migratedFromLegacyId".into(), json!(true));
        fs::write(&settings_path, serde_json::to_vec_pretty(settings)?)?;
        let timestamp = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
        fs::write(
            staging.join(MARKER),
            serde_json::to_vec_pretty(&json!({
                "timestamp": timestamp.to_string(), "files": files,
                "result": format!("{:?}", MigrationResult::Migrated),
            }))?,
        )?;
        if target.try_exists()? {
            fs::rename(
                target,
                path_with_suffix(target, &format!(".empty-{timestamp}")),
            )?;
        }
        fs::rename(&staging, target)?;
        Ok(MigrationResult::Migrated)
    };
    match migrate() {
        Ok(result) => result,
        Err(error) => {
            // 包含中斷後殘留的暫存目錄；清理失敗仍阻擋啟動，下次重試再次清理。
            let _ = fs::remove_dir_all(&staging);
            MigrationResult::Failed(error.to_string())
        }
    }
}

/// 只接受目前 macOS app_data_dir 同層的舊 recordings 根目錄，不改其他路徑。
pub fn resolve_recording_path(path: &Path, app_data: &Path) -> PathBuf {
    let legacy_recordings = app_data.with_file_name("com.sayit.app").join("recordings");
    if path.parent() == Some(legacy_recordings.as_path()) {
        if let Some(name) = path.file_name() {
            return app_data.join("recordings").join(name);
        }
    }
    path.to_path_buf()
}

fn wait_until_stopped(
    wait: bool,
    mut is_running: impl FnMut() -> bool,
    mut pause: impl FnMut(),
) -> bool {
    let intervals = if wait { 20 } else { 0 };
    for elapsed in 0..=intervals {
        if !is_running() {
            return true;
        }
        if elapsed < intervals {
            pause();
        }
    }
    false
}

fn migrate_when_stopped(
    legacy: &Path,
    target: &Path,
    wait: bool,
    is_running: impl FnMut() -> bool,
    pause: impl FnMut(),
) -> Result<MigrationResult, String> {
    if let Some(reason) = skip_reason(legacy, target).map_err(|error| error.to_string())? {
        return Ok(reason);
    }
    if wait_until_stopped(wait, is_running, pause) {
        Ok(migrate_legacy(legacy, target))
    } else {
        Err("請先結束舊版 SayIt".into())
    }
}

// 回傳 autoreleased NSString；呼叫端在同一個 autorelease pool 內使用。
unsafe fn ns_string(text: &str) -> *mut Object {
    let string: *mut Object = msg_send![class!(NSString), alloc];
    let string: *mut Object =
        msg_send![string, initWithBytes: text.as_ptr() length: text.len() encoding: 4_usize];
    msg_send![string, autorelease]
}

fn legacy_applications() -> Vec<StrongPtr> {
    unsafe {
        let pool: *mut Object = msg_send![class!(NSAutoreleasePool), new];
        let apps: *mut Object = msg_send![class!(NSRunningApplication), runningApplicationsWithBundleIdentifier: ns_string("com.sayit.app")];
        let count: usize = msg_send![apps, count];
        let retained = (0..count)
            .map(|index| {
                let app: *mut Object = msg_send![apps, objectAtIndex: index];
                StrongPtr::retain(app)
            })
            .collect();
        let _: () = msg_send![pool, drain];
        retained
    }
}

fn run_wait_loop() {
    unsafe {
        extern "C" {
            static NSDefaultRunLoopMode: *mut Object;
        }
        let pool: *mut Object = msg_send![class!(NSAutoreleasePool), new];
        let run_loop: *mut Object = msg_send![class!(NSRunLoop), currentRunLoop];
        let deadline: *mut Object =
            msg_send![class!(NSDate), dateWithTimeIntervalSinceNow: 0.5_f64];
        let _: objc::runtime::BOOL =
            msg_send![run_loop, runMode: NSDefaultRunLoopMode beforeDate: deadline];
        let _: () = msg_send![pool, drain];
    }
}

fn retry_alert(reason: &str) -> bool {
    unsafe {
        let pool: *mut Object = msg_send![class!(NSAutoreleasePool), new];
        let app: *mut Object = msg_send![class!(NSApplication), sharedApplication];
        let _: () = msg_send![app, activateIgnoringOtherApps: true];
        let alert: *mut Object = msg_send![class!(NSAlert), new];
        let _: () = msg_send![alert, setMessageText: ns_string(reason)];
        let _: () = msg_send![alert, setInformativeText: ns_string("你的資料仍完整保存在舊位置。請重試，或結束後回報問題。")];
        let _: *mut Object = msg_send![alert, addButtonWithTitle: ns_string("重試")];
        let _: *mut Object = msg_send![alert, addButtonWithTitle: ns_string("結束")];
        let response: isize = msg_send![alert, runModal];
        let _: () = msg_send![alert, release];
        let _: () = msg_send![pool, drain];
        response == 1000
    }
}

fn retry_migration(
    mut attempt: impl FnMut(bool) -> Result<MigrationResult, String>,
    mut retry: impl FnMut(&str) -> bool,
) -> MigrationResult {
    let mut wait = true;
    loop {
        let reason = match attempt(wait) {
            Ok(MigrationResult::Failed(reason)) | Err(reason) => reason,
            Ok(result) => return result,
        };
        if !retry(&format!("資料搬移未完成：{reason}")) {
            return MigrationResult::Failed(reason);
        }
        wait = false;
    }
}

pub fn init<R: Runtime>() -> TauriPlugin<R> {
    tauri::plugin::Builder::new("legacy-migration")
        .setup(|app, _api| {
            let result = migrate_for_identifier(
                &app.config().identifier,
                !cfg!(debug_assertions) && !cfg!(sayit_keychain_exp),
                || {
                    let mut applications = None;
                    retry_migration(
                        |wait| {
                            let target = app
                                .path()
                                .app_data_dir()
                                .map_err(|error| error.to_string())?;
                            let legacy = target.with_file_name("com.sayit.app");
                            migrate_when_stopped(
                                &legacy,
                                &target,
                                wait,
                                || {
                                    applications
                                        .get_or_insert_with(legacy_applications)
                                        .iter()
                                        .any(|app| unsafe {
                                            let terminated: objc::runtime::BOOL =
                                                msg_send![**app, isTerminated];
                                            terminated == objc::runtime::NO
                                        })
                                },
                                run_wait_loop,
                            )
                        },
                        retry_alert,
                    )
                },
            );
            let failed = matches!(result, MigrationResult::Failed(_));
            app.manage(result);
            if failed {
                // setup 尚未完成，不能只排程 exit 後繼續初始化 sql/store。
                std::process::exit(0);
            }
            Ok(())
        })
        .build()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    use std::sync::atomic::{AtomicUsize, Ordering};

    static NEXT: AtomicUsize = AtomicUsize::new(0);
    struct Fixture(PathBuf);
    impl Fixture {
        fn new() -> Self {
            let path = std::env::temp_dir().join(format!(
                "sayit-migration-{}-{}",
                std::process::id(),
                NEXT.fetch_add(1, Ordering::Relaxed)
            ));
            fs::create_dir(&path).unwrap();
            Self(path)
        }
        fn legacy(&self) -> PathBuf {
            self.0.join("com.sayit.app")
        }
        fn target(&self) -> PathBuf {
            self.0.join("tw.jackle.sayit")
        }
        fn staging(&self) -> PathBuf {
            self.0.join("tw.jackle.sayit.migrating")
        }
        fn seed(&self) {
            fs::create_dir_all(self.legacy().join("recordings/nested")).unwrap();
            fs::write(
                self.legacy().join("settings.json"),
                br#"{"groqApiKey":"fixture-only","themeMode":"dark","startHidden":true}"#,
            )
            .unwrap();
            fs::write(self.legacy().join("app.db"), b"fixture db").unwrap();
            fs::write(self.legacy().join("recordings/nested/test.wav"), b"audio").unwrap();
        }
        fn run(&self) -> MigrationResult {
            migrate_legacy(&self.legacy(), &self.target())
        }
    }
    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn only_production_identifier_runs_migration() {
        for identifier in [
            "com.sayit.app",
            "com.sayit.app.hwtest",
            "tw.jackle.sayit.dev",
            "",
        ] {
            assert_eq!(
                migrate_for_identifier(identifier, true, || panic!(
                    "隔離身分不得讀路徑、等舊版或跳視窗"
                )),
                MigrationResult::SkippedIdentifier(identifier.into())
            );
        }
        let f = Fixture::new();
        f.seed();
        assert_eq!(
            migrate_for_identifier("tw.jackle.sayit", false, || panic!("dev 版不得搬正式資料")),
            MigrationResult::SkippedIdentifier("tw.jackle.sayit".into())
        );
        assert_eq!(
            migrate_for_identifier("tw.jackle.sayit", true, || f.run()),
            MigrationResult::Migrated
        );
        assert!(f.target().join(MARKER).exists());
    }

    #[test]
    fn staging_and_empty_backup_follow_target_name() {
        let f = Fixture::new();
        f.seed();
        let target = f.0.join("custom.target");
        let staging = f.0.join("custom.target.migrating");
        fs::create_dir(&target).unwrap();
        fs::write(target.join(".DS_Store"), "keep").unwrap();
        fs::create_dir(&staging).unwrap();
        fs::write(staging.join("partial"), "discard").unwrap();
        assert_eq!(
            migrate_legacy(&f.legacy(), &target),
            MigrationResult::Migrated
        );
        assert!(!staging.exists());
        assert!(!target.join("partial").exists());
        let marker: Value =
            serde_json::from_slice(&fs::read(target.join(MARKER)).unwrap()).unwrap();
        let backup = f.0.join(format!(
            "custom.target.empty-{}",
            marker["timestamp"].as_str().unwrap()
        ));
        assert_eq!(fs::read(backup.join(".DS_Store")).unwrap(), b"keep");
        assert!(!f.staging().exists());
    }

    #[test]
    fn wait_checks_immediately_then_after_each_half_second_and_retry_never_pauses() {
        use std::cell::Cell;
        let pauses = Cell::new(0);
        let checks = Cell::new(0);
        assert!(wait_until_stopped(
            true,
            || {
                assert_eq!(pauses.get(), checks.get());
                checks.set(checks.get() + 1);
                pauses.get() < 20
            },
            || pauses.set(pauses.get() + 1)
        ));
        assert_eq!(pauses.get(), 20);
        assert_eq!(checks.get(), 21);
        for running in [true, false] {
            let mut checks = 0;
            assert_eq!(
                wait_until_stopped(
                    false,
                    || {
                        checks += 1;
                        running
                    },
                    || panic!("重試不等待")
                ),
                !running
            );
            assert_eq!(checks, 1);
        }
        assert!(wait_until_stopped(
            true,
            || false,
            || panic!("未執行時不等待")
        ));
    }

    #[test]
    fn retry_only_waits_on_first_attempt_and_preserves_result_reason() {
        let f = Fixture::new();
        f.seed();
        let mut waits = Vec::new();
        let mut pauses = 0;
        let mut alerts = 0;
        let result = retry_migration(
            |wait| {
                waits.push(wait);
                migrate_when_stopped(&f.legacy(), &f.target(), wait, || true, || pauses += 1)
            },
            |reason| {
                assert_eq!(reason, "資料搬移未完成：請先結束舊版 SayIt");
                alerts += 1;
                alerts < 3
            },
        );
        assert_eq!(result, MigrationResult::Failed("請先結束舊版 SayIt".into()));
        assert_eq!(waits, [true, false, false]);
        assert_eq!(pauses, 20);
        assert_eq!(alerts, 3);
        assert!(!f.target().exists());
    }

    #[test]
    fn migrates_all_data_flags_and_marker_without_changing_source() {
        let f = Fixture::new();
        f.seed();
        let original = fs::read(f.legacy().join("settings.json")).unwrap();
        assert_eq!(f.run(), MigrationResult::Migrated);
        assert_eq!(fs::read(f.target().join("app.db")).unwrap(), b"fixture db");
        assert_eq!(
            fs::read(f.target().join("recordings/nested/test.wav")).unwrap(),
            b"audio"
        );
        let settings: Value =
            serde_json::from_slice(&fs::read(f.target().join("settings.json")).unwrap()).unwrap();
        assert_eq!(
            settings,
            json!({"groqApiKey":"fixture-only","themeMode":"dark","startHidden":true,"migrationNoticePending":true,"migratedFromLegacyId":true})
        );
        let marker: Value =
            serde_json::from_slice(&fs::read(f.target().join(MARKER)).unwrap()).unwrap();
        assert!(!marker["timestamp"].as_str().unwrap().is_empty());
        assert_eq!(marker["result"], "Migrated");
        assert_eq!(marker["files"].as_array().unwrap().len(), 3);
        assert!(marker["files"]
            .as_array()
            .unwrap()
            .iter()
            .any(|file| file["bytes"] == 5));
        assert_eq!(
            fs::read(f.legacy().join("settings.json")).unwrap(),
            original
        );
        assert_eq!(fs::read(f.legacy().join("app.db")).unwrap(), b"fixture db");
        assert_eq!(
            fs::read(f.legacy().join("recordings/nested/test.wav")).unwrap(),
            b"audio"
        );
        assert!(!f.legacy().join(MARKER).exists());
        assert!(!f.staging().exists());
    }

    #[test]
    fn settings_only_legacy_is_migrated() {
        let f = Fixture::new();
        fs::create_dir(f.legacy()).unwrap();
        fs::write(
            f.legacy().join("settings.json"),
            r#"{"groqApiKey":"fixture-only"}"#,
        )
        .unwrap();
        assert_eq!(f.run(), MigrationResult::Migrated);
        let settings: Value =
            serde_json::from_slice(&fs::read(f.target().join("settings.json")).unwrap()).unwrap();
        assert_eq!(settings["groqApiKey"], "fixture-only");
        assert!(!f.target().join("app.db").exists());
    }

    #[test]
    fn skips_target_with_either_data_file() {
        for name in ["settings.json", "app.db"] {
            let f = Fixture::new();
            f.seed();
            fs::create_dir(f.target()).unwrap();
            fs::write(f.target().join(name), b"keep").unwrap();
            assert_eq!(f.run(), MigrationResult::SkippedTargetHasData);
            assert_eq!(fs::read(f.target().join(name)).unwrap(), b"keep");
            assert!(!f.target().join(MARKER).exists());
        }
    }

    #[test]
    fn skips_marker_even_without_data() {
        let f = Fixture::new();
        f.seed();
        fs::create_dir(f.target()).unwrap();
        fs::write(f.target().join(MARKER), "done").unwrap();
        assert_eq!(f.run(), MigrationResult::SkippedMarker);
        assert!(!f.target().join("app.db").exists());
    }

    #[test]
    fn skips_absent_or_empty_legacy() {
        let f = Fixture::new();
        assert_eq!(f.run(), MigrationResult::SkippedNoLegacy);
        fs::create_dir(f.legacy()).unwrap();
        assert_eq!(f.run(), MigrationResult::SkippedNoLegacy);
        assert!(!f.target().exists());
        assert!(!f.staging().exists());
    }

    #[test]
    fn copy_failure_is_atomic_and_retry_succeeds() {
        let f = Fixture::new();
        f.seed();
        let audio = f.legacy().join("recordings/nested/test.wav");
        fs::set_permissions(&audio, fs::Permissions::from_mode(0o000)).unwrap();
        let result = f.run();
        fs::set_permissions(&audio, fs::Permissions::from_mode(0o600)).unwrap();
        let MigrationResult::Failed(reason) = result else {
            panic!("必須因錄音不可讀而失敗")
        };
        assert!(reason.contains("test.wav"));
        assert!(reason.contains("複製"));
        assert!(!f.target().exists());
        assert!(!f.staging().exists());
        assert_eq!(fs::read(f.legacy().join("app.db")).unwrap(), b"fixture db");
        assert_eq!(fs::read(&audio).unwrap(), b"audio");
        assert_eq!(f.run(), MigrationResult::Migrated);
        assert_eq!(
            fs::read(f.target().join("recordings/nested/test.wav")).unwrap(),
            b"audio"
        );
    }

    #[test]
    fn preserves_misc_target_and_discards_interrupted_staging() {
        let f = Fixture::new();
        f.seed();
        fs::create_dir(f.target()).unwrap();
        fs::write(f.target().join(".DS_Store"), "keep").unwrap();
        fs::create_dir(f.staging()).unwrap();
        fs::write(f.staging().join("partial"), "bad").unwrap();
        assert_eq!(f.run(), MigrationResult::Migrated);
        let backup = fs::read_dir(&f.0)
            .unwrap()
            .map(|entry| entry.unwrap().path())
            .find(|path| {
                path.file_name()
                    .unwrap()
                    .to_string_lossy()
                    .starts_with("tw.jackle.sayit.empty-")
            })
            .unwrap();
        assert_eq!(fs::read(backup.join(".DS_Store")).unwrap(), b"keep");
        assert!(!f.target().join("partial").exists());
    }

    #[test]
    fn database_only_source_gets_settings_and_invalid_settings_fail_closed() {
        let f = Fixture::new();
        f.seed();
        fs::remove_file(f.legacy().join("settings.json")).unwrap();
        assert_eq!(f.run(), MigrationResult::Migrated);
        let settings: Value =
            serde_json::from_slice(&fs::read(f.target().join("settings.json")).unwrap()).unwrap();
        assert_eq!(
            settings,
            json!({"migrationNoticePending":true,"migratedFromLegacyId":true})
        );
        for content in ["invalid", "[]"] {
            let f = Fixture::new();
            f.seed();
            fs::write(f.legacy().join("settings.json"), content).unwrap();
            let MigrationResult::Failed(reason) = f.run() else {
                panic!("格式錯誤不得繼續啟動")
            };
            if content == "[]" {
                assert_eq!(reason, "settings.json 必須是 JSON 物件");
            } else {
                assert!(reason.contains("expected value"));
            }
            assert!(!f.target().exists());
        }
    }

    #[test]
    fn old_process_blocks_copy_for_ten_seconds_then_retry_can_migrate() {
        let f = Fixture::new();
        f.seed();
        let mut pauses = 0;
        assert_eq!(
            migrate_when_stopped(&f.legacy(), &f.target(), true, || true, || pauses += 1),
            Err("請先結束舊版 SayIt".into())
        );
        assert_eq!(pauses, 20);
        assert!(!f.staging().exists());
        assert!(!f.target().exists());
        let last_second = Fixture::new();
        last_second.seed();
        let mut final_calls = 0;
        assert_eq!(
            migrate_when_stopped(
                &last_second.legacy(),
                &last_second.target(),
                true,
                || {
                    final_calls += 1;
                    final_calls <= 20
                },
                || {}
            ),
            Ok(MigrationResult::Migrated)
        );
        assert_eq!(final_calls, 21);
        let mut calls = 0;
        assert_eq!(
            migrate_when_stopped(
                &f.legacy(),
                &f.target(),
                true,
                || {
                    calls += 1;
                    calls < 3
                },
                || {}
            ),
            Ok(MigrationResult::Migrated)
        );
        assert_eq!(calls, 3);
        assert_eq!(
            migrate_when_stopped(
                &f.legacy(),
                &f.target(),
                true,
                || panic!("已搬不檢查舊程序"),
                || panic!("已搬不等待")
            ),
            Ok(MigrationResult::SkippedMarker)
        );
    }

    #[test]
    fn rewrites_only_sibling_legacy_recording_after_source_removed() {
        let f = Fixture::new();
        f.seed();
        fs::write(f.legacy().join("recordings/test.wav"), b"retry audio").unwrap();
        assert_eq!(f.run(), MigrationResult::Migrated);
        fs::remove_dir_all(f.legacy()).unwrap();
        let old = f.legacy().join("recordings/test.wav");
        assert_eq!(
            fs::read(resolve_recording_path(&old, &f.target())).unwrap(),
            b"retry audio"
        );
        for path in [
            f.target().join("recordings/test.wav"),
            f.0.join("elsewhere/com.sayit.app/recordings/test.wav"),
            f.0.join("com.sayit.app/other/test.wav"),
            f.0.join("com.sayit.app/recordings/nested/test.wav"),
        ] {
            assert_eq!(resolve_recording_path(&path, &f.target()), path);
        }
    }

    #[test]
    fn failed_attempt_retries_or_exits_without_continuing_startup() {
        let f = Fixture::new();
        f.seed();
        let settings = f.legacy().join("settings.json");
        fs::write(&settings, "invalid").unwrap();
        let mut alerts = 0;
        assert_eq!(
            retry_migration(
                |_| Ok(f.run()),
                |reason| {
                    alerts += 1;
                    assert!(reason.starts_with("資料搬移未完成："));
                    assert!(reason.contains("expected value"));
                    assert!(!f.target().exists());
                    fs::write(&settings, "{}").unwrap();
                    true
                }
            ),
            MigrationResult::Migrated
        );
        assert_eq!(alerts, 1);
        assert!(f.target().join(MARKER).exists());
        let mut attempts = 0;
        assert_eq!(
            retry_migration(
                |_| {
                    attempts += 1;
                    Err("請先結束舊版 SayIt".into())
                },
                |reason| {
                    assert_eq!(reason, "資料搬移未完成：請先結束舊版 SayIt");
                    false
                }
            ),
            MigrationResult::Failed("請先結束舊版 SayIt".into())
        );
        assert_eq!(attempts, 1);
    }

    // 使用 macOS 系統 SQLite，避免新增任何 Cargo 依賴；保持來源連線開著以留下 WAL。
    #[link(name = "sqlite3")]
    extern "C" {
        fn sqlite3_open(path: *const std::ffi::c_char, db: *mut *mut std::ffi::c_void) -> i32;
        fn sqlite3_exec(
            db: *mut std::ffi::c_void,
            sql: *const std::ffi::c_char,
            callback: Option<
                unsafe extern "C" fn(
                    *mut std::ffi::c_void,
                    i32,
                    *mut *mut std::ffi::c_char,
                    *mut *mut std::ffi::c_char,
                ) -> i32,
            >,
            context: *mut std::ffi::c_void,
            error: *mut *mut std::ffi::c_char,
        ) -> i32;
        fn sqlite3_close(db: *mut std::ffi::c_void) -> i32;
    }

    struct Database(*mut std::ffi::c_void);
    impl Database {
        fn open(path: &Path) -> Self {
            let mut db = std::ptr::null_mut();
            let path = std::ffi::CString::new(path.as_os_str().as_encoded_bytes()).unwrap();
            assert_eq!(unsafe { sqlite3_open(path.as_ptr(), &mut db) }, 0);
            Self(db)
        }
        fn execute(&self, sql: &str) {
            let sql = std::ffi::CString::new(sql).unwrap();
            assert_eq!(
                unsafe {
                    sqlite3_exec(
                        self.0,
                        sql.as_ptr(),
                        None,
                        std::ptr::null_mut(),
                        std::ptr::null_mut(),
                    )
                },
                0
            );
        }
    }
    impl Drop for Database {
        fn drop(&mut self) {
            assert_eq!(unsafe { sqlite3_close(self.0) }, 0);
        }
    }

    #[test]
    fn wal_and_shm_are_copied_and_sqlite_reads_committed_wal_data() {
        let f = Fixture::new();
        fs::create_dir(f.legacy()).unwrap();
        let source = Database::open(&f.legacy().join("app.db"));
        source.execute("PRAGMA journal_mode=WAL; PRAGMA wal_autocheckpoint=0; CREATE TABLE evidence(value TEXT); INSERT INTO evidence VALUES ('wal-only');");
        let wal = fs::read(f.legacy().join("app.db-wal")).unwrap();
        assert!(!wal.is_empty());
        assert_eq!(f.run(), MigrationResult::Migrated);
        assert_eq!(fs::read(f.target().join("app.db-wal")).unwrap(), wal);
        assert_eq!(
            fs::read(f.target().join("app.db-shm")).unwrap(),
            fs::read(f.legacy().join("app.db-shm")).unwrap()
        );
        let target = Database::open(&f.target().join("app.db"));
        // CHECK 會使未讀到 WAL 記錄時真正失敗，而不只檢查 sqlite 開得起來。
        target.execute("CREATE TEMP TABLE assertion(value INTEGER CHECK(value = 1)); INSERT INTO assertion SELECT count(*) FROM evidence WHERE value = 'wal-only';");
    }
}
