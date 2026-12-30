import Foundation

/// URLRequest 與回應契約沿用 Mac；不帶詞庫段、不做語意守衛或重試。
enum TextEnhancement {
    struct Result: Equatable {
        let text: String
        let reason: String?
        let rawText: String

        init(text: String, reason: String?, rawText: String? = nil) {
            self.text = text
            self.reason = reason
            self.rawText = rawText ?? text
        }
    }

    static func makeRequest(raw: String, snapshot: IosSnapshot, key: String) throws -> URLRequest {
        let provider = snapshot.provider
        let user = snapshot.wrapTranscript ? "<transcript>\n\(raw)\n</transcript>" : raw
        var body: [String: Any]
        var headers = ["Content-Type": "application/json"]
        let url: String
        switch provider {
        case .transcriptionOnly: throw GroqTranscription.Failure(message: "只轉錄")
        case .groq, .openai:
            url = provider == .groq ? "https://api.groq.com/openai/v1/chat/completions" : "https://api.openai.com/v1/chat/completions"
            headers["Authorization"] = "Bearer \(key)"
            body = ["model": snapshot.model,
                    "messages": [["role": "system", "content": snapshot.systemPrompt], ["role": "user", "content": user]]]
            if provider == .openai {
                body["reasoning_effort"] = "none"
                body["max_completion_tokens"] = 16384
            } else {
                body["temperature"] = 0.1
                body["max_tokens"] = 8192
                if snapshot.model.hasPrefix("openai/gpt-oss") {
                    body["include_reasoning"] = false
                    body["reasoning_effort"] = "low"
                } else if snapshot.model.hasPrefix("qwen/") { body["reasoning_effort"] = "none" }
            }
        case .anthropic:
            url = "https://api.anthropic.com/v1/messages"
            headers["x-api-key"] = key
            headers["anthropic-version"] = "2023-06-01"
            body = ["model": snapshot.model, "messages": [["role": "user", "content": user]], "max_tokens": 8192]
            if !snapshot.systemPrompt.isEmpty { body["system"] = snapshot.systemPrompt }
            if snapshot.model.hasPrefix("claude-haiku-5") { body["thinking"] = ["type": "disabled"] }
            else { body["temperature"] = 0.1 }
        case .gemini:
            url = "https://generativelanguage.googleapis.com/v1beta/models/\(snapshot.model):generateContent"
            headers["x-goog-api-key"] = key
            body = ["contents": [["role": "user", "parts": [["text": user]]]]]
            if !snapshot.systemPrompt.isEmpty { body["system_instruction"] = ["parts": [["text": snapshot.systemPrompt]]] }
            // 不送 temperature：Gemini 3.6 起被忽略、未來世代回 400。3.8 不支援 MINIMAL，最低 LOW。
            var generation: [String: Any] = ["maxOutputTokens": 16384]
            if snapshot.model.hasPrefix("gemini-3.8") { generation["thinkingConfig"] = ["thinkingLevel": "LOW"] }
            else if snapshot.model.hasPrefix("gemini-3") { generation["thinkingConfig"] = ["thinkingLevel": "MINIMAL"] }
            body["generationConfig"] = generation
        }
        var request = URLRequest(url: URL(string: url)!)
        request.httpMethod = "POST"
        request.timeoutInterval = provider == .groq ? 5 : 30
        request.allHTTPHeaderFields = headers
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        return request
    }

    static func readResponse(data: Data, status: Int, provider: EnhancementProvider) throws -> String {
        if status == 429, provider == .groq { throw GroqTranscription.Failure(message: GroqTranscription.quotaMessage(retryAfter: nil)) }
        guard (200..<300).contains(status) else { throw GroqTranscription.Failure(message: "服務錯誤（HTTP \(status)）") }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw GroqTranscription.Failure(message: "回應格式錯誤")
        }
        if json["error"] != nil || json["type"] as? String == "error" {
            throw GroqTranscription.Failure(message: "服務回報錯誤")
        }
        let text: String?
        switch provider {
        case .transcriptionOnly: throw GroqTranscription.Failure(message: "只轉錄")
        case .groq, .openai:
            let choices = json["choices"] as? [[String: Any]]
            text = (choices?.first?["message"] as? [String: Any])?["content"] as? String
        case .anthropic:
            text = (json["content"] as? [[String: Any]])?.first(where: { $0["type"] as? String == "text" })?["text"] as? String
        case .gemini:
            let candidate = (json["candidates"] as? [[String: Any]])?.first
            if let finish = candidate?["finishReason"] as? String, !["STOP", "MAX_TOKENS"].contains(finish) {
                throw GroqTranscription.Failure(message: "服務未完成整理")
            }
            text = ((candidate?["content"] as? [String: Any])?["parts"] as? [[String: Any]])?.first?["text"] as? String
        }
        return trim(text ?? "")
    }

    /// 修改的結果會直接蓋掉原文，所以服務要說「正常寫完」，分成幾段的回答也要全部接起來。
    static func readEdit(data: Data, status: Int, provider: EnhancementProvider) throws -> String {
        _ = try readResponse(data: data, status: status, provider: provider)
        let json = try JSONSerialization.jsonObject(with: data) as? [String: Any] ?? [:]
        let choice = (json["choices"] as? [[String: Any]])?.first
        let candidate = (json["candidates"] as? [[String: Any]])?.first
        let finish: Any?, parts: [[String: Any]]
        switch provider {
        case .anthropic:
            finish = json["stop_reason"]
            parts = (json["content"] as? [[String: Any]] ?? []).filter { $0["type"] as? String == "text" }
        case .gemini:
            finish = candidate?["finishReason"]
            parts = ((candidate?["content"] as? [String: Any])?["parts"] as? [[String: Any]] ?? []).filter { $0["thought"] as? Bool != true }
        default:
            finish = choice?["finish_reason"]
            parts = [["text": (choice?["message"] as? [String: Any])?["content"] ?? ""]]
        }
        guard ["stop", "end_turn", "STOP"].contains(finish as? String) else { throw GroqTranscription.Failure(message: "服務沒有寫完") }
        let text = clean(parts.compactMap { $0["text"] as? String }.joined(), wrapTranscript: false)
        guard !text.isEmpty else { throw GroqTranscription.Failure(message: "修改結果空白") }
        return text
    }

    /// 照說出的指令修改選取的字。翻譯可能比原文長很多，不套長度防護；輸出語言由指令決定，不轉繁體。
    @MainActor
    static func edit(instruction: String, request: SpeechRequest, isCurrent: () -> Bool, hasFullAccess: () -> Bool,
                     send: (URLRequest) async throws -> (Data, Int) = TextEnhancement.send) async throws -> String {
        let (urlRequest, provider) = try request.editRequest(instruction: instruction)
        guard hasFullAccess() else { throw GroqTranscription.Failure(message: "完整取用已關閉") }
        guard isCurrent() else { throw CancellationError() }
        do {
            let (data, status) = try await LastError.track("用說的改字（\(provider.displayName)）") { try await send(urlRequest) }
            return try readEdit(data: data, status: status, provider: provider)
        } catch let error as URLError {
            throw GroqTranscription.Failure(message: error.code == .timedOut ? "修改逾時" : "連線失敗")
        }
    }

    // ECMAScript trim() 的 WhiteSpace + LineTerminator；不包含 U+0085，包含 BOM。
    static func trim(_ text: String) -> String {
        text.trimmingCharacters(in: CharacterSet(charactersIn: "\u{0009}\u{000A}\u{000B}\u{000C}\u{000D} \u{00A0}\u{1680}\u{2000}\u{2001}\u{2002}\u{2003}\u{2004}\u{2005}\u{2006}\u{2007}\u{2008}\u{2009}\u{200A}\u{2028}\u{2029}\u{202F}\u{205F}\u{3000}\u{FEFF}"))
    }

    static func clean(_ text: String, wrapTranscript: Bool) -> String {
        var text = text.replacingOccurrences(of: "<think>[\\s\\S]*?</think>", with: "", options: .regularExpression)
        if wrapTranscript { text = text.replacingOccurrences(of: "</?transcript>", with: "", options: .regularExpression) }
        return trim(text)
    }

    static func isLengthExplosion(raw: String, enhanced: String) -> Bool {
        let length = trim(raw).utf16.count
        return length > 0 && trim(enhanced).utf16.count >= length * 2
    }

    /// 資源時限涵蓋整段傳輸；Task 取消會傳到 URLSession.data(for:)。
    static func networkConfiguration(for request: URLRequest) -> URLSessionConfiguration {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForResource = request.timeoutInterval
        return configuration
    }

    static func send(_ request: URLRequest) async throws -> (Data, Int) {
        let session = URLSession(configuration: networkConfiguration(for: request))
        defer { session.invalidateAndCancel() }
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse else { throw GroqTranscription.Failure(message: "未取得服務回應") }
        return (data, response.statusCode)
    }

    @MainActor
    static func process(raw: String, snapshot: Swift.Result<IosSnapshot?, Error>,
                        hasSync: Bool = true, forceTraditional: Bool = false,
                        read: (SharedKeychain.Account) throws -> String?,
                        isCurrent: () -> Bool, hasFullAccess: () -> Bool,
                        convert: @MainActor (String) async throws -> String = { text in
                            try await Task.detached { try TraditionalChineseConverter.shared.convert(text) }.value
                        },
                        send: (URLRequest) async throws -> (Data, Int) = TextEnhancement.send) async -> Result {
        // #97：iPhone 的「固定輸出繁體中文」不需要 Mac 設定，所以轉換放在設定早退之前。
        let traditional = usesTraditional(try? snapshot.get(), hasSync: hasSync, forceTraditional: forceTraditional)
        var original = raw
        if traditional {
            do { original = try await convert(raw) } catch {
                return Result(text: raw, reason: (error as? GroqTranscription.Failure)?.message ?? "繁中轉換失敗")
            }
        }
        let settings: IosSnapshot
        switch snapshot {
        case .success(let value?): settings = value
        case .success(nil): return Result(text: original, reason: "尚未收到 iCloud（Mac）設定")
        case .failure: return Result(text: original, reason: "無法讀取 Mac 設定")
        }
        do {
            guard settings.provider != .transcriptionOnly else { return Result(text: original, reason: "只轉錄") }
            guard original.utf16.count >= settings.threshold else { return Result(text: original, reason: "字數未達門檻") }
            // 以下同步檢查緊接 send；不沿用錄音開始時的同意或金鑰。
            let consent = try read(.enhanceConsent)
            let agreed = IosSyncedSettings.hasAgreed(provider: settings.provider, value: consent)
            guard agreed == true else {
                return Result(text: original, reason: agreed == false ? "已選擇只轉文字" : "整理同意未提供或已撤回")
            }
            guard let key = try read(settings.provider.keyAccount), !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                return Result(text: original, reason: "未設定 \(settings.provider.displayName) 金鑰")
            }
            guard hasFullAccess() else { return Result(text: original, reason: "完整取用已關閉") }
            guard isCurrent() else { return Result(text: original, reason: "錄音已取消") }
            let request = try makeRequest(raw: original, snapshot: settings, key: key)
            let (data, status) = try await LastError.track("AI 整理（\(settings.provider.displayName)）") { try await send(request) }
            var text = clean(try readResponse(data: data, status: status, provider: settings.provider), wrapTranscript: settings.wrapTranscript)
            guard !text.isEmpty else { return Result(text: original, reason: "整理結果空白") }
            if traditional { text = try await convert(text) }
            guard !isLengthExplosion(raw: original, enhanced: text) else { return Result(text: original, reason: "整理結果過長") }
            return Result(text: text, reason: nil, rawText: original)
        } catch {
            let reason: String
            if error is CancellationError || (error as NSError).code == NSURLErrorCancelled { reason = "錄音已取消" }
            else if (error as NSError).code == NSURLErrorTimedOut { reason = "整理逾時" }
            else if let failure = error as? GroqTranscription.Failure { reason = failure.message }
            else if error is SharedKeychain.Failure { reason = "無法讀取整理同意或金鑰" }
            else { reason = "整理連線失敗" }
            return Result(text: original, reason: reason)
        }
    }

    private static func usesTraditional(_ snapshot: IosSnapshot?, hasSync: Bool, forceTraditional: Bool) -> Bool {
        let locale = snapshot?.transcriptLocale
        return forceTraditional || (hasSync && (locale == "zh-TW" || locale == "yue"))
    }

    /// 說的修改指令照聽寫的規則轉繁體；轉換失敗就用原字，指令照樣看得懂。
    static func transcript(_ raw: String, snapshot: IosSnapshot?, hasSync: Bool, forceTraditional: Bool) async -> String {
        guard usesTraditional(snapshot, hasSync: hasSync, forceTraditional: forceTraditional) else { return raw }
        return (try? await Task.detached { try TraditionalChineseConverter.shared.convert(raw) }.value) ?? raw
    }

    /// 從記錄重新整理：使用者主動按的，不看字數門檻；一律等 30 秒，因為逾時的記錄正是最需要重新整理的。
    @MainActor
    static func reprocess(_ record: LocalRecord, agreedProvider: EnhancementProvider? = nil,
                          snapshot: IosSnapshot, hasSync: Bool, forceTraditional: Bool,
                          read: (SharedKeychain.Account) throws -> String?,
                          send: (URLRequest) async throws -> (Data, Int)) async
        -> Swift.Result<LocalRecord, GroqTranscription.Failure> {
        // 同意視窗開著時，電腦可能同步來另一家服務；只送給剛才同意的那一家。
        if let agreedProvider, agreedProvider != snapshot.provider {
            return .failure(.init(message: "整理服務已改成 \(snapshot.provider.displayName)，請再按一次"))
        }
        var settings = snapshot
        settings.threshold = 0
        let began = Date()
        let result = await process(raw: record.rawText, snapshot: .success(settings), hasSync: hasSync,
            forceTraditional: forceTraditional, read: read, isCurrent: { true }, hasFullAccess: { true },
            send: { request in
                var request = request
                request.timeoutInterval = 30
                return try await send(request)
            })
        if let reason = result.reason { return .failure(.init(message: reason)) }
        var updated = record
        updated.finalText = result.text
        updated.wasEnhanced = true
        updated.enhanceMs = Int(Date().timeIntervalSince(began) * 1000)
        return .success(updated)
    }
}
