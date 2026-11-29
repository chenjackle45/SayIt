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

### 刪除：軟刪除＋刪除記號
- 詞與配對都不從雲端真正刪除，改寫 `deletedAt`（使用者操作時間）。本機刪除時同時記一筆「待上傳刪除」，離線也保留。
- 下載到 `deletedAt` 有值的紀錄 → 本機刪除該詞（與其配對）；**不會**把本機那筆再傳上去。
- 首次同步：先下載整個 zone（含已刪記號），再比對：
  | 雲端 | 本機 | 動作 |
  |---|---|---|
  | 有、未刪 | 有 | 依合併規則合併 |
  | 有、已刪 | 有 | 本機「最後編輯時間」晚於 `deletedAt` → 視為重新新增（清掉 `deletedAt`）；否則刪本機 |
  | 無 | 有 | 上傳（真的是新詞） |
  | 有 | 無 | 下載（已刪的不下載） |
  這樣 A 刪掉的詞，B 首次同步時會看到刪除記號而跟著刪，不會復活（修 R1 HIGH 2）。
- 不用 Reference 的 `deleteSelf`（軟刪除不會觸發它）；配對以欄位 `termRecordName` 指向詞，詞被標刪時配對一起標刪、介面不顯示。

### 編輯與合併
每筆紀錄帶兩個由使用者裝置寫入的時間：`editedAt`（使用者明確編輯：改詞文、改來源、確認、改配對狀態）與 `deletedAt`。不用 CloudKit 的 `modificationDate` 判斷先後（那是伺服器收到的時間，離線較早的操作晚上傳會被誤判；R1 MED 2）。

| 欄位 | 規則 |
|---|---|
| source、isReviewed、配對 status | `editedAt` 較晚的那一台為準（修 R1 HIGH 3：A 離線改成手動詞，晚上傳也保留） |
| correctionCount、hitCount、weight | 取較大值（接受最多少算一次，不做分散式計數器） |
| lastCorrectedAt | 取較晚 |
| 刪除 vs 編輯 | 比 `deletedAt` 與 `editedAt`，較晚的贏 |
- 寫入用 CloudKit 條件寫入（伺服器紀錄沒變才寫）；衝突時取回伺服器版、照上表合併後重寫。

### 改詞（rename）
改詞文會換 recordName：舊紀錄標刪（`deletedAt`＝改詞時間）、新紀錄以新詞文建立（`editedAt`＝同一時間，帶過計數），配對改指新詞並以新 recordName 重建、舊配對標刪。本機 id 不變（R1 MED 1）。

### 欄位與型別（3c 部署後不可改）
**VocabularyTerm**：`term` String、`source` String、`weight` Int64、`isReviewed` Int64（0／1）、`correctionCount` Int64、`lastCorrectedAt` Date（可空）、`createdAt` Date、`editedAt` Date、`deletedAt` Date（可空）。
**VocabularyReplacement**：`termRecordName` String、`misheard` String、`status` String、`hitCount` Int64、`editedAt` Date、`deletedAt` Date（可空）。
- 本機 SQLite 時間字串一律以 UTC 轉 Date；布林固定寫 0／1。

### 首次同步保護
首次同步前用 SQLite 線上備份 API（`VACUUM INTO`）備份 app.db 到同目錄 `app.db.before-icloud-<日期>`，失敗可整檔還原。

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
- R2（2026-11-30）：**3a GO**；3b 仍 HIGH 2（增量下載的刪除繞過合併規則、裝置時鐘偏差讓首次同步以舊編輯清掉墓碑）、MED 5（本機缺 editedAt／待上傳刪除的 migration、同時間戳無決勝、MAX 少算無上限需改措辭、change token／zone 協定未寫、rename 多筆寫入中斷語意）。3b 修訂後重審，實作前不動工。R2 簡化建議：拿掉「一般編輯即視為重新新增」，只有明確重新新增才解除墓碑。

## 3a 探針結果（2026-11-30 03:0x，使用者 Mac）
- portal：建立容器 `iCloud.tw.jackle.sayit`；App ID `tw.jackle.sayit` 的 iCloud 改「Include CloudKit support」並指派容器；Developer ID profile 重新產生（授權 icloud-services `*`、container `iCloud.tw.jackle.sayit`、**environment 只有 `Production`**、原 KVS／鑰匙圈不變），已換進 `~/.tauri/` 與 `src-tauri/profiles/`。
- **偏離計畫**：Developer ID profile 不能用 Development 環境，探針改成不需結構的操作——`accountStatus` → `userRecordID` → 私人庫建暫時 zone → 讀回 → 刪除；不建 `ProbeRecord`，正式環境沒有留下任何型別。
- 第 1、2 次（建容器後 0、5 分鐘）：`accountStatus=1`、`userRecordID` 成功，建 zone 失敗 `Permission Failure (10/2007) Invalid bundle ID for container`。在 CloudKit Console 開過一次容器後第 3 次：**全部成功**（zoneSaved／zoneFetchedBack／zoneDeleted＝true）。
- 結論：**Developer ID 簽章＋內嵌 profile 的 App 可存取 `iCloud.tw.jackle.sayit` 私人庫（正式環境）**。教訓：新容器要先在 CloudKit Console 開一次。
- 影響 3b：Mac 版只能用正式環境，3b 開發測試需先部署結構（永久）或改用 iOS／Xcode 的 Development 簽章做結構開發——3b 計畫要寫明，部署前先問使用者。
- Launch Services：這次探針**被註冊**（KVS 探針沒有）；刪除 `.app` 後以 `lsregister -u` 移除，前後比對已回到實驗前（`/Applications/SayIt.app`＋11/29 debug 建置）。
