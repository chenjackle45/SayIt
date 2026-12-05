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
