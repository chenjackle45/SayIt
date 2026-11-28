# iOS 試作：最小鍵盤「錄音 → 轉文字 → 打進輸入框」

> 建立：2026-11-28 · 狀態：可行性研究完成（codex，唯讀查證，未實機），**待使用者選方案** → 再寫實作細節、過計劃閘
> 研究全文：`$CLAUDE_JOB_DIR/tmp/codex-research-ios-keyboard.*.out.md`（倉庫外）

## 結論
**有條件可行。** 原生鍵盤直接用 `AVAudioSession`／`AVAudioRecorder` 收音仍不受 Apple 支援（QA1872、鍵盤指南明文排除；`RequestsOpenAccess` 不會開放麥克風）。可行路線有兩條：

| 方案 | 使用者步驟 | 技術風險 | 審查風險 | 實作量 |
|---|---|---|---|---|
| **A．鍵盤內 WebKit 收音** | 錄音 → 停止 → 插入（約 3 步，**不用切 App**） | 中高：公開範例與 Raycast（2026-11-19 v1.5.5）已做到，但用法沒有 Apple 正式背書 | **不確定、偏高** | 中 |
| **B．主 App 前景錄音、轉完手動返回** | 開主 App → 錄音 → 停止 → 返回 → 插入（約 5 步） | 低：一般錄音＋App Group | 較低 | 小至中 |
| C．主 App 背景常駐音訊會話 | 每次會話先開主 App；之後每句 2–3 步 | 中高 | 中高（持續佔麥克風） | 最大 |

查證要點：
- 沒有公開 API 讓鍵盤自動跳回任意原 App（Apple DTS 2026）；`openURL` 繞法在 iOS 18 失效、未公開返回機制有送審自動拒絕紀錄 → **不採用**。
- App Review 4.4.1：鍵盤沒有完整存取與網路時仍要能輸入、要能換鍵盤 → 送審版須保留最小本機字元輸入。
- Darwin notification 叫不醒已暫停或被終止的主 App。
- 轉錄沿用 Groq `whisper-large-v3` 的 multipart 契約，不移植 Tauri／Vue／Rust。

## 最小試作（只驗錄音、轉錄、插字；AI 整理、詞庫、iCloud 都先不做）
| 步驟 | 做什麼 | 通過標準 |
|---|---|---|
| 1 | 原生主 App＋鍵盤 target；固定文字測 `insertText` | 備忘錄、訊息、Safari 都插得進；沒有完整存取也能輸入 |
| 2 | 只驗麥克風（方案 A：WebKit；方案 B：主 App） | 實機取得約 10 秒可辨識音訊；記錄裝置與 iOS 版本 |
| 3 | 停止情境：停止、取消、收起鍵盤、切 App、鎖屏 | 離開鍵盤就停止，麥克風不失控 |
| 4 | 接 Groq，只取原始文字 | 辨識成功才插入；失敗不插假文字 |
| 5 | 三個 App 各連續 5 次；撤銷權限、離線、切換欄位 | 不重複插字、不落到錯的欄位、失敗有可見狀態 |
| 6 | 脫離 debugger 的 Release 組態實機重測 | 同上全過才算試作完成 |

**實機必要**：模擬器只能驗版面、固定文字插入、請求組裝；麥克風隔離、橘點、中斷、程序回收都要 iPhone。

## 不可逆或占額度的動作（做之前個別確認）
- 上傳 build 到 App Store Connect 後 Bundle ID 鎖定、explicit App ID 不能刪（試作只做開發安裝，不上傳）。
- 註冊測試裝置占年度名額，停用不退。
- 為測試升級 iPhone 的 iOS 後不能降版。

## 停點
- 只接受原生 `AVAudioRecorder` 且不接受 WebKit 或切 App → 停（沒有受支援方案）。
- 要求自動返回原 App 且只能用公開 API → 停（DTS 確認沒有）。
- 方案 A 在實機拿不到音訊、鍵盤反覆被終止、或停不住麥克風 → 停 A，回報後改評估 B。
- 只有模擬器通過 → 停在「尚未驗證」。
- 無法保證 App Store 一定接受：上架案例只支持技術探索。

## 需使用者決定
1. **方案 A 或 B**（研究建議 A 先試，因為最貼近想要的體驗；如果要求只用 Apple 明確支援的架構就選 B）。
2. 測試用 iPhone 的型號與 iOS 版本、是否能開 Developer Mode。

## 計劃閘 R1（2026-11-29，codex）：完整計畫 NO-GO（2 HIGH）；共用骨架 GO
**新增證據**：使用者實機截圖，Typeless 鍵盤顯示「點擊開始說話」實心麥克風（官方說明：實心＝不切 App）→ 同一支手機上已有產品做到鍵盤原地收音；但無法證明 Typeless 用的是 WebKit，A 仍須自驗。截至查證日，未找到專門封堵鍵盤 WKWebView 收音的 iOS 27 報告。

**H1 停止驗收分案（收進）**
- A：正常離開鍵盤、取消尚未完成的啟動、停止原生心跳／暫停 extension（WebKit 收音程序可能還活著）→ 試作期限 **3 秒內**實際音訊停止、麥克風釋放（橘點消失）、不自行恢復。WebKit 端加逾時停錄（參考公開範例）。
- B：主 App 退背景、鎖屏、音訊中斷 → 同一期限。期限是試作標準，不是 Apple 保證。

**H2 金鑰交接（收進）**
- A：主 App 手動輸入金鑰存 Keychain，鍵盤經**共享 access group** 讀取。先用非秘密哨兵在簽章實機驗「主 App 寫入 → 鍵盤讀回」，核對兩端 profile 與完整 access group，完整存取開／關各驗一次，通過才接真金鑰。
- B：只有主 App 讀金鑰、上傳。
- 日後 iCloud 同步沿用 Mac 端 `P.com.sayit.app` 與同一 service／account；iOS bundle ID 不必等於 Mac。試作先用隔離身分與本機哨兵，不碰正式同步金鑰。

**MED 收進**
- M1 最便宜的淘汰實驗提前：雙 target 骨架完成後，立刻在一個輸入框測鍵盤內 `getUserMedia`、非零音訊樣本、停止，再錄 10 秒回放；先核對主 App 麥克風授權、兩 target 用途說明、完整存取、secure context、WebView 留在視圖階層（缺一會假陰性）。不需要 Apple Speech 權限。
- M2 B 的開啟與返回都靠使用者（Home／App 切換器）；鍵盤不啟動主 App（4.4.1）。
- M3 插字：結果出來後由使用者按「插入」，插到目前游標，每筆只消費一次；用「延遲回應 → 切欄位／切 App → 取消 → 重開鍵盤 → 連按插入」驗證。
- M4 Groq：WebKit 產物是原始 PCM，要包成 WAV（`audio/wav`）再上傳；先用固定 WAV 驗 multipart。
- M5 專案位置：獨立 `ios/`（主 App＋鍵盤 extension＋共用 Swift），不接 Tauri mobile、不進 Rust workspace、不改桌面版本與發版流程；現有 CI 不編譯它。iOS CI 另開只建置／測試的 workflow。
- M6 外部資源清單：主 App／extension 兩組身分、共享 Keychain 權限、自動簽章可能代辦的裝置註冊（占名額）；App Group 只在 B 需要。iOS 升級寫「不保證可退版」。
- M7 隱私驗收：完整存取關閉、離線時仍能打字與換鍵盤；首次錄音說明音訊會送 Groq；取消後不送新請求、不插入晚到結果。
- M8 收音與停止通過後，先做一次脫離 debugger 的 Release 實機重測，再接 Groq。

**選案前可先做**：步驟 1（原生骨架、固定字元、換鍵盤、無完整存取與離線）、步驟 4 的固定音檔 Groq 契約、步驟 5 的固定結果插字規則。這些只在模擬器或本機，不碰帳號資源。

## 2026-11-29 實機：加入鍵盤的路徑（iPhone 14 Pro、iOS 27.2）
- 「新增鍵盤」清單有 SayIt（extension 已登錄）。
- 主 App「前往設定加入鍵盤」用 `openSettingsURLString` 開到「設定 → SayIt」；**首次加入前沒有「鍵盤」選項，加入一次後才出現**（之後開關完整取用可一步到）。
- 沒有公開 API 能代加鍵盤或直達「新增鍵盤」；`App-Prefs:` 私有連結送審退件、版本間易失效 → 不採用。
- 正式版待辦：引導畫面（圖示步驟＋偵測鍵盤是否已加入、加好打勾後引導開完整取用）。

## 2026-11-29 實機收音探針第一輪（iPhone 14 Pro、iOS 27.2、Debug、接 Xcode 安裝）
- ✅ 鍵盤內 WebKit `getUserMedia` 拿到非零音訊（RMS > 0），橘點出現 → **方案 A 核心前提成立**。
- ✅ 切到別的 App → 橘點消失；收起鍵盤 → 橘點消失。
- 「樣本數一直 1024」＝每段固定大小（顯示設計不清楚，不是中斷）→ 改顯示「目前 RMS／最高 RMS／累計樣本」，已重裝。
- 待測：按「停止」鍵、30 秒上限、RMS 隨音量變化、脫離 debugger 的 Release 重測（M8）。
- 使用者要求（2026-11-29）：**鍵盤 UI 要優化**。現行是探針畫面；排正式版，先出可點的 HTML 樣張給使用者挑（照 `.claude/rules/ui.md` 拍板 demo 規則），收音＋Groq＋插字跑通後再做，避免重做。
- ✅ 第二輪（同日，Debug）：累計樣本持續增加、RMS 隨音量變化；按「停止」橘點消失。→ 收音與三條停止路徑（停止鍵／收起鍵盤／切 App）實機通過。30 秒上限與心跳逾時未單獨實測。下一步 M8：Release 組態脫離 debugger 重測。
- ✅ 第三輪（同日，**Release 組態、未接 Xcode**）：收音、三條停止路徑、30 秒上限全部通過 → 步驟 2、3、M8 完成。**方案 A 實機可行。**

## 步驟 4：接 Groq 轉文字（實作細節，待計劃閘）
**目標**：鍵盤收音 → 停止 → Groq `whisper-large-v3` 轉出原始文字 → 鍵盤顯示結果 → 使用者按「插入」才寫進輸入框。不做 AI 整理、詞庫、iCloud。

| 項目 | 做法 |
|---|---|
| 金鑰輸入 | 主 App 一個 SecureField＋「儲存」；只存不顯示，可「刪除金鑰」。使用者自己輸入，開發端不經手 |
| 金鑰交接（H2） | Keychain 共用群組 `$(AppIdentifierPrefix)com.sayit.ios.trial.shared`，兩個 target 都加 `keychain-access-groups`（自動簽章處理）。**先驗哨兵**：主 App 寫非秘密字串，鍵盤讀回並顯示「金鑰：已設定／未設定」，完整存取開／關各驗一次，通過才存真金鑰 |
| 音訊交接 | 網頁端把每段 Float32 轉 Int16，以 base64 經 `WKScriptMessageHandler` 傳給原生端累積；原生端限 30 秒（48 kHz 單聲道約 2.9 MB）。網頁端不碰金鑰、不發網路請求 |
| 上傳 | 原生端把 PCM 包成 16-bit WAV（`audio/wav`，取網頁回報的 `sampleRate`），`URLSession` multipart POST `https://api.groq.com/openai/v1/audio/transcriptions`，欄位 `model=whisper-large-v3`、`file`、`response_format=json`；逾時 30 秒 |
| 插字（M3） | 結果顯示在鍵盤上方；按「插入」經既有 `InsertionLedger` 只消費一次後 `insertText`。取消或錄新的一段 → 舊請求結果作廢（世代編號），晚到不插 |
| 失敗 | 未設定金鑰、無網路、未開完整存取、HTTP 401／429／5xx → 顯示具體原因，不插任何文字 |
| 隱私（M7） | 首次錄音前鍵盤顯示一次「錄音會送到 Groq 轉文字」；不寫音訊或金鑰到日誌 |

**驗收**（步驟 4＋5 的子集）：備忘錄、訊息、Safari 各連續 5 次「說話 → 停止 → 插入」，文字正確、不重複、不落錯欄位；沒金鑰／離線／401 各一次，看到原因且不插字；取消後晚到結果不插入。先用固定 WAV 驗 multipart（M4），再上實機。

### 步驟 4 計劃閘 R1（2026-11-29，codex）：NO-GO（2 HIGH）→ 全部收進
- **H1 結束原因分流**：只有使用者按「停止」才上傳。取消、收起鍵盤（viewWillDisappear）、心跳逾時、30 秒上限、track 結束、頁面離開 → 先作廢該次錄音 ID、丟棄 PCM、取消進行中的 URLSessionTask，不上傳。30 秒上限也不上傳（試作簡化，畫面提示「已達上限、未送出」）。已送出的請求收不回，UI 不暗示可撤回。
- **H2 明示同意**：首次錄音前鍵盤顯示「錄音會傳送到 Groq 轉成文字」＋「同意並錄音」／「取消」；拒絕不啟動。同意狀態存共用 Keychain 群組（鍵盤與主 App 都看得到），主 App 可撤回。主 App 說明改寫為「錄音會送到 Groq 轉文字；本 App 不在手機上保存音訊」。麥克風授權、完整存取、第三方傳送同意三者分開。
- M 金鑰哨兵：完整存取**開**→ 必須讀回且內容一致；**關**→ 記錄 `OSStatus`，不要求成功（關閉時本來就不送網路）。新增／查詢／更新／刪除用同一 service／account／access group；`kSecAttrAccessibleWhenUnlockedThisDeviceOnly`。
- M 網路：每次上傳前檢查當下 `hasFullAccess`，未開直接顯示原因。
- M 記憶體：base64 每段解碼成 Int16 後即丟；只保留一份 PCM `Data`，上傳時組一次 multipart body；完成／取消即釋放。驗收加 30 秒錄音＋連續錄 3 次。若不合格再試 `AudioContext({sampleRate:16000})`（以實際 `sampleRate` 為準）。
- M 取樣率：`started` 訊息帶 `AudioContext.sampleRate`，WAV 標頭用它。
- M WAV：Float32 夾到 [-1,1] 乘 32767 → Int16 little-endian、mono、44-byte 標頭（format=1、fmt size=16、blockAlign=2、byteRate=rate×2、data size=N、RIFF size=36+N）。單元測試用已知樣本比對位元組。
- M multipart：`Authorization: Bearer`、`Content-Type: multipart/form-data; boundary=…`、CRLF、file part `filename="audio.wav"`＋`Content-Type: audio/wav`、結尾 boundary；讀 JSON `text`。單元測試比對 body 結構；實機前先用固定 WAV 打一次。
- M 身分編號：每次錄音建立一個 UUID 沿用到上傳、回應、Ledger；不另設世代編號。狀態更新與 `consume → insertText` 都在 MainActor，中間不跨 await。
- M 插入語意：按「插入」時插到**當下**游標（A 欄錄音、切到 B 欄按插入 → 寫進 B，屬預期）；離開或取消後舊結果不可復活。
- M 驗收全用 Release、未接 Xcode：三 App 各 5 次；30 秒錄音；立即停止；取消後請求數不增加；舊回應晚於新回應不覆蓋；插入連按只插一次；無完整存取／離線仍可打字與換鍵盤。
- M 上架定位：試作通過 ≠ 保證上架；WebKit 收音仍列未獲 Apple 明確背書的風險。隱私文字不承諾 Groq 不留資料（Groq 在可靠性／濫用調查情況可留存，ZDR 需另申請）。
- ✅ 步驟 4 計劃閘 R2（同日，codex）：**GO**，兩個 HIGH 已收斂、無新 findings。

## 步驟 4／5 實機驗收（2026-11-29，iPhone 14 Pro、iOS 27.2、Release、未接 Xcode）：✅ 通過
使用者回報全部通過：哨兵讀回一致 → 存真金鑰 → 首次同意（取消不錄、同意才錄）→ 備忘錄／訊息／Safari「說話 → 停止 → 插入」文字正確、不重複、連按只插一次 → 錄音中收起鍵盤或取消不出結果；內嵌同意列版面正常。
實作閘：獨立審查 GO（無 HIGH）→ 修 MED（同意改內嵌鍵、README、說明合併）→ 全新複審 GO → 再修 2 MED（同意列隨 invalidate 收起、同意後重跑守衛、鍵盤高 300pt）。測試：Swift 19、JS 18 全綠。
**iOS 試作完成：方案 A 可行。** 正式版待辦：鍵盤 UI 樣張、加入鍵盤引導畫面、tw.jackle.sayit 系列 ID、iCloud 帶入。
