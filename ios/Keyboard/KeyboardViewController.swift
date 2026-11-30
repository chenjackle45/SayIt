import UIKit
import Security

@MainActor
final class KeyboardViewController: UIInputViewController {
    private let capture = WebAudioCapture()
    private let keychain = SharedKeychain()
    private var recording = RecordingSession()
    private let network: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForResource = 30
        return URLSession(configuration: configuration)
    }()
    private var uploadTask: URLSessionDataTask?
    private let credentialLabel = UILabel()
    private let statusLabel = UILabel()
    private let resultLabel = UILabel()
    private var startButton: UIButton!
    private var insertButton: UIButton!
    private let globeButton = UIButton(type: .system)
    private var consentRow: UIStackView!
    #if SAYIT_EXPERIMENT
    private lazy var experiment = KeyboardExperiment(controller: self)
    #endif

    override func viewDidLoad() {
        super.viewDidLoad()

        statusLabel.text = "已停止"
        for label in [credentialLabel, statusLabel, resultLabel] {
            label.font = .monospacedDigitSystemFont(ofSize: 12, weight: .regular)
            label.numberOfLines = 2
            label.adjustsFontSizeToFitWidth = true
        }
        capture.onStatus = { [weak self] status in self?.statusLabel.text = status }
        #if SAYIT_EXPERIMENT
        capture.onExperimentFailure = { [weak self] reason in self?.experiment.recordCaptureFailure(reason) }
        #endif
        capture.onStarted = { [weak self] id, rate in self?.recording.started(id: id, sampleRate: rate) }
        capture.onPCM = { [weak self] id, chunk in
            guard let self else { return }
            if !self.recording.append(id: id, chunk: chunk) { self.capture.stop(reason: .timeLimit) }
        }
        capture.onEnd = { [weak self] id, reason in self?.finish(id: id, reason: reason) }
        capture.onUnavailable = { [weak self] message in
            self?.fail("已停止本機處理：\(message)；已送出的請求無法撤回")
        }
        startButton = makeButton("🎙 錄音") { [weak self] in self?.requestRecording() }
        insertButton = makeButton("插入") { [weak self] in
            guard let self, let id = self.recording.id,
                  let text = self.recording.consume(id: id) else { return }
            // MainActor 上先消費再插入，中間沒有 await；插入當下游標。
            self.textDocumentProxy.insertText(text)
            self.resultLabel.text = nil
            self.insertButton.isEnabled = false
            self.statusLabel.text = "已插入"
        }
        insertButton.isEnabled = false
        let recordingControls = UIStackView(arrangedSubviews: [
            startButton,
            makeButton("停止") { [weak self] in self?.capture.stop(reason: .userStop) },
            makeButton("取消") { [weak self] in
                self?.invalidate(reason: .cancelled)
                self?.statusLabel.text = "已取消本機處理；已送出的請求無法撤回"
            },
        ])
        // 沒有完整存取就不載入收音頁，本機字元鍵盤不受 WebKit 影響（4.4.1）。
        if hasFullAccess { capture.attach(to: view) }

        let characters = UIStackView(arrangedSubviews: [
            makeButton("測試") { [weak self] in self?.textDocumentProxy.insertText("測試") },
            makeButton("SayIt") { [weak self] in self?.textDocumentProxy.insertText("SayIt") },
            insertButton,
        ])
        #if SAYIT_EXPERIMENT
        characters.addArrangedSubview(experiment.makeToggleButton())
        #endif
        globeButton.setImage(UIImage(systemName: "globe"), for: .normal)
        globeButton.accessibilityLabel = "下一個鍵盤"
        globeButton.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)
        let controls = UIStackView(arrangedSubviews: [
            globeButton,
            makeButton("空白") { [weak self] in self?.textDocumentProxy.insertText(" ") },
            makeButton("刪除") { [weak self] in self?.textDocumentProxy.deleteBackward() },
            makeButton("換行") { [weak self] in self?.textDocumentProxy.insertText("\n") },
        ])
        // 鍵盤 extension 內 UIAlertController 不保證能顯示，同意改在鍵盤內嵌兩顆鍵。
        consentRow = UIStackView(arrangedSubviews: [
            makeButton("同意傳送 Groq 並錄音") { [weak self] in self?.acceptConsent() },
            makeButton("取消") { [weak self] in
                self?.consentRow.isHidden = true
                self?.statusLabel.text = "未同意，不會錄音"
            },
        ])
        consentRow.isHidden = true
        for row in [consentRow!, recordingControls, characters, controls] {
            row.distribution = .fillEqually
            row.spacing = 8
        }
        let keyboard = UIStackView(arrangedSubviews: [credentialLabel, statusLabel, resultLabel, consentRow!, recordingControls, characters, controls])
        keyboard.axis = .vertical
        keyboard.distribution = .fillEqually
        keyboard.spacing = 8
        keyboard.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(keyboard)
        // 多一列同意鍵時維持可點的列高。
        let height = view.heightAnchor.constraint(equalToConstant: 300)
        height.priority = .defaultHigh
        NSLayoutConstraint.activate([
            height,
            keyboard.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 8),
            keyboard.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -8),
            keyboard.topAnchor.constraint(equalTo: view.topAnchor, constant: 8),
            keyboard.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -8),
        ])
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        // 只記上次確認已開；寫入失敗不影響本機按鍵，也不抹除舊紀錄。
        SharedKeychain.confirmFullAccess(hasFullAccess: hasFullAccess, at: Date(), write: keychain.write)
        refreshCredentials()
    }

    override func viewWillDisappear(_ animated: Bool) {
        invalidate(reason: .keyboardHidden)
        super.viewWillDisappear(animated)
    }

    override func viewWillLayoutSubviews() {
        super.viewWillLayoutSubviews()
        globeButton.isHidden = !needsInputModeSwitchKey
    }

    private func refreshCredentials() {
        let keyStatus: String
        do { keyStatus = try keychain.read(.apiKey) == nil ? "未設定" : "已設定" }
        catch { keyStatus = error.localizedDescription }
        let sentinelStatus: String
        do {
            if let value = try keychain.read(.sentinel) {
                sentinelStatus = value == SharedKeychain.sentinelValue ? "一致（OSStatus=0）" : "內容不一致（OSStatus=0）"
            } else { sentinelStatus = "未寫入（OSStatus=\(errSecItemNotFound)）" }
        } catch { sentinelStatus = error.localizedDescription }
        credentialLabel.text = "金鑰：\(keyStatus)；哨兵：\(sentinelStatus)"
    }

    private func requestRecording() {
        guard hasFullAccess else {
            statusLabel.text = "未開完整存取，請至設定開啟；本機按鍵仍可使用"
            refreshCredentials()
            return
        }
        do {
            guard try keychain.read(.apiKey) != nil else {
                statusLabel.text = "未設定 Groq 金鑰，請先在主 App 儲存"
                return
            }
            if try keychain.read(.consent) == "agreed" { beginRecording(); return }
        } catch { statusLabel.text = error.localizedDescription; return }
        statusLabel.text = "錄音會傳送到 Groq 轉成文字；可在主 App 撤回同意"
        consentRow.isHidden = false
    }

    private func acceptConsent() {
        consentRow.isHidden = true
        do {
            try keychain.write("agreed", for: .consent)
            // 重跑守衛：同意列顯示期間完整取用或金鑰可能已變。
            requestRecording()
        } catch { statusLabel.text = error.localizedDescription }
    }

    private func beginRecording() {
        invalidate(reason: .cancelled)
        let id = UUID()
        recording.begin(id: id)
        startButton.isEnabled = false
        capture.start(id: id)
    }

    private func invalidate(reason: RecordingEndReason) {
        consentRow.isHidden = true
        recording.cancel()
        uploadTask?.cancel()
        uploadTask = nil
        resultLabel.text = nil
        insertButton.isEnabled = false
        capture.stop(reason: reason)
        startButton.isEnabled = true
    }

    private func finish(id: UUID, reason: RecordingEndReason) {
        guard recording.id == id else { return }
        let wav = recording.finish(id: id, reason: reason)
        startButton.isEnabled = true
        guard let wav else {
            invalidate(reason: reason)
            if reason == .timeLimit { statusLabel.text = "已達上限、未送出" }
            else if reason == .userStop { statusLabel.text = "沒有錄到音訊，未送出" }
            else { statusLabel.text = "已停止：\(reason.message)，未送出" }
            return
        }
        // 每次送出前重新讀取完整存取、同意與金鑰，不沿用錄音前的快照。
        guard hasFullAccess else { fail("未開完整存取，未送出"); return }
        do {
            guard try keychain.read(.consent) == "agreed" else { fail("傳送同意已撤回，未送出"); return }
            guard let key = try keychain.read(.apiKey) else { fail("未設定 Groq 金鑰，未送出"); return }
            let request = GroqTranscription.makeRequest(wav: wav, key: key)
            statusLabel.text = "正在傳送至 Groq；已送出的請求無法撤回"
            uploadTask = network.dataTask(with: request) { [weak self] data, response, error in
                Task { @MainActor [weak self] in
                    guard let self, self.recording.id == id else { return }
                    self.uploadTask = nil
                    if let error { self.fail(GroqTranscription.networkMessage(error)); return }
                    do {
                        let text = try GroqTranscription.readResponse(data: data!, status: (response as! HTTPURLResponse).statusCode)
                        guard self.recording.receive(id: id, text: text) else { return }
                        self.resultLabel.text = text
                        self.insertButton.isEnabled = true
                        self.statusLabel.text = "轉文字完成，按插入寫到當下游標"
                    } catch { self.fail(error.localizedDescription) }
                }
            }
            uploadTask?.resume()
        } catch { fail(error.localizedDescription) }
    }

    private func fail(_ message: String) {
        invalidate(reason: .cancelled)
        statusLabel.text = message
    }

    private func makeButton(_ title: String, action: @escaping () -> Void) -> UIButton {
        let button = UIButton(type: .system)
        button.setTitle(title, for: .normal)
        #if SAYIT_EXPERIMENT
        button.addAction(UIAction { [weak self] _ in
            guard let self else { return }
            self.experiment.keyboardKeyPressed()
            if title == "換行" { self.experiment.measureReturn(action) }
            else { action() }
        }, for: .touchUpInside)
        #else
        button.addAction(UIAction { _ in action() }, for: .touchUpInside)
        #endif
        return button
    }
    #if SAYIT_EXPERIMENT

    override func textWillChange(_ textInput: UITextInput?) {
        super.textWillChange(textInput)
        if isViewLoaded { experiment.record(.textWillChange) }
    }

    override func textDidChange(_ textInput: UITextInput?) {
        super.textDidChange(textInput)
        if isViewLoaded { experiment.record(.textDidChange) }
    }

    override func selectionWillChange(_ textInput: UITextInput?) {
        super.selectionWillChange(textInput)
        if isViewLoaded { experiment.record(.selectionWillChange) }
    }

    override func selectionDidChange(_ textInput: UITextInput?) {
        super.selectionDidChange(textInput)
        if isViewLoaded { experiment.record(.selectionDidChange) }
    }
    #endif
}
