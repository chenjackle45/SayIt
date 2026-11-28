# 前置①：Mac 版（Developer ID）取得 iCloud 權限的可行性

> 建立：2026-11-28 · 更新：2026-11-28（計劃閘 R1：原計畫 NO-GO 4 HIGH → 改為「鑰匙圈先行」）
> 狀態：**計劃閘 R3 GO**（HIGH 0）。下一步＝使用者在 portal 下載鑰匙圈 profile＋同意新增權限。CloudKit 的 container／schema 仍須另行確認，GO 不代表已同意建立
> 範圍：只回答「能不能、怎麼做」。真正的同步實作是前置②（另一張卡）。

## 結論（R1 修訂）
三項功能分開判定，不再綁在一起放行：

| 功能 | 判斷 | 依據 |
|---|---|---|
| CloudKit 私人庫 | **查證：Developer ID 支援** | https://developer.apple.com/developer-id/ |
| 資料保護鑰匙圈 | **查證：支援，需 profile 授權** | DTS 回覆 https://developer.apple.com/forums/thread/826107 |
| 鑰匙圈項目設為同步 | **查證＋推論：有官方路徑**，跨裝置需實測 | `kSecAttrSynchronizable` 文件 |
| iCloud 鍵值儲存（KVS） | **待證**：`NSUbiquitousKeyValueStore` 文件仍寫需經 App Store 發行；能力表勾選欄未能獨立確認 | Apple 文件；2015 QA1884 已不適用 CloudKit，但 KVS 限制文字仍在 |

Tauri 內嵌 profile：`bundle.macOS.files` 目的鍵寫 `"embedded.provisionprofile"`（相對 `Contents`，不要再加 `Contents/`）。CLI 2.10.0 的順序是「複製檔案 → 簽章 → 公證／staple → 做 updater 壓縮檔」，所以 profile 會被簽進去，也會隨自動更新整包替換保留（讀原始碼確認，仍需實際產物驗收）。Tauri 直接把 entitlements 檔交給 `codesign`，不展開 Xcode 的 `$(...)` 變數，值要寫死。

## 正確 entitlements（R1 H1 修正）
`P`＝App ID prefix、`T`＝Team ID、`B`＝當次 bundle ID；以實際 profile 為準，不假設 `P = T`。

| 鍵 | 值 | 哪一步用 |
|---|---|---|
| `com.apple.application-identifier` | `P.B` | 鑰匙圈起 |
| `com.apple.developer.team-identifier` | `T` | 鑰匙圈起 |
| `keychain-access-groups` | `["P.com.sayit.app"]` | 鑰匙圈 |
| `com.apple.developer.ubiquity-kvstore-identifier` | profile 允許的完整 identifier | KVS |
| `com.apple.developer.icloud-services` | `["CloudKit"]`（不需 CloudDocuments） | CloudKit |
| `com.apple.developer.icloud-container-identifiers` | `["iCloud.com.sayit.app"]` | CloudKit |
| `com.apple.developer.icloud-container-environment` | profile 允許的 `Production`／`Development` | CloudKit |

前一版寫「所有鍵都以 `com.apple.developer.` 開頭」是錯的。維持現況不開 App Sandbox、不新增 hardened runtime 例外；手動讀寫的小實驗不需要 Push。

## 兩組身分（R1 H1）
正式 `com.sayit.app` 的 profile 不涵蓋測試身分 `com.sayit.app.hwtest`。實驗要準備兩組對應的 App ID＋profile＋entitlements，或只用正式身分做簽章版實驗（dev 模式未簽章，本來就驗不了）。

## 最小驗證實驗（★＝使用者在 Apple Developer 網站操作）
1. ★ **鑰匙圈專用**：為 `com.sayit.app`（及需要時 `com.sayit.app.hwtest`）建立 Developer ID provisioning profile，**不開 iCloud、不建 container**。Apple 每個 App ID 自動具備 Keychain Access，portal 沒有 Keychain Sharing 開關，不需勾任何 capability（DTS thread/782084）。驗證：解出 profile（`security cms -D -i`）與最終簽章（`codesign -d --entitlements`），確認**簽章宣告的受管制權限（restricted entitlements）都受 profile 授權**（麥克風、Apple Events 等不需出現在 profile，保留即可）（不是逐字相同：profile 的 `["P.*"]` 授權簽章的 `["P.com.sayit.app"]`）；測試身分用 `P.com.sayit.app.hwtest`，不照抄正式群組。
2. 實驗分支只加一個鑰匙圈 probe（**新增權限，須先經使用者同意**）：資料保護鑰匙圈本機讀寫刪 → 再用另一筆哨兵測同步項目（不用 `ThisDeviceOnly`）。第二台 Mac 或小型 iOS probe 讀到才算跨裝置通過；沒有就標「本機通過、跨裝置未驗」。**本機搬家的放行門檻＝本機讀寫刪＋步驟 3＋步驟 4 通過；跨裝置不擋本機搬家**（R2 M2）。
3. 用現有 Tauri 流程簽章、公證、staple；比對原始 `.app`、`.app.tar.gz` 內、自動更新後三處的 profile 相同，更新後仍能啟動、probe 仍通過。現行 updater 指向正式 latest，所以要另備實驗用 endpoint＋更新資訊＋簽署壓縮檔（Tauri 支援自訂 endpoint；用本機 http 時實驗設定須加 `dangerousInsecureTransportProtocol: true`，或改用 https），不經公開 Release（R2 M3）。`spctl` 只在公證後要求通過。
4. **升級 TCC 驗收**：保留舊版已授權狀態（不先清 TCC），裝新版後實測麥克風、輔助使用、快捷鍵、貼上。現行簽章身分（`com.sayit.app`、Developer ID、Team `G9J8D2T6DV`）不變，預期沿用，但要實測。
5. **KVS 獨立驗**：若 portal 能發出含 KVS 的 Developer ID profile，核對 entitlement 後兩裝置寫入、外部變更通知、重啟讀回。portal 若要求建立永久資源就停下確認。單機讀回成功不算支援。
6. **CloudKit 最後驗**（R1 H2／H4、R2 H1／H2），依序：
   1. ★ **一次確認兩個永久決定**：container 名稱，以及要部署的確切 Production schema（record type、欄位名稱與型別，列成表）。Production 的 record type／欄位部署後不能刪，刪測試紀錄也撤不回。
   2. ★ App ID 打開 iCloud（勾 CloudKit）→ 建立並指派 container。
   3. ★ **重新產生並下載** Developer ID profile（改 capability 後舊 profile 不會自動更新，加了 CloudKit 權限卻用舊 profile，App 啟動會被拒）。
   4. 解出新 profile，確認含 container、CloudKit service、Production 環境，且簽章宣告都受授權，才內嵌新 profile 打包。
   5. Development 環境建 schema → ★ 在 Console 核對 pending changes 與第 1 步的表一致才按 Deploy。
   6. 用 Production 簽章版寫入私人庫、另一端讀取。**不能先寫入再部署 schema**。
7. **CI 只產出 artifacts**（R1 H3）：另開實驗 workflow，只上傳 Actions artifacts（ARM／Intel），不建立 Release、不上傳固定下載檔、沒有 publish job。現行 `release.yml` 最後會無條件公開、`prerelease: false`，不能拿來試。CI 綠燈不等於同步通過。

## iOS 共用條件
三者都不要求 Mac 與 iOS bundle ID 相同：
- CloudKit：同 Team 兩個 App ID 都獲配同一 container、同環境、同 Apple Account。
- 鑰匙圈：兩端 profile 授權同一完整 access group；項目與查詢用相同 group、service、account，並設同步屬性。下游若用 bundle ID 組 service，iOS bundle ID 不同時必須寫死同一 service。
- KVS：兩端用同一完整 identifier，不能各自套預設。
- Mac（Developer ID）與 iOS（App Store）各用自己的 profile。

## 風險
- profile 過期 App 就無法啟動：Developer ID profile 有效 18 年，與憑證到期無關（查證）。
- entitlements 與 profile 不一致：啟動即被系統終止，步驟 1 逐項比對。
- Rust 端沒有現成外掛：用 objc2 系列或 security-framework 呼叫。
- Windows 不同步：已在目標寫明。

## 需使用者決定
- **新增權限的同意**：步驟 2 在實驗分支加 `keychain-access-groups`、`com.apple.application-identifier`、`com.apple.developer.team-identifier` 與鑰匙圈 probe（含本機讀寫刪一筆＋同步哨兵一筆）。
- **拆開依賴（推薦）**：前置②的「本機金鑰進資料保護鑰匙圈」只等步驟 1–4 通過；KVS、CloudKit 各自追蹤，不擋金鑰搬家。
- **CloudKit 前確認兩個永久決定**：container 名稱（`com.sayit.app` 是長期正式身分 → 建議 `iCloud.com.sayit.app`）＋確切 Production schema（到步驟 6 時列表給你）。

## 計劃閘紀錄
- R1（2026-11-28，codex）：NO-GO，4 HIGH（鍵名錯＋缺測試身分 profile／先寫入後部署 schema／用正式 release 試會公開／永久 container 無命名確認點）＋4 MED（KVS 待證、單機不能代替同步、TCC 升級驗收、下游計畫正文殘留舊式鑰匙圈）。可拿掉：第一輪的 container、schema、正式 release 驗 CI。本版全數收進。
- R2（2026-11-28，codex）：R1 四 HIGH 確認實質修正；鑰匙圈步驟 1–4 可先行。新 2 HIGH 都在 CloudKit：缺「開 iCloud→指派 container→重產 profile→重驗」、Production schema 部署是永久決定卻未列確切內容。3 MED：授權比對規則、跨裝置綁住本機門檻、更新驗收缺實驗 endpoint。本版全數收進。
- R3（2026-11-28，codex）：**GO**，HIGH 0；2 MED（授權比對限 restricted entitlements、本機 http 更新需 `dangerousInsecureTransportProtocol`）已收進。
