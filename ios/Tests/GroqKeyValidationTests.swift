import Foundation
import XCTest

final class GroqKeyValidationTests: XCTestCase {
    func testValidKeyRequestAndWrite() async throws {
        var stored: String?
        try await GroqKeyValidation.save(" key \n", write: { stored = $0 }, send: { request in
            XCTAssertEqual(request.url?.absoluteString, "https://api.groq.com/openai/v1/models")
            XCTAssertEqual(request.httpMethod, "GET")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer key")
            XCTAssertNil(request.httpBody)
            XCTAssertEqual(request.timeoutInterval, 15)
            return (Data(), 200)
        })
        XCTAssertEqual(stored, "key")
    }
    func testRejectedKeyAndTransientFailureNeverWrite() async {
        for status in [401, 429, 500] {
            var writes = 0
            do {
                try await GroqKeyValidation.save("key", write: { _ in writes += 1 }, send: { _ in (Data(), status) })
                XCTFail("不可儲存失敗的驗證")
            } catch {
                XCTAssertEqual(error.localizedDescription, status == 401 ? "這把金鑰無效（Groq 回 401），請再檢查一次" : "金鑰尚未驗證（HTTP \(status)），請稍後重試")
            }
            XCTAssertEqual(writes, 0)
        }
    }
    func testNetworkAndKeychainFailurePropagate() async {
        do {
            try await GroqKeyValidation.save("key", write: { _ in XCTFail("離線不可寫入") }, send: { _ in throw URLError(.notConnectedToInternet) })
            XCTFail("應回報離線")
        } catch { XCTAssertEqual((error as NSError).code, NSURLErrorNotConnectedToInternet) }
        do {
            try await GroqKeyValidation.save("key", write: { _ in throw SharedKeychain.Failure(status: -1) }, send: { _ in (Data(), 200) })
            XCTFail("應回報鑰匙圈失敗")
        } catch { XCTAssertEqual(error.localizedDescription, "Keychain OSStatus=-1") }
    }
}
