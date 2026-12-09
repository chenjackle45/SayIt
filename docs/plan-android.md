# SayIt Android 版開發計畫（`tw.jackle.sayit`）

> 建立：2026-12-09｜分支：`feat/android`｜狀態：已實作初版（JVM 測試＋Debug/Release 建置＋模擬器安裝通過，待實機語音驗收）

## 1. 要解決的問題

將 SayIt 的「用說的打字」體驗帶到 Android：以原生 **Android 輸入法（IME）＋主 App** 的形式，讓使用者在任何輸入框點一下麥克風說話、再點一下停止，即可將錄音送到自己設定的 Groq Whisper 轉錄，並可選配 AI 文字整理（Groq / OpenAI / Anthropic / Google Gemini）與繁中台灣字形轉換（OpenCC），直接寫入目標輸入框。

---

## 2. 本機開發與測試環境（已確認）

| 項目 | 目前環境 |
|---|---|
| Git 分支 | `feat/android`（自 `main` 切出） |
| Android SDK | `C:\Android\sdk`（`platforms/android-35`、`build-tools/34.0.0`、`platform-tools`、`emulator`） |
| JDK | `C:\Android\jdk-17`（Temurin OpenJDK 17.0.20） |
| Gradle | `C:\Android\gradle-8.10.2`（專案內附 Gradle Wrapper，確保跨機可重現建置） |
| 模擬器 AVD | `HJPLUS_Phone` |

---

## 3. Android 與 iOS 的核心差異（架構關鍵決策）

| 面向 | iOS 版（`ios/`） | Android 版（`android/`） |
|---|---|---|
| 執行程序與共用 | 主 App 與鍵盤分屬兩個程序，需 App Group ＋ Keychain Sharing | **同一 APK / 同一程序**，鍵盤（`InputMethodService`）與主 App 直接共享內部檔案、加密金鑰與設定 |
| 麥克風收音 | 鍵盤內用 WebKit `getUserMedia` 繞道 | 直接使用原生 **`AudioRecord`（16 kHz / Mono / PCM16）**，零 WebView 開銷 |
| 鍵盤啟用偵測 | 無法可靠即時偵測，需「我加好了」＋上次確認時間 | 透過 `InputMethodManager` 與 `Settings.Secure` **即時精準偵測**是否已啟用／已設為目前鍵盤，並可直接開啟系統輸入法設定與鍵盤切換器 |
| 完整取用（Full Access） | 需額外開啟「允許完整取用」 | **無此概念**，只需 `INTERNET` 與執行期 `RECORD_AUDIO` 權限 |
| 跨裝置同步 | 依賴 Apple iCloud Keychain / KVS / CloudKit（從 Mac 帶入設定與詞庫） | **無 iCloud，採獨立完整版（Standalone-first）**：Android 主 App 直接內建完整 AI 整理設定（服務商、模型、整理指示預設與自訂、短文字門檻）與本機詞庫管理（含與桌面版相容的 `sayit-dictionary` JSON 匯入／匯出） |

---

## 4. 技術選型與專案結構

- **語言與框架**：純原生 **Kotlin** ＋ **Jetpack Compose**（主 App）＋ **Android `InputMethodService`**（鍵盤介面以原生 View 或 ComposeView 實作，優先確保冷啟動速度與輸入延遲極低；建議鍵盤面板採輕量 Kotlin View/Custom Canvas 波形，避免每次叫起鍵盤的 Compose 重組開銷）。
- **SDK 目標**：`minSdk = 26`（Android 8.0+），`compileSdk = 35`，`targetSdk = 35`。
- **專案目錄**：獨立放在 repo 根目錄 `android/`（與 `ios/` 平行，不碰桌面端 `src/` 與 `src-tauri/`）。
- **共用資源復用**：
  - 視覺設計完全沿用 SayIt 暖羊皮紙＋墨色美學（`ios/App/AppStyle.swift` 與 `ios/Shared/KeyboardTokens.swift` 色票與比例，支援系統／淺色／深色）與「言」字印章圖示。
  - 繁簡轉換複用既有的 `cn2tw.bin` 緊湊二進位 Trie（由現有 `scripts/prepare-ios-opencc.mjs` 或共用腳本產出至 `android/app/src/main/assets/cn2tw.bin`），並以 `ios/Tests/Fixtures/opencc-golden.json` 的 240 筆測資跑 JVM 單元測試確保與 Mac / iOS 逐字一致。
  - 詞庫匯入／匯出相容桌面端 `src/lib/vocabularyTransfer.ts` 的 `sayit-dictionary` v1 JSON 格式。

```text
android/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle/wrapper/
└── app/
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml          # MainActivity + SayItInputMethodService + allowBackup=false
        │   ├── assets/cn2tw.bin             # OpenCC 繁中台灣字形 Trie（建置腳本產出，不進 Git）
        │   ├── res/                         # IME method.xml、圖示、字串資源
        │   └── java/tw/jackle/sayit/
        │       ├── core/
        │       │   ├── audio/               # AudioRecord 16kHz PCM 串流寫檔、RMS 計算、簡易靜音裁切
        │       │   ├── api/                 # Groq Whisper Multipart 上傳、Groq/OpenAI/Anthropic/Gemini 文字整理、Key 驗證
        │       │   ├── opencc/              # cn2tw.bin 讀取與四段 Trie 轉換器（對應 Swift 版）
        │       │   ├── session/             # RecordingSession 狀態機、InsertionLedger（防重複／晚到插入）、待重送復原
        │       │   ├── storage/             # AndroidKeyStore AES-GCM 金鑰儲存、本機記錄(JSON)、設定、詞庫、同意狀態
        │       │   └── text/                # PreviousWordDeletion、長度防爆守衛、預設整理指示與模型清單
        │       ├── ime/                     # SayItInputMethodService、語音頁、打字頁(ABC/123/符號)、修正頁、即時波形 View
        │       └── ui/                      # Jetpack Compose 主 App（首次引導、記錄＋統計、詞庫、設定五分類）
        └── test/                            # JVM 單元測試（狀態機、WAV/Multipart、API 解析、OpenCC 240 golden、撤銷/刪詞）
```

---

## 5. 功能範圍與隱私安全契約

### 5.1 核心功能
1. **語音鍵盤（IME）**：
   - **頂列**：「言」品牌標誌、語音／打字切換膠囊、錄音紅點與計時（最長 10 分鐘，9:30 起倒數）、轉文字進度條、待插入提示條（含 ✕ 放棄）。
   - **語音頁**：大麥克風膠囊（點一下開始、再點停止）、14 根原地對稱聲波條、全形逗號、刪除鍵、空白鍵、動態動作鍵（讀 `EditorInfo.imeOptions` 顯示換行／傳送／搜尋／前往／完成）、取消鍵。
   - **打字頁（離線保底）**：精簡本機 ABC（含 Shift）、123、符號鍵盤，以及 **「修正」頁**（全形標點、游標左右移、刪前一詞、刪除、撤銷剛才插入的那段、重講剛才那段／重講選取文字）；附系統輸入法切換鍵（地球鍵）。
   - **智慧插入與防呆**：
     - 錄音開始記錄輸入上下文；若轉文字期間游標／輸入框／文字未變動，自動 `commitText()`；若使用者已切換欄位或手動改字，改放頂列「點此插入」，每筆結果由 `InsertionLedger` 保證只能插一次。
     - 錄音即時追加寫入 `filesDir/recordings/<id>.pcm`（16 kHz mono Int16），切 App／收起鍵盤／逾時／401／429／離線皆保留原檔供手動重送，僅在插入成功或明確按「放棄」後刪除；上傳時分塊組裝 WAV＋multipart 暫存檔，避免大記憶體佔用。
2. **主 App（Jetpack Compose）**：
   - **首次引導（Onboarding）**：歡迎頁 → 啟用 SayIt 鍵盤（系統設定直達＋即時偵測）→ 允許麥克風權限 → 貼上並驗證 Groq API Key → 試說一句話驗證閉環。
   - **記錄頁**：未完成設定提醒條、今日／本週／累計節省時間統計卡（可展開）、按日期分組的口述記錄清單、詳情頁（整理後／原文切換、一鍵複製、刪除）。
   - **詞庫頁**：搜尋、篩選、手動新增／刪除詞條、匯入／匯出桌面版相容 JSON（自動轉成 Whisper prompt 與 AI 整理詞庫段）。
   - **設定頁**：
     - **轉錄與整理**：Groq／OpenAI／Anthropic／Gemini 四家 API Key 管理＋連線驗證；Whisper 模型（`whisper-large-v3` / `whisper-large-v3-turbo`）；轉錄語言與「固定輸出繁體中文（台灣用字）」開關；AI 整理開關、服務商／模型選擇（對齊 `modelRegistry.ts`）、精簡／積極／自訂整理指示、短文字門檻。
     - **鍵盤**：啟用狀態、切換鍵盤、麥克風權限、觸覺回饋開關、鍵盤測試輸入框。
     - **隱私**：錄音送 Groq 同意（可撤回）、各家 AI 整理同意（各記一筆、可撤回）、本機記錄開關與保留期限（永遠／30 天／7 天／不保留）、刪除全部記錄、隱私政策連結。
     - **一般／關於**：外觀（系統／淺色／深色）、版本資訊與 GitHub 連結。

### 5.2 安全與隱私紅線
- **金鑰加密**：使用 `AndroidKeyStore`（AES-256-GCM）加密後存於私有偏好檔，絕不寫入明文偏好或 SQLite；`AndroidManifest.xml` 設定 `android:allowBackup="false"` 避免被系統自動備份至雲端。
- **明確同意**：首次錄音前先確認 Groq 音訊傳送同意；首次使用某家 AI 整理服務前獨立確認，且可選「只轉文字、不整理」。每次實際上傳前重讀最新同意與金鑰。
- **不記打字內容**：打字模式純本機輸入，不記錄、不上傳任何按鍵事件。

---

## 6. 分階段實施計畫（含模擬器驗收）

採漸進交付、每階段都在 `HJPLUS_Phone` 模擬器實機驗證，避免一次寫太大難除錯：

### Phase 1：專案骨架＋核心引擎＋IME 收音閉環（MVP 探針）
- 建立 `android/` Gradle 專案（Kotlin 2.x + Compose + Coroutines + OkHttp），設定 `.gitignore`（排除 `cn2tw.bin`、`build/`、`local.properties`）。
- 實作 `core/` 純邏輯與單元測試：
  - `AudioRecorder`（16 kHz PCM16 串流寫檔 + RMS）、`WavMultipartBuilder`、`GroqTranscriptionClient`
  - `RecordingSession` 狀態機 + `InsertionLedger`
  - `KeyStoreVault`（AES-256-GCM 加密金鑰儲存）
  - `TraditionalChineseConverter`（讀取 `cn2tw.bin`，對 `opencc-golden.json` 240 筆全綠）
- 建立最簡主 App（設定 Groq Key + 啟用鍵盤 + 請求麥克風 + 測試輸入框）與最簡 `SayItInputMethodService`（錄音 → 停止 → 轉錄 → 插入）。
- **Phase 1 模擬器驗收（`HJPLUS_Phone`）**：
  1. `./gradlew testDebugUnitTest` 與 `./gradlew assembleDebug` 全綠。
  2. 啟動 `HJPLUS_Phone`，`adb install` 安裝 APK，驗證在 Android 15（API 35）下 `InputMethodService` 能否正常透過 `AudioRecord` 收音（確認 Android 14/15 背景/IME 麥克風權限無阻擋）。
  3. 在模擬器內（主 App 測試框與系統備忘錄/搜尋框）跑通完整「點麥克風 → 錄音 → 停止 → 插入文字」閉環。

### Phase 2：完整雙模式語音鍵盤 UI（對齊 iOS v2 設計）
- 實作完整鍵盤面板（深淺色 `KeyboardTokens` 色票）：
  - 頂列（品牌、語音／打字膠囊、紅點計時、進度條、待插入條、待重送條）
  - 語音頁（大按鈕、14 根即時對稱波形、逗號／刪除／空白／動態動作鍵、同意卡、環境提示卡、錯誤重試／放棄）
  - 打字頁（ABC / 123 / 符號）＋ 修正頁（全形標點、游標左右、刪前一詞、撤銷剛才那段、重講剛才那段／重講選取文字、地球切換鍵）
- 補齊 `PreviousWordDeletion`、撤銷安全條件（上下文逐字比對＋本鍵盤操作即作廢）、10 分鐘上限與 9:30 倒數。
- **Phase 2 模擬器驗收**：
  - 單元測試覆蓋狀態機、16 種環境優先序、撤銷安全條件、刪前一詞。
  - 模擬器截圖檢查深淺色鍵盤版面、語音⇄打字⇄修正切換、飛航模式離線打字、中斷保留待重送。

### Phase 3：AI 文字整理（4 家 Provider）＋ 詞庫 ＋ 本機記錄
- 實作 `TextEnhancementClient`（Groq / OpenAI / Anthropic / Gemini，含 `<think>`／`<transcript>` 清理、長度膨脹守衛、5s/30s 逾時、每家獨立同意）。
- 實作本機記錄（`LocalRecordStore`，原子 JSON 檔、保留期限清理、統計計算）與詞庫儲存（手動增刪搜 + `sayit-dictionary` JSON 匯入匯出）。
- **Phase 3 模擬器驗收**：
  - 單元測試覆蓋 4 家 Provider 請求組裝／回應解析／異常退回原文、記錄期限與統計、詞庫匯入去重。
  - 模擬器實測轉錄＋整理＋寫入本機記錄完整流程。

### Phase 4：完整主 App（Compose UI）＋ 引導流程 ＋ 整合驗收
- 實作完整 Compose 主 App（對齊 `AppStyle` 視覺與 iOS 主 App 結構）：
  - 5 步首次引導（歡迎 → 啟用鍵盤 → 麥克風 → Groq Key 驗證 → 試說一句話）
  - 主頁「記錄｜詞庫」雙分頁＋設定五分類（轉錄與整理、鍵盤、隱私、一般、關於）
- 補齊 Android 專屬打磨：深淺色跟隨系統、觸覺回饋、橫向螢幕適配、鍵盤高度比例、`android/README.md` 建置說明。
- **Phase 4 總驗收**：
  - 全部 JVM 測試＋Release 建置（確認 R8/ProGuard 規則不破壞 JSON／API 序列化）。
  - 模擬器從零安裝（全新資料）走完首次引導、錄音、整理、修正頁、記錄檢視與刪除、撤回同意、離線打字全流程並截圖核對。

---

## 7. 刻意不做（首版範圍外）

- **跨裝置雲端同步**（不自建伺服器、不接 Google Drive/Firebase Sync；先以本機詞庫 JSON 匯入匯出滿足桌面⇄Android 移轉）。
- **注音／倉頡等完整中文輸入法引擎**（打字頁定位與 iOS 相同：精簡 ABC／符號＋修正頁，用於微調口述結果與離線保底；要完整打字時按地球鍵切回 Gboard）。
- **螢幕畫面上下文讀取（Screen Context）**（需 AccessibilityService 高度敏感權限，與 Google Play 審查風險高，首版不做）。
- **Google Play 正式簽章金鑰與上架資料**（留待實機體驗確認後另行處理）。

---

## 8. 動工前需確認的事項

1. **套件名稱（Application ID）**：沿用與 iOS/Mac 一致的 `tw.jackle.sayit`，還是改用其他 ID？
2. **範圍優先順序**：是否照上述 **Phase 1 → 4** 分階段推進，先跑通 Phase 1（能在 `HJPLUS_Phone` 模擬器裡錄音→轉錄→插字）再進完整 UI 與 AI 整理？
3. **介面語言**：首版主 App 與鍵盤先以**繁體中文**為主（與 iOS 一致），還是首版就做中／英多語系（`values` + `values-zh-rTW`）？
4. **測試用 API Key**：在模擬器跑真實 Groq 端對端測試時，是由你手動在模擬器輸入你的 Groq Key，還是先用 Mock / 單元測試驗證邏輯，真 Key 留給你親自測？
