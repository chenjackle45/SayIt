import Foundation

/// UIKit 與測試共用的顯示選擇；不持有宿主文字或金鑰。
enum KeyboardPresentation {
    enum Mode { case voice, typing }
    enum Badge: Equatable { case none, recording, transcribing, pending, inserted }

    static func badge(for state: RecordingSession.State) -> Badge {
        switch state {
        case .recording: return .recording
        case .transcribing: return .transcribing
        case .readyToInsert: return .pending
        case .inserted: return .inserted
        case .idle, .error: return .none
        }
    }

    static func showsBrand(mode: Mode, badge: Badge) -> Bool {
        mode == .voice || badge == .none
    }

    /// 插入完成後已可再錄，跟待機一樣攤開。
    static func expandsBrand(mode: Mode, state: RecordingSession.State) -> Bool {
        mode == .voice && (state == .idle || state == .inserted)
    }

    // UIReturnKeyType 的公開 rawValue；Shared 也能在 macOS XCTest 執行。
    static func returnTitle(rawValue: Int?) -> String {
        switch rawValue {
        case 1: return "前往"
        case 2: return "Google"
        case 3: return "加入"
        case 4: return "下一個"
        case 5: return "路由"
        case 6: return "搜尋"
        case 7: return "傳送"
        case 8: return "Yahoo"
        case 9: return "完成"
        case 10: return "緊急電話"
        case 11: return "繼續"
        default: return "換行"
        }
    }

    /// 系統宣告編號一定有值，輸入框被收走時卻回傳空值，直接讀會當掉；改用 key-value 讀。
    static func documentIdentifier(of proxy: NSObject) -> UUID? { proxy.value(forKey: "documentIdentifier") as? UUID }

    static func movesEditingKeysToBottom(issue: KeyboardEnvironmentIssue?, consent: Bool) -> Bool {
        issue != nil || consent
    }

    /// 新版系統把各 App 收在「設定 › App」裡，舊版直接列在「設定」。查不到從哪一版開始，所以一句寫兩種走法。
    static func appSettingsPath(_ page: String) -> String { "設定 › App › SayIt › \(page)（沒有「App」就直接找 SayIt）" }

    static func settingsPath(for issue: KeyboardEnvironmentIssue) -> String {
        switch issue {
        case .fullAccessRequired: return "設定 › 一般 › 鍵盤 › 鍵盤 › SayIt › 允許完整取用"
        case .microphoneDenied: return appSettingsPath("麥克風")
        case .keyMissing, .keyReadFailed: return "打開 SayIt App › 右上角齒輪 › 轉錄與整理"
        case .offline: return "連上網路後再試；也可以先用打字"
        }
    }

    static func pendingRecordingTitle(seconds: Int) -> String {
        "上一段沒送出（\(seconds / 60) 分 \(seconds % 60) 秒）"
    }

    static func recordingTime(seconds: Int) -> String {
        seconds >= 570 ? "剩餘 \(max(0, 600 - seconds)) 秒" : String(format: "%d:%02d", seconds / 60, seconds % 60)
    }

    static func isMicrophoneDenied(_ reason: String) -> Bool {
        reason.components(separatedBy: ":").first == "NotAllowedError"
    }

    /// 錄音波形高度比例（0–1）：RMS 先換成 dBFS，再把 -55～-10 dB 對到 0～1。分貝比較接近耳朵聽到的大小，
    /// 小聲說話也看得到起伏，大聲時不會一直頂到滿。
    static func waveLevel(rms: Double) -> Double {
        let decibels = 20 * log10(max(rms, 1e-6))
        return min(1, max(0, (decibels + 55) / 45))
    }
    /// 原地固定波形的輪廓：中間最高、往兩邊遞減，左右對稱；每根再乘固定的高低起伏，看起來像聲波而不是一座山。
    static func waveEnvelope(count: Int) -> [Double] {
        guard count > 1 else { return Array(repeating: 1, count: max(0, count)) }
        let middle = Double(count - 1) / 2
        return (0..<count).map { index in
            let distance = abs(Double(index) - middle)
            let x = distance / middle
            return (0.3 + 0.7 * (1 - x * x)) * (0.8 + 0.2 * cos(distance * 1.9))
        }
    }

    /// 每一幀往目標音量靠近：變大時每秒約 14 倍速度追上、變小時每秒約 5 倍速度落下。
    /// 用經過的秒數換算，所以 60 幀和 120 幀的螢幕動起來一樣快。
    static func followLevel(current: Double, target: Double, elapsed: Double) -> Double {
        let rate = target > current ? 14.0 : 5.0
        return current + (target - current) * (1 - exp(-rate * max(0, elapsed)))
    }

    /// 每一幀每根長條的高度比例＝固定輪廓 × 目前音量 × 這根自己的細微起伏。
    /// 起伏的頻率與相位只看離中間多遠，所以左右鏡像、原地上下動，不會往左或往右流動。
    /// 系統開了「減少動態效果」就不加起伏。
    static func waveBars(level: Double, time: Double, count: Int, reduceMotion: Bool) -> [Double] {
        let envelope = waveEnvelope(count: count)
        let middle = Double(count - 1) / 2
        return envelope.enumerated().map { index, shape in
            guard !reduceMotion else { return shape * level }
            let distance = abs(Double(index) - middle)
            let frequency = 1.6 + 1.1 * abs(sin(distance * 2.3))
            let phase = distance * 1.7
            return shape * level * (0.72 + 0.28 * sin(2 * .pi * frequency * time + phase))
        }
    }
}

/// 僅保存最近一次語音尾逗號，手動輸入和長按候選不建立記號。
struct VoiceComma {
    private let document: UUID
    private let suffix: String

    init?(document: UUID?, text: String, previous: String?, after: String?) {
        guard let document, text.hasSuffix("，"), let previous, let after, after != previous,
              after.hasSuffix(previous.suffix(20) + text) else { return nil }
        self.document = document
        // 首次確認插入邊界後，宿主回呼可能只保留游標前的短片段。
        suffix = String(after.suffix(20))
    }

    func revalidated(document: UUID?, before: String?, selected: String?) -> Self? {
        guard self.document == document, selected?.isEmpty != false,
              before?.hasSuffix(suffix) == true else { return nil }
        return self
    }
}

extension KeyboardPresentation {
    static func showsVoicePunctuation(for state: RecordingSession.State) -> Bool {
        switch state {
        case .idle, .inserted, .readyToInsert: return true
        case .recording, .transcribing, .error: return false
        }
    }

    static let punctuation = ["。", "？", "！", "、"]

    static func candidate(at point: CGPoint, key: CGRect, menu: CGRect) -> String? {
        if key.contains(point) { return "。" }
        guard menu.contains(point) else { return nil }
        return punctuation[Int((point.x - menu.minX) / (menu.width / CGFloat(punctuation.count)))]
    }

    static func fitsCaption(width: CGFloat, icon: CGFloat, text: CGFloat) -> Bool {
        icon + ceil(text) + 2 * KeyboardTokens.Layout.capsuleGap <= width
    }

    static func recordingFit(width: CGFloat, send: CGFloat, arrow: CGFloat) -> (bars: Int, arrow: Bool) {
        typealias L = KeyboardTokens.Layout
        let remaining = width - 2 * L.capsuleGap - send - arrow - L.sendGap
        let count = Int((remaining + L.waveGap) / (L.waveWidth + L.waveGap))
        return (min(L.waveCount, max(5, count)), count >= 5)
    }
}

/// 只在刪除後的同一個插入點允許復原。宿主可能分段提供前文。
struct ClearUndo {
    let text: String
    private let document: UUID
    private let before: String?
    private let after: String?
    private let deadline: TimeInterval

    init?(document: UUID?, selected: String?, after: @autoclosure () -> String?,
          read: () -> String?, delete: () -> Void,
          now: @autoclosure () -> TimeInterval = ProcessInfo.processInfo.systemUptime) {
        guard let document, (selected ?? "").isEmpty else { return nil }
        var context = read()
        var removed = ""
        var remaining = 10_000
        // 有些宿主一次只給一段前文，批數要夠清完多段的備忘錄；總字數另有上限。
        for _ in 0..<50 {
            guard let batch = context, !batch.isEmpty else { break }
            let suffix = batch.suffix(remaining)
            for _ in suffix { delete() }
            removed.insert(contentsOf: suffix, at: removed.startIndex)
            remaining -= suffix.count
            context = read()
            if remaining == 0 || context == batch { break }
        }
        // 沒清空就不給復原：游標前還有字時，別處可能有一模一樣的前後文，復原會插錯位置。
        guard !removed.isEmpty, (context ?? "").isEmpty else { return nil }
        text = removed
        self.document = document
        before = context
        self.after = after()
        deadline = now() + 5
    }

    func matches(document: UUID?, before: String?, after: String?, selected: String?,
                 now: TimeInterval = ProcessInfo.processInfo.systemUptime) -> Bool {
        now < deadline && self.document == document && self.before == before &&
            self.after == after && (selected ?? "").isEmpty
    }
}
