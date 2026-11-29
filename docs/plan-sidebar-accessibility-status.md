---
title: 側欄授權後重啟熱鍵監聽
created: 2026-11-29
updated: 2026-11-30
status: done
baseline_commit: 97bb6503712be6e3c0e5b94ad98c11bce6c73083
---

## 問題與拍板範圍

側欄透過 MainApp 的模態判斷會漏掉更新類 AlertDialog 開啟時的授權恢復；兩個權限實例輪詢錯開也可能重複重啟。依使用者已拍板的重推導設計，撤事件繞路，改由共用權限工具以模組層級布林去重。

保留側欄既有文案、樣式及狀態優先順序；三個權限對話框預設授權後重啟的行為不變。不改原生命令、不加套件、不改依賴／lock、不 git add／commit、不產 HTML。現有其他工作以指紋比對保留。

## 任務與驗收

- [x] `src/MainApp.vue`、`src/components/SidebarStatus.vue`：撤授權事件 handler、emit、綁定及相關測試。側欄改傳權限警示 getter，只有自己確認缺權限後恢復才重啟。
- [x] `src/composables/useAccessibilityPermission.ts`：任一實例重啟前同步佔用共享狀態，已完成或進行中就跳過；失敗釋放，缺權限重置；重置 hasCheckedPermission，取樣順序加註解。
- [x] `tests/unit/accessibility-permission.test.ts` 與相關元件測試：錯開計時器測先對話框重啟關閉、後側欄偵測共一次；更新三類 AlertDialog 開著側欄仍重啟一次；側欄啟動已授權零次；失敗後他例可試，含卸載後失敗；pending 去重與新一輪重置。
- [x] `.claude/rules/ipc.md` 呼叫點同步；逐項消融、獨立唯讀實作閘與三項指定驗證。

Given 側欄初始已授權或查詢失敗後才查到已授權，when 沒有確認過缺權限，then 重啟零次。
Given 兩個實例同輪偵測授權，when 前例重啟中或已關閉，then 總重啟一次。
Given 前例重啟失敗，when 後例偵測授權，then 可再次重啟；取消前例 UI 不阻止失敗釋放。
Given 任一實例再次查到缺權限，when 下一輪恢復授權，then 可再重啟一次。
Given 三種更新 AlertDialog 開啟，when 側欄確認缺權限後恢復，then 重啟一次且原對話框保留。

## 取捨與驗證

代決：沿用既有第三參數，擴為 MaybeRefOrGetter，側欄傳 needsAccessibility getter；更新 hasCheckedPermission 前同步取樣，省去新 watcher 與轉換旗標。要改可換成獨立「曾缺權限」狀態，但本卡無此需要。

計劃閘：乾淨 context 獨立唯讀 GO；失敗釋放必須放在 invoke 旁的 catch，不能依賴會被取消流程重置的 UI ref。既有文件的事件方案與「查詢狀態不重置」結論由本次使用者要求取代。

驗證：`npx eslint .`、`npx vue-tsc --noEmit`、`npx vitest run`。原生系統授權與實際熱鍵另需真機驗收，前端 mock 不證明原生行為。

## 消融紀錄

舊方案重現：4 檔 60 項，6 項失敗，包含三種更新 AlertDialog 漏重啟。正式實作相關 5 檔 89 項已通過。

| 元素 | 拿掉後結果 |
|---|---|
| 模組層狀態改為實例狀態 | 2 項失敗，保留 |
| 去重判斷 | 2 項失敗，保留 |
| 重啟前佔用 | 2 項失敗，保留 |
| 缺權限重置 | 2 項失敗，保留 |
| 失敗釋放 | 2 項失敗，保留 |
| 失敗重拋 | 4 項失敗，保留 |
| 查詢狀態重置 | 1 項失敗，保留 |
| getter型別 | vue-tsc 型別檢查失敗，保留 |
| 參數預設值 | 13 項失敗，保留 |
| getter求值 | 3 項失敗，保留 |
| 同步取樣順序 | 3 項失敗，保留 |
| 重啟選項條件 | 3 項失敗，保留 |
| 側欄確認轉換getter | 4 項失敗，保留 |
| 側欄未查詢守衛 | 7 項失敗，保留 |
| 查詢完成更新 | 13 項失敗，保留 |
| 查詢狀態回傳 | 23 項失敗，保留 |
| 取消後不重啟 | 1 項失敗，保留 |

全部逐次獨立移除、實跑並復原；getter 型別以 vue-tsc 驗證，其餘每次跑 4 檔 60 項。同步註解依使用者明定保留。沒有無生產者的新增守衛；失敗生產者是重啟 IPC reject，缺權限生產者是原有權限輪詢 false，取消生產者是對話框關閉／卸載。

## 驗證與交付

- `npx eslint .`：exit 0，0 errors；既有 `tests/unit/use-voice-flow-store.test.ts:291` any warning 1 項。
- `npx vue-tsc --noEmit`：exit 0。
- `npx vitest run`：exit 0，75 檔、1186 通過、1 略過。
- 乾淨 context 獨立唯讀實作閘：GO，無 HIGH+ 或可刪 finding；複查者另跑相關 5 檔 89 項通過，核對原生命令簽名與註冊無變。
- `git diff --check` 通過；17 個範圍外檔案指紋不變，依賴／lock 不變；未 git add／commit、未產 HTML。原生系統授權與實際熱鍵未真機驗收。

雙向追溯：漏重啟→移除 MainApp handler／事件綁定與側欄 getter；重複重啟→模組旗標與同步佔用；下一輪與失敗再試→false／catch 釋放；初始授權→同步取樣順序與註解；LOW→hasCheckedPermission 重置；測試與 IPC 表逐項對應上述需求。所有本次 diff 均可追至使用者拍板設計。

## 建議審查順序

1. 共用輪次去重與失敗釋放：[useAccessibilityPermission.ts:8](../src/composables/useAccessibilityPermission.ts#L8)。
2. 側欄同步判讀轉換：[SidebarStatus.vue:13](../src/components/SidebarStatus.vue#L13)。
3. 失敗重試與新一輪測試：[accessibility-permission.test.ts:177](../tests/unit/accessibility-permission.test.ts#L177)。
4. 更新提示與錯開輪詢測試：[OnboardingModals.test.ts:61](../tests/component/OnboardingModals.test.ts#L61)、[SidebarStatus.test.ts:177](../tests/component/SidebarStatus.test.ts#L177)。

## 最終審查與已知限制（2026-11-30）
- 第 4 輪（重推導：模組層去重）全新 context 審查 **GO**：主線、三種更新提示開著、對話框與側欄並行，皆只重啟一次；啟動已授權 0 次。
- 已知限制（接受、不修，三問：生產者罕見、本卡前側欄一律顯示就緒）：①原生重啟失敗時其他實例已停輪詢，側欄卡在缺權限、須重開 App；②同 session 內撤銷再重新授權，側欄不會察覺、熱鍵要重開 App 才恢復；③晚到的舊查詢可能多重啟一次（無害）；④Mac 缺權限時冷啟動會先閃一下綠燈。
- 觸發過度工程重推導（連續三輪只在補縫），第 4 輪改為單一共用去重狀態後收斂。
