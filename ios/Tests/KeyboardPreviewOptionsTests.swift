#if SAYIT_EXPERIMENT
import XCTest

final class KeyboardPreviewOptionsTests: XCTestCase {
    func testNoPreviewArgumentsKeepNormalLaunch() {
        for arguments in [[], ["SayIt"], ["SayIt", "-AppleLanguages", "(zh-Hant)"]] {
            XCTAssertEqual(KeyboardPreviewOptions.launch(arguments: arguments), .normal)
        }
    }

    func testAllTwelveStatesParseWithDarkDefault() {
        let names = ["voice-idle", "voice-recording", "voice-busy", "voice-done",
                     "voice-error-net", "voice-error-key", "voice-error-retry", "type-abc", "type-123",
                     "type-fix", "card-noaccess", "pending"]
        XCTAssertEqual(KeyboardPreviewOptions.State.allCases.map(\.rawValue), names)
        for state in KeyboardPreviewOptions.State.allCases {
            XCTAssertEqual(KeyboardPreviewOptions.launch(arguments: ["SayIt", "-keyboardPreview", state.rawValue]),
                           .preview(KeyboardPreviewOptions(state: state, style: .dark)))
        }
    }

    func testExplicitStylesAndEitherArgumentOrder() {
        for style: KeyboardPreviewOptions.Style in [.dark, .light] {
            for arguments in [
                ["SayIt", "-keyboardPreview", "type-fix", "-previewStyle", style.rawValue],
                ["SayIt", "-previewStyle", style.rawValue, "-keyboardPreview", "type-fix"],
            ] {
                XCTAssertEqual(KeyboardPreviewOptions.launch(arguments: arguments),
                               .preview(KeyboardPreviewOptions(state: .typeFix, style: style)))
            }
        }
    }

    func testInvalidArgumentsStayOutOfNormalLaunchAndExplainReason() {
        let cases: [([String], String)] = [
            (["-keyboardPreview"], "-keyboardPreview 缺少值"),
            (["-previewStyle"], "-previewStyle 缺少值"),
            (["-keyboardPreview", "unknown"], "未知的預覽狀態：unknown"),
            (["-keyboardPreview", ""], "未知的預覽狀態："),
            (["-keyboardPreview", "-previewStyle", "dark"], "未知的預覽狀態：-previewStyle"),
            (["-keyboardPreview", "voice-idle", "-previewStyle"], "-previewStyle 缺少值"),
            (["-keyboardPreview", "voice-idle", "-previewStyle", "sepia"], "未知的預覽外觀：sepia"),
            (["-previewStyle", "light"], "請使用 -keyboardPreview 指定預覽狀態"),
        ]
        for (arguments, reason) in cases {
            XCTAssertEqual(KeyboardPreviewOptions.launch(arguments: arguments), .invalid(reason))
        }
    }

    func testVoiceFixturesUseFixedSessionValues() {
        let expected: [(KeyboardPreviewOptions.State, RecordingSession.State)] = [
            (.voiceIdle, .idle), (.voiceRecording, .recording), (.voiceBusy, .transcribing),
            (.voiceDone, .inserted), (.voiceErrorNet, .error(.timeout)),
            (.voiceErrorKey, .error(.unauthorized)), (.voiceErrorRetry, .error(.rateLimited)),
        ]
        for (preview, state) in expected {
            let fixture = KeyboardPreviewFixture(preview)
            XCTAssertEqual(fixture.mode, .voice)
            XCTAssertEqual(fixture.state, state)
            XCTAssertNil(fixture.issue)
            XCTAssertFalse(fixture.isFix)
            XCTAssertEqual(fixture.page, 0)
            XCTAssertEqual(fixture.seconds, preview == .voiceRecording || preview == .voiceBusy ? 7 : 0)
        }
        XCTAssertEqual(KeyboardPreviewFixture(.voiceDone).inputText, "明天下午三點的會議改到四樓會議室。")
    }

    func testTypingCardAndPendingFixtures() {
        for (state, page, isFix) in [
            (KeyboardPreviewOptions.State.typeABC, 0, false), (.type123, 1, false), (.typeFix, 0, true),
        ] {
            let fixture = KeyboardPreviewFixture(state)
            XCTAssertEqual(fixture.mode, .typing)
            XCTAssertEqual(fixture.page, page)
            XCTAssertEqual(fixture.isFix, isFix)
            XCTAssertEqual(fixture.state, .idle)
            XCTAssertNil(fixture.issue)
            XCTAssertEqual(fixture.inputText, isFix ? "會議改到四樓會議室。" : "")
            XCTAssertEqual(fixture.selectedText, isFix ? "四樓" : nil)
        }
        let card = KeyboardPreviewFixture(.cardNoAccess)
        XCTAssertEqual(card.mode, .voice)
        XCTAssertEqual(card.state, .idle)
        XCTAssertEqual(card.issue, .fullAccessRequired)
        let pending = KeyboardPreviewFixture(.pending)
        XCTAssertEqual(pending.mode, .voice)
        XCTAssertEqual(pending.state, .readyToInsert(automatically: false))
        XCTAssertNil(pending.issue)
    }

    func testTypingVariantRetainsPendingResult() {
        var fixture = KeyboardPreviewFixture(.pending)
        fixture.mode = .typing
        XCTAssertEqual(fixture.mode, .typing)
        XCTAssertEqual(fixture.state, .readyToInsert(automatically: false))
        XCTAssertFalse(fixture.isFix)
        XCTAssertEqual(fixture.page, 0)
    }
}

#if canImport(UIKit)
import UIKit

@MainActor
final class KeyboardPreviewFixtureSurfaceTests: XCTestCase {
    func testEveryFixtureFitsExactExtensionHeightWithoutOwnGlobeKey() {
        var fixtures = KeyboardPreviewOptions.State.allCases.map { ($0.rawValue, KeyboardPreviewFixture($0)) }
        var typingPending = KeyboardPreviewFixture(.pending)
        typingPending.mode = .typing
        fixtures.append(("打字待插入", typingPending))
        for (name, fixture) in fixtures {
            let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 393, height: KeyboardTokens.Layout.height))
            surface.render(mode: fixture.mode, isFix: fixture.isFix, page: fixture.page, shifted: false,
                           state: fixture.state, issue: fixture.issue, consent: false, notice: nil,
                           settingsFailed: false, returnTitle: "傳送", globe: false, selectedText: fixture.selectedText)
            surface.updateTime(fixture.seconds)
            surface.layoutIfNeeded()
            XCTAssertEqual(surface.bounds.height, 261)
            if name == "type-fix" {
                XCTAssertTrue(descendants(surface).compactMap { $0 as? UIButton }
                    .contains { $0.accessibilityLabel == "重講選取的字" && $0.isEnabled })
            }
            let views = descendants(surface)
            XCTAssertFalse(views.contains { $0.accessibilityLabel == "下一個鍵盤" }, name)
            for key in views.compactMap({ $0 as? KeyboardKey }) {
                let frame = key.convert(key.bounds, to: surface)
                XCTAssertGreaterThanOrEqual(frame.minY, -0.1, name)
                XCTAssertLessThanOrEqual(frame.maxY, 261.1, name)
            }
        }
    }

    private func descendants(_ view: UIView) -> [UIView] {
        view.subviews + view.subviews.flatMap(descendants)
    }
}
#endif
#endif
