import XCTest

final class KeyboardPresentationTests: XCTestCase {
    func testEveryReturnTypeAndFallback() {
        let expected = ["換行", "前往", "Google", "加入", "下一個", "路由", "搜尋", "傳送", "Yahoo", "完成", "緊急電話", "繼續"]
        for (raw, title) in expected.enumerated() {
            XCTAssertEqual(KeyboardPresentation.returnTitle(rawValue: raw), title)
        }
        XCTAssertEqual(KeyboardPresentation.returnTitle(rawValue: nil), "換行")
        XCTAssertEqual(KeyboardPresentation.returnTitle(rawValue: 99), "換行")
    }

    func testHeaderUsesSessionStateAndKeepsTypingTabsVisible() {
        let pairs: [(RecordingSession.State, KeyboardPresentation.Badge)] = [
            (.idle, .none), (.recording, .recording), (.transcribing, .transcribing),
            (.readyToInsert(automatically: false), .pending),
            (.readyToInsert(automatically: true), .pending), (.inserted, .inserted),
            (.error(.timeout), .none), (.error(.unauthorized), .none),
            (.error(.noSpeech), .none), (.error(.rateLimited), .none),
        ]
        for (state, badge) in pairs {
            XCTAssertEqual(KeyboardPresentation.badge(for: state), badge)
            XCTAssertTrue(KeyboardPresentation.showsBrand(mode: .voice, badge: badge))
            XCTAssertEqual(KeyboardPresentation.showsBrand(mode: .typing, badge: badge), badge == .none)
        }
    }

    func testCardsKeepCommaAndDeleteInBottomRow() {
        let issues: [KeyboardEnvironmentIssue] = [.fullAccessRequired, .keyMissing, .keyReadFailed("讀取失敗"), .microphoneDenied, .offline]
        for issue in issues {
            XCTAssertTrue(KeyboardPresentation.movesEditingKeysToBottom(issue: issue, consent: false))
        }
        XCTAssertTrue(KeyboardPresentation.movesEditingKeysToBottom(issue: nil, consent: true))
        XCTAssertFalse(KeyboardPresentation.movesEditingKeysToBottom(issue: nil, consent: false))
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .fullAccessRequired), "設定 › 一般 › 鍵盤 › 鍵盤 › SayIt › 允許完整取用")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .microphoneDenied), "設定 › SayIt › 麥克風")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyMissing), "打開 SayIt App › 右上角齒輪 › 轉錄與整理")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyReadFailed("原因")), "打開 SayIt App › 右上角齒輪 › 轉錄與整理")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .offline), "連上網路後再試；也可以先用打字")
    }

    func testDeleteWordWithSelectionDoesNotDeletePreviousText() {
        XCTAssertEqual(KeyboardPresentation.previousWordDeleteCount(context: "abcdef", selectedText: "XYZ"), 1)
        XCTAssertEqual(KeyboardPresentation.previousWordDeleteCount(context: nil, selectedText: "XYZ"), 1)
        XCTAssertEqual(KeyboardPresentation.previousWordDeleteCount(context: "abcdef", selectedText: nil), 6)
        XCTAssertEqual(KeyboardPresentation.previousWordDeleteCount(context: "abcdef", selectedText: ""), 6)
        XCTAssertEqual(KeyboardPresentation.previousWordDeleteCount(context: nil, selectedText: nil), 0)
    }

    func testOnlyWebKitNotAllowedErrorMeansDenied() {
        XCTAssertTrue(KeyboardPresentation.isMicrophoneDenied("NotAllowedError: Permission denied"))
        for reason in ["NotReadableError: 裝置忙碌", "AbortError: NotAllowedError", "WebKit 程序中止", "收音頁尚未就緒"] {
            XCTAssertFalse(KeyboardPresentation.isMicrophoneDenied(reason))
        }
    }
}

#if canImport(UIKit)
import UIKit

@MainActor
final class KeyboardSurfaceTests: XCTestCase {
    private func descendants<T: UIView>(_ view: UIView, of type: T.Type) -> [T] {
        view.subviews.flatMap { child in
            (child as? T).map { [$0] } ?? []
        } + view.subviews.flatMap { descendants($0, of: type) }
    }

    private func surface(width: CGFloat = 320, mode: KeyboardPresentation.Mode = .voice,
                         page: Int = 0, isFix: Bool = false,
                         state: RecordingSession.State = .idle,
                         issue: KeyboardEnvironmentIssue? = nil) -> KeyboardSurface {
        let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: width, height: 261))
        surface.render(mode: mode, isFix: isFix, page: page, shifted: false, state: state,
                       issue: issue, prompt: nil, notice: nil,
                       returnTitle: "換行", globe: true)
        surface.layoutIfNeeded()
        return surface
    }

    func testThirdRowLettersShareWidthAtPhoneAndTabletSizes() throws {
        for width: CGFloat in [320, 393, 768, 1024] {
            for page in 0...2 {
                let surface = surface(width: width, mode: .typing, page: page)
                let stack = try XCTUnwrap(surface.subviews.compactMap { $0 as? UIStackView }.first)
                let third = try XCTUnwrap(stack.arrangedSubviews[3] as? UIStackView)
                let buttons = third.arrangedSubviews.compactMap { $0 as? KeyboardKey }
                let letters = Array(buttons.dropFirst().dropLast())
                let first = try XCTUnwrap(letters.first)
                for letter in letters {
                    XCTAssertEqual(letter.frame.width, first.frame.width, accuracy: 0.5, "寬度 \(width)、頁面 \(page)")
                }
                XCTAssertEqual(buttons.first!.frame.width, 52, accuracy: 0.5)
                XCTAssertEqual(buttons.last!.frame.width, 52, accuracy: 0.5)
                let expected = page == 0 ? ["單次大寫", "z", "x", "c", "v", "b", "n", "m", "刪除"]
                    : [page == 1 ? "#+=" : "123", ".", ",", "?", "!", "'", "刪除"]
                XCTAssertEqual(buttons.compactMap(\.accessibilityLabel), expected)
                var previousEnd = KeyboardTokens.Layout.rowInset
                for button in buttons {
                    XCTAssertGreaterThanOrEqual(button.frame.minX, previousEnd - 0.1, "寬度 \(width)、頁面 \(page)")
                    XCTAssertLessThanOrEqual(button.frame.maxX, width - KeyboardTokens.Layout.rowInset + 0.1)
                    previousEnd = button.frame.maxX
                }
                if page == 0 {
                    XCTAssertLessThanOrEqual(first.frame.width, (width - 2 * KeyboardTokens.Layout.rowInset) / 10 + 0.1)
                    if width == 393 { XCTAssertEqual(first.frame.width, 38.7, accuracy: 0.1) }
                }
            }
        }
    }

    func testCardActionsKeepSampleFontAndOutlineAcrossAppearances() throws {
        let surface = surface(width: 393, issue: .fullAccessRequired)
        let keys = descendants(surface, of: KeyboardKey.self)
        for (title, border) in [("前往設定", KeyboardTokens.Layout.secondaryOutlineWidth), ("先用打字", CGFloat.zero)] {
            let key = try XCTUnwrap(keys.first { $0.accessibilityLabel == title })
            let caption = try XCTUnwrap(descendants(key, of: UILabel.self).first { $0.text == title })
            XCTAssertEqual(caption.font, UIFont.systemFont(ofSize: KeyboardTokens.Font.cardAction,
                weight: UIFont.Weight(rawValue: KeyboardTokens.Font.semibold)))
            for style in [UIUserInterfaceStyle.light, .dark] {
                key.traitOverrides.userInterfaceStyle = style
                key.didMoveToWindow()
                XCTAssertEqual(key.cap.layer.borderWidth, border)
            }
        }
    }

    func testSelectionRespeakReplacesReservedKeysAndUpdatesInPlace() throws {
        let surface = surface(width: 393, mode: .typing, isFix: true)
        let keys = descendants(surface, of: KeyboardKey.self)
        XCTAssertFalse(keys.contains { $0.accessibilityLabel == "撤銷剛才那段" || $0.accessibilityLabel == "重講" })
        let key = try XCTUnwrap(keys.first { $0.accessibilityLabel == "重講選取的字" })
        XCTAssertFalse(key.isEnabled)
        XCTAssertEqual(key.alpha, 0.5)
        XCTAssertEqual(key.accessibilityHint, "先選取要改的字")
        let row = try XCTUnwrap(key.superview as? UIStackView)
        XCTAssertEqual(row.arrangedSubviews.count, 1)
        XCTAssertEqual(key.frame.width, 387, accuracy: 0.5)
        let labels = descendants(key, of: UILabel.self)
        let title = try XCTUnwrap(labels.first { $0.text == "重講選取的字" })
        XCTAssertEqual(title.font, UIFont.systemFont(ofSize: KeyboardTokens.Font.fix,
            weight: UIFont.Weight(rawValue: KeyboardTokens.Font.semibold)))
        XCTAssertFalse(descendants(key, of: UIImageView.self).isEmpty)
        let before = keys.map(ObjectIdentifier.init)
        surface.updateSelection("選取")
        XCTAssertTrue(key.isEnabled)
        XCTAssertEqual(key.alpha, 1)
        XCTAssertTrue(labels.contains { $0.text == "錄完後，點頂列取代選取" })
        XCTAssertEqual(key.accessibilityHint, "錄完後，點頂列取代選取")
        XCTAssertEqual(before, descendants(surface, of: KeyboardKey.self).map(ObjectIdentifier.init))
        var started = false
        surface.onAction = { if case .respeakSelection = $0 { started = true } }
        key.sendActions(for: .touchUpInside)
        XCTAssertTrue(started)
        for unavailable: String? in [nil, ""] {
            surface.updateSelection(unavailable)
            XCTAssertFalse(key.isEnabled)
            XCTAssertEqual(key.accessibilityHint, "先選取要改的字")
        }
    }

    func testNoAccessCardKeepsTitleAndActionIconsBesideCaptions() throws {
        let surface = surface(width: 393, issue: .fullAccessRequired)
        let heading = try XCTUnwrap(descendants(surface, of: UILabel.self).first { $0.text == "語音需要開啟「完整取用」" })
        let titleRow = try XCTUnwrap(heading.superview as? UIStackView)
        let titleIcon = try XCTUnwrap(titleRow.arrangedSubviews.first as? UIImageView)
        XCTAssertNotNil(titleIcon.image)
        XCTAssertEqual(titleIcon.frame.size, CGSize(width: 18, height: 18))
        XCTAssertEqual(titleRow.spacing, 8)
        XCTAssertEqual(titleRow.arrangedSubviews.last, heading)
        for title in ["前往設定", "先用打字"] {
            let key = try XCTUnwrap(descendants(surface, of: KeyboardKey.self).first { $0.accessibilityLabel == title })
            let caption = try XCTUnwrap(descendants(key, of: UILabel.self).first { $0.text == title })
            let content = try XCTUnwrap(caption.superview as? UIStackView)
            let icon = try XCTUnwrap(content.arrangedSubviews.first as? UIImageView)
            XCTAssertNotNil(icon.image)
            XCTAssertEqual(icon.frame.size, CGSize(width: 16, height: 16))
            XCTAssertEqual(content.axis, .horizontal)
            XCTAssertEqual(content.spacing, 6)
            XCTAssertEqual(content.arrangedSubviews.last, caption)
            let contentWidth = content.systemLayoutSizeFitting(UIView.layoutFittingCompressedSize).width
            XCTAssertEqual(key.intrinsicContentSize.width, max(96, contentWidth + 28), accuracy: 0.1)
            XCTAssertGreaterThanOrEqual(key.frame.width, key.intrinsicContentSize.width - 0.1)
            XCTAssertGreaterThanOrEqual(key.frame.width, 96)
        }
    }

    func testNarrowCardScrollsActionsWithoutCompressingOrOverlapping() throws {
        let surface = surface(width: 320, state: .recording, issue: .fullAccessRequired)
        let keys = descendants(surface, of: KeyboardKey.self)
        let cancel = try XCTUnwrap(keys.first { $0.accessibilityLabel == "取消" })
        let row = try XCTUnwrap(cancel.superview as? UIStackView)
        let scroll = try XCTUnwrap(row.superview as? UIScrollView)
        var previousEnd: CGFloat = 0
        for key in row.arrangedSubviews.compactMap({ $0 as? KeyboardKey }) {
            XCTAssertGreaterThanOrEqual(key.frame.width, key.intrinsicContentSize.width - 0.1)
            XCTAssertGreaterThanOrEqual(key.frame.minX, previousEnd - 0.1)
            previousEnd = key.frame.maxX
        }
        XCTAssertGreaterThan(row.frame.width, scroll.bounds.width)
        XCTAssertGreaterThan(scroll.contentSize.width, scroll.bounds.width)
    }

    func testOnlyTranscribingCapsuleShowsIndeterminateBottomSweep() throws {
        let states: [RecordingSession.State] = [.idle, .recording, .transcribing,
            .readyToInsert(automatically: false), .inserted, .error(.timeout)]
        for state in states {
            let surface = surface(width: 393, state: state)
            let tracks = descendants(surface, of: UIView.self).filter { $0.accessibilityIdentifier == "transcribingProgress" }
            XCTAssertEqual(tracks.count, state == .transcribing ? 1 : 0)
            if state == .transcribing {
                let track = try XCTUnwrap(tracks.first)
                let cap = try XCTUnwrap(track.superview)
                let sweep = try XCTUnwrap(track.subviews.first)
                XCTAssertEqual(track.frame, cap.bounds)
                XCTAssertTrue(track.clipsToBounds)
                XCTAssertEqual(track.layer.cornerRadius, cap.layer.cornerRadius)
                XCTAssertEqual(sweep.frame.height, 4, accuracy: 0.1)
                XCTAssertEqual(sweep.frame.maxY, cap.bounds.height, accuracy: 0.1)
                XCTAssertEqual(sweep.frame.width, cap.bounds.width * 0.4, accuracy: 0.1)
                XCTAssertEqual(sweep.frame.minX, -sweep.frame.width, accuracy: 0.1)
                XCTAssertEqual(sweep.alpha, 0.75)
                let animation = try XCTUnwrap(sweep.layer.animation(forKey: "sweep") as? CABasicAnimation)
                XCTAssertEqual(animation.duration, 1.1)
                XCTAssertEqual(animation.toValue as? CGFloat, cap.bounds.width * 1.4)
                XCTAssertEqual(animation.repeatCount, .infinity)
                XCTAssertEqual(animation.timingFunction, CAMediaTimingFunction(name: .easeInEaseOut))
            }
        }
    }

    func testHeaderConstraintsAndFunctionTouchTargetsFit261Points() throws {
        let cases: [(KeyboardPresentation.Mode, Bool, RecordingSession.State, KeyboardEnvironmentIssue?)] = [
            (.voice, false, .idle, nil), (.voice, false, .recording, .offline),
            (.voice, false, .readyToInsert(automatically: false), .offline),
            (.voice, false, .idle, .microphoneDenied),
            (.typing, false, .idle, nil), (.typing, false, .readyToInsert(automatically: false), nil),
            (.typing, true, .recording, nil),
        ]
        for width: CGFloat in [320, 393, 768, 1024] {
            for (mode, isFix, state, issue) in cases {
                let surface = surface(width: width, mode: mode, isFix: isFix, state: state, issue: issue)
                let stack = try XCTUnwrap(surface.subviews.compactMap { $0 as? UIStackView }.first)
                let top = try XCTUnwrap(stack.arrangedSubviews.first as? UIStackView)
                let toggle = try XCTUnwrap(top.arrangedSubviews.last)
                // 父列 45、子列 44 都成立，避免 fill 造成 required 高度互斥。
                XCTAssertEqual(top.frame.height, 45, accuracy: 0.1)
                XCTAssertEqual(toggle.frame.height, 44, accuracy: 0.1)
                XCTAssertEqual(toggle.center.y, top.bounds.midY, accuracy: 0.1)
                for key in descendants(surface, of: KeyboardKey.self) {
                    XCTAssertGreaterThanOrEqual(key.frame.height, 44 - 0.1)
                    if (key.accessibilityLabel ?? "").count > 1 {
                        XCTAssertGreaterThanOrEqual(key.frame.width, 44 - 0.1, key.accessibilityLabel ?? "")
                    }
                    let frame = key.convert(key.bounds, to: surface)
                    XCTAssertGreaterThanOrEqual(frame.minX, -0.1)
                    XCTAssertLessThanOrEqual(frame.maxX, width + 0.1)
                    XCTAssertGreaterThanOrEqual(frame.minY, -0.1)
                    XCTAssertLessThanOrEqual(frame.maxY, 261 + 0.1)
                }
                if mode == .typing {
                    let labels = descendants(surface, of: UIButton.self).compactMap(\.accessibilityLabel)
                    XCTAssertTrue(labels.contains("ABC"))
                    XCTAssertTrue(labels.contains("修正"))
                }
            }
        }
    }

    func testErrorActionsKeepRetryCenteredAtPhoneAndTabletSizes() throws {
        for width: CGFloat in [320, 393, 768, 1024] {
            for failure in RecordingSession.Failure.allCases {
                let surface = surface(width: width, state: .error(failure))
                let keys = descendants(surface, of: KeyboardKey.self)
                let abandon = try XCTUnwrap(keys.first { $0.accessibilityLabel == "放棄" })
                let expected = failure.canRetry ? "重試" : "重錄"
                let retry = try XCTUnwrap(keys.first { $0.accessibilityLabel == expected })
                var action = ""
                surface.onAction = {
                    switch $0 {
                    case .retry: action = "重試"
                    case .microphone: action = "重錄"
                    default: break
                    }
                }
                retry.sendActions(for: .touchUpInside)
                XCTAssertEqual(action, expected)
                let delete = try XCTUnwrap(keys.first { $0.accessibilityLabel == "刪除" })
                XCTAssertEqual(abandon.frame.width, 56, accuracy: 0.5)
                XCTAssertEqual(delete.frame.width, 56, accuracy: 0.5)
                XCTAssertGreaterThan(retry.frame.width, 2 * abandon.frame.width)
                XCTAssertEqual(retry.convert(retry.bounds, to: surface).midX, width / 2, accuracy: 0.5)
            }
        }
    }

    func testPrimaryPressedTextContrastInBothAppearances() throws {
        func luminance(_ color: UIColor, style: UIUserInterfaceStyle) -> CGFloat {
            var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0, alpha: CGFloat = 0
            color.resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
                .getRed(&red, green: &green, blue: &blue, alpha: &alpha)
            func linear(_ channel: CGFloat) -> CGFloat {
                channel <= 0.04045 ? channel / 12.92 : pow((channel + 0.055) / 1.055, 2.4)
            }
            return 0.2126 * linear(red) + 0.7152 * linear(green) + 0.0722 * linear(blue)
        }
        let key = KeyboardKey("主要", primary: true) {}
        let caption = try XCTUnwrap(descendants(key, of: UILabel.self).first)
        key.isHighlighted = true
        let background = try XCTUnwrap(key.cap.backgroundColor)
        for style in [UIUserInterfaceStyle.light, .dark] {
            let ink = luminance(caption.textColor, style: style)
            let fill = luminance(background, style: style)
            XCTAssertGreaterThanOrEqual((max(ink, fill) + 0.05) / (min(ink, fill) + 0.05), 4.5)
        }
    }

    func testReturnUpdateKeepsOtherKeysAndHeldDeleteAlive() throws {
        let surface = surface(mode: .typing)
        let before = descendants(surface, of: KeyboardKey.self)
        let enter = try XCTUnwrap(before.first { $0.accessibilityLabel == "換行" })
        let delete = try XCTUnwrap(before.first { $0.accessibilityLabel == "刪除" })
        var deletes = 0
        surface.onAction = { if case .delete = $0 { deletes += 1 } }
        let hold = BeganLongPress()
        delete.perform(NSSelectorFromString("holdKey:"), with: hold)
        defer { surface.stopRepeating() }
        XCTAssertEqual(deletes, 1)
        surface.updateReturnTitle("搜尋")
        XCTAssertEqual(enter.accessibilityLabel, "搜尋")
        XCTAssertEqual(descendants(enter, of: UILabel.self).first?.text, "搜尋")
        XCTAssertEqual(before.map(ObjectIdentifier.init), descendants(surface, of: KeyboardKey.self).map(ObjectIdentifier.init))
        XCTAssertTrue(delete.isHighlighted)
        RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        XCTAssertGreaterThan(deletes, 1, "更新 Return 不應停止原本的長按計時器")
    }

    func testVoiceCirclesCapsuleAndBottomMatchSample() throws {
        let surface = surface(width: 393)
        let keys = descendants(surface, of: KeyboardKey.self)
        let left = try XCTUnwrap(keys.first { $0.accessibilityLabel == "，" })
        let right = try XCTUnwrap(keys.first { $0.accessibilityLabel == "刪除" })
        let mic = try XCTUnwrap(keys.first { $0.accessibilityLabel == "開始錄音" })
        for key in [left, right] {
            XCTAssertEqual(key.frame.size, CGSize(width: 56, height: 56))
            XCTAssertEqual(key.cap.frame.size, CGSize(width: 52, height: 52))
            XCTAssertEqual(key.cap.layer.cornerRadius, 26)
            XCTAssertEqual(key.convert(key.bounds, to: surface).minY, 103, accuracy: 0.1)
        }
        XCTAssertEqual(left.convert(left.bounds, to: surface).minX, 14, accuracy: 0.1)
        XCTAssertEqual(right.convert(right.bounds, to: surface).minX, 323, accuracy: 0.1)
        XCTAssertEqual(mic.frame.size, CGSize(width: 200, height: 76))
        XCTAssertEqual(mic.cap.frame.size, CGSize(width: 200, height: 68))
        XCTAssertEqual(mic.convert(mic.bounds, to: surface).minY, 93, accuracy: 0.1)
        let space = try XCTUnwrap(keys.first { $0.accessibilityLabel == "空白" })
        XCTAssertEqual(space.convert(space.bounds, to: surface).minY, 201, accuracy: 0.1)
        XCTAssertEqual(space.cap.frame.height, 48, accuracy: 0.1)
    }

    func testToggleSendsOwnModeAndClearlyMarksSelection() throws {
        let surface = surface(width: 393)
        let buttons = descendants(surface, of: UIButton.self)
        let voice = try XCTUnwrap(buttons.first { $0.accessibilityLabel == "語音" })
        let typing = try XCTUnwrap(buttons.first { $0.accessibilityLabel == "打字" })
        XCTAssertTrue(voice.accessibilityTraits.contains(.selected))
        XCTAssertFalse(typing.accessibilityTraits.contains(.selected))
        XCTAssertEqual(typing.frame.size, CGSize(width: 52, height: 44))
        XCTAssertTrue(descendants(typing, of: UILabel.self).contains { $0.text == "ABC" })
        var received: KeyboardPresentation.Mode?
        surface.onAction = { if case .mode(let mode) = $0 { received = mode } }
        typing.sendActions(for: .touchUpInside)
        XCTAssertEqual(received, .typing)
        voice.sendActions(for: .touchUpInside)
        XCTAssertEqual(received, .voice)
    }

    func testReturnChangesColorInPlaceBothDirections() throws {
        let surface = surface(mode: .typing)
        let enter = try XCTUnwrap(descendants(surface, of: KeyboardKey.self).first { $0.accessibilityLabel == "換行" })
        for style in [UIUserInterfaceStyle.dark, .light] {
            let traits = UITraitCollection(userInterfaceStyle: style)
            XCTAssertEqual(enter.cap.backgroundColor?.resolvedColor(with: traits), KeyboardColors.function.resolvedColor(with: traits))
            surface.updateReturnTitle("搜尋")
            XCTAssertEqual(enter.cap.backgroundColor?.resolvedColor(with: traits), KeyboardColors.primary.resolvedColor(with: traits))
            surface.updateReturnTitle("換行")
            XCTAssertEqual(enter.cap.backgroundColor?.resolvedColor(with: traits), KeyboardColors.function.resolvedColor(with: traits))
        }
    }

    func testRetryCardsReplacePendingActionsUntilAnswered() {
        let surface = surface()
        for prompt in [SpeechRequest.Prompt.changeSource("切換來源？"), .audio(.iCloud), .enhancement(.iCloud, .groq)] {
            surface.render(mode: .voice, isFix: false, page: 0, shifted: false, state: .idle, issue: nil,
                           prompt: prompt, notice: nil, returnTitle: "換行", globe: true, pendingDuration: 3)
            let actions = descendants(surface, of: UIButton.self).compactMap(\.accessibilityLabel)
            XCTAssertFalse(actions.contains("重送"))
            XCTAssertFalse(actions.contains("放棄"))
            XCTAssertFalse(actions.contains("同意並錄音"))
            XCTAssertTrue(actions.contains(prompt == .changeSource("切換來源？") ? "確認" : "同意"))
            XCTAssertTrue(actions.contains(prompt == .enhancement(.iCloud, .groq) ? "拒絕並保留錄音" : "取消"))
            XCTAssertTrue(descendants(surface, of: UILabel.self).contains { $0.text == prompt.body })
        }
        surface.render(mode: .voice, isFix: false, page: 0, shifted: false, state: .idle, issue: .keyMissing,
                       prompt: nil, notice: SyncError.sourceChanged.localizedDescription, returnTitle: "換行",
                       globe: true, pendingDuration: 3)
        let pending = descendants(surface, of: UILabel.self).first { $0.accessibilityIdentifier == "pendingRecording" }
        XCTAssertEqual(pending?.text, SyncError.sourceChanged.localizedDescription)
    }

    func testNarrowPendingHeaderFitsAndKeepsTabs() throws {
        let surface = surface(width: 320, mode: .typing, state: .readyToInsert(automatically: false))
        for name in ["ABC", "修正", "插入", "放棄待插入", "語音", "打字"] {
            let button = try XCTUnwrap(descendants(surface, of: UIButton.self).first { $0.accessibilityLabel == name })
            let frame = button.convert(button.bounds, to: surface)
            XCTAssertGreaterThanOrEqual(frame.minX, 0)
            XCTAssertLessThanOrEqual(frame.maxX, 320)
        }
    }

    func testSelectionPendingUsesReplacementTitleAndRetainsDiscardAction() throws {
        for issue: KeyboardEnvironmentIssue? in [nil, .offline] {
            let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 393, height: 261))
            surface.render(mode: .voice, isFix: false, page: 0, shifted: false,
                           state: .readyToInsert(automatically: false), issue: issue, prompt: nil,
                           notice: nil, returnTitle: "換行", globe: false,
                           replacesSelection: true)
            surface.layoutIfNeeded()
            let buttons = descendants(surface, of: UIButton.self)
            let replace = try XCTUnwrap(buttons.first { $0.accessibilityLabel == "取代選取" })
            let caption = try XCTUnwrap(descendants(replace, of: UILabel.self).first)
            XCTAssertEqual(caption.text, "取代選取")
            XCTAssertTrue(caption.adjustsFontSizeToFitWidth)
            XCTAssertTrue(buttons.contains { $0.accessibilityLabel == "放棄待插入" })
        }
    }

    func testRetryErrorWithEnvironmentCardStillAllowsAbandonment() throws {
        let surface = surface(state: .error(.timeout), issue: .offline)
        let abandon = try XCTUnwrap(descendants(surface, of: KeyboardKey.self).first { $0.accessibilityLabel == "放棄" })
        var cancelled = false
        surface.onAction = { if case .cancel = $0 { cancelled = true } }
        abandon.sendActions(for: .touchUpInside)
        XCTAssertTrue(cancelled)
    }

    func testPermissionCardsShowPathAndTypingWithoutSettingsButton() throws {
        // 鍵盤擴充開不了系統設定：卡片不能放按了沒反應的「前往設定」，只給完整路徑與「先用打字」。
        for issue in [KeyboardEnvironmentIssue.microphoneDenied, .fullAccessRequired] {
            let card = surface(issue: issue)
            let keys = descendants(card, of: KeyboardKey.self)
            XCTAssertFalse(keys.contains { $0.accessibilityLabel == "前往設定" })
            let typing = try XCTUnwrap(keys.first { $0.accessibilityLabel == "先用打字" })
            var switchedToTyping = false
            card.onAction = { if case .typing = $0 { switchedToTyping = true } }
            typing.sendActions(for: .touchUpInside)
            XCTAssertTrue(switchedToTyping)
        }
        XCTAssertTrue(descendants(surface(issue: .microphoneDenied), of: UILabel.self).contains { $0.text == "設定 › SayIt › 麥克風" })
    }

    func testPendingOfflineCardRetainsInsertAndCancel() throws {
        let surface = surface(state: .readyToInsert(automatically: false), issue: .offline)
        let keys = descendants(surface, of: KeyboardKey.self)
        let insert = try XCTUnwrap(keys.first { $0.accessibilityLabel == "插入" })
        let cancel = try XCTUnwrap(keys.first { $0.accessibilityLabel == "放棄待插入" })
        var actions: [String] = []
        surface.onAction = {
            switch $0 {
            case .insert: actions.append("插入")
            case .cancel: actions.append("放棄")
            default: break
            }
        }
        insert.sendActions(for: .touchUpInside)
        cancel.sendActions(for: .touchUpInside)
        XCTAssertEqual(actions, ["插入", "放棄"])
        XCTAssertTrue(keys.contains { $0.accessibilityLabel == "先用打字" })
    }
}

private final class BeganLongPress: UILongPressGestureRecognizer {
    override var state: UIGestureRecognizer.State {
        get { .began }
        set { }
    }
}
#endif
