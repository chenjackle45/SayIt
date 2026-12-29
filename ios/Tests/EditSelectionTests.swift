import XCTest

/// 選一段字，用說的改它。送出的內容都從真正的請求看。
@MainActor final class EditSelectionTests: XCTestCase {
    private let vault = FakeSyncKeychain()
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    /// 名稱給成暫存資料夾裡的路徑，設定檔就寫在那裡、跟著 root 一起刪。只給名稱的話，會在這台電腦的偏好設定資料夾留下一個檔
    private lazy var defaults = UserDefaults(suiteName: root.appendingPathComponent("defaults").path)!
    private var store: SyncStore {
        SyncStore(keychain: vault, container: root, isMainApp: false, defaults: defaults, resources: Result { try testPrompts() })
    }
    private let picked = EditTarget(text: "早安", before: "嗨，", after: "，大家")
    private var sent: [URLRequest] = []

    override func setUp() async throws {
        vault.values[.consent] = "v2:agreed"
        vault.values[.apiKey] = "k"
        vault.values[.openai] = "k"
        vault.values[.gemini] = "k"
        vault.values[.anthropic] = "k"
    }
    override func tearDown() async throws { try? FileManager.default.removeItem(at: root) }

    private func use(_ provider: EnhancementProvider) throws {
        let model = try XCTUnwrap(testPrompts().catalog.llm[provider.rawValue]?.first(where: \.isDefault)?.id)
        store.localChoice = (provider, model)
    }

    private func reply(_ provider: EnhancementProvider, _ parts: [String], finish: String? = nil) throws -> Data {
        let json: [String: Any]
        switch provider {
        case .anthropic: json = ["content": parts.map { ["type": "text", "text": $0] }, "stop_reason": finish ?? "end_turn"]
        case .gemini: json = ["candidates": [["content": ["parts": parts.map { ["text": $0] }], "finishReason": finish ?? "STOP"]]]
        default: json = ["choices": [["message": ["content": parts.joined()], "finish_reason": finish ?? "stop"]]]
        }
        return try JSONSerialization.data(withJSONObject: json)
    }

    /// 照鍵盤的順序走：取得同意後的請求、說出的指令，回傳要換上的字。
    private func edit(_ request: SpeechRequest, instruction: String = "翻成英文", hasFullAccess: Bool = true,
                      send: ((URLRequest) async throws -> (Data, Int))? = nil) async throws -> String {
        let provider = try XCTUnwrap(request.snapshot).provider
        let normal = try reply(provider, ["Good morning"])
        return try await TextEnhancement.edit(instruction: instruction, request: request, isCurrent: { true }, hasFullAccess: { hasFullAccess }) {
            self.sent.append($0)
            return try await send?($0) ?? (normal, 200)
        }
    }

    private func message(_ work: () async throws -> Any) async -> String? {
        do { _ = try await work(); return nil } catch { return error.localizedDescription }
    }

    func testFailedEditAndCleanupAreRememberedForReports() async throws {
        defer { LastError.shared?.removeObject(forKey: LastError.key) }
        try use(.gemini)
        vault.values[.enhanceConsent] = "v2:gemini,edit:gemini"
        let request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        _ = await message { try await self.edit(request, send: { _ in (Data("secret".utf8), 503) }) }
        XCTAssertEqual(LastError.latest()?.step, "用說的改字（Google Gemini）")
        XCTAssertEqual(LastError.latest()?.code, "HTTP 503")

        var settings = try XCTUnwrap(request.snapshot)
        settings.threshold = 0
        let cleaned = await TextEnhancement.process(raw: "原文", snapshot: .success(settings), read: request.read,
            isCurrent: { true }, hasFullAccess: { true }, convert: { $0 }, send: { _ in throw URLError(.timedOut) })
        XCTAssertEqual(cleaned.text, "原文") // 照樣交出原文，錯誤另外記
        XCTAssertEqual(LastError.latest()?.step, "AI 整理（Google Gemini）")
        XCTAssertEqual(LastError.latest()?.code, "逾時")
    }

    // MARK: 選取讀得完不完整

    func testReadingSelection() {
        XCTAssertEqual(SelectionReading(selected: "早安", before: "嗨，", after: "，大家"), .complete(picked))
        XCTAssertEqual(SelectionReading(selected: nil, before: "嗨，", after: nil), .none)
        XCTAssertEqual(SelectionReading(selected: "", before: nil, after: nil), .none)
        XCTAssertEqual(SelectionReading(selected: "第一段  最後一段", before: nil, after: nil), .incomplete)
        XCTAssertEqual(SelectionReading(selected: "第一段\n第二段 a", before: nil, after: nil), .complete(.init(text: "第一段\n第二段 a", before: "", after: "")))
    }

    func testIncompleteSelectionDoesNotStart() throws {
        vault.values[.enhanceConsent] = "v2:groq,edit:groq"
        XCTAssertThrowsError(try SpeechRequest(.record, store: store, selection: .incomplete)) {
            XCTAssertEqual($0.localizedDescription, "這段讀不完整，請一次只選一段")
        }
    }

    // MARK: 送出什麼、送給誰

    func testSendsSelectionAndInstructionToEachService() async throws {
        for provider in EnhancementProvider.allCases {
            try use(provider)
            vault.values[.enhanceConsent] = "v2:\(provider.rawValue),edit:\(provider.rawValue)"
            let request = try SpeechRequest(.record, store: store, selection: .complete(picked))
            XCTAssertNil(request.prompt)
            sent = []
            let text = try await edit(request)
            XCTAssertEqual(text, "Good morning")
            let body = String(decoding: try XCTUnwrap(sent.first?.httpBody), as: UTF8.self)
            XCTAssertTrue(body.contains("早安"), provider.rawValue)
            XCTAssertTrue(body.contains("翻成英文"), provider.rawValue)
            XCTAssertFalse(body.contains("嗨，"), "前後的字不送")
            XCTAssertEqual(sent.count, 1)
            XCTAssertEqual(sent.first?.timeoutInterval, 30)
        }
    }

    func testLongResultIsKept() async throws {
        vault.values[.enhanceConsent] = "v2:groq,edit:groq"
        let long = String(repeating: "很長的翻譯", count: 40)
        let data = try reply(.groq, ["<think>想一下</think>\n\(long)\n"])
        let text = try await edit(SpeechRequest(.record, store: store, selection: .complete(picked)), send: { _ in (data, 200) })
        XCTAssertEqual(text, long)
    }

    func testAnswerInPartsIsJoined() async throws {
        for provider in [EnhancementProvider.anthropic, .gemini] {
            try use(provider)
            vault.values[.enhanceConsent] = "v2:\(provider.rawValue),edit:\(provider.rawValue)"
            let data = try reply(provider, ["Good", " morning"])
            let text = try await edit(SpeechRequest(.record, store: store, selection: .complete(picked)), send: { _ in (data, 200) })
            XCTAssertEqual(text, "Good morning", provider.rawValue)
        }
        // Gemini 可能把思考過程也放在回答裡，不能寫進別人的文件（對照 Android 同一條）
        let thinking = Data(#"{"candidates":[{"finishReason":"STOP","content":{"parts":[{"thought":true,"text":"想"},{"text":"Hello"}]}}]}"#.utf8)
        XCTAssertEqual(try TextEnhancement.readEdit(data: thinking, status: 200, provider: .gemini), "Hello")
    }

    /// 任何一種都不能拿到可以換上去的字。
    func testUnfinishedOrFailedAnswersThrow() async throws {
        let cuts: [(EnhancementProvider, String)] = [(.groq, "length"), (.openai, "length"), (.anthropic, "max_tokens"), (.gemini, "MAX_TOKENS")]
        for (provider, cut) in cuts {
            try use(provider)
            vault.values[.enhanceConsent] = "v2:\(provider.rawValue),edit:\(provider.rawValue)"
            let request = try SpeechRequest(.record, store: store, selection: .complete(picked))
            let half = try reply(provider, ["Good mor"], finish: cut), empty = try reply(provider, ["  "])
            let results: [(String, (URLRequest) async throws -> (Data, Int))] = [
                ("服務沒有寫完", { _ in (half, 200) }), ("修改結果空白", { _ in (empty, 200) }), ("服務錯誤（HTTP 401）", { _ in (half, 401) }),
                ("修改逾時", { _ in throw URLError(.timedOut) }), ("連線失敗", { _ in throw URLError(.notConnectedToInternet) }),
            ]
            for (expected, send) in results {
                let reason = await message { try await edit(request, send: send) }
                XCTAssertEqual(reason, expected, provider.rawValue)
            }
        }
    }

    /// 錄音中撤回同意、刪金鑰或關掉完整取用：送出前再查一次。
    func testChecksAgainRightBeforeSending() async throws {
        let agreed = "v2:groq,edit:groq"
        vault.values[.enhanceConsent] = agreed
        let request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        for value in [nil, "v2:groq", "v2:groq,noedit:groq", "declined:groq,edit:groq"] as [String?] {
            vault.values[.enhanceConsent] = value
            let reason = await message { try await edit(request) }
            XCTAssertEqual(reason, "沒有同意把選取的字交給 Groq")
        }
        vault.values[.enhanceConsent] = agreed
        vault.values[.apiKey] = " "
        let key = await message { try await edit(request) }
        XCTAssertEqual(key, "尚未設定 Groq 金鑰，不能修改選取的字")
        vault.values[.apiKey] = "k"
        let access = await message { try await edit(request, hasFullAccess: false) }
        XCTAssertEqual(access, "完整取用已關閉")
        XCTAssertTrue(sent.isEmpty)
    }

    /// 主 App 可能在鍵盤讀金鑰時撤回同意，所以同意要最後讀。
    func testConsentWithdrawnWhileReadingKeyStopsSending() async throws {
        vault.values[.enhanceConsent] = "v2:groq,edit:groq"
        let request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        vault.onRead = { if self.vault.reads.last == .apiKey { self.vault.values[.enhanceConsent] = nil } }
        let reason = await message { try await edit(request) }
        XCTAssertEqual(reason, "沒有同意把選取的字交給 Groq")
        XCTAssertTrue(sent.isEmpty)
    }

    // MARK: 同意

    /// 用舊文字同意過的人：第一次修改時問一次，每家服務一次。
    func testAsksOncePerServiceWhenAgreedBefore() throws {
        vault.values[.enhanceConsent] = "v2:groq,openai"
        XCTAssertNil(try SpeechRequest(.record, store: store).prompt, "沒選字不補問")
        var request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        XCTAssertEqual(request.prompt, .selection(.iCloud, .groq))
        XCTAssertTrue(try XCTUnwrap(request.prompt?.body).contains("Groq 會收到你選來修改的文字"))
        XCTAssertTrue(try request.answer(true))
        XCTAssertNil(request.prompt)
        XCTAssertEqual(request.editTarget, picked)
        XCTAssertNil(try SpeechRequest(.record, store: store, selection: .complete(picked)).prompt)
        try use(.openai)
        XCTAssertEqual(try SpeechRequest(.record, store: store, selection: .complete(picked)).prompt, .selection(.iCloud, .openai))
    }

    func testDecliningKeepsDictationAndDoesNotAskAgain() throws {
        vault.values[.enhanceConsent] = "v2:groq"
        var request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        XCTAssertFalse(try request.answer(false))
        XCTAssertThrowsError(try SpeechRequest(.record, store: store, selection: .complete(picked))) {
            XCTAssertEqual($0.localizedDescription, "沒有同意把選取的字交給 Groq")
        }
        XCTAssertNil(try SpeechRequest(.record, store: store).prompt)
        XCTAssertEqual(IosSyncedSettings.hasAgreed(provider: .groq, value: vault.values[.enhanceConsent]), true)
    }

    /// 新的同意文字已經寫明會收到選取的字，所以一次問完；撤回也是一次清掉。
    func testNewAgreementCoversSelectionAndWithdrawalClearsBoth() throws {
        var request = try SpeechRequest(.record, store: store)
        XCTAssertEqual(request.prompt, .enhancement(.iCloud, .groq))
        XCTAssertTrue(try XCTUnwrap(request.prompt?.body).contains("會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字"))
        XCTAssertTrue(try request.answer(true))
        XCTAssertNil(try SpeechRequest(.record, store: store, selection: .complete(picked)).prompt)
        try store.setEnhancementConsent(false, provider: .groq)
        XCTAssertNil(try SpeechRequest(.record, store: store, selection: .complete(picked)).editTarget)
        try store.setEnhancementConsent(true, provider: .groq)
        XCTAssertNil(try SpeechRequest(.record, store: store, selection: .complete(picked)).prompt)
    }

    /// 選了只轉文字的人，選字按麥克風維持原本的聽寫；讀不完整也不擋。
    func testTextOnlyUsersKeepDictating() throws {
        vault.values[.enhanceConsent] = "declined:groq"
        for selection in [SelectionReading.complete(picked), .incomplete] {
            let request = try SpeechRequest(.record, store: store, selection: selection)
            XCTAssertNil(request.prompt); XCTAssertNil(request.editTarget)
        }
        vault.values[.enhanceConsent] = nil
        var asked = try SpeechRequest(.record, store: store, selection: .complete(picked))
        XCTAssertTrue(try asked.answer(false), "同意視窗選只轉文字，照常錄音")
        XCTAssertNil(asked.editTarget)
    }

    /// 讀不到設定時當成一般聽寫的話，說的指令會蓋掉選取的字。
    func testUnreadableSettingsDoNotTurnAnEditIntoDictation() throws {
        vault.values[.enhanceConsent] = "v2:groq,edit:groq"
        vault.onRead = { if self.vault.reads.last == .snapshot { self.vault.locked = true } }
        for selection in [SelectionReading.complete(picked), .incomplete] {
            vault.locked = false
            XCTAssertThrowsError(try SpeechRequest(.record, store: store, selection: selection)) {
                XCTAssertEqual($0.localizedDescription, "暫時讀不到設定，不能修改選取的字")
            }
        }
    }

    func testMissingKeyDoesNotStart() throws {
        vault.values[.enhanceConsent] = "v2:groq"
        vault.values[.apiKey] = nil
        XCTAssertThrowsError(try SpeechRequest(.record, store: store, selection: .complete(picked))) {
            XCTAssertEqual($0.localizedDescription, "尚未設定 Groq 金鑰，不能修改選取的字")
        }
    }

    /// 同意視窗開著時電腦換了服務：只送給剛才同意的那一家。
    func testServiceChangedWhileAsking() async throws {
        try use(.gemini)
        vault.values[.enhanceConsent] = "v2:gemini"
        var request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        try use(.openai)
        XCTAssertTrue(try request.answer(true))
        _ = try await edit(request)
        XCTAssertEqual(sent.map { $0.url?.host }, ["generativelanguage.googleapis.com"])
        XCTAssertEqual(IosSyncedSettings.hasAgreedToEdit(provider: .gemini, value: vault.values[.enhanceConsent]), true)
        XCTAssertNil(IosSyncedSettings.hasAgreedToEdit(provider: .openai, value: vault.values[.enhanceConsent]))
    }

    /// iCloud 時期的舊同意不適用掃碼；選取的同意跟著同一條規則。
    func testScannedSettingsKeepEditConsent() async throws {
        vault.values[.enhanceConsent] = "groq"
        _ = try await store.apply(testBundle(settings: [:], terms: nil), prompts: testPrompts(), isCurrent: { true }) { _ in .verified }
        try use(.groq)
        var request = try SpeechRequest(.record, store: store, selection: .complete(picked))
        guard case .enhancement? = request.prompt else { return XCTFail("要重新問一次") }
        XCTAssertTrue(try request.answer(true))
        XCTAssertNil(request.prompt)
        let text = try await edit(request)
        XCTAssertEqual(text, "Good morning")
    }

    // MARK: 錄音檔與記錄

    /// 鍵盤關掉重開後，還看得出這段錄音是修改指令，來源也認得。
    func testRecordingRemembersItIsAnInstruction() throws {
        let directory = root.appendingPathComponent("recordings"), version = UUID()
        for source in [SyncSource.iCloud, .scan(version)] {
            var session = RecordingSession(directory: directory)
            let id = UUID()
            XCTAssertTrue(session.begin(id: id, source: source, documentIdentifier: UUID(), editTarget: picked))
            session.started(id: id)
            XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
            XCTAssertTrue(session.isEdit)
            XCTAssertEqual(session.editTarget, picked)
            let reopened = RecordingSession(directory: directory)
            XCTAssertTrue(reopened.isEdit)
            XCTAssertNil(reopened.editTarget)
            XCTAssertEqual(SyncSource.recorded(in: try XCTUnwrap(reopened.audioURL)), source)
            session.cancel()
            XCTAssertFalse(session.isEdit)
            XCTAssertNil(session.editTarget)
        }
        var dictation = RecordingSession(directory: directory)
        XCTAssertTrue(dictation.begin(id: UUID(), source: .iCloud))
        XCTAssertFalse(dictation.isEdit)
    }

    func testRecordsMarkEditsAndReadOldFiles() throws {
        let old = #"{"id":"\#(UUID())","createdAt":0,"rawText":"a","finalText":"b","wasEnhanced":true,"recordMs":1,"transcribeMs":1}"#
        XCTAssertNotEqual(try JSONDecoder().decode(LocalRecord.self, from: Data(old.utf8)).isEdit, true)
        let record = LocalRecord(id: UUID(), createdAt: Date(), rawText: "翻成英文", finalText: "Hi", wasEnhanced: true, recordMs: 1, transcribeMs: 1, enhanceMs: 1, isEdit: true)
        XCTAssertEqual(try JSONDecoder().decode(LocalRecord.self, from: JSONEncoder().encode(record)).isEdit, true)
    }

    func testRetryAfterTurningCleanupOffDoesNotBecomeDictation() throws {
        vault.values[.enhanceConsent] = "declined:groq"
        let file = root.appendingPathComponent(SyncSource.iCloud.pcmName(UUID(), isEdit: true))
        XCTAssertThrowsError(try SpeechRequest(.retry(file), store: store, selection: .complete(picked))) {
            XCTAssertEqual($0.localizedDescription, "AI 整理沒有開啟，不能修改選取的字")
        }
    }

    // MARK: 換上去、確認、復原

    /// 照 iOS 27.3 模擬器量到的行為：鍵盤寫入後馬上讀，讀到的是「假設成功」的內容；被拒收時稍後才更正。
    /// 前文超過 1,000 字時，系統只給靠近游標的 500 字。
    private struct Host {
        var before: String, selected: String, after: String
        /// 輸入框收下多少字；nil 是全收。
        var limit: Int?
        /// 收下後自己把全文截到這麼長，而且不通知鍵盤。
        var maximum: Int?
        var document = UUID()
        private var assumed: (before: String, selected: String, after: String)?
        private var hasMoved = false

        init(_ before: String, _ selected: String, _ after: String, limit: Int? = nil) {
            (self.before, self.selected, self.after, self.limit) = (before, selected, after, limit)
        }
        var text: String { before + selected + after }
        var seenBefore: String? {
            var text = assumed?.before ?? before
            if hasMoved { text = text.split(separator: "\n", omittingEmptySubsequences: false).last.map(String.init) ?? "" }
            return text.isEmpty ? nil : text.utf16.count > 1000 ? String(text.suffix(500)) : text
        }
        var seenSelected: String? { (assumed?.selected ?? selected).isEmpty ? nil : assumed?.selected ?? selected }
        var seenAfter: String { assumed?.after ?? after }
        var reading: SelectionReading { .init(selected: seenSelected, before: seenBefore, after: seenAfter) }

        mutating func insert(_ text: String) {
            let accepted = String(text.prefix(limit ?? .max))
            assumed = (before + text, "", after)
            if accepted.isEmpty { return }
            before += accepted
            selected = ""
            if let maximum, self.text.count > maximum { (before, after) = (String(self.text.prefix(maximum)), "") }
        }
        /// 動游標會讓鍵盤讀到真的內容。
        mutating func move(_ step: Int) {
            assumed = nil
            hasMoved = true // 動過之後，系統只給目前這一段的前文
            if step < 0, let last = before.popLast() { after = String(last) + after }
            if step > 0, !after.isEmpty { before.append(after.removeFirst()) }
        }
        mutating func delete() { assumed = nil; before = String(before.dropLast()) }
        mutating func settle() { assumed = nil }
    }

    private func replace(_ host: inout Host, with result: String) -> EditReplacement {
        let target: EditTarget
        if case .complete(let selected) = host.reading { target = selected }
        else { target = EditTarget(text: "", before: host.seenBefore ?? "", after: host.after) }
        host.insert(result)
        return EditReplacement(document: host.document, target: target, result: result)
    }

    private func isWritten(_ replacement: EditReplacement, _ host: Host) -> Bool {
        replacement.isWritten(document: host.document, selected: host.seenSelected, before: host.seenBefore, after: host.seenAfter)
    }

    func testReplacesOnlySelectionAndUndoRestoresEverything() {
        let paragraph = String(repeating: "很長的前文", count: 300)
        for (before, after) in [("", "，大家"), ("嗨，", "，大家"), ("嗨，", ""), ("第一段\n", "\n第三段"), (paragraph, "後面")] {
            for result in ["Good morning", "早👨‍👩‍👧‍👦安🇹🇼e\u{301}", "一\n二\n三", (1...400).map { "第\($0)句" }.joined(), "早安早安"] {
                var host = Host(before, "早安", after)
                let original = host.text
                let replacement = replace(&host, with: result)
                host.settle()
                XCTAssertEqual(host.text, before + result + after)
                XCTAssertTrue(isWritten(replacement, host), "前文 \(before.count) 字、結果 \(result.count) 字")
                replacement.undo(delete: { host.delete() }, insert: { host.insert($0) })
                host.settle()
                XCTAssertEqual(host.text, original)
            }
        }
    }

    /// 前文剛好和結果重複時，拒收或只收一半也不能算寫完。
    func testRefusedOrPartialWriteIsNotConfirmed() {
        for (before, result, limit) in [("嗨，", "Good morning", 0), ("嗨，", "Good morning", 3), ("OK", "OK", 0), ("哈哈", "哈哈", 1), ("abcXYZ", "abcXYZabc", 3)] {
            var host = Host(before, "早安", "，大家", limit: limit)
            let replacement = replace(&host, with: result)
            host.settle()
            XCTAssertFalse(isWritten(replacement, host), "\(before)＋\(result) 收 \(limit) 字")
            XCTAssertTrue(host.text.hasPrefix(before))
        }
    }

    /// 有些輸入框收下後自己截短，鍵盤卻一直讀到寫成功的樣子。當成寫完的話，復原會刪掉前面的字。
    func testConfirmationSeesTextTheHostCutAfterwards() async {
        for (maximum, expected) in [(nil, true), (8, false), (3, false)] as [(Int?, Bool)] {
            var host = Host("嗨，", "早安", "，大家")
            host.maximum = maximum
            let replacement = replace(&host, with: "Good morning")
            if maximum != nil { XCTAssertNotEqual(host.text, "嗨，Good morning，大家"); XCTAssertEqual(host.seenBefore, "嗨，Good morning") }
            let confirmed = await replacement.confirm(moveCursor: { host.move($0) }, isWritten: { self.isWritten(replacement, host) })
            XCTAssertEqual(confirmed, expected)
            if expected { XCTAssertEqual(host.before, "嗨，Good morning", "游標要回到原位") }
        }
    }

    func testConfirmsWhenHostOnlyShowsCurrentParagraph() async {
        for (before, result) in [("第一段\n", "Good morning"), ("第一段\n嗨，", "Good morning"), ("嗨，", "一\n二")] {
            var host = Host(before, "早安", "，大家")
            let replacement = replace(&host, with: result)
            let confirmed = await replacement.confirm(moveCursor: { host.move($0) }, isWritten: { self.isWritten(replacement, host) })
            XCTAssertTrue(confirmed, before + result)
        }
    }

    /// 讀回的樣子跟「少收了幾個字」分不出來時，不能算寫完：復原是照字數往前刪的。
    func testRepeatedTextThatCouldBeCutIsNotConfirmed() {
        let laughs = String(repeating: "哈", count: 300)
        for (before, result, seen) in [("OK", "OK\nOKOK", "OKOK"), (laughs, "哈哈哈", String(repeating: "哈", count: 302))] {
            let replacement = EditReplacement(document: UUID(), target: .init(text: "早安", before: before, after: ""), result: result)
            XCTAssertFalse(replacement.isWritten(document: replacement.document, selected: nil, before: seen, after: nil))
        }
    }

    /// 結果的開頭跟前一個字合成一個字，往前刪會連原本的字一起刪掉。
    func testResultThatMergesWithPreviousCharacterHasNoUndo() {
        for (before, result) in [("👍", "🏽"), ("e", "\u{301}")] {
            let replacement = EditReplacement(document: UUID(), target: .init(text: "早安", before: before, after: ""), result: result)
            XCTAssertFalse(replacement.isWritten(document: replacement.document, selected: nil, before: before + result, after: nil))
        }
    }

    /// 網頁輸入框在游標動過之後，目前這一段前面會多出一個換行和一個空格（Safari 核心，iOS 27.3 模擬器量測）。
    func testConfirmsInWebFieldsAndStillCatchesCutText() {
        let document = UUID()
        let replacement = EditReplacement(document: document, target: .init(text: "可能", before: "第一段\n我", after: "會晚到"), result: "一定")
        func isWritten(_ before: String) -> Bool { replacement.isWritten(document: document, selected: nil, before: before, after: "會晚到") }
        XCTAssertTrue(isWritten("\n 我一定"))
        XCTAssertFalse(isWritten("\n 我一"))
    }

    /// 被拒收時選取還在，動游標會把使用者的選取弄掉。
    func testConfirmationLeavesARefusedSelectionAlone() async {
        var host = Host("嗨，", "早安", "，大家", limit: 0)
        let replacement = replace(&host, with: "Good morning")
        host.settle()
        let confirmed = await replacement.confirm(moveCursor: { _ in XCTFail("不能動游標") }, isWritten: { self.isWritten(replacement, host) })
        XCTAssertFalse(confirmed)
    }

    func testUndoStopsBeingOfferedOnceAnythingChanges() {
        var host = Host("嗨，", "早安", "，大家")
        let replacement = replace(&host, with: "Good morning")
        host.settle()
        XCTAssertTrue(isWritten(replacement, host))
        let changes: [(inout Host) -> Void] = [
            { $0.before += "!" }, { $0.after = "" }, { $0.selected = "大" }, { $0.document = UUID() },
            { $0.after = "g" + $0.after; $0.before.removeLast() },
        ]
        for change in changes {
            var changed = host
            change(&changed)
            XCTAssertFalse(isWritten(replacement, changed))
        }
    }

    /// 自己按插入時可能已經改選別的字：換掉的是現在選的，復原也還原現在選的。
    func testManualInsertionUndoesWhatItReplaced() {
        for selected in ["晚安", ""] {
            var host = Host("早安，", selected, "。")
            let replacement = replace(&host, with: "Good night")
            host.settle()
            XCTAssertEqual(host.text, "早安，Good night。")
            replacement.undo(delete: { host.delete() }, insert: { host.insert($0) })
            XCTAssertEqual(host.text, "早安，\(selected)。")
        }
    }

    // MARK: 什麼時候可以自動換

    private func transcribing(_ document: UUID, during change: (inout RecordingSession) -> Void = { _ in }) throws -> RecordingSession {
        var session = RecordingSession(directory: root.appendingPathComponent(UUID().uuidString))
        let id = UUID()
        session.begin(id: id, source: .iCloud, documentIdentifier: document, editTarget: picked)
        session.started(id: id)
        XCTAssertTrue(session.append(id: id, chunk: Data([1, 0])))
        change(&session)
        session.observe(.key) // 按「送出」本身
        XCTAssertNotNil(session.finish(id: id, reason: .userStop))
        return session
    }

    func testReplacesAutomaticallyOnlyWhenSelectionNeverMoved() throws {
        let document = UUID(), elsewhere = EditTarget(text: "早安", before: "另一段", after: "")
        var same = try transcribing(document)
        same.observe(.document(document))
        XCTAssertTrue(same.receive(id: try XCTUnwrap(same.id), text: "Hi", documentIdentifier: document, selection: .complete(picked)))
        XCTAssertEqual(same.state, .readyToInsert(automatically: true))
        XCTAssertEqual(same.readyText, "Hi")

        let moves: [(inout RecordingSession) -> Void] = [
            // 兩處的字和前後文可能一樣，讀回來分不出來，所以有通知就算改選過
            { $0.observe(.selection) }, { $0.observe(.text) }, { $0.observe(.document(UUID())) },
        ]
        for move in moves {
            // 錄音中、等結果時各試一次；最後選回同一段也不算
            for early in [true, false] {
                var session = try transcribing(document) { if early { move(&$0) } }
                if !early { move(&session) }
                XCTAssertTrue(session.receive(id: try XCTUnwrap(session.id), text: "Hi", documentIdentifier: document, selection: .complete(picked)))
                XCTAssertEqual(session.state, .readyToInsert(automatically: false))
            }
        }
        let endings: [(UUID, SelectionReading)] = [(document, .none), (document, .incomplete), (document, .complete(elsewhere)), (UUID(), .complete(picked))]
        for (current, selection) in endings {
            var session = try transcribing(document)
            XCTAssertTrue(session.receive(id: try XCTUnwrap(session.id), text: "Hi", documentIdentifier: current, selection: selection))
            XCTAssertEqual(session.state, .readyToInsert(automatically: false))
        }
        var typed = try transcribing(document)
        typed.observe(.key)
        XCTAssertTrue(typed.receive(id: try XCTUnwrap(typed.id), text: "Hi", documentIdentifier: document, selection: .complete(picked)))
        XCTAssertEqual(typed.state, .readyToInsert(automatically: false))
    }

    /// 還沒確認寫完：錄音留著、不能開始下一段。確認失敗後可以重送，而且仍然記得要改哪一段。
    func testRecordingStaysUntilWriteIsConfirmed() throws {
        let document = UUID()
        var session = try transcribing(document)
        let file = try XCTUnwrap(session.audioURL)
        XCTAssertTrue(session.receive(id: try XCTUnwrap(session.id), text: "Hi", documentIdentifier: document, selection: .complete(picked)))
        XCTAssertFalse(session.canBegin)
        session.preserve()
        XCTAssertFalse(session.canBegin)
        XCTAssertNotNil(session.pendingDuration)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        XCTAssertEqual(session.editTarget, picked)
        let retry = UUID()
        XCTAssertNotNil(session.retry(id: retry))
        XCTAssertTrue(session.receive(id: retry, text: "Hi", documentIdentifier: document, selection: .complete(picked)))
        XCTAssertEqual(session.state, .readyToInsert(automatically: false), "重送後畫面可能早就換了，要使用者自己按插入")
        session.insertResult(into: document) { XCTAssertEqual($0, "Hi") }
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertTrue(session.canBegin)
    }
}
