import XCTest

final class KeyboardTokensTests: XCTestCase {
    private func source() throws -> String {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        return try String(contentsOf: root.appendingPathComponent("docs/demos/ios-keyboard/v2.html"), encoding: .utf8)
    }
    private func match(_ pattern: String, in text: String) throws -> String {
        let regex = try NSRegularExpression(pattern: pattern)
        let result = try XCTUnwrap(regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)), pattern)
        return String(text[Range(result.range(at: 1), in: text)!])
    }
    func testBothPalettesMatchEveryCSSVariable() throws {
        let html = try source()
        let names = [
            "panel": "kb-panel",
            "key": "kb-key",
            "ink": "kb-key-fg",
            "function": "kb-fn",
            "functionInk": "kb-fn-fg",
            "primary": "kb-prim",
            "primaryInk": "kb-prim-fg",
            "hint": "kb-hint",
            "secondary": "kb-sub",
            "capsule": "cap",
            "capsuleInk": "cap-fg",
            "toggleTrack": "tog-track",
            "toggleThumb": "tog-thumb",
            "toggleOn": "tog-on",
            "toggleOff": "tog-off",
            "tabOn": "tab-on-bg",
            "tabInk": "tab-on-fg",
            "tabOff": "tab-off-fg",
            "card": "card-bg",
            "cardInk": "card-fg",
            "cardSecondary": "card-sub",
            "warning": "warn-fg",
            "success": "ok-fg",
            "line": "kb-line",
            "app": "app-bg",
            "appBar": "app-bar",
            "appInk": "app-fg",
            "appSecondary": "app-sub",
            "incoming": "bub-in",
            "incomingInk": "bub-in-fg",
            "outgoing": "bub-me",
            "outgoingInk": "bub-me-fg",
            "field": "field-bg",
            "fieldLine": "field-line",
            "placeholder": "placeholder",
            "selection": "sel",
            "caret": "caret",
            "home": "home"
        ]
        for (theme, palette) in [("light", KeyboardTokens.light), ("dark", KeyboardTokens.dark)] {
            let block = try match("\\.screen\\[data-theme=\"" + theme + "\"\\]\\s*\\{([^}]+)", in: html)
            for field in Mirror(reflecting: palette).children {
                if let value = field.value as? KeyboardTokens.RGBA {
                    let cssName = try XCTUnwrap(names[field.label!])
                    let raw = try match("--" + cssName + ":\\s*([^;]+)", in: block)
                    if raw.hasPrefix("#") {
                        let hex = String(raw.dropFirst())
                        let full = hex.count == 3 ? hex.map { "\($0)\($0)" }.joined() : hex
                        XCTAssertEqual(value.rgb, UInt32(full, radix: 16), "\(theme) \(cssName)")
                        XCTAssertEqual(value.alpha, 1)
                    } else {
                        let channels = raw.dropFirst(5).dropLast().split(separator: ",").map { Double($0.trimmingCharacters(in: .whitespaces))! }
                        XCTAssertEqual(value.rgb, UInt32(channels[0]) << 16 | UInt32(channels[1]) << 8 | UInt32(channels[2]), cssName)
                        XCTAssertEqual(value.alpha, channels[3], accuracy: 0.0001)
                    }
                }
            }
            let opacity = try match("--kb-key-shadow:.*rgba\\(0,0,0,([.0-9]+)\\)", in: block)
            XCTAssertEqual(palette.keyShadowOpacity, Float(opacity)!)
        }
    }
    func testCoreGeometryMatchesCSSAndKeeps261PointBudget() throws {
        let html = try source()
        typealias L = KeyboardTokens.Layout
        let values: [(CGFloat, String)] = [
            (L.height, #"\.kb-ext[^}]*height: ([0-9]+)px"#),
            (L.headerHeight, #"\.tbar[^}]*height: ([0-9]+)px"#),
            (L.bodyHeight, #"\.body[^}]*height: ([0-9]+)px"#),
            (L.brandSize, #"\.brand img[^}]*width: ([0-9]+)px"#),
            (L.brandRadius, #"\.brand img[^}]*border-radius: ([0-9]+)px"#),
            (L.roundSize, #"\.round \{[^}]*width: ([0-9]+)px"#),
            (L.roundInset, #"\.round \.cap[^}]*inset: ([0-9]+)px"#),
            (L.capsuleWidth, #"\.capsule \{[^}]*width: ([0-9]+)px"#),
            (L.mainHeight, #"\.v-main[^}]*height: ([0-9]+)px"#),
            (L.mainY, #"\.v-main[^}]*top: ([0-9]+)px"#),
            (L.bottomY, #"\.v-bottom \{[^}]*top: ([0-9]+)px"#),
            (L.bottomHeight, #"\.v-bottom \{[^}]*height: ([0-9]+)px"#),
            (L.returnWidth, #"\.v-bottom \.ret[^}]*width: ([0-9]+)px"#),
            (L.rowHeight, #"\.row \{[^}]*height: ([0-9]+)px"#),
            (L.tabWidth, #"\.tab \{[^}]*min-width: ([0-9]+)px"#),
            (L.toggleHalf, #"\.tog button[^}]*width: ([0-9]+)px"#),
            (L.thumbWidth, #"\.tog \.thumb[^}]*width: ([0-9]+)px"#),
            (L.chipHeight, #"\.tog \.thumb[^}]*height: ([0-9]+)px"#),
            (L.cardHeight, #"\.vcard \{[^}]*height: ([0-9]+)px"#),
            (L.cardRadius, #"\.vcard \{[^}]*border-radius: ([0-9]+)px"#),
            (L.systemHeight, #"\.kb-sys \{[^}]*height: ([0-9]+)px"#),
            (KeyboardTokens.Font.letter, #"\.lt \.cap[^}]*font-size: ([0-9.]+)px"#),
            (KeyboardTokens.Font.hint, #"\.v-hint \{[^}]*font-size: ([0-9.]+)px"#),
            (KeyboardTokens.Font.tab, #"\.tab i[^}]*font-size: ([0-9.]+)px"#),
        ]
        for (value, pattern) in values {
            XCTAssertEqual(value, CGFloat(Double(try match(pattern, in: html))!), pattern)
        }
        XCTAssertEqual(L.headerHeight + L.bodyHeight, L.height)
        XCTAssertEqual(L.rowHeight * 4, L.bodyHeight)
        XCTAssertEqual(L.toggleHalf * 2, L.toggleWidth)
        XCTAssertEqual(L.roundSize - 2 * L.roundInset, 52)
    }
}
