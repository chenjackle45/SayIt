import CryptoKit
import Foundation
import Network
import zlib

enum SyncError: LocalizedError {
    case invalidHeader, invalidData, unsupportedVersion, sourceChanged

    var errorDescription: String? {
        self == .sourceChanged ? "資料來源或匯入版本已變更，請重試。" : "無法讀取同步資料，請重新掃碼。"
    }
}

private func decodeURL64(_ text: String) -> Data? {
    guard text.utf8.allSatisfy({ (65...90).contains($0) || (97...122).contains($0) ||
        (48...57).contains($0) || $0 == 45 || $0 == 95 }) else { return nil }
    let base = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
    return Data(base64Encoded: base + String(repeating: "=", count: (4 - base.utf8.count % 4) % 4))
}

struct SyncHeader {
    struct Endpoint: Decodable {
        let host: String
        let port: UInt16

        var address: IPv4Address? {
            guard port >= 1024, let ip = IPv4Address(host), ip.debugDescription == host else { return nil }
            let bytes = ip.rawValue
            guard bytes[0] == 10 || (bytes[0] == 172 && (16...31).contains(bytes[1])) ||
                    (bytes[0] == 192 && bytes[1] == 168) else { return nil }
            return ip
        }
    }

    let requiresPin: Bool
    let sid: String
    let n: Int
    let len: Int
    let lan: Endpoint?
    private let key: SymmetricKey
    private let nonce: AES.GCM.Nonce

    init(_ text: String) throws {
        struct Fields: Decodable {
            let sid, k, nonce: String
            let n, len: Int
            let lan: Endpoint?
        }
        requiresPin = text.hasPrefix("SAYIT3H:")
        guard requiresPin || text.hasPrefix("SAYIT2H:"), let json = decodeURL64(String(text.dropFirst(8))),
              let f = try? JSONDecoder().decode(Fields.self, from: json),
              f.sid.range(of: #"^[0-9a-fA-F]{8}\z"#, options: .regularExpression) != nil,
              (1...1_048_576).contains(f.len), (0...60).contains(f.n),
              f.n == 0 ? f.lan != nil : f.n == (f.len + 699) / 700,
              !requiresPin || f.lan != nil,
              f.lan == nil || f.lan?.address != nil,
              let k = decodeURL64(f.k), k.count == 32,
              let iv = decodeURL64(f.nonce), iv.count == 12 else { throw SyncError.invalidHeader }
        sid = f.sid
        n = f.n
        len = f.len
        lan = f.lan
        key = SymmetricKey(data: k)
        nonce = try AES.GCM.Nonce(data: iv)
    }

    func request(pin: String?) -> Data {
        guard let pin else { return Data(("SAYIT3H" + sid).utf8) }
        let mac = HMAC<SHA256>.authenticationCode(for: Data((pin + sid).utf8), using: key)
        return Data(("SAYIT3V" + sid).utf8) + Data(mac)
    }

    func open(_ data: Data) throws -> SyncBundle {
        guard data.count == len,
              let box = try? AES.GCM.SealedBox(nonce: nonce, ciphertext: data.dropLast(16), tag: data.suffix(16)),
              let compressed = try? AES.GCM.open(box, using: key, authenticating: Data("SAYIT2".utf8))
        else { throw SyncError.invalidData }
        return try SyncBundle.parse(Self.decompress(compressed))
    }

    static func decompress(_ data: Data) throws -> Data {
        var stream = z_stream()
        guard inflateInit_(&stream, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK
        else { throw SyncError.invalidData }
        defer { inflateEnd(&stream) }
        return try data.withUnsafeBytes { input in
            stream.next_in = UnsafeMutablePointer(mutating: input.bindMemory(to: Bytef.self).baseAddress)
            stream.avail_in = uInt(input.count)
            var result = Data()
            var buffer = [UInt8](repeating: 0, count: 32_768)
            while true {
                let status = buffer.withUnsafeMutableBufferPointer { output in
                    stream.next_out = output.baseAddress
                    stream.avail_out = uInt(output.count)
                    return inflate(&stream, Z_NO_FLUSH)
                }
                guard stream.total_out <= 8_388_608 else { throw SyncError.invalidData }
                result.append(contentsOf: buffer.dropLast(Int(stream.avail_out)))
                if status == Z_STREAM_END && stream.avail_in == 0 { return result }
                guard status == Z_OK else { throw SyncError.invalidData }
                try Task.checkCancellation()
            }
        }
    }
}

struct SyncSlices {
    private(set) var header: SyncHeader?
    private var sid: String?
    private(set) var total = 0
    private var pieces = [Int: Data]()
    var received: Int { pieces.count }

    mutating func accept(_ text: String) throws -> Data? {
        if text.hasPrefix("SAYIT2H:") || text.hasPrefix("SAYIT3H:") {
            let next = try SyncHeader(text)
            guard header?.sid != next.sid else { return nil }
            if next.requiresPin || sid != next.sid || total != next.n { pieces.removeAll() }
            header = next
            sid = next.sid
            total = next.n
            if let last = pieces[total - 1], last.count != next.len - 700 * (total - 1) { pieces.removeAll() }
        } else {
            guard header?.requiresPin != true, let match = text.wholeMatch(of: #/SAYIT2D:([0-9a-fA-F]{8}):([0-9]{1,2})/([0-9]{1,2}):([A-Za-z0-9_-]{1,934})/#),
                  let i = Int(match.2), let n = Int(match.3), i < n, n <= 60,
                  sid == nil || (sid == String(match.1) && n == total),
                  let bytes = decodeURL64(String(match.4)) else { return nil }
            if let previous = pieces[i] {
                if previous != bytes { pieces.removeAll() }
                return nil
            }
            if i < n - 1 {
                guard bytes.count == 700 else { return nil }
            } else if let header, bytes.count != header.len - 700 * i { return nil }
            sid = String(match.1)
            total = n
            pieces[i] = bytes
        }
        guard header != nil, total > 0, received == total else { return nil }
        var data = Data()
        for i in 0..<total { data.append(pieces[i]!) }
        pieces.removeAll()
        return data
    }
}

struct SyncBundle: Decodable {
    struct Term: Decodable {
        let t, s: String
        let w, c: Int
        let wr: Int?
        let r: [String]

        // wr 必須存在，null 表示未入選。
        enum CodingKeys: CodingKey { case t, s, w, c, wr, r }
        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy: CodingKeys.self)
            t = try fields.decode(String.self, forKey: .t)
            s = try fields.decode(String.self, forKey: .s)
            w = try fields.decode(Int.self, forKey: .w)
            c = try fields.decode(Int.self, forKey: .c)
            wr = try fields.decode(Int?.self, forKey: .wr)
            r = try fields.decode([String].self, forKey: .r)
        }
    }

    struct Settings: Codable {
        struct ShortText: Codable {
            let enabled: Bool
            let chars: Int
        }
        var uiLocale, whisperModel, transcriptionLocale, llmProvider, llmModel, promptMode, customPrompt: String?
        var shortText: ShortText?
    }

    let keys: [String: String]
    let settings: Settings?
    let vocab: [Term]?

    static func parse(_ json: Data) throws -> Self {
        do { return try JSONDecoder().decode(Self.self, from: json) }
        catch let error as SyncError { throw error }
        catch { throw SyncError.invalidData }
    }

    init(from decoder: Decoder) throws {
        enum Field: CodingKey { case v, keys, settings, vocab }
        let root = try decoder.container(keyedBy: Field.self)
        guard try root.decode(Int.self, forKey: .v) == 2 else { throw SyncError.unsupportedVersion }
        let raw = try root.nestedContainer(keyedBy: SharedKeychain.Account.self, forKey: .keys)
        var services = [String: String]()
        for provider in EnhancementProvider.allCases {
            if let value = try raw.decodeIfPresent(String.self, forKey: provider.keyAccount) {
                guard (1...512).contains(value.utf8.count), value.utf8.allSatisfy({ (33...126).contains($0) })
                else { throw SyncError.invalidData }
                services[provider.rawValue] = value
            }
        }
        keys = services
        settings = try root.decodeIfPresent(Settings.self, forKey: .settings)
        vocab = root.contains(.vocab) ? try root.decode([Term].self, forKey: .vocab) : nil
        guard keys["groq"] != nil, (settings?.customPrompt?.unicodeScalars.count ?? 0) <= 20_000,
              (settings?.shortText?.chars ?? 1) > 0, (vocab?.count ?? 0) <= 20_000 else { throw SyncError.invalidData }
    }
}
