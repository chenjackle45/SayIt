import Foundation

/// 三端同規則（src/lib/repeatedSentence.ts），共用案例 tests/fixtures/repeated-sentence.json。
enum RepeatedSentence {
    /// 整段＝同一段文字連寫兩遍；標點也要相同，只放過兩份結尾一個逗號或句號的差別；半形逗號句點後面要接空白或漢字才算結尾，免得吃掉 .5 的小數點。
    private static let twoCopies = try! NSRegularExpression(pattern: "\\A[ \\n\\u3000]*([\\s\\S]*?(?:[^,.]|[,.](?=[ \\n\\u3000]|\\p{sc=Han})))(?:[，。]|[,.](?=[ \\n\\u3000]|\\p{sc=Han}))?[ \\n\\u3000]*(\\1[，。,.]?)[ \\n\\u3000]*\\z")
    /// 算語速用：漢字一字算一個，其他文字連續一段算一個。
    private static let unit = try! NSRegularExpression(pattern: "\\p{sc=Han}|[\\p{L}\\p{N}](?:(?!\\p{sc=Han})[\\p{L}\\p{M}\\p{N}])*")
    private static let minUnitsPerCopy = 6
    /// 慢於這個語速就可能真的講了兩次，不動。
    private static let maxNaturalUnitsPerSecond = 4.5

    /// Whisper 偶爾把整句寫成兩遍（#103）：前後兩份一字不差、且語速不合理時只留後一份。
    static func drop(_ text: String, recordingDurationMs: Int) -> String {
        let source = text as NSString
        guard recordingDurationMs > 0,
              let match = twoCopies.firstMatch(in: text, range: NSRange(location: 0, length: source.length)) else { return text }
        let copy = source.substring(with: match.range(at: 2))
        let units = unit.numberOfMatches(in: copy, range: NSRange(location: 0, length: match.range(at: 2).length))
        let isTooFast = Double(units * 2 * 1000) > maxNaturalUnitsPerSecond * Double(recordingDurationMs)
        return units >= minUnitsPerCopy && isTooFast ? copy : text
    }
}
