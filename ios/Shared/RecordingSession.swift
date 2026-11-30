import Foundation

enum RecordingEndReason: Equatable {
    case userStop, cancelled, keyboardHidden, heartbeatTimeout, timeLimit, trackEnded, pageHidden
    case failure(String)

    init(webReason: String) {
        switch webReason {
        case "手動停止": self = .userStop
        case "取消": self = .cancelled
        case "鍵盤離開": self = .keyboardHidden
        case "原生心跳逾時": self = .heartbeatTimeout
        case "已達 30 秒上限": self = .timeLimit
        case "麥克風被系統收回": self = .trackEnded
        case "收音頁離開": self = .pageHidden
        default: self = .failure(webReason)
        }
    }

    var message: String {
        switch self {
        case .userStop: return "手動停止"
        case .cancelled: return "取消"
        case .keyboardHidden: return "鍵盤離開"
        case .heartbeatTimeout: return "原生心跳逾時"
        case .timeLimit: return "已達 30 秒上限"
        case .trackEnded: return "麥克風被系統收回"
        case .pageHidden: return "收音頁離開"
        case .failure(let message): return message
        }
    }
}

/// 呼叫端只在 MainActor 操作；同一 UUID 貫穿收音、上傳、結果與一次性插入。
struct RecordingSession {
    enum Failure: CaseIterable {
        case timeout, unauthorized, noSpeech, rateLimited

        var canRetry: Bool { self == .timeout || self == .rateLimited }

        var message: String {
            switch self {
            case .timeout: return "Groq 轉文字逾時，可重試同一段錄音"
            case .unauthorized: return "金鑰無效（401），請在 SayIt App 更換金鑰後重新錄音"
            case .noSpeech: return "沒聽到內容，請重新錄音"
            case .rateLimited: return "Groq 請求過多或額度已用完（429），請稍後重試"
            }
        }
    }

    enum State: Equatable {
        case idle, recording, transcribing, inserted, error(Failure)
        // 完成結果：允許自動插入或留待使用者點選；文字只存在既有 ledger。
        case readyToInsert(automatically: Bool)
    }

    enum InputChange {
        case document(UUID), text, selection, key
    }

    private(set) var state: State = .idle
    private(set) var id: UUID?
    private(set) var pcm = Data()
    private(set) var retainedWAV: Data?
    private(set) var replacesSelection = false
    private var sampleRate: UInt32?
    private var documentIdentifier: UUID?
    private var isInsertionContextUnchanged = false
    private var ledger = InsertionLedger()

    mutating func begin(id: UUID, documentIdentifier: UUID? = nil, replacesSelection: Bool = false) {
        cancel()
        self.id = id
        self.documentIdentifier = documentIdentifier
        self.replacesSelection = replacesSelection
        isInsertionContextUnchanged = !replacesSelection
        state = .recording
        ledger.begin(id: id)
    }

    mutating func started(id: UUID, sampleRate: UInt32) {
        guard self.id == id, state == .recording else { return }
        self.sampleRate = sampleRate
    }

    /// 超過 30 秒的樣本不上傳；網頁與原生期限之外也限制 PCM 記憶體。
    mutating func append(id: UUID, chunk: Data) -> Bool {
        guard self.id == id, let sampleRate else { return false }
        guard pcm.count + chunk.count <= Int(sampleRate) * 30 * 2 else { return false }
        pcm.append(chunk)
        return true
    }

    mutating func finish(id: UUID, reason: RecordingEndReason) -> Data? {
        guard self.id == id, state == .recording else { return nil }
        guard reason == .userStop, let sampleRate, !pcm.isEmpty else {
            cancel()
            return nil
        }
        state = .transcribing
        let wav = GroqTranscription.makeWAV(pcm: pcm, sampleRate: sampleRate)
        retainedWAV = wav
        pcm = Data()
        self.sampleRate = nil
        return wav
    }

    /// 由 textDidChange／selectionDidChange／任意按鍵，以及文件 ID 取樣呼叫。
    /// 一旦變動即鎖為待插入；文件換回原欄位也不恢復自動插入資格。
    mutating func observe(_ change: InputChange) {
        guard state == .transcribing else { return }
        switch change {
        case .document(let current) where current == documentIdentifier: break
        case .document, .text, .selection, .key: isInsertionContextUnchanged = false
        }
    }

    /// Bool 沿用「結果已接受」；自動插入資格另外由 state 表達。
    mutating func receive(id: UUID, text: String, documentIdentifier: UUID? = nil,
                          hasSelection: Bool = false) -> Bool {
        guard self.id == id, state == .transcribing else { return false }
        ledger.receive(id: id, text: text)
        retainedWAV = nil
        state = .readyToInsert(automatically: self.documentIdentifier != nil
                              && self.documentIdentifier == documentIdentifier
                              && isInsertionContextUnchanged && !hasSelection)
        return true
    }

    /// 只有逾時／429 留一份 WAV；錯誤畫面不再接受舊世代結果。
    mutating func fail(id: UUID, reason: Failure) {
        guard self.id == id, state == .transcribing else { return }
        let wav = reason.canRetry ? retainedWAV : nil
        cancel()
        retainedWAV = wav
        state = .error(reason)
    }

    /// 重送同一份音訊，使用新世代；結果一律待插入，不沿用原選取或欄位。
    mutating func retry(id: UUID) -> Data? {
        guard case .error = state, let wav = retainedWAV else { return nil }
        self.id = id
        isInsertionContextUnchanged = false
        state = .transcribing
        ledger.begin(id: id)
        return wav
    }

    mutating func consume(id: UUID) -> String? {
        let text = ledger.consume(id: id)
        if text != nil {
            self.id = nil
            state = .inserted
        }
        return text
    }

    /// UIKit 的 insertText 自行取代「當下選取」或在游標插入；不先刪字、不保存舊目標。
    mutating func insertResult(insertText: (String) -> Void) {
        guard let id, let text = consume(id: id) else { return }
        insertText(text)
    }

    mutating func cancel() {
        id = nil
        pcm = Data()
        retainedWAV = nil
        replacesSelection = false
        sampleRate = nil
        ledger.cancel()
        state = .idle
    }
}
