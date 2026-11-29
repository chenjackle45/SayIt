# 詞庫進 CloudKit 私人庫（iCloud 同步階段 3）細部計畫

> 建立：2026-11-30。上層計畫：`docs/plan-mac-icloud-sync.md` 階段 3。使用者 2026-11-30 同意容器名稱 `iCloud.tw.jackle.sayit`（先寫本計畫、過計劃閘、給使用者看過才在開發環境建立；**正式結構部署另問**）。

## 要解決什麼
同一個 Apple 帳號的 Mac（之後加 iOS）看到同一份詞庫：新增、刪除、改字配對、AI 學到的詞都會出現在另一台。歷史記錄、錄音、用量統計**不同步**；Windows 不同步。

## 永久決定（建了收不回）
| 項目 | 值 | 為什麼 |
|---|---|---|
| 容器 | `iCloud.tw.jackle.sayit` | 與 App ID 同名，Mac 與 iOS 共用 |
| 資料庫 | 私人庫（private database） | 只有使用者自己看得到，不佔開發者配額 |
| 區域 | 自訂 zone `Vocabulary` | 自訂 zone 才能用變更權杖（change token）只拉差異 |
| 紀錄型別 | `VocabularyTerm`、`VocabularyReplacement`（欄位見下） | 正式環境部署後只能加欄位、不能改名或刪 |

## 紀錄結構
**VocabularyTerm**：recordName ＝ `term-` ＋ 正規化詞文（NFC、去頭尾空白、英文小寫）的 SHA-256 前 32 字。兩台各自加同一個詞時，算出同一個 recordName，自然合併，不會出現兩筆。
| 欄位 | 型別 | 對應本機欄位 |
|---|---|---|
| term | String | term（保留原大小寫） |
| source | String | source |
| weight | Int64 | weight |
| isReviewed | Int64（0／1） | is_reviewed |
| correctionCount | Int64 | correction_count |
| lastCorrectedAt | Date／空 | last_corrected_at |
| createdAt | Date | created_at |

**VocabularyReplacement**（錯字配對）：recordName ＝ `repl-` ＋ SHA-256(詞的 recordName ＋ 正規化 misheard) 前 32 字；欄位 `term`（Reference → VocabularyTerm，刪詞時連帶刪除）、`misheard`、`status`、`hitCount`。

本機 `id`（UUID）不上雲：兩台的 UUID 不同沒關係，比對靠 recordName。

## 合併規則（兩台同時改同一筆）
| 欄位 | 規則 | 理由 |
|---|---|---|
| correctionCount、hitCount、weight | 取較大值 | 加總會在每次同步重複累加；取大值最多少算，不會暴增 |
| lastCorrectedAt | 取較晚 | |
| isReviewed | 任一台已確認就算確認 | 使用者確認過的詞不該又跑回收件匣 |
| source、term 大小寫 | 先存在的為準 | 同一個詞，不改來源 |
| Replacement status | `applied`／`dismissed` 勝過 `suggested`；兩者衝突取較晚修改 | 使用者動作勝過自動建議 |
| 刪除 | 刪除勝過修改 | 使用者刪掉的詞不該被另一台的計數更新復活 |

## 首次同步（新裝置或第一次開同步）
- 只做聯集：雲端有、本機沒有 → 加到本機；本機有、雲端沒有 → 上傳。**首次同步不刪任何東西。**
- 首次同步前先備份 app.db（同目錄 `app.db.before-icloud-<日期>`），失敗可整檔還原。
- 之後的同步用變更權杖：只拉差異、刪除以 CloudKit 回報的已刪 recordID 為準。

## 分階段（每段一個停點）
1. **3a 開發環境探針**（同 KVS 做法）：使用者在 portal 給 `tw.jackle.sayit` 開 CloudKit、建立容器並指派 → 重新產生 profile → 獨立 Foundation 探針（不是 SayIt 本體）以 Developer ID 簽章，帶 `com.apple.developer.icloud-services = [CloudKit]`、`com.apple.developer.icloud-container-identifiers = [iCloud.tw.jackle.sayit]`、`com.apple.developer.icloud-container-environment = Development`，在開發環境寫一筆 `ProbeRecord` 再讀回、刪除；加對照組（不帶 entitlement）排除假成功。**探針不建立正式紀錄型別。** 不通過 → 詞庫停在本機，回報。
2. **3b 實作**（另寫實作卡）：Rust 端經 Swift 橋接（或 objc2 CloudKit 綁定，計劃閘時再選）做上傳／拉差異；前端只多一個開關與狀態列。開發環境測。
3. **3c 正式結構部署**：CloudKit Console「Deploy Schema Changes」把兩個紀錄型別推上正式環境——**永久，先問使用者**。
4. **3d 跨裝置驗收**：Mac ↔ iOS（iOS 正式版）新增、刪除、配對、離線修改後合併。

## 不做
- 不同步歷史、錄音、用量、設定（設定走 KVS）。
- 不做共享（shared database）、不做多人協作。
- 不在 Windows 做任何同步。

## 需使用者動手
- 3a 前：portal 給 `tw.jackle.sayit` 勾 iCloud 的 CloudKit、建立容器 `iCloud.tw.jackle.sayit` 並指派、重新產生 Developer ID profile（我帶步驟）。
- 3c：同意正式結構部署。

## 計劃閘
（待填）
