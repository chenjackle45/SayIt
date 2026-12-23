import Foundation

/// 按下麥克風那一刻選起來、要用說的修改的字，連同它前後讀得到的字。只留在記憶體，不寫檔。
struct EditTarget: Equatable {
    let text, before, after: String
}

enum SelectionReading: Equatable {
    case none
    /// 系統太長時只給頭尾，中間用兩個半形空格接起來。拿去取代會刪掉沒讀到的字。
    case incomplete
    case complete(EditTarget)

    init(selected: String?, before: String?, after: String?) {
        let text = selected ?? ""
        if text.isEmpty { self = .none }
        else if text.contains("  ") { self = .incomplete }
        else { self = .complete(EditTarget(text: text, before: before ?? "", after: after ?? "")) }
    }

    static let incompleteMessage = "這段讀不完整，請一次只選一段"
}

/// 把選取的字換成改好的字。寫完要讀回確認才算數；之後同一個樣子還在，才能復原。
struct EditReplacement: Equatable {
    static let unconfirmedMessage = "看不到有沒有寫完，請先檢查；錄音還留著"

    let document: UUID
    /// 寫入當下被蓋掉的字，不一定是按麥克風時選的。
    let target: EditTarget
    let result: String

    /// 前文可能只給靠近游標的一段，所以比尾端。如果少收幾個字也會讀到一樣的內容（前文和結果有重複的字），
    /// 就不能算寫完：復原是照字數往前刪的，會刪到原本的字。
    func isWritten(document: UUID?, selected: String?, before: String?, after: String?) -> Bool {
        guard document == self.document, (selected ?? "").isEmpty, (after ?? "") == target.after else { return false }
        let expected = Array(target.before + result), result = result.count
        // 結果的開頭跟前一個字合成一個字時，往前刪會連原本的字一起刪掉
        guard expected.count == target.before.count + result else { return false }
        var seen = Array(before ?? "")
        // 網頁輸入框會在這一段前面多給一個換行和一個空格
        if seen.starts(with: "\n ") { seen.removeFirst(2) }
        func matches(cutting count: Int) -> Bool { expected.dropLast(count).suffix(seen.count).elementsEqual(seen) }
        return matches(cutting: 0) && !(0..<result).contains { matches(cutting: $0 + 1) }
    }

    /// 寫入後系統先假設成功，被拒收時約 50 毫秒內更正，所以等一下再讀。App 收下後自己截短時不會更正，
    /// 要把游標退一格再移回來，才讀得到真的內容（iOS 27.3 模擬器量測）。沒查出來的話，復原會多刪到前面的字。
    @MainActor func confirm(moveCursor: (Int) -> Void, isWritten: () -> Bool) async -> Bool {
        try? await Task.sleep(for: .milliseconds(200))
        guard isWritten() else { return false }
        for step in [-1, 1] {
            moveCursor(step)
            try? await Task.sleep(for: .milliseconds(200))
        }
        return isWritten()
    }

    /// 呼叫前先確認 `isWritten`。鍵盤不能設定選取範圍，只能把改好的字一個一個往前刪，再寫回原文。
    func undo(delete: () -> Void, insert: (String) -> Void) {
        for _ in result { delete() }
        insert(target.text)
    }
}
