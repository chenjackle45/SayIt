# 錄音最長 10 分鐘實作報告

更新：2026-12-03。Mac＋iOS 已完成規格全文與 R3 驗收細節的實作，最終獨立程式審查 GO。實機驗收仍待執行，尚未發版。

- [x] Mac 實作、五語系、自動測試及全部指定檢查。
- [x] iOS 實作、檔案上傳、待重送與自動測試。
- [x] 逐項消融與審查修復。
- [x] 實機清單：`tests/manual/recording-10min.md`（全數待實測）。

依據 `docs/plan-recording-10min.md` 全文及 R3 GO 段，先完成 Mac 全部檢查才修改 iOS；後續審查修復再跑相關全檢。未改 `docs/plan-vocab-cleanup.md`。沒有 stage、commit、push、送審、部署、真實 Groq 呼叫或讀取真實金鑰。
起始三份未追蹤文件均保留：`docs/ios-third-cut-implementation.html`、`docs/plan-recording-10min.md`、`docs/reports/mac-bundle-id-migration.html`。

## 最終結果

| 檢查 | 最終結果 |
|---|---|
| ESLint 全專案／vue-tsc | exit 0；ESLint 僅原有測試 any 警告 1 |
| Vitest | 1,289 通過、1 skipped |
| Clippy／Rust | exit 0；212 測試通過 |
| 五語系 JSON／diff 格式 | exit 0 |
| iOS xcodegen | exit 0 |
| 指定原樣 build-for-testing | exit 65：預設 DerivedData 目錄無寫權 |
| 同命令僅加暫存 DerivedData | TEST BUILD SUCCEEDED |
| WebAudio Node | 24／24 通過 |
| macOS Shared XCTest | 139／140 通過；1 項既有 backup flag 失敗，HEAD 原版同樣失敗 |
| iOS Simulator 執行 | CoreSimulatorService Code 61／無可用 destination，無法執行 |
| 最終獨立覆核 | Mac 11、Rust 1、Swift 25 定向測試通過；GO，無阻塞 finding |

Mac 與 JS 使用共用 `tests/fixtures/recording-resample.json`，44.1／48 kHz、600 秒、不對齊 chunk、9,600,000 樣本與 WAV header，以及 1 kHz 衰減 ≤1 dB／12 kHz ≥30 dB 均有自動驗證。完整裝置驗收未完成，不能把編譯或 macOS XCTest 說成 iPhone 實測。

## Mac 實作、指令與消融

狀態：實作完成；最終指定全檢皆 exit 0，working tree 已穩定且最終 fresh review GO。未 commit／push。沒有改 iOS、計畫或 cleanup。

### 行為

- 以實際收到的樣本封住 600 秒；到時 emit 並重設熱鍵鎖存。停止時固定產生 16 kHz mono Int16 WAV。
- 前端以錄音世代阻擋到時／放鍵雙停止；到時提示在 transcribe invoke 已發出後才發出。9:30 起 HUD 顯示剩餘秒數。
- 存檔失敗不轉錄，保留同一段 WAV，開放滑鼠互動及重存／放棄；存檔進行時按鈕停用，ESC 可取消但保持開始鎖至 IPC 收束；待重存與恢復後送出期間都防止新錄音／模式切換覆寫。
- 取消後舊 restore／stop IPC 回覆不得修改下一輪；首次／重存 save pending 時 ESC 會取消，成功或失敗晚回均不送出、不貼上、不復活 pending 狀態。
- 缺金鑰、語音編輯 API 失敗、貼上失敗均保存帶原音訊路徑的 failed 歷史。

### 全檢

最終完整日誌 `/tmp/mac10-checks.log`，每條都有 COMMAND 與 EXIT。
- `corepack pnpm --config.verify-deps-before-run=false exec eslint .`：0，只有既有 use-voice-flow-store 測試的 any warning。
- `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit`：0。
- `corepack pnpm --config.verify-deps-before-run=false test`：0；81 files，1289 passed、1 skipped。
- 五語系 `jq -e .`：0。
- `cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings`：0。
- `cd src-tauri && cargo test`：0；212/212 通過（移除一項獨立測 cap 測試，改由正式共用到時處理的連動測試涵蓋）。

### 測試證據

- R3 從真實 hotkey／recording 事件 listener 進入：第一次 stop Promise 未完成時發第二事件，time-first／release-first 各 stop、save、transcribe 一次。
- Hold／Toggle：A 首次 save 失敗 → 重存 pending 禁重複重存／放棄 → 重存成功但詞庫仍 pending → start／stop／mode-toggle 均不覆寫 A → 送出與歷史路徑均為 A，終態後才能 B。
- 首次／重存 save pending × 成功／失敗的 ESC 四案均 HTTP 0、paste 0、failed 歷史 0；取消後保存回覆前 Hold／Toggle／mode-toggle 仍鎖，回覆後可新錄；舊 restore／stop 回覆晚到 B 兩案另覆蓋。
- 共同向量 `tests/fixtures/recording-resample.json`：44.1／48 kHz × 1／12 kHz；每組不對齊 chunk 累積 600 秒，經正式 stop 共用的 encode_recording_wav，輸出精確 9,600,000 樣本與 19,200,044 bytes WAV，1 kHz 衰減≤1 dB、12 kHz≥30 dB，header mono/16k/16-bit。
- Rust 正式 callback 使用 append_recording_samples；連動測試以實際 HotkeyListenerState 驗封住、should_stop、reset、具名 time-limit 事件恰一次，以及後續 Toggle action=start。只有事件對外傳輸注入測試 sink；未驅動真實 macOS EventTap 或 OS emit。
- App mounted 測試確認原因文字、重存／放棄按鈕觸發，進行中兩按鈕停用；NotchHud mounted 測倒數界線與到時提示。

### 消融

流程與 UI 在 `/tmp/mac10-ablation` 隔離副本逐項修改實際來源並跑針對性 Vitest。Rust 從實際來源抽取函式到 rustc 測試 harness，保留相同 fixture 但縮為 1 秒驗濾波與 WAV；完整 600 秒基準由上述 cargo test 驗證。這些不是實機／音訊裝置驗收。

| 元素 | 拿掉後結果 | 處置／必要性 |
|---|---|---|
| stop世代守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-0.log |
| stop世代鎖存 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-1.log |
| 待重存阻擋開始 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-2.log |
| 重存恢復進行鎖 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-3.log |
| 模式切換pending守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-4.log |
| 模式切換重存後守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-5.log |
| 舊 Escape 存檔中守門 | 舊測試紅，但測試把取消誤定義為送出 | 已刪除並以末輪四案覆蓋，不列必要性證據 |
| 重存互斥 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-7.log |
| 放棄inflight守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-8.log |
| 存檔中狀態 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-9.log |
| 存檔中狀態清除 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-10.log |
| 記憶體狀態標記 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-11.log |
| 記憶體狀態清除 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-12.log |
| 錯誤保持畫面 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-13.log |
| 編輯失敗歷史 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-14.log |
| 貼上失敗歷史 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-15.log |
| 到時提示 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-16.log |
| 缺key錯誤原因 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-17.log |
| 放棄解除阻擋 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-18.log |
| restore等待後世代守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-19.log |
| stop等待後世代守門 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-20.log |
| 錯誤原因插值 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-21.log |
| 放棄終態 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ablation-22.log |
| HUD倒數 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-0.log |
| HUD到時提示 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-1.log |
| 重存提示顯示 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-2.log |
| 重存按鈕 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-3.log |
| 放棄按鈕 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-4.log |
| 存檔中停用重存 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-5.log |
| 存檔中停用放棄 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-6.log |
| 重存函式 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-7.log |
| 到時事件入口 | 測試紅（exit 1） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-ui-ablation-8.log |
| cap最後塊截斷 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-1.log |
| cap只報到時一次 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-2.log |
| 16k直通分支 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-3.log |
| 低通濾波 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-4.log |
| sinc零點分支 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-5.log |
| startup索引守門 | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-6.log |
| 係數正規化 | 仍綠（exit 0） | 已刪；AC 未要求；無時間／空間複雜度影響；/tmp/mac10-rust-ablation-7.log |
| 輸出round | 仍綠（exit 0） | 已刪；AC 未要求；無時間／空間複雜度影響；/tmp/mac10-rust-ablation-8.log |
| 輸出clamp | 仍綠（exit 0） | 已刪；AC 未要求；無時間／空間複雜度影響；/tmp/mac10-rust-ablation-9.log |
| 固定16kWAV | 測試紅（exit 101） | 保留；對應事件／狀態／濾波或 WAV 斷言失敗；/tmp/mac10-rust-ablation-10.log |
| 舊 Escape hasUnsaved 守門 | 仍綠 | 已刪；pending error 原有 early-return 已涵蓋，最終存檔中 ESC 改為記住取消，非忽略 |
| discard 專用 Promise resolver／saved 布林／isAborted 設定 | 刪除後全流程 116 項仍綠 | 已刪；沒有規格要求，取消 pending closure 後沒有可恢復的生產者；原 pending Promise 可被 GC |

Rust 刪除的三項：權重 normalization 未被通帶規格要求；round 未被量化規格要求；clamp 與 Rust float→Int16 cast 的飽和行為重複。JS 側由主控同步。沒有刪 25 MB 原有防線。

### 最後一輪修復與增量消融

- 修正先前把 save pending 時 ESC 忽略的錯誤。ESC 現會取消、清除重存入口；開始與模式切換仍依 isSavingRecording 保持鎖定到原 IPC 收束；成功／失敗分支先比對原錄音世代，因此不得復活已取消的 A。
- 明確取消後，已寫出的未記歷史 WAV 沿用既有清理策略；沒有新增刪檔 IPC、狀態檔或持久狀態。
- 消融刪去取消 finally 的 resolve 與 Promise 後新增世代檢查：兩者拿掉四案仍綠，AC 不要求；取消後 pendingSave 已清除，暫停的內部 Promise 與 closure 沒有根引用，可由 GC 釋放。
- 末輪 Rust 將原獨立 cap helper 合併為正式收音 callback 共用的到時處理；移除實際共用處理內 emit 或 reset 均讓測試行為失敗。沒有以手動 reset 的獨立測試冒充正式機制驗證。

| 增量元素 | 拿掉後結果 | 處置／證據 |
|---|---|---|
| 重存error允許ESC | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-0.log |
| 取消時清pending畫面 | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-1.log |
| 取消時清重存入口 | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-2.log |
| 取消後待存檔鎖開始 | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-3.log |
| 取消後待存檔鎖mode | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-4.log |
| save成功晚回守門 | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-5.log |
| save失敗晚回守門 | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-6.log |
| 取消後finally解Promise | 仍綠，已刪（exit 0） | /tmp/mac10-esc-ablation-7.log |
| Promise後世代守門 | 仍綠，已刪（exit 0） | /tmp/mac10-esc-ablation-8.log |
| 存檔中不重複stop | 測試紅，保留（exit 1） | /tmp/mac10-esc-ablation-9.log |
| 正式hook送到時事件 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-1.log |
| 正式hook重設熱鍵 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-2.log |
| 正式hook停止收樣本 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-3.log |
| 正式hook單次守門 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-4.log |
| 正式hook截斷 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-5.log |
| 正式hook事件名稱 | 測試紅，保留（exit 101） | /tmp/mac10-hook-ablation-6.log |

Rust 增量消融 harness 抽取主工作樹實際 hook、reset 方法及同一連動測試；以最小 shared-state 容器隔離編譯，baseline 綠，所有故障均為測試紅而非編譯失敗。完整 cargo test 另以真實專案 HotkeyListenerState 執行相同連動測試。

### 修改檔案

- `.claude/rules/ipc.md`
- `src-tauri/src/plugins/audio_recorder.rs`
- `src-tauri/src/plugins/hotkey_listener.rs`（僅新增本卡測試）
- `src/App.vue`
- `src/components/NotchHud.vue`
- `src/composables/useTauriEvents.ts`
- `src/stores/useVoiceFlowStore.ts`
- `src/i18n/locales/{zh-TW,zh-CN,en,ja,ko}.json`
- `tests/unit/use-voice-flow-store.test.ts`
- `tests/unit/recording-locales.test.ts`
- `tests/component/App.test.ts`
- `tests/component/NotchHud.test.ts`
- `tests/fixtures/recording-resample.json`

已照派工還原 6 個純格式污染檔（lib、hotkey_listener 原格式、keyboard_monitor、logging、permission_health、transcription）；其後 hotkey_listener 只有新增測試。其他既存／主控文件不動。

### 未驗收

Mac 實機 10 分鐘自停／Groq 收檔、真實不支援 16 kHz 的裝置、HUD 原生視窗點擊／截圖、熱鍵 EventTap、實機記憶體。自動測試不能替代這些結果。

## iOS 實作、指令與消融

已實作規格全文及 R3；僅變更 ios/**。未 stage、commit、push、送審、操作實機、讀真實金鑰或打真實 Groq。

### 結果與範圍

- WebAudio 預設 AudioContext，與 Mac 相同 63-tap Hamming sinc、6 kHz cutoff、採樣相位；保留跨 chunk ring 與計數。沒有 normalization／round。Int16 轉換前保留 clamp（削波／FIR ringing 的真實 producer；移除測試紅）。送 native 固定 16 kHz。
- native 每塊 PCM 立即追加 App Group recordings/<UUID>.pcm，不累積整段 Data、不另存狀態檔。成功寫入才計數；最後一塊只接收剩餘完整樣本；只有 9,600,000 樣本可 timeLimit 送出。
- 手動停止／確實錄滿送出；中斷／寫檔失敗保存；明確取消／放棄刪除。恢復只看 PCM 檔長，待重送不自動 HTTP／插字。
- RecordingSession.upload 是 controller 真正共用的手動停止／到時／重送／授權／transport orchestration，使用 fromFile URLSessionUploadTask；單次與資源 timeout 120 秒、沒有自動重試。
- PCM 分塊 65,536 bytes 組 WAV header＋multipart 暫存檔；request 沒有 httpBody。保留 25 MB 防線。HTTP 200 仍保留 PCM，直到 insertText 返回才刪 PCM 與對應 multipart。
- 所有失敗、撤同意、撤 Full Access、缺 key、401、收鍵盤都保留音訊；只清超過一天的 multipart，PCM 永不自動刪。新 recording 使用新 UUID，pending 守門阻止開啟第二段。
- 待重送列在語音／打字模式都可見，顯示分鐘／秒與重送／放棄；mic 與 respeakSelection 的 UI 與入口都封住。9:30 起倒數。自動送出提示只在成功建立並 resume upload task 後顯示。
- App Group recording-memory.log 記錄 os_proc_available_memory()：開始、每 10 秒、組包前／後、上傳開始；不是恢復狀態檔，不含錄音／文字內容。
- App Settings／README 衝突文案已同步；版本 1.0.2 build 3，xcodegen 更新兩份 plist 與 project。

### 獨立 review MED 修復

首塊寫入／建立失敗沒有完整 PCM，舊 lastError 卻會停用 mic。修成只有「掃描 pending 失敗」的 isRecoveryBlocked 鎖住；一般建立／首塊寫入失敗在同一 Session 可重錄。新 begin 清掉舊顯示錯誤。含完整樣本仍由 audioURL 鎖住，讀取 pending 失敗仍保守鎖住。另修正 FileHandle 部分寫入後 throw：preserve 收束按真實檔長重讀完整樣本，不能只看成功追加計數決定是否丟掉 URL；這只用來恢復 pending，失敗結束不變成自動送出。

回歸：首塊 out-of-space → finish failure → canBegin true → 同物件新錄成功；建立失敗 → 移除檔案障礙 → 同物件新錄成功；pending 讀失敗鎖住與成功恢復解鎖；已有完整樣本不可被兩個開始入口覆寫；首塊 4 bytes 先落盤 2 bytes 再 throw → HTTP 0、pendingDuration=0 可見、雙入口阻擋且磁碟只有一個 PCM。

### 命令與驗證

| 命令／範圍 | 結果 | 證據 |
|---|---|---|
| cd ios && xcodegen generate | exit 0 | /private/tmp/sayit-10min-xcodegen.log |
| 使用者逐字 xcodebuild build-for-testing -project SayIt.xcodeproj -scheme SayIt -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox' | exit 65，default DerivedData 無寫權 | /private/tmp/sayit-10min-user-build.log |
| 同命令加 -derivedDataPath /private/tmp/sayit-10min-derived | TEST BUILD SUCCEEDED；MED 修後再次成功 | /private/tmp/sayit-10min-user-build-final.log |
| zsh /private/tmp/sayit-10min-formal-test.sh（macOS XCTest，Shared/*.swift＋全部 *Tests.swift） | 140 tests，139 pass／1 既有 failure | /private/tmp/sayit-10min-swift-final.log |
| 原 HEAD LocalRecords.swift＋LocalRecordsTests.swift 獨立編成 bundle 單跑既有失敗 | 同樣 1 fail：isExcludedFromBackup Optional(false) != Optional(true) | /private/tmp/sayit-10min-head-baseline.log；原始檔在 /private/tmp/sayit-10min-head-baseline/ |
| 真正 URLSessionUploadTask＋URLProtocol 的 RecordingUploadTests | 8/8 pass | /private/tmp/sayit-10min-transport-final.log |
| node --test ios/Tests/web-audio-capture.test.cjs | 24/24 pass（含 44.1／48 kHz 各 600 秒不對齊 chunk exact 9,600,000，量化／FIR／clipping） | /private/tmp/sayit-10min-node-quick.log（實際執行所有 24 個案例，600 秒案例各約 16 秒） |
| native swiftc -typecheck -target arm64-apple-ios17.0-simulator，Shared＋Keyboard | exit 0 | /private/tmp/sayit-10min-native-typecheck.log |
| xcrun simctl list devices available | exit 1；CoreSimulatorService Code 61 Connection refused／simdiskimaged unavailable | /private/tmp/sayit-10min-simctl.log |
| xcodebuild test-without-building … -destination 'platform=iOS Simulator,name=iPhone 17' -destination-timeout 5 | exit 70；沒有可用 destination | /private/tmp/sayit-10min-simulator-test.log |
| git diff --check -- ios | exit 0 | 主控可直接重驗 |

macOS XCTest 與 build-for-testing 不代表 UIKit／WebKit／App Group 跨程序或實機驗收。

### 消融實驗

所有消融均在 /private/tmp 隔離副本執行；不改主工作樹。主批正式來源與測試皆凍結，基準 76/76 通過。Shared 測試用正式來源與 7 個相關測試類別，最終副本先 baseline green 再逐項刪除／替換。compile-red 與 test-red 分開記錄。JS 副本只略過兩個 600 秒長向量來加速消融，完整原版長向量已通過。native 參數／函式以真正 iOS SDK typecheck 驗移除後不可編譯，不冒稱已跑 UIKit runtime。

移除仍綠且沒有現實 producer 的項目已刪：recover 的 id 守衛、finish 的 lastError 守衛。前者正式只有 viewWillAppear 呼叫且離開已 preserve；後者寫入失敗不增加 count，加上結束原因已不可能誤當錄滿。證據仍留 /private/tmp/sayit-10min-ablation/recover-id-guard.log 與 finish-write-error.log。

另外兩項仍綠已刪：新 PCM 的 withoutOverwriting 選項（新 UUID 加 pending 守門，沒有同 UUID 覆寫 producer）；新 recordings 資料夾的 backup metadata 設定（AC／Tasks 未要求，既有 records 資料夾不動）。

原先 append UUID 守衛消融綠，是重寫測試時漏掉原本的舊 bridge 訊息案例。已補 old chunk → 新 recording started → 舊 chunk 不得污染新 PCM；新消融必紅，保留這個既有守衛。

共 97 項：38 項 compile-red、55 項 test-red、4 項仍綠已刪；逐項表在文末。

### 未驗證

- 沒有可用 Simulator，UIKit pending 列真實排版、mic／respeak enabled 外觀、WebKit 真實節點／音訊 session、宿主 insertText 等 runtime 未驗。
- Full Access 撤回／重開、真 App Group 跨程序、上傳時鍵盤被殺、實機 Groq 成功與文字完整，仍需 founder 實機。
- Release 未接 Xcode 的 1／5／10 分鐘實際 footprint、Jetsam、記憶體 log 數值，仍需實機；這次只建立量測接線。
- 既有 LocalRecords backup flag 測試在目前 sandbox 失敗，HEAD 原版相同；未修改該功能或測試，不以跳過方式假報全綠。

### 消融逐項結果

| 元素 | 移除後結果 | 證據 |
|---|---|---|
| session-init | compile-red | /private/tmp/sayit-10min-ablation/session-init.log |
| session-recover | compile-red | /private/tmp/sayit-10min-ablation/session-recover.log |
| session-upload | compile-red | /private/tmp/sayit-10min-ablation/session-upload.log |
| session-preserve | compile-red | /private/tmp/sayit-10min-ablation/session-preserve.log |
| session-removeAudio | compile-red | /private/tmp/sayit-10min-ablation/session-removeAudio.log |
| session-samples | compile-red | /private/tmp/sayit-10min-ablation/session-samples.log |
| session-appendFile | compile-red | /private/tmp/sayit-10min-ablation/session-appendFile.log |
| wav-header | compile-red | /private/tmp/sayit-10min-ablation/wav-header.log |
| multipart-prefix | compile-red | /private/tmp/sayit-10min-ablation/multipart-prefix.log |
| upload-file | compile-red | /private/tmp/sayit-10min-ablation/upload-file.log |
| network-config | compile-red | /private/tmp/sayit-10min-ablation/network-config.log |
| pending-title | compile-red | /private/tmp/sayit-10min-ablation/pending-title.log |
| countdown | compile-red | /private/tmp/sayit-10min-ablation/countdown.log |
| pending-canBegin | test-red | /private/tmp/sayit-10min-ablation/pending-canBegin.log |
| exact-limit | test-red | /private/tmp/sayit-10min-ablation/exact-limit.log |
| pending-state-branch | test-red | /private/tmp/sayit-10min-ablation/pending-state-branch.log |
| pending-nonempty | test-red | /private/tmp/sayit-10min-ablation/pending-nonempty.log |
| stale-temp-cleanup | test-red | /private/tmp/sayit-10min-ablation/stale-temp-cleanup.log |
| recover-complete-samples | test-red | /private/tmp/sayit-10min-ablation/recover-complete-samples.log |
| start-pending-guard | test-red | /private/tmp/sayit-10min-ablation/start-pending-guard.log |
| chunk-started-guard | test-red | /private/tmp/sayit-10min-ablation/chunk-started-guard.log |
| chunk-id-guard | test-red | /private/tmp/sayit-10min-ablation/chunk-id-guard.log |
| last-chunk-truncation | test-red | /private/tmp/sayit-10min-ablation/last-chunk-truncation.log |
| disk-append | test-red | /private/tmp/sayit-10min-ablation/disk-append.log |
| count-after-write | test-red | /private/tmp/sayit-10min-ablation/count-after-write.log |
| finish-duplicate-guard | test-red | /private/tmp/sayit-10min-ablation/finish-duplicate-guard.log |
| finish-explicit-cancel | test-red | /private/tmp/sayit-10min-ablation/finish-explicit-cancel.log |
| finish-exact-timeLimit | test-red | /private/tmp/sayit-10min-ablation/finish-exact-timeLimit.log |
| upload-fullaccess | test-red | /private/tmp/sayit-10min-ablation/upload-fullaccess.log |
| upload-consent | test-red | /private/tmp/sayit-10min-ablation/upload-consent.log |
| upload-key | test-red | /private/tmp/sayit-10min-ablation/upload-key.log |
| upload-catch-preserve | test-red | /private/tmp/sayit-10min-ablation/upload-catch-preserve.log |
| upload-task-resume | test-red | /private/tmp/sayit-10min-ablation/upload-task-resume.log |
| http200-pcm-retention | test-red | /private/tmp/sayit-10min-ablation/http200-pcm-retention.log |
| delivery-delete-order | test-red | /private/tmp/sayit-10min-ablation/delivery-delete-order.log |
| delivery-delete | test-red | /private/tmp/sayit-10min-ablation/delivery-delete.log |
| retry-generation | test-red | /private/tmp/sayit-10min-ablation/retry-generation.log |
| retry-always-pending | test-red | /private/tmp/sayit-10min-ablation/retry-always-pending.log |
| preserve-generation | test-red | /private/tmp/sayit-10min-ablation/preserve-generation.log |
| 25mb-limit | test-red | /private/tmp/sayit-10min-ablation/25mb-limit.log |
| partial-sample-floor | test-red | /private/tmp/sayit-10min-ablation/partial-sample-floor.log |
| request-120s | test-red | /private/tmp/sayit-10min-ablation/request-120s.log |
| resource-120s | test-red | /private/tmp/sayit-10min-ablation/resource-120s.log |
| network-request-120s | test-red | /private/tmp/sayit-10min-ablation/network-request-120s.log |
| init-directory | compile-red | /private/tmp/sayit-10min-param-ablation/init-directory.log |
| init-writeChunk | compile-red | /private/tmp/sayit-10min-param-ablation/init-writeChunk.log |
| recover-now | compile-red | /private/tmp/sayit-10min-param-ablation/recover-now.log |
| upload-reason | compile-red | /private/tmp/sayit-10min-param-ablation/upload-reason.log |
| upload-fullAccess-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-fullAccess-param.log |
| upload-read-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-read-param.log |
| upload-network-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-network-param.log |
| upload-snapshot-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-snapshot-param.log |
| upload-stage-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-stage-param.log |
| upload-completion-param | compile-red | /private/tmp/sayit-10min-param-ablation/upload-completion-param.log |
| header-bytes-param | compile-red | /private/tmp/sayit-10min-param-ablation/header-bytes-param.log |
| header-rate-param | compile-red | /private/tmp/sayit-10min-param-ablation/header-rate-param.log |
| multipart-prefix-boundary | compile-red | /private/tmp/sayit-10min-param-ablation/multipart-prefix-boundary.log |
| multipart-prefix-snapshot | compile-red | /private/tmp/sayit-10min-param-ablation/multipart-prefix-snapshot.log |
| file-pcm-param | compile-red | /private/tmp/sayit-10min-param-ablation/file-pcm-param.log |
| file-key-param | compile-red | /private/tmp/sayit-10min-param-ablation/file-key-param.log |
| file-boundary-param | compile-red | /private/tmp/sayit-10min-param-ablation/file-boundary-param.log |
| file-snapshot-param | compile-red | /private/tmp/sayit-10min-param-ablation/file-snapshot-param.log |
| pending-seconds-param | compile-red | /private/tmp/sayit-10min-param-ablation/pending-seconds-param.log |
| countdown-seconds-param | compile-red | /private/tmp/sayit-10min-param-ablation/countdown-seconds-param.log |
| surface-pendingDuration-param | compile-red | /private/tmp/sayit-10min-native-ablation/surface-pendingDuration-param.log |
| surface-canBeginRecording-param | compile-red | /private/tmp/sayit-10min-native-ablation/surface-canBeginRecording-param.log |
| controller-upload-reason-param | compile-red | /private/tmp/sayit-10min-native-ablation/controller-upload-reason-param.log |
| memory-stage-param | compile-red | /private/tmp/sayit-10min-native-ablation/memory-stage-param.log |
| memory-logger-func | compile-red | /private/tmp/sayit-10min-native-ablation/memory-logger-func.log |
| FIR-weights | test-red | /private/tmp/sayit-10min-js-ablation/FIR-weights.log |
| FIR-history-ring | test-red | /private/tmp/sayit-10min-js-ablation/FIR-history-ring.log |
| FIR-cross-chunk-phase | test-red | /private/tmp/sayit-10min-js-ablation/FIR-cross-chunk-phase.log |
| FIR-output-phase | test-red | /private/tmp/sayit-10min-js-ablation/FIR-output-phase.log |
| FIR-window | test-red | /private/tmp/sayit-10min-js-ablation/FIR-window.log |
| FIR-cutoff | test-red | /private/tmp/sayit-10min-js-ablation/FIR-cutoff.log |
| output-clamp | test-red | /private/tmp/sayit-10min-js-ablation/output-clamp.log |
| native16k-branch | test-red | /private/tmp/sayit-10min-js-ablation/native16k-branch.log |
| startup-deadline | test-red | /private/tmp/sayit-10min-js-ablation/startup-deadline.log |
| startup-audio-clear | test-red | /private/tmp/sayit-10min-js-ablation/startup-audio-clear.log |
| fixed-output-rate | test-red | /private/tmp/sayit-10min-js-ablation/fixed-output-rate.log |
| chunk-id-guard-new-regression | test-red | /private/tmp/sayit-10min-extra-ablation/chunk-id-guard-new-regression.log |
| recovery-error-message | test-red | /private/tmp/sayit-10min-extra-ablation/recovery-error-message.log |
| creation-error-message | test-red | /private/tmp/sayit-10min-extra-ablation/creation-error-message.log |
| discard-error-message | test-red | /private/tmp/sayit-10min-extra-ablation/discard-error-message.log |
| append-error-message | test-red | /private/tmp/sayit-10min-extra-ablation/append-error-message.log |
| multipart-loop | test-red | /private/tmp/sayit-10min-extra-ablation/multipart-loop.log |
| multipart-file-header | test-red | /private/tmp/sayit-10min-extra-ablation/multipart-file-header.log |
| multipart-file-fields | test-red | /private/tmp/sayit-10min-extra-ablation/multipart-file-fields.log |
| multipart-closing-boundary | test-red | /private/tmp/sayit-10min-extra-ablation/multipart-closing-boundary.log |
| pending-read-lock | test-red | /private/tmp/sayit-10min-recovery-ablation/pending-read-lock.log |
| pending-read-unlock | test-red | /private/tmp/sayit-10min-recovery-ablation/pending-read-unlock.log |
| new-recording-clears-error | test-red | /private/tmp/sayit-10min-recovery-ablation/new-recording-clears-error.log |
| partial-write-file-length | test-red | /private/tmp/sayit-10min-recovery-ablation/partial-write-file-length.log |
| uuid-file-withoutOverwriting | green → 已刪 | /private/tmp/sayit-10min-fileopts-ablation/uuid-file-withoutOverwriting.log |
| recording-backup-attribute | green → 已刪 | /private/tmp/sayit-10min-fileopts-ablation/recording-backup-attribute.log |
| recover-id-guard | green → 已刪 | /private/tmp/sayit-10min-ablation/recover-id-guard.log |
| finish-write-error | green → 已刪 | /private/tmp/sayit-10min-ablation/finish-write-error.log |

統計：97 項；compile-red 只表示刪除破壞呼叫契約，不能當作行為測試證據。仍綠已刪項都未列於 AC／Tasks。

### 變更檔案

- ios/App/Info.plist
- ios/App/SettingsView.swift
- ios/Keyboard/Info.plist
- ios/Keyboard/KeyboardSurface.swift
- ios/Keyboard/KeyboardViewController.swift
- ios/Keyboard/WebAudioCapture.swift
- ios/README.md
- ios/SayIt.xcodeproj/project.pbxproj
- ios/Shared/GroqTranscription.swift
- ios/Shared/KeyboardPresentation.swift
- ios/Shared/RecordingSession.swift
- ios/Tests/GroqTranscriptionTests.swift
- ios/Tests/RecordingSessionTests.swift
- ios/Tests/SelectionRetryTests.swift
- ios/Tests/TextEnhancementTests.swift
- ios/Tests/VoiceFlowTests.swift
- ios/Tests/web-audio-capture.test.cjs
- ios/project.yml
- ios/Tests/RecordingUploadTests.swift

最終 fresh closing review：主控另派 reviewer GO；其另行從最終 source 編譯 Session 17＋Upload 8 測試全綠。

## 獨立審查與處理

- 透過分離 context 的唯讀審查、未參與該輪審查的修復者及修後全新 context 複審收斂。
- Mac 修正重存後 B 覆寫 A、模式切換隱藏救援入口、缺 key 提示退化、未送出先提示，以及首次存檔晚到回覆／ESC 取消競態；補正式到時 hook 的 emit/reset 連動消融。
- iOS 補零樣本建立／寫入失敗可原物件恢復，以及實際 FileHandle 部分落盤後 throw 時仍按檔長恢復 pending、HTTP 0、雙入口封鎖。審查者以限制測試程序檔案大小的實驗證實 partial write 生產者。
- 最後覆核重新編譯最終來源：RecordingSession 17／17、RecordingUpload 8／8；Mac 取消與競態 11 項、Rust 正式 hook 1 項，全部通過。
- 語音編輯失敗已保存原 WAV 路徑與失敗歷史；既有歷史介面禁止編輯紀錄重試，本卡依「不改 Mac 歷史重試介面」保留此既有規格限制。

## 全部本卡變更檔案

- `.claude/rules/ipc.md`
- `docs/reports/recording-10min-implementation.md`
- `ios/App/Info.plist`
- `ios/App/SettingsView.swift`
- `ios/Keyboard/Info.plist`
- `ios/Keyboard/KeyboardSurface.swift`
- `ios/Keyboard/KeyboardViewController.swift`
- `ios/Keyboard/WebAudioCapture.swift`
- `ios/README.md`
- `ios/SayIt.xcodeproj/project.pbxproj`
- `ios/Shared/GroqTranscription.swift`
- `ios/Shared/KeyboardPresentation.swift`
- `ios/Shared/RecordingSession.swift`
- `ios/Tests/GroqTranscriptionTests.swift`
- `ios/Tests/RecordingSessionTests.swift`
- `ios/Tests/RecordingUploadTests.swift`
- `ios/Tests/SelectionRetryTests.swift`
- `ios/Tests/TextEnhancementTests.swift`
- `ios/Tests/VoiceFlowTests.swift`
- `ios/Tests/web-audio-capture.test.cjs`
- `ios/project.yml`
- `src-tauri/src/plugins/audio_recorder.rs`
- `src-tauri/src/plugins/hotkey_listener.rs`
- `src/App.vue`
- `src/components/NotchHud.vue`
- `src/composables/useTauriEvents.ts`
- `src/i18n/locales/en.json`
- `src/i18n/locales/ja.json`
- `src/i18n/locales/ko.json`
- `src/i18n/locales/zh-CN.json`
- `src/i18n/locales/zh-TW.json`
- `src/stores/useVoiceFlowStore.ts`
- `tests/component/App.test.ts`
- `tests/component/NotchHud.test.ts`
- `tests/fixtures/recording-resample.json`
- `tests/manual/recording-10min.md`
- `tests/unit/recording-locales.test.ts`
- `tests/unit/use-voice-flow-store.test.ts`

## 剩餘驗收與交接

需使用者動手：依 `tests/manual/recording-10min.md` 執行 Mac 真實熱鍵／HUD／10 分鐘與不支援 16 kHz 裝置；iPhone Release 的 1／5／10 分鐘、Groq、上傳中收鍵盤、待插入重建、撤 Full Access、跨八天 pending、記憶體／Jetsam。組包前後與上傳開始的記憶體量測接線已加入，沒有實機數值。

助理已完成：實作、測試、消融、獨立審查與報告。不自行 commit、push 或送審。暫存 log 路徑只供此次查核，長期依據為本報告、repo 自動測試與實機驗收清單。

## 修復批 1

更新：2026-12-03。就地修復指定 8 項 MED／LOW，不 commit。工作樹原有上一卡未提交變更；本節只描述這一批增量。未改上傳／轉錄中取消、recordMemory、makeWAV／makeMultipart 去留。

### 修復與紅綠證據

| 項目 | 本批改動 | 驗證 |
|---|---|---|
| 1：44.1 kHz 失真 | 原 63-tap FIR 後，以相鄰兩個濾波值線性插值；JS ring 改 64 點，保留前一點所需的完整歷史，received／emitted 跨 chunk 不重設。48 kHz 整數相位維持原樣 | 共用 fixture 增 3 kHz／40 dB 門檻。修前 Rust 18.22157 dB、JS 18.22145 dB，均紅；修後兩端通過 ≥40 dB。JS 實測 44.1 kHz 43.13815 dB、48 kHz 95.90944 dB。另有兩端共用 48 kHz impulse golden，確認原相位逐點不變 |
| 2：停止阻塞主執行緒 | `stop_recording` 改 `#[command(async)]`，同步函式在 Tauri async runtime 執行；IPC 名稱、參數、結果不變，契約表註記背景執行 | 本機 Tauri 2.10.2／tauri-macros 2.5.4 原始碼確認背景 dispatch；clippy／cargo test 通過。沒有真實桌面 event loop 的計時證據 |
| 3：Toggle 測試重寫判定 | 抽出純函式 `short_press_action`，正式短按入口與自停回歸測試共用 | 反轉正式函式 Start／Stop，原自停測試紅；刪函式／參數為 compile-red。另斷言原鎖存為開時回 Stop |
| 4：HOTKEY_ERROR 蓋掉重存 HUD | 保留原 accessibility 開主視窗、音效與日誌；有記憶體待存音訊時，不 transition、不建立自動隱藏計時器 | Hold／Toggle 兩案：存檔失敗 → hotkey:error → 假時間 10 秒，仍是原存檔失敗訊息、hasUnsavedRecording=true、視窗 hide 未呼叫；修前兩案紅，修後綠。App 元件既有兩按鈕測試通過 |
| 5：空 PCM | preserve 在讀得 0 樣本時實際刪檔，再清 audioURL | `testPreserveRemovesEmptyPCM` 修前檔案仍在而紅，修後綠 |
| 6：已插入誤報待重送 | pendingDuration 排除 inserted，preserve 保留 inserted，避免同物件收鍵盤後又成為 pending | 用 PCM 已被移除造成 removeItem 失敗，驗 lastError 非空、state=inserted、pendingDuration=nil，preserve 後仍 nil；回復原 pending 分支或拿掉 preserve 守衛皆紅 |
| 7：重送暫存檔累積 | 組包前清除同 PCM 前綴且副檔名為 multipart 的舊暫存檔，其他錄音不動 | A.old → A.new，舊 A 消失、新 A 存在、B 原位元組不變；修前紅、修後綠 |
| 8：翻譯字串判斷 | store 在確實錄滿且已啟動轉錄時設定明確旗標，經 App 傳給 HUD；離開轉錄時清除。HUD 依旗標取得當下語系文案 | 旗標 true＋無關訊息仍顯示錄滿；旗標 false＋相同翻譯字串只顯示轉錄中；store 設定／成功後清除、App 傳遞均有斷言，拿掉對應接線會紅 |

獨立實作複查另找出第 1 項新插值在 8 kHz 裝置 fallback 的起點索引溢位。正式生產者是裝置不支援 16 kHz 時採用 default_input_config，沒有最低取樣率限制；未實測特定 8 kHz 裝置或發生頻率。新增測試先重現 `attempt to subtract with overflow`，再將起點前濾波值視為 0（checked_sub）；修後 160 個輸出樣本成功。此守衛確實在第一個輸出觸發，不是臆測硬化。證據：`/private/tmp/repair1/8k-red.log`、`8k-green.log`。

### 指令結果

所有 log 在 `/private/tmp/repair1/`；暫存證據不保證跨清理持續存在，長期依據是 repo 測試與本節。

| 指令 | 結果／log |
|---|---|
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0；0 error、1 既有 no-explicit-any warning（測試第 291 行），`eslint-final.log` |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | exit 0，`tsc-final.log` |
| `corepack pnpm --config.verify-deps-before-run=false test` | 81 files；1290 pass、1 skip，`vitest-final.log` |
| `cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings && cargo test` | clippy exit 0；215/215 tests 通過，`clippy-closing.log`／`cargo-closing.log` |
| `node --test ios/Tests/web-audio-capture.test.cjs` | 27/27 pass，包含 44.1／48 kHz 各 600 秒 exact 9,600,000 樣本、原低頻／高頻門檻、不對齊 chunk 一致性，`node-final.log` |
| `zsh /private/tmp/sayit-10min-formal-test.sh` | macOS Shared XCTest 142/143 pass；唯一失敗為上一卡已以 HEAD 確認的 LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen，`swift-final.log`。本批 Session 19＋Groq 8＝27/27，隔離消融基準亦重編通過 |
| `cd ios && xcodebuild build-for-testing -project SayIt.xcodeproj -scheme SayIt -destination 'generic/platform=iOS Simulator' -derivedDataPath /private/tmp/sayit-10min-derived CODE_SIGNING_ALLOWED=NO OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'` | TEST BUILD SUCCEEDED，`ios-build-final.log` |
| `xcodebuild test-without-building`（同 project／scheme／derivedData，destination=`platform=iOS Simulator,name=iPhone 17`、timeout 5 秒） | 無可用 destination，無法執行 Simulator XCTest，`ios-test.log` |
| `git diff --check` | 通過；沒有 stage、commit、push |

### 消融實驗

表內為本批新增的正式函式／參數／分支／守衛與接線，測試支援程式不作遞迴消融。Swift／JS 在隔離副本重編／執行；Rust／Vue 在完整檢查結束後逐個暫時變異、每次還原，再跑最終正式檢查。compile-red 與行為 test-red 分列，不互相冒充。

| 元素 | 拿掉後結果 | 證據（相對 `/private/tmp/repair1/`） |
|---|---|---|
| Rust 相鄰插值 | test-red，SNR | rust-interpolation.log |
| Rust 前一點 | test-red，SNR | rust-previous-point.log |
| Rust 整數相位分支 | test-red，SNR | rust-fraction-zero.log |
| Rust 輸出相位 | test-red，索引越界 | rust-phase.log |
| Rust filtered 閉包／end 參數 | compile-red | rust-filtered-function.log |
| Rust 起點 checked_sub／零值 | test-red，8 kHz 首點溢位 | 8k-red.log |
| stop_recording 背景 command 註記 | 單元測試仍綠；指定第 2 項明列，保留。已核對正式 macro dispatch；真實主執行緒延遲未驗，不以複製註記的靜態測試冒充行為證據 | rust-async-dispatch.log |
| JS 相鄰插值 | test-red | js-ablation/interpolation.log |
| JS 前一點 | test-red | js-ablation/previous-point.log |
| JS 相位 | test-red | js-ablation/phase.log |
| JS 64 點歷史 | test-red，退回 63 點會覆寫前點所需歷史 | js-ablation/history-64.log |
| JS 前點 i < end 邊界 | test-red，啟動短歷史 | js-ablation/previous-boundary.log |
| JS 整數相位分支 | test-red | js-ablation/fraction-zero.log |
| Toggle 純函式／bool 參數 | compile-red | rust-toggle-function.log／rust-toggle-param.log |
| Toggle 正式 Start／Stop 判定 | test-red | rust-toggle-logic.log |
| HOTKEY_ERROR 記憶體待存守衛 | test-red，10 秒後原訊息／可見性不成立 | vue-hotkey-unsaved.log |
| 錄滿旗標 ref／設定 | test-red | vue-limit-ref.log／vue-limit-set.log |
| 錄滿旗標清除守衛 | 初次仍綠，補成功後 false 斷言再消融為 test-red，保留 | vue-limit-reset.log |
| App 旗標傳遞 | test-red | app-ablation.log |
| HUD 旗標 prop／判斷 | test-red | vue-label-prop.log／vue-label-flag.log |
| 零 PCM 刪除／0 樣本分支 | test-red | swift-ablation/empty-delete.log／empty-guard.log |
| inserted 不回 pending 分支 | test-red | swift-ablation/inserted-pending.log |
| preserve 保留 inserted 守衛 | test-red | swift-ablation/preserve-inserted.log |
| 同段舊 multipart 清理迴圈 | test-red | swift-ablation/old-upload-cleanup.log |
| multipart 副檔名／同段前綴守衛 | test-red（前者避免刪到 PCM；後者避免刪其他段） | swift-ablation/cleanup-extension.log／cleanup-prefix.log |

沒有依消融刪掉現實生產者需要的防線。第 2 項背景 dispatch 的消融仍綠屬明確驗證限制；其他本批正式增量都有 test-red 或 compile-red 證據。

### 範圍、複審與限制

- 計劃與 IPC 唯讀複查未發現其餘阻塞項；實作獨立複查找到 8 kHz 起點溢位，交未參與該輪審查的修復者處理，另以全新 context 重審 GO；複審者另跑 Rust 起點回歸 1 項、JS 相關 6 項通過。
- 第 6 項只解已插入狀態及同物件 preserve 的誤報；若實際 PCM 刪除失敗而仍留在磁碟，工作階段重新建立仍可能 recover 成待重送。未新增狀態檔或擴張交付標記協定，不宣稱跨重建已解。
- macOS Shared XCTest、iOS build-for-testing 不證明 iPhone 上 WebKit、App Group 跨程序、10 分鐘記憶體、真 Groq 或桌面 HUD 不卡頓。這些原生／實機界線維持上一卡驗收清單。
- 本批增量檔案：`.claude/rules/ipc.md`、`src-tauri/src/plugins/audio_recorder.rs`、`src-tauri/src/plugins/hotkey_listener.rs`、`src/stores/useVoiceFlowStore.ts`、`src/App.vue`、`src/components/NotchHud.vue`、`ios/Keyboard/WebAudioCapture.swift`、`ios/Shared/RecordingSession.swift`、`ios/Shared/GroqTranscription.swift`、`ios/Tests/RecordingSessionTests.swift`、`ios/Tests/GroqTranscriptionTests.swift`、`ios/Tests/web-audio-capture.test.cjs`、`tests/fixtures/recording-resample.json`、`tests/unit/use-voice-flow-store.test.ts`、`tests/component/NotchHud.test.ts`、`tests/component/App.test.ts`、本報告。

## 修復批 2

更新：2026-12-03。就地處理重審後指定 3 MED＋1 LOW，不 commit。基準為本輪開始的工作樹內容（另存 `/private/tmp/repair2/baseline/`），不是 HEAD；未改本批以外的既有變更。

### 四項修復與紅綠證據

| 指定項目 | 改動 | 修前紅 → 修後綠 |
|---|---|---|
| 1：低取樣率反摺 | Rust／JS 截止皆改 `min(6000, 0.45 × rate)`。實測只改 cutoff 仍因升取樣的線性插值衰減 −2.42 dB，故低於 16 kHz 時直接算小數相位 sinc FIR；44.1／48 kHz 保留原路徑 | 8 kHz、振幅 0.25、3 kHz：Rust 修前 +3.59868 dB、JS +3.59795 dB 均紅（`rust-red.log`／`js-red.log`）；最終 Rust +0.10321 dB、JS +0.10248 dB，均在 ±1 dB。兩端另驗 8 kHz 3 kHz SNR ≥40 dB，JS 驗啟動期有效樣本；既有 44.1／48 kHz 音質、相位、600 秒樣本數測試通過 |
| 2：錄音鎖範圍 | `guard.take()` 成功後立即 `drop(guard)`，再通知停止、join、取樣與編碼 | 正式 command 與測試共用 stop_recording_inner 實際 body。測試讓收音 worker 等待結束，在 stop 的 join 尚未返回時 try_lock 同一 recording mutex（start／preview 取鎖處）；移除 drop 後斷言「join 仍持有錄音鎖」紅，還原後綠（`lock-red.log`／`lock-green.log`）。因此此鎖不再橫跨 join／encode；真實麥克風／桌面延遲未量測，世代守門未改 |
| 3：已插入刪檔失敗無出口 | 已插入仍可開始；begin 先用既有 removeAudio 重試刪除，刪除失敗也允許新錄音；成功建立新段時清舊復原阻擋旗標。手動驗收補重建後仍可能 pending／重複插入的限制 | `testInsertedRemoveFailureStillHasExit` 先因 canBegin／begin／舊檔殘留而紅（`swift-red.log`），修後綠。另驗重試刪除仍失敗、preserve 讀檔失敗後仍可開始，以及新段取消後可再錄。獨立複查找到最後一個旗標殘留序列，另位修復者先紅再以成功 begin 清旗標修復 |
| 4：熱鍵測試沒覆蓋原子翻轉 | 共用函式接收 AtomicBool，將 fetch_xor 與短按 Start／Stop 判定整體納入；正式入口、測試均呼叫 | 正式共用函式改成 load，測試因鎖存未翻轉而紅（`hotkey-load.log`），還原後綠；測試依序驗 Start／on、Stop／off |

代決：只改 cutoff 無法達成指定 RMS 門檻，因此低率升取樣採小數相位 FIR；若要移除此分支，須另選能通過 ±1 dB 且保留音質的升取樣方法。未改錄音時限、上傳或插入協定。

### 指令結果

證據目錄：`/private/tmp/repair2/`。暫存 log 不保證長期保留；本節與 repo 測試為持續可查依據。

| 指令 | 結果 |
|---|---|
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0，0 error、1 既有 no-explicit-any warning；`eslint.log` |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | exit 0；`tsc.log` |
| `corepack pnpm --config.verify-deps-before-run=false test` | 81 files、1290 pass、1 skip；`vitest.log` |
| `cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings && cargo test` | exit 0；clippy 通過，最終 Rust 217/217 pass（`clippy-closing.log`／`cargo-closing.log`） |
| 鎖範圍回歸新增前 `cargo test --manifest-path src-tauri/Cargo.toml` | 216/216 pass；`cargo-final.log` |
| `node --test ios/Tests/web-audio-capture.test.cjs` | 29/29 pass；`node-final.log` |
| `zsh /private/tmp/sayit-10min-formal-test.sh` | macOS Shared XCTest 145 項，144 pass；唯一失敗為既有 LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen。本批 RecordingSessionTests 21/21 pass；`final.log` |
| iOS `xcodebuild build-for-testing` | 最終正式檔 TEST BUILD SUCCEEDED；`ios-build-closing.log` |
| iOS `xcodebuild test-without-building` | 無 iPhone 17 Simulator destination／無可用 runtime，無法跑 Simulator XCTest；`ios-test.log` |
| `git diff --check` | exit 0；未 stage、commit、push |

build-for-testing 使用 `-project ios/SayIt.xcodeproj -scheme SayIt -destination 'generic/platform=iOS Simulator' -derivedDataPath /private/tmp/sayit-10min-derived CODE_SIGNING_ALLOWED=NO OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'`。macOS Shared XCTest 不是 iPhone／WebKit／App Group 跨程序驗收；既有實機清單維持待驗。

### 消融實驗

僅對本批相對開工基準的正式增量逐項變異，每次還原；測試支援函式不作遞迴消融。test-red 與 compile-red 分列。Swift 全套有既有失敗，因此以本批測試是否新增失敗判定，沒有只看 process exit。

| 元素 | 拿掉後結果／處置 | 證據（相對證據目錄） |
|---|---|---|
| Rust／JS cutoff 上限 min | test-red，8 kHz RMS；保留 | `rust-cutoff.log`／`js-cutoff.log` |
| Rust／JS 低率小數相位 FIR 分支 | test-red，回到線性插值的 RMS 衰減；保留 | `rust-fractional-fir.log`／`js-fractional-fir.log` |
| Rust／JS 小數相位位移 | test-red，8 kHz SNR；保留 | `rust-low-phase.log`／`js-low-phase.log` |
| Rust／JS 低率 FIR 啟動索引界限 | Rust 索引越界；JS 啟動輸出無效，test-red；保留。現實生產者為每次低率錄音首塊 | `rust-low-start-bound.log`／`js-low-start-bound.log` |
| Rust／JS 低率 sinc 零點分支 | test-red，整數相位產生 NaN／零輸出；保留。8 kHz 每隔一個輸出就有整數相位 | `rust-fir-zero.log`／`js-fir-zero.log` |
| 新低率 FIR 的 Hamming window | 兩端 RMS／SNR 仍綠；AC／Tasks 未列，保持刪除；原 44.1／48 kHz window 未動 | `rust-low-window.log`／`js-low-window.log` |
| stop_recording 提早 drop | 原有 216 項仍綠，依明列任務補正式 body 共用鎖等待測試；移除後 test-red，保留 | `rust-lock-drop.log`、`lock-red.log`／`lock-green.log` |
| stop_recording_inner 函式／state 參數 | 各自移除皆 compile-red；正式 command 與測試唯一共用實際停止流程，保留 | `stop-helper.log`／`stop-helper-param.log` |
| inserted 開始放行 | test-red，要求的 canBegin／begin 斷言失敗；保留 | `swift-can-begin.log`、`swift-preserve-red.log` |
| begin 重試清理舊檔 | test-red，開始後舊 PCM 仍在；保留 | `swift-cleanup-retry.log` |
| begin 新增 inserted 清理守衛 | 本批測試仍綠；保持刪除。canBegin 已涵蓋可進入形狀，removeAudio 既有 nil 守衛仍在 | `swift-cleanup-guard.log` |
| 成功新 begin 清復原阻擋旗標 | test-red，新段 cancel 後 canBegin／再次 begin 失敗；保留 | `red.log`／`green.log`／`ablation.log`（還原後 `final.log`） |
| 共用 hotkey 函式／AtomicBool 參數 | 各自移除皆 compile-red；保留 | `hotkey-function.log`／`hotkey-param.log` |
| 共用 hotkey 的 fetch_xor | 改 load 為 test-red；保留 | `hotkey-load.log` |

### 範圍核對與複查

本批只改八檔：兩個 Rust plugin、WebAudioCapture.swift、RecordingSession.swift、RecordingSessionTests.swift、web-audio-capture.test.cjs、tests/manual/recording-10min.md、本報告。每個改動塊均對應上述四項；無 Git 提交。

獨立唯讀首輪發現一項 MED（成功開始後取消仍受舊旗標阻擋），交未參與該輪的修復者修復；修後全新 context 獨立唯讀重審 GO，未發現新的 correctness regression、範圍外改動或可刪機制 finding；重審另重跑 Rust RMS／SNR 與 JS 29 項通過。沒有以自審冒充獨立閘門。

## 隱私修復（2026-12-03）

本批只處理使用者指定三條；就地修改，未 stage／commit／push。證據目錄：`/private/tmp/sayit-privacy/`。

### 改動與需求追溯

| 指定項目 | 正式修改與驗收 |
|---|---|
| 1：recordings 排除備份 | `RecordingSession.begin` 建立／確認資料夾後，以及 `recover` 確認既有資料夾時，都透過 `excludeFromBackup` 設資料夾本身 `isExcludedFromBackup = true`。新建、既有目錄、重新恢復皆測。 |
| 2：PCM／multipart 保護 | `RecordingSession.begin` 與 `GroqTranscription.makeUpload` 的空檔建立指定 `.completeFileProtectionUnlessOpen`。測試實讀兩種檔案的 `.protectionKey == .completeUnlessOpen`，並確認正式 append 的位元組及同一開啟 FileHandle 的連續追加。既有逐塊開啟、追加、關閉 FileHandle 流程不變。 |
| 3：主 App 刪除全部 | 主 App 原本委派的 `LocalRecordStore.deleteAll` 先刪同一容器 `recordings/` 的所有 `.pcm`／`.multipart`，再刪文字記錄；沿用既有刪除錯誤回報。`recover` 在目前檔案已不存在時清 audioURL／sampleCount；同一 controller 再出現與重建 session 的 pendingDuration 都為 nil，canBegin 為 true。測試亦涵蓋不同 UUID、孤兒 multipart、從未錄音、無關副檔名保留。 |

代決：刪除入口／擴充既有 Shared store 的 deleteAll、保留 AppModel 原委派／讓測試直接覆蓋正式刪除操作，少一個新 API／若要移回 AppModel，可搬回同一操作並補 AppModel 的 iOS 測試依賴。

沒有新增撤回同意刪錄音、PCM 自動到期、保護等級遷移或錄音狀態檔。既有超過一天 multipart 清理未改。

### 修前紅、修後綠

- 動工先加入測試與尚未接線的測試接點：`red.log`，三個新增案例共 9 條斷言失敗；完整 Shared 另有一條既有備份屬性失敗。
- 最終測試再以修前行為重跑：`final-baseline-red.log`，保留僅供編譯的注入接點，移除本批行為修復，LocalRecords.swift 使用開工 HEAD 原檔；34 項中同三案例共 9 條斷言失敗。
- 正式最終版：`focused-final.log`，RecordingSessionTests 21＋RecordingUploadTests 13＝34/34 通過。
- 消融補測發現完整 URL 的 `/var`／`/private/var` 別名會把同一檔案誤判不存在（音檔位置與時長兩條斷言紅）；正式改為在同資料夾列舉結果中比對檔名，避免切換到殘留的舊 PCM。該測試現已綠。

### 指令結果與驗證界線

| 指令 | 結果／證據 |
|---|---|
| `cd ios && xcodegen generate` | exit 0；`xcodegen.log` |
| `xcodebuild build-for-testing -project ios/SayIt.xcodeproj -scheme SayIt -destination 'generic/platform=iOS Simulator' -derivedDataPath /private/tmp/sayit-10min-derived CODE_SIGNING_ALLOWED=NO OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'` | TEST BUILD SUCCEEDED；`final-build.log` |
| `zsh /private/tmp/sayit-privacy/test.sh`（Shared/*.swift＋全部 *Tests.swift，macOS XCTest） | 150 項，149 pass／1 既有 failure；`final-all.log`。失敗仍為 LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen 的 Optional(false) != Optional(true)，與修前相同；未列全綠。 |
| `zsh /private/tmp/sayit-privacy/focused.sh` | 34/34 pass；`focused-final.log` |
| `node --test ios/Tests/web-audio-capture.test.cjs` | 29/29 pass；`web-audio.log` |
| `git diff --check` | exit 0 |

macOS 實際可讀回 FileProtectionType；因此未改用僅檢查寫入 options 的替代測試。備份排除則在本機以正式 API 設 true 後仍讀回 false（`backup.swift`）；macOS 測試注入 `setResourceValues`，斷言傳入資料夾正確、值為 true、每次建立／確認存在都呼叫。iOS 的真實 isExcludedFromBackup 屬性斷言已加入並通過 build-for-testing 編譯，但未執行 Simulator XCTest；獨立複查亦確認 CoreSimulator 在本沙箱不可用。這些結果不證明 iPhone 備份或鎖屏後實際寫入／上傳；open-handle 測試只證明開啟期間連續追加與內容，裝置鎖定行為仍需實機驗收。

### 消融實驗

以最終正式 Shared 副本逐項變異，測試使用本批正式 XCTest，未改正式檔；每次獨立編譯與執行。測試支援程式不作遞迴消融；下列 log 均在證據目錄，完整結果見 `ablation.tsv`。

| 元素 | 拿掉後結果／處置 |
|---|---|
| begin 的排除備份呼叫 | test-red；保留（backup-begin.log） |
| recover 的排除備份呼叫 | test-red；保留（backup-recover.log） |
| isExcludedFromBackup=true | 改 false 為 test-red；保留（backup-true.log） |
| excludeFromBackup 裡的設定 API 呼叫 | test-red；保留（backup-api-call.log） |
| excludeFromBackup 函式／directory 參數 | 各自 compile-red；保留（backup-function.log／backup-function-parameter.log） |
| setResourceValues 注入參數／儲存屬性 | 各自 compile-red；保留（backup-injection-parameter.log／backup-property.log） |
| 預設 setResourceValues 的真實 URL API 呼叫 | macOS 仍綠：本機備份屬性不可驗，注入測試驗證上層傳參；需求明列，保留。iOS 已補真屬性斷言、尚未執行，標 native-unverified（backup-default-api.log），不宣稱實測紅。 |
| PCM 的保護 options | test-red；保留（pcm-protection.log） |
| multipart 的保護 options | test-red；保留（multipart-protection.log） |
| recover 清除失效快取分支 | test-red；保留（recover-cache-branch.log） |
| 僅在檔名不存在時清快取的判斷 | 初輪仍綠；查到現實生產者：inserted 刪檔失敗仍允許 begin 新 PCM，留下舊段。補目前段 FFFF／殘留段 000 的測試後 test-red；保留（recover-cache-membership.log）。頻率未量測。 |
| 清 audioURL／清 sampleCount | 各自 test-red；保留（recover-cache-url.log／recover-cache-count.log） |
| deleteAll 的錄音刪除操作 | test-red；保留（delete-all-audio.log） |
| recordings 不存在的分支 | test-red；真實生產者是從未錄過音的使用者，保留（delete-directory-guard.log） |
| pcm／multipart 各自的篩選條件 | 各自 test-red；保留（delete-pcm.log／delete-multipart.log） |
| 整個副檔名篩選 | test-red，無關檔案被刪；保留（delete-filter.log） |

### 複查與檔案狀態

計劃閘指出必須測同一 session 的恢復，納入後 GO。三份乾淨 context 唯讀實作複查均 GO；兩份獨立重跑錄音測試，當時 33/33 通過。補消融測試抓出 URL 別名問題後，修正的最終版本再以全新 context 唯讀重審 GO，獨立重跑 34/34 通過。未以自審替代獨立閘門。

本批五檔：ios/Shared/RecordingSession.swift、ios/Shared/GroqTranscription.swift、ios/Shared/LocalRecords.swift、ios/Tests/RecordingUploadTests.swift、本報告。每個正式改動塊分別對應指定 1／2／3；新增測試與本節對應其驗證要求。工作樹原有兩個未追蹤 HTML 未修改；未 stage／commit／push。
