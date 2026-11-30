#if SAYIT_EXPERIMENT
import Foundation

enum ExperimentDiagnostics {
    static func keySummary(_ result: Result<String?, Error>) -> String {
        switch result {
        case .success(nil): return "確定沒有（errSecItemNotFound）"
        case .success(let key?):
            // 短值也可能由主 App 輸入；最多露前四碼，不能露出整個值。
            let prefix = key.count > 4 ? String(key.prefix(4)) : ""
            return "有值；長度=\(key.count)；遮罩=\(prefix)••••"
        case .failure(let error): return "讀取失敗；\(error.localizedDescription)"
        }
    }

    static func lengthSummary(_ value: String?) -> String {
        value.map { "非 nil；長度=\($0.count)" } ?? "nil；長度=不可得"
    }

    static func contextDifference(before: String?, after: String?) -> String {
        let delta = before.flatMap { old in after.map { String($0.count - old.count) } } ?? "不可得"
        return "\(lengthSummary(before)) → \(lengthSummary(after))；字元差=\(delta)；相同=\(before == after)"
    }
}

struct ExperimentCallbacks {
    enum Event: String, CaseIterable {
        case textWillChange, textDidChange, selectionWillChange, selectionDidChange
    }

    enum Segment: String, CaseIterable {
        case keyboard = "本鍵盤按鍵後"
        case host = "使用者在宿主點游標後（手動觀察段）"
    }

    struct Counter: Equatable {
        var count = 0
        var lastTime: Date?
    }

    var segment: Segment = .keyboard
    private var counters: [Segment: [Event: Counter]] = [:]

    func counter(_ event: Event, in segment: Segment) -> Counter {
        counters[segment]?[event] ?? Counter()
    }

    mutating func record(_ event: Event, at time: Date) {
        var value = counter(event, in: segment)
        value.count += 1
        value.lastTime = time
        counters[segment, default: [:]][event] = value
    }

    mutating func reset() {
        counters = [:]
    }
}
#endif
