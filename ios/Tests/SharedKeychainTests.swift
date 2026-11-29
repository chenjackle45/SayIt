import XCTest
import Security

final class SharedKeychainTests: XCTestCase {
    private let group = "G9J8D2T6DV.tw.jackle.sayit.shared"

    func testAPIKeyQueryMatchesMacContractExactly() {
        let expected: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrAccessGroup as String: group,
            kSecAttrService as String: "tw.jackle.sayit.apikey",
            kSecAttrAccount as String: "groq",
            kSecAttrSynchronizable as String: true,
            kSecUseDataProtectionKeychain as String: true,
        ]
        XCTAssertEqual(SharedKeychain.query(.apiKey, group: group) as NSDictionary, expected as NSDictionary)
        let otherGroup = "PREFIX.tw.jackle.sayit.shared"
        XCTAssertEqual(SharedKeychain.query(.apiKey, group: otherGroup)[kSecAttrAccessGroup as String] as? String, otherGroup)
    }

    func testAPIKeyWriteAttributesUseAfterFirstUnlock() {
        let expected: [String: Any] = [
            kSecValueData as String: Data("測試金鑰".utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlock,
        ]
        XCTAssertEqual(SharedKeychain.valueAttributes("測試金鑰", for: .apiKey) as NSDictionary, expected as NSDictionary)
    }

    func testLocalFlagsUseSeparateServiceAndNeverSynchronize() {
        let accounts: [(SharedKeychain.Account, String)] = [
            (.consent, "groq-consent"), (.sentinel, "shared-sentinel"),
            (.fullAccessLastConfirmed, "full-access-last-confirmed"),
        ]
        for (account, name) in accounts {
            let expected: [String: Any] = [
                kSecClass as String: kSecClassGenericPassword,
                kSecAttrAccessGroup as String: group,
                kSecAttrService as String: "tw.jackle.sayit.local",
                kSecAttrAccount as String: name,
                kSecAttrSynchronizable as String: false,
                kSecUseDataProtectionKeychain as String: true,
            ]
            XCTAssertEqual(SharedKeychain.query(account, group: group) as NSDictionary, expected as NSDictionary)
            XCTAssertEqual(SharedKeychain.valueAttributes("local", for: account) as NSDictionary, [
                kSecValueData as String: Data("local".utf8),
                kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            ] as NSDictionary)
        }
    }

    func testReadSuccessPreservesValueIncludingEmptyString() throws {
        for value in ["fixture-key", "測試", ""] {
            XCTAssertEqual(try SharedKeychain.readValue(status: errSecSuccess, result: Data(value.utf8) as CFData), value)
        }
    }

    func testOnlyItemNotFoundMeansAbsent() throws {
        XCTAssertNil(try SharedKeychain.readValue(status: errSecItemNotFound, result: nil))
        for status in [errSecInteractionNotAllowed, errSecMissingEntitlement, errSecAuthFailed, errSecNotAvailable] {
            XCTAssertThrowsError(try SharedKeychain.readValue(status: status, result: nil)) {
                XCTAssertEqual(($0 as? SharedKeychain.Failure)?.status, status)
                XCTAssertEqual($0.localizedDescription, "Keychain OSStatus=\(status)")
            }
        }
    }

    func testUndecodableSuccessIsFailureInsteadOfAbsence() {
        for result: CFTypeRef? in [nil, "不是 Data" as CFString, Data([0xff]) as CFData] {
            XCTAssertThrowsError(try SharedKeychain.readValue(status: errSecSuccess, result: result)) {
                XCTAssertEqual(($0 as? SharedKeychain.Failure)?.status, errSecDecode)
                XCTAssertEqual($0.localizedDescription, "Keychain OSStatus=\(errSecDecode)")
            }
        }
    }

    func testFullAccessConfirmationOnlyWritesAnOpenedTimestamp() {
        let date = Date(timeIntervalSince1970: 1_800_000_000)
        var writes: [(String, SharedKeychain.Account)] = []
        let write = { writes.append(($0, $1)) }
        SharedKeychain.confirmFullAccess(hasFullAccess: false, at: date, write: write)
        XCTAssertTrue(writes.isEmpty)
        SharedKeychain.confirmFullAccess(hasFullAccess: true, at: date, write: write)
        XCTAssertEqual(writes.count, 1)
        XCTAssertEqual(writes.first?.1, .fullAccessLastConfirmed)
        XCTAssertEqual(writes.first.flatMap { ISO8601DateFormatter().date(from: $0.0) }, date)
        // 關閉後不寫「未開」，也不清掉上次已開的紀錄。
        SharedKeychain.confirmFullAccess(hasFullAccess: false, at: date.addingTimeInterval(60), write: write)
        XCTAssertEqual(writes.count, 1)
    }

    func testFullAccessConfirmationWriteFailureDoesNotEscape() {
        var attempted = false
        SharedKeychain.confirmFullAccess(hasFullAccess: true, at: Date()) { _, _ in
            attempted = true
            throw SharedKeychain.Failure(status: errSecInteractionNotAllowed)
        }
        XCTAssertTrue(attempted)
    }
}
