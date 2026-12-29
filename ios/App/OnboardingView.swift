import SwiftUI
import AVFAudio

struct OnboardingView: View {
    @ObservedObject var model: AppModel
    var complete: () -> Void
    @AppStorage("keyboardAddedByUser") private var keyboardAdded = false
    @State private var step = 0
    @State private var testText = ""
    @State private var apiKey = ""
    @State private var editsKey = false
    @State private var savingKey = false
    @State private var keyError = ""
    @State private var keyResult: GroqKeyValidation.Result?
    @State private var trialBaseline: String?
    @State private var trialSucceeded = false
    @State private var keyboardDetected = false
    @State private var startedAt = Date()
    @State private var probeFocus = 0
    @State private var probeShownAt: Date?
    @Environment(\.scenePhase) private var scenePhase

    private let titles = ["說好話，打好字", "打開 SayIt 鍵盤", "打開「允許完整取用」", "允許使用麥克風", "設定轉文字", "試著說一句話"]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ScrollView {
                VStack(alignment: step == 0 ? .center : .leading, spacing: 16) {
                    if step == 0 {
                        AppSeal(size: 132).padding(.top, 96).padding(.bottom, 18)
                    } else if step < 5 {
                        HStack(spacing: 6) {
                            // 加鍵盤和完整取用在同一個設定頁，合成一步：畫面上只有 3 步（1、3、4）。
                            ForEach(1...3, id: \.self) { index in
                                Capsule().fill(index <= shownStep ? AppStyle.ink : AppStyle.line).frame(width: 22, height: 5)
                            }
                            Text("步驟 \(shownStep)／3").font(.system(size: 13)).foregroundStyle(AppStyle.secondary).padding(.leading, 4)
                        }.frame(height: 44)
                    }
                    Text(titles[step]).font(AppStyle.title(step == 0 ? 38 : step == 5 ? 26 : 29))
                        .multilineTextAlignment(step == 0 ? .center : .leading)
                    content
                }.frame(maxWidth: .infinity, alignment: step == 0 ? .center : .leading)
            }.scrollDismissesKeyboard(.interactively)
            actions.padding(.top, 12).padding(.bottom, 16)
        }
        .padding(.horizontal, step == 0 ? 28 : 24)
        .foregroundStyle(AppStyle.ink).background(AppStyle.background)
        .onReceive(Timer.publish(every: 0.5, on: .main, in: .common).autoconnect()) { _ in
            guard step == 5, !testText.isEmpty else { return }
            let resultID = UserDefaults(suiteName: RecordPreferences.group)?.string(forKey: "lastVoiceInsertionID")
            if let resultID, resultID != trialBaseline { trialSucceeded = true }
        }
        .onChange(of: model.source) { _, _ in
            editsKey = false
            apiKey = ""
            keyResult = nil
            keyError = ""
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.keyboardDidShowNotification)) { _ in
            model.refresh()
            if step == 1 && probeShownAt == nil { probeShownAt = Date() }
        }
        .onReceive(Timer.publish(every: 1, on: .main, in: .common).autoconnect()) { _ in
            // SayIt 鍵盤叫出來後才會寫入確認；等在這一步時每秒重讀一次。
            if step == 1 && keyboardDetected && !fullAccessConfirmed { model.refresh() }
        }
        .onAppear(perform: detectKeyboard)
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { detectKeyboard(); probeShownAt = nil; probeFocus += 1 }
        }
    }

    @ViewBuilder private var content: some View {
        switch step {
        case 0:
            Text("SayIt 是語音鍵盤：在任何 App 按一下說話，文字直接打進去。")
                .font(.system(size: 17)).foregroundStyle(AppStyle.secondary).lineSpacing(5).multilineTextAlignment(.center)
        case 1:
            Text(KeyboardPresentation.appSettingsPath("鍵盤")).font(.system(size: 13.5, weight: .semibold))
            AppPanel {
                statusRow("SayIt", ok: keyboardDetected, okText: "已打開", pendingText: "鍵盤沒有偵測到")
                Divider()
                statusRow("允許完整取用", ok: fullAccessConfirmed, okText: "已打開", pendingText: fullAccessPendingText)
            }.accessibilityElement(children: .combine)
            note("到設定裡把這兩個開關都打開。完整取用讓錄音能連網送去轉文字；SayIt 不會記錄你打的字。")
            if keyboardDetected && !fullAccessConfirmed {
                // App 讀不到完整取用；叫出 SayIt 鍵盤，鍵盤會回報。
                SayItKeyboardProbe(focus: probeFocus).frame(height: 44).padding(.horizontal, 14)
                    .background(AppStyle.field, in: RoundedRectangle(cornerRadius: 14))
            }
        case 3:
            note(model.microphonePermission == .denied ? "麥克風被拒絕了，SayIt 聽不到你說話。要到設定裡手動打開。" : "點一下開始說話，才會錄音；再點一下就停止。")
            Image(systemName: model.microphonePermission == .granted ? "checkmark.circle" : model.microphonePermission == .denied ? "mic.slash" : "mic")
                .font(.system(size: 56)).frame(width: 132, height: 132)
                .foregroundStyle(model.microphonePermission == .granted ? AppStyle.good : AppStyle.ink)
                .background(model.microphonePermission == .granted ? AppStyle.goodBackground : AppStyle.card, in: Circle())
                .frame(maxWidth: .infinity).padding(.top, 22)
            if model.microphonePermission == .denied { note("打開的位置：" + KeyboardPresentation.appSettingsPath("麥克風")) }
            if model.microphonePermission == .granted { Label("已允許麥克風", systemImage: "checkmark.circle").foregroundStyle(AppStyle.good) }
        case 4:
            NavigationLink { SyncView(model: model, onboarding: true) } label: {
                AppPanel { AppRow(title: "從電腦同步", subtitle: "選用 · 掃描電腦上的同步碼", icon: "qrcode.viewfinder", chevron: true) }
            }.disabled(savingKey)
            if model.keyStatuses[.groq] == "已設定" && !editsKey {
                if let source = model.source { note("目前使用的資料來源是\(source.title)。") }
                else { note(model.syncError) }
                AppPanel {
                    AppRow(title: "金鑰", subtitle: "Groq：已設定", icon: "checkmark.circle")
                    AppRow(title: "轉文字模型", subtitle: model.snapshot?.whisperModel ?? (model.syncError.isEmpty ? "尚未收到設定" : model.syncError), icon: "waveform")
                    AppRow(title: "AI 整理", subtitle: model.snapshot.map { $0.provider == .transcriptionOnly ? "只轉錄" : "\($0.provider.displayName) · \($0.model)" } ?? "設定到了再開始", icon: "sparkles")
                    if model.snapshot?.provider != .transcriptionOnly {
                        AppRow(title: "整理指示", subtitle: model.settings.map {
                            $0.hasSync ? "已帶入（\($0.snapshot.systemPrompt.count) 字）" : "使用內建指示"
                        } ?? "尚未收到設定", icon: "text.alignleft")
                    }
                    AppRow(title: "詞庫", subtitle: model.dictionary.map { "\($0.terms.count) 個詞" } ?? "尚未收到詞庫", icon: "book")
                }
                note(model.source?.updateHint ?? model.syncError)
            } else {
                note("也可以手動貼上 Groq 金鑰。免費申請，約 3 分鐘。")
                VStack(alignment: .leading, spacing: 10) {
                    Text("① 到 Groq 用 Google 登入")
                    Text("② 按 Create API Key")
                    Text("③ 複製 gsk_ 開頭那串（只出現一次）")
                }.font(.system(size: 15))
                Link(destination: AppStyle.groqKeysURL) {
                    Text("到 Groq 申請金鑰 ↗").font(.system(size: 17, weight: .semibold)).frame(maxWidth: .infinity).frame(height: 54)
                }.foregroundStyle(AppStyle.inverse).background(AppStyle.ink, in: RoundedRectangle(cornerRadius: 16))
                SecureField("貼上 Groq 金鑰（gsk_…）", text: $apiKey).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .padding(16).frame(height: 54).background(AppStyle.field, in: RoundedRectangle(cornerRadius: 14))
                    .disabled(savingKey)
                    .onChange(of: apiKey) { _, _ in keyResult = nil; keyError = "" }
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(keyError.isEmpty ? AppStyle.fieldLine : AppStyle.danger, lineWidth: 1.5))
                if !keyError.isEmpty { Label(keyError, systemImage: "exclamationmark.circle").font(.system(size: 14.5)).foregroundStyle(AppStyle.warning) }
                PasteButton(payloadType: String.self) { values in
                    if let value = values.first { apiKey = value }
                }.disabled(savingKey)
                if let keyResult {
                    switch keyResult {
                    case .verifiedSaved: Label("金鑰可以用", systemImage: "checkmark.circle").foregroundStyle(AppStyle.good)
                    case .savedUnverified: Text(GroqKeyValidation.rateLimitedMessage).foregroundStyle(AppStyle.warning)
                    case .failed: EmptyView()
                    }
                }
                Link("看圖文教學", destination: AppStyle.groqKeyTutorialURL).frame(minHeight: 44)
                note("只要有 Groq 金鑰就能轉文字與整理，也可以在「轉錄與整理」選其他服務。")
            }
        default:
            HStack(spacing: 4) {
                ForEach(["點輸入框", "長按地球鍵切到 SayIt", "按中間麥克風說話"], id: \.self) { text in
                    Text(text).font(.system(size: 13.5, weight: .semibold)).multilineTextAlignment(.center)
                        .padding(8).frame(maxWidth: .infinity).frame(minHeight: 52)
                        .background(AppStyle.card, in: RoundedRectangle(cornerRadius: 10))
                }
            }
            TextEditor(text: $testText).font(.system(size: 18)).scrollContentBackground(.hidden).padding(12)
                .frame(height: 214).background(AppStyle.field, in: RoundedRectangle(cornerRadius: 16))
                .overlay(alignment: .topLeading) {
                    if testText.isEmpty { Text("在這裡試試看").foregroundStyle(AppStyle.secondary).padding(20).allowsHitTesting(false) }
                }
                .overlay(RoundedRectangle(cornerRadius: 16).stroke(AppStyle.fieldLine, lineWidth: 1.5))
                .accessibilityLabel("鍵盤測試輸入框")
        }
    }

    @ViewBuilder private var actions: some View {
        VStack(spacing: 2) {
            switch step {
            case 0:
                AppPrimaryButton(title: "開始設定（約 1 分鐘）") { step = 1 }
                Link("隱私政策", destination: AppStyle.privacyURL).font(.system(size: 13.5)).frame(height: 44)
            case 1:
                if keyboardDetected && fullAccessConfirmed {
                    AppPrimaryButton(title: "下一步") { step = 3 }
                    Button("再打開設定", action: model.openSettings).frame(height: 46)
                } else if keyboardDetected {
                    // 放在按鈕上方：上面會捲動的內容，鍵盤出來後常被擋住。
                    note("沒看到 SayIt 鍵盤？長按地球鍵選它。").padding(.bottom, 8)
                    AppPrimaryButton(title: "打開設定", action: model.openSettings)
                    // 不開完整取用也能用打字鍵；記錄頁的提醒條會再提示。
                    Button("先略過完整取用") { step = 3 }.frame(height: 46)
                } else {
                    AppPrimaryButton(title: "打開設定", action: model.openSettings)
                    // 偵測不到時（系統沒給清單）不卡住：使用者自己確認後繼續。
                    Button("已經打開了？按這裡繼續") { keyboardAdded = true; step = 3 }.frame(height: 46)
                }
            case 3:
                AppPrimaryButton(title: model.microphonePermission == .granted ? "下一步" : model.microphonePermission == .denied ? "到設定開啟麥克風" : "允許麥克風") {
                    if model.microphonePermission == .granted { step = 4 } else { model.requestMicrophone() }
                }
                if model.microphonePermission == .granted { Color.clear.frame(height: 46) }
                else { Button("先略過") { step = 4 }.frame(height: 46) }  // 不卡在引導；記錄頁提醒條會提示麥克風沒允許
            case 4:
                if model.keyStatuses[.groq] == "已設定" && !editsKey {
                    AppPrimaryButton(title: "下一步") { beginTrial() }
                    Button("改用其他金鑰") { editsKey = true }.frame(height: 46)
                } else {
                    if keyResult == .savedUnverified {
                        AppPrimaryButton(title: "下一步") { beginTrial() }
                    } else {
                        AppPrimaryButton(title: savingKey ? "確認中…" : "儲存") {
                            editsKey = true
                            savingKey = true
                            Task {
                                let result = await model.validateAndSaveGroq(apiKey)
                                keyResult = result
                                if case .failed(let reason) = result { keyError = reason }
                                else { keyError = "" }
                                savingKey = false
                                // 驗證成功照舊直接進試講；429 留在這步顯示「已儲存」並給「下一步」
                                if result == .verifiedSaved { beginTrial() }
                            }
                        }.disabled(savingKey || apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    Button("稍後再設") { beginTrial() }.disabled(savingKey).frame(height: 46)
                }
            default:
                if trialSucceeded {
                    AppPrimaryButton(title: "完成", action: complete)
                } else {
                    AppPrimaryButton(title: "完成", action: complete).disabled(true).opacity(0.45)
                    // 沒金鑰、網路不穩或還沒開完整取用時不卡在引導；記錄頁的提醒條會列出還缺什麼。
                    Button("略過，之後再試", action: complete).frame(height: 46)
                }
                Button("返回設定金鑰") { editsKey = true; step = 4 }.frame(height: 46)
            }
        }
    }
    private var shownStep: Int { step == 1 ? 1 : step - 1 }

    /// 只認這次設定期間鍵盤回報的確認；重裝前留下的舊紀錄不算。
    private var fullAccessConfirmed: Bool { (model.fullAccessConfirmedAt ?? .distantPast) >= startedAt }
    /// 鍵盤叫出來超過 2 秒還沒回報，就當作沒開（或跳出來的不是 SayIt 鍵盤）。
    private var probeWaitedLong: Bool { probeShownAt.map { Date().timeIntervalSince($0) > 2 } ?? false }
    private var fullAccessPendingText: String {
        if !keyboardDetected { return "先打開上面的鍵盤" }
        return probeWaitedLong ? "沒有偵測到" : "檢查中…"
    }

    /// 每一行右邊顯示偵測結果：只有真的偵測到才是綠色勾。
    private func statusRow(_ title: String, ok: Bool, okText: String, pendingText: String) -> some View {
        HStack {
            Text(title)
            Spacer()
            Label(ok ? okText : pendingText, systemImage: ok ? "checkmark.circle.fill" : "circle.dashed")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(ok ? AppStyle.good : AppStyle.warning)
        }.padding(16)
    }


    /// 系統已啟用的鍵盤清單在 AppleKeyboards；回到 App 時看裡面有沒有 SayIt 鍵盤。
    static var isKeyboardAdded: Bool {
        let id = (Bundle.main.bundleIdentifier ?? "tw.jackle.sayit") + ".keyboard"
        return (UserDefaults.standard.array(forKey: "AppleKeyboards") as? [String])?.contains(id) == true
    }

    private func detectKeyboard() {
        keyboardDetected = Self.isKeyboardAdded
        if keyboardDetected { keyboardAdded = true }
        model.refresh()
    }

    private func beginTrial() {
        trialBaseline = UserDefaults(suiteName: RecordPreferences.group)?.string(forKey: "lastVoiceInsertionID")
        trialSucceeded = false
        testText = ""
        step = 5
    }
    private func note(_ text: String) -> some View { Text(text).font(.system(size: 16)).foregroundStyle(AppStyle.secondary).lineSpacing(4) }
}

/// 指定用 SayIt 鍵盤的輸入框：出現或 focus 變了就叫出鍵盤，鍵盤會回報完整取用有沒有開。
private struct SayItKeyboardProbe: UIViewRepresentable {
    var focus: Int

    final class Field: UITextField {
        override var textInputMode: UITextInputMode? {
            let id = (Bundle.main.bundleIdentifier ?? "tw.jackle.sayit") + ".keyboard"
            let key = NSSelectorFromString("identifier")
            return UITextInputMode.activeInputModes.first {
                $0.responds(to: key) && ($0.perform(key)?.takeUnretainedValue() as? String) == id
            } ?? super.textInputMode
        }
    }

    final class Coordinator { var focus = -1 }
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> Field {
        let field = Field()
        field.placeholder = "SayIt 鍵盤會出現在這裡"
        return field
    }

    func updateUIView(_ field: Field, context: Context) {
        guard context.coordinator.focus != focus else { return }
        context.coordinator.focus = focus
        DispatchQueue.main.async { field.becomeFirstResponder() }
    }
}
