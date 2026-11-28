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
    private(set) var id: UUID?
    private(set) var pcm = Data()
    private var sampleRate: UInt32?
    private var isRecording = false
    private var ledger = InsertionLedger()

    mutating func begin(id: UUID) {
        self.id = id
        isRecording = true
        ledger.begin(id: id)
    }

    mutating func started(id: UUID, sampleRate: UInt32) {
        guard self.id == id, isRecording else { return }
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
        guard self.id == id, isRecording else { return nil }
        guard reason == .userStop, let sampleRate, !pcm.isEmpty else {
            cancel()
            return nil
        }
        isRecording = false
        let wav = GroqTranscription.makeWAV(pcm: pcm, sampleRate: sampleRate)
        pcm = Data()
        self.sampleRate = nil
        return wav
    }

    mutating func receive(id: UUID, text: String) -> Bool {
        guard self.id == id, !isRecording else { return false }
        ledger.receive(id: id, text: text)
        return true
    }

    mutating func consume(id: UUID) -> String? {
        let text = ledger.consume(id: id)
        if text != nil { self.id = nil }
        return text
    }

    mutating func cancel() {
        id = nil
        pcm = Data()
        ledger.cancel()
    }
}
