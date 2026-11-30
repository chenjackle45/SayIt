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
- Q2 頂列放「言」圖示＋SayIt 字樣（已於同日 v2.1 改為只放「言」圖示，見文末）。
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

## 2b 前半實作（2026-11-30）

已完成不依賴實機結果的 Shared 純邏輯與主 App 引導：正式 macOS XCTest 52/52、實驗版 56/56、既有 JS 18/18。鍵盤仍使用原試作畫面與手動插入；新環境提示、自動／待插入政策、四錯誤及刪詞僅完成純邏輯，待實驗後接線。未 commit、未 push；沒有改 entitlement、`src/`、`src-tauri/`，沒有執行實機或真實 Groq 請求。

| 本輪項目 | 檔案與實作 |
|---|---|
| 環境優先序 | `ios/Shared/KeyboardEnvironment.swift`：完整取用 → 金鑰 → 麥克風被拒 → 離線，只回傳第一個問題；讀取失敗保留原因，與確定沒有分開。輸入沿用鑰匙圈 `Result<String?, Error>` 三態，不持有金鑰。 |
| 語音狀態／世代／待插入 | `ios/Shared/RecordingSession.swift`：以 state 取代原 isRecording，增加五主態及完成結果的自動／待插入子態；四錯誤為逾時、401、沒聽到、429。沿用同一 UUID 與 `InsertionLedger`，不加計數器或第二份結果。取消清 UUID、PCM、sample rate、ledger、state；錯誤清除 session，只能重新錄音或放棄。`receive` Bool 保留「接受結果」語意；未提供文件 ID 的原呼叫仍能手動插入一次。 |
| 待插入條件 | 開始記文件 ID；轉文字中觀察文件改變、文字通知、選取通知、任意按鍵便鎖為待插入，換回原文件也不恢復。收結果時再比文件 ID 與有無選取；缺文件 ID 不允許自動插入。沒有干擾且文件一致才給自動插入資格，純邏輯不呼叫宿主插字。 |
| 刪前一詞 | `ios/Shared/PreviousWordDeletion.swift`：回傳 Character 刪除數；中文逐字、ASCII 英數連續；尾端空白（含換行／全形空白）整段獨立刪；標點、底線、撇號、emoji 與其他字元每次一個 Character。nil／空上下文不刪，不推測不可讀前文。例：`中文SayIt2` 刪 6；`abc def ` 先刪尾端 1 空白；`中文，` 刪 1 標點。 |
| 三步同頁與設定 | `ios/App/SayItApp.swift`：前往設定＋持久化「我加好了」自述、完整取用歷史時間、麥克風狀態／請求同一頁；沿用試用 TextEditor，不用確認狀態擋輸入。啟動畫面、回前景與鍵盤顯示時重讀鑰匙圈。刪金鑰旁加「刪除會透過 iCloud 鑰匙圈連 Mac 上的金鑰一起刪」；設定區加入指定 GitHub 隱私政策 Link，已讀根目錄 `PRIVACY.md` 確認存在。 |
| 引導三態顯示 | `ios/Shared/KeyboardOnboarding.swift`：顯示「上次確認：已開（時間）」／「尚未確認」／讀取失敗原因，不把 OSStatus 失敗冒稱尚未確認；歷史時間沿用既存 ISO 8601 字串。 |
| 新測試／產生專案 | `ios/Tests/KeyboardEnvironmentTests.swift`（4）、`KeyboardOnboardingTests.swift`（2）、`PreviousWordDeletionTests.swift`（5）、`VoiceFlowTests.swift`（14），共新增 25 個 XCTest 方法；包含 16 組合與逐項恢復、各待插入條件、四階段 × 取消／放棄／收起共 12 組、舊結果／錯誤晚到新上傳、舊呼叫相容性、四錯誤與刪詞邊界。`ios/SayIt.xcodeproj/project.pbxproj` 由 XcodeGen 更新三個 target 的 Shared 與測試檔案參照；`project.yml` 不變。 |

代決：純邏輯政策本輪不接鍵盤／先確保可在 macOS 測，避免預判實機通知與環境偵測結果／後半再把文件 ID、通知、按鍵與錯誤接入同一 Session。切詞採上述明確 Character 規則，不用系統斷詞；改規則只需改純函式與測試。確認時間直接顯示既存 ISO 8601（含時區），不另新增日期解析或儲存項目。

**驗證指令與原文摘要**（完整本機暫存證據：`/private/tmp/sayit-ios-2b/`；不是專案或測試依賴）
- `xcodegen generate --spec ios/project.yml --project ios`：exit 0，`Created project at …/ios/SayIt.xcodeproj`。
- README 的 macOS XCTest 方法已實跑；用本機暫存 runner `python3 /private/tmp/sayit-ios-2b/verify.py baseline` 凍結修改前基準：`Executed 27 tests, with 0 failures (0 unexpected)`。
- `python3 /private/tmp/sayit-ios-2b/verify.py final`：exit 0，`Executed 52 tests, with 0 failures (0 unexpected)`；`python3 /private/tmp/sayit-ios-2b/verify.py final-experiment`（加 `-D SAYIT_EXPERIMENT`）：exit 0，`Executed 56 tests, with 0 failures (0 unexpected)`。測試使用假資料，不接觸真實鑰匙圈。
- `node --test ios/Tests/web-audio-capture.test.cjs`：exit 0，`tests 18`／`pass 18`／`fail 0`；WebAudio 程式與既有 JS 測試未改。
- 正式標準命令：`xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO -derivedDataPath /private/tmp/sayit-ios-2b/release-build build`；實驗版另加 `SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT'`、使用 `experiment-build`。兩者均 exit 65，`sandbox-exec: sandbox_apply: Operation not permitted`／`SwiftUIMacros.StateMacro … swift-plugin-server produced malformed response`，**標準建置未通過**。
- 兩種命令各依 README 加 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'` 補驗；最終正式與實驗版均 exit 0，`** BUILD SUCCEEDED **`（`release-final.log`／`experiment-final.log`）。僅調整本次 compiler 子程序啟動，不改專案預設，也不代表簽章／安裝／實機驗收。

**消融**：在暫存副本逐元素拿掉或退化，不把變體套進工作樹。純邏輯共 88 種：初輪有效結果為 29 編譯拒絕、54 XCTest 失敗、5 仍綠；其中 4 項確認冗餘後刪除，另 1 項補上會紅的測試再保留（補驗後為 29 編譯拒絕、55 XCTest 失敗、4 項已刪）。中途曾遇到 Swift module-cache alias 導致 compiler crash，該批整批作廢，改用同一實體 cache 重跑；沒有把 cache 錯誤算必要性證據。

| 元素 | 拿掉後結果與處理 |
|---|---|
| 環境型別／方法／參數、四優先序分支、key 失敗原因與各問題文案 | 編譯拒絕或 16 組／恢復／三態／文案斷言失敗；保留。 |
| Session 新型別、state、文件與資格欄位、開始記錄、觀察事件、文件不變例外、各自動插入條件 | 編譯拒絕或逐條待插入／自動插入／legacy 測試失敗；保留。 |
| UUID／phase 守衛、錯誤清空與轉態、已插入轉態、取消清 sample rate／state | 對應晚結果／錯誤、四階段清空與新錄音、不重複插入測試失敗；保留。 |
| `started` 的錄音態守衛（原有 isRecording 改以 state 表達） | 初測仍綠；補測停止後同 UUID 的 started 不可讓 PCM 重新接收，拿掉後 XCTest 失敗，保留既有契約。 |
| `begin` 新增重複 `cancel()`；取消時清文件 ID／資格；ASCII 單 scalar 數量檢查 | 共 4 項仍綠，已刪。查過正式 `beginRecording → invalidate → recording.cancel → begin`，無未清理便開始的生產者；文件與資格下次必覆寫，無有效讀取舊值路徑；ASCII allSatisfy 已排除非英數 scalar。獨立 triage 同意刪除，不加鏡像 private-state 測試。 |
| 刪詞型別／函式／參數、nil／空、空白／英數分支與連續範圍、其他字元分支、ASCII 三範圍 | 編譯拒絕或中文／英數／空白／標點／Unicode／nil 邊界斷言失敗；保留。 |
| 引導訊息型別／方法／參數、已確認時間／未確認／失敗原因 | 編譯拒絕或三態與訊息斷言失敗；保留。 |

原生 App 接線／文案另做 15 個變體（iOS SDK 型別檢查＋各跑整份 Shared XCTest）：移除兩個被引用的狀態欄位會編譯拒絕；其餘 13 項編譯與 Shared 測試仍綠。不能以 Shared 測試仍綠判定可刪：這些項目直接對應本卡引導、同步刪除提示與隱私 Link，保留；本環境未能補上實際 UI 行為紅測，**不宣稱完整原生消融門檻通過**。對應保留項為「我加好了」動作與狀態文字、三步標題、自述／歷史說明、歷史狀態顯示、同步刪除提示、隱私連結、鍵盤顯示時重讀、確認時間讀取與 account；這些為明列 AC 或其實際資料來源。完整逐項結果見暫存 `ablation-results.json`、`ablation-started-rerun.json`、彙總 `ablation-final-results.json`、`native-ablation-results.json` 與每個變體日誌。

**未驗與後續**：標準建置需在允許 SwiftUI compiler 子程序的環境重跑；App 同頁版面、按「我加好了」跨重啟保存、試用時歷史時間刷新、權限請求／回設定、隱私連結跳轉與同步刪除提示可見性仍待 iPhone UI／實機。macOS 測試未執行 UIKit、WebKit、URLSession 取消或真實 keychain；`viewWillDisappear → invalidate → cancel` 是既有接線，本次僅測其純 Session 清空，不冒稱已跑原生生命週期。未代填 2a 結果；四宿主通知、設定跳轉、麥克風拒絕歸屬、離線時效、iPad 直橫向、真實 Groq 與 Mac → iPhone 同步仍待實機。鍵盤樣張／畫面、修正頁與 2c 本輪均未實作。

驗收複查：計劃閘 GO；三份乾淨 context 初審未發現 correctness 缺陷，消融可刪項經獨立 triage 後修復。刪除後另開全新 context 唯讀終審：GO、新增 HIGH／MED 為零，並獨立重跑既有正式／實驗 XCTest bundle 52/52、56/56。`git diff --check`、`plutil -lint ios/SayIt.xcodeproj/project.pbxproj` 通過；已做範圍及原文位元比對，本計畫只在末尾追加，既有 `docs/reports/` 未追蹤資料未改動。此 GO 僅限本輪程式範圍，不代表標準建置、完整原生消融、實機或完整 2b 驗收通過。
- 2b 前半實作閘（獨立審查，2026-11-30）：**GO**，無 HIGH／MED。L1 已修（上次確認時間轉本地時區顯示）。待接線時處理：L3 `receive` 的 `hasSelection` 接線時一律明傳（預設值只為相容現行鍵盤）；L2 試用框刷新時機實機驗；L4 帶重音拉丁字母不算英數；L5 接打字頁時補「錄音中切頁」真測試；L6 送審前移除主 App「寫入哨兵」實驗 UI。

## 2b 後半實作（2026-11-30）

已重做 UIKit 鍵盤並接上前半純邏輯。原先試作按鈕／手動插入 → 語音、ABC／修正、環境卡與條件自動／待插入；SayIt 內容區固定 261pt。未執行實機、真實 Groq 或真實鑰匙圈操作，未 commit、未 push。2a 結果表仍未代填；本段優先於前面「鍵盤仍為試作畫面」的歷史進度。

| 項目 | 本輪檔案與對應 |
|---|---|
| UIKit 視覺與操作 | 新增 `ios/Keyboard/KeyboardSurface.swift`：暖白／炭灰樣張色、系統外觀、8pt 鍵帽圓角與陰影、按壓高亮、中央 76pt 麥克風膠囊、頂列品牌及語音／打字切換。按鍵列高 44／54pt，字元鍵可比功能鍵窄；Auto Layout 等寬字母與自適應中間區，不用螢幕寬度定位。 |
| 頂列及語音 | 錄音紅點＋秒數可回語音頁、轉錄 spinner、待插入／✕與 ABC／修正同列。錄音／轉錄左鍵取消、四錯誤只有重錄／放棄兩種恢復動作；已插入只顯示成功文字。環境卡出現時逗號與刪除移到底列，待插入操作仍可用。 |
| ABC／修正 | QWERTY、單次 shift、123／符號頁、空白、return、長按刪除；修正頁全形標點、長按游標左右、刪前一詞、刪除。刪詞沿用前半 Character 切詞，有選取先只刪一次，避免把選取後的次數用來刪前文。沒有撤銷、重講或保留音訊重試。 |
| 控制器接線 | `ios/Keyboard/KeyboardViewController.swift`：`UIInputView(.keyboard)` 系統材質；唯一 `RecordingSession`／ledger；開始記文件 ID、0.25 秒取樣文件、文字／選取通知及所有按鍵觀察；`receive` 明傳文件及有無選取。符合前半條件才立即消費並插入，否則留待插入；先消費再寫宿主、無 await。切頁不作廢錄音；收起鍵盤／取消作廢 UUID、PCM、上傳與結果，晚到結果先比 UUID。 |
| 環境與權限 | 沿用第一順位卡及金鑰三態；`NWPathMonitor` 作離線提示，仍處理實際請求失敗；每次送出前重讀完整取用、同意及金鑰。WebKit 只有錯誤名稱 `NotAllowedError` 才判麥克風被拒，其他失敗保留原因。未開完整取用不載入收音頁，本機按鍵可用。 |
| return／地球／實驗 | return 對照宿主類型，實際永遠只插入 `"\n"`；文字／選取通知及版面刷新只更新 return 鍵文字，不重建長按鍵。地球鍵依 `needsInputModeSwitchKey` 並使用 `handleInputModeList`。`SAYIT_EXPERIMENT` 長按品牌開既有實驗面板，面板仍有「實驗」標示、讀取、設定與觀察；正式版不含此入口與面板。 |
| 品牌資產 | `ios/Keyboard/Assets.xcassets/Contents.json`、`KeyboardBrand.imageset/Contents.json`／`KeyboardBrand.png`：從 AppIcon 原 PNG 複製，鍵盤單獨資產；原 AppIcon 未改。 |
| 純政策／測試／專案 | 新增 `ios/Shared/KeyboardPresentation.swift` 與 `ios/Tests/KeyboardPresentationTests.swift`：return、頂列選擇、環境卡／按鍵位置、設定路徑、精確錯誤名稱與選取刪詞純測試。另有 7 個 `canImport(UIKit)` 測試，涵蓋 320／393／768／1024pt、四錯誤中央重錄、按壓對比、return 不重建長按鍵、設定失敗退路及 pending＋offline。`ios/project.yml` 只把 Surface 加入測試 target；`ios/SayIt.xcodeproj/project.pbxproj` 由 XcodeGen 更新。 |

**與樣張的差異**
- SayIt 內容仍為 261pt；地球鍵放在本機底列，不硬畫樣張 75pt 系統底區／home indicator，系統實際下緣由宿主與安全區決定。
- 修正頁未放 2c 的撤銷／重講，也未放不可用空槽；游標與刪除各用一整列填滿內容。
- 沒有撤銷倒數、動態聲波、字母按下放大氣泡及觸覺回饋；錄音以停止方塊與秒數表示，轉錄以 spinner 表示。
- 使用 SF Symbols、系統鍵盤材質及實際 PNG；系統材質顏色／透明度可能不同於 HTML 的固定背景。主要按鍵按下用較高對比的既有 hint 色，避免樣張色交換後文字對比不足。
- 打字有狀態小標時品牌讓位，保留分頁；語音遇環境卡時待插入操作放卡片內。未取得原生畫面截圖，不能宣稱已完成「樣張 vs 實畫面」視覺驗收。

**保守退路與代決**
- 設定只用公開 `extensionContext.open(UIApplication.openSettingsURLString)`；完整取用與麥克風拒絕卡可嘗試開設定，回傳 false／context 不存在後不再顯示跳轉鍵，只留完整手動路徑與「先用打字」。麥克風路徑為「設定 › SayIt › 麥克風」；不以回傳 true 冒稱目視跳轉成功。
- 麥克風拒絕不由任意 WebKit 失敗推測；回到鍵盤後允許重新嘗試，若設定尚未修好會再依 `NotAllowedError` 顯示拒絕卡。
- 網路監測不視為即時網際網路保證；逾時、401、空結果、429 對應四錯誤，其餘網路／格式失敗顯示原因，不保留 PCM 或自動重送。
- 自動插入依前半已拍板可觀察條件；任何觀察到的文件／文字／選取／按鍵變動都轉待插入。宿主是否完整提供通知與選取仍須 2a 實測；此實作不把取樣冒稱完整的宿主來源證明。
- 讀不到前文時刪詞不猜；有選取只刪一次。return 只送換行字元，不用私有送出 API；實際送出／搜尋由宿主決定。
- 代決：261pt 內地球鍵合入底列、修正頁用放大的現有操作填滿 2c 空位／維持觸控與可讀性／改回只需調整 Surface 排版。未新增 entitlement、bundle ID、儲存契約或主 App 行為。

**驗證與原文摘要**（完整本機暫存：`/private/tmp/sayit-ios-2b-back/`；原生 SDK 型別檢查另在 `/private/tmp/sayit-keyboard-fix-20261130/`）
- `xcodegen generate --spec ios/project.yml --project ios`：exit 0，`Created project at …/ios/SayIt.xcodeproj`。
- README 的 macOS XCTest 方法（暫存 runner `python3 /private/tmp/sayit-ios-2b/verify.py back-verified`／`back-verified-experiment`）：正式 `Executed 57 tests, with 0 failures (0 unexpected)`；實驗 `Executed 61 tests, with 0 failures (0 unexpected)`。只用 fixtures，不讀寫真實鑰匙圈；新增 5 個純測試方法。
- `node --test ios/Tests/web-audio-capture.test.cjs`：exit 0，`tests 18`、`pass 18`、`fail 0`；既有 JS 與 WebAudio 收音程式未改。
- 正式／實驗兩條標準 Release 命令皆為 `xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO -derivedDataPath <各自目錄> build`，實驗另加 `SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT'`。皆 exit 65，`sandbox-exec: sandbox_apply: Operation not permitted`／`SwiftUIMacros.StateMacro … swift-plugin-server produced malformed response`，**標準命令未通過**。
- 依 README 分別加 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'` 補驗；最終兩者 exit 0、`** BUILD SUCCEEDED **`，分別為 `release-verified.log`、`experiment-verified.log`。無簽章，不代表可裝機或實機驗收。
- 原生正式／實驗 Keyboard、Shared＋Surface＋全部測試：iOS simulator SDK `swiftc -typecheck -target arm64-apple-ios17.0-simulator` 皆 exit 0（完整 argv 見 `typecheck-results.json`）。7 個 UIKit 測試只編譯，**未執行**；獨立 `SayItTests` target 的額外 build 嘗試受 `unable to write module session file at 'org.llvm.clang/ModuleCache.noindex/Session.modulevalidation'` 阻擋，未將它算通過。
- `xcrun simctl list devices available`：exit 1，`CoreSimulatorService connection became invalid`／`Unable to locate device set`，因此沒有模擬器／UIKit 快照。
- 樣張色票靜態對比計算：10 組鍵／功能／主要／主要按下／卡片的深淺配色皆 ≥4.5:1，最低 `5.898:1`（`contrast.json`）；系統材質上最終像素仍待原生截圖。
- `git diff --check`、`plutil -lint ios/SayIt.xcodeproj/project.pbxproj` 通過；範圍檢查確認只改 `ios/` 與本段，原有未追蹤 `docs/reports/` 不動。

**消融實驗**
- Shared 新純政策共 56 個逐項移除／退化變體：31 編譯拒絕、25 XCTest 失敗、0 仍綠；未把變體套入工作樹。涵蓋新型別／enum case／函式／參數、每個 return 對照、頂列選擇、卡片分支、路徑文案、選取守衛及錯誤名稱。
- 原生逐項移除共 246 個不同元素（AST 重複輸出 9 筆已排除）：152 個 iOS SDK 型別檢查拒絕、94 個仍可編譯；每個變體重跑 Shared XCTest 均綠。涵蓋新增／改寫函式、型別、參數列表內各參數、if／guard／switch case 與重要接線。94 個仍綠項直接對應畫面、按鍵、生命週期或實驗需求，保留並列原生未驗；沒有把編譯拒絕當作行為測試，也不把 Shared 綠燈當成 UIKit 必要性證明。逐元素與日誌見 `native-ablation/results.json`；純政策見 `ablation/results.json`。

| 元素 | 拿掉後結果與處理 |
|---|---|
| Shared 型別／方法／參數與狀態映射 | 編譯拒絕或頂列／return／卡片／文案測試失敗，保留。 |
| 選取刪詞守衛／精確 NotAllowedError 名稱 | 「前文 abcdef＋選取 XYZ 只刪一次」／其他 WebKit 名稱與晚出現的字樣測試失敗；生產者為宿主真實選取與 WebKit failed 訊息，保留。 |
| Surface 未讀取的儲存 mode | 全檔查引用後確認只有賦值、沒有讀取；刪除後 SDK 編譯及 Shared XCTest 仍綠，保持刪除。caption 因 return 更新現在有真實讀寫，保留。 |
| 原生排版／高亮／長按／插入與生命週期接線 | 直接對應本卡需求與已知 producer；已補 UIKit 案例但無 runtime，必要性僅有部分編譯／靜態證據，**未宣稱完整原生消融門檻通過**。 |

**審查及未驗項目**：計劃唯讀複查 GO；實作三份乾淨 context 審查，findings 經獨立 triage，交未參與該輪審查的修復者修復；最後另開全新 context 窄審 GO，新增 HIGH／MED 為零。本 GO 只限本輪程式範圍。未驗：UIKit 7 項 runtime、真正 Controller「錄音中切打字頁」回歸、實際 44pt／對比／字級／材質／iPad 直橫向視覺快照、設定目視跳轉、麥克風拒絕歸屬與復原、網路提示時效、四宿主通知／選取、return 實際換行或送出、真 Groq、Mac → iPhone 金鑰同步與 Release 安裝。沒有宣稱已完成 2a 或整體 2b 實機驗收。
- 2b 後半實作閘（獨立審查，2026-11-30）：**GO**，無 HIGH。MED-1（語音頁待插入列缺伸縮元素→Auto Layout 衝突）已修：補 spacer。MED-2（單次請求 -1009 把狀態改成離線、之後不恢復）已修：請求錯誤只顯示提示，不改網路狀態；`viewWillAppear` 重讀 `monitor.currentPath`；順帶修 LOW-2（建 ticker 前先停舊的）。MED-3 屬規格建議（錄音中打字也取消自動插入）→ **代決：不改**：錄音中打字仍在同一欄位、插在當下游標，不會插錯欄位；要改只需把觀察範圍擴到錄音中並補測試。其餘 LOW（重畫打斷長按、說明卡蓋錯誤、selectedText 為 nil、iPad 寬度）待實機觀察後處理。
- **使用者改拍板（2026-11-30，樣張 v2.1）**：Q2 改為頂列只放「言」圖示（取代先前「言＋SayIt 字樣」）；Q1 維持保留修正頁。實驗面板改為長按「言」圖示開啟。

## 2b 視覺對齊（2026-11-30）

已依拍板 CSS 重排鍵盤並加入實驗預覽，修正圓鍵、品牌圓角、膠囊、頂列、底列與深淺配色。程式範圍終審 GO；**「並排看幾乎一樣」的視覺驗收仍 NO-GO**：本環境無法啟動 Playwright／CoreSimulator，沒有新樣張 PNG 或原生畫面可比。未 commit、未 push、未操作實機、錄音、網路或真實鑰匙圈。

**Token 來源與逐項修正**
- 唯一表：`ios/Shared/KeyboardTokens.swift`，來源 `docs/demos/ios-keyboard/v2.html` 的深淺變數與元件 CSS；套用最新 v2.1「只言圖示、保留修正」。38 個 RGBA 欄位各有深淺值，另集中尺寸、字級、字重、間距、圓角與陰影；UIKit 橋接只取此表，淺色沒有反相推導。CSS 變數與核心幾何由 XCTest 直接讀樣張比對。

| 元件 | 修改前（約束／程式值） | 本輪樣張值 |
|---|---|---|
| 內容與列高 | 261；頂列45；字母列54 | 保持261＝45＋216；語音主列在內容y48、底列y156 |
| 言圖示 | 26，未裁圓角 | 26、圓角7、0.5邊線 |
| 語音兩側鍵 | 觸控56×76、鍵帽50×66，呈橢圓 | 觸控56×56、鍵帽52×52、圓角26；左右距14 |
| 中央膠囊 | 隨剩餘寬度放大，鍵帽高66 | 393pt時200×76、鍵帽200×68、圓角34；窄版才縮寬 |
| 語音底列 | 起點內容y162、列高54、return寬98 | y156、列高56、帽上下4／左右3、return寬104 |
| 語音／打字切換 | 寬88、兩顆獨立鍵帽 | 寬104；track104×36；thumb46×30、圓角15；選中位置正確 |
| 字母鍵／分頁／卡片 | 鍵帽上下5、字母23；分頁44；卡片撐滿剩餘高度 | 上下6、字母22.5；分頁觸控56×44／帽高30；卡片高146、圓角16 |
| 修正／轉錄 | 游標、刪詞各撐一列；無掃動條 | 四欄游標／刪詞列、雙欄停用撤銷／重講；轉錄條4高、40%寬、1.1秒ease-in-out |

| 色票 | 淺色 | 深色 |
|---|---|---|
| 面板 | rgba(214,211,203,.86) | rgba(40,39,42,.86) |
| 一般／功能鍵 | #fdfcf9／#aeaaa0 | #5f5e62／#3b3a3e |
| 主要鍵／文字 | #1b1a18／#fbfaf6 | #f2f0ea／#1b1a18 |
| toggle thumb／字母鍵陰影 | #fdfcf9／黑.28、y1 | #6a696e／黑.45、y1 |

樣張的左逗號本來是一般鍵色、右刪除本來是功能鍵色，兩者並非同色；依樣張保留。「換行」改用功能鍵，其他宿主動作採主要色，原地更新文字時同步換色、保留長按刪除。頂列加入「語音／ABC」小字與 selected 標記，打字按鈕送自己的 `.mode(.typing)`；底部系統地球仍由 iOS 切換其他輸入法，沒有改動系統行為。

**預覽與樣張截圖**
- 畫廊與參數／fixtures 均以 `#if SAYIT_EXPERIMENT` 隔離。正常 App 的 Form、權限狀態與鑰匙圈初始化移入正常分支才建立的 View；預覽不建立錄音／請求／鑰匙圈流程。主 App 與測試 target 共編真正 `KeyboardSurface` 及 `KeyboardBrand` 資產。
- 全螢幕假聊天宿主＋螢幕等寬261pt Surface＋75pt系統占位，只畫地球／麥克風圖示與系統區文字。畫廊可從宿主名稱選單切狀態、深淺色；模式／分頁／數字只改 fixture，不執行業務。無參數走正常頁；缺值或未知預覽值只顯示參數錯誤。
- 11狀態：`voice-idle`、`voice-recording`、`voice-busy`、`voice-done`、`voice-error-net`、`voice-error-key`、`type-abc`、`type-123`、`type-fix`、`card-noaccess`、`pending`。錄音／轉錄固定7秒；聊天宿主 return 顯示「傳送」。
- 安裝**有簽章的實驗版**後啟動（本輪編譯檢查產物未簽章，未安裝）：

```sh
xcrun devicectl device process launch --device <UDID> tw.jackle.sayit -- -keyboardPreview voice-idle -previewStyle dark
```

- 截圖腳本：`node ios/Tools/capture-keyboard-mock.mjs`。預定輸出 `/private/tmp/sayit-fidelity/mock/<狀態>-<dark|light>.png`，每張393×852，另存 `measurements.json`。會套只言圖示、保留修正，重設各狀態與頁面，再擷取screen而非外框。可用 `PLAYWRIGHT_EXECUTABLE_PATH` 指向既有相容Chromium。
- **本輪實際PNG數：0／22。** Repo Playwright對應的headless binary未安裝；用既有1200 binary補試亦因 `bootstrap_check_in … MachPortRendezvousServer … Permission denied (1100)` 結束。沒有下載瀏覽器或把舊截圖冒充新成果。完整錯誤在 `/private/tmp/sayit-fidelity/playwright.log`、`playwright-installed-browser.log`；純CSS來源值在 `css-source-values.json`，不是瀏覽器computed值。

**建置與測試**
- 修改前正式 Shared 基準57/57；最終正式 **59/59**、實驗 **70/70** XCTest，既有 WebAudio JS **18/18**，均0失敗。新增 token CSS契約與預覽解析／fixtures測試；新增／擴充 UIKit 幾何、窄版不重疊、卡片字重／圖示／橫捲、掃動條、深淺字色、自己的mode動作及return原地換色斷言。
- UIKit 正式／實驗 `swiftc -typecheck -target arm64-apple-ios17.0-simulator` 均exit0；**UIKit測試未執行**，`simctl`回 `CoreSimulatorService connection became invalid`／`Unable to locate device set`。
- `xcodegen generate --spec ios/project.yml --project ios`、`plutil -lint ios/SayIt.xcodeproj/project.pbxproj`、`git diff --check`通過。
- 正式與實驗 Release 均exit0、`BUILD SUCCEEDED`。使用README允許的 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'`；實驗另加 `SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT'`，各用獨立DerivedData。不把此結果冒稱未帶旗標的標準建置通過；未驗簽章／安裝／裝置。
- 證據：`/private/tmp/sayit-fidelity/release-final.log`、`experiment-final.log`、`final-checks/{release,experiment}/tests.log`、`js-final.log`、`typecheck.json`。`binary-isolation.json`核對實際最終Mach-O：正式主App與extension均沒有gallery符號或`-keyboardPreview`字串；只有實驗主App含兩者。`final-source-sha256.json`凍結來源並與終審核對。

**消融與獨立複查**

| 元素 | 拿掉後結果／處理 |
|---|---|
| 預覽純解析、型別、參數檢查、狀態映射32項 | 7項編譯紅、25項測試紅；保留。busy秒數最後單獨補驗。 |
| Surface／token全檔機械移除196變體（含既有方法參考） | UIKit SDK 148紅、48綠；每個變體另跑未變的Shared bundle為綠。這不是UIKit行為必要性證明。 |
| Gallery原生型別／函式／參數／分支27變體 | SDK24紅、3綠；Shared綠，UI runtime未驗。 |
| 修復批36變體＋追加修正圖示8變體 | SDK15紅、29綠；Shared全綠。視覺退化對應明列樣張AC及已寫UIKit斷言，runtime未驗；不能宣稱完整原生消融門檻通過。 |
| parser多餘跳格、style建構預設、僅供測試CaseIterable、無讀者shifted、RGBA stored alpha預設與Equatable | 移除仍綠；查無獨立producer／AC，保持刪除。原生初始化仍需明確alpha參數預設，保留。 |
| spinner尺寸等完整CSS資料表欄位 | 部分目前未直接套用自訂繪製，但使用者明列完整token表，保留。此為規格資料，不能因沒讀者逕刪。 |

逐元素檔：`/private/tmp/sayit-preview-ablation/final/results.json`、`/private/tmp/sayit-preview-ablation/busy-final/results.json`，以及 `/private/tmp/sayit-fidelity/{ablation,gallery-ablation,patch-ablation,patch-subtitle-ablation}/results.json`。所有變體在暫存副本，不曾套入工作樹。沒有把編譯失敗當成行為紅測；因runtime缺席，仍有原生必要性未驗。

計劃唯讀閘GO；實作三席乾淨context審查後獨立triage，再交未參與該輪審查者修復。第三列、卡片、掃動、修正圖示修完各以新context複查，最終程式範圍GO，無新增HIGH／MED。兩個誤報已排除：紅點相對52pt語音按鈕，x33正確；keyReadFailed的實際producer固定為`Keychain OSStatus=<Int32>`，不為任意長合成字串加處理。卡片外側gap採v2.1覆蓋後的2，按鈕內圖文gap6，沒有混用。

**已知仍不同與下一步**
- SF Symbols線條、UIKit blur與CSS的26px blur／saturate(1.5)、字型度量及陰影換算仍不同，實際合成像素未量測。錄音波形目前為裝飾固定形狀，未接即時RMS動畫。
- 撤銷／重講沿用既定2c未實作狀態，只呈現停用輪廓／圖示與「尚未提供」；完成提示沒有樣張撤銷倒數。錯誤維持重新錄音／放棄，不實作樣張保留音訊重送或換金鑰步驟的新業務。
- 待插入目前只顯示「插入」，沒有樣張的結果片段；關閉採32pt縮版以容納320pt頂列。這些仍是可見差異，未宣稱所有狀態已像素一致。
- 系統底列的實際高度、圖示與外觀由iOS／宿主決定，75pt僅畫廊占位；真鍵盤不自行畫系統麥克風。原生按鍵與頂列切換仍需裝置點按驗收。
- 代決：320pt採可縮字母／縮版待插入頂列，保留52pt功能鍵、兩個分頁與104pt模式切換，避免重疊；改回僅需調整Surface約束。新增「語音／ABC」小字依本輪辨識要求，為相對樣張圖示版的刻意差異。

本輪檔案：`ios/App/{SayItApp,KeyboardPreview}.swift`、`ios/Keyboard/{KeyboardSurface,KeyboardViewController}.swift`、`ios/Shared/{KeyboardTokens,KeyboardPreviewOptions}.swift`、`ios/Tests/{KeyboardTokensTests,KeyboardPreviewOptionsTests,KeyboardPresentationTests}.swift`、`ios/project.yml`、`ios/SayIt.xcodeproj/project.pbxproj`、`ios/Tools/capture-keyboard-mock.mjs`，以及本計畫末尾。本段前原文保持逐byte一致；動工前既有未追蹤`docs/reports/`未動。

| 等你動手（依序） | 我自動接手（不用管） |
|---|---|
| 在可啟動瀏覽器的環境產22張樣張；安裝實驗版、用上述命令取得真Surface深淺截圖，按狀態並排驗收 | 本輪數值修正、兩版編譯、純測試與程式複查已完成；未安排背景裝機／錄音／網路工作 |
- 2b 視覺對齊實作閘（獨立審查，2026-11-30）：R1 NO-GO（MED 2）→ 已修：待插入關閉鍵恢復 44pt；中央麥克風寬度改 999、左右間距 required、加「寬 ≥ 高」（窄版面不蓋圓鍵、不被壓成葉子形）；刪頂列切換死碼與 token。修後實機截圖語音、待插入、ABC 三態與樣張一致。實機比對方法：主 App 預覽（`-keyboardPreview <狀態> -previewStyle <dark|light>`）＋ `devicectl device capture screenshot`，逐張與樣張並排。

## 使用者實機驗收（2026-11-30，iPhone 14 Pro／iOS 27.2，Release 實驗版）
- ✅ 按鍵有反應、打得出字
- ✅ 錄音 → Groq 轉文字 → 插入
- ✅ Mac 的金鑰經 iCloud 鑰匙圈自動帶到 iPhone（不用在 iPhone 輸入）
- ✅ 備忘錄、訊息、Safari、LINE 實際使用
- ⚠️ 錄音波形固定不動 → 已改：波形跟著實際收音音量（WebKit 每段 RMS）由右往左捲動
- 使用者要求：語音頁空白鍵太長 → 兩側加游標左／右（長按連續）
- 未逐項記錄：2a 九項實驗面板數據（撤銷／重講規則要用，2c 前補）
- ✅ 使用者實機確認（2026-11-30）：錄音波形跟著聲音動、語音頁游標鍵 OK。

## 使用者拍板（2026-11-30）：iOS 加 AI 整理
- 跟 Mac 一樣：Groq 轉文字 → AI 整理。第一版固定用 Mac 上選的服務與模型，iPhone 上不能改。
- 順序：2c（撤銷／重講）之後、送審之前。
- 依賴：Mac 選的服務／模型要帶到 iPhone → 與「詞庫單向帶到 iPhone」同一張卡，都走 iCloud 鍵值儲存（KVS，entitlement 已同意）；金鑰沿用 iCloud 鑰匙圈。

## 2c 計畫（2026-11-30）：撤銷剛才那段、重講、保留音訊重試
前提：2a 實驗面板沒有逐項記錄（使用者直接實用驗收通過）。所以 2c 的規則一律「讀不到就停用」，不依賴任何 App 一定回報某種資料；實作後在備忘錄／訊息／Safari／LINE 實測哪些情況會被停用。

**撤銷剛才那段**
- 插入成功後記下：插入的文字、`documentIdentifier`、插入當下時間。
- 可撤銷條件（全部成立）：`documentIdentifier` 沒變；插入後沒有收到任何文字或選取變動通知；本鍵盤自己沒有做任何編輯或移動（游標、刪除、刪前一詞、打字、標點、return、插入）；`documentContextBeforeInput` 結尾逐字等於插入的文字（讀不回整段就停用）。
- 撤銷 = `deleteBackward` 插入文字的字元數（以 grapheme 計）。按一次後資格消失。
- 介面：條件成立時頂列「已插入」旁顯示「撤銷」並倒數 5 秒；修正頁的「撤銷剛才那段」可按。不成立就停用並顯示原因（例如「游標已移動」）。

**重講剛才那段**
- 可用條件同撤銷。按下後開始錄音；轉文字成功時，若條件仍成立 → 刪掉剛才那段再插入新文字；不成立 → 新文字放頂列「點此插入」，不刪原文。取消或失敗 → 原文不動。

**重講選取的字**
- 按下當下 `selectedText` 有值才可用（LINE 等讀不到就停用，顯示「這個 App 不提供選取的文字」）。
- 轉文字成功時：選取沒變（再讀一次 `selectedText` 相同、沒有文字或選取通知）→ `insertText` 取代選取；有變 → 放頂列「點此插入」。

**保留音訊重試**
- 只限逾時與 429：音訊留在記憶體，鍵盤收起就丟（沿用世代作廢）。重試送同一段音訊、新的世代。401、沒聽到內容不保留。

**必備測試（純邏輯）**
- 撤銷：正常撤銷成功；documentIdentifier 改變、收到文字通知、收到選取通知、本鍵盤左移一次（沒有任何通知）、本鍵盤打一個字、context 結尾不符、context 被截斷 → 各自停用。原文「好」＋插入「好」＋左移一次 → 停用（不得刪到原文）。
- 重講：成功替換；轉文字期間條件失效 → 轉待插入、原文保留；取消、失敗 → 原文保留。
- 重講選取：成功取代；選取變動 → 待插入；selectedText 為 nil → 停用。
- 重試：逾時重試送同一段音訊；收起鍵盤後不能重試；重試結果世代不符就丟。

**實機驗收（使用者）**
備忘錄、訊息、Safari、LINE 各試：插入後立刻撤銷、移游標後撤銷（應停用）、重講剛才那段、選字後重講。

### 2c 計劃閘 R1（2026-11-30）：NO-GO，HIGH 2／MED 3 → 本段修訂（優先於 2c 計畫）
- **HIGH 1 確認真的插入了**：插入前讀 `documentContextBeforeInput` 存成 `before`；插入後再讀一次 `after`。只有 `after` 以「`before` 的最後 20 個字＋插入文字」結尾，且（`before` 未被截斷時）`after` 比 `before` 長，才建立撤銷／重講資格；否則不建立。宿主拒絕插入時 `after == before`，條件必不成立。測試：「原文『好』、插入『好』、宿主拒絕」→ 無撤銷資格。
- **HIGH 2 重講選取的目標**：重講選取的結果**一律放頂列「點此取代選取」**，由使用者按下時對「當下的選取」執行 `insertText`。按下前若 `selectedText` 為 nil 就改成一般插入。不再自動判斷「還是不是原來那段」（同文件、同字、不同位置無法區分）。
- **MED 4 重試**：重試成功的結果**一律放頂列待插入**，不自動插入、不刪原文；不沿用原插入目標。
- **MED 5 保留音訊**：只保留最新一段；取消、放棄、重錄、重試成功、重試轉成 401／沒聽到、鍵盤收起，全部釋放。測試逐一涵蓋，並斷言連續重試不累積。實機量一次記憶體峰值（30 秒錄音）。
- **MED 3 字元數 vs 刪除次數**：實作照字元（grapheme）數刪除，撤銷後再讀一次 context：若結尾不等於 `before` 的最後 20 字，頂列顯示「撤銷結果可能不完整，請檢查」。實機驗收加 emoji、ZWJ、注音組合、換行四案。
- 撤銷倒數保留（樣張已拍板），只是提示，不參與資格判斷。
- 使用者要求（2026-11-30）：頂列最右加「收起鍵盤」鍵（`dismissKeyboard()`；收起時錄音照既有規則作廢）。實機預覽截圖：語音、ABC、待插入、說明卡四態頂列放得下。

### 2c 計劃閘 R2（2026-11-30）：NO-GO，HIGH 3 → 使用者拍板縮範圍
- R2 的 3 條 HIGH 全在「撤銷剛才那段／重講剛才那段」：鍵盤無法證明要刪的範圍（截斷＋重複尾文＋拒收、CRLF 跨界、宿主靜默重設）。三輪審查只長規則、漏洞沒收斂，判定為過度工程。
- **使用者拍板（2026-11-30）：拿掉「撤銷剛才那段」與「重講剛才那段」**，只留「重講選取的字」。要撤銷用 iOS 內建搖一搖撤銷或三指左滑。
- 保留範圍（R2 已判定解決，不再另跑計劃閘）：重講選取的字＝結果一律放頂列「點此取代選取」、按下時對當下選取 `insertText`（HIGH 2 已解）；逾時／429 保留最新一段音訊重試、成功一律待插入、所有出口釋放（MED 4／5 已解）。

## 使用者要求（2026-11-30）：送審前全部親自測過看過
- 送審前要有一份完整驗收清單（鍵盤每個畫面與功能、主 App 引導、AI 整理、詞庫帶入、送審素材：截圖、描述、隱私標籤、審查備註），使用者逐項親自操作或過目並打勾。
- 清單未全部打勾前不送 TestFlight 外部測試、不送審。

## 2c 實作（2026-11-30）

已完成縮範圍後的程式：修正頁兩顆停用的撤銷／重講鍵 → 一顆全寬「重講選取的字」；逾時／429 丟棄音訊 → 保留最新一段記憶體 WAV 供明確重試。重講與重試結果都不自動寫入宿主。未 commit、未 push；未操作實機、真實 Groq 或真實鑰匙圈。實機驗收與完整原生消融尚未通過，不代表可以送審。要使用者：本輪無待拍板項；送審前仍依上段完成親測清單。

**實作與檔案對應**

| 需求 | 修改檔案 | 結果 |
|---|---|---|
| 移除舊鍵、選取重講、頂列取代、錯誤重試 | `ios/Keyboard/KeyboardSurface.swift` | 第三排單鍵、麥克風圖示及副標；無可讀非空選取時停用並顯示「先選取要改的字」；重講結果頂列「取代選取」＋✕；逾時／429「重試／放棄」，401／沒聽到「重錄／放棄」。環境卡蓋住錯誤時仍可放棄。 |
| 按下重讀、錄音與重送接線 | `ios/Keyboard/KeyboardViewController.swift` | 沿用既有 0.25 秒 ticker 原地更新選取鍵，按下再讀 selectedText；同意流程保留重講意圖，切語音頁錄音。重試用新 UUID 與原 WAV，兩種上傳共用原有完整取用／同意／金鑰重讀。收起仍走 invalidate → cancel。 |
| 可用條件、待插入、音訊釋放與一次性寫入 | `ios/Shared/KeyboardPresentation.swift`、`ios/Shared/RecordingSession.swift` | 重講與重試鎖為待插入；按下才消費結果並直接呼叫當下 proxy.insertText，有選取由系統取代，無選取一般插入；不存舊選取、不先刪字。只留一份 WAV，所有指定出口釋放，舊世代拒收。 |
| 主 App 預覽 | `ios/Shared/KeyboardPreviewOptions.swift`、`ios/App/KeyboardPreview.swift` | type-fix 加固定可讀選取與新單鍵；新增 voice-error-retry（429），voice-error-net 為逾時，兩者皆呈現重試。仍為固定樣張，不錄音／上傳。 |
| 測試及註冊 | `ios/Tests/SelectionRetryTests.swift`（新增）、`ios/Tests/VoiceFlowTests.swift`、`ios/Tests/KeyboardPresentationTests.swift`、`ios/Tests/KeyboardPreviewOptionsTests.swift`、`ios/SayIt.xcodeproj/project.pbxproj` | 新增 17 條純邏輯案例；更新錯誤文案、12 態預覽與 UIKit 的單鍵／副標／可用性／動作／頂列斷言。專案檔只加入新測試。 |

代決：無選取與宿主讀不到選取都顯示同一句「先選取要改的字」／符合本輪明確文案，避免猜測 nil 的原因／要區分原因時只需調整副標，不能改成可錄。

**測試與建置**

- 依 README 的 macOS XCTest 方法，正式 **77/77**、實驗 **88/88**；JS 收音 **18/18**，均 0 失敗。runner：`zsh /private/tmp/sayit-ios-2c/test.sh`；實驗加 `IOS_TEST_FLAGS=-DSAYIT_EXPERIMENT`。日誌：同目錄 `tests-formal-final.log`、`tests-experiment-final.log`、`tests-js.log`。
- 新純邏輯案例涵蓋：可讀非空選取（含空白選取）；重講結果在選取仍在／消失時都待插入；假宿主驗按下時另一段選取／沒有選取；取消／失敗宿主不變；僅兩類錯誤能重送相同 WAV；非錯誤態不能重試；取消、放棄、重錄、成功、401、沒聽到、收起各自釋放；十次連續重試仍只留 2,880,044 bytes WAV；普通錄音重試亦禁止自動插入；舊世代成功與失敗均不得覆蓋新世代。
- 正式與實驗 **Release 不簽章建置均 BUILD SUCCEEDED**，均使用 README 的 compiler 子程序 `-disable-sandbox`；本輪沒有宣稱標準無此旗標的建置通過。DerivedData 分別為 `/private/tmp/sayit-ios-2c/release-build`、`experiment-build`，最終日誌 `release-final.log`、`experiment-final.log`。實驗版另帶 `SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT'`。
- 最終建置命令共同部分：`xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox' -derivedDataPath <上述各自路徑> build`。
- 實驗版 iOS Simulator `build-for-testing` **TEST BUILD SUCCEEDED**（`simulator-tests-final.log`），只證明 UIKit 測試可編譯。CoreSimulator 服務連線被拒，未執行 UIKit 測試。既有實驗用 `openURL` 棄用警告保留；未順手修改。
- `git diff --check`、`plutil -lint ios/SayIt.xcodeproj/project.pbxproj` 通過；計畫既有內容逐位元保留、只追加本進度段，未動既有未追蹤 `docs/reports/`。

**消融實驗**

逐項在暫存副本刪除／退化 production 新函式、欄位、參數、enum case、分支與接線，再跑測試。共 **84 個不同元素**；分類為 **27 個行為紅測、23 個 SDK 引用／型別拒絕、29 個原生未驗而保留、5 個仍綠後刪除**。SDK 拒絕只算引用證據，不當成行為測試；原生變體也各跑 Shared XCTest，綠燈不代表 UIKit 接線可刪。一次變體曾因來源檔正在修改而被 compiler 拒絕，該次作廢、在檔案穩定後重跑，不列為必要性證據。

| 元素 | 拿掉後結果 |
|---|---|
| timeout／429 分別允許重試、排除其他錯誤、finish 留 WAV、錯誤保留同 WAV | XCTest 失敗；保留。 |
| begin／cancel／成功的音訊釋放、最新段替換、重試狀態及無音訊守衛 | XCTest 失敗；各釋放出口與連續不累積案例約束，保留。 |
| 選取意圖、重講必待插入、重試新世代／transcribing／ledger／同 WAV | XCTest 失敗；保留。 |
| 重試禁止自動插入、cancel 清除選取意圖 | 初測仍綠；前者補「普通錄音重試、同欄位不變仍待插入」後紅；後者在刪除重試內重複重設後紅，保留。 |
| 一次性插入守衛及實際寫入、nil／空選取停用與非空可用 | XCTest 失敗；保留。 |
| timeout／429 訊息、retry 預覽、type-fix 選取與樣張文字 | XCTest 失敗；包含文案斷言，保留。 |
| 新 API／欄位／參數／動作 case 的引用；updateSubtitle／updateSelection 函式 | SDK 拒絕；不冒稱行為驗證。 |
| 原生單鍵、圖示、副標、停用外觀、取代標題、字縮放、重試動作與環境卡放棄 | 可編譯、Shared 仍綠；直接對應本輪介面需求，已補 UIKit 斷言但 runtime 未驗，保留。 |
| 按下重讀、ticker、首次 render、錄音意圖穿過同意流程、共用上傳與預覽接線 | 可編譯、Shared 仍綠；生產者為宿主選取變更、首次同意與實際重送操作，保留並列原生未驗。 |
| retry 再清選取旗標 | 仍綠；唯一錯誤生產者 fail 已先 cancel，刪除。 |
| consent 旗標重複清除、取消 consent 再 invalidate | 仍綠；requestRecording 在展示 consent 前已 invalidate，新的 consent 每次重寫意圖，查 controller 全部入口後無額外生產者，刪除。 |
| textDidChange／selectionDidChange 兩次選取鍵更新 | 仍綠；既有 ticker 在鍵盤可見時每 0.25 秒更新，按下仍再讀選取；刪除重複呼叫，保留原通知對錄音資格的處理。 |

逐元素結果與日誌在 `/private/tmp/sayit-ios-2c/`：彙整 `ablation-final.json`；原始 `ablation/results.json`、`ablation-followup/results.json`、`native-ablation/results.json`、`native-ablation-followup/results.json`、`api-ablation/results.json`、`api-ablation-followup/results.json`。初輪三份乾淨 context 唯讀審查僅一項重複重設 MED，已刪；刪除後全新 context 終審無 findings。這是靜態第二意見，不替代主控 triage 或實機驗收。

**未驗項目**：備忘錄／訊息／Safari／LINE 的實際 selectedText 與有／無選取插入、畫廊深淺色目視及窄寬頂列、首次同意後重講、真實 timeout／429／401／沒聽到重試、原生 URLSession 取消及 viewWillDisappear、30 秒錄音記憶體峰值。本輪的純值音訊大小與假宿主測試不能證明原生記憶體已立即回收或宿主接受插入；**未宣稱完整原生消融門檻通過**。未安裝 App、未送 TestFlight、未送審。
- 2c 實作閘（獨立審查，2026-11-30）：**GO**，無 HIGH／MED。LOW 待實機觀察：L1 重講後逾時重試，頂列按鈕顯示「插入」而非「取代選取」（按下仍會取代當下選取，只是文字不符）；L2 有待插入結果時按重講且遇環境問題，舊結果先被丟；L3 同意卡未標示這次是重講。實機預覽截圖：修正頁（深淺）、429 重試畫面正確。

## 第三刀計畫（2026-11-30）：iOS 加 AI 整理＋詞庫從 Mac 帶入
依據：使用者拍板「AI 整理跟 Mac 一樣、固定用 Mac 選的服務與模型」「詞庫單向 Mac → iPhone」（docs/plan-icloud-vocab-cloudkit.md 三方定案）；KVS entitlement 已同意。

### 資料流
```
Mac（設定或詞庫變動時）──寫 iCloud KVS 一個鍵 `iosSnapshot.v1`（JSON）──▶ iPhone 主 App（啟動、回前景、KVS 變更通知時讀）
   ──寫共用鑰匙圈本機項目（service tw.jackle.sayit.local，account snapshot，不同步）──▶ 鍵盤（每次錄音前讀）
```
快照內容（Mac 端組好，iPhone 不重算）：
| 欄位 | 來源（Mac） |
|---|---|
| `whisperPrompt` | Rust `format_whisper_prompt` 的結果（≤896 bytes／50 詞） |
| `language` | `selectedTranscriptionLocale` 轉 Whisper language（auto 不送） |
| `provider`、`model` | `llmProviderId`、`llmModelId` |
| `systemPrompt` | `getAiPrompt()` 的結果（已含模式與語言規則；不含詞庫段） |
| `wrapTranscript` | `isRevisedBuiltinPrompt`（minimal 模式要包 `<transcript>`） |
| `toTraditional` | 轉文字語系為 zh-TW／yue 時 true |
| `threshold` | 啟用時的最少字數，未啟用為 0 |
| `updatedAt` | 寫入時間 |

### iPhone 端行為
- 轉文字請求帶 `prompt`＝`whisperPrompt`、`language`（有的話）。
- AI 整理：照快照的 provider／model 打對應 API（四家請求形狀照 Mac 的 `llmProvider.ts`；Anthropic 不需 `dangerous-direct-browser-access`）。金鑰從 iCloud 鑰匙圈讀該家 account。
- 防呆（照 Mac 的最小子集）：回應空白 → 用原文；結果長度 > 原文 3 倍＋50 字 → 用原文；去 `<think>`、`<transcript>` 標籤；`toTraditional` 時簡轉繁（iOS 用 `StringTransform`「Hans-Hant」）。
- 低於 `threshold` 字數、沒有快照、該家沒有金鑰、整理失敗或逾時（Groq 5 秒、其他 30 秒）→ 直接插入原文，頂列短暫顯示「未整理：原因」。不擋插入。
- 重講選取的字同樣走 AI 整理（Mac 的編輯模式不帶入，第一版不做）。

### 刻意不做（第一版）
- 增強時的「詞庫段」（Mac 依每句話模糊比對挑 20 詞）：iPhone 不做，只用 Whisper 提示的詞庫。理由：要搬模糊比對邏輯與配對資料，量大；先看實際效果。
- 編輯模式、語意漂移守衛、重試 3 次：不做。
- iPhone 上改服務／模型：不做（使用者拍板）。

### Mac 端改動
- `Entitlements.plist` 加 `com.apple.developer.ubiquity-kvstore-identifier = $(TeamIdentifierPrefix)tw.jackle.sayit`（實值 `G9J8D2T6DV.tw.jackle.sayit`，profile 已授權）。
- Rust 新指令 `publish_ios_snapshot(json)`：以 objc2 呼叫 `NSUbiquitousKeyValueStore.defaultStore` `setString:forKey:` 與 `synchronize`；非 macOS 直接回傳（注意：`#[command]` 參數不可加 `#[cfg]`，非 macOS 用 `let _ =`）。
- 前端：設定或詞庫改變時（debounce 2 秒）組快照、內容沒變就不寫。

### iPhone 端改動
- 主 App entitlement 加同一個 KVS identifier（App ID 已有 iCloud 能力）。鍵盤 extension 不加（由主 App 轉存）。
- 主 App 設定頁顯示「從 Mac 帶入：服務／模型／詞庫 N 個詞／更新時間」，沒有就顯示「尚未收到 Mac 的設定，請在 Mac 開 SayIt 一次」。

### 驗收
- 單元測試：快照編解碼與版本欄位；四家請求形狀（URL、標頭、body 欄位）與回應解析；防呆各條；threshold；沒快照／沒金鑰退原文。
- Mac：`cargo clippy`／`cargo test`／`pnpm test` 全綠；**Windows CI 的 rust-check 綠**（v0.18.0 教訓）。
- 實機：Mac 改模型 → iPhone 主 App 回前景後顯示新模型 → 鍵盤錄音的結果有被整理；詞庫加一個專有名詞 → iPhone 錄音能寫對。

### 第三刀計劃閘 R1（2026-11-30）：NO-GO，HIGH 5／MED 4 → 本段修訂（優先於第三刀計畫）
- **HIGH 1 同意**：AI 整理是新的傳送對象，另立同意。鍵盤本機項目 `enhanceConsent`＝已同意的服務 id（例 `anthropic`），或 `declined:<id>`。錄音開始前，快照的 provider 未同意也未拒絕 → 同意卡寫明「錄音送 Groq 轉文字；文字再送 <服務名> 整理」，兩鈕「同意」「只轉文字、不整理」。Mac 換服務 → id 不同 → 下次錄音前重問。主 App 隱私區兩列同意各自可撤回／改為同意。隱私政策補：自訂提示詞與詞庫經 iCloud 鍵值儲存同步到你的裝置、文字送往所選整理服務。測試：首次、拒絕、撤回、換服務、Groq 同時當轉文字與整理（仍需整理同意）。
- **HIGH 2 插入管線**：整理（含退原文）只決定「最終文字」，之後一律交回既有 `RecordingSession.receive`，沿用世代、待插入、插入資格；不直接插字。驗收加：重講選取＋沒金鑰 → 待插入原文；重試＋低於門檻 → 待插入；整理期間移游標 → 待插入；整理期間收起鍵盤 → 丟棄。
- **HIGH 3 繁中**：快照帶 `transcriptLocale`＝Mac 的 `getEffectiveTranscriptLocale()`（auto 時取介面語言）；iPhone 依它決定是否轉換，時點同 Mac（整理前轉原文、整理後再轉一次）。字表照 Mac 的 opencc-js `{from:"cn", to:"tw"}`：以腳本從 `node_modules/opencc-js` 匯出該組字典成 iOS 資源，Swift 實作同樣的最長匹配；測試向量由 Mac 的 `convertSimplifiedToTraditional` 產生（至少 200 句，含「台灣週末發表回覆」），iOS 輸出逐字相同。
- **HIGH 4 防呆照搬**：長度異常＝去頭尾空白後 `enhanced >= raw × ENHANCEMENT_LENGTH_EXPLOSION_RATIO`（照 Mac 常數）→ 用原文；`<transcript>` 只在 `wrapTranscript` 時移除；`<think>` 照 Mac 規則。測試向量照搬 Mac 對應測試案例。
- **HIGH 5 entitlement 實值**：Mac `Entitlements.plist` 寫 `G9J8D2T6DV.tw.jackle.sayit`，不用變數；驗收：`codesign -d --entitlements -` 讀出實值並與 profile 比對。
- **MED 6 首次發布**：主視窗在設定與詞庫 DB 都載入完成後發布一次，之後變動 debounce 2 秒；只由主視窗發布。快照帶 Whisper 用的**詞清單**（沿用 `getWhisperTermList()`），iOS 照 Rust `format_whisper_prompt` 規則（50 詞、896 bytes、略過放不下的詞）自己組字串，兩邊共用測試向量；不新增 Rust 格式化指令。
- **MED 7 Whisper 模型**：快照帶 `whisperModel`（Mac 的 `whisperModelId`），iOS 照用。
- **MED 8 容量**：Mac 發布前量 JSON；超過 64 KB（自訂提示詞過長）→ 不發布，Mac 設定頁顯示「提示詞太長，iPhone 不會更新」；iPhone 顯示快照的更新時間，舊快照看得出來。共用鑰匙圈實測寫入、更新、讀回 64 KB，失敗時主 App 顯示原因。
- **MED 9 synchronize**：只在 Mac 啟動與 iPhone 主 App 啟動、回前景時呼叫，寫入後不呼叫。
- **KVS 互通未驗**：實作第一步先做最小探針——Mac（Developer ID 簽章）寫新 nonce，iPhone（開發簽章，同 Team）讀到才繼續；讀不到就停，回報改走其他方案。

### 第三刀計劃閘 R2（2026-11-30）：NO-GO，HIGH 1／MED 3 → R3 改道（優先於第三刀計畫與 R1 修訂）
**代決：快照改走 iCloud 鑰匙圈，不用 KVS**／理由：R2 的 MED 4 指出 KVS 在磁碟上未加密、Apple 要求個人資料放鑰匙圈，而詞庫含人名；KVS 跨簽章互通也一直未驗。iCloud 鑰匙圈端對端加密，Mac 金鑰帶到 iPhone 已由使用者實機驗過同一條路（同存取群組 `G9J8D2T6DV.tw.jackle.sayit.shared`）。不需新 entitlement，所以 R1 的 HIGH 5（entitlement 實值）、MED 9（synchronize）、KVS nonce 探針全部作廢。要改回 KVS：恢復 R1 段即可。
- **儲存**：Mac 寫鑰匙圈項目 service `tw.jackle.sayit.sync`、account `iosSnapshot.v1`、`Synchronizable=true`、`AfterFirstUnlock`、同存取群組（沿用 `src-tauri/src/api_key/native.rs` 的寫法，新增一個寫入函式）。iPhone 主 App 與鍵盤都能直接讀，不必再由主 App 轉存。非 macOS：Rust 指令照參數簽名、直接回 Ok（不在參數上用 `#[cfg]`），Windows CI 證明編譯。
- **HIGH 1 容量**：快照只帶**已組好的 Whisper 提示字串**（Mac 用現有 Rust `format_whisper_prompt` 組，≤896 bytes），不帶詞清單。做法：把該函式包成 Tauri 指令 `build_ios_snapshot`，前端傳入 `getWhisperTermList()` 結果與其他欄位，Rust 組字串、量大小、寫鑰匙圈。超過 64 KB 只可能是自訂提示詞 → 不寫入並回錯誤，Mac 顯示「自訂提示詞太長，iPhone 不會更新」。測試：5,000 詞合法詞庫仍能發布、提示字串 ≤896 bytes。
- **MED 2 OpenCC**：iOS 不重寫轉換，直接在 JavaScriptCore 執行 Mac 用的同一份 `opencc-js/dist/umd/cn2t.js`（`Converter({from:"cn",to:"tw"})`），保留全部階段。建置時從 `node_modules` 複製進 iOS 資源（版本跟 `pnpm-lock.yaml`）。測試向量由 Mac 產生，含「里面的头发→裡面的頭髮」「面条→麵條」「台湾周末发表回复」。實機量鍵盤記憶體（載入 converter 前後）。
- **MED 3 觸發**：發布時機＝設定或詞庫變動、**每次辨識紀錄新增或刪除後**；一律 debounce 2 秒，內容與上次相同就不寫。驗收：設定與詞庫不變、某詞跨過辨識次數門檻 → 提示字串改變 → 有發布。
- **MED 4 隱私**：快照只在 iCloud 鑰匙圈（端對端加密），不落 KVS、不落 App Group。隱私政策補一句「自訂提示詞與詞庫經 iCloud 鑰匙圈同步到你的裝置」。
- R1 的同意、插入管線、繁中時點、防呆、首次發布、Whisper 模型條款照舊有效。

## 使用者拍板（2026-11-30）：參考 Typeless 的 App 與鍵盤
- **注音**：第一版不做 SayIt 自己的注音；頂列維持「語音／ABC」，打中文按地球鍵切 iOS 注音。自製注音排之後版本（需另找授權可用的引擎）。
- **App 架構**：改四分頁「首頁／歷史／字典／設定」。首頁＝口述統計（時間、字數、省下時間、速度）＋設定狀態＋從 Mac 帶入；第一次打開仍走一步一頁設定引導。不搬 Typeless 的額度、升級、帳號。
- **歷史**：存文字，只在這支手機、預設開、可關、保留期間可選（永遠／30 天／7 天／不保留），不上傳不同步。隱私政策與 App Store 隱私標籤要同步改（本機保存不算「收集」，但政策要寫明）。
- **字典**：只看，從 Mac 帶入，分「手動加的／自動學的」，可搜尋；要新增請在 Mac 加。

### 第三刀計劃閘 R3（2026-11-30）：NO-GO，HIGH 1／MED 2 → R4 修訂（加在 R3 之上）
- **HIGH 1 送出前重讀同意**：送出整理請求前，重讀該次服務的整理同意、金鑰與工作階段世代；不成立就退原文（仍走既有接收管線）。驗收：轉錄中撤回 → 整理請求數為 0。
- **MED 2 觸發**：發布時機再加「辨識紀錄的原文被重送／重新辨識改寫」（凡影響最近 300 筆原文的更新）。驗收：無新增刪除、只改寫一筆原文跨過門檻 → 有發布。
- **MED 3 同步實測先行**：實作第一步＝Mac 寫入接近 64 KB 的快照項目，建立與更新各一次，iPhone 主 App 與鍵盤都讀到、逐位元相同，記錄同步延遲；不通過就降低產品上限再測。
- **字典顯示（因應上方拍板）**：另一個鑰匙圈項目 `iosDictionary.v1`，內容＝詞＋手動／自動旗標，上限 48 KB；超過時只帶最近更新的詞，並附「另有 N 個詞只在 Mac 上」。與快照同一發布時機、同樣的大小實測。

### 第三刀計劃閘 R4（2026-11-30）：R3 三項已解；新 MED 3、HIGH 0 → 照審查最小補法收斂，第三刀計畫 GO
- **MED 1／2（本機歷史共享儲存、排除系統備份）**：歷史不屬於第三刀，**拆到第四刀「App 四分頁改版」**，在第四刀計畫裡定：App Group 共享 SQLite（或檔案）＋跨程序一致性、`isExcludedFromBackup`、保留期間清除，驗收照審查列的四條（主 App 未執行仍能保存、重啟可讀、關閉不新增、7／30 天清除）＋還原後無歷史。隱私政策「只在這支手機」要等這兩條落地才寫。
- **MED 3（字典裁切）**：採審查建議，超過 48 KB 時依**新增時間**保留最新的詞，不新增更新時間機制。
- 第三刀範圍定案：AI 整理＋快照（鑰匙圈）＋唯讀字典資料；第一步為 64 KB／48 KB 同步實測。

## 使用者拍板（2026-11-30 22:57）：主 App 樣張 v2
- 樣張：`docs/demos/ios-app/v2.html`（取代 v1 的四分頁；不做底部分頁列、不做統計首頁，避免與 Typeless 雷同）。
- Q1＝A 頂部「記錄｜詞庫」兩段切換；Q2＝A 記錄頂部一行統計，措辭同 Mac。

## 第四刀計畫（2026-11-30）：主 App 改版（引導＋記錄＋詞庫＋設定）＋本機記錄
依據：上方拍板與樣張 v2；第三刀計劃閘 R4 拆過來的兩條（共享儲存、排除備份）。實作必須對照樣張逐畫面截圖比對（沿用鍵盤的實機截圖流程）。

### 資料：本機記錄
- 新增 App Group `group.tw.jackle.sayit`（**新 entitlement，需使用者同意**；理由：鍵盤寫、主 App 讀，鑰匙圈不適合存大量逐筆文字）。
- 儲存：App Group 容器內 SQLite（系統 SQLite3 C API，不加第三方套件），WAL 模式；表 `records(id TEXT PK, created_at, raw_text, final_text NULL, was_enhanced INT, record_ms, transcribe_ms, enhance_ms NULL, chars INT)`。鍵盤只做 INSERT，主 App 讀、刪、清除過期。
- 何時寫：鍵盤在結果「交回接收管線」時寫一筆（插入與否都算一句），保存開關關閉時不寫。開關與保留期間存在 App Group 的 `UserDefaults(suiteName:)`。
- 過期清除：主 App 啟動與回前景時刪除超過保留期間的資料；「不保留」＝不寫入。
- 排除備份：資料庫所在資料夾設 `isExcludedFromBackup`（含 -wal／-shm），每次開啟時重設。
- 統計：由 records 即時算（今天句數與字數、本週字數、累計省下＝字數 ÷ 每分鐘 40 字 − 實際錄音時間，與 Mac 同口徑；見 Mac `plan-ui-redesign-v2.md` 附錄）。

### 畫面（照樣張 v2）
1. 第一次打開：歡迎 → 加入鍵盤 → 完整取用 → 麥克風 → 帶入 Mac 的設定 → 試一次；完成旗標存本機。
2. 主畫面：記錄（一行統計＋ⓘ 累計、提醒條、日期分組時間軸、細節頁）、詞庫（讀第三刀的 `iosDictionary.v1`，搜尋與分段）、右上齒輪進設定（五組）。
3. 拿掉「寫入哨兵」與其他實驗 UI（實驗旗標內的保留）。

### 驗收
- 單元：記錄寫入／讀取、保存關閉不寫、7／30 天清除、統計口徑、排除備份屬性存在、跨程序（鍵盤寫入時主 App 讀）不出錯。
- 實機：主 App 未執行時用鍵盤說 3 句 → 打開主 App 看到 3 筆；關閉保存再說 → 不新增；重開手機仍在；每個畫面與樣張逐張截圖比對。
- 隱私政策：改寫「本機記錄只存在這支手機、不進 iCloud 備份、可關閉與刪除」；App Store 隱私標籤不變（本機資料不算收集）。

### 第四刀計劃閘 R1（2026-11-30）：NO-GO，HIGH 3／MED 3 → R2 修訂（優先於第四刀計畫）
- **HIGH 1 不承諾裝置限定**：保留 `isExcludedFromBackup`，但隱私政策與樣張改寫為「記錄存在這支手機，SayIt 不上傳、不同步；已標記不納入 iCloud 備份」，不寫「保證只在這支手機」。驗收不以還原測試當保證。
- **HIGH 2 改用每筆一個 JSON 檔（審查建議的更簡做法）**：App Group 容器 `records/` 資料夾，每筆 `<UUID>.json`，以 `Data.write(options: .atomic)` 寫入（先寫暫存再改名），不用 SQLite、無交易與 WAL。鍵盤只新增檔案；主 App 只刪檔（刪除單筆／全部／過期）。兩者不改同一個檔，沒有寫入衝突。讀取：主 App 列出檔名、依建立時間分頁讀取（一次最多 50 筆），損壞的檔案略過並計數。寫入失敗不影響插入與待插入（只在頂列短暫顯示「記錄沒存到」）。驗收：鍵盤寫入當下主 App 全部刪除、寫入中收鍵盤、連續 100 筆寫入後列出數量正確、損壞檔略過。
- **HIGH 3 隱私 manifest**：主 App 與鍵盤 bundle 各加 `PrivacyInfo.xcprivacy`，申報 UserDefaults（App Group 共享設定 `1C8F.1`；主 App 本機 `@AppStorage` `CA92.1`）；檔案時間戳類 API 若有用到（讀檔建立時間）申報 `C617.1`。驗收：封裝後兩個 bundle 內都有 manifest。
- **MED 4 期限**：鍵盤每次寫入新記錄前、主 App 啟動與回前景時、使用者縮短保留期間時都清除過期檔；列出時也過濾過期。說明「沒打開時不保證準時刪除」。驗收加「主 App 未開、第 8 天用鍵盤 → 7 天前的記錄被刪」。
- **MED 5 統計照 Mac 程式**（`src/stores/useHistoryStore.ts` `fetchDashboardStats`）：字數＝原文 `rawText` 的 UTF-16 長度（Swift `utf16.count`）；今天＝本地午夜起；本週＝本地週一 00:00 起（照 `getLocalWeekStartMs`）；省下時間＝`max(0, round(總字數 ÷ 40 × 60000) − 總錄音毫秒)`。測試：負值歸零、週日跨週、原文與整理後長度不同、emoji 等非 BMP 字元。
- **MED 6 可刪**：只在建立 `records/` 資料夾時設排除備份，不每次重設。

### 第四刀計劃閘 R2（2026-11-30）：R1 六項全解；新 MED 2、HIGH 0 → 照審查最小補法收斂，第四刀計畫 GO
- **並行預期**：「刪除全部」只刪本次列舉到的已完成檔（`.json`，不含暫存檔）；列出後消失的檔案略過。測試：刪除全部發生在鍵盤寫入提交前／提交後兩種交錯、讀取途中被刪檔 → 斷言剩下的 UUID、內容完整、畫面可繼續操作。不加鎖。刪除全部不移除 `records/` 資料夾本身（保留排除備份旗標）。
- **清理不擋插字**：插入與待插入不等待寫檔與清理；寫檔與過期清理丟到背景佇列。保留期間「永遠」不做過期掃描。以約 10,000 筆測鍵盤清理時間、記憶體、按鍵反應（與收音、OpenCC 同時載入）。
- **可刪**：拿掉「損壞檔計數」，只略過。

### 第三刀第一步：iCloud 鑰匙圈大項目同步實測（2026-11-30 23:03–23:14，使用者 Mac＋iPhone 14 Pro）
- 探針：獨立 Swift `.app`（bundle ID `tw.jackle.sayit`、內嵌 Developer ID profile、entitlement 只有 application-identifier／team-identifier／`keychain-access-groups = G9J8D2T6DV.tw.jackle.sayit.shared`），暫存資料夾絕對路徑執行；`codesign --verify --strict` 通過。寫入 service `tw.jackle.sayit.sync` 兩個帳號：`syncprobe.payload`（隨機 65,000 bytes）、`syncprobe.meta`（nonce、大小、SHA-256、時間）。iOS 端讀取程式只在 `SAYIT_EXPERIMENT`（`ios/Shared/SyncProbe.swift`）。
| 項目 | 結果 |
|---|---|
| 建立：Mac 寫入 23:03:26（nonce 1B7AF0C2） | ✅ iPhone 主 App 23:13:32 讀到，65000/65000、SHA-256 一致（中間手機上鎖，實際到達時間不明，≤10 分鐘） |
| 更新：Mac 改寫 23:13:41（nonce A854AEAE） | ✅ iPhone 主 App 23:14:26 第一次輪詢就讀到新版本，65000/65000、SHA-256 一致（**≤45 秒**） |
| 鍵盤 extension 讀取 | ⏳ 待使用者在鍵盤實驗面板按「讀取」看第 ④ 行 |
| Launch Services | 執行前後 `tw.jackle.sayit` 註冊路徑清單相同 |
- 結論：64 KB 項目可經 iCloud 鑰匙圈 Mac → iPhone 建立與更新，**第三刀繼續走鑰匙圈**；快照上限維持 64 KB、字典 48 KB。測試項目在鍵盤確認後以 `probe delete` 刪除。
- 使用者同意第四刀的 App Group entitlement（2026-11-30 23:1x）。


## 第三刀實作（2026-12-01）
- 已實作：Mac 主視窗載入成功後首次發布，設定／詞庫／辨識紀錄新增、刪除與原文改寫後 debounce 2 秒；Rust 沿用 Whisper 格式化，快照 64 KiB、字典按新增時間保留最新前綴 48 KiB，分項內容去重與成功才記錄。沿用同步鑰匙圈，不加 entitlement。
- 已實作：iOS 主 App／鍵盤直接讀取快照與字典；首次與重試轉錄帶入模型／提示／語言；四家整理、送出前重讀本機同意／金鑰／世代、原文退路與既有接收管線；JavaScriptCore 執行同版 OpenCC；原 Form 加最小帶入資訊與撤回同意，中英隱私說明同步更新。
- 代決：發布讀詞庫採不吞錯的既有 DB 查詢，再用原選詞規則；避免讀取失敗被當成空詞庫覆寫。相同新增時間按詞排序，避免匯入同秒資料因查詢順序變化而重寫；需要調整可替換此排序，不改裁切依據。
- 本機驗證：pnpm test 1199 通過／1 略過；vue-tsc 通過；eslint 全目錄 0 error、1 條既有 warning；cargo clippy 全目標通過、cargo test 192 通過。macOS XCTest 正式 94／94、實驗 105／105，JS 18／18；正式／實驗 Release 與測試編譯通過（README 的 -disable-sandbox）；OpenCC 240 組 Mac 黃金向量及實際 Bundle.main 三例通過，21 項封裝資源 hash 相符。
- 消融：Mac 89 次變異有逐項收據；iOS Shared、資源與預設 bundle 路徑有紅測，仍綠且無必要機制已移除。UIKit 原生操作與 URLSession 真實成功／取消尚未取得 runtime 紅測，**完整原生消融門檻未通過**；不以編譯成功替代互動驗證。
- 審查：乾淨 context 的盲審、邊界審查、驗收審查與額外金鑰／IPC 審查均完成，HIGH 0／MED 0；已獨立 triage，無修補需求。驗收另重跑 11 項 Vitest 與 94 項 XCTest；金鑰／IPC 審查另以純函式探針驗四組契約。此結果不替代原生消融與實機放行。
- 未驗：iPhone 真實服務請求／同意撤回／完整取用／宿主游標與生命週期、converter 記憶體、正式快照與字典跨裝置同步及鍵盤讀取；前段第一步鍵盤探針仍待使用者確認，不改列完成。Windows CI 未執行；離線交叉檢查受 ring 缺 MSVC assert.h 阻擋。
- 範圍：未新增依賴，兩份 lockfile 與起始 hash 一致；未 commit／push。第四刀 UI 與本機歷史未納入。
- codex 的完整實作回報（HTML）描述的是已被修復批 1 取代的 JavaScriptCore 版，未放進 repo；最新狀態以本文件為準。

### 修復批 1（2026-12-01）：純 Swift 繁中轉換與快照上限
- 本段取代初版的 JavaScriptCore 轉換與快照 64 KiB 上限：`prepare-ios-opencc.mjs` 直接讀已安裝 opencc-js 1.4.0 的 `configs.s2tw`，匯出 5,219,104 bytes 緊湊 trie。順序為 CJK 相容字正規化 → STPhrases＋STPhrases_GeneratedFromRegionalPhrases 切詞 → 各詞段依序套用 STPhrases＋STPhrases_GeneratedFromRegionalPhrases＋STCharacters、TWVariantsPhrases＋TWVariants；保留反向載入的字典優先權、多值首項、Unicode scalar 最長匹配與 IDS 未匹配規則。
- Swift 唯讀映射字表，序列化延後載入並重用；整理入口以背景 Task 執行，整理前原文與整理後結果皆轉換。未達門檻／拒絕整理仍先轉原文，非繁中不載入。保留同步轉換介面，鍵盤呼叫端不變；已移除 JSContext／cn2t.js，探針改查新字表與真正整理入口。
- macOS 新程序、同 20 句與同 `task_info` 量法：Swift resident 25,346,048 → 26,705,920（增量 **1,359,872 bytes**），phys_footprint 5,440,088 → 5,522,008（增量 **81,920 bytes**）；兩者均低於 10,000,000 bytes。首次載入＋首句轉換 **0.209791 ms**。舊 JavaScriptCore 對照 resident 77,037,568 → 140,607,488（增量 **63,569,920 bytes**），phys_footprint 23,413,528 → 82,445,224（增量 **59,031,696 bytes**），首次載入＋首句 91.189875 ms；臨時對照程式及 bundle 已刪除。數字為 macOS、本機頁面快取條件，不等於 iPhone 鍵盤實測。
- 主 App 與測試 target 不再打包字表，僅鍵盤 target 帶字表與原授權；已執行 `xcodegen generate --spec ios/project.yml --project ios`。正式／實驗 Release 成品主 App 根目錄資源為零，鍵盤三份資源 SHA-256 與來源相同、舊 JS 為零。快照上限改為 **65,000 bytes**，65,000 接受／65,001 拒絕；字典仍為 **48 KiB**。
- 驗證：240 組既有 Mac 黃金向量逐字相同（包含「裡面的頭髮」「麵條」「臺灣週末發表回覆」）；macOS XCTest 正式 **99/99**、實驗 **110/110**，JS 收音 **18/18**；`npx vitest run` **1199 通過／1 略過**、`npx vue-tsc --noEmit` 通過；`cargo clippy --workspace --all-targets -- -D warnings` 通過、`cargo test` **193 通過**。iOS 正式／實驗 Release 均建置成功（不簽章，README 的 `-disable-sandbox` 變體）；本批未執行不帶該旗標的建置。XCTest 首輪因測試檔仍在更新而中止，凍結後上述兩組重跑全綠。
- 獨立審查：計畫閘與盲審／邊界審查／驗收審查完成，無待修 HIGH／MED。邊界審查另做 118,327 筆 UTF-8 逐 byte 差異比對與 256 次首次並行轉換，零差異且只載入一次；驗收審查獨立重跑正式 99／實驗 110 項測試。盲審建議測試 target 包字表的 MED 不採納：本批明定只進鍵盤 target，Shared 測試從路徑讀；iOS 裝置 XCTest 尚未支援該資源路徑。核心消融／基準共83次執行，編譯紅與runtime紅分列留存；消融移除查無現實生產者的陣列字典退路、單次建置不需的字典群組複製、無需求的比較次數重置與目前 Swift 5 不需要的 Sendable 標註；映射與二分索引以規模紅測保留。
- 未驗：**iPhone 實機鍵盤記憶體仍待量**；真實服務／同意撤回／完整取用／宿主與生命週期、正式快照及字典跨裝置驗收沿用前段未驗清單。本批無實機操作、真實 API 或鑰匙圈寫入，未新增依賴、未改 lockfile、未 commit／push。

### 修復批 2（2026-12-01）：實作閘重審的兩條 MED 與一條 LOW
- 實作閘第一輪（全新 context、唯讀）NO-GO：HIGH 1 條＝JavaScriptCore 字表記憶體，已由修復批 1 解決；MED-1 主 App 打包字表、LOW-3 快照上限，同批解決；LOW-1 JS 例外殘留隨 JavaScriptCore 移除而消失；LOW-2 Mac 每次啟動重寫一次快照，跳過（只多一次同步、資料不會錯，收益小於成本）。
- 第二輪重審（全新 context）GO，Swift 對 Mac opencc-js 差分 260,015 筆零差異；另提 MED 2 條、LOW 2 條，本批處理：
  - **字表寫入**：內容相同不改寫；不同時先寫暫存檔再 rename，平行建置不會打包到截斷的字表（截斷檔實測會讓鍵盤 SIGBUS 閃退）。Swift 端不另加表頭驗證：唯一生產者是建置競態，已由腳本解決（審查 LOW-2 同意可不做）。
  - **Xcode 找不到 node**：鍵盤 target 的建置腳本依 `.nvmrc` 把 nvm 的 node 與 Homebrew 路徑加進 PATH，找不到時印明確錯誤。已用只含 `/usr/bin:/bin` 的乾淨環境實跑，能找到 node，內容相同時字表未被重寫。
  - **相容字正規化測試**：黃金向量與正規化測試改比 Unicode scalar 陣列（`String ==` 會把 U+FA19 與 U+795E 視為相等）。消融：拿掉正規化後 2 項紅，還原後全綠。
- 驗證：macOS XCTest 正式 99／99、實驗 110／110；iOS 正式（不簽章）與實驗（簽章）Release 均建置成功，實驗版已安裝到 iPhone。

## 第四刀實作（2026-12-01）

- 狀態：1–7 已實作，程式／自動驗收通過；實機畫面比對交派工端。計畫以第四刀 R1／R2 優先，不使用 SQLite、不加鎖、不做損壞檔計數、不承諾裝置限定。
- 範圍：本任務未 commit／push、未新增第三方依賴。`src-tauri/Cargo.lock` SHA-1 `655dd4a5544a3a2bd3013e406b7c2308c9f1783c`、`pnpm-lock.yaml` SHA-1 `679d7add28c47b35aaf19f625da6a224e62e712e` 與起始相同。開始 HEAD `a754138`；途中外部來源建立 `0f60cb3` 並繼續更新三份聲波檔，本任務未寫入、未還原那些檔案；既有第三刀報告也未改。

### 修改對照 1–7

| 要求 | 檔案與結果 |
|---|---|
| 1 App Group | `ios/project.yml`、兩份 `.entitlements`、生成的 `ios/SayIt.xcodeproj/project.pbxproj`；兩個 target 加 `group.tw.jackle.sayit`；已跑 `xcodegen generate --spec ios/project.yml --project ios` |
| 2 記錄儲存 | 新增 `ios/Shared/LocalRecords.swift`、`ios/Tests/LocalRecordsTests.swift`；每筆 UUID JSON、atomic、只建立資料夾時排除備份、App Group prefs、預設保存開／永遠、每頁最多 50、壞檔與消失檔略過 |
| 3 鍵盤接線 | `ios/Keyboard/KeyboardViewController.swift`；receive 接受後排入背景 writer，不等保存即沿原插入判定；失敗原因「記錄沒存到」沿用 4 秒機制。`ios/Shared/TextEnhancement.swift`／對應測試帶出轉換後原文，原文與最終交回文字都正確保存；跳過整理也保存最終文字 |
| 4 清理 | Shared writer 寫前、App 啟動／回前景、調整保留期間清理；列表與統計過濾過期；永遠不做過期掃描；清理後寫前重讀保存／不保留設定。刪除全部只刪列舉 `.json`，保留資料夾 |
| 5 主 App | 重寫 `ios/App/SayItApp.swift`；新增 `AppStyle.swift`、`AppModel.swift`、`OnboardingView.swift`、`MainAppView.swift`、`SettingsView.swift`、`Assets.xcassets/AppSeal.imageset/{Contents.json,AppSeal.jpg}`。言字印章直接取自樣張；保留原金鑰與同意功能，正式 UI 移除哨兵，實驗設定保留 SyncProbe；五組設定含觸覺回饋與外觀 |
| 5 金鑰狀態 | 新增 `ios/Shared/GroqKeyValidation.swift`、`ios/Tests/GroqKeyValidationTests.swift`；引導儲存 Groq 前查模型清單，401 留在編輯頁顯示原因與紅框，不做轉錄。API 來源：[Groq List models](https://console.groq.com/docs/api-reference#models-list)。測試注入回應，無真實 API 請求 |
| 6 統計 | Shared 原文 UTF-16、本地午夜、本地週一、每分鐘 40 字扣錄音毫秒、負值歸零；測試含 emoji、原文／整理後不同長度、星期日跨週、跨午夜及注入時區 |
| 7 隱私 | 新增 App／Keyboard 各自 `PrivacyInfo.xcprivacy`：UserDefaults `1C8F.1`、`CA92.1`；程式不讀檔案時間戳，故不申報 C617.1。`PRIVACY.md` 中英文同步補本機記錄、備份標記、期限與刪除；`ios/README.md` 更新新介面與驗收說明 |

### 自動驗收

| 項目 | 結果 |
|---|---|
| macOS XCTest 正式／實驗 | 128／128、139／139，零失敗；依 README `swiftc -emit-library`＋`xcrun xctest`，正式去掉 `-D SAYIT_EXPERIMENT` |
| 本機記錄／統計 | round-trip／重開讀取、保存關／不保留不寫、固定 7／30 天時鐘與邊界、清理後重讀設定、列表／統計過濾、壞檔、100 筆及同時刻分頁、提交前後刪全部、讀取途中消失、刪全部保留資料夾／備份旗標、失敗訊息、背景非阻塞均通過 |
| 備份屬性 | macOS `/tmp` 的 URLResourceValues 讀回 false；獨立小實驗證實實際 `com.apple.metadata:com_apple_backup_excludeItem` 存在且值為 `com.apple.backupd`，XCTest 核對此值。iOS 仍走 isExcludedFromBackup API；沒有還原／裝置限定保證 |
| iOS Release 正式／實驗 | 兩者 `BUILD SUCCEEDED`，不簽章、generic iOS destination，皆使用 README 允許的 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'`。本輪未跑不帶此旗標的建置；CoreSimulator 服務警告未阻擋 device SDK 編譯 |
| 封裝 manifest | 兩個 Release 成品各自 App＋Keyboard，共 4／4 份存在、plist 可解析，兩個理由碼正確 |
| 前端 | `npx vitest run`：77 檔、1199 通過／1 略過；`npx vue-tsc --noEmit`：exit 0；JS 收音 `node --test ios/Tests/web-audio-capture.test.cjs`：18／18 |
| 差異檢查 | `git diff --check` 通過；兩份 lockfile hash 未變；沒有本任務的 Git 寫入操作 |
| 清理壓力 | XCTest 10,000 筆約 1.0–1.4 秒。另以純 Swift 同程序保留 2,880,000 bytes PCM（48 kHz、30 秒）＋載入 OpenCC，清 10,000 筆 1.0176 秒、餘 0；resident 77,545,472 → 98,041,856 bytes、phys_footprint 70,730,304 → 91,177,560 bytes；60,800 次模擬按鍵／轉換運算最長 0.114 ms。此為 macOS 代理量測，非 WebKit 真收音／iPhone 鍵盤反應 |

- 審查：獨立計畫增量 GO；三路唯讀審查、獨立 triage、修復者修正後以全新 context 重審。保存期限競態已用實際程式重現並修復，分頁舊回呼、繁中退路、返回列表、複製標示、引導返回入口與試講插入證明均收斂；最後修復重審 GO，無待修 HIGH／MED。詞庫來源分組的 MED 不採納：本次使用者明令分「手動加的／自動學的」，優先於樣張的來源交錯順序。

### 畫面與樣張對照

下列為程式／樣張靜態對照，未做 iPhone 截圖；CSS 色票、字級、圓角與主要間距已依樣張 v2 實作。

| 畫面 | 樣張段落（data-s） | 差異／理由 |
|---|---|---|
| 歡迎 | 1 welcome | 原文案、132 pt 言字印章；無刻意差異 |
| 加入鍵盤 | 2 kb | 使用 SwiftUI 設定示意圖，實際開啟公開 App Settings URL；保留完整手動路徑，非私有深連結 |
| 完整取用 | 3 ax | 增加小型輸入框供切換 SayIt，才能產生上次確認；明示歷史確認不代表目前仍開啟 |
| 麥克風 | 4 mic | 未詢問／允許／拒絕皆對應；授權彈窗由 iOS 系統呈現 |
| 帶入設定／金鑰 | 5 key | 用真實服務／模型／更新／詞庫，不放樣張假資料；整理指示快照沒有內建／自訂 provenance，所以顯示已帶入字數與唯讀全文，不猜分類 |
| 試一次 | 6 try | 真正 TextEditor＋系統載入的鍵盤；完成依本輪實際語音插入事件，不以手打／待插入冒充；另加「返回設定金鑰」，讓稍後再設與 401 可恢復 |
| 記錄 | 7 rec | 無底部分頁／統計首頁；動態統計、提醒、日期分組、空／保存關閉、累計展開、50 筆分頁；預設永遠依 R1／本次要求，非樣張演示的 30 天 |
| 細節 | 8 recd | 原文／整理後、複製、字數與耗時；加明確刪除按鈕（本次要求） |
| 詞庫 | 9 dict | 搜尋、三段過濾、Mac 遺漏詞數；額外來源區段依本次明令「手動加的／自動學的」，未照樣張交錯順序 |
| 設定根頁 | 10 set | 五組推進式清單、缺項警示；實驗版另保留同步探針 |
| 轉錄與整理 | 11 s-ai | 真實四服務金鑰狀態／刪除、從 Mac 帶入資訊、提示詞全文；手動保存的狀態明示未驗證有效性 |
| 鍵盤 | 12 s-kb | 加入／完整取用仍以自行確認與歷史時間呈現，不偽稱即時狀態；加試用框與手動路徑 |
| 隱私 | 13 s-pv | 保存、四種期限、刪全部、兩項同意可撤回／重同意；隱私文案依 R1 修訂取代「只存在」與「按說話就傳送」 |
| 一般／關於 | 14 s-gen／15 s-ab | 外觀三態與實際版本、說明／回報問題連結；系統 Picker／確認表單採原生元件 |

- 共同差異：圖示採 SF Symbols 替代樣張 SVG；真實鍵盤／麥克風／確認對話框由 iOS 呈現，不用假的手機框、狀態列或鍵盤畫面。

### 消融實驗

- 暫存副本逐項改動，沒有覆蓋工作樹：共 96 次變體執行，最終 92 個元素＝53 測試紅、38 編譯紅、1 非阻塞測試逾時紅。下表為去重後最終結果，編譯紅與 runtime 紅分列，不把編譯失敗算功能測試通過。
- 第一輪「只建立時標記」仍綠，補副作用呼叫次數斷言；7／30 天變體仍綠，發現測試曾跟著實作 days 推導預期，改為獨立固定 7／30 向量後兩者皆紅。
- 仍綠且查無生產者／未列需求而刪除：可配置 limit、負 offset／limit 守衛、UUID 檔名額外驗證、同時刻 UUID 排序支線、吞掉清理錯誤的退路、LocalRecord 的 Identifiable 與 RecordStatistics 的 Equatable 宣告。App 只送非負 offset；保存檔由唯一 UUID writer 生產，暫存檔以副檔名篩除；日期相同不承諾 UUID 次序。清理失敗仍由背景 writer 回報，不擋插字。
- 讀／寫／備份標記注入點對應指定的「讀中刪除／提交前後／只建立標記」AC，讓測試操作真實 Store 控制交錯，不使用第二份存儲實作。保留有現實生產者的壞檔／消失檔／I/O 失敗處理；不是把錯誤訊息依消融刪掉。
- SwiftUI 畫面、AppModel UI 狀態／生命週期、UIKit 接線／觸覺回饋／試講事件與預設 App Group resolver：原生未驗；未逐一做 SwiftUI 編譯變異。Release 編譯不代表像素與實機行為已驗。

| 元素 | 拿掉後結果 |
|---|---|
| 預設保存 | 測試紅 |
| 預設永遠 | 測試紅 |
| 建立資料夾 | 測試紅 |
| 備份排除 | 測試紅 |
| 只建立時標記 | 測試紅 |
| 保存關閉守衛 | 測試紅 |
| 不保留守衛 | 測試紅 |
| 提交前重讀 | 測試紅 |
| 寫前清理 | 測試紅 |
| atomic選項 | 測試紅 |
| 完成檔篩選 | 測試紅 |
| 壞檔略過 | 測試紅 |
| 讀中消失略過 | 測試紅 |
| 列表過期過濾 | 測試紅 |
| 新到舊排序 | 測試紅 |
| 50筆上限 | 測試紅 |
| 分頁offset | 測試紅 |
| 統計過期過濾 | 測試紅 |
| 永遠不掃描 | 測試紅 |
| 清理過期判斷 | 測試紅 |
| 刪除單筆 | 測試紅 |
| 只刪列舉檔 | 測試紅 |
| 刪除消失略過 | 測試紅 |
| 非消失錯誤傳遞 | 測試紅 |
| UTF16原文字數 | 測試紅 |
| 只算原文 | 測試紅 |
| 本地週一 | 測試紅 |
| 今天午夜 | 測試紅 |
| 每分鐘40字 | 測試紅 |
| 扣錄音時間 | 測試紅 |
| 省時負值歸零 | 測試紅 |
| 背景非阻塞 | 逾時紅 |
| 寫入失敗原因 | 測試紅 |
| 成功不警告 | 測試紅 |
| Groq401原因 | 測試紅 |
| Groq非成功不寫 | 測試紅 |
| Groq儲存 | 測試紅 |
| Groq驗證金鑰 | 測試紅 |
| Groq修剪輸入 | 測試紅 |
| Groq請求時限 | 測試紅 |
| 保存繁中原文 | 測試紅 |
| 保留7天 | 測試紅 |
| 保留30天 | 測試紅 |
| 不保留過濾 | 測試紅 |
| 保留期限邊界 | 測試紅 |
| 本地午夜起點 | 測試紅 |
| 今天句數 | 測試紅 |
| 今天字數 | 測試紅 |
| 本週字數 | 測試紅 |
| 總次數 | 測試紅 |
| 總字數 | 測試紅 |
| 注入時鐘 | 測試紅 |
| 注入讀取 | 測試紅 |
| 統計時區 | 測試紅 |
| struct LocalRecord: | 編譯紅 |
| enum RecordRetention: | 編譯紅 |
| struct RecordPreferences { | 編譯紅 |
| struct LocalRecordStore { | 編譯紅 |
| struct RecordStatistics: | 編譯紅 |
| final class LocalRecordWriter { | 編譯紅 |
| func includes( | 編譯紅 |
| init(defaults: | 編譯紅 |
| init(container: | 編譯紅 |
| func append( | 編譯紅 |
| func recordFiles( | 編譯紅 |
| func read( | 編譯紅 |
| func list( | 編譯紅 |
| func statistics( | 編譯紅 |
| func removeExpired( | 編譯紅 |
| func delete( | 編譯紅 |
| func deleteAll( | 編譯紅 |
| func deleteFiles( | 編譯紅 |
| private func url( | 編譯紅 |
| init(now: | 編譯紅 |
| mutating func add( | 編譯紅 |
| func enqueue( | 編譯紅 |
| 記錄欄位 id: UUID | 編譯紅 |
| 記錄欄位 createdAt: Date | 編譯紅 |
| 記錄欄位 rawText: String | 編譯紅 |
| 記錄欄位 finalText: String? | 編譯紅 |
| 記錄欄位 wasEnhanced: Bool | 編譯紅 |
| 記錄欄位 recordMs: Int | 編譯紅 |
| 記錄欄位 transcribeMs: Int | 編譯紅 |
| 記錄欄位 enhanceMs: Int? | 編譯紅 |
| 儲存注入 directory: URL | 編譯紅 |
| 儲存注入 now: () -> Date | 編譯紅 |
| 儲存注入 readData: (URL) throws -> Data | 編譯紅 |
| 儲存注入 writeData: (Data, URL, Data.WritingOptions) throws -> Void | 編譯紅 |
| GroqKeyValidation 型別 | 編譯紅 |
| GroqKeyValidation.save | 編譯紅 |
| 整理結果 rawText | 編譯紅 |
| 整理結果 init | 編譯紅 |

### 驗證證據與未驗

- 主要 logs：`/private/tmp/sayit-fourth-{formal-xctest,xctest,release,experiment,vitest,tsc,web-audio,perf}.log`；測試 runner：`/private/tmp/sayit-fourth-{formal-test,test}.sh`。消融腳本與逐變體 logs：`/private/tmp/sayit-fourth-ablat*.py`、`/private/tmp/sayit-fourth-*-ablate.py`、`/private/tmp/sayit-fourth-{ablation,ablation-supplement,ablation-final,api-ablation,extra-ablation}/`。均未納入 repo。
- 未驗：實機截圖逐畫面比對、真實 App Group provisioning／跨程序容器與 UserDefaults 更新、真正 iCloud 鑰匙圈／真實 Groq 與整理服務、iPhone 收音＋OpenCC＋10,000 筆清理的峰值記憶體與 UIKit 按鍵延遲、裝置重啟保存、還原及 iCloud Backup 實際行為。沒使用時不保證準時清理；備份排除標記不是裝置限定保證。
- 代決：試講與完整取用頁要能自行恢復／增加切換鍵盤輸入框與返回金鑰入口／否則無法產生完整取用歷史或在無金鑰時繼續處理；要改可移除這兩個純 UI 入口。未新增產品設定或資料遷移。

### 第四刀實作閘與修復批（2026-12-01）
- 實作閘（活動模式：全新 context 的 Claude Opus 唯讀審）GO，HIGH 0／MED 5／LOW 3。處理：
  - **MED 1 引導沒有出口 → 使用者拍板加「略過」**：完整取用、麥克風兩步沒完成時顯示「先略過」；試一次沒成功時顯示「略過，之後再試」直接進主畫面。缺的項目由記錄頁提醒條列出。樣張 v2「說完才亮完成」改為「說完才亮完成，或略過」。
  - **MED 2 讀取錯誤跳視窗**：refresh 期間（含鍵盤出現時）的錯誤不再跳 alert——Mac 設定／詞庫／傳送同意讀取失敗寫 `syncError`，顯示在設定頁「從 Mac 帶入」與引導帶入頁；記錄讀取失敗寫 `recordsError`，顯示在記錄頁；金鑰驗證失敗只顯示在輸入框下方。alert 只留給刪除、撤回等使用者主動操作。
  - **MED 3 隱私標籤（待拍板，送審前）**：兩份 `PrivacyInfo.xcprivacy` 的收集資料類型目前為空，與本文件「隱私標籤草案」（音訊、其他使用者內容）不一致；送審準備時與 App Store Connect 標籤一起定案。
  - **MED 4 App Group 開通**：已由 Xcode 自動簽章開通；主 App、鍵盤與描述檔皆含 `group.tw.jackle.sayit`（2026-12-01 以 codesign 與 embedded.mobileprovision 確認）。
  - **MED 5 清理失敗擋列表**：無現實生產者，不修（審查同意）。
  - LOW 1 排除備份標記失敗 → 刪資料夾、下次重建重標（加測試，消融拿掉退路 2 項紅）；LOW 2 「不保留」時底部顯示「目前沒有保存」；LOW 3 關閉保存時清理失敗不提示「記錄沒存到」。
- 使用者實機回饋同批修正：歡迎頁標語改「說好話，打好字」（樣張同步）；設定子頁跑版（容器與卡片撐滿寬、底色鋪滿）；「一般」外觀改單列；移除實驗版同步探針（設定按鈕、鍵盤面板第 ④ 行、`SyncProbe.swift`），iCloud 鑰匙圈兩筆探針資料已刪除、Mac 探針 `.app` 已自 Launch Services 移除。
- 兩輪修復複審（全新 context）皆 GO。macOS XCTest 正式 129／實驗 140；iOS 正式（不簽章）與實驗（簽章）Release 建置成功，實驗版已安裝 iPhone。
- **待使用者驗收**：「帶入 Mac 的設定」端到端（使用者拍板：等 Mac 正式發版後再測，不跑測試版）；每個畫面實機目視；鍵盤說 3 句 → 記錄頁 3 筆、關閉保存不新增、重開機仍在。
- 使用者提問紀錄：沒有 Mac 的人可在引導第 4 步與設定「轉錄與整理」自行貼金鑰，但只能轉文字；AI 整理的服務／模型／指示只從 Mac 帶入（維持既有拍板，未改）。
