//! Fn 觸發鍵與 macOS 內建聽寫的衝突偵測與修正（docs/plan-fn-dictation-conflict.md）。
//!
//! SayIt 的 CGEventTap 是 ListenOnly，不吃 Fn 事件；系統把 🌐/Fn 設為「開始聽寫」或聽寫快捷鍵
//! 設為按 Fn 時，同一次操作會讓系統聽寫和 SayIt 各輸出一段，看起來像「輸出重複兩次」。
//!
//! 只辨識已確認的編碼，認不出的一律回報 unknown，不顯示警告也不寫入：
//! - `com.apple.HIToolbox` `AppleFnUsageType == 3`：按 🌐 鍵＝開始聽寫
//! - `com.apple.symbolichotkeys` `AppleSymbolicHotKeys.164`（聽寫快捷鍵）enabled、`type == "modifier"`、
//!   `parameters[0] == 0x800000`（只有 Fn 的修飾鍵遮罩）

use serde::{Deserialize, Serialize};

/// 按 🌐 鍵的動作值：0 無動作、1 切換輸入來源、2 表情符號、3 開始聽寫
#[cfg(any(target_os = "macos", test))]
const FN_USAGE_START_DICTATION: i64 = 3;
#[cfg(any(target_os = "macos", test))]
const FN_USAGE_DO_NOTHING: i64 = 0;
/// NSEventModifierFlagFunction
#[cfg(any(target_os = "macos", test))]
const FN_MODIFIER_MASK: i64 = 0x80_0000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum ConflictStatus {
    /// 至少一項確認會讓 Fn 觸發系統聽寫
    Conflict,
    /// 兩項都讀到且都不衝突
    Clear,
    /// 有任一項讀不到或編碼認不出，且沒有確認的衝突
    Unknown,
    /// 非 macOS
    #[cfg_attr(target_os = "macos", allow(dead_code))]
    NotApplicable,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FnDictationConflictPayload {
    pub status: ConflictStatus,
    pub fn_starts_dictation: bool,
    pub dictation_shortcut_uses_fn: bool,
}

/// 單項判定結果
#[cfg(any(target_os = "macos", test))]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Check {
    Conflict,
    Clear,
    Unknown,
}

#[cfg(any(target_os = "macos", test))]
#[derive(Debug, Clone, Deserialize, PartialEq)]
struct HotkeyValue {
    parameters: Vec<i64>,
    #[serde(rename = "type")]
    kind: String,
}

#[cfg(any(target_os = "macos", test))]
#[derive(Debug, Clone, Deserialize, PartialEq)]
struct HotkeyEntry {
    enabled: bool,
    value: Option<HotkeyValue>,
}

/// `defaults read com.apple.HIToolbox AppleFnUsageType` 的輸出 → 判定。
/// 讀不到（None）時系統用預設值，預設值不是「開始聽寫」才算安全，但跨版本不保證，回 Unknown。
#[cfg(any(target_os = "macos", test))]
fn classify_fn_usage(raw: Option<&str>) -> Check {
    match raw.map(str::trim).map(str::parse::<i64>) {
        Some(Ok(FN_USAGE_START_DICTATION)) => Check::Conflict,
        Some(Ok(0..=2)) => Check::Clear,
        _ => Check::Unknown,
    }
}

/// 聽寫快捷鍵 164 的 JSON → 判定。None 表示沒有這個鍵（使用者沒改過，用系統預設）。
#[cfg(any(target_os = "macos", test))]
fn classify_dictation_shortcut(json: Option<&str>) -> Check {
    let Some(json) = json else {
        return Check::Unknown;
    };
    let Ok(entry) = serde_json::from_str::<HotkeyEntry>(json) else {
        return Check::Unknown;
    };
    if !entry.enabled {
        return Check::Clear;
    }
    match entry.value {
        Some(v) if v.kind == "modifier" => match v.parameters.first() {
            Some(&FN_MODIFIER_MASK) => Check::Conflict,
            Some(_) => Check::Clear,
            None => Check::Unknown,
        },
        Some(v) if v.kind == "standard" => Check::Clear,
        _ => Check::Unknown,
    }
}

#[cfg(any(target_os = "macos", test))]
fn combine(fn_usage: Check, shortcut: Check) -> FnDictationConflictPayload {
    let status = if fn_usage == Check::Conflict || shortcut == Check::Conflict {
        ConflictStatus::Conflict
    } else if fn_usage == Check::Clear && shortcut == Check::Clear {
        ConflictStatus::Clear
    } else {
        ConflictStatus::Unknown
    };
    FnDictationConflictPayload {
        status,
        fn_starts_dictation: fn_usage == Check::Conflict,
        dictation_shortcut_uses_fn: shortcut == Check::Conflict,
    }
}

/// 停用 164 時寫回的 plist XML：保留原本的 value，只把 enabled 改成 false
#[cfg(any(target_os = "macos", test))]
fn disabled_shortcut_xml(value: &HotkeyValue) -> String {
    let params: String = value
        .parameters
        .iter()
        .map(|p| format!("<integer>{p}</integer>"))
        .collect();
    format!(
        "<dict><key>enabled</key><false/><key>value</key><dict><key>parameters</key><array>{params}</array><key>type</key><string>{}</string></dict></dict>",
        value.kind
    )
}

#[cfg(target_os = "macos")]
mod macos {
    use super::*;
    use std::io::Write;
    use std::process::{Command, Stdio};

    const DEFAULTS: &str = "/usr/bin/defaults";
    const PLUTIL: &str = "/usr/bin/plutil";
    const ACTIVATE_SETTINGS: &str =
        "/System/Library/PrivateFrameworks/SystemAdministration.framework/Resources/activateSettings";

    fn run(cmd: &str, args: &[&str]) -> Result<String, String> {
        let out = Command::new(cmd)
            .args(args)
            .output()
            .map_err(|e| format!("{cmd}: {e}"))?;
        if !out.status.success() {
            return Err(format!(
                "{cmd} {}: exit {:?} {}",
                args.join(" "),
                out.status.code(),
                String::from_utf8_lossy(&out.stderr).trim()
            ));
        }
        Ok(String::from_utf8_lossy(&out.stdout).into_owned())
    }

    pub(super) fn read_fn_usage() -> Option<String> {
        run(DEFAULTS, &["read", "com.apple.HIToolbox", "AppleFnUsageType"]).ok()
    }

    /// 經 cfprefsd 匯出（不直接讀可能過期的 plist 檔），只取 164 轉 JSON
    pub(super) fn read_dictation_shortcut_json() -> Option<String> {
        let exported = Command::new(DEFAULTS)
            .args(["export", "com.apple.symbolichotkeys", "-"])
            .output()
            .ok()
            .filter(|o| o.status.success())?;
        let mut child = Command::new(PLUTIL)
            .args(["-extract", "AppleSymbolicHotKeys.164", "json", "-o", "-", "-"])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .ok()?;
        child.stdin.take()?.write_all(&exported.stdout).ok()?;
        let out = child.wait_with_output().ok()?;
        out.status
            .success()
            .then(|| String::from_utf8_lossy(&out.stdout).into_owned())
    }

    pub(super) fn current() -> FnDictationConflictPayload {
        combine(
            classify_fn_usage(read_fn_usage().as_deref()),
            classify_dictation_shortcut(read_dictation_shortcut_json().as_deref()),
        )
    }

    /// 只改確認衝突的那幾項；任一步失敗都回報，已成功的不回滾（各項獨立、皆為關閉 Fn 聽寫）
    pub(super) fn resolve() -> Result<FnDictationConflictPayload, String> {
        let mut errors = Vec::new();

        if classify_fn_usage(read_fn_usage().as_deref()) == Check::Conflict {
            let value = FN_USAGE_DO_NOTHING.to_string();
            if let Err(e) = run(
                DEFAULTS,
                &["write", "com.apple.HIToolbox", "AppleFnUsageType", "-int", &value],
            ) {
                errors.push(e);
            }
        }

        let shortcut_json = read_dictation_shortcut_json();
        if classify_dictation_shortcut(shortcut_json.as_deref()) == Check::Conflict {
            let value = shortcut_json
                .as_deref()
                .and_then(|j| serde_json::from_str::<HotkeyEntry>(j).ok())
                .and_then(|e| e.value);
            match value {
                Some(v) => {
                    let xml = disabled_shortcut_xml(&v);
                    // -dict-add 只換 164 這一個鍵，不覆寫其他快捷鍵
                    if let Err(e) = run(
                        DEFAULTS,
                        &["write", "com.apple.symbolichotkeys", "AppleSymbolicHotKeys", "-dict-add", "164", &xml],
                    ) {
                        errors.push(e);
                    }
                }
                None => errors.push("dictation shortcut value unreadable".to_string()),
            }
        }

        // 讓系統立即套用；失敗時偏好已寫入但未必生效，照實回報
        if let Err(e) = run(ACTIVATE_SETTINGS, &["-u"]) {
            errors.push(e);
        }

        let after = current();
        if after.status == ConflictStatus::Conflict {
            errors.push("conflict still present after writing settings".to_string());
        }
        log::info!(
            "[fn-dictation] resolve done status={:?} errors={}",
            after.status,
            errors.len()
        );
        if errors.is_empty() {
            Ok(after)
        } else {
            Err(errors.join("; "))
        }
    }

    pub(super) fn open_keyboard_settings() -> Result<(), String> {
        run(
            "/usr/bin/open",
            &["x-apple.systempreferences:com.apple.Keyboard-Settings.extension"],
        )
        .map(|_| ())
    }
}

#[tauri::command]
pub async fn get_fn_dictation_conflict() -> FnDictationConflictPayload {
    #[cfg(target_os = "macos")]
    {
        tauri::async_runtime::spawn_blocking(macos::current)
            .await
            .unwrap_or(FnDictationConflictPayload {
                status: ConflictStatus::Unknown,
                fn_starts_dictation: false,
                dictation_shortcut_uses_fn: false,
            })
    }
    #[cfg(not(target_os = "macos"))]
    {
        FnDictationConflictPayload {
            status: ConflictStatus::NotApplicable,
            fn_starts_dictation: false,
            dictation_shortcut_uses_fn: false,
        }
    }
}

#[tauri::command]
pub async fn resolve_fn_dictation_conflict() -> Result<FnDictationConflictPayload, String> {
    #[cfg(target_os = "macos")]
    {
        tauri::async_runtime::spawn_blocking(macos::resolve)
            .await
            .map_err(|e| e.to_string())?
    }
    #[cfg(not(target_os = "macos"))]
    {
        Ok(FnDictationConflictPayload {
            status: ConflictStatus::NotApplicable,
            fn_starts_dictation: false,
            dictation_shortcut_uses_fn: false,
        })
    }
}

#[tauri::command]
pub fn open_keyboard_settings() -> Result<(), String> {
    #[cfg(target_os = "macos")]
    {
        macos::open_keyboard_settings()
    }
    #[cfg(not(target_os = "macos"))]
    {
        Err("not supported".to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FN_ONLY: &str =
        r#"{"enabled":true,"value":{"parameters":[8388608,4286578687],"type":"modifier"}}"#;

    #[test]
    fn fn_usage_values() {
        assert_eq!(classify_fn_usage(Some("3\n")), Check::Conflict);
        assert_eq!(classify_fn_usage(Some("0\n")), Check::Clear);
        assert_eq!(classify_fn_usage(Some("2")), Check::Clear);
        assert_eq!(classify_fn_usage(Some("7")), Check::Unknown);
        assert_eq!(classify_fn_usage(Some("abc")), Check::Unknown);
        assert_eq!(classify_fn_usage(None), Check::Unknown);
    }

    #[test]
    fn dictation_shortcut_fn_only_is_conflict() {
        assert_eq!(classify_dictation_shortcut(Some(FN_ONLY)), Check::Conflict);
    }

    #[test]
    fn dictation_shortcut_disabled_or_other_modifier_is_clear() {
        let disabled = FN_ONLY.replace("true", "false");
        assert_eq!(classify_dictation_shortcut(Some(&disabled)), Check::Clear);
        // Control（0x40000）雙按
        let control =
            r#"{"enabled":true,"value":{"parameters":[262144,4294705151],"type":"modifier"}}"#;
        assert_eq!(classify_dictation_shortcut(Some(control)), Check::Clear);
        let standard =
            r#"{"enabled":true,"value":{"parameters":[65535,96,9961472],"type":"standard"}}"#;
        assert_eq!(classify_dictation_shortcut(Some(standard)), Check::Clear);
    }

    #[test]
    fn dictation_shortcut_unrecognized_is_unknown() {
        assert_eq!(classify_dictation_shortcut(None), Check::Unknown);
        assert_eq!(classify_dictation_shortcut(Some("not json")), Check::Unknown);
        let weird = r#"{"enabled":true,"value":{"parameters":[],"type":"modifier"}}"#;
        assert_eq!(classify_dictation_shortcut(Some(weird)), Check::Unknown);
        let other = r#"{"enabled":true,"value":{"parameters":[1],"type":"mystery"}}"#;
        assert_eq!(classify_dictation_shortcut(Some(other)), Check::Unknown);
    }

    #[test]
    fn combine_prefers_conflict_then_unknown() {
        let p = combine(Check::Conflict, Check::Unknown);
        assert_eq!(p.status, ConflictStatus::Conflict);
        assert!(p.fn_starts_dictation && !p.dictation_shortcut_uses_fn);
        assert_eq!(combine(Check::Clear, Check::Clear).status, ConflictStatus::Clear);
        assert_eq!(combine(Check::Clear, Check::Unknown).status, ConflictStatus::Unknown);
    }

    #[test]
    fn disabled_xml_keeps_original_value() {
        let entry: HotkeyEntry = serde_json::from_str(FN_ONLY).unwrap();
        let xml = disabled_shortcut_xml(entry.value.as_ref().unwrap());
        assert_eq!(
            xml,
            "<dict><key>enabled</key><false/><key>value</key><dict><key>parameters</key><array><integer>8388608</integer><integer>4286578687</integer></array><key>type</key><string>modifier</string></dict></dict>"
        );
    }
}
