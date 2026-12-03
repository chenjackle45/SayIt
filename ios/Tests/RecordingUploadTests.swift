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

    func testActualTransportManualAndExactTimeLimitEachSendOnce() throws {
        for reason: RecordingEndReason in [.userStop, .timeLimit] {
            let network = transport()
            var session = recorded(samples: reason == .timeLimit ? 9_600_000 : 32_000)
            let id = session.id!, file = session.audioURL!, done = expectation(description: "HTTP")
            var stages: [String] = []
            XCTAssertNotNil(try session.upload(id: id, reason: reason, hasFullAccess: true, read: read,
                network: network, onStage: { stages.append($0) }) { data, response, error in
                    XCTAssertNil(error); XCTAssertEqual((response as? HTTPURLResponse)?.statusCode, 200)
                    XCTAssertNotNil(data); done.fulfill()
                })
            XCTAssertNil(try session.upload(id: id, reason: .userStop, hasFullAccess: true, read: read, network: network) { _, _, _ in XCTFail("重複送出") })
            wait(for: [done], timeout: 5)
            XCTAssertEqual(RecordingHTTP.requests, 1)
            XCTAssertEqual(stages, ["組包前", "組包後", "上傳開始"])
            XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        }
    }

    func testActualTransportInterruptionCancelAndPrematureLimitSendZero() throws {
        for reason: RecordingEndReason in [.keyboardHidden, .heartbeatTimeout, .trackEnded, .pageHidden, .failure("寫檔失敗"), .cancelled, .timeLimit] {
            let network = transport(); var session = recorded(); let file = session.audioURL!
            XCTAssertNil(try session.upload(id: session.id!, reason: reason, hasFullAccess: true, read: read,
                network: network) { _, _, _ in XCTFail("不應 HTTP") })
            XCTAssertEqual(RecordingHTTP.requests, 0)
            XCTAssertEqual(FileManager.default.fileExists(atPath: file.path), reason != .cancelled)
        }
    }

    func testActualTransportFinalWriteFailureSendsZeroAndNoAutoSendNoticeStage() throws {
        let network = transport(); var failing = false
        var session = recordingSession { data, file in
            if failing { throw CocoaError(.fileWriteOutOfSpace) }
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data)
        }
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: 19_199_998)))
        failing = true; XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        var stages: [String] = []
        XCTAssertNil(try session.upload(id: id, reason: .timeLimit, hasFullAccess: true, read: read,
            network: network, onStage: { stages.append($0) }) { _, _, _ in XCTFail("不應 HTTP") })
        XCTAssertEqual(RecordingHTTP.requests, 0); XCTAssertTrue(stages.isEmpty)
        XCTAssertEqual(session.sampleCount, 9_599_999)
    }

    func testPartialFirstWriteThenThrowIsPendingAndNeverSendsOrStartsSecondClip() throws {
        let network = transport()
        var session = recordingSession { data, file in
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data.prefix(2))
            throw CocoaError(.fileWriteOutOfSpace)
        }
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0, 2, 0])))
        XCTAssertEqual(session.sampleCount, 0, "追加未成功，不能計入自動送出樣本")
        let file = try XCTUnwrap(session.audioURL)
        XCTAssertNil(try session.upload(id: id, reason: .failure(session.lastError!), hasFullAccess: true,
            read: read, network: network) { _, _, _ in XCTFail("部分寫入不得送出") })
        XCTAssertEqual(RecordingHTTP.requests, 0)
        XCTAssertEqual(session.pendingDuration, 0, "一個完整樣本也要顯示待重送列")
        XCTAssertFalse(session.canBegin)
        XCTAssertFalse(session.begin(id: UUID()))
        XCTAssertFalse(session.begin(id: UUID(), replacesSelection: true))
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
            XCTAssertFalse(rebuilt.begin(id: UUID(), replacesSelection: true))
            XCTAssertNotNil(rebuilt.pendingDuration)
        }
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
        var inserts = 0; rebuilt.insertResult { _ in inserts += 1 }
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

    private func handleLargeFile(file: URL) throws {
        let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
        try handle.truncate(atOffset: 25_000_000)
    }
}
