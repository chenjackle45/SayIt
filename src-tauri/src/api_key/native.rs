use super::{KeyRead, Keychain, Provider};
use core_foundation::{
    base::{CFType, CFTypeRef, TCFType},
    boolean::CFBoolean,
    data::CFData,
    dictionary::{CFDictionary, CFDictionaryRef},
    string::{CFString, CFStringRef},
};
use std::ptr;

#[link(name = "Security", kind = "framework")]
extern "C" {
    static kSecClass: CFStringRef;
    static kSecClassGenericPassword: CFStringRef;
    static kSecAttrAccessGroup: CFStringRef;
    static kSecAttrService: CFStringRef;
    static kSecAttrAccount: CFStringRef;
    static kSecAttrSynchronizable: CFStringRef;
    static kSecAttrAccessible: CFStringRef;
    static kSecAttrAccessibleAfterFirstUnlock: CFStringRef;
    static kSecUseDataProtectionKeychain: CFStringRef;
    static kSecValueData: CFStringRef;
    static kSecReturnData: CFStringRef;
    fn SecItemCopyMatching(query: CFDictionaryRef, result: *mut CFTypeRef) -> i32;
    fn SecItemAdd(attributes: CFDictionaryRef, result: *mut CFTypeRef) -> i32;
    fn SecItemUpdate(query: CFDictionaryRef, attributes: CFDictionaryRef) -> i32;
    fn SecItemDelete(query: CFDictionaryRef) -> i32;
}

pub(super) struct SecurityKeychain;

fn query(provider: Provider) -> Vec<(CFString, CFType)> {
    item_query("tw.jackle.sayit.apikey", provider.account())
}

fn item_query(service: &str, account: &str) -> Vec<(CFString, CFType)> {
    unsafe {
        vec![
            (
                CFString::wrap_under_get_rule(kSecClass),
                CFString::wrap_under_get_rule(kSecClassGenericPassword).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrAccessGroup),
                CFString::new("G9J8D2T6DV.tw.jackle.sayit.shared").as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrService),
                CFString::new(service).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrAccount),
                CFString::new(account).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrSynchronizable),
                CFBoolean::true_value().as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecUseDataProtectionKeychain),
                CFBoolean::true_value().as_CFType(),
            ),
        ]
    }
}

fn value_attributes(value: &str) -> Vec<(CFString, CFType)> {
    unsafe {
        vec![
            (
                CFString::wrap_under_get_rule(kSecValueData),
                CFData::from_buffer(value.as_bytes()).as_CFType(),
            ),
            (
                CFString::wrap_under_get_rule(kSecAttrAccessible),
                CFString::wrap_under_get_rule(kSecAttrAccessibleAfterFirstUnlock).as_CFType(),
            ),
        ]
    }
}

fn check_status(status: i32) -> Result<(), i32> {
    if status == 0 {
        Ok(())
    } else {
        Err(status)
    }
}

fn decode_read(status: i32, data: Option<CFType>) -> KeyRead {
    match status {
        -25300 => KeyRead::Missing,
        0 => data
            .and_then(|data| data.downcast::<CFData>())
            .and_then(|data| String::from_utf8(data.bytes().to_vec()).ok())
            .map(|value| KeyRead::Available { value })
            .unwrap_or(KeyRead::Error { code: -26275 }),
        code => KeyRead::Error { code },
    }
}

impl Keychain for SecurityKeychain {
    fn read(&self, provider: Provider) -> KeyRead {
        let mut attributes = query(provider);
        unsafe {
            attributes.push((
                CFString::wrap_under_get_rule(kSecReturnData),
                CFBoolean::true_value().as_CFType(),
            ));
            let query = CFDictionary::from_CFType_pairs(&attributes);
            let mut result = ptr::null();
            let status = SecItemCopyMatching(query.as_concrete_TypeRef(), &mut result);
            // Copy 的所有非空結果都依 create rule 釋放。
            let data = if result.is_null() {
                None
            } else {
                Some(CFType::wrap_under_create_rule(result))
            };
            decode_read(status, data)
        }
    }

    fn add(&self, provider: Provider, value: &str) -> Result<(), i32> {
        let mut attributes = query(provider);
        attributes.extend(value_attributes(value));
        let attributes = CFDictionary::from_CFType_pairs(&attributes);
        unsafe {
            check_status(SecItemAdd(
                attributes.as_concrete_TypeRef(),
                ptr::null_mut(),
            ))
        }
    }

    fn update(&self, provider: Provider, value: &str) -> Result<(), i32> {
        let query = CFDictionary::from_CFType_pairs(&query(provider));
        let attributes = CFDictionary::from_CFType_pairs(&value_attributes(value));
        unsafe {
            check_status(SecItemUpdate(
                query.as_concrete_TypeRef(),
                attributes.as_concrete_TypeRef(),
            ))
        }
    }

    fn delete(&self, provider: Provider) -> Result<(), i32> {
        let query = CFDictionary::from_CFType_pairs(&query(provider));
        unsafe { check_status(SecItemDelete(query.as_concrete_TypeRef())) }
    }
}

/// 快照與字典沿用金鑰的群組、Data Protection 與同步屬性，不讀取或記錄內容。
pub(super) fn write_sync_item(account: &str, value: &str) -> Result<(), String> {
    write_sync_item_with(
        account,
        value,
        |query, attributes| unsafe {
            SecItemUpdate(
                query.as_concrete_TypeRef(),
                attributes.as_concrete_TypeRef(),
            )
        },
        |attributes| unsafe { SecItemAdd(attributes.as_concrete_TypeRef(), ptr::null_mut()) },
    )
}

fn write_sync_item_with(
    account: &str,
    value: &str,
    update: impl FnOnce(&CFDictionary<CFString, CFType>, &CFDictionary<CFString, CFType>) -> i32,
    add: impl FnOnce(&CFDictionary<CFString, CFType>) -> i32,
) -> Result<(), String> {
    let query = item_query("tw.jackle.sayit.sync", account);
    let attributes = value_attributes(value);
    let query_dictionary = CFDictionary::from_CFType_pairs(&query);
    let attributes_dictionary = CFDictionary::from_CFType_pairs(&attributes);
    let mut status = update(&query_dictionary, &attributes_dictionary);
    if status == -25300 {
        let mut all = query;
        all.extend(attributes);
        status = add(&CFDictionary::from_CFType_pairs(&all));
    }
    check_status(status).map_err(|code| format!("KEYCHAIN_WRITE_ERROR ({code})"))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn sync_write_contract_and_update_add_errors_use_only_injected_calls() {
        for account in ["iosSnapshot.v1", "iosDictionary.v1"] {
            let sync: std::collections::HashMap<_, _> = item_query("tw.jackle.sayit.sync", account)
                .into_iter()
                .map(|(k, v)| (k.to_string(), v))
                .collect();
            unsafe {
                for (key, expected) in [
                    (kSecAttrAccessGroup, "G9J8D2T6DV.tw.jackle.sayit.shared"),
                    (kSecAttrService, "tw.jackle.sayit.sync"),
                    (kSecAttrAccount, account),
                ] {
                    assert_eq!(
                        sync[&CFString::wrap_under_get_rule(key).to_string()]
                            .downcast::<CFString>()
                            .unwrap()
                            .to_string(),
                        expected
                    );
                }
                for key in [kSecAttrSynchronizable, kSecUseDataProtectionKeychain] {
                    assert_eq!(
                        sync[&CFString::wrap_under_get_rule(key).to_string()]
                            .downcast::<CFBoolean>()
                            .unwrap(),
                        CFBoolean::true_value()
                    );
                }
            }
            assert_eq!(
                write_sync_item_with(
                    account,
                    "fixture",
                    |query, attributes| {
                        assert_eq!(query.len(), 6);
                        assert_eq!(attributes.len(), 2);
                        unsafe {
                            assert_eq!(
                                query
                                    .get(CFString::wrap_under_get_rule(kSecAttrService))
                                    .downcast::<CFString>()
                                    .unwrap()
                                    .to_string(),
                                "tw.jackle.sayit.sync"
                            );
                            assert_eq!(
                                query
                                    .get(CFString::wrap_under_get_rule(kSecAttrAccount))
                                    .downcast::<CFString>()
                                    .unwrap()
                                    .to_string(),
                                account
                            );
                            assert_eq!(
                                attributes
                                    .get(CFString::wrap_under_get_rule(kSecValueData))
                                    .downcast::<CFData>()
                                    .unwrap()
                                    .bytes(),
                                b"fixture"
                            );
                        }
                        0
                    },
                    |_| panic!("更新成功不新增")
                ),
                Ok(())
            );
            for status in [0, -34018] {
                assert_eq!(
                    write_sync_item_with(
                        account,
                        "fixture",
                        |_, _| -25300,
                        |attributes| {
                            assert_eq!(attributes.len(), 8);
                            status
                        }
                    ),
                    if status == 0 {
                        Ok(())
                    } else {
                        Err("KEYCHAIN_WRITE_ERROR (-34018)".into())
                    }
                );
            }
            assert_eq!(
                write_sync_item_with(
                    account,
                    "fixture",
                    |_, _| -25308,
                    |_| panic!("一般失敗不新增")
                ),
                Err("KEYCHAIN_WRITE_ERROR (-25308)".into())
            );
        }
    }

    #[test]
    fn read_status_preserves_missing_and_errors_without_security_calls() {
        assert_eq!(decode_read(-25300, None), KeyRead::Missing);
        for code in [-25308, -34018, -50, 42] {
            assert_eq!(decode_read(code, None), KeyRead::Error { code });
        }
        assert_eq!(
            decode_read(0, Some(CFData::from_buffer(b"fixture").as_CFType())),
            KeyRead::Available {
                value: "fixture".into()
            }
        );
        assert_eq!(decode_read(0, None), KeyRead::Error { code: -26275 });
        assert_eq!(
            decode_read(0, Some(CFString::new("invalid type").as_CFType())),
            KeyRead::Error { code: -26275 }
        );
        assert_eq!(
            decode_read(0, Some(CFData::from_buffer(&[255]).as_CFType())),
            KeyRead::Error { code: -26275 }
        );
    }

    #[test]
    fn attributes_fix_shared_contract_without_calling_security() {
        for provider in [
            Provider::Groq,
            Provider::Openai,
            Provider::Anthropic,
            Provider::Gemini,
        ] {
            let pairs = query(provider);
            let values: std::collections::HashMap<_, _> =
                pairs.into_iter().map(|(k, v)| (k.to_string(), v)).collect();
            assert_eq!(values.len(), 6);
            unsafe {
                for (key, expected) in [
                    (kSecClass, "genp"),
                    (kSecAttrAccessGroup, "G9J8D2T6DV.tw.jackle.sayit.shared"),
                    (kSecAttrService, "tw.jackle.sayit.apikey"),
                    (kSecAttrAccount, provider.account()),
                ] {
                    assert_eq!(
                        values[&CFString::wrap_under_get_rule(key).to_string()]
                            .downcast::<CFString>()
                            .unwrap()
                            .to_string(),
                        expected
                    );
                }
                for key in [kSecAttrSynchronizable, kSecUseDataProtectionKeychain] {
                    assert_eq!(
                        values[&CFString::wrap_under_get_rule(key).to_string()]
                            .downcast::<CFBoolean>()
                            .unwrap(),
                        CFBoolean::true_value()
                    );
                }
                let values: std::collections::HashMap<_, _> =
                    value_attributes("non-secret-fixture")
                        .into_iter()
                        .map(|(k, v)| (k.to_string(), v))
                        .collect();
                assert_eq!(values.len(), 2);
                assert_eq!(
                    values[&CFString::wrap_under_get_rule(kSecValueData).to_string()]
                        .downcast::<CFData>()
                        .unwrap()
                        .bytes(),
                    b"non-secret-fixture"
                );
                assert_eq!(
                    values[&CFString::wrap_under_get_rule(kSecAttrAccessible).to_string()]
                        .downcast::<CFString>()
                        .unwrap(),
                    CFString::wrap_under_get_rule(kSecAttrAccessibleAfterFirstUnlock)
                );
            }
        }
        assert_eq!(check_status(0), Ok(()));
        assert_eq!(check_status(-25308), Err(-25308));
    }
}
