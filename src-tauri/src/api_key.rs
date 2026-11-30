//! 金鑰來源與搬移規則；Security 呼叫僅在 macOS 編譯，測試只用替身。
#[cfg(target_os = "macos")]
mod native;

#[derive(Clone, Copy, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Provider {
    Groq,
    Openai,
    Anthropic,
    Gemini,
}

impl Provider {
    fn account(self) -> &'static str {
        match self {
            Self::Groq => "groq",
            Self::Openai => "openai",
            Self::Anthropic => "anthropic",
            Self::Gemini => "gemini",
        }
    }

    fn legacy_key(self) -> String {
        format!("{}ApiKey", self.account())
    }

    fn archived_key(self) -> &'static str {
        match self {
            Self::Groq => "apiKeyGroqLegacy",
            Self::Openai => "apiKeyOpenaiLegacy",
            Self::Anthropic => "apiKeyAnthropicLegacy",
            Self::Gemini => "apiKeyGeminiLegacy",
        }
    }
}

#[cfg_attr(test, derive(Clone, Debug))]
#[derive(PartialEq, serde::Serialize)]
#[serde(tag = "status", rename_all = "camelCase")]
pub enum KeyRead {
    Available { value: String },
    Missing,
    Error { code: i32 },
}

#[derive(Debug, PartialEq)]
enum LegacyAction {
    Keep,
    Remove,
    Conflict,
    Import,
}

// 決策不執行 I/O；各服務彼此獨立，Legacy 永不作為匯入來源。
fn select_source(read: KeyRead, legacy: Option<&str>) -> (KeyRead, LegacyAction) {
    match (read, legacy) {
        (KeyRead::Available { value }, Some(old)) => {
            let action = if value == old {
                LegacyAction::Remove
            } else {
                LegacyAction::Conflict
            };
            (KeyRead::Available { value }, action)
        }
        (KeyRead::Missing, Some(old)) => (
            KeyRead::Available { value: old.into() },
            LegacyAction::Import,
        ),
        (KeyRead::Error { .. }, Some(old)) => {
            (KeyRead::Available { value: old.into() }, LegacyAction::Keep)
        }
        (read, None) => (read, LegacyAction::Keep),
    }
}

trait Keychain {
    fn read(&self, provider: Provider) -> KeyRead;
    fn add(&self, provider: Provider, value: &str) -> Result<(), i32>;
    fn update(&self, provider: Provider, value: &str) -> Result<(), i32>;
    fn delete(&self, provider: Provider) -> Result<(), i32>;
}

trait LegacyStore {
    fn read(&self, provider: Provider) -> Option<String>;
    // 失敗時還原原欄位與 Legacy；衝突刪除與待提示標記一起儲存。
    fn apply(&self, provider: Provider, action: LegacyAction) -> Result<(), String>;
}

fn read_key(keychain: &impl Keychain, legacy: &impl LegacyStore, provider: Provider) -> KeyRead {
    // 只清除舊實作殘留的 Legacy 明文，不把它當成來源。
    let _ = legacy.apply(provider, LegacyAction::Keep);
    let old = legacy.read(provider);
    let (read, action) = select_source(keychain.read(provider), old.as_deref());
    match action {
        LegacyAction::Import => {
            // 搬移只新增、不更新：另一台剛同步來的金鑰不能被本機舊值蓋掉。
            match keychain.add(provider, old.as_deref().unwrap()) {
                Ok(()) => {
                    let confirmed = keychain.read(provider);
                    if confirmed == read {
                        let _ = legacy.apply(provider, LegacyAction::Remove);
                    }
                    if matches!(confirmed, KeyRead::Available { .. }) {
                        return confirmed;
                    }
                }
                Err(-25299) => {
                    let (current, action) = select_source(keychain.read(provider), old.as_deref());
                    if matches!(action, LegacyAction::Remove | LegacyAction::Conflict) {
                        let _ = legacy.apply(provider, action);
                    }
                    return current;
                }
                Err(_) => {}
            }
        }
        LegacyAction::Remove | LegacyAction::Conflict => {
            let _ = legacy.apply(provider, action);
        }
        LegacyAction::Keep => {}
    }
    read
}

fn set_key(
    keychain: &impl Keychain,
    legacy: &impl LegacyStore,
    provider: Provider,
    value: &str,
) -> Result<(), String> {
    let value = value.trim();
    if value.is_empty() {
        return Err("API_KEY_EMPTY".into());
    }
    match keychain.update(provider, value) {
        Err(-25300) => keychain.add(provider, value),
        result => result,
    }
    .map_err(|code| format!("KEYCHAIN_WRITE_ERROR ({code})"))?;
    match keychain.read(provider) {
        KeyRead::Available { value: confirmed } if confirmed == value => {
            legacy.apply(provider, LegacyAction::Remove)
        }
        KeyRead::Error { code } => Err(format!("KEYCHAIN_READ_ERROR ({code})")),
        _ => Err("KEYCHAIN_READBACK_MISMATCH".into()),
    }
}

fn delete_key(
    keychain: &impl Keychain,
    legacy: &impl LegacyStore,
    provider: Provider,
) -> Result<(), String> {
    // 先持久化移除匯入來源，避免本機下一次讀取把已刪金鑰重新新增。
    legacy.apply(provider, LegacyAction::Remove)?;
    keychain
        .delete(provider)
        .or_else(|code| if code == -25300 { Ok(()) } else { Err(code) })
        .map_err(|code| format!("KEYCHAIN_DELETE_ERROR ({code})"))
}

static KEY_COMMAND_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

fn with_key_lock<T>(operation: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
    let _guard = KEY_COMMAND_LOCK.lock().map_err(|_| "KEYCHAIN_LOCK_ERROR")?;
    operation()
}

trait SettingsBackend {
    fn get(&self, key: &str) -> Option<serde_json::Value>;
    fn change(&self, key: &str, value: Option<serde_json::Value>);
    fn save(&self) -> Result<(), String>;
}

#[cfg(target_os = "macos")]
impl<R: tauri::Runtime> SettingsBackend for std::sync::Arc<tauri_plugin_store::Store<R>> {
    fn get(&self, key: &str) -> Option<serde_json::Value> {
        self.as_ref().get(key)
    }
    fn change(&self, key: &str, value: Option<serde_json::Value>) {
        match value {
            Some(value) => self.as_ref().set(key, value),
            None => {
                self.as_ref().delete(key);
            }
        }
    }
    fn save(&self) -> Result<(), String> {
        self.as_ref().save().map_err(|error| error.to_string())
    }
}

struct JsonLegacy<S>(S);
impl<S: SettingsBackend> LegacyStore for JsonLegacy<S> {
    fn read(&self, provider: Provider) -> Option<String> {
        self.0
            .get(&provider.legacy_key())?
            .as_str()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_owned)
    }

    fn apply(&self, provider: Provider, action: LegacyAction) -> Result<(), String> {
        let key = provider.legacy_key();
        let keys = [
            key.as_str(),
            provider.archived_key(),
            "keychainConflictNoticePending",
        ];
        let before: Vec<_> = keys.iter().map(|key| self.0.get(key)).collect();
        if before[1].is_none() && (action == LegacyAction::Keep || before[0].is_none()) {
            return Ok(());
        }
        if action == LegacyAction::Conflict {
            self.0.change(
                "keychainConflictNoticePending",
                Some(serde_json::Value::Bool(true)),
            );
        }
        self.0.change(provider.archived_key(), None);
        if action != LegacyAction::Keep {
            self.0.change(&key, None);
        }
        if let Err(error) = self.0.save() {
            for (key, value) in keys.iter().zip(before) {
                self.0.change(key, value);
            }
            return Err(format!("SETTINGS_SAVE_ERROR: {error}"));
        }
        Ok(())
    }
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn get_api_key(app: tauri::AppHandle, provider: Provider) -> Result<KeyRead, String> {
    use tauri_plugin_store::StoreExt;
    with_key_lock(|| {
        let legacy = JsonLegacy(app.store("settings.json").map_err(|e| e.to_string())?);
        Ok(read_key(&native::SecurityKeychain, &legacy, provider))
    })
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn set_api_key(app: tauri::AppHandle, provider: Provider, value: String) -> Result<(), String> {
    use tauri_plugin_store::StoreExt;
    with_key_lock(|| {
        let legacy = JsonLegacy(app.store("settings.json").map_err(|e| e.to_string())?);
        set_key(&native::SecurityKeychain, &legacy, provider, &value)
    })
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn delete_api_key(app: tauri::AppHandle, provider: Provider) -> Result<(), String> {
    use tauri_plugin_store::StoreExt;
    with_key_lock(|| {
        let legacy = JsonLegacy(app.store("settings.json").map_err(|e| e.to_string())?);
        delete_key(&native::SecurityKeychain, &legacy, provider)
    })
}

#[cfg(target_os = "macos")]
pub fn request_key(app: tauri::AppHandle) -> Result<String, String> {
    match get_api_key(app, Provider::Groq)? {
        KeyRead::Available { value } => Ok(value),
        KeyRead::Missing => Err("API_KEY_MISSING".into()),
        KeyRead::Error { code } => Err(format!("KEYCHAIN_READ_ERROR ({code})")),
    }
}

#[cfg(target_os = "macos")]
pub fn write_ios_sync(account: &str, value: &str) -> Result<(), String> {
    native::write_sync_item(account, value)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        cell::{Cell, RefCell},
        collections::{HashMap, VecDeque},
    };

    #[derive(Default)]
    struct MemoryKeychain {
        values: RefCell<HashMap<&'static str, String>>,
        reads: RefCell<VecDeque<KeyRead>>,
        calls: RefCell<Vec<&'static str>>,
        failure: Cell<Option<i32>>,
    }
    impl Keychain for MemoryKeychain {
        fn read(&self, provider: Provider) -> KeyRead {
            self.calls.borrow_mut().push("read");
            self.reads.borrow_mut().pop_front().unwrap_or_else(|| {
                self.values
                    .borrow()
                    .get(provider.account())
                    .map(|value| KeyRead::Available {
                        value: value.clone(),
                    })
                    .unwrap_or(KeyRead::Missing)
            })
        }
        fn add(&self, provider: Provider, value: &str) -> Result<(), i32> {
            self.calls.borrow_mut().push("add");
            if let Some(code) = self.failure.get() {
                return Err(code);
            }
            let mut values = self.values.borrow_mut();
            if values.contains_key(provider.account()) {
                return Err(-25299);
            }
            values.insert(provider.account(), value.into());
            Ok(())
        }
        fn update(&self, provider: Provider, value: &str) -> Result<(), i32> {
            self.calls.borrow_mut().push("update");
            if let Some(code) = self.failure.get() {
                return Err(code);
            }
            let mut values = self.values.borrow_mut();
            let Some(current) = values.get_mut(provider.account()) else {
                return Err(-25300);
            };
            *current = value.into();
            Ok(())
        }
        fn delete(&self, provider: Provider) -> Result<(), i32> {
            self.calls.borrow_mut().push("delete");
            if let Some(code) = self.failure.get() {
                return Err(code);
            }
            self.values
                .borrow_mut()
                .remove(provider.account())
                .map(|_| ())
                .ok_or(-25300)
        }
    }
    #[derive(Default)]
    struct MemoryLegacy {
        values: RefCell<HashMap<String, String>>,
        pending: Cell<bool>,
        fail_save: Cell<bool>,
    }
    impl LegacyStore for MemoryLegacy {
        fn read(&self, provider: Provider) -> Option<String> {
            self.values.borrow().get(&provider.legacy_key()).cloned()
        }
        fn apply(&self, provider: Provider, action: LegacyAction) -> Result<(), String> {
            if self.fail_save.get() {
                return Err("SETTINGS_SAVE_ERROR".into());
            }
            self.values.borrow_mut().remove(provider.archived_key());
            if action != LegacyAction::Keep {
                self.values.borrow_mut().remove(&provider.legacy_key());
            }
            if action == LegacyAction::Conflict {
                self.pending.set(true);
            }
            Ok(())
        }
    }
    fn available(value: &str) -> KeyRead {
        KeyRead::Available {
            value: value.into(),
        }
    }
    fn fixture() -> (MemoryKeychain, MemoryLegacy) {
        let legacy = MemoryLegacy::default();
        legacy
            .values
            .borrow_mut()
            .insert("groqApiKey".into(), "local".into());
        (MemoryKeychain::default(), legacy)
    }

    #[derive(Default)]
    struct MemorySettings {
        values: RefCell<HashMap<String, serde_json::Value>>,
        fail_save: Cell<bool>,
        saved: RefCell<HashMap<String, serde_json::Value>>,
        save_calls: Cell<usize>,
    }
    impl SettingsBackend for MemorySettings {
        fn get(&self, key: &str) -> Option<serde_json::Value> {
            self.values.borrow().get(key).cloned()
        }
        fn change(&self, key: &str, value: Option<serde_json::Value>) {
            match value {
                Some(value) => {
                    self.values.borrow_mut().insert(key.into(), value);
                }
                None => {
                    self.values.borrow_mut().remove(key);
                }
            }
        }
        fn save(&self) -> Result<(), String> {
            self.save_calls.set(self.save_calls.get() + 1);
            if self.fail_save.get() {
                Err("disk full".into())
            } else {
                *self.saved.borrow_mut() = self.values.borrow().clone();
                Ok(())
            }
        }
    }

    #[test]
    fn json_adapter_restores_only_touched_fields_on_save_failure() {
        let backend = MemorySettings::default();
        let original = serde_json::json!({"groqApiKey":" local ","openaiApiKey":"other", "apiKeyGroqLegacy":"previous", "keychainConflictNoticePending":false});
        backend
            .values
            .borrow_mut()
            .extend(original.as_object().unwrap().clone());
        let legacy = JsonLegacy(backend);
        assert_eq!(legacy.read(Provider::Groq).as_deref(), Some("local"));
        assert_eq!(legacy.read(Provider::Gemini), None);
        legacy.0.fail_save.set(true);
        for action in [LegacyAction::Conflict, LegacyAction::Remove] {
            assert_eq!(
                legacy.apply(Provider::Groq, action).unwrap_err(),
                "SETTINGS_SAVE_ERROR: disk full"
            );
            assert_eq!(
                serde_json::to_value(legacy.0.values.borrow().clone()).unwrap(),
                original
            );
        }
        legacy.0.fail_save.set(false);
        legacy
            .apply(Provider::Groq, LegacyAction::Conflict)
            .unwrap();
        assert_eq!(legacy.0.get("groqApiKey"), None);
        assert_eq!(legacy.0.get("apiKeyGroqLegacy"), None);
        assert_eq!(
            legacy.0.get("keychainConflictNoticePending"),
            Some(serde_json::json!(true))
        );
        assert_eq!(
            legacy.0.get("openaiApiKey"),
            Some(serde_json::json!("other"))
        );
        let saves = legacy.0.save_calls.get();
        legacy
            .apply(Provider::Gemini, LegacyAction::Remove)
            .unwrap();
        assert_eq!(legacy.0.save_calls.get(), saves);
    }

    #[test]
    fn json_conflicts_remove_all_provider_plaintext_and_keep_notice() {
        for provider in [
            Provider::Groq,
            Provider::Openai,
            Provider::Anthropic,
            Provider::Gemini,
        ] {
            for value in ["local-secret", "cloud-secret"] {
                let keychain = MemoryKeychain::default();
                keychain
                    .values
                    .borrow_mut()
                    .insert(provider.account(), value.into());
                let legacy = JsonLegacy(MemorySettings::default());
                legacy.0.change(
                    &provider.legacy_key(),
                    Some(serde_json::json!("local-secret")),
                );
                legacy.0.change(
                    provider.archived_key(),
                    Some(serde_json::json!("archived-secret")),
                );
                legacy.0.change(
                    "keychainConflictNoticePending",
                    Some(serde_json::json!(false)),
                );
                legacy.0.change("theme", Some(serde_json::json!("dark")));
                assert_eq!(read_key(&keychain, &legacy, provider), available(value));
                assert_eq!(
                    serde_json::to_value(legacy.0.saved.borrow().clone()).unwrap(),
                    serde_json::json!({
                        "theme": "dark", "keychainConflictNoticePending": value == "cloud-secret"
                    })
                );
                assert_eq!(*keychain.calls.borrow(), ["read"]);
            }
        }
    }

    #[test]
    fn json_reads_clean_archived_keys_without_ever_importing_them() {
        for provider in [
            Provider::Groq,
            Provider::Openai,
            Provider::Anthropic,
            Provider::Gemini,
        ] {
            for (read, original, failure, expected) in [
                (KeyRead::Missing, None, None, KeyRead::Missing),
                (
                    available("cloud-secret"),
                    None,
                    None,
                    available("cloud-secret"),
                ),
                (
                    KeyRead::Error { code: -25308 },
                    None,
                    None,
                    KeyRead::Error { code: -25308 },
                ),
                (
                    KeyRead::Missing,
                    Some("local-secret"),
                    None,
                    available("local-secret"),
                ),
                (
                    KeyRead::Missing,
                    Some("local-secret"),
                    Some(-34018),
                    available("local-secret"),
                ),
                (
                    KeyRead::Error { code: -25308 },
                    Some("local-secret"),
                    None,
                    available("local-secret"),
                ),
            ] {
                let keychain = MemoryKeychain::default();
                keychain.reads.borrow_mut().push_back(read.clone());
                keychain.failure.set(failure);
                let legacy = JsonLegacy(MemorySettings::default());
                if let Some(value) = original {
                    legacy
                        .0
                        .change(&provider.legacy_key(), Some(serde_json::json!(value)));
                }
                legacy.0.change(
                    provider.archived_key(),
                    Some(serde_json::json!("archived-secret")),
                );
                legacy.0.fail_save.set(true);
                let before = legacy.0.values.borrow().clone();
                assert_eq!(read_key(&keychain, &legacy, provider), expected);
                assert_eq!(*legacy.0.values.borrow(), before);
                // 存檔失敗後重讀，仍不可把 archived-secret 當作匯入來源。
                keychain.values.borrow_mut().clear();
                keychain.reads.borrow_mut().clear();
                keychain.reads.borrow_mut().push_back(read.clone());
                keychain.calls.borrow_mut().clear();
                legacy.0.fail_save.set(false);
                assert_eq!(read_key(&keychain, &legacy, provider), expected);
                assert_eq!(legacy.0.get(provider.archived_key()), None);
                assert!(!serde_json::to_string(&*legacy.0.saved.borrow())
                    .unwrap()
                    .contains("archived-secret"));
                assert!(!keychain
                    .values
                    .borrow()
                    .values()
                    .any(|value| value == "archived-secret"));
                assert_eq!(legacy.0.get("keychainConflictNoticePending"), None);
                if original.is_none() {
                    assert_eq!(*keychain.calls.borrow(), ["read"]);
                }
                if failure.is_some()
                    || (original.is_some() && matches!(read, KeyRead::Error { .. }))
                {
                    // 讀取失敗／搬移失敗的原欄位不能因清理 Legacy 被刪掉。
                    assert_eq!(
                        legacy.0.get(&provider.legacy_key()),
                        Some(serde_json::json!("local-secret"))
                    );
                }
            }
        }
    }

    #[test]
    fn json_reads_without_cleanup_do_not_save_settings() {
        for (read, original) in [
            (KeyRead::Missing, None),
            (available("cloud"), None),
            (KeyRead::Error { code: -25308 }, Some("local")),
        ] {
            let keychain = MemoryKeychain::default();
            keychain.reads.borrow_mut().push_back(read);
            let legacy = JsonLegacy(MemorySettings::default());
            if let Some(value) = original {
                legacy
                    .0
                    .change(&Provider::Groq.legacy_key(), Some(serde_json::json!(value)));
            }
            read_key(&keychain, &legacy, Provider::Groq);
            assert_eq!(legacy.0.save_calls.get(), 0);
        }
    }

    #[test]
    fn json_set_and_delete_clear_archived_keys_and_retry_save_failure() {
        for provider in [
            Provider::Groq,
            Provider::Openai,
            Provider::Anthropic,
            Provider::Gemini,
        ] {
            for has_original in [false, true] {
                for is_delete in [false, true] {
                    let keychain = MemoryKeychain::default();
                    keychain
                        .values
                        .borrow_mut()
                        .insert(provider.account(), "current-secret".into());
                    let legacy = JsonLegacy(MemorySettings::default());
                    if has_original {
                        legacy.0.change(
                            &provider.legacy_key(),
                            Some(serde_json::json!("local-secret")),
                        );
                    }
                    legacy.0.change(
                        provider.archived_key(),
                        Some(serde_json::json!("archived-secret")),
                    );
                    legacy.0.change("theme", Some(serde_json::json!("dark")));
                    let before = legacy.0.values.borrow().clone();
                    legacy.0.fail_save.set(true);
                    let operation = || {
                        if is_delete {
                            delete_key(&keychain, &legacy, provider)
                        } else {
                            set_key(&keychain, &legacy, provider, "new-secret")
                        }
                    };
                    assert_eq!(operation().unwrap_err(), "SETTINGS_SAVE_ERROR: disk full");
                    assert_eq!(*legacy.0.values.borrow(), before);
                    if is_delete {
                        assert!(keychain.calls.borrow().is_empty());
                    }
                    legacy.0.fail_save.set(false);
                    assert_eq!(operation(), Ok(()));
                    assert_eq!(
                        serde_json::to_value(legacy.0.saved.borrow().clone()).unwrap(),
                        serde_json::json!({"theme":"dark"})
                    );
                    assert_eq!(
                        keychain.read(provider),
                        if is_delete {
                            KeyRead::Missing
                        } else {
                            available("new-secret")
                        }
                    );
                }
            }
        }
    }

    #[test]
    fn concurrent_window_commands_do_not_overlap() {
        use std::{sync::mpsc, thread, time::Duration};
        let (first_entered, entered) = mpsc::channel();
        let (release, wait_release) = mpsc::channel();
        let (second_started, started) = mpsc::channel();
        let (second_entered, second) = mpsc::channel();
        let first = thread::spawn(move || {
            with_key_lock(|| {
                first_entered.send(()).unwrap();
                wait_release.recv().unwrap();
                Ok(())
            })
        });
        entered.recv().unwrap();
        let next = thread::spawn(move || {
            second_started.send(()).unwrap();
            with_key_lock(|| {
                second_entered.send(()).unwrap();
                Ok(())
            })
        });
        started.recv().unwrap();
        let blocked = second.recv_timeout(Duration::from_millis(30)).is_err();
        release.send(()).unwrap();
        assert!(blocked, "第一個視窗仍在搬移時，第二個視窗不能更新／刪除");
        second.recv_timeout(Duration::from_secs(2)).unwrap();
        assert!(first.join().unwrap().is_ok());
        assert!(next.join().unwrap().is_ok());
    }

    #[test]
    fn source_table_and_provider_contract() {
        for (read, old, expected, action) in [
            (
                KeyRead::Missing,
                Some("local"),
                available("local"),
                LegacyAction::Import,
            ),
            (
                available("local"),
                Some("local"),
                available("local"),
                LegacyAction::Remove,
            ),
            (
                available("cloud"),
                Some("local"),
                available("cloud"),
                LegacyAction::Conflict,
            ),
            (
                KeyRead::Error { code: -25308 },
                Some("local"),
                available("local"),
                LegacyAction::Keep,
            ),
            (
                KeyRead::Error { code: -34018 },
                None,
                KeyRead::Error { code: -34018 },
                LegacyAction::Keep,
            ),
            (KeyRead::Missing, None, KeyRead::Missing, LegacyAction::Keep),
            (
                available("cloud"),
                None,
                available("cloud"),
                LegacyAction::Keep,
            ),
        ] {
            assert_eq!(select_source(read, old), (expected, action));
        }
        for (provider, account, archive) in [
            (Provider::Groq, "groq", "apiKeyGroqLegacy"),
            (Provider::Openai, "openai", "apiKeyOpenaiLegacy"),
            (Provider::Anthropic, "anthropic", "apiKeyAnthropicLegacy"),
            (Provider::Gemini, "gemini", "apiKeyGeminiLegacy"),
        ] {
            assert_eq!(provider.account(), account);
            assert_eq!(provider.legacy_key(), format!("{account}ApiKey"));
            assert_eq!(provider.archived_key(), archive);
            assert!(serde_json::from_str::<Provider>(&format!("\"{account}\"")).is_ok());
        }
        assert!(serde_json::from_str::<Provider>("\"other\"").is_err());
        assert_eq!(
            serde_json::to_value(KeyRead::Error { code: -25308 }).unwrap(),
            serde_json::json!({"status":"error","code":-25308})
        );
        assert_eq!(
            serde_json::to_value(available("key")).unwrap(),
            serde_json::json!({"status":"available","value":"key"})
        );
        assert_eq!(
            serde_json::to_value(KeyRead::Missing).unwrap(),
            serde_json::json!({"status":"missing"})
        );
    }

    #[test]
    fn import_requires_write_and_equal_readback_before_removal() {
        for confirmation in [
            available("local"),
            available("different"),
            KeyRead::Missing,
            KeyRead::Error { code: -25308 },
        ] {
            let (keychain, legacy) = fixture();
            keychain
                .reads
                .borrow_mut()
                .extend([KeyRead::Missing, confirmation.clone()]);
            let result = read_key(&keychain, &legacy, Provider::Groq);
            assert_eq!(
                result,
                if matches!(confirmation, KeyRead::Available { .. }) {
                    confirmation.clone()
                } else {
                    available("local")
                }
            );
            assert_eq!(
                legacy.read(Provider::Groq).is_none(),
                confirmation == available("local")
            );
            assert_eq!(*keychain.calls.borrow(), ["read", "add", "read"]);
        }
        let (keychain, legacy) = fixture();
        keychain.failure.set(Some(-34018));
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
        assert_eq!(legacy.read(Provider::Groq).as_deref(), Some("local"));
        assert_eq!(*keychain.calls.borrow(), ["read", "add"]);
    }

    #[test]
    fn existing_cloud_value_wins_and_conflict_removes_local_plaintext() {
        for value in ["local", "cloud"] {
            let (keychain, legacy) = fixture();
            keychain.values.borrow_mut().insert("groq", value.into());
            assert_eq!(
                read_key(&keychain, &legacy, Provider::Groq),
                available(value)
            );
            assert!(legacy.read(Provider::Groq).is_none());
            assert_eq!(
                legacy
                    .values
                    .borrow()
                    .get("apiKeyGroqLegacy")
                    .map(String::as_str),
                None
            );
            assert_eq!(legacy.pending.get(), value == "cloud");
            assert_eq!(*keychain.calls.borrow(), ["read"]);
            keychain.values.borrow_mut().clear();
            assert_eq!(
                read_key(&keychain, &legacy, Provider::Groq),
                KeyRead::Missing
            );
            assert!(!keychain.calls.borrow().contains(&"add"));
        }
    }

    #[test]
    fn duplicate_during_import_never_overwrites_remote_update() {
        let (keychain, legacy) = fixture();
        keychain
            .values
            .borrow_mut()
            .insert("groq", "arrived-from-cloud".into());
        keychain.reads.borrow_mut().push_back(KeyRead::Missing);
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("arrived-from-cloud")
        );
        assert!(legacy.values.borrow().is_empty());
        assert!(legacy.pending.get());
        assert_eq!(*keychain.calls.borrow(), ["read", "add", "read"]);
    }

    #[test]
    fn providers_are_independent_and_errors_keep_json() {
        let (keychain, legacy) = fixture();
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
        legacy
            .values
            .borrow_mut()
            .insert("openaiApiKey".into(), "openai-local".into());
        keychain
            .reads
            .borrow_mut()
            .push_back(KeyRead::Error { code: -25308 });
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Openai),
            available("openai-local")
        );
        assert!(legacy.read(Provider::Groq).is_none());
        assert_eq!(
            legacy.read(Provider::Openai).as_deref(),
            Some("openai-local")
        );
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Openai),
            available("openai-local")
        );
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
    }

    #[test]
    fn failed_json_save_and_interrupted_import_are_retryable() {
        let (keychain, legacy) = fixture();
        legacy.fail_save.set(true);
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
        assert_eq!(legacy.read(Provider::Groq).as_deref(), Some("local"));
        legacy.fail_save.set(false);
        // 等同在 Add 後、清 JSON 前退出；重啟再讀會完成清理。
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
        assert!(legacy.read(Provider::Groq).is_none());
        assert_eq!(
            keychain
                .calls
                .borrow()
                .iter()
                .filter(|&&c| c == "add")
                .count(),
            1
        );
    }

    #[test]
    fn r2_known_limit_remote_deletion_after_failed_cleanup_reimports_json() {
        let (keychain, legacy) = fixture();
        legacy.fail_save.set(true);
        read_key(&keychain, &legacy, Provider::Groq);
        keychain.values.borrow_mut().clear(); // 模擬另一台同步刪除
        legacy.fail_save.set(false);
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            available("local")
        );
        assert_eq!(
            keychain
                .calls
                .borrow()
                .iter()
                .filter(|&&c| c == "add")
                .count(),
            2
        );
    }

    #[test]
    fn set_uses_update_or_add_and_checks_readback_and_errors() {
        let (keychain, legacy) = fixture();
        assert_eq!(
            set_key(&keychain, &legacy, Provider::Groq, "  new  "),
            Ok(())
        );
        assert_eq!(*keychain.calls.borrow(), ["update", "add", "read"]);
        assert!(legacy.read(Provider::Groq).is_none());
        keychain.calls.borrow_mut().clear();
        assert_eq!(set_key(&keychain, &legacy, Provider::Groq, "newer"), Ok(()));
        assert_eq!(*keychain.calls.borrow(), ["update", "read"]);
        assert_eq!(keychain.values.borrow()["groq"], "newer");
        for (confirmation, expected) in [
            (available("other"), "KEYCHAIN_READBACK_MISMATCH"),
            (KeyRead::Missing, "KEYCHAIN_READBACK_MISMATCH"),
            (
                KeyRead::Error { code: -25308 },
                "KEYCHAIN_READ_ERROR (-25308)",
            ),
        ] {
            let (keychain, legacy) = fixture();
            keychain.reads.borrow_mut().push_back(confirmation);
            assert_eq!(
                set_key(&keychain, &legacy, Provider::Groq, "new").unwrap_err(),
                expected
            );
            assert!(legacy.read(Provider::Groq).is_some());
        }
        keychain.failure.set(Some(-34018));
        assert_eq!(
            set_key(&keychain, &legacy, Provider::Groq, "new").unwrap_err(),
            "KEYCHAIN_WRITE_ERROR (-34018)"
        );
        assert_eq!(
            set_key(&keychain, &legacy, Provider::Groq, "  ").unwrap_err(),
            "API_KEY_EMPTY"
        );
        legacy.fail_save.set(true);
        keychain.failure.set(None);
        assert_eq!(
            set_key(&keychain, &legacy, Provider::Groq, "key").unwrap_err(),
            "SETTINGS_SAVE_ERROR"
        );
    }

    #[test]
    fn delete_first_removes_json_and_never_calls_keychain_if_save_fails() {
        let (keychain, legacy) = fixture();
        legacy.fail_save.set(true);
        assert_eq!(
            delete_key(&keychain, &legacy, Provider::Groq).unwrap_err(),
            "SETTINGS_SAVE_ERROR"
        );
        assert!(keychain.calls.borrow().is_empty());
        legacy.fail_save.set(false);
        assert_eq!(delete_key(&keychain, &legacy, Provider::Groq), Ok(()));
        assert!(legacy.read(Provider::Groq).is_none());
        assert_eq!(
            read_key(&keychain, &legacy, Provider::Groq),
            KeyRead::Missing
        );
        keychain.failure.set(Some(-25308));
        assert_eq!(
            delete_key(&keychain, &legacy, Provider::Groq).unwrap_err(),
            "KEYCHAIN_DELETE_ERROR (-25308)"
        );
    }
}
