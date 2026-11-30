import XCTest

final class VoiceFlowTests: XCTestCase {
    private let document = UUID()

    private func uploading(id: UUID) -> RecordingSession {
        var session = RecordingSession()
        XCTAssertEqual(session.state, .idle)
        session.begin(id: id, documentIdentifier: document)
        XCTAssertEqual(session.state, .recording)
        session.started(id: id, sampleRate: 16000)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertEqual(session.state, .transcribing)
        XCTAssertTrue(session.pcm.isEmpty)
        return session
    }

    func testUnchangedDocumentAutomaticallyInsertsExactlyOnce() {
        let id = UUID()
        var session = uploading(id: id)
        session.observe(.document(document))
        XCTAssertTrue(session.receive(id: id, text: "完成", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: true))
        XCTAssertEqual(session.consume(id: id), "完成")
        XCTAssertEqual(session.state, .inserted)
        XCTAssertNil(session.consume(id: id))
        XCTAssertFalse(session.receive(id: id, text: "晚到", documentIdentifier: document))
    }

    func testChangedDocumentRequiresExplicitInsertion() {
        let id = UUID()
        var session = uploading(id: id)
        XCTAssertTrue(session.receive(id: id, text: "待插入", documentIdentifier: UUID()))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        XCTAssertEqual(session.consume(id: id), "待插入")
    }

    func testDocumentChangedAndReturnedStillRequiresExplicitInsertion() {
        let id = UUID()
        var session = uploading(id: id)
        session.observe(.document(UUID()))
        session.observe(.document(document))
        XCTAssertTrue(session.receive(id: id, text: "待插入", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
    }

    private func assertPending(after change: RecordingSession.InputChange, file: StaticString = #filePath, line: UInt = #line) {
        let id = UUID()
        var session = uploading(id: id)
        session.observe(change)
        XCTAssertTrue(session.receive(id: id, text: "待插入", documentIdentifier: document), file: file, line: line)
        XCTAssertEqual(session.state, .readyToInsert(automatically: false), file: file, line: line)
    }

    func testTextNotificationRequiresExplicitInsertion() { assertPending(after: .text) }
    func testSelectionNotificationRequiresExplicitInsertion() { assertPending(after: .selection) }
    func testAnyKeyIncludingSendRequiresExplicitInsertion() { assertPending(after: .key) }

    func testCurrentSelectionRequiresExplicitInsertion() {
        let id = UUID()
        var session = uploading(id: id)
        XCTAssertTrue(session.receive(id: id, text: "待插入", documentIdentifier: document, hasSelection: true))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
    }

    func testLegacyCallsAcceptResultWithoutAutomaticInsertion() {
        let id = UUID()
        var session = RecordingSession()
        session.begin(id: id)
        session.started(id: id, sampleRate: 16000)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertTrue(session.receive(id: id, text: "舊介面仍可插入"))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        XCTAssertEqual(session.consume(id: id), "舊介面仍可插入")
        XCTAssertNil(session.consume(id: id))
        // 開始有文件 ID 但結果讀不到，也不能自動插入。
        session = uploading(id: UUID())
        XCTAssertTrue(session.receive(id: session.id!, text: "讀不到文件"))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
    }

    func testAllFourErrorsDiscardAudioAndOfferOnlyNewRecordingOrAbandonment() {
        let messages = ["Groq 轉文字逾時，請重新錄音", "金鑰無效（401），請在 SayIt App 更換金鑰後重新錄音",
                        "沒聽到內容，請重新錄音", "Groq 請求過多或額度已用完（429），請稍後重新錄音"]
        for (failure, message) in zip(RecordingSession.Failure.allCases, messages) {
            let old = UUID()
            var session = uploading(id: old)
            session.fail(id: old, reason: failure)
            XCTAssertEqual(session.state, .error(failure))
            XCTAssertEqual(failure.message, message)
            XCTAssertTrue(session.pcm.isEmpty)
            XCTAssertNil(session.id)
            XCTAssertNil(session.finish(id: old, reason: .userStop))
            XCTAssertFalse(session.receive(id: old, text: "舊結果"))
            XCTAssertNil(session.consume(id: old))
            let new = UUID()
            session.begin(id: new, documentIdentifier: document)
            XCTAssertEqual(session.state, .recording)
            XCTAssertFalse(session.receive(id: old, text: "重錄後舊結果"))
            XCTAssertNil(session.finish(id: new, reason: .userStop)) // 不重送上一段音訊。
            session.cancel()
            XCTAssertEqual(session.state, .idle)
        }
    }

    func testCancelAbandonAndKeyboardHiddenAtAllFourStagesNeverResurrectOrResend() {
        // 取消／放棄共用 cancel；viewWillDisappear 既有路徑也是先 cancel 再停收音。
        for exit in ["取消", "放棄", "viewWillDisappear"] {
            for stage in 0..<4 {
                let old = UUID()
                var session = uploading(id: old)
                switch stage {
                case 0:
                    session.begin(id: old, documentIdentifier: document)
                    session.started(id: old, sampleRate: 16000)
                    XCTAssertTrue(session.append(id: old, chunk: Data([1, 0])))
                case 2: session.fail(id: old, reason: .timeout)
                case 3:
                    XCTAssertTrue(session.receive(id: old, text: "等待", documentIdentifier: document, hasSelection: true))
                default: break
                }
                session.cancel()
                if exit == "viewWillDisappear" { XCTAssertNil(session.finish(id: old, reason: .keyboardHidden)) }
                XCTAssertEqual(session.state, .idle, "\(exit), stage=\(stage)")
                XCTAssertNil(session.id)
                XCTAssertTrue(session.pcm.isEmpty)
                XCTAssertFalse(session.receive(id: old, text: "收起後晚到"))
                XCTAssertNil(session.consume(id: old))
                XCTAssertNil(session.finish(id: old, reason: .userStop))
                let new = UUID()
                session.begin(id: new, documentIdentifier: document)
                XCTAssertFalse(session.receive(id: old, text: "重開後晚到"))
                session.fail(id: old, reason: .unauthorized)
                XCTAssertEqual(session.state, .recording)
                XCTAssertFalse(session.append(id: new, chunk: Data([1, 0]))) // 必須等新的 sampleRate。
                session.started(id: new, sampleRate: 16000)
                XCTAssertTrue(session.append(id: new, chunk: Data([2, 0])))
                XCTAssertEqual(session.finish(id: new, reason: .userStop),
                    GroqTranscription.makeWAV(pcm: Data([2, 0]), sampleRate: 16000))
                XCTAssertTrue(session.receive(id: new, text: "新結果", documentIdentifier: document))
                XCTAssertEqual(session.state, .readyToInsert(automatically: true))
            }
        }
    }

    func testDuplicateResponseOrLateFailureCannotReplacePendingResult() {
        let id = UUID()
        var session = uploading(id: id)
        XCTAssertTrue(session.receive(id: id, text: "第一筆", documentIdentifier: document))
        XCTAssertFalse(session.receive(id: id, text: "重複結果"))
        session.fail(id: id, reason: .rateLimited)
        XCTAssertEqual(session.consume(id: id), "第一筆")
    }

    func testOldResultAndFailureCannotChangeNewUpload() {
        let old = UUID(), new = UUID()
        var session = uploading(id: old)
        session.cancel()
        session.begin(id: new, documentIdentifier: document)
        session.started(id: new, sampleRate: 16000)
        XCTAssertTrue(session.append(id: new, chunk: Data([2, 0])))
        XCTAssertNotNil(session.finish(id: new, reason: .userStop))
        XCTAssertFalse(session.receive(id: old, text: "舊結果", documentIdentifier: document))
        session.fail(id: old, reason: .unauthorized)
        XCTAssertEqual(session.state, .transcribing)
        XCTAssertEqual(session.id, new)
        XCTAssertTrue(session.receive(id: new, text: "新結果", documentIdentifier: document))
        XCTAssertEqual(session.consume(id: new), "新結果")
    }

    func testStartedCallbackAfterStopCannotReopenPCMBuffer() {
        let id = UUID()
        var session = uploading(id: id)
        session.started(id: id, sampleRate: 16000)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertTrue(session.pcm.isEmpty)
        XCTAssertEqual(session.state, .transcribing)
    }

    func testRecordingInteractionDoesNotInvalidateFutureTranscriptionContext() {
        let id = UUID()
        var session = RecordingSession()
        session.begin(id: id, documentIdentifier: document)
        session.observe(.key) // 錄音中切頁仍繼續；只有轉文字期間的互動阻擋自動插入。
        session.observe(.text)
        session.started(id: id, sampleRate: 16000)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        session.fail(id: id, reason: .timeout) // 尚未上傳，不能被網路失敗覆蓋。
        XCTAssertEqual(session.state, .recording)
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertTrue(session.receive(id: id, text: "新結果", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: true))
    }
}
