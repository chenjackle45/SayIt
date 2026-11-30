import Foundation

/// 唯一視覺值來源：docs/demos/ios-keyboard/v2.html（2026-11-30 v2.1）。
/// CSS px 對應 iOS pt；淺色、深色逐欄抄值，不以反相推導。
enum KeyboardTokens {
    struct RGBA {
        let rgb: UInt32
        let alpha: Double
        init(_ rgb: UInt32, alpha: Double = 1) { self.rgb = rgb; self.alpha = alpha }
    }
    struct Palette {
        let panel: RGBA
        let key: RGBA
        let ink: RGBA
        let function: RGBA
        let functionInk: RGBA
        let primary: RGBA
        let primaryInk: RGBA
        let hint: RGBA
        let secondary: RGBA
        let capsule: RGBA
        let capsuleInk: RGBA
        let toggleTrack: RGBA
        let toggleThumb: RGBA
        let toggleOn: RGBA
        let toggleOff: RGBA
        let tabOn: RGBA
        let tabInk: RGBA
        let tabOff: RGBA
        let card: RGBA
        let cardInk: RGBA
        let cardSecondary: RGBA
        let warning: RGBA
        let success: RGBA
        let line: RGBA
        let app: RGBA
        let appBar: RGBA
        let appInk: RGBA
        let appSecondary: RGBA
        let incoming: RGBA
        let incomingInk: RGBA
        let outgoing: RGBA
        let outgoingInk: RGBA
        let field: RGBA
        let fieldLine: RGBA
        let placeholder: RGBA
        let selection: RGBA
        let caret: RGBA
        let home: RGBA
        let keyShadowOpacity: Float
    }
    static let light = Palette(
        panel: RGBA(0xd6d3cb, alpha: 0.86),
        key: RGBA(0xfdfcf9),
        ink: RGBA(0x1b1a18),
        function: RGBA(0xaeaaa0),
        functionInk: RGBA(0x1b1a18),
        primary: RGBA(0x1b1a18),
        primaryInk: RGBA(0xfbfaf6),
        hint: RGBA(0x36342f),
        secondary: RGBA(0x46433d),
        capsule: RGBA(0x1b1a18),
        capsuleInk: RGBA(0xfbfaf6),
        toggleTrack: RGBA(0x1b1a18, alpha: 0.1),
        toggleThumb: RGBA(0xfdfcf9),
        toggleOn: RGBA(0x1b1a18),
        toggleOff: RGBA(0x4a4740),
        tabOn: RGBA(0x1b1a18),
        tabInk: RGBA(0xfbfaf6),
        tabOff: RGBA(0x3b3934),
        card: RGBA(0xfbfaf6),
        cardInk: RGBA(0x1b1a18),
        cardSecondary: RGBA(0x45423c),
        warning: RGBA(0x6f1d0f),
        success: RGBA(0x355a29),
        line: RGBA(0x1b1a18, alpha: 0.32),
        app: RGBA(0xe9edf0),
        appBar: RGBA(0xf8f8f6, alpha: 0.92),
        appInk: RGBA(0x111111),
        appSecondary: RGBA(0x5b5b5f),
        incoming: RGBA(0xffffff),
        incomingInk: RGBA(0x111111),
        outgoing: RGBA(0x2f6f4f),
        outgoingInk: RGBA(0xffffff),
        field: RGBA(0xffffff),
        fieldLine: RGBA(0xcfd3d8),
        placeholder: RGBA(0x6b6b70),
        selection: RGBA(0x2f6f4f, alpha: 0.22),
        caret: RGBA(0x2f6f4f),
        home: RGBA(0x1b1a18),
        keyShadowOpacity: 0.28)
    static let dark = Palette(
        panel: RGBA(0x28272a, alpha: 0.86),
        key: RGBA(0x5f5e62),
        ink: RGBA(0xf6f5f1),
        function: RGBA(0x3b3a3e),
        functionInk: RGBA(0xf6f5f1),
        primary: RGBA(0xf2f0ea),
        primaryInk: RGBA(0x1b1a18),
        hint: RGBA(0xdcdad3),
        secondary: RGBA(0xcfccc4),
        capsule: RGBA(0xf2f0ea),
        capsuleInk: RGBA(0x1b1a18),
        toggleTrack: RGBA(0xffffff, alpha: 0.1),
        toggleThumb: RGBA(0x6a696e),
        toggleOn: RGBA(0xffffff),
        toggleOff: RGBA(0xd2cfc8),
        tabOn: RGBA(0xf2f0ea),
        tabInk: RGBA(0x1b1a18),
        tabOff: RGBA(0xdcdad3),
        card: RGBA(0x2c2b2f),
        cardInk: RGBA(0xf6f5f1),
        cardSecondary: RGBA(0xd5d2ca),
        warning: RGBA(0xffb4a3),
        success: RGBA(0xb9dca6),
        line: RGBA(0xffffff, alpha: 0.3),
        app: RGBA(0x0b0d10),
        appBar: RGBA(0x161618, alpha: 0.92),
        appInk: RGBA(0xf2f2f2),
        appSecondary: RGBA(0xa3a3a8),
        incoming: RGBA(0x26282c),
        incomingInk: RGBA(0xf2f2f2),
        outgoing: RGBA(0x3d7a59),
        outgoingInk: RGBA(0xffffff),
        field: RGBA(0x1c1c1f),
        fieldLine: RGBA(0x38383c),
        placeholder: RGBA(0x9a9aa0),
        selection: RGBA(0x78be96, alpha: 0.32),
        caret: RGBA(0x8fd0aa),
        home: RGBA(0xf2f2f2),
        keyShadowOpacity: 0.45)

    enum Layout {
        static let height: CGFloat = 261
        static let systemHeight: CGFloat = 75
        static let headerHeight: CGFloat = 45
        static let bodyHeight: CGFloat = 216
        static let headerLeft: CGFloat = 12
        static let headerRight: CGFloat = 8
        static let headerGap: CGFloat = 8
        static let brandSize: CGFloat = 26
        static let brandRadius: CGFloat = 7
        static let brandBorder: CGFloat = 0.5
        static let brandBorderOpacity: Float = 0.25
        static let touchHeight: CGFloat = 44
        static let tabWidth: CGFloat = 56
        static let tabGap: CGFloat = 2
        static let tabMargin: CGFloat = 6
        static let chipHeight: CGFloat = 30
        static let chipRadius: CGFloat = 15
        static let toggleWidth: CGFloat = 104
        static let toggleHalf: CGFloat = 52
        static let toggleTrackY: CGFloat = 4
        static let toggleTrackHeight: CGFloat = 36
        static let toggleRadius: CGFloat = 18
        static let thumbX: CGFloat = 3
        static let thumbY: CGFloat = 7
        static let thumbWidth: CGFloat = 46
        static let toggleIcon: CGFloat = 19
        static let toggleDot: CGFloat = 8
        static let toggleDotTop: CGFloat = 9
        static let toggleDotRight: CGFloat = 11
        static let hintInset: CGFloat = 12
        static let hintHeight: CGFloat = 44
        static let hintGap: CGFloat = 8
        static let recordingDot: CGFloat = 9
        static let rowInset: CGFloat = 3
        static let rowHeight: CGFloat = 54
        static let keyInsetX: CGFloat = 3
        static let keyInsetY: CGFloat = 6
        static let keyRadius: CGFloat = 8
        static let keyIcon: CGFloat = 22
        static let keyShadowY: CGFloat = 1
        static let mainY: CGFloat = 48
        static let mainHeight: CGFloat = 76
        static let roundSize: CGFloat = 56
        static let roundY: CGFloat = 10
        static let roundInset: CGFloat = 2
        static let roundSide: CGFloat = 14
        static let capsuleWidth: CGFloat = 200
        static let capsuleInsetY: CGFloat = 4
        static let capsuleRadius: CGFloat = 34
        static let capsuleIcon: CGFloat = 28
        static let capsuleGap: CGFloat = 10
        static let capsuleShadowY: CGFloat = 6
        static let capsuleShadowBlur: CGFloat = 18
        static let capsuleShadowSpread: CGFloat = -8
        static let capsuleShadowOpacity: Float = 0.45
        static let thumbShadowY: CGFloat = 1
        static let thumbShadowBlur: CGFloat = 3
        static let thumbShadowOpacity: Float = 0.22
        static let waveCount = 26
        static let waveWidth: CGFloat = 3
        static let waveGap: CGFloat = 3
        static let waveHeight: CGFloat = 40
        static let waveRadius: CGFloat = 2
        static let stopSize: CGFloat = 14
        static let stopRadius: CGFloat = 3
        static let spinnerSize: CGFloat = 20
        static let spinnerStroke: CGFloat = 2.4
        static let progressHeight: CGFloat = 4
        static let progressWidthRatio: CGFloat = 0.4
        static let progressOpacity: CGFloat = 0.75
        static let progressDuration: TimeInterval = 1.1
        static let progressRadius: CGFloat = 2
        static let bottomY: CGFloat = 156
        static let bottomHeight: CGFloat = 56
        static let bottomInset: CGFloat = 8
        static let bottomCapInsetY: CGFloat = 4
        static let returnWidth: CGFloat = 104
        static let returnIcon: CGFloat = 18
        static let pageWidth: CGFloat = 96
        static let homePageWidth: CGFloat = 80
        static let globeWidth: CGFloat = 52
        static let editingWidth: CGFloat = 54
        static let thirdFunctionWidth: CGFloat = 52
        static let numberRowSpacing: CGFloat = 16
        static let cardX: CGFloat = 10
        static let cardY: CGFloat = 4
        static let cardHeight: CGFloat = 146
        static let cardRadius: CGFloat = 16
        static let cardTop: CGFloat = 11
        static let cardSide: CGFloat = 14
        static let cardTextGap: CGFloat = 4
        static let cardTitleIcon: CGFloat = 18
        static let cardTitleGap: CGFloat = 8
        static let cardActionIcon: CGFloat = 16
        static let cardActionIconGap: CGFloat = 6
        static let cardActionPadding: CGFloat = 14
        static let cardActionSide: CGFloat = 6
        static let cardActionBottom: CGFloat = 2
        static let cardActionWidth: CGFloat = 96
        static let cardActionGap: CGFloat = 2
        static let cardActionHeight: CGFloat = 32
        static let cardActionRadius: CGFloat = 16
        static let cardShadowOpacity: Float = 0.18
        static let outlineWidth: CGFloat = 1
        static let secondaryOutlineWidth: CGFloat = 1.5
        static let badgeClose: CGFloat = 44
        static let badgeWidth: CGFloat = 64
        static let fixIcon: CGFloat = 19
        static let fixGap: CGFloat = 6
        static let fixSubtitleGap: CGFloat = 1
        static let systemSide: CGFloat = 16
        static let systemTop: CGFloat = 6
        static let systemTouch: CGFloat = 48
        static let systemIcon: CGFloat = 27
        // 明確語音／打字標示是本輪使用者要求；樣張只有圖示。
    }
    enum Font {
        static let letter: CGFloat = 22.5
        static let key: CGFloat = 23
        static let function: CGFloat = 15
        static let tab: CGFloat = 14
        static let hint: CGFloat = 15
        static let warning: CGFloat = 14
        static let round: CGFloat = 28
        static let roundAction: CGFloat = 14
        static let cardTitle: CGFloat = 15
        static let cardBody: CGFloat = 13
        static let cardPath: CGFloat = 12.5
        static let cardAction: CGFloat = 13.5
        static let fix: CGFloat = 14.5
        static let punctuation: CGFloat = 22
        static let subtitle: CGFloat = 11.5
        static let badge: CGFloat = 13
        // CSS font-weight 對應 UIFont.Weight rawValue，650 在 semibold 與 bold 之間。
        static let regular: CGFloat = 0
        static let semibold: CGFloat = 0.3
        static let heading: CGFloat = 0.35
    }
    static let recording = RGBA(0xd8573c)

}
