import Foundation

enum SpeechLanguage: String, CaseIterable {
    case auto, traditionalChinese = "zh-TW", simplifiedChinese = "zh-CN", cantonese = "yue", english = "en", japanese = "ja", korean = "ko"

    var title: String {
        switch self {
        case .auto: return "自動偵測"
        case .traditionalChinese: return "繁體中文"
        case .simplifiedChinese: return "简体中文"
        case .cantonese: return "廣東話"
        case .english: return "英文"
        case .japanese: return "日文"
        case .korean: return "韓文"
        }
    }
}

struct SyncPrompts {
    struct Model: Decodable, Identifiable {
        let id, displayName: String
        let isDefault: Bool
    }

    struct Catalog: Decodable {
        let llm: [String: [Model]]
        let whisper: Set<String>
    }

    let catalog: Catalog
    struct Content: Decodable {
        let autoByUiLocale, byLocale: [String: [String: String]]
        let editByUiLocale: [String: String]
    }
    let content: Content

    init(prompts: Data, models: Data) throws {
        struct Document: Decodable { let content: Content }
        content = try JSONDecoder().decode(Document.self, from: prompts).content
        catalog = try JSONDecoder().decode(Catalog.self, from: models)
    }

    static func load(from bundle: Bundle) throws -> Self {
        guard let prompts = bundle.url(forResource: "prompts", withExtension: "json"),
              let models = bundle.url(forResource: "models", withExtension: "json") else { throw CocoaError(.fileNoSuchFile) }
        return try Self(prompts: Data(contentsOf: prompts), models: Data(contentsOf: models))
    }

    static let bundled = Result { try load(from: .main) }

    /// 修改選取文字的指示。App 目前只有繁中介面，所以用繁中那份；輸出語言由使用者說的指令決定。
    func editPrompt(instruction: String) throws -> String {
        guard let prompt = content.editByUiLocale["zh-TW"] else { throw SyncError.invalidData }
        return "\(prompt)\n\n<instruction>\n\(instruction)\n</instruction>"
    }

    func convert(_ bundle: SyncBundle, previous: SyncContent?, at date: Date) throws -> (content: SyncContent, invalidPair: Bool) {
        let patch = bundle.settings
        var settings = previous?.settings ?? SyncBundle.Settings()
        if let locale = patch?.uiLocale, content.autoByUiLocale[locale] != nil { settings.uiLocale = locale }
        if let locale = patch?.transcriptionLocale, locale == "auto" || content.byLocale[locale] != nil {
            settings.transcriptionLocale = locale
        }
        if let model = patch?.whisperModel, catalog.whisper.contains(model) {
            settings.whisperModel = model
        }
        if let mode = patch?.promptMode, ["minimal", "active", "custom"].contains(mode) { settings.promptMode = mode }
        settings.customPrompt = patch?.customPrompt ?? settings.customPrompt ?? content.byLocale[settings.uiLocale ?? "zh-TW"]?["minimal"]
        settings.shortText = patch?.shortText ?? settings.shortText
        var invalidPair = false
        if let provider = patch?.llmProvider, let model = patch?.llmModel, catalog.llm[provider]?.contains(where: { $0.id == model }) == true {
            settings.llmProvider = provider
            settings.llmModel = model
        } else if patch?.llmProvider != nil || patch?.llmModel != nil { invalidPair = true }

        let locale = settings.transcriptionLocale ?? "auto"
        let effective = locale == "auto" ? settings.uiLocale ?? "zh-TW" : locale
        let mode = settings.promptMode ?? "minimal"
        let prompts = locale == "auto" ? content.autoByUiLocale : content.byLocale
        let prompt = mode == "custom" ? settings.customPrompt : prompts[effective]?[mode]
        guard let prompt else { throw SyncError.invalidData }
        let time = ISO8601DateFormatter().string(from: date)
        let snapshot = IosSnapshot(
            version: 1, whisperPrompt: bundle.vocab.map(Self.whisperPrompt) ?? previous?.snapshot.whisperPrompt ?? "",
            whisperModel: settings.whisperModel ?? "whisper-large-v3",
            language: Self.whisperLanguage(locale),
            transcriptLocale: effective, provider: settings.llmProvider.flatMap(EnhancementProvider.init) ?? .transcriptionOnly,
            model: settings.llmModel ?? "", systemPrompt: prompt, wrapTranscript: mode == "minimal",
            threshold: settings.shortText.flatMap { $0.enabled ? $0.chars : nil } ?? 0, updatedAt: time)
        let terms = bundle.vocab?.map { IosDictionary.Term(term: $0.t, source: $0.s == "manual" ? .manual : .auto) }
        let dictionary = IosDictionary(version: 1, terms: terms ?? previous?.dictionary.terms ?? [], omittedCount: 0, updatedAt: time)
        return (SyncContent(settings: settings, snapshot: snapshot, dictionary: dictionary), invalidPair)
    }

    static func whisperLanguage(_ locale: String) -> String? {
        locale == "auto" ? nil : (locale.hasPrefix("zh-") ? "zh" : locale)
    }

    /// 內建指示的模式；使用者自己寫的回傳 nil。只有精簡整理會替逐字稿加標籤，自訂模式不加。
    func builtInMode(of snapshot: IosSnapshot) -> String? {
        ["minimal", "active"].first { mode in
            snapshot.wrapTranscript == (mode == "minimal") && (Array(content.autoByUiLocale.values) + Array(content.byLocale.values)).contains { $0[mode] == snapshot.systemPrompt }
        }
    }

    static let whisperPrefix = "Important Vocabulary: "

    private static func whisperPrompt(_ vocab: [SyncBundle.Term]) -> String {
        whisperPrompt(ranked: vocab.filter { $0.wr != nil }.sorted { $0.wr! < $1.wr! }.map(\.t))
    }

    /// 由最優先排到最不優先。Whisper 只看尾端，所以最優先的放最後；最多 50 個詞、896 位元組。
    static func whisperPrompt(ranked: [String]) -> String {
        guard !ranked.isEmpty else { return "" }
        var bytes = whisperPrefix.utf8.count
        var terms = [String]()
        for term in ranked {
            let next = bytes + (terms.isEmpty ? 0 : 2) + term.utf8.count
            if next > 896 { continue }
            terms.append(term)
            bytes = next
            if terms.count == 50 { break }
        }
        return whisperPrefix + terms.reversed().joined(separator: ", ")
    }
}

/// 每次匯入只產生一個版本檔，裡面沒有服務金鑰或完整同步包。
struct SyncContent: Codable {
    let settings: SyncBundle.Settings
    let snapshot: IosSnapshot
    let dictionary: IosDictionary
}
