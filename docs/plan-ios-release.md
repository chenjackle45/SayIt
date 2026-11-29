# iOS 正式版（tw.jackle.sayit）＋送審資料

> 建立：2026-11-29。前提：iOS 試作已實機通過（`docs/plan-ios-keyboard-trial.md` 步驟 4／5）；Mac iCloud 同步計畫已過閘（`docs/plan-mac-icloud-sync.md`，階段 1 金鑰鑰匙圈契約）。

## 要解決的問題
把試作（`com.sayit.ios.trial*`）變成能上架的正式版：正式 ID、從 iCloud 自動帶入金鑰／設定／詞庫、好用的鍵盤介面、加入鍵盤的引導，並備齊送審資料。

## 身分（新 ID，需使用者在 portal 註冊 ★）
| 目標 | bundle ID | 說明 |
|---|---|---|
| 主 App | `tw.jackle.sayit`（與 Mac 共用同一 App ID，平台已勾全平台） | App Store Connect 建 App 記錄時用 |
| 鍵盤 extension | `tw.jackle.sayit.keyboard` | ★ 需在 portal 新註冊 explicit App ID |
| 鑰匙圈群組 | `<前綴>.tw.jackle.sayit.shared` | 與 Mac 同一群組（iCloud 計畫 R1 M3 契約） |
試作 ID 留著不刪（App ID 刪了不能再用）。

## 資料從 iCloud 帶入（依 Mac 階段完成度）
| 資料 | 來源 | 依賴 |
|---|---|---|
| 金鑰 | iCloud 鑰匙圈：service `tw.jackle.sayit.apikey`、account `groq`…、同步、`AfterFirstUnlock` | Mac 階段 1 |
| 設定 | KVS（同 identifier） | Mac 階段 2 實驗通過才有；否則 iOS 用本機預設 |
| 詞庫 | CloudKit 私人庫（同 container） | Mac 階段 3；之前 iOS 不帶詞庫，只送 Whisper 預設 |
鍵盤 extension 只讀金鑰（共用群組），不直接連 CloudKit／KVS；主 App 把詞庫的 Whisper 名單整理好寫進 App Group 共用容器（★ 需新增 App Group entitlement，屆時同意）。

## 鍵盤介面
- 依使用者在樣張（`~/Documents/claude-html/2026-11/sayit-ios-keyboard-ui-2026-11-29.html`）拍板的版面實作；拍板後複製樣張進 `docs/demos/ios-keyboard/`，驗收做「樣張 vs 實畫面」對照。
- 沿用試作已驗證的收音（鍵盤內 WebKit）、轉文字、插入帳本、傳送同意。

## 加入鍵盤引導（主 App）
- 三步：加入鍵盤 → 開完整取用 → 允許麥克風，依拍板版型。
- 偵測「已加入」：`UITextInputMode.activeInputModes` 內含本鍵盤 bundle ID（主 App 回前景時重查）。**未實測**：iOS 27 是否仍能從主 App 看到第三方鍵盤的 identifier → 實作前先做探針；不行就改「使用者按『我加好了』＋鍵盤首次啟動時寫共用旗標」。
- 偵測「完整取用」：鍵盤 extension 啟動時把 `hasFullAccess` 寫進 App Group 旗標，主 App 讀。
- 偵測「麥克風」：主 App `AVAudioApplication.recordPermission`。

## 送審資料
- App 名稱、副標、描述、關鍵字、支援網址、隱私權政策網址（需使用者決定放哪：GitHub Pages 或 repo 內頁）。
- 截圖：6.9 吋與 6.5 吋 iPhone 各 3–5 張（主 App 引導、鍵盤錄音、轉文字預覽）。
- **App 隱私標籤**：收集「音訊資料」與「其他使用者內容（轉出文字）」→ 用途「App 功能」→ 與使用者身分不連結、不用於追蹤。語音送往使用者自填金鑰的 Groq 處理。
- **隱私說明不承諾 Groq 不留資料**：寫「錄音會送到 Groq 轉文字；Groq 如何保存資料依其政策，SayIt 無法控制」，附 Groq 隱私政策連結。
- **送審備註（給審查員）**：說明鍵盤需完整取用的原因（錄音送 Groq）、示範帳號不需要（使用者自備金鑰）→ 提供一組審查用 Groq 測試金鑰的方式（★ 需使用者決定：給審查員專用金鑰，用完撤銷）。
- **送審風險（寫明）**：①鍵盤 extension 內用 WebKit `getUserMedia` 收音，Apple 文件未明載鍵盤可取用麥克風，可能被以 4.4.1／2.5.1 拒；備案＝改由主 App 錄音後回到原 App 貼上（體驗較差）。②完整取用的說明若不夠具體可能被要求補充。

## 停點（★ 使用者）
portal 註冊 `tw.jackle.sayit.keyboard`、App Group；新增 entitlement（App Group、鑰匙圈群組改名）；App Store Connect 建 App 記錄；隱私政策網址；審查用金鑰；**送出審查**。

## 驗收
- 單元測試：沿用試作 Swift／JS 測試＋新增 iCloud 金鑰讀取、引導狀態判斷。
- 實機（Release、不接 Xcode）：Mac 填過金鑰的 Apple 帳號 → iPhone 首次開 App 不用填金鑰；備忘錄／訊息／Safari 各 5 次；引導三步打勾正確。
- 送審前 TestFlight 內部測試一輪。

## R1 修訂（2026-11-29，回應 2 HIGH＋9 MED；本段優先於上文）
**H1 離線輸入保底**：不論拍板哪個版面，鍵盤都加「切換打字」鍵 → 精簡本機字元鍵盤（英文字母、標點、空白、刪除、換行、地球鍵），不需完整取用、不需網路。驗收加「關完整取用＋飛航模式仍可打字」。樣張的語音區版面照拍板，打字保底三案共用。
**H2 隱私標籤**：撤回「與使用者身分不連結」的既定結論。送審前核對 Groq 帳號關聯與留存（Groq 隱私政策＋API 資料政策），再填「音訊資料」「其他使用者內容」與必要識別資料；「不追蹤」另行判斷（SayIt 本身無廣告、無追蹤 SDK）。
**M1 同步鑰匙圈契約**：查詢與寫入都帶 `kSecAttrSynchronizable = true`、service `tw.jackle.sayit.apikey`、account `groq`…、完整群組、`AfterFirstUnlock`；傳送同意仍存本機（不同步）。實機驗 Mac 寫入 → iOS 主 App → 鍵盤讀取，及遠端更換／刪除。
**M2＋M3 引導偵測改法**：不做私有 identifier 探針、不讀 `activeInputModes`。引導三步改為：①「前往設定」＋使用者按「我加好了」②完整取用：鍵盤啟動時寫「上次確認：已開／未開」③麥克風：主 App 查權限。主 App 加**試用輸入框**，讓使用者當場切到 SayIt 鍵盤驗證；勾勾文字寫「上次確認」，不宣稱即時偵測，也不擋試用。
**M4 App Group 延後**：首版不加 App Group；鍵盤「上次確認」旗標存在共享鑰匙圈群組（本機項目，不同步）。詞庫快照需要共用容器時再加。
**M5 隱私政策內容**：App 內設定頁有隱私政策連結；政策寫明：錄音與轉出文字送往使用者自填金鑰的 Groq、SayIt 不保存音訊到伺服器（SayIt 沒有伺服器）、金鑰經 iCloud 鑰匙圈在同一 Apple 帳號裝置間同步、撤回傳送同意的方法與「已送出的請求無法收回」；連 Groq 隱私政策與 API 資料政策。
**M6 收音風險措辭**：改為「Apple 舊版鍵盤指南明載鍵盤不可取用麥克風；實機可行不代表能過審」。送審前請使用者確認接受此風險。備案＝「使用者手動開主 App 錄音、手動返回原 App 貼上」（鍵盤不自動跳 App），切換備案另經產品決定。
**M7 首次上傳決定點（★）**：首次 TestFlight 上傳即鎖定 bundle ID；首版在 App Store Connect **關閉「在 Apple silicon Mac 上供應」**（Mac 已有 Developer ID 版）；記錄「日後若做 universal purchase 不能單獨移除平台」的長期取捨。
**M8 審查路徑**：主 App 保留手動填金鑰；驗一次「全新 Apple 帳號、無 Mac、無同步」的完整流程。審查用 Groq 金鑰放 App Store Connect 私密審查資訊，附操作步驟，審查與必要複審結束後才撤銷。
**M9 裝置範圍與產物**：首版**只支援 iPhone**（`TARGETED_DEVICE_FAMILY = 1`），免 iPad 截圖與版面；最低 iOS 17 保留，送審前用模擬器或手邊裝置測最低版本收音與權限（做不到就標未驗）。補 AppIcon、正式 archive 驗證。

## 使用者拍板（2026-11-29，樣張 `docs/demos/ios-keyboard/index.html`）
- **Q1 鍵盤版面＝A 極簡大按鈕**（轉完自動插入）。使用者補充：要像 Typeless 一樣**可以在麥克風與打字鍵盤之間切換**，讓輸出的文字可以直接修正。→ 與 R1 H1 的離線打字保底合併：大按鈕畫面有「切換打字」鍵，打字畫面有「切回麥克風」鍵；打字鍵盤是精簡本機字元鍵盤（英文字母、標點、空白、刪除、換行、游標左右移動以便修正），不需完整取用與網路。
- **Q2 加入鍵盤引導＝A 三步排同一頁**（依 R1 M2＋M3：「我加好了」＋上次確認＋試用輸入框）。

## R2 修訂（2026-11-29，回應 1 HIGH＋1 MED；本段優先於上文）
**H 裝置範圍**：主 App `TARGETED_DEVICE_FAMILY = 1`（只 iPhone，商店截圖只需 iPhone）；**鍵盤 extension 保留 `1,2`**（Apple 規定 extension 須支援 iPhone 與 iPad），版面用自動排版適應 iPad 寬度與橫直向，驗收加 iPad 模擬器直／橫向各一輪（大按鈕、切換打字、地球鍵可用）。
**M 完整取用旗標**：只在完整取用**開啟**時寫入「上次確認已開＋時間」；主 App 顯示「上次確認：已開（時間）」或「尚未確認」，不顯示「未開」，不宣稱即時狀態。實機驗一次「開啟→關閉→重啟鍵盤」：寫入失敗不影響鍵盤打字。
- 計劃閘 R3（2026-11-29）：**GO**（R2 的 HIGH、MED 收斂）。

## Apple 網站設定進度
- 2026-11-30：portal 註冊 `tw.jackle.sayit.keyboard`（Explicit，未勾任何功能；鑰匙圈群組不需 portal 功能）。
- 2026-11-30：App Store Connect 建立 App 記錄「SayIt:語音鍵盤」（使用者定名）：平台 iOS、主要語言繁體中文、Bundle ID `tw.jackle.sayit`、SKU `sayit-ios`、Full Access；Apple ID `6840703161`。
- 待辦：隱私政策網址；送審前在「價格與供應狀況」關掉「在 Apple silicon Mac 上供應」（M7）；EU 交易者身分（DSA）未提供前 EU 區不能上架。
