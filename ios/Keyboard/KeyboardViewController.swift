import UIKit
import Network
import Darwin

@MainActor
final class KeyboardViewController: UIInputViewController {
    private let capture = WebAudioCapture()
    private let keychain = SharedKeychain()
    private var voiceComma: VoiceComma?
    private var recording = RecordingSession()
    private let surface = KeyboardSurface()
    private let monitor = NWPathMonitor()
    private var isOnline = true
    private var microphoneDenied = false
    private var issue: KeyboardEnvironmentIssue?
    private lazy var store = SyncStore(keychain: keychain)
    private var speech: SpeechRequest?
    private var enhancementTask: Task<Void, Never>?
    private var enhancementNotice: String?
    private var enhancementNoticeUntil: Date?
    private var notice: String?
    private var mode: KeyboardPresentation.Mode = .voice
    private var clearUndo: ClearUndo? {
        didSet { surface.clearKey?.updateTitle(clearUndo == nil ? "全刪" : "復原") }
    }
    private var characterPage = 0
    private var isShifted = false
    private let recordWriter = LocalRecordWriter()
    private var recordDurationMs = 0
    private var transcribeBegan = Date()
    private var recordingBegan: Date?
    private var ticker: Timer?
    private var captureAttached = false
    private var showsGlobe = false
    private let network = URLSession(configuration: GroqTranscription.networkConfiguration())
    private var uploadTask: URLSessionUploadTask?
    private var lastMemorySecond = 0
    #if SAYIT_EXPERIMENT
    private lazy var experiment = KeyboardExperiment(controller: self)
    #endif

    override func loadView() {
        inputView = UIInputView(frame: .zero, inputViewStyle: .keyboard)
        view = inputView
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        surface.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(surface)
        let height = view.heightAnchor.constraint(equalToConstant: KeyboardTokens.Layout.height)
        height.priority = .defaultHigh
        NSLayoutConstraint.activate([
            height,
            surface.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor),
            surface.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor),
            surface.topAnchor.constraint(equalTo: view.topAnchor),
            surface.heightAnchor.constraint(equalToConstant: KeyboardTokens.Layout.height),
            surface.bottomAnchor.constraint(lessThanOrEqualTo: view.bottomAnchor),
        ])
        surface.onAction = { [weak self] in self?.perform($0) }
        surface.onGlobe = { [weak self] button in
            guard let self else { return }
            button.addTarget(self, action: #selector(self.globePressed(_:)), for: .touchDown)
            button.addTarget(self, action: #selector(self.handleInputModeList(from:with:)), for: .allTouchEvents)
        }
        #if SAYIT_EXPERIMENT
        surface.onExperiment = { [weak self] in self?.experiment.makeToggleButton().sendActions(for: .touchUpInside) }
        capture.onExperimentFailure = { [weak self] reason in self?.experiment.recordCaptureFailure(reason) }
        #endif
        capture.onStarted = { [weak self] id, _ in
            self?.surface.resetLevels()
            self?.recording.started(id: id)
        }
        capture.onLevel = { [weak self] rms in self?.surface.updateLevel(rms) }
        capture.onPCM = { [weak self] id, chunk in
            guard let self else { return }
            guard self.recording.id == id, self.recording.state == .recording else { return }
            if self.recordingBegan == nil {
                self.recordingBegan = Date()
                self.lastMemorySecond = 0
                self.recordMemory("開始收音")
            }
            if !self.recording.append(id: id, chunk: chunk) {
                self.capture.stop(reason: .failure(self.recording.lastError ?? "錄音寫入失敗，未送出"))
            } else if self.recording.hasReachedLimit { self.capture.stop(reason: .timeLimit) }
        }
        capture.onEnd = { [weak self] id, reason in self?.finish(id: id, reason: reason) }
        capture.onUnavailable = { [weak self] message in
            self?.invalidate(reason: .pageHidden)
            self?.notice = "\(message)；已停止本機處理"
            self?.render()
        }
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status != .unsatisfied
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.isOnline = online
                self.refreshEnvironment()
                self.render()
            }
        }
        monitor.start(queue: DispatchQueue(label: "tw.jackle.sayit.keyboard.network"))
        render()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        // 權限可能已在設定改好；重新顯示時允許重試，失敗才再判拒。
        microphoneDenied = false
        recording.recover()
        SharedKeychain.confirmFullAccess(hasFullAccess: hasFullAccess, at: Date(), write: keychain.write)
        refreshEnvironment()
        isOnline = monitor.currentPath.status == .satisfied
        showsGlobe = needsInputModeSwitchKey
        ticker?.invalidate()
        ticker = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                if let until = self.enhancementNoticeUntil, Date() >= until {
                    self.enhancementNotice = nil
                    self.enhancementNoticeUntil = nil
                    self.render()
                }
                self.recording.observe(.document(self.textDocumentProxy.documentIdentifier))
                self.validateClearUndo()
                if let began = self.recordingBegan {
                    let seconds = Int(Date().timeIntervalSince(began))
                    self.surface.updateTime(seconds)
                    if seconds >= self.lastMemorySecond + 10 {
                        self.lastMemorySecond = seconds
                        self.recordMemory("收音 \(seconds) 秒")
                    }
                }
            }
        }
        render()
    }

    override func viewWillDisappear(_ animated: Bool) {
        ticker?.invalidate(); ticker = nil
        voiceComma = nil
        clearUndo = nil
        surface.stopRepeating()
        invalidate(reason: .keyboardHidden)
        super.viewWillDisappear(animated)
    }

    override func viewWillLayoutSubviews() {
        super.viewWillLayoutSubviews()
        if showsGlobe != needsInputModeSwitchKey {
            showsGlobe = needsInputModeSwitchKey
            render()
        }
        surface.updateReturnTitle(KeyboardPresentation.returnTitle(rawValue: textDocumentProxy.returnKeyType?.rawValue))
    }

    deinit { monitor.cancel() }

    private func refreshEnvironment() {
        issue = KeyboardEnvironmentIssue.first(hasFullAccess: hasFullAccess,
            key: Result { try store.read(.apiKey) }, microphoneDenied: microphoneDenied, isOnline: isOnline)
        // 沒有完整取用就不載入收音頁；基本按鍵不依賴 WebKit。
        if hasFullAccess && !captureAttached {
            captureAttached = true
            capture.attach(to: view)
        }
    }

    private func render() {
        surface.render(mode: mode, page: characterPage, shifted: isShifted,
            state: recording.state, issue: issue, prompt: speech?.prompt, notice: notice,
            returnTitle: KeyboardPresentation.returnTitle(rawValue: textDocumentProxy.returnKeyType?.rawValue),
            globe: showsGlobe,
            enhancementNotice: enhancementNotice, pendingDuration: recording.pendingDuration,
            canBeginRecording: recording.canBegin, isEnhancing: enhancementTask != nil)
        if clearUndo != nil { surface.clearKey?.updateTitle("復原") }
        if let began = recordingBegan { surface.updateTime(Int(Date().timeIntervalSince(began))) }
    }

    private func observeKey() {
        recording.observe(.key)
        recording.observe(.document(textDocumentProxy.documentIdentifier))
        #if SAYIT_EXPERIMENT
        experiment.keyboardKeyPressed()
        #endif
    }

    @objc private func globePressed(_ button: UIButton) { observeKey() }

    private func perform(_ action: KeyboardSurface.Action) {
        observeKey()
        if UserDefaults(suiteName: RecordPreferences.group)?.object(forKey: "hapticFeedback") as? Bool ?? true {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
        }
        notice = nil
        switch action {
        case .period, .text, .delete, .cursor, .returnKey, .microphone, .insert: clearUndo = nil
        default: break
        }
        switch action {
        case .period:
            let proxy = textDocumentProxy
            revalidateVoiceComma()
            let replace = voiceComma != nil
            voiceComma = nil
            if replace { proxy.deleteBackward() }
            proxy.insertText("。")
        case .text(let text):
            voiceComma = nil
            textDocumentProxy.insertText(text)
            if isShifted { isShifted = false; render() }
        case .delete: voiceComma = nil; textDocumentProxy.deleteBackward()
        case .clearOrUndo:
            voiceComma = nil
            let proxy = textDocumentProxy
            if clearUndo != nil {
                validateClearUndo()
                let text = clearUndo?.text
                clearUndo = nil
                if let text { proxy.insertText(text) }
            } else {
                clearUndo = ClearUndo(document: proxy.documentIdentifier, selected: proxy.selectedText,
                                      after: proxy.documentContextAfterInput,
                                      read: { proxy.documentContextBeforeInput }, delete: { proxy.deleteBackward() })
            }
        case .cursor(let offset): voiceComma = nil; textDocumentProxy.adjustTextPosition(byCharacterOffset: offset)
        case .returnKey:
            voiceComma = nil
            #if SAYIT_EXPERIMENT
            experiment.measureReturn { self.textDocumentProxy.insertText("\n") }
            #else
            textDocumentProxy.insertText("\n")
            #endif
        case .mode(let value): mode = value; render()
        case .shift: isShifted.toggle(); render()
        case .characters(let value): characterPage = value; isShifted = false; render()
        case .microphone:
            if recording.state == .recording { capture.stop(reason: .userStop) }
            else { requestRecording() }
        case .retry:
            guard let file = recording.audioURL, recording.pendingDuration != nil else { return }
            prepare(.retry(file))
        case .cancel: invalidate(reason: .cancelled); render()
        case .insert: insertResult(); render()
        case .typing: mode = .typing; render()
        case .openApp:
            var responder = next
            while let current = responder {
                if let application = current as? UIApplication {
                    application.open(URL(string: "sayit://open")!, options: [:]) { success in
                        #if SAYIT_EXPERIMENT
                        print(success ? "開啟 SayIt：成功" : "開啟 SayIt：失敗")
                        #endif
                    }
                    return
                }
                responder = current.next
            }
            #if SAYIT_EXPERIMENT
            print("開啟 SayIt：找不到 UIApplication")
            #endif
        case .hideKeyboard: dismissKeyboard()
        case .acceptConsent: answer(true)
        case .dismissConsent: answer(false)
        }
    }

    private func requestRecording() {
        guard recording.canBegin else { mode = .voice; render(); return }
        prepare(.record)
    }

    private func prepare(_ action: SpeechRequest.Action) {
        invalidate(reason: .pageHidden)
        mode = .voice
        refreshEnvironment()
        if case .record = action, issue != nil { render(); return }
        do { resume(try SpeechRequest(action, store: store)) }
        catch { notice = error.localizedDescription; render() }
    }

    private func answer(_ agreed: Bool) {
        guard var request = speech else { return }
        speech = nil
        do {
            if try request.answer(agreed) { resume(request) }
            else { render() }
        } catch { notice = error.localizedDescription; render() }
    }

    private func resume(_ request: SpeechRequest) {
        speech = request
        guard request.prompt == nil else { render(); return }
        switch request.action {
        case .retry:
            recordDurationMs = recording.sampleCount * 1000 / RecordingSession.sampleRate
            upload(id: UUID())
        case .record:
            beginRecording(source: request.source)
        }
    }

    private func beginRecording(source: SyncSource) {
        let id = UUID()
        guard recording.begin(id: id, source: source, documentIdentifier: textDocumentProxy.documentIdentifier) else {
            notice = recording.lastError
            render()
            return
        }
        recordingBegan = nil
        render()
        capture.start(id: id)
    }

    private func invalidate(reason: RecordingEndReason) {
        speech = nil
        enhancementNotice = nil
        enhancementNoticeUntil = nil
        if reason == .cancelled { recording.cancel() } else { recording.preserve() }
        enhancementTask?.cancel(); enhancementTask = nil
        uploadTask?.cancel(); uploadTask = nil
        recordingBegan = nil
        capture.stop(reason: reason)
    }

    private func finish(id: UUID, reason: RecordingEndReason) {
        guard recording.id == id else { return }
        recordDurationMs = recording.sampleCount * 1000 / RecordingSession.sampleRate
        recordingBegan = nil
        guard let file = recording.finish(id: id, reason: reason) else {
            if case .failure(let message) = reason {
                microphoneDenied = KeyboardPresentation.isMicrophoneDenied(message)
                notice = message
            } else { notice = "\(reason.message)，未送出" }
            refreshEnvironment(); render()
            return
        }
        refreshEnvironment(); render()
        recordMemory("VAD 前")
        Task { [weak self] in
            let result: Result<[Range<Int>]?, Error>
            do {
                result = .success(try await SpeechTrim.analyze(file, onFirstWindow: { [weak self] in
                    Task { @MainActor in self?.recordMemory("VAD 第一窗") }
                }))
            } catch { result = .failure(error) }
            guard let self else { return }
            self.recordMemory("VAD 後")
            self.upload(id: id, reason: reason, analysis: result)
        }
    }

    private func upload(id: UUID, reason: RecordingEndReason? = nil, analysis: Result<[Range<Int>]?, Error>? = nil) {
        if analysis != nil { guard recording.id == id, recording.state == .transcribing else { return } }
        guard let speech else { return }
        do {
            transcribeBegan = Date()
            uploadTask = try recording.upload(id: id, hasFullAccess: hasFullAccess,
                read: speech.read, network: network, snapshot: speech.snapshot,
                onStage: recordMemory, analysis: analysis) { [weak self] data, response, error in
                Task { @MainActor [weak self] in
                    guard let self, self.recording.id == id else { return }
                    self.uploadTask = nil
                    if let error {
                        let code = (error as NSError).code
                        if code == NSURLErrorTimedOut { self.recording.fail(id: id, reason: .timeout) }
                        else {
                            self.recording.preserve()
                            self.notice = GroqTranscription.networkMessage(error)
                        }
                    } else if let http = response as? HTTPURLResponse, let data {
                        if http.statusCode == 401 { self.recording.fail(id: id, reason: .unauthorized) }
                        else if http.statusCode == 429 { self.recording.fail(id: id, reason: .rateLimited) }
                        else {
                            do {
                                let text = try GroqTranscription.readResponse(data: data, status: http.statusCode)
                                self.enhance(text: RepeatedSentence.drop(text, recordingDurationMs: self.recordDurationMs), id: id)
                            } catch {
                                if error.localizedDescription == "未辨識到文字，請重新錄音" {
                                    self.recording.fail(id: id, reason: .noSpeech)
                                } else { self.recording.preserve(); self.notice = error.localizedDescription }
                            }
                        }
                    } else { self.recording.preserve(); self.notice = "未取得 Groq 回應，請重新錄音" }
                    self.refreshEnvironment()
                    self.render()
                }
            }
            if uploadTask != nil && reason == .timeLimit { notice = "已錄滿 10 分鐘，已自動送出" }
            refreshEnvironment()
            render()
        } catch {
            invalidate(reason: .pageHidden)
            notice = error.localizedDescription
            refreshEnvironment()
            render()
        }
    }

    private func enhance(text: String, id: UUID) {
        guard let speech else { return }
        let transcribeMs = Int(Date().timeIntervalSince(transcribeBegan) * 1000)
        let enhanceBegan = Date()
        enhancementTask = Task { @MainActor [weak self] in
            guard let self else { return }
            var readFailure: Error?
            let result = await TextEnhancement.process(raw: text, snapshot: speech.snapshotResult, hasSync: speech.hasSync,
                forceTraditional: UserDefaults(suiteName: RecordPreferences.group).map { RecordPreferences(defaults: $0).forcesTraditionalChinese } ?? false,
                read: { account in
                    do { return try speech.read(account) }
                    catch { readFailure = error; throw error }
                },
                isCurrent: { self.recording.id == id }, hasFullAccess: { self.hasFullAccess })
            guard self.recording.id == id else { return }
            self.enhancementTask = nil
            if let readFailure, speech.shouldPreserveRecording(after: readFailure) {
                self.recording.preserve()
                self.notice = readFailure.localizedDescription
                self.render()
                return
            }
            self.recording.observe(.document(self.textDocumentProxy.documentIdentifier))
            guard self.recording.receive(id: id, text: result.text,
                documentIdentifier: self.textDocumentProxy.documentIdentifier,
                hasSelection: !(self.textDocumentProxy.selectedText ?? "").isEmpty) else { return }
            let record = LocalRecord(id: id, createdAt: Date(), rawText: result.rawText,
                finalText: result.text, wasEnhanced: result.reason == nil,
                recordMs: self.recordDurationMs, transcribeMs: transcribeMs,
                enhanceMs: result.reason == nil ? Int(Date().timeIntervalSince(enhanceBegan) * 1000) : nil)
            self.recordWriter.enqueue(record) { [weak self] failure in
                guard let failure else { return }
                Task { @MainActor [weak self] in
                    self?.enhancementNotice = failure
                    self?.enhancementNoticeUntil = Date().addingTimeInterval(4)
                    self?.render()
                }
            }
            if let reason = result.reason {
                self.enhancementNotice = "未整理：\(reason)"
                self.enhancementNoticeUntil = Date().addingTimeInterval(4)
            }
            if self.recording.state == .readyToInsert(automatically: true) {
                self.insertResult()
            }
            self.refreshEnvironment()
            self.render()
        }
    }

    private func recordMemory(_ stage: String) {
        guard let directory = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: RecordPreferences.group) else { return }
        let file = directory.appendingPathComponent("recording-memory.log")
        let line = Data("\(Date().timeIntervalSince1970) \(stage) available=\(os_proc_available_memory())\n".utf8)
        if FileManager.default.fileExists(atPath: file.path) {
            guard let handle = try? FileHandle(forWritingTo: file) else { return }
            defer { try? handle.close() }
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: line)
        } else { try? line.write(to: file) }
    }

    private func insertResult() {
        recording.insertResult { text in
            let proxy = self.textDocumentProxy
            let document = proxy.documentIdentifier
            let previous = proxy.documentContextBeforeInput
            proxy.insertText(text)
            self.voiceComma = VoiceComma(document: document, text: text, previous: previous,
                                         after: proxy.documentContextBeforeInput)
            UserDefaults(suiteName: RecordPreferences.group)?.set(UUID().uuidString, forKey: "lastVoiceInsertionID")
        }
    }

    private func validateClearUndo() {
        guard let clearUndo else { return }
        let proxy = textDocumentProxy
        if !clearUndo.matches(document: proxy.documentIdentifier, before: proxy.documentContextBeforeInput,
                              after: proxy.documentContextAfterInput, selected: proxy.selectedText) {
            self.clearUndo = nil
        }
    }

    private func revalidateVoiceComma() {
        let proxy = textDocumentProxy
        voiceComma = voiceComma?.revalidated(document: proxy.documentIdentifier,
            before: proxy.documentContextBeforeInput, selected: proxy.selectedText)
    }

    override func textWillChange(_ textInput: UITextInput?) {
        super.textWillChange(textInput)
        #if SAYIT_EXPERIMENT
        if isViewLoaded { experiment.record(.textWillChange) }
        #endif
    }
    override func textDidChange(_ textInput: UITextInput?) {
        super.textDidChange(textInput)
        revalidateVoiceComma()
        validateClearUndo()
        recording.observe(.text)
        recording.observe(.document(textDocumentProxy.documentIdentifier))
        surface.updateReturnTitle(KeyboardPresentation.returnTitle(rawValue: textDocumentProxy.returnKeyType?.rawValue))
        #if SAYIT_EXPERIMENT
        if isViewLoaded { experiment.record(.textDidChange) }
        #endif
    }
    override func selectionWillChange(_ textInput: UITextInput?) {
        super.selectionWillChange(textInput)
        #if SAYIT_EXPERIMENT
        if isViewLoaded { experiment.record(.selectionWillChange) }
        #endif
    }
    override func selectionDidChange(_ textInput: UITextInput?) {
        super.selectionDidChange(textInput)
        revalidateVoiceComma()
        validateClearUndo()
        recording.observe(.selection)
        recording.observe(.document(textDocumentProxy.documentIdentifier))
        surface.updateReturnTitle(KeyboardPresentation.returnTitle(rawValue: textDocumentProxy.returnKeyType?.rawValue))
        #if SAYIT_EXPERIMENT
        if isViewLoaded { experiment.record(.selectionDidChange) }
        #endif
    }
}
