# 權限偵測與引導實作紀錄

更新：2026-12-03。規格：`docs/plan-permission-health.md`，未修改核准計畫與詞庫清理計畫。未 stage、commit、push。

## 實作與驗證邊界

- Rust 被動查詢三個 macOS 權限與 Windows 兩個 REG_SZ Value；Windows 只有精確 Deny 算 denied。
- 兩個 macOS tap 共用序列化入口，各自持有世代與 handle；enable 後發布成功，等待回報時不持有發布鎖；健康沿用、缺的補建，逾時失效；晚到 worker 不進 runloop；舊 worker 不清新 handle。
- OS TapDisabledByTimeout／TapDisabledByUserInput 事件取走自己世代 handle 並停止自己 runloop，使明確已停止的 tap 不再回報 ready。ensure 聚合會在回傳前再確認兩個 tap 都 ready。
- 主視窗單一 store，可見性以 Tauri isVisible 與 document visibility 雙判斷，兩秒一次、focus 即查；自動失敗只在 AX/input 變化或手動重試才重試，成功恢復不封鎖日後新一次 tap 失效。
- 舊 composable 轉接同一 store；MainApp 原有獨立權限查詢也改共用，四個觀察者不重複查詢，遷移旗標只在恢復成功後清除。
- 側欄計數、設定卡、詞庫提示與 HUD 錄音失敗／空白轉錄／無聲攔截的權限文案，五語系同步。
- 設定卡智慧字典動作導向現有開關，等路由更新後定位；不另加切換鈕。
- 移除原本啟動時主動要求 AX 授權的呼叫與其成為孤兒的 helper，改被動查詢與既有引導。

## 檢查結果

| 指令 | 結果 |
|---|---|
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | 通過，0 errors；既有 use-voice-flow-store.test.ts:291 的 any 警告 1 個 |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | 通過 |
| `corepack pnpm --config.verify-deps-before-run=false test` | 79 files、1235 passed、1 skipped；包含全部修後回歸測試 |
| `cd src-tauri && cargo check` | 通過 |
| `cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings` | 通過 |
| `cd src-tauri && cargo test` | 208 passed，0 failed |
| `git diff --check` | 通過 |

測試覆蓋：同輪四觀察者／恢復中未完成／恢復 reject 保留 migration flag／查詢單飛／失敗十秒不重試／權限撤銷／mic 變化不重試／hidden 不查、focus 即查／成功恢復後再失效可重建／HUD denied 與 IPC 失敗 fallback／五語系同資料測六種狀態、計數與目的地／Rust 失敗 Err、正常 worker 不等逾時、健康沿用、只補缺、逾時 A→B→晚 A、逾時立即失效、已 disabled 不算健康、雙 tap 聚合。

correction 入口以 start_after_ensure 閉包協調：Rust 行為測試確認 hotkey 健康、correction 缺失只補缺，成功才啟動 session；補建 Err 不啟動。另有來源回歸測試確保正式 command 接到同一協調入口；這仍不等於實機證明隱藏視窗收到改字按鍵。

## 實作複查後修正

- 首查 hidden／IPC reject 不會永久卡 observer：store 發布成功查詢 revision，observer 啟用時要求下一個 revision；已有 granted 不能提早清遷移旗標。新增首次 reject→輪詢成功、hidden→focus、stale granted 等測試。
- Timeout 重推導：實際 publish 通過 deadline 檢查後用 cfg(test) barrier 暫停，讓 receiver timeout、caller 尚未 invalidate，再放行 worker；舊方案確實 publish=true（重現日誌 `/private/tmp/permission-deadline-race-repro.log`）。最終移除 deadline，改 zero-capacity `sync_channel(0)`：receiver 真正接到 ready，send 才成功；timeout 先 drop receiver 再取發布鎖，晚到 send 失敗不發布、不進 runloop。正常 worker 在 recv 前立即 publish 的測試確認不死鎖。測試 fixture 改為實際 spawn worker，無 production 新抽象。
- 前景曾恢復失敗、隱藏期間 Rust correction 補建成功後，fresh monitorsReady=true 會清掉舊 recoveryFailed／attempted；測試確認權限值不變也會清卡片舊錯誤，而且沒有第二次前端 ensure。
- HUD 三個新 permission await 都保留原 flow epoch，取消 A／開始 B 後 A 晚回不會 fail B；實際 store deferred 測試涵蓋開始失敗、空轉錄、無聲攔截三分支。
- 僅補建 missing hotkey 的 spawn closure 會重置丟 key-up 的瞬時態：active_modifiers、held keys、錄鍵 held/snapshot、pressed/toggled/double-tap/長按。健康 tap 沿用不重置。Rust lost-keyup 與健康保持測試通過。

## 消融實驗

共 77 次實際 mutation；每次保存原檔、修改、跑聚焦測試／型別編譯，finally 還原。函式以空實作消去行為；型別與原生 command 入口以移除既有名稱連結驗編譯。原始記錄在 `/private/tmp/permission-ablation.json`，逐輪 stdout 在 `/private/tmp/permission-ablation-*.log`。

兩個初輪仍綠的項目都已補會紅的測試後保留：
- 共用 ensure Promise：四觀察者先被 query 去重，原測試未直接觸及 auto/manual ensure 同時等待；補兩者同時呼叫、只有一筆 invoke、第二個仍在等待。Pinia action 會包裝回傳 Promise，因此檢查等待與單一 invoke 語意。
- 發布世代：補 receiver 尚存活時已失效的世代不可發布。後續 barrier 實驗證明單靠世代／deadline 不足，最終用 rendezvous 確認接收；send 失敗守衛在這個新協定下有具體生產者（receiver 已 timeout 並離開），保留並以失敗發布測試驗證。

| 元素 | 拿掉後結果 |
|---|---|
| ensure | 測試失敗 |
| refresh | 測試失敗 |
| refreshVisible | 測試失敗 |
| subscribe | 測試失敗 |
| openSettings | 測試失敗 |
| useAccessibilityPermission | 測試失敗 |
| usePermissionHealth | 測試失敗 |
| act | 測試失敗 |
| 單一在途查詢 | 測試失敗 |
| 共用 ensure Promise | 仍綠 |
| 自動恢復失敗抑制 | 測試失敗 |
| 手動 retry 重置 | 測試失敗 |
| 只在 AX/input 改變重置 | 測試失敗 |
| 原生 hidden 判斷 | 測試失敗 |
| 第一個訂閱者啟動 | 測試失敗 |
| 最後訂閱者停止 | 測試失敗 |
| 自動補建條件 | 測試失敗 |
| 成功前不回 ready | 測試失敗 |
| AX deny 計數 | 測試失敗 |
| restricted 不給按鈕 | 測試失敗 |
| notApplicable 不給按鈕 | 測試失敗 |
| 監聽問題列 | 測試失敗 |
| Rust windows_microphone | 測試失敗 |
| Rust ready | 測試失敗 |
| Rust ensure | 測試失敗 |
| Rust ensure_with_timeout | 測試失敗 |
| Rust publish | 測試失敗 |
| Rust take_current | 測試失敗 |
| Rust finish | 測試失敗 |
| Rust fail | 測試失敗 |
| 健康 tap 沿用 | 測試失敗 |
| 發布世代守衛 | 仍綠 |
| 清理世代守衛 | 測試失敗 |
| 世代逾時失效 | 測試失敗 |
| Windows 僅 Deny | 測試失敗 |
| 共用 ensure Promise 補測後 | 測試失敗 |
| 發布世代守衛 補測後 | 測試失敗 |
| 麥克風訊息函式 | 測試失敗 |
| denied 專用訊息 | 測試失敗 |
| HUD 查詢失敗保留原錯誤 | 測試失敗 |
| TS 型別 PermissionState | 編譯／型別失敗 |
| TS 型別 PermissionStatus | 編譯／型別失敗 |
| Rust 型別 PermissionState | 編譯／型別失敗 |
| Rust 型別 PermissionStatus | 編譯／型別失敗 |
| Rust 型別 State | 編譯／型別失敗 |
| Rust 型別 Slot | 編譯／型別失敗 |
| Rust 型別 Ticket | 編譯／型別失敗 |
| Rust 函式移除 get_permission_status | 編譯／型別失敗 |
| Rust 函式移除 ensure_input_monitors | 編譯／型別失敗 |
| Rust 函式移除 open_privacy_settings | 編譯／型別失敗 |
| Rust 函式移除 microphone_status | 編譯／型別失敗 |
| Rust 函式移除 stop | 編譯／型別失敗 |
| Rust 函式移除 disabled | 編譯／型別失敗 |
| 共用 ensure Promise 最終補測 | 測試失敗 |
| 聚合 ensure_pair | 測試失敗 |
| 全部 ready 才成功 | 測試失敗 |
| 聚合錯誤原因 | 測試失敗 |
| 逾時立即失效世代 | 測試失敗 |
| correction 入口補建 | 測試失敗 |
| tap ticket 新參數 | 編譯／型別失敗 |
| 智慧字典定位 | 測試失敗 |
| 成功恢復不封鎖下次補建 | 測試失敗 |
| 觀察者 fresh revision 守衛 | 測試失敗 |
| 成功查詢 revision 發布 | 測試失敗 |
| timeout caller invalidate 前的 deadline 守衛（已移除的 deadline 試作） | 測試失敗 |
| HUD start await epoch guard | 測試失敗 |
| HUD empty await epoch guard | 測試失敗 |
| HUD hallucination await epoch guard | 測試失敗 |
| 缺 hotkey 時重置 lost-keyup 瞬時態 | 測試失敗 |
| correction 補建後才 start 協調 | 測試失敗 |
| HUD start 冗餘 isAborted 子條件 | 仍綠 |
| HUD empty 冗餘 isAborted 子條件 | 仍綠 |
| HUD hallucination 冗餘 isAborted 子條件 | 仍綠 |
| Rust authoritative ready 清除舊恢復錯誤 | 測試失敗 |
| rendezvous 必須 receiver 實際接收才成功 | 測試失敗 |
| rendezvous send 失敗不得發布 | 測試失敗 |
| timeout 先drop receiver才取發布鎖 | 測試失敗 |

型別／新參數對照：PermissionState、PermissionStatus、State、Slot、Ticket 拿掉皆編譯失敗；TapSlot／TapTicket 是 CFRunLoop 的別名，wrapper 的 ticket 參數移除編譯失敗。既有 active/onGranted 參數沿用。新增 retry 參數由手動 retry 消融；revision／rendezvous 接收／新 flow epoch 由複查修復消融；deadline 已移除；pane/row/原錯誤/denied 訊息參數由目的地與 HUD 測試驗證；世代/timeout/start callback/handle/message 由 Rust lifecycle 測試驗證。

原生必要性未驗：macOS AX/CG/AVFoundation API 的 OS 真值、兩個 tap 的實際 enable/disabled 事件、CFRunLoop stop、Windows RegGetValueW 的 HKCU 實值／REG_SZ 錯型別分支，均有明確 OS 生產者且規格明列，保留並交實機／Windows CI 驗。原生命令入口移除會編譯失敗，只證明接線，不能當原生行為驗收。

代決：HUD 新增等待點只保留 recordingEpoch 守衛。唯一 isAborted=true 生產者是 handleEscapeAbort，該路徑必同時遞增 recordingEpoch，無獨立生產者；三個 isAborted 子條件逐一移除仍綠，保持刪除。既有其他 await 不動。

代決：timeout 完成協定改 zero-capacity rendezvous，取代已證偽的 deadline 方案，沒有新增 pending/accepted 狀態機。send 失敗檢查對應真實 timeout receiver，消融會紅；保留。刪除項目：deadline 及其剩餘時間機制；finish 沿用 take_current，避免重複世代清理分支。未建議改核准規格。

## 未驗證事項

- macOS 簽署版 TCC、同 PID 撤權／補權後真正收到按鍵與詞庫只新增一次，尚未實機驗證。
- 原生主視窗 hide/focus 與系統設定導向，僅有 mocked Tauri 可見性與元件測試，未啟動實際 SayIt 或完成畫面截圖驗收。
- Windows cfg 區塊不在 macOS cargo check 的編譯範圍；需 Windows CI 和四種麥克風開關組合實機驗收。已對照本機 windows 0.61 RegGetValueW 簽名，但不是 Windows 編譯通過。
- 兩份 manual 文件已寫可執行步驟與待填記錄；沒有冒稱已取得原生／社群測試結果。
- 獨立實作複查由主控另派，本紀錄不是 review gate 放行。

## 改動檔案

- `.claude/rules/ipc.md`
- `src-tauri/src/lib.rs`
- `src-tauri/src/plugins/hotkey_listener.rs`
- `src-tauri/src/plugins/keyboard_monitor.rs`
- `src-tauri/src/plugins/mod.rs`
- `src/MainApp.vue`
- `src/components/SidebarStatus.vue`
- `src/composables/useAccessibilityPermission.ts`
- `src/i18n/locales/en.json`
- `src/i18n/locales/ja.json`
- `src/i18n/locales/ko.json`
- `src/i18n/locales/zh-CN.json`
- `src/i18n/locales/zh-TW.json`
- `src/stores/useVoiceFlowStore.ts`
- `src/views/DictionaryView.vue`
- `src/views/SettingsView.vue`
- `tests/component/AccessibilityGuide.test.ts`
- `tests/component/OnboardingDialog.test.ts`
- `tests/component/OnboardingModals.test.ts`
- `tests/component/SettingsViewTabs.test.ts`
- `tests/component/SidebarStatus.test.ts`
- `tests/component/i18n-smoke.test.ts`
- `tests/unit/accessibility-permission.test.ts`
- `tests/unit/use-voice-flow-store.test.ts`
- `src-tauri/src/plugins/permission_health.rs`
- `src/stores/usePermissionStatusStore.ts`
- `src/composables/usePermissionHealth.ts`
- `src/components/PermissionHealthCard.vue`
- `src/lib/microphonePermission.ts`
- `tests/component/PermissionHealthCard.test.ts`
- `tests/unit/permission-native-wiring.test.ts`
- `tests/manual/macos-permission-health.md`
- `tests/manual/windows-microphone.md`

最終檢查收據：`/private/tmp/permission-{eslint,typecheck,vitest,check,clippy,rust}-final.log`。所有檢查 exit code 均為 0；原生／Windows 實機驗收仍未執行。

## 獨立複查收斂

三個乾淨 context、唯讀 reviewer 分別檢查 diff、分支邊界與計畫符合度；finding 由主控獨立核對，再交未參與該輪審查的實作者修復。修後另以全新 context 複查；最終同步交接與前端錯誤清除再經一位新 context reviewer 確認，未發現 blocking correctness finding。

已修：首次查詢略過／失敗後引導卡住、逾時晚發布遺失 tap handle、舊 HUD 查詢影響新錄音、補建時殘留按鍵態、correction 入口欠缺 Rust 行為測試、原生補建成功後殘留失敗提示。

未採納的兩項 MED 建議與理由：
- 聚合恢復必須兩秒內完成：計畫明定「每次建立」兩秒，兩個 tap 各自有此等待上限，未要求整體呼叫兩秒；不自行改核准契約。
- 側欄額外保留 Groq 轉錄金鑰警示：本卡新側欄依核准權限／學詞條件計數，AI 列明定目前 AI 服務金鑰；額外新增轉錄金鑰計數不在本卡範圍。錄音流程既有缺轉錄金鑰錯誤維持。若需要擴充健康卡，另開產品範圍。

結論：程式與自動測試 GO；macOS 簽署版、原生 UI／焦點與 Windows CI／實機尚未驗證，不作發版放行證明。

## 修復批 1

更新：2026-12-03。依本次 11 條 finding 就地修復，未 stage、commit、push；前文「移除啟動提示」「不納入 Groq」「隱藏不輪詢」與 GO 結論以本段為準。本段只交付修復與驗證證據，不代表重新通過完整實作閘。

### Finding 對應

| Finding | 修復 | 對應檢查 |
|---|---|---|
| 1 | MainApp 啟動直接 refresh；focus 與 visibilitychange 重新判斷引導，卸載解除訂閱 | OnboardingModals：isVisible=false 啟動仍查、之後顯示引導；兩種可見事件、訂閱清理 |
| 2 | 還原帶 prompt 的 AX helper；macOS startup 專用入口先提示、再共用 ensure；只有啟動失敗且 hotkey 未就緒送原 hotkey:error payload，恢復不送 | Rust startup_failure_emits_only_when_hotkey_is_missing：失敗 payload、成功不送、僅 correction 失敗不送；permission-native-wiring：prompt、啟動與恢復接線 |
| 3 | get_permission_status 直接呼叫靜默 AXIsProcessTrusted；原有會記 info 的函式與其他呼叫點保留 | permission-native-wiring：查詢不呼叫舊函式 |
| 4 | AX denied 查詢時停止兩個 slot，使 ready=false 且下次 ensure 可補建 | Rust revoked_permission_stops_both_slots_and_allows_rebuild；另檢查查詢連到兩個 stop |
| 5 | ensure_input_monitors、start_correction_monitor 改 command(async)，參數、command 名、回傳皆不變 | permission-native-wiring、vue-tsc、Rust clippy/test；限定 IPC reviewer 核對 Tauri macro 排程 |
| 6 | 可見每 2 秒；隱藏有未就緒項每 10 秒查，必要時 ensure；全部就緒停止 IPC。保留既有恢復失敗抑制契約 | accessibility-permission：9 種未就緒條件、10 秒邊界、補建與全部就緒停止；規格已標 2026-12-03 代決 |
| 7 | Groq 轉錄金鑰獨立列入計數；缺金鑰與鑰匙圈失敗分開提示，導向一般設定 Groq 欄位 | PermissionHealthCard：五語系逐一驗名稱、缺少／error 文案、狀態、計數、目的地；規格表同步 |
| 8 | 刪除三個孤兒 key 與 MainApp 無法攔到錯誤的外層 try/catch | rg 確認無正式引用；五語系無孤兒 key 斷言；既有查詢錯誤測試持續通過 |
| 9 | zh-CN 智慧字典名稱使用 settings.smartDictionary.title 的相同文字 | PermissionHealthCard：兩個詞彙相等 |
| 10 | 側欄 await 路由與 nextTick，再對權限卡 scrollIntoView | SidebarStatus：目的地與 scrollIntoView({block: center}) 斷言 |
| 11 | Windows cmd 設定 CREATE_NO_WINDOW；平台 import 留在 cfg 區塊內 | permission-native-wiring：creation_flags、command 參數不含 cfg；Windows 編譯／實機未驗 |

保留 reinitialize_hotkey_listener 與 open_accessibility_settings commands。隱藏時的失敗重試仍遵循原規格：查詢持續，ensure 失敗後須 AX/input 狀態改變或手動重試；貼上前 Rust ensure 不受此限。這批沒有擴張成每 10 秒無條件重建失敗 tap。

### 本批改動檔案

- Rust：src-tauri/src/lib.rs、plugins/hotkey_listener.rs、plugins/keyboard_monitor.rs、plugins/permission_health.rs。
- 前端：src/MainApp.vue、src/components/SidebarStatus.vue、src/composables/usePermissionHealth.ts、src/stores/usePermissionStatusStore.ts。
- 五語系：src/i18n/locales/{zh-TW,zh-CN,en,ja,ko}.json。
- 測試：tests/component/{OnboardingModals,SidebarStatus,PermissionHealthCard}.test.ts、tests/unit/{accessibility-permission,permission-native-wiring}.test.ts。
- 文件：.claude/rules/ipc.md、docs/plan-permission-health.md、本報告。

### 獨立檢視與未驗證項目

依 IPC 規則另派乾淨 context 的唯讀 tauri_reviewer，限定本批 IPC 無 correctness finding。不是完整實作閘，也沒有以自審冒充放行。

未驗：macOS 簽署版啟動系統提示、實際主視窗顯示／焦點、同 PID 撤權補權後真實 tap／按鍵／學詞；Windows cfg 編譯及不閃主控台的實機行為；視覺截圖。Rust slot 測試證明 handle 清除與補建，不證明 TCC 真值；source wiring 測試只證明接線與屬性，不能替代原生 runtime 驗收。

### 指令結果與消融

所有下列指令 exit code 0。收據：/private/tmp/repair-{eslint,typecheck,vitest,clippy,rust}-final.log。

| 指令 | 結果 |
|---|---|
| corepack pnpm --config.verify-deps-before-run=false exec eslint . | 0 errors；既有 use-voice-flow-store.test.ts:291 any warning 1 個 |
| corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit | 通過 |
| corepack pnpm --config.verify-deps-before-run=false test | 79 files；1256 passed、1 skipped |
| cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings && cargo test | clippy 通過；210 passed、0 failed |
| git diff --check | 通過 |
| jq -e . src/i18n/locales/*.json | 通過 |
| 五語系遞迴 key 集合比較 | 各 562 keys，集合一致 |

有效消融共 52 次；每輪保存原檔、拿掉元素、跑聚焦 Vitest 或 Rust 測試／編譯，finally 還原。執行前先跑同組基準，確定為綠。原始記錄：/private/tmp/permission-repair-ablation.json、/private/tmp/permission-repair-extra-ablation.json；逐輪輸出位於同前綴加編號的 .log。

作廢紀錄：首輪測試追加腳本誤用前一個檔案的變數，造成 PermissionHealthCard 測試檔錯置及非綠基準；該輪不納入 52 次證據。修正後保留原有卡片案例並新增五語系 Groq／孤兒 key 斷言，重建全綠基準再執行有效輪。首輪仍綠的隱藏計時更新與 Groq 狀態已補精確斷言，有效輪均轉紅。

| 元素 | 拿掉後結果 |
|---|---|
| 啟動查詢不受可見性限制 | 測試失敗 |
| 可見時重跑判斷 | 測試失敗 |
| focus 訂閱 | 測試失敗 |
| focus 清理 | 測試失敗 |
| visibilitychange 訂閱 | 測試失敗 |
| visibilitychange 清理 | 測試失敗 |
| 靜默查詢 AX | 測試失敗 |
| denied 停止分支 | 測試失敗 |
| 撤權停止 run_loop_ref.stop() | 測試失敗 |
| 撤權停止 tap.stop() | 測試失敗 |
| 啟動專屬入口 | 測試失敗 |
| 啟動 prompt | 測試失敗 |
| prompt 僅缺權限時觸發 | 測試失敗 |
| 啟動事件發送 | 測試失敗 |
| 啟動錯誤才送事件 | 測試失敗 |
| 只有 hotkey 未就緒才送事件 | 測試失敗 |
| 啟動事件 payload 錯誤訊息 | 測試失敗 |
| ensure_input_monitors 背景 command | 測試失敗 |
| start_correction_monitor 背景 command | 測試失敗 |
| isVisible 原生視窗檢查 | 測試失敗 |
| isVisible document 檢查 | 測試失敗 |
| 可見輪詢分支 | 測試失敗 |
| 隱藏十秒間隔 | 測試失敗 |
| 隱藏查詢節奏更新 | 測試失敗 |
| 隱藏查詢 pending 守衛 | 測試失敗 |
| 隱藏 monitors 未就緒 | 測試失敗 |
| 隱藏未取得狀態 | 測試失敗 |
| 隱藏 denied 計入項目 | 測試失敗 |
| 隱藏 isSmartDictionaryEnabled | 測試失敗 |
| 隱藏 hasApiKey | 測試失敗 |
| 隱藏 hasLlmApiKey | 測試失敗 |
| 隱藏鑰匙圈錯誤 groq | 測試失敗 |
| 隱藏鑰匙圈錯誤 [settings.selectedLlmProviderId] | 測試失敗 |
| Groq 錯誤狀態 | 測試失敗 |
| Groq 缺金鑰狀態 | 測試失敗 |
| Groq 計數 | 測試失敗 |
| Groq 目的地 | 測試失敗 |
| 側欄捲到權限卡 | 測試失敗 |
| Windows 無主控台 | 測試失敗 |
| Slot stop 清 handle | 測試失敗 |
| 啟動事件協調函式 | 測試失敗 |
| prompt helper 連結 | 編譯失敗 |
| startup result 參數 | 編譯失敗 |
| startup ready 參數 | 編譯失敗 |
| startup emit 參數 | 編譯失敗 |
| 可見查詢更新隱藏計時 | 測試失敗 |
| isVisible helper | 測試失敗 |
| sidebar open helper | 測試失敗 |
| 隱藏 denied accessibility | 測試失敗 |
| 隱藏 denied inputMonitoring | 測試失敗 |
| 隱藏 denied microphone | 測試失敗 |
| prompt 系統呼叫 | 測試失敗 |
| start_input_monitors 內重複 macOS cfg 區塊 | 仍綠；外層函式已限 macOS，保持刪除 |

原生屬性、系統呼叫與啟動／停止接線中，靜態檢查轉紅只證明原始碼連結受測；Rust helper 的事件 payload、slot 清除與補建另有行為測試。沒有把 source assertion 宣稱為原生 UI／TCC 驗收。

結論：本修復批的自動檢查通過，可以交回主控進行獨立 re-review。未通過或執行完整實作閘，不建議直接 commit／發版。

## 修復批 2

日期：2026-12-03。僅處理 MED-1，就地修改，未 stage／commit。

焦點與 visibilitychange 改為直接重新查詢並更新 showAccessibilityGuide，不再增加共享 trigger、不重設 permissionChecked。完整的等待權限／模態判斷流程只由 onboardingState 的初始值與變更觸發；原有取消舊輪檢查的清理保留。事件查詢前後沿用 onboarding 完成與遷移提示的限制，避免系統查詢等待期間重開 onboarding 後寫入一般引導顯示狀態。

本批只改三檔：src/MainApp.vue、tests/component/OnboardingModals.test.ts、本報告。工作樹原有其他變更保留，沒有修改 Rust、側欄、共用權限 store 或語系。

### 修前紅、修後綠

先新增測試、保留修前 MainApp 執行；之後以最終測試再次換回保存的修前 MainApp 確認，最後還原本批修正。

| 驗證 | 修前 | 修後 |
|---|---|---|
| 升級／手動更新／自動安裝 × focus／visibilitychange（6 案） | 全紅：查詢未完成時原 DOM 節點 isConnected 已為 false | 全綠：查詢等待及完成後均維持同一 DOM 節點 |
| 輔助使用引導的重新初始化中／失敗（2 案） | 全紅：focus 查詢等待時原 DOM 節點已離開文件 | 全綠：同一元件 uid 與 DOM 節點保留，兩種訊息在等待及完成後持續存在 |
| 既有隱藏啟動→顯示主視窗、AX denied→引導出現 | 通過 | 通過 |
| OnboardingModals 全檔 | 8 failed、21 passed；exit 1 | 29 passed；exit 0 |

測試以未完成的 Promise 固定查詢等待區間，不依賴查詢瞬間完成。引導測試使用實際 AccessibilityGuide 與共用權限 store 的 ensure 流程，透過拒絕 Promise 產生失敗狀態，沒有以 stub 替代引導。元件實例比較使用 uid，避免測試工具包裝的公開 vm proxy 影響比較。

### 指令結果

| 指令 | 結果 |
|---|---|
| corepack pnpm --config.verify-deps-before-run=false exec vitest run tests/component/OnboardingModals.test.ts | 修前 exit 1；修後 exit 0，29 passed |
| corepack pnpm --config.verify-deps-before-run=false exec eslint . | exit 0；0 errors，既有 tests/unit/use-voice-flow-store.test.ts:291 的 any warning 1 個 |
| corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit | exit 0 |
| corepack pnpm --config.verify-deps-before-run=false test | exit 0；79 files passed，1264 passed、1 skipped |
| git diff --check | exit 0 |

收據：/private/tmp/permission-repair2/{red-final,green-final,eslint,typecheck,vitest}.log。修改前的三份檔案亦保存在相同目錄，供核對本批增量；MainApp.before.vue 是修前基準。

追溯：事件回呼與 watcher 拆分對應 MED-1；新增測試對應指定的三項驗收；本節對應追加報告要求。未執行實際 SayIt 視窗切換／畫面截圖或原生 TCC 驗收，本批的保留實例與不閃爍證據限元件測試。交回主控進行獨立 re-review，未以自我檢查宣稱完整實作閘放行。
