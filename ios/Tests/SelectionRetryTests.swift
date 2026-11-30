import XCTest

final class SelectionRetryTests: XCTestCase {
    private let document = UUID()

    private func uploading(replacesSelection: Bool = false) -> RecordingSession {
        var session = RecordingSession()
        let id = UUID()
        session.begin(id: id, documentIdentifier: document, replacesSelection: replacesSelection)
        session.started(id: id, sampleRate: 16000)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0, 2, 0])))
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        return session
    }

    private func failed(_ failure: RecordingSession.Failure = .timeout) -> RecordingSession {
        var session = uploading()
        session.fail(id: session.id!, reason: failure)
        return session
    }

    private func assertReleased(_ session: inout RecordingSession,
                                file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertNil(session.retainedWAV, file: file, line: line)
        XCTAssertTrue(session.pcm.isEmpty, file: file, line: line)
        XCTAssertNil(session.retry(id: UUID()), file: file, line: line)
    }

    func testRespeakRequiresReadableNonemptySelectionIncludingWhitespace() {
        XCTAssertFalse(KeyboardPresentation.canRespeak(selectedText: nil)) // LINE 等讀不到。
        XCTAssertFalse(KeyboardPresentation.canRespeak(selectedText: ""))
        XCTAssertTrue(KeyboardPresentation.canRespeak(selectedText: "選字"))
        XCTAssertTrue(KeyboardPresentation.canRespeak(selectedText: " "))
    }

    func testRespeakAlwaysWaitsEvenWhenOriginalSelectionRemainsOrDisappears() {
        for hasSelection in [true, false] {
            var session = uploading(replacesSelection: true)
            XCTAssertTrue(session.replacesSelection)
            XCTAssertTrue(session.receive(id: session.id!, text: "新字", documentIdentifier: document,
                                          hasSelection: hasSelection))
            XCTAssertEqual(session.state, .readyToInsert(automatically: false))
            XCTAssertTrue(session.replacesSelection)
            XCTAssertNil(session.retainedWAV)
        }
    }

    // 假宿主只模擬 insertText 的兩種公開行為；不宣稱已驗證原生 UITextDocumentProxy。
    private struct Host {
        var before = "前文"
        var selectedText: String? = "原選取"
        var after = "後文"
        var writes = 0
        mutating func insertText(_ text: String) {
            before += text
            selectedText = nil
            writes += 1
        }
        var text: String { before + (selectedText ?? "") + after }
    }

    private func pendingSelectionResult() -> RecordingSession {
        var session = uploading(replacesSelection: true)
        XCTAssertTrue(session.receive(id: session.id!, text: "新字", documentIdentifier: document))
        return session
    }

    func testExplicitInsertionReplacesCurrentSelectionWithoutDeletingSurroundingText() {
        var host = Host()
        var session = pendingSelectionResult()
        XCTAssertEqual(host.text, "前文原選取後文")
        host.selectedText = "按下時的另一段"
        session.insertResult { host.insertText($0) }
        XCTAssertEqual(host.text, "前文新字後文")
        XCTAssertNil(host.selectedText)
        session.insertResult { host.insertText($0) }
        XCTAssertEqual(host.writes, 1)
    }

    func testExplicitInsertionWithoutSelectionInsertsAtCurrentCursor() {
        var host = Host()
        var session = pendingSelectionResult()
        host.before += host.selectedText!
        host.selectedText = nil
        session.insertResult { host.insertText($0) }
        XCTAssertEqual(host.text, "前文原選取新字後文")
        XCTAssertEqual(host.writes, 1)
    }

    func testRespeakCancelAndFailureLeaveHostUntouched() {
        for failure: RecordingSession.Failure? in [nil, .timeout, .rateLimited, .unauthorized, .noSpeech] {
            var host = Host()
            var session = uploading(replacesSelection: true)
            if let failure { session.fail(id: session.id!, reason: failure) }
            else { session.cancel() }
            session.insertResult { host.insertText($0) }
            XCTAssertEqual(host.text, "前文原選取後文")
            XCTAssertEqual(host.writes, 0)
        }
    }

    func testOnlyTimeoutAnd429RetainExactWAVForNewGeneration() {
        for failure in RecordingSession.Failure.allCases {
            var session = uploading()
            let old = session.id!
            let wav = session.retainedWAV!
            session.fail(id: old, reason: failure)
            let retryID = UUID()
            let retryWAV = session.retry(id: retryID)
            let retryable = failure == .timeout || failure == .rateLimited
            XCTAssertEqual(failure.canRetry, retryable)
            XCTAssertEqual(retryWAV, retryable ? wav : nil)
            XCTAssertEqual(session.retainedWAV, retryable ? wav : nil)
            XCTAssertEqual(session.id, retryable ? retryID : nil)
            XCTAssertTrue(session.pcm.isEmpty)
        }
    }

    func testRetryCannotStartFromIdleRecordingTranscribingReadyOrInserted() {
        var session = RecordingSession()
        XCTAssertNil(session.retry(id: UUID()))
        session.begin(id: UUID())
        XCTAssertNil(session.retry(id: UUID()))
        session = uploading()
        XCTAssertNil(session.retry(id: UUID()))
        XCTAssertTrue(session.receive(id: session.id!, text: "完成", documentIdentifier: document))
        XCTAssertNil(session.retry(id: UUID()))
        session.insertResult { _ in }
        XCTAssertNil(session.retry(id: UUID()))
    }

    func testCancelReleasesRetainedAudio() {
        var session = failed()
        session.cancel()
        assertReleased(&session)
    }

    func testAbandonReleasesRetainedAudioAndRejectsLateResult() {
        var session = failed(.rateLimited)
        let retryID = UUID()
        XCTAssertNotNil(session.retry(id: retryID))
        session.cancel() // 放棄與取消接同一條 Session 出口。
        assertReleased(&session)
        XCTAssertFalse(session.receive(id: retryID, text: "晚到"))
    }

    func testRerecordReleasesOldAudioAndKeepsOnlyNewestClip() {
        var session = failed()
        let oldWAV = session.retainedWAV!
        let new = UUID()
        session.begin(id: new, documentIdentifier: document)
        XCTAssertNil(session.retainedWAV)
        XCTAssertFalse(session.replacesSelection)
        session.started(id: new, sampleRate: 48000)
        XCTAssertTrue(session.append(id: new, chunk: Data([3, 0])))
        let newWAV = session.finish(id: new, reason: .userStop)!
        XCTAssertNotEqual(newWAV, oldWAV)
        session.fail(id: new, reason: .timeout)
        XCTAssertEqual(session.retry(id: UUID()), newWAV)
        XCTAssertEqual(session.retainedWAV?.count, 46)
    }

    func testRetrySuccessReleasesAudioAndAlwaysWaitsWithoutOriginalSelectionTarget() {
        var session = uploading(replacesSelection: true)
        session.fail(id: session.id!, reason: .timeout)
        let retryID = UUID()
        XCTAssertNotNil(session.retry(id: retryID))
        XCTAssertFalse(session.replacesSelection)
        XCTAssertTrue(session.receive(id: retryID, text: "重試成功", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        assertReleased(&session)
        XCTAssertEqual(session.consume(id: retryID), "重試成功")
    }

    func testNormalRecordingRetryWaitsEvenIfOriginalDocumentIsUnchanged() {
        var session = failed()
        let id = UUID()
        XCTAssertNotNil(session.retry(id: id))
        session.observe(.document(document))
        XCTAssertTrue(session.receive(id: id, text: "一般錄音重試", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
    }

    func testRetry401ReleasesAudio() {
        var session = failed()
        let id = UUID()
        XCTAssertNotNil(session.retry(id: id))
        session.fail(id: id, reason: .unauthorized)
        assertReleased(&session)
        XCTAssertEqual(session.state, .error(.unauthorized))
    }

    func testRetryNoSpeechReleasesAudio() {
        var session = failed(.rateLimited)
        let id = UUID()
        XCTAssertNotNil(session.retry(id: id))
        session.fail(id: id, reason: .noSpeech)
        assertReleased(&session)
        XCTAssertEqual(session.state, .error(.noSpeech))
    }

    func testKeyboardHiddenReleasesAudioAndReopeningCannotRetry() {
        var session = failed()
        session.cancel() // viewWillDisappear → invalidate → cancel，與 controller 接線一致。
        assertReleased(&session)
        XCTAssertEqual(session.state, .idle)
    }

    func testRepeatedRetriesKeepExactlyOneThirtySecondWAV() {
        var session = RecordingSession()
        let first = UUID()
        session.begin(id: first)
        session.started(id: first, sampleRate: 48000)
        XCTAssertTrue(session.append(id: first, chunk: Data(repeating: 1, count: 2_880_000)))
        let wav = session.finish(id: first, reason: .userStop)!
        session.fail(id: first, reason: .timeout)
        for index in 0..<10 {
            let id = UUID()
            XCTAssertEqual(session.retry(id: id), wav)
            XCTAssertEqual(session.retainedWAV?.count, 2_880_044)
            XCTAssertTrue(session.pcm.isEmpty)
            XCTAssertNil(session.retry(id: UUID())) // 重試進行中不能再次重送。
            session.fail(id: id, reason: index.isMultiple(of: 2) ? .rateLimited : .timeout)
            XCTAssertEqual(session.retainedWAV, wav)
        }
    }

    func testOldRetryResultAndFailureCannotChangeNewestGeneration() {
        var session = failed()
        let old = UUID(), new = UUID()
        XCTAssertNotNil(session.retry(id: old))
        session.fail(id: old, reason: .timeout)
        XCTAssertNotNil(session.retry(id: new))
        let wav = session.retainedWAV
        XCTAssertFalse(session.receive(id: old, text: "舊結果", documentIdentifier: document))
        session.fail(id: old, reason: .unauthorized)
        XCTAssertEqual(session.id, new)
        XCTAssertEqual(session.retainedWAV, wav)
        XCTAssertEqual(session.state, .transcribing)
        XCTAssertTrue(session.receive(id: new, text: "新結果", documentIdentifier: document))
        XCTAssertEqual(session.consume(id: new), "新結果")
    }
}
