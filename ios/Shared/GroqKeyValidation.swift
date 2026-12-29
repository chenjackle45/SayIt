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
                     send: (URLRequest) async throws -> (Data, Int) = { try await GroqKeyValidation.send($0) }) async -> Result {
        let value = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let check = await validate(value, send: send)
        if case .failed(let reason) = check { return .failed(reason) }
        do {
            try write(value)
            return check == .rateLimited ? .savedUnverified : .verifiedSaved
        } catch { return .failed(error.localizedDescription) }
    }

    static func validate(_ value: String,
                         send: (URLRequest) async throws -> (Data, Int) = { try await GroqKeyValidation.send($0) }) async -> Check {
        var request = URLRequest(url: URL(string: "https://api.groq.com/openai/v1/models")!)
        request.timeoutInterval = 15
        request.setValue("Bearer \(value)", forHTTPHeaderField: "Authorization")
        do {
            let (body, status) = try await LastError.track("檢查 Groq 金鑰") { try await send(request) }
            if status == 401 { return .failed("Groq 說這把金鑰不能用。請確認貼的是 gsk_ 開頭的完整一串，或在 Groq 重建一把。") }
            if status == 403 { return .failed(blockedMessage(body)) }
            guard (200..<300).contains(status) || status == 429 else { return .failed("金鑰尚未驗證（HTTP \(status)），請稍後重試") }
            return status == 429 ? .rateLimited : .verified
        } catch is URLError {
            return .failed("連不上 Groq，請檢查網路後再試。")
        } catch { return .failed(error.localizedDescription) }
    }

    /// 403 是連線被拒絕，不代表金鑰壞掉；Groq 有寫原因就附上，最多 200 個字。
    private static func blockedMessage(_ body: Data) -> String {
        struct Reply: Decodable { struct Detail: Decodable { let message: String }; let error: Detail }
        let message = "Groq 拒絕了這次連線（HTTP 403）。金鑰本身可能沒問題，請關掉 VPN 或換一個網路再試。"
        let detail = (try? JSONDecoder().decode(Reply.self, from: body))?.error.message.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if detail.isEmpty { return message }
        return message + "\nGroq 的說明：" + (detail.count > 200 ? detail.prefix(200) + "…" : detail)
    }

    /// 先收狀態碼再讀內容：已經回 403 時，讀內容途中斷線仍要回報 403，不能變成「連不上」。
    static func send(_ request: URLRequest, configuration: URLSessionConfiguration? = nil) async throws -> (Data, Int) {
        let session = URLSession(configuration: configuration ?? TextEnhancement.networkConfiguration(for: request))
        defer { session.invalidateAndCancel() }
        let (bytes, response) = try await session.bytes(for: request)
        guard let status = (response as? HTTPURLResponse)?.statusCode else { throw GroqTranscription.Failure(message: "未取得服務回應") }
        var body = Data()
        do { for try await byte in bytes { body.append(byte) } }
        catch where status == 403 {}
        return (body, status)
    }
}
