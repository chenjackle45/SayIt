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
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyMissing), "SayIt App › Groq 金鑰")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyReadFailed("原因")), "SayIt App › Groq 金鑰")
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
                         issue: KeyboardEnvironmentIssue? = nil,
                         settingsFailed: Bool = false) -> KeyboardSurface {
        let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: width, height: 261))
        surface.render(mode: mode, isFix: isFix, page: page, shifted: false, state: state,
                       issue: issue, consent: false, notice: nil, settingsFailed: settingsFailed,
                       returnTitle: "換行", globe: true)
        surface.layoutIfNeeded()
        return surface
    }

    func testThirdRowLettersShareWidthAtPhoneAndTabletSizes() throws {
        for width: CGFloat in [320, 393, 768, 1024] {
            for page in 0...2 {
                let surface = surface(width: width, mode: .typing, page: page)
                let stack = try XCTUnwrap(surface.subviews.first as? UIStackView)
                let third = try XCTUnwrap(stack.arrangedSubviews[3] as? UIStackView)
                let letters = Array(third.arrangedSubviews.dropFirst().dropLast())
                let first = try XCTUnwrap(letters.first)
                for letter in letters {
                    XCTAssertEqual(letter.frame.width, first.frame.width, accuracy: 0.5, "寬度 \(width)、頁面 \(page)")
                }
                XCTAssertEqual(third.arrangedSubviews.first!.frame.width, 46, accuracy: 0.5)
                XCTAssertEqual(third.arrangedSubviews.last!.frame.width, 46, accuracy: 0.5)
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
                let stack = try XCTUnwrap(surface.subviews.first as? UIStackView)
                let top = try XCTUnwrap(stack.arrangedSubviews.first as? UIStackView)
                let toggle = try XCTUnwrap(top.arrangedSubviews.last as? UIStackView)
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
                    let labels = descendants(surface, of: KeyboardKey.self).compactMap(\.accessibilityLabel)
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
                let retry = try XCTUnwrap(keys.first { $0.accessibilityLabel == "重錄" })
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

    func testMicrophoneSettingsAndFailedFallback() throws {
        let available = surface(issue: .microphoneDenied)
        let settings = try XCTUnwrap(descendants(available, of: KeyboardKey.self).first { $0.accessibilityLabel == "前往設定" })
        var openedSettings = false
        available.onAction = { if case .settings = $0 { openedSettings = true } }
        settings.sendActions(for: .touchUpInside)
        XCTAssertTrue(openedSettings)

        let failed = surface(issue: .microphoneDenied, settingsFailed: true)
        let keys = descendants(failed, of: KeyboardKey.self)
        XCTAssertFalse(keys.contains { $0.accessibilityLabel == "前往設定" })
        XCTAssertTrue(descendants(failed, of: UILabel.self).contains { $0.text == "設定 › SayIt › 麥克風" })
        let typing = try XCTUnwrap(keys.first { $0.accessibilityLabel == "先用打字" })
        var switchedToTyping = false
        failed.onAction = { if case .typing = $0 { switchedToTyping = true } }
        typing.sendActions(for: .touchUpInside)
        XCTAssertTrue(switchedToTyping)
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
