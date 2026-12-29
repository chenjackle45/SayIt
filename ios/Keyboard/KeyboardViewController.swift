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
    private var clearUndo: ClearUndo? { didSet { updateClearTitle() } }
    /// 剛改好的字；游標或內容一變就不能復原。
    private var editUndo: EditReplacement? { didSet { updateClearTitle() } }
    /// 那顆鍵現在寫的是不是「復原」；按下時照寫的做，不會按復原卻變成全刪。
    private var offersEditUndo = false
    private var pressedDocument: UUID?
    /// 已經寫進輸入框、還在等確認的修改。
    private var writing: EditReplacement?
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
                self.recording.observe(.document(self.inputDocument))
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
        editUndo = nil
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
            canBeginRecording: recording.canBegin, isEnhancing: enhancementTask != nil,
            editingCharacters: recording.editTarget?.text.count)
        updateClearTitle()
        if let began = recordingBegan { surface.updateTime(Int(Date().timeIntervalSince(began))) }
    }

    private func updateClearTitle() {
        // 網頁會晚一拍才送來游標移動途中的內容，一時對不上不能就此收掉復原，所以每次重新比對
        offersEditUndo = editUndo.map(isWritten) ?? false
        surface.clearKey?.updateTitle(clearUndo == nil && !offersEditUndo ? "全刪" : "復原")
    }

    private var currentSelection: SelectionReading {
        let proxy = textDocumentProxy
        return SelectionReading(selected: proxy.selectedText, before: proxy.documentContextBeforeInput, after: proxy.documentContextAfterInput)
    }

    /// 輸入框的編號；輸入框被收走時系統給空值，不能直接讀屬性。
    private var inputDocument: UUID? { (textDocumentProxy as? NSObject).flatMap(KeyboardPresentation.documentIdentifier) }

    private func observeKey() {
        recording.observe(.key)
        recording.observe(.document(inputDocument))
        #if SAYIT_EXPERIMENT
        experiment.keyboardKeyPressed()
        #endif
    }

    @objc private func globePressed(_ button: UIButton) { observeKey() }

    private func perform(_ action: KeyboardSurface.Action) {
        if writing != nil {
            // 確認寫完要把游標退一格再移回來，這時打的字會落在錯的位置
            switch action {
            case .hideKeyboard, .openApp: break
            default: return
            }
        }
        observeKey()
        if UserDefaults(suiteName: RecordPreferences.group)?.object(forKey: "hapticFeedback") as? Bool ?? true {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
        }
        notice = nil
        switch action {
        case .period, .text, .delete, .cursor, .returnKey, .microphone, .insert: clearUndo = nil; editUndo = nil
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
            if offersEditUndo, let undo = editUndo {
                let allowed = isWritten(undo)
                editUndo = nil
                if allowed { undo.undo(delete: { proxy.deleteBackward() }, insert: { proxy.insertText($0) }) }
            } else if clearUndo != nil {
                validateClearUndo()
                let text = clearUndo?.text
                clearUndo = nil
                if let text { proxy.insertText(text) }
            } else {
                editUndo = nil
                clearUndo = ClearUndo(document: inputDocument, selected: proxy.selectedText,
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
            prepare(.retry(file), selection: recording.editTarget.map { .complete($0) } ?? .none)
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
        pressedDocument = inputDocument
        prepare(.record, selection: currentSelection)
    }

    /// `selection` 是按下當時選的字；同意視窗開著時改選別的不算。
    private func prepare(_ action: SpeechRequest.Action, selection: SelectionReading) {
        invalidate(reason: .pageHidden)
        mode = .voice
        refreshEnvironment()
        if case .record = action, issue != nil { render(); return }
        do { resume(try SpeechRequest(action, store: store, selection: selection)) }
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
            beginRecording(source: request.source, editTarget: request.editTarget)
        }
    }

    private func beginRecording(source: SyncSource, editTarget: EditTarget?) {
        let id = UUID()
        // 選的字屬於按麥克風時的輸入框；同意視窗開著時換了輸入框，就不能自動換上去
        guard recording.begin(id: id, source: source, documentIdentifier: editTarget == nil ? inputDocument : pressedDocument, editTarget: editTarget) else {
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
        writing = nil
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
                read: speech.read, network: network, snapshot: speech.transcriptionSnapshot,
                onStage: recordMemory, analysis: analysis) { [weak self] data, response, error in
                Task { @MainActor [weak self] in
                    guard let self, self.recording.id == id else { return }
                    self.uploadTask = nil
                    LastError.record("語音轉文字", status: (response as? HTTPURLResponse)?.statusCode, error: error)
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
                                self.enhance(text: text, id: id)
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

    /// 說的是修改指令：請整理服務改好選取的字。失敗時原文不動，錄音留著。
    private func editSelection(instruction raw: String, id: UUID, speech: SpeechRequest) {
        let transcribeMs = Int(Date().timeIntervalSince(transcribeBegan) * 1000)
        let editBegan = Date()
        enhancementTask = Task { @MainActor [weak self] in
            guard let self else { return }
            let instruction = await TextEnhancement.transcript(raw, snapshot: speech.snapshot, hasSync: speech.usesTranscriptLocale,
                forceTraditional: UserDefaults(suiteName: RecordPreferences.group).map { RecordPreferences(defaults: $0).forcesTraditionalChinese } ?? false)
            var edited: String?
            if speech.editTarget != nil {
                do {
                    edited = try await TextEnhancement.edit(instruction: instruction, request: speech,
                        isCurrent: { self.recording.id == id }, hasFullAccess: { self.hasFullAccess })
                } catch {
                    guard self.recording.id == id else { return }
                    self.enhancementTask = nil
                    self.recording.preserve()
                    self.notice = "\(error.localizedDescription)。選取的字沒有變，可重送"
                    self.render()
                    return
                }
            }
            guard self.recording.id == id else { return }
            self.enhancementTask = nil
            self.recording.observe(.document(self.inputDocument))
            guard self.recording.receive(id: id, text: edited ?? instruction,
                documentIdentifier: self.inputDocument, selection: self.currentSelection) else { return }
            if let edited {
                self.save(LocalRecord(id: id, createdAt: Date(), rawText: instruction, finalText: edited, wasEnhanced: true,
                    recordMs: self.recordDurationMs, transcribeMs: transcribeMs,
                    enhanceMs: Int(Date().timeIntervalSince(editBegan) * 1000), isEdit: true))
            } else { self.flash("原本選的字已經不在，這是你說的指令") }
            if self.recording.state == .readyToInsert(automatically: true) { self.insertResult() }
            self.refreshEnvironment()
            self.render()
        }
    }

    private func flash(_ message: String) {
        enhancementNotice = message
        enhancementNoticeUntil = Date().addingTimeInterval(4)
    }

    private func save(_ record: LocalRecord) {
        recordWriter.enqueue(record) { [weak self] failure in
            guard let failure else { return }
            Task { @MainActor [weak self] in
                self?.flash(failure)
                self?.render()
            }
        }
    }

    private func enhance(text: String, id: UUID) {
        guard let speech else { return }
        if recording.isEdit { return editSelection(instruction: text, id: id, speech: speech) }
        let transcribeMs = Int(Date().timeIntervalSince(transcribeBegan) * 1000)
        let enhanceBegan = Date()
        enhancementTask = Task { @MainActor [weak self] in
            guard let self else { return }
            var readFailure: Error?
            let result = await TextEnhancement.process(raw: text, snapshot: speech.snapshotResult, hasSync: speech.usesTranscriptLocale,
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
            self.recording.observe(.document(self.inputDocument))
            guard self.recording.receive(id: id, text: result.text,
                documentIdentifier: self.inputDocument,
                hasSelection: !(self.textDocumentProxy.selectedText ?? "").isEmpty) else { return }
            self.save(LocalRecord(id: id, createdAt: Date(), rawText: result.rawText,
                finalText: result.text, wasEnhanced: result.reason == nil,
                recordMs: self.recordDurationMs, transcribeMs: transcribeMs,
                enhanceMs: result.reason == nil ? Int(Date().timeIntervalSince(enhanceBegan) * 1000) : nil))
            if let reason = result.reason { self.flash("未整理：\(reason)") }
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

    /// 換掉選取的字；沒選字就寫在游標處（使用者自己按插入）。確認寫完才刪錄音、給復原。
    private func replaceSelection() {
        guard let result = recording.readyText, let document = inputDocument else { return }
        let proxy = textDocumentProxy
        let target: EditTarget
        // 鍵盤重開過就不知道原本要改哪一段，手上只有指令；拿去蓋掉選取的字會弄丟原文
        if recording.editTarget == nil, currentSelection != .none { return flash("這是你說的指令，先取消選取再插入") }
        switch currentSelection {
        case .incomplete: return flash(SelectionReading.incompleteMessage)
        case .complete(let selected): target = selected
        case .none: target = EditTarget(text: "", before: proxy.documentContextBeforeInput ?? "", after: proxy.documentContextAfterInput ?? "")
        }
        voiceComma = nil
        clearUndo = nil
        let replacement = EditReplacement(document: document, target: target, result: result)
        writing = replacement
        proxy.insertText(result)
        Task { @MainActor [weak self] in
            guard let self else { return }
            // 途中收起鍵盤，游標也要移完，不然會停在少一格的地方
            let isWritten = await replacement.confirm(moveCursor: { if self.inputDocument == document { proxy.adjustTextPosition(byCharacterOffset: $0) } },
                                                          isWritten: { self.isWritten(replacement) })
            guard self.writing == replacement else { return }
            self.writing = nil
            if isWritten {
                self.recording.insertResult(into: document) { _ in }
                self.editUndo = replacement
            } else {
                self.recording.preserve()
                self.notice = EditReplacement.unconfirmedMessage
            }
            self.refreshEnvironment()
            self.render()
        }
    }

    private func isWritten(_ replacement: EditReplacement) -> Bool {
        let proxy = textDocumentProxy
        return replacement.isWritten(document: inputDocument, selected: proxy.selectedText,
            before: proxy.documentContextBeforeInput, after: proxy.documentContextAfterInput)
    }

    private func insertResult() {
        if recording.isEdit { return replaceSelection() }
        recording.insertResult(into: inputDocument) { text in
            let proxy = self.textDocumentProxy
            let document = self.inputDocument
            let previous = proxy.documentContextBeforeInput
            proxy.insertText(text)
            self.voiceComma = VoiceComma(document: document, text: text, previous: previous,
                                         after: proxy.documentContextBeforeInput)
            UserDefaults(suiteName: RecordPreferences.group)?.set(UUID().uuidString, forKey: "lastVoiceInsertionID")
        }
    }

    private func validateClearUndo() {
        updateClearTitle()
        guard let clearUndo else { return }
        let proxy = textDocumentProxy
        if !clearUndo.matches(document: inputDocument, before: proxy.documentContextBeforeInput,
                              after: proxy.documentContextAfterInput, selected: proxy.selectedText) {
            self.clearUndo = nil
        }
    }

    private func revalidateVoiceComma() {
        let proxy = textDocumentProxy
        voiceComma = voiceComma?.revalidated(document: inputDocument,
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
        recording.observe(.document(inputDocument))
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
        recording.observe(.document(inputDocument))
        surface.updateReturnTitle(KeyboardPresentation.returnTitle(rawValue: textDocumentProxy.returnKeyType?.rawValue))
        #if SAYIT_EXPERIMENT
        if isViewLoaded { experiment.record(.selectionDidChange) }
        #endif
    }
}
