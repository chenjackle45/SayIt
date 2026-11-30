#if SAYIT_EXPERIMENT
import Foundation

/// 只解析實驗啟動參數；錯誤參數留在預覽入口，不建立正式 App。
struct KeyboardPreviewOptions: Equatable {
    enum Style: String { case dark, light }
    enum State: String, CaseIterable {
        case voiceIdle = "voice-idle", voiceRecording = "voice-recording"
        case voiceBusy = "voice-busy", voiceDone = "voice-done"
        case voiceErrorNet = "voice-error-net", voiceErrorKey = "voice-error-key"
        case voiceErrorRetry = "voice-error-retry"
        case typeABC = "type-abc", type123 = "type-123", typeFix = "type-fix"
        case cardNoAccess = "card-noaccess", pending
    }
    enum Launch: Equatable {
        case normal, preview(KeyboardPreviewOptions), invalid(String)
    }
    let state: State
    let style: Style

    static func launch(arguments: [String]) -> Launch {
        var state: State?
        var style: Style = .dark
        var hasPreviewArgument = false
        var index = 0
        while index < arguments.count {
            let flag = arguments[index]
            if flag == "-keyboardPreview" || flag == "-previewStyle" {
                hasPreviewArgument = true
                guard index + 1 < arguments.count else { return .invalid("\(flag) 缺少值") }
                let value = arguments[index + 1]
                if flag == "-keyboardPreview" {
                    guard let parsed = State(rawValue: value) else { return .invalid("未知的預覽狀態：\(value)") }
                    state = parsed
                } else {
                    guard let parsed = Style(rawValue: value) else { return .invalid("未知的預覽外觀：\(value)") }
                    style = parsed
                }
            }
            index += 1
        }
        guard hasPreviewArgument else { return .normal }
        guard let state else { return .invalid("請使用 -keyboardPreview 指定預覽狀態") }
        return .preview(Self(state: state, style: style))
    }
}

/// 固定顯示值；不建立錄音工作階段、網路或鑰匙圈物件。
struct KeyboardPreviewFixture {
    var mode: KeyboardPresentation.Mode = .voice
    var isFix = false
    var page = 0
    var state: RecordingSession.State = .idle
    var issue: KeyboardEnvironmentIssue?
    var inputText = ""
    var seconds = 0
    var selectedText: String?

    init(_ preview: KeyboardPreviewOptions.State) {
        switch preview {
        case .voiceIdle: break
        case .voiceRecording: state = .recording; seconds = 7
        case .voiceBusy: state = .transcribing; seconds = 7
        case .voiceDone: state = .inserted; inputText = "明天下午三點的會議改到四樓會議室。"
        case .voiceErrorNet: state = .error(.timeout)
        case .voiceErrorKey: state = .error(.unauthorized)
        case .voiceErrorRetry: state = .error(.rateLimited)
        case .typeABC: mode = .typing
        case .type123: mode = .typing; page = 1
        case .typeFix: mode = .typing; isFix = true; selectedText = "四樓"
            inputText = "會議改到四樓會議室。"
        case .cardNoAccess: issue = .fullAccessRequired
        case .pending: state = .readyToInsert(automatically: false)
        }
    }
}
#endif
