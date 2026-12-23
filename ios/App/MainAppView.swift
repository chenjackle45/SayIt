import SwiftUI

struct MainAppView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var model = AppModel()
    @AppStorage("appOnboardingCompleted") private var onboardingCompleted = false
    @AppStorage("appearance") private var appearance = "系統"
    @State private var homeID = UUID()
    @State private var selection = 0

    var body: some View {
        NavigationStack {
            Group {
                if onboardingCompleted { main }
                else { OnboardingView(model: model) { onboardingCompleted = true; model.refresh() } }
            }
            .toolbar(.hidden, for: .navigationBar)
            .background(AppStyle.background)
        }
        .id(homeID)
        .onOpenURL { url in
            guard onboardingCompleted, url.absoluteString == "sayit://open" else { return }
            selection = 0
            // 以目的頁閉包建立的 NavigationLink 沒有綁定路徑，重建堆疊才能清掉所有層級。
            homeID = UUID()
        }
        .tint(AppStyle.ink)
        .preferredColorScheme(appearance == "淺色" ? .light : appearance == "深色" ? .dark : nil)
        .onAppear { model.refresh() }
        .onChange(of: scenePhase) { _, phase in if phase == .active { model.refresh() } }
        .alert("SayIt", isPresented: Binding(get: { !model.message.isEmpty }, set: { if !$0 { model.message = "" } })) {
            Button("好") { model.message = "" }
        } message: { Text(model.message) }
    }

    private var main: some View {
        VStack(spacing: 16) {
            VStack(spacing: 10) {
                HStack(spacing: 10) {
                    AppSeal()
                    Text(selection == 0 ? "記錄" : "詞庫").font(AppStyle.title())
                    Spacer()
                    NavigationLink { SettingsView(model: model, back: selection == 0 ? "記錄" : "詞庫") } label: {
                        Image(systemName: "gearshape").font(.system(size: 22)).frame(width: 44, height: 44)
                            .background(AppStyle.card, in: Circle()).overlay(Circle().stroke(AppStyle.line))
                    }.accessibilityLabel("設定")
                }.frame(minHeight: 52)
                AppSegments(titles: ["記錄", "詞庫"], selection: $selection)
            }.padding(.horizontal, 20).padding(.top, 8)
            if selection == 0 { RecordsView(model: model) }
            else { DictionaryView(model: model) }
        }.foregroundStyle(AppStyle.ink).background(AppStyle.background)
    }
}

struct RecordsView: View {
    @ObservedObject var model: AppModel
    @AppStorage("keyboardAddedByUser") private var keyboardAdded = false
    @State private var showsCumulative = false

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                if let reminder = reminders.first {
                    NavigationLink { reminderDestination } label: {
                        HStack(spacing: 10) {
                            Image(systemName: "exclamationmark.circle").font(.system(size: 22))
                            VStack(alignment: .leading, spacing: 1) {
                                Text(reminder.1).font(.system(size: 14.5, weight: .semibold))
                                if reminders.count > 1 { Text("另有 \(reminders.count - 1) 項").font(.system(size: 13)) }
                            }
                            Spacer(minLength: 0)
                            Text("查看").font(.system(size: 14, weight: .semibold)).padding(12)
                        }.padding(12).foregroundStyle(AppStyle.warning)
                            .background(AppStyle.warningBackground, in: RoundedRectangle(cornerRadius: 16))
                    }
                }
                HStack(spacing: 6) {
                    Text("今天 \(model.statistics.todayCount) 句・\(model.statistics.todayCharacters) 字 · 本週 \(model.statistics.weekCharacters) 字 · 累計約省下 \(AppStyle.duration(model.statistics.savedMs))")
                        .font(.system(size: 14.5)).foregroundStyle(AppStyle.secondary)
                    Spacer(minLength: 0)
                    Button { showsCumulative.toggle() } label: { Image(systemName: "info.circle").frame(width: 44, height: 44) }
                        .accessibilityLabel(showsCumulative ? "收起累計" : "展開累計")
                }
                if showsCumulative {
                    AppPanel {
                        AppRow(title: "累計")
                        stat("總口述時間", AppStyle.duration(model.statistics.recordMs))
                        stat("口述字數", "\(model.statistics.characters) 字")
                        stat("節省時間", AppStyle.duration(model.statistics.savedMs))
                        stat("總使用次數", "\(model.statistics.count) 次")
                        stat("平均每次字數", "\(model.statistics.count == 0 ? 0 : model.statistics.characters / model.statistics.count) 字")
                        Text("依每分鐘打 40 字估算，扣掉說話時間").font(.system(size: 13)).foregroundStyle(AppStyle.secondary).padding(12)
                    }
                }
                if model.records.isEmpty && model.recordsError.isEmpty {
                    AppEmpty(icon: model.savesRecords && model.retention != .none ? "clock" : "lock",
                        title: model.savesRecords && model.retention != .none ? "還沒有記錄" : "本機保存已關閉",
                        subtitle: model.savesRecords && model.retention != .none ? "用 SayIt 說一句話，說完的文字會出現在這裡" : "新的口述不會留下記錄。")
                }
                ForEach(Array(model.records.enumerated()), id: \.element.id) { index, record in
                    if index == 0 || !Calendar.current.isDate(record.createdAt, inSameDayAs: model.records[index - 1].createdAt) {
                        Text(dayTitle(record.createdAt)).font(.system(size: 13.5, weight: .semibold)).foregroundStyle(AppStyle.secondary).padding(.top, 10)
                    }
                    NavigationLink { RecordDetailView(opened: record, model: model) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(record.createdAt, format: .dateTime.hour().minute()).font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary)
                                Spacer()
                                Text(record.isEdit == true ? "已修改" : record.wasEnhanced ? "已整理" : "原文").font(.system(size: 13, weight: .semibold))
                                    .padding(.horizontal, 9).padding(.vertical, 2)
                                    .foregroundStyle(record.wasEnhanced ? AppStyle.good : AppStyle.secondary)
                                    .background(record.wasEnhanced ? AppStyle.goodBackground : AppStyle.secondaryBackground, in: Capsule())
                            }
                            Text(record.finalText ?? record.rawText).font(.system(size: 15.5)).lineSpacing(3).lineLimit(2).multilineTextAlignment(.leading)
                        }.padding(.vertical, 12).padding(.horizontal, 14).frame(maxWidth: .infinity, alignment: .leading)
                            .background(AppStyle.card, in: RoundedRectangle(cornerRadius: 16))
                            .overlay(RoundedRectangle(cornerRadius: 16).stroke(AppStyle.line))
                    }
                }
                if !model.recordsError.isEmpty { Label(model.recordsError, systemImage: "exclamationmark.circle").font(.system(size: 14)).foregroundStyle(AppStyle.warning) }
                if model.hasMore { Button("載入更多", action: model.loadMore).frame(maxWidth: .infinity, minHeight: 44).disabled(model.isLoading) }
                NavigationLink { PrivacySettingsView(model: model) } label: {
                    Label("記錄存在這支手機 · \(model.savesRecords && model.retention != .none ? "保留\(model.retention.title)" : "目前沒有保存")", systemImage: "lock")
                        .font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary).frame(minHeight: 44)
                }
            }.padding(.horizontal, 20).padding(.bottom, 20)
        }.onAppear { model.reload() }.refreshable { model.refresh() }
    }

    private var reminders: [(String, String)] {
        var items: [(String, String)] = []
        if !keyboardAdded { items.append(("keyboard", "鍵盤還沒加入——到設定加入")) }
        if !model.hasFullAccessConfirmation { items.append(("keyboard", "完整取用尚未確認——切到 SayIt 鍵盤一次")) }
        if model.microphonePermission != .granted { items.append(("keyboard", "麥克風沒有允許——錄音用不了")) }
        if model.keyStatuses[.groq] != "已設定" { items.append(("key", "Groq 金鑰有問題——轉不了文字")) }
        if let provider = model.snapshot?.provider, provider != .transcriptionOnly, model.keyStatuses[provider] != "已設定" {
            items.append(("key", "未設定 \(provider.displayName) 金鑰，會先跳過整理"))
        }
        return items
    }
    @ViewBuilder private var reminderDestination: some View {
        if reminders.first?.0 == "keyboard" { KeyboardSettingsView(model: model) }
        else { TranscriptionSettingsView(model: model) }
    }
    private func stat(_ title: String, _ value: String) -> some View {
        VStack(spacing: 0) { Divider(); HStack { Text(title); Spacer(); Text(value).fontWeight(.semibold) }.font(.system(size: 15)).padding(.horizontal, 14).frame(minHeight: 36) }
    }
    private func dayTitle(_ date: Date) -> String {
        let label = Calendar.current.isDateInToday(date) ? "今天 · " : Calendar.current.isDateInYesterday(date) ? "昨天 · " : ""
        return label + date.formatted(.dateTime.month(.twoDigits).day(.twoDigits))
    }
}

struct RecordDetailView: View {
    let opened: LocalRecord
    @ObservedObject var model: AppModel
    private var record: LocalRecord { model.reprocessed[opened.id] ?? opened }
    @Environment(\.dismiss) private var dismiss
    @State private var version = 0
    @State private var confirmsDelete = false
    @State private var copied = false
    @State private var consentPrompt: SpeechRequest.Prompt?
    private var isReprocessing: Bool { model.reprocessing.contains(record.id) }
    private var text: String { version == 0 ? record.finalText ?? record.rawText : record.rawText }

    var body: some View {
        AppPage(title: "", back: "記錄") {
            Text(record.createdAt.formatted(date: .abbreviated, time: .shortened)).font(.system(size: 15)).foregroundStyle(AppStyle.secondary)
            if record.wasEnhanced { AppSegments(titles: record.isEdit == true ? ["修改後", "說的指令"] : ["整理後", "原文"], selection: $version) }
            else { Text("原文 · 沒有整理").font(.system(size: 13)).foregroundStyle(AppStyle.secondary) }
            Text(text).font(.system(size: 18)).lineSpacing(7).textSelection(.enabled)
                .frame(maxWidth: .infinity, minHeight: 140, alignment: .topLeading).padding(16)
                .background(AppStyle.card, in: RoundedRectangle(cornerRadius: 18))
            AppPrimaryButton(title: copied ? "已複製" : "複製") { UIPasteboard.general.string = text; copied = true }
            // 修改的記錄，原文是說的指令；拿去整理會把改好的字換成指令
            if record.isEdit != true {
                Button {
                    consentPrompt = model.reprocessPrompt()
                    if consentPrompt == nil { model.reprocess(record) }
                } label: {
                    HStack(spacing: 8) {
                        if isReprocessing { ProgressView() } else { Image(systemName: "sparkles") }
                        Text(isReprocessing ? "整理中…" : record.wasEnhanced ? "重新整理" : "整理這段文字")
                    }.font(.system(size: 17, weight: .semibold)).frame(maxWidth: .infinity).frame(height: 54)
                        .foregroundStyle(AppStyle.ink).background(AppStyle.card, in: RoundedRectangle(cornerRadius: 16))
                        .overlay(RoundedRectangle(cornerRadius: 16).stroke(AppStyle.line))
                }.disabled(isReprocessing)
            }
            if let reason = model.reprocessErrors[record.id] {
                Label("沒有整理：\(reason)", systemImage: "exclamationmark.circle").font(.system(size: 14)).foregroundStyle(AppStyle.warning)
            }
            Text("\(record.rawText.utf16.count) 字 · 錄音 \(AppStyle.duration(record.recordMs)) · 轉文字 \(AppStyle.duration(record.transcribeMs))\(record.enhanceMs.map { " · \(record.isEdit == true ? "修改" : "整理") \(AppStyle.duration($0))" } ?? "")")
                .font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary)
            Button("刪除這筆記錄", role: .destructive) { confirmsDelete = true }.frame(minHeight: 44).foregroundStyle(AppStyle.danger)
        }
        .onChange(of: version) { _, _ in copied = false }
        .onChange(of: record) { _, _ in version = 0; copied = false }
        .alert(consentPrompt?.title ?? "", isPresented: Binding(get: { consentPrompt != nil }, set: { if !$0 { consentPrompt = nil } }), presenting: consentPrompt) { prompt in
            Button("同意並整理") { model.reprocess(record, agreeing: prompt) }
            Button("不同意", role: .cancel) {}
        } message: { Text($0.body) }
        .confirmationDialog("刪除這筆記錄？無法復原。", isPresented: $confirmsDelete, titleVisibility: .visible) {
            Button("刪除", role: .destructive) { model.delete(record.id); dismiss() }
        }
    }
}

struct DictionaryView: View {
    @ObservedObject var model: AppModel
    @State private var word = ""
    @State private var query = ""
    @State private var filter = 0
    @State private var showsHidden = false
    @FocusState private var adding: Bool

    private func add() {
        guard model.addWord(word) else { return }
        word = ""
        adding = true
    }

    private func row(_ entry: VocabularyList.Row) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(entry.term).font(.system(size: 16, weight: .semibold))
                Text(entry.label).font(.system(size: 13)).foregroundStyle(AppStyle.secondary)
            }
            Spacer(minLength: 8)
            Button(entry.action) { model.perform(entry) }
                .font(.system(size: 14, weight: .semibold)).frame(minWidth: 44, minHeight: 44)
                .accessibilityLabel("\(entry.action)「\(entry.term)」")
        }.padding(.horizontal, 16).padding(.vertical, 4)
            .overlay(alignment: .bottom) { Divider().padding(.leading, 16) }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                if let phone = model.phoneVocabulary {
                    HStack {
                        TextField("加一個詞，例如人名或產品名", text: $word).focused($adding).submitLabel(.done).onSubmit(add)
                            .autocorrectionDisabled()
                        Button("加入", action: add).font(.system(size: 15, weight: .semibold)).frame(minWidth: 44, minHeight: 44)
                            .disabled(word.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }.padding(.horizontal, 12).background(AppStyle.card, in: RoundedRectangle(cornerRadius: 14))
                    Text("手機加的詞只存在這支 iPhone，不會傳回電腦。刪除 App 或換手機後不會保留。")
                        .font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary)
                    if model.dictionary != nil || !phone.terms.isEmpty {
                        HStack { Image(systemName: "magnifyingglass"); TextField("搜尋詞", text: $query) }
                            .padding(12).background(AppStyle.card, in: RoundedRectangle(cornerRadius: 14)).accessibilityLabel("搜尋詞庫")
                        if model.dictionary != nil { AppSegments(titles: ["全部", "這支手機", "從電腦"], selection: $filter) }
                        let list = VocabularyList(phone: phone, dictionary: model.dictionary, query: query,
                                                  filter: model.dictionary == nil ? .all : VocabularyList.Filter(rawValue: filter) ?? .all)
                        LazyVStack(spacing: 0) {
                            ForEach(list.sections, id: \.title) { section in
                                Text(section.title).font(.system(size: 13.5, weight: .semibold))
                                    .foregroundStyle(AppStyle.secondary).frame(maxWidth: .infinity, alignment: .leading).padding(14)
                                ForEach(section.rows) { row($0) }
                            }
                            if list.sections.isEmpty && list.hidden.isEmpty {
                                Text(query.isEmpty ? "還沒有詞" : "找不到符合的詞").padding(20)
                            }
                            if !list.hidden.isEmpty {
                                Button { showsHidden.toggle() } label: {
                                    HStack {
                                        Text("已隱藏 \(list.hidden.count) 個").font(.system(size: 14, weight: .semibold))
                                        Spacer()
                                        if query.isEmpty { Image(systemName: showsHidden ? "chevron.up" : "chevron.down") }
                                    }.foregroundStyle(AppStyle.secondary).padding(.horizontal, 16).frame(minHeight: 52)
                                }.disabled(!query.isEmpty)
                                if showsHidden || !query.isEmpty { ForEach(list.hidden) { row($0) } }
                            }
                            if let omitted = model.dictionary?.omittedCount, omitted > 0 {
                                Label("另有 \(omitted) 個詞未同步", systemImage: "laptopcomputer").font(.system(size: 13.5)).padding(16)
                            }
                        }.background(AppStyle.card, in: RoundedRectangle(cornerRadius: 20))
                    } else {
                        AppEmpty(icon: "book", title: "還沒有詞", subtitle: "把常聽錯的人名、產品名加進來，或從電腦同步詞庫。")
                    }
                    if let dictionary = model.dictionary {
                        Label("電腦的詞更新於 \(KeyboardOnboarding.localTime(dictionary.updatedAt))。\(model.source?.updateHint ?? "")在這裡隱藏，電腦那份不會變。", systemImage: "info.circle")
                            .font(.system(size: 13.5)).foregroundStyle(AppStyle.secondary)
                    }
                }
                if !model.syncError.isEmpty {
                    Label(model.syncError, systemImage: "exclamationmark.circle").font(.system(size: 14)).foregroundStyle(AppStyle.warning)
                }
            }.padding(.horizontal, 20).padding(.bottom, 20)
        }.scrollDismissesKeyboard(.interactively)
    }
}
