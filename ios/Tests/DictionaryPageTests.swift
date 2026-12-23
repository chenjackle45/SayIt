#if os(iOS)
import SwiftUI
import XCTest

/// 真的把詞庫頁畫出來比對畫素，只看畫面上有沒有字。
@MainActor
final class DictionaryPageTests: XCTestCase {
    private let manual = ["Groq", "Acme", "Notion"]
    private let auto = ["Tauri", "Pinia", "Kahlo", "Vitest"]

    private func dictionary(manual: [String], auto: [String]) -> IosDictionary {
        IosDictionary(version: 1, terms: manual.map { .init(term: $0, source: .manual) } + auto.map { .init(term: $0, source: .auto) },
                      omittedCount: 0, updatedAt: "2026-12-23T07:00:00Z")
    }

    private func page(_ dictionary: IosDictionary) -> (model: AppModel, view: UIView) {
        let model = AppModel()
        model.phoneVocabulary = PhoneVocabulary()
        model.dictionary = dictionary
        let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 402, height: 1200))
        let host = UIHostingController(rootView: DictionaryView(model: model))
        window.rootViewController = host
        window.isHidden = false
        addTeardownBlock { @MainActor in window.isHidden = true }
        return (model, host.view)
    }

    /// 測試沒有 App 外殼，`drawHierarchy` 只會得到整頁空白，所以直接畫圖層。
    private func pixels(_ view: UIView) -> Data? {
        RunLoop.main.run(until: Date(timeIntervalSinceNow: 0.3))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(bounds: view.bounds, format: format)
            .image { view.layer.render(in: $0.cgContext) }.pngData()
    }

    func testEveryWordIsDrawnWhenBothKindsExist() {
        let original = pixels(page(dictionary(manual: manual, auto: auto)).view)
        XCTAssertEqual(original, pixels(page(dictionary(manual: manual, auto: auto)).view), "同樣的詞庫，畫面要一樣")
        for word in manual + auto {
            let replace = { (words: [String]) in words.map { $0 == word ? "WWWWWW" : $0 } }
            XCTAssertNotEqual(original, pixels(page(dictionary(manual: replace(manual), auto: replace(auto))).view), "換掉「\(word)」畫面沒變，這一列是空白")
        }
    }

    func testListFollowsWhenShownWordsChange() {
        let onlyAuto = dictionary(manual: [], auto: auto)
        let (model, view) = page(dictionary(manual: manual, auto: auto))
        let before = pixels(view)
        model.dictionary = onlyAuto
        let after = pixels(view)
        XCTAssertNotEqual(before, after)
        XCTAssertEqual(after, pixels(page(onlyAuto).view), "剩下自動學的詞時，畫面要跟重新打開一樣")
    }
}
#endif
