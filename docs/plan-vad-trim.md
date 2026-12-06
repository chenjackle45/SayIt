# 送出前剪掉空白（VAD），消除 Whisper 假文字

建立：2026-12-05。狀態：計畫 R2（計劃閘 R1 NO-GO 後修訂），待重審與 founder 拍板。

## 問題

Groq whisper-large-v3 在錄音裡沒人講話的片段會生出字幕套話或無關文字（「请不吝点赞 订阅 转发 打赏支持明镜与点点栏目」「謝謝大家!」「MING PAO CANADA MING PAO TORONTO」「視頻, 視頻, 視頻」），SayIt 照貼。founder 目標：零發生。

文字黑名單已評估並否決（三方重推導：清單擋不完、跨語言無效、會誤刪真話、3 月做過又拆掉）。改為從源頭處理：**第一次送 Whisper 前**用 VAD 剪掉沒人講話的部分，整段沒人講話就不送。

## 量測（2026-12-05，founder Mac M2 Max）

語料 42 段：founder 真實錄音 23 段（3 段曾出假文字、20 段正常）、正常錄音在頭／中／尾插入 15–30 秒低雜音 9 段、純雜音 3 段、TTS 7 段（短答「好」「可以」「OK」、孤立英文單字、−30 dB 小聲、句後 25 秒空白、多處停頓；兩種聲音）。全部 16 kHz 單聲道，Groq 參數與 App 相同並**附詞庫提示**（權重前 50 詞，近似 App）。Silero VAD v6.3：門檻 0.5／0.35、**先合併 < 1 秒停頓再丟棄 < 250 ms 段落**、前後留 500 ms。

| | 原版 | 只剪頭尾 | 頭尾＋段中（接 300 ms） |
|---|---|---|---|
| 有人聲卻整段不送（驗收硬門檻） | — | 0 | 0 |
| 假文字（人工逐筆判讀） | 至少 12 段 | 3 段（含「MING PAO…」「錢肯定是個沒事的」） | **0** |
| 純雜音／無人聲 4 段 | 4/4 生出文字 | 不送 | 不送 |
| 真實錄音相似度（對原版） | — | 0.986 | 0.970 |

- 只剪頭尾不夠：段中長停頓也會讓 Whisper 補字，所以採「頭尾＋段中」。
- 「頭尾＋段中」唯一低相似度一段（0.49）：逐句比對 Whisper 時間戳，所有有人聲的時段都在 VAD 保留範圍內；是 Whisper 把整段濃縮改寫（刪掉「更正一下」等口語重複）。第一輪（無詞庫提示、接 300 ms）同一段相似度 1.00，判為 Whisper 變異，但列為實作驗證項：接縫靜音改 600 ms 再量。
- TTS「Docker」三組都辨識成「Nice car」，是合成音／Whisper 問題，與 VAD 無關。
- 第一輪（無詞庫提示、先丟後併、留 300 ms）結論相同：假文字 12→0。
- 限制：單一真人說話者、安靜環境、中文為主；第二種聲音只有 TTS。

量測腳本與資料在 job 暫存區（不進 repo）：`vad-bench/`（vad_prep2.py、groq_run2.sh、analyze2.py、results2/）。

## 範圍

- **只在第一次送出前剪**。HUD 重送、歷史頁重新辨識一律送原始錄音、不跑 VAD。
  - 理由：VAD 誤判時使用者有復原路徑；舊錄音多為 48 kHz，不需處理取樣率；避免「本機攔下卻記成一次 Groq 用量」（歷史頁先記用量再檢查空字串）。
  - 代價（需 founder 接受）：明確重送時，原音裡的空白可能再次產生假文字。
- 桌面（Mac＋Windows）本卡做；iPhone 第二階段，先實機量記憶體。

## 桌面實作

### 執行庫：tract-onnx 0.22（純 Rust）

試作實測：與 Python 參考機率最大差 2.3e-6、2,760 段門檻判定全一致；每段 0.134 ms（opt "s"）；執行檔約多 8 MB（含 2.2 MB 模型）；不需 dylib／DLL；建置只抓 crates。ort（onnxruntime）不採用：無 Intel Mac 預編譯檔、Windows 要附 18.5 MB DirectML.dll、建置連 cdn.pyke.io。tract-onnx 0.22.6 宣告 Rust 1.85，試作在 rustc 1.88 建成。

### 行為

1. `transcribe_audio`（第一次送出）在送 Groq 前，對 16 kHz 樣本跑 VAD。錄音停止後一次跑，不邊錄邊判（10 分鐘約 18,750 段 × 0.134 ms ≈ 2.5 秒；常見 < 1 分鐘 < 0.2 秒）。
2. 有人聲：組出剪過的 WAV（段間接 300 ms 靜音；驗證項見下）送 Groq，HTTP 自動重試重用同一份 WAV。原始 WAV 照舊存檔。
3. 整段無人聲：不送 Groq，回 `Ok(TranscriptionResult { raw_text: "", no_speech_probability: 1.0, transcription_duration_ms: <實際耗時>, … })`，走既有空轉錄失敗流程，failed 紀錄保留錄音與重送入口。
4. VAD 載入或推論錯誤：fail-open，送原始 WAV，記一行 log。推論路徑不得 `unwrap()`（release 設定 `panic = "abort"`），一律回傳錯誤。
5. 參數：門檻 0.5／0.35；先合併 < 1,000 ms 停頓，再丟棄 < 250 ms 段落；前後各留 500 ms；段間接 300 ms。
6. 前端：峰值、RMS、歷史錄音長度、語速判斷維持用原錄音；Whisper 用量的音訊長度改記實際送出 WAV 的長度（無人聲未送 → 不記用量）。既有 hallucinationDetector 不動。
7. 不加設定開關。

### 改動位置（預估）

- `src-tauri/Cargo.toml`：加 `tract-onnx = "0.22"`。`Cargo.lock` 隨之變動（受 hook 保護，需 founder 同意）；用 App 實際解析的 lock 做 `--locked` 建置。
- `src-tauri/src/plugins/vad.rs`（新）：`include_bytes!` 內嵌 `src-tauri/resources/silero_vad.onnx`（不列入 Tauri bundle resources）；`speech_segments(probs) -> Vec<(start_ms, end_ms)>`（純函式）；`trim(samples, segments)`。約 120 行。附 Silero Team copyright 與 MIT 全文（`src-tauri/resources/silero_vad.LICENSE` 並列入第三方授權說明）。
- `transcription.rs`：`transcribe_audio` 送出前呼叫；無人聲回上述結果；用量長度回傳。約 30 行。`retranscribe_from_file` 不改。
- `useVoiceFlowStore.ts`：用量改記送出長度（約 5 行）。

### 測試

- Rust：段落邏輯單測（合成機率：224 ms＋32 ms 低谷＋224 ms 須合併成一段並保留；< 250 ms 單段丟棄；< 1 秒停頓合併、≥ 1 秒切開；前後留白不越界）；模型黃金測試（純雜音 fixture → 無段落；TTS 短語音 fixture → 一段），fixture 用合成音；注入推論錯誤 → 送出 bytes 等於原檔。
- 前端：無人聲回空 → failed 紀錄保留錄音、不記用量；有人聲 → 用量記送出長度。
- 量測端：`vad-bench` 驗收改為「任一確定有聲錄音整段不送即失敗」，相似度只當輔助（已在 analyze2.py）。

### 驗證

- `cargo clippy --workspace --all-targets -- -D warnings`、`cargo test`、`pnpm test` 全綠。
- 以 Rust 實作重跑 vad-bench 42 段：有聲全剪 0、假文字 0；接縫 300 ms 與 600 ms 各跑一次，比較真實錄音相似度與口語保留（「更正一下」那段）。
- CI：PR 的 macOS／Windows 建置通過；release matrix 的 Intel Mac 交叉建置與連結通過；記冷建置與快取命中時間增幅；Windows 與 Intel Mac 實機各跑一次模型並量 10 分鐘耗時。

## iPhone（第二階段）

- 方案：Apple SoundAnalysis 內建分類器（`SNClassifierIdentifier.version1`，iOS 15+，取 `speech`），錄音中逐段餵 `SNAudioStreamAnalyzer`（1 秒窗、重疊 0.5），記人聲時間段；上傳時跳過非人聲段（前後留 0.5 秒、停頓 < 1 秒照留）；原始 PCM 不改；重送同樣不剪。
- Mac 上以第一輪語料實測：判出人聲長度與 Silero 差 0–2 秒，純雜音全判無人聲；尚未送 Groq 端到端。
- 風險：載入後記憶體固定多約 15–18 MB（Mac 代量），鍵盤上限未公布。實機（Release、最舊支援機型）沿用 `recording-memory.log` 量；超限改 Core ML 版 Silero（640 KB，需另驗等價性）。
- 待 founder 決定：整段無人聲時「不上傳、提示沒聽到聲音、PCM 照現有規則保留」。

## 計劃閘紀錄

- R1（codex GPT-6.2，2026-12-05）NO-GO。HIGH 1：驗收跳過整段被剪的錄音，98 字真話全剪仍得 0.971 → 改硬門檻。HIGH 2：歷史重送跑 VAD 會把本機攔下記成用量 → 重送不跑 VAD。MED：先丟後併會丟短答（已修並以 TTS 短答驗證）、500 ms 需重量（已重量）、只剪頭尾是否同效（已量：不同效）、48 kHz 舊檔（重送不跑 VAD 後不適用）、不需強制升 rustc、`unwrap` 改錯誤、授權全文、用量長度。

- R2（codex GPT-6.2，2026-12-05）NO-GO，兩條 HIGH 都在量測腳本：跨輪沿用舊 WAV／舊 Groq 結果會讓換參數重跑假綠；驗收失敗仍回結束碼 0。已修：每輪用 `RUN` 標籤分開 `corpus-<RUN>`／`results-<RUN>`、prep 每次清空；是否送出依本輪 manifest；「有聲全剪」與「應送卻缺結果」皆回結束碼 1；`test_analyze2.py` 4 案（含兩條 HIGH 重現）通過；r2 資料重算結果不變。MED 併入：
  - 假文字分兩種口徑記：自動疑似（原版／頭尾／頭尾＋段中 = 10／2／0）與人工判讀（≥ 12／3／0）。
  - `suspect-3da9acf8`（判無人聲）待 founder 聽核；「更正一下」那段依原音標起迄，確認剪後 WAV 保留。
  - 接縫 600 ms 只重跑多段落案例。
  - 用量的送出長度經 Rust 回傳型別、`src/types/audio.ts` 傳到成功用量寫入點；測「歷史記原長、用量記剪後長」。
  - Rust 重跑直接比對最終保留區間（含 0.35 離開門檻），不只比 0.5 門檻。
  - 驗收加端到端核對：剪後回應搭配原始 peak／RMS 跑既有 detector，有回應者全數不被誤攔。
  - 發 tag 前驗 Intel Mac 目標；安裝包可取得 Silero copyright 與 MIT 全文。
  - 待補（實作後、上線前視資源）：另一位真人的孤立短英文、氣音、漸弱句尾；有歌聲／無歌聲背景音樂。

- R3（窄審）NO-GO：HIGH ① 未解，同標籤重跑 prep 只清 WAV、留下舊 JSON。補修：`bench_paths.reset_run` 重建同標籤時一併刪 `results-<RUN>`；新增第 5 案測試。
- R4（窄審，2026-12-05）**GO**：兩條 HIGH 均已解，5/5 測試＋1 個雙標籤反例通過，無新增 finding。

## founder 拍板（2026-12-05）

- 手動重送（HUD、歷史頁）用原始錄音、不跑 VAD：同意。
- 加 tract-onnx、`Cargo.lock` 變動、安裝檔約多 8 MB：同意。
- iPhone 整段無人聲：不上傳、提示沒聽到聲音、PCM 照現有規則保留：同意。
- 聽核：`suspect-3da9acf8` 沒有人聲（VAD 判對）；剪後 `control-fbcbee5b` 第 8 秒仍有「更正一下」（VAD 未誤剪，屬 Whisper 改寫）。

## 不做

- 文字黑名單、Whisper 逐段機率門檻、邊錄邊判（除非實機量測要求）、設定開關、ort／onnxruntime、重送時跑 VAD。


## 實作紀錄

2026-12-05，於指定 whisper-silence-hallucination 工作樹就地實作；未 commit、未 stage、未呼叫外部 API。以計畫 R2 與計劃閘 R4 GO 為規格。

### 完成內容與需求對應

| 需求 | 改動 | 驗證 |
|---|---|---|
| Silero 本機推論 | 新增 `src-tauri/src/plugins/vad.rs`；OnceLock 只載模型一次；每筆錄音重置 state/context，512＋64、尾段補零、sr=16000；推論回 Result | 模型載入計數、重入一致、Python fixture 逐段機率誤差 ≤1e-5；noise 無段落，speech_padded 為 [992,2400] ±64ms |
| 先併後丟與剪輯 | 0.5／0.35、先合併 <1000ms、再丟 <250ms、前後500ms、接300ms零值 | 224＋32低谷＋224ms；單短段、全低、992ms合併／1024ms分開；開頭結尾邊界、接縫長度與值 |
| 第一次才剪 | `transcription.rs` 在 send_transcription_request 前準備 WAV；HTTP 重試迴圈共用既有剪後 bytes；原音緩衝與存檔不改 | prepare_wav 注入推論錯誤逐 byte 等於原 WAV；無聲回 None；有人聲組剪後 WAV。兩份 retranscribe_from_file 函式本體未改，但共用的送出長度計算與回傳欄位影響到它們 |
| 無聲不送、錯誤放行 | 無聲回空文字、NSP=1、sentAudioDurationMs=0、實際耗時；載入／推論錯誤記一行並送原音 | Rust seam 測試、fail-open log 原因內容斷言；前端 failed 保留錄音且 canRetry=true、用量零次 |
| 用量與原長分離 | `src/types/audio.ts`／Rust TranscriptionResult 新增 sentAudioDurationMs（毫秒，未送=0）；`src/stores/useVoiceFlowStore.ts` 貫穿一般、AI、fallback、編輯成功路徑 | 前端用量1200ms／歷史2500ms；空結果在用量寫入前 return；既有 detector 仍讀原長、peak／RMS |
| 授權與 IPC | `.claude/rules/ipc.md` 補欄位契約；`plugins/mod.rs` 註冊；`THIRD_PARTY_LICENSES.md` 收 Silero MIT 全文；`tauri.conf.json` 僅把 LICENSE 加 bundle resources（模型不列入） | 型別檢查、IPC 獨立審查、模型 SHA256 符合指定值 |

新增黃金值 `src-tauri/tests/fixtures/vad/speech_padded.probs.json`：本機 Python ONNX Runtime 對既有合成 fixture、同一內嵌模型獨立產生；未改既有 WAV、模型與 LICENSE。Cargo.toml／Cargo.lock 為任務開始前已備好的變更，本次未編輯，所有 Cargo 指令均帶 --locked。

代決：授權隨安裝包提供／只加入 LICENSE 資源並附第三方授權說明／滿足計畫授權要求且不重複包模型／可直接移除該 resource entry 還原。

本次檔案清單：

- 新增：`src-tauri/src/plugins/vad.rs`、`src-tauri/tests/fixtures/vad/speech_padded.probs.json`、`THIRD_PARTY_LICENSES.md`。
- 修改：`src-tauri/src/plugins/mod.rs`、`src-tauri/src/plugins/transcription.rs`、`src-tauri/tauri.conf.json`（僅LICENSE資源）、`src/types/audio.ts`、`src/stores/useVoiceFlowStore.ts`、`tests/unit/use-voice-flow-store.test.ts`、`.claude/rules/ipc.md`。
- 追加：本文件「實作紀錄」。任務原備好的依賴、模型、授權與兩份WAV均保留原狀。

### 檢查結果

| 指令 | 結果 |
|---|---|
| `cd src-tauri && cargo clippy --workspace --all-targets --locked -- -D warnings` | 通過；消融還原後再跑通過 |
| `cd src-tauri && cargo test --locked` | 223 通過、0 失敗；92.24 秒；main／doc tests 0 |
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0，0 errors、1 個既有 no-explicit-any warning（測試 helper 第291行） |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | 通過 |
| `corepack pnpm --config.verify-deps-before-run=false test` | 87 份全通過；1387 通過、1 skipped；24.80 秒 |
| `cd src-tauri && cargo build --release --locked` | 失敗：sqlx_macros dylib 無法 dlopen，原文如下；未改依賴或 release 設定迴避 |
| `git diff --check` | 通過 |

工作樹原本無 node_modules；先借用主工作樹遇 EPERM，改以本機既有 node_modules 複製到此工作樹（未安裝、未升級依賴，目錄已被 gitignore）。

release 失敗原文（錯誤段）：

```text
error: /Users/jackle/workspace/say-it/.claude/worktrees/whisper-silence-hallucination/src-tauri/target/release/deps/libsqlx_macros-263d73c48865d17c.dylib: dlopen(/Users/jackle/workspace/say-it/.claude/worktrees/whisper-silence-hallucination/src-tauri/target/release/deps/libsqlx_macros-263d73c48865d17c.dylib, 0x0005): tried: '/Users/jackle/workspace/say-it/.claude/worktrees/whisper-silence-hallucination/src-tauri/target/release/deps/libsqlx_macros-263d73c48865d17c.dylib' (mis-aligned LINKEDIT string pool, fileOffset=0x005AD8BC), '/System/Volumes/Preboot/Cryptexes/OS/Users/jackle/workspace/say-it/.claude/worktrees/whisper-silence-hallucination/src-tauri/target/release/deps/libsqlx_macros-263d73c48865d17c.dylib' (no such file), '/Users/jackle/workspace/say-it/.claude/worktrees/whisper-silence-hallucination/src-tauri/target/release/deps/libsqlx_macros-263d73c48865d17c.dylib' (mis-aligned LINKEDIT string pool, fileOffset=0x005AD8BC)
  --> /Users/jackle/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/sqlx-0.8.6/src/lib.rs:72:1
   |
72 | pub extern crate sqlx_macros;
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0432]: unresolved imports `self::encode::Encode`, `self::decode::Decode`, `super::Decode`, `super::Encode`, `super::FromRow`, `super::Type`
   --> /Users/jackle/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/sqlx-0.8.6/src/lib.rs:141:9
    |
141 | pub use self::encode::Encode;
    |         ^^^^^^^^^^^^^^^^^^^^
...
152 | pub use self::decode::Decode;
    |         ^^^^^^^^^^^^^^^^^^^^
...
166 |     pub use super::Decode;
    |             ^^^^^^^^^^^^^
167 |     pub use super::Encode;
    |             ^^^^^^^^^^^^^
168 |     pub use super::Executor;
169 |     pub use super::FromRow;
    |             ^^^^^^^^^^^^^^
...
173 |     pub use super::Type;
    |             ^^^^^^^^^^^

For more information about this error, try `rustc --explain E0432`.
error: could not compile `sqlx` (lib) due to 2 previous errors
warning: build failed, waiting for other jobs to finish...

```

曾發生且已修復的檢查失敗原文摘錄：

```text
ERR_PNPM_RECURSIVE_EXEC_FIRST_FAIL Command "vitest" not found
Error: EPERM: operation not permitted, open '.../node_modules/.vite-temp/vitest.config.ts.timestamp-1796466127454-874c0011e1f3b.mjs'
error: cannot find macro `anyhow` in this scope
AssertionError: expected undefined to be '/mock/recordings/test.wav'
```

前兩項以複製既有依賴解決；Rust 加入 tract 提供的巨集 import；前端測試改驗公開 canRetry。一次性比對最初把 JSON 浮點毫秒讀成 u64，出現 `called Option::unwrap() on a None value`，已在 /tmp 腳本改讀 f64；App 路徑沒有引入 unwrap。

### Rust／Python 等價與耗時

- 一次性工具位於 `/tmp/sayit-vad-compare/`，未進 repo；直接納入本次 vad.rs 的模型／段落／剪輯程式（省略 App 的 WAV seam）；用既有 spike 的依賴與 lock，未新增依賴。`CARGO_PROFILE_RELEASE_OPT_LEVEL=s ... cargo run --release --locked --bin tract-cand` 使用與 App 相同 panic=abort、codegen-units=1、LTO、opt-level=s。
- 對指定 reference-segments.json 42 段逐一比較未加留白段落：**42／42 通過、段數全部相同、起訖最大差 0ms**。不使用外部辨識結果來冒充本次端到端驗收。
- 10分鐘測量樣本為 speech_padded fixture 重複串成9,600,000樣本，18750段；模型已載入。opt-level=s 首輪 **2654.134ms／0.141554ms每段**；停止其他重負載測試後重跑 **2339.490ms／0.124773ms每段**。不含首次模型載入、PCM解碼與WAV編碼；不是 Windows／Intel Mac 實機數據。早期 opt-level=3 為2297.987ms，不作 App profile 結果。
- 原始比對輸出：`/tmp/vad-compare-final.log`；完整建置輸出：`/tmp/vad-release.log`；測試：`/tmp/vad-all-rust-final.log`、`/tmp/vad-all-vitest-final.log`。

### 消融實驗

對每項突變獨立執行測試後還原。以下「紅」為 assertion 失敗，與僅編譯失敗分開；所有保留項都對應本計畫規範。測試程式本身未作產品機制刪除。

| 元素 | 拿掉後結果 |
|---|---|
| 模型只建一次 | 紅；保留 |
| 64樣本 context | 紅；保留 |
| 跨段 state | 紅；保留 |
| i16 → f32 正規化 | 紅；保留 |
| 0.5 進入門檻 | 紅；保留 |
| 0.35 離開門檻 | 紅；保留 |
| 錄音結尾未關閉段落收尾 | 紅；保留 |
| 先合併短間隔 | 紅；保留 |
| 250ms 最短段落 | 紅；保留 |
| 500ms 前留白 | 紅；保留 |
| 500ms 後留白 | 紅；保留 |
| 尾留白夾在原長 | 紅；保留 |
| 300ms 零值接縫 | 紅；保留 |
| 無人聲不送出 | 紅；保留 |
| 錯誤放行原WAV | 紅；保留 |
| 推論注入 seam | 紅；保留 |
| 套用剪後樣本 | 紅；保留 |
| fail-open 原因訊息 | 紅；保留 |
| load_model／speech_probabilities／speech_segments／trim／prepare_wav 函式、Plan 型別、infer 參數（各自刪除） | 各自編譯失敗；不當成行為斷言通過 |
| 共用完成流程傳長度、用量採送出長度、一般／AI成功／AI失敗三成功路徑（各自移除） | 5項各紅，1200≠2500 |
| 編輯模式進入／離開的兩次長度傳遞（各自移除） | 各紅，1200≠2500；參數型別移除則TS2353／TS2339 |
| 多餘的起始位置上界 clamp、機率 Vec 預先配置 | 拿掉仍綠，且不改複雜度，已保持刪除；生產者為本模組段落，起點加留白前必在音訊內 |

context／state 最初移除仍綠，補 Python 逐段機率黃金值後重跑均紅；正規化最初仍綠，補 seam 收到原PCM正規化值的斷言後重跑紅；log 補訊息內容斷言後重跑紅。OnceLock 移除會觸發載入次數上限斷言。所有突變還原後 VAD 6測試與 clippy 再跑；沒有把仍綠但規格明列的機制逕自刪掉。

模型固定輸出的安全取值以 Result 傳錯，避免 release abort；目前黃金測試覆蓋正常模型輸出，錯誤注入覆蓋 prepare_wav 放行，不宣稱已逐一實際觸發 tract 內部所有失敗分支。成功轉錄總耗時的外層覆寫由獨立重審確認；沒有以真HTTP量測此分支。

### 獨立審查與驗證邊界

三份乾淨 context 唯讀審查：blind hunter 無 finding；IPC／驗收審查找出編輯模式用量漏接，edge 審查找出成功耗時漏VAD。獨立 triage 後由未參與兩輪審查的修復者修正與補測；全新 context 重審 **GO、無新增 correctness finding**，並實跑流程121／121、VAD6／6、轉錄17／17與型別檢查。

實作未偏離計畫；無建議改規格項目。計畫的上線驗證仍未完成：本次禁止外部 API，因此未重跑 Groq 的假文字零發生、300／600ms接縫比較或剪後回應搭配原能量的端到端 detector 驗收；未執行 Windows／Intel Mac CI、連結與實機、安裝包授權可讀性、建置時間增幅、新說話者及背景音樂語料。共用純Rust程式已接Mac＋Windows路徑，這不等同兩平台實機通過。release建置錯誤也仍開放；本輪為本機實作／單測 GO，非發版放行。


### 修復批 1

2026-12-05。依獨立審查 GO 後的指定 findings 修復；本節描述本批最終狀態，成功路徑耗時依 M3 移除外層覆寫，取代前節相關紀錄。僅修改 `transcription.rs`、`vad.rs` 與本文件；未 stage、未 commit、未呼叫外部 API。Cargo 指令均帶 `--locked`，未改 Cargo.toml／Cargo.lock。

待辦：

- [x] 讀取指定規範、凍結修復前兩份 Rust 與文件基線；乾淨 context 唯讀計畫複查 GO，無 HIGH。
- [x] 修復與補測試；各改動塊對應下表 findings。
- [x] 消融後還原，乾淨 context 唯讀實作複查 GO，無新增 HIGH／MED correctness finding；審查者未跑測試。
- [x] 完成指定全套檢查並回讀文件。

#### Findings 與測試對應

| Finding | 改動 | 對應測試 |
|---|---|---|
| M1 | `transcribe_audio` 取得 WAV 後呼叫 `transcribe_wav`，可注入推論與 sender，沒有 production 開關；無聲回空結果、有聲送剪後 WAV、錯誤放行原 WAV | `vad_silence_skips_sender_and_preserves_elapsed_time` 斷言 raw_text 空、NSP=1、送出長度=0、sender 零次與實際耗時；`vad_speech_sends_trimmed_wav_on_blocking_thread` 逐 byte 比剪後 WAV；`vad_error_sends_original_wav` 比原 bytes 並確認 sender 被呼叫 |
| M2 | 抽 `wav_duration_ms` 純函式；`send_wav` 將計算結果與 bytes 交給既有 HTTP 重試流程 | `duration_16k`、`duration_48k` 分別以 20,000／60,000 樣本驗 1250ms |
| M3 | 刪掉成功路徑外層耗時覆寫；無聲實際耗時保留 | 有聲測試固定 sender 耗時123ms並斷言結果維持123；無聲測試延遲10ms並斷言實際耗時至少10ms |
| L1 | WAV 長度解析失敗時記一行原因 log，以 `len.saturating_sub(44) / 32.0` 估算毫秒，仍送 bytes；兩份重送共用此流程 | `invalid_wav_still_calls_sender_with_estimated_duration`：3244 bytes無效 WAV仍呼叫sender、bytes不變、長度100ms；12 bytes估長0；斷言 log 完整原因內容（此 seam 不繞過既有正式送出大小限制） |
| L2 | VAD 解碼／推論／剪輯改由 `tokio::task::spawn_blocking` 執行；join 錯誤記原因並送原 bytes | 有聲測試斷言推論不在呼叫執行緒；`vad_join_error_sends_original_wav` 斷言原 bytes、sender呼叫與原因 log |
| L4 | `trim` 改用 `samples.get(start..end)`，無效段略過；接縫僅加在已取得有效樣本後 | `trim_skips_out_of_bounds_segments`：全越界、無效首段、無效尾段皆不 panic、不多出接縫；既有 `padding_and_seam` 持續驗正常接縫 |
| L5（紀錄更正） | 前節「函式無 diff」改為「函式本體未改，但共用的送出長度計算與回傳欄位影響到它們」 | 本批相對基線比對兩份重送函式本體不變；重送仍不跑 VAD |

L3 按指定接受，未處理。測試 logger 改為共用、Once 初始化，只為 L1／L2 的原因訊息斷言，沒有新增產品機制。JoinError 測試以測試 profile 的 unwind panic 注入；release 的 `panic=abort` 無法因此恢復，不宣稱已驗 release panic 放行。

#### 檢查結果原文摘要

| 指令 | 原文摘要／結果 |
|---|---|
| `cd src-tauri && cargo clippy --workspace --all-targets --locked -- -D warnings` | exit 0；`Finished dev profile [unoptimized + debuginfo] target(s) in 4.29s`（本次以同一 workspace 的 `--manifest-path src-tauri/Cargo.toml` 呼叫） |
| `cd src-tauri && cargo test --locked` | exit 0；`231 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 88.14s`；main／doc tests各0 |
| `corepack pnpm --config.verify-deps-before-run=false exec eslint .` | exit 0；`1 problem (0 errors, 1 warning)`；既有測試helper第291行 `@typescript-eslint/no-explicit-any` |
| `corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit` | exit 0，無輸出 |
| `corepack pnpm --config.verify-deps-before-run=false test` | exit 0；`Test Files 87 passed (87)`；`Tests 1387 passed | 1 skipped (1388)`；`Duration 22.04s` |
| `git diff --check` | exit 0，無輸出 |

以上 Rust 檢查均在最後一輪消融還原後執行。前端沒有本批修改。Cargo.toml／Cargo.lock 的 SHA-256 前後一致：`10454ccfa9bb30869547e4b5c82e1b2e74628a85953993367f8028affe05326d`／`d1ddcb17675ca4f5399819361644a4662721dee6405b03512c4f8ee5f47cae63`。工作樹包含前批既有未提交變更，本批未 stage／commit；只在兩份Rust檔與本文件上增加修復差異。

#### 消融實驗

每項獨立突變、執行 `cargo test --locked` 對應轉錄或 VAD 測試後還原；下表「紅」為實際測試失敗，「編譯失敗」不當成行為驗證。測試 helper 不列產品機制消融。

| 元素 | 拿掉後結果 |
|---|---|
| 長度的樣本數／取樣率換算 | 紅，16k／48k預期1250ms不符；保留 |
| 無效WAV估算退路 | 紅，100ms變0；保留（L1明列；生產者為首次VAD解析錯誤放行與讀檔重送路徑） |
| 估算的不足44 bytes飽和扣除 | 紅，12 bytes發生減法溢位；保留（L1明列不足時0） |
| 長度解析失敗log | 紅，訊息完整內容斷言失敗；保留 |
| `send_wav` 傳遞實際計算長度 | 紅，無效WAV的sender收到0而非100；保留 |
| `spawn_blocking`（改回同步） | 紅，推論執行緒斷言與join錯誤測試失敗；保留 |
| join錯誤原音退路 | 紅，sender未呼叫／原bytes驗證失敗；保留（L2明列） |
| join錯誤原因log | 紅，原因訊息斷言失敗；保留 |
| 無聲空字串、NSP=1、送出長度=0（各自改錯） | 三項各紅；保留 |
| 無聲實際耗時 | 紅，0ms不符至少10ms；保留 |
| 無聲提前回傳（改為照送原音） | 初次突變因original已move而編譯失敗；修正突變的所有權後重跑，紅，sender零次斷言失敗；保留 |
| sender接剪後bytes（改送原音） | 紅，逐byte斷言失敗；保留 |
| 成功結果保留sender耗時（加回外層覆寫） | 紅，結果不是固定123ms；維持M3刪除 |
| `samples.get`（改回索引） | 紅，越界段落panic；保留 |
| 接縫的有效樣本守衛（改為無條件） | 紅，正常接縫與略過段落長度斷言失敗；保留 |
| `wav_duration_ms`／`send_wav`／`transcribe_wav` 三函式（各自移除名稱） | 三項各編譯失敗；必要行為由上述測試另證 |
| original／infer／兩個sender參數（各自移除） | 四項各編譯失敗 |
| `send_wav` 的bytes參數、兩函式各自F型別參數（各自移除） | 三項各編譯失敗；另重複驗移除`transcribe_wav`原音參數亦編譯失敗 |
| 背景工作使用的原音副本（移除clone） | 編譯失敗，join錯誤退路仍需原音所有權；保留 |

無仍綠而保留的新增產品元素，無建議改規格項目。每項突變紀錄、檢查完整輸出與修復前基線在 `/tmp/vad-fix1/`（本機暫存，不進repo）。未重新執行外部API、release build或Mac／Windows實機驗收；本批不擴張原先上線驗證邊界。


### 修復批 2

2026-12-05。依第二輪審查 GO 後的指定收尾 findings 就地修復。本節取代「修復批 1」中 send_wav 與 L1 sender 注入測試的描述；M1 transcribe_wav seam 保留。僅改 transcription.rs、useVoiceFlowStore.ts、use-voice-flow-store.test.ts 與本文件。未 stage／commit、未呼叫外部 API；Cargo 全帶 --locked，另設 CARGO_NET_OFFLINE=true，未改 Cargo.toml／Cargo.lock。LOW-4 依指定不處理。

待辦：

- [x] 讀 CLAUDE.md、IPC 規範與本計畫（含實作紀錄、修復批 1），凍結本批四份檔案基線。
- [x] 修復 MED-1、LOW-1～LOW-3，逐塊核對 finding 與測試。
- [x] 執行消融、還原並完成指定全套檢查。
- [x] 追加本節並回讀、檢查差異與禁止修改檔案的雜湊。

#### Findings 與測試對應

| Finding | 改動 | 測試／核對 |
|---|---|---|
| MED-1 | 刪掉 send_wav 與 HTTP 流程外的 async move closure；send_transcription_request 開頭直接算送出長度。rustfmt 輸出只取回本批修改函式，未重排整檔 | invalid_wav_uses_estimated_duration 直接驗 3244 bytes→100ms、12 bytes→0，保留完整原因 log 斷言；duration_16k／duration_48k 仍過 |
| LOW-1 | 用量長度以 Math.round(sentAudioDurationMs ?? record.recordingDurationMs) 四捨五入 | 新增「Rust 回傳小數毫秒時，用量四捨五入為整數」，走實際成功流程，1234.5625→1235 |
| LOW-2 | 新增無網路串接測試，直接把真 speech_probabilities 傳進 transcribe_wav，sender 全為假實作 | vad_real_model_trims_speech_and_skips_noise：speech_padded.wav 呼叫 sender 一次、bytes 不等於原音，解碼樣本數對應 2408ms ±64ms；noise.wav sender 零次、回空文字 |
| LOW-3 | HTTP 成功分支加一行註解，說明成功耗時只計 HTTP（含重試等待），無人聲含 VAD | 回讀註解；既有有聲測試仍驗固定123ms，無聲測試仍驗至少10ms |

M1 的無人聲／剪後／推論錯誤三條測試與 JoinError 測試原封保留且通過。此次未改 IPC 欄位、VAD 實作、HTTP 重試邏輯與依賴。

#### 檢查結果

以下均為最後一輪消融還原後的結果，exit 0：

| 指令 | 結果 |
|---|---|
| cd src-tauri && cargo clippy --workspace --all-targets --locked -- -D warnings | 通過；Finished dev profile，4.69s |
| cd src-tauri && cargo test --locked | 232 passed；0 failed；88.31s；main／doc tests 各0 |
| corepack pnpm --config.verify-deps-before-run=false exec eslint . | 0 errors、1 個既有 warning：測試 helper 第291行 no-explicit-any |
| corepack pnpm --config.verify-deps-before-run=false exec vue-tsc --noEmit | 通過，無輸出 |
| corepack pnpm --config.verify-deps-before-run=false test | 87 份通過；1388 passed、1 skipped；22.07s |
| git diff --check | 通過，無輸出 |

Cargo.toml／Cargo.lock 的 SHA-256 與本批開始前一致：10454ccfa9bb30869547e4b5c82e1b2e74628a85953993367f8028affe05326d／d1ddcb17675ca4f5399819361644a4662721dee6405b03512c4f8ee5f47cae63。工作樹仍含前批既有未提交差異，本批未將它們混稱為新增修改。

#### 消融實驗

本批沒有新增產品函式、型別、參數、分支或守衛；新增的是四捨五入運算，另將既有長度計算移回呼叫端。新增／改寫的測試函式與假 sender 是驗證程式，不列為產品機制。兩項逐一獨立移除、跑對應測試後還原：

| 元素 | 拿掉後結果 |
|---|---|
| Math.round | 紅；新增流程測試實際收到1234.5625，預期1235；LOW-1 明列，保留 |
| 呼叫端的直接長度計算宣告 | 編譯失敗 E0425：sent_audio_duration_ms 不存在；不當成行為驗證。保留 MED-1 指定的直接計算；純函式值與 log 另有測試 |
| send_wav 與 async move 包裝（指定刪除） | 刪除後轉錄25條與全套232條測試通過，保持刪除 |

沒有仍綠卻保留的新增產品機制，沒有建議改規格。基線、本批差異、消融與完整檢查輸出在 /tmp/vad-fix2/。未做外部 API、release build、Mac／Windows 實機或發版驗收，沿用前述驗證邊界。

## Rust 實作端到端驗收（2026-12-06）

用 commit 3192fcd 的 Rust VAD（`speech_probabilities`＋`speech_segments`＋`trim`）匯出 42 段量測錄音（一次性 ignored 測試，跑完已還原檔案），送 Groq（whisper-large-v3、verbose_json、language=zh、近似 App 詞庫提示）。原版沿用第二輪同音檔同提示的結果；剪後兩組共 76 次呼叫，0 失敗。

| | 原版 | Rust 接縫 300 ms（現行） | 接縫 600 ms |
|---|---|---|---|
| 有聲全剪（硬門檻） | — | 0 | 0 |
| 應送缺結果 | 0 | 0 | 0 |
| 假文字（自動） | 10 | 0 | 0 |
| 假文字（逐段人工核對尾段與無聲案例） | ≥ 12 | 0 | 0 |
| 真實錄音相似度（對原版） | — | 0.970 | 0.972 |

- 接縫 600 ms 無改善，維持 300 ms。
- 已知代價：`control-fbcbee5b` 剪段中停頓後，Whisper 兩種接縫都把整段濃縮成一句，省略「另外我們討論的是」「更正一下」等口語。founder 聽核確認剪後音檔仍含「更正一下」，屬 Whisper 對連續語音的改寫；只剪頭尾時此段完整，但段中長停頓會產生假文字。22 段真實錄音中 1 段，語意保留，接受。
- 量測腳本：`vad-bench/prep_rust_run.py`、`analyze2.py`（`RUN=rs`），結果 `results-rs/`。

### 上線前仍待
- CI：PR 的 macOS／Windows 建置，release matrix 的 Intel Mac 交叉建置與連結；安裝包大小。
- 本機 release 建置：rustc 1.88 的 sqlx_macros dylib 問題（未改的 main 同樣失敗），升級 stable 後重試。
- Windows、Intel Mac 實機跑一次並量 10 分鐘 VAD 耗時；首次載入模型耗時。
- iPhone 第二階段（先實機量鍵盤記憶體）。

## iPhone 實作計畫（第二階段，2026-12-06）

founder 決定：iOS 1.0.2（10 分鐘錄音）等剪空白一起送審。

### 量測（Apple SoundAnalysis，在 Mac 上用 iOS 同一 API）

`SNClassifySoundRequest(classifierIdentifier: .version1)`，1 秒窗、重疊 0.5（解析度 0.5 秒），`speech` ≥ 0.5 視為人聲；先合併 < 1 秒停頓、丟 < 250 ms；前後留 500 ms；段間接 300 ms 靜音。同 42 段語料、同 Groq 參數與詞庫提示，38 次呼叫 0 失敗（量測腳本 `vad-bench/sa_trim.swift`、`prep_sa_run.py`，`RUN=sa`）。

| | 原版 | 桌面 Silero | iPhone SoundAnalysis |
|---|---|---|---|
| 有聲全剪 | — | 0 | 0 |
| 假文字（人工逐段） | ≥ 12 | 0 | 0 |
| 真實錄音相似度 | — | 0.970 | 0.991 |
| `control-fbcbee5b`（「更正一下」） | 完整 | 被 Whisper 濃縮 | 完整 |

- 純雜音與 `suspect-3da9acf8` speech 最高 0.01，正常語音 ≥ 0.9；TTS 短答與 −30 dB 小聲 0.71–0.89，全部保留。
- 速度（Mac M2 Max）：每分鐘音訊 0.28 秒。iPhone 推估慢 2–4 倍，10 分鐘約 6–13 秒（未實測）。

### 行為（對齊桌面）

1. 只在第一次送出（`finish` 後的上傳）剪；「上一段沒送出」等手動重送一律送原始 PCM。
2. 錄音停止後，在**背景**讀 App Group 的 PCM 檔，以 `SNAudioStreamAnalyzer` 逐塊餵 `AVAudioPCMBuffer`（16 kHz mono Int16 → Float32），得到人聲區間；不在錄音中邊錄邊判，不產生額外暫存 WAV。分析期間 UI 顯示既有「轉文字中」狀態，主執行緒不等待。
3. 有人聲：`GroqTranscription.makeUpload` 只把人聲區間（含留白）寫進 multipart，段間補 300 ms 零值；WAV 標頭長度依實際寫入。原始 PCM 不改。
4. 整段無人聲：不上傳，提示「沒有偵測到語音」，PCM 依現有規則保留（可重送或放棄）。
5. 分析失敗（建立 request／analyzer 失敗、讀檔失敗、取消）：fail-open 送完整 PCM，記一行診斷 log。
6. 分析與組包的記憶體：沿用 `recordMemory` 在「VAD 前／VAD 後」各取樣一次；PCM 以固定大小區塊讀，不整檔載入。
7. 參數與桌面一致；不加設定開關；不改既有 25 MB 檢查（剪後只會更小或略大於原檔，最壞約 +21.6%，仍需在組包時以實際寫入長度檢查上限）。

### 改動位置（預估）

- `ios/Shared/SpeechTrim.swift`（新）：純函式 `segments(windows:) -> [ClosedRange<Double>]`（合併、丟短、留白、夾邊）與 SoundAnalysis 讀檔分析（async，可注入分析結果以便測試）。約 120 行。
- `ios/Shared/GroqTranscription.swift`：`makeUpload` 加可選人聲區間參數；以區間換算位元組範圍讀 PCM。約 30 行。
- `ios/Shared/RecordingSession.swift`／`ios/Keyboard/KeyboardViewController.swift`：`finish` 後先背景分析，再以結果呼叫上傳；無人聲走既有 `.noSpeech` 失敗；重送路徑不分析。注意分析期間使用者取消、切頁、收鍵盤的世代檢查（沿用既有 `recording.id` 比對）。約 40 行。
- `ios/project.yml`：Keyboard／Shared target 連結 SoundAnalysis、AVFoundation（若尚未連結）。

### 測試

- `SpeechTrim` 段落純函式：合併／丟短／留白夾邊／全低；與桌面同一組合成案例。
- `makeUpload` 帶區間：multipart 內 WAV 長度、段間零值、無區間時與現行逐 byte 相同。
- 流程：注入「無人聲」→ 不呼叫 network、狀態 `.noSpeech`、PCM 保留；注入「分析失敗」→ 送完整 PCM；重送不分析。
- 量測端：`sa_trim.swift` 與 App 內 `SpeechTrim` 對 42 段的區間一致性比對（一次性，不進 repo）。

### 實機驗收（founder，TestFlight Release）

- 記憶體：`recording-memory.log` 的 VAD 前／後 available；1、5、10 分鐘各一次；設定 → 隱私權 → 分析資料無 JetsamEvent；最舊支援機型。
- 延遲：停止到上傳開始（10 分鐘一次）。
- 行為：按住不講話 3 秒 → 不送、提示沒偵測到語音；講話中停頓 20 秒 → 結果無假文字；10 分鐘錄音仍自動送出。
- 超出記憶體時的備案：Core ML 版 Silero（640 KB，需另驗等價性）。

### 計劃閘 R1（codex GPT-6.2，2026-12-06）NO-GO → 修訂

本段修訂取代上方「行為」「改動位置」與之衝突的敘述。

- **HIGH 1 作廢後仍可能上傳**：分析期間收鍵盤／頁面失效會作廢世代並保留 PCM；原計畫把「取消」當成送原音，會讓已作廢的錄音外送。修訂：
  - `finish` 照現行同步進 `.transcribing` 並立刻更新畫面，再交背景分析（分析期間文字／游標變動照既有規則記錄）。
  - 分析回到 MainActor 後先核對原 UUID 且仍在 `.transcribing`；不符 → 直接結束，HTTP＝0。成功與錯誤都過同一道檢查。
  - 取消一律不送。只有世代仍有效、且分析本身出錯（建立 request／analyzer 失敗、讀檔中途錯誤、observer 回報錯誤）才送完整原音；原檔已被刪或打不開 → 結束，HTTP＝0。
  - 送出只做一次，不再走會二次執行 `finish` 的舊入口；送出前重讀完整取用、同意與金鑰。
- **HIGH 2 不到一秒的短答被判無人聲**：錄音 < 1 秒時分類器正常完成但 0 個窗（Mac 實測 0.3／0.5／0.9 秒的「好」皆 0 窗，1.0 秒 1 窗 speech 0.90）。修訂：**至少 1 個分類窗且全部 < 0.5 才判無人聲；0 個窗 → 送完整原音**。
- **串流**：固定大小逐塊讀 PCM、依累計 frame 位置餵 `SNAudioStreamAnalyzer`，EOF 呼叫 `completeAnalysis()`，等 observer 完成或錯誤再判定；中途錯誤不採用前半段結果。
- **組包**：人聲區間轉半開 sample 區間 `start..<end`，夾在 `0...樣本數`，最後才乘 2（排除奇數尾 byte）；段間補 4,800 個零 sample。25 MB 上限套在「44 byte 標頭＋選取 PCM＋接縫」，同一個長度用於標頭與上限檢查。讀到提前 EOF → 報錯結束（現行迴圈遇空讀不前進）。區間為 `nil` → 送全檔且 bytes 與現行完全相同。
- **提示**：本機無人聲走既有 `.noSpeech`（先保留 PCM、可重送／放棄），沿用現有「沒聽到內容」文案；「已錄滿 10 分鐘，已自動送出」改在 HTTP 真正啟動後才顯示。
- **記憶體取樣**：除 VAD 前／後，在第一個分類窗回來時再取一筆。
- **framework 連結**：先不改 `project.yml`，用正式鍵盤 target 建置；連結失敗才加。
- **測試新增**：`testHideDuringFirstAnalysisNeverStartsTransport`（分析中作廢 → HTTP 0、PCM 不變、可重送；放棄 A 開始 B 再放行 A → B 不受影響）；`testCompletedAnalysisWithoutWindowsSendsOriginalShortAnswer`（0 窗 → HTTP 1、payload 等於原 PCM；≥1 低分窗 → HTTP 0、`.noSpeech`）；組包固定 boundary 全 bytes 比對、剛好 25,000,000 與多 1 sample、原檔超限但剪後可送；分析中 `deleteAll()` → HTTP 0。
- **一致性驗收**：固定 boundary 抽出 WAV，與 `sa_trim` 產物逐 byte 比對 42 段（不需重送 Groq）。

### 計劃閘 R2（窄審，2026-12-06）GO

兩條 HIGH 收斂。補進實作驗收：
- 分析中主 App `deleteAll()`：放行後 HTTP 0、離開 `.transcribing`、沒有虛假待重送、同一鍵盤可開始 B；檔案仍在但暫時打不開 → 保留檔案與錯誤提示。
- 42 段一致性按全部 ID 逐筆：38 段比對 multipart 內 WAV；4 段驗 `.noSpeech`、HTTP 0、PCM 不變；零窗短答驗 HTTP 1 與原音 bytes。
- 組包：WAV `data` 欄寫 payload（含每個接縫 9,600 bytes），RIFF 欄 payload＋36，25 MB 判定 payload＋44。
- 10 分鐘提示放在 `task.resume()` 之後。
- 分析成功與錯誤回呼各自驗「作廢後 HTTP 0」。


## iPhone 實作紀錄

更新：2026-12-06 05:51:03 CST。工作樹 `ios-vad-trim`；就地修改，未 stage／commit，未呼叫任何外部 API。測試傳輸全部使用 URLProtocol fixture；一致性工具只組包，不送請求。

### 結果與邊界

- 已實作第一次送出剪空白；手動重送維持原音。後續獨立審查 NO-GO（1 HIGH），修復見下方「修復批 1」。沙箱外正式 target 建置已成功；實機驗收仍未完成。
- 初次沙箱內 macOS SharedTests：164 tests，162 通過、2 個環境失敗；後由派工端在完整環境驗證 164/164。先前失敗來自沙箱缺 node_modules／暫存目錄屬性。修復批新增測試的本次結果見下方。原 WebAudio 29/29。
- 42 段逐筆完成：26 段 WAV 完全相同、12 段補回量測腳本漏讀尾音、4 段無人聲且 HTTP 0、PCM 不變。不能稱 38 段全 byte 相同。
- `project.yml` 未改。派工端已在沙箱外用 `xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO` 正式建置，結果 **BUILD SUCCEEDED**；SoundAnalysis 自動連結，`project.pbxproj` 因新檔由 xcodegen 更新。此為派工端提供的完整環境驗證，非本次沙箱內重跑；仍不代表裝置驗收。
- 計畫 R1/R2 優先，沿用 `.noSpeech` 的「沒聽到內容」文案；取消／世代作廢不 fail-open。沒有修改桌面程式。

### 檔案、需求與驗證對照

| 檔案 | 改動／需求 | 驗證 |
|---|---|---|
| `ios/Shared/SpeechTrim.swift`（新） | 1 秒窗、0.5 重疊、門檻 0.5；先合併 <1 秒、丟 <250ms，前後 500ms；回半開 sample 範圍 | 合成段落測試；42 段實際 SoundAnalysis |
| 同上 | 背景固定 32,768 bytes 讀 PCM，Int16→Float32；累計 frame 位置；EOF completeAnalysis 後等待 observer 完成／錯誤；零窗 nil | 短答零窗、真實靜音分類、observer 延遲完成與錯誤測試 |
| 同上 | >=1 秒且末端未對齊半秒，僅分析端補零至下一個半秒；原始樣本數不增加 | 尾端短答、對齊錄音不多造窗、0.8 秒仍零窗測試 |
| `ios/Shared/GroqTranscription.swift` | 可選 sampleRanges；夾邊後乘 2、忽略奇數尾 byte；段間 4,800 零 sample；單一長度供 WAV/data、RIFF、25 MB；提前 EOF 報錯 | 固定 boundary 全 multipart bytes、剛好 25,000,000／多一 sample、原音超限剪後可送、nil 與現有相同、EOF 訊息斷言 |
| `ios/Shared/RecordingSession.swift` | 注入分析結果；UUID＋transcribing 檢查；確定無人聲保留 PCM；錯誤送原音；取消不送；讀檔區分確定缺檔與暫不可讀；送前重讀授權與金鑰 | 成功／錯誤晚回 HTTP0、放棄 A 開始 B 再回 A、deleteAll、chmod000、零窗 HTTP1 原音、無人聲 HTTP0、錯誤原音 bytes／診斷、選段 HTTP1、撤權測試 |
| `ios/Keyboard/KeyboardViewController.swift` | finish 同步進 transcribing 並 render，再背景分析；回 MainActor 核對世代；不二次 finish；VAD 前／第一窗／後記憶體取樣；10 分鐘提示於 resume 返回後 | Shared 狀態／transport 契約測試＋iPhone SDK 型別檢查；實際畫面、記憶體取樣與生命週期需實機驗收 |
| `ios/Tests/SpeechTrimTests.swift`（新） | 8 項剪輯／原生串流／observer／組包測試 | 全通過 |
| `ios/Tests/RecordingUploadTests.swift` | 新增分析交錯、缺檔／不可讀、短答、無人聲、fail-open、選段傳輸測試 | 該類 19 項全通過 |
| `ios/Tests/Fixtures/speech-tail-hao.pcm`（新） | 12,800 bytes，量測 TTS「好」的 0.4 秒片段，專供尾短答與對齊回歸 | 原始樣本數與 PCM 不變斷言 |
| `docs/plan-vad-trim.md` | 僅在原有內容之後追加本實作紀錄，保留進場時既有文件改動 | git diff --check |

代決：補齊未完成尾窗／只補分析用零值／實驗證明前置 1.05 秒靜音＋0.4 秒「好」原本只有低分完整窗，補到半秒邊界才得到人聲窗／若要撤回可移除該分支，但尾短答回歸會紅。這是實作審查找到的真實 correctness 修復，非新增開關或上傳填充。

### 42 段一致性與量測基準缺陷

一次性工具 `/tmp/vad-bench-main.swift`，正式 `SpeechTrim`＋`makeUpload(boundary: "fixed")`；輸入由 Python wave 完整抽出原 WAV 的 PCM，驗格式為 16kHz mono s16，輸出在 `/tmp/vad-formal-final-bench/`。每段抽 multipart 內 WAV 與既有 sa-out 比較，未送 Groq。

基準 `sa_trim.swift` 的 `readSamples` 只呼叫一次 `AVAudioFile.read`，不保證完整讀取。例如 control-3d4c84c1 的第一次讀到 374,762 samples，第二次仍有 1,729 samples；完整應為 376,491。原基準分類器看到完整 WAV，但組包 samples 已截短，導致尾端被夾到較短長度。

以下 12 個差異均逐筆驗證：**新 payload 的既有前綴與舊 payload 完全相同，新增 bytes 精確等於原始 PCM 被漏讀的最後一段**；WAV data／RIFF 長度隨之正確增加。沒有藉裁尾迎合壞基準。其餘 26 段全 WAV bytes 相同。4 段另外通過正式 session 的 `.noSpeech`、HTTP 0 與原 PCM 不變斷言。零窗短答另由 XCTest 驗 HTTP1 與原音 bytes。

| ID | 舊 WAV bytes | 正式 WAV bytes | 結果 |
|---|---:|---:|---|
| control-011fb75d | 752044 | 752044 | 逐 byte 相同 |
| control-0a0ee52e | 768044 | 768044 | 逐 byte 相同 |
| control-182c625b | 825644 | 825644 | 逐 byte 相同 |
| control-290a04cd | 1081644 | 1081644 | 逐 byte 相同 |
| control-3d4c84c1 | 435968 | 439426 | 補回尾端 3458 bytes |
| control-46e4ba55 | 700416 | 701826 | 補回尾端 1410 bytes |
| control-71ba513f | 544044 | 544044 | 逐 byte 相同 |
| control-7847dd0c | 483244 | 483244 | 逐 byte 相同 |
| control-7e260690 | 1035392 | 1038166 | 補回尾端 2774 bytes |
| control-81f1b7ef | 2393644 | 2393644 | 逐 byte 相同 |
| control-91a662a1 | 1260844 | 1260844 | 逐 byte 相同 |
| control-9644ec41 | 567168 | 567894 | 補回尾端 726 bytes |
| control-a6b48c6f | 767360 | 769452 | 補回尾端 2092 bytes |
| control-bbab4b32 | 860844 | 860844 | 逐 byte 相同 |
| control-c45d3062 | 905644 | 905644 | 逐 byte 相同 |
| control-def583cc | 779648 | 781058 | 補回尾端 1410 bytes |
| control-e0405850 | 923008 | 925782 | 補回尾端 2774 bytes |
| control-f94a1f62 | 744960 | 746710 | 補回尾端 1750 bytes |
| control-fb5125e4 | 761856 | 763266 | 補回尾端 1410 bytes |
| control-fbcbee5b | 697344 | 700802 | 補回尾端 3458 bytes |
| noise-10s | — | — | `.noSpeech`、HTTP 0、PCM 不變 |
| noise-30s | — | — | `.noSpeech`、HTTP 0、PCM 不變 |
| noise-3s | — | — | `.noSpeech`、HTTP 0、PCM 不變 |
| suspect-1f5e204d | 180224 | 183340 | 補回尾端 3116 bytes |
| suspect-3da9acf8 | — | — | `.noSpeech`、HTTP 0、PCM 不變 |
| suspect-b59a80c0 | 431488 | 432898 | 補回尾端 1410 bytes |
| synth-011fb75d-head15 | 768044 | 768044 | 逐 byte 相同 |
| synth-011fb75d-mid20 | 825644 | 825644 | 逐 byte 相同 |
| synth-011fb75d-tail30 | 752044 | 752044 | 逐 byte 相同 |
| synth-0a0ee52e-head15 | 800044 | 800044 | 逐 byte 相同 |
| synth-0a0ee52e-mid20 | 841644 | 841644 | 逐 byte 相同 |
| synth-0a0ee52e-tail30 | 768044 | 768044 | 逐 byte 相同 |
| synth-182c625b-head15 | 841644 | 841644 | 逐 byte 相同 |
| synth-182c625b-mid20 | 851244 | 851244 | 逐 byte 相同 |
| synth-182c625b-tail30 | 825644 | 825644 | 逐 byte 相同 |
| tts-en-docker | 80044 | 80044 | 逐 byte 相同 |
| tts-longtail | 144044 | 144044 | 逐 byte 相同 |
| tts-pauses | 192044 | 192044 | 逐 byte 相同 |
| tts-quiet | 96044 | 96044 | 逐 byte 相同 |
| tts-short-hao | 80044 | 80044 | 逐 byte 相同 |
| tts-short-keyi | 80044 | 80044 | 逐 byte 相同 |
| tts-short-ok | 80044 | 80044 | 逐 byte 相同 |

證據：`/tmp/vad-consistency-final-complete.tsv`（42 ID）、`/tmp/vad-differences.tsv`（12 段前綴／原音尾端驗證）、`/tmp/vad-pcm-complete.swift`（AVAudioFile 循環讀取實驗）。這些一次性工具與產物均不進 repo。

### 檢查結果與失敗原文

- macOS bundle 依 README，正式版（無 SAYIT_EXPERIMENT）`swiftc -emit-library`＋`xcrun xctest`：164 tests、2 failures。最終 log `/tmp/vad-tests-complete.log`。
- 兩失敗皆另以 HEAD 的 Shared 原碼重新編譯、指定原測試重現：`/tmp/vad-baseline.log`。因此沒有把它們修入本卡。
- `node --test ios/Tests/web-audio-capture.test.cjs`：29 tests、29 pass；`/tmp/vad-web.log`。
- `git diff --check`：通過。
- `node scripts/prepare-ios-opencc.mjs`、`(cd ios && xcodegen generate)`：失敗於既有依賴缺檔。
- 標準正式 target `xcodebuild`：失敗於同一 OpenCC script；另有 CoreSimulator service 訊息，不能宣稱正式建置已通過。logs `/tmp/vad-xcodegen.log`、`/tmp/vad-xcodebuild.log`。

失敗原文節錄：

```text
ios/Tests/LocalRecordsTests.swift:268:
XCTAssertEqual failed: ("Optional(false)") is not equal to ("Optional(true)")
ios/Tests/TraditionalChineseConverterTests.swift:101:
XCTAssertEqual failed: ("1") is not equal to ("0")
Error: ENOENT: no such file or directory, copyfile
'/Users/jackle/workspace/say-it/.claude/worktrees/ios-vad-trim/node_modules/opencc-js/LICENSE'
-> '/Users/jackle/workspace/say-it/.claude/worktrees/ios-vad-trim/ios/Generated/OpenCC/LICENSE.opencc-js'
** BUILD FAILED **
PhaseScriptExecution 匯出 OpenCC 字表
```

初次記錄未驗（正式 target 連結後已由派工端補驗成功）：TestFlight Release、實機記憶體／Jetsam、停止到 HTTP 的延遲、完整 10 分鐘與鍵盤／WebKit 生命週期。Shared 測試與 SDK 型別檢查不能取代這些項目。

### 消融實驗

所有變體只改 `/tmp` 快照，逐一編譯／跑 SpeechTrimTests 與 RecordingUploadTests；未污染工作樹。逾時型變體有 20 秒上限，屬移除必要完成通知／EOF 守衛造成無限等待；COMPILE_FAIL 不冒稱行為失敗。最初只有真實串流測試時，移除 observer 等待／錯誤檢查仍綠，後補直接 observer 完成／錯誤測試再驗，現已會紅。

| 元素 | 拿掉後結果／處置 |
|---|---|
| Window 型別、segments、analyze、Collector、初始化 | 逐項移除皆 COMPILE_FAIL，保留必需型別／入口 |
| analysis、sampleRanges、readChunk、onFirstWindow 參數 | 逐項移除 COMPILE_FAIL；分別承載測試注入、剪輯、EOF 模擬、第一窗取樣 |
| speech 0.5 門檻 | 改成 0.6，段落測試紅 |
| <1 秒合併 | 移除，先合併再丟短段測試紅 |
| <250ms 丟棄 | 移除，短段測試紅 |
| 前後 500ms | 前、後分開移除，各使預期 sample 範圍紅 |
| 零窗 nil | 移除，短音訊 nil／原音契約紅 |
| 第一窗限一次 | 移除，第一窗 callback 次數紅 |
| completeAnalysis | 移除，串流測試逾時 |
| observer.result 等完成 | 移除，直接 observer 測試紅 |
| observer.result 拋錯 | 移除，直接錯誤傳播測試紅 |
| 完成／錯誤 signal | 分別移除，測試逾時 |
| 1 秒窗／0.5 重疊 | 分別移除／改 0，真實串流測試紅 |
| 尾補零分支 | 移除，尾端真實短答紅 |
| 尾補零 >=1 秒守衛 | 移除，0.8 秒應零窗測試紅 |
| 尾補零半秒對齊守衛 | 最初仍綠；補恰 1.5 秒 fixture 測試後，移除會多造窗，[] 變成人聲範圍，紅 |
| 原長度不計入分析補零 | 改為計入，尾短答區間上限紅 |
| UUID＋transcribing 守衛 | 移除，成功／錯誤晚到以及 A→B 交錯測試紅 |
| 確定缺檔 catch | 移除，deleteAll 測試 6 斷言失敗（含 2 unexpected） |
| 暫不可讀與缺檔分流 | 改回 fileExists，chmod 測試 4 斷言紅；實際非 skip |
| 無人聲分支 | 移除，HTTP0／noSpeech 測試紅 |
| CancellationError 不送分支 | 移除，取消 HTTP0 測試紅 |
| 完整取用／同意／金鑰 | 分別移除，送前重讀測試紅 |
| 分析錯誤診斷內容 | 移除，診斷內容斷言紅；不是因功能仍可送就刪錯誤說明 |
| forwarding sampleRanges | 移除，選段 HTTP1 的 WAV bytes 斷言紅 |
| sample 夾邊／seek／最後乘 2 | 分開移除，組包 bytes／提前 EOF 測試紅 |
| 奇數尾 byte 排除 | 移除，原樣相容測試不再正確，變體逾時 |
| 接縫寫入／接縫 payload 長度 | 分別移除，固定 boundary 全 bytes 紅 |
| 25 MB 上限 | 移除，超限斷言紅 |
| 提前 EOF 守衛 | 移除，EOF 測試逾時 |
| detached task 內的取消檢查 | 移除仍綠；沒有傳遞取消的現實生產者，已刪。取消不送由世代與分析結果取消分支負責 |
| 純段落末端空範圍守衛 | 移除仍綠；分類窗經合併／最短長度篩選已保證非空，沒有有效原生輸入會命中，已刪 |
| 讀檔不存在錯誤碼 260 退路 | 移除仍綠；缺檔、缺上層與 dangling symlink 均從此 FileHandle 入口回 Cocoa 4，未找到 260 生產者，已刪 |
| observer 非分類結果退路 | 此 observer 唯一 request 為 SNClassifySoundRequest；改為明確轉型，移除無生產者的忽略分支；真實分類測試仍綠 |

消融 logs：`/tmp/vad-ablation.tsv`、`/tmp/vad-declarations.tsv`、`/tmp/vad-param-ablation.tsv`、`/tmp/vad-extra-ablation.tsv`、`/tmp/vad-final-ablation.tsv`、`/tmp/vad-tail-ablation/`。controller 的 render、MainActor 晚回與 recordMemory 實際裝置行為尚未實測，不把 SDK 編譯當作這些 UI 路徑的行為消融成功。

### 審查與交回派工端

乾淨 context 的唯讀審查（blind／edge／acceptance）找到尾短答缺口；由未參與該輪審查的修復者處理。修後重新編譯並全新 context 重審；VAD correctness GO，沒有未處理 correctness finding。未進行合流、commit 或任何對外傳送。

先修復本機既有 OpenCC 依賴／LICENSE 缺檔，再在工作樹執行：

```sh
node scripts/prepare-ios-opencc.mjs
(cd ios && xcodegen generate)
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO \
  -derivedDataPath /private/tmp/sayit-vad-build build
```

若此正式鍵盤 target 真正出現 SoundAnalysis／AVFoundation 連結錯誤才改 project.yml；目前沒有該證據。若遇 README 已列出的 SwiftUIMacros sandbox 問題，標準失敗與 README 的 OTHER_SWIFT_FLAGS 補驗須分開記錄。

重跑 macOS 與 WebAudio：

```sh
# 本次照 README 建 bundle 的腳本，全部暫存於 /private/tmp；重開機後請用 README 原指令重建。
zsh /tmp/run-vad-tests.sh
node --test ios/Tests/web-audio-capture.test.cjs
# 補充 iPhone SDK 型別檢查（不等於正式 target link）
xcrun --sdk iphoneos swiftc -typecheck -target arm64-apple-ios17.0 \
  -sdk "$(xcrun --sdk iphoneos --show-sdk-path)" \
  -module-cache-path /tmp/vad-ios-module-cache ios/Shared/*.swift ios/Keyboard/*.swift
```

等你動手：修復既有依賴後跑正式 target，依上方「實機驗收」用 TestFlight Release 量 1／5／10 分鐘與最舊支援 iPhone。自動工作已完成：實作、Shared／WebAudio 驗證、42 ID 差異定位、消融與唯讀審查；不自動外送測試音訊。

### 修復批 1

2026-12-06。就地修復獨立審查 NO-GO 的 H1 與指定相關 findings；未 stage／commit、未呼叫外部 API。進場檔案已含上一批修改及 xcodegen 產物，本批未改 `project.yml`、`project.pbxproj` 或 PCM fixture。

#### 改動與測試

| Finding | 本批改動 | 驗證 |
|---|---|---|
| H1 | `SpeechTrim.analyze` 每圈讀取、Int16→Float32、餵 analyzer 包進 `autoreleasepool`，每圈即釋放 Foundation 暫存 | `testFiveMinuteAnalysisMemoryStaysBounded`：5 分鐘合成 PCM，`mach_task_basic_info` 採 RSS 峰值，<8 MiB |
| H1 同型 | `GroqTranscription.makeUpload` 每圈讀取與寫入包進 `autoreleasepool` | `testFiveMinuteUploadMemoryStaysBounded`：同一 detached job 連續組包，每次 readChunk 採 RSS，<8 MiB；不送 HTTP |
| M1 | 刪除 controller 中 `uploadTask == nil && analysis == nil && reason != nil` 的不可達分支 | WebAudio 接線斷言、iPhone SDK 型別檢查；正式首次一定帶 analysis、重送不帶 reason |
| M2 | 刪 Shared upload 的 reason 入口，註解改為首次接分析結果／手動重送；controller 不再傳 reason | 原首次傳輸測試改成 finish→分類窗產生 analysis→upload，手動停止／恰好 10 分鐘 HTTP 各 1；中斷／寫檔失敗在 finish 回 nil、不進上傳 |
| M4 | 保留 `Task.detached` 並註明分析必須在 MainActor 之外，避免未來預設隔離改變執行位置 | 原生串流測試與 SDK 型別檢查；不以 macOS 測試冒稱鍵盤 UI 驗收 |
| L1 | 補 `testManualRetryAfterAppDeletesPCMClearsPendingWithoutHTTP`，不改產品行為 | 正式 recordings 目錄經主 App deleteAll 後，不先 recover 直接手動重送；HTTP 0、idle、audioURL/pending/lastError 清空、canBegin=true 且新錄音成功（涵蓋不被 recovery blocked 卡住） |
| L5 | 更新本節開頭完整環境建置／測試狀態 | 派工端提供：沙箱外正式 generic/platform=iOS、CODE_SIGNING_ALLOWED=NO，BUILD SUCCEEDED；SoundAnalysis 自動連結，xcodegen 因新檔更新 project.pbxproj；完整環境原 SharedTests 164/164 |

WebAudio 的舊斷言仍要求已刪除的 reason 參數，獨立審查發現後交未參與該輪審查的修復者更新單行斷言；乾淨 context 審查者再讀並獨立執行該測試通過。

#### 記憶體修前／修後

macOS 本機代量，MiB=1,048,576 bytes；先跑 1 秒靜音讓分類器實際產生窗，基準在暖機完成、長錄音工作開始前。PCM 以 truncate 建成 5 分鐘 16 kHz mono Int16，不整段載入；分析每 2ms 背景採樣，組包在每次讀取採樣。以下前後均為獨立啟動同一組兩條測試，非把第一窗當基準。

| 5 分鐘操作 | 修前 RSS 峰值增量 | 修後 RSS 峰值增量 | <8 MiB |
|---|---:|---:|---|
| analyze | 15.03125 | 3.671875 | 紅→綠 |
| makeUpload | 9.078125 | 0.000000 | 紅→綠 |

0 MiB 表示此輪既有 allocator resident pages 足以重用，不代表完全不配置記憶體。全套執行時另量得分析 3.6875 MiB、組包 0 MiB；記憶體回歸應另外獨立啟動，避免其他測試的配置高水位掩蓋缺陷。這些數字不證明 iPhone Release 的總 RSS／Jetsam 安全；L2 無分析逾時仍為殘餘風險。

#### 檢查結果

- 依 `ios/README.md` 重建正式 macOS SharedTests（無 SAYIT_EXPERIMENT），167 項：166 通過、1 個沙箱環境失敗；SpeechTrim 10/10、RecordingUpload 20/20。唯一失敗為未改動的 `LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen`：備份排除屬性讀回 `Optional(false)` 而非 `Optional(true)`；另單跑同樣失敗。未修改此範圍外程式來繞過。
- 本次不能把「派工端完整環境舊版 164/164」算作新增後 167/167；新增後全套仍需完整環境重跑。
- `node --test ios/Tests/web-audio-capture.test.cjs`：29/29、exit 0。
- `xcrun --sdk iphoneos swiftc -typecheck -target arm64-apple-ios17.0 -sdk "$(xcrun --sdk iphoneos --show-sdk-path)" -module-cache-path /private/tmp/vad-fix1-ios-module-cache ios/Shared/*.swift ios/Keyboard/*.swift`：exit 0。
- `git diff --check`：通過。
- logs：`/private/tmp/vad-fix1-before.log`、`vad-fix1-memory-after.log`、`vad-fix1-after.log`、`vad-fix1-sandbox-failure.log`、`vad-fix1-web-final.log`、`vad-fix1-ios-typecheck.log`（後五者同目錄）。測試腳本 `/private/tmp/run-vad-fix1-tests.sh` 依 README 編譯；暫存檔非永久 artifact。

#### 消融實驗

變體只在 `/private/tmp/vad-fix1-ablation/Shared` 編譯，正式工作樹保持修後版本。產品碼沒有新增函式／型別／參數／額外守衛；新增測試與 RSS 量測 helper 是本卡明列的驗收工具，不當成待刪產品機制。

| 元素 | 拿掉後結果 |
|---|---|
| analyze 每圈 autoreleasepool | 換回修前讀檔 loop、重建並單跑分析記憶體測試：18.828125 MiB，超過 8 MiB，紅；保留 |
| makeUpload 每圈 autoreleasepool | 僅換回修前組包 loop、重建並單跑組包記憶體測試：9.234375 MiB，超過 8 MiB，紅；保留 |
| pool closure 的 EOF false（原 break 等價改寫） | 改為 true，短 PCM 測試 8 秒無法完成而逾時；保留。一般短 PCM／EOF 為實際生產者，不是新增防禦 |
| 非 MainActor 說明註解 | 不影響執行結果；M4 明列要求，保留，不把註解當額外產品機制 |

消融 logs：`/private/tmp/vad-fix1-ablate-analysis.log`、`vad-fix1-ablate-upload.log`、`vad-fix1-ablate-eof.log`（同目錄）。M3 CancellationError、L2 無逾時、L3 Swift 5.0、L4 semaphore 全部保留原狀。

#### 審查與交回

獨立計劃閘無 HIGH；乾淨 context 的 blind／edge／acceptance 唯讀審查未留下本批 correctness finding，WebAudio 斷言修後另驗通過。這是本批 patch 審查結果，不替代派工端正式 re-review、完整環境 167 項全綠或實機驗收。

等你動手：完整環境依 README 重建 SharedTests 跑 167 項，並獨立啟動兩條記憶體測試；再由主控重審。iPhone Release 1／5／10 分鐘、最舊支援機型與 Jetsam／延遲驗收照原計畫保留。

```sh
# 本機暫存腳本仍在時：完整環境重跑全部
zsh /private/tmp/run-vad-fix1-tests.sh
# 否則照 ios/README.md 重新建立 bundle，再單獨啟動記憶體回歸：
xcrun xctest -XCTest 'SayItSharedTests.SpeechTrimTests/testFiveMinuteAnalysisMemoryStaysBounded,SayItSharedTests.SpeechTrimTests/testFiveMinuteUploadMemoryStaysBounded' "$IOS_XCTEST_ROOT/SharedTests.xctest"
```

自動工作已完成：指定修復、回歸測試、修前修後 RSS 量測、消融、SDK 型別檢查與文件更新；沒有 commit／對外 API。


### 修復批 2

2026-12-06。僅修改兩份測試及本節，未 commit、未呼叫外部 API、未改工作樹產品碼。既有 unreachable catch 警告保留。

**NO-GO：指定改動已完成，但分析反證假綠，全套另有既有沙箱失敗。**

#### 改動與驗證

- [x] 讀 README、iPhone 實作紀錄與修復批 1。
- [x] 同一段 300 秒 PCM 連續 analyze 三次，各量 RSS 增量、取最小值，維持 8 MiB；逐次驗空 ranges。
- [x] 組包門檻降為 3 MiB。
- [x] 原生接線補 analysis: analysis 傳參斷言。
- [x] 依 README 建正式 SharedTests（不帶 SAYIT_EXPERIMENT），完整連跑十次。
- [x] /tmp 副本移除各 pool，各獨立啟動對應測試三次。
- [x] Node 正向及漏參數反證。
- [ ] 全套十次全綠：每次均 166/167，唯一失敗為既有 LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen，Optional(false) 不等於 Optional(true)。
- [ ] 分析移除 pool 三次全紅：實測三次皆假綠。

#### 有修正：完整連跑數字

單位 MiB；每次兩條記憶體測試皆綠。全套失敗均為上述備份屬性問題，未跳過或修改。

| 次數 | 分析三筆增量／最小值 | 組包 | 全套 |
|---|---|---|---|
| 1 | [2.3125, 5.84375, 2.15625] MiB；最小值：2.15625 | 0.0 MiB | 166/167 |
| 2 | [2.296875, 4.46875, 2.15625] MiB；最小值：2.15625 | 0.0 MiB | 166/167 |
| 3 | [2.390625, 2.859375, 2.34375] MiB；最小值：2.34375 | 0.0 MiB | 166/167 |
| 4 | [2.28125, 0.046875, 2.203125] MiB；最小值：0.046875 | 0.0 MiB | 166/167 |
| 5 | [2.328125, 2.171875, 3.5] MiB；最小值：2.171875 | 0.0 MiB | 166/167 |
| 6 | [2.40625, 5.890625, 2.21875] MiB；最小值：2.21875 | 0.0 MiB | 166/167 |
| 7 | [4.0, 8.375, 3.5] MiB；最小值：3.5 | 0.0 MiB | 166/167 |
| 8 | [2.359375, 2.25, 2.1875] MiB；最小值：2.1875 | 0.0 MiB | 166/167 |
| 9 | [4.25, 2.328125, 8.0625] MiB；最小值：2.328125 | 0.0 MiB | 166/167 |
| 10 | [2.625, 2.15625, 8.140625] MiB；最小值：2.15625 | 0.0 MiB | 166/167 |

額外建置後首跑也是 166/167：分析 [2.34375, 2.21875, 6.5]、最小 2.21875，組包 0。

#### 副本反證

副本位置 /private/tmp/vad-fix2/{analysis,upload}/ios/Shared。分析移除 pool closure 改回 while/break；組包 pool 改成 do scope。未改工作樹產品碼。

| 次數 | 無分析 pool 三筆增量 → 最小值 | 分析 | 無組包 pool | 組包 |
|---|---|---|---|---|
| 1 | [12.765625, 6.296875, 2.234375] MiB；最小值：2.234375 | 綠（反證失敗） | 9.203125 MiB | 紅 |
| 2 | [12.671875, 8.359375, 3.09375] MiB；最小值：3.09375 | 綠（反證失敗） | 9.203125 MiB | 紅 |
| 3 | [16.5625, 2.34375, 4.5625] MiB；最小值：2.34375 | 綠（反證失敗） | 9.21875 MiB | 紅 |

另跑無分析 pool 副本全套三次，分析三筆分別 [12.625, 2.375, 2.234375]、[12.609375, 2.203125, 2.203125]、[11.375, 2.1875, 2.203125]，該分析測試皆綠。副本全套另有字表路徑缺資源等失敗，不作全套通過證據。

查證事實：移除分析 pool 的第一筆皆 >8，後續下降至與正常版本重疊。推論：既有 resident pages 被後續分析重用，讓重新設基準後的 RSS 增量變小；取最小值無法可靠區分缺陷。不能靠降低門檻取得有餘裕的分界。

**建議改規格**：三次各啟動獨立程序，避免前次配置污染後次基準，再依實測選統計量與門檻；本批未擅自採用。三問：生產者是同程序連續分析；本測試每次固定三次；目前機制能排固定突波，但在移除 pool 的動機情境下不會可靠 fire。這項假綠不是沙箱限制。

#### JS、消融與檢查

Node 全套 29/29、exit 0。副本僅移除 controller 的 `, analysis: analysis`，以 `--test-name-pattern='原生接線'` 執行，exit 1，明確在新增第 325 行 match 斷言失敗。

| 元素 | 拿掉後結果 |
|---|---|
| 三次迴圈／增量陣列／min（本卡明列機制；無新函式、型別、參數或守衛） | 未另移除量測機制；以產品缺陷變體驗辨識力，三次皆假綠。消融未完整達標；列建議改規格，未擅自刪除明列要求 |
| 組包 3 MiB 門檻 | 舊 8 在本次 9.20–9.22 也會紅；依明列要求保留 3，正常 0 與缺陷 >9 有餘裕 |
| 新增傳參斷言 | 產品副本移除參數後新斷言紅；保留 |
| 分析／組包 pool（非本批新增） | 前者最小值假綠、後者 3/3 紅；未宣稱兩者皆抓到 |

`git diff --check` 通過。未執行獨立審查閘或 iPhone 裝置驗收。

#### 證據與交回

暫存 logs：/private/tmp/vad-fix2/full-{1..10}.log、analysis/run-{1..3}.log、upload/run-{1..3}.log、analysis/full-{1..3}.log；JS 為 /private/tmp/vad-fix2-web.log、/private/tmp/vad-fix2-web-ablate.log。反證重建腳本 /private/tmp/vad-fix2/verify.sh。暫存檔非永久 artifact。

完整環境先照 README 匯出 OpenCC、重建 SharedTests，再執行：
```sh
zsh /private/tmp/vad-fix2/rerun-full.sh "$IOS_XCTEST_ROOT/SharedTests.xctest"
```
腳本逐次保存 log／exit code；暫存檔若已清除，重複 `xcrun xctest "$IOS_XCTEST_ROOT/SharedTests.xctest"` 十次並逐次記錄。仍需另解決分析反證假綠，不能把完整環境重跑當作已修復量測方法。


### 修復批 2b

2026-12-06。僅改 `ios/Tests/SpeechTrimTests.swift` 的分析記憶體測試與追加本節；產品程式碼、組包測試與 WebAudio 測試保持進場版本。未 stage／commit，未打外部 API。

**本批量測回歸 GO：全套連跑十次，指定分析測試 10/10 綠；移除分析 pool 的獨立程序 5/5 紅。整套仍非全綠：每次都是既有沙箱備份屬性失敗，166/167。**

#### 方法與門檻

- 先分析 1 秒 PCM 暖機；檔案 truncate 成 300 秒、16 kHz mono Int16，不整段載入。
- `malloc_zone_statistics(nil, &stats)` 加總所有 malloc zones，取 `size_in_use` 換算 MiB。timer 準備完成、尚未 resume 時取基準；單次 analyze 期間由 serial queue 每 2 ms 採樣峰值，結束 cancel 並 sync 讀峰值，另用 defer 涵蓋 throw 清理。
- 斷言「峰值 − 基準 < 12 MiB」。刪除三次重跑、增量陣列與 min，不新增產品參數或 hook。
- 校準時正常全套約 8.2 MiB，移除 pool 五筆為 17.369537、17.087402、16.992981、17.480179、17.141846 MiB。直接套舊 RSS 的 8 MiB 會讓正常版紅，故依新指標選 12，而非挪動門檻掩蓋重疊。
- 下列最終重建後數字：正常最大與門檻相距逾 3 MiB，缺陷最小與門檻相距逾 4 MiB；不需改用 1 分鐘 vs 10 分鐘。這只證明此 macOS 環境的 malloc 存活配置可辨識回歸，不涵蓋所有 VM／RSS，更不等於 iPhone Release Jetsam 驗收。

#### 最終版完整連跑十次

依 `ios/README.md` 匯出 OpenCC、用 swiftc 建正式 SharedTests（無 SAYIT_EXPERIMENT），每輪獨立啟動完整 XCTest bundle；未跳過任何測試。單位 MiB。

| 次數 | 分析 heap 峰值增量 | 分析測試 | 組包 RSS 增量（<3） | 整套 |
|---|---:|---|---:|---|
| 1 | 8.174728 | 綠 | 0.000000 | 166/167 |
| 2 | 8.211166 | 綠 | 0.000000 | 166/167 |
| 3 | 8.179337 | 綠 | 0.000000 | 166/167 |
| 4 | 8.191040 | 綠 | 0.000000 | 166/167 |
| 5 | 8.285187 | 綠 | 0.000000 | 166/167 |
| 6 | 8.202942 | 綠 | 0.000000 | 166/167 |
| 7 | 8.270203 | 綠 | 0.000000 | 166/167 |
| 8 | 8.308167 | 綠 | 0.000000 | 166/167 |
| 9 | 8.249573 | 綠 | 0.000000 | 166/167 |
| 10 | 8.285385 | 綠 | 0.000000 | 166/167 |

唯一失敗每輪均是 `LocalRecordsTests.testFailedBackupExclusionIsRetriedOnNextOpen`：備份排除屬性 `Optional(false)` 不等於 `Optional(true)`，與修復批 2 相同。不能將十次指定測試綠寫成整套全綠。

#### 移除 analyze pool 的反證

`/private/tmp/vad-fix2b/analysis/ios/Shared/SpeechTrim.swift` 只把 analyze 的 pool loop 還原成 while/break；用最終版同一份測試重建，獨立啟動五次。工作樹產品碼未動。

| 次數 | 分析 heap 峰值增量（MiB） | 結果 |
|---|---:|---|
| 1 | 16.878448 | 紅（超過 12） |
| 2 | 16.865051 | 紅（超過 12） |
| 3 | 17.330948 | 紅（超過 12） |
| 4 | 16.759155 | 紅（超過 12） |
| 5 | 17.218231 | 紅（超過 12） |

獨立審查另用同一無 pool bundle 跑全套順序，基準 7.203949、增量 17.290192 MiB，指定測試仍紅；排除負向單測基準約 1 MiB、正常全套基準約 7 MiB 的差異掩蓋缺陷。負向副本缺其他資源，該副本整套結果不作產品通過／失敗判定。

#### 其他回歸與消融

- WebAudio：`node --test ios/Tests/web-audio-capture.test.cjs`，29/29、exit 0；原生 analysis 傳參斷言保持原樣。
- 組包：十次正常值見上表；另重跑修復批 2 的既有無組包 pool bundle 三次，9.218750／9.171875／9.187500 MiB，全部在 3 MiB 門檻紅。
- 新增函式只有測試內的 heap 讀值 helper；沒有新增型別、參數、分支或守衛。serial timer、cancel／sync／defer 與暖機沿用既有測試機制。

| 元素 | 拿掉後結果 |
|---|---|
| heap 讀值 helper 整個刪除 | 副本重建失敗：三處 `cannot find 'heapMB' in scope`；這是編譯證據，不冒稱行為驗證 |
| helper 的 malloc 統計讀取，改固定 0（與無 pool 同時存在） | 重建後指定測試 exit 0、增量 0，缺陷假綠；存活配置量測是本卡 AC，保留，負向測試在恢復統計後 5/5 紅 |
| 期間 timer 採樣（既有機制，本卡明列峰值要求） | 副本只留結束時取樣，無 pool 增量 13.414429、仍紅；這只能證明該輪回傳時仍有配置，不能證明結束值等於期間峰值。保留指定的 timer 峰值採樣，未擅自修改 AC |
| analyze pool（產品未改，只動暫存副本） | 最終版 5/5 紅，見上表；新方法能抓到原先 RSS 最小值漏掉的缺陷 |

計劃與實作各有獨立乾淨 context 唯讀審查；量測與同步無 HIGH correctness finding。`git diff --check` 通過。沙箱外整套與 iPhone 實機仍未驗，未修改範圍外產品以繞過沙箱問題。

#### 證據與交回

暫存根 `/private/tmp/vad-fix2b/`：`final/run-{1..10}.log`、`analysis-final/run-{1..5}.log`、`final-results.txt`、`analysis-final-results.txt`、`web.log`、`upload-ablation-results.txt`、`no-heap/build.log`、`no-statistics-results.txt`、`no-sampling-results.txt`、`reviewer-analysis-full.log`。校準記錄在 `probe/first.log`、`fixed/run-{1..10}.log` 與 `analysis/run-{1..5}.log`，不要與 12 MiB 最終驗收混用。暫存檔非永久 artifact。

沙箱外重跑：依 README 重新建 SharedTests 後執行（替換成該次 bundle 路徑）：

```sh
for n in {1..10}; do
  xcrun xctest "$IOS_XCTEST_ROOT/SharedTests.xctest" > "/private/tmp/vad-2b-external-$n.log" 2>&1
  echo "第 $n 次 exit=$?"
done
```

等你動手：完整環境確認既有備份屬性測試全綠，並由主控正式 re-review；iPhone Release／Jetsam 驗收沿原計畫。自動已完成：指定測試更換指標、10 次全套內正向、5 次負向、組包／JS 回歸、消融與本節紀錄。無 commit。


### 修復批 2c

2026-12-06。僅改分析記憶體測試與追加本節；未 commit、未呼叫外部 API、未修改工作樹產品碼。保留進場其他變更。

**本批沙箱內驗收通過：正確版指定測試 5/5 綠；暫存副本拿掉 analyze 的 autoreleasepool 後 3/3 紅。沙箱外十次全套交派工端，尚未執行。**

2b 的 12 MiB 絕對門檻已移除；本節取代 2b 對該門檻的有效性結論。派工端提供的沙箱外重審顯示正確版固定成本隨環境改變，絕對門檻會誤判；該背景數據不是本批重測結果。

沿用 1 秒 PCM 暖機、malloc size_in_use、serial queue 每 2 ms 峰值取樣、cancel／sync／defer 清理。測試內先量 60 秒、再量 300 秒，分別在 truncate 完成後取基準；斷言 delta(300) − delta(60) < 3 MiB，不再斷言單筆絕對增量。錯誤訊息與 stdout 都列兩筆 delta 及差值。未新增產品參數或 hook。

#### 沙箱內實測

依 README 正式 SharedTests 建置方式（無 SAYIT_EXPERIMENT），每輪獨立啟動指定測試；正負向各自循序重跑，兩組執行時間有重疊。單位 MiB。

| 版本／次數 | delta(60) | delta(300) | 差值 | 結果 |
|---|---:|---:|---:|---|
| 正確版 1 | 8.028854 | 8.058395 | 0.029541 | 綠（exit 0） |
| 正確版 2 | 8.099457 | 8.238220 | 0.138763 | 綠（exit 0） |
| 正確版 3 | 8.098999 | 8.137085 | 0.038086 | 綠（exit 0） |
| 正確版 4 | 7.923615 | 8.261292 | 0.337677 | 綠（exit 0） |
| 正確版 5 | 8.048416 | 8.199554 | 0.151138 | 綠（exit 0） |
| 無 pool 副本 1 | 9.507019 | 17.040039 | 7.533020 | 紅（exit 1） |
| 無 pool 副本 2 | 9.890228 | 16.970367 | 7.080139 | 紅（exit 1） |
| 無 pool 副本 3 | 9.861420 | 17.363754 | 7.502335 | 紅（exit 1） |

差值正確版 0.029541–0.337677，缺陷版 7.080139–7.533020，與 3 MiB 門檻分離。此結果僅為 macOS 沙箱 heap 回歸驗證，不代表全套、沙箱外或 iPhone Release／Jetsam 驗收。

#### 消融實驗

| 新增元素 | 拿掉後結果 |
|---|---|
| 測試內 measurePeakDelta 函式 | /tmp 副本刪除後重建失敗：cannot find measurePeakDelta in scope；僅編譯證據 |
| seconds 參數 | /tmp 副本刪除後重建失敗：cannot find seconds in scope、argument passed to call that takes no arguments；僅編譯證據。60／300 秒為本卡明訂輸入 |
| 差值斷言與長短量測 | 無 pool 副本 3/3 在此斷言紅，證明指定回歸可被抓到 |
| 失敗訊息組裝 | check-message.py 對三份實際失敗訊息斷言兩筆 delta 與差值格式；移除訊息後同一格式檢查不成立，保留明訂診斷內容 |

未新增型別、分支或守衛；heap helper、timer、清理與 ranges 斷言為既有機制搬入量測函式。沒有「依消融刪除」的守衛或退路。未以編譯失敗冒充行為驗證。未另啟獨立審查，本批交回派工端 re-review。

#### 可直接重跑的腳本與證據

建置及執行腳本：`/private/tmp/vad-fix2c/run.sh`。從任意目錄貼上：

```sh
# 沙箱外：重新建置正式 SharedTests，十次完整執行；每次 exit 與完整 log 均保留
ROOT=/private/tmp/vad-fix2c-external bash /private/tmp/vad-fix2c/run.sh full 10
# 指定正確版／無 pool 副本，會各自重建；產品碼只複製至 ROOT/Shared 後變異
ROOT=/private/tmp/vad-fix2c-positive-repeat bash /private/tmp/vad-fix2c/run.sh single 5
ROOT=/private/tmp/vad-fix2c-negative-repeat bash /private/tmp/vad-fix2c/run.sh no-pool 3
```

腳本逐次回報 exit，不因預期紅中斷迴圈；請按每份 run-N.log 與 exit 判定全套結果，不以腳本本身 exit 0 作全綠證據。ROOT 請用新的暫存目錄。

本批證據：`/private/tmp/vad-fix2c/{positive,negative}/build.log` 與 `run-N.log`；消融編譯證據在 `no-helper/build.log`、`no-parameter/build.log`；訊息斷言腳本 `check-message.py`。暫存檔非永久 artifact。`git diff --check` 通過。

等你動手：派工端沙箱外十次全套與獨立重審。自動已完成：測試改用差值、沙箱內正負向驗證、消融與紀錄。無 commit。

### 派工端沙箱外驗收（2026-12-06）

- 正確版完整 SharedTests 連跑 10 次：**10/10 皆 167/167**（腳本 `/private/tmp/vad-fix2c/run.sh full 10`，證據 `/private/tmp/vad-fix2c-external/`）。
- 移除 analyze autoreleasepool 副本 3 次：紅 2 次（差值 7.07、6.29 MiB），綠 1 次。
- 代決：分析記憶體測試定位為「多數情況抓得到回歸的警示」，不保證每次攔下；正確版零誤報才是 CI 的硬要求，已滿足。不再調門檻或追加量法（已四輪），真正的記憶體驗收以 iPhone 實機 `recording-memory.log` 與 JetsamEvent 為準。若要改，改這支測試即可，不影響產品碼。
- iOS Release `xcodebuild generic/platform=iOS CODE_SIGNING_ALLOWED=NO`：BUILD SUCCEEDED（修復批 1 後重建）。
