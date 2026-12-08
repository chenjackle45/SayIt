import SwiftUI
import AVFAudio

@MainActor
final class AppModel: ObservableObject {
    @Published var records: [LocalRecord] = []
    @Published var statistics = RecordStatistics(now: Date())
    @Published var hasMore = false
    @Published var isLoading = false
    @Published var snapshot: IosSnapshot?
    @Published var dictionary: IosDictionary?
    @Published var keyStatuses: [EnhancementProvider: String] = [:]
    @Published var fullAccessStatus = "尚未確認"
    @Published var hasFullAccessConfirmation = false
    @Published var consent = false
    @Published var enhancementConsent = false
    @Published var hasAnyEnhancementConsent = false
    @Published var microphonePermission = AVAudioApplication.shared.recordPermission
    @Published var message = ""
    /// 讀 Mac 設定／詞庫失敗的原因：顯示在頁面上，不跳視窗（鍵盤出現就會 refresh，跳視窗會把鍵盤收掉）。
    @Published var syncError = ""
    /// 記錄讀取失敗的原因：顯示在記錄頁，不跳視窗。
    @Published var recordsError = ""
    @Published var savesRecords = true
    @Published var retention = RecordRetention.forever
    private let keychain = SharedKeychain()
    private let queue = DispatchQueue(label: "tw.jackle.sayit.app.records", qos: .userInitiated)
    private var nextOffset = 0
    private var loadGeneration = 0

    func refresh() {
        microphonePermission = AVAudioApplication.shared.recordPermission
        for provider in EnhancementProvider.allCases {
            do { keyStatuses[provider] = try keychain.read(provider.keyAccount) == nil ? "未設定" : "已設定" }
            catch { keyStatuses[provider] = error.localizedDescription }
        }
        fullAccessStatus = KeyboardOnboarding.fullAccessMessage(Result { try keychain.read(.fullAccessLastConfirmed) })
        do { hasFullAccessConfirmation = try keychain.read(.fullAccessLastConfirmed) != nil }
        catch { hasFullAccessConfirmation = false }
        var syncProblems: [String] = []
        do { snapshot = try IosSyncedSettings.snapshot(read: keychain.read) }
        catch { snapshot = nil; syncProblems.append("無法讀取 Mac 設定：\(error.localizedDescription)") }
        do { dictionary = try IosSyncedSettings.dictionary(read: keychain.read) }
        catch { dictionary = nil; syncProblems.append("無法讀取 Mac 詞庫：\(error.localizedDescription)") }
        syncError = syncProblems.joined(separator: "\n")
        do {
            consent = try keychain.read(.consent) == "agreed"
            let enhanceConsent = try keychain.read(.enhanceConsent)
            enhancementConsent = snapshot.map { IosSyncedSettings.hasAgreed(provider: $0.provider, value: enhanceConsent) == true } ?? false
            hasAnyEnhancementConsent = EnhancementProvider.allCases.contains { IosSyncedSettings.hasAgreed(provider: $0, value: enhanceConsent) == true }
        } catch { syncError = [syncError, "無法讀取傳送同意：\(error.localizedDescription)"].filter { !$0.isEmpty }.joined(separator: "\n") }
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
    func deleteAll() { deleteRecords { try $0.deleteAll() } }
    private func deleteRecords(_ operation: @escaping (LocalRecordStore) throws -> Void) {
        queue.async {
            do {
                try operation(LocalRecordStore())
                DispatchQueue.main.async { self.reload() }
            } catch { DispatchQueue.main.async { self.message = "刪除失敗：\(error.localizedDescription)" } }
        }
    }

    func validateAndSaveGroq(_ value: String) async -> GroqKeyValidation.Result {
        let result = await GroqKeyValidation.save(value, write: { try self.keychain.write($0, for: .apiKey) })
        if case .failed = result { return result }
        refresh()
        return result
    }
    func saveKey(_ value: String, provider: EnhancementProvider = .groq) {
        do { try keychain.write(value.trimmingCharacters(in: .whitespacesAndNewlines), for: provider.keyAccount); refresh() }
        catch { message = error.localizedDescription }
    }
    func deleteKey(_ provider: EnhancementProvider) {
        do { try keychain.delete(provider.keyAccount); refresh() }
        catch { message = error.localizedDescription }
    }
    func setConsent(_ agreed: Bool, enhancement: Bool) {
        do {
            let account: SharedKeychain.Account = enhancement ? .enhanceConsent : .consent
            if agreed {
                if enhancement { if let provider = snapshot?.provider { try keychain.write(IosSyncedSettings.recordingConsent(try keychain.read(account), provider: provider, agreed: true), for: account) } }
                else { try keychain.write("agreed", for: account) }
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
