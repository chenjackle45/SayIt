import SwiftUI

/// 主 App 樣張 v2 的 pt、色票；系統外觀使用兩套獨立色票。
enum AppStyle {
    static func color(_ light: UInt32, _ dark: UInt32) -> Color {
        Color(uiColor: UIColor { traits in
            let rgb = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat((rgb >> 16) & 255) / 255,
                           green: CGFloat((rgb >> 8) & 255) / 255, blue: CGFloat(rgb & 255) / 255, alpha: 1)
        })
    }
    static let background = color(0xf3f0e8, 0x121110)
    static let secondaryBackground = color(0xebe6da, 0x1c1b19)
    static let card = color(0xfbfaf6, 0x1f1e1c)
    static let ink = color(0x1b1a18, 0xf2f0ea)
    static let secondary = color(0x55524b, 0xbdbab1)
    static let inverse = color(0xfbfaf6, 0x1b1a18)
    static let line = color(0x1b1a18, 0xffffff).opacity(0.14)
    static let good = color(0x355a29, 0xb9dca6)
    static let goodBackground = color(0xe7ecdf, 0x243020)
    static let warning = color(0x6f1d0f, 0xffb4a3)
    static let warningBackground = color(0xf4e3dc, 0x3a1f19)
    static let danger = color(0xa8321f, 0xff9b88)
    static let field = color(0xffffff, 0x171615)
    static let fieldLine = color(0xc9c3b3, 0x46433e)
    static func title(_ size: CGFloat = 32) -> Font { .custom("Songti TC", size: size).weight(.semibold) }
    static let groqKeysURL = URL(string: "https://console.groq.com/keys")!
    static let groqKeyTutorialURL = URL(string: "https://jackle.pro/tools/sayIt-groq")!
    static let privacyURL = URL(string: "https://github.com/chenjackle45/SayIt/blob/main/PRIVACY.md")!

    static func duration(_ ms: Int) -> String {
        if ms >= 3_600_000 { return String(format: "%.1f 小時", Double(ms) / 3_600_000) }
        if ms >= 60_000 { return String(format: "%.1f 分鐘", Double(ms) / 60_000) }
        return String(format: "%.1f 秒", Double(ms) / 1000)
    }
}

struct AppPanel<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(spacing: 0) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(AppStyle.card, in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(AppStyle.line, lineWidth: 1))
    }
}

struct AppRow: View {
    let title: String
    var subtitle: String = ""
    var icon: String? = nil
    var chevron = false
    var destructive = false
    var warning = false
    var body: some View {
        HStack(spacing: 12) {
            if let icon { Image(systemName: icon).frame(width: 24).foregroundStyle(AppStyle.secondary) }
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(destructive ? AppStyle.danger : AppStyle.ink)
                if !subtitle.isEmpty { Text(subtitle).font(.system(size: 13.5)).foregroundStyle(warning ? AppStyle.warning : AppStyle.secondary) }
            }
            Spacer(minLength: 0)
            if chevron { Image(systemName: "chevron.right").font(.system(size: 15)).foregroundStyle(AppStyle.secondary) }
        }
        .padding(.horizontal, 16).padding(.vertical, 12).frame(minHeight: 60)
        .frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
    }
}

struct AppPrimaryButton: View {
    let title: String
    var action: () -> Void
    var body: some View {
        Button(action: action) { Text(title).font(.system(size: 17, weight: .semibold)).frame(maxWidth: .infinity).frame(height: 54) }
            .foregroundStyle(AppStyle.inverse).background(AppStyle.ink, in: RoundedRectangle(cornerRadius: 16))
    }
}

struct AppSegments: View {
    let titles: [String]
    @Binding var selection: Int
    var body: some View {
        HStack(spacing: 3) {
            ForEach(titles.indices, id: \.self) { index in
                Button { selection = index } label: {
                    Text(titles[index]).font(.system(size: 16, weight: .semibold))
                        .frame(maxWidth: .infinity).frame(minHeight: 44)
                        .foregroundStyle(selection == index ? AppStyle.inverse : AppStyle.secondary)
                        .background(selection == index ? AppStyle.ink : .clear, in: RoundedRectangle(cornerRadius: 11))
                }.accessibilityAddTraits(selection == index ? .isSelected : [])
            }
        }.padding(3).background(AppStyle.secondaryBackground, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(AppStyle.line, lineWidth: 1))
    }
}

struct AppEmpty: View {
    let icon: String
    let title: String
    let subtitle: String
    var body: some View {
        VStack(spacing: 6) {
            Image(systemName: icon).font(.system(size: 34)).foregroundStyle(AppStyle.secondary)
            Text(title).font(.system(size: 16, weight: .semibold))
            Text(subtitle).font(.system(size: 14)).foregroundStyle(AppStyle.secondary).multilineTextAlignment(.center)
        }.padding(20).frame(maxWidth: .infinity)
    }
}

struct AppSeal: View {
    var size: CGFloat = 40
    var body: some View {
        Image("AppSeal").resizable().frame(width: size, height: size)
            .clipShape(RoundedRectangle(cornerRadius: size * 0.23)).accessibilityLabel("言字印章")
    }
}
