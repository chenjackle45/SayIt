# SayIt — 共用規則

> Tauri v2 + Vue 3 + Rust 語音轉文字桌面應用，另有 iPhone（`ios/`）與 Android（`android/`）兩個原生 App。單人維護、有社群 PR、macOS／Windows 雙平台發版。
> 本檔給所有寫碼與審查工具讀；Claude Code 專用的設定在 `CLAUDE.md`。
> 規則分三層（2026-09-11 起）：本檔只放全 repo 都要知道的；`.claude/rules/*.md` 依要改的路徑讀；流程走 `docs/development-process.md`。`_bmad-output/project-context.md` 降為歷史參考，不再新增。

## 動工前：依路徑讀規則

每份 `.claude/rules/*.md` 的檔頭 `paths` 寫明它管哪些路徑。動工或審查前：

1. 在要修改（或受審）的 repo 根目錄執行 `grep -n '^  - ' .claude/rules/*.md`，列出每份規則管的路徑。
2. 拿要改（或受審）的檔案逐一比對，命中的規則檔讀全文。一個檔可能命中兩份以上，全部都讀。
3. `ios/`、`android/` 目前沒有對應的規則檔，改讀 `ios/README.md`、`android/README.md`。

審查者要在報告裡列出實際讀了哪些規則檔；沒有命中就寫「無命中」。

## 讀什麼

| 想知道 | 讀哪裡 |
|------|------|
| 從需求到發版怎麼走、社群 PR 怎麼接、閘門多重 | `docs/development-process.md` |
| 對外說過要做什麼、交付了沒 | `docs/community-commitments.md`（發版前必對帳） |
| 五種常見改動的食譜、pre-commit 清單 | `docs/development-guide.md` |
| IPC 契約表、Tauri macOS 注意事項 | `.claude/rules/ipc.md`（碰 `src-tauri/**`） |
| shadcn-vue、拍板 demo | `.claude/rules/ui.md`（碰 `src/views`／`src/components`） |
| 五語系、更新摘要彈窗 | `.claude/rules/i18n.md` |
| CI、發版硬規則、Secrets、自動更新 | `.claude/rules/release.md`（碰 `.github`／`scripts`／版本檔） |
| Windows 鍵盤 hook、貼上時序 | `.claude/rules/windows.md`（碰四個 Windows 相關 plugin） |
| UX/UI 規範 | `_bmad-output/planning-artifacts/ux-ui-design-spec.md` |
| 架構決策 | `_bmad-output/planning-artifacts/architecture.md` |

## 雙視窗架構

```
 ┌─────────────────────────────────────────────────┐
 │                  Tauri Backend (Rust)            │
 │  lib.rs ─ plugins/ ─ clipboard_paste.rs         │
 │                      hotkey_listener.rs          │
 │                      keyboard_monitor.rs         │
 │                                                  │
 │  ┌─── invoke() ──┐     ┌─── emit() ────┐        │
 │  │               │     │               │        │
 │  ▼               ▼     ▼               ▼        │
 │ ┌──────────┐  ┌──────────────────────────┐      │
 │ │   HUD    │  │      Dashboard           │      │
 │ │ index.   │  │   main-window.html       │      │
 │ │ html     │  │   MainApp.vue + Router   │      │
 │ │ App.vue  │  │   4 views + DB + Store   │      │
 │ │ NotchHud │  │   shadcn-vue UI          │      │
 │ └──────────┘  └──────────────────────────┘      │
 │  label:main    label:main-window                │
 │  400x100       960x680 (min 720x480)            │
 │  transparent   decorations, resizable           │
 │  alwaysOnTop   預設隱藏                          │
 └─────────────────────────────────────────────────┘
```

## 依賴方向規則

```
  views/ ──→ components/ + stores/ + composables/
  stores/ ──→ lib/
  lib/ ──→ External APIs (Groq / OpenAI / Anthropic)

  ❌ views/ 不可直接 import lib/
  ❌ 元件不可直接執行 SQL
```

## 關鍵禁忌（最常違反的 8 條）

1. **❌ 瀏覽器原生 `fetch`** → 用 `@tauri-apps/plugin-http` 的 `fetch`
2. **❌ Options API** → 僅 `<script setup lang="ts">`
3. **❌ views 直接呼叫 lib** → 必須透過 Pinia store
4. **❌ SQLite 存 API Key** → 只存 `tauri-plugin-store`
5. **❌ Tailwind 原生色彩** → 用語意變數（`bg-primary`, `text-foreground`）
6. **❌ `@tabler/icons-vue`** → 只用 `lucide-vue-next`
7. **❌ 手寫 UI 元件** → 用 shadcn-vue（new-york style），細則見 `.claude/rules/ui.md`
8. **❌ 直接 import Tauri event API** → 用 `useTauriEvents.ts` 封裝

## 型別命名慣例

| 後綴 | 用途 | 範例 |
|------|------|------|
| `*Payload` | Tauri Event payload | `VoiceFlowStateChangedPayload` |
| `*Record` | SQLite 資料行 | `TranscriptionRecord` |
| `*Config` | 設定物件 | `HotkeyConfig` |
| `*Entry` | 字典/列表項目 | `VocabularyEntry` |
| `*Dto` | Store 間傳遞 | — |
| `*Handle` | 資源控制 | `AudioAnalyserHandle` |

## SQLite 映射規則

- 表名：複數 snake_case（`transcriptions`）
- 欄位：snake_case（`raw_text`）→ TS camelCase（`rawText`）via `mapRowToRecord()`
- 布林：`INTEGER` → `row.was_enhanced === 1`
- null 布林：`INTEGER | null` → `row.was_modified === null ? null : row.was_modified === 1`
- 主鍵：`TEXT`（UUID，前端 `crypto.randomUUID()`）
- 參數語法：`$1, $2`（tauri-plugin-sql）
- 加欄位只追加新版 migration，**絕不改舊 migration**（食譜見 `docs/development-guide.md` §4.3）

## 開發環境與常用指令

- **Node.js 24**（見 `.nvmrc`）、**pnpm 10.28.2**（`corepack enable && corepack prepare`）、**Rust stable**
- `Cargo.lock`、`pnpm-lock.yaml` 不手改，由套件工具產生；git merge 帶進來的不在此限
- 改 `tauri.conf.json`、`Cargo.toml` 前，先確認真的需要

| 指令 | 用途 |
|------|------|
| `pnpm tauri dev` | 開發模式 |
| `pnpm build` | 完整建構（含 vue-tsc） |
| `pnpm test` | 跑 Vitest |
| `pnpm test:coverage` | 覆蓋率報告 |
| `npx vue-tsc --noEmit` | 型別檢查 |
| `cd src-tauri && cargo clippy --workspace --all-targets -- -D warnings && cargo test` | Rust 檢查（與 CI 同條件） |
| `node scripts/pre-merge-check.mjs` | 合併前檢查：依改到的檔案跑桌面前端、Rust、Android、iPhone |
| `./scripts/release.sh X.Y.Z` | 發版（bump 四處版本 + commit + tag + push；需使用者授權） |

## 閘門與 git（摘要，細則見流程文件與全域準則）

- 放不放行只看機器跑出來的結果：合併前檢查全過，而且這張卡的驗收測試都做過「把行為弄壞，測試要變紅」。審查這一步要做完：該審的要審過一次才往下走。審查提的意見不決定放行，審查只負責找案例（2026-12-23 拍板）
- 審查：codex、乾淨 context、唯讀，寫的人不審自己。每個重大問題要附怎麼重現。寫成測試或重播會紅的，修到綠、測試留下；重現不出來的記進待辦，不擋；要實機或 Windows 電腦才驗得到的，記進「仍要人驗的清單」
- 高風險改動（金鑰、鍵盤攔截、貼上時序、資料庫變更、跨裝置同步、簽章與發版）：動工前審一次計畫找案例，找到的案例寫進這張卡要補的測試 → 實作 → 雙向追溯閘（30 秒自檢）→ 審一次找案例 → 合併前檢查通過 → 提交到這張卡的分支（不用先問，回報時列出提交了哪些檔）
- 一般改動：不審計畫，其餘步驟相同。純 i18n key、純文件、純設定檔、1 到 2 行錯字不審，但碰到高風險項目時照高風險走
- 計畫和實作各只審一次。為了修審查找到的問題而改的，不再審，看測試。審過之後另外加的改動碰到高風險項目時，只對新加的那一段審一次
- 上面幾條優先於全域準則的「計劃、實作兩道審查都要過才能往下走」
- 一張卡一個工作目錄，最多同時 3 條線，一次只合一筆
- 自己的改動不開 PR（草稿也不開）：在本機審過、檢查過就併進 local main。推上 GitHub 要使用者授權，下一條的改動除外
- 不用問就可以推上 main 的改動（2026-12-23 拍板，12-24 收緊）：整筆只改測試、文件，而且不碰高風險六類。一律用 `node scripts/push-to-main.mjs` 推，它全部通過才算，推完回報。哪些檔算、哪些仍然先問，見流程文件同名的一節。會改 App 行為的改動、高風險六類、發版照舊每次問
- 除了上一條，不 push。不 tag、不 rebase、不 reset --hard；社群 PR 不在 GitHub 上直接 merge，接手後 squash 進 local main 並保留 `Co-authored-by`
- 對外留言（issue／PR）先給使用者過目再發；語氣規則見流程文件「社群」段
