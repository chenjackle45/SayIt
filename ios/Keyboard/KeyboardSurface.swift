import UIKit

/// 樣張色票；背景交由 UIInputView 的系統鍵盤材質繪製。
enum KeyboardColors {
    static func color(_ light: UInt32, _ dark: UInt32) -> UIColor {
        UIColor { traits in
            let value = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat((value >> 16) & 255) / 255,
                           green: CGFloat((value >> 8) & 255) / 255,
                           blue: CGFloat(value & 255) / 255, alpha: 1)
        }
    }
    static let key = color(0xfdfcf9, 0x5f5e62)
    static let ink = color(0x1b1a18, 0xf6f5f1)
    static let function = color(0xaeaaa0, 0x3b3a3e)
    static let primary = color(0x1b1a18, 0xf2f0ea)
    static let primaryInk = color(0xfbfaf6, 0x1b1a18)
    static let hint = color(0x36342f, 0xdcdad3)
    static let card = color(0xfbfaf6, 0x2c2b2f)
    static let warning = color(0x6f1d0f, 0xffb4a3)
}

/// 整顆 button 都可點，鍵帽留白不縮小觸控區。
final class KeyboardKey: UIButton {
    let cap = UIView()
    private let caption = UILabel()
    private var repeatTimer: Timer?
    private var action: (() -> Void)?
    private let fill: UIColor
    private let pressedFill: UIColor

    init(_ title: String, symbol: String? = nil, primary: Bool = false,
         function: Bool = false, fontSize: CGFloat = 15, radius: CGFloat = 8,
         repeats: Bool = false, action: @escaping () -> Void) {
        fill = primary ? KeyboardColors.primary : (function ? KeyboardColors.function : KeyboardColors.key)
        pressedFill = primary ? KeyboardColors.hint : (function ? KeyboardColors.key : KeyboardColors.function)
        super.init(frame: .zero)
        self.action = action
        accessibilityLabel = title
        cap.backgroundColor = fill
        cap.layer.cornerRadius = radius
        cap.layer.shadowColor = UIColor.black.cgColor
        cap.layer.shadowOpacity = 0.28
        cap.layer.shadowOffset = CGSize(width: 0, height: 1)
        cap.layer.shadowRadius = 0
        cap.isUserInteractionEnabled = false
        cap.translatesAutoresizingMaskIntoConstraints = false
        addSubview(cap)
        let foreground = primary ? KeyboardColors.primaryInk : KeyboardColors.ink
        caption.text = title
        caption.font = .systemFont(ofSize: fontSize, weight: primary ? .semibold : .regular)
        caption.textColor = foreground
        caption.textAlignment = .center
        caption.adjustsFontSizeToFitWidth = true
        caption.minimumScaleFactor = 0.75
        let content: UIView
        if let symbol {
            let icon = UIImageView(image: UIImage(systemName: symbol))
            icon.tintColor = foreground
            icon.contentMode = .scaleAspectFit
            content = icon
            icon.widthAnchor.constraint(equalToConstant: fontSize + 7).isActive = true
            icon.heightAnchor.constraint(equalToConstant: fontSize + 7).isActive = true
        } else { content = caption }
        content.translatesAutoresizingMaskIntoConstraints = false
        cap.addSubview(content)
        NSLayoutConstraint.activate([
            cap.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 3),
            cap.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -3),
            cap.topAnchor.constraint(equalTo: topAnchor, constant: 5),
            cap.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -5),
            content.centerXAnchor.constraint(equalTo: cap.centerXAnchor),
            content.centerYAnchor.constraint(equalTo: cap.centerYAnchor),
            content.widthAnchor.constraint(lessThanOrEqualTo: cap.widthAnchor, constant: -6),
        ])
        addAction(UIAction(identifier: UIAction.Identifier("keyPress")) { _ in action() }, for: .touchUpInside)
        if repeats {
            let hold = UILongPressGestureRecognizer(target: self, action: #selector(holdKey(_:)))
            hold.minimumPressDuration = 0.4
            addGestureRecognizer(hold)
        }
    }

    override var intrinsicContentSize: CGSize { CGSize(width: 44, height: 44) }
    func updateTitle(_ title: String) {
        caption.text = title
        accessibilityLabel = title
    }
    required init?(coder: NSCoder) { fatalError("僅以程式建立鍵盤") }
    override var isHighlighted: Bool {
        didSet { cap.backgroundColor = isHighlighted ? pressedFill : fill }
    }
    @objc private func holdKey(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began:
            isHighlighted = true
            action?()
            repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.08, repeats: true) { [weak self] _ in self?.action?() }
        case .ended, .cancelled, .failed:
            stopRepeating()
        default: break
        }
    }
    func stopRepeating() {
        repeatTimer?.invalidate()
        repeatTimer = nil
        isHighlighted = false
    }
    deinit { repeatTimer?.invalidate() }
}

@MainActor
final class KeyboardSurface: UIView {
    enum Action {
        case text(String), delete, word, cursor(Int), returnKey, microphone, cancel, insert
        case mode(KeyboardPresentation.Mode), tab(Bool), shift, characters(Int)
        case settings, typing, acceptConsent, dismissConsent
    }
    var onAction: ((Action) -> Void)?
    var onGlobe: ((UIButton) -> Void)?
    #if SAYIT_EXPERIMENT
    var onExperiment: (() -> Void)?
    #endif
    private let stack = UIStackView()
    private var timeLabels: [UILabel] = []
    private var keys: [KeyboardKey] = []
    private var returnKey: KeyboardKey?
    private var isFix = false
    private var page = 0
    private var isShifted = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        stack.axis = .vertical
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 5),
            stack.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -5),
            stack.topAnchor.constraint(equalTo: topAnchor),
            stack.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }
    required init?(coder: NSCoder) { fatalError("僅以程式建立鍵盤") }

    func stopRepeating() { keys.forEach { $0.stopRepeating() } }

    func render(mode: KeyboardPresentation.Mode, isFix: Bool, page: Int, shifted: Bool,
                state: RecordingSession.State, issue: KeyboardEnvironmentIssue?, consent: Bool,
                notice: String?, settingsFailed: Bool, returnTitle: String, globe: Bool) {
        stopRepeating()
        keys = []
        timeLabels = []
        self.isFix = isFix; self.page = page; isShifted = shifted
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let badge = KeyboardPresentation.badge(for: state)
        let top = row([], height: 45)
        top.spacing = 0
        top.alignment = .center
        if KeyboardPresentation.showsBrand(mode: mode, badge: badge) {
            let brand = UIButton(type: .system)
            var config = UIButton.Configuration.plain()
            config.image = UIImage(named: "KeyboardBrand")?.preparingThumbnail(of: CGSize(width: 26, height: 26))
            config.imagePadding = 7
            config.title = "SayIt"
            config.baseForegroundColor = KeyboardColors.ink
            config.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { attributes in
                var result = attributes; result.font = .systemFont(ofSize: 15.5, weight: .semibold); return result
            }
            brand.configuration = config
            brand.widthAnchor.constraint(equalToConstant: 100).isActive = true
            #if SAYIT_EXPERIMENT
            brand.accessibilityHint = "長按開啟實驗面板"
            brand.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(showExperiment(_:))))
            #endif
            top.addArrangedSubview(brand)
        }
        if mode == .typing {
            let abc = key("ABC", primary: !isFix) { .tab(false) }
            let fix = key("修正", primary: isFix) { .tab(true) }
            abc.widthAnchor.constraint(equalToConstant: 44).isActive = true
            fix.widthAnchor.constraint(equalToConstant: 44).isActive = true
            top.addArrangedSubview(abc)
            top.addArrangedSubview(fix)
            addBadge(badge, to: top)
        }
        top.addArrangedSubview(UIView())
        let toggle = row([
            key("語音", symbol: "mic", function: mode == .voice) { .mode(.voice) },
            key("打字", symbol: "keyboard", function: mode == .typing) { .mode(.typing) },
        ], height: 44)
        toggle.backgroundColor = KeyboardColors.function.withAlphaComponent(0.25)
        toggle.layer.cornerRadius = 20
        toggle.widthAnchor.constraint(equalToConstant: 88).isActive = true
        top.addArrangedSubview(toggle)
        stack.addArrangedSubview(top)
        if mode == .voice {
            voice(state: state, badge: badge, issue: issue, consent: consent, notice: notice,
                  settingsFailed: settingsFailed, returnTitle: returnTitle, globe: globe)
        } else {
            if isFix { correction() } else { alphabet() }
            bottom(returnTitle: returnTitle, globe: globe, editing: false, typing: true)
        }
    }

    func updateTime(_ seconds: Int) {
        let text = String(format: "%02d:%02d", seconds / 60, seconds % 60)
        timeLabels.forEach { $0.text = "● \(text)" }
    }

    func updateReturnTitle(_ title: String) {
        returnKey?.updateTitle(title)
    }

    private func addBadge(_ badge: KeyboardPresentation.Badge, to row: UIStackView) {
        switch badge {
        case .pending:
            let insert = key("插入", primary: true) { .insert }
            insert.widthAnchor.constraint(equalToConstant: 64).isActive = true
            row.addArrangedSubview(insert)
            let close = key("放棄待插入", symbol: "xmark") { .cancel }
            close.widthAnchor.constraint(equalToConstant: 44).isActive = true
            row.addArrangedSubview(close)
        case .recording:
            let label = label("● 00:00", size: 12)
            label.textColor = KeyboardColors.warning
            label.isUserInteractionEnabled = true
            label.addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(returnToVoice)))
            label.accessibilityLabel = "錄音中，點一下回語音頁"
            label.widthAnchor.constraint(equalToConstant: 62).isActive = true
            timeLabels.append(label)
            row.addArrangedSubview(label)
        case .transcribing:
            let spinner = UIActivityIndicatorView(style: .medium)
            spinner.color = KeyboardColors.ink
            spinner.startAnimating()
            spinner.accessibilityLabel = "轉文字中"
            row.addArrangedSubview(spinner)
        case .inserted: row.addArrangedSubview(label("已插入", size: 12))
        case .none: break
        }
    }

    private func voice(state: RecordingSession.State, badge: KeyboardPresentation.Badge,
                       issue: KeyboardEnvironmentIssue?, consent: Bool, notice: String?,
                       settingsFailed: Bool, returnTitle: String, globe: Bool) {
        let hasCard = KeyboardPresentation.movesEditingKeysToBottom(issue: issue, consent: consent)
        if hasCard {
            let card = UIStackView()
            card.axis = .vertical
            card.spacing = 2
            card.isLayoutMarginsRelativeArrangement = true
            card.layoutMargins = UIEdgeInsets(top: 9, left: 12, bottom: 4, right: 12)
            card.backgroundColor = KeyboardColors.card
            card.layer.cornerRadius = 16
            let scroll = UIScrollView()
            let message = label(consent ? "錄音會傳送到 Groq 轉成文字；可在 SayIt App 撤回同意。" : issue!.message, size: 14)
            message.numberOfLines = 0
            message.textAlignment = .left
            scroll.addSubview(message)
            message.translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activate([
                message.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor),
                message.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
                message.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor),
                message.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
                message.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor),
            ])
            card.addArrangedSubview(scroll)
            if let issue {
                let path = label(KeyboardPresentation.settingsPath(for: issue), size: 12)
                path.numberOfLines = 2; path.textAlignment = .left
                card.addArrangedSubview(path)
            }
            var actions: [UIView] = []
            if consent {
                actions = [key("取消") { .dismissConsent }, key("同意並錄音", primary: true) { .acceptConsent }]
            } else {
                if state == .recording || state == .transcribing {
                    actions.append(key("取消") { .cancel })
                    if state == .recording { actions.append(key("停止", primary: true) { .microphone }) }
                }
                if badge == .pending {
                    actions.append(key("插入", primary: true) { .insert })
                    actions.append(key("放棄待插入", symbol: "xmark") { .cancel })
                }
                if (issue == .fullAccessRequired || issue == .microphoneDenied) && !settingsFailed {
                    actions.append(key("前往設定") { .settings })
                }
                actions.append(key("先用打字", primary: true) { .typing })
            }
            card.addArrangedSubview(row(actions, height: 44))
            stack.addArrangedSubview(card)
        } else {
            let hint = row([], height: 44)
            if badge == .pending { addBadge(badge, to: hint); hint.addArrangedSubview(UIView()) }
            else {
                let text: String
                switch state {
                case .recording: text = "● 00:00"
                case .transcribing: text = "轉文字中"
                case .inserted: text = "已插入"
                case .error(let failure): text = failure.message
                default: text = notice ?? "點一下開始說話"
                }
                let caption = label(text, size: 14)
                caption.numberOfLines = 2
                if badge == .recording { timeLabels.append(caption) }
                hint.addArrangedSubview(caption)
            }
            stack.addArrangedSubview(hint)
            let active = state == .recording || state == .transcribing
            let left = key(active ? "取消" : "，", function: active, radius: 27) { active ? .cancel : .text("，") }
            left.widthAnchor.constraint(equalToConstant: 56).isActive = true
            let mic = key(state == .recording ? "停止" : "開始錄音", symbol: state == .recording ? "stop.fill" : "mic",
                          primary: true, fontSize: 26, radius: 34) { .microphone }
            mic.isEnabled = state != .transcribing
            if state == .transcribing {
                mic.cap.subviews.forEach { $0.isHidden = true }
                let spinner = UIActivityIndicatorView(style: .medium)
                spinner.color = KeyboardColors.primaryInk
                spinner.translatesAutoresizingMaskIntoConstraints = false
                mic.cap.addSubview(spinner)
                NSLayoutConstraint.activate([spinner.centerXAnchor.constraint(equalTo: mic.cap.centerXAnchor),
                                             spinner.centerYAnchor.constraint(equalTo: mic.cap.centerYAnchor)])
                spinner.startAnimating()
                mic.accessibilityLabel = "轉文字中"
            }
            let right = key("刪除", symbol: "delete.left", function: true, radius: 27, repeats: true) { .delete }
            right.widthAnchor.constraint(equalToConstant: 56).isActive = true
            let main = row([left, mic, right], height: 76)
            main.spacing = 14
            main.isLayoutMarginsRelativeArrangement = true
            main.layoutMargins = UIEdgeInsets(top: 0, left: 6, bottom: 0, right: 6)
            if case .error = state {
                main.removeArrangedSubview(mic); mic.removeFromSuperview()
                let retry = key("重錄", primary: true, radius: 30) { .microphone }
                main.insertArrangedSubview(retry, at: 1)
                left.removeFromSuperview()
                let abandon = key("放棄", function: true) { .cancel }
                abandon.widthAnchor.constraint(equalToConstant: 56).isActive = true
                main.insertArrangedSubview(abandon, at: 0)
            }
            stack.addArrangedSubview(main)
            stack.addArrangedSubview(UIView())
        }
        bottom(returnTitle: returnTitle, globe: globe, editing: hasCard, typing: false)
    }

    private func alphabet() {
        let rows: [[String]]
        switch page {
        case 1: rows = [Array("1234567890").map(String.init), ["-", "/", ":", ";", "(", ")", "$", "&", "@", "\""], ["#+=", ".", ",", "?", "!", "'", "⌫"]]
        case 2: rows = [["[", "]", "{", "}", "#", "%", "^", "*", "+", "="], ["_", "\\", "|", "~", "<", ">", "€", "£", "¥", "•"], ["123", ".", ",", "?", "!", "'", "⌫"]]
        default: rows = [Array("qwertyuiop").map(String.init), Array("asdfghjkl").map(String.init), ["⇧"] + Array("zxcvbnm").map(String.init) + ["⌫"]]
        }
        for (index, letters) in rows.enumerated() {
            let buttons = letters.map { letter -> UIView in
                if letter == "⌫" { return key("刪除", symbol: "delete.left", function: true, repeats: true) { .delete } }
                if letter == "⇧" { return key("單次大寫", symbol: isShifted ? "shift.fill" : "shift", function: true) { .shift } }
                if letter == "#+=" { return key(letter, function: true) { .characters(2) } }
                if letter == "123" { return key(letter, function: true) { .characters(1) } }
                let text = isShifted ? letter.uppercased() : letter
                return key(text, fontSize: 23) { .text(text) }
            }
            if index == 2 {
                buttons.first!.widthAnchor.constraint(equalToConstant: 46).isActive = true
                buttons.last!.widthAnchor.constraint(equalToConstant: 46).isActive = true
                for button in buttons.dropFirst(2).dropLast() {
                    button.widthAnchor.constraint(equalTo: buttons[1].widthAnchor).isActive = true
                }
            }
            let line = row(buttons, height: 54)
            line.distribution = index == 2 ? .fill : .fillEqually
            if index == 1 && page == 0 {
                line.isLayoutMarginsRelativeArrangement = true
                line.layoutMargins = UIEdgeInsets(top: 0, left: 18, bottom: 0, right: 18)
            }
            stack.addArrangedSubview(line)
        }
    }

    private func correction() {
        let punctuation = ["，", "。", "？", "！", "、", "「", "」"].map { value in key(value, fontSize: 23) { .text(value) } }
        let line = row(punctuation, height: 54); line.distribution = .fillEqually
        stack.addArrangedSubview(line)
        let cursor = row([
            key("游標左", symbol: "chevron.left", function: true, repeats: true) { .cursor(-1) },
            key("游標右", symbol: "chevron.right", function: true, repeats: true) { .cursor(1) },
        ], height: 54)
        cursor.distribution = .fillEqually
        stack.addArrangedSubview(cursor)
        let delete = row([key("刪前一詞", function: true) { .word },
                          key("刪除", symbol: "delete.left", function: true, repeats: true) { .delete }], height: 54)
        delete.distribution = .fillEqually
        stack.addArrangedSubview(delete)
    }

    private func bottom(returnTitle: String, globe: Bool, editing: Bool, typing: Bool) {
        var buttons: [UIView] = []
        if globe {
            let button = key("下一個鍵盤", symbol: "globe", function: true) { .cancel }
            button.removeAction(identifiedBy: UIAction.Identifier("keyPress"), for: .touchUpInside)
            onGlobe?(button)
            button.widthAnchor.constraint(equalToConstant: 44).isActive = true
            buttons.append(button)
        }
        if typing && !isFix {
            let nextPage = page == 0 ? 1 : 0
            let button = key(page == 0 ? "123" : "ABC", function: true) { .characters(nextPage) }
            button.widthAnchor.constraint(equalToConstant: 60).isActive = true
            buttons.append(button)
        }
        if editing {
            let comma = key("，", fontSize: 23) { .text("，") }
            comma.widthAnchor.constraint(equalToConstant: 44).isActive = true
            buttons.append(comma)
        }
        buttons.append(key("空白") { .text(" ") })
        if editing {
            let delete = key("刪除", symbol: "delete.left", function: true, repeats: true) { .delete }
            delete.widthAnchor.constraint(equalToConstant: 44).isActive = true
            buttons.append(delete)
        }
        let enter = key(returnTitle, primary: true) { .returnKey }
        returnKey = enter
        enter.widthAnchor.constraint(equalToConstant: editing ? 74 : 98).isActive = true
        buttons.append(enter)
        stack.addArrangedSubview(row(buttons, height: 54))
    }

    private func key(_ title: String, symbol: String? = nil, primary: Bool = false,
                     function: Bool = false, fontSize: CGFloat = 15, radius: CGFloat = 8,
                     repeats: Bool = false, action: @escaping () -> Action) -> KeyboardKey {
        let button = KeyboardKey(title, symbol: symbol, primary: primary, function: function,
                                 fontSize: fontSize, radius: radius, repeats: repeats) { [weak self] in self?.onAction?(action()) }
        let minimumWidth = button.widthAnchor.constraint(greaterThanOrEqualToConstant: 44)
        minimumWidth.priority = .defaultLow
        minimumWidth.isActive = true
        keys.append(button)
        return button
    }
    private func row(_ views: [UIView], height: CGFloat) -> UIStackView {
        let row = UIStackView(arrangedSubviews: views)
        row.heightAnchor.constraint(equalToConstant: height).isActive = true
        return row
    }
    private func label(_ text: String, size: CGFloat) -> UILabel {
        let label = UILabel()
        label.text = text; label.font = .monospacedDigitSystemFont(ofSize: size, weight: .medium)
        label.textColor = KeyboardColors.hint; label.textAlignment = .center
        label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return label
    }
    @objc private func returnToVoice() { onAction?(.mode(.voice)) }
    #if SAYIT_EXPERIMENT
    @objc private func showExperiment(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began { onExperiment?() }
    }
    #endif
}
