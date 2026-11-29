import SwiftUI
import AVFAudio

@main
struct SayItApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var microphonePermission = AVAudioApplication.shared.recordPermission
    @State private var testText = ""
    @State private var apiKey = ""
    @State private var keyStatus = ""
    @State private var consentStatus = ""
    @State private var keychainMessage = ""
    private let keychain = SharedKeychain()

    var body: some Scene {
        WindowGroup {
            Form {
                Section("加入 SayIt 鍵盤") {
                    // 公開 API 只能開到本 App 的設定頁；有鍵盤 extension 時該頁會出現「鍵盤」入口。
                    Button("前往設定加入鍵盤") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    Text("第一次請從「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」加入 SayIt；之後可從上面按鈕到「設定 → SayIt → 鍵盤」開關「允許完整取用」。本機按鍵不需要完整取用，錄音與傳送 Groq 才需要。")
                    Text("在本 App 按下「允許麥克風」，再到備忘錄切換至 SayIt 鍵盤，按「🎙 錄音」。")
                }
                Section("麥克風") {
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
                Section("測試鍵盤") {
                    TextEditor(text: $testText)
                        .frame(minHeight: 180)
                        .accessibilityLabel("鍵盤測試輸入框")
                }
                Section {
                    Text("錄音會送到 Groq 轉文字；本 App 不在手機上保存音訊。只有按「停止」才傳送；取消、離開鍵盤或達到 30 秒上限均不送出。")
                }
            }
            .onAppear { refreshKeychain() }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    microphonePermission = AVAudioApplication.shared.recordPermission
                    refreshKeychain()
                }
            }
        }
    }

    private func refreshKeychain() {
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
