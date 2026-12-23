import Foundation
import XCTest

final class GroqKeyValidationTests: XCTestCase {
    func testValidKeyRequestAndWrite() async {
        for status in [200, 204, 299, 429] {
            var stored: [String] = []
            var sends = 0
            let result = await GroqKeyValidation.save(" key \n", write: { XCTAssertTrue(Thread.isMainThread); stored.append($0) }, send: { request in
                sends += 1
                XCTAssertEqual(request.url?.absoluteString, "https://api.groq.com/openai/v1/models")
                XCTAssertEqual(request.httpMethod, "GET")
                XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer key")
                XCTAssertNil(request.httpBody)
                XCTAssertEqual(request.timeoutInterval, 15)
                return (Data(), status)
            })
            XCTAssertEqual(stored, ["key"])
            XCTAssertEqual(sends, 1)
            XCTAssertEqual(result, status == 429 ? .savedUnverified : .verifiedSaved)
        }
        XCTAssertEqual(GroqKeyValidation.rateLimitedMessage, "金鑰已儲存。Groq 目前限制請求，請稍後再試。")
    }
    func testRejectedKeyAndTransientFailureNeverWrite() async {
        for status in [199, 300, 401, 500] {
            var writes = 0
            var sends = 0
            let result = await GroqKeyValidation.save("key", write: { _ in writes += 1 }, send: { _ in sends += 1; return (Data(), status) })
            XCTAssertEqual(result, .failed(status == 401 ? "Groq 說這把金鑰不能用。請確認貼的是 gsk_ 開頭的完整一串，或在 Groq 重建一把。" : "金鑰尚未驗證（HTTP \(status)），請稍後重試"))
            XCTAssertEqual(writes, 0)
            XCTAssertEqual(sends, 1)
        }
    }
    private let blocked = "Groq 拒絕了這次連線（HTTP 403）。金鑰本身可能沒問題，請關掉 VPN 或換一個網路再試。"

    func testForbiddenExplainsConnectionAndNeverWrites() async {
        let long = String(repeating: "長", count: 201)
        let cases: [(String, String)] = [
            (#"{"error":{"message":" Access denied. Check your network settings. "}}"#, "\nGroq 的說明：Access denied. Check your network settings."),
            (#"{"error":{"message":"\#(long)"}}"#, "\nGroq 的說明：" + long.dropLast() + "…"),
            ("", ""), ("<html>blocked</html>", ""), ("[]", ""), (#"{"error":"no"}"#, ""), (#"{"error":{}}"#, ""),
            (#"{"error":{"message":403}}"#, ""), (#"{"error":{"message":"  "}}"#, ""),
        ]
        for (body, detail) in cases {
            let result = await GroqKeyValidation.save("key", write: { _ in XCTFail("403 不可寫入") }, send: { _ in (Data(body.utf8), 403) })
            XCTAssertEqual(result, .failed(blocked + detail), body)
        }
    }

    /// 已經收到 403，讀內容時斷線：仍要說是被拒絕，不能說成連不上。其他狀態照舊當成斷線。
    func testDisconnectAfterForbiddenHeadersStillReportsForbidden() async {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [DroppedConnection.self]
        let offline = "連不上 Groq，請檢查網路後再試。"
        // 9000 個位元組後才斷線：回應沒收完就不能存金鑰
        for (status, size, expected) in [(403, 15, blocked), (200, 15, offline), (200, 9000, offline), (429, 9000, offline)] {
            DroppedConnection.status = status
            DroppedConnection.size = size
            let result = await GroqKeyValidation.save("key", write: { _ in XCTFail("斷線不可寫入") },
                                                      send: { try await GroqKeyValidation.send($0, configuration: configuration) })
            XCTAssertEqual(result, .failed(expected), "HTTP \(status)，\(size) 個位元組後斷線")
        }
    }

    func testNetworkAndKeychainFailurePropagate() async {
        var sends = 0
        let offline = await GroqKeyValidation.save("key", write: { _ in XCTFail("離線不可寫入") }, send: { _ in sends += 1; throw URLError(.notConnectedToInternet) })
        XCTAssertEqual(sends, 1)
        XCTAssertEqual(offline, .failed("連不上 Groq，請檢查網路後再試。"))
        for status in [200, 429] {
            var writes = 0
            let result = await GroqKeyValidation.save("key", write: { _ in writes += 1; throw SharedKeychain.Failure(status: -1) }, send: { _ in (Data(), status) })
            XCTAssertEqual(result, .failed("Keychain OSStatus=-1"))
            XCTAssertEqual(writes, 1)
        }
    }
}

/// 不連網：送出狀態碼和半截內容後斷線。
private final class DroppedConnection: URLProtocol {
    nonisolated(unsafe) static var status = 0
    nonisolated(unsafe) static var size = 0
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: Self.status, httpVersion: "HTTP/1.1", headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(repeating: UInt8(ascii: "x"), count: Self.size))
        // 隔一下才斷線：馬上斷的話，只讀前面一段就存金鑰的寫法不會被抓到
        Thread.sleep(forTimeInterval: 0.3)
        client?.urlProtocol(self, didFailWithError: URLError(.networkConnectionLost))
    }
    override func stopLoading() {}
}
