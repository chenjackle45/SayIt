import XCTest

final class PreviousWordDeletionTests: XCTestCase {
    func testChineseDeletesOneCharacter() {
        XCTAssertEqual(PreviousWordDeletion.count(in: "今天很好"), 1)
        XCTAssertEqual(PreviousWordDeletion.count(in: "abc中文"), 1)
    }

    func testASCIIAlphanumericRunStopsAtChineseWhitespaceOrPunctuation() {
        for (text, count) in [("abcXYZ123", 9), ("中文SayIt2", 6), ("abc def9", 4),
                              ("foo_bar", 3), ("can't", 1), ("abc，123", 3), ("123", 3)] {
            XCTAssertEqual(PreviousWordDeletion.count(in: text), count, text)
        }
    }

    func testWhitespaceRunIsASeparateDeletionIncludingNewlineAndFullWidthSpace() {
        XCTAssertEqual(PreviousWordDeletion.count(in: "中文abc \t\n　"), 4)
        XCTAssertEqual(PreviousWordDeletion.count(in: "\r\n"), 1) // Swift 視 CRLF 為一個 Character。
        XCTAssertEqual(PreviousWordDeletion.count(in: "　 \t"), 3)
        XCTAssertEqual(PreviousWordDeletion.count(in: "abc def"), 3)
    }

    func testPunctuationAndOtherGraphemesDeleteOneAtATime() {
        for text in ["hello！！", "中文，", "abc_", "abc'", "a👨‍👩‍👧‍👦", "e\u{301}", "abc１２", "abc1️⃣"] {
            XCTAssertEqual(PreviousWordDeletion.count(in: text), 1, text)
        }
    }

    func testUnavailableOrEmptyContextDeletesNothing() {
        XCTAssertEqual(PreviousWordDeletion.count(in: nil), 0)
        XCTAssertEqual(PreviousWordDeletion.count(in: ""), 0)
    }
}
