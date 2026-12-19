import XCTest

final class SyncPresentationTests: XCTestCase {
    func testTwentyThousandTerms() {
        let terms = (0..<20_000).map { IosDictionary.Term(term: "SayIt 詞庫\($0)", source: $0.isMultiple(of: 2) ? .manual : .auto) }
        let dictionary = IosDictionary(version: 1, terms: terms, omittedCount: 0, updatedAt: "")
        let opened = dictionary.search("", source: 0)
        XCTAssertEqual(opened[.manual]?.count, 10_000)
        XCTAssertEqual(opened[.auto]?.count, 10_000)
        let start = ContinuousClock.now
        let matches = dictionary.search("sayit 詞庫19999", source: 0)
        let elapsed = ContinuousClock.now - start
        print("20,000 筆詞庫搜尋：\(elapsed)")
        XCTAssertLessThan(elapsed, .seconds(1))
        XCTAssertEqual(matches, [.auto: [terms.last!]])
        XCTAssertEqual(dictionary.search("19999", source: 2), matches)
        XCTAssertTrue(dictionary.search("19999", source: 1).isEmpty)
        XCTAssertEqual(dictionary.search("19998", source: 1), [.manual: [terms[19998]]])
    }

    func testSourceAndReceiptMessages() {
        let scan = SyncSource.scan(UUID())
        XCTAssertEqual(SyncSource.iCloud.title, "iCloud（Mac）")
        XCTAssertEqual(scan.title, "掃碼（電腦）")
        XCTAssertTrue(scan.deleteHint.contains("只刪除這支 iPhone"))
        XCTAssertTrue(scan.updateHint.contains("重新掃碼"))
        XCTAssertTrue(SyncSource.iCloud.updateHint.contains("自動同步"))
        XCTAssertTrue(SyncSource.iCloud.deleteHint.contains("連 Mac 一起刪除"))
        var display = SyncPresentation()
        let receipt = SyncStore.Receipt(unverified: true, invalidPair: true, retained: [.openai, .gemini], provider: .openai)
        display.update(.saved(receipt, .lan))
        guard case .success(let saved, .lan) = display.result else { return XCTFail() }
        XCTAssertEqual(saved.notices, ["Groq 已儲存，尚未驗證（429）", "整理服務與模型配對無效，沿用原本的配對。",
                                      "OpenAI（同步的整理服務） 這次沒帶，沿用先前的金鑰。", "Google Gemini 這次沒帶，沿用先前的金鑰。"])
        XCTAssertEqual(SyncStore.Receipt(unverified: false, invalidPair: true, retained: [], provider: .transcriptionOnly).notices,
                       ["整理服務與模型配對無效，同步設定為只轉錄。"])
        XCTAssertTrue(SyncStore.Receipt(unverified: false, invalidPair: false, retained: [], provider: .groq).notices.isEmpty)
    }

    func testWaitingFallbackAndRotation() {
        var display = SyncPresentation()
        XCTAssertTrue(display.hint.contains("對準電腦"))
        display.update(.network(.connecting))
        XCTAssertTrue(display.hint.contains("Wi-Fi"))
        display.update(.network(.permissionNeeded))
        display.update(.progress(2, 30))
        XCTAssertTrue(display.canRetryLan)
        XCTAssertTrue(display.hint.contains("尚未取得區網權限"))
        XCTAssertEqual(display.received, 2)
        XCTAssertEqual(display.total, 30)
        display.update(.network(.reading))
        XCTAssertFalse(display.canRetryLan)
        XCTAssertTrue(display.hint.contains("漏掃"))
        display.update(.network(.failed))
        XCTAssertTrue(display.canRetryLan)
        XCTAssertEqual(display.hint, "連不上電腦。手機繼續對準螢幕，電腦會自動改成多張碼。")
        display.update(.network(.denied))
        XCTAssertTrue(display.canRetryLan)
        XCTAssertTrue(display.hint.contains("區網權限已關閉"))
        display.update(.rejected(.invalidData))
        display.update(.verifying)
        XCTAssertNil(display.warning)
        XCTAssertFalse(display.canRetryLan)
        XCTAssertTrue(display.hint.contains("確認金鑰"))
        display.update(.started)
        XCTAssertNil(display.network)
        XCTAssertFalse(display.verifying)
        XCTAssertEqual(display.received, 0)
        XCTAssertEqual(display.total, 0)
        display.update(.network(.denied))
        XCTAssertTrue(display.hint.contains("相同的 Wi-Fi"))
        XCTAssertNil(display.result)
    }

    func testRejectionThrottlePerKindAndSanitizedFailure() {
        var display = SyncPresentation()
        let start = ContinuousClock.now
        display.update(.rejected(.invalidHeader), now: start)
        XCTAssertTrue(display.warning!.contains("同步碼無效"))
        display.update(.started)
        XCTAssertNil(display.warning)
        display.update(.rejected(.invalidData), now: start)
        display.update(.rejected(.invalidHeader), now: start + .milliseconds(1999))
        XCTAssertTrue(display.warning!.contains("無法讀取資料"))
        display.update(.rejected(.invalidHeader), now: start + .seconds(2))
        XCTAssertTrue(display.warning!.contains("同步碼無效"))
        display.update(.failed(NSError(domain: "secret", code: 1)))
        guard case .failure(let message) = display.result else { return XCTFail() }
        XCTAssertEqual(message, "無法儲存設定，請解鎖 iPhone 後再試。")
        display.update(.failed(GroqTranscription.Failure(message: "Groq 拒絕")))
        guard case .failure("Groq 拒絕") = display.result else { return XCTFail() }
        display.update(.expired)
        guard case .failure("同步碼已逾時，請在電腦重新顯示。") = display.result else { return XCTFail() }
    }
}
