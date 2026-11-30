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

    static func movesEditingKeysToBottom(issue: KeyboardEnvironmentIssue?, consent: Bool) -> Bool {
        issue != nil || consent
    }

    static func settingsPath(for issue: KeyboardEnvironmentIssue) -> String {
        switch issue {
        case .fullAccessRequired: return "設定 › 一般 › 鍵盤 › 鍵盤 › SayIt › 允許完整取用"
        case .microphoneDenied: return "設定 › SayIt › 麥克風"
        case .keyMissing, .keyReadFailed: return "SayIt App › Groq 金鑰"
        case .offline: return "連上網路後再試；也可以先用打字"
        }
    }

    static func previousWordDeleteCount(context: String?, selectedText: String?) -> Int {
        if let selectedText, !selectedText.isEmpty { return 1 }
        return PreviousWordDeletion.count(in: context)
    }

    static func canRespeak(selectedText: String?) -> Bool {
        !(selectedText ?? "").isEmpty
    }

    static func isMicrophoneDenied(_ reason: String) -> Bool {
        reason.components(separatedBy: ":").first == "NotAllowedError"
    }

    /// 錄音波形高度比例（0–1）。說話的 RMS 多在 0.01–0.2，開根號讓小聲也看得到起伏。
    static func waveLevel(rms: Double) -> Double { min(1, max(0, (rms * 10).squareRoot())) }
    /// 新音量放最右邊、舊的往左捲；不足的格數補 0，保證每一根柱子都有值可畫。
    static func scrolledLevels(_ levels: [Double], adding level: Double, count: Int) -> [Double] {
        let padded = Array(repeating: 0, count: max(0, count - levels.count)) + levels
        return Array((padded + [level]).suffix(count))
    }
}
