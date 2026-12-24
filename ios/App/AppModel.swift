import SwiftUI
import AVFAudio

@MainActor
final class AppModel: ObservableObject {
    @Published var records: [LocalRecord] = []
    @Published var statistics = RecordStatistics(now: Date())
    @Published var hasMore = false
    @Published var isLoading = false
    @Published var settings: (snapshot: IosSnapshot, hasSync: Bool, canFollow: Bool)?
    var snapshot: IosSnapshot? { settings?.snapshot }
    @Published var dictionary: IosDictionary?
    /// 讀不到時是 nil，詞庫頁不給加，免得蓋掉還在的詞。
    @Published var phoneVocabulary: PhoneVocabulary?
    @Published var keyStatuses: [EnhancementProvider: String] = [:]
    @Published var fullAccessStatus = "尚未確認"
    @Published var hasFullAccessConfirmation = false
    /// 鍵盤最後一次回報「完整取用已開」的時間；重裝 App 後舊紀錄還會留在鑰匙圈。
    @Published var fullAccessConfirmedAt: Date?
    @Published var consent = false
    @Published var enhancementConsent = false
    @Published var editConsent = false
    @Published var hasAnyEnhancementConsent = false
    @Published var microphonePermission = AVAudioApplication.shared.recordPermission
    @Published var message = ""
    @Published var source: SyncSource?
    @Published var hasScan = false
    lazy var store = SyncStore(keychain: keychain)

    func selectScan(_ enabled: Bool) {
        do { try store.selectScan(enabled); refresh() }
        catch { message = "無法切換資料來源，請解鎖後再試。" }
    }

    /// 讀設定／詞庫失敗的原因：顯示在頁面上，不跳視窗（鍵盤出現就會 refresh，跳視窗會把鍵盤收掉）。
    @Published var syncError = ""
    /// 記錄讀取失敗的原因：顯示在記錄頁，不跳視窗。
    @Published var recordsError = ""
    @Published var savesRecords = true
    @Published var reprocessing: Set<UUID> = []
    /// 這次開啟 App 後重新整理過的記錄；詳情頁靠它顯示新內容，不受清單分頁影響。
    @Published var reprocessed: [UUID: LocalRecord] = [:]
    @Published var reprocessErrors: [UUID: String] = [:]
    @Published var retention = RecordRetention.forever
    private let keychain = SharedKeychain()
    private let queue = DispatchQueue(label: "tw.jackle.sayit.app.records", qos: .userInitiated)
    private var nextOffset = 0
    private var loadGeneration = 0

    func refresh() {
        microphonePermission = AVAudioApplication.shared.recordPermission
        var syncProblems: [String] = []
        do {
            let current = try store.source()
            source = current
            hasScan = try store.hasScan()
            for provider in EnhancementProvider.allCases {
                do { keyStatuses[provider] = try store.read(provider.keyAccount) == nil ? "未設定" : "已設定" }
                catch { keyStatuses[provider] = error.localizedDescription }
            }
            do { settings = try store.effectiveSettings(expecting: current) }
            catch { settings = nil; syncProblems.append("無法讀取設定：\(error.localizedDescription)") }
            do { dictionary = try IosSyncedSettings.dictionary { try store.read($0) } }
            catch { dictionary = nil; syncProblems.append("無法讀取詞庫：\(error.localizedDescription)") }
        } catch {
            source = nil
            hasScan = false
            keyStatuses = [:]
            settings = nil
            dictionary = nil
            syncProblems.append("無法讀取資料來源，請解鎖後重試。")
        }
        do { phoneVocabulary = try store.phoneVocabulary.read() }
        catch { phoneVocabulary = nil; syncProblems.append("無法讀取這支手機的詞：\(error.localizedDescription)") }
        fullAccessStatus = KeyboardOnboarding.fullAccessMessage(Result { try keychain.read(.fullAccessLastConfirmed) })
        do { hasFullAccessConfirmation = try keychain.read(.fullAccessLastConfirmed) != nil }
        catch { hasFullAccessConfirmation = false }
        fullAccessConfirmedAt = (try? keychain.read(.fullAccessLastConfirmed)).flatMap { $0 }.flatMap { ISO8601DateFormatter().date(from: $0) }
        do {
            guard let source else { throw SyncError.invalidData }
            consent = try store.read(.consent, expecting: source) == "agreed"
            let enhanceConsent = try store.read(.enhanceConsent, expecting: source)
            enhancementConsent = snapshot.map { IosSyncedSettings.hasAgreed(provider: $0.provider, value: enhanceConsent) == true } ?? false
            editConsent = snapshot.map { IosSyncedSettings.hasAgreedToEdit(provider: $0.provider, value: enhanceConsent) == true } ?? false
            let all = try store.read(.enhanceConsent)
            hasAnyEnhancementConsent = EnhancementProvider.allCases.contains { IosSyncedSettings.hasAgreed(provider: $0, value: all) == true }
        } catch {
            consent = false
            enhancementConsent = false
            hasAnyEnhancementConsent = false
            if let source { syncProblems.append("無法讀取\(source.title)的傳送同意：\(error.localizedDescription)") }
        }
        syncError = syncProblems.joined(separator: "\n")
        let preferences = RecordPreferences()
        savesRecords = preferences.savesRecords
        retention = preferences.retention
        reload()
    }

    func reload() { loadGeneration += 1; load(offset: 0, cleanup: true) }
    func loadMore() { guard !isLoading else { return }; load(offset: nextOffset, cleanup: false) }

    private func load(offset: Int, cleanup: Bool) {
        isLoading = true
        let generation = loadGeneration
        queue.async {
            do {
                let store = try LocalRecordStore()
                let retention = RecordPreferences().retention
                if cleanup { try store.removeExpired(retention: retention) }
                let page = try store.list(offset: offset, retention: retention)
                let stats = try store.statistics(retention: retention)
                DispatchQueue.main.async {
                    guard generation == self.loadGeneration else { return }
                    if offset == 0 { self.records = page }
                    else { self.records += page.filter { value in !self.records.contains { $0.id == value.id } } }
                    self.nextOffset = offset + 50
                    self.hasMore = page.count == 50
                    self.statistics = stats
                    self.recordsError = ""
                    self.isLoading = false
                }
            } catch {
                DispatchQueue.main.async {
                    guard generation == self.loadGeneration else { return }
                    self.recordsError = "記錄讀取失敗：\(error.localizedDescription)"; self.isLoading = false
                }
            }
        }
    }

    func setSaving(_ value: Bool) { RecordPreferences().savesRecords = value; savesRecords = value; reload() }
    func setRetention(_ value: RecordRetention) { RecordPreferences().retention = value; retention = value; reload() }
    func delete(_ id: UUID) { deleteRecords { try $0.delete(id) } }

    /// 還沒同意把文字交給目前的整理服務時，回傳要問的內容。
    func reprocessPrompt() -> SpeechRequest.Prompt? {
        guard let source = try? store.source(),
              let provider = try? store.effectiveSettings(expecting: source).snapshot.provider, provider != .transcriptionOnly,
              let consent = try? store.read(.enhanceConsent, expecting: source) as String??,
              IosSyncedSettings.hasAgreed(provider: provider, value: consent) != true else { return nil }
        return .enhancement(source, provider)
    }

    /// 用目前的設定重新整理這筆的原文。失敗時記錄不變；等待時被刪除就不寫回。
    func reprocess(_ record: LocalRecord, agreeing prompt: SpeechRequest.Prompt? = nil) {
        guard reprocessing.insert(record.id).inserted else { return }
        reprocessErrors[record.id] = nil
        Task {
            do {
                let source = try store.source()
                var agreedProvider: EnhancementProvider?
                if case .enhancement(_, let provider)? = prompt {
                    try store.setEnhancementConsent(true, provider: provider)
                    agreedProvider = provider
                }
                let settings = try store.effectiveSettings(expecting: source)
                let updated = try await TextEnhancement.reprocess(record, agreedProvider: agreedProvider,
                    snapshot: settings.snapshot, hasSync: store.usesTranscriptLocale(hasSync: settings.hasSync), forceTraditional: RecordPreferences().forcesTraditionalChinese,
                    read: { try self.store.read($0, expecting: source) }, send: TextEnhancement.send).get()
                // 和刪除用同一條佇列，寫入前後不會插進刪除。
                let saved = try await withCheckedThrowingContinuation { continuation in
                    queue.async { continuation.resume(with: Result { try LocalRecordStore().update(updated, retention: RecordPreferences().retention) }) }
                }
                if saved { reprocessed[record.id] = updated; reload() }
            } catch { reprocessErrors[record.id] = error.localizedDescription }
            reprocessing.remove(record.id)
        }
    }

    func deleteAll() { deleteRecords { try $0.deleteAll() } }
    private func deleteRecords(_ operation: @escaping (LocalRecordStore) throws -> Void) {
        queue.async {
            do {
                try operation(LocalRecordStore())
                DispatchQueue.main.async { self.reload() }
            } catch { DispatchQueue.main.async { self.message = "刪除失敗：\(error.localizedDescription)" } }
        }
    }

    func addWord(_ word: String) -> Bool {
        guard let added = changeVocabulary({ $0.add(word) }) else { return false }
        if !added { message = "這支手機已經有這個詞了" }
        return added
    }
    func perform(_ row: VocabularyList.Row) {
        changeVocabulary {
            switch row.origin {
            case .phone: $0.remove(row.term)
            case .computer: $0.hide(row.term)
            case .hidden: $0.restore(row.term)
            }
        }
    }
    @discardableResult private func changeVocabulary<Value>(_ change: (inout PhoneVocabulary) -> Value) -> Value? {
        do {
            let result = try store.phoneVocabulary.update(change)
            phoneVocabulary = try store.phoneVocabulary.read()
            return result
        } catch { message = "無法儲存詞庫：\(error.localizedDescription)"; return nil }
    }
    func selectLanguage(_ language: String?) { store.localLanguage = language; refresh() }

    func validateAndSaveGroq(_ value: String) async -> GroqKeyValidation.Result {
        let result = await GroqKeyValidation.save(value, write: { try self.store.setKey($0, for: .groq) })
        if case .failed = result { return result }
        refresh()
        return result
    }
    func saveKey(_ value: String, provider: EnhancementProvider = .groq) -> Bool {
        guard let source else { return false }
        do {
            try store.saveKeyAndUse(value.trimmingCharacters(in: .whitespacesAndNewlines), for: provider, expecting: source)
            refresh()
            return true
        } catch {
            message = error.localizedDescription
            return false
        }
    }
    func deleteKey(_ provider: EnhancementProvider) {
        do { try store.setKey(nil, for: provider); refresh() }
        catch { message = error.localizedDescription }
    }
    func setConsent(_ agreed: Bool, enhancement: Bool) {
        do {
            let account: SharedKeychain.Account = enhancement ? .enhanceConsent : .consent
            if agreed {
                if enhancement {
                    if let provider = snapshot?.provider { try store.setEnhancementConsent(true, provider: provider) }
                } else { try store.agreeToAudio() }
            } else { try keychain.delete(account); message = "已撤回；已送出的錄音與文字無法收回" }
            refresh()
        } catch { message = error.localizedDescription }
    }
    func requestMicrophone() {
        if microphonePermission == .denied { openSettings(); return }
        AVAudioApplication.requestRecordPermission { _ in Task { @MainActor in self.refresh() } }
    }
    func openSettings() { UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!) }

    var microphoneStatus: String {
        switch microphonePermission {
        case .granted: return "已允許"
        case .denied: return "被拒絕，語音用不了"
        default: return "還沒允許"
        }
    }
}
