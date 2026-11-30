import XCTest

final class KeyboardOnboardingTests: XCTestCase {
    func testFullAccessShowsHistoricalConfirmationTimeOrUnconfirmed() {
        XCTAssertEqual(KeyboardOnboarding.fullAccessMessage(.success(nil)), "尚未確認")
        XCTAssertEqual(KeyboardOnboarding.fullAccessMessage(.success("2026-11-30T06:30:00Z"),
                                                              timeZone: TimeZone(identifier: "Asia/Taipei")!),
                       "上次確認：已開（2026/11/30 14:30）")
        XCTAssertEqual(KeyboardOnboarding.localTime("不是時間"), "不是時間")
    }

    func testFailedConfirmationReadDoesNotClaimUnconfirmed() {
        XCTAssertEqual(KeyboardOnboarding.fullAccessMessage(.failure(SharedKeychain.Failure(status: -25308))),
                       "無法讀取上次確認：Keychain OSStatus=-25308")
    }
}
