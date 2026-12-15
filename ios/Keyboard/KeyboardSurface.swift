import UIKit

/// 深淺樣張色值的 UIKit 橋接；所有視覺值集中在 KeyboardTokens。
enum KeyboardColors {
    static func uiColor(_ value: KeyboardTokens.RGBA) -> UIColor {
        UIColor(red: CGFloat((value.rgb >> 16) & 255) / 255,
                green: CGFloat((value.rgb >> 8) & 255) / 255,
                blue: CGFloat(value.rgb & 255) / 255, alpha: value.alpha)
    }
    static func value(_ key: KeyPath<KeyboardTokens.Palette, KeyboardTokens.RGBA>) -> UIColor {
        UIColor { traits in uiColor((traits.userInterfaceStyle == .dark ? KeyboardTokens.dark : KeyboardTokens.light)[keyPath: key]) }
    }
    static let key = value(\.key)
    static let ink = value(\.ink)
    static let function = value(\.function)
    static let primary = value(\.primary)
    static let primaryInk = value(\.primaryInk)
    static let hint = value(\.hint)
    static let card = value(\.card)
    static let warning = value(\.warning)
}

/// 觸控區與鍵帽分開，圓鍵、分頁與膠囊不繼承字母鍵的留白。
final class KeyboardKey: UIButton {
    private typealias L = KeyboardTokens.Layout
    let cap = UIView()
    private let caption = UILabel()
    private let detail = UILabel()
    private let content = UIStackView()
    private var returnArrow: UIImageView?
    private var repeatTimer: Timer?
    private var action: (() -> Void)?
    private var fill: UIColor = KeyboardColors.key
    private var pressedFill: UIColor = KeyboardColors.function
    private var primary: Bool
    private var function: Bool
    private let capsule: Bool
    private let outlined: Bool
    private let cardAction: Bool
    private var progress: UIView?

    init(_ title: String, symbol: String? = nil, primary: Bool = false,
         function: Bool = false, fontSize: CGFloat = KeyboardTokens.Font.function,
         radius: CGFloat = L.keyRadius, insetX: CGFloat = L.keyInsetX,
         insetY: CGFloat = L.keyInsetY, iconSize: CGFloat = L.keyIcon,
         capsule: Bool = false, outlined: Bool = false, cardAction: Bool = false, subtitle: String? = nil,
         repeats: Bool = false, action: @escaping () -> Void) {
        self.primary = primary; self.function = function; self.capsule = capsule; self.outlined = outlined; self.cardAction = cardAction
        super.init(frame: .zero)
        self.action = action
        accessibilityLabel = title
        cap.layer.cornerRadius = radius
        cap.isUserInteractionEnabled = false
        cap.translatesAutoresizingMaskIntoConstraints = false
        addSubview(cap)
        caption.text = title
        caption.font = .systemFont(ofSize: fontSize, weight: UIFont.Weight(rawValue: primary || cardAction || subtitle != nil ? KeyboardTokens.Font.semibold : KeyboardTokens.Font.regular))
        caption.textAlignment = .center
        caption.adjustsFontSizeToFitWidth = true
        content.axis = .horizontal
        content.spacing = cardAction ? L.cardActionIconGap : L.fixGap
        content.alignment = .center
        content.isUserInteractionEnabled = false
        if let symbol {
            let icon = UIImageView(image: UIImage(systemName: symbol))
            icon.contentMode = .scaleAspectFit
            icon.widthAnchor.constraint(equalToConstant: iconSize).isActive = true
            icon.heightAnchor.constraint(equalToConstant: iconSize).isActive = true
            content.addArrangedSubview(icon)
            if cardAction || subtitle != nil { content.addArrangedSubview(caption) }
            else if title == "游標左" || title == "游標右" {
                caption.text = "游標"
                if title == "游標左" { content.addArrangedSubview(caption) }
                else { content.insertArrangedSubview(caption, at: 0) }
            }
        } else { content.addArrangedSubview(caption) }
        if let subtitle {
            let titleRow = UIStackView(); titleRow.alignment = .center; titleRow.spacing = L.fixGap
            for view in content.arrangedSubviews {
                content.removeArrangedSubview(view); titleRow.addArrangedSubview(view)
            }
            content.addArrangedSubview(titleRow)
            content.axis = .vertical
            content.spacing = L.fixSubtitleGap
            detail.text = subtitle
            detail.font = .systemFont(ofSize: KeyboardTokens.Font.subtitle)
            detail.textAlignment = .center
            detail.adjustsFontSizeToFitWidth = true
            content.addArrangedSubview(detail)
        }
        content.translatesAutoresizingMaskIntoConstraints = false
        cap.addSubview(content)
        NSLayoutConstraint.activate([
            cap.leadingAnchor.constraint(equalTo: leadingAnchor, constant: insetX),
            cap.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -insetX),
            cap.topAnchor.constraint(equalTo: topAnchor, constant: insetY),
            cap.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -insetY),
            content.centerXAnchor.constraint(equalTo: cap.centerXAnchor),
            content.centerYAnchor.constraint(equalTo: cap.centerYAnchor),
            content.widthAnchor.constraint(lessThanOrEqualTo: cap.widthAnchor, constant: -L.fixGap),
        ])
        applyColors()
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (key: KeyboardKey, _: UITraitCollection) in
            key.applyColors()
        }
        addAction(UIAction(identifier: UIAction.Identifier("keyPress")) { _ in action() }, for: .touchUpInside)
        if repeats {
            let hold = UILongPressGestureRecognizer(target: self, action: #selector(holdKey(_:)))
            hold.minimumPressDuration = 0.4
            addGestureRecognizer(hold)
        }
    }
    override var intrinsicContentSize: CGSize {
        let width = cardAction ? max(L.cardActionWidth, content.systemLayoutSizeFitting(UIView.layoutFittingCompressedSize).width + 2 * L.cardActionPadding) : L.touchHeight
        return CGSize(width: width, height: L.touchHeight)
    }
    func updateTitle(_ title: String) { caption.text = title; accessibilityLabel = title }
    func updateSubtitle(_ subtitle: String) { detail.text = subtitle; accessibilityHint = subtitle }
    func updateReturn(_ title: String) {
        updateTitle(title)
        if returnArrow == nil {
            let arrow = UIImageView(image: UIImage(systemName: "arrow.turn.down.left"))
            arrow.contentMode = .scaleAspectFit
            arrow.widthAnchor.constraint(equalToConstant: L.returnIcon).isActive = true
            arrow.heightAnchor.constraint(equalToConstant: L.returnIcon).isActive = true
            content.insertArrangedSubview(arrow, at: 0)
            returnArrow = arrow
        }
        returnArrow?.isHidden = title != "換行"
        primary = title != "換行"; function = !primary
        caption.font = .systemFont(ofSize: KeyboardTokens.Font.function,
                                   weight: UIFont.Weight(rawValue: primary ? KeyboardTokens.Font.semibold : KeyboardTokens.Font.regular))
        applyColors()
    }
    private func applyColors() {
        fill = capsule ? KeyboardColors.value(\.capsule) : primary ? KeyboardColors.primary : function ? KeyboardColors.function : KeyboardColors.key
        pressedFill = primary || capsule ? KeyboardColors.hint : function ? KeyboardColors.key : KeyboardColors.function
        let ink = outlined ? KeyboardColors.hint : primary || capsule ? KeyboardColors.primaryInk : KeyboardColors.ink
        cap.backgroundColor = outlined ? .clear : (isHighlighted ? pressedFill : fill)
        cap.layer.borderWidth = outlined ? (cardAction ? L.secondaryOutlineWidth : L.outlineWidth) : 0
        cap.layer.borderColor = KeyboardColors.value(\.line).resolvedColor(with: traitCollection).cgColor
        cap.tintColor = ink
        caption.textColor = ink
        content.arrangedSubviews.compactMap { $0 as? UILabel }.forEach { $0.textColor = ink }
        cap.layer.shadowColor = UIColor.black.cgColor
        cap.layer.shadowOpacity = outlined ? 0 : capsule ? L.capsuleShadowOpacity : (traitCollection.userInterfaceStyle == .dark ? KeyboardTokens.dark : KeyboardTokens.light).keyShadowOpacity
        cap.layer.shadowOffset = CGSize(width: 0, height: capsule ? L.capsuleShadowY : L.keyShadowY)
        // CSS blur 的範圍約為標準差兩倍；負 spread 透過 shadowPath 縮小。
        cap.layer.shadowRadius = capsule ? L.capsuleShadowBlur / 2 : 0
    }
    override func layoutSubviews() {
        super.layoutSubviews()
        if let progress {
            let sweep = progress.subviews[0]
            sweep.frame = CGRect(x: -progress.bounds.width * L.progressWidthRatio,
                                 y: progress.bounds.height - L.progressHeight,
                                 width: progress.bounds.width * L.progressWidthRatio, height: L.progressHeight)
            let animation = CABasicAnimation(keyPath: "transform.translation.x")
            animation.fromValue = 0
            animation.toValue = progress.bounds.width * (1 + L.progressWidthRatio)
            animation.duration = L.progressDuration
            animation.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
            animation.repeatCount = .infinity
            sweep.layer.add(animation, forKey: "sweep")
        }
        if capsule {
            cap.layer.shadowPath = UIBezierPath(roundedRect: cap.bounds.insetBy(dx: -L.capsuleShadowSpread, dy: -L.capsuleShadowSpread), cornerRadius: L.capsuleRadius).cgPath
        }
    }
    func showTranscribingProgress() {
        let track = UIView(); track.isUserInteractionEnabled = false
        track.accessibilityIdentifier = "transcribingProgress"
        track.clipsToBounds = true; track.layer.cornerRadius = L.capsuleRadius
        track.translatesAutoresizingMaskIntoConstraints = false; cap.addSubview(track)
        NSLayoutConstraint.activate([track.leadingAnchor.constraint(equalTo: cap.leadingAnchor),
            track.trailingAnchor.constraint(equalTo: cap.trailingAnchor), track.topAnchor.constraint(equalTo: cap.topAnchor),
            track.bottomAnchor.constraint(equalTo: cap.bottomAnchor)])
        let sweep = UIView(); sweep.accessibilityIdentifier = "transcribingProgressSweep"
        sweep.backgroundColor = KeyboardColors.value(\.capsuleInk); sweep.alpha = L.progressOpacity
        sweep.layer.cornerRadius = L.progressRadius; track.addSubview(sweep)
        progress = track
    }
    override func didMoveToWindow() {
        super.didMoveToWindow()
        applyColors()
    }
    required init?(coder: NSCoder) { fatalError("僅以程式建立鍵盤") }
    override var isHighlighted: Bool { didSet { cap.backgroundColor = outlined ? .clear : isHighlighted ? pressedFill : fill } }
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

    /// 收到一段收音音量只記下目標；真正的高度由跟螢幕同步的逐幀動畫慢慢靠過去，畫面才會順。
    func updateLevel(_ rms: Double) {
        guard !waveHeights.isEmpty else { return }
        targetLevel = KeyboardPresentation.waveLevel(rms: rms)
        if waveLink == nil {
            let link = CADisplayLink(target: WaveLinkProxy(self), selector: #selector(WaveLinkProxy.tick(_:)))
            link.add(to: .main, forMode: .common)
            waveLink = link
            lastFrame = nil
        }
    }

    /// 新的一次錄音從平的波形開始。
    func resetLevels() { level = 0; targetLevel = 0 }

    fileprivate func stepWave(_ link: CADisplayLink) {
        // 波形已經不在畫面上（錄完、收鍵盤）就停掉逐幀動畫。
        guard let bar = waveHeights.first?.firstItem as? UIView, bar.window != nil else {
            link.invalidate(); waveLink = nil; return
        }
        let now = link.targetTimestamp
        level = KeyboardPresentation.followLevel(current: level, target: targetLevel, elapsed: now - (lastFrame ?? now))
        lastFrame = now
        let bars = KeyboardPresentation.waveBars(level: level, time: now, count: waveHeights.count,
                                                 reduceMotion: UIAccessibility.isReduceMotionEnabled)
        for (constraint, value) in zip(waveHeights, bars) { constraint.constant = KeyboardSurface.waveBarHeight(CGFloat(value)) }
    }


    static func waveBarHeight(_ level: CGFloat) -> CGFloat {
        let minimum = KeyboardTokens.Layout.waveWidth
        return minimum + (KeyboardTokens.Layout.waveHeight - minimum) * level
    }
    private typealias L = KeyboardTokens.Layout
    private typealias F = KeyboardTokens.Font
    enum Action {
        case text(String), delete, word, cursor(Int), returnKey, microphone, cancel, insert
        case respeakSelection, retry
        case mode(KeyboardPresentation.Mode), tab(Bool), shift, characters(Int)
        case typing, acceptConsent, dismissConsent, hideKeyboard
    }
    var onAction: ((Action) -> Void)?
    var onGlobe: ((UIButton) -> Void)?
    #if SAYIT_EXPERIMENT
    var onExperiment: (() -> Void)?
    #endif
    private let stack = UIStackView()
    private var timeLabels: [UILabel] = []
    private var busyLabel: UILabel?
    private var waveHeights: [NSLayoutConstraint] = []
    private var level: Double = 0
    private var targetLevel: Double = 0
    private var lastFrame: CFTimeInterval?
    private var waveLink: CADisplayLink?
    private var keys: [KeyboardKey] = []
    private var returnKey: KeyboardKey?
    private var respeakKey: KeyboardKey?
    private var pendingTitle = "插入"
    private var canBeginRecording = true
    private var isFix = false
    private var page = 0
    private var isShifted = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        let blur = UIVisualEffectView(effect: UIBlurEffect(style: .regular))
        blur.isUserInteractionEnabled = false
        blur.translatesAutoresizingMaskIntoConstraints = false
        addSubview(blur)
        let tint = UIView()
        tint.backgroundColor = KeyboardColors.value(\.panel)
        tint.translatesAutoresizingMaskIntoConstraints = false
        blur.contentView.addSubview(tint)
        stack.axis = .vertical
        stack.translatesAutoresizingMaskIntoConstraints = false
        addSubview(stack)
        for view in [blur, stack] {
            NSLayoutConstraint.activate([
                view.leadingAnchor.constraint(equalTo: leadingAnchor), view.trailingAnchor.constraint(equalTo: trailingAnchor),
                view.topAnchor.constraint(equalTo: topAnchor), view.bottomAnchor.constraint(equalTo: bottomAnchor),
            ])
        }
        NSLayoutConstraint.activate([
            tint.leadingAnchor.constraint(equalTo: blur.contentView.leadingAnchor), tint.trailingAnchor.constraint(equalTo: blur.contentView.trailingAnchor),
            tint.topAnchor.constraint(equalTo: blur.contentView.topAnchor), tint.bottomAnchor.constraint(equalTo: blur.contentView.bottomAnchor),
        ])
    }
    required init?(coder: NSCoder) { fatalError("僅以程式建立鍵盤") }
    func stopRepeating() { keys.forEach { $0.stopRepeating() } }

    func render(mode: KeyboardPresentation.Mode, isFix: Bool, page: Int, shifted: Bool,
                state: RecordingSession.State, issue: KeyboardEnvironmentIssue?, prompt: SpeechRequest.Prompt?,
                notice: String?, returnTitle: String, globe: Bool,
                selectedText: String? = nil, replacesSelection: Bool = false,
                enhancementNotice: String? = nil,
                pendingDuration: Int? = nil, canBeginRecording: Bool = true) {
        stopRepeating()
        self.canBeginRecording = canBeginRecording
        keys = []; timeLabels = []; busyLabel = nil; returnKey = nil; respeakKey = nil
        pendingTitle = replacesSelection ? "取代選取" : "插入"
        self.isFix = isFix; self.page = page; isShifted = shifted
        stack.arrangedSubviews.forEach { $0.removeFromSuperview() }
        let badge = KeyboardPresentation.badge(for: state)
        let top = row([], height: L.headerHeight)
        top.alignment = .center
        top.isLayoutMarginsRelativeArrangement = true
        top.layoutMargins = UIEdgeInsets(top: 0, left: L.headerLeft, bottom: 0, right: L.headerRight)
        top.spacing = L.headerGap
        if pendingDuration == nil && enhancementNotice == nil && KeyboardPresentation.showsBrand(mode: mode, badge: badge) {
            let brand = UIButton(type: .custom)
            let icon = UIImageView(image: UIImage(named: "KeyboardBrand"))
            icon.clipsToBounds = true
            icon.layer.cornerRadius = L.brandRadius
            icon.layer.borderWidth = L.brandBorder
            icon.layer.borderColor = UIColor.black.withAlphaComponent(CGFloat(L.brandBorderOpacity)).cgColor
            icon.contentMode = .scaleAspectFit
            place(icon, in: brand, x: 0, y: (L.touchHeight - L.brandSize) / 2, width: L.brandSize, height: L.brandSize)
            brand.accessibilityLabel = "SayIt"
            brand.widthAnchor.constraint(equalToConstant: L.brandSize).isActive = true
            brand.heightAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
            #if SAYIT_EXPERIMENT
            brand.accessibilityHint = "長按開啟實驗面板"
            brand.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(showExperiment(_:))))
            #endif
            top.addArrangedSubview(brand)
            if mode == .typing { top.setCustomSpacing(L.headerGap + L.tabMargin, after: brand) }
        }
        if mode == .typing && pendingDuration == nil {
            let tabs = row([], height: L.touchHeight)
            tabs.spacing = L.tabGap
            for (title, selected, fix) in [("ABC", !isFix, false), ("修正", isFix, true)] {
                let tab = chip(title, selected: selected, width: L.tabWidth) { .tab(fix) }
                tabs.addArrangedSubview(tab)
            }
            top.addArrangedSubview(tabs)
            addBadge(badge, to: top)
        }
        let spacer: UIView
        if let pendingDuration {
            let caption = label(notice ?? KeyboardPresentation.pendingRecordingTitle(seconds: pendingDuration), size: F.subtitle)
            caption.numberOfLines = 2
            caption.adjustsFontSizeToFitWidth = true
            caption.minimumScaleFactor = 0.7
            caption.accessibilityIdentifier = "pendingRecording"
            spacer = caption
        } else if let enhancementNotice {
            let caption = label(enhancementNotice, size: F.subtitle)
            caption.numberOfLines = 2
            caption.adjustsFontSizeToFitWidth = true
            caption.minimumScaleFactor = 0.7
            caption.accessibilityIdentifier = "enhancementNotice"
            spacer = caption
        } else { spacer = UIView() }
        spacer.setContentHuggingPriority(.defaultLow, for: .horizontal)
        top.addArrangedSubview(spacer)
        if pendingDuration != nil && prompt == nil {
            top.addArrangedSubview(chip("重送", selected: true, width: 40) { .retry })
            top.addArrangedSubview(chip("放棄", selected: false, width: 40) { .cancel })
        }
        if mode == .voice && badge == .pending { addBadge(badge, to: top) }
        top.addArrangedSubview(modeToggle(mode, issue: issue))
        // 收起鍵盤（使用者 2026-11-30 要求）；鍵盤收起時進行中的錄音照既有規則作廢。
        let hide = UIButton(type: .custom)
        hide.setImage(UIImage(systemName: "keyboard.chevron.compact.down",
                              withConfiguration: UIImage.SymbolConfiguration(pointSize: L.toggleIcon * 0.9)), for: .normal)
        hide.tintColor = KeyboardColors.value(\.toggleOff)
        hide.accessibilityLabel = "收起鍵盤"
        hide.widthAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
        hide.heightAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
        hide.addAction(UIAction { [weak self] _ in self?.onAction?(.hideKeyboard) }, for: .touchUpInside)
        top.addArrangedSubview(hide)
        stack.addArrangedSubview(top)
        if mode == .voice {
            voice(state: state, badge: badge, issue: issue, prompt: prompt, notice: notice, retrying: pendingDuration != nil,
                  returnTitle: returnTitle, globe: globe)
        } else {
            if isFix { correction(); updateSelection(selectedText) } else { alphabet() }
            bottom(returnTitle: returnTitle, globe: globe, editing: false, typing: true)
        }
    }

    private func modeToggle(_ mode: KeyboardPresentation.Mode, issue: KeyboardEnvironmentIssue?) -> UIView {
        let toggle = UIView()
        toggle.accessibilityLabel = "切換語音／打字"
        toggle.widthAnchor.constraint(equalToConstant: L.toggleWidth).isActive = true
        toggle.heightAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
        let track = UIView(); track.backgroundColor = KeyboardColors.value(\.toggleTrack); track.layer.cornerRadius = L.toggleRadius
        place(track, in: toggle, x: 0, y: L.toggleTrackY, width: L.toggleWidth, height: L.toggleTrackHeight)
        let thumb = UIView(); thumb.backgroundColor = KeyboardColors.value(\.toggleThumb); thumb.layer.cornerRadius = L.chipRadius
        thumb.layer.shadowColor = UIColor.black.cgColor; thumb.layer.shadowOpacity = L.thumbShadowOpacity
        thumb.layer.shadowOffset = CGSize(width: 0, height: L.thumbShadowY); thumb.layer.shadowRadius = L.thumbShadowBlur / 2
        place(thumb, in: toggle, x: L.thumbX + (mode == .typing ? L.toggleHalf : 0), y: L.thumbY, width: L.thumbWidth, height: L.chipHeight)
        for (index, target, title, symbol) in [(0, KeyboardPresentation.Mode.voice, "語音", "mic"), (1, .typing, "打字", "keyboard")] {
            let button = UIButton(type: .custom)
            button.accessibilityLabel = title
            button.accessibilityHint = "切換到 SayIt 自己的\(title)頁"
            button.accessibilityTraits = mode == target ? [.button, .selected] : [.button]
            let content = UIStackView(); content.axis = .vertical; content.alignment = .center
            content.isUserInteractionEnabled = false
            let icon = UIImageView(image: UIImage(systemName: symbol)); icon.contentMode = .scaleAspectFit
            icon.widthAnchor.constraint(equalToConstant: L.toggleIcon).isActive = true
            icon.heightAnchor.constraint(equalToConstant: L.toggleIcon).isActive = true
            let ink = KeyboardColors.value(mode == target ? \.toggleOn : \.toggleOff)
            icon.tintColor = ink
            // 照樣張只放圖示；文字擠在 104pt 膠囊裡會壓到選中底（實機截圖）。
            content.addArrangedSubview(icon)
            content.translatesAutoresizingMaskIntoConstraints = false
            button.addSubview(content)
            NSLayoutConstraint.activate([content.centerXAnchor.constraint(equalTo: button.centerXAnchor), content.centerYAnchor.constraint(equalTo: button.centerYAnchor)])
            place(button, in: toggle, x: CGFloat(index) * L.toggleHalf, y: 0, width: L.toggleHalf, height: L.touchHeight)
            button.addAction(UIAction { [weak self] _ in self?.onAction?(.mode(target)) }, for: .touchUpInside)
        }
        if issue != nil {
            let dot = UIView(); dot.backgroundColor = KeyboardColors.uiColor(KeyboardTokens.recording); dot.layer.cornerRadius = L.toggleDot / 2
            dot.isUserInteractionEnabled = false
            place(dot, in: toggle, x: L.toggleHalf - L.toggleDotRight - L.toggleDot, y: L.toggleDotTop, width: L.toggleDot, height: L.toggleDot)
        }
        return toggle
    }

    private func chip(_ title: String, selected: Bool, width: CGFloat, action: @escaping () -> Action) -> UIButton {
        let button = UIButton(type: .custom)
        button.accessibilityLabel = title
        button.accessibilityTraits = selected ? [.button, .selected] : [.button]
        button.widthAnchor.constraint(equalToConstant: width).isActive = true
        button.heightAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
        let cap = label(title, size: F.tab)
        cap.adjustsFontSizeToFitWidth = true
        cap.font = .systemFont(ofSize: F.tab, weight: UIFont.Weight(rawValue: F.semibold))
        cap.backgroundColor = selected ? KeyboardColors.value(\.tabOn) : .clear
        cap.textColor = KeyboardColors.value(selected ? \.tabInk : \.tabOff)
        cap.layer.cornerRadius = L.chipRadius; cap.clipsToBounds = true
        place(cap, in: button, x: 0, y: (L.touchHeight - L.chipHeight) / 2, width: width, height: L.chipHeight)
        button.addAction(UIAction { [weak self] _ in self?.onAction?(action()) }, for: .touchUpInside)
        return button
    }
    func updateTime(_ seconds: Int) {
        let text = KeyboardPresentation.recordingTime(seconds: seconds)
        timeLabels.forEach { $0.text = text }
        busyLabel?.text = "轉文字中…（\(text) 的錄音）"
    }
    func updateReturnTitle(_ title: String) { returnKey?.updateReturn(title) }
    func updateSelection(_ selectedText: String?) {
        let available = canBeginRecording && KeyboardPresentation.canRespeak(selectedText: selectedText)
        respeakKey?.isEnabled = available
        respeakKey?.alpha = available ? 1 : 0.5
        respeakKey?.updateSubtitle(available ? "錄完後，點頂列取代選取" : "先選取要改的字")
    }

    private func addBadge(_ badge: KeyboardPresentation.Badge, to row: UIStackView) {
        // 320pt typing+pending 的剩餘空間只有76pt，插入44＋關閉32，仍保留兩個分頁。
        switch badge {
        case .pending:
            let group = UIStackView()
            let insert = chip(pendingTitle, selected: true, width: L.touchHeight) { .insert }
            let close = UIButton(type: .custom)
            close.setImage(UIImage(systemName: "xmark"), for: .normal)
            close.tintColor = KeyboardColors.ink
            close.accessibilityLabel = "放棄待插入"
            close.addAction(UIAction { [weak self] _ in self?.onAction?(.cancel) }, for: .touchUpInside)
            close.widthAnchor.constraint(equalToConstant: L.touchHeight).isActive = true  // 觸控 ≥44pt
            close.heightAnchor.constraint(equalToConstant: L.touchHeight).isActive = true
            group.addArrangedSubview(insert); group.addArrangedSubview(close)
            row.spacing = 0
            row.addArrangedSubview(group)
        case .recording:
            let caption = label("0:00", size: F.badge); caption.textColor = KeyboardColors.ink
            caption.isUserInteractionEnabled = true
            caption.addGestureRecognizer(UITapGestureRecognizer(target: self, action: #selector(returnToVoice)))
            caption.accessibilityLabel = "錄音中，點一下回語音頁"
            caption.widthAnchor.constraint(equalToConstant: L.badgeClose).isActive = true
            timeLabels.append(caption); row.addArrangedSubview(caption)
        case .transcribing:
            let spinner = UIActivityIndicatorView(style: .medium); spinner.color = KeyboardColors.ink
            spinner.startAnimating(); spinner.accessibilityLabel = "轉文字中"; row.addArrangedSubview(spinner)
        case .inserted: row.addArrangedSubview(label("已插入", size: F.badge))
        case .none: break
        }
    }

    private func voice(state: RecordingSession.State, badge: KeyboardPresentation.Badge,
                       issue: KeyboardEnvironmentIssue?, prompt: SpeechRequest.Prompt?, notice: String?, retrying: Bool,
                       returnTitle: String, globe: Bool) {
        let hasCard = KeyboardPresentation.movesEditingKeysToBottom(issue: issue, consent: prompt != nil)
        if hasCard {
            let region = UIView()
            region.heightAnchor.constraint(equalToConstant: L.bottomY).isActive = true
            let card = UIView(); card.backgroundColor = KeyboardColors.card; card.layer.cornerRadius = L.cardRadius
            card.layer.shadowColor = UIColor.black.cgColor; card.layer.shadowOpacity = L.cardShadowOpacity
            card.layer.shadowOffset = CGSize(width: 0, height: L.keyShadowY); card.layer.shadowRadius = 0
            inset(card, in: region, left: L.cardX, right: L.cardX, top: L.cardY, height: L.cardHeight)
            let text = UIStackView(); text.axis = .vertical; text.spacing = L.cardTextGap
            let title: String
            let body: String
            if let prompt {
                title = prompt.title
                body = prompt.body
            } else if issue == .fullAccessRequired {
                title = "語音需要開啟「完整取用」"
                body = "錄音要連網送到 Groq 轉文字，iOS 規定要開這個開關才能連網。"
            } else { title = issue!.message; body = KeyboardPresentation.settingsPath(for: issue!) }
            let heading = label(title, size: F.cardTitle)
            heading.textAlignment = .left; heading.textColor = KeyboardColors.value(\.cardInk)
            heading.font = .systemFont(ofSize: F.cardTitle, weight: UIFont.Weight(rawValue: F.heading))
            heading.numberOfLines = 2
            let titleSymbol: String?
            if prompt != nil { titleSymbol = "mic" }
            else {
                switch issue {
                case .fullAccessRequired: titleSymbol = "lock"
                case .keyMissing: titleSymbol = "key"
                case .microphoneDenied: titleSymbol = "mic.slash"
                default: titleSymbol = nil
                }
            }
            if let titleSymbol {
                let icon = UIImageView(image: UIImage(systemName: titleSymbol))
                icon.contentMode = .scaleAspectFit; icon.tintColor = KeyboardColors.warning
                icon.widthAnchor.constraint(equalToConstant: L.cardTitleIcon).isActive = true
                icon.heightAnchor.constraint(equalToConstant: L.cardTitleIcon).isActive = true
                let titleRow = UIStackView(arrangedSubviews: [icon, heading])
                titleRow.alignment = .center; titleRow.spacing = L.cardTitleGap
                text.addArrangedSubview(titleRow)
            } else { text.addArrangedSubview(heading) }
            let description = label(body, size: F.cardBody)
            description.textColor = KeyboardColors.value(\.cardSecondary); description.numberOfLines = 0; description.textAlignment = .left
            text.addArrangedSubview(description)
            if let issue {
                let path = label(KeyboardPresentation.settingsPath(for: issue), size: F.cardPath)
                path.font = .systemFont(ofSize: F.cardPath, weight: UIFont.Weight(rawValue: F.semibold))
                path.textColor = KeyboardColors.value(\.cardInk); path.numberOfLines = 2; path.textAlignment = .left
                text.addArrangedSubview(path)
            }
            // 卡片多行內文與設定路徑可捲動，不擠壓固定卡片與底列。
            let scroll = UIScrollView()
            scroll.addSubview(text); text.translatesAutoresizingMaskIntoConstraints = false
            NSLayoutConstraint.activate([
                text.leadingAnchor.constraint(equalTo: scroll.contentLayoutGuide.leadingAnchor), text.trailingAnchor.constraint(equalTo: scroll.contentLayoutGuide.trailingAnchor),
                text.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor), text.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor),
                text.widthAnchor.constraint(equalTo: scroll.frameLayoutGuide.widthAnchor),
            ])
            inset(scroll, in: card, left: L.cardSide, right: L.cardSide, top: L.cardTop,
                  height: L.cardHeight - L.cardTop - L.touchHeight - L.cardActionBottom)
            var actions: [UIView] = []
            if let prompt {
                let cancel: String
                if case .enhancement = prompt { cancel = retrying ? "拒絕並保留錄音" : "只轉文字、不整理" }
                else { cancel = "取消" }
                let proceed: String
                if case .changeSource = prompt { proceed = "確認" }
                else if case .audio = prompt, !retrying { proceed = "同意並錄音" }
                else { proceed = "同意" }
                actions = [cardAction(cancel, symbol: "xmark", primary: false) { .dismissConsent },
                           cardAction(proceed, symbol: "mic", primary: true) { .acceptConsent }]
            } else {
                if state == .recording || state == .transcribing {
                    actions.append(cardAction("取消", symbol: "xmark", primary: false) { .cancel })
                    if state == .recording { actions.append(cardAction("送出", primary: true) { .microphone }) }
                }
                if badge == .pending {
                    actions.append(cardAction(pendingTitle, primary: true) { .insert })
                    actions.append(cardAction("放棄待插入", symbol: "xmark", primary: false) { .cancel })
                }
                if case .error = state {
                    actions.append(cardAction("放棄", primary: false) { .cancel })
                }
                // 鍵盤擴充不能開系統設定（extensionContext.open 只開放給小工具），卡片只寫完整路徑。
                actions.append(cardAction("先用打字", symbol: "keyboard", primary: true) { .typing })
            }
            let actionRow = row([UIView()] + actions, height: L.touchHeight)
            actionRow.spacing = L.cardActionGap
            // 錄音中撤回完整取用會同時產生取消、停止、設定、打字四個動作。
            let actionScroll = UIScrollView()
            actionScroll.showsHorizontalScrollIndicator = false
            inset(actionScroll, in: card, left: L.cardActionSide, right: L.cardActionSide,
                  top: L.cardHeight - L.touchHeight - L.cardActionBottom, height: L.touchHeight)
            actionScroll.addSubview(actionRow); actionRow.translatesAutoresizingMaskIntoConstraints = false
            let equalWidth = actionRow.widthAnchor.constraint(equalTo: actionScroll.frameLayoutGuide.widthAnchor)
            equalWidth.priority = .defaultHigh
            NSLayoutConstraint.activate([
                actionRow.leadingAnchor.constraint(equalTo: actionScroll.contentLayoutGuide.leadingAnchor),
                actionRow.trailingAnchor.constraint(equalTo: actionScroll.contentLayoutGuide.trailingAnchor),
                actionRow.topAnchor.constraint(equalTo: actionScroll.contentLayoutGuide.topAnchor),
                actionRow.bottomAnchor.constraint(equalTo: actionScroll.contentLayoutGuide.bottomAnchor),
                actionRow.heightAnchor.constraint(equalTo: actionScroll.frameLayoutGuide.heightAnchor),
                actionRow.widthAnchor.constraint(greaterThanOrEqualTo: actionScroll.frameLayoutGuide.widthAnchor), equalWidth,
            ])
            actionRow.arrangedSubviews.first?.widthAnchor.constraint(greaterThanOrEqualToConstant: 0).isActive = true
            actionRow.arrangedSubviews.first?.setContentHuggingPriority(.defaultLow, for: .horizontal)
            stack.addArrangedSubview(region)
        } else {
            let hint = row([], height: L.hintHeight)
            hint.alignment = .center
            hint.isLayoutMarginsRelativeArrangement = true
            hint.layoutMargins = UIEdgeInsets(top: 0, left: L.hintInset, bottom: 0, right: L.hintInset)
            let text: String
            switch state {
            case .recording: text = "再點一下送出"
            case .transcribing: text = notice ?? "轉文字中…"
            case .inserted: text = "已插入"
            case .error(let failure): text = failure.message
            default: text = badge == .pending ? "結果放在頂列，點一下插入" : notice ?? "點一下開始說話"
            }
            let caption = label(text, size: F.hint)
            if state == .transcribing { busyLabel = caption }
            caption.numberOfLines = 2
            if case .error = state { caption.textColor = KeyboardColors.warning; caption.font = .systemFont(ofSize: F.warning) }
            if state == .recording {
                let time = label("0:00", size: F.hint)
                time.textColor = KeyboardColors.ink; time.font = .monospacedDigitSystemFont(ofSize: F.hint, weight: UIFont.Weight(rawValue: F.semibold))
                timeLabels.append(time)
                let dot = UIView(); dot.backgroundColor = KeyboardColors.uiColor(KeyboardTokens.recording); dot.layer.cornerRadius = L.recordingDot / 2
                dot.widthAnchor.constraint(equalToConstant: L.recordingDot).isActive = true
                dot.heightAnchor.constraint(equalToConstant: L.recordingDot).isActive = true
                let group = row([dot, time, caption], height: L.touchHeight); group.spacing = L.hintGap; group.alignment = .center
                hint.addArrangedSubview(UIView()); hint.addArrangedSubview(group); hint.addArrangedSubview(UIView())
                hint.arrangedSubviews.first!.widthAnchor.constraint(equalTo: hint.arrangedSubviews.last!.widthAnchor).isActive = true
            } else { hint.addArrangedSubview(caption) }
            stack.addArrangedSubview(hint)
            stack.addArrangedSubview(spacer(L.mainY - L.hintHeight))
            let main = UIView()
            main.heightAnchor.constraint(equalToConstant: L.mainHeight).isActive = true
            let active = state == .recording || state == .transcribing
            let error: Bool
            if case .error = state { error = true } else { error = false }
            let retry: Bool
            if case .error(let failure) = state { retry = failure.canRetry } else { retry = false }
            let left = key(active ? "取消" : error ? "放棄" : "，", function: active || error,
                           fontSize: active || error ? F.roundAction : F.round,
                           radius: (L.roundSize - 2 * L.roundInset) / 2, insetX: L.roundInset, insetY: L.roundInset) {
                active || error ? .cancel : .text("，")
            }
            place(left, in: main, x: L.roundSide, y: L.roundY, width: L.roundSize, height: L.roundSize)
            let right = key("刪除", symbol: "delete.left", function: true,
                            radius: (L.roundSize - 2 * L.roundInset) / 2,
                            insetX: L.roundInset, insetY: L.roundInset, repeats: true) { .delete }
            right.translatesAutoresizingMaskIntoConstraints = false; main.addSubview(right)
            NSLayoutConstraint.activate([right.trailingAnchor.constraint(equalTo: main.trailingAnchor, constant: -L.roundSide),
                right.topAnchor.constraint(equalTo: main.topAnchor, constant: L.roundY),
                right.widthAnchor.constraint(equalToConstant: L.roundSize), right.heightAnchor.constraint(equalToConstant: L.roundSize)])
            let mic = key(state == .recording ? "送出" : retry ? "重試" : error ? "重錄" : "開始錄音",
                          symbol: error ? nil : "mic", primary: true, radius: L.capsuleRadius,
                          insetX: 0, insetY: L.capsuleInsetY, iconSize: L.capsuleIcon, capsule: true) { retry ? .retry : .microphone }
            mic.isEnabled = canBeginRecording || state == .recording || retry
            mic.alpha = mic.isEnabled ? 1 : 0.5
            mic.translatesAutoresizingMaskIntoConstraints = false; main.addSubview(mic)
            // 寬度用 required：defaultHigh 會輸給按鍵內部的內容壓縮，實機被壓成葉子形（2026-11-30 實機截圖）。
            // 窄螢幕時改由左右間距讓步。
            // 寬度 999 仍高於按鍵內容壓縮，左右間距 required 避免窄版面（iPad 浮動 320pt）蓋住圓鍵；
            // 再加「寬 ≥ 高」防止被壓成葉子形。
            let width = mic.widthAnchor.constraint(equalToConstant: L.capsuleWidth); width.priority = UILayoutPriority(999)
            let leading = mic.leadingAnchor.constraint(greaterThanOrEqualTo: left.trailingAnchor, constant: L.headerGap)
            let trailing = mic.trailingAnchor.constraint(lessThanOrEqualTo: right.leadingAnchor, constant: -L.headerGap)
            NSLayoutConstraint.activate([mic.centerXAnchor.constraint(equalTo: main.centerXAnchor), mic.topAnchor.constraint(equalTo: main.topAnchor),
                mic.heightAnchor.constraint(equalToConstant: L.mainHeight), width, leading, trailing,
                mic.widthAnchor.constraint(greaterThanOrEqualTo: mic.heightAnchor)])
            if state == .recording {
                mic.cap.subviews.forEach { $0.isHidden = true }
                let wave = UIStackView(); wave.alignment = .center; wave.spacing = L.waveGap
                // 原地固定波形：輪廓不動，整排依當下音量（updateLevel）一起放大縮小；還沒收到音量前是最低高度。
                let envelope = KeyboardPresentation.waveEnvelope(count: L.waveCount)
                waveHeights = []
                for index in 0..<L.waveCount {
                    let bar = UIView(); bar.backgroundColor = KeyboardColors.value(\.capsuleInk); bar.layer.cornerRadius = L.waveRadius
                    let barWidth = bar.widthAnchor.constraint(equalToConstant: L.waveWidth)
                    barWidth.priority = .defaultHigh; barWidth.isActive = true
                    let barHeight = bar.heightAnchor.constraint(equalToConstant: KeyboardSurface.waveBarHeight(CGFloat(level * envelope[index])))
                    barHeight.isActive = true; waveHeights.append(barHeight)
                    wave.addArrangedSubview(bar)
                }
                // 紅色方塊會被當成「結束、不要了」；實際上再點一下是送去轉文字，所以直接寫「送出」。
                let arrow = UIImageView(image: UIImage(systemName: "arrow.up",
                    withConfiguration: UIImage.SymbolConfiguration(pointSize: F.function, weight: .bold)))
                arrow.tintColor = KeyboardColors.value(\.capsuleInk)
                let send = label("送出", size: F.function); send.textColor = KeyboardColors.value(\.capsuleInk)
                send.font = .systemFont(ofSize: F.function, weight: UIFont.Weight(rawValue: F.semibold))
                let sendGroup = UIStackView(arrangedSubviews: [send, arrow]); sendGroup.alignment = .center; sendGroup.spacing = L.sendGap
                sendGroup.setContentCompressionResistancePriority(.required, for: .horizontal)
                let group = UIStackView(arrangedSubviews: [wave, sendGroup]); group.alignment = .center; group.spacing = L.capsuleGap
                group.isUserInteractionEnabled = false; group.translatesAutoresizingMaskIntoConstraints = false; mic.cap.addSubview(group)
                // 在窄鍵盤按比例縮小波形，「送出」仍完整可見。
                group.widthAnchor.constraint(lessThanOrEqualTo: mic.cap.widthAnchor, constant: -L.capsuleGap).isActive = true
                wave.distribution = .fillEqually
                NSLayoutConstraint.activate([group.centerXAnchor.constraint(equalTo: mic.cap.centerXAnchor), group.centerYAnchor.constraint(equalTo: mic.cap.centerYAnchor)])
            } else if state == .transcribing {
                mic.cap.subviews.forEach { $0.isHidden = true }
                let spinner = UIActivityIndicatorView(style: .medium); spinner.color = KeyboardColors.value(\.capsuleInk)
                let group = UIStackView(arrangedSubviews: [spinner, label("轉文字中", size: F.function)])
                group.arrangedSubviews.compactMap { $0 as? UILabel }.forEach { $0.textColor = KeyboardColors.value(\.capsuleInk) }
                group.spacing = L.capsuleGap; group.alignment = .center; group.isUserInteractionEnabled = false
                group.translatesAutoresizingMaskIntoConstraints = false; mic.cap.addSubview(group)
                NSLayoutConstraint.activate([group.centerXAnchor.constraint(equalTo: mic.cap.centerXAnchor), group.centerYAnchor.constraint(equalTo: mic.cap.centerYAnchor)])
                mic.showTranscribingProgress()
                spinner.startAnimating(); mic.isEnabled = false; mic.accessibilityLabel = "轉文字中"
            }
            stack.addArrangedSubview(main)
            stack.addArrangedSubview(spacer(L.bottomY - L.mainY - L.mainHeight))
        }
        bottom(returnTitle: returnTitle, globe: globe, editing: hasCard, typing: false)
        stack.addArrangedSubview(spacer(L.bodyHeight - L.bottomY - L.bottomHeight))
    }

    private func cardAction(_ title: String, symbol: String? = nil, primary: Bool, action: @escaping () -> Action) -> KeyboardKey {
        let key = key(title, symbol: symbol, primary: primary, fontSize: F.cardAction, radius: L.cardActionRadius,
                      insetX: 0, insetY: (L.touchHeight - L.cardActionHeight) / 2, iconSize: L.cardActionIcon, outlined: !primary, cardAction: true, action: action)
        key.setContentCompressionResistancePriority(.required, for: .horizontal)
        return key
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
                return key(text, fontSize: F.letter) { .text(text) }
            }
            let line = row([], height: L.rowHeight)
            line.isLayoutMarginsRelativeArrangement = true
            line.layoutMargins = UIEdgeInsets(top: 0, left: L.rowInset, bottom: 0, right: L.rowInset)
            if index == 0 || (index == 1 && page != 0) {
                buttons.forEach { line.addArrangedSubview($0) }; line.distribution = .fillEqually
            } else if index == 1 {
                let left = UIView(), right = UIView()
                line.addArrangedSubview(left); buttons.forEach { line.addArrangedSubview($0) }; line.addArrangedSubview(right)
                left.widthAnchor.constraint(equalTo: right.widthAnchor).isActive = true
                buttons.forEach { $0.widthAnchor.constraint(equalTo: line.widthAnchor, multiplier: 1 / 10,
                                                           constant: -2 * L.rowInset / 10).isActive = true }
            } else {
                line.addArrangedSubview(buttons.first!)
                let left = UIView(), right = UIView(); line.addArrangedSubview(left)
                buttons.dropFirst().dropLast().forEach { line.addArrangedSubview($0) }
                line.addArrangedSubview(right); line.addArrangedSubview(buttons.last!)
                buttons.first!.widthAnchor.constraint(equalToConstant: L.thirdFunctionWidth).isActive = true
                buttons.last!.widthAnchor.constraint(equalToConstant: L.thirdFunctionWidth).isActive = true
                left.widthAnchor.constraint(equalTo: right.widthAnchor).isActive = true
                left.widthAnchor.constraint(greaterThanOrEqualToConstant: 0).isActive = true
                for button in buttons.dropFirst().dropLast() {
                    if page == 0 {
                        let nominal = button.widthAnchor.constraint(equalTo: line.widthAnchor, multiplier: 1 / 10, constant: -2 * L.rowInset / 10)
                        nominal.priority = .defaultHigh; nominal.isActive = true
                        button.widthAnchor.constraint(equalTo: buttons[1].widthAnchor).isActive = true
                    }
                    else { button.widthAnchor.constraint(equalTo: line.widthAnchor, multiplier: 1 / 5,
                        constant: -(2 * L.rowInset + 2 * L.thirdFunctionWidth + L.numberRowSpacing) / 5).isActive = true }
                }
            }
            stack.addArrangedSubview(line)
        }
    }

    private func correction() {
        let punctuation = ["，", "。", "？", "！", "、", "「", "」"].map { value in key(value, fontSize: F.punctuation) { .text(value) } }
        let line = row(punctuation, height: L.rowHeight); line.distribution = .fillEqually; typingMargins(line)
        stack.addArrangedSubview(line)
        let cursor = row([
            key("游標左", symbol: "chevron.left", function: true, fontSize: F.fix, iconSize: L.fixIcon, repeats: true) { .cursor(-1) },
            key("游標右", symbol: "chevron.right", function: true, fontSize: F.fix, iconSize: L.fixIcon, repeats: true) { .cursor(1) },
            key("刪前一詞", function: true, fontSize: F.fix) { .word },
            key("刪除", symbol: "delete.left", function: true, iconSize: L.fixIcon, repeats: true) { .delete },
        ], height: L.rowHeight)
        cursor.distribution = .fillEqually; typingMargins(cursor); stack.addArrangedSubview(cursor)
        let respeak = key("重講選取的字", symbol: "mic", primary: true, fontSize: F.fix, iconSize: L.fixIcon,
                          subtitle: "先選取要改的字") { .respeakSelection }
        respeakKey = respeak
        let selection = row([respeak], height: L.rowHeight); typingMargins(selection)
        stack.addArrangedSubview(selection)
    }
    private func typingMargins(_ row: UIStackView) {
        row.isLayoutMarginsRelativeArrangement = true
        row.layoutMargins = UIEdgeInsets(top: 0, left: L.rowInset, bottom: 0, right: L.rowInset)
    }
    private func bottom(returnTitle: String, globe: Bool, editing: Bool, typing: Bool) {
        var buttons: [UIView] = []
        let insetY = typing ? L.keyInsetY : L.bottomCapInsetY
        if typing && !isFix {
            let nextPage = page == 0 ? 1 : 0
            let button = key(page == 0 ? "123" : "ABC", function: true) { .characters(nextPage) }
            button.widthAnchor.constraint(equalToConstant: globe ? L.homePageWidth : L.pageWidth).isActive = true
            buttons.append(button)
        }
        if globe {
            let button = key("下一個鍵盤", symbol: "globe", function: true, insetY: insetY) { .cancel }
            button.removeAction(identifiedBy: UIAction.Identifier("keyPress"), for: .touchUpInside)
            onGlobe?(button)
            button.widthAnchor.constraint(equalToConstant: L.globeWidth).isActive = true
            buttons.append(button)
        }
        if editing {
            let comma = key("，", fontSize: F.key, insetY: insetY) { .text("，") }
            comma.widthAnchor.constraint(equalToConstant: L.editingWidth).isActive = true; buttons.append(comma)
        }
        // 語音頁底列：空白鍵兩側加游標左右（使用者 2026-11-30 要求：空白太長、要能移游標）。
        let voiceCursor = !typing && !editing
        if voiceCursor {
            let left = key("游標往左", symbol: "chevron.left", function: true, insetY: insetY, repeats: true) { .cursor(-1) }
            left.widthAnchor.constraint(equalToConstant: L.editingWidth).isActive = true; buttons.append(left)
        }
        buttons.append(key("空白", insetY: insetY) { .text(" ") })
        if voiceCursor {
            let right = key("游標往右", symbol: "chevron.right", function: true, insetY: insetY, repeats: true) { .cursor(1) }
            right.widthAnchor.constraint(equalToConstant: L.editingWidth).isActive = true; buttons.append(right)
        }
        if editing {
            let delete = key("刪除", symbol: "delete.left", function: true, insetY: insetY, repeats: true) { .delete }
            delete.widthAnchor.constraint(equalToConstant: L.editingWidth).isActive = true; buttons.append(delete)
        }
        let enter = key(returnTitle, primary: returnTitle != "換行", function: returnTitle == "換行", insetY: insetY) { .returnKey }
        returnKey = enter
        enter.updateReturn(returnTitle)
        enter.widthAnchor.constraint(equalToConstant: L.returnWidth).isActive = true; buttons.append(enter)
        let line = row(buttons, height: typing ? L.rowHeight : L.bottomHeight)
        line.isLayoutMarginsRelativeArrangement = true
        line.layoutMargins = UIEdgeInsets(top: 0, left: typing ? L.rowInset : L.bottomInset, bottom: 0, right: typing ? L.rowInset : L.bottomInset)
        stack.addArrangedSubview(line)
    }
    private func key(_ title: String, symbol: String? = nil, primary: Bool = false,
                     function: Bool = false, fontSize: CGFloat = F.function, radius: CGFloat = L.keyRadius,
                     insetX: CGFloat = L.keyInsetX, insetY: CGFloat = L.keyInsetY, iconSize: CGFloat = L.keyIcon,
                     capsule: Bool = false, outlined: Bool = false, cardAction: Bool = false, subtitle: String? = nil,
                     repeats: Bool = false, action: @escaping () -> Action) -> KeyboardKey {
        let button = KeyboardKey(title, symbol: symbol, primary: primary, function: function, fontSize: fontSize,
                                 radius: radius, insetX: insetX, insetY: insetY, iconSize: iconSize,
                                 capsule: capsule, outlined: outlined, cardAction: cardAction, subtitle: subtitle,
                                 repeats: repeats) { [weak self] in self?.onAction?(action()) }
        button.setContentHuggingPriority(title == "空白" ? .defaultLow : .defaultHigh, for: .horizontal)
        button.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        keys.append(button)
        return button
    }
    private func row(_ views: [UIView], height: CGFloat) -> UIStackView {
        let row = UIStackView(arrangedSubviews: views)
        row.heightAnchor.constraint(equalToConstant: height).isActive = true
        return row
    }
    private func spacer(_ height: CGFloat) -> UIView {
        let spacer = UIView(); spacer.heightAnchor.constraint(equalToConstant: height).isActive = true; return spacer
    }
    private func label(_ text: String, size: CGFloat) -> UILabel {
        let label = UILabel(); label.text = text; label.font = .systemFont(ofSize: size)
        label.textColor = KeyboardColors.hint; label.textAlignment = .center
        label.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        return label
    }
    private func place(_ view: UIView, in parent: UIView, x: CGFloat, y: CGFloat, width: CGFloat, height: CGFloat) {
        parent.addSubview(view); view.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([view.leadingAnchor.constraint(equalTo: parent.leadingAnchor, constant: x),
            view.topAnchor.constraint(equalTo: parent.topAnchor, constant: y),
            view.widthAnchor.constraint(equalToConstant: width), view.heightAnchor.constraint(equalToConstant: height)])
    }
    private func inset(_ view: UIView, in parent: UIView, left: CGFloat, right: CGFloat, top: CGFloat, height: CGFloat) {
        parent.addSubview(view); view.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([view.leadingAnchor.constraint(equalTo: parent.leadingAnchor, constant: left),
            view.trailingAnchor.constraint(equalTo: parent.trailingAnchor, constant: -right),
            view.topAnchor.constraint(equalTo: parent.topAnchor, constant: top), view.heightAnchor.constraint(equalToConstant: height)])
    }
    @objc private func returnToVoice() { onAction?(.mode(.voice)) }
    #if SAYIT_EXPERIMENT
    @objc private func showExperiment(_ gesture: UILongPressGestureRecognizer) {
        if gesture.state == .began { onExperiment?() }
    }
    #endif
}

/// CADisplayLink 會強引用 target；用弱引用的轉接物件，鍵盤釋放時不會被動畫拖住。
@MainActor
private final class WaveLinkProxy: NSObject {
    weak var surface: KeyboardSurface?
    init(_ surface: KeyboardSurface) { self.surface = surface }
    @objc func tick(_ link: CADisplayLink) {
        guard let surface else { link.invalidate(); return }
        surface.stepWave(link)
    }
}
