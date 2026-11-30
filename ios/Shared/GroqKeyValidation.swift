import Foundation

/// 樣張的金鑰 401 狀態：只查模型清單，不送錄音或文字、不產生轉錄。
enum GroqKeyValidation {
    static func save(_ key: String, write: (String) throws -> Void,
                     send: (URLRequest) async throws -> (Data, Int) = TextEnhancement.send) async throws {
        let value = key.trimmingCharacters(in: .whitespacesAndNewlines)
        var request = URLRequest(url: URL(string: "https://api.groq.com/openai/v1/models")!)
        request.timeoutInterval = 15
        request.setValue("Bearer \(value)", forHTTPHeaderField: "Authorization")
        let (_, status) = try await send(request)
        if status == 401 { throw GroqTranscription.Failure(message: "這把金鑰無效（Groq 回 401），請再檢查一次") }
        guard (200..<300).contains(status) else { throw GroqTranscription.Failure(message: "金鑰尚未驗證（HTTP \(status)），請稍後重試") }
        try write(value)
    }
}
