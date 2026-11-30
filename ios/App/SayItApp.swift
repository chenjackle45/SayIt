import SwiftUI
import AVFAudio

@main
struct SayItApp: App {
    var body: some Scene {
        WindowGroup {
            #if SAYIT_EXPERIMENT
            switch KeyboardPreviewOptions.launch(arguments: ProcessInfo.processInfo.arguments) {
            case .normal: MainAppView()
            case .preview(let options): KeyboardPreviewGallery(options: options)
            case .invalid(let message):
                ContentUnavailableView("預覽參數錯誤", systemImage: "exclamationmark.triangle", description: Text(message))
            }
            #else
            MainAppView()
            #endif
        }
    }
}

private struct MainAppView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var microphonePermission = AVAudioApplication.shared.recordPermission
    @AppStorage("keyboardAddedByUser") private var hasConfirmedKeyboardAdded = false
    @State private var fullAccessStatus = "尚未確認"
    @State private var testText = ""
    @State private var apiKey = ""
    @State private var keyStatus = ""
    @State private var consentStatus = ""
    @State private var keychainMessage = ""
    @State private var probeStatus = "尚未讀取"
    private let keychain = SharedKeychain()

    var body: some View {
            Form {
                #if SAYIT_EXPERIMENT
                Section("同步探針（實驗）") {
                    Button("讀取同步探針") {
                        probeStatus = SyncProbe.read(group: Bundle.main.object(forInfoDictionaryKey: "SayItKeychainAccessGroup") as! String)
                    }
                    Text(probeStatus).font(.footnote)
                }
                #endif
                Section("加入 SayIt 鍵盤") {
                    Text("① 加入鍵盤")
                    // 公開 API 只能開到本 App 的設定頁；有鍵盤 extension 時該頁會出現「鍵盤」入口。
                    Button("前往設定加入鍵盤") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    Text("第一次請從「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」加入 SayIt；之後可從上面按鈕到「設定 → SayIt → 鍵盤」開關「允許完整取用」。本機按鍵不需要完整取用，錄音與傳送 Groq 才需要。")
                    Button(hasConfirmedKeyboardAdded ? "已確認：我加好了" : "我加好了") {
                        hasConfirmedKeyboardAdded = true
                    }
                    Text("由你確認已加入，不代表系統即時偵測。")
                        .font(.footnote)
                    Text("② 開啟完整取用")
                    Text(fullAccessStatus)
                    Text("在下方試用輸入框切換到 SayIt 鍵盤後，可查看上次確認時間。這是歷史紀錄，不代表目前仍開啟；尚未確認也能試用本機按鍵。")
                        .font(.footnote)
                    Text("③ 允許麥克風")
                    Text("目前狀態：\(microphoneStatus)")
                    Button("允許麥克風") {
                        AVAudioApplication.requestRecordPermission { _ in
                            DispatchQueue.main.async {
                                microphonePermission = AVAudioApplication.shared.recordPermission
                            }
                        }
                    }
                }
                Section("Groq 金鑰（iCloud 鑰匙圈同步）") {
                    Text("金鑰：\(keyStatus)")
                    SecureField("輸入 Groq API Key", text: $apiKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                    Button("儲存金鑰") {
                        do {
                            try keychain.write(apiKey.trimmingCharacters(in: .whitespacesAndNewlines), for: .apiKey)
                            apiKey = ""
                            keychainMessage = "金鑰已儲存"
                            refreshKeychain()
                        } catch { keychainMessage = error.localizedDescription }
                    }
                    .disabled(apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Button("刪除金鑰", role: .destructive) {
                        do {
                            try keychain.delete(.apiKey)
                            apiKey = ""
                            keychainMessage = "金鑰已刪除"
                            refreshKeychain()
                        } catch { keychainMessage = error.localizedDescription }
                    }
                    Text("刪除會透過 iCloud 鑰匙圈連 Mac 上的金鑰一起刪")
                        .font(.footnote)
                    Text("先寫入非秘密哨兵，在鍵盤確認完整存取開啟時讀回一致；關閉時記錄 OSStatus。通過後再存真金鑰。")
                    Button("寫入哨兵") {
                        do {
                            try keychain.write(SharedKeychain.sentinelValue, for: .sentinel)
                            keychainMessage = "哨兵已寫入（OSStatus=0）"
                        } catch { keychainMessage = error.localizedDescription }
                    }
                    Text(keychainMessage)
                }
                Section("Groq 傳送同意") {
                    Text("同意狀態：\(consentStatus)")
                    Text("首次錄音前會在鍵盤詢問第三方傳送同意；與麥克風授權、完整存取分開。")
                    Button("撤回同意", role: .destructive) {
                        do {
                            try keychain.delete(.consent)
                            keychainMessage = "已撤回同意；已送出的請求無法撤回"
                            refreshKeychain()
                        } catch { keychainMessage = error.localizedDescription }
                    }
                }
                Section("試用鍵盤") {
                    TextEditor(text: $testText)
                        .frame(minHeight: 180)
                        .accessibilityLabel("鍵盤測試輸入框")
                }
                Section("設定與隱私") {
                    Link("隱私政策", destination: URL(string: "https://github.com/chenjackle45/SayIt/blob/main/PRIVACY.md")!)
                    Text("錄音會送到 Groq 轉文字；本 App 不在手機上保存音訊。只有按「停止」才傳送；取消、離開鍵盤或達到 30 秒上限均不送出。")
                }
            }
            .onAppear { refreshKeychain() }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.keyboardDidShowNotification)) { _ in
                refreshKeychain()
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    microphonePermission = AVAudioApplication.shared.recordPermission
                    refreshKeychain()
                }
            }
    }

    private func refreshKeychain() {
        #if SAYIT_EXPERIMENT
        probeStatus = SyncProbe.read(group: Bundle.main.object(forInfoDictionaryKey: "SayItKeychainAccessGroup") as! String)
        #endif
        fullAccessStatus = KeyboardOnboarding.fullAccessMessage(Result { try keychain.read(.fullAccessLastConfirmed) })
        do { keyStatus = try keychain.read(.apiKey) == nil ? "未設定" : "已設定" }
        catch { keyStatus = error.localizedDescription }
        do { consentStatus = try keychain.read(.consent) == "agreed" ? "已同意" : "未同意／已撤回" }
        catch { consentStatus = error.localizedDescription }
    }

    private var microphoneStatus: String {
        switch microphonePermission {
        case .undetermined: return "未授權"
        case .granted: return "已允許"
        case .denied: return "已拒絕，請至設定 → SayIt 開啟麥克風"
        @unknown default: return "未知"
        }
    }
}
