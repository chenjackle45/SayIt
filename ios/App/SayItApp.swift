import SwiftUI

@main
struct SayItApp: App {
    @State private var testText = ""

    var body: some Scene {
        WindowGroup {
            Form {
                Section("加入 SayIt 鍵盤") {
                    Text("前往「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」，選擇 SayIt。")
                    Text("回到下方輸入框，使用地球鍵切換至 SayIt；不需開啟完整存取。")
                }
                Section("測試鍵盤") {
                    TextEditor(text: $testText)
                        .frame(minHeight: 180)
                        .accessibilityLabel("鍵盤測試輸入框")
                }
                Section {
                    Text("這是試作骨架，麥克風／金鑰／Groq 尚未接。")
                }
            }
        }
    }
}
