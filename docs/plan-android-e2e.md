# 計畫：Android 自動化端到端測試

> 建立：2026-12-14。founder 同意（12/14「好」）：下載模擬器系統映像、建自動化測試，把實機檢查表的大部分改成自動跑。
> 分支：`feat/android-takeover`（接在 PR #104 接手修正之後）。iOS 等這套跑順後照搬。

## 要解決什麼

接手修正的關鍵行為（插入一次、游標移動轉手動、選取不被蓋、跨輪錄音、待重送）只有 JVM 狀態機測試，沒有經過真正的鍵盤服務、輸入框與按鈕。人工實測做不出時序，也算不出寫入次數。

## 做法

```
androidTest（只在測試 APK）＋ src/debug（測試宿主 Activity，只在 debug 版）
  測試宿主 Activity（一個 EditText，包住 InputConnection 記錄 commitText 次數），放 src/debug 才和 IME 同程序、能用 ActivityScenario 直接讀
  → shell 指令把 SayIt 設成目前輸入法
  → UiAutomator 依按鈕文字點鍵盤（「🎙 開始說話」「停止」「點此插入：…」「重講選取文字」）
  → 讀 EditText 的文字與游標比對
假的依賴（只在 androidTest 原始碼）
  麥克風：假錄音器，送固定長度的 PCM
  轉錄／整理：OkHttp 攔截器回固定 JSON，不連網、不花額度
```

## 正式程式要改的地方（最小注入點）

| 位置 | 改動 | 正式版行為 |
|---|---|---|
| `SayItApplication` | `groqClient` 的 setter 從 `private` 改 `internal`；新增 `internal var recorderFactory: () -> PcmRecorder = { AudioRecorder() }`。整理一律關閉，`enhancementClient` 不動 | 不變（預設值同現在） |
| `AudioRecorder` | 抽出 `PcmRecorder` 介面（`start`、`stop`），`AudioRecorder` 實作它 | 不變 |
| `SayItInputMethodService` | `recorder` 改成 `lateinit`，在 `super.onCreate()` 之後由 `app.recorderFactory()` 取得（建構時 Application 還沒附上） | 不變 |

不加 debug 旗標、不加假伺服器。

## 測試案例（對應實機檢查表）

| # | 案名 | 檢查表 |
|---|---|---|
| 1 | `ordinaryDictationInsertsOnce` | 2 |
| 2 | `cursorMovedDuringRecordingWaitsForTap` | 3 |
| 3 | `selectionNotOverwrittenByOrdinaryDictation` | 4 |
| 4 | `respeakSelectionReplacesOnlyAfterTap` | 5 |
| 5 | `correctionPageHasNoUndoOrRespeakLast` | 6 |
| 6 | `cancelThenRecordAgainKeepsOnlySecondRun` | 7 |
| 7 | `hiddenKeyboardKeepsPendingAndRetryInsertsOnce` | 8 |
| 8 | `transcriptionFailureKeepsAudioAndRetrySucceeds` | 9（假攔截器先回失敗再回成功，取代飛航模式） |

每案斷言：EditText 全文、宿主記到的 `commitText` 次數；錄音檔只在生命週期關鍵點檢查。

計劃閘 R1（12/14）併入的要求：
- 第 5 案先等「刪前一詞」出現（證明真的在修正頁），再查兩個舊按鈕不存在；略過切頁的負向對照必須紅。
- 第 6 案假錄音器 A、B 用不同位元組；B 開始後才送 A 的晚到區塊與停止回呼；斷言 B 仍在錄音、轉錄請求恰一次、上傳 WAV 的 PCM 逐位元組等於 B。
- 第 7 案在錄音中收起鍵盤；第 8 案比對兩次上傳的 PCM 相同。
- 前置：授予 RECORD_AUDIO、vault 放測試金鑰、設好傳送同意、關閉整理；每案前後清空 recordings/ 與 pending 狀態；測後還原原輸入法。
- 等具體事件（按鈕出現、宿主收到寫入、攔截器收到請求），不用固定休眠；每次轉態後重新找按鈕。

仍由 founder 手動：真實講話的辨識品質、常用 App 裡的手感、第一次授權麥克風。檢查表 1、10、11、12 改由我在模擬器手動操作加截圖，不寫成測試。

## 環境

- 系統映像 `system-images;android-36;google_apis;arm64-v8a`、AVD 名 `sayit-api36`，無頭啟動。
- 新相依（只進 androidTest）：`androidx.test:runner`、`androidx.test:rules`、`androidx.test.ext:junit`、`androidx.test.uiautomator:uiautomator`。

## 驗證

先單跑第 1 案證明「切輸入法 → 點真按鍵 → 輸入框收到一次寫入」整條路通，再跑全套。`./gradlew :app:connectedDebugAndroidTest` 在 `sayit-api36` 上 8 案全綠。負向對照：拿掉「單一游標才自動插入」限制 → 第 3 案紅；加回 H5 的 `|| replacesSelection` → 第 4 案紅。

## 注意

警告：只在專用的 `sayit-api36` 模擬器上跑。測試會覆寫 App 的 Groq 金鑰（假字串）、傳送同意、整理開關，並刪除待重送錄音；接實機跑會蓋掉真實設定。

## 不做

- iOS（本計畫跑順後另開）
- CI 上跑模擬器（之後另開）
- 輸入框「回 true 卻丟字」的模擬（已列為 founder 知悉的殘餘風險）
