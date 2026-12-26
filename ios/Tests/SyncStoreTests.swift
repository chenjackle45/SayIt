import XCTest
import Security

final class FakeSyncKeychain: SyncKeychain {
    var values: [SharedKeychain.Account: String] = [:]
    var reads = [SharedKeychain.Account]()
    var writes = 0
    var locked = false
    var failWrite = false
    var lateItem: String?
    var onRead: (() -> Void)?

    func read(_ account: SharedKeychain.Account) throws -> String? {
        reads.append(account)
        onRead?()
        if locked { throw SharedKeychain.Failure(status: errSecInteractionNotAllowed) }
        if account == .scan, let lateItem {
            self.lateItem = nil
            return lateItem
        }
        return values[account]
    }

    func write(_ value: String, for account: SharedKeychain.Account) throws {
        if failWrite { throw SharedKeychain.Failure(status: errSecIO) }
        writes += 1
        values[account] = value
    }

    func delete(_ account: SharedKeychain.Account) throws { values[account] = nil }
}

@MainActor final class SyncStoreTests: XCTestCase {
    private let vault = FakeSyncKeychain()
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    /// 名稱給成暫存資料夾裡的路徑，設定檔就寫在那裡、跟著 root 一起刪。只給名稱的話，會在這台電腦的偏好設定資料夾留下一個檔
    private lazy var defaults = UserDefaults(suiteName: root.appendingPathComponent("defaults").path)!
    private var store: SyncStore {
        SyncStore(keychain: vault, container: root, isMainApp: false, defaults: defaults, resources: Result { try testPrompts() })
    }
    private var folder: URL { root.appendingPathComponent("scan") }
    private func files() throws -> [URL] { try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    @discardableResult private func apply(_ data: SyncBundle, result: GroqKeyValidation.Check = .verified) async throws -> SyncStore.Receipt {
        try await store.apply(data, prompts: testPrompts(), isCurrent: { true }) { _ in result }
    }

    func testLocalItemAndSourceRouting() async throws {
        let _: SyncKeychain.Type = SharedKeychain.self
        let query = SharedKeychain.query(.scan, group: "test")
        XCTAssertEqual(query[kSecAttrSynchronizable as String] as? Bool, false)
        XCTAssertEqual(query[kSecAttrAccessGroup as String] as? String, "test")
        XCTAssertEqual(SharedKeychain.valueAttributes("x", for: .scan)[kSecAttrAccessible as String] as? String,
                       kSecAttrAccessibleWhenUnlockedThisDeviceOnly as String)
        XCTAssertEqual(try store.source(), .iCloud)
        XCTAssertThrowsError(try store.selectScan(true))
        try store.setKey("cloud", for: .groq)
        try store.setKey("delete", for: .gemini)
        try store.setKey(nil, for: .gemini)
        XCTAssertNil(vault.values[.gemini])
        XCTAssertEqual(try store.read(.apiKey, expecting: .iCloud), "cloud")
        vault.values[.consent] = "agreed"
        vault.values[.anthropic] = "never-borrow"
        let bundle = try testBundle(settings: ["llmProvider": "openai", "llmModel": "gpt-6-luna"],
                                    keys: ["groq": "top-secret", "openai": "old-secret"], terms: ["a"])
        let first = try await apply(bundle, result: .rateLimited)
        XCTAssertTrue(first.unverified)
        XCTAssertTrue(first.retained.isEmpty)
        XCTAssertNil(try store.read(.anthropic))
        XCTAssertEqual(try store.read(.consent), "agreed")
        #if os(macOS)
        // macOS 沙箱內 Foundation 可能讀回 false，直接核對排除備份的延伸屬性。
        XCTAssertGreaterThan(getxattr(folder.path, "com.apple.metadata:com_apple_backup_excludeItem", nil, 0, 0, 0), 0)
        #endif
        let data = try Data(contentsOf: XCTUnwrap(files().first))
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("secret"))
        let old = try store.source()
        XCTAssertThrowsError(try store.read(.apiKey, expecting: .iCloud))
        let next = try await store.apply(testBundle(settings: ["llmProvider": "bad"], keys: ["groq": "top-secret"]),
            prompts: testPrompts(), isCurrent: { true }) { _ in XCTFail("相同金鑰不重驗"); return .failed("錯誤") }
        XCTAssertEqual(next, .init(unverified: false, invalidPair: true, retained: [.openai], provider: .openai))
        let current = try store.source()
        XCTAssertNotEqual(current, old)
        XCTAssertEqual(try store.read(.openai, expecting: current), "old-secret")
        XCTAssertThrowsError(try store.read(.apiKey, expecting: old))
        try store.setKey("new", for: .groq)
        try store.setKey(nil, for: .openai)
        XCTAssertEqual(try store.read(.apiKey, expecting: current), "new")
        XCTAssertNil(try store.read(.openai))
        try store.selectScan(false)
        XCTAssertThrowsError(try store.read(.apiKey, expecting: current))
        XCTAssertEqual(try store.read(.apiKey), "cloud")
        XCTAssertEqual(try store.source(), .iCloud)
        try store.setKey("cloud2", for: .groq)
        XCTAssertEqual(try store.read(.apiKey), "cloud2")
        XCTAssertThrowsError(try store.setKey("invalid", for: .transcriptionOnly)) {
            XCTAssertEqual($0.localizedDescription, "只轉錄沒有整理金鑰")
        }
        let reopened = SyncStore(keychain: vault, container: root, isMainApp: true, defaults: defaults)
        try reopened.selectScan(true)
        XCTAssertEqual(try reopened.source(), current)
        XCTAssertEqual(try IosSyncedSettings.dictionary { try reopened.read($0) }?.terms.first?.term, "a")
    }

    func testFailuresDoNotActivateOrLeavePartialFiles() async throws {
        try await apply(testBundle(terms: ["before"]))
        let before = vault.values
        let urls = try files()
        for step in ["401", "cancel", "keychain", "directory"] {
            vault.failWrite = step == "keychain"
            let target = step == "directory" ? SyncStore(keychain: vault, container: urls[0], defaults: defaults) : store
            do {
                _ = try await target.apply(testBundle(keys: ["groq": "changed"], terms: []), prompts: testPrompts(),
                                           isCurrent: { step != "cancel" }) { key in
                    XCTAssertEqual(key, "changed")
                    return step == "401" ? .failed("拒絕") : .rateLimited
                }
                XCTFail(step)
            } catch {
                if step == "401" { XCTAssertEqual(error.localizedDescription, "拒絕") }
                if step == "cancel" { XCTAssertEqual(error as? SyncError, .sourceChanged) }
            }
            XCTAssertEqual(vault.values, before)
            XCTAssertEqual(try files(), urls)
        }
        XCTAssertEqual(try store.read(.apiKey), "a")
        XCTAssertEqual(try IosSyncedSettings.dictionary { try store.read($0) }?.terms.first?.term, "before")
    }

    func testProtectedFileFailureAndLargeSnapshot() async throws {
        struct Row: Decodable { let bundle: SyncBundle }
        let rows = try JSONDecoder().decode([String: Row].self, from: syncFixture("sync-ios/expected"))
        let large = try XCTUnwrap(rows["oversize"]?.bundle)
        try await apply(large)
        let old = try files()
        let source = try store.source()
        XCTAssertGreaterThan(try XCTUnwrap(store.read(.snapshot)).utf8.count, 65_000)
        var attempted = false
        do {
            _ = try await store.apply(large, prompts: testPrompts(), isCurrent: { true }, writeData: { data, file, options in
                attempted = true
                XCTAssertEqual(options, [.atomic, .completeFileProtection])
                try data.write(to: file, options: options)
                throw CocoaError(.fileWriteUnknown)
            }, validate: { _ in XCTFail(); return .verified })
            XCTFail()
        } catch { XCTAssertEqual((error as? CocoaError)?.code, .fileWriteUnknown) }
        XCTAssertTrue(attempted)
        XCTAssertEqual(try files(), old)
        XCTAssertEqual(try store.source(), source)
    }

    func testReadFailureAndStartupCleanup() async throws {
        try await apply(testBundle())
        let current = try files()[0]
        let orphan = folder.appendingPathComponent(UUID().uuidString)
        try Data().write(to: orphan)
        let item = vault.values[.scan]
        vault.reads = []
        for locked in [true, false] {
            vault.locked = locked
            vault.values[.scan] = "?"
            let app = SyncStore(keychain: vault, container: root, isMainApp: true, defaults: defaults)
            XCTAssertThrowsError(try app.source())
            XCTAssertThrowsError(try app.read(.apiKey))
            XCTAssertThrowsError(try app.read(.snapshot))
            XCTAssertThrowsError(try app.setKey("x", for: .groq))
            XCTAssertEqual(try files().count, 2)
        }
        XCTAssertEqual(Set(vault.reads), [.scan])
        vault.values[.scan] = item
        _ = store
        XCTAssertEqual(try files().count, 2)
        _ = SyncStore(keychain: vault, container: root, isMainApp: true, defaults: defaults)
        XCTAssertEqual(try files(), [current])
        let valid = try Data(contentsOf: current)
        for field in ["snapshot", "dictionary"] {
            var data = try XCTUnwrap(JSONSerialization.jsonObject(with: valid) as? [String: Any])
            var part = try XCTUnwrap(data[field] as? [String: Any])
            part["version"] = 2
            data[field] = part
            try JSONSerialization.data(withJSONObject: data).write(to: current)
            XCTAssertThrowsError(try store.read(.dictionary))
        }
        try Data("broken".utf8).write(to: current)
        vault.reads.removeAll()
        vault.onRead = { [unowned self] in
            if vault.reads.count == 2 { try? valid.write(to: current) }
        }
        XCTAssertThrowsError(try store.read(.snapshot))
        XCTAssertEqual(vault.reads, [.scan, .scan])
        try FileManager.default.removeItem(at: current)
        XCTAssertThrowsError(try store.read(.dictionary))
        XCTAssertEqual(Set(vault.reads), [.scan])
    }

    func testRescanCannotReplaceUnreadableVersion() async throws {
        try await apply(testBundle(terms: ["保留"]))
        let before = vault.values
        let file = try XCTUnwrap(files().first)
        try FileManager.default.setAttributes([.posixPermissions: 0], ofItemAtPath: file.path)
        do {
            try await apply(testBundle(keys: ["groq": "changed"]))
            XCTFail("舊版不可讀時不得提交")
        } catch { XCTAssertEqual((error as? CocoaError)?.code, .fileReadNoPermission) }
        XCTAssertEqual(vault.values, before)
        XCTAssertEqual(try files(), [file])
    }

    func testRescanAfterMissingVersion() async throws {
        try await apply(testBundle(settings: ["llmProvider": "openai", "llmModel": "gpt-6-luna"], terms: ["old"]))
        try FileManager.default.removeItem(at: files()[0])
        XCTAssertThrowsError(try store.read(.snapshot))
        try await apply(testBundle(settings: ["llmProvider": "bad"], terms: ["new"]))
        XCTAssertEqual(try IosSyncedSettings.snapshot { try store.read($0) }?.provider, .transcriptionOnly)
        XCTAssertEqual(try IosSyncedSettings.dictionary { try store.read($0) }?.terms.first?.term, "new")
    }

    func testRescanAfterCorruptVersion() async throws {
        try await apply(testBundle(terms: ["old"]))
        try Data("broken".utf8).write(to: files()[0])
        XCTAssertThrowsError(try store.read(.dictionary))
        try await apply(testBundle())
        XCTAssertEqual(try IosSyncedSettings.dictionary { try store.read($0) }?.terms.count, 0)
    }

    func testStaleReaderRetriesNewVersionOnly() async throws {
        try await apply(testBundle(terms: ["A"]))
        let a = vault.values[.scan]
        let old = try store.source()
        try await apply(testBundle(terms: ["B"]))
        XCTAssertEqual(try files().count, 1)
        vault.lateItem = a
        XCTAssertEqual(try IosSyncedSettings.snapshot { try store.read($0) }?.whisperPrompt, "Important Vocabulary: B")
        vault.lateItem = a
        XCTAssertThrowsError(try store.read(.snapshot, expecting: old))
        try store.selectScan(false)
        vault.lateItem = a
        XCTAssertThrowsError(try store.read(.dictionary))
        try store.selectScan(true)
        try FileManager.default.removeItem(at: files()[0])
        vault.lateItem = a
        XCTAssertThrowsError(try store.read(.dictionary))
    }

    func testModifiedWhileValidating() async throws {
        try await apply(testBundle())
        let current = try store.source()
        do {
            _ = try await store.apply(testBundle(keys: ["groq": "another"]), prompts: testPrompts(), isCurrent: { true }) { _ in
                try? self.store.setKey("manual", for: .groq)
                return .verified
            }
            XCTFail()
        } catch { XCTAssertEqual(error as? SyncError, .sourceChanged) }
        XCTAssertEqual(try store.read(.apiKey, expecting: current), "manual")
    }

    func testPhoneOnlyRequestAndFrozenChoice() async throws {
        try store.agreeToAudio()
        try store.setKey("test", for: .groq)
        let initial = try store.effectiveSettings(expecting: .iCloud)
        XCTAssertFalse(initial.hasSync)
        XCTAssertFalse(initial.canFollow)
        XCTAssertEqual(initial.snapshot.model, "qwen/qwen3.8-27b")
        XCTAssertEqual(initial.snapshot.systemPrompt, try testPrompts().content.autoByUiLocale["zh-TW"]?["minimal"])
        XCTAssertTrue(initial.snapshot.wrapTranscript)
        XCTAssertEqual(initial.snapshot.threshold, 0)
        let groq = try TextEnhancement.makeRequest(raw: "測試", snapshot: XCTUnwrap(SpeechRequest(.record, store: store).snapshot), key: "test")
        XCTAssertEqual(groq.url?.host, "api.groq.com")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(groq.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["model"] as? String, "qwen/qwen3.8-27b")
        try store.setKey("test", for: .openai)
        store.localChoice = (.openai, "gpt-5.6-luna")
        XCTAssertFalse(try store.effectiveSettings(expecting: .iCloud).canFollow)
        var request = try SpeechRequest(.record, store: store)
        XCTAssertEqual(request.prompt, .enhancement(.iCloud, .openai))
        store.localChoice = (.gemini, "expired")
        XCTAssertTrue(try request.answer(true))
        XCTAssertEqual(try SpeechRequest(.record, store: store).snapshot?.model, "gemini-3.5-flash-lite")
        let result = await TextEnhancement.process(raw: "测试", snapshot: request.snapshotResult,
            hasSync: request.usesTranscriptLocale, read: request.read, isCurrent: { true }, hasFullAccess: { true },
            convert: { _ in XCTFail(); return "" }, send: { url in
                XCTAssertEqual(url.url?.host, "api.openai.com")
                let body = try JSONSerialization.jsonObject(with: XCTUnwrap(url.httpBody)) as? [String: Any]
                XCTAssertEqual(body?["model"] as? String, "gpt-5.6-luna")
                return (Data(#"{"choices":[{"message":{"content":"测试。"}}]}"#.utf8), 200)
            })
        XCTAssertEqual(result.text, "测试。")
        store.localChoice = (.openai, "gpt-5.6-luna")
        try store.setKey(nil, for: .openai)
        XCTAssertEqual(try SpeechRequest(.record, store: store).snapshot?.provider, .openai)
        let missing = await TextEnhancement.process(raw: "测试", snapshot: request.snapshotResult,
            hasSync: request.usesTranscriptLocale, forceTraditional: true, read: request.read, isCurrent: { true },
            hasFullAccess: { true }, convert: { _ in "測試" })
        XCTAssertEqual(missing.text, "測試")
        XCTAssertEqual(missing.reason, "未設定 OpenAI 金鑰")
    }

    func testManualKeySaveUsesThatServiceUnlessAlreadyInUse() throws {
        try store.saveKeyAndUse("test", for: .groq, expecting: .iCloud)
        XCTAssertNil(store.localChoice)
        let openaiDefault = try XCTUnwrap(store.resources.get().catalog.llm["openai"]?.first(where: \.isDefault)?.id)
        try store.saveKeyAndUse("test", for: .openai, expecting: .iCloud)
        XCTAssertEqual(store.localChoice?.provider, .openai)
        XCTAssertEqual(store.localChoice?.model, openaiDefault)
        XCTAssertEqual(try store.effectiveSettings(expecting: .iCloud).snapshot.provider, .openai)
        XCTAssertEqual(try store.read(EnhancementProvider.openai.keyAccount, expecting: .iCloud), "test")
        // 寫入失敗：拋錯，原本的服務不變
        vault.failWrite = true
        XCTAssertThrowsError(try store.saveKeyAndUse("bad", for: .anthropic, expecting: .iCloud))
        vault.failWrite = false
        XCTAssertEqual(store.localChoice?.provider, .openai)
        // 同一家換金鑰不改寫選擇（自選的模型留著）
        store.localChoice = (.openai, "gpt-5.6-luna")
        try store.saveKeyAndUse("again", for: .openai, expecting: .iCloud)
        XCTAssertEqual(store.localChoice?.model, "gpt-5.6-luna")
        // 存 Groq 金鑰不動整理服務
        try store.saveKeyAndUse("again", for: .groq, expecting: .iCloud)
        XCTAssertEqual(store.localChoice?.provider, .openai)
        // 選了只轉錄時加整理金鑰，不自動打開整理
        store.localChoice = (.transcriptionOnly, "")
        try store.saveKeyAndUse("test", for: .gemini, expecting: .iCloud)
        XCTAssertEqual(store.localChoice?.provider, .transcriptionOnly)
        // 讀不到目前設定：整個失敗，金鑰也不寫
        vault.values[.snapshot] = "broken"
        XCTAssertThrowsError(try store.saveKeyAndUse("new", for: .anthropic, expecting: .iCloud))
        XCTAssertNil(try store.read(EnhancementProvider.anthropic.keyAccount, expecting: .iCloud))
    }

    func testManualKeyForSyncedServiceKeepsFollowingComputer() async throws {
        try await apply(testBundle(settings: ["llmProvider": "openai", "llmModel": "gpt-6-luna"]))
        try store.saveKeyAndUse("mine", for: .openai, expecting: try store.source())
        XCTAssertNil(store.localChoice)
        // 電腦之後改用別家，手機照樣跟著
        try await apply(testBundle(settings: ["llmProvider": "gemini", "llmModel": "gemini-3.6-flash"]))
        XCTAssertEqual(try store.effectiveSettings(expecting: try store.source()).snapshot.provider, .gemini)
    }

    func testRetiredModelUsesMarkedDefaultRegardlessOfOrder() throws {
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: syncFixture("sync-ios/models")) as? [String: Any])
        var llm = try XCTUnwrap(json["llm"] as? [String: [[String: Any]]])
        llm["gemini"]?.reverse()
        json["llm"] = llm
        let prompts = try SyncPrompts(prompts: syncFixture("sync-alignment/prompts"), models: JSONSerialization.data(withJSONObject: json))
        let keyboard = SyncStore(keychain: vault, container: root, defaults: defaults, resources: .success(prompts))
        store.localChoice = (.gemini, "expired")
        XCTAssertEqual(try keyboard.effectiveSettings(expecting: .iCloud).snapshot.model, "gemini-3.5-flash-lite")
    }

    func testPhonePromptRequests() throws {
        func request() throws -> [String] {
            let snapshot = try XCTUnwrap(SpeechRequest(.record, store: store).snapshot)
            let sent = try TextEnhancement.makeRequest(raw: "原文", snapshot: snapshot, key: "test")
            let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(sent.httpBody)) as? [String: Any])
            return try XCTUnwrap(body["messages"] as? [[String: String]]).compactMap { $0["content"] }
        }
        let auto = try XCTUnwrap(testPrompts().content.autoByUiLocale["zh-TW"])
        let minimal = try XCTUnwrap(auto["minimal"])
        let active = try XCTUnwrap(auto["active"])
        let tagged = "<transcript>\n原文\n</transcript>"
        XCTAssertEqual(try request(), [minimal, tagged])
        store.selectPrompt("active")
        XCTAssertEqual(try request(), [active, "原文"])
        XCTAssertEqual(try store.beginCustomPrompt(), active)
        XCTAssertEqual(try request(), [active, "原文"])
        store.saveCustomPrompt("我自己寫的")
        XCTAssertEqual(try request(), ["我自己寫的", "原文"])
        store.selectPrompt("minimal")
        XCTAssertEqual(try request(), [minimal, tagged])
        store.saveCustomPrompt(minimal + "保留語氣")
        XCTAssertEqual(try request(), [minimal + "保留語氣", tagged])
        XCTAssertEqual(try store.beginCustomPrompt(), minimal + "保留語氣")
    }

    func testPromptSourcesAndLocale() async throws {
        store.localChoice = (.groq, "openai/gpt-oss-20b")
        let prompts = try testPrompts()
        try await apply(testBundle(settings: ["promptMode": "minimal", "customPrompt": "另存的指示"]))
        XCTAssertEqual(try store.beginCustomPrompt(), "另存的指示")
        XCTAssertNil(store.localPromptMode)
        store.selectPrompt("active")
        try store.selectScan(false)
        XCTAssertEqual(try store.beginCustomPrompt(), prompts.content.autoByUiLocale["zh-TW"]?["active"])
        store.saveCustomPrompt("手機")
        for scan in [false, true] {
            let text = scan ? "掃碼 <transcript>" : "雲端 <transcript>"
            let bundle = try testBundle(settings: ["promptMode": "custom", "customPrompt": text,
                "uiLocale": "en", "transcriptionLocale": scan ? "ja" : "auto"])
            if scan { try await apply(bundle) }
            else {
                let cloud = try prompts.convert(bundle, previous: nil, at: Date()).content.snapshot
                vault.values[.snapshot] = String(decoding: try JSONEncoder().encode(cloud), as: UTF8.self)
            }
            func current() throws -> IosSnapshot { try store.effectiveSettings(expecting: store.source()).snapshot }
            XCTAssertEqual(try current().systemPrompt, "手機")
            store.selectPrompt(nil)
            XCTAssertEqual(try current().systemPrompt, text)
            XCTAssertFalse(try current().wrapTranscript)
            XCTAssertEqual(try current().model, "openai/gpt-oss-20b")
            let localized = scan ? prompts.content.byLocale["ja"] : prompts.content.autoByUiLocale["en"]
            for mode in ["minimal", "active"] {
                store.selectPrompt(mode)
                XCTAssertEqual(try current().systemPrompt, localized?[mode])
                XCTAssertEqual(try current().wrapTranscript, mode == "minimal")
            }
            XCTAssertEqual(try store.beginCustomPrompt(), "手機")
            XCTAssertEqual(try current().systemPrompt, "手機")
        }
    }

    func testBuiltInWrappingDependsOnMode() throws {
        let data = Data(#"{"content":{"autoByUiLocale":{"zh-TW":{"minimal":"精簡","active":"<transcript>"}},"byLocale":{},"editByUiLocale":{}}}"#.utf8)
        let prompts = try SyncPrompts(prompts: data, models: syncFixture("sync-ios/models"))
        let phone = SyncStore(keychain: vault, container: root, defaults: defaults, resources: .success(prompts))
        phone.selectPrompt("minimal")
        XCTAssertTrue(try phone.effectiveSettings(expecting: .iCloud).snapshot.wrapTranscript)
        phone.selectPrompt("active")
        XCTAssertFalse(try phone.effectiveSettings(expecting: .iCloud).snapshot.wrapTranscript)
    }

    func testPromptSaveLimits() throws {
        let limit = String(repeating: "😀", count: 20_000)
        XCTAssertFalse(store.canSavePrompt(" \n\t"))
        XCTAssertTrue(store.canSavePrompt(limit))
        XCTAssertFalse(store.canSavePrompt(limit + "\u{301}"))
        let seed = try store.beginCustomPrompt()
        XCTAssertTrue(store.canSavePrompt(seed))
        store.saveCustomPrompt(seed)
        XCTAssertFalse(store.canSavePrompt(seed))
        XCTAssertTrue(store.canSavePrompt(seed + "改"))
    }

    func testChoiceSurvivesBothSources() async throws {
        store.localChoice = (.gemini, "gemini-3.6-flash")
        let bundle = try testBundle(settings: ["llmProvider": "anthropic", "llmModel": "claude-haiku-5-5",
            "promptMode": "custom", "customPrompt": "同步指示", "shortText": ["enabled": true, "chars": 16]])
        let cloud = try testPrompts().convert(bundle, previous: nil, at: Date()).content.snapshot
        vault.values[.snapshot] = String(decoding: try JSONEncoder().encode(cloud), as: UTF8.self)
        for step in 0...3 {
            if step == 1 || step == 2 { try await apply(bundle) }
            if step == 3 { try store.selectScan(false) }
            let value = try store.effectiveSettings(expecting: store.source())
            XCTAssertTrue(value.hasSync)
            XCTAssertTrue(try SpeechRequest(.record, store: store).usesTranscriptLocale)
            XCTAssertTrue(value.canFollow)
            XCTAssertEqual(value.snapshot.provider, .gemini)
            XCTAssertEqual(value.snapshot.model, "gemini-3.6-flash")
            XCTAssertEqual(value.snapshot.systemPrompt, "同步指示")
            XCTAssertEqual(value.snapshot.threshold, 16)
        }
        store.localChoice = nil
        XCTAssertEqual(try store.effectiveSettings(expecting: .iCloud).snapshot, cloud)
        XCTAssertFalse(try store.effectiveSettings(expecting: .iCloud).canFollow)
        try store.selectScan(true)
        XCTAssertEqual(try SpeechRequest(.record, store: store).snapshot?.provider, .anthropic)
        vault.values[.snapshot] = "broken"
        try store.selectScan(false)
        store.localChoice = (.gemini, "gemini-3.6-flash")
        XCTAssertThrowsError(try store.effectiveSettings(expecting: .iCloud))
        XCTAssertNil(try SpeechRequest(.record, store: store).snapshot)
    }

    func testLegacyDisclosureAndRetryDecisions() async throws {
        let old = root.appendingPathComponent(UUID().uuidString + ".pcm")
        vault.values[.consent] = "agreed"
        vault.values[.enhanceConsent] = "openai,declined:gemini"
        XCTAssertFalse(try store.hasScan())
        XCTAssertEqual(try SpeechRequest(.retry(old), store: store).prompt, .enhancement(.iCloud, .groq))
        XCTAssertEqual(try SpeechRequest(.retry(root.appendingPathComponent("unknown.pcm")), store: store).prompt?.title, "確認重送來源")
        XCTAssertEqual(try store.read(.enhanceConsent, expecting: .iCloud), "openai,declined:gemini")
        XCTAssertEqual(try SpeechRequest(.record, store: store).prompt, .enhancement(.iCloud, .groq))
        try await apply(testBundle(settings: ["llmProvider": "openai", "llmModel": "gpt-6-luna"]))
        XCTAssertTrue(try store.hasScan())
        let current = try store.source()
        let cloud = root.appendingPathComponent(SyncSource.iCloud.pcmName(UUID()))
        XCTAssertEqual(try SpeechRequest(.retry(cloud), store: store).prompt?.body, "這段錄音是用iCloud（Mac）錄的，要改用掃碼（電腦）送出嗎？")
        var request = try SpeechRequest(.retry(old), store: store)
        XCTAssertEqual(request.prompt?.title, "確認重送來源")
        XCTAssertEqual(request.prompt?.body, "這段舊錄音的來源不明，要改用掃碼（電腦）送出嗎？")
        XCTAssertFalse(try request.answer(false))
        XCTAssertTrue(try request.answer(true))
        XCTAssertEqual(request.prompt, .audio(current))
        XCTAssertEqual(request.prompt?.title, "同意傳送錄音到 Groq")
        XCTAssertTrue(request.prompt!.body.contains("錄音與 Whisper 提示詞（詞庫正確寫法）"))
        XCTAssertTrue(request.prompt!.body.contains("同意適用於 iCloud 和掃碼"))
        XCTAssertFalse(try request.answer(false))
        XCTAssertEqual(vault.values[.consent], "agreed")
        XCTAssertTrue(try request.answer(true))
        XCTAssertEqual(request.prompt, .enhancement(current, .openai))
        XCTAssertEqual(request.prompt?.title, "同意傳送文字到 OpenAI")
        XCTAssertTrue(request.prompt!.body.contains("逐字稿、整理指示（含自訂指示），以及你選來修改的文字"))
        XCTAssertTrue(request.prompt!.body.contains("同意適用於 iCloud 和掃碼"))
        XCTAssertFalse(try request.answer(false))
        XCTAssertEqual(vault.values[.enhanceConsent], "declined:gemini,declined:openai")
        let same = root.appendingPathComponent(current.pcmName(UUID()))
        XCTAssertNil(try SpeechRequest(.retry(same), store: store).prompt)
        try store.setEnhancementConsent(true, provider: .openai)
        XCTAssertEqual(try request.read(.enhanceConsent), "declined:gemini,v2:openai,edit:openai")
        XCTAssertEqual(try request.read(.consent), "agreed")
        try store.selectScan(false)
        XCTAssertTrue(try store.hasScan())
        XCTAssertEqual(try store.read(.consent, expecting: .iCloud), "agreed")
        XCTAssertEqual(try SpeechRequest(.retry(old), store: store).prompt?.title, "確認重送來源")
        let switched = try SpeechRequest(.retry(same), store: store)
        XCTAssertEqual(switched.prompt?.body, "這段錄音是用掃碼（電腦）錄的，要改用iCloud（Mac）送出嗎？")
        vault.values[.consent] = nil
        try store.selectScan(true)
        XCTAssertEqual(try SpeechRequest(.retry(same), store: store).prompt, .audio(current))
    }

    func testOnlyTranscriptionNeverReadsEnhancementConsentAndUnreadableSnapshotStops() async throws {
        try await apply(testBundle(settings: ["llmProvider": "bad"]))
        store.localChoice = (.gemini, "gemini-3.6-flash")
        XCTAssertTrue(try store.effectiveSettings(expecting: store.source()).canFollow)
        XCTAssertEqual(try SpeechRequest(.record, store: store).snapshot?.provider, .gemini)
        store.localChoice = nil
        XCTAssertEqual(try SpeechRequest(.record, store: store).snapshot?.provider, .transcriptionOnly)
        try store.agreeToAudio()
        vault.reads = []
        let request = try SpeechRequest(.record, store: store)
        XCTAssertEqual(request.action, .record)
        XCTAssertNil(request.prompt)
        XCTAssertFalse(vault.reads.contains(.enhanceConsent))
        try Data("broken".utf8).write(to: files()[0])
        XCTAssertThrowsError(try SpeechRequest(.record, store: store)) {
            XCTAssertEqual($0.localizedDescription, "無法讀取同步資料，請重新掃碼。")
        }
        XCTAssertFalse(vault.reads.contains(.snapshot))
    }

    func testSnapshotReadStopsOnSourceChangeOrMissingScanFile() async throws {
        try await apply(testBundle())
        let scan = try XCTUnwrap(vault.values[.scan])
        try FileManager.default.removeItem(at: files()[0])
        XCTAssertThrowsError(try SpeechRequest(.record, store: store))
        try store.selectScan(false)
        vault.reads = []
        vault.onRead = { [unowned vault] in
            if vault.reads.count == 2 { vault.lateItem = scan }
        }
        XCTAssertThrowsError(try SpeechRequest(.record, store: store)) {
            XCTAssertEqual($0 as? SyncError, .sourceChanged)
        }
    }

    func testEnhancementReadFailureAllowsOriginalOnlyForUnchangedCloud() async throws {
        try await apply(testBundle(settings: ["llmProvider": "groq", "llmModel": "openai/gpt-oss-120b"]))
        try store.agreeToAudio()
        try store.setEnhancementConsent(true, provider: .groq)
        let action = SpeechRequest.Action.record
        let scan = try SpeechRequest(action, store: store)
        vault.values[.snapshot] = try store.read(.snapshot)
        try store.selectScan(false)
        let cloud = try SpeechRequest(action, store: store)
        XCTAssertNil(cloud.prompt)
        vault.locked = true
        XCTAssertThrowsError(try scan.read(.enhanceConsent)) { XCTAssertTrue(scan.shouldPreserveRecording(after: $0)) }
        XCTAssertThrowsError(try cloud.read(.enhanceConsent)) { XCTAssertFalse(cloud.shouldPreserveRecording(after: $0)) }
        let result = await TextEnhancement.process(raw: "原文", snapshot: cloud.snapshotResult,
            read: cloud.read, isCurrent: { true }, hasFullAccess: { true }, convert: { $0 })
        XCTAssertEqual(result, .init(text: "原文", reason: "無法讀取整理同意或金鑰"))
        vault.locked = false
        try store.selectScan(true)
        XCTAssertThrowsError(try cloud.read(.enhanceConsent)) { XCTAssertTrue(cloud.shouldPreserveRecording(after: $0)) }
    }

    func testRescanWhileAnsweringAndBeforeEnhancement() async throws {
        let bundle = try testBundle(settings: ["llmProvider": "groq", "llmModel": "openai/gpt-oss-120b"])
        try await apply(bundle)
        let first = try store.source()
        let file = root.appendingPathComponent(first.pcmName(UUID()))
        var stale = try SpeechRequest(.retry(file), store: store)
        try await apply(bundle)
        XCTAssertThrowsError(try stale.answer(true))
        XCTAssertNil(vault.values[.consent])
        var retry = try SpeechRequest(.retry(file), store: store)
        XCTAssertEqual(retry.prompt?.body, "這段錄音是用掃碼（電腦）錄的，要改用新匯入的掃碼設定送出嗎？")
        for _ in 0..<3 { XCTAssertTrue(try retry.answer(true)) }
        XCTAssertNil(retry.prompt)
        XCTAssertEqual(retry.action, .retry(file))
        XCTAssertFalse(try retry.answer(true))
        try store.setKey("after401", for: .groq)
        XCTAssertEqual(try retry.read(.apiKey), "after401")
        let current = root.appendingPathComponent(retry.source.pcmName(UUID()))
        XCTAssertNil(try SpeechRequest(.retry(current), store: store).prompt)
        var sends = 0
        let result = await TextEnhancement.process(raw: "原文", snapshot: .success(retry.snapshot),
            read: retry.read, isCurrent: { true }, hasFullAccess: { true },
            convert: { text in try self.store.selectScan(false); return text },
            send: { _ in sends += 1; return (Data(), 200) })
        XCTAssertEqual(sends, 0)
        XCTAssertEqual(result.text, "原文")
        XCTAssertThrowsError(try retry.read(.enhanceConsent)) {
            XCTAssertEqual($0.localizedDescription, "資料來源或匯入版本已變更，請重試。")
        }
        try store.selectScan(true)
        vault.values[.enhanceConsent] = nil
        var recording = try SpeechRequest(.record, store: store)
        XCTAssertTrue(try recording.answer(false))
        XCTAssertNil(recording.prompt)
        XCTAssertEqual(vault.values[.enhanceConsent], "declined:groq")
    }

    func testRecordingRecoveryAndConfirmation() async throws {
        let folder = root.appendingPathComponent("recordings")
        try await apply(testBundle())
        let a = try store.source()
        var session = RecordingSession(directory: folder)
        let id = UUID()
        XCTAssertTrue(session.begin(id: id, source: a))
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 2])))
        _ = session.finish(id: id, reason: .userStop)
        session.fail(id: id, reason: .unauthorized)
        let file = try XCTUnwrap(RecordingSession(directory: folder).audioURL)
        XCTAssertEqual(SyncSource.recorded(in: file), a)
        try store.setKey("manual", for: .groq)
        XCTAssertFalse(try store.source().needsConfirmation(for: file))
        try await apply(testBundle())
        XCTAssertTrue(try store.source().needsConfirmation(for: file))
        XCTAssertTrue(SyncSource.iCloud.needsConfirmation(for: file))
        for name in ["old.pcm", "old.x.pcm", "old.c.extra.pcm", "old.x.\(id).pcm", "old.s.\(id).extra.pcm"] {
            XCTAssertNil(SyncSource.recorded(in: folder.appendingPathComponent(name)))
        }
        let legacy = folder.appendingPathComponent("\(id).pcm")
        try FileManager.default.moveItem(at: file, to: legacy)
        XCTAssertTrue(SyncSource.iCloud.needsConfirmation(for: try XCTUnwrap(RecordingSession(directory: folder).audioURL)))
        let cloud = folder.appendingPathComponent(SyncSource.iCloud.pcmName(id))
        try FileManager.default.moveItem(at: legacy, to: cloud)
        XCTAssertFalse(SyncSource.iCloud.needsConfirmation(for: cloud))
        XCTAssertTrue(a.needsConfirmation(for: cloud))
        try LocalRecordStore(container: root).deleteAll()
        XCTAssertNil(RecordingSession(directory: folder).audioURL)
    }
}
