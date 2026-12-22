---
name: verify
description: 完整驗證 — 依改到的檔案跑型別、ESLint、單元測試、Rust、Android、iPhone 檢查。在提交前或完成功能開發後使用。
---

# 完整驗證流程

在 repo 根目錄執行：

```bash
node scripts/pre-merge-check.mjs
```

## 行為規則

- 最後一行是「結果：通過」才算驗證通過；「結果：沒有需要跑的檢查」代表只改了文件，照實回報即可
- 失敗時報告完整錯誤訊息並嘗試修正，修完整支重跑
- 回報時貼「合併前檢查」整段，「未測」也要照抄
