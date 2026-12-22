@AGENTS.md

# SayIt — Claude Code 專用

> 共用規則在 `AGENTS.md`（上一行引入）。本檔只放 Claude Code 才用得到的；兩邊都要遵守的規則寫進 `AGENTS.md`，不要寫在這裡。

- `.claude/rules/*.md` 會依檔頭 `paths` 自動載入。
- Codex 不會自動載入這些規則。派工單要寫：先讀受審目錄的 `AGENTS.md` 全文，照「動工前：依路徑讀規則」比對並讀規則，回報時列出實際讀了哪幾份。

## 自動化 Hooks（`.claude/settings.json`）

| Hook | 觸發時機 | 行為 |
|------|---------|------|
| `protect-config.sh` | PreToolUse（Edit\|Write） | 🔴 攔截 lock 檔修改、🟡 警告 config 檔修改 |
| `typecheck.sh` | PostToolUse（Edit\|Write） | 編輯 .ts/.vue 後自動跑 `vue-tsc --noEmit`（非阻斷，僅報告錯誤） |
| `rustfmt.sh` | PostToolUse（Edit\|Write） | 編輯 .rs 後自動執行 `rustfmt`（非阻斷） |
| `eslint.sh` | PostToolUse（Edit\|Write） | 編輯 .ts/.vue 後自動 `eslint --fix`（跳過 `components/ui/`） |

| 檔案 | 保護等級 |
|------|---------|
| `Cargo.lock`, `pnpm-lock.yaml` | 🔴 Hard block（禁止修改；git merge 帶進來的不在此限） |
| `tauri.conf.json`, `Cargo.toml` | 🟡 警告（需確認必要性） |

## Subagent

- **tauri-reviewer** — 審查 Rust↔Vue IPC 一致性（Command 註冊、Event 名稱、Payload 型別）
