import Foundation

/// 只查模型清單，不送錄音或文字；429 儲存後仍未驗證有效性。
enum GroqKeyValidation {
    enum Result: Equatable {
        case verifiedSaved
        case savedUnverified
        case failed(String)
    }
    static let rateLimitedMessage = "金鑰已儲存。Groq 目前限制請求，請稍後再試。"

    enum Check: Equatable {
        case verified, rateLimited
        case failed(String)
    }

    @MainActor static func save(_ key: String, write: (String) throws -> Void,
                     send: (URLRequest) async throws -> (Data, Int) = TextEnhancement.send) async -> Result {
        let value = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let check = await validate(value, send: send)
        if case .failed(let reason) = check { return .failed(reason) }
        do {
            try write(value)
            return check == .rateLimited ? .savedUnverified : .verifiedSaved
        } catch { return .failed(error.localizedDescription) }
    }

    static func validate(_ value: String,
                         send: (URLRequest) async throws -> (Data, Int) = TextEnhancement.send) async -> Check {
        var request = URLRequest(url: URL(string: "https://api.groq.com/openai/v1/models")!)
        request.timeoutInterval = 15
        request.setValue("Bearer \(value)", forHTTPHeaderField: "Authorization")
        do {
            let (_, status) = try await send(request)
            if status == 401 { return .failed("Groq 說這把金鑰不能用。請確認貼的是 gsk_ 開頭的完整一串，或在 Groq 重建一把。") }
            guard (200..<300).contains(status) || status == 429 else { return .failed("金鑰尚未驗證（HTTP \(status)），請稍後重試") }
            return status == 429 ? .rateLimited : .verified
        } catch is URLError {
            return .failed("連不上 Groq，請檢查網路後再試。")
        } catch { return .failed(error.localizedDescription) }
    }
}
