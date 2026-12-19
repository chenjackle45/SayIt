import Foundation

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
            version: 1, whisperPrompt: bundle.vocab.map(Self.whisper) ?? previous?.snapshot.whisperPrompt ?? "",
            whisperModel: settings.whisperModel ?? "whisper-large-v3",
            language: locale == "auto" ? nil : (locale.hasPrefix("zh-") ? "zh" : locale),
            transcriptLocale: effective, provider: settings.llmProvider.flatMap(EnhancementProvider.init) ?? .transcriptionOnly,
            model: settings.llmModel ?? "", systemPrompt: prompt, wrapTranscript: mode == "minimal",
            threshold: settings.shortText.flatMap { $0.enabled ? $0.chars : nil } ?? 0, updatedAt: time)
        let terms = bundle.vocab?.map { IosDictionary.Term(term: $0.t, source: $0.s == "manual" ? .manual : .auto) }
        let dictionary = IosDictionary(version: 1, terms: terms ?? previous?.dictionary.terms ?? [], omittedCount: 0, updatedAt: time)
        return (SyncContent(settings: settings, snapshot: snapshot, dictionary: dictionary), invalidPair)
    }

    private static func whisper(_ vocab: [SyncBundle.Term]) -> String {
        let ranked = vocab.filter { $0.wr != nil }.sorted { $0.wr! < $1.wr! }
        guard !ranked.isEmpty else { return "" }
        let prefix = "Important Vocabulary: "
        var bytes = prefix.utf8.count
        var terms = [String]()
        for term in ranked {
            let next = bytes + (terms.isEmpty ? 0 : 2) + term.t.utf8.count
            if next > 896 { continue }
            terms.append(term.t)
            bytes = next
            if terms.count == 50 { break }
        }
        return prefix + terms.reversed().joined(separator: ", ")
    }
}

/// 每次匯入只產生一個版本檔，裡面沒有服務金鑰或完整同步包。
struct SyncContent: Codable {
    let settings: SyncBundle.Settings
    let snapshot: IosSnapshot
    let dictionary: IosDictionary
}
