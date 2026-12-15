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
    private var store: SyncStore { SyncStore(keychain: vault, container: root, isMainApp: false) }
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
        let reopened = SyncStore(keychain: vault, container: root, isMainApp: true)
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
            let target = step == "directory" ? SyncStore(keychain: vault, container: urls[0]) : store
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
            let app = SyncStore(keychain: vault, container: root, isMainApp: true)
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
        _ = SyncStore(keychain: vault, container: root, isMainApp: true)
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
