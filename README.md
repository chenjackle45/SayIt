<p align="center">
  <img src="https://jackle.pro/media/sayit/app-icon.webp" width="96" alt="SayIt 圖示">
</p>

<h1 align="center">SayIt（言）・用說的打字</h1>

<p align="center">
  按住快捷鍵說話，放開，整理好的文字就貼進你正在用的 App。<br>
  口誤、贅字自動拿掉。Mac・Windows・iPhone 都能用，免費、開源。
</p>

<p align="center">
  <a href="https://jackle.pro/tools/sayIt"><b>官網</b></a> ・
  <a href="#下載">下載</a> ・
  <a href="https://apps.apple.com/tw/app/id6840703161">App Store</a> ・
  <a href="CHANGELOG.md">更新紀錄</a> ・
  <a href="README.en.md">English</a>
</p>

<p align="center">
  <a href="https://jackle.pro/tools/sayIt">
    <img src="https://jackle.pro/media/sayit/video/mac-demo-poster.webp" width="720" alt="SayIt 在 Mac 上按住快捷鍵說話、放開後貼上整理好的文字（點圖到官網看示範影片）">
  </a>
</p>

## 怎麼用

1. **按住**：在任何可以打字的地方，按住快捷鍵（Mac 是 `Fn`，Windows 是右 `Alt`，都能換）。
2. **說話**：照平常講話的方式說，不用字正腔圓。
3. **放開**：整理好的文字直接貼上，Line、Slack、Email、文件都一樣。

iPhone 則是切到 SayIt 鍵盤，點麥克風說話，再點一下，文字就打進輸入框。

| 你說的 | 貼上的 |
|---|---|
| 呃那個明天會議改到下午兩點不對三點 | 明天的會議改到下午三點。 |

## 特色

- **口誤、贅字自動拿掉**：「呃、那個」不見了；說錯又改口，只留最後那個說法。
- **人名、公司名越用越準**：被聽錯的詞改一次就記住，要不要套用由你決定。
- **選一段字，說一句就改好**：選起來說「改客氣一點」「翻成英文」，原文直接換成新版本。
- **整理多少你決定**：只修錯字、排成條列、照你寫的指示整理，或只轉文字不整理。
- **參考畫面上的文字（Mac，實驗功能，預設關）**：整理時參考你正在看的視窗，把人名、術語寫對。
- **說過的話都搜得到**：記錄留在你的電腦裡，按 `⌘K`（Windows 是 `Ctrl+K`）搜尋、再複製一次。
- **AI 服務自己選**：轉文字用 Groq；整理可以用 Groq、OpenAI、Anthropic 或 Google Gemini。
- **Mac 和 iPhone 自動同步**：同一個 Apple 帳號下，詞庫、整理方式、整理指示和服務金鑰會自動帶到 iPhone。

<p align="center">
  <img src="https://jackle.pro/media/sayit/mac-main.webp" width="640" alt="SayIt Mac 版主視窗">
</p>

## 下載

| 平台 | 下載 |
|---|---|
| Mac（M 系列晶片） | [SayIt-mac-arm64.dmg](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-mac-arm64.dmg) |
| Mac（舊款 Intel 晶片） | [SayIt-mac-x64.dmg](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-mac-x64.dmg) |
| Windows（64 位元） | [SayIt-windows-x64.exe](https://github.com/chenjackle45/SayIt/releases/latest/download/SayIt-windows-x64.exe) |
| iPhone（語音鍵盤） | [App Store](https://apps.apple.com/tw/app/id6840703161) |

### 第一次使用

1. 安裝後打開 SayIt，畫面會一步步帶你開權限、連上 Groq、試說第一句。
2. 到 Groq 免費申請帳號，把金鑰貼進 SayIt，按「測試」。不會申請的話看 [3 分鐘圖文教學](https://jackle.pro/tools/sayIt-groq)。
3. 到任何輸入框，按住快捷鍵說話。

<p align="center">
  <img src="https://jackle.pro/media/sayit/kb-voice-done-light.webp" width="320" alt="SayIt iPhone 鍵盤說完話後的畫面">
</p>

## 隱私與費用

錄音直接從你的裝置送到**你自己的 Groq 帳號**轉成文字。SayIt 沒有伺服器、不用註冊帳號，看不到你說了什麼。

```
你的裝置 ──錄音──▶ 你的 Groq 帳號（轉文字）
        ──文字──▶ 你選的 AI 服務（整理，可以關掉）
        SayIt 伺服器：不存在
```

- 不放廣告、不追蹤使用方式、不賣資料。
- Mac 版的錄音預設 3 天後自動刪除，可以調整；iPhone 不保存錄音。
- SayIt 不收錢。費用直接付給你選的服務；Groq 的免費方案每個模型每天 100 次，錄音每小時 30 分鐘、每天 2 小時（2026-12-31 查詢，以 Groq 當下規定為準）。用得多時要到 Groq 後台升級成付費方案。
- 完整說明見[隱私權政策](PRIVACY.md)。

## 常見問題

<details>
<summary>要付錢嗎？</summary>

SayIt 本身免費。你只會付給自己選的語音辨識和 AI 整理服務。Groq 的免費方案每個模型每天 100 次，錄音每小時 30 分鐘、每天 2 小時（2026-12-31 查詢，以 Groq 當下規定為準）。額度用完時，SayIt 會說明多久後可再試；要提高上限，可到 Groq 後台升級，照 Groq 的價格付費。
</details>

<details>
<summary>為什麼要申請 Groq？</summary>

把聲音轉成文字這一步，是用你自己的 Groq 帳號來做。這樣錄音直接從你的裝置送到 Groq，不經過任何 SayIt 的伺服器。整理文字可以用 Groq，也可以改用 OpenAI、Anthropic 或 Google，或乾脆不整理。
</details>

<details>
<summary>可以說哪些語言？</summary>

可以讓它自動判斷你說的語言，也可以指定，包含廣東話。介面有繁體中文、簡體中文、英文、日文、韓文。
</details>

<details>
<summary>iPhone 要怎麼固定輸出繁體中文？</summary>

有 Mac 的話，在 Mac 的設定把「轉錄語言」選成繁體中文，iPhone 會自動跟上。沒有 Mac 的話，到 iPhone App 的「設定 → 轉錄與整理」打開「固定輸出繁體中文」（iOS 1.0.3 起）。
</details>

<details>
<summary>Windows 也會跟 iPhone 同步嗎？</summary>

不會。同步走的是 Apple 帳號，只在同一個帳號的 Mac 和 iPhone 之間。Windows 版的設定只存在那台電腦。
</details>

<details>
<summary>Mac 版要開什麼權限？</summary>

麥克風（聽你說話）和輔助使用（把文字貼到游標的位置、讀取你選起來的文字）。第一次打開時會一步步帶你開。
</details>

<details>
<summary>Windows Defender 說它是病毒？</summary>

這是誤判。Windows 版目前沒有程式碼簽章，而全域快捷鍵和模擬貼上用到的系統功能，跟惡意程式常用的重疊，所以 Defender 偶爾會誤報。程式碼全部公開，可以自己檢查或自己建置。遇到時可以到 [Microsoft 回報誤判](https://www.microsoft.com/wdsi/filesubmission)，討論見 [#6](https://github.com/chenjackle45/SayIt/issues/6)。
</details>

有其他問題或建議，歡迎到 [Issues](https://github.com/chenjackle45/SayIt/issues) 留言。

## 開發

SayIt 桌面版是 Tauri v2（Rust）＋ Vue 3 ＋ TypeScript；iPhone 版是 Swift 寫的鍵盤擴充，在 [`ios/`](ios/README.md)。

```
  ┌──────────────────────────────────┐
  │        Tauri Backend (Rust)      │
  │  全域快捷鍵 · 剪貼簿 · 錄音       │
  └───────┬──────────────┬───────────┘
          │ invoke()     │ emit()
  ┌───────▼──┐    ┌──────▼───────────┐
  │   HUD    │    │    主視窗         │
  │ 狀態浮窗  │    │ 記錄 / 詞庫 / 設定 │
  └──────────┘    └──────────────────┘
```

- **前端**：Vue 3 ＋ TypeScript ＋ shadcn-vue ＋ Tailwind CSS
- **後端**：Rust（Tauri v2）
- **AI**：Groq Whisper（轉文字）＋ Groq／OpenAI／Anthropic／Gemini（整理）
- **儲存**：SQLite（記錄）＋ tauri-plugin-store（設定）；金鑰放在系統鑰匙圈

### 環境需求

- Node.js 24（見 `.nvmrc`）
- pnpm 10.28.2（`corepack enable`）
- Rust stable
- Xcode Command Line Tools（macOS）

### 指令

```bash
pnpm install       # 安裝依賴
pnpm tauri dev     # 開發模式
pnpm tauri build   # 建構
pnpm test          # 測試
npx vue-tsc --noEmit   # 型別檢查
```

開發流程、社群 PR 怎麼接、發版規則見 [`docs/development-process.md`](docs/development-process.md)。

### 發版

```bash
./scripts/release.sh 0.22.0
# → 更新版本號、commit、打 tag、push
# → GitHub Actions 建構 macOS 與 Windows 安裝檔，完成後自動公開
```

## 授權

[MIT](LICENSE)
