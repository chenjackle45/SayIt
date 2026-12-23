import Foundation

/// 四張 trie 共用唯讀映射；序列佇列保護延後載入與重用。
final class TraditionalChineseConverter {
    static let shared = TraditionalChineseConverter()
    private let resourceURL: URL?
    private let queue = DispatchQueue(label: "tw.jackle.sayit.opencc")
    private var data: Data?
    private var loads = 0
    private var comparisons = 0
    private var convertedOnMainThread: Bool?

    // 供測試驗證實際 shared 路徑、載入次數與索引複雜度；讀取也經相同佇列。
    var statistics: (loads: Int, comparisons: Int, convertedOnMainThread: Bool?) {
        queue.sync { (loads, comparisons, convertedOnMainThread) }
    }

    init(resourceURL: URL? = TraditionalChineseConverter.bundledURL()) {
        self.resourceURL = resourceURL
    }

    /// 字表只打包在鍵盤裡；主 App 讀內嵌的鍵盤那一份，不必多帶 5 MB。
    private static func bundledURL() -> URL? {
        Bundle.main.url(forResource: "cn2tw", withExtension: "bin")
            ?? Bundle.main.builtInPlugInsURL?.appendingPathComponent("SayItKeyboard.appex/cn2tw.bin")
    }

    func convert(_ text: String) throws -> String {
        try queue.sync {
            if data == nil {
                guard let resourceURL else { throw GroqTranscription.Failure(message: "找不到繁中轉換資源") }
                do { data = try Data(contentsOf: resourceURL, options: .mappedIfSafe) }
                catch { throw GroqTranscription.Failure(message: "無法載入繁中轉換資源") }
                loads += 1
            }
            convertedOnMainThread = Thread.isMainThread
            return data!.withUnsafeBytes { bytes in
                let tries = (0..<4).map { BinaryTrie(bytes: bytes, index: $0) }
                let input = Array(text.unicodeScalars)
                let normalized = tries[0].convert(input, range: input.indices, comparisons: &comparisons)
                let segments = tries[1].segment(normalized, comparisons: &comparisons)
                var result = String.UnicodeScalarView()
                for range in segments {
                    let first = tries[2].convert(normalized, range: range, comparisons: &comparisons)
                    result.append(contentsOf: tries[3].convert(first, range: first.indices, comparisons: &comparisons))
                }
                return String(result)
            }
        }
    }
}

/// 節點為四個 UInt32（邊起點、邊數、值位移、值長度），邊為兩個 UInt32（scalar、節點）。
private struct BinaryTrie {
    let bytes: UnsafeRawBufferPointer
    let nodes: Int
    let edges: Int
    let values: Int

    init(bytes: UnsafeRawBufferPointer, index: Int) {
        self.bytes = bytes
        nodes = Int(bytes.loadUnaligned(fromByteOffset: index * 12, as: UInt32.self).littleEndian)
        edges = Int(bytes.loadUnaligned(fromByteOffset: index * 12 + 4, as: UInt32.self).littleEndian)
        values = Int(bytes.loadUnaligned(fromByteOffset: index * 12 + 8, as: UInt32.self).littleEndian)
    }

    private func word(_ offset: Int) -> Int {
        Int(bytes.loadUnaligned(fromByteOffset: offset, as: UInt32.self).littleEndian)
    }

    private func match(_ input: [Unicode.Scalar], start: Int, limit: Int, comparisons: inout Int) -> (end: Int, node: Int)? {
        var node = 0
        var matched: (end: Int, node: Int)?
        for position in start..<limit {
            let address = nodes + node * 16
            var low = word(address)
            var high = low + word(address + 4)
            var next: Int?
            while low < high {
                let middle = (low + high) / 2
                let edge = edges + middle * 8
                let scalar = word(edge)
                comparisons += 1
                if scalar == input[position].value { next = word(edge + 4); break }
                if scalar < input[position].value { low = middle + 1 } else { high = middle }
            }
            guard let next else { break }
            node = next
            if word(nodes + node * 16 + 12) != 0xffffffff { matched = (position + 1, node) }
        }
        return matched
    }

    func segment(_ input: [Unicode.Scalar], comparisons: inout Int) -> [Range<Int>] {
        var segments: [Range<Int>] = []
        var start = 0
        var position = 0
        while position < input.count {
            if let matched = match(input, start: position, limit: input.count, comparisons: &comparisons) {
                if start < position { segments.append(start..<position) }
                segments.append(position..<matched.end)
                position = matched.end
                start = position
            } else {
                position = idsEnd(input, start: position, limit: input.count) ?? position + 1
            }
        }
        if start < position { segments.append(start..<position) }
        return segments
    }

    func convert(_ input: [Unicode.Scalar], range: Range<Int>, comparisons: inout Int) -> [Unicode.Scalar] {
        var result: [Unicode.Scalar] = []
        var position = range.lowerBound
        while position < range.upperBound {
            if let matched = match(input, start: position, limit: range.upperBound, comparisons: &comparisons) {
                let address = nodes + matched.node * 16
                let valueStart = values + word(address + 8)
                let value = String(decoding: bytes[valueStart..<(valueStart + word(address + 12))], as: UTF8.self)
                result.append(contentsOf: value.unicodeScalars)
                position = matched.end
            } else {
                let end = idsEnd(input, start: position, limit: range.upperBound) ?? position + 1
                result.append(contentsOf: input[position..<end])
                position = end
            }
        }
        return result
    }

    private func idsEnd(_ input: [Unicode.Scalar], start: Int, limit: Int) -> Int? {
        let scalar = input[start].value
        guard (0x2ff0...0x2fff).contains(scalar) else { return nil }
        let arity = (0x2ff2...0x2ff3).contains(scalar) ? 3 : 2
        var end = start + 1
        for _ in 0..<arity {
            guard end < limit else { return nil }
            // 不完整的 child IDS 只消耗其 operator，外層繼續讀下一個 child。
            end = idsEnd(input, start: end, limit: limit) ?? end + 1
        }
        return end
    }
}
