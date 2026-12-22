# SayIt 開發流程

> 建立：2026-09-11（參考 NoWayLM 規則體系，依 SayIt 尺度調整：單人維護、有社群 PR、桌面 App 發版）。2026-12-22 改為依風險分軌，可同時開最多 3 條線。
> 這份講「怎麼走」；「怎麼寫」在 `AGENTS.md` 與 `.claude/rules/`；「改什麼檔」在 `development-guide.md`。

## 主線

```
 1 需求入口 → 2 分流 → 3 計畫 → 4 實作 → 5 閘門 → 6 commit → 7 發版 → 8 回承諾
```

| 站 | 做什麼 | 產物 |
|---|---|---|
| 1 需求入口 | issue、PR、自己的想法 | — |
| 2 分流 | 做不做、排哪版、走哪一軌（見「風險分軌」）；**只要對外說了「會做」就記進 `community-commitments.md`** | 承諾表一行 |
| 3 計畫 | 高風險寫 `docs/plan-<slug>.md`（要解決什麼、範圍、不做、動工前要驗），交 codex 計劃閘；一般軌不必寫計畫檔，也不跑計劃閘；大改版的拍板 demo 複製進 `docs/demos/<主題>/`（小 UI 改動不需設計稿，做完截圖給使用者看） | 計畫檔、demo |
| 4 實作 | 依 rules；hooks 自動跑型別檢查與 lint | diff |
| 5 閘門 | 雙向追溯閘 → codex 實作閘（高風險審兩次；一般審一次，審出 high 才再審一次）→ 合併前檢查（`node scripts/pre-merge-check.mjs`）通過 | 閘門紀錄 |
| 6 commit | 列檔案清單等授權；conventional commit；社群 PR 接手時 squash 並保留 `Co-authored-by` | commit |
| 7 發版 | 見下「發版」 | tag、Release |
| 8 回承諾 | 關 PR、逐串通知、承諾表銷帳 | 留言 |

## 風險分軌

| 軌 | 什麼算 | 計劃閘 | 實作後審查 |
|---|---|---|---|
| 高風險 | 碰到下面六類任一類 | 要 | 兩次，各用乾淨 context |
| 一般 | 其他改動 | 不跑 | 一次；審出 high 才再審一次 |
| trivial | 純 i18n key、純文件、純設定檔、1 到 2 行錯字 | 不跑 | 不審 |

高風險六類：

- **金鑰**：API 金鑰的讀寫、儲存、搬移、傳送
- **鍵盤攔截**：macOS 與 Windows 的全域鍵盤監聽、觸發鍵與取消鍵判斷
- **貼上時序**：貼上、剪貼簿還原、選取偵測的順序與等待時間
- **資料庫變更**：migration、搬移或刪除使用者既有資料
- **跨裝置同步**：iCloud 快照、掃碼與 Wi-Fi 同步、同步協定與格式
- **簽章與發版**：簽章、公證、金鑰與 Secrets 設定、`release.yml`、`release.sh`、自動更新。照「發版」段的步驟發一版不算，改到這些流程本身才算

判法：

- 碰到六類就走高風險，就算只改一行或只改設定檔。
- 只改畫面上的文字，沒有動到行為、資料或協定，不算碰到六類，比照純 i18n key 走 trivial。
- 改一行邏輯不是 trivial。
- 判不準就往高一級走。

**本段優先於全域準則**：全域準則要求所有非 trivial 改動都過計劃閘，這個 repo 只有高風險要過。

## 閘門

### codex 閘門

- **計劃閘**（只有高風險）：計畫成形、動工前，codex 唯讀複查（挑戰前提、漏洞、更簡解法），high 質疑收斂後才動工。派工方式見全域 `~/.claude/CLAUDE.md`「codex 雙重把關」。
- **實作閘**：建議 commit 前，codex 唯讀對抗複查這張卡相對起點的完整差異，已提交和未提交的都算；接手社群 PR 時包含作者的提交，堆疊 PR 用增量基準（見「三色分流」）；high 以上 correctness 問題必修。修復批的每個改動塊都要追得回某條 finding。
  - 高風險：第一次審完、修完，第二次換全新 context 審修好的完整 diff。第一次沒有問題也要審第二次。
  - 一般：審一次。審出 high 才在修完後換全新 context 再審一次。
- **停止條件**：同一張卡的計劃閘或實作閘審到第二次仍有 high，就停下來交使用者裁決，不開第三次。

### 合併前檢查

`node scripts/pre-merge-check.mjs`，一支指令涵蓋桌面前端、Rust、Android、iPhone。

- 比較基準是 HEAD 與 `origin/main` 的共同祖先。它依實際依賴選組：共用測試資料、字表腳本、套件版本變動時，用到的平台都會跑；對不到規則的檔案全部都跑。
- 有未提交的變更時，輸出會標「含未提交變更」，不算那個提交已通過。提交後重跑一次，拿到提交編號才算。跑的途中不要改檔，改了結果會作廢。
- 輸出裡的「未測」要照抄進回報，不能寫成通過。
- 本機通過不代表 Windows 通過，Windows 看 GitHub 的 `rust-check`。iPhone 的畫面測試與 App／鍵盤編譯也不在這支裡，跑 `bash scripts/test-ios-simulator.sh`。

### 雙向追溯閘（2026-09-11 自 NoWayLM 搬入，進實作閘前 30 秒）

實作者附一張「原始需求／症狀 ↔ diff 行」對照：

- (a) 每條需求或症狀都指得到會改變它的 diff 行；指不到 = **漏做**
- (b) 每個 diff 檔都追得回某條需求或已拍板決定；追不回 = **多做**

任一不成立，整批退回範圍重審，不進逐行審查。這關防的是「在不該做的東西上做高品質審查」。

### 小卡節流（2026-09-11 自 NoWayLM 搬入）

- 措辭、格式、命名、AC 對齊這類「規格精度型」finding 嚴重度上限 MED，不能單獨擋卡
- 目的：閘門在小卡上會自己製造 finding，每輪修復又生下一輪

### 同時開多張卡

- 一張卡一個工作目錄（`git worktree`）、一個分支，最多同時 3 條線
- 一次只合一筆進 local main；下一筆先更新到最新的 main、重跑合併前檢查，再合

### 自己的改動不開 PR（2026-12-23 拍板，比照 NoWayLM）

只有一個人開發，所以不推分支、不開 PR，草稿也不開。工具預設的收尾流程要求開草稿 PR 時，這個 repo 不照做。

1. 分支審完，併進最新的 main，對併好的版本跑合併前檢查；改到 iPhone 時再跑 `bash scripts/test-ios-simulator.sh`
2. 都通過才更新 local main，經使用者授權後推上 GitHub
3. 推上去後看 GitHub 對 main 跑的檢查，Windows 只有那裡驗得到。紅了就先修，修好才發版。iPhone 檢查排不到機器時，以本機模擬器的結果為準

外部貢獻者的 PR 照「社群 PR」段走。

## 社群 PR

### 三色分流

| 色 | 條件 | 動作 |
|---|---|---|
| 🟢 可併 | CI 綠、不違反 rules、敏感區（金鑰、原生檔案 I/O、migration）無紅旗、可獨立回退、Windows-only 程式碼標「Mac 驗不了」 | 進可併清單，使用者放行才併 |
| 🟡 需拍板 | 產品取捨、安全紅旗、拿不準的 | 做成拍板卡（HTML 決策頁）批次問 |
| 🔴 擋下 | 會破壞、有疑慮 | 留言附問題與修法建議 |

堆疊 PR 讀增量 diff（相對前一個 PR），不讀累積 diff。

### 條件併 vs 接手改

- **條件併**：留言列條件（技術細節可講），請作者改；作者兩週無回音，改為接手
- **接手改**：`git fetch` 該分支到本機 → 判風險，高風險先過計劃閘 → 補改 → 雙向追溯閘與實作閘（審作者的提交加上接手補改）→ squash 進 local main 並加 `Co-authored-by: <作者> <email>` → 使用者 push → CI 綠 → **手動關 PR**（squash 不會自動關）並留一則併入通知（列出接手改了什麼）→ 回原 issue
- fork PR 的 CI 第一次要手動 approve：`gh api -X POST /repos/{owner}/{repo}/actions/runs/{id}/approve`
- 不在 GitHub 上按 merge；不改別人的分支

### 留言規則

- 一律第一人稱「我」，白話，不過度客氣
- **沒發 PR 的回報者**：不寫機制、不寫元件名、不寫「原因是…」；只寫確認了什麼、接下來怎麼做、體驗會怎麼變
- **PR 作者**：可以講技術
- 不承諾版本號與日期；例外是「某日無回音就接手」這種對作者的期限
- 所有對外留言先給使用者過目再發；發後立刻更新承諾表

## 發版

1. 承諾表對帳：這版兌現了哪些、留言要回誰
2. push 後等 CI 三個 job 綠（`check`、`rust-check` macOS 與 Windows）；stable clippy 升級帶進的新 lint 在這裡才看得到
3. `CHANGELOG.md` 加 `## [X.Y.Z] - 日期` 區塊（Added / Fixed / Changed，附 issue、PR 與貢獻者）
4. 更新摘要彈窗：五語系 `upgradeNotice.item1`～`item5` 換成本版重點
5. 版號：有新功能升 minor，只修 bug 升 patch
6. commit 上述（純文件與 i18n，不過 codex）→ 使用者授權 → `./scripts/release.sh X.Y.Z`（bump 四處版本、commit、tag、push，需使用者授權）
7. 盯 release workflow 三平台建置到 Release 公開（`draft=false`）
8. 回承諾：關 PR、逐串通知（含「請實測回報」）、承諾表銷帳

## 計畫檔與承諾表規約

- `docs/plan-<slug>.md`：高風險必寫，一頁為限；含拍板結果、計劃閘結論、範圍、不做、動工前要驗。做完後保留，狀態改「已交付 vX.Y.Z」
- `docs/demos/<主題>/`：拍板過的 HTML demo 複製進來；計畫檔引用 repo 內路徑，不引用個人目錄
- `docs/community-commitments.md`：三段（未交付、待發出、已銷帳）；**代發任何含承諾的留言後立刻更新；發版前清一遍未交付段**

## 刻意不做（附理由，防重提）

- **多 session git 協調契約**（CAS、atomic claim、單一 integrator）：改用「一張卡一個工作目錄、一次合一筆」，最多 3 條線，不需要搶占與專職合流
- **三 reviewer `/code-review` 閘**：單人桌面 App、無金流；codex 雙閘加追溯閘與節流已夠，三 reviewer 在這個尺度會製造 finding
- **專案自己的模型分派表**：寫碼與審查用哪個模型，一律照全域準則，這裡不另寫一份
- **QA 落帳追溯閘、排程證據閘**：沒有 staging 站也沒有背景排程；真機驗證靠回報者實測與自己開 App
- **BMad Build 與 sprint-status**：v0.11 起自然停用，一頁計畫檔夠用
- **Snapshot 索引維護規約**：兩百多個檔 Grep 就夠
