# 下一版計畫：手機自選模型、同步確認碼、開啟 App 鍵、ESC 可自訂（2026-12-19 第 7 版）

> 範圍拍板：2026-12-19 founder 五題（拍板頁 `~/Documents/claude-html/2026-12/sayit-next-version-plan-2026-12-19.html`）。
> 版本：電腦 0.23.0 → 0.24.0、iPhone 1.0.4 → 1.1.0、Android 1.0.0 → 1.1.0（版本號不同步，founder 12/19 確認）。三端同一批發。

> 第 2 版：收斂計劃閘 R1（NO-GO，7 HIGH／9 MED／2 LOW）。
> 第 3 版：收斂 R2（NO-GO，4 HIGH／7 MED／2 LOW）。**自我檢討**：第 2 版在卡 B、卡 D 都是「保留原結構、再疊一層機制」（hello 後停輪播、前端狀態同步到 Rust），每疊一層就多一組時序邊界。第 3 版改成從結構上消掉衝突：卡 B 兩種模式互斥、不再自動切換；卡 D 只在 Rust 自己知道的「麥克風錄音中」吞鍵。R3（NO-GO，3 HIGH／6 MED／2 LOW；卡 A、C 已 GO）的收斂見 §9。
> 第 5 版：R4（卡 A、B、C GO；卡 D 3 HIGH）。**卡 D 重推導**：四輪下來卡 D 的「錄音中吞鍵」每輪都帶出新的時序邊界（tap 模式、停用恢復、跨輪競爭），規格一直長、程式還沒動——是過度工程的指紋。founder 的原始需求是「取消鍵可以改」；吞鍵是「能攔就攔」的附帶條件。第 5 版卡 D 只做「取消鍵可自訂」，吞鍵移到 §10 延後（founder 12/19 同意）。
> 第 6 版：R5（卡 B GO；卡 D 1 HIGH：切回舊自訂觸發鍵可繞過互斥）→ 互斥改在「觸發鍵任何寫入路徑」檢查。
> 第 7 版：R6（1 HIGH：第 6 版移除了 ESC 不能當觸發鍵的規則，重設成 ESC 仍可能衝突）→ 保留 ESC 永久禁止當觸發主鍵。各條對應見 §7、§8。

## 0. 現況重點（2026-12-19 讀碼）

| 項目 | 現況 | 出處 |
|---|---|---|
| iPhone 整理服務／模型 | 只來自快照（iCloud 鑰匙圈或掃碼），設定頁唯讀顯示；Picker 只選「要存哪家金鑰」 | `ios/App/SettingsView.swift:58-122`、`ios/Shared/IosSnapshot.swift:28-40`、`SyncStore.swift:119-183` |
| iPhone 模型清單 | 只有白名單 `SyncPrompts.models`，無顯示名、無預設 | `ios/Shared/SyncSnapshot.swift:16-21` |
| Android 整理服務／模型 | 已能選，存 SharedPreferences；不看金鑰；同步匯入直接覆寫 | `SettingsScreens.kt:422-440`、`AppViewModel.kt:225-234`、`AppPreferences.kt:85-123,158-164` |
| Android 預設模型 | `defaultModelFor` 取清單第一個；Gemini 是 3.6-flash，電腦預設 3.5-flash-lite，不一致 | `core/text/ModelCatalog.kt:78-100` |
| 電腦模型正本 | `LLM_MODEL_LIST`（含 isDefault） | `src/lib/modelRegistry.ts:98-224,257,263` |
| Wi-Fi 同步端點 | accept 後不讀請求、無握手，直接寫「長度＋密文」；成功後入口不關，直到 120 秒或手動關 | `src-tauri/src/sync_lan.rs:133-178`、`sync_bundle.rs:179,200`、`SyncView.vue:160-166` |
| 協定版本 | 無獨立欄位；靠前綴 `SAYIT2H:`／`SAYIT2D:`＋AAD `SAYIT2`＋包內 `v:2`；兩支手機解析頭碼都忽略未知欄位 | `sync_bundle.rs:87-151`、`SyncHeader.kt:36-62`、`ios/Shared/SyncBundle.swift:42-61` |
| ESC 取消 | macOS tap 是 ListenOnly、Windows hook 一律 CallNextHookEx → **ESC 從不被吞，一定傳給前景程式**；前端唯一監聽 `handleEscapeAbort` | `hotkey_listener.rs:790-793,918-925,1251-1257`、`useVoiceFlowStore.ts:1061,2147` |
| ESC 保留 | ESC 不能設成觸發鍵（`esc_reserved`） | `hotkey_listener.rs:311-319,753-763`、`keycodeMap.ts:546` |
| iPhone 開 App | 鍵盤無 URL scheme（無 `CFBundleURLTypes`、無 `onOpenURL`）；brand 圖示無點擊動作；`extensionContext.open` 在鍵盤無效（1.0 實驗） | `KeyboardSurface.swift:348-433,612` |
| Android 開 App | IME 已有 `Intent(MainActivity)`＋`NEW_TASK|SINGLE_TOP` 現成寫法；brand 圖示無點擊 | `SayItInputMethodService.kt:171-176`、`SayItKeyboardView.kt:346-420` |

## 1. 卡 A：手機自選整理服務與模型（Q1=A、Q2=A）

**要解決**：只有手機的人不能選整理服務，iPhone 沒快照時甚至完全不整理（R1-A1：`IosSnapshot.swift:63-67` 回 nil → `SpeechRequest.swift:39-47`、`TextEnhancement.swift:143-150` 直接略過）；有電腦的人在手機選了也會被同步蓋掉。

**規則**
1. 手機設定頁可選「整理服務」（四家）＋該家的模型清單。
2. 沒有金鑰的服務灰色、副字「先設定金鑰」；點了跳到該家貼金鑰欄位（Q2=A）。目前生效的服務金鑰被刪掉時維持現行警告，不自動換服務。
3. 本機選擇（Q1=A）：獨立存一組可為空的「服務＋模型」。**讀取時本機選擇優先，否則用同步值，再否則用預設**。同步永遠照舊寫同步值，不跳過、不加旗標（R1-A3）。
4. 「跟電腦一致」：只在有本機選擇、且有實際有效的同步快照時顯示；按了清掉本機選擇。
5. 「有實際同步過」（Android）＝兩個同步欄位實際存在且配對有效，不看 getter 回傳的預設值；「跟電腦一致」只在本機選擇非空且有實際同步值時顯示（R3-A1）。
6. 升級舊版：Android 既有 `enhancement_provider/model` 一律視為同步值（無法分辨手選），本機選擇初始為空。代價：曾在 Android 手選、又同步過的人，升級後維持現值，下次同步才可能被蓋——封測期使用者少，接受。

**iPhone：生效設定單一入口（R1-A1、A2）**
- 新增一個解析函式，回傳完整生效設定（整理提示詞、語系、門檻、服務、模型）：
  - 有有效快照 → 快照值，再套本機選擇覆寫服務／模型。
  - 沒有快照（只有手機） → 內建預設整套（提示詞用已打包的 prompts.json 預設模式、語系照 App、門檻用快照現行預設），再套本機選擇；本機選擇也空時用預設模型（Groq `qwen/qwen3.8-27b`）。
  - 快照存在但讀取失敗 ≠ 沒有快照：讀取失敗維持現行行為（不整理、顯示錯誤），不回退成預設。
- 入口同時回傳「有沒有實際收到的同步快照」：「跟電腦一致」與掃碼回執看它；金鑰警告與整理同意看生效服務（R2-A2）。掃碼回執不把同步值寫成「目前服務」。
- 無快照時的繁簡轉換維持現行條件（「固定輸出繁體中文」關閉就保留原文），預設設定只決定提示詞語系，不觸發原文轉換（R2-A1）。
- 讀取失敗維持現行差異：掃碼檔損毀不建請求；iCloud 部分讀取錯誤允許只轉錄（`SpeechRequest.swift:44-48`）。
- 鍵盤、整理請求、整理同意（`AppModel.swift:52,72,152`）都改讀這個入口；請求在建立時固定設定的生命週期不變（`SpeechRequest.swift:39-47`）。
- 更新舊同意測試（`SyncStoreTests.swift:257-266`）：無快照時改為詢問預設的 Groq（R2-A4）。
- 本機選擇存 App Group UserDefaults（非機密），獨立於 `Local`（`Local` 在本機鑰匙圈、掃碼時才建立且每次重建，`SyncStore.swift:41-65,164-174`）。
- prompts.json 與模型清單要能在鍵盤 target 執行期讀到：加進 Keyboard target 資源（現在只在主 App，`ios/project.yml:22-23,67-73`）。

**模型清單（R1-A4）**：不另建 fixture。擴充既有 `scripts/generate-sync-ios.mjs` 產出的 `tests/fixtures/sync-ios/models.json`，加顯示名與 isDefault；iPhone 讀它、Android 單元測試比對 `ModelCatalog` 與它一致。修 `ModelCatalog` 內以第一筆當預設與失效模型回退兩處（`ModelCatalog.kt:87-99`），改用 isDefault；鍵盤經偏好設定讀模型，不另改（R2-A3）。同步更新 `tests/unit/model-registry.test.ts:13-18`、`ios/Tests/SyncSnapshotTests.swift:18-25` 的資料格式；模型資源加進主 App 與鍵盤兩個 target。

**Android 改動**：`AppPreferences` 加可空的本機選擇兩欄（同一次編輯一起寫入或清除）；getter 本機優先；`setEnhancementProvider`／選模型寫本機選擇；「跟電腦一致」清本機選擇。分段按鈕依金鑰狀態灰色。

**驗收**
- 只有手機（無快照）：先設 Groq 金鑰（轉錄必需）、再設 OpenAI → OpenAI 可選、Claude／Gemini 灰色 → 選 OpenAI 某模型 → 鍵盤整理實際走該模型；只設 Groq 不選時走預設 qwen。
- 有電腦：手機選 Gemini → 電腦改 Anthropic 後 iCloud 同步、掃碼同步各一次 → 手機仍 Gemini；按「跟電腦一致」→ 變 Anthropic。
- iPhone 測試：無快照整理請求、同意判斷；首次掃碼、重掃、切回 iCloud 三種情況本機選擇不遺失。
- Gemini：失效模型回退到 isDefault。
- iPhone：同步來的是「只轉錄」→ 本機選 Gemini → 按「跟電腦一致」→ 回到只轉錄，不被預設 Groq 蓋掉（R3-A2）。

## 2. 卡 B：單張碼 Wi-Fi 同步加 4 位數確認碼（12/19 已同意）

**要解決**：只拍到單張碼的人，在 120 秒內連上同一 Wi-Fi 就能拿到密文並解開。

**兩種模式互斥（R2-B1 的結構解）**

| | Wi-Fi 模式（預設） | 多張碼模式 |
|---|---|---|
| 進入方式 | 有區網位址時預設 | 使用者按「改用多張碼」，或電腦沒有區網位址 |
| 畫面 | 只顯示單張碼 `SAYIT3H:`，**永遠不輪播切片** | 照現行 v2：`SAYIT2H:`（不帶 lan）＋`SAYIT2D:` 切片輪播 |
| Wi-Fi 入口 | 開，需 PIN | **關**（切換時立即關閉並作廢 PIN） |
| 手機 | 掃到 `SAYIT3H:` 只走 Wi-Fi＋PIN，忽略任何切片 | 現行切片流程不變（舊手機也能用） |

- **切換模式＝換一輪**（R3-B3）：按「改用多張碼」走既有「結束本輪→建立新輪」流程，新輪是獨立的多張碼輪次；舊連線、舊頭碼依既有換輪邏輯作廢，手機清掉上一輪的 PIN 輸入與傳輸工作。「傳送中」時按鈕停用。
- **大詞庫例外**（R3-B2）：超過 60 片的資料照現行只能走 Wi-Fi、沒有「改用多張碼」按鈕；Wi-Fi 失敗時兩支手機提示「換到同一個 Wi-Fi 或在電腦重新產生」。
- 拿掉現行「10 秒後自動輪播」（`SyncView.vue:67-83`）。Wi-Fi 連不上時，手機顯示「連不上電腦，請在電腦按『改用多張碼』」。改用多張碼是使用者明確動作，畫面附警語「這幾張碼被拍到就等於金鑰外流」。
- 已在多張碼模式後再收到 hello：入口已關，連線被拒，不存在混合狀態。
- 移除兩端「電腦會自動改成多張碼」的提示文字（R2-B5）。

**Wi-Fi 模式的訊息格式（三端共用，R2-B3）**

所有訊息開頭為 `SAYIT3` 6 bytes，後接 1 byte 類型。sid 為頭碼中的 sid。

| 方向 | 類型 | 內容 | 說明 |
|---|---|---|---|
| 手機→電腦 | `H` | sid | 打招呼；電腦顯示 PIN |
| 電腦→手機 | `P` | u32 本輪剩餘毫秒 | 手機以此為輸入截止（R2-B4） |
| 手機→電腦 | `V` | sid ‖ HMAC-SHA256(K, PIN ‖ sid) 32 bytes | 驗證 |
| 電腦→手機 | `O` | u32 長度 ‖ 密文 | 成功 |
| 電腦→手機 | `X` | u8 剩餘次數 | PIN 錯，手機可再輸入 |
| 電腦→手機 | `C` | — | 本輪已關閉（第 3 次錯誤、已成功、已過期、sid 不符），手機顯示「請在電腦重新產生」 |

每條連線只做一問一答就關，沿用現行逾時（手機連線 1.5 秒、讀寫 5 秒、iPhone 區網權限等待例外照舊）；人工輸入發生在兩條連線之間。
手機在 PIN 輸入期間不會知道電腦切了模式（兩條連線都已斷開）：手機掃到新頭碼時清掉舊輸入；沒掃到就由送出 `V` 時收到 `C`／被拒，或截止時間到來收尾（R4-B3）。
入口已關後，新連線可能被拒、EOF 或逾時而收不到 `C`（R3-B4）：手機把這三種情況一律當成「本輪已關閉」，顯示重新產生。只有仍能回覆的連線保證收到 `C`。第 3 次錯誤回 `C`（不回 `X(0)`）。

**本輪狀態（R2-B2）**

```
等待 → 已顯示PIN → 傳送中 → 已完成
                 ↘ 已關閉（錯 3 次 / 過期 / 使用者關閉 / 傳送失敗）
```
- 驗證在鎖內完成：已關閉或已在傳送中 → 回 `C`；PIN 對 → 狀態改「傳送中」（取得唯一傳送資格）；PIN 錯 → 計數 +1，滿 3 次改「已關閉」。
- 寫入密文在鎖外。**電腦端的成功＝本機寫完**（TCP 寫完不保證手機收齊，不加回執，R3-B1）：寫完 → 「已完成」、emit `sync:sent`、電腦顯示「已送出」、關入口。寫入失敗、逾時、到期或取消 → 「已關閉」、電腦顯示「傳送失敗，請重新產生」。手機沒收齊或匯入失敗 → 手機提示「請在電腦重新產生」。**沒有同輪重試**。
- 重新產生＝新 sid、新 PIN、新狀態；舊連線帶舊 sid 一律回 `C`。
- 手機在 PIN 輸入期間收到截止（`P` 的剩餘時間到）→ 取消輸入，顯示重新產生。

**相容（R2-B5、R1-B5、R1-B6）**
- 電腦同步頁在顯示碼之前寫「手機請先更新到 iPhone 1.1／Android 1.1」。舊手機掃 `SAYIT3H:` 行為不保證；按「改用多張碼」則舊手機可用。
- 新手機保留 v2 解析與 v2 測試向量；掃到 `SAYIT2H:` 帶 lan（舊電腦）照舊流程並標「此電腦版本未使用確認碼」；`SAYIT3H:` 任何失敗都不改走舊協定。手機記住本輪協定版本。
- 保留 iPhone 區網權限等待的回歸測試（`SyncReceiverTests.swift:225-242` 只改 v3 部分）；改寫 `tests/component/SyncView.test.ts:374-392`（入口保留→成功即關）。
- 新增跨端向量：完整訊息位元組（H/P/V/O/X/C）與 HMAC。

**安全性聲明**：本卡只主張「單看 Wi-Fi 模式的 QR 拿不到資料；要線上試 PIN，每輪最多 3 次」，不另作密碼學保證。3 次鎖住造成當輪不可用（他人亂試即可觸發），接受，按一下重新產生即可。

**驗收**：正確 PIN 成功、電腦顯示已送出、入口關閉；第 3 次錯誤回 `C`；4 條並行錯誤只計 3 次；並行正確只送一次；寫入失敗／逾時、過期、傳送中關頁 → 「已關閉」且電腦提示重新產生；PIN 對後手機斷線 → 手機提示重新產生（電腦可能顯示已送出，可接受）；入口關後連線被拒／EOF／逾時 → 手機提示重新產生；等待 PIN 時切多張碼 → 手機清掉輸入、舊事件晚到不影響新輪；大詞庫 Wi-Fi 失敗提示換網路；建立後第 115 秒才掃 → 手機只剩 5 秒且到時取消；按「改用多張碼」後 hello 被拒、舊手機可用多張碼同步；舊電腦碼新手機可同步並標示；跨端向量三端一致。

## 3. 卡 C：鍵盤「開啟 App」鍵（Q3=B，兩邊都做）

> Apple 審查規範 4.4.1 原文寫鍵盤「must not: Launch other apps besides Settings」，未提到自家主 App（12/19 子代理讀原文）。founder 12/19 知情後確認兩端都做；被退件就拿掉 iPhone 按鈕重送。論壇回報 iOS 26 需開「允許完整取用」才打得開（未實測，小實驗要分開／關各測一次）。

**位置**：現有 brand 圖示（左上 SayIt 標誌，兩端都沒點擊動作）變成按鈕，點了開主 App 首頁。

**Android（R1-C2）**：brand 圖示加 click → `Intent(MainActivity)` 帶新 action `ACTION_HOME`＋`NEW_TASK|SINGLE_TOP`；`MainActivity.onNewIntent`（`MainActivity.kt:68-89`）處理 `ACTION_HOME` 時導航回首頁；未完成 onboarding 時維持 onboarding。驗收：冷啟動、停在設定頁、停在記錄詳情、onboarding 中。

**iPhone**
1. App 加 URL scheme `sayit`、`onOpenURL` 只接受完整 `sayit://open`：回到根頁與預設分頁（清掉導覽堆疊），不做任何資料操作；onboarding 未完成時照舊顯示 onboarding。驗收：冷啟動、停在設定頁、詳情頁、詞庫頁、onboarding 中（R2-C1）。
2. brand 圖示點擊走既有按鍵回呼 `Action`；由正式鍵盤控制器（`KeyboardViewController`）沿 responder chain 找 `UIApplication`，用 `open(_:options:completionHandler:)` 開 `sayit://open`。主 App 內的鍵盤預覽維持無動作；實驗版長按保留（R2-C2）。
3. 動工前小實驗：實機確認會跳轉。技術可行性與送審可行性分開記錄。
4. 送審備註如實寫「開啟 SayIt 主 App 首頁」。被退件就拿掉 iPhone 按鈕重送——這是發版條件之一，iPhone 1.1 不因此卡住其他功能。

**實作後補充（2026-12-19）**
- founder 實機回饋「使用者可能不知道點 logo 可以跳到 App」→ 語音頁待機與插入完成時，logo 攤開成「logo＋開啟 App」有底色的按鈕，錄音、轉文字與錯誤時縮回 logo。iPhone 頂列有提示或待重送時沿用原行為，整顆讓位。
- 代決：Android 同步正在驗證寫入時按「開啟 App」，留在同步頁／讓使用者看得到寫入結果、也不會在寫入中手動覆寫金鑰／要改就讓 MainActivity 保留首頁請求，寫完再執行。其他同步階段回首頁會一併關掉同步。
- 代決：設定頁有未儲存內容（整理指示草稿、驗證中的金鑰）時按「開啟 App」會回首頁並丟掉，跟按「返回」相同／沿用既有行為、不為此加草稿保存／要改就把草稿與驗證移到 App 層保存。

## 4. 卡 D：取消錄音的鍵可自訂（Q4=A，第 5 版縮小）

**要解決**：在 Claude Code 裡按 ESC 取消錄音，ESC 同時中斷 Claude Code。讓使用者把取消鍵改成前景程式不在意的鍵（例如 F13、右 Option＋.），就不會再互相干擾。預設仍是 ESC，不改變現有使用者的行為。

**做法（不動 tap 模式、不升 core-graphics、不吞鍵）**
1. 設定頁加「取消錄音鍵」：沿用熱鍵錄製元件，預設 ESC。允許的鍵型：一個非修飾主鍵，可加修飾鍵；不接受純修飾鍵和弦。與觸發鍵雙向互斥（主鍵相同也算衝突）。
2. **互斥在每一條寫入路徑都檢查**（R5）：錄製取消鍵、錄製觸發鍵、切換觸發鍵預設／恢復先前的自訂鍵（`SettingsView.vue:348-353`、`useSettingsStore.ts:616-624`）、啟動時載入設定。觸發鍵因任何路徑與取消鍵衝突時，取消鍵重設為 ESC 並提示一次（觸發鍵本來就不能是 ESC，所以重設後必定不衝突）。
3. **ESC 永遠不能當觸發主鍵（保留現行規則，R6）**；現有 ESC 拒絕點（Rust `hotkey_listener.rs:311-322,753-763,1078-1087`、`useDomHotkeyRecorder.ts:66-68`、`SettingsView.vue:315-325`、`OnboardingDialog.vue:90-91`）照留，另外**加上**「不能與自訂取消鍵衝突」；`keycodeMap.ts:546-554` 的提示文字補上取消鍵衝突的說明。
4. 後端兩平台在 KeyDown 比對設定的取消鍵（含修飾鍵）後 emit `escape:pressed`（事件名不變，前端取消邏輯不動）。比對規則：取消鍵是單鍵時忽略額外按著的修飾鍵（與現況 ESC 相同，按住 Fn／右 Alt 時按 ESC 仍取消）；是組合鍵時修飾鍵要精確相符；`double_tap.clear()` 跟著移到取消鍵分支。設定透過既有設定同步路徑傳給 Rust（與觸發鍵同一條）。
5. 設定頁說明一句：「在終端機或 Claude Code 裡使用時，建議改成 F13 這類不常用的鍵，避免 ESC 同時中斷前景程式。」

**驗收**：預設 ESC 行為與現況完全相同；改成 F13 後 F13 取消錄音、ESC 不再取消；組合鍵取消鍵只有修飾鍵相符才觸發；取消鍵與觸發鍵互斥（兩邊錄製都擋）；重開 App 設定保留；先設 F13 為觸發鍵→切回預設→F13 設為取消鍵→切回自訂 F13，取消鍵自動重設為 ESC 並提示，錄音可正常開始；按住 Fn／右 Alt 時按 ESC 仍取消；Windows CI 綠。

**實作後補充（2026-12-19，卡 A、D 已實作並合併）**
- 代決（卡 A）：Android 從鍵盤帶 401 進設定時，失效的 Groq 不能選；離開再從一般設定進來則恢復可選／選了只會走既有的失敗提示，不為此多存一個狀態／要改就把拒絕狀態跟金鑰一起保存。
- 代決（卡 D）：Windows 錄音中按「錄製」後、後端回應前的瞬間按鍵仍可能被收下／只有一次程序間呼叫的時間，人手幾乎做不到／要改就讓前端等後端同意才收按鍵。
- 既有問題、本版不修：取消後持續按住修飾鍵，下一次的組合觸發鍵要放開重按。

## 5. 發版與順序

1. 卡 C 的 iPhone 小實驗（需 founder 實機看一次）。
2. 卡 A、卡 D 並行（不同檔案）；卡 B 最後（三端協定，合流風險最高）。
3. 每卡：實作 → 雙向追溯自檢 → codex 實作閘 → 測試全綠 → commit。
4. 三端一起驗收後：電腦 `release.sh 0.24.0`、iPhone 1.1.0 送審、Android 1.1.0 推封測軌。
5. 承諾表：#105 的 Android 上架通知不受影響；#99（轉錄服務可切換）與卡 A 無關（卡 A 是整理服務），不回串。

## 6. 待決

| 題 | 狀態 |
|---|---|
| 三端版本號不同步 | ✅ 不同步（founder 12/19） |
| 卡 C iPhone：規範 4.4.1 明文禁止後仍做 B？ | ✅ 做，先實機小實驗（founder 12/19） |
| 卡 D 錄音中吞鍵（兩平台） | 延後，見 §10 |
| 卡 A iPhone 本機選擇存放 | App Group UserDefaults（R1-A2） |
| 卡 B 拿掉 10 秒自動輪播、改手動切多張碼 | ✅ 同意（founder 12/19） |
| 卡 D 縮成只做取消鍵可自訂 | ✅ 同意（founder 12/19） |

計劃閘：R7 整體 GO（2026-12-19）。

## 7. 計劃閘 R1 收斂對照

| finding | 處理 |
|---|---|
| A1 HIGH 無快照不整理 | §1 生效設定單一入口＋內建預設 |
| A2 MED 存放位置 | App Group UserDefaults、獨立於 Local |
| A3 MED 旗標可刪 | 改「本機優先、同步照寫」，刪旗標與第三份值 |
| A4 MED 第二份 fixture | 擴充既有 sync-ios/models.json |
| A5 LOW 驗收前置／預設 | 驗收先設 Groq；修兩處第一筆當預設 |
| B1 HIGH 輪播搶先 | 收到 hello 停自動輪播 |
| B2 HIGH 並行語意 | session 狀態集中加鎖 |
| B3 HIGH 人工輸入逾時 | 兩段連線，輸入不佔連線 |
| B4 MED 關入口破壞重試 | 失敗改提示重新產生、改寫兩條舊測試 |
| B5 MED 舊手機提示 | 顯示碼前就提示更新；新手機分流全改 |
| B6 MED 安全條件 | 不自動降級、舊格式標示、3 次鎖住接受 |
| C1 HIGH 規範 4.4.1 | 回報 founder 重新確認 |
| C2 MED Android 回首頁 | ACTION_HOME＋onNewIntent |
| C3 LOW URL scheme | 只接受 sayit://open、不做資料操作 |
| D1 HIGH 0.24 不能吞 | 升 core-graphics 0.25、可攔截 tap |
| D2 HIGH 可取消狀態 | 前端 computed → invoke → Rust atomic |
| D3 MED tap 恢復 | 沿用健康檢查、補測試 |
| D4 MED ESC 規則散落＋按鍵週期 | 全部改互斥；吞整個按鍵週期 |

## 8. 計劃閘 R2 收斂對照

| finding | 處理 |
|---|---|
| B1 HIGH 輪播搶先（含 10 秒交界、計時器重開） | 兩模式互斥、拿掉自動輪播 |
| B2 HIGH 驗證成功≠傳送成功 | 狀態機：傳送資格鎖內取得、寫入鎖外、失敗即關、無同輪重試 |
| D1 HIGH 前端→Rust 時間差 | 範圍收斂成 Rust 自有的麥克風錄音狀態 |
| D2 HIGH tap 停用丟放開事件 | 逾時停用就地重新啟用；權限關閉時安全停止錄音 |
| A1 MED 繁簡轉換 | 預設只定提示詞語系，不觸發原文轉換 |
| A2 MED 生效 vs 實際快照 | 入口回傳實際快照旗標；回執用語 |
| A3 MED IME 預設可刪 | 刪 |
| A4 LOW 同意測試 | 改為詢問 Groq |
| B3 MED 訊息格式 | 訂六種訊息 |
| B4 MED 期限起點 | 電腦在 `P` 回剩餘毫秒 |
| B5 MED 重試契約／提示 | 保留權限測試、刪自動輪播提示 |
| C1 MED iPhone 熱啟動 | 回根頁、五種情境驗收 |
| C2 LOW 預覽隔離 | 控制器負責開啟，預覽無動作 |
| D3 MED 鍵型與按鍵週期 | 限主鍵＋修飾鍵；按下時決定、週期沿用 |

## 9. 計劃閘 R3 收斂對照

| finding | 處理 |
|---|---|
| B1 HIGH 斷線驗收超出 TCP | 電腦成功＝本機寫完；手機未收齊自行提示重新產生 |
| D1 HIGH 啟動回覆前取消被忽略 | 前端啟動中記「待取消」，回覆後執行 |
| D2 HIGH tap 停用丟放開 | 任何停用都安全停止並送出錄音 |
| A1 MED Android 實際同步判準 | 兩欄位實際存在且配對有效 |
| A2 LOW 只轉錄快照 | 補驗收 |
| B2 MED 大詞庫無多張碼 | 保留只走 Wi-Fi，改提示換網路 |
| B3 MED 換輪邊界 | 切模式＝結束本輪建新輪；傳送中停用按鈕 |
| B4 MED 已關入口收不到 C | 拒絕／EOF／逾時視同已關閉；第 3 次錯回 C |
| C1 LOW URL scheme 同名 | 保留完整比對、實機確認開到 SayIt |
| D3 MED 無全域錄音狀態 | 新增輪次編號 atomic、CAS 清除、列明五個時機 |
| D4 MED 按鍵週期與鎖 | 週期記錄由 hook 自管；設定下次按下生效 |

## 10. 延後：錄音中吞掉取消鍵（第 4 版卡 D 原設計）

狀態：founder 12/19 同意延後。延後原因：要吞鍵得把 macOS tap 改成可攔截模式並升 core-graphics 0.25，R2–R4 每輪都找到新的時序問題；R4 尚餘三條 HIGH：
- 取消後立刻重錄，舊停止指令可能拿走新一輪的錄音物件（`useVoiceFlowStore.ts:1081-1086,1116-1121`、`audio_recorder.rs:261-275,323-345`）——**這條是現有程式就有的競爭**，與吞鍵無關，另列觀察。
- Hold 啟動期間 tap 停用會漏掉放開（`hotkey_listener.rs:487-507`）——現有程式同樣存在。
- 主視窗隱藏時健康檢查可能不重建監聽（`usePermissionStatusStore.ts:70-84`、`permission_health.rs:370-374`）——現有程式同樣存在。
第 4 版設計要點（重啟時的起點）：只在 Rust 自有的「錄音中輪次編號」atomic 非 0 時吞鍵（stream.play 成功時設、所有停止路徑 CAS 清）；前端啟動中收到取消先記「待取消」；tap 任何原因停用都安全停止並送出錄音；按鍵週期由 hook 自管；macOS 升 core-graphics 0.25、觸發鍵 tap 改可攔截、用 `CallbackResult::Drop`，`.mach_port` 改 `mach_port()`。要重啟時先解上面三條。
