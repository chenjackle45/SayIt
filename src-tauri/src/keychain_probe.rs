//! 僅供實驗打包使用；固定哨兵與正式設定、金鑰完全分離。
use core_foundation::{
    array::CFArray,
    base::{CFRelease, CFType, CFTypeRef, TCFType},
    boolean::CFBoolean,
    data::CFData,
    dictionary::{CFDictionary, CFDictionaryRef},
    string::{CFString, CFStringRef},
};
use serde_json::{json, Value};
use std::ptr;

const SENTINEL: &[u8] = b"SayIt non-secret keychain experiment sentinel v1";

#[link(name = "Security", kind = "framework")]
extern "C" {
    static kSecClass: CFStringRef;
    static kSecClassGenericPassword: CFStringRef;
    static kSecUseDataProtectionKeychain: CFStringRef;
    static kSecAttrAccessGroup: CFStringRef;
    static kSecAttrService: CFStringRef;
    static kSecAttrAccount: CFStringRef;
    static kSecAttrSynchronizable: CFStringRef;
    static kSecValueData: CFStringRef;
    static kSecReturnData: CFStringRef;
    fn SecItemAdd(attributes: CFDictionaryRef, result: *mut CFTypeRef) -> i32;
    fn SecItemCopyMatching(query: CFDictionaryRef, result: *mut CFTypeRef) -> i32;
    fn SecItemDelete(query: CFDictionaryRef) -> i32;
    fn SecTaskCreateFromSelf(allocator: CFTypeRef) -> CFTypeRef;
    fn SecTaskCopyValueForEntitlement(
        task: CFTypeRef,
        entitlement: CFStringRef,
        error: *mut CFTypeRef,
    ) -> CFTypeRef;
}

pub(super) fn parse_mode(args: impl IntoIterator<Item = String>) -> Option<&'static str> {
    let args: Vec<_> = args.into_iter().collect();
    if args.iter().any(|arg| arg == "--keychain-probe-cleanup") {
        Some("cleanup")
    } else if args.iter().any(|arg| arg == "--keychain-probe") {
        Some("probe")
    } else {
        None
    }
}

fn status_name(status: i32) -> &'static str {
    match status {
        0 => "errSecSuccess",
        -4 => "errSecUnimplemented",
        -50 => "errSecParam",
        -108 => "errSecAllocate",
        -25291 => "errSecNotAvailable",
        -25293 => "errSecAuthFailed",
        -25299 => "errSecDuplicateItem",
        -25300 => "errSecItemNotFound",
        -25308 => "errSecInteractionNotAllowed",
        -26275 => "errSecDecode",
        -34018 => "errSecMissingEntitlement",
        _ => "unknownOSStatus",
    }
}

fn access_group(override_group: Option<String>) -> Option<String> {
    if let Some(group) = override_group {
        return Some(group);
    }
    // Create/Copy 的結果各自持有一次所有權；NULL 是未簽章程式的正常結果。
    unsafe {
        let task = SecTaskCreateFromSelf(ptr::null());
        if task.is_null() {
            return None;
        }
        let value = SecTaskCopyValueForEntitlement(
            task,
            CFString::new("keychain-access-groups").as_concrete_TypeRef(),
            ptr::null_mut(),
        );
        CFRelease(task);
        if value.is_null() {
            return None;
        }
        let value = CFType::wrap_under_create_rule(value);
        let groups = value.downcast::<CFArray>()?;
        let first = groups.get(0)?;
        CFType::wrap_under_get_rule(*first)
            .downcast::<CFString>()
            .map(|group| group.to_string())
    }
}

fn item_attributes(
    group: &str,
    account: &str,
    sync: bool,
    operation: &str,
) -> Vec<(CFString, CFType)> {
    // Security 的全域常數為有效 CFString；dictionary 保留鍵和值的所有權。
    unsafe {
        let mut attributes = vec![
            (
                CFString::wrap_under_get_rule(kSecClass),
                CFString::wrap_under_get_rule(kSecClassGenericPassword).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecUseDataProtectionKeychain),
                CFBoolean::true_value().as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrAccessGroup),
                CFString::new(group).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrService),
                CFString::new("com.sayit.app.probe").as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrAccount),
                CFString::new(account).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrSynchronizable),
                CFBoolean::from(sync).as_CFType(),
            ),
        ];
        if operation == "add" {
            attributes.push((
                CFString::wrap_under_get_rule(kSecValueData),
                CFData::from_buffer(SENTINEL).as_CFType(),
            ));
        } else if operation == "read" {
            attributes.push((
                CFString::wrap_under_get_rule(kSecReturnData),
                CFBoolean::true_value().as_CFType(),
            ));
        }
        attributes
    }
}

fn operate(group: &str, account: &str, sync: bool, operation: &str) -> Value {
    let attributes = item_attributes(group, account, sync, operation);
    unsafe {
        let query = CFDictionary::from_CFType_pairs(&attributes);
        let mut data = ptr::null();
        let status = match operation {
            "add" => SecItemAdd(query.as_concrete_TypeRef(), ptr::null_mut()),
            "delete" => SecItemDelete(query.as_concrete_TypeRef()),
            _ => SecItemCopyMatching(query.as_concrete_TypeRef(), &mut data),
        };
        let matches = if data.is_null() {
            false
        } else {
            CFType::wrap_under_create_rule(data)
                .downcast::<CFData>()
                .is_some_and(|data| data.bytes() == SENTINEL)
        };
        json!({"account": account, "operation": operation, "status": status,
            "name": status_name(status), "matches_sentinel": matches})
    }
}

pub(super) fn run_probe(mode: &str, override_group: Option<String>) -> Value {
    match access_group(override_group) {
        Some(group) => probe_group(mode, &group, operate),
        None => json!({"mode": mode, "success": false, "access_group": null, "steps": [],
            "error": "未取得 keychain-access-groups；請使用實驗簽章版或設定 SAYIT_KEYCHAIN_GROUP"}),
    }
}

fn probe_group(
    mode: &str,
    group: &str,
    mut operate: impl FnMut(&str, &str, bool, &str) -> Value,
) -> Value {
    let mut steps = Vec::new();
    let success = if mode == "cleanup" {
        steps.push(operate(group, "sync-sentinel", true, "delete"));
        steps.push(operate(group, "sync-sentinel", true, "read"));
        matches!(steps[0]["status"].as_i64(), Some(0 | -25300)) && steps[1]["status"] == -25300
    } else {
        for operation in ["add", "read", "delete", "read"] {
            steps.push(operate(group, "local-sentinel", false, operation));
        }
        for operation in ["add", "read"] {
            steps.push(operate(group, "sync-sentinel", true, operation));
        }
        steps[0]["status"] == 0
            && steps[1]["status"] == 0
            && steps[1]["matches_sentinel"] == true
            && steps[2]["status"] == 0
            && steps[3]["status"] == -25300
            && matches!(steps[4]["status"].as_i64(), Some(0 | -25299))
            && steps[5]["status"] == 0
            && steps[5]["matches_sentinel"] == true
    };
    json!({"mode": mode, "access_group": group, "success": success, "steps": steps,
        "cross_device": "未驗證"})
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn flags_require_exact_opt_in_and_cleanup_takes_precedence() {
        for (args, expected) in [
            (vec![], None),
            (vec!["--other"], None),
            (vec!["--keychain-probe=true"], None),
            (vec!["--keychain-probe"], Some("probe")),
            (vec!["--keychain-probe-cleanup"], Some("cleanup")),
            (
                vec!["--keychain-probe", "--keychain-probe-cleanup"],
                Some("cleanup"),
            ),
        ] {
            assert_eq!(parse_mode(args.into_iter().map(String::from)), expected);
        }
    }

    #[test]
    fn status_names_preserve_known_errors_and_unknown_numbers() {
        for (status, name) in [
            (0, "errSecSuccess"),
            (-4, "errSecUnimplemented"),
            (-50, "errSecParam"),
            (-108, "errSecAllocate"),
            (-25291, "errSecNotAvailable"),
            (-25293, "errSecAuthFailed"),
            (-25299, "errSecDuplicateItem"),
            (-25300, "errSecItemNotFound"),
            (-25308, "errSecInteractionNotAllowed"),
            (-26275, "errSecDecode"),
            (-34018, "errSecMissingEntitlement"),
            (42, "unknownOSStatus"),
        ] {
            assert_eq!(status_name(status), name);
        }
    }

    #[test]
    fn unsigned_security_calls_report_errors_as_one_line_json_without_panicking() {
        // 不使用正式群組，也不讀環境變數；未授權的測試群組必須失敗。
        for mode in ["probe", "cleanup"] {
            let report = probe_group(mode, "INVALID.com.sayit.app.probe-test", operate);
            assert_eq!(report["success"], false);
            assert_eq!(report["cross_device"], "未驗證");
            let steps = report["steps"].as_array().unwrap();
            assert_eq!(steps.len(), if mode == "probe" { 6 } else { 2 });
            for step in steps {
                let status = step["status"].as_i64().unwrap() as i32;
                assert!(matches!(status, -34018 | -25291), "{step}");
                assert_eq!(step["name"], status_name(status));
            }
            let line = report.to_string();
            assert!(!line.contains('\n'));
            assert!(!line.contains(std::str::from_utf8(SENTINEL).unwrap()));
            assert_eq!(serde_json::from_str::<Value>(&line).unwrap(), report);
        }
    }

    #[test]
    fn queries_are_isolated_and_sync_is_explicit() {
        for sync in [false, true] {
            let pairs = item_attributes("P.com.sayit.app", "local-sentinel", sync, "delete");
            let values: std::collections::HashMap<_, _> = pairs
                .into_iter()
                .map(|(key, value)| (key.to_string(), value))
                .collect();
            unsafe {
                assert_eq!(values.len(), 6);
                for (key, expected) in [
                    (kSecClass, "genp"),
                    (kSecAttrAccessGroup, "P.com.sayit.app"),
                    (kSecAttrAccount, "local-sentinel"),
                ] {
                    assert_eq!(
                        values[&CFString::wrap_under_get_rule(key).to_string()]
                            .downcast::<CFString>()
                            .unwrap()
                            .to_string(),
                        expected
                    );
                }
                assert_eq!(
                    values[&CFString::wrap_under_get_rule(kSecAttrService).to_string()]
                        .downcast::<CFString>()
                        .unwrap()
                        .to_string(),
                    "com.sayit.app.probe"
                );
                assert_eq!(
                    values
                        [&CFString::wrap_under_get_rule(kSecUseDataProtectionKeychain).to_string()]
                        .downcast::<CFBoolean>()
                        .unwrap(),
                    CFBoolean::true_value()
                );
                assert_eq!(
                    values[&CFString::wrap_under_get_rule(kSecAttrSynchronizable).to_string()]
                        .downcast::<CFBoolean>()
                        .unwrap(),
                    CFBoolean::from(sync)
                );
            }
        }
        for operation in ["add", "read"] {
            let values: std::collections::HashMap<_, _> =
                item_attributes("P.test", "sync-sentinel", true, operation)
                    .into_iter()
                    .map(|(key, value)| (key.to_string(), value))
                    .collect();
            unsafe {
                assert_eq!(values.len(), 7);
                if operation == "add" {
                    assert_eq!(
                        values[&CFString::wrap_under_get_rule(kSecValueData).to_string()]
                            .downcast::<CFData>()
                            .unwrap()
                            .bytes(),
                        SENTINEL
                    );
                } else {
                    assert_eq!(
                        values[&CFString::wrap_under_get_rule(kSecReturnData).to_string()]
                            .downcast::<CFBoolean>()
                            .unwrap(),
                        CFBoolean::true_value()
                    );
                }
            }
        }
    }

    #[test]
    fn missing_entitlements_are_reported_without_panicking() {
        let report = run_probe("probe", None);
        assert_eq!(report["mode"], "probe");
        assert_eq!(report["success"], false);
        if report["access_group"].is_null() {
            assert_eq!(
                report["error"],
                "未取得 keychain-access-groups；請使用實驗簽章版或設定 SAYIT_KEYCHAIN_GROUP"
            );
        }
    }

    #[test]
    fn override_group_and_missing_entitlement_status_are_preserved() {
        assert_eq!(
            access_group(Some("P.explicit".into())).as_deref(),
            Some("P.explicit")
        );
        let report = probe_group("probe", "P.test", |_, account, _, operation| {
            json!({"account": account, "operation": operation, "status": -34018,
                "name": status_name(-34018), "matches_sentinel": false})
        });
        assert_eq!(report["success"], false);
        assert_eq!(report["steps"][0]["name"], "errSecMissingEntitlement");
    }

    #[test]
    fn sequence_retains_sync_item_and_checks_every_outcome() {
        for (mode, statuses) in [
            ("probe", vec![0, 0, 0, -25300, 0, 0]),
            ("probe", vec![0, 0, 0, -25300, -25299, 0]),
            ("cleanup", vec![0, -25300]),
            ("cleanup", vec![-25300, -25300]),
        ] {
            // 每一步失敗、每次比對不符，都必須讓整體失敗。
            for bad in 0..=statuses.len() {
                for mismatch in [false, true] {
                    let mut calls = Vec::new();
                    let report = probe_group(mode, "P.test", |group, account, sync, operation| {
                        let index = calls.len();
                        let status = if index == bad && !mismatch {
                            -50
                        } else {
                            statuses[index]
                        };
                        calls.push((account.to_string(), sync, operation.to_string()));
                        assert_eq!(group, "P.test");
                        json!({"status": status, "matches_sentinel": !(index == bad && mismatch)})
                    });
                    let read_index = mode == "probe" && matches!(bad, 1 | 5);
                    assert_eq!(
                        report["success"],
                        bad == statuses.len() || (mismatch && !read_index)
                    );
                    let expected = if mode == "cleanup" {
                        vec![
                            ("sync-sentinel", true, "delete"),
                            ("sync-sentinel", true, "read"),
                        ]
                    } else {
                        vec![
                            ("local-sentinel", false, "add"),
                            ("local-sentinel", false, "read"),
                            ("local-sentinel", false, "delete"),
                            ("local-sentinel", false, "read"),
                            ("sync-sentinel", true, "add"),
                            ("sync-sentinel", true, "read"),
                        ]
                    };
                    assert_eq!(
                        calls,
                        expected
                            .into_iter()
                            .map(|(a, s, o)| (a.into(), s, o.into()))
                            .collect::<Vec<_>>()
                    );
                }
            }
        }
    }
}
