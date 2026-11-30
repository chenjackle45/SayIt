import XCTest

final class KeyboardWaveLevelTests: XCTestCase {
    func testWaveLevelFollowsVolume() {
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0), 0)
        XCTAssertGreaterThan(KeyboardPresentation.waveLevel(rms: 0.02), 0.3)
        XCTAssertLessThan(KeyboardPresentation.waveLevel(rms: 0.02), KeyboardPresentation.waveLevel(rms: 0.1))
        XCTAssertEqual(KeyboardPresentation.waveLevel(rms: 0.5), 1)
    }

    func testEnvelopeIsFixedSymmetricAndPeaksInMiddle() {
        // 原地波形：同樣格數永遠同一個輪廓，左右對稱、中間最高、兩端最低但不為 0。
        let shape = KeyboardPresentation.waveEnvelope(count: 26)
        XCTAssertEqual(shape.count, 26)
        XCTAssertEqual(shape, KeyboardPresentation.waveEnvelope(count: 26))
        for index in 0..<13 { XCTAssertEqual(shape[index], shape[25 - index], accuracy: 1e-9) }
        XCTAssertGreaterThan(shape[12], shape[0])
        XCTAssertGreaterThan(shape[0], 0)
        XCTAssertLessThanOrEqual(shape.max()!, 1)
    }

    func testFollowIsFrameRateIndependentAndAsymmetric() {
        // 同樣經過 0.1 秒：60 幀跑 6 次、120 幀跑 12 次，結果要幾乎一樣。
        var at60 = 0.0, at120 = 0.0
        for _ in 0..<6 { at60 = KeyboardPresentation.followLevel(current: at60, target: 1, elapsed: 1.0 / 60) }
        for _ in 0..<12 { at120 = KeyboardPresentation.followLevel(current: at120, target: 1, elapsed: 1.0 / 120) }
        XCTAssertEqual(at60, at120, accuracy: 1e-9)
        // 變大比變小快：0.1 秒內上升超過一半，落下不到一半。
        XCTAssertGreaterThan(at60, 0.5)
        let fall = KeyboardPresentation.followLevel(current: 1, target: 0, elapsed: 0.1)
        XCTAssertGreaterThan(fall, 0.5)
        XCTAssertEqual(KeyboardPresentation.followLevel(current: 0.4, target: 0.4, elapsed: 0.016), 0.4)
    }

    func testBarsAreMirroredStayInPlaceAndRestWhenSilent() {
        for time in [0.0, 0.37, 1.9] {
            let bars = KeyboardPresentation.waveBars(level: 0.8, time: time, count: 26, reduceMotion: false)
            for index in 0..<13 { XCTAssertEqual(bars[index], bars[25 - index], accuracy: 1e-9) }
            XCTAssertLessThanOrEqual(bars.max()!, 1)
        }
        XCTAssertNotEqual(KeyboardPresentation.waveBars(level: 0.8, time: 0, count: 26, reduceMotion: false),
                          KeyboardPresentation.waveBars(level: 0.8, time: 0.2, count: 26, reduceMotion: false))
        XCTAssertEqual(KeyboardPresentation.waveBars(level: 0, time: 0.5, count: 26, reduceMotion: false).max(), 0)
        XCTAssertEqual(KeyboardPresentation.waveBars(level: 0.8, time: 0.5, count: 26, reduceMotion: true),
                       KeyboardPresentation.waveEnvelope(count: 26).map { $0 * 0.8 })
    }

    func testQuietSpeechIsVisible() {
        XCTAssertGreaterThan(KeyboardPresentation.waveLevel(rms: 0.01), 0.3)
    }
}
