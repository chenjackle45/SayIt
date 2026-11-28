import Foundation
import Security

/// 試作身分與正式同步金鑰隔離；兩個 target 的 Info.plist 展開同一 access group。
struct TrialKeychain {
    enum Account: String {
        case apiKey = "groq-api-key"
        case consent = "groq-consent"
        case sentinel = "shared-sentinel"
    }

    struct Failure: LocalizedError {
        let status: OSStatus
        var errorDescription: String? { "Keychain OSStatus=\(status)" }
    }

    static let sentinelValue = "SayIt iOS trial sentinel v1"
    private let group = Bundle.main.object(forInfoDictionaryKey: "SayItKeychainAccessGroup") as! String

    private func query(_ account: Account) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "com.sayit.ios.trial",
         kSecAttrAccount as String: account.rawValue,
         kSecAttrAccessGroup as String: group]
    }

    func read(_ account: Account) throws -> String? {
        var attributes = query(account)
        attributes[kSecReturnData as String] = true
        attributes[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(attributes as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw Failure(status: status) }
        return String(data: result as! Data, encoding: .utf8)
    }

    func write(_ value: String, for account: Account) throws {
        let attributes: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
        ]
        var status = SecItemUpdate(query(account) as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query(account).merging(attributes) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw Failure(status: status) }
    }

    func delete(_ account: Account) throws {
        let status = SecItemDelete(query(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw Failure(status: status) }
    }
}
