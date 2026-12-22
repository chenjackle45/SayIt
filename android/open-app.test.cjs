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
  assert.match(activity, /override fun onNewIntent[^}]*homeRequested = intent.action == ACTION_HOME\s*syncRequested = requestsSync\(intent.action, intent.flags\)\s*settingsRoute = settingsDestination\(intent.action\)/);
  assert.match(activity, /ACTION_GROQ_SETTINGS -> "settings\/transcription\?rejected=true"/);
  assert.match(activity, /LaunchedEffect\(homeRequested\) \{\s*if \(homeRequested\) \{\s*(?:\/\/[^\n]*\s*)?session.close \{ nav.popBackStack\("home", inclusive = false\) \}\s*homeRequested = false/);
  assert.match(activity, /startDestination = "home"\) \{\s*composable\("home"\) \{\s*if \(!state.onboardingCompleted\) \{\s*OnboardingScreen\((?:[^{}]|\{[^{}]*\})*\)\s*\} else \{\s*HomeScreen/);
});

test('整理方式單選，草稿不跟同步刷新，儲存按鈕獨立於捲動文字框', () => {
  const view = read('ui/SettingsScreens');
  const controller = read('ui/AppViewModel');
  for (const field of ['selectedPrompt', 'hasSyncedPrompt', 'localCustomPrompt']) {
    assert.ok(controller.includes(`${field} = prefs.${field},`));
  }
  assert.match(controller, /return promptDraft \?: prompts.beginCustomPrompt\(app.preferences\).also \{ refresh\(\) \}/);
  assert.match(controller, /promptDraft = null\s*app.preferences.selectedPrompt = preset\s*refresh\(\)/);
  assert.match(controller, /promptDraft = null\s*app.preferences.saveCustomPrompt\(text\)\s*refresh\(\)/);
  assert.match(view, /if \(state.enhancementEnabled\) \{\s*SectionHeader\("整理方式"\)/);
  assert.match(view, /if \(state.hasSyncedPrompt\) listOf\(null\) \+ PromptPreset.entries else PromptPreset.entries/);
  assert.match(view, /preset\?\.displayName \?: "跟電腦一致"/);
  assert.match(view, /preset\?\.subtitle \?: "使用電腦上的整理設定"/);
  assert.match(view, /if \(preset == PromptPreset.CUSTOM\) customPromptDraft = controller.beginCustomPrompt\(\)\s*else controller.setPromptPreset\(preset\)/);
  assert.match(view, /RadioButton\(selected = state.selectedPrompt == preset/);
  assert.match(view, /var customPromptDraft by rememberSaveable \{ mutableStateOf<String\?>\(null\)/);
  assert.match(view, /customPromptDraft\?\.let \{ draft ->\s*AlertDialog\(\s*onDismissRequest = \{ customPromptDraft = null \}/);
  assert.match(view, /value = draft,\s*onValueChange = \{\s*customPromptDraft = it\s*controller.promptDraft = it/);
  assert.match(view, /minLines = 8,\s*maxLines = 12/);
  assert.match(view, /if \(draft.promptTooLong\) Text\("自訂指示超過 20,000 字元，請縮短後再儲存。"/);
  assert.match(view, /confirmButton = \{\s*TextButton\(enabled = canSavePrompt\(draft, state.localCustomPrompt\), onClick = \{\s*controller.setCustomPrompt\(draft\)\s*customPromptDraft = null\s*controller.showMessage\("已儲存自訂整理指示"\)/);
});
