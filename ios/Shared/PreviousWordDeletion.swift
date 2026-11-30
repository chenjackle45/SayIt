import Foundation

enum PreviousWordDeletion {
    /// 回傳 deleteBackward 次數（Character，非 UTF-16）；僅處理宿主提供的可讀上下文。
    /// 尾端空白（含換行、全形空白）整段獨立刪；ASCII 英數連續刪；
    /// 中文、標點（含底線／撇號）、emoji 與其他字元每次刪一個 Character。
    /// nil／空字串不刪；不猜測讀不到的前文，也不跨標點或空白刪詞。
    static func count(in context: String?) -> Int {
        guard let context, let last = context.last else { return 0 }
        if last.isWhitespace { return context.reversed().prefix(while: \.isWhitespace).count }
        if last.isASCIIAlphanumeric {
            return context.reversed().prefix(while: \.isASCIIAlphanumeric).count
        }
        return 1
    }
}

private extension Character {
    var isASCIIAlphanumeric: Bool {
        unicodeScalars.allSatisfy {
            (65...90).contains($0.value) || (97...122).contains($0.value) || (48...57).contains($0.value)
        }
    }
}
