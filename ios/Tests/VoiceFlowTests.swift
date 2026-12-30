import XCTest

final class VoiceFlowTests: XCTestCase {
    private let document = UUID()

    private func uploading(id: UUID) -> RecordingSession {
        var session = recordingSession()
        XCTAssertEqual(session.state, .idle)
        session.begin(id: id, documentIdentifier: document)
        XCTAssertEqual(session.state, .recording)
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertEqual(session.state, .transcribing)
        XCTAssertNotNil(session.audioURL)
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

    /// 輸入框被收走時系統給不出編號；之後就算回到原本的輸入框也不自動插入，文字留著。
    func testMissingDocumentRequiresExplicitInsertion() {
        assertPending(after: .document(nil))
        let id = UUID()
        var session = uploading(id: id)
        XCTAssertTrue(session.receive(id: id, text: "待插入", documentIdentifier: nil))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        // 沒有輸入框時按「插入」：字進不去，結果和錄音都要留著
        session.insertResult(into: nil) { _ in XCTFail("沒有輸入框不可插入") }
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        XCTAssertTrue(FileManager.default.fileExists(atPath: session.audioURL!.path))
        var inserted = ""
        session.insertResult(into: document) { inserted = $0 }
        XCTAssertEqual(inserted, "待插入")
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
        var session = recordingSession()
        session.begin(id: id)
        session.started(id: id)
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

    func testErrorsBlockNewRecordingUntilAbandonAndRejectOldResult() {
        let messages = ["Groq 轉文字逾時，可重送同一段錄音", "金鑰無效（401），請在 SayIt App 更換金鑰後重送",
                        "沒聽到內容，可重送或放棄這段錄音", "Groq 額度用完，請稍後再試"]
        for (failure, message) in zip([RecordingSession.Failure.timeout, .unauthorized, .noSpeech, .rateLimited(retryAfter: nil)], messages) {
            let old = UUID(); var session = uploading(id: old)
            session.fail(id: old, reason: failure)
            XCTAssertEqual(session.state, .error(failure)); XCTAssertEqual(failure.message, message)
            XCTAssertNil(session.id)
            XCTAssertFalse(session.receive(id: old, text: "舊結果"))
            XCTAssertFalse(session.begin(id: UUID()))
            session.cancel()
            XCTAssertTrue(session.begin(id: UUID()))
        }
    }

    func testKeyboardHiddenAtEveryStagePreservesAndRejectsLateResults() {
        for stage in 0..<4 {
            let id = UUID(); var session = uploading(id: id)
            switch stage {
            case 0:
                session.cancel(); session.begin(id: id, documentIdentifier: document)
                session.started(id: id); XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
            case 2: session.fail(id: id, reason: .timeout)
            case 3: XCTAssertTrue(session.receive(id: id, text: "待插入"))
            default: break
            }
            let file = session.audioURL!
            session.preserve()
            XCTAssertNil(session.id)
            XCTAssertEqual(session.audioURL, file)
            XCTAssertFalse(session.receive(id: id, text: "晚到"))
            XCTAssertNil(session.consume(id: id))
            XCTAssertFalse(session.begin(id: UUID()))
            XCTAssertNotNil(session.retry(id: UUID()))
        }
    }

    func testDuplicateResponseOrLateFailureCannotReplacePendingResult() {
        let id = UUID()
        var session = uploading(id: id)
        XCTAssertTrue(session.receive(id: id, text: "第一筆", documentIdentifier: document))
        XCTAssertFalse(session.receive(id: id, text: "重複結果"))
        session.fail(id: id, reason: .rateLimited(retryAfter: nil))
        XCTAssertEqual(session.consume(id: id), "第一筆")
    }

    func testOldResultAndFailureCannotChangeNewUpload() {
        let old = UUID(), new = UUID()
        var session = uploading(id: old)
        session.cancel()
        session.begin(id: new, documentIdentifier: document)
        session.started(id: new)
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
        session.started(id: id)
        XCTAssertFalse(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNotNil(session.audioURL)
        XCTAssertEqual(session.state, .transcribing)
    }

    func testRecordingInteractionDoesNotInvalidateFutureTranscriptionContext() {
        let id = UUID()
        var session = recordingSession()
        session.begin(id: id, documentIdentifier: document)
        session.observe(.key) // 錄音中切頁仍繼續；只有轉文字期間的互動阻擋自動插入。
        session.observe(.text)
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        session.fail(id: id, reason: .timeout) // 尚未上傳，不能被網路失敗覆蓋。
        XCTAssertEqual(session.state, .recording)
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        XCTAssertTrue(session.receive(id: id, text: "新結果", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: true))
    }
}
