#if SAYIT_EXPERIMENT
import XCTest

final class ExperimentDiagnosticsTests: XCTestCase {
    func testKeySummaryPreservesThreeStatesWithoutRevealingSecret() {
        XCTAssertEqual(ExperimentDiagnostics.keySummary(.success(nil)), "確定沒有（errSecItemNotFound）")
        let key = "gsk_1234567890secret"
        let summary = ExperimentDiagnostics.keySummary(.success(key))
        XCTAssertEqual(summary, "有值；長度=20；遮罩=gsk_••••")
        XCTAssertFalse(summary.contains(key))
        XCTAssertEqual(ExperimentDiagnostics.keySummary(.failure(SharedKeychain.Failure(status: -34018))),
                       "讀取失敗；Keychain OSStatus=-34018")
    }

    func testShortAndEmptyKeysNeverShowTheirWholeValue() {
        for key in ["", "a", "ab", "abc", "abcd", "🔑家人👨‍👩‍👧‍👦"] {
            XCTAssertEqual(ExperimentDiagnostics.keySummary(.success(key)), "有值；長度=\(key.count)；遮罩=••••")
        }
        XCTAssertEqual(ExperimentDiagnostics.keySummary(.success("🔑甲乙丙丁")), "有值；長度=5；遮罩=🔑甲乙丙••••")
    }

    func testContextCountsCharactersAndDistinguishesNilFromEmpty() {
        XCTAssertEqual(ExperimentDiagnostics.lengthSummary(nil), "nil；長度=不可得")
        XCTAssertEqual(ExperimentDiagnostics.lengthSummary(""), "非 nil；長度=0")
        XCTAssertEqual(ExperimentDiagnostics.lengthSummary("好👨‍👩‍👧‍👦e\u{301}"), "非 nil；長度=3")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: "好", after: "好\n"),
                       "非 nil；長度=1 → 非 nil；長度=2；字元差=1；相同=false")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: "好", after: "啊"),
                       "非 nil；長度=1 → 非 nil；長度=1；字元差=0；相同=false")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: "啊", after: "啊"),
                       "非 nil；長度=1 → 非 nil；長度=1；字元差=0；相同=true")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: nil, after: ""),
                       "nil；長度=不可得 → 非 nil；長度=0；字元差=不可得；相同=false")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: "啊", after: nil),
                       "非 nil；長度=1 → nil；長度=不可得；字元差=不可得；相同=false")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: nil, after: nil),
                       "nil；長度=不可得 → nil；長度=不可得；字元差=不可得；相同=true")
        XCTAssertEqual(ExperimentDiagnostics.contextDifference(before: "好啊", after: ""),
                       "非 nil；長度=2 → 非 nil；長度=0；字元差=-2；相同=false")
    }

    func testAllFourCallbacksCountAndKeepLatestTimeInEachSegment() {
        var callbacks = ExperimentCallbacks()
        XCTAssertEqual(ExperimentCallbacks.Event.allCases.map(\.rawValue),
                       ["textWillChange", "textDidChange", "selectionWillChange", "selectionDidChange"])
        XCTAssertEqual(ExperimentCallbacks.Segment.allCases.map(\.rawValue),
                       ["本鍵盤按鍵後", "使用者在宿主點游標後（手動觀察段）"])
        XCTAssertEqual(callbacks.segment, .keyboard)
        let first = Date(timeIntervalSince1970: 100)
        for (index, segment) in ExperimentCallbacks.Segment.allCases.enumerated() {
            callbacks.segment = segment
            for (eventIndex, event) in ExperimentCallbacks.Event.allCases.enumerated() {
                let count = index + eventIndex + 1
                for tick in 0..<count { callbacks.record(event, at: first.addingTimeInterval(Double(tick))) }
                XCTAssertEqual(callbacks.counter(event, in: segment),
                               .init(count: count, lastTime: first.addingTimeInterval(Double(count - 1))))
            }
        }
        // 切換觀察段不清掉上一段，也不把兩段混在一起。
        XCTAssertEqual(callbacks.counter(.textWillChange, in: .keyboard).count, 1)
        XCTAssertEqual(callbacks.counter(.textWillChange, in: .host).count, 2)
        callbacks.reset()
        XCTAssertEqual(callbacks.segment, .host)
        for segment in ExperimentCallbacks.Segment.allCases {
            for event in ExperimentCallbacks.Event.allCases {
                XCTAssertEqual(callbacks.counter(event, in: segment), .init(count: 0, lastTime: nil))
            }
        }
        callbacks.record(.selectionDidChange, at: first)
        XCTAssertEqual(callbacks.counter(.selectionDidChange, in: .host), .init(count: 1, lastTime: first))
    }
}
#endif
