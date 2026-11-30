import Foundation

enum KeyboardEnvironmentIssue: Equatable {
    case fullAccessRequired, keyMissing, keyReadFailed(String), microphoneDenied, offline

    var message: String {
        switch self {
        case .fullAccessRequired: return "語音需要開啟「完整取用」；本機按鍵仍可使用"
        case .keyMissing: return "未設定 Groq 金鑰，請在 SayIt App 儲存金鑰"
        case .keyReadFailed(let reason): return "無法讀取 Groq 金鑰：\(reason)"
        case .microphoneDenied: return "麥克風權限被拒絕，請確認麥克風權限"
        case .offline: return "目前離線，請連上網路後重新錄音"
        }
    }

    static func first(hasFullAccess: Bool, key: Result<String?, Error>,
                      microphoneDenied: Bool, isOnline: Bool) -> Self? {
        guard hasFullAccess else { return .fullAccessRequired }
        switch key {
        case .success(nil): return .keyMissing
        case .failure(let error): return .keyReadFailed(error.localizedDescription)
        case .success: break
        }
        if microphoneDenied { return .microphoneDenied }
        if !isOnline { return .offline }
        return nil
    }
}
