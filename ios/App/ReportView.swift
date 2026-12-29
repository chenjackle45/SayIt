import SwiftUI

/// 回報信的內容：頁面上看到什麼，信裡就寫什麼。
struct ProblemReport {
    struct Field: Equatable { let title: String; let value: String }
    static let address = "sayit-support@googlegroups.com"

    static func fields(version: String, build: String, model: String, machine: String, system: String,
                       lastError: LastError?, keyboardAdded: Bool, fullAccess: Date?, timeZone: TimeZone = .current) -> [Field] {
        func time(_ date: Date, _ format: String) -> String {
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "zh_Hant_TW")
            formatter.timeZone = timeZone
            formatter.dateFormat = format
            return formatter.string(from: date)
        }
        var fields = [Field(title: "SayIt", value: "iPhone 版 \(version) (\(build))"),
                      Field(title: "手機", value: "\(model)（\(machine)），\(system)")]
        if let lastError {
            fields.append(Field(title: "最近一次錯誤", value: "\(lastError.step)，\(lastError.code)，\(time(lastError.at, "M/d HH:mm"))"))
        }
        // 重裝後鍵盤留下的時間可能是舊的，所以寫「上次鍵盤回報」
        let access = fullAccess.map { "上次鍵盤回報已開（\(time($0, "yyyy/M/d HH:mm"))）" } ?? "沒有鍵盤回報的紀錄"
        fields.append(Field(title: "SayIt 鍵盤", value: "\(keyboardAdded ? "已加入" : "還沒加入")；完整取用：\(access)"))
        return fields
    }

    static let vpnTitle = "VPN"
    static let vpnChoices = ["開著", "沒開", "不知道"]

    static func body(message: String, fields: [Field], vpn: String, removed: Set<String>) -> String {
        let shown = (fields + [Field(title: vpnTitle, value: vpn)]).filter { !removed.contains($0.title) }
        return ([message, ""] + shown.map { "\($0.title)：\($0.value)" }).joined(separator: "\n")
    }

    static func mailURL(body: String) -> URL {
        // 只留英數字，其餘全部編碼：「&」「+」「#」原樣放進去會被當成網址的一部分
        func encode(_ text: String) -> String {
            text.replacingOccurrences(of: "\n", with: "\r\n")
                .addingPercentEncoding(withAllowedCharacters: CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"))!
        }
        return URL(string: "mailto:\(address)?subject=\(encode("SayIt 問題回報"))&body=\(encode(body))")!
    }

    /// 機型代號，例如 iPhone16,2；不是使用者取的裝置名稱。
    static var machine: String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }
}

struct ReportView: View {
    @State private var message = ""
    @State private var fields: [ProblemReport.Field] = []
    @State private var removed: Set<String> = []
    @State private var vpn = "不知道"
    @State private var cannotOpenMail = false
    @Environment(\.dismiss) private var dismiss
    let fullAccessConfirmedAt: Date?

    private var mailBody: String { ProblemReport.body(message: message, fields: fields, vpn: vpn, removed: removed) }

    var body: some View {
        AppPage(title: "回報問題", back: "關於") {
            TextField("發生什麼事？在哪個 App、做了什麼之後出現？", text: $message, axis: .vertical)
                .lineLimit(4...).padding(14)
                .background(AppStyle.field, in: RoundedRectangle(cornerRadius: 16))
                .overlay(RoundedRectangle(cornerRadius: 16).stroke(AppStyle.fieldLine, lineWidth: 1))
            Text("會一起附上這些資料").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                ForEach(fields, id: \.title) { field in
                    toggle(field.title) { AppRow(title: field.title, subtitle: field.value) }
                    Divider().padding(.leading, 16)
                }
                toggle(ProblemReport.vpnTitle) { AppRow(title: ProblemReport.vpnTitle, subtitle: "iPhone 查不到，請你選") }
                AppSegments(titles: ProblemReport.vpnChoices, selection: Binding(
                    get: { ProblemReport.vpnChoices.firstIndex(of: vpn)! }, set: { vpn = ProblemReport.vpnChoices[$0] }))
                    .padding(.horizontal, 16).padding(.bottom, 14)
            }
            Text("不會附上你說的話、金鑰和詞庫。\n我們會看到你的寄件信箱。").font(.system(size: 14)).foregroundStyle(AppStyle.secondary)
            AppPrimaryButton(title: "看完整內容並寄出") {
                UIApplication.shared.open(ProblemReport.mailURL(body: mailBody)) { opened in cannotOpenMail = !opened }
            }
            Button("取消") { dismiss() }.font(.system(size: 16)).frame(maxWidth: .infinity, minHeight: 44)
        }
        .onAppear {
            guard fields.isEmpty else { return }
            let info = Bundle.main.infoDictionary
            let device = UIDevice.current
            fields = ProblemReport.fields(
                version: info?["CFBundleShortVersionString"] as? String ?? "", build: info?["CFBundleVersion"] as? String ?? "",
                model: device.model, machine: ProblemReport.machine, system: "\(device.systemName) \(device.systemVersion)",
                lastError: LastError.latest(), keyboardAdded: OnboardingView.isKeyboardAdded, fullAccess: fullAccessConfirmedAt)
        }
        .alert("打不開郵件 App", isPresented: $cannotOpenMail) {
            Button("複製信箱和內容") { UIPasteboard.general.string = "\(ProblemReport.address)\n\n\(mailBody)" }
            Button("好", role: .cancel) {}
        } message: { Text("請把內容寄到 \(ProblemReport.address)。你寫的字還在這一頁。") }
    }

    private func toggle(_ title: String, @ViewBuilder label: () -> AppRow) -> some View {
        Toggle(isOn: Binding(get: { !removed.contains(title) }, set: { if $0 { removed.remove(title) } else { removed.insert(title) } }), label: label)
            .padding(.trailing, 16).tint(AppStyle.ink)
    }
}
