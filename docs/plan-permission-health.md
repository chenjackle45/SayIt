# 權限偵測與引導（R2）

> 建立：2026-12-03 · 狀態：founder 2026-12-02 拍板 Q1＝A（決策頁 `~/Documents/claude-html/2026-12/sayit-learning-permissions-2026-12-02/index.html`）；計劃閘 R1 NO-GO（3 HIGH）→ R2 NO-GO（2 HIGH）→ R3 NO-GO（1 HIGH：恢復失敗回 false；已改 Err，審查判定修正後即可實作）→ 可實作

## 問題（2026-12-02 唯讀盤點，R1 計劃閘核對）
founder 回報「改了字卻沒進詞庫」。
1. 改字監聽的常駐 tap 只在啟動時由 `lib.rs` 建一次；建失敗只寫日誌，之後沒有補建路徑（計劃閘已核對）。「缺輔助使用必讓 tap 建失敗、這就是 founder 沒學到詞的原因」待實機證明。
2. 側欄輔助使用輪詢授權後就停；中途撤銷偵測不到。
3. macOS 麥克風被拒沒有檢查；畫面只說「未偵測到語音」或「麥克風忙碌」。
4. 輸入監控沒有檢查。
5. Windows 麥克風有兩層開關（整體、桌面應用程式），都沒檢查。
6. 學詞悄悄不跑的設定：智慧字典關著、目前 AI 服務沒金鑰（直接 return、不寫日誌）。

## 拍板範圍（Q1＝A）
Mac：輔助使用、輸入監控、麥克風；Windows：麥克風（兩層）。連同智慧字典、AI 金鑰兩個學詞條件。持續檢查、補開後自動恢復、出事當下說原因。

## 做法
### 1. 查詢：`get_permission_status`（不跳授權窗）
```
{ accessibility, inputMonitoring, microphone: PermissionState,
  monitorsReady: boolean }   // 全部必要監聽都 ready 才為 true（Rust 端計算；兩個 tap 各自狀態只在 Rust 內部與 Rust 測試使用，不跨 IPC）
PermissionState = "granted" | "denied" | "notDetermined" | "restricted" | "unknown" | "notApplicable"
```
各平台實際會產生的狀態、是否計入「需要處理」、按鈕目的地：
| 項目 | macOS 可能值 | Windows | 計入 | 按鈕 |
|---|---|---|---|---|
| accessibility | granted／denied（AX 只回布林，denied＝「沒開」，不分是否問過） | notApplicable | denied | 開「輔助使用」頁 |
| inputMonitoring | granted／denied（CG preflight 布林） | notApplicable | denied | 開「輸入監控」頁 |
| microphone | notDetermined／restricted／denied／granted（AV 0/1/2/3） | denied／unknown | denied | 開「麥克風」頁；restricted 不給按鈕 |
| monitorsReady | — | — | false 且 accessibility granted | ［重試］；文案統一「按鍵監聽未就緒（快捷鍵或改字學習可能受影響）」 |
| 智慧字典 | 關 | 關 | 計入 | 連到既有開關 |
| AI 服務金鑰 | 缺 | 缺 | 計入 | 前往設定 |
- 新 command `open_privacy_settings(pane: "accessibility" | "inputMonitoring" | "microphone")`；macOS 用 `x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility／Privacy_ListenEvent／Privacy_Microphone`，Windows 只支援 microphone（`ms-settings:privacy-microphone`）。
- macOS 三支 API 計劃閘已用 Rust 探針實測可呼叫、不跳窗。
- Windows microphone：只在 HKCU `...\ConsentStore\microphone\Value` 或 `...\microphone\NonPackaged\Value` 為 Deny 時回 denied，其他一律 unknown（裝置總開關等組合無法從這兩個值判定，計劃閘 R2）。unknown 不計入、不顯示警示；錄音失敗時照舊顯示原錯誤。Windows 實機記錄四種開關組合的登錄值與錄音結果（`tests/manual/windows-microphone.md`），驗證前設定卡與 HUD 都用同一句不確定措辭「Windows 麥克風權限可能被關閉」。`Value` 以 `RegGetValueW` 讀 REG_SZ；缺值或型別不符 → unknown。
- 舊 command `check_accessibility_permission_command` 保留。IPC 契約表同步更新。

### 2. 恢復：Rust 端單一入口 `ensure_input_monitors() -> Result<(), String>`（必要監聽全部就緒才 Ok，否則 Err；計劃閘 R3：回 false 會讓既有呼叫端當成功、清掉遷移提醒）
- 前端不判斷哪個 tap 要重建；Rust 檢查兩個 tap，健康的沿用，缺的才建，回聚合結果。
- 序列化：一個 Mutex＋世代編號。啟動時建 tap 也走同一入口。每次建立拿一個世代號；「成功」＝該世代 worker 在 `tap.enable()` 之後回報；2 秒內沒回報視為失敗。逾時後晚到的 worker 發現世代已過期就自行停掉，不發布、不清除新 handle。
- 呼叫時機（三處，涵蓋主視窗隱藏）：①前端 store 發現 accessibility granted 且 monitorsReady=false ②**Rust `start_correction_monitor` 入口先呼叫一次**（貼上後要監聽改字時補建，主視窗不必開）③使用者按［重試］。
- 自動輪詢觸發的恢復失敗後不再自動重試，直到權限狀態改變或使用者按［重試］；貼上時的補建不受此限（不受輪詢恢復失敗抑制影響）；恢復路徑建 tap 失敗時不送 `hotkey:error`（不叫出主視窗、不搶焦點），失敗只反映在狀態。
- 麥克風變化不觸發恢復。

### 3. 前端：單一輪詢來源
- 主視窗內一個 store（`usePermissionStatusStore`）：主視窗可見時每 2 秒查、回到前景立即查；隱藏時只要 monitorsReady=false 或任一計入項目未就緒，每 10 秒查詢並在需要時 ensure；全部就緒就停止（2026-12-03 實作閘代決）。同時只有一筆在途查詢。
- 需要恢復時呼叫 `ensure_input_monitors`，**同一輪所有等待者共用同一個 Promise**；側欄、遷移提醒、首次引導、輔助使用引導（`AccessibilityGuide`）四處改為訂閱這個 store（舊 composable 轉接 store），只有 Promise 成功才算完成；遷移提醒失敗時保留提示旗標。既有測試「第二個觀察者提早完成」的斷言要改成「恢復中仍未完成」。

### 4. 畫面
- 側欄：全部正常不顯示；有問題時黃色一行「有 N 項需要處理」，點了開設定頁權限卡。
- 設定頁「一般」分頁「權限檢查」卡，每列「狀態＋名稱＋影響什麼＋動作」：
  | 列 | 問題時顯示 | 動作 |
  |---|---|---|
  | 輔助使用 | 快捷鍵、自動貼上、改字學習不能用 | 開啟系統設定 |
  | 輸入監控 | 改字學習收不到按鍵 | 開啟系統設定 |
  | 按鍵監聽（輔助使用已開但 tap failed） | 改字學習暫停，可試重新啟動監聽 | ［重試］呼叫 `ensure_input_monitors`；仍失敗提示重開 App |
  | 麥克風 | denied：錄不到聲音；restricted：受系統管理限制（不給切換鈕）；unknown：無法確認 | 開啟系統設定（Windows `ms-settings:privacy-microphone`） |
  | 智慧字典 | 關著：改字不會被學起來 | 連到既有開關（不另做切換鈕） |
  | 轉錄金鑰（Groq，2026-12-03 實作閘代決：計入） | 缺金鑰：語音無法轉文字；鑰匙圈讀取失敗另句提示 | 前往一般設定轉錄金鑰 |
  | AI 服務金鑰 | 缺金鑰：學詞與整理不會跑；鑰匙圈讀取失敗另一句 | 前往設定 |
- 出事當下：
  - 開始錄音失敗、或錄完判定無聲時，HUD 當場呼叫 `get_permission_status`；microphone 為 denied 才改顯示「麥克風權限沒開」（兩條分支分開處理），其他照舊。
  - 詞庫頁頂端：輔助使用缺／輸入監控缺／按鍵監聽 failed 三種分開說明。
  - HUD 查詢 IPC 本身失敗時，照舊顯示原錄音錯誤。
- 五語系同步；shadcn-vue。

## 不做
- 自動化權限（程式沒用到）、Windows 對系統管理員程式的 hook 限制。
- 主視窗隱藏且全部就緒時的背景輪詢。
- 不主動跳任何新的系統授權窗。

## 驗證
- Vitest：同輪第二個觀察者等第一個恢復完成（改既有斷言）；恢復 reject 時遷移旗標不清；四個訂閱者同時掛載只有一筆在途查詢；只有熱鍵失敗、只有改字失敗兩種不對稱回應都觸發 ensure、成功前不顯示全部正常；ensure 失敗後假時鐘 10 秒內不重複呼叫；撤權後狀態更新；HUD 開始錄音失敗與無聲兩分支，denied 才顯示權限訊息、查詢 IPC 失敗時顯示原錯誤；五語系用同一組資料驗 notApplicable／notDetermined／unknown／restricted／denied／監聽失敗的文案、計數與按鈕目的地。
- Rust：ensure 建 tap 失敗回 Err、正常建立不需等到逾時（等待回報時不持有發布 handle 所需的鎖）、健康 tap 不重建、只補缺的那個；世代測試「A 逾時 → B 重試 → 放行 A」只剩 B 的 handle；`start_correction_monitor` 在改字 tap failed 時先補建；Windows 登錄值對映（只有 Deny → denied，其他 unknown）。
- Mac 實機（founder，同一個 SayIt 程序內）：①主視窗開著：關輔助使用→開→不重開 App 改一個詞，詞庫新增該詞一次 ②**主視窗隱藏**：起點固定為「熱鍵 ready、改字 tap 首建失敗」，補授權後全程不叫出主視窗，同一 PID 首次貼上時補建成功、收到實際按鍵、改的詞只新增一次 ③分別切輸入監控記錄 preflight 與實際按鍵 ④關麥克風錄音看到權限訊息。
- Windows：CI 編譯；麥克風兩層開關實機（社群測試者），驗證前標未驗證。
