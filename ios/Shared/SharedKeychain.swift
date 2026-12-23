import Foundation
import Security

/// 兩個 target 共用群組；API 金鑰同步，本機同意與確認紀錄不同步。
struct SharedKeychain {
    enum Account: String, CodingKey {
        case apiKey = "groq"
        case openai, anthropic, gemini
        case snapshot = "iosSnapshot.v1"
        case dictionary = "iosDictionary.v1"
        case scan = "scan.v2"
        case enhanceConsent
        case consent = "groq-consent"
        case sentinel = "shared-sentinel"
        case fullAccessLastConfirmed = "full-access-last-confirmed"

        var synchronizes: Bool {
            switch self {
            case .apiKey, .openai, .anthropic, .gemini, .snapshot, .dictionary: return true
            default: return false
            }
        }

        var service: String {
            switch self {
            case .snapshot, .dictionary: return "tw.jackle.sayit.sync"
            default: return synchronizes ? "tw.jackle.sayit.apikey" : "tw.jackle.sayit.local"
            }
        }
    }

    struct Failure: LocalizedError {
        let status: OSStatus
        var errorDescription: String? { "Keychain OSStatus=\(status)" }
    }

    static let sentinelValue = "SayIt iOS trial sentinel v1"
    private var group: String { Bundle.main.object(forInfoDictionaryKey: "SayItKeychainAccessGroup") as! String }

    static func query(_ account: Account, group: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: account.service,
         kSecAttrAccount as String: account.rawValue,
         kSecAttrAccessGroup as String: group,
         kSecAttrSynchronizable as String: account.synchronizes,
         kSecUseDataProtectionKeychain as String: true]
    }

    static func valueAttributes(_ value: String, for account: Account) -> [String: Any] {
        [kSecValueData as String: Data(value.utf8),
         kSecAttrAccessible as String: account.synchronizes
            ? kSecAttrAccessibleAfterFirstUnlock : kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
    }

    static func readValue(status: OSStatus, result: CFTypeRef?) throws -> String? {
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else { throw Failure(status: status) }
        guard let data = result as? Data, let value = String(data: data, encoding: .utf8) else {
            throw Failure(status: errSecDecode)
        }
        return value
    }

    static func confirmFullAccess(hasFullAccess: Bool, at date: Date, write: (String, Account) throws -> Void) {
        guard hasFullAccess else { return }
        try? write(ISO8601DateFormatter().string(from: date), .fullAccessLastConfirmed)
    }

    func read(_ account: Account) throws -> String? {
        var attributes = Self.query(account, group: group)
        attributes[kSecReturnData as String] = true
        attributes[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(attributes as CFDictionary, &result)
        return try Self.readValue(status: status, result: result)
    }

    func write(_ value: String, for account: Account) throws {
        let query = Self.query(account, group: group)
        let attributes = Self.valueAttributes(value, for: account)
        var status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(attributes) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw Failure(status: status) }
    }

    func delete(_ account: Account) throws {
        let status = SecItemDelete(Self.query(account, group: group) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw Failure(status: status) }
    }
}
