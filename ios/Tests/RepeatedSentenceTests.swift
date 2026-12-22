import XCTest

final class RepeatedSentenceTests: XCTestCase {
    private struct Case: Decodable { let name, text, expected: String; let durationMs: Int }

    func testSharedCases() throws {
        let cases = try JSONDecoder().decode([Case].self, from: syncFixture("repeated-sentence"))
        XCTAssertFalse(cases.isEmpty)
        for item in cases {
            XCTAssertEqual(RepeatedSentence.drop(item.text, recordingDurationMs: item.durationMs), item.expected, item.name)
        }
    }
}
