import SwiftUI

struct ReportView: View {
    @State private var message = ""
    @State private var fields: [ProblemReport.Field] = []
    @State private var removed: Set<String> = []
    @State private var vpn = "不知道"
    @State private var needsManualMail = false
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var model: AppModel

    private var mailBody: String { ProblemReport.body(message: message, fields: fields, vpn: vpn, removed: removed) }
    private var tooLong: Bool { mailBody.count > ProblemReport.maxMailLength }

    var body: some View {
        AppPage(title: "回報問題", back: "關於") {
            TextField("發生什麼事？在哪個 App、做了什麼之後出現？", text: $message, axis: .vertical)
                .lineLimit(4...8).padding(14)
                .background(AppStyle.field, in: RoundedRectangle(cornerRadius: 16))
                .overlay(RoundedRectangle(cornerRadius: 16).stroke(AppStyle.fieldLine, lineWidth: 1))
            Text("會一起附上這些資料").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                ForEach(fields, id: \.title) { field in
                    toggle(field.title) { AppRow(title: field.title, subtitle: field.value) }
                    Divider().padding(.leading, 16)
                }
                toggle(ProblemReport.vpnTitle) { AppRow(title: ProblemReport.vpnTitle, subtitle: "SayIt 查不到，請你選") }
                AppSegments(titles: ProblemReport.vpnChoices, selection: Binding(
                    get: { ProblemReport.vpnChoices.firstIndex(of: vpn)! }, set: { vpn = ProblemReport.vpnChoices[$0] }))
                    .padding(.horizontal, 16).padding(.bottom, 14)
            }
            Text("不會附上你說的話、金鑰和詞庫。\n我們會看到你的寄件信箱。").font(.system(size: 14)).foregroundStyle(AppStyle.secondary)
            AppPrimaryButton(title: "看完整內容並寄出") {
                if tooLong { needsManualMail = true }
                else { UIApplication.shared.open(ProblemReport.mailURL(body: mailBody)) { opened in needsManualMail = !opened } }
            }
            Button("取消") { dismiss() }.font(.system(size: 16)).frame(maxWidth: .infinity, minHeight: 44)
        }
        .onAppear {
            guard fields.isEmpty else { return }
            model.refresh() // 剛在別的輸入框用過 SayIt 鍵盤時，時間要是新的
            let info = Bundle.main.infoDictionary
            let device = UIDevice.current
            fields = ProblemReport.fields(
                version: info?["CFBundleShortVersionString"] as? String ?? "", build: info?["CFBundleVersion"] as? String ?? "",
                model: device.model, machine: ProblemReport.machine, system: "\(device.systemName) \(device.systemVersion)",
                lastError: LastError.latest(), keyboardAdded: OnboardingView.isKeyboardAdded, fullAccess: model.fullAccessConfirmedAt)
        }
        .alert(tooLong ? "內容太長，郵件 App 收不下" : "打不開郵件 App", isPresented: $needsManualMail) {
            Button("複製信箱和內容") { UIPasteboard.general.string = "\(ProblemReport.address)\n\n\(mailBody)" }
            Button("好", role: .cancel) {}
        } message: { Text("請把內容寄到 \(ProblemReport.address)。你寫的字還在這一頁。") }
    }

    private func toggle(_ title: String, @ViewBuilder label: () -> AppRow) -> some View {
        Toggle(isOn: Binding(get: { !removed.contains(title) }, set: { if $0 { removed.remove(title) } else { removed.insert(title) } }), label: label)
            .padding(.trailing, 16).tint(AppStyle.ink)
    }
}
