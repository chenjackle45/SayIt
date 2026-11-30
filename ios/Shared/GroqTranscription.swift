import Foundation

/// 只在記憶體組裝；PCM 為 mono Int16 little-endian。
enum GroqTranscription {
    static func makeWAV(pcm: Data, sampleRate: UInt32) -> Data {
        var wav = Data()
        func append<T: FixedWidthInteger>(_ value: T) {
            var littleEndian = value.littleEndian
            withUnsafeBytes(of: &littleEndian) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: "RIFF".utf8)
        append(UInt32(36 + pcm.count))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16))
        append(UInt16(1))
        append(UInt16(1))
        append(sampleRate)
        append(sampleRate * 2)
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        append(UInt32(pcm.count))
        wav.append(pcm)
        return wav
    }

    static func makeMultipart(wav: Data, boundary: String, snapshot: IosSnapshot? = nil) -> Data {
        var body = Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n\(snapshot?.whisperModel ?? "whisper-large-v3")\r\n".utf8)
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n".utf8)
        if let prompt = snapshot?.whisperPrompt, !prompt.isEmpty {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"prompt\"\r\n\r\n\(prompt)\r\n".utf8)
        }
        if let language = snapshot?.language, language != "auto" {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\n\(language)\r\n".utf8)
        }
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n".utf8)
        body.append(wav)
        body.append(contentsOf: "\r\n--\(boundary)--\r\n".utf8)
        return body
    }

    static func makeRequest(wav: Data, key: String, boundary: String = UUID().uuidString, snapshot: IosSnapshot? = nil) -> URLRequest {
        var request = URLRequest(url: URL(string: "https://api.groq.com/openai/v1/audio/transcriptions")!)
        request.httpMethod = "POST"
        request.timeoutInterval = 30
        request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.httpBody = makeMultipart(wav: wav, boundary: boundary, snapshot: snapshot)
        return request
    }

    struct Failure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    static func readResponse(data: Data, status: Int) throws -> String {
        switch status {
        case 200..<300: break
        case 401: throw Failure(message: "金鑰無效（401），請在主 App 重新設定")
        case 429: throw Failure(message: "Groq 請求過多或額度已用完（429），請稍後再試")
        case 500...599: throw Failure(message: "Groq 服務暫時異常（\(status)），請稍後再試")
        default: throw Failure(message: "Groq 請求失敗（HTTP \(status)）")
        }
        struct Response: Decodable { let text: String }
        guard let response = try? JSONDecoder().decode(Response.self, from: data) else {
            throw Failure(message: "Groq 回應格式錯誤，未取得文字")
        }
        guard !response.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw Failure(message: "未辨識到文字，請重新錄音")
        }
        return response.text
    }

    static func networkMessage(_ error: Error) -> String {
        switch (error as NSError).code {
        case NSURLErrorNotConnectedToInternet: return "目前離線，請連上網路後重新錄音"
        case NSURLErrorTimedOut: return "Groq 轉文字逾時（30 秒），請重新錄音"
        default: return "網路連線失敗，請檢查連線後重新錄音"
        }
    }
}
