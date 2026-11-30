#if SAYIT_EXPERIMENT
import CryptoKit
import Foundation
import Security

/// 第三刀第一步：確認接近 64 KB 的同步鑰匙圈項目能從 Mac 帶到 iPhone 主 App 與鍵盤。
/// Mac 端探針寫入 payload（隨機位元組）與 meta（JSON：nonce、大小、SHA-256、寫入時間）；這裡只讀、不寫。
enum SyncProbe {
    static let service = "tw.jackle.sayit.sync"

    static func read(group: String) -> String {
        let payload = item("syncprobe.payload", group: group)
        let meta = item("syncprobe.meta", group: group)
        guard case .success(let data?) = payload else { return "探針 payload：\(describe(payload))" }
        guard case .success(let metaData?) = meta,
              let info = try? JSONSerialization.jsonObject(with: metaData) as? [String: Any] else {
            return "探針 meta：\(describe(meta))；payload \(data.count) bytes"
        }
        let digest = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        let expected = info["sha256"] as? String ?? ""
        return "探針 nonce=\(info["nonce"] ?? "?") 寫入=\(info["writtenAt"] ?? "?") 大小=\(data.count)/\(info["size"] ?? "?") SHA-256 \(digest == expected ? "一致" : "不一致")"
    }

    private static func item(_ account: String, group: String) -> Result<Data?, Error> {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                    kSecAttrService as String: service,
                                    kSecAttrAccount as String: account,
                                    kSecAttrAccessGroup as String: group,
                                    kSecAttrSynchronizable as String: true,
                                    kSecUseDataProtectionKeychain as String: true,
                                    kSecReturnData as String: true]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return .success(nil) }
        if status != errSecSuccess { return .failure(SharedKeychain.Failure(status: status)) }
        return .success(result as? Data)
    }

    private static func describe(_ result: Result<Data?, Error>) -> String {
        switch result {
        case .success(nil): return "沒有（尚未同步或未寫入）"
        case .success(let data?): return "\(data.count) bytes"
        case .failure(let error): return error.localizedDescription
        }
    }
}
#endif
