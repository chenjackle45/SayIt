#if SAYIT_EXPERIMENT
import SwiftUI
import UIKit

/// 全螢幕假宿主；底部直接使用鍵盤 extension 的真正 UIKit 畫面。
struct KeyboardPreviewGallery: View {
    @State private var fixture: KeyboardPreviewFixture
    @State private var style: KeyboardPreviewOptions.Style

    init(options: KeyboardPreviewOptions) {
        _fixture = State(initialValue: KeyboardPreviewFixture(options.state))
        _style = State(initialValue: options.style)
    }

    var body: some View {
        GeometryReader { geometry in
            VStack(spacing: 0) {
                navigation
                VStack(spacing: 6) {
                    Spacer(minLength: 0)
                    Text("今天 下午 2:14")
                        .font(.system(size: 11.5))
                        .foregroundStyle(color(\.appSecondary))
                    bubble("明天的會議改時間了嗎？", outgoing: false)
                    bubble("我確認一下行事曆", outgoing: true)
                    bubble("好，順便問一下場地有沒有換", outgoing: false)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .frame(maxHeight: .infinity)
                inputBar
                KeyboardPreviewSurface(fixture: $fixture)
                    .frame(height: KeyboardTokens.Layout.height)
                    .accessibilityIdentifier("預覽鍵盤")
                systemArea
            }
            .frame(width: geometry.size.width, height: geometry.size.height)
            .background(color(\.app))
        }
        .ignoresSafeArea()
        .statusBarHidden()
        .preferredColorScheme(style == .dark ? .dark : .light)
    }

    private var navigation: some View {
        VStack(spacing: 0) {
            HStack {
                Text("9:41").fontWeight(.semibold)
                Spacer()
                Image(systemName: "cellularbars")
                Image(systemName: "battery.100")
            }
            .font(.system(size: 16))
            .padding(.leading, 44)
            .padding(.trailing, 30)
            .frame(height: 54)
            HStack(spacing: 10) {
                Image(systemName: "chevron.left")
                    .font(.system(size: 22))
                    .foregroundStyle(color(\.caret))
                Text("林")
                    .font(.system(size: 15, weight: .semibold))
                    .frame(width: 34, height: 34)
                    .background(color(\.outgoing), in: Circle())
                    .foregroundStyle(color(\.outgoingInk))
                Menu {
                    ForEach(KeyboardPreviewOptions.State.allCases, id: \.self) { state in
                        Button(state.rawValue) { fixture = KeyboardPreviewFixture(state) }
                    }
                    Divider()
                    Button(style == .dark ? "切換淺色" : "切換深色") {
                        style = style == .dark ? .light : .dark
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("林小姐").font(.system(size: 16, weight: .semibold))
                        Text("上線中 · 預覽")
                            .font(.system(size: 12))
                            .foregroundStyle(color(\.appSecondary))
                    }
                }
                .accessibilityLabel("切換預覽狀態與外觀")
                Spacer()
            }
            .padding(.horizontal, 14)
            .frame(height: 50)
        }
        .foregroundStyle(color(\.appInk))
        .background(color(\.appBar))
    }

    private func bubble(_ text: String, outgoing: Bool) -> some View {
        HStack {
            if outgoing { Spacer(minLength: 0) }
            Text(text)
                .font(.system(size: 15.5))
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .foregroundStyle(color(outgoing ? \.outgoingInk : \.incomingInk))
                .background(color(outgoing ? \.outgoing : \.incoming), in: RoundedRectangle(cornerRadius: 18))
            if !outgoing { Spacer(minLength: 0) }
        }
    }

    private var inputBar: some View {
        HStack(spacing: 8) {
            Image(systemName: "plus")
                .font(.system(size: 22))
                .foregroundStyle(color(\.appSecondary))
                .frame(width: 34, height: 34)
            HStack(spacing: 1) {
                Text(fixture.inputText.isEmpty ? "訊息" : fixture.inputText)
                    .font(.system(size: 16))
                    .foregroundStyle(color(fixture.inputText.isEmpty ? \.placeholder : \.appInk))
                if !fixture.inputText.isEmpty {
                    Rectangle().fill(color(\.caret)).frame(width: 2, height: 18)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 14)
            .frame(minHeight: 36)
            .background(color(\.field), in: RoundedRectangle(cornerRadius: 18))
            .overlay(RoundedRectangle(cornerRadius: 18).stroke(color(\.fieldLine), lineWidth: 1))
            .accessibilityLabel("訊息輸入框（固定樣張）")
            Image(systemName: "arrow.up")
                .frame(width: 34, height: 34)
                .background(color(\.outgoing), in: Circle())
                .foregroundStyle(color(\.outgoingInk))
                .opacity(fixture.inputText.isEmpty ? 0 : 1)
        }
        .padding(.horizontal, 10)
        .padding(.top, 7)
        .padding(.bottom, 8)
        .background(color(\.appBar))
    }

    private var systemArea: some View {
        VStack(spacing: 0) {
            HStack {
                Image(systemName: "globe")
                    .frame(width: KeyboardTokens.Layout.systemTouch, height: KeyboardTokens.Layout.systemTouch)
                Spacer()
                Text("iOS 系統區（預覽占位）")
                    .font(.system(size: 10.5))
                    .foregroundStyle(color(\.secondary))
                Spacer()
                Image(systemName: "mic")
                    .frame(width: KeyboardTokens.Layout.systemTouch, height: KeyboardTokens.Layout.systemTouch)
            }
            .font(.system(size: KeyboardTokens.Layout.systemIcon))
            .padding(.horizontal, KeyboardTokens.Layout.systemSide)
            .padding(.top, KeyboardTokens.Layout.systemTop)
            Spacer(minLength: 0)
        }
        .frame(height: KeyboardTokens.Layout.systemHeight)
        .foregroundStyle(color(\.ink))
        .background(color(\.panel))
        .accessibilityIdentifier("預覽系統區")
    }

    private func color(_ keyPath: KeyPath<KeyboardTokens.Palette, KeyboardTokens.RGBA>) -> Color {
        Color(uiColor: KeyboardColors.value(keyPath))
    }
}

private struct KeyboardPreviewSurface: UIViewRepresentable {
    @Binding var fixture: KeyboardPreviewFixture

    func makeUIView(context: Context) -> KeyboardSurface { KeyboardSurface(frame: .zero) }

    func updateUIView(_ surface: KeyboardSurface, context: Context) {
        surface.onAction = { action in
            switch action {
            case .mode(let mode): fixture.mode = mode
            case .typing: fixture.mode = .typing
            case .tab(let isFix): fixture.isFix = isFix
            case .characters(let page): fixture.page = page
            default: break // 樣張按鍵不錄音、不插入、不開設定。
            }
        }
        surface.render(mode: fixture.mode, isFix: fixture.isFix, page: fixture.page,
                       shifted: false, state: fixture.state, issue: fixture.issue,
                       consent: false, notice: nil, settingsFailed: false,
                       returnTitle: "傳送", globe: false, selectedText: fixture.selectedText)
        surface.updateTime(fixture.seconds)
    }
}
#endif
