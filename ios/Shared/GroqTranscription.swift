import Foundation

/// PCM 為 16 kHz mono Int16 little-endian；正式上傳分塊寫入 multipart 暫存檔。
enum GroqTranscription {
    static func makeWAV(pcm: Data, sampleRate: UInt32) -> Data {
        var wav = makeWAVHeader(pcmBytes: pcm.count, sampleRate: sampleRate)
        wav.append(pcm)
        return wav
    }

    static func makeWAVHeader(pcmBytes: Int, sampleRate: UInt32 = 16_000) -> Data {
        var wav = Data()
        func append<T: FixedWidthInteger>(_ value: T) {
            var littleEndian = value.littleEndian
            withUnsafeBytes(of: &littleEndian) { wav.append(contentsOf: $0) }
        }
        wav.append(contentsOf: "RIFF".utf8)
        append(UInt32(36 + pcmBytes))
        wav.append(contentsOf: "WAVEfmt ".utf8)
        append(UInt32(16))
        append(UInt16(1))
        append(UInt16(1))
        append(sampleRate)
        append(sampleRate * 2)
        append(UInt16(2))
        append(UInt16(16))
        wav.append(contentsOf: "data".utf8)
        append(UInt32(pcmBytes))
        return wav
    }

    static func makeMultipart(wav: Data, boundary: String, snapshot: IosSnapshot? = nil) -> Data {
        var body = multipartPrefix(boundary: boundary, snapshot: snapshot)
        body.append(wav)
        body.append(contentsOf: "\r\n--\(boundary)--\r\n".utf8)
        return body
    }

    private static func multipartPrefix(boundary: String, snapshot: IosSnapshot?) -> Data {
        var body = Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n\(snapshot?.whisperModel ?? "whisper-large-v3")\r\n".utf8)
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n".utf8)
        if let prompt = snapshot?.whisperPrompt, !prompt.isEmpty {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"prompt\"\r\n\r\n\(prompt)\r\n".utf8)
        }
        if let language = snapshot?.language, language != "auto" {
            body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\n\(language)\r\n".utf8)
        }
        body.append(contentsOf: "--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\nContent-Type: audio/wav\r\n\r\n".utf8)
        return body
    }

    static func makeRequest(key: String, boundary: String = UUID().uuidString) -> URLRequest {
        var request = URLRequest(url: URL(string: "https://api.groq.com/openai/v1/audio/transcriptions")!)
        request.httpMethod = "POST"
        request.timeoutInterval = 120
        request.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        return request
    }

    static func networkConfiguration() -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 120
        configuration.timeoutIntervalForResource = 120
        return configuration
    }

    static func makeUpload(pcmURL: URL, key: String, boundary: String = UUID().uuidString,
                           snapshot: IosSnapshot? = nil, sampleRanges: [Range<Int>]? = nil,
                           readChunk: (FileHandle, Int) throws -> Data = { try $0.read(upToCount: $1) ?? Data() }) throws -> (request: URLRequest, file: URL) {
        let attributes = try FileManager.default.attributesOfItem(atPath: pcmURL.path)
        let sampleCount = (attributes[.size] as! NSNumber).intValue / 2
        let ranges = (sampleRanges ?? [0..<sampleCount]).compactMap { range -> Range<Int>? in
            let lower = min(sampleCount, max(0, range.lowerBound))
            let upper = min(sampleCount, max(0, range.upperBound))
            return lower < upper ? lower..<upper : nil
        }
        let pcmBytes = ranges.reduce(0) { $0 + $1.count * 2 } + max(0, ranges.count - 1) * 9_600
        guard pcmBytes + 44 <= 25_000_000 else { throw Failure(message: "錄音超過 25 MB，未送出") }
        let file = pcmURL.deletingPathExtension().appendingPathExtension("\(boundary).multipart")
        let files = try FileManager.default.contentsOfDirectory(at: pcmURL.deletingLastPathComponent(), includingPropertiesForKeys: nil)
        for old in files where old.pathExtension == "multipart"
            && old.lastPathComponent.hasPrefix(pcmURL.deletingPathExtension().lastPathComponent + ".") {
            try FileManager.default.removeItem(at: old)
        }
        try Data().write(to: file, options: .completeFileProtectionUnlessOpen)
        let input = try FileHandle(forReadingFrom: pcmURL)
        defer { try? input.close() }
        let output = try FileHandle(forWritingTo: file)
        defer { try? output.close() }
        try output.write(contentsOf: multipartPrefix(boundary: boundary, snapshot: snapshot))
        try output.write(contentsOf: makeWAVHeader(pcmBytes: pcmBytes))
        for (index, range) in ranges.enumerated() {
            if index > 0 { try output.write(contentsOf: Data(repeating: 0, count: 9_600)) }
            try input.seek(toOffset: UInt64(range.lowerBound * 2))
            var remaining = range.count * 2
            while remaining > 0 {
                try autoreleasepool {
                    let chunk = try readChunk(input, min(65_536, remaining))
                    guard !chunk.isEmpty else { throw Failure(message: "錄音檔提前結束，未送出") }
                    try output.write(contentsOf: chunk)
                    remaining -= chunk.count
                }
            }
        }
        try output.write(contentsOf: Data("\r\n--\(boundary)--\r\n".utf8))
        return (makeRequest(key: key, boundary: boundary), file)
    }

    struct Failure: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    /// 429 的說明，三端同一句。Groq 沒給可用的等待秒數就不寫時間；時間一律進位，不叫人太早重試。
    static func quotaMessage(retryAfter: String?) -> String {
        guard let seconds = retryAfter.flatMap({ Int($0.trimmingCharacters(in: .whitespaces)) }), seconds >= 0 else {
            return "Groq 額度用完，請稍後再試"
        }
        let minutes = seconds / 60 + (seconds % 60 > 0 ? 1 : 0)
        let wait: String
        if seconds < 60 { wait = "\(max(1, seconds)) 秒" }
        else if minutes < 60 { wait = "\(minutes) 分鐘" }
        else { wait = minutes % 60 == 0 ? "\(minutes / 60) 小時" : "\(minutes / 60) 小時 \(minutes % 60) 分鐘" }
        return "Groq 額度用完，約 \(wait)後可再試"
    }

    static func readResponse(data: Data, status: Int) throws -> String {
        switch status {
        case 200..<300: break
        case 401: throw Failure(message: "金鑰無效（401），請在主 App 重新設定")
        case 429: throw Failure(message: quotaMessage(retryAfter: nil))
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
        case NSURLErrorNotConnectedToInternet: return "目前離線，請連上網路後重送"
        case NSURLErrorTimedOut: return "Groq 轉文字逾時（120 秒），可重送同一段錄音"
        default: return "網路連線失敗，請檢查連線後重送"
        }
    }
}
