const {readFileSync} = require('node:fs');
const {execFileSync} = require('node:child_process');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');

const read = file => readFileSync(path.join(__dirname, '..', file), 'utf8');
const view = read('App/MainAppView.swift');
const surface = read('Keyboard/KeyboardSurface.swift');
const controller = read('Keyboard/KeyboardViewController.swift');

test('只有主 App 註冊 sayit，冷啟動與引導沿用根頁', () => {
  assert.match(read('project.yml').split('  SayItKeyboard:')[0], /CFBundleURLTypes:\s*- CFBundleURLSchemes: \[sayit\]/);
  assert.match(read('App/Info.plist'), /CFBundleURLSchemes<\/key>\s*<array>\s*<string>sayit<\/string>/);
  assert.doesNotMatch(read('Keyboard/Info.plist'), /CFBundleURLTypes/);
  assert.match(view, /if onboardingCompleted \{ main \}\s*else \{ OnboardingView/);
  assert.match(view, /@State private var homeID = UUID\(\)/);
  assert.match(view, /NavigationStack \{[^]*?\n        \}\s*\.id\(homeID\)/);
  assert.match(view, /if selection == 0 \{ RecordsView/);
});

test('圖示短按走 Action，長按留給實驗，預覽忽略短按', () => {
  assert.match(surface, /enum Action \{[^}]*\bopenApp\b/);
  assert.match(surface, /brand.accessibilityLabel = "開啟 SayIt"/);
  assert.match(surface, /brand.addAction\(UIAction \{ \[weak self\] _ in self\?\.onAction\?\(\.openApp\) \}, for: \.touchUpInside\)/);
  assert.match(surface, /brand.addGestureRecognizer\(UILongPressGestureRecognizer.*showExperiment/);
  const preview = read('App/KeyboardPreview.swift').split('surface.onAction =')[1].split('surface.render')[0];
  assert.match(preview, /default: break/);
  assert.doesNotMatch(preview, /openApp|\.open\(/);
});

// 在 macOS 執行原本的 Swift 回呼，以替身隔離 UIKit 和使用者資料。
for (const experiment of [false, true]) {
  test('設定、詳情、詞庫回首頁，拒絕其他 URL；找不到或開啟失敗仍可再按，實驗=' + experiment, () => {
    const route = view.match(/\.onOpenURL (\{ url in[^]*?\n        \})/);
    const open = controller.match(/case \.openApp:\n([^]*?)\n        case /);
    assert.ok(route && open);
    const input = `
import Foundation
func check(_ passed: Bool, line: Int = #line) { if !passed { print("斷言失敗，第 \\(line) 行"); exit(1) } }
var onboardingCompleted = false
var selection = 1
var homeID = UUID()
let route: (URL) -> Void = ${route[1]}
let original = homeID
route(URL(string: "sayit://open")!)
check(homeID == original && selection == 1)
onboardingCompleted = true
for url in ["other://open", "sayit://other", "sayit://open/", "sayit://open?x", "sayit://open#x", "sayit://user@open", "sayit://OPEN"] {
    route(URL(string: url)!)
    check(homeID == original && selection == 1)
}
for tab in [0, 0, 1] {
    selection = tab
    let before = homeID
    route(URL(string: "sayit://open")!)
    check(homeID != before && selection == 0)
}
class UIResponder { var next: UIResponder? }
class UIApplication: UIResponder {
    var calls = 0
    func open(_ url: URL, options: [String: Any], completionHandler: (Bool) -> Void) {
        check(url.absoluteString == "sayit://open" && options.isEmpty)
        calls += 1
        completionHandler(calls == 2)
    }
}
class Keyboard: UIResponder {
    func tap() {
${open[1]}
    }
}
let keyboard = Keyboard(), app = UIApplication()
let middle = UIResponder()
keyboard.tap()
keyboard.next = middle
middle.next = app
keyboard.tap()
keyboard.tap()
check(app.calls == 2)
`;
    const output = execFileSync('swift', [...(experiment ? ['-D', 'SAYIT_EXPERIMENT'] : []), '-'],
      {input, encoding: 'utf8', timeout: 30000});
    assert.equal(output, experiment ? '開啟 SayIt：找不到 UIApplication\n開啟 SayIt：失敗\n開啟 SayIt：成功\n' : '');
  });
}
