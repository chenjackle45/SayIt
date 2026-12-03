# SayIt Mac 清理詞庫實作報告

建立／更新：2026-12-03（本次開始時間 17:07:11，Asia/Taipei）。

已完成副檔名規則＋AI 片段兩組；common 僅驗證格式，不採用、不顯示。最終測試 1359 passed／1 skipped，型別與 lint 通過。要使用者確認：無；Mac 實機驗收仍待執行。

## 範圍與行為

- 工具列新增「整理詞庫」。目前 AI 整理服務無金鑰時停用並顯示設定引導；每次請求重新從既有金鑰讀取入口取得該服務的金鑰，缺少或讀取錯誤不打 API、不增加呼叫次數。
- 候選只含 AI 詞；排除手動詞、改正次數 ≥2、資料庫存在 applied 配對、全庫有大小寫同名詞（含 Unicode）。
- README.md 等固定清單副檔名先列本機規則組；Node.js 不命中。規則詞不送 API。
- 送出前完整列出實送 AI 詞、服務、模型、詞數、預估次數。詞單與服務／模型固定於本次對話框；每批 100 詞，重試只處理未完成批次。
- 仍要求模型回傳 {"common":[],"fragment":[]}，嚴格驗證兩欄皆為字串陣列。缺欄位、型別錯誤、非 JSON、非 2xx、網路失敗均為未完成；合法空陣列才表示成功零候選。僅採用本批 fragment，過濾越界並去重。
- 呼叫計數包含失敗與重試；不寫 api_usage。temperature 透過既有 provider adapter 傳 0；Gemini 不送，OpenAI 推理模型與新版 Anthropic 的既有不支援溫度處理保持原 adapter 行為。
- 結果只顯示副檔名與 AI 片段，每列權重／原因／勾選框；預設不勾。沿用 shadcn-vue、lucide、語意色彩。
- 刪除逐詞呼叫既有 snapshot API；清理用的 optional entry 在同一 DELETE 檢查詞名、來源、改正次數與 applied 配對，並以讀取時全詞集合比對防止 Unicode 同名在讀寫間出現。競態時跳過該詞，不算成功刪除。
- 部分刪除失敗仍回傳已刪的快照並顯示錯誤，toast 可復原。復原逐詞進行；同名衝突跳過並列出詞名，其他詞繼續；非衝突錯誤獨立顯示，不誤報全成功。
- 五語系同步；views 經 store，不新增直接 import lib。未改 50 詞文案、排序、名額或收件匣語意；沒有 Rust／migration。

代決：檢查途中 HUD 可更新候選／刪除當下以原子條件重檢，保護已變成排除對象的詞／生產者是既有 HUD 改正、改名及配對套用操作，條件會在 DELETE 時生效／若要變更須改清理專用 snapshot 條件與交錯測試。

## 本次檔案

| 檔案 | 變更與對應需求 |
|---|---|
| src/lib/vocabularyCleanup.ts | 共同排除、副檔名規則、嚴格雙欄解析、provider HTTP |
| src/stores/useVocabularyCleanupStore.ts | 固定揭露快照、批次／失敗重試、計次、逐詞刪除與復原 |
| src/stores/useVocabularyStore.ts | 從資料庫查 applied 候選；既有 snapshot DELETE 加清理專用原子條件，收件匣呼叫不變 |
| src/components/vocabulary/VocabularyCleanup.vue | 工具列入口、金鑰引導、揭露、兩組結果、逐詞選取、刪除 toast／復原通知 |
| src/views/DictionaryView.vue | 掛載工具列元件 |
| src/i18n/locales/zh-TW.json、zh-CN.json、en.json、ja.json、ko.json | 各新增同一組 21 個 cleanup 翻譯鍵 |
| tests/unit/vocabulary-cleanup.test.ts | 34 個規則、解析、HTTP、store、批次、重試、錯誤、刪除／復原與複雜度測試 |
| tests/unit/vocabulary-v10-database.test.ts | 新增 7 個清理專用 SQLite 測試；同檔既有完整快照／三狀態配對測試仍通過 |
| tests/component/VocabularyCleanup.test.ts | 4 個真 store 元件測試：無 key、揭露／預設未勾、刪除 toast／undo、忙碌不可關閉 |
| tests/manual/vocab-cleanup.md | Mac 手動驗收步驟及未驗證邊界 |
| docs/demos/vocab-cleanup/index.html | founder 原始 Demo 原樣快照；第 5 段供並排驗收，產品以量測後兩組範圍為準 |
| docs/plan-vocab-cleanup.md | 僅加 repo 內 Demo 參考連結；原有量測段落與本次開工前修改保留 |
| docs/reports/vocab-cleanup-implementation.md | 本報告與逐項消融表 |

開工時已有 docs/plan-vocab-cleanup.md、scripts/vocab-benchmark/run.mjs 的修改，以及量測腳本／測試、其他報告等未追蹤檔案。除計畫新增 Demo 連結外，本次未改它們。未 stage、commit、push。

## 指令結果

| 指令 | 結果 |
|---|---|
| corepack pnpm --config.verify-deps-before-run=false exec eslint . | exit 0；0 errors、1 個既有 warning：tests/unit/use-voice-flow-store.test.ts:291 no-explicit-any |
| corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit | exit 0 |
| corepack pnpm --config.verify-deps-before-run=false test | exit 0；86 files passed；1359 passed／1 skipped（共 1360） |
| corepack pnpm --config.verify-deps-before-run=false exec vitest run tests/unit/vocabulary-cleanup.test.ts tests/unit/vocabulary-v10-database.test.ts tests/component/VocabularyCleanup.test.ts | 最終完整 test 中三檔全過，34＋36＋4＝74 tests |
| jq -e . src/i18n/locales/*.json | exit 0；五份 JSON 合法 |
| git diff --check | exit 0 |
| cargo clippy／cargo test | 未執行；無 Rust 變更 |

測試使用隔離記憶體 SQLite、模擬 HTTP 與金鑰，未讀寫實際使用者詞庫或呼叫付費 API。既有一項 skipped 並未在本卡改動。

## 複查與需求追溯

- 計畫獨立唯讀複查指出：候選凍結後 HUD 將改正次數從 1 增至 2，舊的無條件 snapshot DELETE 會刪掉已受保護詞。已補原子條件；五種交錯操作與刪前已存在 Unicode 同名的 SQLite 測試均通過。
- 獨立實作唯讀複查未確認 HIGH／MED correctness finding；指出元件測試需要等待 Vue 更新，已補 flush，最終完整測試通過。該輪複查未執行實機 UI。
- 規則／四排除 ↔ lib＋SQLite；揭露／API／重試 ↔ cleanup store＋HTTP／元件測試；逐詞快照／衝突 ↔ vocabulary store＋既有 v10＋新增批次測試；UI／五語系 ↔ component＋翻譯；所有本次變更對應上述需求。

## 消融實驗

逐項暫時移除函式、參數、批次型別及新機制／守衛，跑上述三檔聚焦測試；仍綠者再跑 vue-tsc。每輪均恢復基準，未保留消融版本。共 69 個元素、78 次實驗；最終 68 項測試紅、1 項編譯紅。

初次仍綠的 9 項均為規格明列行為（含 toast 訊息）；已補能轉紅的測試再保留。Map／Set 參與候選線性查詢與去重，另有 1000 詞的詞名讀取次數上限（≤4000）及 membership 讀取次數上限；四個索引各自換成逐詞掃描後皆測試紅；不以功能綠燈推論索引多餘。未新增需建議刪改規格的機制。

| 元素 | 拿掉後結果 |
|---|---|
| 函式 buildCleanupCandidates | 測試紅，保留 |
| 參數 buildCleanupCandidates.entries | 測試紅，保留 |
| 參數 buildCleanupCandidates.appliedIds | 測試紅，保留 |
| 函式 parseCleanupResponse | 測試紅，保留 |
| 參數 parseCleanupResponse.content | 測試紅，保留 |
| 參數 parseCleanupResponse.terms | 測試紅，保留 |
| 函式 requestCleanup | 測試紅，保留 |
| 參數 requestCleanup.terms | 測試紅，保留 |
| 參數 requestCleanup.provider | 測試紅，保留 |
| 參數 requestCleanup.model | 測試紅，保留 |
| 參數 requestCleanup.apiKey | 測試紅，保留 |
| 函式 prepare | 測試紅，保留 |
| 函式 run | 測試紅，保留 |
| 函式 removeSelected | 測試紅，保留 |
| 函式 restore | 測試紅，保留 |
| 參數 restore.snapshots | 測試紅，保留 |
| 函式 show | 測試紅，保留 |
| 函式 changeOpen | 測試紅，保留 |
| 參數 changeOpen.value | 測試紅，保留 |
| 函式 select | 測試紅，保留 |
| 參數 select.id | 測試紅，保留 |
| 參數 select.checked | 測試紅，保留 |
| 函式 remove | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| 函式 getCleanupCandidates | 測試紅，保留 |
| 手動詞排除 | 測試紅，保留 |
| 改正次數排除 | 測試紅，保留 |
| applied排除 | 測試紅，保留 |
| 大小寫排除 | 測試紅，保留 |
| 副檔名分組排除 | 測試紅，保留 |
| 雙欄格式驗證 | 測試紅，保留 |
| 越界過濾 | 測試紅，保留 |
| 片段去重 | 測試紅，保留 |
| JSON失敗 | 測試紅，保留 |
| 非2xx | 測試紅，保留 |
| 溫度0 | 測試紅，保留 |
| busy守衛 | 測試紅，保留 |
| 失敗才重試 | 測試紅，保留 |
| 缺金鑰守衛 | 測試紅，保留 |
| 解析未完成 | 測試紅，保留 |
| 呼叫次數 | 測試紅，保留 |
| 100詞分批 | 測試紅，保留 |
| 只刪勾選 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| 有效快照才計數 | 測試紅，保留 |
| 衝突分流 | 測試紅，保留 |
| 刪除錯誤訊息 | 測試紅，保留 |
| batch錯誤訊息 | 測試紅，保留 |
| 刪除清理分支 | 測試紅，保留 |
| 原子改正保護 | 測試紅，保留 |
| 原子來源保護 | 測試紅，保留 |
| 原子applied保護 | 測試紅，保留 |
| 原子改名保護（`AND term = $2`） | 修復批 1 更正：單獨拿掉仍綠；原改名測試同時被集合條件攔下，不能證明此條件必要。已移除重複條件，實際改名另由 manual 來源保護。 |
| 原子集合保護 | 測試紅，保留 |
| Unicode同名保護 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| 金鑰停用 | 測試紅，保留 |
| 預設勾選 | 測試紅，保留 |
| 關閉busy保護 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| 空刪除toast | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| restore衝突提示 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| restore錯誤提示 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| restore成功分支 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| 參數 removeTermWithUndo.cleanupEntry | 測試紅，保留 |
| 批次型別 | 編譯紅，保留 |
| prepare錯誤訊息 | 測試紅，保留 |
| fragment刪除後更新 | 初次仍綠 → 補規格行為測試 → 測試紅，保留 |
| common忽略 | 測試紅，保留 |
| 大小寫計數Map | 移除索引改為逐詞掃描 → 規模測試紅，保留 |
| applied索引 | 移除索引改為逐詞掃描 → 規模測試紅，保留 |
| 副檔名索引 | 移除索引改為逐詞掃描 → 規模測試紅，保留 |
| 批次白名單索引 | 移除索引改為逐詞掃描 → 規模測試紅，保留 |

## 未驗證與交接

- Mac 實機：原生 Tauri HTTP、Keychain、真實服務回應、跨視窗實際操作、toast 體驗未驗證。
- 未做 Demo 與實際畫面並排截圖、最小 720×480 視窗、深淺色與鍵盤焦點驗收；待照 tests/manual/vocab-cleanup.md 執行。元件測試不等於原生畫面驗收。
- 本次未重跑量測或付費分類；只採既定量測結論，不上 common。
- 等你動手：依手動文件在 Mac 測試，尤其最小窗高與自己的候選分組。
- 我自動接手：本次程式／自動測試／消融／報告均已完成；沒有背景作業等待。


## 修復批 1

2026-12-03，開始 17:30:23（Asia/Taipei）。八條 MED／LOW 已修；未 commit、未 stage、未重跑 prepare。修前紅測試與消融日誌在 `/private/tmp/cleanup-fix1/`，不納入 repo。原生 Mac 驗收仍未執行，要使用者確認：無。

### 逐條修補與證據

| finding | 本批改動 | 修前紅 → 修後綠 |
|---|---|---|
| 1 總逾時 | AbortController 訂 60 秒，從 fetch 到 response body 解析皆在計時範圍，finally 清 timer；逾時轉成可讀提示 | 假時鐘 59,999 ms 仍 busy；60,000 ms 修前仍 busy、修後 false／批次未完成並顯示 timeout；重試成功。body 卡住也測到逾時 |
| 2 code fence | 僅移除外層 fence，仍驗雙欄字串陣列 | 合法 fence 修前 null、修後取得片段；fence 內缺欄位仍 null，帶前言也不接受 |
| 3 拒刪詞 | 有快照才移出組別；null 留副檔名／片段列表、取消勾選、累加略過數；toast 五語系 | 修前列表變空，修後兩詞都保留／取消勾選／略過數 2；元件驗證略過數 1 提示，成功刪除仍僅計快照數 |
| 4 common 假綠 | 元件回應含「保留常用詞」common 與另一個「片」fragment，透過真 store.run() 完成 | 更正後測試本來即綠（生產行為原本正確）；消融改採 common 時元件測試紅，確認可抓錯，非以標題缺席充當證明 |
| 5 詞名守衛 | 移除 `AND term = $2` 及其 SQL 參數，重編集合參數序號；更正上方消融列 | 單獨移除仍綠；SQLite 原 36 項仍綠，另加正式改名操作後仍拒刪測試綠。不是修前 bug 重現，屬刪除無獨立必要性的重複機制 |
| 6 量測限制 | 計畫量測結果補 prompt／40 對 100 詞差異；誤報 0 限定量測版 prompt；手動文件補 founder 詞庫逐詞驗 fragment | 文件人工核對通過；未改上線 prompt，未把文件變更假稱紅綠測試 |
| 7 個人路徑 | benefit 改讀 CLEANUP_VOCAB_DB、CLEANUP_BENEFIT_OUT，兩者先驗再讀資料；CLI 缺設定明示變數名 | 修前仍寫個人路徑、缺設定不拒絕；修後指定路徑正確、缺設定不讀 DB 不寫檔、CLI exit 1 並顯示設定原因 |
| 8 文案 | 復原詞名分隔符／逐詞失敗語句走五語系；429 提示服務忙碌、其他 HTTP 提示請重試；英文 deleted／deleteSkipped／estimate 用 vue-i18n 複數形式，預估請求數採中性標籤 | 修前 HTTP 429 與「詞: 訊息」斷言紅，修後綠；五語系訊息與英文 1／2 詞測試綠，英文元件兩詞復原確認使用逗號 |

最初三檔修前測試：10 failed／41 passed，exit 1（red.log）。當時 body 測試因修前尚未傳 signal，得到未定義 signal 的錯誤；主要總逾時測試則明確在 60 秒斷言 busy=false 失敗。修後全部沒有未處理拒絕。測試 HTTP mock 模擬實際 plugin 的 signal abort 拒絕，未發真實 API。

### 刪除詞名守衛的生產者調查

- 查 `src/views/DictionaryView.vue` 編輯操作及 `src/stores/useVocabularyStore.ts` 的 updateTerm：改名與 source='manual' 同一 SQL，來源條件已攔截。
- 查同 store 的 addTerm、addAiSuggestedTerm、recordCorrections、importEntries、restoreTerm：新增／復原使用新列或原快照；改正與匯入沿用既有 term，未找到在同 id 保持 ai 且只換詞名的正常生產路徑。
- 查 `src/lib/database.ts` migration／snapshot trigger 與 `src-tauri/src` 詞庫 SQL：未找到另一個上述改名生產者。
- 頻率：正常操作中「只改 term、仍 ai、同 id」沒有找到；不以任意 SQL 自傷當必要性。讀寫間詞集合異動仍由既有集合比對攔截；原始 raw SQL 改名測試仍綠。
- 未讀正式資料。此處刪的是重複條件，沒有新增守衛，也沒有以尚未驗證的機制取代既有來源／集合條件。

### 檢查結果

| 指令／檢查 | 結果 |
|---|---|
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0；0 errors，1 個既有 no-explicit-any warning（use-voice-flow-store.test.ts:291） |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | exit 0 |
| `corepack pnpm --config.verify-deps-before-run=false test` | exit 0；86 files passed；1375 passed／1 skipped，共 1376 |
| `jq -e . src/i18n/locales/*.json` | exit 0；五語系 JSON 合法 |
| `git diff --check` | exit 0 |
| results 全目錄 SHA-256 對照修前快照 | 2592 檔一致，無增刪修改；未重跑 prepare、未改 results |

量測已完成，腳本後改只影響之後重跑。cleanup-measure.mjs 在 prepare 雜湊清單內，現有 prepare.json 的腳本雜湊將與修改後不符；這是凍結量測與後改腳本的已知差異，刻意不更新凍結結果。所有命令測試的 prepare／結果寫入均為記憶體 mock，CLI 測試只跑缺設定的 benefit。

### 本批消融

每輪只暫改一個元素，跑聚焦三檔並恢復；22 輪中 21 紅、1 綠。未新增生產函式或型別；新 callback、分支、狀態、參數傳遞及訊息組裝如下。詞名 SQL 條件移除則由完整 SQLite 測試驗證仍綠。訊息本身對應 finding，不能因測試未看文案就刪，已補內容斷言。

| 元素 | 拿掉後結果 |
|---|---|
| 外層 fence 剝除 | 測試紅，保留 |
| 60 秒 abort callback 與總計時器 | 測試紅，保留 |
| AbortController 與 signal 傳遞 | 測試紅，保留 |
| 清除計時器 finally | 測試紅，保留 |
| 逾時錯誤分支與文案 | 測試紅，保留 |
| 429 使用者文案分支 | 測試紅，保留 |
| 非429 使用者文案 | 測試紅，保留 |
| 成功快照才移除列表分支 | 測試紅，保留 |
| 略過計數分支 | 測試紅，保留 |
| 刪除時略過計數歸零 | 測試紅，保留 |
| 復原錯誤本地化組裝 | 測試紅，保留 |
| 略過 toast 分支與文案 | 測試紅，保留 |
| 刪除英文複數參數 | 仍綠；顯式複數參數移除，改用 named count 自動選擇 |
| 分隔符本地化 | 測試紅，保留 |
| 詞庫環境變數輸入 | 測試紅，保留 |
| 報告環境變數輸入 | 測試紅，保留 |
| 詞庫缺設定守衛與訊息 | 測試紅，保留 |
| 報告缺設定守衛與訊息 | 測試紅，保留 |
| CLI 缺設定原因分支 | 測試紅，保留 |
| estimate 英文單複數文案 | 測試紅，保留 |
| deleted 英文單複數文案 | 測試紅，保留 |
| common 元件測試有效性 | 測試紅，保留 |

另刪 prepare 的 skippedCount 重置及只驗內部重置的鏡像測試：獨立複查指出沒有可見讀取生產者；唯一 toast 讀取點在 removeSelected 完成後，而該操作已歸零。完整測試仍綠。這不是新增產品契約。

代決：略過計數存放當次刪除狀態，沿用既有快照陣列回傳，不另擴張回傳型別；只供元件刪後 toast 讀取，下一次刪除歸零；若要改可改成回傳結果物件，但本批不需要。

獨立唯讀複查：指出 prepare 重置可刪，已採納；其餘未確認 correctness finding，聚焦 6 檔 111 tests passed。後續新增 CLI／正式改名測試及最終完整檢查由本線執行，不冒稱獨立審查已驗實機。

本批僅修改上述生產檔、五語系、對應的 vocabulary-cleanup／VocabularyCleanup／vocab-cleanup-commands／vocabulary-v10-database 測試，以及指定計畫、手動文件、本報告。開工既有其他修改保留；未 commit、未 stage。

等你動手：依手動文件執行 founder 詞庫的 fragment 實機檢查、原生 HTTP／Keychain／toast 驗收。
我自動接手：本批修補、回歸、消融與報告已完成，無背景作業。


## 修復批 2：多模型

2026-12-03，開始 18:53:08（Asia/Taipei）。已完成保守分類 prompt、僅清理請求的輸出額度與 Gemini 文字合併、多模型驗收腳本及假資料測試。未呼叫外部 API、未 commit、未 stage；未將 founder 詞單或模型原始回應寫入 repo。真實模型準確率仍未驗。

### 改動與原因

- fragment 限定為被截斷的字、不成詞的半句／口頭填充；明列保護專名、縮寫、術語、版本名稱、連字號識別字及完整中文詞；不確定不列。含四個正例、四個額外反例，反例不用實機誤報詞單。
- `requestCleanup` 單獨設定 `maxTokens: 8192`。四家實際 body 欄位均測試：Groq／Anthropic 的 max_tokens、OpenAI 的 max_completion_tokens、Gemini 的 generationConfig.maxOutputTokens。共用 provider 與其他呼叫端未改。
- 保留既有 provider 錯誤／封鎖檢查；清理請求另合併 Gemini 第一個 candidate 中所有非 thought 的文字 parts，再交原有雙欄格式驗證，只採 fragment。未放寬解析規則。
- 新增 `scripts/vocab-benchmark/cleanup-models.mjs`，Node 24 自帶 loader 替換 Tauri HTTP／i18n，其餘直接載入正式候選與請求函式，不複製 prompt。模型取 registry 全部 9 個 LLM，缺對應環境金鑰逐一標「未測：沒有金鑰」。
- 兩組資料均經正式候選篩選，100 詞分批。SQLite 強制 file URI 與 immutable=1，只讀凍結副本；合成資料庫測試確認此模式拒絕 INSERT。輸出必填 repo 外絕對路徑，寫入前解析祖先 symlink；dry-run 不建立輸出目錄。
- 逐批 `.raw.txt` 保存 HTTP 原始 body（含格式失敗與非 2xx）；請求無回應時另存 `.error.txt`，不捏造原始回應。去除所有已提供金鑰及其 JSON 跳脫形式，不保存請求 headers。每模型 `result.json` 與總表 `summary.json` 含完整誤判清單；終端只印數目。
- 自動通過條件：格式失敗 0、請求失敗 0、keep 誤判 0、founder fragment 0、label-set fragment ≥3/4。common 被判 fragment 另列，不另加阻塞門檻；founder 非零保持未通過，完整詞單留輸出檔交 founder 逐一判。

### 第 1 批格式失敗的判斷

已查證：舊清理請求未指定 maxTokens；Gemini adapter 僅在明確指定時送 maxOutputTokens，不能把共用的 default 常數誤認為已實際送出。舊 Gemini parser 只取 parts[0]，後續文字會遺漏。Groq／OpenAI 原清理請求也未指定上限，Anthropic 則原本已有 8192 預設值。

推論：輸出截斷、前言／格式偏離、思考區塊或多段文字均可能讓清理解析回 null。第 1 批原始回應沒有留存，無法判定哪一個實際發生；不宣稱已證實 token 不足。8192 是本請求的明確額度，不是任何長度輸入皆不截斷的保證。測試重現分段／thought 在前、截斷與缺內容；後兩者仍回未完成。後續真實呼叫有原文與 finishReason 可查。

### dry-run 實跑

指定 founder 凍結副本與指定輸出路徑執行成功，exit 0；輸出摘要：

```text
label-set 40 詞；founder 候選 143 詞；每模型 3 次
9 個模型全部：未測：沒有金鑰
每模型備妥金鑰後 3 次
實際呼叫 0 次；備妥全部金鑰後 27 次
```

三次＝label-set 1 批＋founder 100／43 兩批。dry-run 不建立／寫入指定輸出目錄；第一次嘗試曾因建立該目錄受 sandbox EPERM 擋下，已改為 dry-run 完全不寫檔後重跑成功，沒有用其他路徑冒充指定驗收。

### 消融實驗

有效基準聚焦 48 項全綠後，逐輪僅改一元素並恢復：40 輪中 39 紅、1 綠。初輪曾被測試自身的 429 預期錯誤污染，已整輪作廢並重跑，以下只列有效輪。額外三輪仍綠，三項全刪。新加 membership 索引另以等價陣列掃描消融，規模 1000 的讀取上限測試紅，保留索引。測試原始日誌在 `/private/tmp/cleanup-models-*`、`/private/tmp/cleanup-ablate-*.log`，不納入 repo。

| 元素 | 拿掉後結果 |
|---|---|
| tokens | 測試紅，保留 |
| prompt | 測試紅，保留 |
| gemini分支 | 測試紅，保留 |
| thought排除 | 測試紅，保留 |
| parts合併 | 測試紅，保留 |
| 文字映射 | 測試紅，保留 |
| evaluate函式 | 測試紅，保留 |
| keep欄位 | 測試紅，保留 |
| common欄位 | 測試紅，保留 |
| 格式門檻 | 測試紅，保留 |
| 請求門檻 | 測試紅，保留 |
| keep門檻 | 測試紅，保留 |
| founder門檻 | 測試紅，保留 |
| 命中門檻 | 測試紅，保留 |
| 去重 | 測試紅，保留 |
| redact函式 | 測試紅，保留 |
| 全金鑰去除 | 測試紅，保留 |
| JSON跳脫去除 | 測試紅，保留 |
| 缺輸出設定 | 測試紅，保留 |
| repo外限制 | 測試紅，保留 |
| symlink祖先解析 | 測試紅，保留 |
| immutable檢查 | 測試紅，保留 |
| sqlite唯讀參數 | 仍綠；已刪除。immutable=1 已提供唯讀語意，另以合成寫入拒絕測試確認 |
| 正式候選函式 | 測試紅，保留 |
| 100詞分批 | 測試紅，保留 |
| 每批切片 | 測試紅，保留 |
| 缺鑰跳過 | 測試紅，保留 |
| dryrun跳過 | 測試紅，保留 |
| 原文保存 | 測試紅，保留 |
| 原文去key | 測試紅，保留 |
| 重建response | 測試紅，保留 |
| 格式失敗計數 | 測試紅，保留 |
| 採用結果 | 測試紅，保留 |
| 請求失敗計數 | 測試紅，保留 |
| 錯誤保存 | 測試紅，保留 |
| fetch還原 | 測試紅，保留 |
| 模型結果保存 | 測試紅，保留 |
| 總表保存 | 測試紅，保留 |
| loader HTTP替身 | 測試紅，保留 |
| loader i18n替身 | 測試紅，保留 |
| 未使用回傳 | 仍綠，已刪除 |
| 未使用匯出 | 仍綠，已刪除 |
| Node忽略未知HTTP選項 | 仍綠，已刪除 |
| membership 索引改等價 includes 掃描 | 規模測試紅，保留 Set；預測重複不重計亦有斷言 |
| Gemini 合併後 trim、單一 part 的空字串預設 | 移除後基準仍綠，已刪除；join 自行處理缺文字，原解析器處理外層空白 |

保留缺內容路徑的生產者是既有 provider 可能回空 candidate／截斷回應；保留 thought 排除與多 parts 合併的輸入形狀對應 Gemini parts 契約，已用合成回應重現，未假稱實機證實。保留金鑰去除的生產者是可能回顯金鑰的服務錯誤 body；重複／跳脫去除均有測試。沒有新增共用 provider 參數、MIME 設定或新型別。

### 驗證與審查

| 指令 | 最終結果 |
|---|---|
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0；0 errors、1 個既有 no-explicit-any warning |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | exit 0 |
| `corepack pnpm --config.verify-deps-before-run=false test` | exit 0；87 files passed；1385 passed／1 skipped |
| 指定環境的 `node scripts/vocab-benchmark/cleanup-models.mjs --dry-run` | exit 0；40／143 詞、9 模型、備妥金鑰後 27 次；實際 0 次 |
| `git diff --check` | exit 0 |

- 獨立計劃審查無阻塞 HIGH+；實作審查唯一 MED 是候選 payload 缺測，已補手動詞、副檔名、applied、多次改正、同名篩選與分批 payload 斷言。全新 context 最終唯讀複查未發現 correctness finding，當時聚焦 48/48 通過；之後只增加 membership 複雜度測試，未再改生產邏輯。
- 改動對照：需求 1→正式清理 prompt 與關鍵句測試；需求 2→清理 token 與 Gemini 合併、四 provider body／封鎖／截斷測試；需求 3→新腳本與 CLI 合成資料驗收；需求 4→門檻／去鑰／payload／原文／dry-run／複雜度測試；交付記錄→本節。沒有額外產品功能。
- 本批檔案：src/lib/vocabularyCleanup.ts、scripts/vocab-benchmark/cleanup-models.mjs、tests/unit/vocabulary-cleanup.test.ts、tests/unit/cleanup-models.test.ts、本報告。開工已有兩個未追蹤 HTML 保留。

### founder 沙箱外執行

先在沙箱外 shell 提供 SAYIT_KEY_GROQ／SAYIT_KEY_GEMINI／SAYIT_KEY_OPENAI／SAYIT_KEY_ANTHROPIC；只提供部分也可，其餘會跳過。Node 24 與 sqlite3 須可用。以下指令不複製／讀取 App 的正式金鑰：

```bash
cd /Users/jackle/workspace/say-it/.claude/worktrees/v017-vocab-prompt
export CLEANUP_VOCAB_DB='file:/Users/jackle/.claude/jobs/ebac29d9/tmp/vocab-copy.db?immutable=1'
export CLEANUP_MODELS_OUT='/Users/jackle/.claude/jobs/ebac29d9/tmp/accept/models'
node scripts/vocab-benchmark/cleanup-models.mjs --dry-run
node scripts/vocab-benchmark/cleanup-models.mjs
```

每模型結果與原文在模型子目錄；summary.json 是總表及全部逐詞誤判清單。同一輸出目錄重跑會覆寫同名檔，要保留不同輪次請換 CLEANUP_MODELS_OUT。

等你動手：沙箱外提供金鑰執行上列 benchmark；有任何 founder fragment 逐一確認，再做 Mac 原生驗收。
我自動接手：本批離線修補、測試、消融、審查與報告完成，無背景 API 工作。離線實作可交接；模型上線門檻尚未驗收。

### 真實模型實測（2026-12-04）

founder 在沙箱外提供金鑰，用正式版程式碼跑 9 個模型 × 3 次，共 27 次呼叫。原始回應與逐詞清單在 repo 外的輸出目錄，本節不列 founder 的詞。

第一輪後只改一處：system prompt 補「業界或公司內部用語也是完整詞」，例子用不在 founder 詞庫裡的四個業務詞，避免模型背答案。

| 模型 | 第一輪 | 第二輪（補提示詞後） |
|---|---|---|
| qwen/qwen3.8-27b | 通過 | 通過（fragment 4/4） |
| openai/gpt-oss-120b | 通過 | 通過（3/4） |
| openai/gpt-oss-20b | 通過 | 通過（3/4） |
| gemini-3.5-flash-lite | 通過 | 通過（3/4） |
| gemini-3.6-flash | 未測到：Google 回 503 | 未測到：三批都是 503 high demand |
| gpt-6-luna | 通過 | 通過（3/4） |
| gpt-5.6-luna | 通過 | 通過（3/4） |
| claude-haiku-5-5 | 通過 | 通過（3/4） |
| claude-haiku-4-5-20251001 | 未通過：founder 詞庫 4 個業務詞被判 fragment | 通過（3/4），founder 誤判 0 |

第二輪 8 個有回應的模型：格式失敗 0、keep 誤判 0、common 誤判 0、founder 詞庫 fragment 0。gemini-3.6-flash 兩輪都只拿到 503，是服務端過載，不是格式或判斷問題；它的判斷品質未驗證，等 Google 恢復後單獨補測。
