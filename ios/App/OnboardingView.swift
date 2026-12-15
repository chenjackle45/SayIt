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

    private let titles = ["說好話，打好字", "把 SayIt 加進鍵盤", "打開「允許完整取用」", "允許使用麥克風", "設定轉文字", "試著說一句話"]

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ScrollView {
                VStack(alignment: step == 0 ? .center : .leading, spacing: 16) {
                    if step == 0 {
                        AppSeal(size: 132).padding(.top, 96).padding(.bottom, 18)
                    } else if step < 5 {
                        HStack(spacing: 6) {
                            ForEach(1...4, id: \.self) { index in
                                Capsule().fill(index <= step ? AppStyle.ink : AppStyle.line).frame(width: 22, height: 5)
                            }
                            Text("步驟 \(step)／4").font(.system(size: 13)).foregroundStyle(AppStyle.secondary).padding(.leading, 4)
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
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.keyboardDidShowNotification)) { _ in model.refresh() }
    }

    @ViewBuilder private var content: some View {
        switch step {
        case 0:
            Text("SayIt 是語音鍵盤：在任何 App 按一下說話，文字直接打進去。")
                .font(.system(size: 17)).foregroundStyle(AppStyle.secondary).lineSpacing(5).multilineTextAlignment(.center)
        case 1:
            Text("設定 › 一般 › 鍵盤 › 鍵盤 › 新增鍵盤 › SayIt").font(.system(size: 13.5, weight: .semibold))
            AppPanel {
                Text("新增鍵盤").font(.system(size: 17, weight: .semibold)).padding(14)
                Divider()
                HStack { AppSeal(size: 28); Text("SayIt"); Spacer(); Text("點這一行").font(.system(size: 13, weight: .semibold)).foregroundStyle(AppStyle.warning) }.padding(16)
            }.accessibilityLabel("設定示意圖，第三方鍵盤中選 SayIt")
            note("加好之後回到這裡，按「我加好了」。")
        case 2:
            AppPanel {
                AppRow(title: "錄音要連網，才能送去轉成文字。", icon: "wifi")
                AppRow(title: "不開也能用打字鍵。", icon: "keyboard")
                AppRow(title: "SayIt 不會記錄你打的字。", icon: "lock")
            }
            Text("設定 › SayIt › 鍵盤").font(.system(size: 13.5, weight: .semibold))
            AppPanel {
                HStack { Text("允許完整取用"); Spacer(); Image(systemName: "switch.2").foregroundStyle(AppStyle.good) }.padding(16)
            }.accessibilityLabel("設定示意圖，開啟允許完整取用")
            Label(model.fullAccessStatus, systemImage: model.hasFullAccessConfirmation ? "checkmark.circle" : "clock")
                .font(.system(size: 14)).foregroundStyle(model.hasFullAccessConfirmation ? AppStyle.good : AppStyle.secondary)
            note("這是上次確認時間，不代表目前仍開啟。切到 SayIt 鍵盤一次就會更新。")
            TextField("在這裡切換到 SayIt 鍵盤", text: $testText).padding(14)
                .background(AppStyle.field, in: RoundedRectangle(cornerRadius: 14))
        case 3:
            note(model.microphonePermission == .denied ? "麥克風被拒絕了，SayIt 聽不到你說話。要到設定裡手動打開。" : "點一下開始說話，才會錄音；再點一下就停止。")
            Image(systemName: model.microphonePermission == .granted ? "checkmark.circle" : model.microphonePermission == .denied ? "mic.slash" : "mic")
                .font(.system(size: 56)).frame(width: 132, height: 132)
                .foregroundStyle(model.microphonePermission == .granted ? AppStyle.good : AppStyle.ink)
                .background(model.microphonePermission == .granted ? AppStyle.goodBackground : AppStyle.card, in: Circle())
                .frame(maxWidth: .infinity).padding(.top, 22)
            if model.microphonePermission == .denied { note("打開的位置：設定 › SayIt › 麥克風") }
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
                        AppRow(title: "整理指示", subtitle: model.snapshot.map { "已帶入（\($0.systemPrompt.count) 字）" } ?? "尚未收到設定", icon: "text.alignleft")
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
                note("只有 Groq 金鑰時，只轉文字不整理；可以從電腦同步 AI 整理設定")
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
                AppPrimaryButton(title: "打開設定", action: model.openSettings)
                Button("我加好了") { keyboardAdded = true; step = 2 }.frame(height: 46)
            case 2:
                AppPrimaryButton(title: model.hasFullAccessConfirmation ? "下一步" : "打開 SayIt 設定") {
                    if model.hasFullAccessConfirmation { testText = ""; step = 3 } else { model.openSettings() }
                }
                if model.hasFullAccessConfirmation {
                    Button("再打開 SayIt 設定", action: model.openSettings).frame(height: 46)
                } else {
                    // 不開完整取用也能用打字鍵；先略過，記錄頁的提醒條會再提示。
                    Button("先略過") { testText = ""; step = 3 }.frame(height: 46)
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
    private func beginTrial() {
        trialBaseline = UserDefaults(suiteName: RecordPreferences.group)?.string(forKey: "lastVoiceInsertionID")
        trialSucceeded = false
        testText = ""
        step = 5
    }
    private func note(_ text: String) -> some View { Text(text).font(.system(size: 16)).foregroundStyle(AppStyle.secondary).lineSpacing(4) }
}
