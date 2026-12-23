// 僅檢查原生接線，行為由 Shared XCTest 與 iPhone 驗收。
const {readFileSync} = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');

const read = file => readFileSync(path.join(__dirname, '..', file), 'utf8');
const scanner = read('App/SyncView.swift');
const controller = read('Keyboard/KeyboardViewController.swift');

test('相機新增與原位置更新都重新讀碼，取消與離頁都中止接收', () => {
  for (const event of ['didAdd', 'didUpdate']) {
    assert.match(scanner, new RegExp(event + String.raw` (\w+): [^{]+\{\s*read\(\1\)`));
  }
  assert.match(scanner, /code\.payloadStringValue\s*\{\s*receive\?\(payload\)/);
  assert.match(scanner, /becameUnavailableWithError[^{]+\{\s*unavailable\?\(\)/);
  assert.match(scanner, /onBack: session\.stop/);
  assert.match(scanner, /\.onDisappear\s*\{\s*session\.stop\(\)/);
  assert.match(scanner, /receiver\?\.cancel\(\)/);
  assert.match(scanner, /controller\.stopScanning\(\)/);
  for (const file of [scanner, read('Shared/SyncReceiver.swift'), read('Shared/SyncBundle.swift'), read('Shared/SyncLan.swift')]) {
    assert.doesNotMatch(file, /\b(print|debugPrint|NSLog|Logger|UIPasteboard|UserDefaults)\b/);
  }
});

test('主 App 的設定路徑都走共用寫法，不寫死只有舊版系統才對的路徑', () => {
  for (const file of ['App/OnboardingView.swift', 'App/SettingsView.swift']) {
    assert.match(read(file), /KeyboardPresentation\.appSettingsPath\("鍵盤/);
    assert.doesNotMatch(read(file), /設定 › SayIt/);
  }
});

test('鍵盤不直接讀輸入框編號：輸入框被收走時系統回傳空值，直接讀會當掉', () => {
  assert.doesNotMatch(controller, /(?<!KeyboardPresentation)\.\s*documentIdentifier\b/);
});

test('兩個同步入口與手動設定保留，詞庫列表延遲建立', () => {
  assert.match(read('App/SettingsView.swift'), /SyncView\(model: model\)/);
  assert.match(read('App/OnboardingView.swift'), /SyncView\(model: model, onboarding: true\)/);
  assert.match(scanner, /返回手動設定/);
  assert.match(scanner, /手動設定金鑰/);
  assert.match(scanner, /retryLan\(\)/);
  assert.match(read('App/MainAppView.swift').split('struct DictionaryView:')[1], /LazyVStack/);
});

test('主 App、鍵盤及實驗面板不得直接存取可同步的鑰匙圈帳號', () => {
  for (const file of [read('App/AppModel.swift'), controller, read('Keyboard/KeyboardExperiment.swift')]) {
    assert.doesNotMatch(file, /(?:keychain|SharedKeychain\(\))\.(?:read|write|delete)\((?!\.fullAccessLastConfirmed\)|account\))/);
    assert.doesNotMatch(file, /read: (?:self\.)?keychain\.read/);
  }
});

test('錄音檔、重送、上傳與整理共用固定來源，整理按來源決定是否保留原檔', () => {
  assert.match(controller, /recording\.begin\(id: id, source: source/);
  assert.match(controller, /prepare\(\.retry\(file\), selection: recording\.editTarget/);
  assert.match(controller, /guard request\.prompt == nil else \{ render\(\); return \}/);
  assert.match(controller, /if try request\.answer\(agreed\) \{ resume\(request\) \}/);
  assert.match(controller, /read: speech\.read, network: network, snapshot: speech\.transcriptionSnapshot/);
  assert.match(controller, /try speech\.read\(account\)[^}]*\}\s*catch \{ readFailure = error/);
  assert.match(controller, /process\(raw: text, snapshot: speech\.snapshotResult,/);
  assert.match(controller, /if let readFailure, speech\.shouldPreserveRecording\(after: readFailure\) \{\s*self\.recording\.preserve\(\)[^}]*return\s*\}[^]*?self\.recording\.receive\(id: id, text: result\.text/);
});

test('授權失敗或離頁不啟動相機，失去相機立即中止，重試不重建接收器', () => {
  assert.match(scanner, /guard DataScannerViewController\.isSupported else \{\s*display\.result = \.failure\("這台裝置無法掃碼，請手動設定金鑰"\)\s*return\s*\}\s*guard await AVCaptureDevice\.requestAccess\(for: \.video\),\s*DataScannerViewController\.isAvailable else/);
  assert.match(scanner, /if DataScannerViewController\.isSupported \{ Button\("前往設定", action: model\.openSettings\) \}/);
  assert.match(scanner, /guard !Task\.isCancelled else \{ return \}\s*let camera = VisionScanner/);
  assert.match(scanner, /self\.receive = receive\s*controller\.delegate = self/);
  assert.match(scanner, /try controller\.startScanning\(\) \}\s*catch \{ unavailable\?\(\)/);
  assert.match(scanner, /camera\.unavailable = [^}]*self\?\.stop\(\)/);
  assert.match(scanner, /receive = nil\s*controller\.delegate = nil/);
  assert.match(scanner, /receiver = nil\s*scanner = nil/);
  assert.match(scanner, /if display\.canRetryLan \{[^]*?session\.receiver\?\.retryLan\(\)/);
  assert.match(read('App/SettingsView.swift'), /onBack\?\(\); dismiss\(\)/);
});

test('同步提示、入口與成功後刷新', () => {
  assert.match(scanner, /if scanning \{\s*scanningView/);
  assert.match(scanner, /if !display\.requiresPin && display\.total > 0 && !display\.verifying \{\s*ProgressView/);
  assert.match(scanner, /if display\.enteringPin[^]*?retryLan\(pin: \$0\)/);
  assert.match(scanner, /SecureField[^]*?keyboardType\(\.numberPad\)[^]*?prefix\(4\)[^]*?disabled\(pin.count != 4\)/);
  assert.match(scanner, /if display\.legacyLan[^]*?此電腦版本未使用確認碼/);
  assert.match(scanner, /if let warning = display\.warning \{ Text\(warning\)/);
  assert.match(scanner, /if case \.saved = event \{ model\.refresh\(\)/);
  assert.match(scanner, /if onboarding \{ Button\("返回手動設定"/);
  const onboarding = read('App/OnboardingView.swift');
  assert.match(onboarding, /SyncView\(model: model, onboarding: true\)[^]*?}\.disabled\(savingKey\)\s*if model\.keyStatuses/);
  const reset = onboarding.match(/\.onChange\(of: model\.source\)\s*\{([^}]*)\}/)?.[1] ?? '';
  for (const assignment of ['editsKey = false', 'apiKey = ""', 'keyResult = nil', 'keyError = ""']) {
    assert.ok(reset.includes(assignment), assignment);
  }
  assert.match(onboarding, /if let source = model\.source \{ note\("目前使用的資料來源是\\\(source\.title\)。"\) \}\s*else \{ note\(model\.syncError\) \}/);
});

test('來源讀取失敗不顯示過期狀態，只轉錄不警告缺整理金鑰', () => {
  const model = read('App/AppModel.swift');
  assert.match(model, /let current = try store\.source\(\)\s*source = current\s*hasScan = try store\.hasScan\(\)\s*for provider in EnhancementProvider\.allCases[^]*?settings = try [^\n]*effectiveSettings[^\n]*[^]*?dictionary = try IosSyncedSettings\.dictionary[^]*?catch \{\s*source = nil/);
  assert.match(model, /catch \{\s*source = nil\s*hasScan = false/);
  assert.match(model, /guard let source else [^\n]+\s*consent = try store\.read\(\.consent, expecting: source\)/);
  assert.match(model, /hasScan = false\s*keyStatuses = \[:\]\s*settings = nil\s*dictionary = nil\s*syncProblems\.append\("無法讀取資料來源，請解鎖後重試。"\)/);
  assert.ok(model.includes('if let source { syncProblems.append("無法讀取\\(source.title)的傳送同意：\\(error.localizedDescription)") }'));
  const settings = read('App/SettingsView.swift');
  assert.match(settings, /"掃碼（電腦）"\)\.tag\(true\)\.disabled\(!model\.hasScan\)/);
  assert.match(settings, /provider != \.transcriptionOnly && model\.keyStatuses/);
  assert.match(settings, /settings\.provider != \.transcriptionOnly, model\.keyStatuses/);
  assert.match(settings, /if settings\.provider != \.transcriptionOnly \{\s*AppRow\(title: "AI 整理"/);
  assert.match(settings, /settings\.provider != \.transcriptionOnly \{\s*AppRow\(title: "文字 → AI 整理"/);
  assert.match(read('App/OnboardingView.swift'), /provider != \.transcriptionOnly \{\s*AppRow\(title: "整理指示"/);
  assert.match(read('App/MainAppView.swift'), /provider != \.transcriptionOnly, model\.keyStatuses/);
});

test('資料來源讀不到時說明原因，停用金鑰編輯、儲存、刪除與確認', () => {
  const settings = read('App/SettingsView.swift');
  assert.match(settings, /model\.source\?\.title \?\? "目前讀不到資料來源，暫時無法修改金鑰"/);
  assert.match(settings, /Picker\("服務".*\s*\.disabled\(model\.source == nil\)/);
  assert.match(settings, /SecureField\("貼上金鑰".*\s*\.disabled\(model\.source == nil\)/);
  assert.match(settings, /Button\("儲存金鑰".*\s*\.disabled\(model\.source == nil \|\| apiKey\.trimmingCharacters\(in: \.whitespacesAndNewlines\)\.isEmpty\)/);
  assert.match(settings, /Button \{ confirmsDelete = true \}.*model\.source\?\.deleteHint.*\s*\.disabled\(model\.source == nil\)/);
  assert.match(settings, /Button\("刪除金鑰".*model\.deleteKey\(provider\) \}\s*\.disabled\(model\.source == nil\)/);
});

test('重送只取待送檔，首錄仍檢查環境，回答後清掉舊提問', () => {
  assert.match(controller, /guard let file = recording\.audioURL, recording\.pendingDuration != nil else/);
  assert.match(controller, /if case \.record = action, issue != nil \{ render\(\); return \}/);
  assert.match(controller, /guard var request = speech else \{ return \}\s*speech = nil/);
  const surface = read('Keyboard/KeyboardSurface.swift');
  assert.match(surface, /pendingDuration != nil && prompt == nil \{\s*top\.addArrangedSubview\(chip\("重送"/);
  assert.match(surface, /notice \?\? KeyboardPresentation\.pendingRecordingTitle/);
  assert.match(surface, /if case \.changeSource = prompt \{ proceed = "確認"/);
  assert.match(surface, /if case \.audio = prompt, !retrying \{ proceed = "同意並錄音"/);
  assert.match(surface, /retrying \? "拒絕並保留錄音" : "只轉文字、不整理"/);
});

test('掃描後與減少動態效果時，電腦側欄以四位數取代兩條示意線', () => {
  assert.match(scanner, /if step == 2 && t >= 0\.65 \{\s*label\("4826", 62, 60, 14, ink\)\s*\} else \{\s*box\(42, 53/);
  const still = Number(scanner.match(/SyncFrame\(t: ([\d.]+)\).scene\(reduced: true\)/)[1]);
  assert.ok(still >= 0.65 && still < 0.82);
});

test('整理方式只在啟用整理時出現，草稿跨頁保留，儲存鈕與提示在編輯框外', () => {
  const view = read('App/SettingsView.swift');
  assert.match(view, /if settings.snapshot.provider != \.transcriptionOnly \{\s*Label\("整理方式"/);
  assert.match(view, /settings\?\.hasSync == true \? nil : "minimal"/);
  assert.match(view, /if settings.hasSync \{\s*promptRow\(nil, "跟電腦一致", "使用電腦上的整理設定"\)/);
  assert.match(view, /localPromptMode \?\? .*hasSync/);
  assert.match(view, /if mode == "custom" \{\s*do \{\s*if draft == nil \{ draft = try model.store.beginCustomPrompt\(\) \}\s*editingPrompt = true/);
  assert.match(view, /無法讀取整理指示，請再試一次。/);
  assert.match(view, /model.store.selectPrompt\(mode\)\s*draft = nil\s*\}\s*model.refresh\(\)/);
  assert.match(view, /AppRow\(title: title, subtitle: subtitle, icon: selected == mode \? "checkmark.circle.fill" : "circle"\)/);
  for (const option of ['"minimal", "精簡整理", "去贅字、修錯字、補標點，保留原本語氣與語序"',
    '"active", "積極整理", "整理得更通順有條理，適合長段口述與草稿"', '"custom", "自訂指示", "照你自己寫的系統指示整理"']) {
    assert.ok(view.includes(`promptRow(${option})`));
  }
  assert.match(view, /sheet\(isPresented: \$editingPrompt, onDismiss: \{[^}]*if dropsDraft \{ draft = nil \}\s*if savedPrompt \{ model.message = "已儲存自訂整理指示" \}\s*dropsDraft = false\s*savedPrompt = false/);
  assert.match(view, /if let text = Binding\(\$draft\)/);
  assert.match(view, /unicodeScalars.count > 20_000 \{\s*Text\("自訂指示超過 20,000 字元，請縮短後再儲存。"/);
  assert.match(view, /Button\("儲存自訂指示"\) \{\s*model.store.saveCustomPrompt\(text.wrappedValue\)\s*savedPrompt = true\s*dropsDraft = true\s*editingPrompt = false\s*model.refresh\(\)/);
  assert.match(view, /Button\("取消"\) \{\s*dropsDraft = true\s*editingPrompt = false/);
  assert.match(view, /@SceneStorage\("promptDraft"\)/);
  assert.match(view, /TextEditor\(text: text\)/);
  assert.match(view, /disabled\(!model.store.canSavePrompt\(text.wrappedValue\)\)/);
  assert.match(read('App/OnboardingView.swift'), /model.settings.map \{[^]*?hasSync \? "已帶入.*: "使用內建指示"\s*\} \?\? "尚未收到設定"/);
});

test('詞庫讀不到時不能加詞；語言可以回到跟電腦一致', () => {
  assert.match(read('App/MainAppView.swift').split('struct DictionaryView:')[1], /if let phone = model\.phoneVocabulary \{\s*HStack \{\s*TextField/);
  const settings = read('App/SettingsView.swift');
  assert.match(settings, /let hasSync = model\.settings\?\.hasSync == true\s*HStack[^]*?if hasSync \{ Text\("跟電腦一致"\)\.tag\(String\?\.none\) \}\s*ForEach\(SpeechLanguage\.allCases/);
});

test('從記錄重新整理也照手機選的語言輸出，跟錄音用同一條規則', () => {
  const reprocess = read('App/AppModel.swift').split('func reprocess(')[1];
  assert.match(reprocess, /TextEnhancement\.reprocess\([^]*?hasSync: store\.usesTranscriptLocale\(hasSync: settings\.hasSync\)/);
});

test('修改選取的字：按下當時讀選取，確認寫完才刪錄音和給復原，確認中不收按鍵', () => {
  assert.match(controller, /pressedDocument = inputDocument\s*prepare\(\.record, selection: currentSelection\)/);
  assert.match(controller, /documentIdentifier: editTarget == nil \? inputDocument : pressedDocument, editTarget: editTarget/);
  assert.match(controller, /private func prepare\([^)]*\) \{\s*invalidate/);
  assert.match(controller, /if recording\.isEdit \{ return editSelection\(/);
  assert.match(controller, /private func insertResult\(\) \{\s*if recording\.isEdit \{ return replaceSelection\(\) \}/);
  assert.match(controller, /if isWritten \{\s*self\.recording\.insertResult\(into: document\) \{ _ in \}\s*self\.editUndo = replacement\s*\} else \{\s*self\.recording\.preserve\(\)/);
  assert.match(controller, /private func perform\([^)]*\) \{\s*if writing != nil \{/);
  assert.match(controller, /func textDidChange\([^)]*\) \{[^}]*?recording\.observe\(\.text\)/);
  assert.match(controller, /func selectionDidChange\([^)]*\) \{[^}]*?recording\.observe\(\.selection\)/);
  assert.match(controller, /if recording\.editTarget == nil, currentSelection != \.none \{ return flash\(/);
  assert.match(controller, /moveCursor: \{ if self\.inputDocument == document \{/);
  assert.match(controller, /offersEditUndo = editUndo\.map\(isWritten\) \?\? false/);
  assert.match(controller, /if offersEditUndo, let undo = editUndo \{\s*let allowed = isWritten\(undo\)\s*editUndo = nil\s*if allowed/);
});

test('修改的記錄顯示說的指令，不能重新整理', () => {
  const pages = read('App/MainAppView.swift');
  assert.match(pages, /record\.isEdit == true \? "已修改"/);
  assert.match(pages, /record\.isEdit == true \? \["修改後", "說的指令"\]/);
  assert.match(pages, /if record\.isEdit != true \{\s*Button \{\s*consentPrompt = model\.reprocessPrompt\(\)/);
});
