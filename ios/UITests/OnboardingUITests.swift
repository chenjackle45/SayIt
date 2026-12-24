import XCTest

final class OnboardingUITests: XCTestCase {
    /// 鍵盤加好了，跳出來的卻是系統鍵盤：教人切到 SayIt 的那句話和兩顆按鈕都要完整露在鍵盤上方。
    @MainActor func testHowToSwitchKeyboardStaysVisibleWhenSystemKeyboardAppears() {
        let app = XCUIApplication()
        app.launchArguments = ["-appOnboardingCompleted", "NO", "-AppleKeyboards", "(\"tw.jackle.sayit.keyboard\")"]
        addTeardownBlock { @MainActor in XCUIDevice.shared.orientation = .portrait }
        for (name, orientation) in [("直向", UIDeviceOrientation.portrait), ("橫向", .landscapeLeft)] {
            XCUIDevice.shared.orientation = orientation
            app.launch()
            app.buttons["開始設定（約 1 分鐘）"].tap()
            // 模擬器真的加過 SayIt 時跳出來的會是 SayIt，這條就驗不到；先清除模擬器再跑
            let keyboard = app.keyboards.firstMatch
            guard keyboard.waitForExistence(timeout: 30) else { XCTFail("\(name)：系統鍵盤沒有跳出來"); continue }
            sleep(3)  // 等版面停下來
            let window = app.windows.firstMatch.frame
            XCTAssertEqual(window.width > window.height, orientation != .portrait, "\(name)：畫面沒有轉向")

            let hint = app.staticTexts.matching(NSPredicate(format: "label CONTAINS '長按地球鍵'")).firstMatch
            var top = window.minY
            for (part, element) in [("說明", hint), ("打開設定", app.buttons["打開設定"]), ("先略過完整取用", app.buttons["先略過完整取用"])] {
                guard element.exists, element.isHittable else { XCTFail("\(name)：看不到「\(part)」"); continue }
                XCTAssertGreaterThanOrEqual(element.frame.minY, top, "\(name)：「\(part)」上緣被擋住")
                XCTAssertLessThanOrEqual(element.frame.maxY, keyboard.frame.minY, "\(name)：「\(part)」被鍵盤擋住")
                top = element.frame.maxY
            }
        }
    }
}
