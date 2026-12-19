const {readFileSync} = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const read = file => readFileSync(path.join(__dirname, 'app/src/main/java/tw/jackle/sayit', file + '.kt'), 'utf8');

test('左上標誌透過鍵盤服務送出獨立的首頁 Intent', () => {
  const view = read('ime/SayItKeyboardView');
  assert.match(view, /brandButton.contentDescription = "開啟 SayIt"/);
  assert.match(view, /fun onOpenApp\(\)/);
  assert.match(view, /brandButton.setOnClickListener \{ callbacks.onOpenApp\(\) \}/);
  assert.match(read('ime/SayItInputMethodService'), /override fun onOpenApp\(\) \{\s*startActivity\(Intent\(this, MainActivity::class.java\).apply \{\s*action = MainActivity.ACTION_HOME\s*addFlags\(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP\)/);
});

test('冷啟動由首頁分流引導，設定和記錄詳情收到新 Intent 退回既有首頁，每次只處理一次', () => {
  const activity = read('MainActivity');
  assert.match(activity, /const val ACTION_HOME = "tw.jackle.sayit.HOME"/);
  assert.match(activity, /private var homeRequested by mutableStateOf\(false\)/);
  assert.match(activity, /override fun onNewIntent[^}]*homeRequested = intent.action == ACTION_HOME\s*syncRequested = requestsSync\(intent.action, intent.flags\)\s*keySettingsRequested = intent.action == ACTION_GROQ_SETTINGS/);
  assert.match(activity, /LaunchedEffect\(homeRequested\) \{\s*if \(homeRequested\) \{\s*(?:\/\/[^\n]*\s*)?session.close \{ nav.popBackStack\("home", inclusive = false\) \}\s*homeRequested = false/);
  assert.match(activity, /startDestination = "home"\) \{\s*composable\("home"\) \{\s*if \(!state.onboardingCompleted\) \{\s*OnboardingScreen[^}]*\} else \{\s*HomeScreen/);
});
