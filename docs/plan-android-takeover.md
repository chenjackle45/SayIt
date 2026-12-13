# 計畫：接手 PR #104（原生 Android 版）

> 建立：2026-12-14。founder 決定不等作者修，直接接手（12/14）。
> 分支：`feat/android-takeover`，起點＝PR head `7c9234e`（作者 h30190）。
> 來源：12/10 靜態審查（子代理）＋主 session 親自核對。

## 要解決什麼

PR #104 的 Android 版結構完整，但有七個問題擋上架或會弄壞使用者資料（含誤刪文字、丟失錄音）。接手後由我們修完、實機測過，再 squash 進 main，之後用 founder 自己的 Google Play 帳號發佈。

## 範圍

### 必修（擋上架或會壞資料）

> 第 2 版（12/14）：計劃閘 R1 NO-GO，新增 H5、H6，H3 改寫，H4 補桌機端測試。H5、H6 主 session 已親自核對屬實。
> 第 3 版（12/14）：計劃閘 R2 NO-GO，四條 HIGH 有三條出在「重講剛才那段」的自動取代（移動游標、同屬性欄位、先刪後拒收）。iOS 版只有「重講選取的字」且要使用者確認，所以 H3 改成拿掉「重講剛才那段」，對齊 iOS；第四條併入 H6。
> 第 4 版（12/14）：計劃閘 R3 NO-GO，剩兩條：「撤銷剛才那段」同樣會刪錯字；普通口述錄音中移動游標會插錯位置。比照 founder 11/30 對 iOS 的拍板（`docs/plan-ios-release.md` 2c 段：兩個「剛才那段」都拿掉），H3 擴大為兩個一起拿掉；新增 H7。
> 第 5 版（12/14）：計劃閘 R4 NO-GO，只剩 H7 在「游標通知晚於轉錄結果」時仍會插錯位置。H7 改成不靠通知、直接向輸入框查游標；H6 刪掉「更新撤銷紀錄」。
> 第 6 版（12/14）：計劃閘 R5 只剩 H7 要比「文件內絕對位置」（`startOffset + selectionStart/End`），兩條測試輸入照 R5 報告寫死。這是規格精度修正，不再開第 6 輪計劃閘，由實作閘驗。
> 實作階段代決（12/14，主 session）：
> - H6 不做「寫入後讀回比對」。實作閘 R1、R2 指出 `commitText` 回 true 不保證寫入；但讀回比對在輸入框改寫文字（自動大寫、截斷、只讀回尾段）時會誤判，反而引導使用者重複插入。系統不提供可靠的寫入確認，iOS 與一般輸入法都把「已送出」當完成。所以只在確定沒送出（沒有連線或回 false）時保留結果與錄音；輸入框悄悄丟字的殘餘風險，靠本機歷史紀錄（預設開啟、可複製）找回；使用者關閉保存紀錄、保留期設為不保留、寫入歷史前服務被系統結束或磁碟寫入失敗時，這段文字找不回來（實作閘 R3 判 GO，列為 founder 知悉的殘餘風險）。要改回讀回比對：恢復 `commitVoiceResult` 的讀回判斷，並補「改寫後只讓使用者確認、不重送」的待核對狀態。
> - 驗收方式：H5、H6 按鈕案、H7 的裝置測試改由 JVM 狀態機測試＋founder 實機檢查表涵蓋。專案沒有裝置測試框架，「通知晚到」「回 true 後失聯」這類時序人工做不出來，這部分只有狀態機層的測試。

| # | 問題 | 後果 | 修法 | 驗證（新增測試） |
|---|---|---|---|---|
| H1 | `compileSdk`／`targetSdk` 35 | Google Play 新 App 自 2026-08-31 起要求 target 36，送審被擋 | 升 36；AGP 8.10.0、Gradle 8.11.1、Kotlin 與 Compose compiler plugin 2.2.0；Compose BOM 不動 | `assembleRelease`、`bundleRelease` 成功；AAB 的 targetSdkVersion 為 36 |
| H2 | `assets/opencc/` 被 `.gitignore` 排除，建置不檢查 | 漏跑生成腳本也能組出缺字表的安裝檔，繁中轉換失效 | `preBuild` 前置檢查字表與兩份授權文件，缺檔就中止並印出 `node scripts/prepare-android-opencc.mjs` | 未生成字表時 `assembleRelease` 要失敗；生成後 AAB 內有 `base/assets/opencc/` |
| H3 | 「重講剛才那段」與「撤銷剛才那段」都靠「游標前剛好有相同文字」判斷要刪哪段；重講意圖殘留、移動游標、換到屬性相同的欄位、先刪後拒收，都會刪錯字（R1–R3 共五條 HIGH） | 刪掉使用者沒要刪的文字 | 兩個入口與自動刪除路徑一起拿掉：`pendingRespeakAction`、`replaceLastInserted` 與刪除分支、撤銷按鈕與 callback、`UndoTracker` 及其測試；重講只留「重講選取文字」。保留 `lastVoiceInsertionId`（引導頁會讀）。比照 iOS 11/30 拍板。清除位置照 R3 報告的 LOW 表 | 鍵盤沒有撤銷與「重講剛才那段」入口；`ordinaryDictationNeverDeletesText`：普通口述任何順序下 `deleteSurroundingText` 零次 |
| H4 | 匯入匯出的鍵是 `entries`，桌機是 `terms`；現有測試只讓 Android 讀自己的輸出，兩邊同錯也綠 | 兩邊互相匯入都失敗 | 匯出寫 `terms`；匯入優先讀 `terms`，沒有才讀舊 `entries`（原版測試版能匯出這種檔）；內部存檔維持 `entries` | Android 端 `importsDesktopProducedTerms`（用桌機格式素材，三欄完整）；桌機端 `tests/unit/vocabulary-transfer.test.ts` 加 `readsAndroidProducedDictionary`（用 Android 實際匯出產物） |
| H5 | 選取重講時，service 用 `\|\| session.replacesSelection` 強制自動插入，蓋過狀態機的手動判斷 | 選取甲→重講→等候時改選乙→結果把乙換掉 | 只拿掉這個強制條件；狀態機本來就把選取重講判成手動（`RecordingSession.kt:156`） | 分三案：選取未變、只在錄音中改選、只在轉錄中改選，三案都是自動 `commitText` 零次、結果待手動插入 |
| H6 | 插入流程先消耗結果、寫編輯器、再刪錄音；編輯器連線不在或 `commitText` 回 `false` 時照樣刪；自動插入被拒後鍵盤也沒有「點此插入」 | 那段話的結果和錄音都沒了，無法重送 | 寫入回報成功與否，成功才消耗結果、刪錄音、更新 `lastVoiceInsertionId`；自動插入失敗就把同一結果轉成手動待插入，讓按鈕出現 | `rejectedCommitKeepsResultAndAudio`（空連線、拒收兩例：錄音還在、可重試、恢復後只插入一次）；`rejectedAutoCommitExposesInsertButton`（按鈕可見，從按鈕重試成功後才刪錄音） |
| H7 | 普通口述在錄音中移動游標，狀態機只在轉錄階段才看位置變更；就算擴大到錄音階段，游標通知也可能比轉錄結果晚到 | 結果自動插到使用者後來點的位置（「甲乙」變「甲丙乙」） | 開始錄音時用 `getExtractedText` 向輸入框查選取，換成文件絕對位置（`startOffset + selectionStart`、`startOffset + selectionEnd`）記在該輪；自動插入前再查一次並換算，不同或任一次查不到就轉手動待插入。不靠 `onUpdateSelection` 的先後 | 裝置測試 `DictationSelectionTest.kt`：`cursorMovedBeforeSelectionCallbackDoesNotAutoCommit`（游標 12→32，兩次摘錄起點 10、30、局部位置都是 2，扣住通知：自動 `commitText` 零次、本文不變，手動插入才寫在 32）；`lateCallbackFromPreviousInsertStillAutoCommits`（游標始終在 2，兩次摘錄回報 0+2、1+1，轉錄階段送上一筆 1→2 通知：自動寫入一次）；另補查不到的三組（只有第一次空、只有第二次空、兩次皆空：都轉手動） |

### 建議修（同批做）

| # | 問題 | 修法 |
|---|---|---|
| M1 | 第一塊音訊比 `markStarted` 早到，寫入失敗後錄音迴圈結束，鍵盤卡在「錄音中 0:00」（codex 讀碼確認成立） | `markStarted` 在錄音執行緒的 `onStarted` 同步執行，只把 UI 更新留在主執行緒 |
| M2 | 所有錄音共用一個 `running` 旗標；取消 A 立刻開 B，A 的收尾會把 B 停掉，舊的逾時／錯誤回呼也會停 B（codex 讀碼確認成立） | 每輪獨立停止狀態；回呼核對 UUID；不在主執行緒阻塞等待舊執行緒 |
| M3 | `refreshUi` 每 250 ms 在主執行緒解密 Groq 金鑰 | 金鑰「有沒有」快取在記憶體，金鑰變更時失效 |
| M4 | 「固定繁中」預設開，iOS 預設關 | 預設改關 |
| M5 | 引導與設定兩個金鑰欄位沒標成密碼輸入 | 補 `KeyboardType.Password`、關自動校正 |
| M6 | 沒有 gradle wrapper | 與 H1 同批補上 |

### 上架前（不擋併入，擋送審）

- 隱私政策補 Android：中英文政策、鍵盤同意文案、Play Data safety 都要寫明詞庫會送到轉錄與整理服務、待重送錄音、歷史保存與刪除方式。
- 實機驗收分主 App 與鍵盤：Android 16＋target 36 會強制邊到邊、預設啟用預測返回。

## 不做

- 同步（掃碼同步另立計畫，Android 第一版不含）
- release 簽章設定（用 founder 的上傳金鑰，不進 repo）
- Android CI（第一版先本機建置；之後另開卡）
- 其他小問題（子代理清單裡的 LOW 項）
- 「重講剛才那段」「撤銷剛才那段」（H3 拿掉，對齊 iOS；要撤銷用系統輸入法的復原）

## 動工前要先有的東西（需 founder 同意下載）

- Android SDK platform 36、build-tools 36（sdkmanager 下載，約 200 MB）
- Gradle 發行版（wrapper 下載）與 Maven 相依套件

## 驗證

1. `./gradlew :app:testDebugUnitTest :app:lintRelease` 全綠（含 H3、H4、H6 的 JVM 測試）；H5 三案、H6 按鈕案、H7 全部案例用裝置測試 `connectedDebugAndroidTest`，並核對裝置報告確實列出這些案名；桌機 `pnpm exec vitest run tests/unit/vocabulary-transfer.test.ts` 全綠
2. `./gradlew :app:assembleRelease :app:bundleRelease` 成功；用 `bundletool` 確認 AAB 的 target 36 與字表檔都在
3. founder 用 Android 實機跑 12 項檢查表（另附）
4. codex 實作閘：唯讀審 diff，high 以上必修

## 收尾

squash 進 local main，保留 `Co-authored-by: h30190`；founder 授權才 push；手動關 PR #104 並留言說明接手改了什麼（留言先給 founder 過目）；承諾表記一筆。
