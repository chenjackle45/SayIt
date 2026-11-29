# Mac iCloud 同步（tw.jackle.sayit）

> 建立：2026-11-29。可行性依據：`docs/plan-icloud-feasibility.md`（計劃閘 R3 GO，當時以 `com.sayit.app` 撰寫，本卡改用已註冊的 `tw.jackle.sayit`）。前置：`docs/plan-mac-bundle-id-migration.md`（Mac 換 ID）。

## 要解決的問題
同一個 Apple 帳號的多台 Mac（以及之後的 iOS 版）不用重填金鑰、重設定、重建詞庫。

## 範圍（目標拍板）
| 資料 | 放哪 | 同步 |
|---|---|---|
| API 金鑰（Groq／OpenAI／Anthropic／Gemini） | iCloud 鑰匙圈（資料保護鑰匙圈，`kSecAttrSynchronizable = true`） | ✅ |
| 設定（語言、模型、快捷鍵以外的偏好） | iCloud 鍵值儲存（KVS） | ✅ |
| 詞庫（手動詞＋AI 詞＋錯字配對） | CloudKit 私人庫 | ✅ |
| 歷史記錄、錄音 | 本機 | ❌（寫進說明） |
| Windows | — | ❌（寫進說明） |

不同步的設定：快捷鍵（各台鍵盤不同）、麥克風裝置、開機啟動、視窗與 Dock 顯示——這些跟機器綁定。

## 分三階段，各自驗收、各自可停
1. **金鑰進 iCloud 鑰匙圈**（風險最低、價值最高）
2. **設定進 KVS**（KVS 對 Developer ID 是否可用仍「待證」，先做最小實驗；不行就改把設定一起放 CloudKit）
3. **詞庫進 CloudKit**（永久決定最多，最後做）

## 需要使用者動手或拍板（★）
| 何時 | 事項 | 可逆？ |
|---|---|---|
| 階段 1 前 | ★ Apple Developer 網站為 `tw.jackle.sayit` 產生 **Developer ID provisioning profile**（先不勾 iCloud），下載給我 | 可刪重產 |
| 階段 1 前 | ★ 同意新增 entitlement：`com.apple.application-identifier`、`com.apple.developer.team-identifier`、`keychain-access-groups` | 可移除 |
| 階段 2 前 | ★ 同意新增 KVS entitlement；portal 勾 iCloud 後重產 profile | 可移除 |
| 階段 3 前 | ★ **CloudKit container 名稱**（建議 `iCloud.tw.jackle.sayit`）——**建立後不能刪也不能改名** | ❌ 永久 |
| 階段 3 前 | ★ **Production schema**（record type、欄位、型別，屆時列表）——部署後不能刪 | ❌ 永久 |

## 階段 1：金鑰進 iCloud 鑰匙圈
- 現況：金鑰存在 `settings.json`（tauri-plugin-store）。
- 做法：Rust 新增鑰匙圈讀寫（用現有 `core-foundation`／Security framework 呼叫，**不加套件**；若必須加套件會先問，因為會動 Cargo.lock）。存取群組 `P.tw.jackle.sayit.shared`（P＝profile 的 App ID prefix，屆時從 profile 讀，不假設等於 Team ID），項目 `service = "tw.jackle.sayit.apikey"`、`account = <provider>`，同步屬性開。
- 搬家：啟動時若鑰匙圈沒有而 `settings.json` 有 → 寫入鑰匙圈、讀回確認後才從 `settings.json` 移除；寫入失敗保持原樣（不會遺失金鑰）。
- 前端金鑰讀寫改走 Rust command（store 介面不變）。
- iOS 試作的鑰匙圈群組 `com.sayit.ios.trial.shared` 是 `ThisDeviceOnly`，與本卡無關；iOS 正式版改用同一個 `P.tw.jackle.sayit.shared`。
- 測試：Rust 單元測試以抽象介面替身測搬家規則；實機驗：本機讀寫刪、第二台裝置讀到（沒有第二台就標「跨裝置未驗」）。
- 打包：`bundle.macOS.files` 內嵌 `embedded.provisionprofile`、entitlements 寫死值；驗收 profile 授權 vs 簽章宣告一致、自動更新後 profile 仍在。

## 階段 2：設定進 KVS
- 先做最小實驗：帶 KVS entitlement 的簽章版寫一個鍵，第二台讀到＋收到外部變更通知。**實驗不通過 → 改放 CloudKit，不硬做。**
- 同步鍵清單：見「範圍」，以白名單列在程式內；衝突以 KVS 最後寫入為準。

## 階段 3：詞庫進 CloudKit 私人庫
- 屆時另寫細部計畫（schema 表、衝突規則、刪除同步、與 v0.17 收件匣配對表的關係），先問 container 名稱與 schema 再建立。

## 說明文字
設定頁加「iCloud 同步」區塊：開關（預設開）、說明「金鑰、設定、詞庫會同步到同一 Apple 帳號的 Mac；歷史記錄與錄音不同步；Windows 版不支援同步」。五語系。

## 風險
- entitlement 與 profile 不一致 → App 啟動即被系統終止：打包後逐項比對、CI 產物先在本機開過再發版。
- 自動更新從「沒有 profile 的版本」升到「有 profile 的版本」：需實機驗（沿用 Mac 換 ID 的本機更新實驗方式）。
- 使用者沒登入 iCloud 或關了鑰匙圈同步：照樣存在本機鑰匙圈，只是不同步；不報錯。

## R1 修訂（2026-11-29，回應 3 HIGH＋7 MED＋1 LOW；本段優先於上文）
**H1 同步語意（待使用者拍板，先寫推薦案）**：階段 1 **不做開關**。金鑰一律存成同步項目；說明寫明「金鑰存在 iCloud 鑰匙圈，同一 Apple 帳號的 Mac 都會拿到；在任一台刪除或更換，其他台也跟著變」。使用者沒登入 iCloud 或關了鑰匙圈同步 → 系統只存本機，不報錯。既有金鑰升級後自動進鑰匙圈（即自動上雲）。說明文字與開關只依「已交付階段」顯示（L1）。
**H2 搬移分支**（每個 provider 獨立判斷，一次性；完成後在 settings 記 `apiKeyStorage: "keychain"`，之後不再從 JSON 匯入）：
| 鑰匙圈 | JSON | 動作 |
|---|---|---|
| 無 | 有 | 寫入鑰匙圈 → 讀回相同 → 刪 JSON 欄位 |
| 有、相同 | 有 | 刪 JSON 欄位 |
| 有、不同 | 有 | **以鑰匙圈為準**（代表另一台較新），JSON 欄位改名 `apiKey<Provider>Legacy` 保留，不刪（使用者可在設定頁看到「本機舊金鑰與 iCloud 不同，已改用 iCloud 的」一次提示） |
| 讀取失敗（鎖定／權限） | 有 | 不搬、繼續用 JSON、下次再試；不當成「沒有金鑰」 |
| 任一 | 無 | 不動 |
**H3 取用時機**：每次送出 API 請求前，經 Rust command 重新讀鑰匙圈（成本：一次 SecItemCopyMatching，可忽略）；設定頁開啟時刷新。測試：另一端更換／刪除後，開著的 App 下一次請求用新狀態。
**M1 讀寫來源與退版**：搬移完成前一律讀 JSON；完成後只讀鑰匙圈，讀取錯誤顯示「無法讀取鑰匙圈」而非「未設定金鑰」，不回寫明文。退版到舊版需重填金鑰（寫進 CHANGELOG）。測讀回不符、JSON 儲存失敗、中途退出。
**M2 舊資料夾明文**：換 ID 保留的 `com.sayit.app/settings.json` 仍含金鑰；本卡不清（維持「舊資料不動」承諾），說明不宣稱「已全面清除明文」。
**M3 跨平台鑰匙圈契約（長期相容，寫死）**：group `P.tw.jackle.sayit.shared`；service `tw.jackle.sayit.apikey`；account `groq`／`openai`／`anthropic`／`gemini`；`kSecAttrSynchronizable = true`；accessibility `kSecAttrAccessibleAfterFirstUnlock`（可同步的等級，不用 ThisDeviceOnly）。Mac Developer ID、iOS 主 App、鍵盤 extension 三者 profile 都要授權同一完整群組；iOS 試作群組另存，不共用。
**M4 階段 1 放行門檻（承接可行性文件 R3）**：本機新增／讀／**更新**／刪除；簽章＋公證；ARM／Intel 產物；更新包內與自動更新後 profile 相同且讀寫仍通過；TCC 回歸。實驗走另開的 artifact-only workflow 或本機建置，不走會公開的 release workflow。跨裝置未驗可放行本機搬移，但不得宣稱同步驗收完成。
**M5 KVS 失敗停損**：KVS 實驗不通過 → 設定**停在本機**，不自動轉 CloudKit；轉 CloudKit 要另過細部計畫與 container／schema 同意點。
**M6 設定白名單（初版）**：同步＝介面語言、主題、各服務選用模型、AI 整理開關與模式、增強門檻、智慧學詞開關。不同步＝快捷鍵、麥克風、開機啟動、隱藏 Dock／主視窗、錄音清理、debug log、剪貼簿行為、onboarding／版本／遷移旗標、自訂 prompt（可能含私人內容，先不同步）。provider 與 model 成組套用。
**M7 KVS 首次同步**：啟動先讀本機；收到首次雲端下載通知前不上傳；首次下載後，雲端有值的鍵套用雲端、雲端沒有的鍵上傳本機；套用遠端值時不觸發回寫。測新裝置不覆蓋既有偏好、離線修改、切換 Apple 帳號。
- ✅ 2026-11-29 使用者拍板 H1：一律同步、不做開關（推薦案）。

## R2 修訂（2026-11-29，回應 1 HIGH＋2 MED；本段優先於上文）
**H 逐服務來源**：取消全域旗標 `apiKeyStorage`，改成**每個服務各自讀取規則**，不需完成狀態：
1. 先讀鑰匙圈：有值 → 用它（不論 JSON 有沒有）。
2. 鑰匙圈「確定沒有」→ 看 JSON：有值就用、並嘗試搬移（寫入→讀回相同→刪 JSON 欄位）；沒有就是未設定。
3. 鑰匙圈「讀取失敗」（鎖定／權限）→ JSON 有值就用 JSON（不刪），沒有就顯示「無法讀取鑰匙圈」。
「有、不同」：鑰匙圈優先，JSON 改名 `apiKey<Provider>Legacy` 保留——因此 JSON 原欄位不再存在，不會被第 2 條重新匯入。日後同步來的鑰匙圈項目由第 1 條直接取用。測試：Groq 已搬、OpenAI 讀取失敗並存時各自取到正確值。
**M6**：自訂 prompt 的模式與內容**一起留本機**，不同步。
**M7**：KVS 首次同步規則在實驗中先驗「空雲端庫」「無變更」兩情境，訂出可用的初始化規則前，階段 2 留在實驗，不出貨。
- 計劃閘 R3（2026-11-29）：**GO**，HIGH 0、MED 0。下一步＝使用者在 portal 產生 tw.jackle.sayit 的 Developer ID profile＋同意階段 1 三個 entitlement。
- ✅ 2026-11-29 使用者同意階段 1 三個 entitlement（application-identifier、team-identifier、keychain-access-groups），並請 AI 代為在 portal 產生 Developer ID profile。
- ✅ 2026-11-29 profile 已產生：「SayIt Mac Developer ID」（Developer ID、App ID G9J8D2T6DV.tw.jackle.sayit、到期 2044-11-24），存於 `~/.tauri/SayIt_Mac_Developer_ID.provisionprofile`（原檔在 ~/Downloads）。解出 Entitlements：application-identifier G9J8D2T6DV.tw.jackle.sayit、team-identifier G9J8D2T6DV、keychain-access-groups [G9J8D2T6DV.*]——涵蓋 G9J8D2T6DV.tw.jackle.sayit.shared；App ID prefix＝Team ID。

## 階段 1 實作閘（2026-11-29）
- codex 實作；Claude 全新 context 審查 **GO**（HIGH 0）。
- MED：`pnpm tauri dev` 無 entitlements → 鑰匙圈回 -34018（已寫進開發指南：鑰匙圈驗收用簽章的 `tauri build --debug`）；profile 檔必須與程式同一 commit（否則 release.yml 找不到檔、或啟動被終止）。
- LOW 接受不修：JSON 刪除失敗後他機刪金鑰會被本機重新匯入（三問：修法同樣要寫 JSON，在該情境寫不進去）；Update→Add 撞重複（-25299）罕見、重按即可；實驗打包群組不含 `.shared`（實驗版不出貨）；修正偵測改為一律啟動、送分析前才查金鑰（使用者無感）；縮排。
- 規格允許的已知行為：A 機刪金鑰、B 機未升級仍有 JSON → B 升級後依 R2 第 2 條匯回舊金鑰；換 ID 從 com.sayit.app 搬來的明文金鑰同理。
- 待實機：簽章＋公證、內嵌 profile 啟動、從「無 profile 版」自動更新到「有 profile 版」、讀寫刪、跨裝置。

## 安全審查修訂（2026-11-29，自動安全審查 MEDIUM credential-retention；本段優先）
代決：「有、不同」**不再保留舊金鑰明文**（原 R1 H2 的 `apiKey<Provider>Legacy`）。改為：鑰匙圈優先、刪除 JSON 原欄位、只寫一次性提示旗標；設定／刪除金鑰時一併清掉任何殘留的 `apiKey<Provider>Legacy` 欄位。理由：保留明文違背搬進鑰匙圈的目的；舊值對使用者的回復價值低（另一台的金鑰才是現用的）。換 ID 時保留的舊資料夾明文（M2）不在本修訂範圍。

## 階段 2 前置（2026-11-29）
- 使用者同意 KVS entitlement。App ID `tw.jackle.sayit` 開 iCloud，選「Compatible with Xcode 5」（只 KVS／文件，**不開 CloudKit、不建容器**；CloudKit 留到階段 3 另問）。
- 改功能後舊 profile 變 Invalid → 重新產生同名 profile（到期 2044-11-24），新授權多 `ubiquity-kvstore-identifier`、`ubiquity-container-identifiers`（皆 `G9J8D2T6DV.*`）。已換進 `~/.tauri/` 與 `src-tauri/profiles/`；App 的 Entitlements.plist 尚未加 KVS（實驗打包才加）。
- 使用者只有一台 Mac：跨裝置驗證改在 iOS 正式版（同一 KVS identifier）做；Mac 單機只能驗「entitlement 被接受、寫入讀回、synchronize 不報錯」。
- 啟動檢查（2026-11-30，HEAD 9127ce4 簽章 debug 版）：內嵌 profile 與 repo 逐位元相同、codesign 通過、三個 entitlement 在；啟動 8 秒仍在執行、系統日誌無 AMFI 拒絕。主視窗未自動彈出（程式只在缺金鑰時彈出）→ 推論金鑰由 iCloud 鑰匙圈讀到，未直接驗。測試產生的 tw.jackle.sayit 資料夾已移到備份區，避免擋住 v0.18 正式更新的搬移。

## 階段 2 單機實驗計畫（2026-11-30 草稿，待計劃閘）

**為什麼不用整個 App 做實驗**：0.18.1 公開後，`tw.jackle.sayit` 資料夾已是使用者正式資料；11/29 用 debug 版做啟動檢查時，實驗版還改寫了開機啟動設定（LaunchAgent 指向暫存資料夾的測試版）。用同 ID 的整個 App 做實驗會再碰正式資料與開機啟動。

**做法**：獨立的最小探針，不是 SayIt 本體。
- 一支 Swift 小程式（約 60 行），包成 `.app`：bundle ID `tw.jackle.sayit`（profile 只授權這個 App ID）、內嵌現行 Developer ID profile、entitlements 只放 `application-identifier`、`team-identifier`、`ubiquity-kvstore-identifier = G9J8D2T6DV.tw.jackle.sayit`。不放鑰匙圈群組、不碰 Application Support、不註冊開機啟動。
- 放在暫存資料夾、以絕對路徑直接執行（不放 /Applications、不用 `open`），跑完刪掉整個 `.app`。
- 探針步驟：①寫 `sayit.probe.<隨機 nonce>` ②`synchronize()` 回傳值 ③讀回比對 ④刪掉測試鍵再 `synchronize()`。全程輸出 JSON。
- 判定：`codesign --verify --strict --verbose=2` 通過、`codesign -d --entitlements` 與 profile 授權一致、程序實際啟動且無 AMFI 拒絕、步驟 ②③ 成功 → 記「**本機探針通過；雲端未驗**」。這不解除 M7／L84：上雲要由另一台裝置（iOS 正式版，同一 KVS identifier）讀到 nonce 並反向寫回才算。
- 實跑前後唯讀比對 Launch Services 對 `tw.jackle.sayit` 的註冊路徑（`lsregister -dump`），確認正式 App 仍是唯一解析結果；暫存位置不保證零註冊，所以要比對、不靠假設。
- 計劃閘（2026-11-30，codex gpt-6.1-sol，唯讀）：GO；HIGH 0、MED 2（本機結果不能證明上雲＝結論措辭限縮；Launch Services 隔離待證＝加前後比對）、LOW 1（iCloud token 不是 KVS 證據＝刪）；消融刪去 token 與 30 秒通知等待。
- 不通過 → 依 M5：設定停在本機，不自動轉 CloudKit。

**對正式 KVS 庫的影響**：探針和正式 App 共用同一個 KVS 庫（identifier 相同）。目前正式 App 不讀寫 KVS，測試鍵用 `sayit.probe.` 前綴且跑完刪除，不影響之後的設定同步白名單。

### 階段 2 單機探針結果（2026-11-30 02:2x，使用者 Mac、macOS 27.2）
| 項目 | 實驗組（帶 KVS entitlement） | 對照組（同程式、不帶 entitlement） |
|---|---|---|
| `codesign --verify --strict` | ✅ valid、符合 Designated Requirement | — |
| 簽章 entitlement | application-identifier／team-identifier／`ubiquity-kvstore-identifier = G9J8D2T6DV.tw.jackle.sayit`，與 profile 授權一致 | 無 |
| 程序啟動 | ✅ exit 0，`log show` 無 amfid 拒絕 | ✅ exit 0 |
| 寫入後 `synchronize()` | **true** | **false** |
| 讀回比對 | **true** | **false** |
| 刪除後 `synchronize()` | true | false |

- 結論：**本機探針通過；雲端未驗**。對照組全 false，證明實驗組的 true 不是「沒 entitlement 也回 true」的假成功：系統的 KVS 服務接受了 Developer ID 簽章＋內嵌 profile 的 KVS entitlement（未公證亦可）。
- 未解除：M7／L84（上雲、首次同步規則）要等 iOS 正式版當第二端，用隨機 nonce 雙向驗。
- Launch Services：`tw.jackle.sayit` 的註冊路徑執行前後相同（`/Applications/SayIt.app`，另有 11/29 debug 啟動檢查留下的暫存建置一筆，非本次造成）。探針與對照組 `.app` 跑完已刪；測試鍵兩組都已刪除。
- 探針原碼（13 行 Foundation）保留在派工暫存區 `kvs-probe/src/main.swift`，不進 repo。
