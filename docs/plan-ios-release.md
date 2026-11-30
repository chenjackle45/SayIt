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

## 第一刀實作（2026-11-30）

正式身分與鑰匙圈契約已實作；Swift 純單元測試 27/27、JS 18/18 通過。指定 iPhone 模擬器測試受沙箱限制未能執行，不能視為 iOS 模擬器驗收通過；Mac → iPhone 實際同步仍待使用者實機。未 commit、未 push。

| 要做 | 檔案與結果 |
|---|---|
| 1、2、6：ID／群組／裝置／產生專案 | `ios/project.yml`、`ios/SayIt.xcodeproj/project.pbxproj`、`ios/App/Info.plist`、`ios/App/SayIt.entitlements`、`ios/Keyboard/Info.plist`、`ios/Keyboard/SayItKeyboard.entitlements`：主 App `tw.jackle.sayit`／family `1`；鍵盤 `tw.jackle.sayit.keyboard`／family `1,2`。兩個 target 的 Info 與 entitlement 都只用 `$(AppIdentifierPrefix)tw.jackle.sayit.shared`，未加 App Group、iCloud 或 CloudKit entitlement。Debug／Release 均已核對。 |
| 3、5：金鑰契約／手動填入 | `ios/Shared/TrialKeychain.swift` 改名為 `SharedKeychain.swift`；read／update／add／delete 共用純 query builder，與 Mac 的 class／group／service／account／sync／Data Protection 契約一致，API 寫入 `AfterFirstUnlock`。`ios/App/SayItApp.swift` 手動填入與刪除已走新項目，修正同步文案；`ios/Keyboard/KeyboardViewController.swift` 所有呼叫點同步改名，真正送出前仍重新讀金鑰。只有 `errSecItemNotFound` 回 nil，其他 OSStatus 拋錯；成功卻無法解碼回 `errSecDecode`，不當作沒有。 |
| 4：本機同意與完整取用紀錄 | 同群組的 `tw.jackle.sayit.local`、`Synchronizable=false`、`WhenUnlockedThisDeviceOnly`，與 API 金鑰分開；保留原哨兵。鍵盤出現時只在完整取用開啟才記錄確認時間，關閉不覆寫、不刪除；寫入錯誤不逸出、不擋本機按鍵。未新增介面或引導。 |
| 7、8：測試與進度 | 新增 `ios/Tests/SharedKeychainTests.swift` 共 8 條：完整 query 每個屬性／寫入屬性、讀取三態與錯誤訊息、local 不同步、確認時間與寫入失敗；`ios/README.md` 更新契約與測試方式，本段記錄驗證界線。 |

代決：完整取用「上次確認已開＋時間」存 ISO 8601 字串；時間存在即代表曾確認已開，關閉時保留歷史。若後續需要不同顯示格式，由引導畫面讀取後轉換，不另加同步項目。

測試指令與結果原文摘要：
- `xcodegen generate --spec ios/project.yml --project ios`：exit 0，`Created project at …/ios/SayIt.xcodeproj`。
- `xcrun simctl list devices available`：exit 1，`CoreSimulatorService connection became invalid`／`Operation not permitted`，無法取得可用裝置名稱。
- `xcodebuild test -project ios/SayIt.xcodeproj -scheme SayIt -destination 'platform=iOS Simulator,name=iPhone 17' CODE_SIGNING_ALLOWED=NO`：exit 70，`Unable to find a device matching the provided destination specifier`；前置原因為 CoreSimulator 沙箱連線失敗，未執行測試。
- 替代純單元驗證：`python3 /private/tmp/sayit-ios-first-cut/verify.py --baseline` 以 Xcode 的 macOS XCTest framework／Swift overlay 將目前所有 Shared 與 `*Tests.swift` 編成 bundle，再跑 `xcrun xctest /private/tmp/sayit-ios-first-cut/baseline/SharedTests.xctest`：`Executed 27 tests, with 0 failures (0 unexpected)`，其中既有 19 條、新增 8 條；獨立複查也重跑最新 bundle 27/27。此為相同測試的 macOS 執行結果，不取代 iOS 執行。
- `node --test ios/Tests/web-audio-capture.test.cjs`：exit 0，`tests 18`／`pass 18`／`fail 0`。
- `xcrun --sdk iphonesimulator swiftc -sdk /Applications/Xcode.app/Contents/Developer/Platforms/iPhoneSimulator.platform/Developer/SDKs/iPhoneSimulator.sdk -target arm64-apple-ios17.0-simulator -module-cache-path /private/tmp/sayit-ios-first-cut/keyboard-module-cache -typecheck ios/Shared/*.swift ios/Keyboard/*.swift`：exit 0。主 App 以相同 SDK／target，對 Shared＋`ios/App/SayItApp.swift` 加 `-Xfrontend -disable-sandbox` 通過（避免 SwiftUI macro 的巢狀 sandbox 啟動失敗）；Shared＋所有 Swift 測試也以 iOS XCTest framework／Swift overlay 型別檢查通過。型別檢查不代表完整 App build／執行通過。
- `git diff --check` 與 `plutil -lint`（兩 Info、兩 entitlement、project.pbxproj）：全通過。計劃閘與兩輪獨立唯讀實作複查均 GO，零 finding。

消融：在 `/private/tmp/sayit-ios-first-cut/` 的副本逐項拿掉／退化，共 32 個變體；6 個編譯拒絕、25 個測試斷言失敗、1 個強制寫入遇錯崩潰，無仍綠項目。工作樹不曾套入變體；完整指令、各變體與原文日誌在該暫存目錄的 `verify.py`、`ablation-results.json`、各變體 `build.log`／`tests.log`（本機暫存證據，非長期測試依賴）。

| 元素 | 拿掉後結果 |
|---|---|
| `SharedKeychain` 型別、四個新靜態 helper、完整取用 account | 各自拿掉共 6 個，編譯失敗，實際呼叫或測試找不到必要元素。 |
| query 的 class／group／service／account／sync／Data Protection 六屬性 | 分別移除後，精確字典測試失敗。 |
| group 參數、API／local service 分流、sync true／false 分流 | 各自改成固定值後，另一 prefix 或對應 API／local 測試失敗。 |
| value 參數、API／local accessibility 分流 | 移除值或分流後，資料／`AfterFirstUnlock`／`ThisDeviceOnly` 屬性測試失敗。 |
| not-found 分支、成功狀態守衛、status／result 參數、解碼守衛、解碼原因碼、OSStatus 訊息 | 各自拿掉或退化後，三態／值／失敗原因與訊息測試失敗；保留所有分支及原因碼。 |
| 完整取用 guard、date 參數、確認 account、寫入動作 | 各自拿掉或退化後，關閉不寫／確認時間／正確 account／確實嘗試寫入的測試失敗。 |
| 確認寫入的失敗吞收 | 改為 `try!` 後，假寫入丟出 OSStatus，XCTest process signal 5 終止；原版不逸出。 |

未驗：使用者實機以正式簽章／群組讀到 Mac 寫入的金鑰（主 App → 鍵盤）、遠端換 key／刪 key；全新 Apple 帳號無 Mac 的手動金鑰流程；完整取用開啟→關閉→重啟鍵盤且本機按鍵正常；iPhone／iPad 模擬器執行、iOS 17 收音與權限、完整 archive／TestFlight。後續介面、引導、打字鍵盤不在本刀。

## App 隱私標籤草案（2026-11-30，未填，等使用者過目）
查證來源（2026-11-30 讀取）：
- Groq〈Your Data〉https://console.groq.com/docs/your-data ：預設不保留推論資料（含語音轉錄）；排查錯誤或調查濫用時可暫存輸入輸出，最多 30 天；金鑰持有者可在 Data Controls 開零資料保留。
- Groq Services Agreement（2026-06-22）§4.2：未經客戶同意不得用 inputs／outputs 訓練；資料屬於金鑰所屬帳號。
- Apple App Privacy Details：資料離開裝置、且你或第三方夥伴保留超過即時處理所需時間，就算收集。頁面沒寫「用使用者自己的金鑰直連第三方」這種情況。

草案（保守申報）：
| 項目 | 答案 | 理由 |
|---|---|---|
| 收集類型 | 音訊資料（Audio Data） | Groq 可能暫存最多 30 天，開發者無法保證關閉 |
| 用途 | App 功能 | 只用來轉文字 |
| 連結到使用者 | 否 | 開發者沒有伺服器、拿不到身分；資料歸使用者自己的 Groq 帳號 |
| 追蹤 | 否 | 不放廣告、不追蹤；Groq 合約不得訓練 |
| AI 整理（使用者選的服務） | 文字內容（Other User Content），同上 | 依使用者選的服務各自政策 |
未確認：Groq 算不算 Apple 定義的「第三方夥伴」。不申報「不收集」，避免審核風險；送審時可在備註說明。

## 鍵盤樣張拍板（2026-11-30）
樣張：~/Documents/claude-html/2026-11/sayit-ios-keyboard-v2-2026-11-30.html（獨立審查兩輪，第二輪「可以給使用者挑」）。
- Q1 打字模式保留「修正」頁（移游標、刪前一詞、撤銷剛才那段、重講、全形標點）。
- Q2 頂列放「言」圖示＋SayIt 字樣。
- 待實機確認 8 項（第二刀最先做的實機小實驗）：共用鑰匙圈讀金鑰、毛玻璃背景、撤銷整段／刪掉剛才那段再重講（含游標移動偵測）、LINE／微信讀選取、⑦ 前往設定的開法、⑧ 麥克風被拒的偵測與設定路徑、⑨ 離線偵測、鍵盤確切高度。
- 代寫文字待改：⑥ 設定路徑「設定 › 語音服務」要對照主 App 實際選單。

## 第二刀計畫（2026-11-30）：鍵盤介面＋加入引導
依據：樣張 `docs/demos/ios-keyboard/v2.html`（已拍板）、本檔 R1／R2 修訂。只改 `ios/`。

**分兩步，先實驗後介面**
1. **實機小實驗（先做，結果寫回本檔）**：在現有試作鍵盤加一個隱藏的除錯頁，逐項記錄：①共用鑰匙圈讀到 Mac 寫入的金鑰 ②`documentContextBeforeInput` 在備忘錄／訊息／Safari／LINE 能讀回多長 ③`selectedText` 在上述 App 讀不讀得到 ④`textDidChange` 在游標被使用者移動時會不會觸發 ⑤從鍵盤開「設定」的可行方法 ⑥WebKit 收音被拒時拿到的錯誤與權限掛在哪個 App 名下 ⑦`NWPathMonitor` 在鍵盤內是否即時 ⑧鍵盤實際高度。實驗結果決定下面哪些功能照樣張做、哪些降級。
2. **介面**（實驗後）：
   - 頂列：「言」圖示＋SayIt、語音／打字切換膠囊、錄音紅點與計時、轉文字中小標、待插入條（含 ✕）。
   - 語音頁：大按鈕＋全形逗號＋刪除＋空白＋return（讀 `returnKeyType`）；流程五態與四種錯誤（逾時可重試／401 換金鑰／沒聽到重錄／429 稍後再試），每種都可放棄；錄音與轉文字中左鍵變「取消」；鍵盤收起時停止錄音並丟棄。
   - 打字頁：ABC（含 shift、123、符號）與「修正」兩頁。修正頁：全形標點、游標左右、刪前一詞、刪除、撤銷剛才那段（用自己記的插入長度；游標移過或長度對不上就停用）、重講剛才那段／重講選取的字。
   - 環境狀況依「未開完整取用 → 沒有金鑰 → 麥克風被拒 → 離線」順序只顯示第一個；說明卡不遮逗號與刪除。
   - 地球鍵依 `needsInputModeSwitchKey`；鍵盤 extension 版面用自動排版，iPad 直橫向可用（R2 H）。
   - 主 App：三步引導（前往設定＋「我加好了」、完整取用「上次確認」、麥克風權限）＋試用輸入框；金鑰頁加「刪除會連 Mac 一起刪」提示（第一刀審查 LOW）；隱私政策連結。
3. **不做**：詞庫帶入（排在 Groq 接線實機驗證之後，另一刀）、AI 整理、iPad 專屬版面。

**驗收**
- 單元測試：狀態機（五態×四錯誤×四環境的顯示優先序）、撤銷長度帳本、刪前一詞的切詞規則、return 文字對照。
- 建置：`xcodebuild -destination 'generic/platform=iOS' build`；macOS XCTest harness 全綠。
- 實機（使用者，Release、不接 Xcode）：備忘錄／訊息／Safari 各 5 次錄音插入；關完整取用＋飛航模式仍可打字；Mac 的金鑰帶到 iPhone；引導三步打勾正確。
- 「樣張 vs 實畫面」截圖對照。

### 第二刀計劃閘 R1（2026-11-30）：NO-GO，HIGH 3／MED 3 → 本段修訂（優先於上文）
**順序與範圍（代決：拆刀不刪功能，三刀都在送審前完成）**
- **2a 實機閉環**：用現有試作介面跑一次「同意→錄音→停止→真實 Groq 轉錄→插入」，Mac 的金鑰從 iCloud 鑰匙圈帶入（MED 5）。同一個實驗版本順便記錄八項實驗；實驗用的除錯資訊放在一次性實驗版本，不進正式版（MED 6）。
- **2b 介面**：頂列、語音頁、ABC 打字、修正頁的「全形標點、游標左右、刪前一詞、刪除」、環境提示、地球鍵、主 App 引導與試用輸入框。錯誤只給「重錄／放棄」，不保留音訊。
- **2c 整段修正**（2b 實機通過後、送審前）：撤銷剛才那段、重講剛才那段／重講選取的字、逾時與 429 保留音訊重試。這三項風險最高，等 2a 的實驗數據定規則。
代決理由：使用者拍板「保留修正頁」是要整頁功能；拆成 2b／2c 只改先後，不少做。要改回同一刀，只需把 2c 併回 2b。

**HIGH 2 待插入的啟用條件（2b）**：開始錄音時記下 `documentIdentifier`。轉文字期間只要發生下列任一件，結果就不自動插入，改放頂列「點此插入」：`documentIdentifier` 改變、收到 `textDidChange`／`selectionDidChange`、使用者按了任何鍵（含傳送）、目前有選取文字。測試：每個條件各一條「不自動插入」，加一條「什麼都沒發生 → 自動插入」。

**HIGH 3 收起鍵盤（2b）**：每次錄音有一個世代編號。`viewWillDisappear`、按取消、按放棄時：停止收音、丟棄音訊、取消上傳、世代編號加一；晚到的轉錄結果世代不符就丟掉，不插字也不進待插入。測試涵蓋四階段：錄音中、上傳中、錯誤顯示中、待插入中；重開鍵盤不重送。另測「錄音中切到打字頁，錄音繼續」。

**HIGH 1 撤銷／重講誤刪（2c）**：不只比長度。條件改成：`documentIdentifier` 不變、插入後沒收到任何文字或選取變動通知、`documentContextBeforeInput` 結尾逐字等於自己插入的那段；任一條不成立就停用。讀不回整段（被截斷）也停用。2c 驗收加：等長改寫、換欄位、選字、長段截斷四案都不誤刪。

**MED 4 環境優先序**：測四個條件的 16 種組合都顯示正確的第一順位，再測逐項恢復後露出下一項；鑰匙圈「讀取失敗」和「確定沒有」分開顯示。

### 第二刀計劃閘 R2（2026-11-30）：NO-GO，HIGH 1／MED 2 → 本段修訂
R1 的 6 項：5 項解決、HIGH 1 部分解決。本輪三條處理：
- **HIGH（2c）**：本鍵盤自己的任何編輯或移動（游標左右、刪除、刪前一詞、打字、標點、return）一律直接作廢撤銷資格，不靠系統通知。補測：「原文『好』＋插入『好』＋本鍵盤左移一次、沒有任何通知 → 撤銷停用」。
- **MED（2c）**：補三條成功路徑測試：正常撤銷、正常重講替換、取消或失敗時原文保留。重講規則：轉錄成功前不刪原文；成功時目標仍符合條件才替換，不符合就轉「點此插入」。「重講選取的字」以按下當下的 `selectedText` 為目標，按下後選取變動就轉待插入。
- **MED（2a／2b）**：2a 實驗加測 return 實際行為：備忘錄換行、訊息、Safari 搜尋各按一次，記錄宿主做了什麼；2b 驗收加同樣三案。
- **閘門安排**：剩下的問題都在 2c，或已按建議補上，所以 2a、2b 依本版動工。2c 動工前另跑一次計劃閘。

## 2a 實驗版本（2026-11-30）

範圍：沿用第一刀介面跑實機閉環，只有帶 `SAYIT_EXPERIMENT` 的版本多「實驗」鍵與文字紀錄。未實作 2b／2c；不改 ID、entitlement、錄音→Groq→插入流程。以下結果尚待使用者實機填寫。

**怎麼建**（repo 根目錄；完整簽章／安裝與 macOS XCTest 指令見 `ios/README.md`）：
```sh
(cd ios && xcodegen generate)
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO \
  SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT' \
  -derivedDataPath /private/tmp/sayit-ios-2a/experiment-build build
```
這條只驗編譯；裝機改用實機 UDID、自動簽章並拿掉 `CODE_SIGNING_ALLOWED=NO`，仍帶實驗旗標。正式建置拿掉整個 `SWIFT_ACTIVE_COMPILATION_CONDITIONS` 參數。不要把無簽章產物當可安裝版本。

**代決**：回呼來源／採手動分段，不推斷因果／UIKit 回呼沒有提供來源證明／之後可依實機結果改實驗操作，不影響正式鍵盤。開設定／同一鍵分兩次依序測／第一種跳走後不能可靠地立即測第二種／若要改連續執行只需改實驗程式。

**實機共通操作（Release，不接 Xcode；僅用自己準備的測試文字與測試對話）**
- [ ] 記下機型、iOS 版本、各宿主版本、直／橫向；確認鍵盤有「實驗」鍵。主 App 寫哨兵，完整取用開啟後鍵盤確認一致。
- [ ] Mac 已有 Groq 金鑰時，不在 iPhone 手動重填；開面板「讀取」，截①，確認狀態為「有值」並記下字元長度（Groq 金鑰都以 `gsk_` 開頭，前碼人人相同，只能比長度；Mac 的 `security` 指令讀不到同步鑰匙圈項目，所以只驗「有值」＋長度落在 Groq 金鑰常見範圍；之後能用 iPhone 真的轉出文字，就證明是同一把可用金鑰）。金鑰不存在／讀取失敗也原樣填表；四碼以下全遮，不截完整金鑰。
- [ ] 在四個 App 各放入含中文、emoji、換行的短文，再放入至少 2,000 字的測試長文，游標移到開頭／中間／結尾，每次「讀取」截②③；記下已知全文字數與可讀上下文長度，觀察截斷。再選取一段、取消選取，各「讀取」截③，保留 nil／非 nil 與長度。
- [ ] 本鍵盤段：「歸零」→「關閉」→依序按「測試／空白／刪除」→「實驗」，截④。宿主段：「歸零」→「觀察宿主點游標」→不按原鍵盤，直接在宿主點另一個游標位置／改選取→「讀取」，截④；兩種操作分次歸零。記錄四種通知各自次數與最後時間，零次也填零。分段只表示操作條件。
- [ ] 關閉面板，沿用「同意→錄音→停止→真實 Groq 結果→插入」，每個 App 各 5 次，目視文字正確、無重複；按「插入」兩次不能重複插入。截插入前結果及插入後宿主（避開真實對話）。本工具沒有代跑付費 API。
- [ ] 每個 App 按原「換行」一次，截宿主實際畫面，再開面板捲至⑨截 return 原始值與上下文差異；目視記換行／送出／搜尋／無動作。讀取差異不是宿主動作證明。
- [ ] 面板「開設定」第一次測 extensionContext，目視是否進設定、進哪一頁；回鍵盤按對應目視鈕，截⑤。再按「開設定」測 responder 公開 openURL 負向對照，回來記目視結果再截⑤。若沒跳轉等待回傳後直接記「未跳轉」。若被系統重建，填「紀錄遺失／順序重置」，不要冒填第二種已測。
- [ ] 將麥克風權限關閉後走原錄音流程；失敗後開面板截⑥原始錯誤名稱與訊息，同時截鍵盤狀態列文字（⑥若顯示「尚無失敗」，阻擋原因會在狀態列），另截系統權限頁，記權限掛在 SayIt 或宿主哪個名稱。若系統不讓此路徑觸發拒絕，記實際阻擋位置，不填「通過」；恢復權限。
- [ ] 鍵盤保持開啟，切飛航模式（Wi-Fi／行動網路都關）再恢復；截⑦前後狀態和時間，另記實際切換時間，量回報是否即時。關閉完整取用再測一次，記狀態或無回報，勿將 monitor.satisfied 當成 Groq 可達。恢復完整取用。
- [ ] 直／橫向各按「讀取」，截⑧ view.bounds、inputView 高度與安全區，另截整張鍵盤。面板只有文字與捲動，不驗毛玻璃；材質仍留後續介面實機確認。

**四個宿主各做什麼、截哪幾張**
| 宿主 | 特定位置與 return 觀察 | 截圖清單 |
|---|---|---|
| 備忘錄 | 新建測試筆記；短／長文、選取、移游標；換行後目視是否新增一行；5 次錄音插入 | ②③短／長文與選取、④兩段、⑨＋宿主換行、插入前／後、⑧直／橫向 |
| 訊息 | 自己的測試對話草稿；短／長文、選取、移游標；return 後目視換行或送出；5 次插入 | 同上，⑨另附是否送出畫面 |
| Safari | 搜尋／網址列與可多行輸入的測試網頁分開記；搜尋列測 return 是否搜尋，長文／選取用多行欄位；各位置記文件 ID；5 次插入用測試欄位 | 搜尋列②③⑨＋搜尋結果、多行欄位②③④、插入前／後、⑧ |
| LINE | 自己的測試對話草稿；短／長文、選取、移游標，確認 selectedText 是否可讀；return 目視換行或送出；5 次插入 | ②③尤其選取、④兩段、⑨＋宿主結果、插入前／後、⑧ |

全域另交：①金鑰遮罩、⑤兩種設定方法各一組、⑥拒絕原文＋系統權限頁、⑦斷線／恢復前後。面板可捲動，請多張連續截圖涵蓋各段；切宿主或離開鍵盤前先截，controller 重建會清空紀錄。

**結果填寫（空白，待實機；未觀測留空，不預填通過）**
| 機型／iOS／日期 | 實驗建置版本 | 宿主版本 | 完整取用 | 截圖位置 |
|---|---|---|---|---|
| | | | | |

| 實驗 | 備忘錄 | 訊息 | Safari（搜尋／多行分記） | LINE |
|---|---|---|---|---|
| ② 短／長文：已知全文字數；前／後長度、nil、文件 ID | | | | |
| ③ 選取／未選取：nil 與字元數 | | | | |
| ④ 本鍵盤：四回呼次數／最後時間 | | | | |
| ④ 宿主點游標：四回呼次數／最後時間 | | | | |
| ④ 宿主改選取：四回呼次數／最後時間 | | | | |
| 閉環 5 次：成功次數、重複插入、失敗原文 | | | | |
| ⑨ return 原始值／上下文差異／目視行為 | | | | |
| ⑧（bounds 與 inputView 是同一個 view，兩數相同屬正常） 直／橫向 bounds、inputView 高度、安全區 | | | | |

| 全域實驗 | API／量測原文 | 使用者目視結果／時間 | 截圖 |
|---|---|---|---|
| ① Mac → iPhone 金鑰三態、長度與遮罩 | | | |
| ⑤ extensionContext.open 回傳／未回傳 | | | |
| ⑤ responder openURL 接收者／回傳／找不到 | | | |
| ⑥ 收音被拒錯誤與系統權限所屬名稱 | | | |
| ⑦ 完整取用開啟：斷線／恢復狀態與回報時間 | | | |
| ⑦ 完整取用關閉：斷線／恢復狀態與回報時間 | | | |
| controller 重建／其他限制 | | | |

**本次程式驗證（2026-11-30；不代填上面的實機結果）**
- `node --test ios/Tests/web-audio-capture.test.cjs`：`tests 18`、`pass 18`、`fail 0`。
- README 的 macOS XCTest 已實跑：正式版 `Executed 27 tests, with 0 failures`；實驗版加 `-D SAYIT_EXPERIMENT` 為 `Executed 31 tests, with 0 failures`。涵蓋三態、短金鑰全遮、Unicode 字元數、nil／空值、context 差異、兩段四回呼的計數／最後時間／歸零。
- 兩種標準 Release 指令均 exit 65：`sandbox-exec: sandbox_apply: Operation not permitted`，未改動的主 App 之 `SwiftUIMacros.StateMacro`／`swift-plugin-server produced malformed response`。兩種各加 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'` 補驗，均 exit 0、`BUILD SUCCEEDED`；沒有把此選項寫進專案預設。
- 正式版剝除實驗旗標區塊後，兩份既有 Keyboard Swift 與修改前逐位元一致；正式鍵盤二進位沒有實驗面板／Network monitor／實驗型別標記，實驗二進位有對應標記。錄音頁 JS 未修改。`project.yml`、App、共用鑰匙圈實作與 entitlement 未改。
- 計劃唯讀複查、三份乾淨 context 實作複查、消融刪除後的新 context 窄審：HIGH／MED 均為零。這是程式審查結果，不是實機通過。
- 消融在暫存副本執行，不污染工作樹：純值 47 變體（17 編譯拒絕、30 XCTest 失敗、無存活）；UIKit 接線 46 變體（14 編譯拒絕、32 編譯與純值仍綠，原生行為未驗）。已刪其中重複的公開方法存在檢查：轉型為 UIApplication 已保證公開 openURL 方法存在。其餘 31 項對應明列實驗或生命週期／隱藏面板重排複雜度，保留；**尚未完成這些原生項目的紅測補驗，未宣稱完整消融門檻通過**。完整變體、日誌與 JSON 在 `/private/tmp/sayit-ios-2a/`（本機暫存證據，不是測試依賴）。
- CoreSimulator 服務無法連線，未跑 iOS XCTest／UI；四宿主、Keychain 真實同步、設定跳轉、拒絕權限、Network 時效、尺寸與付費 Groq 閉環均待實機。未 commit、未 push。
