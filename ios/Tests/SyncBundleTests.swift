import Foundation
import XCTest
import zlib

func syncFixture(_ name: String) throws -> Data {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    return try Data(contentsOf: root.appendingPathComponent("tests/fixtures/\(name).json"))
}

struct SyncVector: Decodable {
    let header, json, sid: String
    let slices: [String]
    let len: Int

    static func load(_ name: String = "vector-1") throws -> Self {
        try JSONDecoder().decode(Self.self, from: syncFixture("sync-v2/" + name))
    }

    func head(_ changes: [String: Any] = [:]) throws -> String {
        let encoded = String(header.dropFirst(8))
        let decoded = Data(base64Encoded: encoded + String(repeating: "=", count: (4 - encoded.count % 4) % 4))!
        let fields = try JSONSerialization.jsonObject(with: decoded) as! [String: Any]
        return "SAYIT2H:" + (try JSONSerialization.data(withJSONObject: fields.merging(changes) { _, b in b })).url64
    }

    func cipher() throws -> Data {
        var slices = SyncSlices()
        _ = try slices.accept(header)
        return try XCTUnwrap(self.slices.compactMap { try slices.accept($0) }.first)
    }
}

extension Data {
    var url64: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

final class SyncBundleTests: XCTestCase {
    func testHeaders() throws {
        let v = try SyncVector.load()
        for changes in [["n": -1], ["n": 61, "len": 42001], ["n": 0], ["n": 2], ["len": 0],
                        ["len": 1048577, "n": 0, "lan": ["host": "10.0.0.2", "port": 1024]],
                        ["sid": "abcdefg0"], ["sid": "abcdef0"], ["sid": "123456789"], ["k": "AA"],
                        ["nonce": "AA"], ["nonce": String(repeating: "A", count: 18)],
                        ["k": String(repeating: "A", count: 43) + "="]] as [[String: Any]] {
            let text = try v.head(changes)
            XCTAssertThrowsError(try SyncHeader(text))
        }
        XCTAssertThrowsError(try SyncHeader("SAYIT1H:" + v.header.dropFirst(8)))
        for host in ["127.0.0.1", "172.15.0.1", "172.32.0.1", "192.169.1.1", "10.01.0.1", "10.0.0.256", "10.1", "localhost", "::1"] {
            XCTAssertThrowsError(try SyncHeader(v.head(["lan": ["host": host, "port": 1234]])))
        }
        for port in [1023, 65536] {
            XCTAssertThrowsError(try SyncHeader(v.head(["lan": ["host": "10.0.0.1", "port": port]])))
        }
        for host in ["10.0.0.1", "172.16.0.1", "172.31.0.1", "192.168.1.1"] {
            let h = try SyncHeader(v.head(["lan": ["host": host, "port": 65535], "n": 0, "len": 1048576]))
            XCTAssertEqual(h.lan?.host, host)
        }
        var slices = SyncSlices()
        XCTAssertNil(try slices.accept(v.head(["n": 0, "lan": ["host": "10.1.2.3", "port": 1024]])))
        XCTAssertNil(try slices.accept(v.header))
        XCTAssertEqual(slices.total, 0)
        XCTAssertThrowsError(try SyncHeader(v.head(["len": v.len + 1])).open(v.cipher()))
        XCTAssertEqual(try SyncHeader(v.head(["n": 60, "len": 42000])).n, 60)
    }

    func testDesktopVectors() throws {
        for name in ["vector-1", "vector-multi"] {
            let v = try SyncVector.load(name)
            var qr = SyncSlices()
            for slice in v.slices.reversed() {
                XCTAssertNil(try qr.accept(slice))
                XCTAssertNil(try qr.accept(slice))
            }
            let cipher = try XCTUnwrap(qr.accept(v.header))
            let h = try XCTUnwrap(qr.header)
            let bundle = try h.open(cipher)
            let expected = try SyncBundle.parse(Data(v.json.utf8))
            XCTAssertEqual(bundle.keys, expected.keys)
            XCTAssertEqual(bundle.vocab?.map(\.t), expected.vocab?.map(\.t))
            XCTAssertEqual(bundle.settings?.customPrompt, expected.settings?.customPrompt)
            XCTAssertThrowsError(try h.open(cipher.dropLast()))
            var bad = cipher
            bad[0] ^= 1
            XCTAssertThrowsError(try h.open(bad))
            XCTAssertThrowsError(try SyncHeader(v.head(["len": 1])).open(Data([1])))
        }
    }

    func testBadSlicesAndRotation() throws {
        let v = try SyncVector.load("vector-multi"), b = try SyncVector.load()
        var qr = SyncSlices()
        let first = v.slices[0]
        let prefix = "SAYIT2D:\(v.sid):"
        for invalid in ["0/5:AA", "5/5:AA", "60/61:AA", "0/1:" + Data(count: 701).url64, "0/1:++"] {
            XCTAssertNil(try qr.accept(prefix + invalid))
            XCTAssertEqual(qr.received, 0)
        }
        _ = try qr.accept(prefix + "4/5:AA")
        _ = try qr.accept(v.header)
        XCTAssertEqual(qr.received, 0)
        _ = try qr.accept(first)
        _ = try qr.accept(v.header)
        _ = try qr.accept(b.slices[0])
        _ = try qr.accept(prefix + "4/5:AA")
        _ = try qr.accept(prefix + "1/2:AA")
        XCTAssertEqual(qr.received, 1)
        _ = try qr.accept(prefix + "0/5:" + Data(count: 700).url64)
        XCTAssertEqual(qr.received, 0)
        for part in v.slices.dropFirst() { XCTAssertNil(try qr.accept(part)) }
        _ = try qr.accept(b.header)
        XCTAssertEqual(qr.received, 0)
        XCTAssertEqual(try qr.accept(b.slices[0]), try b.cipher())
    }

    private func compressData(_ count: Int) -> Data {
        let bytes = [UInt8](repeating: 1, count: count)
        var length = compressBound(uLong(count))
        var output = [UInt8](repeating: 0, count: Int(length))
        XCTAssertEqual(compress(&output, &length, bytes, uLong(count)), Z_OK)
        return Data(output.prefix(Int(length)))
    }

    func testZlibLimitsAndStreamEnd() throws {
        var compressed = compressData(8_388_608)
        XCTAssertEqual(try SyncHeader.decompress(compressed).count, 8_388_608)
        XCTAssertThrowsError(try SyncHeader.decompress(compressData(8_388_609)))
        XCTAssertThrowsError(try SyncHeader.decompress(compressed.dropLast()))
        XCTAssertThrowsError(try SyncHeader.decompress(compressed + Data([0])))
        compressed[compressed.count - 1] ^= 1
        XCTAssertThrowsError(try SyncHeader.decompress(compressed))
    }

    func testCancelledInflateStopsBeforeNextChunk() async throws {
        let compressed = compressData(65_536)
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try SyncHeader.decompress(compressed)
        }
        do { _ = try await task.value; XCTFail() }
        catch { XCTAssertTrue(error is CancellationError) }
    }

    func testValidation() throws {
        func json(_ changes: [String: Any]) throws -> SyncBundle {
            let base: [String: Any] = ["v": 2, "keys": ["groq": "k", "unknown": 1]]
            return try SyncBundle.parse(JSONSerialization.data(withJSONObject: base.merging(changes) { _, b in b }))
        }
        XCTAssertEqual(try json(["unknown": true]).keys, ["groq": "k"])
        XCTAssertThrowsError(try json(["v": 1])) { XCTAssertEqual($0 as? SyncError, .unsupportedVersion) }
        for key in ["", "a b", "a\n", "嗨", String(repeating: "a", count: 513)] {
            XCTAssertThrowsError(try json(["keys": ["groq": key]]))
        }
        XCTAssertThrowsError(try json(["keys": ["openai": "k"]]))
        XCTAssertThrowsError(try json(["vocab": NSNull()])) { XCTAssertEqual($0 as? SyncError, .invalidData) }
        let term: [String: Any] = ["t": "t", "s": "ai", "w": 0, "c": 0, "wr": NSNull(), "r": []]
        for field in term.keys { XCTAssertThrowsError(try json(["vocab": [term.filter { $0.key != field }]])) }
        XCTAssertThrowsError(try json(["vocab": Array(repeating: term, count: 20001)]))
        let prompt = String(repeating: "🇹🇼", count: 10000)
        XCTAssertNotNil(try json(["settings": ["customPrompt": prompt]]))
        XCTAssertThrowsError(try json(["settings": ["customPrompt": prompt + "a"]]))
        XCTAssertThrowsError(try json(["settings": ["shortText": ["enabled": true, "chars": 0]]]))
    }
}
