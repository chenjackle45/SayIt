import Foundation

enum SyncSource: Equatable {
    case iCloud
    case scan(UUID)

    /// 修改指令的錄音在編號後面加記號；放在別處會認不出來源。
    func pcmName(_ id: UUID, isEdit: Bool = false) -> String {
        let name = isEdit ? "\(id)\(RecordingSession.editSuffix)" : "\(id)"
        switch self {
        case .iCloud: return "\(name).c.pcm"
        case .scan(let version): return "\(name).s.\(version).pcm"
        }
    }

    static func recorded(in file: URL) -> Self? {
        let parts = file.lastPathComponent.components(separatedBy: ".")
        if parts.count == 3, parts[1] == "c" { return .iCloud }
        if parts.count == 4, parts[1] == "s", let version = UUID(uuidString: parts[2]) { return .scan(version) }
        return nil
    }

    func needsConfirmation(for file: URL) -> Bool { Self.recorded(in: file) != self }
}

protocol SyncKeychain {
    func read(_ account: SharedKeychain.Account) throws -> String?
    func write(_ value: String, for account: SharedKeychain.Account) throws
    func delete(_ account: SharedKeychain.Account) throws
}

extension SharedKeychain: SyncKeychain {}

/// 主 App 是唯一寫入者。切回 iCloud 只改選擇，保留掃碼版本。
@MainActor struct SyncStore {
    struct Receipt: Equatable {
        let unverified: Bool
        let invalidPair: Bool
        let retained: [EnhancementProvider]
        let provider: EnhancementProvider
    }

    private struct Local: Codable, Equatable {
        var usesScan: Bool
        let version: UUID
        var keys: [String: String]
    }

    private let keychain: SyncKeychain
    private let directory: URL?
    private let defaults: UserDefaults
    let resources: Result<SyncPrompts, Error>
    let phoneVocabulary: PhoneVocabularyFile

    init(keychain: SyncKeychain,
         container: URL? = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: RecordPreferences.group),
         isMainApp: Bool = Bundle.main.bundleIdentifier == "tw.jackle.sayit",
         defaults: UserDefaults = UserDefaults(suiteName: RecordPreferences.group)!,
         resources: Result<SyncPrompts, Error> = SyncPrompts.bundled) {
        self.defaults = defaults
        self.resources = resources
        self.keychain = keychain
        directory = container?.appendingPathComponent("scan", isDirectory: true)
        phoneVocabulary = PhoneVocabularyFile(directory: container?.appendingPathComponent("vocabulary", isDirectory: true))
        if isMainApp { try? cleanup(keeping: local()?.version) }
    }

    // 一次寫入整組，掃碼換版與切換來源都不會重建這筆選擇。
    var localChoice: (provider: EnhancementProvider, model: String)? {
        get {
            guard let pair = defaults.dictionary(forKey: "enhancementChoice") as? [String: String],
                  let id = pair["provider"], let provider = EnhancementProvider(rawValue: id),
                  let model = pair["model"] else { return nil }
            return (provider, model)
        }
        nonmutating set {
            defaults.set(newValue.map { ["provider": $0.provider.rawValue, "model": $0.model] }, forKey: "enhancementChoice")
        }
    }

    /// 手機選的說話語言，例如 zh-TW、auto；nil 是跟電腦一致，沒同步過就是自動偵測。
    var localLanguage: String? {
        get { defaults.string(forKey: "transcriptionLanguage") }
        nonmutating set { defaults.set(newValue, forKey: "transcriptionLanguage") }
    }

    /// 輸出要不要照設定的語系轉換（例如轉成繁體）：有同步，或在手機上選了語言。錄音和重新整理共用。
    func usesTranscriptLocale(hasSync: Bool) -> Bool { hasSync || (localLanguage ?? "auto") != "auto" }

    private var localPrompt: [String: String] {
        get { defaults.dictionary(forKey: "localPrompt") as? [String: String] ?? [:] }
        nonmutating set { defaults.set(newValue, forKey: "localPrompt") }
    }

    var localPromptMode: String? { localPrompt["mode"] }

    func selectPrompt(_ mode: String?) {
        localPrompt["mode"] = mode
    }

    func beginCustomPrompt() throws -> String {
        if let text = localPrompt["text"] {
            selectPrompt("custom")
            return text
        }
        if let item = try local(), item.usesScan, let text = try content(item).settings.customPrompt {
            return text
        }
        return try effectiveSettings(expecting: source()).snapshot.systemPrompt
    }

    func canSavePrompt(_ text: String) -> Bool {
        text.unicodeScalars.count <= 20_000 && !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && text != localPrompt["text"]
    }

    func saveCustomPrompt(_ text: String) {
        localPrompt = ["mode": "custom", "text": text]
    }

    func effectiveSettings(expecting source: SyncSource) throws -> (snapshot: IosSnapshot, hasSync: Bool, canFollow: Bool) {
        let synced = try IosSyncedSettings.snapshot { try read($0, expecting: source) }
        let prompts = try resources.get()
        var settings: IosSnapshot
        if let synced {
            settings = synced
        } else {
            // App 目前只有繁中介面，預設語系只用來選提示詞。
            guard let prompt = prompts.content.autoByUiLocale["zh-TW"]?["minimal"] else { throw SyncError.invalidData }
            settings = IosSnapshot(version: 1, whisperPrompt: "", whisperModel: "whisper-large-v3", language: nil,
                transcriptLocale: "zh-TW", provider: .groq, model: "", systemPrompt: prompt,
                wrapTranscript: true, threshold: 0, updatedAt: "")
        }
        if let language = localLanguage {
            // 內建的自動偵測指示沒有廣東話版，改用繁體中文版
            let auto = prompts.content.autoByUiLocale
            let locale = language != "auto" ? language : auto[settings.transcriptLocale] == nil ? "zh-TW" : settings.transcriptLocale
            // iCloud 只送來指示文字，跟內建的一模一樣才換語言；其他的當成使用者自己寫的，不動
            if let mode = prompts.builtInMode(of: settings),
               let text = (language == "auto" ? auto : prompts.content.byLocale)[locale]?[mode] { settings.systemPrompt = text }
            settings.language = SyncPrompts.whisperLanguage(language)
            settings.transcriptLocale = locale
        }
        let prompt = localPrompt
        if let mode = prompt["mode"] {
            let localized = settings.language == nil ? prompts.content.autoByUiLocale : prompts.content.byLocale
            let custom = mode == "custom"
            guard let text = custom ? prompt["text"] : localized[settings.transcriptLocale]?[mode] else { throw SyncError.invalidData }
            settings.systemPrompt = text
            settings.wrapTranscript = custom ? text.contains("<transcript>") : mode == "minimal"
        }
        let choice = localChoice
        if let choice {
            settings.provider = choice.provider
            settings.model = choice.model
        }
        if settings.provider != .transcriptionOnly {
            guard let models = prompts.catalog.llm[settings.provider.rawValue],
                  let model = models.first(where: { $0.id == settings.model }) ?? models.first(where: \.isDefault)
            else { throw SyncError.invalidData }
            settings.model = model.id
        }
        return (settings, synced != nil, synced != nil && choice != nil)
    }

    /// 加上手機的詞、拿掉隱藏的詞。讀不到手機詞庫時整串都不送，免得送出隱藏的詞；錄音照常轉文字。
    func applyingPhoneVocabulary(to snapshot: IosSnapshot, expecting source: SyncSource) -> IosSnapshot {
        var snapshot = snapshot
        snapshot.whisperPrompt = (try? phoneVocabulary.read().whisperPrompt(synced: snapshot.whisperPrompt,
            dictionary: (try? IosSyncedSettings.dictionary { try read($0, expecting: source) })?.terms.map(\.term) ?? [])) ?? ""
        return snapshot
    }

    private func local() throws -> Local? {
        guard let json = try keychain.read(.scan) else { return nil }
        guard let item = try? JSONDecoder().decode(Local.self, from: Data(json.utf8)) else { throw SyncError.invalidData }
        return item
    }

    private func save(_ item: Local) throws {
        try keychain.write(String(decoding: JSONEncoder().encode(item), as: UTF8.self), for: .scan)
    }

    private func cleanup(keeping version: UUID?) throws {
        guard let directory else { return }
        for file in try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        where file.lastPathComponent != version?.uuidString {
            try FileManager.default.removeItem(at: file)
        }
    }

    private func content(_ item: Local) throws -> SyncContent {
        guard let directory else { throw CocoaError(.fileNoSuchFile) }
        let data = try Data(contentsOf: directory.appendingPathComponent(item.version.uuidString))
        guard let value = try? JSONDecoder().decode(SyncContent.self, from: data),
              value.snapshot.version == 1, value.dictionary.version == 1 else { throw SyncError.invalidData }
        return value
    }

    func source() throws -> SyncSource {
        guard let item = try local(), item.usesScan else { return .iCloud }
        return .scan(item.version)
    }

    func hasScan() throws -> Bool { try local() != nil }

    func selectScan(_ enabled: Bool) throws {
        guard var item = try local() else { throw SyncError.invalidData }
        item.usesScan = enabled
        try save(item)
    }

    /// 手機上手動存整理服務的金鑰，就是要拿來整理：存好就改用它。
    /// 已經在用同一家（可能跟電腦同步來的）就不改寫，免得斷掉「跟電腦一致」；選了只轉錄也不改。
    func saveKeyAndUse(_ value: String, for provider: EnhancementProvider, expecting source: SyncSource) throws {
        // 先讀目前設定再寫金鑰：讀不到就整個失敗，不會只存了金鑰卻沒換服務（Groq 只管轉錄，不看整理設定）
        let current = provider == .groq ? nil : try effectiveSettings(expecting: source).snapshot.provider
        try setKey(value, for: provider)
        guard let current, current != provider, current != .transcriptionOnly,
              let model = try? resources.get().catalog.llm[provider.rawValue]?.first(where: \.isDefault)?.id else { return }
        localChoice = (provider, model)
    }

    func setKey(_ value: String?, for provider: EnhancementProvider) throws {
        let account = try provider.keyAccount
        if var item = try local(), item.usesScan {
            item.keys[provider.rawValue] = value
            try save(item)
        } else if let value {
            try keychain.write(value, for: account)
        } else {
            try keychain.delete(account)
        }
    }

    func agreeToAudio() throws {
        try keychain.write("v2:agreed", for: .consent)
    }

    /// 同意視窗已經寫明會收到選來修改的字，所以同意時兩種一起記。
    func setEnhancementConsent(_ agreed: Bool, provider: EnhancementProvider) throws {
        var value = IosSyncedSettings.recordingConsent(try keychain.read(.enhanceConsent), provider: provider, agreed: agreed)
        if agreed { value = IosSyncedSettings.recordingEditConsent(value, provider: provider, agreed: true) }
        try keychain.write(value, for: .enhanceConsent)
    }

    func setEditConsent(_ agreed: Bool, provider: EnhancementProvider) throws {
        let previous = try keychain.read(.enhanceConsent)
        try keychain.write(IosSyncedSettings.recordingEditConsent(previous, provider: provider, agreed: agreed), for: .enhanceConsent)
    }

    /// 錄音與重送確認後帶入固定來源，在上傳和整理前分別重讀。
    func read(_ account: SharedKeychain.Account, expecting expected: SyncSource? = nil) throws -> String? {
        if !account.synchronizes {
            let value = try keychain.read(account)
            guard let expected else { return value }
            guard try source() == expected else { throw SyncError.sourceChanged }
            // 舊同意僅適用 iCloud。掃碼需新版揭露，同一服務的拒絕仍有效。
            if account == .consent {
                return value == "v2:agreed" || (expected == .iCloud && value == "agreed") ? "agreed" : nil
            }
            if account == .enhanceConsent, expected != .iCloud {
                return value?.split(separator: ",").filter { entry in
                    ["declined:", "v2:", "edit:", "noedit:"].contains { entry.hasPrefix($0) }
                }.joined(separator: ",")
            }
            return value
        }
        guard let item = try local(), item.usesScan else {
            guard expected == nil || expected == .iCloud else { throw SyncError.sourceChanged }
            return try keychain.read(account)
        }
        guard expected == nil || expected == .scan(item.version) else { throw SyncError.sourceChanged }
        guard account == .snapshot || account == .dictionary else { return item.keys[account.rawValue] }
        let value: SyncContent
        do { value = try content(item) }
        catch {
            // 鍵盤拿到舊指標後，主 App 可能已完成新提交並回收舊檔。
            guard let next = try local(), next.usesScan, next.version != item.version else { throw error }
            guard expected == nil else { throw SyncError.sourceChanged }
            value = try content(next)
        }
        let encoder = JSONEncoder()
        let data = try account == .snapshot ? encoder.encode(value.snapshot) : encoder.encode(value.dictionary)
        return String(decoding: data, as: UTF8.self)
    }

    func apply(_ bundle: SyncBundle, prompts: SyncPrompts, isCurrent: () -> Bool,
               writeData: (Data, URL, Data.WritingOptions) throws -> Void = { try $0.write(to: $1, options: $2) },
               validate: (String) async -> GroqKeyValidation.Check) async throws -> Receipt {
        let old = try local()
        let key = bundle.keys["groq"]!
        let check = old?.keys["groq"] == key ? .verified : await validate(key)
        if case .failed(let reason) = check { throw GroqTranscription.Failure(message: reason) }
        let previous: SyncContent?
        do { previous = try old.map(content) }
        catch CocoaError.fileReadNoSuchFile, SyncError.invalidData { previous = nil }
        let converted = try prompts.convert(bundle, previous: previous, at: Date())
        let keys = (old?.keys ?? [:]).merging(bundle.keys) { _, new in new }
        let version = UUID()
        guard isCurrent(), try local() == old else { throw SyncError.sourceChanged }
        guard var directory else { throw CocoaError(.fileNoSuchFile) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        let file = directory.appendingPathComponent(version.uuidString)
        do {
            try writeData(JSONEncoder().encode(converted.content), file, [.atomic, .completeFileProtection])
            try save(Local(usesScan: true, version: version, keys: keys))
        } catch {
            try? FileManager.default.removeItem(at: file)
            throw error
        }
        try? cleanup(keeping: version)
        return Receipt(unverified: check == .rateLimited, invalidPair: converted.invalidPair,
                       retained: EnhancementProvider.allCases.filter { bundle.keys[$0.rawValue] == nil && keys[$0.rawValue] != nil },
                       provider: converted.content.snapshot.provider)
    }
}
