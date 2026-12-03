import XCTest

final class SelectionRetryTests: XCTestCase {
    private let document = UUID()

    private func uploading(replacesSelection: Bool = false) -> RecordingSession {
        var session = recordingSession()
        let id = UUID()
        session.begin(id: id, documentIdentifier: document, replacesSelection: replacesSelection)
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0, 2, 0])))
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        return session
    }

    private func failed(_ failure: RecordingSession.Failure = .timeout) -> RecordingSession {
        var session = uploading()
        session.fail(id: session.id!, reason: failure)
        return session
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
            XCTAssertNotNil(session.audioURL)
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

    func testEveryFailureRetainsExactPCMAndAllowsOnlyExplicitRetry() throws {
        for failure in RecordingSession.Failure.allCases {
            var session = uploading()
            let old = session.id!, file = session.audioURL!, bytes = try Data(contentsOf: file)
            session.fail(id: old, reason: failure)
            XCTAssertTrue(failure.canRetry)
            XCTAssertFalse(session.canBegin)
            XCTAssertNil(session.id)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            let new = UUID()
            XCTAssertEqual(session.retry(id: new), file)
            XCTAssertNil(session.retry(id: UUID()))
            XCTAssertFalse(session.receive(id: old, text: "晚到"))
            session.fail(id: old, reason: .unauthorized)
            XCTAssertEqual(session.id, new)
            XCTAssertTrue(session.receive(id: new, text: "完成", documentIdentifier: document))
            XCTAssertEqual(session.state, .readyToInsert(automatically: false))
            XCTAssertEqual(try Data(contentsOf: file), bytes)
            session.insertResult { _ in }
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        }
    }

    func testRetryCannotStartFromOtherStages() {
        var session = recordingSession()
        XCTAssertNil(session.retry(id: UUID()))
        let id = UUID(); session.begin(id: id); session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        XCTAssertNil(session.retry(id: UUID()))
        _ = session.finish(id: id, reason: .userStop)
        XCTAssertNil(session.retry(id: UUID()))
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        XCTAssertNil(session.retry(id: UUID()))
        session.insertResult { _ in }
        XCTAssertNil(session.retry(id: UUID()))
    }

    func testAbandonDeletesAndRejectsLateResult() {
        var session = failed(.rateLimited)
        let id = UUID(), file = session.audioURL!
        XCTAssertNotNil(session.retry(id: id))
        session.cancel()
        XCTAssertNil(session.audioURL)
        XCTAssertTrue(session.canBegin)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertFalse(session.receive(id: id, text: "晚到"))
    }

    func testPendingCannotBeOverwrittenByRerecordingOrSelectionRecording() throws {
        var session = failed()
        let file = session.audioURL!, bytes = try Data(contentsOf: file)
        for selection in [false, true] {
            XCTAssertFalse(session.begin(id: UUID(), documentIdentifier: document, replacesSelection: selection))
            XCTAssertEqual(try Data(contentsOf: file), bytes)
        }
    }

    func testRetryAlwaysWaitsAndClearsOldSelectionTarget() {
        var session = uploading(replacesSelection: true)
        session.fail(id: session.id!, reason: .timeout)
        let id = UUID(); XCTAssertNotNil(session.retry(id: id))
        XCTAssertFalse(session.replacesSelection)
        session.observe(.document(document))
        XCTAssertTrue(session.receive(id: id, text: "重送結果", documentIdentifier: document))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        XCTAssertNotNil(session.audioURL)
    }

    func testRepeatedRetriesKeepOnlyOnePCM() throws {
        var session = failed()
        let file = session.audioURL!, bytes = try Data(contentsOf: file)
        for _ in 0..<10 {
            let id = UUID()
            XCTAssertEqual(session.retry(id: id), file)
            session.fail(id: id, reason: .timeout)
            XCTAssertEqual(try Data(contentsOf: file), bytes)
        }
        let files = try FileManager.default.contentsOfDirectory(at: file.deletingLastPathComponent(), includingPropertiesForKeys: nil)
        XCTAssertEqual(files.filter { $0.pathExtension == "pcm" }.count, 1)
    }
}
