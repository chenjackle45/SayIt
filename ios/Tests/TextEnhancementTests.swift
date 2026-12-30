import XCTest
import Security

@MainActor
final class TextEnhancementTests: XCTestCase {
    private func snapshot(_ provider: EnhancementProvider = .groq, model: String = "llama",
                          locale: String = "en", wrap: Bool = true, threshold: Int = 0,
                          language: String? = "zh", prompt: String = "SayIt", version: Int = 1, system: String = "整理指示") -> IosSnapshot {
        IosSnapshot(version: version, whisperPrompt: prompt, whisperModel: "whisper-large-v3-turbo", language: language,
                    transcriptLocale: locale, provider: provider, model: model, systemPrompt: system, wrapTranscript: wrap,
                    threshold: threshold, updatedAt: "2026-11-30T15:00:00.000Z")
    }
    private func response(_ text: String) -> Data {
        try! JSONSerialization.data(withJSONObject: ["choices": [["message": ["content": text]]]])
    }
    private func body(_ request: URLRequest) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: Any])
    }
    private func read(_ account: SharedKeychain.Account) -> String? { account == .enhanceConsent ? "groq" : "fresh-key" }

    func testSnapshotAndDictionarySchemaVersionAndReadFailure() async throws {
        let value = snapshot(language: nil)
        let encoded = String(decoding: try JSONEncoder().encode(value), as: UTF8.self)
        XCTAssertEqual(try IosSyncedSettings.snapshot { XCTAssertEqual($0, .snapshot); return encoded }, value)
        XCTAssertNil(try IosSyncedSettings.snapshot { _ in nil })
        let dictionary = IosDictionary(version: 1, terms: [.init(term: "手動", source: .manual), .init(term: "自動", source: .auto)], omittedCount: 3, updatedAt: value.updatedAt)
        let json = String(decoding: try JSONEncoder().encode(dictionary), as: UTF8.self)
        XCTAssertEqual(try IosSyncedSettings.dictionary { XCTAssertEqual($0, .dictionary); return json }, dictionary)
        XCTAssertNil(try IosSyncedSettings.dictionary { _ in nil })
        for version in [0, 2] {
            XCTAssertThrowsError(try IosSyncedSettings.snapshot { _ in encoded.replacingOccurrences(of: "\"version\":1", with: "\"version\":\(version)") }) {
                XCTAssertEqual($0.localizedDescription, "不支援的 Mac 設定版本")
            }
            XCTAssertThrowsError(try IosSyncedSettings.dictionary { _ in json.replacingOccurrences(of: "\"version\":1", with: "\"version\":\(version)") }) {
                XCTAssertEqual($0.localizedDescription, "不支援的 Mac 詞庫版本")
            }
        }
        for invalid in ["{}", "invalid", encoded.replacingOccurrences(of: "groq", with: "unknown")] {
            XCTAssertThrowsError(try IosSyncedSettings.snapshot { _ in invalid })
        }
        XCTAssertThrowsError(try IosSyncedSettings.dictionary { _ in json.replacingOccurrences(of: "manual", with: "unknown") })
        XCTAssertThrowsError(try IosSyncedSettings.snapshot { _ in throw SharedKeychain.Failure(status: errSecInteractionNotAllowed) })
        XCTAssertThrowsError(try IosSyncedSettings.dictionary { _ in throw SharedKeychain.Failure(status: errSecMissingEntitlement) })
    }

    func testEveryNewKeychainAccountAndProviderMapping() async throws {
        for (provider, account, title) in [(EnhancementProvider.groq, SharedKeychain.Account.apiKey, "Groq"), (.openai, .openai, "OpenAI"), (.anthropic, .anthropic, "Anthropic"), (.gemini, .gemini, "Google Gemini")] {
            XCTAssertEqual(try provider.keyAccount, account)
            XCTAssertEqual(provider.displayName, title)
            let query = SharedKeychain.query(account, group: "fixture")
            XCTAssertEqual(query[kSecAttrService as String] as? String, "tw.jackle.sayit.apikey")
            XCTAssertEqual(query[kSecAttrAccount as String] as? String, provider.rawValue)
            XCTAssertEqual(query[kSecAttrSynchronizable as String] as? Bool, true)
            XCTAssertEqual(query[kSecUseDataProtectionKeychain as String] as? Bool, true)
            XCTAssertEqual(SharedKeychain.valueAttributes("x", for: account)[kSecAttrAccessible as String] as? String, kSecAttrAccessibleAfterFirstUnlock as String)
        }
        for (account, name) in [(SharedKeychain.Account.snapshot, "iosSnapshot.v1"), (.dictionary, "iosDictionary.v1"), (.enhanceConsent, "enhanceConsent")] {
            let query = SharedKeychain.query(account, group: "fixture")
            XCTAssertEqual(query[kSecAttrAccount as String] as? String, name)
            XCTAssertEqual(query[kSecAttrService as String] as? String, account == .enhanceConsent ? "tw.jackle.sayit.local" : "tw.jackle.sayit.sync")
            XCTAssertEqual(query[kSecAttrSynchronizable as String] as? Bool, account != .enhanceConsent)
            XCTAssertEqual(query[kSecUseDataProtectionKeychain as String] as? Bool, true)
            XCTAssertEqual(SharedKeychain.valueAttributes("x", for: account)[kSecAttrAccessible as String] as? String,
                           (account == .enhanceConsent ? kSecAttrAccessibleWhenUnlockedThisDeviceOnly : kSecAttrAccessibleAfterFirstUnlock) as String)
        }
    }

    func testConsentFirstDeclinedWithdrawnChangedProviderAndGroqSeparate() async {
        for provider in EnhancementProvider.allCases {
            XCTAssertTrue(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: nil))
            XCTAssertTrue(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: "agreed")) // 舊 Groq 音訊同意不能授權文字。
            XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: provider.rawValue))
            XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: "declined:\(provider.rawValue)"))
            let other = provider == .openai ? "groq" : "openai"
            XCTAssertTrue(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: other))
            XCTAssertTrue(IosSyncedSettings.needsEnhancementConsent(provider: provider, value: "declined:\(other)"))
        }
    }

    func testTranscriptionOnlyHasNoConsentEntry() async {
        XCTAssertNil(IosSyncedSettings.hasAgreed(provider: .transcriptionOnly, value: nil))
        XCTAssertNil(IosSyncedSettings.hasAgreed(provider: .transcriptionOnly, value: "groq,,declined:"))
        XCTAssertEqual(IosSyncedSettings.recordingConsent("groq", provider: .transcriptionOnly, agreed: true), "groq")
        XCTAssertEqual(IosSyncedSettings.recordingConsent(nil, provider: .transcriptionOnly, agreed: false), "")
    }

    // 每家服務各記一筆：Mac 切到別家再切回來，不用重新同意。
    func testConsentRemembersEachProviderAcrossSwitches() async {
        var value: String? = IosSyncedSettings.recordingConsent(nil, provider: .openai, agreed: true)
        XCTAssertEqual(value, "v2:openai")
        value = IosSyncedSettings.recordingConsent(value, provider: .groq, agreed: true)
        XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: .openai, value: value))
        XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: .groq, value: value))
        XCTAssertTrue(IosSyncedSettings.needsEnhancementConsent(provider: .gemini, value: value))
        value = IosSyncedSettings.recordingConsent(value, provider: .gemini, agreed: false)
        XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: .gemini, value: value))
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .openai, value: value), true)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .gemini, value: value), false)
        // 同一家改答案只留最新一筆；舊版單筆格式照讀。
        value = IosSyncedSettings.recordingConsent(value, provider: .openai, agreed: false)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .openai, value: value), false)
        XCTAssertEqual(value?.components(separatedBy: ",").filter { $0.hasSuffix("openai") }.count, 1)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .anthropic, value: "anthropic"), true)
        XCTAssertNil(IosSyncedSettings.hasAgreed(provider: .anthropic, value: "agreed"))
        let reagreed = IosSyncedSettings.recordingConsent("declined:openai,groq", provider: .openai, agreed: true)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .openai, value: reagreed), true)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .groq, value: reagreed), true)
        XCTAssertFalse(reagreed.contains("declined:openai"))
        for odd in ["", ",", ",,", "openai_x", "declined:", "xopenai"] { XCTAssertNil(IosSyncedSettings.hasAgreed(provider: .openai, value: odd), odd) }
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .openai, value: ",groq,,openai,"), true)
        for conflict in ["openai,declined:openai", "declined:openai,openai"] {
            XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .openai, value: conflict), false, conflict)
            let blocked = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(.openai)), read: { $0 == .enhanceConsent ? conflict : "k" }, isCurrent: { true }, hasFullAccess: { true }, send: { _ in XCTFail("拒絕優先，不得送出"); return (Data(), 200) })
            XCTAssertEqual(blocked.reason, "已選擇只轉文字")
        }

        let both = IosSyncedSettings.recordingConsent(IosSyncedSettings.recordingConsent(nil, provider: .openai, agreed: true), provider: .groq, agreed: false)
        var sent = 0
        let agreed = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(.openai)), read: { $0 == .enhanceConsent ? both : "k" }, isCurrent: { true }, hasFullAccess: { true }, send: { _ in sent += 1; return (try! JSONSerialization.data(withJSONObject: ["choices": [["message": ["content": "整理"]]]]), 200) })
        XCTAssertNil(agreed.reason); XCTAssertEqual(sent, 1)
        let declined = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(.groq)), read: { $0 == .enhanceConsent ? both : "k" }, isCurrent: { true }, hasFullAccess: { true }, send: { _ in sent += 1; return (Data(), 200) })
        XCTAssertEqual(declined.reason, "已選擇只轉文字"); XCTAssertEqual(sent, 1)
        let missing = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(.gemini)), read: { $0 == .enhanceConsent ? both : "k" }, isCurrent: { true }, hasFullAccess: { true }, send: { _ in sent += 1; return (Data(), 200) })
        XCTAssertEqual(missing.reason, "整理同意未提供或已撤回"); XCTAssertEqual(sent, 1)
    }

    func testInitialAndRetryMultipartUseFrozenOptionsAndDefaults() async throws {
        var recording = recordingSession(); let id = UUID()
        recording.begin(id: id); recording.started(id: id)
        XCTAssertTrue(recording.append(id: id, chunk: Data([1, 0])))
        let pcm = try XCTUnwrap(recording.finish(id: id, reason: .userStop))
        let wav = GroqTranscription.makeWAV(pcm: try Data(contentsOf: pcm), sampleRate: 16000)
        let settings = snapshot()
        let firstUpload = try GroqTranscription.makeUpload(pcmURL: pcm, key: "k", boundary: "fixed", snapshot: settings)
        let firstBody = try Data(contentsOf: firstUpload.file)
        recording.fail(id: id, reason: .timeout)
        let retry = try XCTUnwrap(recording.retry(id: UUID()))
        let secondUpload = try GroqTranscription.makeUpload(pcmURL: retry, key: "k", boundary: "fixed", snapshot: settings)
        let secondBody = try Data(contentsOf: secondUpload.file)
        XCTAssertEqual(firstBody, secondBody)
        let text = String(decoding: firstBody, as: UTF8.self)
        for field in ["name=\"model\"\r\n\r\nwhisper-large-v3-turbo", "name=\"prompt\"\r\n\r\nSayIt", "name=\"language\"\r\n\r\nzh"] { XCTAssertTrue(text.contains(field), field) }
        for language: String? in [nil, "auto"] {
            let body = GroqTranscription.makeMultipart(wav: wav, boundary: "fixed", snapshot: snapshot(language: language, prompt: ""))
            let text = String(decoding: body, as: UTF8.self)
            XCTAssertFalse(text.contains("name=\"prompt\"")); XCTAssertFalse(text.contains("name=\"language\""))
        }
        let latest = try GroqTranscription.makeUpload(pcmURL: retry, key: "k", boundary: "fixed", snapshot: snapshot(language: "ja", prompt: "新詞"))
        let latestBody = try Data(contentsOf: latest.file)
        XCTAssertNotEqual(latestBody, firstBody)
        XCTAssertTrue(String(decoding: latestBody, as: UTF8.self).contains("新詞"))
    }

    func testFourProvidersCompleteRequestShapes() async throws {
        for provider in EnhancementProvider.allCases {
            let model = provider == .gemini ? "gemini-3-flash" : provider == .anthropic ? "claude-haiku-5" : "openai/gpt-oss-20b"
            let request = try TextEnhancement.makeRequest(raw: "原文", snapshot: snapshot(provider, model: model), key: "k")
            XCTAssertEqual(request.httpMethod, "POST")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Content-Type"), "application/json")
            XCTAssertNil(request.value(forHTTPHeaderField: "anthropic-dangerous-direct-browser-access"))
            XCTAssertEqual(request.timeoutInterval, provider == .groq ? 5 : 30)
            XCTAssertEqual(TextEnhancement.networkConfiguration(for: request).timeoutIntervalForResource, provider == .groq ? 5 : 30)
            let body = try body(request); let user = "<transcript>\n原文\n</transcript>"
            let expected: [String: Any]
            switch provider {
            case .transcriptionOnly: return XCTFail("只轉錄不列入服務清單")
            case .groq:
                XCTAssertEqual(request.url?.absoluteString, "https://api.groq.com/openai/v1/chat/completions")
                XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer k")
                expected = ["model": model, "messages": [["role": "system", "content": "整理指示"], ["role": "user", "content": user]], "temperature": 0.1, "max_tokens": 8192, "include_reasoning": false, "reasoning_effort": "low"]
            case .openai:
                XCTAssertEqual(request.url?.absoluteString, "https://api.openai.com/v1/chat/completions")
                XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer k")
                expected = ["model": model, "messages": [["role": "system", "content": "整理指示"], ["role": "user", "content": user]], "max_completion_tokens": 16384, "reasoning_effort": "none"]
            case .anthropic:
                XCTAssertEqual(request.url?.absoluteString, "https://api.anthropic.com/v1/messages")
                XCTAssertEqual(request.value(forHTTPHeaderField: "x-api-key"), "k")
                XCTAssertEqual(request.value(forHTTPHeaderField: "anthropic-version"), "2023-06-01")
                expected = ["model": model, "messages": [["role": "user", "content": user]], "system": "整理指示", "max_tokens": 8192, "thinking": ["type": "disabled"]]
            case .gemini:
                XCTAssertEqual(request.url?.absoluteString, "https://generativelanguage.googleapis.com/v1beta/models/\(model):generateContent")
                XCTAssertEqual(request.value(forHTTPHeaderField: "x-goog-api-key"), "k")
                expected = ["contents": [["role": "user", "parts": [["text": user]]]], "system_instruction": ["parts": [["text": "整理指示"]]], "generationConfig": ["maxOutputTokens": 16384, "thinkingConfig": ["thinkingLevel": "MINIMAL"]]]
            }
            XCTAssertEqual(body as NSDictionary, expected as NSDictionary)
        }
        let qwen = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(model: "qwen/3", wrap: false), key: "k"))
        XCTAssertEqual(qwen["reasoning_effort"] as? String, "none")
        XCTAssertNil(qwen["include_reasoning"])
        XCTAssertEqual((qwen["messages"] as? [[String: String]])?.last?["content"], "raw")
        let groq = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(), key: "k"))
        XCTAssertNil(groq["reasoning_effort"]); XCTAssertNil(groq["include_reasoning"])
        let anthropic = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(.anthropic, model: "claude-sonnet"), key: "k"))
        XCTAssertEqual(anthropic["temperature"] as? Double, 0.1); XCTAssertNil(anthropic["thinking"])
        for provider in [EnhancementProvider.anthropic, .gemini] {
            let emptySystem = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(provider, system: ""), key: "k"))
            XCTAssertNil(emptySystem[provider == .anthropic ? "system" : "system_instruction"])
        }
        let gemini = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(.gemini, model: "gemini-2.5"), key: "k"))
        XCTAssertNil((gemini["generationConfig"] as? [String: Any])?["thinkingConfig"])
        // 3.8 不支援 MINIMAL，最低 LOW
        let gemini38 = try body(TextEnhancement.makeRequest(raw: "raw", snapshot: snapshot(.gemini, model: "gemini-3.8-flash"), key: "k"))
        XCTAssertEqual((gemini38["generationConfig"] as? [String: Any])?["thinkingConfig"] as? [String: String], ["thinkingLevel": "LOW"])
    }

    func testResponseParsingSuccessErrorsEmptyAndGeminiFinish() async throws {
        for provider in [EnhancementProvider.groq, .openai] {
            XCTAssertEqual(try TextEnhancement.readResponse(data: response(" text "), status: 200, provider: provider), "text")
            XCTAssertEqual(try TextEnhancement.readResponse(data: response(" \n"), status: 201, provider: provider), "")
        }
        let anthropic = Data(#"{"content":[{"type":"thinking","text":"hidden"},{"type":"text","text":" answer "},{"type":"text","text":"second"}]}"#.utf8)
        XCTAssertEqual(try TextEnhancement.readResponse(data: anthropic, status: 200, provider: .anthropic), "answer")
        for finish in [nil, "STOP", "MAX_TOKENS"] as [String?] {
            var candidate: [String: Any] = ["content": ["parts": [["text": " answer "], ["text": "second"]]]]
            candidate["finishReason"] = finish
            let data = try JSONSerialization.data(withJSONObject: ["candidates": [candidate]])
            XCTAssertEqual(try TextEnhancement.readResponse(data: data, status: 200, provider: .gemini), "answer")
        }
        for provider in EnhancementProvider.allCases {
            for (status, data, message) in [(401, Data(), "服務錯誤（HTTP 401）"), (200, Data("no".utf8), "回應格式錯誤"), (200, Data(#"{"error":{"message":"secret"}}"#.utf8), "服務回報錯誤"), (200, Data(#"{"type":"error"}"#.utf8), "服務回報錯誤")] {
                XCTAssertThrowsError(try TextEnhancement.readResponse(data: data, status: status, provider: provider)) { XCTAssertEqual($0.localizedDescription, message) }
            }
        }
        for (provider, message) in [(EnhancementProvider.groq, "Groq 額度用完，請稍後再試"), (.openai, "服務錯誤（HTTP 429）")] {
            XCTAssertThrowsError(try TextEnhancement.readResponse(data: Data(), status: 429, provider: provider)) { XCTAssertEqual($0.localizedDescription, message) }
        }
        for (provider, json) in [(EnhancementProvider.groq, "{}"), (.openai, "{\"choices\":[]}"), (.groq, "{\"choices\":[{\"message\":{}}]}"), (.anthropic, "{\"content\":[{\"type\":\"thinking\",\"text\":\"hidden\"}]}"), (.gemini, "{}"), (.gemini, "{\"candidates\":[{\"finishReason\":\"STOP\"}]}")] {
            XCTAssertEqual(try TextEnhancement.readResponse(data: Data(json.utf8), status: 200, provider: provider), "")
            let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(provider)), read: { $0 == .enhanceConsent ? provider.rawValue : "k" }, isCurrent: { true }, hasFullAccess: { true }, send: { _ in (Data(json.utf8), 200) })
            XCTAssertEqual(result.reason, "整理結果空白")
        }
        for finish in ["SAFETY", "RECITATION"] {
            let data = Data("{\"candidates\":[{\"finishReason\":\"\(finish)\",\"content\":{\"parts\":[{\"text\":\"x\"}]}}]}".utf8)
            XCTAssertThrowsError(try TextEnhancement.readResponse(data: data, status: 200, provider: .gemini)) { XCTAssertEqual($0.localizedDescription, "服務未完成整理") }
        }
    }

    func testMacReasoningTranscriptAndLengthVectorsIncludingUTF16AndExactTrim() async {
        let cases = [("<think>\n這是思考過程\n</think>\n整理後的文字", "整理後的文字"), ("純文字內容", "純文字內容"), ("<think>思考1</think>結果1<think>思考2</think>結果2", "結果1結果2")]
        for (input, expected) in cases { XCTAssertEqual(TextEnhancement.clean(input, wrapTranscript: false), expected) }
        XCTAssertEqual(TextEnhancement.clean("<transcript>\n整理後文字\n</transcript>", wrapTranscript: true), "整理後文字")
        XCTAssertEqual(TextEnhancement.clean("<transcript>保留</transcript>", wrapTranscript: false), "<transcript>保留</transcript>")
        XCTAssertEqual(TextEnhancement.clean("<think>全部推理</think>", wrapTranscript: true), "")
        let vectors: [(String, String, Bool)] = [
            ("我覺得這個方案不錯", "我覺得這個方案不錯", false),
            ("怎樣才能更有效率", "要更有效率地工作，可以：1. 制定清晰目標 2. 優先處理重要事項 3. 減少不必要的會議 4. 使用生產力工具 5. 定期回顧和調整 6. 保持適當的休息 7. 學習委派任務", true),
            ("abc", "abcabc", true), ("abc", "abcab", false), ("", "some text", false), ("   ", "some text", false),
            ("一些文字", "", false), ("  abc  ", "  abcabcabcd  ", true),
            ("😀", "abc", false), ("😀", "abcd", true), ("\u{FEFF}abc\u{FEFF}", "abcabc", true),
            ("\u{0085}abc\u{0085}", "12345678", false), ("\u{0085}", "ab", true),
        ]
        for (raw, enhanced, expected) in vectors { XCTAssertEqual(TextEnhancement.isLengthExplosion(raw: raw, enhanced: enhanced), expected, raw) }
        XCTAssertEqual(TextEnhancement.trim("\u{FEFF}a\u{FEFF}"), "a")
        XCTAssertEqual(TextEnhancement.clean("\u{0085}a\u{0085}", wrapTranscript: true), "\u{0085}a\u{0085}")
    }

    func testFallbackReasonsAndNoSendForEveryEligibilityFailure() async {
        let raw = "原文"; var sends = 0
        let neverSend: (URLRequest) async throws -> (Data, Int) = { _ in sends += 1; return (self.response("新文"), 200) }
        let cases: [(Result<IosSnapshot?, Error>, String?, String?, Bool, Bool, String)] = [
            (.success(nil), "groq", "k", true, true, "尚未收到 iCloud（Mac）設定"),
            (.failure(SharedKeychain.Failure(status: -1)), "groq", "k", true, true, "無法讀取 Mac 設定"),
            (.success(snapshot(threshold: 3)), "groq", "k", true, true, "字數未達門檻"),
            (.success(snapshot()), "declined:groq", "k", true, true, "已選擇只轉文字"),
            (.success(snapshot()), nil, "k", true, true, "整理同意未提供或已撤回"),
            (.success(snapshot()), "openai", "k", true, true, "整理同意未提供或已撤回"),
            (.success(snapshot()), "groq", nil, true, true, "未設定 Groq 金鑰"),
            (.success(snapshot()), "groq", " \n", true, true, "未設定 Groq 金鑰"),
            (.success(snapshot()), "groq", "k", false, true, "完整取用已關閉"),
            (.success(snapshot()), "groq", "k", true, false, "錄音已取消"),
        ]
        for (settings, consent, key, access, current, reason) in cases {
            let result = await TextEnhancement.process(raw: raw, snapshot: settings, read: { $0 == .enhanceConsent ? consent : key }, isCurrent: { current }, hasFullAccess: { access }, send: neverSend)
            XCTAssertEqual(result, .init(text: raw, reason: reason))
        }
        XCTAssertEqual(sends, 0)
        let failure = await TextEnhancement.process(raw: raw, snapshot: .success(snapshot()), read: { _ in throw SharedKeychain.Failure(status: -1) }, isCurrent: { true }, hasFullAccess: { true }, send: neverSend)
        XCTAssertEqual(failure.reason, "無法讀取整理同意或金鑰")
        let threshold = await TextEnhancement.process(raw: "😀", snapshot: .success(snapshot(threshold: 2)), read: read, isCurrent: { true }, hasFullAccess: { true }, send: { _ in (self.response("好"), 200) })
        XCTAssertNil(threshold.reason) // UTF-16 2，與 Mac 門檻相同。
    }

    func testConversionBeforeSendAfterResponseAndRawFallback() async throws {
        for locale in ["zh-TW", "yue"] {
            var converted: [String] = []
            let result = await TextEnhancement.process(raw: "原简体", snapshot: .success(snapshot(locale: locale)), read: read, isCurrent: { true }, hasFullAccess: { true }, convert: { converted.append($0); return $0 == "原简体" ? "原繁體" : "結果繁體" }, send: { request in
                XCTAssertTrue(String(decoding: request.httpBody!, as: UTF8.self).contains("原繁體"))
                return (self.response("<think>x</think><transcript>结果</transcript>"), 200)
            })
            XCTAssertEqual(result.rawText, "原繁體")
            XCTAssertEqual(converted, ["原简体", "结果"]); XCTAssertEqual(result.text, "結果繁體"); XCTAssertNil(result.reason)
            let fallback = await TextEnhancement.process(raw: "原简体", snapshot: .success(snapshot(locale: locale, threshold: 99)), read: read, isCurrent: { true }, hasFullAccess: { true }, convert: { _ in "原繁體" })
            XCTAssertEqual(fallback.rawText, "原繁體")
            XCTAssertEqual(fallback.text, "原繁體"); XCTAssertEqual(fallback.reason, "字數未達門檻")
        }
        let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: read, isCurrent: { true }, hasFullAccess: { true }, convert: { _ in XCTFail("非繁中不轉換"); return "" }, send: { _ in (self.response("整理"), 200) })
        XCTAssertEqual(result.text, "整理")
        let failed = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(locale: "zh-TW")), read: read, isCurrent: { true }, hasFullAccess: { true }, convert: { _ in throw GroqTranscription.Failure(message: "繁中轉換失敗") })
        XCTAssertEqual(failed, .init(text: "原文", reason: "繁中轉換失敗"))
    }

    // #97：iPhone「固定輸出繁體中文」。沒有 Mac 設定、讀取失敗、Mac 選其他語言時都要轉。
    func testForceTraditionalConvertsWithoutSnapshotOnReadFailureAndOverOtherLocales() async throws {
        let convert: @MainActor (String) async throws -> String = { $0 == "原简体" ? "原繁體" : "結果繁體" }
        let neverRead: (SharedKeychain.Account) throws -> String? = { _ in XCTFail("早退不可讀金鑰"); return nil }
        let missing = await TextEnhancement.process(raw: "原简体", snapshot: .success(nil), forceTraditional: true, read: neverRead, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(missing, .init(text: "原繁體", reason: "尚未收到 iCloud（Mac）設定"))
        let unreadable = await TextEnhancement.process(raw: "原简体", snapshot: .failure(SharedKeychain.Failure(status: -1)), forceTraditional: true, read: neverRead, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(unreadable, .init(text: "原繁體", reason: "無法讀取 Mac 設定"))
        let failing = await TextEnhancement.process(raw: "原简体", snapshot: .success(nil), forceTraditional: true, read: neverRead, isCurrent: { true }, hasFullAccess: { true }, convert: { _ in throw GroqTranscription.Failure(message: "繁中轉換失敗") })
        XCTAssertEqual(failing, .init(text: "原简体", reason: "繁中轉換失敗"))
        for locale in ["en", "zh-CN", "ja"] {
            var converted: [String] = []
            let result = await TextEnhancement.process(raw: "原简体", snapshot: .success(snapshot(locale: locale)), forceTraditional: true, read: read, isCurrent: { true }, hasFullAccess: { true }, convert: { converted.append($0); return try await convert($0) }, send: { request in
                XCTAssertTrue(String(decoding: request.httpBody!, as: UTF8.self).contains("原繁體"))
                return (self.response("结果"), 200)
            })
            XCTAssertEqual(converted, ["原简体", "结果"])
            XCTAssertEqual(result, .init(text: "結果繁體", reason: nil, rawText: "原繁體"))
        }
    }

    func testForceTraditionalOffKeepsNoSnapshotRawAndRealConverterUnloaded() async throws {
        let resource = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Generated/OpenCC/cn2tw.bin")
        let converter = TraditionalChineseConverter(resourceURL: resource)
        let convert: @MainActor (String) async throws -> String = { try converter.convert($0) }
        let off = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(nil), read: read, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(off, .init(text: "里面的头发", reason: "尚未收到 iCloud（Mac）設定"))
        XCTAssertEqual(converter.statistics.loads, 0)
        let on = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(nil), forceTraditional: true, read: read, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(on, .init(text: "裡面的頭髮", reason: "尚未收到 iCloud（Mac）設定"))
        XCTAssertEqual(converter.statistics.loads, 1)
    }

    func testForceTraditionalPreferenceDefaultsOffAndPersists() {
        // 名稱給成暫存區的路徑。只給名稱的話，清空後還是會在這台電腦的偏好設定資料夾留一個空檔
        let suite = FileManager.default.temporaryDirectory.appendingPathComponent("force-traditional-\(UUID().uuidString)").path
        defer { try? FileManager.default.removeItem(atPath: suite + ".plist") }
        XCTAssertFalse(RecordPreferences(defaults: UserDefaults(suiteName: suite)!).forcesTraditionalChinese)
        UserDefaults(suiteName: suite)!.set(true, forKey: "forceTraditionalChinese") // 主 App @AppStorage 寫入的規格鍵名
        XCTAssertTrue(RecordPreferences(defaults: UserDefaults(suiteName: suite)!).forcesTraditionalChinese)
    }

    func testRealConverterStaysLazyForOtherLocalesAndConvertsThresholdAndDecline() async throws {
        let resource = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("Generated/OpenCC/cn2tw.bin")
        let converter = TraditionalChineseConverter(resourceURL: resource)
        let convert: @MainActor (String) async throws -> String = { text in
            await Task.yield()
            return try converter.convert(text)
        }
        let untranslated = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(snapshot(locale: "en", threshold: 99)),
            read: { _ in XCTFail("門檻前不可讀金鑰"); return nil }, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(untranslated.text, "里面的头发")
        XCTAssertEqual(converter.statistics.loads, 0)
        let threshold = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(snapshot(locale: "zh-TW", threshold: 99)),
            read: { _ in XCTFail("門檻前不可讀金鑰"); return nil }, isCurrent: { true }, hasFullAccess: { true }, convert: convert)
        XCTAssertEqual(threshold, .init(text: "裡面的頭髮", reason: "字數未達門檻"))
        let declined = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(snapshot(locale: "yue")),
            read: { _ in "declined:groq" }, isCurrent: { true }, hasFullAccess: { true }, convert: convert,
            send: { _ in XCTFail("拒絕整理不得送出"); return (Data(), 200) })
        XCTAssertEqual(declined, .init(text: "裡面的頭髮", reason: "已選擇只轉文字"))
        XCTAssertEqual(converter.statistics.loads, 1)
    }

    func testAllNetworkResponseAndCleanupFallbackReasons() async {
        for (data, status, reason) in [(Data("no".utf8), 200, "回應格式錯誤"), (response(""), 200, "整理結果空白"), (response("<think>nothing</think>"), 200, "整理結果空白"), (response("<transcript> </transcript>"), 200, "整理結果空白"), (response("原文原文"), 200, "整理結果過長"), (response("ok"), 500, "服務錯誤（HTTP 500）"), (Data(#"{"error":"err"}"#.utf8), 200, "服務回報錯誤")] {
            let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: read, isCurrent: { true }, hasFullAccess: { true }, send: { _ in (data, status) })
            XCTAssertEqual(result, .init(text: "原文", reason: reason))
        }
        for (error, reason): (Error, String) in [(URLError(.timedOut), "整理逾時"), (URLError(.notConnectedToInternet), "整理連線失敗"), (URLError(.cancelled), "錄音已取消"), (CancellationError(), "錄音已取消")] {
            let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: read, isCurrent: { true }, hasFullAccess: { true }, send: { _ in throw error })
            XCTAssertEqual(result, .init(text: "原文", reason: reason))
        }
    }

    private let record = LocalRecord(id: UUID(), createdAt: Date(timeIntervalSince1970: 1), rawText: "短句", finalText: "舊結果",
                                     wasEnhanced: false, recordMs: 1200, transcribeMs: 300, enhanceMs: nil)

    func testReprocessIgnoresThresholdWaitsLongerAndKeepsOriginal() async throws {
        for provider in [EnhancementProvider.groq, .openai] {
            let result = await TextEnhancement.reprocess(record, snapshot: snapshot(provider, threshold: 99), hasSync: true, forceTraditional: false,
                read: { $0 == .enhanceConsent ? provider.rawValue : "k" }, send: { request in
                    XCTAssertEqual(request.timeoutInterval, 30)
                    XCTAssertTrue(String(decoding: try JSONSerialization.data(withJSONObject: self.body(request)["messages"]!), as: UTF8.self).contains("短句"))
                    return (self.response("新結果"), 200)
                })
            let updated = try result.get()
            XCTAssertEqual([updated.rawText, updated.finalText], ["短句", "新結果"])
            XCTAssertTrue(updated.wasEnhanced)
            XCTAssertNotNil(updated.enhanceMs)
            XCTAssertEqual([updated.id.uuidString, "\(updated.createdAt)", "\(updated.recordMs)", "\(updated.transcribeMs)"],
                           [record.id.uuidString, "\(record.createdAt)", "1200", "300"])
        }
    }

    func testReprocessFailuresReturnReasonAndNeverSendWithoutConsentOrKey() async {
        let neverSend: (URLRequest) async throws -> (Data, Int) = { _ in XCTFail("不得送出"); return (Data(), 200) }
        for (consent, key, provider, reason) in [(nil, "k", EnhancementProvider.groq, "整理同意未提供或已撤回"),
                                                 ("declined:groq", "k", .groq, "已選擇只轉文字"),
                                                 ("groq", nil, .groq, "未設定 Groq 金鑰"),
                                                 ("groq", "k", .transcriptionOnly, "只轉錄")] as [(String?, String?, EnhancementProvider, String)] {
            let result = await TextEnhancement.reprocess(record, snapshot: snapshot(provider), hasSync: true, forceTraditional: false,
                read: { $0 == .enhanceConsent ? consent : key }, send: neverSend)
            XCTAssertThrowsError(try result.get()) { XCTAssertEqual($0.localizedDescription, reason) }
        }
        // 視窗問的是 Groq，按下同意前電腦改成以前同意過的 OpenAI：不能送
        let switched = await TextEnhancement.reprocess(record, agreedProvider: .groq, snapshot: snapshot(.openai), hasSync: true, forceTraditional: false,
            read: { $0 == .enhanceConsent ? "openai,groq" : "k" }, send: neverSend)
        XCTAssertThrowsError(try switched.get()) { XCTAssertEqual($0.localizedDescription, "整理服務已改成 OpenAI，請再按一次") }
        let empty = await TextEnhancement.reprocess(record, snapshot: snapshot(), hasSync: true, forceTraditional: false,
            read: read, send: { _ in (self.response(""), 200) })
        XCTAssertThrowsError(try empty.get()) { XCTAssertEqual($0.localizedDescription, "整理結果空白") }
    }

    func testConsentAndKeyAreRereadAfterTranscriptionBeforeActualSend() async {
        var consent: String? = "groq"; var key = "old"; var sends = 0; var accounts: [SharedKeychain.Account] = []
        let current = { true }
        // 代表 Whisper await 中由 App 撤回；真正 process 不可送出。
        consent = nil
        let denied = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: { accounts.append($0); return $0 == .enhanceConsent ? consent : key }, isCurrent: current, hasFullAccess: { true }, send: { _ in sends += 1; return (self.response("整理"), 200) })
        XCTAssertEqual(sends, 0); XCTAssertEqual(accounts, [.enhanceConsent]); XCTAssertEqual(denied.reason, "整理同意未提供或已撤回")
        consent = "groq"; key = "new"; accounts = []
        let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: { accounts.append($0); return $0 == .enhanceConsent ? consent : key }, isCurrent: current, hasFullAccess: { true }, send: { request in
            sends += 1; XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer new"); return (self.response("整理"), 200)
        })
        XCTAssertEqual(accounts, [.enhanceConsent, .apiKey]); XCTAssertEqual(sends, 1); XCTAssertNil(result.reason)
    }

    private func uploading(document: UUID) -> RecordingSession {
        var session = recordingSession(); let id = UUID()
        session.begin(id: id, documentIdentifier: document)
        session.started(id: id); _ = session.append(id: id, chunk: Data([1, 0])); _ = session.finish(id: id, reason: .userStop)
        return session
    }

    func testSelectionMissingKeyAndRetryBelowThresholdRemainPendingRaw() async throws {
        let document = UUID(); var session = uploading(document: document)
        let raw = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: { _ in nil }, isCurrent: { true }, hasFullAccess: { true })
        let missing = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: { $0 == .enhanceConsent ? "groq" : nil }, isCurrent: { true }, hasFullAccess: { true })
        XCTAssertEqual(missing.reason, "未設定 Groq 金鑰"); XCTAssertEqual(raw.text, missing.text)
        XCTAssertTrue(session.receive(id: session.id!, text: missing.text, documentIdentifier: document, hasSelection: true))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false)); XCTAssertEqual(session.consume(id: session.id!), "原文")
        session = uploading(document: document); session.fail(id: session.id!, reason: .timeout)
        let id = UUID(); XCTAssertNotNil(session.retry(id: id))
        let result = await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot(threshold: 99)), read: read, isCurrent: { session.id == id }, hasFullAccess: { true })
        XCTAssertEqual(result.reason, "字數未達門檻")
        XCTAssertTrue(session.receive(id: id, text: result.text, documentIdentifier: document)); XCTAssertEqual(session.state, .readyToInsert(automatically: false))
    }

    func testAwaitCursorCancelHiddenAndNormalSuccessUseRealSession() async throws {
        for action in ["normal", "cursor", "cancel", "hidden"] {
            let document = UUID(); var session = uploading(document: document); let id = session.id!
            let started = expectation(description: "send")
            var resume: CheckedContinuation<(Data, Int), Error>?
            let task = Task { @MainActor in
                await TextEnhancement.process(raw: "原文", snapshot: .success(snapshot()), read: read,
                    isCurrent: { session.id == id }, hasFullAccess: { true }, send: { _ in
                        try await withCheckedThrowingContinuation { continuation in resume = continuation; started.fulfill() }
                    })
            }
            await fulfillment(of: [started], timeout: 2)
            XCTAssertEqual(session.state, .transcribing)
            if action == "cursor" { session.observe(.key) }
            if action == "cancel" || action == "hidden" { session.cancel(); task.cancel() }
            resume?.resume(returning: (response("整理"), 200))
            let result = await task.value
            let accepted = session.receive(id: id, text: result.text, documentIdentifier: document)
            if action == "cancel" || action == "hidden" {
                XCTAssertFalse(accepted); XCTAssertEqual(session.state, .idle)
            } else {
                XCTAssertTrue(accepted); XCTAssertNil(result.reason)
                XCTAssertEqual(session.state, .readyToInsert(automatically: action == "normal"))
                var writes: [String] = []
                if session.state == .readyToInsert(automatically: true) { session.insertResult(into: UUID()) { writes.append($0) } }
                XCTAssertEqual(writes, action == "normal" ? ["整理"] : [])
            }
        }
    }
}
