import XCTest

private final class RecordingHTTP: URLProtocol {
    static var requests = 0
    static var status = 200
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        Self.requests += 1
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: Self.status,
            httpVersion: nil, headerFields: nil)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data("{\"text\":\"完成\"}".utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

final class RecordingUploadTests: XCTestCase {
    private func protection(of file: URL) throws -> FileProtectionType? {
        try FileManager.default.attributesOfItem(atPath: file.path)[.protectionKey] as? FileProtectionType
    }

    private func recordedPCM(_ session: inout RecordingSession) throws -> URL {
        let id = UUID()
        XCTAssertTrue(session.begin(id: id))
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertTrue(session.append(id: id, chunk: Data([2, 0])))
        return try XCTUnwrap(session.audioURL)
    }

    func testRecordingFilesUseUnlessOpenProtection() throws {
        // 不經過 App 程式，直接問系統留不留得住這個保護等級。GitHub 的虛擬 Mac 設定時丟錯或留不住就略過；其他機器算失敗。
        let probe = FileManager.default.temporaryDirectory.appendingPathComponent("protection-probe-\(UUID())")
        defer { try? FileManager.default.removeItem(at: probe) }
        try Data([0]).write(to: probe)
        let setting = Result {
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUnlessOpen], ofItemAtPath: probe.path)
        }
        let actual = try protection(of: probe)
        try XCTSkipIf(actual != .completeUnlessOpen && ProcessInfo.processInfo.environment["GITHUB_ACTIONS"] == "true",
                      "⚠️ 未測：系統留不住 completeUnlessOpen，設定結果 \(setting)，讀回來是 \(actual?.rawValue ?? "nil")")
        try setting.get()
        XCTAssertEqual(actual, .completeUnlessOpen, "系統留不住這個保護等級，下面的檢查不可信")

        var session = recordingSession()
        let pcm = try recordedPCM(&session)
        XCTAssertEqual(try protection(of: pcm), .completeUnlessOpen)
        let upload = try GroqTranscription.makeUpload(pcmURL: pcm, key: "fixture", boundary: "privacy")
        XCTAssertEqual(try protection(of: upload.file), .completeUnlessOpen)
    }

    func testRecordingFileAppendsThroughOpenHandle() throws {
        var session = recordingSession()
        let pcm = try recordedPCM(&session)
        XCTAssertEqual(try Data(contentsOf: pcm), Data([1, 0, 2, 0]))
        let handle = try FileHandle(forWritingTo: pcm)
        defer { try? handle.close() }
        try handle.seekToEnd()
        try handle.write(contentsOf: Data([3, 0]))
        try handle.write(contentsOf: Data([4, 0]))
        XCTAssertEqual(try Data(contentsOf: pcm), Data([1, 0, 2, 0, 3, 0, 4, 0]))
    }

    func testRecordingsExcludedOnCreationBeginAndRecovery() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-privacy-\(UUID())")
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        var marked: [URL] = []
        var session = RecordingSession(directory: directory, setResourceValues: { url, values in
            XCTAssertEqual(values.isExcludedFromBackup, true)
            marked.append(url)
        })
        XCTAssertTrue(session.begin(id: UUID()))
        XCTAssertEqual(marked, [directory])
        session.cancel()
        XCTAssertTrue(session.begin(id: UUID()))
        XCTAssertEqual(marked, [directory, directory], "既有目錄也必須再標")
        session.preserve()
        session.recover()
        XCTAssertEqual(marked, [directory, directory, directory])
        #if os(iOS)
        var actual = recordingSession()
        XCTAssertTrue(actual.begin(id: UUID()))
        let actualDirectory = try XCTUnwrap(actual.audioURL).deletingLastPathComponent()
        XCTAssertEqual(try actualDirectory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        #endif
    }

    func testDeleteAllRemovesEveryRecordingAndClearsRetainedAndRebuiltPending() throws {
        let container = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-delete-all-\(UUID())")
        addTeardownBlock { try? FileManager.default.removeItem(at: container) }
        let directory = container.appendingPathComponent("recordings", isDirectory: true)
        var session = recordingSession(directory: directory)
        let id = UUID()
        XCTAssertTrue(session.begin(id: id)); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 64_000)))
        session.preserve()
        let pcm = try XCTUnwrap(session.audioURL)
        _ = try GroqTranscription.makeUpload(pcmURL: pcm, key: "fixture")
        try Data([9, 0]).write(to: directory.appendingPathComponent("other.pcm"))
        try Data([8]).write(to: directory.appendingPathComponent("orphan.multipart"))
        let store = try LocalRecordStore(container: container)
        try store.deleteAll()
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [])
        session.recover()
        XCTAssertNil(session.pendingDuration)
        XCTAssertTrue(session.canBegin)
        XCTAssertNil(recordingSession(directory: directory).pendingDuration)
        try FileManager.default.removeItem(at: directory)
        try store.deleteAll() // 沒錄過音的使用者也能刪除全部。
    }

    func testDeleteAllPreservesUnrelatedFilesInRecordings() throws {
        let container = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-delete-filter-\(UUID())")
        addTeardownBlock { try? FileManager.default.removeItem(at: container) }
        let directory = container.appendingPathComponent("recordings", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let unrelated = directory.appendingPathComponent("keep.txt")
        try Data([1]).write(to: unrelated)
        try LocalRecordStore(container: container).deleteAll()
        XCTAssertEqual(try Data(contentsOf: unrelated), Data([1]))
    }

    func testRecoverKeepsExistingPendingWhenEarlierNamedPCMRemains() throws {
        var session = recordingSession()
        let id = UUID(uuidString: "FFFFFFFF-FFFF-FFFF-FFFF-FFFFFFFFFFFF")!
        XCTAssertTrue(session.begin(id: id)); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 64_000)))
        session.preserve()
        let current = try XCTUnwrap(session.audioURL)
        // 已插入段刪檔失敗仍可開始新段，可能留下排序較前的舊 PCM。
        let old = current.deletingLastPathComponent().appendingPathComponent("00000000-0000-0000-0000-000000000000.pcm")
        try Data([1, 0]).write(to: old)
        session.recover()
        XCTAssertEqual(session.audioURL, current)
        XCTAssertEqual(session.pendingDuration, 2)
    }

    private func transport(status: Int = 200) -> URLSession {
        RecordingHTTP.requests = 0; RecordingHTTP.status = status
        let configuration = GroqTranscription.networkConfiguration()
        configuration.protocolClasses = [RecordingHTTP.self]
        let network = URLSession(configuration: configuration)
        addTeardownBlock { network.invalidateAndCancel() }
        return network
    }
    private func recorded(samples: Int = 32_000) -> RecordingSession {
        var session = recordingSession(); let id = UUID()
        session.begin(id: id); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: samples * 2)))
        return session
    }
    private func read(_ account: SharedKeychain.Account) -> String? { account == .consent ? "agreed" : "fixture-key" }

    func testRejectedUploadIsRememberedForReports() throws {
        defer { LastError.shared?.removeObject(forKey: LastError.key) }
        LastError.shared?.removeObject(forKey: LastError.key)
        var session = recorded()
        let id = try XCTUnwrap(session.id), done = expectation(description: "HTTP")
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: transport(status: 429),
            analysis: .success(nil)) { _, _, _ in done.fulfill() })
        wait(for: [done], timeout: 5)
        XCTAssertEqual(LastError.latest()?.step, "語音轉文字")
        XCTAssertEqual(LastError.latest()?.code, "HTTP 429")
    }

    func testActualTransportManualAndExactTimeLimitEachSendOnce() throws {
        for reason: RecordingEndReason in [.userStop, .timeLimit] {
            let network = transport()
            var session = recorded(samples: reason == .timeLimit ? 9_600_000 : 32_000)
            let id = session.id!, file = session.audioURL!, done = expectation(description: "HTTP")
            var stages: [String] = []
            XCTAssertNotNil(session.finish(id: id, reason: reason))
            XCTAssertEqual(session.state, .transcribing)
            let analysis = SpeechTrim.segments(windows: [.init(start: 0, end: Double(session.sampleCount) / 16_000, speech: 1)], sampleCount: session.sampleCount)
            XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read,
                network: network, onStage: { stages.append($0) }, analysis: .success(analysis)) { data, response, error in
                    XCTAssertNil(error); XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
                    XCTAssertNotNil(data); done.fulfill()
                })
            XCTAssertNil(session.finish(id: id, reason: .userStop))
            XCTAssertNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network) { _, _, _ in XCTFail("重複送出") })
            wait(for: [done], timeout: 5)
            XCTAssertEqual(RecordingHTTP.requests, 1)
            XCTAssertEqual(stages, ["組包前", "組包後", "上傳開始"])
            XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        }
    }

    func testActualTransportInterruptionCancelAndPrematureLimitSendZero() throws {
        for reason: RecordingEndReason in [.keyboardHidden, .heartbeatTimeout, .trackEnded, .pageHidden, .failure("寫檔失敗"), .cancelled, .timeLimit] {
            _ = transport(); var session = recorded(); let file = session.audioURL!
            XCTAssertNil(session.finish(id: session.id!, reason: reason))
            XCTAssertEqual(RecordingHTTP.requests, 0)
            XCTAssertEqual(FileManager.default.fileExists(atPath: file.path), reason != .cancelled)
        }
    }

    func testActualTransportFinalWriteFailureSendsZeroAndNoAutoSendNoticeStage() throws {
        _ = transport(); var failing = false
        var session = recordingSession { data, file in
            if failing { throw CocoaError(.fileWriteOutOfSpace) }
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data)
        }
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 19_199_998)))
        failing = true; XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNil(session.finish(id: id, reason: .timeLimit))
        XCTAssertEqual(RecordingHTTP.requests, 0)
        XCTAssertEqual(session.sampleCount, 9_599_999)
    }

    func testPartialFirstWriteThenThrowIsPendingAndNeverSendsOrStartsSecondClip() throws {
        _ = transport()
        var session = recordingSession { data, file in
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data.prefix(2))
            throw CocoaError(.fileWriteOutOfSpace)
        }
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0, 2, 0])))
        XCTAssertEqual(session.sampleCount, 0, "追加未成功，不能計入自動送出樣本")
        let file = try XCTUnwrap(session.audioURL)
        XCTAssertNil(session.finish(id: id, reason: .failure(session.lastError!)))
        XCTAssertEqual(RecordingHTTP.requests, 0)
        XCTAssertEqual(session.pendingDuration, 0, "一個完整樣本也要顯示待重送列")
        XCTAssertFalse(session.canBegin)
        XCTAssertFalse(session.begin(id: UUID()))
        XCTAssertEqual(try Data(contentsOf: file), Data([1, 0]))
        let pcmFiles = try FileManager.default.contentsOfDirectory(at: file.deletingLastPathComponent(), includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "pcm" }
        XCTAssertEqual(pcmFiles.count, 1)
    }

    func testActualPendingTransportConsentFullAccessAndMissingKeyKeepBytesWithoutHTTP() throws {
        let network = transport(); var session = recorded()
        let file = session.audioURL!, bytes = try Data(contentsOf: file)
        session.preserve()
        for condition in 0..<4 {
            var rebuilt = recordingSession(directory: file.deletingLastPathComponent())
            let readValue: (SharedKeychain.Account) throws -> String? = { account in
                if account == .consent { return condition == 0 ? nil : "agreed" }
                if condition == 1 { return nil }
                if condition == 3 { throw CocoaError(.fileReadNoPermission) }
                return "fixture-key"
            }
            XCTAssertThrowsError(try rebuilt.upload(id: UUID(), hasFullAccess: condition != 2,
                read: readValue, network: network) { _, _, _ in XCTFail("不應 HTTP") })
            XCTAssertEqual(RecordingHTTP.requests, 0)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            XCTAssertFalse(rebuilt.begin(id: UUID()))
            XCTAssertNotNil(rebuilt.pendingDuration)
        }
    }

    @MainActor func testUnreadableCloudSnapshotStillTranscribes() async throws {
        let vault = FakeSyncKeychain()
        // 設定檔寫在暫存區：不傳的話會寫到真的那一份，只給名稱會在這台電腦的偏好設定資料夾留檔
        let settings = FileManager.default.temporaryDirectory.appendingPathComponent("defaults-\(UUID())")
        let store = SyncStore(keychain: vault, container: nil, defaults: UserDefaults(suiteName: settings.path)!)
        vault.values = [.apiKey: "fixture", .consent: "agreed"]
        let bundle = try testBundle(settings: ["llmProvider": "groq", "llmModel": "openai/gpt-oss-20b"])
        let snapshot = try testPrompts().convert(bundle, previous: nil, at: Date()).content.snapshot
        let json = String(decoding: try JSONEncoder().encode(snapshot), as: UTF8.self)
        let unknown = json.replacingOccurrences(of: #""provider":"groq""#, with: #""provider":"unknown""#)
        let newer = json.replacingOccurrences(of: #""version":1"#, with: #""version":2"#)
        XCTAssertNotEqual(unknown, json)
        XCTAssertNotEqual(newer, json)
        for value in [unknown, newer, json] {
            vault.values[.snapshot] = value
            vault.onRead = { [unowned vault] in
                vault.locked = value == json && vault.reads.last == .snapshot
            }
            let request = try SpeechRequest(.record, store: store)
            XCTAssertNil(request.prompt)
            XCTAssertNil(request.snapshot)
            var session = recorded()
            let id = try XCTUnwrap(session.id)
            XCTAssertNotNil(session.finish(id: id, reason: .userStop))
            let done = expectation(description: "只轉文字")
            XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: request.read,
                network: transport(), snapshot: request.snapshot, analysis: .success(nil)) { data, _, _ in
                    XCTAssertEqual(try? GroqTranscription.readResponse(data: data ?? Data(), status: 200), "完成")
                    done.fulfill()
                })
            await fulfillment(of: [done], timeout: 5)
            XCTAssertEqual(RecordingHTTP.requests, 1)
            let result = await TextEnhancement.process(raw: "完成", snapshot: request.snapshotResult,
                read: request.read, isCurrent: { true }, hasFullAccess: { true })
            XCTAssertEqual(result, .init(text: "完成", reason: "無法讀取 Mac 設定"))
        }
    }

    @MainActor func testRetryDisclosureResumeAndSourceChangeBeforeHTTP() async throws {
        let network = transport()
        var session = recorded()
        session.preserve()
        let file = try XCTUnwrap(session.audioURL)
        let bytes = try Data(contentsOf: file)
        let vault = FakeSyncKeychain()
        let store = SyncStore(keychain: vault, container: file.deletingLastPathComponent(),
            defaults: UserDefaults(suiteName: UUID().uuidString)!, resources: Result { try testPrompts() })
        _ = try await store.apply(testBundle(), prompts: testPrompts(), isCurrent: { true }) { _ in .verified }
        var request = try SpeechRequest(.retry(file), store: store)
        XCTAssertTrue(try request.answer(true))
        XCTAssertFalse(try request.answer(false))
        XCTAssertEqual(try Data(contentsOf: file), bytes)
        XCTAssertTrue(try request.answer(true))
        XCTAssertNil(request.prompt)
        for duringAssembly in [false, true] {
            try store.selectScan(duringAssembly)
            XCTAssertThrowsError(try session.upload(id: UUID(), hasFullAccess: true, read: request.read,
                network: network, snapshot: request.snapshot, onStage: { stage in
                    if stage == "組包後" { try? store.selectScan(false) }
                }) { _, _, _ in XCTFail() }) { XCTAssertEqual($0 as? SyncError, .sourceChanged) }
            XCTAssertEqual(RecordingHTTP.requests, 0)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            XCTAssertNotNil(session.pendingDuration)
        }
        try store.selectScan(true)
        var fresh = try SpeechRequest(.retry(file), store: store)
        XCTAssertTrue(try fresh.answer(true))
        XCTAssertNil(fresh.prompt)
        let done = expectation(description: "重送原檔")
        XCTAssertNotNil(try session.upload(id: UUID(), hasFullAccess: true, read: fresh.read, network: network,
            snapshot: fresh.snapshot) { _, _, _ in done.fulfill() })
        await fulfillment(of: [done], timeout: 5)
        XCTAssertEqual(RecordingHTTP.requests, 1)
    }

    func testActual401IsOneRequestNoAutomaticRetryAndStillRecoverable() throws {
        let network = transport(status: 401); var session = recorded(); session.preserve()
        let file = session.audioURL!, bytes = try Data(contentsOf: file), id = UUID()
        let done = expectation(description: "401")
        XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network) { _, response, error in
            XCTAssertNil(error); XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 401); done.fulfill()
        })
        wait(for: [done], timeout: 5)
        session.fail(id: id, reason: .unauthorized)
        XCTAssertEqual(RecordingHTTP.requests, 1)
        let rebuilt = recordingSession(directory: file.deletingLastPathComponent())
        XCTAssertEqual(rebuilt.pendingDuration, 2)
        XCTAssertEqual(RecordingHTTP.requests, 1)
        XCTAssertEqual(try Data(contentsOf: file), bytes)
    }

    func testActualRetry200KeepsPCMAcrossPendingInsertionRebuildWithoutHTTPOrInsertion() throws {
        let network = transport(); var session = recorded(); session.preserve()
        let file = session.audioURL!, id = UUID(), done = expectation(description: "重送")
        XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network) { _, _, _ in done.fulfill() })
        wait(for: [done], timeout: 5)
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        session.preserve()
        var rebuilt = recordingSession(directory: file.deletingLastPathComponent())
        var inserts = 0; rebuilt.insertResult(into: UUID()) { _ in inserts += 1 }
        XCTAssertEqual(inserts, 0); XCTAssertEqual(RecordingHTTP.requests, 1)
        XCTAssertEqual(rebuilt.pendingDuration, 2)
    }

    func testStreamedMultipartMatchesExistingBytesIncludingPartialLastSample() throws {
        var session = recorded(samples: 100_003); let file = session.audioURL!
        session.preserve()
        let handle = try FileHandle(forWritingTo: file); try handle.seekToEnd(); try handle.write(contentsOf: Data([99])); try handle.close()
        let pcm = Data(repeating: 7, count: 200_006)
        let upload = try GroqTranscription.makeUpload(pcmURL: file, key: "fixture", boundary: "fixed")
        XCTAssertNil(upload.request.httpBody)
        XCTAssertEqual(try Data(contentsOf: upload.file), GroqTranscription.makeMultipart(wav: GroqTranscription.makeWAV(pcm: pcm, sampleRate: 16000), boundary: "fixed"))
        XCTAssertEqual(Array(GroqTranscription.makeWAVHeader(pcmBytes: 19_200_000)[24..<32]), [128, 62, 0, 0, 0, 125, 0, 0])
        try handleLargeFile(file: file)
        XCTAssertThrowsError(try GroqTranscription.makeUpload(pcmURL: file, key: "fixture")) { XCTAssertEqual($0.localizedDescription, "錄音超過 25 MB，未送出") }
    }

    func testHideDuringFirstAnalysisNeverStartsTransport() throws {
        for result: Result<[Range<Int>]?, Error> in [.success([0..<100]), .failure(CocoaError(.fileReadUnknown))] {
            let network = transport(); var session = recorded(); let id = session.id!, file = session.audioURL!
            let bytes = try Data(contentsOf: file)
            XCTAssertNotNil(session.finish(id: id, reason: .userStop))
            session.preserve()
            XCTAssertNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, analysis: result) { _, _, _ in XCTFail() })
            XCTAssertEqual(session.pendingDuration, 2)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            session.cancel()
            let next = UUID(); XCTAssertTrue(session.begin(id: next))
            XCTAssertNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, analysis: result) { _, _, _ in XCTFail() })
            XCTAssertEqual(session.id, next); XCTAssertEqual(session.state, .recording)
            XCTAssertEqual(RecordingHTTP.requests, 0)
        }
    }

    func testCompletedAnalysisWithoutWindowsSendsOriginalShortAnswer() throws {
        let network = transport(); var session = recorded(samples: 4_800)
        let id = session.id!, file = session.audioURL!, pcm = try Data(contentsOf: file)
        _ = session.finish(id: id, reason: .userStop)
        let done = expectation(description: "零窗送原音")
        XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, analysis: .success(nil)) { _, _, _ in done.fulfill() })
        wait(for: [done], timeout: 5)
        XCTAssertEqual(RecordingHTTP.requests, 1)
        let multipart = try FileManager.default.contentsOfDirectory(at: file.deletingLastPathComponent(), includingPropertiesForKeys: nil).first { $0.pathExtension == "multipart" }!
        XCTAssertNotNil(try Data(contentsOf: multipart).range(of: GroqTranscription.makeWAV(pcm: pcm, sampleRate: 16_000)))
        session.preserve()
        let retryID = UUID(); _ = session.retry(id: retryID)
        let low = SpeechTrim.segments(windows: [.init(start: 0, end: 1, speech: 0.1)], sampleCount: 4_800)
        XCTAssertNil(try session.upload(id: retryID, hasFullAccess: true, read: read, network: network, analysis: .success(low)) { _, _, _ in XCTFail() })
        XCTAssertEqual(session.state, .error(.noSpeech)); XCTAssertEqual(RecordingHTTP.requests, 1)
        XCTAssertEqual(try Data(contentsOf: file), pcm)
    }

    func testManualRetryAfterAppDeletesPCMClearsPendingWithoutHTTP() throws {
        let network = transport()
        let container = FileManager.default.temporaryDirectory.appendingPathComponent("delete-retry-\(UUID())")
        defer { try? FileManager.default.removeItem(at: container) }
        var session = recordingSession(directory: container.appendingPathComponent("recordings"))
        let id = UUID()
        XCTAssertTrue(session.begin(id: id)); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 64_000)))
        session.preserve()
        XCTAssertNotNil(session.audioURL)
        XCTAssertNotNil(session.pendingDuration)
        try LocalRecordStore(container: container).deleteAll()
        XCTAssertFalse(FileManager.default.fileExists(atPath: container.appendingPathComponent("recordings/\(id).pcm").path))
        // 不先 recover，直接模擬鍵盤上仍顯示待重送時按下重送。
        XCTAssertNil(try session.upload(id: UUID(), hasFullAccess: true, read: read, network: network) { _, _, _ in
            XCTFail("原檔已刪除，不應 HTTP")
        })
        XCTAssertEqual(RecordingHTTP.requests, 0)
        XCTAssertEqual(session.state, .idle)
        XCTAssertNil(session.audioURL)
        XCTAssertNil(session.pendingDuration)
        XCTAssertNil(session.lastError)
        XCTAssertTrue(session.canBegin)
        XCTAssertTrue(session.begin(id: UUID()))
    }

    func testDeleteAllDuringAnalysisClearsPendingAndAllowsNextRecording() throws {
        for result: Result<[Range<Int>]?, Error> in [.success([0..<100]), .failure(CocoaError(.fileReadUnknown))] {
            let network = transport()
            let container = FileManager.default.temporaryDirectory.appendingPathComponent("delete-vad-\(UUID())")
            defer { try? FileManager.default.removeItem(at: container) }
            var session = recordingSession(directory: container.appendingPathComponent("recordings"))
            let id = UUID(); XCTAssertTrue(session.begin(id: id)); session.started(id: id)
            XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 64_000)))
            let file = session.audioURL!
            _ = session.finish(id: id, reason: .userStop)
            try LocalRecordStore(container: file.deletingLastPathComponent().deletingLastPathComponent()).deleteAll()
            XCTAssertNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, analysis: result) { _, _, _ in XCTFail() })
            XCTAssertEqual(RecordingHTTP.requests, 0); XCTAssertEqual(session.state, .idle)
            XCTAssertNil(session.pendingDuration); XCTAssertTrue(session.begin(id: UUID()))
        }
    }

    func testUnreadableDirectoryDuringAnalysisPreservesPendingAudio() throws {
        let network = transport(); var session = recorded(); let id = session.id!
        let file = try XCTUnwrap(session.audioURL)
        let directory = file.deletingLastPathComponent()
        let pcm = try Data(contentsOf: file)
        _ = session.finish(id: id, reason: .userStop)
        try FileManager.default.setAttributes([.posixPermissions: 0], ofItemAtPath: directory.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path) }
        do {
            let handle = try FileHandle(forReadingFrom: file)
            try handle.close()
            throw XCTSkip("目前執行環境仍可讀取無權限目錄")
        } catch is CocoaError { }
        XCTAssertThrowsError(try session.upload(id: id, hasFullAccess: true, read: read, network: network,
            analysis: .success([0..<100])) { _, _, _ in XCTFail("暫不可讀不應送出") })
        XCTAssertEqual(session.audioURL, file)
        XCTAssertEqual(session.sampleCount, pcm.count / 2)
        XCTAssertEqual(session.pendingDuration, 2)
        XCTAssertEqual(RecordingHTTP.requests, 0)
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path)
        XCTAssertEqual(try Data(contentsOf: file), pcm)
    }

    func testCompletedSpeechAnalysisSendsSelectedSamplesOnce() throws {
        let network = transport(); var session = recorded(samples: 100)
        let id = session.id!, file = session.audioURL!, pcm = try Data(contentsOf: file)
        _ = session.finish(id: id, reason: .userStop)
        let done = expectation(description: "剪後送出")
        XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network,
            analysis: .success([0..<2, 90..<100])) { _, _, _ in done.fulfill() })
        wait(for: [done], timeout: 5)
        let multipart = try FileManager.default.contentsOfDirectory(at: file.deletingLastPathComponent(), includingPropertiesForKeys: nil).first { $0.pathExtension == "multipart" }!
        var selected = Data(pcm.prefix(4)); selected.append(Data(repeating: 0, count: 9_600)); selected.append(pcm.suffix(20))
        XCTAssertNotNil(try Data(contentsOf: multipart).range(of: GroqTranscription.makeWAV(pcm: selected, sampleRate: 16_000)))
        XCTAssertEqual(RecordingHTTP.requests, 1)
        XCTAssertEqual(try Data(contentsOf: file), pcm)
    }

    func testAnalysisErrorFailsOpenAndRechecksCredentialsAndCancellationDoesNotSend() throws {
        for mode in 0..<5 {
            let network = transport(); var session = recorded(); let id = session.id!
            _ = session.finish(id: id, reason: .userStop)
            if mode == 0 {
                let done = expectation(description: "原音")
                var stages: [String] = []
                XCTAssertNotNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, onStage: { stages.append($0) }, analysis: .failure(CocoaError(.fileReadUnknown))) { _, _, _ in done.fulfill() })
                wait(for: [done], timeout: 5); XCTAssertEqual(RecordingHTTP.requests, 1)
                XCTAssertEqual(stages.first, "VAD 失敗，送原音：\(CocoaError(.fileReadUnknown).localizedDescription)")
                let file = session.audioURL!
                let body = try FileManager.default.contentsOfDirectory(at: file.deletingLastPathComponent(), includingPropertiesForKeys: nil).first { $0.pathExtension == "multipart" }!
                XCTAssertNotNil(try Data(contentsOf: body).range(of: GroqTranscription.makeWAV(pcm: Data(contentsOf: file), sampleRate: 16_000)))
            } else {
                if mode == 4 {
                    XCTAssertNil(try session.upload(id: id, hasFullAccess: true, read: read, network: network, analysis: .failure(CancellationError())) { _, _, _ in XCTFail() })
                } else {
                    XCTAssertThrowsError(try session.upload(id: id, hasFullAccess: mode != 1, read: { account in
                        if mode == 2 && account == .consent { return nil }
                        if mode == 3 && account == .apiKey { return nil }
                        return self.read(account)
                    }, network: network, analysis: .success(nil)) { _, _, _ in XCTFail() })
                }
                XCTAssertEqual(RecordingHTTP.requests, 0); XCTAssertNotNil(session.pendingDuration)
            }
        }
    }

    private func handleLargeFile(file: URL) throws {
        let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
        try handle.truncate(atOffset: 25_000_000)
    }
}
