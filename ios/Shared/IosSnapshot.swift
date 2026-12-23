import Foundation

enum EnhancementProvider: String, Codable, CaseIterable {
    case groq, openai, anthropic, gemini
    case transcriptionOnly = ""
    static let allCases: [Self] = [.groq, .openai, .anthropic, .gemini]

    var displayName: String {
        switch self {
        case .transcriptionOnly: return "只轉錄"
        case .groq: return "Groq"
        case .openai: return "OpenAI"
        case .anthropic: return "Anthropic"
        case .gemini: return "Google Gemini"
        }
    }

    func keyHint(in statuses: [Self: String]) -> String? {
        statuses[self] == "已設定" ? nil : "先設定金鑰"
    }

    var keyAccount: SharedKeychain.Account {
        get throws {
            guard let account = SharedKeychain.Account(rawValue: rawValue) else {
                throw GroqTranscription.Failure(message: "只轉錄沒有整理金鑰")
            }
            return account
        }
    }
}

struct IosSnapshot: Codable, Equatable {
    let version: Int
    var whisperPrompt: String
    let whisperModel: String
    var language: String?
    var transcriptLocale: String
    var provider: EnhancementProvider
    var model: String
    var systemPrompt: String
    var wrapTranscript: Bool
    var threshold: Int
    let updatedAt: String
}

struct IosDictionary: Codable, Equatable {
    struct Term: Codable, Equatable {
        enum Source: String, Codable { case manual, auto }
        let term: String
        let source: Source
    }
    let version: Int
    let terms: [Term]
    let omittedCount: Int
    let updatedAt: String
}

enum IosSyncedSettings {
    static func snapshot(read: (SharedKeychain.Account) throws -> String?) throws -> IosSnapshot? {
        guard let json = try read(.snapshot) else { return nil }
        let value = try JSONDecoder().decode(IosSnapshot.self, from: Data(json.utf8))
        guard value.version == 1 else { throw GroqTranscription.Failure(message: "不支援的 Mac 設定版本") }
        return value
    }

    static func dictionary(read: (SharedKeychain.Account) throws -> String?) throws -> IosDictionary? {
        guard let json = try read(.dictionary) else { return nil }
        let value = try JSONDecoder().decode(IosDictionary.self, from: Data(json.utf8))
        guard value.version == 1 else { throw GroqTranscription.Failure(message: "不支援的 Mac 詞庫版本") }
        return value
    }

    /// 整理同意每家服務各記一筆，以逗號分隔（例：`openai,declined:groq`）；舊版單筆格式照讀。
    /// 回傳 true／false＝同意／拒絕過，nil＝還沒問過。
    static func hasAgreed(provider: EnhancementProvider, value: String?) -> Bool? {
        guard provider != .transcriptionOnly else { return nil }
        let entries = (value ?? "").components(separatedBy: ",")
        // 同一家同時有兩種答案時拒絕優先，不送出文字。
        if entries.contains("declined:\(provider.rawValue)") { return false }
        if entries.contains(provider.rawValue) || entries.contains("v2:\(provider.rawValue)") { return true }
        return nil
    }

    /// 能不能把選取的字交給這家服務，記在同一筆（`edit:openai`／`noedit:openai`）；nil＝還沒問過。
    static func hasAgreedToEdit(provider: EnhancementProvider, value: String?) -> Bool? {
        let entries = (value ?? "").components(separatedBy: ",")
        if entries.contains("noedit:\(provider.rawValue)") { return false }
        return entries.contains("edit:\(provider.rawValue)") ? true : nil
    }

    static func recordingEditConsent(_ value: String?, provider: EnhancementProvider, agreed: Bool) -> String {
        let others = (value ?? "").components(separatedBy: ",").filter {
            !$0.isEmpty && $0 != "edit:\(provider.rawValue)" && $0 != "noedit:\(provider.rawValue)"
        }
        return (others + [agreed ? "edit:\(provider.rawValue)" : "noedit:\(provider.rawValue)"]).joined(separator: ",")
    }

    static func needsEnhancementConsent(provider: EnhancementProvider, value: String?) -> Bool {
        provider != .transcriptionOnly && hasAgreed(provider: provider, value: value) == nil
    }

    /// 更新一家服務的答案，保留其他家。
    static func recordingConsent(_ value: String?, provider: EnhancementProvider, agreed: Bool) -> String {
        guard provider != .transcriptionOnly else { return value ?? "" }
        let others = (value ?? "").components(separatedBy: ",").filter {
            !$0.isEmpty && $0 != provider.rawValue && $0 != "v2:\(provider.rawValue)" && $0 != "declined:\(provider.rawValue)"
        }
        return (others + [agreed ? "v2:\(provider.rawValue)" : "declined:\(provider.rawValue)"]).joined(separator: ",")
    }
}
