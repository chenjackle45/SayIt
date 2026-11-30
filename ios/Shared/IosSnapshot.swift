import Foundation

enum EnhancementProvider: String, Codable, CaseIterable {
    case groq, openai, anthropic, gemini

    var displayName: String {
        switch self {
        case .groq: return "Groq"
        case .openai: return "OpenAI"
        case .anthropic: return "Anthropic"
        case .gemini: return "Google Gemini"
        }
    }

    var keyAccount: SharedKeychain.Account {
        switch self {
        case .groq: return .apiKey
        case .openai: return .openai
        case .anthropic: return .anthropic
        case .gemini: return .gemini
        }
    }
}

struct IosSnapshot: Codable, Equatable {
    let version: Int
    let whisperPrompt: String
    let whisperModel: String
    let language: String?
    let transcriptLocale: String
    let provider: EnhancementProvider
    let model: String
    let systemPrompt: String
    let wrapTranscript: Bool
    let threshold: Int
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

    static func needsEnhancementConsent(provider: EnhancementProvider, value: String?) -> Bool {
        value != provider.rawValue && value != "declined:\(provider.rawValue)"
    }
}
