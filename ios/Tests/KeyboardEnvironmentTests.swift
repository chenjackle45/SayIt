import XCTest

final class KeyboardEnvironmentTests: XCTestCase {
    func testAllSixteenCombinationsReturnOnlyFirstIssue() {
        // 位元代表依序已通過完整取用、金鑰、麥克風、網路；預期表獨立列出。
        let expected: [KeyboardEnvironmentIssue?] = [
            .fullAccessRequired, .keyMissing, .fullAccessRequired, .microphoneDenied,
            .fullAccessRequired, .keyMissing, .fullAccessRequired, .offline,
            .fullAccessRequired, .keyMissing, .fullAccessRequired, .microphoneDenied,
            .fullAccessRequired, .keyMissing, .fullAccessRequired, nil,
        ]
        for mask in 0..<16 {
            XCTAssertEqual(KeyboardEnvironmentIssue.first(hasFullAccess: mask & 1 != 0,
                key: .success(mask & 2 != 0 ? "fixture" : nil),
                microphoneDenied: mask & 4 == 0, isOnline: mask & 8 != 0), expected[mask], "mask=\(mask)")
        }
    }

    func testRestoringEachRequirementRevealsNextIssue() {
        let stages: [(Bool, String?, Bool, Bool, KeyboardEnvironmentIssue?)] = [
            (false, nil, true, false, .fullAccessRequired),
            (true, nil, true, false, .keyMissing),
            (true, "fixture", true, false, .microphoneDenied),
            (true, "fixture", false, false, .offline),
            (true, "fixture", false, true, nil),
        ]
        for (access, key, denied, online, expected) in stages {
            XCTAssertEqual(KeyboardEnvironmentIssue.first(hasFullAccess: access, key: .success(key),
                microphoneDenied: denied, isOnline: online), expected)
        }
    }

    func testReadFailureIsDistinctFromMissingAndRespectsPriority() {
        let error = SharedKeychain.Failure(status: -34018)
        XCTAssertEqual(KeyboardEnvironmentIssue.first(hasFullAccess: false, key: .failure(error),
            microphoneDenied: true, isOnline: false), .fullAccessRequired)
        XCTAssertEqual(KeyboardEnvironmentIssue.first(hasFullAccess: true, key: .failure(error),
            microphoneDenied: true, isOnline: false), .keyReadFailed("Keychain OSStatus=-34018"))
        // 鑰匙圈有值（包括既有契約允許的空字串）與確定沒有分開。
        XCTAssertNil(KeyboardEnvironmentIssue.first(hasFullAccess: true, key: .success(""),
            microphoneDenied: false, isOnline: true))
    }

    func testIssueMessagesPreserveReasonAndNextStep() {
        let messages: [(KeyboardEnvironmentIssue, String)] = [
            (.fullAccessRequired, "語音需要開啟「完整取用」；本機按鍵仍可使用"),
            (.keyMissing, "未設定 Groq 金鑰，請在 SayIt App 儲存金鑰"),
            (.keyReadFailed("Keychain OSStatus=-25308"), "無法讀取 Groq 金鑰：Keychain OSStatus=-25308"),
            (.microphoneDenied, "麥克風權限被拒絕，請確認麥克風權限"),
            (.offline, "目前離線，請連上網路後重新錄音"),
        ]
        for (issue, message) in messages { XCTAssertEqual(issue.message, message) }
    }
}
