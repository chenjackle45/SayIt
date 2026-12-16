# SayIt Android（`tw.jackle.sayit`）

SayIt 原生 Android 語音鍵盤（`InputMethodService`）＋主 App（Jetpack Compose），提供「按一下說話、再按一下停止、自動整理並輸入文字」的完整行動體驗。

## 功能概覽
- **原生 16 kHz PCM16 串流收音（`AudioRecord`）**：最長 10 分鐘（9:30 起倒數、錄滿自動送出），切 App 或鍵盤收起自動保留原檔待重送。
- **雙模式語音鍵盤**：
  - 語音頁：大麥克風膠囊、14 條即時對稱聲波、全形逗號、長按連刪、空白、動態動作鍵（傳送／搜尋／換行／完成）。
  - 打字頁（離線保底）：ABC（含 Shift）、123／符號，與「修正」頁（全形標點、游標左右移、刪前一詞、重講選取文字、地球鍵切換系統輸入法）。
- **Groq Whisper 轉文字 ＋ 四家 AI 文字整理**：支援 Groq、OpenAI、Anthropic、Google Gemini；支援精簡／積極／自訂整理指示、短文字門檻、OpenCC 本機台灣繁體字形轉換（與 Mac / iOS 逐字一致）。
- **本機詞庫與記錄**：支援手動增刪搜尋與桌面版相容的 `sayit-dictionary` JSON 匯入／匯出；本機記錄支援永遠／30 天／7 天／不保留，已排除系統雲端備份。
- **隱私與金鑰安全**：API 金鑰透過 `AndroidKeyStore` AES-256-GCM 加密儲存；首次傳送錄音與首次使用各家整理服務皆獨立詢問同意並可隨時撤回。

## 建置與測試

需要 JDK 17、Android SDK（API 36）、Node.js（用於產出 OpenCC `cn2tw.bin`）。

從 repo 根目錄執行：

```powershell
# 1. 產出 OpenCC 繁中台灣字形二進位 Trie（不進 Git）
node scripts/prepare-android-opencc.mjs

# 2. 跑全部 JVM 單元測試（含 240 筆 OpenCC golden 測試）與建置 Debug APK
cd android
./gradlew testDebugUnitTest assembleDebug

# 3. 建置 Release APK（含 R8 壓縮）
./gradlew assembleRelease
```

## 上架用的簽章（Google Play）

```powershell
# 建置上架用的 AAB（有上傳金鑰才會簽章）
./gradlew bundleRelease
# 產物：android/app/build/outputs/bundle/release/app-release.aab
```

- **上傳金鑰**放在 repo 外：`~/.android-keys/sayit-upload.jks`，密碼與別名在同資料夾的 `sayit-upload.properties`。`app/build.gradle.kts` 預設讀這個檔，也可用 `-PsayitUploadKeyProperties=<路徑>` 指定。沒有這個檔時 Release 照舊不簽章。
- **備份**：金鑰檔要另外加密備份到雲端，備份位置與密碼不寫在 repo。
- 金鑰真的弄丟時：Play 有開「Play 應用程式簽署」，可在 Play Console 申請重設上傳金鑰（要等 Google 審核），App 本身不用換。

## 安裝至模擬器或實機

```powershell
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n tw.jackle.sayit/.MainActivity
```

首次開啟 App 依引導啟用「SayIt 語音鍵盤」、允許麥克風權限、填入並驗證 Groq API Key，即可在任意輸入框切換到 SayIt 開始使用。
