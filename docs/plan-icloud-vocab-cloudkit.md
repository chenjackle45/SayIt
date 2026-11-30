# 詞庫進 CloudKit 私人庫（iCloud 同步階段 3）細部計畫

> 建立：2026-11-30。上層計畫：`docs/plan-mac-icloud-sync.md` 階段 3。使用者 2026-11-30 同意容器名稱 `iCloud.tw.jackle.sayit`（先寫本計畫、過計劃閘、給使用者看過才在開發環境建立；**正式結構部署另問**）。
> R1 計劃閘（codex gpt-6.1-sol，唯讀）：NO-GO，HIGH 3（身分正規化折疊、首次聯集復活已刪詞、先到者優先蓋掉使用者編輯）。本版（R2）依此改寫身分、刪除與編輯規則。

## 要解決什麼
同一個 Apple 帳號的 Mac（之後加 iOS）看到同一份詞庫：新增、刪除、改詞、改字配對、AI 學到的詞都會出現在另一台。歷史記錄、錄音、用量統計**不同步**；Windows 不同步。

## 分兩張卡
| 卡 | 內容 | 碰使用者資料 |
|---|---|---|
| **3a 開發環境探針**（本次申請放行） | 驗 Developer ID 簽章的 App 能存取 `iCloud.tw.jackle.sayit` 私人庫 | 否 |
| **3b 同步協定＋實作**（本計畫下半部，實作前再過一次計劃閘） | 詞庫雙向同步 | 是 |

R1 審查確認：只放行 3a 時，上述三條 HIGH 都不會被觸發。

## 3a 開發環境探針
- 使用者在 portal：App ID `tw.jackle.sayit` 勾 iCloud 的 CloudKit、建立容器 `iCloud.tw.jackle.sayit` 並指派 → 重新產生 Developer ID profile（我帶步驟）。
- 獨立 Foundation 探針（不是 SayIt 本體，同 KVS 探針做法：暫存資料夾、絕對路徑執行、跑完刪除、前後比對 Launch Services），entitlements：`application-identifier`、`team-identifier`、`com.apple.developer.icloud-services = [CloudKit]`、`com.apple.developer.icloud-container-identifiers = [iCloud.tw.jackle.sayit]`、`com.apple.developer.icloud-container-environment = Development`。
- 步驟：`accountStatus` → 私人庫存一筆 `ProbeRecord`（等伺服器回應成功）→ 用 recordID 重新 fetch、比對 nonce → 刪除並等伺服器確認。三個遠端操作都成功＝通過；任一失敗＝詞庫停在本機，回報。
- 不做對照組（遠端操作結果本身就是證據；R1 MED 4）。
- `ProbeRecord` 型別只存在開發環境；3c 部署正式結構前，在 CloudKit Console 刪除這個型別並檢查部署差異，不帶進正式環境（R1 MED 3）。

## 3b 同步協定（草案，實作前再過閘）

### 身分
- **詞的 recordName ＝ `term-` ＋ SHA-256(詞文的 UTF-8 位元組) 完整十六進位**。不做 NFC、大小寫、空白正規化，和本機 `UNIQUE(term)`（逐字比對）完全一致：本機能並存的兩個詞，在雲端也是兩筆（修 R1 HIGH 1）。
- 配對的 recordName ＝ `repl-` ＋ SHA-256(詞的 recordName ＋ `\n` ＋ misheard 原字串) 完整十六進位，同樣不正規化。
- 兩台各自新增同一個詞（逐字相同）→ 同一個 recordName，自然合併。

### R3 核心：一條判定函式，三條路共用
首次同步、增量下載、上傳衝突重試，全部呼叫同一個 `resolve(local, remote)`，先判定結果，再動本機或雲端（修 R2 HIGH 1）。本機刪除也只能經這個結果發生，不再有「下載到 deletedAt 就直接刪」的捷徑。

### 刪除：墓碑＋只有明確新增能解除（修 R2 HIGH 2，採 R2 簡化建議）
- 詞與配對都不從雲端真正刪除，改寫 `deletedAt`。本機刪除時寫進待上傳佇列（離線也保留）。
- **刪除勝過一般編輯，不比時間**：雲端有墓碑時，本機的確認、改來源、計數變動一律不復活它。這條規則不看時鐘，時鐘偏差無從作用。
- **只有「明確新增」能解除墓碑**：使用者在新增詞的動作裡打入這個詞（包含刪掉後又加回來、或離線時新增同字），本機標記 `pendingAdd`；`resolve` 遇到「雲端墓碑＋本機 pendingAdd」→ 清掉墓碑、以本機資料重建。這是使用者明說要這個詞，接受它蓋過另一台的刪除。
- 首次同步：先下載整個 zone，再對每一筆跑 `resolve`：
  | 雲端 | 本機 | 結果 |
  |---|---|---|
  | 有、未刪 | 有 | 合併（下表） |
  | 有、已刪 | 有、無 pendingAdd | 刪本機 |
  | 有、已刪 | 有、pendingAdd | 解除墓碑、上傳本機 |
  | 無 | 有 | 上傳 |
  | 有、未刪 | 無 | 下載 |
- 不用 Reference 的 `deleteSelf`；配對以 `termRecordName` 指向詞，詞成墓碑時配對一起成墓碑。

### 合併規則（雙方都未刪）
| 欄位 | 規則 |
|---|---|
| source、isReviewed、配對 status、term 大小寫 | `editedAt` 較晚者為準；相同時比 `editedBy`（每台裝置首次同步時產生的隨機 ID）字典序較大者為準——結果與上傳順序無關（修 R2 MED 2） |
| correctionCount、hitCount、weight | 取較大值。**這是近似值：兩台離線各自累加時會少算，少算量沒有上限**（修 R2 MED 3 措辭）。這三個數字只影響詞庫排序，少算的代價是排序慢一點跟上，不會刪資料 |
| lastCorrectedAt | 取較晚 |
- 寫入用條件寫入（伺服器紀錄沒變才寫）；衝突時取回伺服器版、跑 `resolve`、重寫。
- `editedAt` 只作合併時的先後參考；刪除不看它，所以時鐘偏差最壞只讓「兩台都沒刪」時的欄位編輯選錯一邊，不會刪錯或復活。

### 本機需要的欄位與佇列（修 R2 MED 1）
- `vocabulary` 加 `edited_at TEXT`、`edited_by TEXT`、`pending_add INTEGER`；`vocabulary_replacements` 加 `edited_at`、`edited_by`。新 migration 追加，不改舊 migration。
- **既有資料列 `edited_at` 留空（NULL），不用首次同步當下時間補值**；NULL 在比較時視為最早。
- 新表 `vocabulary_sync_outbox`（recordName、動作 upsert／tombstone、建立時間）：本機每個使用者操作在同一個 SQLite 交易裡同時改資料與寫佇列。套用雲端變更時不寫佇列（避免回傳）。
- 使用者操作清單（會寫 `edited_at` 的）：新增詞、改詞、確認、改來源、刪詞、配對套用／忽略。改字學習自動累加計數**不算**使用者編輯，不寫 `edited_at`。

### Zone 與 change token（修 R2 MED 4）
- 自訂 zone `Vocabulary`（私人庫）；第一次同步時建立（已存在則略過）。
- 增量用 `CKFetchRecordZoneChangesOperation`：每一批結果在同一個 SQLite 交易裡跑 `resolve` 並寫入，**交易成功後**才存該批的 change token。中途失敗下次從上一個已存 token 重抓，`resolve` 冪等，重套沒有副作用。
- token 過期（`changeTokenExpired`）→ 清 token、整個 zone 重抓，照首次同步規則跑。
- 帳號切換（`CKAccountChanged` 或 `userRecordID` 改變）→ 停止同步、清 token 與 `edited_by` 以外的同步狀態；本機詞庫保留，不上傳到新帳號，等使用者在設定裡重新開同步（之後照首次同步規則）。

### 改詞（rename，修 R2 MED 5）
- 改詞在本機一個交易裡：舊詞標墓碑進佇列、新詞（新 recordName，`pendingAdd`）進佇列、配對改指新詞（舊配對墓碑＋新配對）。
- 上傳時這組變更用同一個 `CKModifyRecordsOperation` 且 `isAtomic = true`（自訂 zone 支援），不會出現「只收到刪除、沒收到新詞」的中間狀態。
- 兩台離線各自把同一個詞改成不同新詞：舊詞成墓碑，兩個新詞都保留（使用者會看到兩個詞，可再手動刪一個）。接受這個結果，不做跨裝置改名對應。

### 欄位與型別（3c 部署後不可改）
**VocabularyTerm**：`term` String、`source` String、`weight` Int64、`isReviewed` Int64（0／1）、`correctionCount` Int64、`lastCorrectedAt` Date（可空）、`createdAt` Date、`editedAt` Date（可空）、`editedBy` String（可空）、`deletedAt` Date（可空）。
**VocabularyReplacement**：`termRecordName` String、`misheard` String、`status` String、`hitCount` Int64、`editedAt` Date（可空）、`editedBy` String（可空）、`deletedAt` Date（可空）。
- 本機 SQLite 時間字串一律以 UTC 轉 Date；布林固定寫 0／1。

### 結構開發環境（依 3a 結果）
Mac 的 Developer ID profile 只有 Production。結構先在 **iOS App 的 Development 簽章**（Xcode 自動簽）建出來、在 CloudKit Console 開發環境檢查，確定後才部署正式環境（3c，先問使用者）。Mac 端整合測試要等正式結構部署後。

### 首次同步保護
首次同步前用 `VACUUM INTO` 備份 app.db 到同目錄 `app.db.before-icloud-<日期>`，失敗可整檔還原。

### 3b 必備測試（`tests/unit/icloud-vocabulary-sync.test.ts`，純 `resolve` 與 SQLite 交易，不連 CloudKit）
R1：NFC 兩列不折疊、首次同步不復活 A 刪的詞、離線改大小寫不被蓋回。R2：增量下載舊墓碑遇本機較新確認→仍刪（刪除勝過編輯）、時鐘快兩秒的舊編輯不解除墓碑、pendingAdd 解除墓碑、同 `editedAt` 兩種上傳順序收斂、兩台各 +20 取大值的結果符合「近似」說明、批次中途失敗重抓冪等、改詞原子上傳失敗時兩端都不見中間態（以假的 modify 介面模擬）。

## 3c、3d
- 3c 正式結構部署：CloudKit Console「Deploy Schema Changes」——**永久，先問使用者**；部署前刪掉 `ProbeRecord` 型別。
- 3d 跨裝置驗收：Mac ↔ iOS 新增、刪除、改詞、配對、離線修改後合併，含上面三條 HIGH 的重現案例（`tests/unit/icloud-vocabulary-sync.test.ts`：NFC 兩列不折疊、首次同步不復活、離線改大小寫不被蓋回）。

## 不做
- 不同步歷史、錄音、用量、設定（設定走 KVS）。
- 不做共享庫、不做多人協作。
- 不在 Windows 做任何同步。

## 需使用者動手
- 3a 前：portal 開 CloudKit、建立並指派容器、重新產生 profile。
- 3c：同意正式結構部署。

## 計劃閘
- R1（2026-11-30）：NO-GO，HIGH 3／MED 4／LOW 0。本版逐條回應如上。
- R3（2026-11-30）：本版依 R2 改寫 3b（單一 resolve、刪除勝過編輯只認明確新增、本機欄位與佇列、決勝、zone／token、原子改詞）。重審 **NO-GO**，HIGH 1／MED 5。三輪只長文字、沒有程式碼，觸發過度工程重推導，3b 改走三方定案（自我檢討版＋獨立版＋仲裁版），不再出 R4。
- R2（2026-11-30）：**3a GO**；3b 仍 HIGH 2（增量下載的刪除繞過合併規則、裝置時鐘偏差讓首次同步以舊編輯清掉墓碑）、MED 5（本機缺 editedAt／待上傳刪除的 migration、同時間戳無決勝、MAX 少算無上限需改措辭、change token／zone 協定未寫、rename 多筆寫入中斷語意）。3b 修訂後重審，實作前不動工。R2 簡化建議：拿掉「一般編輯即視為重新新增」，只有明確重新新增才解除墓碑。

## 3a 探針結果（2026-11-30 03:0x，使用者 Mac）
- portal：建立容器 `iCloud.tw.jackle.sayit`；App ID `tw.jackle.sayit` 的 iCloud 改「Include CloudKit support」並指派容器；Developer ID profile 重新產生（授權 icloud-services `*`、container `iCloud.tw.jackle.sayit`、**environment 只有 `Production`**、原 KVS／鑰匙圈不變），已換進 `~/.tauri/` 與 `src-tauri/profiles/`。
- **偏離計畫**：Developer ID profile 不能用 Development 環境，探針改成不需結構的操作——`accountStatus` → `userRecordID` → 私人庫建暫時 zone → 讀回 → 刪除；不建 `ProbeRecord`，正式環境沒有留下任何型別。
- 第 1、2 次（建容器後 0、5 分鐘）：`accountStatus=1`、`userRecordID` 成功，建 zone 失敗 `Permission Failure (10/2007) Invalid bundle ID for container`。在 CloudKit Console 開過一次容器後第 3 次：**全部成功**（zoneSaved／zoneFetchedBack／zoneDeleted＝true）。
- 結論：**Developer ID 簽章＋內嵌 profile 的 App 可存取 `iCloud.tw.jackle.sayit` 私人庫（正式環境）**。教訓：新容器要先在 CloudKit Console 開一次。
- 影響 3b：Mac 版只能用正式環境，3b 開發測試需先部署結構（永久）或改用 iOS／Xcode 的 Development 簽章做結構開發——3b 計畫要寫明，部署前先問使用者。
- Launch Services：這次探針**被註冊**（KVS 探針沒有）；刪除 `.app` 後以 `lsregister -u` 移除，前後比對已回到實驗前（`/Applications/SayIt.app`＋11/29 debug 建置）。

## 三方定案（2026-11-30）：3b 重推導
- 第 1 步（原作者自我檢討）：硬刪除、不做墓碑與 pendingAdd、計數不同步、首次同步取聯集、引擎放原生層。
- 第 2 步（codex 獨立版，未看第 1 版與原規格）：逐筆同步、統計取大、刪除優先、無自訂墓碑、CKSyncEngine＋原生端自持連線；「全不做」可接受為 MVP 但持續重工。
- 第 3 步（Fable 仲裁）：**「現在做雙向同步」本身過度**。三輪 NO-GO 的機制都在服務「第二個寫入者」，iPhone 寫入者查證為零、第二台 Mac 無資料。唯一有生產者的需求：iPhone 辨識時帶上 Mac 的專有名詞。
**仲裁建議（待使用者拍板）**：Mac 單向發布、iPhone 唯讀——Mac 原生端把已組好的 Whisper 提示字串（≤896 bytes／50 詞）在變動時寫進一個 iCloud KVS 鍵；iPhone 主 App 讀到後放到鍵盤讀得到的本機位置。不建 CloudKit 型別、不部署永久結構、不同步配對與計數。退路：要多 Mac 或 iPhone 加詞，改「硬刪除＋增量、無墓碑」，不回本規格。
先跑實驗：SayIt 本體加 KVS 後寫讀一鍵；Mac 寫、iPhone 讀；鍵盤讀到主 App 放的名單；鍵盤能否自己讀 KVS；10 句專有名詞錄音帶不帶提示的差別。
**使用者拍板（2026-11-30）**：① 縮成單向（Mac 寫、iPhone 讀；不建 CloudKit 型別、不部署永久結構）。② iPhone 第一版要帶詞庫，同意 Mac 與 iOS 各加 iCloud 鍵值儲存 entitlement，排在 Groq 接線實機驗證之後。本檔 3b／3c／3d 原雙向設計作廢，保留供參考；3a 探針結果仍有效（備退路用）。
