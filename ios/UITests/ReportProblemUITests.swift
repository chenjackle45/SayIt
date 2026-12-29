import XCTest

/// 關於 → 回報問題：看得到會附的資料、可以關掉；沒有郵件 App 時給信箱，寫的字還在。
final class ReportProblemUITests: XCTestCase {
    @MainActor func testReportPageListsDataAndKeepsWordsWithoutMailApp() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-appOnboardingCompleted", "YES"]
        app.launch()
        XCTAssertTrue(app.buttons["設定"].waitForExistence(timeout: 30))
        app.buttons["設定"].tap()
        let about = app.buttons.matching(NSPredicate(format: "label BEGINSWITH '關於'")).firstMatch
        XCTAssertTrue(about.waitForExistence(timeout: 10))
        about.tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH '回報問題'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["會一起附上這些資料"].waitForExistence(timeout: 10))

        let phone = app.switches.matching(NSPredicate(format: "label BEGINSWITH '手機'")).firstMatch
        XCTAssertEqual(phone.value as? String, "1")
        phone.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
        XCTAssertEqual(phone.value as? String, "0")

        let words = app.textFields.firstMatch.exists ? app.textFields.firstMatch : app.textViews.firstMatch
        words.tap()
        words.typeText("test words")
        app.swipeUp()
        app.buttons["看完整內容並寄出"].tap()
        guard app.alerts["打不開郵件 App"].waitForExistence(timeout: 10) else {
            throw XCTSkip("這台有郵件 App，驗不到打不開的情況")
        }
        XCTAssertTrue(app.alerts.staticTexts.matching(NSPredicate(format: "label CONTAINS 'sayit-support@googlegroups.com'")).firstMatch.exists)
        app.alerts.buttons["好"].tap()
        XCTAssertEqual(words.value as? String, "test words")
    }
}
