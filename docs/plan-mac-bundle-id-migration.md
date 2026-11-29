# Mac 換 bundle ID（tw.jackle.sayit）＋首次啟動自動搬資料

> 建立：2026-11-29。前因見 `docs/plan-icloud-feasibility.md`「com.sayit.app 無法註冊」與「換 ID 過渡設計」段（使用者拍板 A：自動遷移）。

## 要解決的問題
Mac iCloud 同步需要受管制 entitlement，必須用已註冊的 explicit App ID；`com.sayit.app` 註冊不了，已註冊 `tw.jackle.sayit`。換 ID 後 macOS 會把 App 當成新程式：資料夾、權限、WebKit 儲存都換位置。目標：舊使用者自動更新後**資料都在、知道要重開權限、開機啟動照常**。

## 範圍
- 只改 macOS：新增 `src-tauri/tauri.macos.conf.json` 覆寫 `identifier` 為 `tw.jackle.sayit`。Windows 仍是 `com.sayit.app`（Windows 的 ID 決定安裝與資料位置，換了會變成裝兩份）。
- 不做：iCloud、entitlement 變更（本卡不新增任何權限）、匯出→重裝→匯入流程（字典匯出入留作備援）。

## 受 ID 影響的東西（讀碼盤點）
| 東西 | 舊位置 | 換 ID 後 | 處理 |
|---|---|---|---|
| 設定（含 API 金鑰） | `~/Library/Application Support/com.sayit.app/settings.json` | 新資料夾 | **複製** |
| 資料庫（詞庫、歷史、用量） | 同上 `app.db`（＋`-wal`／`-shm` 若存在） | 新資料夾 | **複製** |
| 錄音 | 同上 `recordings/` | 新資料夾 | **複製** |
| 記錄檔 | `~/Library/Logs/com.sayit.app/` | 新位置 | 不搬（只是除錯用） |
| 主題快取 | WebKit localStorage（依 ID） | 遺失 | 不搬；主題正本在 settings.json `themeMode`，只差首屏可能閃一次 |
| 麥克風、輔助使用權限 | TCC 依 bundle ID | **無法搬** | 引導重開（見下） |
| 開機啟動 | `~/Library/LaunchAgents/SayIt.plist`，指向程式路徑 | 不變（名稱用 App 名、路徑同位置） | 不處理，實機驗 |
| 自動更新 | 原位置整包換 | 同 | 不處理，實機驗 |
| 單一實例 | 依 ID | 新舊不會同時跑（更新是取代） | 不處理 |
| 金鑰 | 目前在 settings.json，沒有用鑰匙圈 | 跟著複製 | — |

## 遷移規則（Rust，`#[cfg(target_os = "macos")]`，在 `setup` 最前面、任何外掛讀寫檔案前執行）
1. 新資料夾 = `app_data_dir()`；舊資料夾 = 同層 `com.sayit.app`。
2. **只在以下全成立時搬**：舊資料夾存在且含 `settings.json` 或 `app.db`；新資料夾**沒有** `settings.json` 也沒有 `app.db`；新資料夾沒有完成記號 `.migrated-from-com.sayit.app`。
3. 步驟：建暫存資料夾 `<新資料夾>/.migrating-<時間>` → 依序複製 `app.db`、`app.db-wal`、`app.db-shm`（存在才複製）、`settings.json`、`recordings/`（遞迴）→ 全部成功後逐一 rename 進新資料夾 → 寫完成記號（內容：時間、搬了哪些、各檔大小）。
4. 任一步失敗：刪暫存資料夾、不寫記號、寫 log，App 照常以空資料啟動；下次啟動會再試（因為新資料夾仍沒有資料）。
5. **舊資料夾完全不動**（不刪、不改），使用者可退回舊版。
6. 搬移成功後設一個旗標（寫進新 `settings.json`：`migratedFromLegacyId: true` 與 `migrationNoticePending: true`），供前端顯示提示。

## 權限引導
- 前端 Dashboard 啟動時：若 `migrationNoticePending` 為真 → 顯示一次性提示卡（shadcn Dialog）：「SayIt 換了新的系統身分，請重新開啟麥克風與輔助使用權限」，附兩個按鈕直接開對應的系統設定頁（沿用 v0.17 首次啟動引導的權限步驟與既有開設定頁指令），並註明系統設定裡會看到兩個 SayIt、舊的可以移除。
- 提示卡顯示的權限狀態用既有的權限檢查（麥克風、`AXIsProcessTrusted`）即時打勾；兩項都打勾或使用者按「之後再說」→ 清 `migrationNoticePending`。
- 不加新權限、不改 entitlement。
- 五語系 i18n。

## 測試
- Rust 單元測試（純函式，對暫存目錄）：①舊有新無 → 搬、記號寫入、舊不變 ②新已有資料 → 不搬 ③已有記號 → 不搬 ④舊不存在 → 不搬 ⑤複製中途失敗（模擬：recordings 下放無權限讀的檔）→ 新資料夾沒有半套資料、舊不變 ⑥WAL 存在 → 一起搬，用 sqlite 開新檔能讀到 WAL 裡的資料。
- 前端：提示卡顯示／清旗標的元件測試；五語系 key 對齊。
- `cargo clippy --workspace --all-targets -- -D warnings`、`cargo test`、vitest、vue-tsc、eslint。
- Windows 不受影響：`cfg` 限 macOS；CI windows runner 編譯。

## 實機驗收（使用者 Mac；用測試版不動正式資料前先備份）
1. 安裝 v0.17（或當時最新公開版），正常使用（有詞庫、歷史、錄音、金鑰），開機啟動打開。
2. 用 updater 指向的測試發佈更新到新版（或直接以新版 .app 覆蓋同位置，模擬更新）。
3. 檢查：設定與金鑰還在、詞庫數量與歷史筆數與舊版一致、錄音能播放、主題正確；出現權限提示卡、重開後錄音與貼上正常；重開機後 SayIt 自動啟動；舊資料夾仍在。
- 注意：實機驗收需要真的換 ID 的簽章版本。dev 版（debug 打包）一律不搬（實作閘 F1），搬移邏輯只用單元測試驗；自動更新與開機啟動要用簽章 Release。

## 風險
- 自動更新跨 bundle ID 是否會被 macOS 或 updater 拒絕：**未實測**，是本卡最大不確定處 → 實作前先做最小實驗（舊 ID 版本裝好 → 用簽章新 ID 版覆蓋同路徑 → 開啟）。
- 公證：新 ID 不需 profile（本卡不加 entitlement），Developer ID 簽章照舊。
- 使用者若手動裝過兩份，舊資料夾與新資料夾都有資料 → 規則 2 不搬，以新資料為準（寫 log）。

## 需使用者決定
- 無（範圍與過渡方式已拍板）。發版、push 照例另問。

## R1 修訂（2026-11-29，回應計劃閘 NO-GO 五 HIGH＋五 MED＋一 LOW；本段優先於上文）
**H1 時機**：遷移寫成自家小外掛 `legacy_migration`，在 `tauri::Builder` 裡排在 single-instance 之後、sql／store 之前註冊；外掛的 setup 依註冊順序在建立任何 WebView 前同步執行（Tauri 2.10.2 `app.rs` 先初始化外掛、後建視窗），所以早於兩視窗的 store／`Database.load`。測試：外掛順序斷言＋實機驗兩視窗首次開檔時新資料夾已完整。
**H2＋H3 失敗與原子性**：
- 暫存資料夾改放同層 `~/Library/Application Support/tw.jackle.sayit.migrating`；全部檔案、完成記號、`settings.json` 內的 `migrationNoticePending: true` 都先寫進暫存，再**整個資料夾一次 rename** 成 `tw.jackle.sayit`（同一磁碟區的目錄 rename 是原子的）。
- 目的資料夾已存在但沒有 `settings.json`／`app.db`（只剩系統雜檔或空資料夾）→ 先移成 `tw.jackle.sayit.empty-<時間>` 再 rename；有任一資料檔 → 不搬（以新資料為準，寫 log）。
- 舊資料存在而遷移失敗：**不讓 App 用空資料繼續啟動**。顯示原生警告視窗（用既有 objc 呼叫 NSAlert，不加套件）：「資料搬移失敗：<原因>。你的資料仍完整保存在舊位置。按『重試』再試一次，或『結束』後回報。」重試＝再跑一次遷移；結束＝退出 App。新資料夾因此保持沒有資料，下次啟動會再試。測試：失敗→重啟→成功。
**H4 來源停寫**：遷移前用 NSRunningApplication 查 bundle ID `com.sayit.app` 是否仍在執行；在執行時等最多 10 秒（自動更新重啟時舊程序正在退出），仍在就跳 NSAlert：「請先結束舊版 SayIt」＋重試／結束。來源停寫後才依序複製 `app.db`、`-wal`、`-shm`（同一時間點的一組檔案即一致）。測試：舊版開著時不搬。
**H5 真正的自動更新實驗（實作前的阻塞實驗）**：在使用者 Mac 本機做，不經 CI、不動公開 release：
1. 本機 Developer ID 憑證已有（`security find-identity` 實查：Developer ID Application: Tai-Cheng Chen）。
2. 舊版：現行碼（`com.sayit.app`）版本 `0.18.0-exp.1`，updater endpoint 用實驗設定覆寫成 `http://127.0.0.1:<port>/latest.json`，用 `~/.tauri/sayit.key` 簽 updater。
3. 新版：加 `tauri.macos.conf.json`（`tw.jackle.sayit`）版本 `0.18.0-exp.2`，同 updater key 簽、Developer ID 簽章（不公證，本機下載無隔離屬性；若被 Gatekeeper 擋，再加公證）。
4. 本機 static server 放 `latest.json`＋新版更新包 → 開舊版 → App 內「檢查更新」→ 下載、替換、自訂重啟 → 確認新程序的 bundle ID、資料已搬、開機啟動照常。
5. 實驗用另開的 macOS 使用者帳號，或把使用者正式資料夾先備份＋實驗結束還原（實驗前問使用者選哪個）。實驗版不發佈。
**M1 錄音絕對路徑**：`retranscribe_from_file` 在 Rust 端改成：傳入路徑位於舊資料夾 `…/com.sayit.app/recordings/` 時，改用 `<目前 app_data_dir>/recordings/<檔名>`。不改 DB。測試：舊路徑仍能重新辨識（舊資料夾移走後）。
**M2 麥克風**：換 ID 後麥克風狀態是「尚未決定」，**第一次錄音時 macOS 會自動跳授權視窗**（App 已有 `NSMicrophoneUsageDescription`），不用另做請求 API；提示卡只寫「第一次錄音時系統會詢問麥克風，請按允許」。輔助使用沿用既有 onboarding 的「檢查＋重新初始化 listener」流程與打勾邏輯。文案不保證系統設定會出現兩個 SayIt（改寫「可能會看到舊的 SayIt，可以移除」）。
**M3 隱藏啟動**：`migrationNoticePending` 為真時，忽略「啟動時隱藏主視窗」，強制顯示 Dashboard 一次。提示卡按「之後再說」後，設定頁權限區仍可再進入（沿用既有入口）。測試：隱藏啟動＋已完成 onboarding＋已有金鑰。
**M4 鑰匙圈實驗腳本**：`scripts/keychain-exp-build.sh` 改讀合併後的有效 macOS ID，並核對最終 `CFBundleIdentifier`、簽章 identifier、application identifier、profile 四者一致。
**M5 dev 驗收不碰正式路徑**：遷移核心寫成純函式（參數＝來源與目的路徑），單元測試全用暫存資料夾；整合驗收只走 H5 的隔離方式。
**L1 打包身分斷言**：加一條 vitest 讀設定檔：`tauri.macos.conf.json` 只含 `identifier: tw.jackle.sayit`；`tauri.conf.json` 仍是 `com.sayit.app`。

## R2 修訂（2026-11-29，回應 1 HIGH＋1 MED；本段優先於上文）
**H5 補**：實驗專用設定檔 `src-tauri/tauri.update-exp.conf.json`（只在實驗打包用 `--config` 合併，不進正式打包）明列 `plugins.updater.endpoints: ["http://127.0.0.1:<port>/latest.json"]` 與 `plugins.updater.dangerousInsecureTransportProtocol: true`（updater 2.10.0 Release 預設拒絕非 HTTPS）。加 vitest 斷言：正式 `tauri.conf.json`／`tauri.macos.conf.json` 不含 `dangerousInsecureTransportProtocol`。
**M3 改**：不新增設定頁入口。「之後再說」只關閉本次顯示；只要輔助使用仍未授權，`migrationNoticePending` 保持為真，下次啟動 Dashboard 會再出現提示卡（含強制顯示 Dashboard）。輔助使用確認授權（沿用既有「檢查＋重新初始化 listener」成功）後才清旗標。麥克風不納入判斷（無查詢 API，由首次錄音系統詢問）。測試：之後再說 → 重啟仍出現；授權後 → 清旗標不再出現。

## R3 結論（2026-11-29）
- R3：H5、M3 延後入口已收斂；所有 HIGH 收斂。
- 剩 1 MED（重啟 listener 指令不等建立結果就回成功）**跳過，理由：不在 scope＋pre-existing**——本卡只需知道「使用者有沒有重開輔助使用」，旗標改為**以系統授權檢查（AXIsProcessTrusted）為真即清**，並接 composable 的完成回呼、不接混合「完成／稍後」的關閉事件。listener 建立失敗是既有 onboarding 行為，與換 ID 無關。
- 計劃閘：**視為 GO**（high+ 全收斂，MED 明示理由跳過）。
- 下一步：先跑 H5 自動更新實驗（阻塞），實驗前問使用者用另開 macOS 帳號還是備份正式資料夾；實驗通過才實作。

## H5 跨 ID 自動更新實驗結果（2026-11-29，使用者 Mac，**通過**）
- 舊版：`com.sayit.app` `0.18.0-exp.1`（Developer ID 簽、未公證、本機建置）；新版：`tw.jackle.sayit` `0.18.0-exp.2`（同 updater key）；本機 `http://127.0.0.1:8765/latest.json`。
- 流程：開舊版 → 啟動 5 秒自動檢查、背景下載（05:25:50）→ 使用者在對話框按「安裝並重新啟動」→ App 自己重開。
- 結果：執行中程式換成新 PID；`/Applications/SayIt.app` 變成 `tw.jackle.sayit` `0.18.0-exp.2`；`codesign --verify --deep --strict` 通過；`~/Library/LaunchAgents/SayIt.plist` 不變（指向同路徑）；舊資料夾 `com.sayit.app` 保留、新版建了空的 `tw.jackle.sayit`（本實驗尚無遷移碼，符合預期）。
- 未驗：重開機後開機啟動實際生效、公證版的 Gatekeeper（`spctl` 報 Unnotarized，正式版 CI 會公證）、權限重開→ 留給實作後的最終實機驗收。
- 本機建置注意：本機 rustc 1.88 搭配新版系統連結器，release 的 `strip` 會把 proc-macro 動態庫弄壞（`mis-aligned LINKEDIT string pool`）；本機建置加 `CARGO_PROFILE_RELEASE_BUILD_OVERRIDE_STRIP=false` 即可，不改 Cargo.toml。CI 不受影響。
- 還原：實驗版 App 與新建資料夾已移進 `~/sayit-exp-backup-20261129/`；`/Applications/SayIt.app` 已放回 0.17.0（`codesign`、`spctl` 通過）；資料 151 詞、10,106 筆歷史，settings 內容與備份相同。

## 實作閘紀錄（2026-11-29）
- 第 1 輪（Claude 審）NO-GO：HIGH 隔離身分也會搬＋MED 等舊版 run loop 不轉＋MED log 遺失 → codex 修。
- 第 2 輪（全新 context）NO-GO：HIGH F1 `pnpm tauri dev` 識別碼也是 `tw.jackle.sayit` → 加「只有 release 打包才搬」。
- 第 3 輪（全新 context）NO-GO：HIGH 鑰匙圈實驗打包（`sayit_keychain_exp`）走 release、識別碼相同仍會搬 → 呼叫端加 `!cfg!(sayit_keychain_exp)`。
- **驗搬移的方式**：只有 release 打包會搬（`pnpm tauri build --debug` 不搬）。整合驗收用 release 實驗打包（H5 的 update-exp 設定），且先備份正式資料夾或用隔離帳號——實驗版會真的搬。
- 擱置 LOW：舊 settings.json 損毀時每次啟動都停在「重試／結束」（R1 刻意選擇失敗不啟動，生產者罕見）；`migratedFromLegacyId` 無讀取者（規格規則 6 明列，建議改規格）；重試時程序清單快取（推論、未實測）。

## 實機驗收（2026-11-29，release 打包 0.18.0-exp.4＝c31f47d，本機更新伺服器）
| 項目 | 結果 |
|---|---|
| 舊 ID 版（com.sayit.app）自動更新到新 ID 版 | ✅ 使用者按「安裝並重新啟動」，Info.plist 變 tw.jackle.sayit |
| 詞庫 151／歷史 10,113／錯字配對 1／錄音／設定 | ✅ 與舊資料夾一致；錄音 222→209 為「3 天自動清理」所致（舊資料夾同步減少，被刪 13 檔皆 11-26） |
| 舊資料夾保留 | ✅ |
| 金鑰搬進 iCloud 鑰匙圈 | ✅ settings.json 四個金鑰欄位移除；搬後錄音轉文字貼上正常 |
| 已有權限時 | ✅ 搬移說明自動關閉（權限輪詢即清旗標），使用者無感 |
| 缺權限時（tccutil reset 後） | ✅ 主視窗自動開啟並顯示「SayIt 換了新的系統身分」說明（截圖） |
| 重開權限後恢復 | ✅ 使用者開輔助使用＋麥克風後錄音貼上成功（23:37 新紀錄寫入）；說明旗標自動清除＝對話框依權限輪詢自動關閉 |
| 重開機後開機啟動 | ⏭ 使用者暫時無法重開機，先跳過（LaunchAgent 指向 /Applications/SayIt.app 路徑不變，推論不受影響，未實測） |

### 驗收發現（2026-11-29 23:4x）
- 缺權限時按「之後再說」關掉說明後，側欄仍顯示「就緒」，但快捷鍵完全沒反應（使用者實測）。使用者沒有任何提示可循。建議修法：側欄在缺輔助使用權限時改顯示「缺輔助使用權限」＋「開啟設定」按鈕；未修前列為 v0.18 已知問題，發版前需決定修或延後。
- 驗收後還原：App 換回正式 0.17.0（com.sayit.app，簽章驗證通過）；新資料夾移到 `~/sayit-accept-backup-20261129/tw.jackle.sayit-after-accept`（不刪）；舊資料夾詞庫 151、歷史 10,113、四把金鑰皆在。驗收期間在新版錄的 3 句不帶回。

## 正式版實機驗收（2026-11-30，公開版 v0.18.1，GitHub 自動更新）
| 項目 | 結果 |
|---|---|
| 正式 0.17.0（com.sayit.app）自動更新到 0.18.1 | ✅ 使用者 App 內更新；`/Applications/SayIt.app` 的 CFBundleIdentifier＝tw.jackle.sayit、版本 0.18.1 |
| 搬移標記 | ✅ `.migrated-from-com.sayit.app` 01:57:52 建立；`migratedFromLegacyId: true` |
| 詞庫／歷史／用量 | ✅ 詞庫 151＝151；歷史 10,126→10,127、用量 17,846→17,847（各多 1＝更新後的測試錄音） |
| 錄音 | ✅ 222→167：少的 56 檔最新 11-27 01:56、留下的最舊 11-27 02:23，正好是「3 天自動清理」的切點；新增 1 檔＝測試錄音 |
| 舊資料夾保留 | ✅ com.sayit.app 原樣在，四把金鑰欄位仍在舊 settings.json |
| 金鑰進鑰匙圈 | ✅ 新 settings.json 四個金鑰欄位移除，測試錄音轉文字 status＝success（金鑰只剩鑰匙圈可讀）；`security` 指令看不到 data-protection 項目屬預期，其餘三家金鑰未逐一實測 |
| 權限說明 | ✅ 使用者重開權限後錄音貼上成功；`migrationNoticePending: false` |
| 開機啟動 | ⚠️ 未重開機實測。檢查 LaunchAgent 時發現它指向 11/29 啟動檢查用的 debug 測試版（我造成的污染，不是產品行為）；0.18.1 啟動沒有改寫它＝正式使用者的 LaunchAgent 維持指向 `/Applications/SayIt.app`，路徑不變。待使用者還原後重開機實測 |
