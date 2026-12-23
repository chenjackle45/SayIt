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

        var title: String {
            switch self {
            case .changeSource: return "確認重送來源"
            case .audio: return "同意傳送錄音到 Groq"
            case .enhancement(_, let provider): return "同意傳送文字到 \(provider.displayName)"
            }
        }

        var body: String {
            switch self {
            case .changeSource(let question): return question
            case .audio(let source): return "\(source.title) · Groq 會收到錄音與 Whisper 提示詞（詞庫正確寫法）。同意適用於 iCloud 和掃碼，可在 App 撤回。"
            case .enhancement(let source, let provider): return "\(source.title) · \(provider.displayName) 會收到逐字稿與整理指示（含自訂指示）。同意適用於 iCloud 和掃碼，可在 App 撤回。"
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

    init(_ action: Action, store: SyncStore) throws {
        self.action = action
        self.store = store
        let source = try store.source()
        self.source = source
        do {
            let settings = try store.effectiveSettings(expecting: source)
            usesTranscriptLocale = settings.hasSync || (store.localLanguage ?? "auto") != "auto"
            snapshotResult = .success(settings.snapshot)
        } catch where source == .iCloud && !(error is SyncError) {
            usesTranscriptLocale = false
            snapshotResult = .failure(error)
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
        } else { prompt = nil }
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
        }
        try checkConsent()
        return true
    }
}
