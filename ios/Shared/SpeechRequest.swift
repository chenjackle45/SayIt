import Foundation

/// 一次錄音或手動重送只使用同一來源。跨頁確認不重建請求，也不保存金鑰。
@MainActor struct SpeechRequest {
    enum Action: Equatable {
        case record
        case retry(URL)
    }

    enum Prompt: Equatable {
        case changeSource(String)
        case audio(SyncSource)
        case enhancement(SyncSource, EnhancementProvider)
        /// 用舊文字同意過整理的人，第一次修改選取的字時補問一次。
        case selection(SyncSource, EnhancementProvider)

        var title: String {
            switch self {
            case .changeSource: return "確認重送來源"
            case .audio: return "同意傳送錄音到 Groq"
            case .enhancement(_, let provider): return "同意傳送文字到 \(provider.displayName)"
            case .selection(_, let provider): return "同意傳送選取的文字到 \(provider.displayName)"
            }
        }

        var body: String {
            switch self {
            case .changeSource(let question): return question
            case .audio(let source): return "\(source.title) · Groq 會收到錄音與 Whisper 提示詞（詞庫正確寫法）。同意適用於 iCloud 和掃碼，可在 App 撤回。"
            case .enhancement(let source, let provider): return "\(source.title) · \(provider.displayName) 會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字。同意適用於 iCloud 和掃碼，可在 App 撤回。"
            case .selection(let source, let provider): return "\(source.title) · \(provider.displayName) 會收到你選來修改的文字。不同意也不影響一般聽寫和整理，可在 App 撤回。"
            }
        }
    }

    let action: Action
    let source: SyncSource
    /// 輸出要不要照語言轉成繁體：同步過，或在手機上選了語言
    let usesTranscriptLocale: Bool
    let snapshotResult: Result<IosSnapshot?, Error>
    var snapshot: IosSnapshot? { try? snapshotResult.get() }
    /// 組轉文字請求前才讀手機詞庫：錄音中才加詞或隱藏也要生效。
    var transcriptionSnapshot: IosSnapshot? { snapshot.map { store.applyingPhoneVocabulary(to: $0, expecting: source) } }
    private let store: SyncStore
    private(set) var prompt: Prompt?
    /// 這一輪要修改的字；nil 是一般聽寫。
    private(set) var editTarget: EditTarget?

    init(_ action: Action, store: SyncStore, selection: SelectionReading = .none) throws {
        self.action = action
        self.store = store
        let source = try store.source()
        self.source = source
        do {
            let settings = try store.effectiveSettings(expecting: source)
            usesTranscriptLocale = store.usesTranscriptLocale(hasSync: settings.hasSync)
            snapshotResult = .success(settings.snapshot)
        } catch where source == .iCloud && !(error is SyncError) {
            usesTranscriptLocale = false
            snapshotResult = .failure(error)
        }
        // 當成一般聽寫的話，說的指令會蓋掉選取的字
        if case .failure = snapshotResult, selection != .none { throw GroqTranscription.Failure(message: "暫時讀不到設定，不能修改選取的字") }
        // 只轉文字的人選字按麥克風，維持原本的聽寫
        if let provider = snapshot?.provider, provider != .transcriptionOnly,
           IosSyncedSettings.hasAgreed(provider: provider, value: try read(.enhanceConsent)) != false {
            switch selection {
            case .none: break
            case .incomplete: throw GroqTranscription.Failure(message: SelectionReading.incompleteMessage)
            case .complete(let target): editTarget = target
            }
        } else if case .retry = action, case .complete = selection {
            // 說好要修改的錄音，不能因為之後關掉整理就變成一般聽寫
            throw GroqTranscription.Failure(message: "AI 整理沒有開啟，不能修改選取的字")
        }
        if case .retry(let file) = action, source.needsConfirmation(for: file),
           try UUID(uuidString: file.deletingPathExtension().lastPathComponent) == nil || store.hasScan() {
            let old = SyncSource.recorded(in: file)
            let origin = old.map { "這段錄音是用\($0.title)錄的" } ?? "這段舊錄音的來源不明"
            let target: String
            if case .scan? = old, case .scan = source { target = "新匯入的掃碼設定" }
            else { target = source.title }
            prompt = .changeSource("\(origin)，要改用\(target)送出嗎？")
        } else { try checkConsent() }
    }

    func read(_ account: SharedKeychain.Account) throws -> String? {
        try store.read(account, expecting: source)
    }

    func shouldPreserveRecording(after error: Error) -> Bool {
        source != .iCloud || error as? SyncError == .sourceChanged
    }

    private mutating func checkConsent() throws {
        if try read(.consent) != "agreed" { prompt = .audio(source) }
        else if let provider = snapshot?.provider, provider != .transcriptionOnly,
                IosSyncedSettings.needsEnhancementConsent(provider: provider, value: try read(.enhanceConsent)) {
            prompt = .enhancement(source, provider)
        } else if editTarget != nil, let provider = snapshot?.provider {
            _ = try editKey(for: provider)
            switch IosSyncedSettings.hasAgreedToEdit(provider: provider, value: try read(.enhanceConsent)) {
            case true?: prompt = nil
            case false?: throw Self.editRefused(provider)
            case nil: prompt = .selection(source, provider)
            }
        } else { prompt = nil }
    }

    private static func editRefused(_ provider: EnhancementProvider) -> GroqTranscription.Failure {
        .init(message: "沒有同意把選取的字交給 \(provider.displayName)")
    }

    private func editKey(for provider: EnhancementProvider) throws -> String {
        guard let key = try read(provider.keyAccount), !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw GroqTranscription.Failure(message: "尚未設定 \(provider.displayName) 金鑰，不能修改選取的字")
        }
        return key
    }

    /// 組出修改選取文字的請求。緊接著送出，所以同意和金鑰都重讀，不沿用錄音開始時的。
    func editRequest(instruction: String) throws -> (request: URLRequest, provider: EnhancementProvider) {
        guard let editTarget, var settings = snapshot else { throw GroqTranscription.Failure(message: "沒有要修改的字") }
        let provider = settings.provider, key = try editKey(for: provider)
        settings.systemPrompt = try store.resources.get().editPrompt(instruction: instruction)
        settings.wrapTranscript = false
        var request = try TextEnhancement.makeRequest(raw: editTarget.text, snapshot: settings, key: key)
        request.timeoutInterval = 30
        // 主 App 隨時可能撤回同意，所以最後才讀
        let consent = try read(.enhanceConsent)
        guard IosSyncedSettings.hasAgreed(provider: provider, value: consent) == true,
              IosSyncedSettings.hasAgreedToEdit(provider: provider, value: consent) == true else { throw Self.editRefused(provider) }
        return (request, provider)
    }

    /// 取消重送不丟棄錄音。新錄音仍可選擇只轉文字。
    mutating func answer(_ agreed: Bool) throws -> Bool {
        guard let prompt else { return false }
        guard try store.source() == source else { throw SyncError.sourceChanged }
        switch prompt {
        case .changeSource: guard agreed else { return false }
        case .audio:
            guard agreed else { return false }
            try store.agreeToAudio()
        case .enhancement(_, let provider):
            try store.setEnhancementConsent(agreed, provider: provider)
            if !agreed, case .retry = action { return false }
            if !agreed { editTarget = nil }
        case .selection(_, let provider):
            try store.setEditConsent(agreed, provider: provider)
            guard agreed else { return false }
        }
        try checkConsent()
        return true
    }
}
