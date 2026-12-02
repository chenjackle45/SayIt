# 計畫：新手 Groq 金鑰引導（iOS＋Mac／Windows）

建立：2026-12-02。R2（計劃閘 R1 NO-GO：1 HIGH＋7 MED，全數收斂如下）。
樣張與拍板：`docs/demos/groq-key-onboarding/index.html`（3 題全 A）。盤點：`~/Documents/claude-html/2026-12/sayit-groq-onboarding-2026-12-02/inventory.md`。
官網（Jackle-Blog repo）另案，交接單 `~/Documents/claude-html/2026-12/sayit-groq-onboarding-2026-12-02/handoff-jackle-blog.md`。

## 目標
只有 iPhone、沒聽過 Groq 的新手，不靠人幫忙、5 分鐘內完成第一次語音輸入。Mac／Windows 新手在引導的金鑰步驟知道去哪拿金鑰。

## 引導頁網址
`https://jackle.pro/tools/sayIt-groq`（拍板 Q1）。官網這頁上線後 App 才發版。

## 共同規則
- 429（拍板 Q2：先存）：引導／iOS 驗證收到 429 → 寫入金鑰，顯示「金鑰已儲存。Groq 目前限制請求，請稍後再試。」可前進。不說「金鑰沒問題」「額度用完」（R1：429 只能證明本次請求受限）。寫入失敗則不前進、保留輸入、顯示原因。
- 不做 gsk_ 硬擋（R1：無格式契約）。401 文案提醒「請確認貼的是 gsk_ 開頭的完整一串」。
- 不改全域轉錄錯誤字串（R1：錄音途中共用）。新字串只在金鑰測試／引導情境。
- 所有寫入與送出都用 trim 後同一個值。

## iOS（`ios/`）
1. 引導第 4 步「輸入金鑰」分支（含「改用其他金鑰」進入的情況）
   - 標題在顯示輸入框時改「貼上 Groq 金鑰」；說明「SayIt 用你自己的 Groq 帳號轉文字，免費申請，約 3 分鐘。」
   - 三個編號小步驟：①到 Groq 用 Google 登入 ②按 Create API Key ③複製 gsk_ 開頭那串（只出現一次）
   - 主按鈕「到 Groq 申請金鑰 ↗」；`PasteButton` 貼入同一份值（欄位維持遮罩）；文字連結「看圖文教學」
2. 驗證結果三態（GroqKeyValidation／AppModel.validateAndSaveGroq）：`verifiedSaved`／`savedUnverified`（429）／`failed(message)`
   - 2xx → 寫入 → verifiedSaved → 顯示「金鑰可以用」後進下一步
   - 429 → 寫入 → savedUnverified → 顯示上方 429 文案，提供「下一步」
   - 401 →「Groq 說這把金鑰不能用。請確認貼的是 gsk_ 開頭的完整一串，或在 Groq 重建一把。」不寫入
   - 其他非 2xx、離線維持現行訊息；URLError 不顯示系統原文，改「連不上 Groq，請檢查網路後再試。」
   - 寫入失敗 → failed，保留輸入
3. 設定 › 轉錄與整理：provider 為 Groq 時加「到 Groq 申請金鑰 ↗」「看圖文教學」；儲存行為不變（不強制驗證）
4. 鍵盤沒金鑰卡片路徑（ios/Shared/KeyboardPresentation.swift:48）改「打開 SayIt App › 右上角齒輪 › 轉錄與整理」；讀取失敗保留原因
5. 測試：GroqKeyValidationTests 改 429＝送一次寫一次；401／500／離線＝送一次零寫入；429 寫入拋錯＝failed；KeyboardPresentationTests 兩條路徑斷言更新

## Mac／Windows（`src/`）
1. Whisper 連線測試結果保留狀態：`testWhisperConnection` 回傳加 `status?: number`（從 Rust 錯誤字串 `Groq API returned error (NNN)` 解析），共用 ConnectionTestButton 不變（429 仍顯示失敗，不顯示連線成功）
2. 引導金鑰步驟（OnboardingDialog.vue）
   - 說明改「SayIt 用你自己的 Groq 帳號把聲音轉成文字。免費申請，約 3 分鐘。」＋三個小步驟＋「到 Groq 申請金鑰」按鈕＋「看圖文教學」連結＋ placeholder「gsk_…」
   - 測試回 429 → 儲存 → 顯示「已儲存，尚未驗證」429 文案 → 可下一步（沿用候選值相符、元件仍在、寫入成功三條件）；不顯示「測試成功」
   - 測試回 401 → 引導內顯示 401 金鑰測試文案（新 key），不改全域 invalidApiKey
3. 設定頁 Groq 欄加「看圖文教學」連結
4. 五語系同步（zh-TW／zh-CN／en／ja／ko）
5. 測試：`tests/component/OnboardingDialog.test.ts` 加「真實連線函式收到 429（只 mock invoke 拒絕帶 Rust 字串）→ 輸入帶空白的 gsk_test → 儲存 gsk_test 一次、可前進、看見已儲存未驗證、無連線成功」；對照 401、429 後寫入失敗皆不放行；connectionTest 解析狀態碼單元測試

## 驗收
- iOS 測試、Vitest、vue-tsc、eslint、clippy 全綠
- 真機：Safari 複製金鑰 → 點貼上 → 欄位遮罩、無額外貼上詢問
- 發版前：從 App 點開教學網址可開；找一位只有 iPhone、沒用過 Groq 的人從首次開啟計時到第一句文字插入，記錄耗時與卡點

## 不做（範圍外）
- gsk_ 硬擋、全域錯誤字串改寫、設定頁強制驗證、網路錯誤加地區推測
- 剪貼簿自動偵測、Mac 試講偵測成功、首頁提醒只顯示第一項、Rust ApiKeyMissing 字串

## 發版
- iOS 1.0.1（build 2），發版時另加 Info.plist `ITSAppUsesNonExemptEncryption = NO`（不在本卡）
- Mac／Windows 併入下一版（含 v0.19.1 Gemini 修正）
