#if SAYIT_EXPERIMENT
import UIKit
import Network

/// 只活在這次鍵盤 controller；文字面板不寫磁碟、不傳送診斷。
@MainActor
final class KeyboardExperiment {
    private unowned let controller: UIInputViewController
    private let panel = UIStackView()
    private let textView = UITextView()
    private let monitor = NWPathMonitor()
    private var callbacks = ExperimentCallbacks()
    private var snapshot = "尚未讀取"
    private var captureFailure = "尚無失敗"
    private var pathHistory: [String] = []
    private var settingsHistory: [String] = []
    private var nextSettingsMethod = 0
    private var returnHistory = "尚未按換行"

    init(controller: UIInputViewController) {
        self.controller = controller
        panel.axis = .vertical
        panel.backgroundColor = .systemBackground
        panel.spacing = 4
        panel.isHidden = true
        panel.translatesAutoresizingMaskIntoConstraints = false
        textView.isEditable = false
        textView.isSelectable = false
        textView.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        textView.backgroundColor = .systemBackground
        let rows = [
            [button("關閉") { [weak self] in self?.panel.isHidden = true },
             button("讀取") { [weak self] in self?.read() },
             button("歸零") { [weak self] in self?.callbacks.reset(); self?.render() }],
            [button("觀察宿主點游標") { [weak self] in self?.callbacks.segment = .host; self?.render() },
             button("開設定") { [weak self] in self?.openSettings() }],
            [button("目視：有跳轉") { [weak self] in self?.recordSettingsObservation("有跳轉") },
             button("目視：未跳轉") { [weak self] in self?.recordSettingsObservation("未跳轉") }],
        ]
        for buttons in rows {
            let row = UIStackView(arrangedSubviews: buttons)
            row.distribution = .fillEqually
            row.heightAnchor.constraint(equalToConstant: 30).isActive = true
            panel.addArrangedSubview(row)
        }
        panel.addArrangedSubview(textView)
        controller.view.addSubview(panel)
        NSLayoutConstraint.activate([
            panel.leadingAnchor.constraint(equalTo: controller.view.leadingAnchor, constant: 8),
            panel.trailingAnchor.constraint(equalTo: controller.view.trailingAnchor, constant: -8),
            panel.topAnchor.constraint(equalTo: controller.view.topAnchor, constant: 8),
            panel.bottomAnchor.constraint(equalTo: controller.view.bottomAnchor, constant: -8),
        ])
        monitor.pathUpdateHandler = { [weak self] path in
            let time = Date()
            let status: String
            switch path.status {
            case .satisfied: status = "satisfied"
            case .unsatisfied: status = "unsatisfied"
            case .requiresConnection: status = "requiresConnection"
            @unknown default: status = "unknown（\(path.status)）"
            }
            Task { @MainActor [weak self] in
                self?.pathHistory.append("\(Self.timestamp(time)) \(status)")
                self?.render()
            }
        }
        monitor.start(queue: DispatchQueue(label: "tw.jackle.sayit.experiment.path"))
    }

    deinit { monitor.cancel() }

    func makeToggleButton() -> UIButton {
        button("實驗") { [weak self] in
            guard let self else { return }
            self.panel.isHidden = false
            self.controller.view.bringSubviewToFront(self.panel)
            self.read()
        }
    }

    func keyboardKeyPressed() { callbacks.segment = .keyboard }

    func record(_ event: ExperimentCallbacks.Event) {
        callbacks.record(event, at: Date())
        render()
    }

    func recordCaptureFailure(_ reason: String) {
        captureFailure = "\(Self.timestamp(Date()))\n\(reason)"
        render()
    }

    func measureReturn(_ action: () -> Void) {
        let proxy = controller.textDocumentProxy
        let before = proxy.documentContextBeforeInput
        let after = proxy.documentContextAfterInput
        let document = proxy.documentIdentifier
        let rawType = proxy.returnKeyType.map { String($0.rawValue) } ?? "nil"
        let time = Self.timestamp(Date())
        action()
        let comparison = { [weak self] () -> String in
            guard let self else { return "鍵盤已離開" }
            let current = self.controller.textDocumentProxy
            return "BeforeInput：\(ExperimentDiagnostics.contextDifference(before: before, after: current.documentContextBeforeInput))\nAfterInput：\(ExperimentDiagnostics.contextDifference(before: after, after: current.documentContextAfterInput))\ndocumentIdentifier：\(document) → \(current.documentIdentifier)"
        }
        let immediate = comparison()
        returnHistory = "\(time) returnKeyType=\(rawType)\n按鍵即時：\n\(immediate)\n下一個 main loop：等待"
        render()
        DispatchQueue.main.async { [weak self] in
            self?.returnHistory = "\(time) returnKeyType=\(rawType)\n按鍵即時：\n\(immediate)\n下一個 main loop（可能仍未反映宿主）：\n\(comparison())"
            self?.render()
        }
    }

    private func read() {
        let key = ExperimentDiagnostics.keySummary(Result { try SharedKeychain().read(.apiKey) })
        let proxy = controller.textDocumentProxy
        snapshot = """
        讀取時間：\(Self.timestamp(Date()))；完整取用=\(controller.hasFullAccess)
        ① 金鑰：\(key)
        ② documentContextBeforeInput：\(ExperimentDiagnostics.lengthSummary(proxy.documentContextBeforeInput))
        documentContextAfterInput：\(ExperimentDiagnostics.lengthSummary(proxy.documentContextAfterInput))
        documentIdentifier：\(proxy.documentIdentifier)
        ③ selectedText：\(ExperimentDiagnostics.lengthSummary(proxy.selectedText))
        ④ \(SyncProbe.read(group: Bundle.main.object(forInfoDictionaryKey: "SayItKeychainAccessGroup") as! String))
        """
        render()
    }

    private func openSettings() {
        let method = nextSettingsMethod
        nextSettingsMethod = (method + 1) % 2
        let url = URL(string: UIApplication.openSettingsURLString)!
        if method == 0 {
            settingsHistory.append("\(Self.timestamp(Date())) extensionContext.open：等待回傳；跳轉待目視")
            if let context = controller.extensionContext {
                context.open(url) { [weak self] accepted in
                    Task { @MainActor [weak self] in
                        self?.settingsHistory.append("\(Self.timestamp(Date())) extensionContext.open 回傳=\(accepted)")
                        self?.render()
                    }
                }
            } else {
                settingsHistory.append("extensionContext=nil；未呼叫")
            }
        } else {
            settingsHistory.append("\(Self.timestamp(Date())) responder openURL（已棄用的負向對照）：跳轉待目視")
            var responder: UIResponder? = controller
            var result = "找不到回應公開 openURL 的 UIApplication；未呼叫"
            while let current = responder {
                if let application = current as? UIApplication {
                    result = "接收者=\(type(of: application))；openURL 回傳=\(application.openURL(url))"
                    break
                }
                responder = current.next
            }
            settingsHistory.append(result)
        }
        render()
    }

    private func recordSettingsObservation(_ observation: String) {
        settingsHistory.append("\(Self.timestamp(Date())) 上一個嘗試的目視結果：\(observation)")
        render()
    }

    private func render() {
        // 面板開啟後才更新文字；監測與計數仍持續，關閉不影響原鍵盤。
        guard !panel.isHidden else { return }
        var lines = ["SayIt 2a 實驗（僅記憶體；重建鍵盤會清空）", snapshot,
                     "④ 回呼；目前段：\(callbacks.segment.rawValue)",
                     "分段是手動觀察條件，不是通知來源證明。原鍵盤任一按鍵切回本鍵盤段；宿主測試請先歸零→觀察宿主點游標→直接點宿主→讀取。"]
        for segment in ExperimentCallbacks.Segment.allCases {
            lines.append(segment.rawValue)
            for event in ExperimentCallbacks.Event.allCases {
                let counter = callbacks.counter(event, in: segment)
                lines.append("\(event.rawValue)：\(counter.count)；最後=\(counter.lastTime.map(Self.timestamp) ?? "無")")
            }
        }
        lines += ["⑤ 設定：下一次=\(nextSettingsMethod == 0 ? "extensionContext.open" : "responder openURL")",
                  "每按一次只測一種；返回鍵盤先記目視結果、截圖，再按第二次。API 回傳與實際跳轉分開。",
                  settingsHistory.isEmpty ? "尚未嘗試" : settingsHistory.joined(separator: "\n"),
                  "⑥ WebKit 收音失敗（錯誤名稱: 訊息原文）", captureFailure,
                  "⑦ NWPathMonitor（最後一筆為目前狀態；時間為回呼時間）",
                  pathHistory.isEmpty ? "等待首次回報" : pathHistory.joined(separator: "\n"),
                  "⑧ 尺寸（本次顯示）：view.bounds=\(controller.view.bounds)",
                  "inputView 高度=\(controller.inputView.map { String(describing: $0.bounds.height) } ?? "nil")；safeArea=\(controller.view.safeAreaInsets)",
                  "⑨ 目前 returnKeyType=\(controller.textDocumentProxy.returnKeyType.map { String($0.rawValue) } ?? "nil")",
                  returnHistory, "context 差異只比字元長度與相等性；是否換行／送出／搜尋請目視記錄。"]
        textView.text = lines.joined(separator: "\n\n")
    }

    private static func timestamp(_ date: Date) -> String {
        date.formatted(.iso8601.year().month().day().time(includingFractionalSeconds: true).timeZone(separator: .colon))
    }

    private func button(_ title: String, action: @escaping () -> Void) -> UIButton {
        let button = UIButton(type: .system)
        button.setTitle(title, for: .normal)
        button.titleLabel?.font = .systemFont(ofSize: 13)
        button.addAction(UIAction { _ in action() }, for: .touchUpInside)
        return button
    }
}
#endif
