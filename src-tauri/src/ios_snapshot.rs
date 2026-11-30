//! Mac → iPhone 的兩個獨立同步項目；純組裝與注入寫入可在測試中避開真實鑰匙圈。
#[cfg(any(target_os = "macos", test))]
use crate::plugins::transcription::format_whisper_prompt;
use serde::{Deserialize, Serialize};

#[cfg(any(target_os = "macos", test))]
const SNAPSHOT_LIMIT: usize = 65_000;
#[cfg(any(target_os = "macos", test))]
const DICTIONARY_LIMIT: usize = 48 * 1024;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
#[cfg_attr(not(any(target_os = "macos", test)), allow(dead_code))]
pub struct SnapshotInput {
    vocabulary_term_list: Vec<String>,
    whisper_model: String,
    language: Option<String>,
    transcript_locale: String,
    provider: String,
    model: String,
    system_prompt: String,
    wrap_transcript: bool,
    threshold: usize,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
#[cfg_attr(not(any(target_os = "macos", test)), allow(dead_code))]
pub struct DictionaryInput {
    term: String,
    source: String,
    created_at: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
#[cfg(any(target_os = "macos", test))]
struct Snapshot<'a> {
    version: u8,
    whisper_prompt: String,
    whisper_model: &'a str,
    language: &'a Option<String>,
    transcript_locale: &'a str,
    provider: &'a str,
    model: &'a str,
    system_prompt: &'a str,
    wrap_transcript: bool,
    threshold: usize,
    updated_at: &'a str,
}

#[derive(Serialize)]
#[cfg(any(target_os = "macos", test))]
struct DictionaryTerm<'a> {
    term: &'a str,
    source: &'a str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
#[cfg(any(target_os = "macos", test))]
struct Dictionary<'a> {
    version: u8,
    terms: Vec<DictionaryTerm<'a>>,
    omitted_count: usize,
    updated_at: &'a str,
}

#[derive(Serialize)]
pub struct ItemResult {
    identity: Option<String>,
    error: Option<String>,
}

#[derive(Serialize)]
pub struct PublishResult {
    snapshot: ItemResult,
    dictionary: ItemResult,
}

#[cfg(any(target_os = "macos", test))]
fn snapshot_json(input: &SnapshotInput, updated_at: &str) -> String {
    serde_json::to_string(&Snapshot {
        version: 1,
        whisper_prompt: if input.vocabulary_term_list.is_empty() {
            String::new()
        } else {
            format_whisper_prompt(&input.vocabulary_term_list)
        },
        whisper_model: &input.whisper_model,
        language: &input.language,
        transcript_locale: &input.transcript_locale,
        provider: &input.provider,
        model: &input.model,
        system_prompt: &input.system_prompt,
        wrap_transcript: input.wrap_transcript,
        threshold: input.threshold,
        updated_at,
    })
    .unwrap()
}

#[cfg(any(target_os = "macos", test))]
fn dictionary_json<'a>(input: &'a mut [DictionaryInput], updated_at: &'a str) -> String {
    input.sort_by(|a, b| {
        b.created_at
            .cmp(&a.created_at)
            .then_with(|| a.term.cmp(&b.term))
    });
    let total = input.len();
    let build = |count: usize| {
        serde_json::to_string(&Dictionary {
            version: 1,
            terms: input[..count]
                .iter()
                .map(|entry| DictionaryTerm {
                    term: &entry.term,
                    source: &entry.source,
                })
                .collect(),
            omitted_count: total - count,
            updated_at,
        })
        .unwrap()
    };
    let count = dictionary_prefix_count(total, |count| build(count).len() <= DICTIONARY_LIMIT);
    build(count)
}

/// 以詞的前綴二分搜尋，避免大型詞庫逐詞重序列化造成平方成本。
#[cfg(any(target_os = "macos", test))]
fn dictionary_prefix_count(total: usize, mut fits: impl FnMut(usize) -> bool) -> usize {
    let (mut low, mut high) = (0, total);
    while low < high {
        let middle = low + (high - low).div_ceil(2);
        if fits(middle) {
            low = middle;
        } else {
            high = middle - 1;
        }
    }
    low
}

#[cfg(any(target_os = "macos", test))]
fn publish_item(
    account: &str,
    json: String,
    limit: usize,
    previous: Option<&str>,
    write: &mut impl FnMut(&str, &str) -> Result<(), String>,
) -> ItemResult {
    let result = (|| {
        if json.len() > limit {
            return Err("IOS_SNAPSHOT_TOO_LARGE".into());
        }
        let mut identity: serde_json::Value = serde_json::from_str(&json).unwrap();
        identity.as_object_mut().unwrap().remove("updatedAt");
        let identity = identity.to_string();
        if previous != Some(identity.as_str()) {
            write(account, &json)?;
        }
        Ok(identity)
    })();
    match result {
        Ok(identity) => ItemResult {
            identity: Some(identity),
            error: None,
        },
        Err(error) => ItemResult {
            identity: None,
            error: Some(error),
        },
    }
}

#[cfg(any(target_os = "macos", test))]
fn publish(
    input: SnapshotInput,
    mut terms: Vec<DictionaryInput>,
    updated_at: String,
    previous_snapshot: Option<String>,
    previous_dictionary: Option<String>,
    mut write: impl FnMut(&str, &str) -> Result<(), String>,
) -> PublishResult {
    PublishResult {
        snapshot: publish_item(
            "iosSnapshot.v1",
            snapshot_json(&input, &updated_at),
            SNAPSHOT_LIMIT,
            previous_snapshot.as_deref(),
            &mut write,
        ),
        dictionary: publish_item(
            "iosDictionary.v1",
            dictionary_json(&mut terms, &updated_at),
            DICTIONARY_LIMIT,
            previous_dictionary.as_deref(),
            &mut write,
        ),
    }
}

#[tauri::command]
pub fn build_ios_snapshot(
    input: SnapshotInput,
    terms: Vec<DictionaryInput>,
    updated_at: String,
    previous_snapshot: Option<String>,
    previous_dictionary: Option<String>,
) -> Result<PublishResult, String> {
    #[cfg(target_os = "macos")]
    {
        Ok(publish(
            input,
            terms,
            updated_at,
            previous_snapshot,
            previous_dictionary,
            crate::api_key::write_ios_sync,
        ))
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = (
            input,
            terms,
            updated_at,
            previous_snapshot,
            previous_dictionary,
        );
        Ok(PublishResult {
            snapshot: ItemResult {
                identity: None,
                error: None,
            },
            dictionary: ItemResult {
                identity: None,
                error: None,
            },
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn input() -> SnapshotInput {
        serde_json::from_value(serde_json::json!({"vocabularyTermList": [], "whisperModel":"whisper-large-v3", "language":null, "transcriptLocale":"zh-TW", "provider":"groq", "model":"llama", "systemPrompt":"整理", "wrapTranscript":true, "threshold":0})).unwrap()
    }
    fn terms(count: usize) -> Vec<DictionaryInput> {
        (0..count)
            .map(|i| DictionaryInput {
                term: format!("詞{i:04}{}", "😀".repeat(20)),
                source: if i % 2 == 0 { "manual" } else { "auto" }.into(),
                created_at: format!("2026-11-{i:04}"),
            })
            .collect()
    }
    #[test]
    fn five_thousand_terms_use_exact_whisper_formatter_and_versioned_schema() {
        let mut input = input();
        input.vocabulary_term_list = (0..5000).map(|i| format!("詞{i}")).collect();
        let value: serde_json::Value =
            serde_json::from_str(&snapshot_json(&input, "time")).unwrap();
        assert_eq!(
            value,
            serde_json::json!({"version":1,"whisperPrompt":format_whisper_prompt(&input.vocabulary_term_list),"whisperModel":"whisper-large-v3","language":null,"transcriptLocale":"zh-TW","provider":"groq","model":"llama","systemPrompt":"整理","wrapTranscript":true,"threshold":0,"updatedAt":"time"})
        );
        assert_eq!(value["version"], 1);
        assert_eq!(
            value["whisperPrompt"],
            format_whisper_prompt(&input.vocabulary_term_list)
        );
        assert!(value["whisperPrompt"].as_str().unwrap().len() <= 896);
        assert_eq!(
            value["whisperPrompt"].as_str().unwrap().split(", ").count(),
            50
        );
        assert_eq!(value["language"], serde_json::Value::Null);
        assert_eq!(value["updatedAt"], "time");
        assert!(snapshot_json(&input, "time").len() < SNAPSHOT_LIMIT);
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&snapshot_json(&self::input(), "time"))
                .unwrap()["whisperPrompt"],
            ""
        );
    }
    #[test]
    fn dictionary_keeps_newest_prefix_and_exact_byte_cap_with_omission() {
        let mut entries = terms(5000);
        let json = dictionary_json(&mut entries, "time");
        assert!(json.len() <= DICTIONARY_LIMIT);
        let value: serde_json::Value = serde_json::from_str(&json).unwrap();
        let kept = value["terms"].as_array().unwrap();
        assert!(!kept.is_empty());
        assert_eq!(kept[0]["term"], entries[0].term);
        assert_eq!(kept[0]["source"], "auto");
        assert_eq!(kept[kept.len() - 1]["term"], entries[kept.len() - 1].term);
        assert_eq!(value["omittedCount"], 5000 - kept.len());
        let next = Dictionary {
            version: 1,
            terms: entries[..kept.len() + 1]
                .iter()
                .map(|entry| DictionaryTerm {
                    term: &entry.term,
                    source: &entry.source,
                })
                .collect(),
            omitted_count: 5000 - kept.len() - 1,
            updated_at: "time",
        };
        assert!(serde_json::to_string(&next).unwrap().len() > DICTIONARY_LIMIT);
        assert_eq!(value["version"], 1);
        assert_eq!(value["updatedAt"], "time");
        let small = dictionary_json(&mut terms(2), "time");
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&small).unwrap()["omittedCount"],
            0
        );
    }
    #[test]
    fn prefix_search_keeps_largest_fitting_prefix_with_logarithmic_calls() {
        for total in [0, 1, 2, 5000] {
            for allowed in [0, total / 2, total] {
                let mut calls = 0;
                let count = dictionary_prefix_count(total, |n| {
                    calls += 1;
                    n <= allowed
                });
                assert_eq!(count, allowed);
                assert!(calls <= 13, "5000詞最多13次序列化，不逐詞重算");
            }
        }
    }

    #[test]
    fn successful_publish_writes_two_exact_accounts_and_payloads() {
        let mut writes = Vec::new();
        let result = publish(
            input(),
            terms(1),
            "time".into(),
            None,
            None,
            |account, json| {
                writes.push((
                    account.to_string(),
                    serde_json::from_str::<serde_json::Value>(json).unwrap(),
                ));
                Ok(())
            },
        );
        assert_eq!(writes[0].0, "iosSnapshot.v1");
        assert_eq!(writes[1].0, "iosDictionary.v1");
        assert_eq!(writes[0].1["systemPrompt"], "整理");
        assert_eq!(writes[1].1["terms"][0]["source"], "manual");
        assert!(result.snapshot.error.is_none());
        assert!(result.dictionary.error.is_none());
    }

    #[test]
    fn dictionary_same_creation_time_is_deterministic_when_weights_reorder_db_rows() {
        let mut entries = terms(2);
        for entry in &mut entries {
            entry.created_at = "2026-11-30 00:00:00".into();
        }
        let first = dictionary_json(&mut entries, "time");
        entries.reverse();
        assert_eq!(dictionary_json(&mut entries, "time"), first);
    }

    #[test]
    fn final_formatted_content_deduplicates_independently_of_candidates_and_time() {
        let mut a = input();
        a.vocabulary_term_list = (0..50).map(|i| format!("t{i}")).collect();
        let first = publish(a, terms(2), "time1".into(), None, None, |_, _| Ok(()));
        let mut b = input();
        b.vocabulary_term_list = (0..50)
            .map(|i| format!("t{i}"))
            .chain(["unused".into()])
            .collect();
        let second = publish(
            b,
            terms(2),
            "time2".into(),
            first.snapshot.identity,
            first.dictionary.identity,
            |_, _| panic!("相同最終內容不寫入"),
        );
        assert!(second.snapshot.error.is_none());
        assert!(second.dictionary.error.is_none());
    }
    #[test]
    fn snapshot_accepts_65000_bytes_and_rejects_65001_without_writing() {
        for size in [65_000, 65_001] {
            let mut input = input();
            let overhead = snapshot_json(&input, "time").len() - input.system_prompt.len();
            input.system_prompt = "a".repeat(size - overhead);
            assert_eq!(snapshot_json(&input, "time").len(), size);
            let mut accounts = Vec::new();
            let result = publish(input, terms(0), "time".into(), None, None, |account, _| {
                accounts.push(account.to_owned());
                Ok(())
            });
            if size == 65_000 {
                assert!(result.snapshot.identity.is_some());
                assert!(result.snapshot.error.is_none());
                assert_eq!(accounts, ["iosSnapshot.v1", "iosDictionary.v1"]);
            } else {
                assert!(result.snapshot.identity.is_none());
                assert_eq!(
                    result.snapshot.error.as_deref(),
                    Some("IOS_SNAPSHOT_TOO_LARGE")
                );
                assert_eq!(accounts, ["iosDictionary.v1"]);
            }
        }
        assert_eq!(DICTIONARY_LIMIT, 48 * 1024);
    }

    #[test]
    fn oversize_and_write_failure_do_not_block_other_item_or_mark_failed_success() {
        let mut large = input();
        large.system_prompt = "漢".repeat(SNAPSHOT_LIMIT);
        let mut accounts = Vec::new();
        let result = publish(large, terms(1), "time".into(), None, None, |account, _| {
            accounts.push(account.to_string());
            Ok(())
        });
        assert_eq!(
            result.snapshot.error.as_deref(),
            Some("IOS_SNAPSHOT_TOO_LARGE")
        );
        assert!(result.snapshot.identity.is_none());
        assert!(result.dictionary.identity.is_some());
        assert_eq!(accounts, ["iosDictionary.v1"]);
        let result = publish(
            input(),
            terms(1),
            "time".into(),
            None,
            None,
            |account, _| {
                if account == "iosDictionary.v1" {
                    Err("fixture-write".into())
                } else {
                    Ok(())
                }
            },
        );
        assert!(result.snapshot.identity.is_some());
        assert_eq!(result.dictionary.error.as_deref(), Some("fixture-write"));
        assert!(result.dictionary.identity.is_none());
    }
}
