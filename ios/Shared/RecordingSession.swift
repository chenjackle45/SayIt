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
        case "已錄滿 10 分鐘": self = .timeLimit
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
        case .timeLimit: return "已錄滿 10 分鐘"
        case .trackEnded: return "麥克風被系統收回"
        case .pageHidden: return "收音頁離開"
        case .failure(let message): return message
        }
    }
}

/// MainActor 上的單段工作階段；音訊只存 App Group PCM，UUID 與 ledger 隔離晚到結果。
struct RecordingSession {
    static let sampleRate = 16_000
    static let editSuffix = "-edit"
    static let maximumSamples = 600 * sampleRate

    enum Failure: Equatable {
        case timeout, unauthorized, noSpeech
        /// Groq 回應的 `retry-after`，沒有就是 nil
        case rateLimited(retryAfter: String?)
        var canRetry: Bool { true }
        var message: String {
            switch self {
            case .timeout: return "Groq 轉文字逾時，可重送同一段錄音"
            case .unauthorized: return "金鑰無效（401），請在 SayIt App 更換金鑰後重送"
            case .noSpeech: return "沒聽到內容，可重送或放棄這段錄音"
            case .rateLimited(let retryAfter): return GroqTranscription.quotaMessage(retryAfter: retryAfter)
            }
        }
    }
    enum State: Equatable {
        case idle, recording, transcribing, inserted, error(Failure)
        case readyToInsert(automatically: Bool)
    }
    enum InputChange { case document(UUID?), text, selection, key }

    private(set) var state: State = .idle
    private(set) var id: UUID?
    private(set) var audioURL: URL? { didSet { if audioURL == nil { editTarget = nil } } }
    /// 這段錄音要修改的字；鍵盤重開後就沒有了，只剩檔名看得出是指令。
    private(set) var editTarget: EditTarget?
    var isEdit: Bool { audioURL?.lastPathComponent.components(separatedBy: ".")[0].hasSuffix(Self.editSuffix) == true }
    private(set) var sampleCount = 0
    private(set) var lastError: String?
    private var directory: URL?
    private let writeChunk: (Data, URL) throws -> Void
    private let setResourceValues: (inout URL, URLResourceValues) throws -> Void
    private var hasStarted = false
    private var isRecoveryBlocked = false
    private var documentIdentifier: UUID?
    private var isInsertionContextUnchanged = false
    private var ledger = InsertionLedger()

    var hasReachedLimit: Bool { sampleCount == Self.maximumSamples }
    var canBegin: Bool { state == .inserted || (audioURL == nil && state != .recording && !isRecoveryBlocked) }
    var pendingDuration: Int? {
        guard sampleCount > 0 else { return nil }
        switch state {
        case .idle, .error: return sampleCount / Self.sampleRate
        case .recording, .transcribing, .readyToInsert, .inserted: return nil
        }
    }

    init(directory: URL? = nil, writeChunk: @escaping (Data, URL) throws -> Void = RecordingSession.appendFile,
         setResourceValues: @escaping (inout URL, URLResourceValues) throws -> Void = { try $0.setResourceValues($1) }) {
        self.directory = directory
        self.writeChunk = writeChunk
        self.setResourceValues = setResourceValues
        recover()
    }

    /// 檔長就是復原來源；收鍵盤或程序終止不需要最後一次回呼。
    mutating func recover(now: Date = Date()) {
        if directory == nil {
            directory = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: RecordPreferences.group)?
                .appendingPathComponent("recordings", isDirectory: true)
        }
        guard let directory else { return }
        isRecoveryBlocked = false
        do {
            guard FileManager.default.fileExists(atPath: directory.path) else { lastError = nil; return }
            try excludeFromBackup(directory)
            let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: [.contentModificationDateKey])
            if let audioURL, !files.contains(where: { $0.lastPathComponent == audioURL.lastPathComponent }) {
                self.audioURL = nil
                sampleCount = 0
            }
            for file in files where file.pathExtension == "multipart" {
                let modified = try file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate ?? now
                if now.timeIntervalSince(modified) > 86_400 { try FileManager.default.removeItem(at: file) }
            }
            if audioURL == nil {
                for file in files.sorted(by: { $0.lastPathComponent < $1.lastPathComponent }) where file.pathExtension == "pcm" {
                    let count = try Self.samples(in: file)
                    if count > 0 { audioURL = file; sampleCount = count; break }
                }
            }
            lastError = nil
        } catch { isRecoveryBlocked = true; lastError = "無法讀取待重送錄音：\(error.localizedDescription)" }
    }

    @discardableResult
    mutating func begin(id: UUID, source: SyncSource? = nil, documentIdentifier: UUID? = nil,
                        editTarget: EditTarget? = nil) -> Bool {
        guard canBegin else { return false }
        removeAudio()
        lastError = nil
        guard let directory else { lastError = "無法存取共享錄音資料夾，請開啟完整取用"; return false }
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try excludeFromBackup(directory)
            let file = directory.appendingPathComponent(source?.pcmName(id, isEdit: editTarget != nil) ?? "\(id.uuidString).pcm")
            try Data().write(to: file, options: .completeFileProtectionUnlessOpen)
            audioURL = file
            self.editTarget = editTarget
        } catch { lastError = "無法建立錄音檔：\(error.localizedDescription)"; return false }
        self.id = id
        self.documentIdentifier = documentIdentifier
        sampleCount = 0
        hasStarted = false
        isRecoveryBlocked = false
        isInsertionContextUnchanged = true
        state = .recording
        ledger.begin(id: id)
        return true
    }

    mutating func started(id: UUID) {
        guard self.id == id, state == .recording else { return }
        hasStarted = true
    }

    mutating func append(id: UUID, chunk: Data) -> Bool {
        guard self.id == id, state == .recording, hasStarted, let audioURL, !hasReachedLimit else { return false }
        let samples = min(chunk.count / 2, Self.maximumSamples - sampleCount)
        do {
            try writeChunk(Data(chunk.prefix(samples * 2)), audioURL)
            sampleCount += samples // 寫入失敗絕不能成為「已錄滿」。
            return true
        } catch { lastError = "無法保存錄音：\(error.localizedDescription)"; return false }
    }

    mutating func finish(id: UUID, reason: RecordingEndReason) -> URL? {
        guard self.id == id, state == .recording else { return nil }
        if reason == .cancelled { cancel(); return nil }
        guard (reason == .userStop || reason == .timeLimit && hasReachedLimit), sampleCount > 0 else { preserve(); return nil }
        state = .transcribing
        hasStarted = false
        return audioURL
    }

    /// 首次送出接收 finish 後的分析結果；未帶分析結果時只供手動重送，沒有自動重試。
    mutating func upload(id: UUID, hasFullAccess: Bool,
                         read: (SharedKeychain.Account) throws -> String?, network: URLSession,
                         snapshot: IosSnapshot? = nil, onStage: (String) -> Void = { _ in },
                         analysis: Result<[Range<Int>]?, Error>? = nil,
                         completion: @escaping (Data?, URLResponse?, Error?) -> Void) throws -> URLSessionUploadTask? {
        let file: URL?
        if analysis != nil {
            guard self.id == id, state == .transcribing else { return nil }
            file = audioURL
        } else { file = retry(id: id) }
        guard let file else { return nil }
        do {
            // deleteAll 是現實的跨程序生產者；只在確定已刪除時清掉待重送。
            do {
                let handle = try FileHandle(forReadingFrom: file)
                try handle.close()
            } catch let error as CocoaError where error.code == .fileNoSuchFile {
                preserve()
                audioURL = nil
                sampleCount = 0
                isRecoveryBlocked = false
                lastError = nil
                return nil
            }
            var ranges: [Range<Int>]?
            if let analysis {
                switch analysis {
                case .success(let selected):
                    if let selected, selected.isEmpty { fail(id: id, reason: .noSpeech); return nil }
                    ranges = selected
                case .failure(let error):
                    if error is CancellationError { preserve(); return nil }
                    onStage("VAD 失敗，送原音：\(error.localizedDescription)")
                }
            }
            guard hasFullAccess else { throw GroqTranscription.Failure(message: "請開啟完整取用後重送") }
            guard try read(.consent) == "agreed" else { throw GroqTranscription.Failure(message: "傳送同意已撤回，未送出") }
            guard let key = try read(.apiKey) else { throw GroqTranscription.Failure(message: "尚未設定 Groq 金鑰，請在 SayIt App 設定後重送") }
            onStage("組包前")
            let upload = try GroqTranscription.makeUpload(pcmURL: file, key: key, snapshot: snapshot, sampleRanges: ranges)
            onStage("組包後")
            // 組包期間主 App 仍能切來源或撤回同意，送出前再讀一次。
            guard try read(.consent) == "agreed" else { throw GroqTranscription.Failure(message: "傳送同意已撤回，未送出") }
            let task = network.uploadTask(with: upload.request, fromFile: upload.file) { data, response, error in
                LastError.record("語音轉文字", status: (response as? HTTPURLResponse)?.statusCode, error: error)
                completion(data, response, error)
            }
            onStage("上傳開始")
            task.resume()
            return task
        } catch { preserve(); throw error }
    }

    mutating func observe(_ change: InputChange) {
        if editTarget != nil {
            // 要取代的是錄音前選的字，所以從錄音開始就要盯。改選到另一處一樣的字，讀回來分不出來，所以有通知就算。
            switch change {
            case .document(let current): if current != documentIdentifier { isInsertionContextUnchanged = false }
            case .key: if state == .transcribing { isInsertionContextUnchanged = false }
            case .text, .selection: isInsertionContextUnchanged = false
            }
            return
        }
        guard state == .transcribing else { return }
        switch change {
        case .document(let current) where current == documentIdentifier: break
        case .document, .text, .selection, .key: isInsertionContextUnchanged = false
        }
    }

    mutating func receive(id: UUID, text: String, documentIdentifier: UUID? = nil, selection: SelectionReading = .none, hasSelection: Bool = false) -> Bool {
        guard self.id == id, state == .transcribing else { return false }
        ledger.receive(id: id, text: text)
        state = .readyToInsert(automatically: self.documentIdentifier != nil
            && self.documentIdentifier == documentIdentifier && isInsertionContextUnchanged && (editTarget.map { selection == .complete($0) } ?? !hasSelection))
        return true // HTTP 成功仍保留 PCM，直到確實插入或放棄。
    }

    mutating func fail(id: UUID, reason: Failure) {
        guard self.id == id, state == .transcribing else { return }
        preserve()
        state = .error(reason)
    }

    mutating func retry(id: UUID) -> URL? {
        guard pendingDuration != nil, let audioURL else { return nil }
        self.id = id
        isInsertionContextUnchanged = false
        state = .transcribing
        ledger.begin(id: id)
        return audioURL
    }

    /// 等著插入的字。修改選取的字時，要先寫進去、確認寫完，才算插入。
    var readyText: String? { ledger.text }

    mutating func consume(id: UUID) -> String? {
        let text = ledger.consume(id: id)
        if text != nil { self.id = nil; state = .inserted }
        return text
    }

    /// 沒有輸入框時字進不去，結果和錄音都留著，等下次再插入或重送。
    mutating func insertResult(into document: UUID?, insertText: (String) -> Void) {
        guard document != nil, let id, let text = consume(id: id) else { return }
        insertText(text)
        removeAudio()
    }

    /// 中斷／撤權／網路失敗作廢世代但不刪音訊。
    mutating func preserve() {
        id = nil
        hasStarted = false
        ledger.cancel()
        if state != .inserted { state = .idle }
        if let audioURL {
            do {
                sampleCount = try Self.samples(in: audioURL)
                if sampleCount == 0 {
                    try FileManager.default.removeItem(at: audioURL)
                    self.audioURL = nil
                }
            } catch { isRecoveryBlocked = true; lastError = "無法讀取待重送錄音：\(error.localizedDescription)" }
        }
    }

    /// 唯一明確丟棄入口；刪除失敗時仍擋住下一段錄音。
    mutating func cancel() {
        preserve()
        removeAudio()
    }

    private mutating func removeAudio() {
        guard let audioURL else { return }
        do {
            try FileManager.default.removeItem(at: audioURL)
            self.audioURL = nil
            sampleCount = 0
            lastError = nil
            let files = try FileManager.default.contentsOfDirectory(at: audioURL.deletingLastPathComponent(), includingPropertiesForKeys: nil)
            for file in files where file.pathExtension == "multipart"
                && file.lastPathComponent.hasPrefix(audioURL.deletingPathExtension().lastPathComponent + ".") {
                try? FileManager.default.removeItem(at: file)
            }
        } catch { lastError = "無法刪除錄音：\(error.localizedDescription)" }
    }

    private func excludeFromBackup(_ directory: URL) throws {
        var directory = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try setResourceValues(&directory, values)
    }

    private static func samples(in file: URL) throws -> Int {
        let attributes = try FileManager.default.attributesOfItem(atPath: file.path)
        return (attributes[.size] as! NSNumber).intValue / 2
    }

    private static func appendFile(_ chunk: Data, to file: URL) throws {
        let handle = try FileHandle(forWritingTo: file)
        defer { try? handle.close() }
        try handle.seekToEnd()
        try handle.write(contentsOf: chunk)
    }
}
