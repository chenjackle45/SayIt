import XCTest

final class KeyboardWaveLevelTests: XCTestCase {
    func testWaveLevelFollowsVolume() {
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0), 0)
        XCTAssertGreaterThan(KeyboardPresentation.waveLevel(rms: 0.02), 0.3)
        XCTAssertLessThan(KeyboardPresentation.waveLevel(rms: 0.02), KeyboardPresentation.waveLevel(rms: 0.1))
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0.5), 1)
    }
}
