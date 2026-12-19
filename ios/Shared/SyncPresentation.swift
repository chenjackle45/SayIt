import Foundation

extension SyncSource {
    var title: String { self == .iCloud ? "iCloud（Mac）" : "掃碼（電腦）" }
    var updateHint: String { self == .iCloud ? "在 Mac 上修改，會自動同步到 iPhone。" : "在電腦上修改後，請重新掃碼同步。" }
    var deleteHint: String { self == .iCloud ? "會透過 iCloud 鑰匙圈連 Mac 一起刪除。" : "只刪除這支 iPhone 的掃碼金鑰。" }
}

extension SyncStore.Receipt {
    var notices: [String] {
        var lines = [String]()
        if unverified { lines.append("Groq 已儲存，尚未驗證（429）") }
        if invalidPair {
            lines.append(provider == .transcriptionOnly ? "整理服務與模型配對無效，同步設定為只轉錄。" : "整理服務與模型配對無效，沿用原本的配對。")
        }
        for service in retained {
            let role = service == provider ? "（同步的整理服務）" : ""
            lines.append("\(service.displayName)\(role) 這次沒帶，沿用先前的金鑰。")
        }
        return lines
    }
}

/// 只保留顯示所需的數字與固定文案，不保存碼內容或原始錯誤。
struct SyncPresentation {
    enum Result {
        case success(SyncStore.Receipt, SyncReceiver.Channel)
        case failure(String)
    }
    var result: Result?
    private(set) var network: SyncLan.Status?
    private(set) var received = 0
    private(set) var total = 0
    private(set) var verifying = false
    private(set) var warning: String?
    private var lastShown = [SyncError: ContinuousClock.Instant]()

    var canRetryLan: Bool {
        !verifying && [.permissionNeeded, .denied, .failed].contains(network)
    }

    var hint: String {
        if verifying { return "正在確認金鑰與設定…" }
        if network == .permissionNeeded { return "尚未取得區網權限。請允許「區域網路」，手機繼續對準螢幕。" }
        if network == .failed || network == .denied {
            let reason = network == .denied ? "區網權限已關閉。" : "連不上電腦。"
            return reason + (total == 0 ? "請開啟區域網路，連上與電腦相同的 Wi-Fi 再試。" : "手機繼續對準螢幕，電腦會自動改成多張碼。")
        }
        if received > 0 { return "保持對準螢幕，漏掃的碼會再出現。" }
        if network != nil { return "正在透過 Wi-Fi 取得資料，請保持對準螢幕。" }
        return "請對準電腦上的同步碼，保持不動。"
    }

    mutating func update(_ event: SyncReceiver.Event, now: ContinuousClock.Instant = .now) {
        switch event {
        case .started:
            network = nil
            verifying = false
            warning = nil
            received = 0
            total = 0
        case .network(let status): network = status
        case .progress(let count, let size): received = count; total = size
        case .rejected(let reason):
            if let last = lastShown[reason], now - last < .seconds(2) { return }
            lastShown[reason] = now
            warning = reason == .invalidHeader ? "同步碼無效，請在電腦重新顯示。" : "無法讀取資料，請重新掃描或更新 SayIt。"
        case .verifying: verifying = true; warning = nil
        case .saved(let receipt, let channel): result = .success(receipt, channel)
        case .failed(let error):
            result = .failure((error as? GroqTranscription.Failure)?.message ?? "無法儲存設定，請解鎖 iPhone 後再試。")
        case .expired: result = .failure("同步碼已逾時，請在電腦重新顯示。")
        }
    }
}
