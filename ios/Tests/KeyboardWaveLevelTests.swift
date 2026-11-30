import XCTest

final class KeyboardWaveLevelTests: XCTestCase {
    func testWaveLevelFollowsVolume() {
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0), 0)
        XCTAssertGreaterThan(KeyboardPresentation.waveLevel(rms: 0.02), 0.3)
        XCTAssertLessThan(KeyboardPresentation.waveLevel(rms: 0.02), KeyboardPresentation.waveLevel(rms: 0.1))
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0.5), 1)
    }

    func testScrolledLevelsFillsEveryBarAfterReset() {
        // 重設後是空陣列：第一筆音量也要產生完整 26 格，否則只有最左一根會動。
        let first = KeyboardPresentation.scrolledLevels([], adding: 0.8, count: 26)
        XCTAssertEqual(first.count, 26)
        XCTAssertEqual(first.last, 0.8)
        XCTAssertEqual(first.dropLast().allSatisfy { $0 == 0 }, true)
        let second = KeyboardPresentation.scrolledLevels(first, adding: 0.3, count: 26)
        XCTAssertEqual(Array(second.suffix(2)), [0.8, 0.3])
        XCTAssertEqual(second.count, 26)
    }

    func testQuietSpeechIsVisible() {
        XCTAssertGreaterThan(KeyboardPresentation.waveLevel(rms: 0.01), 0.3)
    }
}
