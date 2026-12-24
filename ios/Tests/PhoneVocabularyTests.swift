import XCTest

/// 都從真正送出的轉文字請求看結果，不看中間資料。
@MainActor final class PhoneVocabularyTests: XCTestCase {
    private let vault = FakeSyncKeychain()
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    /// 名稱給成暫存資料夾裡的路徑，設定檔就寫在那裡、跟著 root 一起刪。只給名稱的話，會在這台電腦的偏好設定資料夾留下一個檔
    private lazy var defaults = UserDefaults(suiteName: root.appendingPathComponent("defaults").path)!
    /// 每次重建，等於重開 App 或換到鍵盤讀
    private var store: SyncStore {
        SyncStore(keychain: vault, container: root, isMainApp: false, defaults: defaults, resources: Result { try testPrompts() })
    }
    private var words: URL { root.appendingPathComponent("vocabulary/words.json") }

    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    private func scan(_ terms: [String]?, settings: [String: Any] = [:]) async throws {
        _ = try await store.apply(testBundle(settings: settings, terms: terms), prompts: testPrompts(), isCurrent: { true }) { _ in .verified }
    }

    /// iCloud 的詞表和詞庫是兩筆，可以各自先到
    private func cloud(prompt: String? = nil, terms: [String]? = nil, settings: [String: Any] = [:]) throws {
        if prompt != nil || !settings.isEmpty {
            var snapshot = try testPrompts().convert(testBundle(settings: settings), previous: nil, at: Date()).content.snapshot
            snapshot.whisperPrompt = prompt ?? ""
            vault.values[.snapshot] = String(decoding: try JSONEncoder().encode(snapshot), as: UTF8.self)
        }
        if let terms {
            let dictionary = IosDictionary(version: 1, terms: terms.map { .init(term: $0, source: .manual) }, omittedCount: 0, updatedAt: "")
            vault.values[.dictionary] = String(decoding: try JSONEncoder().encode(dictionary), as: UTF8.self)
        }
    }

    private func change(_ edit: (inout PhoneVocabulary) -> Void) throws { try store.phoneVocabulary.update(edit) }

    private func field(_ name: String, in request: SpeechRequest) -> String? {
        let body = String(decoding: GroqTranscription.makeMultipart(wav: Data(), boundary: "b", snapshot: request.transcriptionSnapshot), as: UTF8.self)
        guard let start = body.range(of: "name=\"\(name)\"\r\n\r\n")?.upperBound else { return nil }
        return String(body[start...].prefix { $0 != "\r\n" })
    }

    private func sentWords() throws -> String? {
        try field("prompt", in: SpeechRequest(.record, store: store)).map { String($0.dropFirst("Important Vocabulary: ".count)) }
    }

    func testPhoneWordsWithoutAnyComputer() throws {
        XCTAssertNil(try sentWords())
        try change { XCTAssertTrue($0.add("  王小明 ")); XCTAssertFalse($0.add("  ")); XCTAssertTrue($0.add("Say  It")); XCTAssertFalse($0.add("say it")) }
        XCTAssertEqual(try sentWords(), "王小明, Say It")
        try change { $0.remove("王小明") }
        XCTAssertEqual(try sentWords(), "Say It")
    }

    /// 沒在手機加過或隱藏過詞的人，電腦給什麼就送什麼。
    func testUntouchedPhoneSendsComputerListAsIs() throws {
        for prompt in ["Important Vocabulary: ", "Important Vocabulary: a, a, b"] {
            try cloud(prompt: prompt)
            XCTAssertEqual(try field("prompt", in: SpeechRequest(.record, store: store)), prompt)
        }
        // 詞庫可能有兩萬個詞，用不到就不讀
        XCTAssertFalse(vault.reads.contains(.dictionary))
    }

    func testPhoneWordsTakePriorityWithinLimits() async throws {
        let computer = (1...50).map { "c\($0)" } // 第一個最優先
        try await scan(computer)
        let full = computer.reversed().joined(separator: ", ")
        XCTAssertEqual(try sentWords(), full)
        // 滿 50 個：手機的詞進去，擠掉最不優先的 c50
        try change { _ = $0.add("新詞") }
        XCTAssertEqual(try sentWords(), computer.prefix(49).reversed().joined(separator: ", ") + ", 新詞")
        // 兩邊都有的詞只送一次；刪掉手機那份，電腦那份還在
        try change { $0.remove("新詞"); _ = $0.add("C7") }
        XCTAssertEqual(try sentWords(), computer.filter { $0 != "c7" }.reversed().joined(separator: ", ") + ", C7")
        try change { $0.remove("C7") }
        XCTAssertEqual(try sentWords(), full)
        // 剛好 896 位元組可以，多 1 個就跳過那個詞
        let prefix = "Important Vocabulary: ".utf8.count
        for (length, sent) in [(896 - prefix, true), (897 - prefix, false)] {
            let long = String(repeating: "x", count: length)
            try change { _ = $0.add(long) }
            XCTAssertEqual(try sentWords(), sent ? long : full)
            try change { $0.remove(long) }
        }
    }

    func testHidingEveryWordSendsNoList() async throws {
        try await scan(["Groq", "SayIt"])
        try change { $0.hide("Groq"); $0.hide("SayIt") }
        XCTAssertNil(try sentWords())
        try change { $0.restore("Groq") }
        XCTAssertEqual(try sentWords(), "Groq")
    }

    func testHidingWordsThatContainCommas() async throws {
        // 一個詞本身有逗號
        try await scan(["Acme, Inc.", "Go", "Google"])
        try change { $0.hide("Acme, Inc."); $0.hide("Go") }
        XCTAssertEqual(try sentWords(), "Google")
        // 只隱藏「Acme」時，完整公司名不受影響
        try change { $0.restore("Acme, Inc."); $0.restore("Go"); $0.hide("Acme") }
        XCTAssertEqual(try sentWords(), "Google, Go, Acme, Inc.")
        // 公司名和拆開的兩個詞都在：只拿掉隱藏的那個
        try await scan(["Inc.", "Acme", "Acme, Inc."])
        XCTAssertEqual(try sentWords(), "Acme, Inc., Inc.")
        try change { $0.restore("Acme"); $0.hide("Acme, Inc.") }
        XCTAssertEqual(try sentWords(), "Acme, Inc.")
        // 兩個獨立的詞排在一起，送出去的字跟隱藏的公司名一樣，所以也不送
        try await scan(["Inc.", "Acme", "Go"])
        XCTAssertEqual(try sentWords(), "Go")
    }

    /// 錄音開始時的詞表，配上停止時才更新的詞庫：隱藏的詞仍然不能送出。
    func testDictionaryUpdateWhileRecordingKeepsWordsHidden() throws {
        try cloud(prompt: "Important Vocabulary: Go, Acme, Inc.", terms: ["Go", "Acme, Inc."])
        try change { $0.hide("Acme, Inc.") }
        let recording = try SpeechRequest(.record, store: store)
        try cloud(terms: ["Go", "Acme", "Inc."])
        XCTAssertEqual(field("prompt", in: recording), "Important Vocabulary: Go")
    }

    func testHiddenWordsSurviveCloudArrivingInAnyOrder() throws {
        try change { $0.hide("Acme, Inc.") }
        // 詞表先到，詞庫還沒到或被截短
        try cloud(prompt: "Important Vocabulary: Go, Acme, Inc.")
        XCTAssertEqual(try sentWords(), "Go")
        try cloud(terms: ["Go"])
        XCTAssertEqual(try sentWords(), "Go")
        try cloud(terms: ["Go", "ACME, INC."])
        XCTAssertEqual(try sentWords(), "Go")
        // 電腦刪掉再加回來，仍然隱藏
        try cloud(prompt: "Important Vocabulary: Go", terms: ["Go"])
        XCTAssertEqual(try sentWords(), "Go")
        try cloud(prompt: "Important Vocabulary: acme, inc., Go", terms: ["Go", "acme, inc."])
        XCTAssertEqual(try sentWords(), "Go")
    }

    func testCaseOnlyDifferenceAndPhoneCopyOfHiddenWord() async throws {
        try await scan(["Groq"])
        try change { $0.hide("Groq") }
        try await scan(["groq", "SayIt"])
        XCTAssertEqual(try sentWords(), "SayIt")
        try change { _ = $0.add("GROQ") }
        XCTAssertEqual(try sentWords(), "SayIt, GROQ")
        try change { $0.remove("GROQ") }
        XCTAssertEqual(try sentWords(), "SayIt")
    }

    /// 開始錄音之後才改詞庫，停止時送出的要是最新的。
    func testChangesWhileRecordingApply() async throws {
        try await scan(["Groq", "SayIt"])
        try change { _ = $0.add("舊詞") }
        let recording = try SpeechRequest(.record, store: store)
        try change { $0.hide("Groq"); $0.remove("舊詞"); _ = $0.add("新詞") }
        XCTAssertEqual(field("prompt", in: recording), "Important Vocabulary: SayIt, 新詞")
    }

    func testRescanAndSourceSwitchKeepPhoneChoices() async throws {
        try await scan(["Groq", "SayIt"])
        try change { _ = $0.add("王小明"); $0.hide("Groq") }
        store.localLanguage = "en"
        for _ in 0..<2 {
            try await scan(["Groq", "Tauri"])
            // 主 App 重開會清掉舊的掃碼檔
            _ = SyncStore(keychain: vault, container: root, isMainApp: true, defaults: defaults, resources: Result { try testPrompts() })
            XCTAssertEqual(try sentWords(), "Tauri, 王小明")
            XCTAssertEqual(try field("language", in: SpeechRequest(.record, store: store)), "en")
        }
        try store.selectScan(false)
        try cloud(prompt: "Important Vocabulary: Groq, Mac", terms: ["Groq", "Mac"])
        XCTAssertEqual(try sentWords(), "Mac, 王小明")
        XCTAssertEqual(try field("language", in: SpeechRequest(.record, store: store)), "en")
        #if os(macOS)
        XCTAssertGreaterThan(getxattr(root.appendingPathComponent("vocabulary").path, "com.apple.metadata:com_apple_backup_excludeItem", nil, 0, 0, 0), 0)
        #endif
    }

    func testDamagedFileSendsNoListAndIsNeverOverwritten() async throws {
        try await scan(["Groq", "SayIt"])
        try change { $0.hide("Groq") }
        let damaged = Data("{".utf8)
        try damaged.write(to: words)
        XCTAssertNil(try sentWords())
        XCTAssertNotNil(try SpeechRequest(.record, store: store).transcriptionSnapshot, "錄音照常轉文字")
        XCTAssertThrowsError(try change { _ = $0.add("新詞") })
        XCTAssertEqual(try Data(contentsOf: words), damaged)
    }

    func testListGroupsLabelsAndSearch() {
        var phone = PhoneVocabulary()
        for word in ["Groq", "王小明"] { XCTAssertTrue(phone.add(word)) }
        phone.hide("Vue")
        phone.hide("電腦已刪掉的詞")
        let dictionary = IosDictionary(version: 1, terms: [.init(term: "groq", source: .manual), .init(term: "SayIt", source: .manual),
            .init(term: "Tauri", source: .auto), .init(term: "vue", source: .auto)], omittedCount: 0, updatedAt: "")
        func lines(_ query: String = "", _ filter: VocabularyList.Filter = .all, on dictionary: IosDictionary?) -> [String] {
            let list = VocabularyList(phone: phone, dictionary: dictionary, query: query, filter: filter)
            return list.sections.flatMap { section in ["【\(section.title)】"] + section.rows.map { "\($0.term)｜\($0.label)｜\($0.action)" } }
                + list.hidden.map { "\($0.term)｜\($0.label)｜\($0.action)" }
        }
        let own = ["【這支手機】", "王小明｜這支手機｜刪除", "Groq｜這支手機 · 電腦也有｜刪除"]
        XCTAssertEqual(lines(on: dictionary), own + ["【從電腦（手動加的）】", "SayIt｜從電腦 · 手動｜隱藏",
            "【從電腦（自動學的）】", "Tauri｜從電腦 · 自動學的｜隱藏", "vue｜已隱藏｜恢復"])
        XCTAssertEqual(lines("", .phone, on: dictionary), own)
        XCTAssertEqual(lines("", .computer, on: dictionary), ["【從電腦（手動加的）】", "groq｜從電腦 · 手動｜隱藏", "SayIt｜從電腦 · 手動｜隱藏",
            "【從電腦（自動學的）】", "Tauri｜從電腦 · 自動學的｜隱藏", "vue｜已隱藏｜恢復"])
        XCTAssertEqual(lines("VUE", on: dictionary), ["vue｜已隱藏｜恢復"])
        XCTAssertEqual(lines("沒有", on: dictionary), [])
        XCTAssertEqual(lines(on: nil), ["【這支手機】", "王小明｜這支手機｜刪除", "Groq｜這支手機｜刪除"])
    }

    func testRowsThatLookAlikeKeepSeparateIdentities() {
        var phone = PhoneVocabulary()
        phone.hide("Vue")
        XCTAssertTrue(phone.add("Vue"))
        let dictionary = IosDictionary(version: 1, terms: [.init(term: "Vue", source: .manual), .init(term: "Caf\u{e9}", source: .manual),
            .init(term: "Cafe\u{301}", source: .auto)], omittedCount: 0, updatedAt: "")
        let list = VocabularyList(phone: phone, dictionary: dictionary, query: "", filter: .all)
        let ids = (list.sections.flatMap(\.rows) + list.hidden).map(\.id)
        XCTAssertEqual(ids.count, 4)
        XCTAssertEqual(Set(ids).count, 4, "識別碼重複的列，畫面上會是空白")
    }

    // MARK: 語言

    private func enhancementPrompt() throws -> String { try XCTUnwrap(SpeechRequest(.record, store: store).snapshot).systemPrompt }
    private func sentLanguage() throws -> String? { try field("language", in: SpeechRequest(.record, store: store)) }

    /// 從錄音請求走到整理完的文字；不連網，轉繁體用標記代替。
    private func output(consent: Bool, status: Int = 200, forceTraditional: Bool = false) async throws -> String {
        vault.values[.enhanceConsent] = consent ? "v2:groq,v2:openai" : "declined:groq,declined:openai"
        for provider in [EnhancementProvider.groq, .openai] { try vault.values[provider.keyAccount] = "test" }
        let request = try SpeechRequest(.record, store: store)
        return await TextEnhancement.process(raw: "测试一下", snapshot: request.snapshotResult, hasSync: request.usesTranscriptLocale,
            forceTraditional: forceTraditional, read: { try self.vault.read($0) }, isCurrent: { true }, hasFullAccess: { true },
            convert: { "繁" + $0 }, send: { _ in (Data(#"{"choices":[{"message":{"content":"整理好"}}]}"#.utf8), status) }).text
    }

    func testPhoneLanguageOverridesAndReturnsToComputer() async throws {
        let prompts = try testPrompts().content
        for mode in ["minimal", "active"] {
            try await scan(nil, settings: ["transcriptionLocale": "yue", "uiLocale": "zh-TW", "promptMode": mode])
            XCTAssertEqual(try sentLanguage(), "yue")
            for language in SpeechLanguage.allCases.map(\.rawValue) where language != "auto" {
                store.localLanguage = language
                XCTAssertEqual(try sentLanguage(), language.hasPrefix("zh-") ? "zh" : language)
                XCTAssertEqual(try enhancementPrompt(), prompts.byLocale[language]?[mode])
            }
            // 內建的自動偵測指示沒有廣東話版
            store.localLanguage = "auto"
            XCTAssertNil(try sentLanguage())
            XCTAssertEqual(try enhancementPrompt(), prompts.autoByUiLocale["zh-TW"]?[mode])
            // 只改過語言、沒改模型，也能回到電腦的值
            store.localLanguage = nil
            XCTAssertNil(store.localChoice)
            XCTAssertEqual(try sentLanguage(), "yue")
            XCTAssertEqual(try enhancementPrompt(), prompts.byLocale["yue"]?[mode])
        }
    }

    func testLanguageKeepsCustomPromptAndFollowsPhonePromptMode() throws {
        for prompt in ["我自己寫的", try XCTUnwrap(testPrompts().content.byLocale["zh-TW"]?["minimal"]) + "。"] {
            try cloud(settings: ["transcriptionLocale": "zh-TW", "promptMode": "custom", "customPrompt": prompt])
            store.localLanguage = "en"
            XCTAssertEqual(try enhancementPrompt(), prompt)
            XCTAssertEqual(try sentLanguage(), "en")
        }
        store.selectPrompt("active")
        XCTAssertEqual(try enhancementPrompt(), try testPrompts().content.byLocale["en"]?["active"])
        // 自訂模式裡原封不動留著內建文字，仍然是使用者自己的指示
        store.selectPrompt(nil)
        let kept = try XCTUnwrap(testPrompts().content.byLocale["zh-TW"]?["minimal"])
        try cloud(settings: ["transcriptionLocale": "zh-TW", "promptMode": "custom", "customPrompt": kept])
        XCTAssertEqual(try enhancementPrompt(), kept)
    }

    func testTraditionalOutputFollowsChosenLanguageWithoutComputer() async throws {
        for (language, traditional) in [(nil, false), ("auto", false), ("zh-TW", true), ("yue", true), ("zh-CN", false), ("en", false)] as [(String?, Bool)] {
            store.localLanguage = language
            let text = try await output(consent: true)
            XCTAssertEqual(text, traditional ? "繁整理好" : "整理好", language ?? "沒選過")
            let raw = try await output(consent: false)
            XCTAssertEqual(raw, traditional ? "繁测试一下" : "测试一下", language ?? "沒選過")
        }
        // 同步過時也一樣
        try await scan(nil, settings: ["transcriptionLocale": "en", "llmProvider": "openai", "llmModel": "gpt-6-luna"])
        store.localLanguage = "yue"
        let synced = try await output(consent: false)
        XCTAssertEqual(synced, "繁测试一下")
    }

    func testForcedTraditionalWinsOverSimplifiedChinese() async throws {
        store.localLanguage = "zh-CN"
        let declined = try await output(consent: false, forceTraditional: true)
        XCTAssertEqual(declined, "繁测试一下")
        let failed = try await output(consent: true, status: 500, forceTraditional: true)
        XCTAssertEqual(failed, "繁测试一下")
        try await scan(nil, settings: ["llmProvider": "openai", "llmModel": "gpt-6-luna", "shortText": ["enabled": true, "chars": 50]])
        let short = try await output(consent: true, forceTraditional: true)
        XCTAssertEqual(short, "繁测试一下")
    }

    func testRetryAfterLanguageChangeDoesNotAskAgain() async throws {
        try await scan(["a"])
        try store.agreeToAudio()
        let file = root.appendingPathComponent(try store.source().pcmName(UUID()))
        try Data([1, 0]).write(to: file)
        store.localLanguage = "ja"
        try change { _ = $0.add("新詞") }
        let same = try SpeechRequest(.retry(file), store: store)
        XCTAssertNil(same.prompt)
        XCTAssertEqual(field("language", in: same), "ja")
        XCTAssertEqual(field("prompt", in: same), "Important Vocabulary: a, 新詞")
        try await scan(["a"])
        var changed = try SpeechRequest(.retry(file), store: store)
        guard case .changeSource? = changed.prompt else { return XCTFail("重新掃碼後要先問") }
        XCTAssertFalse(try changed.answer(false))
        XCTAssertEqual(try Data(contentsOf: file), Data([1, 0]))
    }
}
