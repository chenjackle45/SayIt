import XCTest

extension XCTestCase {
    func recordingSession(directory: URL? = nil,
                          writeChunk: ((Data, URL) throws -> Void)? = nil) -> RecordingSession {
        let directory = directory ?? FileManager.default.temporaryDirectory.appendingPathComponent("sayit-audio-test-\(UUID())")
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        if let writeChunk { return RecordingSession(directory: directory, writeChunk: writeChunk) }
        return RecordingSession(directory: directory)
    }
}

final class RecordingSessionTests: XCTestCase {
    func testPreserveRemovesEmptyPCM() throws {
        var session = recordingSession()
        XCTAssertTrue(session.begin(id: UUID()))
        let file = try XCTUnwrap(session.audioURL)
        session.preserve()
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertNil(session.audioURL)
    }

    func testInsertedDeleteFailureDoesNotOfferResend() throws {
        var session = recorded()
        let id = session.id!, file = session.audioURL!
        _ = session.finish(id: id, reason: .userStop)
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        try FileManager.default.removeItem(at: file)
        session.insertResult { _ in }
        XCTAssertEqual(session.state, .inserted)
        XCTAssertNotNil(session.lastError)
        XCTAssertNil(session.pendingDuration)
        session.preserve()
        XCTAssertNil(session.pendingDuration)
    }

    func testInsertedRemoveFailureStillHasExit() throws {
        var session = recorded()
        let id = session.id!, file = session.audioURL!
        _ = session.finish(id: id, reason: .userStop)
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        // 先移走目錄，讓正式 removeItem 失敗；再放回以驗證 begin 重試清理。
        let directory = file.deletingLastPathComponent()
        let moved = directory.appendingPathExtension("moved")
        try FileManager.default.moveItem(at: directory, to: moved)
        session.insertResult { _ in }
        XCTAssertNotNil(session.lastError)
        XCTAssertTrue(session.canBegin)
        XCTAssertNil(session.pendingDuration)
        try FileManager.default.moveItem(at: moved, to: directory)
        XCTAssertTrue(session.begin(id: UUID()))
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertEqual(session.state, .recording)
    }

    func testInsertedCleanupRetryFailureStillBegins() throws {
        var session = recorded()
        let id = session.id!, file = session.audioURL!
        _ = session.finish(id: id, reason: .userStop)
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        try FileManager.default.removeItem(at: file)
        session.insertResult { _ in }
        XCTAssertNotNil(session.lastError)
        session.preserve()
        XCTAssertTrue(session.canBegin)
        XCTAssertTrue(session.begin(id: UUID()))
        XCTAssertNotEqual(session.audioURL, file)
        XCTAssertNil(session.pendingDuration)
        session.cancel()
        XCTAssertEqual(session.state, .idle)
        XCTAssertNil(session.audioURL)
        XCTAssertTrue(session.canBegin)
        XCTAssertTrue(session.begin(id: UUID()))
    }

    private func recorded(samples: Int = 2, directory: URL? = nil) -> RecordingSession {
        var session = recordingSession(directory: directory)
        let id = UUID()
        XCTAssertTrue(session.begin(id: id))
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 7, count: samples * 2)))
        return session
    }

    func testManualStopReturnsPCMURLAndOnlyDeliveryDeletesFiles() throws {
        var session = recorded()
        let id = session.id!, pcm = session.audioURL!
        XCTAssertEqual(try Data(contentsOf: pcm), Data(repeating: 7, count: 4))
        XCTAssertEqual(session.finish(id: id, reason: .userStop), pcm)
        let upload = try GroqTranscription.makeUpload(pcmURL: pcm, key: "fixture")
        XCTAssertNil(session.finish(id: id, reason: .userStop))
        XCTAssertFalse(session.append(id: id, chunk: Data([0, 0])))
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        XCTAssertTrue(FileManager.default.fileExists(atPath: pcm.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: upload.file.path))
        var inserts = 0
        session.insertResult { text in
            XCTAssertEqual(text, "完成")
            XCTAssertTrue(FileManager.default.fileExists(atPath: pcm.path), "插字完成後才刪")
            inserts += 1
        }
        session.insertResult { _ in inserts += 1 }
        XCTAssertEqual(inserts, 1)
        XCTAssertFalse(FileManager.default.fileExists(atPath: pcm.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: upload.file.path))
        XCTAssertTrue(session.canBegin)
        XCTAssertFalse(session.receive(id: id, text: "晚到"))
    }

    func testInterruptionPreservesExactPCMAndNeverProducesUpload() throws {
        for reason: RecordingEndReason in [.keyboardHidden, .heartbeatTimeout, .trackEnded, .pageHidden, .failure("寫檔失敗")] {
            var session = recorded()
            let id = session.id!, file = session.audioURL!, bytes = try Data(contentsOf: file)
            XCTAssertNil(session.finish(id: id, reason: reason))
            XCTAssertNil(session.id)
            XCTAssertNotNil(session.pendingDuration)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            XCTAssertFalse(session.canBegin)
            XCTAssertFalse(session.receive(id: id, text: "晚到"))
        }
    }

    func testNoLastCallbackStillRecoversTwoSecondsWithoutSendingOrInserting() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-recover-\(UUID())")
        var session: RecordingSession? = recorded(samples: 32_000, directory: directory)
        let file = session!.audioURL!, bytes = try Data(contentsOf: file)
        session = nil
        var restored = recordingSession(directory: directory)
        XCTAssertEqual(restored.pendingDuration, 2)
        XCTAssertEqual(restored.audioURL?.resolvingSymlinksInPath(), file.resolvingSymlinksInPath())
        XCTAssertEqual(try Data(contentsOf: file), bytes)
        XCTAssertNil(restored.id)
        var inserts = 0
        restored.insertResult { _ in inserts += 1 }
        XCTAssertEqual(inserts, 0)
        XCTAssertFalse(restored.begin(id: UUID(), replacesSelection: true))
        XCTAssertEqual(KeyboardPresentation.pendingRecordingTitle(seconds: 2), "上一段沒送出（0 分 2 秒）")
    }

    func testOnlyExplicitCancelDiscardsPCM() throws {
        var session = recorded()
        let file = session.audioURL!
        XCTAssertNil(session.finish(id: session.id!, reason: .cancelled))
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertNil(session.pendingDuration)
        XCTAssertTrue(session.canBegin)
    }

    func testExactLimitTruncatesFinalChunkAndStopsOnlyOnce() throws {
        var session = recorded(samples: RecordingSession.maximumSamples - 3)
        let id = session.id!
        XCTAssertFalse(session.hasReachedLimit)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0, 2, 0, 3, 0, 4, 0, 5, 0])))
        XCTAssertEqual(session.sampleCount, 9_600_000)
        XCTAssertTrue(session.hasReachedLimit)
        let file = try XCTUnwrap(session.finish(id: id, reason: .timeLimit))
        let handle = try FileHandle(forReadingFrom: file); defer { try? handle.close() }
        XCTAssertEqual(try handle.seekToEnd(), 19_200_000)
        try handle.seek(toOffset: 19_199_994)
        XCTAssertEqual(try handle.readToEnd(), Data([1, 0, 2, 0, 3, 0]))
        XCTAssertNil(session.finish(id: id, reason: .userStop))
        XCTAssertFalse(session.append(id: id, chunk: Data([0, 0])))
    }

    func testWallClockTimeLimitWithoutExactSamplesCannotUpload() {
        var session = recorded(samples: 32_000)
        XCTAssertNil(session.finish(id: session.id!, reason: .timeLimit))
        XCTAssertEqual(session.pendingDuration, 2)
        XCTAssertFalse(session.hasReachedLimit)
    }

    func testFinalWriteFailureDoesNotCountSamplesOrAutoSubmit() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-write-failure-\(UUID())")
        var shouldFail = false
        var session = recordingSession(directory: directory) { data, file in
            if shouldFail { throw CocoaError(.fileWriteOutOfSpace) }
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data)
        }
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data(repeating: 0, count: (RecordingSession.maximumSamples - 1) * 2)))
        shouldFail = true
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0, 2, 0])))
        XCTAssertEqual(session.sampleCount, 9_599_999)
        XCTAssertFalse(session.hasReachedLimit)
        XCTAssertTrue(session.lastError!.contains("無法保存錄音"))
        XCTAssertNil(session.finish(id: id, reason: .timeLimit))
        XCTAssertNotNil(session.pendingDuration)
        XCTAssertEqual((try FileManager.default.attributesOfItem(atPath: session.audioURL!.path)[.size] as! NSNumber).intValue, 19_199_998)
    }

    func testPendingSurvivesEightDaysAndBlocksBothNewRecordingModes() throws {
        var session = recorded(samples: 32_000)
        let file = session.audioURL!, directory = file.deletingLastPathComponent()
        session.preserve()
        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -8 * 86_400)], ofItemAtPath: file.path)
        let old = directory.appendingPathComponent("old.multipart"), recent = directory.appendingPathComponent("recent.multipart")
        try Data([1]).write(to: old); try Data([2]).write(to: recent)
        try FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSinceNow: -2 * 86_400)], ofItemAtPath: old.path)
        var restored = recordingSession(directory: directory)
        XCTAssertEqual(restored.pendingDuration, 2)
        XCTAssertFalse(restored.begin(id: UUID()))
        XCTAssertFalse(restored.begin(id: UUID(), replacesSelection: true))
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: old.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: recent.path))
        restored.cancel()
        XCTAssertTrue(restored.begin(id: UUID()))
    }

    func testHTTP200WaitingInsertionSurvivesKeyboardRebuild() throws {
        var session = recorded(samples: 32_000)
        let file = session.audioURL!, id = session.id!
        _ = session.finish(id: id, reason: .userStop)
        XCTAssertTrue(session.receive(id: id, text: "待插入"))
        XCTAssertFalse(session.canBegin)
        session.preserve()
        var rebuilt = recordingSession(directory: file.deletingLastPathComponent())
        XCTAssertEqual(rebuilt.pendingDuration, 2)
        XCTAssertNil(rebuilt.id)
        var inserts = 0; rebuilt.insertResult { _ in inserts += 1 }
        XCTAssertEqual(inserts, 0)
        XCTAssertEqual(try Data(contentsOf: file), Data(repeating: 7, count: 64_000))
    }

    func testEmptyAndPartialSampleFilesAreNotPending() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-empty-\(UUID())")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data().write(to: directory.appendingPathComponent("empty.pcm"))
        try Data([7]).write(to: directory.appendingPathComponent("partial.pcm"))
        let session = recordingSession(directory: directory)
        XCTAssertNil(session.pendingDuration)
        XCTAssertTrue(session.canBegin)
        try Data([1, 0, 2]).write(to: directory.appendingPathComponent("complete.pcm"))
        let recovered = recordingSession(directory: directory)
        XCTAssertEqual(recovered.sampleCount, 1)
        XCTAssertEqual(recovered.pendingDuration, 0)
    }

    func testImmediateStopAndStaleBridgeNeverUpload() {
        var session = recordingSession(); let id = UUID()
        session.begin(id: id)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNil(session.finish(id: UUID(), reason: .userStop))
        session.started(id: UUID())
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNil(session.finish(id: id, reason: .userStop))
        session.started(id: id)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
    }

    func testCannotReceiveOrConsumeWhileRecording() {
        var session = recorded(); let id = session.id!
        XCTAssertFalse(session.receive(id: id, text: "提早"))
        XCTAssertNil(session.consume(id: id))
        XCTAssertEqual(session.state, .recording)
    }


    func testOldBridgeChunkCannotContaminateNextRecording() throws {
        var session = recorded(); let old = session.id!
        session.cancel()
        let new = UUID(); XCTAssertTrue(session.begin(id: new)); session.started(id: new)
        XCTAssertFalse(session.append(id: old, chunk: Data([9, 0])))
        XCTAssertTrue(session.append(id: new, chunk: Data([2, 0])))
        XCTAssertEqual(try Data(contentsOf: session.audioURL!), Data([2, 0]))
    }

    func testStorageReadAndCreationErrorsAreVisibleAndCanRecover() throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("sayit-storage-error-\(UUID())")
        try Data([1]).write(to: root)
        addTeardownBlock { try? FileManager.default.removeItem(at: root) }
        var unreadable = RecordingSession(directory: root)
        XCTAssertTrue(unreadable.lastError!.hasPrefix("無法讀取待重送錄音："))
        XCTAssertFalse(unreadable.canBegin)
        try FileManager.default.removeItem(at: root)
        unreadable.recover()
        XCTAssertNil(unreadable.lastError)
        XCTAssertTrue(unreadable.begin(id: UUID()))
        unreadable.cancel()
        try FileManager.default.removeItem(at: root)
        try Data([1]).write(to: root)
        var cannotCreate = RecordingSession(directory: root.appendingPathComponent("recordings"))
        XCTAssertFalse(cannotCreate.begin(id: UUID()))
        XCTAssertTrue(cannotCreate.lastError!.hasPrefix("無法建立錄音檔："))
        XCTAssertTrue(cannotCreate.canBegin, "建立失敗沒有音訊，不應停用麥克風")
        try FileManager.default.removeItem(at: root)
        XCTAssertTrue(cannotCreate.begin(id: UUID()))
        XCTAssertNil(cannotCreate.lastError)
    }

    func testFailedDiscardKeepsPendingAndReportsReason() throws {
        var session = recorded()
        let directory = session.audioURL!.deletingLastPathComponent()
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: directory.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path) }
        session.cancel()
        XCTAssertNotNil(session.audioURL)
        XCTAssertFalse(session.canBegin)
        XCTAssertTrue(session.lastError!.hasPrefix("無法刪除錄音："))
    }

    func testFirstChunkWriteFailureAllowsFreshRecordingWithoutReopeningKeyboard() throws {
        var shouldFail = true
        var session = recordingSession { data, file in
            if shouldFail { throw CocoaError(.fileWriteOutOfSpace) }
            let handle = try FileHandle(forWritingTo: file); defer { try? handle.close() }
            try handle.seekToEnd(); try handle.write(contentsOf: data)
        }
        let old = UUID(); XCTAssertTrue(session.begin(id: old)); session.started(id: old)
        XCTAssertFalse(session.append(id: old, chunk: Data([1, 0])))
        let message = try XCTUnwrap(session.lastError)
        XCTAssertNil(session.finish(id: old, reason: .failure(message)))
        XCTAssertNil(session.pendingDuration)
        XCTAssertTrue(session.canBegin, "正式 surface 的麥克風 enabled 來源")
        shouldFail = false
        let new = UUID(); XCTAssertTrue(session.begin(id: new)); session.started(id: new)
        XCTAssertTrue(session.append(id: new, chunk: Data([2, 0])))
        XCTAssertEqual(try Data(contentsOf: session.audioURL!), Data([2, 0]))
        session.preserve()
        XCTAssertFalse(session.canBegin, "含完整樣本仍不可覆寫")
    }

    func testBridgeMessagesAndCountdown() {
        let reasons: [(String, RecordingEndReason)] = [("手動停止", .userStop), ("取消", .cancelled), ("鍵盤離開", .keyboardHidden),
            ("原生心跳逾時", .heartbeatTimeout), ("已錄滿 10 分鐘", .timeLimit), ("麥克風被系統收回", .trackEnded),
            ("收音頁離開", .pageHidden), ("NotAllowedError: 拒絕", .failure("NotAllowedError: 拒絕"))]
        for (message, reason) in reasons { XCTAssertEqual(RecordingEndReason(webReason: message), reason); XCTAssertEqual(reason.message, message) }
        XCTAssertEqual(KeyboardPresentation.recordingTime(seconds: 569), "9:29")
        XCTAssertEqual(KeyboardPresentation.recordingTime(seconds: 570), "剩餘 30 秒")
        XCTAssertEqual(KeyboardPresentation.recordingTime(seconds: 600), "剩餘 0 秒")
    }
}
