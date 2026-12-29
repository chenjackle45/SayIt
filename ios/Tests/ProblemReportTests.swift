import XCTest

final class ProblemReportTests: XCTestCase {
    private var suite = ""
    private var defaults: UserDefaults!

    override func setUp() {
        suite = "report-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)
    }
    override func tearDown() { defaults.removePersistentDomain(forName: suite) }

    private func fields(lastError: LastError? = nil, fullAccess: Date? = nil) -> [ProblemReport.Field] {
        ProblemReport.fields(version: "1.2.0", build: "8", model: "iPhone", machine: "iPhone16,2", system: "iOS 27.3",
            lastError: lastError, keyboardAdded: true, fullAccess: fullAccess, timeZone: TimeZone(secondsFromGMT: 8 * 3600)!)
    }

    func testMailShowsUsersWordsThenEveryField() {
        let at = Date(timeIntervalSince1970: 1_798_524_300) // 2026-12-29 14:05（台灣）
        XCTAssertEqual(ProblemReport.body(message: "圖示會跳", fields: fields(
            lastError: LastError(step: "檢查 Groq 金鑰", code: "HTTP 403", at: at), fullAccess: at), vpn: "開著", removed: []), """
            圖示會跳

            SayIt：iPhone 版 1.2.0 (8)
            手機：iPhone（iPhone16,2），iOS 27.3
            最近一次錯誤：檢查 Groq 金鑰，HTTP 403，12/29 14:05
            SayIt 鍵盤：已加入；完整取用：上次鍵盤回報已開（2026/12/29 14:05）
            VPN：開著
            """)
        XCTAssertEqual(ProblemReport.body(message: "只有這句", fields: fields(), vpn: "開著", removed: ["手機", "VPN", "SayIt 鍵盤"]),
                       "只有這句\n\nSayIt：iPhone 版 1.2.0 (8)")
        XCTAssertEqual(fields().map(\.title), ["SayIt", "手機", "SayIt 鍵盤"])
        XCTAssertTrue(fields().last!.value.hasSuffix("沒有鍵盤回報的紀錄"))
    }

    func testMailLinkKeepsEveryCharacter() throws {
        let words = "第一行 & 1+1=2 #？%\n第二行 😀 \"引號\"\r\n從電腦貼來的"
        let url = ProblemReport.mailURL(body: words)
        XCTAssertEqual(url.scheme, "mailto")
        XCTAssertTrue(url.absoluteString.hasPrefix("mailto:sayit-support@googlegroups.com?subject="))
        XCTAssertFalse(url.absoluteString.contains("+"))
        let parts = url.absoluteString.components(separatedBy: "&body=")
        XCTAssertEqual(parts.count, 2)
        XCTAssertEqual(parts[1].removingPercentEncoding, "第一行 & 1+1=2 #？%\r\n第二行 😀 \"引號\"\r\n從電腦貼來的")
    }

    func testErrorKeepsOnlyStepCodeAndTime() throws {
        LastError.record("語音轉文字", status: 429, error: nil, defaults: defaults, at: Date(timeIntervalSince1970: 1000))
        XCTAssertEqual(LastError.latest(defaults), LastError(step: "語音轉文字", code: "HTTP 429", at: Date(timeIntervalSince1970: 1000)))
        let saved = try JSONSerialization.jsonObject(with: defaults.data(forKey: LastError.key)!) as! [String: Any]
        XCTAssertEqual(Set(saved.keys), ["step", "code", "at"])
    }

    func testSuccessAndCancelDoNotReplaceTheLastError() {
        XCTAssertNil(LastError.latest(defaults))
        LastError.record("語音轉文字", status: 500, error: nil, defaults: defaults)
        LastError.record("語音轉文字", status: 200, error: nil, defaults: defaults)
        LastError.record("語音轉文字", status: nil, error: URLError(.cancelled), defaults: defaults)
        LastError.record("語音轉文字", status: nil, error: CancellationError(), defaults: defaults)
        LastError.record("語音轉文字", status: 429, error: URLError(.cancelled), defaults: defaults)
        XCTAssertEqual(LastError.latest(defaults)?.code, "HTTP 500")
    }

    func testConnectionFailuresBecomeShortCodes() {
        LastError.record("語音轉文字", status: nil, error: URLError(.timedOut), defaults: defaults)
        XCTAssertEqual(LastError.latest(defaults)?.code, "逾時")
        LastError.record("語音轉文字", status: 200, error: URLError(.networkConnectionLost), defaults: defaults)
        XCTAssertEqual(LastError.latest(defaults)?.code, "連線失敗（-1005）")
        LastError.record("語音轉文字", status: 500, error: URLError(.networkConnectionLost), defaults: defaults)
        XCTAssertEqual(LastError.latest(defaults)?.code, "HTTP 500")
    }

    func testRejectedKeyCheckIsRecordedWithoutGroqsWords() async throws {
        LastError.shared?.removeObject(forKey: LastError.key)
        defer { LastError.shared?.removeObject(forKey: LastError.key) }
        _ = await GroqKeyValidation.validate("gsk_secret") { _ in (Data(#"{"error":{"message":"org_secret"}}"#.utf8), 403) }
        let saved = try XCTUnwrap(LastError.shared?.data(forKey: LastError.key))
        XCTAssertEqual(LastError.latest()?.step, "檢查 Groq 金鑰")
        XCTAssertEqual(LastError.latest()?.code, "HTTP 403")
        XCTAssertFalse(String(decoding: saved, as: UTF8.self).contains("secret"))
    }
}
