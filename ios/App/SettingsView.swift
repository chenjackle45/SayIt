import SwiftUI

struct AppPage<Content: View>: View {
    let title: String
    var back = "設定"
    var onBack: (() -> Void)?
    @ViewBuilder let content: Content
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Button { onBack?(); dismiss() } label: { Label(back, systemImage: "chevron.left").font(.system(size: 16.5, weight: .semibold)).frame(minHeight: 44) }
                if !title.isEmpty { Text(title).font(AppStyle.title()).padding(.bottom, 2) }
                content
            }.frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.bottom, 24)
        }.foregroundStyle(AppStyle.ink).background(AppStyle.background.ignoresSafeArea()).toolbar(.hidden, for: .navigationBar)
    }
}

struct SettingsView: View {
    @ObservedObject var model: AppModel
    var back = "記錄"
    var body: some View {
        AppPage(title: "設定", back: back) {
            AppPanel {
                NavigationLink { SyncView(model: model) } label: {
                    AppRow(title: "從電腦同步", subtitle: "掃描同步碼，帶入金鑰、設定與詞庫", icon: "qrcode.viewfinder", chevron: true)
                }
                Divider().padding(.leading, 16)
                if let source = model.source {
                    HStack {
                        Text("資料來源")
                        Spacer()
                        Picker("資料來源", selection: Binding(get: { source != .iCloud }, set: model.selectScan)) {
                            Text("iCloud（Mac）").tag(false)
                            Text("掃碼（電腦）").tag(true).disabled(!model.hasScan)
                        }.pickerStyle(.menu).labelsHidden()
                    }.padding(16)
                } else { AppRow(title: "無法讀取資料來源", subtitle: model.syncError, warning: true) }
            }
            AppPanel {
                NavigationLink { TranscriptionSettingsView(model: model) } label: {
                    AppRow(title: "轉錄與整理", subtitle: model.snapshot.map { "Groq · \($0.whisperModel) → \($0.provider.displayName)" } ?? "金鑰、同步設定", icon: "sparkles", chevron: true, warning: model.keyStatuses[.groq] != "已設定" || model.snapshot.map { $0.provider != .transcriptionOnly && model.keyStatuses[$0.provider] != "已設定" } == true)
                }
                Divider().padding(.leading, 16)
                NavigationLink { KeyboardSettingsView(model: model) } label: { AppRow(title: "鍵盤", subtitle: model.hasFullAccessConfirmation && model.microphonePermission == .granted ? "加入狀態、完整取用、麥克風、觸覺回饋" : "有項目要處理", icon: "keyboard", chevron: true, warning: !model.hasFullAccessConfirmation || model.microphonePermission != .granted) }
                Divider().padding(.leading, 16)
                NavigationLink { PrivacySettingsView(model: model) } label: { AppRow(title: "隱私", subtitle: "傳送同意、本機保存、刪除記錄", icon: "checkmark.shield", chevron: true) }
                Divider().padding(.leading, 16)
                NavigationLink { GeneralSettingsView() } label: { AppRow(title: "一般", subtitle: "外觀", icon: "slider.horizontal.3", chevron: true) }
                Divider().padding(.leading, 16)
                NavigationLink { AboutView(model: model) } label: { AppRow(title: "關於", subtitle: "版本 \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0")", icon: "info.circle", chevron: true) }
            }
        }
    }
}

struct TranscriptionSettingsView: View {
    @ObservedObject var model: AppModel
    var back = "設定"
    @State private var apiKey = ""
    @State private var provider = EnhancementProvider.groq
    @State private var pickedKeyProvider = false
    @State private var confirmsDelete = false
    @FocusState private var editingKey: Bool
    @AppStorage(RecordPreferences.forceTraditionalChineseKey, store: UserDefaults(suiteName: RecordPreferences.group)) private var forcesTraditionalChinese = false
    @SceneStorage("promptDraft") private var draft: String?
    @State private var editingPrompt = false
    @State private var savedPrompt = false
    @State private var dropsDraft = false

    private func promptRow(_ mode: String?, _ title: String, _ subtitle: String) -> some View {
        let selected = model.store.localPromptMode ?? (model.settings?.hasSync == true ? nil : "minimal")
        return Button {
            if mode == "custom" {
                do {
                    if draft == nil { draft = try model.store.beginCustomPrompt() }
                    editingPrompt = true
                } catch {
                    model.message = "無法讀取整理指示，請再試一次。"
                }
            } else {
                model.store.selectPrompt(mode)
                draft = nil
            }
            model.refresh()
        } label: {
            AppRow(title: title, subtitle: subtitle, icon: selected == mode ? "checkmark.circle.fill" : "circle")
        }
    }

    var body: some View {
        AppPage(title: "轉錄與整理", back: back) {
            Label("金鑰", systemImage: "key").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                AppRow(title: "金鑰", subtitle: model.source?.title ?? "目前讀不到資料來源，暫時無法修改金鑰")
                ForEach(EnhancementProvider.allCases, id: \.self) { value in
                    AppRow(title: value.displayName, subtitle: (model.keyStatuses[value] ?? "尚未讀取") + (model.keyStatuses[value] == "已設定" ? "（已儲存，未驗證有效性）" : ""))
                }
                Picker("服務", selection: $provider) { ForEach(EnhancementProvider.allCases, id: \.self) { Text($0.displayName).tag($0) } }.padding(.horizontal, 16)
                    .disabled(model.source == nil)
                    .onChange(of: provider) { apiKey = "" } // 換服務就清掉輸入，免得把上一家的金鑰存到這一家
                SecureField("貼上金鑰", text: $apiKey).focused($editingKey).textInputAutocapitalization(.never).autocorrectionDisabled().padding(16)
                    .disabled(model.source == nil)
                if provider == .groq {
                    Link("到 Groq 申請金鑰 ↗", destination: AppStyle.groqKeysURL).frame(minHeight: 44)
                    Link("看圖文教學", destination: AppStyle.groqKeyTutorialURL).frame(minHeight: 44)
                }
                Button("儲存金鑰") { if model.saveKey(apiKey, provider: provider) { apiKey = "" } }.frame(minHeight: 44)
                    .disabled(model.source == nil || apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button { confirmsDelete = true } label: { AppRow(title: "刪除 \(provider.displayName) 金鑰", subtitle: model.source?.deleteHint ?? "", chevron: true, destructive: true) }
                    .disabled(model.source == nil)
            }
            if let settings = model.snapshot, settings.provider != .transcriptionOnly, model.keyStatuses[settings.provider] != "已設定" {
                Label("目前選了 \(settings.provider.displayName)，但沒有它的金鑰——AI 整理會先跳過", systemImage: "exclamationmark.circle")
                    .font(.system(size: 14)).padding(14).foregroundStyle(AppStyle.warning).background(AppStyle.warningBackground, in: RoundedRectangle(cornerRadius: 16))
            }
            if let settings = model.settings, let catalog = try? model.store.resources.get().catalog {
                Label("整理服務", systemImage: "sparkles").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
                AppPanel {
                    ForEach(EnhancementProvider.allCases, id: \.self) { service in
                        let hint = service.keyHint(in: model.keyStatuses)
                        let selected = settings.snapshot.provider == service
                        Button {
                            if hint != nil {
                                provider = service
                                editingKey = true
                            } else if let item = catalog.llm[service.rawValue]?.first(where: \.isDefault) {
                                model.store.localChoice = (service, selected ? settings.snapshot.model : item.id)
                                model.refresh()
                            }
                        } label: {
                            AppRow(title: service.displayName, subtitle: hint ?? "", icon: selected ? "checkmark.circle.fill" : "circle")
                                .opacity(hint == nil ? 1 : 0.5)
                        }
                    }
                    if settings.canFollow {
                        Button("跟電腦一致") { model.store.localChoice = nil; model.refresh() }.frame(minHeight: 44)
                    }
                }
                if let models = catalog.llm[settings.snapshot.provider.rawValue] {
                    AppPanel {
                        ForEach(models) { item in
                            Button {
                                model.store.localChoice = (settings.snapshot.provider, item.id)
                                model.refresh()
                            } label: {
                                AppRow(title: item.displayName, subtitle: item.id, icon: settings.snapshot.model == item.id ? "checkmark.circle.fill" : "circle")
                            }
                        }
                    }.disabled(settings.snapshot.provider.keyHint(in: model.keyStatuses) != nil)
                }
                if settings.snapshot.provider != .transcriptionOnly {
                    Label("整理方式", systemImage: "text.alignleft").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
                    AppPanel {
                        if settings.hasSync { promptRow(nil, "跟電腦一致", "使用電腦上的整理設定") }
                        promptRow("minimal", "精簡整理", "去贅字、修錯字、補標點，保留原本語氣與語序")
                        promptRow("active", "積極整理", "整理得更通順有條理，適合長段口述與草稿")
                        promptRow("custom", "自訂指示", "照你自己寫的系統指示整理")
                    }
                }
            }
            Label("說話的語言", systemImage: "globe").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                let hasSync = model.settings?.hasSync == true
                HStack {
                    Text("說話的語言")
                    Spacer()
                    Picker("說話的語言", selection: Binding(get: { model.store.localLanguage ?? (hasSync ? nil : "auto") }, set: model.selectLanguage)) {
                        if hasSync { Text("跟電腦一致").tag(String?.none) }
                        ForEach(SpeechLanguage.allCases, id: \.self) { Text($0.title).tag(String?.some($0.rawValue)) }
                    }.pickerStyle(.menu).labelsHidden()
                }.padding(16)
            }
            Label("這支 iPhone", systemImage: "iphone").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                Toggle(isOn: $forcesTraditionalChinese) {
                    AppRow(title: "固定輸出繁體中文", subtitle: "轉出的中文一律用繁體（台灣用字），沒有電腦也能用。說日文時，部分漢字也會被轉成繁體。")
                }.padding(.trailing, 16).tint(AppStyle.ink)
            }
            Label("生效設定", systemImage: "slider.horizontal.3").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                if let settings = model.snapshot {
                    AppRow(title: "轉文字模型", subtitle: "Groq · \(settings.whisperModel)")
                    if settings.provider != .transcriptionOnly {
                        AppRow(title: "AI 整理", subtitle: "\(settings.provider.displayName) · \(settings.model)")
                    } else { AppRow(title: "AI 整理", subtitle: "只轉錄") }
                    AppRow(title: model.settings?.hasSync == true || (model.store.localLanguage ?? "auto") != "auto" ? "輸出語言" : "提示詞語系", subtitle: settings.transcriptLocale + (forcesTraditionalChinese ? "（漢字字形採用 iPhone 設定：繁體）" : ""))
                    AppRow(title: "短文字門檻", subtitle: "未滿 \(settings.threshold) 字不整理")
                    if model.settings?.hasSync == true { AppRow(title: "同步更新", subtitle: KeyboardOnboarding.localTime(settings.updatedAt)) }
                    if !model.syncError.isEmpty { AppRow(title: "讀取問題", subtitle: model.syncError) }
                } else { AppRow(title: model.source?.title ?? "同步設定", subtitle: model.syncError.isEmpty ? "還沒收到設定" : model.syncError) }
            }
        }
        .sheet(isPresented: $editingPrompt, onDismiss: {
            // 等編輯頁收完才清草稿與顯示提示：收起途中文字框還在讀草稿，提示也出不來
            if dropsDraft { draft = nil }
            if savedPrompt { model.message = "已儲存自訂整理指示" }
            dropsDraft = false
            savedPrompt = false
        }) {
            if let text = Binding($draft) {
                VStack(spacing: 16) {
                    Text("自訂指示").font(AppStyle.title(24))
                    TextEditor(text: text).scrollContentBackground(.hidden)
                        .padding(10).background(AppStyle.field, in: RoundedRectangle(cornerRadius: 16))
                    if text.wrappedValue.unicodeScalars.count > 20_000 {
                        Text("自訂指示超過 20,000 字元，請縮短後再儲存。").foregroundStyle(AppStyle.warning)
                    }
                    Button("儲存自訂指示") {
                        model.store.saveCustomPrompt(text.wrappedValue)
                        savedPrompt = true
                        dropsDraft = true
                        editingPrompt = false
                        model.refresh()
                    }.frame(minHeight: 44).disabled(!model.store.canSavePrompt(text.wrappedValue))
                    Button("取消") {
                        dropsDraft = true
                        editingPrompt = false
                    }.frame(minHeight: 44).foregroundStyle(AppStyle.secondary)
                }.padding(20).foregroundStyle(AppStyle.ink).background(AppStyle.background)
            }
        }
        .confirmationDialog("刪除 \(provider.displayName) 金鑰？\(model.source?.deleteHint ?? "")", isPresented: $confirmsDelete, titleVisibility: .visible) {
            Button("刪除金鑰", role: .destructive) { model.deleteKey(provider) }
                .disabled(model.source == nil)
        }
        .onAppear {
            // 金鑰欄先選正在用的整理服務；Groq 金鑰還沒設時先選 Groq，轉錄要用到它
            guard !pickedKeyProvider else { return }
            model.refresh()
            guard model.snapshot != nil else { return }
            pickedKeyProvider = true
            if model.keyStatuses[.groq] == "已設定", let current = model.snapshot?.provider, current != .transcriptionOnly { provider = current }
        }
    }
}

struct KeyboardSettingsView: View {
    @ObservedObject var model: AppModel
    @AppStorage("keyboardAddedByUser") private var keyboardAdded = false
    @AppStorage("hapticFeedback", store: UserDefaults(suiteName: RecordPreferences.group)) private var hapticFeedback = true
    @State private var testText = ""
    var body: some View {
        AppPage(title: "鍵盤") {
            AppPanel {
                Button(action: model.openSettings) { AppRow(title: "加入狀態", subtitle: keyboardAdded ? "已由你確認加入（非系統即時偵測）" : "還沒加入", chevron: true) }
                Button("我加好了") { keyboardAdded = true }.frame(minHeight: 44)
                Divider()
                Button(action: model.openSettings) { AppRow(title: "允許完整取用", subtitle: model.fullAccessStatus + "；上次確認不代表目前仍開啟", chevron: true) }
                Divider()
                Button(action: model.requestMicrophone) { AppRow(title: "麥克風", subtitle: model.microphoneStatus, chevron: true) }
                Divider()
                Toggle(isOn: $hapticFeedback) { AppRow(title: "觸覺回饋", subtitle: "按鍵時輕輕震一下") }.padding(.trailing, 16).tint(AppStyle.ink)
            }
            Text("第一次：設定 › 一般 › 鍵盤 › 鍵盤 › 新增鍵盤 › SayIt。之後：\(KeyboardPresentation.appSettingsPath("鍵盤 › 允許完整取用"))。").font(.system(size: 14)).foregroundStyle(AppStyle.secondary)
            Text("不開完整取用也能用打字鍵。切換到 SayIt 鍵盤可更新上次確認時間。").font(.system(size: 14)).foregroundStyle(AppStyle.secondary)
            TextEditor(text: $testText).frame(height: 180).scrollContentBackground(.hidden).padding(12)
                .background(AppStyle.field, in: RoundedRectangle(cornerRadius: 16)).accessibilityLabel("鍵盤測試輸入框")
        }.onReceive(NotificationCenter.default.publisher(for: UIApplication.keyboardDidShowNotification)) { _ in model.refresh() }
    }
}

struct PrivacySettingsView: View {
    @ObservedObject var model: AppModel
    @State private var confirmsDelete = false
    @State private var withdrawEnhancement = false
    @State private var confirmsWithdrawal = false
    var body: some View {
        AppPage(title: "隱私") {
            Label("傳送同意", systemImage: "checkmark.shield").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                AppRow(title: "資料來源", subtitle: model.source.map { "可使用 iCloud（Mac）或掃碼（電腦）。目前使用\($0.title)。" } ?? model.syncError)
                AppRow(title: "錄音 → Groq 轉文字", subtitle: "Groq 會收到錄音與 Whisper 提示詞（詞庫正確寫法）。按「停止」或錄滿 10 分鐘時傳送。離開鍵盤會保留錄音，回來可重送；取消會丟棄。")
                consentRow(agreed: model.consent, enhancement: false)
                Divider()
                if let settings = model.snapshot, settings.provider != .transcriptionOnly {
                    AppRow(title: "文字 → AI 整理", subtitle: "\(settings.provider.displayName) · \(settings.model)，會收到\(model.enhancementConsent && !model.editConsent ? "逐字稿與整理指示（含自訂指示）" : "逐字稿、整理指示（含自訂指示），以及你選來修改的文字")。")
                    consentRow(agreed: model.enhancementConsent, enhancement: true)
                } else {
                    NavigationLink { TranscriptionSettingsView(model: model, back: "隱私") } label: {
                        AppRow(title: "文字 → AI 整理", subtitle: "目前不會傳送文字給 AI 整理。點此查看設定同步狀態，取得整理服務設定後就能同意傳送文字。", chevron: true)
                    }
                }
                if !model.enhancementConsent && model.hasAnyEnhancementConsent {
                    Button("撤回所有整理同意") { withdrawEnhancement = true; confirmsWithdrawal = true }
                        .font(.system(size: 14, weight: .semibold)).frame(minHeight: 44).padding(.horizontal, 16)
                }
                Text("第一次用到某個整理服務時會先詢問，首次用掃碼資料時，舊版同意需重新確認。撤回會清除所有整理服務的同意。已送出的錄音與文字無法收回。未完成的錄音會保存在手機，成功交付文字或按「放棄」後才刪除。")
                    .font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary).padding(16)
            }
            Label("本機保存", systemImage: "lock").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary)
            AppPanel {
                Toggle(isOn: Binding(get: { model.savesRecords }, set: model.setSaving)) {
                    AppRow(title: "保存記錄", subtitle: "記錄存在這支手機，SayIt 不上傳、不同步")
                }.padding(.trailing, 16).tint(AppStyle.ink)
                Divider()
                Picker("保留期間", selection: Binding(get: { model.retention }, set: model.setRetention)) {
                    ForEach(RecordRetention.allCases, id: \.self) { Text($0.title).tag($0) }
                }.padding(16)
                Divider()
                Button { confirmsDelete = true } label: { AppRow(title: "刪除全部記錄", subtitle: "包含這支手機的待重送錄音，無法復原", chevron: true, destructive: true) }
            }
            Text("已標記不納入 iCloud 備份。沒打開時不保證準時刪除；使用鍵盤或開啟 App 時清理。關閉保存不會刪除既有記錄。").font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary)
            AppPanel { Link(destination: AppStyle.privacyURL) { AppRow(title: "隱私政策", icon: "arrow.up.right", chevron: true) } }
        }
        .onAppear { model.refresh() } // 鍵盤剛在主 App 內寫入同意時，進頁就重讀
        .confirmationDialog("刪除全部記錄？包含待重送錄音，無法復原。", isPresented: $confirmsDelete, titleVisibility: .visible) {
            Button("刪除全部記錄", role: .destructive, action: model.deleteAll)
        }
        .confirmationDialog("撤回同意？已送出的錄音與文字無法收回。", isPresented: $confirmsWithdrawal, titleVisibility: .visible) {
            Button("撤回", role: .destructive) { model.setConsent(false, enhancement: withdrawEnhancement) }
        }
    }
    private func consentRow(agreed: Bool, enhancement: Bool) -> some View {
        HStack {
            Label(agreed ? "已同意" : enhancement ? "未同意：只轉文字不整理" : "未同意／已撤回", systemImage: agreed ? "checkmark.circle" : "exclamationmark.circle")
                .font(.system(size: 14.5, weight: .semibold)).foregroundStyle(agreed ? AppStyle.good : AppStyle.warning)
            Spacer(minLength: 0)
            Button(agreed ? "撤回" : "重新同意") {
                if agreed { withdrawEnhancement = enhancement; confirmsWithdrawal = true }
                else { model.setConsent(true, enhancement: enhancement) }
            }.font(.system(size: 14, weight: .semibold)).frame(minHeight: 44)
        }.padding(.horizontal, 16)
    }
}

struct GeneralSettingsView: View {
    @AppStorage("appearance") private var appearance = "系統"
    var body: some View {
        AppPage(title: "一般") {
            AppPanel {
                HStack {
                    Text("外觀").font(.system(size: 16.5, weight: .semibold))
                    Spacer()
                    Picker("外觀", selection: $appearance) { ForEach(["系統", "淺色", "深色"], id: \.self) { Text($0).tag($0) } }.labelsHidden()
                }.padding(.horizontal, 16).frame(minHeight: 56)
            }
        }
    }
}

struct AboutView: View {
    @ObservedObject var model: AppModel
    var body: some View {
        AppPage(title: "關於") {
            AppPanel {
                AppRow(title: "版本", subtitle: "\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0")（\(Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "1")）")
                Link(destination: URL(string: "https://github.com/chenjackle45/SayIt")!) { AppRow(title: "說明", icon: "arrow.up.right", chevron: true) }
                NavigationLink { ReportView(fullAccessConfirmedAt: model.fullAccessConfirmedAt) } label: { AppRow(title: "回報問題", icon: "envelope", chevron: true) }
            }
        }
    }
}
