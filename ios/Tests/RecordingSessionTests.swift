import XCTest

final class RecordingSessionTests: XCTestCase {
    private func recorded(id: UUID) -> RecordingSession {
        var session = RecordingSession()
        session.begin(id: id)
        session.started(id: id, sampleRate: 48000)
        XCTAssertTrue(session.append(id: id, chunk: Data([0, 0, 0xff, 0x7f])))
        return session
    }

    func testManualStopAloneProducesWAVThenFreesPCMAndInsertsOnce() {
        let id = UUID()
        var session = recorded(id: id)
        let wav = session.finish(id: id, reason: .userStop)
        XCTAssertEqual(wav, GroqTranscription.makeWAV(pcm: Data([0, 0, 0xff, 0x7f]), sampleRate: 48000))
        XCTAssertEqual(session.id, id)
        XCTAssertTrue(session.pcm.isEmpty)
        XCTAssertNil(session.finish(id: id, reason: .userStop))
        XCTAssertFalse(session.append(id: id, chunk: Data([0, 0])))
        XCTAssertTrue(session.receive(id: id, text: "完成"))
        XCTAssertEqual(session.consume(id: id), "完成")
        XCTAssertNil(session.consume(id: id))
        XCTAssertNil(session.id)
        XCTAssertFalse(session.receive(id: id, text: "晚到"))
    }

    func testEveryNonUserStopDiscardsPCMAndInvalidatesUUID() {
        for reason: RecordingEndReason in [.cancelled, .keyboardHidden, .heartbeatTimeout, .timeLimit, .trackEnded, .pageHidden, .failure("NotAllowedError: 拒絕")] {
            let id = UUID()
            var session = recorded(id: id)
            XCTAssertNil(session.finish(id: id, reason: reason))
            XCTAssertNil(session.id)
            XCTAssertTrue(session.pcm.isEmpty)
            XCTAssertFalse(session.receive(id: id, text: "晚到"))
            XCTAssertNil(session.consume(id: id))
        }
    }

    func testImmediateStopBeforeAudioDoesNotUpload() {
        for started in [false, true] {
            var session = RecordingSession()
            let id = UUID()
            session.begin(id: id)
            if started { session.started(id: id, sampleRate: 48000) }
            XCTAssertNil(session.finish(id: id, reason: .userStop))
            XCTAssertNil(session.id)
        }
    }

    func testLateOldMessagesCannotChangeNewRecordingOrResponse() {
        let old = UUID(), new = UUID()
        var session = recorded(id: old)
        _ = session.finish(id: old, reason: .userStop)
        session.begin(id: new)
        session.started(id: old, sampleRate: 1)
        XCTAssertFalse(session.append(id: old, chunk: Data([0, 0])))
        XCTAssertFalse(session.append(id: new, chunk: Data([0, 0]))) // 新 started 尚未到。
        XCTAssertNil(session.finish(id: old, reason: .cancelled))
        XCTAssertFalse(session.receive(id: old, text: "舊回應"))
        session.started(id: new, sampleRate: 16000)
        XCTAssertFalse(session.append(id: old, chunk: Data([0xff, 0x7f])))
        XCTAssertTrue(session.append(id: new, chunk: Data([1, 0])))
        let wav = session.finish(id: new, reason: .userStop)!
        XCTAssertEqual(Array(wav[24..<28]), [0x80, 0x3e, 0, 0])
        XCTAssertTrue(session.receive(id: new, text: "新回應"))
        XCTAssertFalse(session.receive(id: old, text: "晚到舊回應"))
        XCTAssertNil(session.consume(id: old))
        XCTAssertEqual(session.consume(id: new), "新回應")
    }

    func testCancelDuringUploadOrAfterReadyPreventsResurrection() {
        for ready in [false, true] {
            let id = UUID()
            var session = recorded(id: id)
            _ = session.finish(id: id, reason: .userStop)
            if ready { XCTAssertTrue(session.receive(id: id, text: "取消前")) }
            session.cancel()
            XCTAssertTrue(session.pcm.isEmpty)
            XCTAssertFalse(session.receive(id: id, text: "取消後"))
            XCTAssertNil(session.consume(id: id))
        }
    }

    func testThirtySecondPCMCapacityAndThreeConsecutiveRecordings() {
        var session = RecordingSession()
        for _ in 0..<3 {
            let id = UUID()
            session.begin(id: id)
            session.started(id: id, sampleRate: 48000)
            let chunk = Data(repeating: 0, count: 48000 * 2)
            for _ in 0..<30 { XCTAssertTrue(session.append(id: id, chunk: chunk)) }
            XCTAssertEqual(session.pcm.count, 2_880_000)
            XCTAssertFalse(session.append(id: id, chunk: Data([0, 0])))
            XCTAssertNil(session.finish(id: id, reason: .timeLimit))
            XCTAssertTrue(session.pcm.isEmpty)
            XCTAssertNil(session.id)
        }
    }

    func testResponseCannotArriveBeforeUploadAndInsertCannotPrecedeResponse() {
        let id = UUID()
        var session = recorded(id: id)
        XCTAssertFalse(session.receive(id: id, text: "還在錄音"))
        XCTAssertNil(session.consume(id: id))
        XCTAssertEqual(session.id, id)
    }

    func testBridgeReasonsAndMessages() {
        let reasons: [(String, RecordingEndReason)] = [
            ("手動停止", .userStop), ("取消", .cancelled), ("鍵盤離開", .keyboardHidden),
            ("原生心跳逾時", .heartbeatTimeout), ("已達 30 秒上限", .timeLimit),
            ("麥克風被系統收回", .trackEnded), ("收音頁離開", .pageHidden),
            ("NotAllowedError: 拒絕", .failure("NotAllowedError: 拒絕")),
        ]
        for (message, reason) in reasons {
            XCTAssertEqual(RecordingEndReason(webReason: message), reason)
            XCTAssertEqual(reason.message, message)
        }
    }
}
