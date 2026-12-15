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
