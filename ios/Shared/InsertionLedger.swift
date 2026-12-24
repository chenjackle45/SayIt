import Foundation

/// 無 UI、網路或儲存依賴的值型別；由呼叫端為每次請求提供新的 UUID。
struct InsertionLedger {
    private var pending: (id: UUID, text: String?)?

    mutating func begin(id: UUID) {
        pending = (id, nil)
    }

    mutating func receive(id: UUID, text: String) {
        guard pending?.id == id else { return }
        pending?.text = text
    }

    var text: String? { pending?.text }

    mutating func consume(id: UUID) -> String? {
        guard pending?.id == id, let text = pending?.text else { return nil }
        pending = nil
        return text
    }

    mutating func cancel() {
        pending = nil
    }
}
