import XCTest

final class KeyboardPresentationTests: XCTestCase {
    func testClearReadsShortContextsAndRestoresInOrder() throws {
        var text = "甲👨‍👩‍👧‍👦\n乙"
        let original = text
        var reads = 0
        var now: TimeInterval = 8
        let document = UUID()
        let undo = try XCTUnwrap(ClearUndo(document: document, selected: nil, after: "後", read: {
            reads += 1
            return text.isEmpty ? nil : String(text.suffix(2))
        }, delete: { text.removeLast(); now = 10 }, now: now))
        XCTAssertEqual(reads, 3)
        XCTAssertEqual(text, "")
        XCTAssertTrue(undo.matches(document: document, before: nil, after: "後", selected: nil, now: 14.999))
        XCTAssertFalse(undo.matches(document: document, before: nil, after: "後", selected: nil, now: 15))
        XCTAssertFalse(undo.matches(document: UUID(), before: nil, after: "後", selected: nil, now: 11))
        XCTAssertFalse(undo.matches(document: document, before: "！", after: "後", selected: nil, now: 11))
        XCTAssertFalse(undo.matches(document: document, before: nil, after: "", selected: nil, now: 11))
        XCTAssertFalse(undo.matches(document: document, before: nil, after: "後", selected: "字", now: 11))
        text.append(undo.text)
        XCTAssertEqual(text, original)
    }

    func testClearAndUndoSingleBatch() throws {
        var text = "早安👋🏽"
        let original = text
        let document = UUID()
        let undo = try XCTUnwrap(ClearUndo(document: document, selected: nil, after: text.isEmpty ? "後" : nil,
                                           read: { text }, delete: { text.removeLast() }))
        XCTAssertEqual(text, "")
        XCTAssertTrue(undo.matches(document: document, before: text, after: "後", selected: nil))
        text.append(undo.text)
        XCTAssertEqual(text, original)
    }

    func testClearNeedsContextAndNoSelection() {
        XCTAssertNil(ClearUndo(document: UUID(), selected: "字", after: nil,
                               read: { "甲" }, delete: { XCTFail() }))
        for empty: String? in [nil, ""] {
            var reads = 0
            XCTAssertNil(ClearUndo(document: UUID(), selected: nil, after: nil, read: {
                reads += 1
                return empty
            }, delete: { XCTFail() }))
            XCTAssertEqual(reads, 1)
        }
    }

    /// 系統把編號宣告成一定有值，輸入框被收走時卻回傳空值；直接讀會當掉。
    func testDocumentIdentifierToleratesMissingValue() {
        final class Proxy: NSObject { @objc dynamic var documentIdentifier: NSUUID? }
        let proxy = Proxy()
        XCTAssertNil(KeyboardPresentation.documentIdentifier(of: proxy))
        let id = UUID()
        proxy.documentIdentifier = id as NSUUID
        XCTAssertEqual(KeyboardPresentation.documentIdentifier(of: proxy), id)
    }

    func testMissingDocumentNeverClearsOrRestores() throws {
        XCTAssertNil(ClearUndo(document: nil, selected: nil, after: nil, read: { "甲" }, delete: { XCTFail("沒有編號不可刪字") }))
        var text = "甲"
        let undo = try XCTUnwrap(ClearUndo(document: UUID(), selected: nil, after: nil, read: { text }, delete: { text.removeLast() }))
        XCTAssertTrue(text.isEmpty)
        XCTAssertFalse(undo.matches(document: nil, before: "", after: nil, selected: nil))
    }

    func testMissingDocumentDropsVoiceComma() throws {
        XCTAssertNil(VoiceComma(document: nil, text: "甲，", previous: "前", after: "前甲，"))
        let mark = try XCTUnwrap(VoiceComma(document: UUID(), text: "甲，", previous: "前", after: "前甲，"))
        XCTAssertNil(mark.revalidated(document: nil, before: "前甲，", selected: nil))
    }

    func testClearStopsAfterFiftyBatchesOrIdenticalContext() {
        let distinct = String((0..<51).map { Character(UnicodeScalar(0x4E00 + $0)!) })
        for (original, remaining, width) in [(distinct, String(distinct.prefix(1)), 1),
                                             ("第一行\n第二行\n第二行\n", "第一行\n第二行\n", 4)] {
            var text = original
            let undo = ClearUndo(document: UUID(), selected: nil, after: nil, read: {
                String(text.suffix(width))
            }, delete: { text.removeLast() })
            XCTAssertEqual(text, remaining)
            XCTAssertNil(undo) // 沒清空就不給復原
        }
    }

    func testClearLimitsTotalCharactersAcrossBatches() {
        let original = "首" + String(repeating: "甲", count: 5000) + String(repeating: "乙", count: 5000)
        var text = original
        let document = UUID()
        var reads = 0
        let undo = ClearUndo(document: document, selected: nil, after: nil, read: {
            reads += 1
            return String(text.suffix(6000))
        }, delete: { text.removeLast() })
        XCTAssertEqual(reads, 3)
        XCTAssertEqual(text.count, 1)
        XCTAssertNil(undo) // 沒清空就不給復原
    }

    func testVoicePunctuationFollowsPeriodAvailability() {
        for state: RecordingSession.State in [.idle, .inserted, .readyToInsert(automatically: false), .readyToInsert(automatically: true)] {
            XCTAssertTrue(KeyboardPresentation.showsVoicePunctuation(for: state))
        }
        for state: RecordingSession.State in [.recording, .transcribing, .error(.timeout)] {
            XCTAssertFalse(KeyboardPresentation.showsVoicePunctuation(for: state))
        }
    }

    func testVoiceCommaSurvivesCallbacksButNotCursorMovement() throws {
        let id = UUID()
        let mark = try XCTUnwrap(VoiceComma(document: id, text: "甲，", previous: "前", after: "前甲，"))
        var pending = mark.revalidated(document: id, before: "前甲，", selected: nil)
        pending = pending?.revalidated(document: id, before: "前甲，", selected: "")
        XCTAssertNotNil(pending?.revalidated(document: id, before: "前甲，", selected: nil))
        // 宿主若省略游標回呼，短按仍要重驗。已失效的記號移回原處也不復活。
        XCTAssertNil(pending?.revalidated(document: id, before: "別處甲，", selected: nil))
        pending = pending?.revalidated(document: id, before: "前", selected: nil)
        XCTAssertNil(pending?.revalidated(document: id, before: "前甲，", selected: nil))
        XCTAssertNil(mark.revalidated(document: UUID(), before: "前甲，", selected: nil))
        XCTAssertNil(mark.revalidated(document: id, before: "前甲，", selected: "字"))
        XCTAssertNil(mark.revalidated(document: id, before: nil, selected: nil))
    }

    func testVoiceCommaRequiresConfirmedInsertion() throws {
        let id = UUID()
        XCTAssertNil(VoiceComma(document: id, text: "甲,", previous: "", after: "甲,"))
        XCTAssertNil(VoiceComma(document: id, text: "，甲", previous: "", after: "，甲"))
        XCTAssertNil(VoiceComma(document: id, text: "甲，", previous: nil, after: "甲，"))
        XCTAssertNil(VoiceComma(document: id, text: "甲，", previous: "前", after: nil))
        XCTAssertNil(VoiceComma(document: id, text: "甲，", previous: "前", after: "別處甲，"))
        let prefix = String(repeating: "字", count: 20)
        let text = prefix + "語音，"
        XCTAssertNil(VoiceComma(document: id, text: text, previous: prefix, after: "乙" + prefix.dropFirst() + text))
        let repeated = String(repeating: "甲，", count: 11)
        XCTAssertNil(VoiceComma(document: id, text: "甲，", previous: repeated, after: repeated))
        XCTAssertNil(VoiceComma(document: id, text: text, previous: prefix, after: String(text.suffix(20))))
        let mark = try XCTUnwrap(VoiceComma(document: id, text: text, previous: "舊" + prefix, after: prefix + text))
        XCTAssertNotNil(mark.revalidated(document: id, before: String(text.suffix(20)), selected: nil))
        XCTAssertNil(mark.revalidated(document: id, before: String(text.suffix(19)), selected: nil))
    }

    func testCandidateUsesDisplayedFrames() {
        let key = CGRect(x: 78, y: 103, width: 56, height: 56)
        let menu = CGRect(x: 18, y: 59, width: 176, height: 44)
        func hit(_ x: CGFloat, _ y: CGFloat) -> String? {
            KeyboardPresentation.candidate(at: CGPoint(x: x, y: y), key: key, menu: menu)
        }
        for (index, mark) in ["。", "？", "！", "、"].enumerated() {
            XCTAssertEqual(hit(18 + CGFloat(index) * 44, 59), mark)
        }
        XCTAssertEqual(hit(61.5, 90), "。")
        XCTAssertEqual(hit(106, 103), "。")
        XCTAssertNil(hit(17, 60))
        XCTAssertNil(hit(194, 60))
        XCTAssertNil(hit(106, 58))
        XCTAssertNil(hit(106, 159))
    }

    func testHighlightFollowsFingerBeforeRelease() {
        let key = CGRect(x: 78, y: 103, width: 56, height: 56)
        let menu = CGRect(x: 84, y: 47, width: 176, height: 44)
        let path = [CGPoint(x: 106, y: 131), CGPoint(x: 106, y: 75), CGPoint(x: 150, y: 75),
                    CGPoint(x: 194, y: 75), CGPoint(x: 194, y: 94), CGPoint(x: 106, y: 131)]
        XCTAssertEqual(path.map { KeyboardPresentation.candidate(at: $0, key: key, menu: menu) },
                       ["。", "。", "？", "！", nil, "。"])
    }

    func testCaptionFitsOnlyWithSpinnerGapAndPadding() {
        XCTAssertTrue(KeyboardPresentation.fitsCaption(width: 100, icon: 20, text: 60))
        XCTAssertFalse(KeyboardPresentation.fitsCaption(width: 100, icon: 20, text: 60.1))
        XCTAssertFalse(KeyboardPresentation.fitsCaption(width: 100.5, icon: 20, text: 60.1))
    }

    func testRecordingUsesMeasuredSendAndArrow() {
        func fit(_ width: CGFloat) -> (bars: Int, arrow: Bool) {
            KeyboardPresentation.recordingFit(width: width, send: 31, arrow: 18)
        }
        XCTAssertEqual(fit(200).bars, 14)
        XCTAssertEqual(fit(124).bars, 9)
        XCTAssertEqual(fit(100).bars, 5)
        XCTAssertTrue(fit(100).arrow)
        XCTAssertEqual(fit(99).bars, 5)
        XCTAssertFalse(fit(99).arrow)
    }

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
            (.error(.noSpeech), .none), (.error(.rateLimited(retryAfter: nil)), .none),
        ]
        for (state, badge) in pairs {
            XCTAssertEqual(KeyboardPresentation.badge(for: state), badge)
            XCTAssertTrue(KeyboardPresentation.showsBrand(mode: .voice, badge: badge))
            XCTAssertEqual(KeyboardPresentation.showsBrand(mode: .typing, badge: badge), badge == .none)
            XCTAssertEqual(KeyboardPresentation.expandsBrand(mode: .voice, state: state), state == .idle || state == .inserted)
            XCTAssertFalse(KeyboardPresentation.expandsBrand(mode: .typing, state: state))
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
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .microphoneDenied), "設定 › App › SayIt › 麥克風（沒有「App」就直接找 SayIt）")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyMissing), "打開 SayIt App › 右上角齒輪 › 轉錄與整理")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .keyReadFailed("原因")), "打開 SayIt App › 右上角齒輪 › 轉錄與整理")
        XCTAssertEqual(KeyboardPresentation.settingsPath(for: .offline), "連上網路後再試；也可以先用打字")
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
                         page: Int = 0,
                         state: RecordingSession.State = .idle,
                         issue: KeyboardEnvironmentIssue? = nil) -> KeyboardSurface {
        let surface = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: width, height: 261))
        surface.render(mode: mode, page: page, shifted: false, state: state,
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
                    XCTAssertLessThanOrEqual(first.frame.width, (width - 2 * KeyboardTokens.Layout.rowInset) / 10 + 0.5)
                    if width == 393 { XCTAssertEqual(first.frame.width, 38.7, accuracy: 0.5) }
                }
            }
        }
    }

    func testCardActionsKeepSampleFontAndOutlineAcrossAppearances() throws {
        let surface = surface(width: 393, state: .readyToInsert(automatically: false), issue: .fullAccessRequired)
        let keys = descendants(surface, of: KeyboardKey.self)
        for (title, border) in [("放棄待插入", KeyboardTokens.Layout.secondaryOutlineWidth), ("先用打字", CGFloat.zero)] {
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

    func testNoAccessCardKeepsTitleAndActionIconsBesideCaptions() throws {
        let surface = surface(width: 393, state: .readyToInsert(automatically: false), issue: .fullAccessRequired)
        let heading = try XCTUnwrap(descendants(surface, of: UILabel.self).first { $0.text == "語音需要開啟「完整取用」" })
        let titleRow = try XCTUnwrap(heading.superview as? UIStackView)
        let titleIcon = try XCTUnwrap(titleRow.arrangedSubviews.first as? UIImageView)
        XCTAssertNotNil(titleIcon.image)
        // 系統圖示的 frame 不含對齊留白，要換算回約束用的範圍
        XCTAssertEqual(titleIcon.alignmentRect(forFrame: titleIcon.frame).size, CGSize(width: 18, height: 18))
        XCTAssertEqual(titleRow.spacing, 8)
        XCTAssertEqual(titleRow.arrangedSubviews.last, heading)
        for title in ["放棄待插入", "先用打字"] {
            let key = try XCTUnwrap(descendants(surface, of: KeyboardKey.self).first { $0.accessibilityLabel == title })
            let caption = try XCTUnwrap(descendants(key, of: UILabel.self).first { $0.text == title })
            let content = try XCTUnwrap(caption.superview as? UIStackView)
            let icon = try XCTUnwrap(content.arrangedSubviews.first as? UIImageView)
            XCTAssertNotNil(icon.image)
            XCTAssertEqual(icon.alignmentRect(forFrame: icon.frame).size, CGSize(width: 16, height: 16))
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
        XCTAssertFalse(UIAccessibility.isReduceMotionEnabled, "模擬器開了減少動態效果，請關掉再跑")
        let states: [RecordingSession.State] = [.idle, .recording, .transcribing,
            .readyToInsert(automatically: false), .inserted, .error(.timeout)]
        for state in states {
            let surface = surface(width: 393, state: state)
            let period = try XCTUnwrap(descendants(surface, of: KeyboardKey.self).first { $0.accessibilityLabel == "句號" })
            XCTAssertEqual(period.isEnabled, [.idle, .inserted, .readyToInsert(automatically: false)].contains(state))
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
                // 換成有記號的動畫再排版一次：寬度沒變，記號要還在，表示沒有重頭播放
                let marked = CABasicAnimation(keyPath: "transform.translation.x")
                marked.duration = 99
                sweep.layer.add(marked, forKey: "sweep")
                let key = try XCTUnwrap(cap.superview)
                key.setNeedsLayout(); key.layoutIfNeeded()
                XCTAssertEqual(sweep.layer.animation(forKey: "sweep")?.duration, 99)
            }
        }
    }

    private func transcribingSweep(_ surface: KeyboardSurface) throws -> (key: KeyboardKey, cap: UIView, sweep: UIView) {
        let sweep = try XCTUnwrap(descendants(surface, of: UIView.self).first { $0.accessibilityIdentifier == "transcribingProgressSweep" })
        let cap = try XCTUnwrap(sweep.superview?.superview)
        return (try XCTUnwrap(cap.superview as? KeyboardKey), cap, sweep)
    }

    func testTranscribingSweepStopsInMiddleWhenReduceMotionIsOn() throws {
        let (key, cap, sweep) = try transcribingSweep(surface(width: 393, state: .transcribing))
        key.layoutProgress(reduceMotion: true)
        XCTAssertNil(sweep.layer.animation(forKey: "sweep"))
        XCTAssertEqual(sweep.frame.midX, cap.bounds.midX, accuracy: 0.1)
        XCTAssertEqual(sweep.frame.width, cap.bounds.width * 0.4, accuracy: 0.1)
        XCTAssertEqual(sweep.frame.maxY, cap.bounds.height, accuracy: 0.1)
        // 關掉設定後要恢復：從左邊外面開始跑
        key.layoutProgress(reduceMotion: false)
        XCTAssertNotNil(sweep.layer.animation(forKey: "sweep"))
        XCTAssertEqual(sweep.frame.minX, -sweep.frame.width, accuracy: 0.1)
    }

    func testTranscribingSweepFollowsNewWidth() throws {
        XCTAssertFalse(UIAccessibility.isReduceMotionEnabled, "模擬器開了減少動態效果，請關掉再跑")
        let surface = surface(width: 393, state: .transcribing)
        let (_, cap, sweep) = try transcribingSweep(surface)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 393, height: 852))
        window.isHidden = false
        window.addSubview(surface); window.layoutIfNeeded()
        let oldWidth = sweep.frame.width
        surface.frame.size.width = 320
        window.layoutIfNeeded()
        XCTAssertLessThan(sweep.frame.width, oldWidth)
        XCTAssertEqual(sweep.frame.width, cap.bounds.width * 0.4, accuracy: 0.1)
        let animation = try XCTUnwrap(sweep.layer.animation(forKey: "sweep") as? CABasicAnimation)
        XCTAssertEqual(animation.toValue as? CGFloat, cap.bounds.width * 1.4)
    }

    func testTranscribingSweepSurvivesLeavingWindowAndReturnsAfterRemoval() throws {
        XCTAssertFalse(UIAccessibility.isReduceMotionEnabled, "模擬器開了減少動態效果，請關掉再跑")
        let surface = surface(width: 393, state: .transcribing)
        let (key, _, sweep) = try transcribingSweep(surface)
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 393, height: 852))
        window.isHidden = false
        window.addSubview(surface); window.layoutIfNeeded(); CATransaction.flush()
        surface.removeFromSuperview(); CATransaction.flush()
        RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        window.addSubview(surface)
        // 故意不排版：回到畫面時系統不一定會再排版一次
        XCTAssertNotNil(sweep.layer.animation(forKey: "sweep"))
        sweep.layer.removeAnimation(forKey: "sweep")
        key.setNeedsLayout(); key.layoutIfNeeded()
        XCTAssertNotNil(sweep.layer.animation(forKey: "sweep"))
    }

    func testHeaderConstraintsAndFunctionTouchTargetsFit261Points() throws {
        let cases: [(KeyboardPresentation.Mode, RecordingSession.State, KeyboardEnvironmentIssue?)] = [
            (.voice, .idle, nil), (.voice, .recording, .offline),
            (.voice, .readyToInsert(automatically: false), .offline),
            (.voice, .idle, .microphoneDenied),
            (.typing, .idle, nil), (.typing, .readyToInsert(automatically: false), nil),
            (.typing, .recording, nil),
        ]
        for width: CGFloat in [320, 393, 768, 1024] {
            for (mode, state, issue) in cases {
                let surface = surface(width: width, mode: mode, state: state, issue: issue)
                let stack = try XCTUnwrap(surface.subviews.compactMap { $0 as? UIStackView }.first)
                let top = try XCTUnwrap(stack.arrangedSubviews.first as? UIStackView)
                let toggle = try XCTUnwrap(top.arrangedSubviews.first { $0.accessibilityLabel == "切換語音／打字" })
                XCTAssertEqual(top.alignment, .center)
                // 父列 45、子列 44 都成立，避免 fill 造成 required 高度互斥。
                XCTAssertEqual(top.frame.height, 45, accuracy: 0.1)
                XCTAssertEqual(toggle.frame.height, 44, accuracy: 0.1)
                // 3 倍螢幕取整到像素會差 0.17；完全靠上或靠下差 0.5，不能放過
                XCTAssertEqual(toggle.center.y, top.bounds.midY, accuracy: 0.2)
                for key in descendants(surface, of: KeyboardKey.self) {
                    XCTAssertGreaterThanOrEqual(key.frame.height, 44 - 0.1)
                    if (key.accessibilityLabel ?? "").count > 1 && key.superview !== surface.clearKey?.superview {
                        // 語音頁寬 320 又有地球鍵時，其他鍵的寬度固定，「空白」只剩 40
                        let isNarrowSpace = mode == .voice && width == 320 && key.accessibilityLabel == "空白"
                        XCTAssertGreaterThanOrEqual(key.frame.width, (isNarrowSpace ? 40 : 44) - 0.1, key.accessibilityLabel ?? "")
                    }
                    // 說明卡片的按鈕可以左右捲動，左右看捲動區，上下看按鍵自己
                    let scroll = sequence(first: key as UIView, next: \.superview).first { $0 is UIScrollView }
                    let area = scroll ?? key
                    let frame = key.convert(key.bounds, to: surface)
                    let areaFrame = area.convert(area.bounds, to: surface)
                    XCTAssertGreaterThanOrEqual(areaFrame.minX, -0.1)
                    XCTAssertLessThanOrEqual(areaFrame.maxX, width + 0.1)
                    XCTAssertGreaterThanOrEqual(frame.minY, max(0, areaFrame.minY) - 0.1)
                    XCTAssertLessThanOrEqual(frame.maxY, min(261, areaFrame.maxY) + 0.1)
                }
                if mode == .typing {
                    let labels = descendants(surface, of: UIButton.self).compactMap(\.accessibilityLabel)
                    XCTAssertTrue(labels.contains("ABC"))
                    XCTAssertFalse(labels.contains("修正"))
                }
            }
        }
    }

    func testErrorActionsKeepRetryBetweenPeriodAndDelete() throws {
        for width: CGFloat in [320, 393, 768, 1024] {
            for failure in [RecordingSession.Failure.timeout, .unauthorized, .noSpeech, .rateLimited(retryAfter: nil)] {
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
                let period = try XCTUnwrap(keys.first { $0.accessibilityLabel == "句號" })
                XCTAssertFalse(period.isEnabled)
                XCTAssertGreaterThanOrEqual(retry.frame.width, 100)
                XCTAssertEqual(retry.frame.minX, period.frame.maxX + 8)
                XCTAssertEqual(retry.frame.maxX + 8, delete.frame.minX)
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
        XCTAssertEqual(descendants(enter.cap, of: UILabel.self).first?.text, "搜尋")
        XCTAssertEqual(before.map(ObjectIdentifier.init), descendants(surface, of: KeyboardKey.self).map(ObjectIdentifier.init))
        XCTAssertTrue(delete.isHighlighted)
        RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        XCTAssertGreaterThan(deletes, 1, "更新 Return 不應停止原本的長按計時器")
    }

    func testSurfaceLeavesSystemBackgroundVisible() {
        let view = surface()
        XCTAssertTrue(descendants(view, of: UIVisualEffectView.self).isEmpty)
        XCTAssertEqual(view.subviews.count, 1)
        XCTAssertTrue(view.subviews.first is UIStackView)
        for layer in [view] + view.subviews {
            XCTAssertEqual(layer.backgroundColor?.cgColor.alpha ?? 0, 0)
        }
    }

    func testVoicePunctuationHasSevenMarksAndClear() throws {
        let names = ["問號", "驚嘆號", "頓號", "冒號", "分號", "左引號", "右引號"]
        let view = KeyboardSurface(frame: CGRect(x: 0, y: 0, width: 320, height: 261))
        func draw(_ view: KeyboardSurface, notice: String?) {
            view.render(mode: .voice, page: 0, shifted: false, state: .idle, issue: nil,
                        prompt: nil, notice: notice, returnTitle: "換行", globe: true)
            view.layoutIfNeeded()
        }
        // 沒放進視窗的 view 重畫後不會排版，所以有無提示各用一個新的鍵盤量位置
        for notice in [nil, "無法開始錄音"] {
            let fresh = KeyboardSurface(frame: view.frame)
            draw(fresh, notice: notice)
            for (index, name) in names.enumerated() {
                let key = try XCTUnwrap(descendants(fresh, of: KeyboardKey.self).first { $0.accessibilityLabel == name })
                XCTAssertEqual(key.convert(key.bounds, to: fresh), CGRect(x: 12 + 37 * index, y: 45, width: 37, height: 44))
            }
            let clear = try XCTUnwrap(fresh.clearKey)
            XCTAssertEqual(clear.convert(clear.bounds, to: fresh), CGRect(x: 271, y: 45, width: 37, height: 44))
        }
        // 錄音啟動失敗會在同一個鍵盤上重畫，標點鍵要還能按
        for notice in [nil, "無法開始錄音"] {
            var output: [String] = []
            view.onAction = { if case .text(let mark) = $0 { output.append(mark) } }
            draw(view, notice: notice)
            for name in names {
                try XCTUnwrap(descendants(view, of: KeyboardKey.self).first { $0.accessibilityLabel == name }).sendActions(for: .touchUpInside)
            }
            XCTAssertEqual(output, ["？", "！", "、", "：", "；", "「", "」"])
        }
        XCTAssertTrue(descendants(view, of: UILabel.self).contains { $0.text == "無法開始錄音" })
        let clear = try XCTUnwrap(view.clearKey)
        XCTAssertEqual(clear.accessibilityLabel, "全刪")
        var tapped = false
        view.onAction = { if case .clearOrUndo = $0 { tapped = true } }
        clear.sendActions(for: .touchUpInside)
        XCTAssertTrue(tapped)
        for other in [surface(state: .recording), surface(state: .transcribing), surface(state: .error(.timeout)),
                      surface(issue: .offline)] {
            XCTAssertNil(other.clearKey)
            XCTAssertFalse(descendants(other, of: KeyboardKey.self).contains { names.contains($0.accessibilityLabel ?? "") })
        }
    }

    func testPeriodHoldCommitsOnlyAtEndAndCancelsOnRender() throws {
        let view = surface()
        var output: [String] = []
        view.onAction = {
            if case .text(let mark) = $0 { output.append(mark) }
            if case .period = $0 { XCTFail("長按不應觸發短按取代") }
        }
        let hold = PeriodPress()
        func dispatch(_ state: UIGestureRecognizer.State) {
            hold.state = state
            view.perform(NSSelectorFromString("holdPeriod:"), with: hold)
        }
        let hint = try XCTUnwrap(descendants(view, of: KeyboardKey.self).first { $0.accessibilityLabel == "問號" }?.superview)
        let key = try XCTUnwrap(descendants(view, of: KeyboardKey.self).first { $0.accessibilityLabel == "句號" })
        XCTAssertEqual(descendants(key.cap, of: UILabel.self).first?.text, "。")
        let frame = key.convert(key.bounds, to: view)
        hold.point = CGPoint(x: frame.midX, y: frame.midY)
        dispatch(.began)
        let menu = try XCTUnwrap(view.subviews.last as? UIStackView)
        XCTAssertTrue(view.bounds.contains(menu.frame))
        XCTAssertEqual(menu.arrangedSubviews.count, 4)
        XCTAssertEqual(menu.frame.minX + menu.bounds.width / 8, frame.midX, accuracy: 0.5)
        let mic = try XCTUnwrap(descendants(view, of: KeyboardKey.self).first { $0.accessibilityLabel == "開始說話" })
        XCTAssertGreaterThanOrEqual(mic.cap.convert(mic.cap.bounds, to: view).minY - menu.frame.maxY, 6)
        XCTAssertEqual(menu.backgroundColor, KeyboardColors.uiColor(KeyboardTokens.light.primary))
        XCTAssertGreaterThan(menu.layer.shadowOpacity, 0)
        XCTAssertGreaterThan(menu.layer.borderWidth, 0)
        menu.layoutIfNeeded()
        XCTAssertEqual(menu.arrangedSubviews.first?.frame, CGRect(x: 3, y: 3, width: 38, height: 38))
        XCTAssertEqual(hint.alpha, 0)
        let items = menu.arrangedSubviews.compactMap { $0 as? UILabel }
        XCTAssertEqual(items.filter(\.isHighlighted).map(\.text), ["。"])
        // 只畫字形，避開反白底色，以不透明像素檢查實際重心。
        for item in items {
            let side = Int(item.bounds.width) * 3
            let bitmap = try XCTUnwrap(CGContext(data: nil, width: side, height: side, bitsPerComponent: 8,
                bytesPerRow: side * 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
            bitmap.scaleBy(x: 3, y: 3)
            UIGraphicsPushContext(bitmap)
            item.drawText(in: item.bounds)
            UIGraphicsPopContext()
            let bytes = try XCTUnwrap(bitmap.data).assumingMemoryBound(to: UInt8.self)
            let pixels = (0..<(side * side)).filter { bytes[$0 * 4 + 3] > 32 }
            for axis in [pixels.map { $0 % side }, pixels.map { $0 / side }] {
                XCTAssertEqual(try XCTUnwrap(axis.min()) + XCTUnwrap(axis.max()), side - 1, accuracy: 3)
            }
        }
        for (point, expected) in [(CGPoint(x: menu.frame.maxX - 10, y: menu.frame.midY), ["、"]),
                                  (.zero, []), (hold.point, ["。"]),
                                  (CGPoint(x: menu.frame.minX + menu.bounds.width * 0.375, y: menu.frame.midY), ["？"])] {
            hold.point = point
            dispatch(.changed)
            XCTAssertEqual(items.filter(\.isHighlighted).compactMap(\.text), expected)
            XCTAssertEqual(items.filter { $0.backgroundColor == KeyboardColors.uiColor(KeyboardTokens.light.primaryInk) }.compactMap(\.text), expected)
        }
        XCTAssertTrue(output.isEmpty)
        dispatch(.ended)
        XCTAssertEqual(output, ["？"])
        XCTAssertEqual(hint.alpha, 1)
        dispatch(.began)
        hold.point = CGPoint(x: 106, y: 131)
        dispatch(.ended)
        XCTAssertEqual(output, ["？", "。"])
        dispatch(.began)
        dispatch(.cancelled)
        XCTAssertEqual(hint.alpha, 1)
        dispatch(.began)
        view.render(mode: .voice, page: 0, shifted: false, state: .recording,
                    issue: nil, prompt: nil, notice: nil, returnTitle: "換行", globe: true)
        dispatch(.ended)
        XCTAssertEqual(output, ["？", "。"])
    }

    func testEnhancingKeepsAccessibleNameAndDisablesSend() throws {
        let view = surface()
        view.render(mode: .voice, page: 0, shifted: false, state: .transcribing,
                    issue: nil, prompt: nil, notice: nil, returnTitle: "換行", globe: true, isEnhancing: true)
        view.updateTime(7)
        view.layoutIfNeeded()
        let capsule = try XCTUnwrap(descendants(view, of: KeyboardKey.self).first { $0.accessibilityLabel == "整理中" })
        XCTAssertFalse(capsule.isEnabled)
        XCTAssertTrue(descendants(view, of: UILabel.self).contains { $0.text == "整理中…（0:07 的錄音）" })
    }

    func testEditingSaysWhatIsHappeningToTheSelection() throws {
        let view = surface()
        view.render(mode: .voice, page: 0, shifted: false, state: .recording,
                    issue: nil, prompt: nil, notice: nil, returnTitle: "換行", globe: true, editingCharacters: 12)
        XCTAssertTrue(descendants(view, of: UILabel.self).contains { $0.text == "說出要怎麼改 · 已選 12 個字" })
        view.render(mode: .voice, page: 0, shifted: false, state: .transcribing,
                    issue: nil, prompt: nil, notice: nil, returnTitle: "換行", globe: true, isEnhancing: true, editingCharacters: 12)
        view.layoutIfNeeded()
        XCTAssertTrue(descendants(view, of: UILabel.self).contains { $0.text == "正在修改選取的字…" })
        view.render(mode: .voice, page: 0, shifted: false, state: .recording,
                    issue: nil, prompt: nil, notice: nil, returnTitle: "換行", globe: true)
        XCTAssertTrue(descendants(view, of: UILabel.self).contains { $0.text == "再點一下送出" })
    }

    func testSelectionConsentOffersDisagree() throws {
        let view = surface()
        view.render(mode: .voice, page: 0, shifted: false, state: .idle, issue: nil,
                    prompt: .selection(.iCloud, .groq), notice: nil, returnTitle: "換行", globe: true)
        view.layoutIfNeeded()
        let texts = descendants(view, of: UILabel.self).compactMap(\.text) + descendants(view, of: UIButton.self).compactMap { $0.currentTitle ?? $0.accessibilityLabel }
        XCTAssertTrue(texts.contains("不同意"), "\(texts)")
        XCTAssertTrue(texts.contains("同意"), "\(texts)")
    }

    func testVoiceRowWidthsAndActions() throws {
        let states: [(RecordingSession.State, String)] = [(.idle, "開始說話"), (.recording, "送出"), (.transcribing, "轉文字中")]
        for width: CGFloat in [320, 375, 393, 768] {
            for (state, name) in states {
                let view = surface(width: width, state: state)
                view.layoutIfNeeded()
                let keys = descendants(view, of: KeyboardKey.self)
                let period = try XCTUnwrap(keys.first { $0.accessibilityLabel == "句號" })
                let capsule = try XCTUnwrap(keys.first { $0.accessibilityLabel == name })
                XCTAssertEqual(capsule.bounds.width, min(200, width - 220))
                let delete = try XCTUnwrap(keys.first { $0.accessibilityLabel == "刪除" })
                XCTAssertEqual(delete.frame.minX, capsule.frame.maxX + 8)
                XCTAssertEqual(delete.convert(delete.bounds, to: view).maxX, width - max(14, (width - 392) / 2))
                XCTAssertEqual(period.isEnabled, state == .idle)
                XCTAssertEqual(period.alpha < 1, state != .idle)
                if state == .idle {
                    XCTAssertEqual(period.accessibilityCustomActions?.map(\.name), ["輸入問號", "輸入驚嘆號", "輸入頓號"])
                    XCTAssertEqual(period.gestureRecognizers?.compactMap { $0 as? UILongPressGestureRecognizer }.first?.minimumPressDuration, 0.4)
                    var taps = 0
                    view.onAction = { if case .period = $0 { taps += 1 } }
                    period.sendActions(for: .touchUpInside)
                    XCTAssertEqual(taps, 1)
                } else {
                    XCTAssertNil(period.accessibilityCustomActions)
                    let title = try XCTUnwrap(descendants(capsule, of: UILabel.self).first { $0.text == name })
                    if state == .recording {
                        let wave = try XCTUnwrap(descendants(capsule, of: UIStackView.self).first { $0.arrangedSubviews.count >= 5 })
                        let sendGroup = try XCTUnwrap(title.superview as? UIStackView)
                        XCTAssertTrue(sendGroup.arrangedSubviews.first is UIImageView)
                        let bars = wave.arrangedSubviews
                        XCTAssertGreaterThanOrEqual(wave.bounds.width, CGFloat(bars.count * 5 - 2))
                        XCTAssertLessThanOrEqual(wave.convert(wave.bounds, to: capsule).maxX, title.convert(title.bounds, to: capsule).minX)
                        for (a, b) in zip(bars, bars.dropFirst()) { XCTAssertGreaterThanOrEqual(b.frame.minX - a.frame.maxX, 2) }
                        XCTAssertFalse(title.isHidden)
                    } else {
                        let spinner = try XCTUnwrap(descendants(capsule, of: UIActivityIndicatorView.self).first)
                        XCTAssertEqual(title.isHidden, spinner.intrinsicContentSize.width + ceil(title.intrinsicContentSize.width) + 20 > capsule.bounds.width)
                        XCTAssertFalse(capsule.isEnabled)
                    }
                    if !title.isHidden {
                        XCTAssertGreaterThanOrEqual(title.bounds.width + 0.5, title.intrinsicContentSize.width)
                        XCTAssertTrue(capsule.bounds.contains(title.convert(title.bounds, to: capsule)))
                    }
                }
                let image = UIGraphicsImageRenderer(bounds: view.bounds).image { view.layer.render(in: $0.cgContext) }
                let attachment = XCTAttachment(image: image)
                attachment.name = "\(Int(width))-\(name)"
                attachment.lifetime = .keepAlways
                add(attachment)
            }
        }
    }

    func testVoiceCirclesCapsuleAndBottomMatchSample() throws {
        let surface = surface(width: 393)
        let keys = descendants(surface, of: KeyboardKey.self)
        let left = try XCTUnwrap(keys.first { $0.accessibilityLabel == "逗號" })
        let right = try XCTUnwrap(keys.first { $0.accessibilityLabel == "刪除" })
        let mic = try XCTUnwrap(keys.first { $0.accessibilityLabel == "開始說話" })
        let period = try XCTUnwrap(keys.first { $0.accessibilityLabel == "句號" })
        XCTAssertEqual(period.frame.minX, left.frame.maxX + 8)
        XCTAssertEqual(mic.frame.minX, period.frame.maxX + 8)
        for key in [left, period, right] {
            XCTAssertEqual(key.frame.size, CGSize(width: 56, height: 56))
            XCTAssertEqual(key.cap.frame.size, CGSize(width: 52, height: 52))
            XCTAssertEqual(key.cap.layer.cornerRadius, 26)
            XCTAssertEqual(key.convert(key.bounds, to: surface).minY, 103, accuracy: 0.1)
        }
        XCTAssertEqual(left.convert(left.bounds, to: surface).minX, 14, accuracy: 0.1)
        XCTAssertEqual(right.convert(right.bounds, to: surface).minX, 323, accuracy: 0.1)
        XCTAssertEqual(mic.frame.size, CGSize(width: 173, height: 76))
        XCTAssertEqual(mic.cap.frame.size, CGSize(width: 173, height: 68))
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
        XCTAssertEqual(descendants(voice, of: UIImageView.self).first?.image, UIImage(systemName: "mic"))
        XCTAssertEqual(descendants(typing, of: UIImageView.self).first?.image, UIImage(systemName: "keyboard"))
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
            surface.render(mode: .voice, page: 0, shifted: false, state: .idle, issue: nil,
                           prompt: prompt, notice: nil, returnTitle: "換行", globe: true, pendingDuration: 3)
            let actions = descendants(surface, of: UIButton.self).compactMap(\.accessibilityLabel)
            XCTAssertFalse(actions.contains("問號"))
            XCTAssertFalse(actions.contains("重送"))
            XCTAssertFalse(actions.contains("放棄"))
            XCTAssertFalse(actions.contains("同意並錄音"))
            XCTAssertTrue(actions.contains(prompt == .changeSource("切換來源？") ? "確認" : "同意"))
            XCTAssertTrue(actions.contains(prompt == .enhancement(.iCloud, .groq) ? "拒絕並保留錄音" : "取消"))
            XCTAssertTrue(descendants(surface, of: UILabel.self).contains { $0.text == prompt.body })
        }
        surface.render(mode: .voice, page: 0, shifted: false, state: .idle, issue: .keyMissing,
                       prompt: nil, notice: SyncError.sourceChanged.localizedDescription, returnTitle: "換行",
                       globe: true, pendingDuration: 3)
        let pending = descendants(surface, of: UILabel.self).first { $0.accessibilityIdentifier == "pendingRecording" }
        XCTAssertEqual(pending?.text, SyncError.sourceChanged.localizedDescription)
    }

    func testNarrowPendingHeaderFitsAndKeepsTabs() throws {
        let surface = surface(width: 320, mode: .typing, state: .readyToInsert(automatically: false))
        for name in ["ABC", "插入", "放棄待插入", "語音", "打字"] {
            let button = try XCTUnwrap(descendants(surface, of: UIButton.self).first { $0.accessibilityLabel == name })
            let frame = button.convert(button.bounds, to: surface)
            XCTAssertGreaterThanOrEqual(frame.minX, 0)
            XCTAssertLessThanOrEqual(frame.maxX, 320)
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
        XCTAssertTrue(descendants(surface(issue: .microphoneDenied), of: UILabel.self).contains { $0.text == "設定 › App › SayIt › 麥克風（沒有「App」就直接找 SayIt）" })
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

private final class PeriodPress: UILongPressGestureRecognizer {
    var point = CGPoint.zero
    private var phase: UIGestureRecognizer.State = .possible
    override var state: UIGestureRecognizer.State {
        get { phase }
        set { phase = newValue }
    }
    override func location(in view: UIView?) -> CGPoint { point }
}

private final class BeganLongPress: UILongPressGestureRecognizer {
    override var state: UIGestureRecognizer.State {
        get { .began }
        set { }
    }
}
#endif
