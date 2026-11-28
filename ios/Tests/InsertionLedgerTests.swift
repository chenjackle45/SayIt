import XCTest

final class InsertionLedgerTests: XCTestCase {
    func testRepeatedInsertConsumesOnlyOnce() {
        var ledger = InsertionLedger()
        let id = UUID()
        ledger.begin(id: id)
        ledger.receive(id: id, text: "測試")

        XCTAssertEqual(ledger.consume(id: id), "測試")
        XCTAssertNil(ledger.consume(id: id))
        ledger.receive(id: id, text: "重送結果")
        XCTAssertNil(ledger.consume(id: id))
    }

    func testCancelledLateResultCannotBeConsumed() {
        var ledger = InsertionLedger()
        let id = UUID()
        ledger.begin(id: id)
        ledger.cancel()
        ledger.receive(id: id, text: "晚到結果")

        XCTAssertNil(ledger.consume(id: id))
    }

    func testNewResultReplacesOldResult() {
        var ledger = InsertionLedger()
        let oldID = UUID()
        let newID = UUID()
        ledger.begin(id: oldID)
        ledger.receive(id: oldID, text: "舊結果")
        ledger.begin(id: newID)

        XCTAssertNil(ledger.consume(id: newID))
        ledger.receive(id: newID, text: "新結果")
        ledger.receive(id: oldID, text: "晚到舊結果")
        XCTAssertNil(ledger.consume(id: oldID))
        XCTAssertEqual(ledger.consume(id: newID), "新結果")
    }

    func testCancelClearsReadyResultAndAllowsNewRequest() {
        var ledger = InsertionLedger()
        let oldID = UUID()
        let newID = UUID()
        ledger.begin(id: oldID)
        ledger.receive(id: oldID, text: "取消前結果")
        ledger.cancel()
        XCTAssertNil(ledger.consume(id: oldID))

        ledger.begin(id: newID)
        ledger.receive(id: oldID, text: "取消後晚到結果")
        ledger.receive(id: newID, text: "重新開始")
        XCTAssertEqual(ledger.consume(id: newID), "重新開始")
    }
}
