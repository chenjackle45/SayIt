# PR #104 收尾留言稿（等 founder 過目才發）

> 發送時機：Android 分支 squash 進 main 之後。發送後在 `docs/community-commitments.md` 的 PR #104 列記下留言編號。
> 語氣依 memory `community-reply-style`：一律用「我」、白話；作者是開發者，可以講技術。

---

@h30190 謝謝你做了原生 Android 版！鍵盤、錄音、Jetpack Compose 主 App 的骨架都很完整，我直接以你的版本為基礎接手往下做。

接手後我加了幾件事：

- **從電腦同步**：電腦上的 SayIt 顯示一張同步碼，手機掃一下就帶入金鑰、整理設定和整份詞庫。同一個 Wi-Fi 時直接從電腦傳到手機，連不上時改用多張碼，全程加密、不經雲端。
- **AI 整理對齊電腦**：同一段話，手機送給 AI 的內容跟電腦一字不差，兩邊共用同一份測試資料比對。
- 首次設定改成以同步為主，手動貼上金鑰當退路；另外補了單元測試、模擬器端到端測試和 Android CI。

這些改動已經 squash 進 main，commit 裡保留了你的 Co-authored-by。因為後續改動很多、分支也換了，這個 PR 我就先關掉。Android 版會在同步功能驗收完後上架 Google Play，上架時我會再回來通知你。

再次謝謝你的貢獻 🙏
