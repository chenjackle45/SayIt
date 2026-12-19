import XCTest

func testPrompts() throws -> SyncPrompts {
    try SyncPrompts(prompts: syncFixture("sync-alignment/prompts"), models: syncFixture("sync-ios/models"))
}

func testBundle(settings: [String: Any] = [:], keys: [String: String] = ["groq": "a"], terms: [String]? = nil) throws -> SyncBundle {
    var fields: [String: Any] = ["v": 2, "keys": keys, "settings": settings]
    if let terms {
        fields["vocab"] = terms.enumerated().map { i, term -> [String: Any] in
            ["t": term, "w": 1, "s": "manual", "wr": i + 1, "c": 0, "r": []]
        }
    }
    return try SyncBundle.parse(JSONSerialization.data(withJSONObject: fields))
}

final class SyncSnapshotTests: XCTestCase {
    func testServiceKeyHints() {
        let keys: [EnhancementProvider: String] = [.groq: "已設定", .openai: "已設定", .anthropic: "未設定", .gemini: "未設定"]
        XCTAssertEqual(EnhancementProvider.allCases.map { $0.keyHint(in: keys) }, [nil, nil, "先設定金鑰", "先設定金鑰"])
    }

    func testModelListsMatchDesktop() throws {
        let catalog = try testPrompts().catalog
        XCTAssertEqual(Set(catalog.llm.keys), Set(EnhancementProvider.allCases.map(\.rawValue)))
        for models in catalog.llm.values {
            XCTAssertEqual(models.filter(\.isDefault).count, 1)
            XCTAssertTrue(models.allSatisfy { !$0.displayName.isEmpty })
        }
        XCTAssertEqual(catalog.whisper, ["whisper-large-v3", "whisper-large-v3-turbo"])
    }

    func testResourceAndMissingSettings() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".bundle")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try syncFixture("sync-alignment/prompts").write(to: directory.appendingPathComponent("prompts.json"))
        try syncFixture("sync-ios/models").write(to: directory.appendingPathComponent("models.json"))
        let prompts = try SyncPrompts.load(from: XCTUnwrap(Bundle(url: directory)))
        let first = try prompts.convert(testBundle(settings: ["uiLocale": "ja"]), previous: nil, at: Date()).content
        let custom = try prompts.convert(testBundle(settings: ["uiLocale": "bad", "promptMode": "custom"]),
                                         previous: first, at: Date()).content
        XCTAssertEqual(custom.snapshot.systemPrompt, prompts.content.byLocale["ja"]?["minimal"])
        XCTAssertEqual(custom.snapshot.transcriptLocale, "ja")
        XCTAssertEqual(first.snapshot.whisperModel, "whisper-large-v3")
        XCTAssertEqual(first.snapshot.systemPrompt, prompts.content.autoByUiLocale["ja"]?["minimal"])
    }

    func testMacSnapshots() throws {
        struct Row: Decodable {
            let bundle: SyncBundle
            let snapshot: IosSnapshot
            let bytes: Int
            let publishError: String?
        }
        let prompts = try testPrompts()
        let rows = try JSONDecoder().decode([String: Row].self, from: syncFixture("sync-ios/expected"))
        XCTAssertEqual(Set(rows.keys), ["auto", "yue", "custom", "tooLong", "oversize"])
        for (name, row) in rows {
            let content = try prompts.convert(row.bundle, previous: nil, at: Date(timeIntervalSince1970: 0)).content
            let actual = content.snapshot, mac = row.snapshot
            XCTAssertEqual(actual.whisperPrompt, mac.whisperPrompt, name)
            XCTAssertEqual(actual.whisperModel, mac.whisperModel, name)
            XCTAssertEqual(actual.language, mac.language, name)
            XCTAssertEqual(actual.transcriptLocale, mac.transcriptLocale, name)
            XCTAssertEqual(actual.provider, mac.provider, name)
            XCTAssertEqual(actual.model, mac.model, name)
            XCTAssertEqual(actual.systemPrompt.utf8.elementsEqual(mac.systemPrompt.utf8), true, name)
            XCTAssertEqual(actual.wrapTranscript, mac.wrapTranscript, name)
            XCTAssertEqual(actual.threshold, mac.threshold, name)
            XCTAssertEqual(content.dictionary.terms.map(\.term), row.bundle.vocab?.map(\.t))
            XCTAssertEqual(content.dictionary.terms.map(\.source), row.bundle.vocab?.map { $0.s == "manual" ? .manual : .auto })
            XCTAssertEqual(content.dictionary.updatedAt, "1970-01-01T00:00:00Z")
            XCTAssertEqual(row.bytes > 65000, name == "oversize")
            XCTAssertEqual(row.publishError, name == "oversize" ? "IOS_SNAPSHOT_TOO_LARGE" : nil)
        }
    }

    func testWhisperBudget() throws {
        let prompts = try testPrompts()
        func whisper(_ terms: [String]) throws -> String {
            try prompts.convert(testBundle(terms: terms), previous: nil, at: Date()).content.snapshot.whisperPrompt
        }
        let prefix = "Important Vocabulary: "
        let large = String(repeating: "漢", count: 290)
        XCTAssertEqual(try whisper([large, "漢", "AB", "C"]), prefix + "AB, " + large)
        let terms = (0...50).map(String.init)
        XCTAssertEqual(try whisper(terms), prefix + terms.prefix(50).reversed().joined(separator: ", "))
        XCTAssertEqual(try whisper([]), "")
    }

    @MainActor func testTranscriptionOnlyAndPartialUpdates() async throws {
        let prompts = try testPrompts()
        let invalid = ["llmProvider": "groq", "llmModel": "gpt-6-luna", "whisperModel": "whisper-large-v3-turbo",
                       "transcriptionLocale": "en"]
        let first = try prompts.convert(testBundle(settings: invalid, terms: ["Mac"]), previous: nil, at: Date())
        XCTAssertTrue(first.invalidPair)
        let only = first.content.snapshot
        XCTAssertEqual(only.provider.rawValue, "")
        XCTAssertEqual(only.provider.displayName, "只轉錄")
        XCTAssertFalse(IosSyncedSettings.needsEnhancementConsent(provider: only.provider, value: nil))
        XCTAssertEqual(only.model, "")
        XCTAssertEqual(only.language, "en")
        XCTAssertEqual(only.whisperModel, "whisper-large-v3-turbo")
        XCTAssertTrue(only.whisperPrompt.hasSuffix("Mac"))
        let result = await TextEnhancement.process(raw: "ok", snapshot: .success(only), read: { _ in XCTFail(); return nil },
                                                   isCurrent: { true }, hasFullAccess: { true }, send: { _ in XCTFail(); return (Data(), 200) })
        XCTAssertEqual(result.reason, "只轉錄")
        XCTAssertThrowsError(try TextEnhancement.makeRequest(raw: "ok", snapshot: only, key: "x"))
        XCTAssertThrowsError(try TextEnhancement.readResponse(data: Data("{}".utf8), status: 200, provider: only.provider))
        let time = Date()
        let full = try prompts.convert(testBundle(settings: ["llmProvider": "gemini", "llmModel": "gemini-3.6-flash",
            "shortText": ["enabled": true, "chars": 27], "customPrompt": "保留", "promptMode": "custom"]),
            previous: first.content, at: time).content
        let partial = try prompts.convert(testBundle(settings: ["llmProvider": "openai", "whisperModel": "bad",
            "promptMode": "bad", "transcriptionLocale": "bad"]), previous: full, at: time)
        XCTAssertTrue(partial.invalidPair)
        let again = try prompts.convert(testBundle(), previous: partial.content, at: time).content
        XCTAssertEqual(full.snapshot, again.snapshot)
        XCTAssertEqual(again.snapshot.systemPrompt, "保留")
        XCTAssertEqual(again.snapshot.threshold, 27)
        XCTAssertEqual(again.snapshot.provider, .gemini)
        XCTAssertEqual(again.dictionary.terms, first.content.dictionary.terms)
        let cleared = try prompts.convert(testBundle(settings: invalid, terms: []), previous: again, at: time)
        XCTAssertTrue(cleared.invalidPair)
        XCTAssertEqual(cleared.content.snapshot.provider, .gemini)
        XCTAssertEqual(cleared.content.snapshot.whisperPrompt, "")
        XCTAssertEqual(cleared.content.dictionary.terms, [])
    }
}
