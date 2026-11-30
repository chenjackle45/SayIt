import Foundation
import Darwin

@main struct BundleProbe {
    static func main() async {
        do {
            struct Vector: Decodable { let input: String; let expected: String }
            guard Bundle.main.bundleIdentifier == "tw.jackle.sayit.thirdcut.opencc-probe",
                  let fixture = Bundle.main.url(forResource: "opencc-golden", withExtension: "json") else {
                throw GroqTranscription.Failure(message: "無法辨識探針 bundle")
            }
            let vectors = try JSONDecoder().decode([Vector].self, from: Data(contentsOf: fixture))
            // 真正 process 預設 converter：非繁中不載入，繁中門檻／拒絕退路也先轉原文。
            for (locale, threshold) in [("en", 99), ("zh-TW", 99), ("yue", 0)] {
                let snapshot = IosSnapshot(version: 1, whisperPrompt: "", whisperModel: "whisper-large-v3", language: nil,
                    transcriptLocale: locale, provider: .groq, model: "llama", systemPrompt: "整理",
                    wrapTranscript: true, threshold: threshold, updatedAt: "fixture")
                let result = await TextEnhancement.process(raw: "里面的头发", snapshot: .success(snapshot),
                    read: { _ in "declined:groq" }, isCurrent: { true }, hasFullAccess: { true },
                    send: { _ in throw GroqTranscription.Failure(message: "探針不得送出請求") })
                let stats = TraditionalChineseConverter.shared.statistics
                let expected = locale == "en" ? "里面的头发" : "裡面的頭髮"
                guard result.text == expected,
                      result.reason == (threshold == 99 ? "字數未達門檻" : "已選擇只轉文字"),
                      stats.loads == (locale == "en" ? 0 : 1),
                      locale == "en" || stats.convertedOnMainThread == false else {
                    throw GroqTranscription.Failure(message: "預設轉換必須延後載入一次並在背景執行：\(result.reason ?? "無退路原因")")
                }
            }
            print("process 預設轉換：背景／延後載入一次／非繁中／門檻與拒絕原文退路 PASS")
            for input in ["里面的头发", "面条", "台湾周末发表回复"] {
                let expected = vectors.first { $0.input == input }!.expected
                let actual = try await Task.detached { try TraditionalChineseConverter.shared.convert(input) }.value
                guard actual == expected else { throw GroqTranscription.Failure(message: "轉換不一致") }
                print("\(input) → \(actual)")
            }
            print("Bundle.main 預設資源路徑：PASS（\(Bundle.main.bundleIdentifier!)）")
        } catch {
            FileHandle.standardError.write(Data("探針失敗：\(error.localizedDescription)\n".utf8))
            exit(1)
        }
    }
}
