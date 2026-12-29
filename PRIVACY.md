# SayIt 隱私權政策 / Privacy Policy

最後更新：2026-12-29

## 中文

SayIt（Mac、Windows、iOS 鍵盤、Android 鍵盤）是把你說的話轉成文字的工具。SayIt **沒有自己的伺服器**，開發者不會收集你的錄音、文字或金鑰。電腦版出錯時會自動送出錯誤資訊，開發者看得到，可能帶到部分文字，見下方「錯誤回報」。

### 會送出去的資料
- **錄音**：送出時，錄音直接從裝置傳到你選用的語音辨識服務（預設 Groq）轉成文字。
- **轉出的文字**：如果你開了「AI 整理」，轉出的文字會送到你選的 AI 服務（Groq、OpenAI、Anthropic 或 Google Gemini）整理。
- **你選取的文字（手機鍵盤）**：如果你先在輸入框選了字，再按 SayIt 鍵盤的麥克風說要怎麼改，那段選取的文字會和你說的指示一起送到你選的 AI 服務。沒有選字時，SayIt 不會送出輸入框裡的其他內容。SayIt 不保存選取的原文；開啟口述記錄時，會保存你說的指示和改好的結果。
- **你選取的文字（電腦版）**：如果你先選了字，再錄音說要怎麼改，那段選取的文字會和你說的指示一起送到你選的 AI 服務。選取的原文、你說的指示和改好的結果會存進這台電腦的歷史記錄。
- **前景視窗的文字（只有 Mac，預設關閉）**：在設定打開「參考螢幕上的文字」後，每次錄音時，SayIt 會讀取前景視窗看得到的文字，最多 1,200 字，和轉出的文字一起送到你選的 AI 服務，用來校正聽錯的專有名詞。只露出一部分的文字，可能會整段讀取。整理模式是「精簡」或「積極」時才會送出；自訂指示和修改選取的文字時不送。系統標示為密碼的欄位不讀。讀到的文字不存進歷史記錄，也不寫進記錄檔。
- **智慧字典學習（電腦版；Mac 預設開啟，Windows 預設關閉）**：SayIt 貼上文字後，會在最多約 20 秒內讀取你正在打字的輸入框，看你有沒有改正剛貼上的字。讀取範圍是游標前後各 50 字；讀不到游標位置時，改讀輸入框最後一段，Mac 最多 100 字，Windows 最多 600 字。只有偵測到你改了字，才會把剛貼上的整段文字和讀到的文字送到你選的 AI 服務，找出改正的詞。學到的詞和原本聽錯的寫法會存進詞庫，讀到的文字不存進歷史記錄。如果你打開了「除錯記錄」，記錄檔會留下改字前後各前 80 字，以及 AI 的回覆。你可以在「設定 → 轉錄與整理」關閉智慧字典學習。
- **錯誤回報（電腦版）**：公開發行的電腦版當掉或發生程式錯誤時，會自動把錯誤資訊送到錯誤收集服務 Sentry，開發者看得到，用來找出原因。內容包含錯誤訊息、出錯的程式位置、SayIt 版本、作業系統版本、電腦型號和電腦名稱。SayIt 不會主動附上錄音、逐字稿或金鑰，但錯誤訊息由程式自動產生，可能帶到出錯當下的部分文字。目前 App 裡沒有關閉錯誤回報的選項。手機版沒有使用 Sentry。Sentry 隱私權政策：https://sentry.io/privacy/
- **回報問題（手機）**：在「設定 → 關於 → 回報問題」按「看完整內容並寄出」後，SayIt 會打開手機的郵件 App，把你寫的話和頁面上列出的技術資料填進信裡，由你自己寄出。技術資料包含 SayIt 版本、手機機型與系統版本、最近一次連線錯誤的步驟、代碼和時間、有沒有開 VPN、SayIt 鍵盤的狀態；Android 另有正在用的鍵盤名稱和浮動麥克風的位置有沒有移動過。每一項都可以關掉，寄出前也可以修改或刪除。不附錄音、聽寫內容、金鑰、詞庫、整理指示、裝置名稱或裝置識別碼。你寄出後，開發者會看到信件內容和你的寄件信箱。最近一次連線錯誤平時存在手機上，iPhone 可能跟著系統備份一起備份；SayIt 不會自動送出。
- 這些服務如何保存、使用你的資料，**依各服務自己的政策，SayIt 無法控制，也不保證它們不保留資料**。請參考：
  - Groq 隱私權政策：https://groq.com/privacy-policy/
  - OpenAI：https://openai.com/policies/privacy-policy/
  - Anthropic：https://www.anthropic.com/legal/privacy
  - Google：https://policies.google.com/privacy

### 存在你裝置上的資料
- 設定、詞庫、歷史記錄、錄音檔存在你的裝置上。Mac 版錄音預設 3 天後自動刪除，可在設定調整。
- Mac 與選用「iCloud（Mac）」的 iPhone 透過 iCloud 鑰匙圈同步 API 金鑰。Windows 金鑰存在本機設定檔。
- Mac 的自訂提示詞、整理設定與詞庫也會透過 iCloud 鑰匙圈同步。iCloud 鑰匙圈同步採用端對端加密，開發者看不到同步內容。iPhone 預設使用這個來源，也可改用下方說明的掃碼來源。歷史記錄與錄音**不同步**。

### iOS 本機記錄
- 口述記錄（原文、整理後文字與處理時間）存在這支手機，SayIt 不上傳、不同步；記錄資料夾已標記不納入 iCloud 備份。
- 預設保存記錄、保留永遠。你可以在 App 的「設定 → 隱私」關閉保存，選擇永遠／30 天／7 天／不保留，或刪除單筆與全部記錄。關閉保存不刪除既有記錄；「不保留」不新增並清除既有可讀記錄。
- 過期記錄在鍵盤收到新結果、App 啟動與回前景、縮短保留期間時清理；列表也會過濾過期記錄。沒打開時不保證準時刪除。
- 鍵盤把錄音暫存在這支 iPhone，資料夾已排除備份。中斷、傳送失敗或尚未插入文字時，錄音會留在本機供手動重送，即使關閉口述記錄也一樣。送出並插入文字、取消、放棄或刪除全部記錄後移除。重送會使用目前設定，若來源或掃碼匯入版本不同，或手機有掃碼資料且舊錄音的來源不明，會先請你確認。

### iOS 鍵盤
- 鍵盤需要「完整取用」才能連網送出錄音。鍵盤不記錄你打的其他字。
- 轉錄與整理分別取得同意。Groq 轉錄會收到錄音與 Whisper 提示詞（可能包含詞庫的正確寫法）。選擇 AI 整理時，所選服務（Groq、OpenAI、Anthropic 或 Google Gemini）會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字。
- 設定和詞庫可來自 iCloud（Mac）或掃碼（電腦）。首次用掃碼資料傳送前，舊版同意需重新確認。每家整理服務分別記住選擇，你可以只轉文字，或在 App 分別撤回和重新同意。撤回整理同意會清除所有服務的整理同意。已送出的資料無法收回。

### 電腦同步到手機（掃碼與 Wi-Fi）
- 在電腦按「顯示同步碼」後，金鑰、設定與詞庫會加密。iPhone 主 App 會請求相機及區域網路權限。手機可透過同一 Wi-Fi 直接從電腦取得資料，連不上時可繼續掃多張碼。詞庫過大時可能需要使用區域網路。這段傳輸不經雲端或開發者的伺服器。
- 解密用的鑰匙只放在螢幕上的同步碼裡，每次都不同，兩分鐘後電腦停止提供。**同步碼包含你的金鑰**：請不要截圖或分享，在公共場所注意螢幕不要被旁人看到；如果有人拍下同步碼，請到各服務後台更換金鑰。倒數結束後，拍下的碼仍可用來解密已取得的資料。
- 手機掃碼時，相機畫面只在手機上辨識同步碼，不會儲存或上傳。
- 掃碼匯入的新 Groq 金鑰會直接向 Groq 查詢模型清單驗證，不附錄音或文字。匯入成功後，金鑰存在這支 iPhone 的本機鑰匙圈，設定與詞庫存在 App 與鍵盤共用、排除備份的本機資料夾。這些資料不經 iCloud 同步。
- 匯入後固定使用「掃碼（電腦）」，在此來源修改或刪除金鑰只影響這支 iPhone。你可在「設定 → 資料來源」切回「iCloud（Mac）」或再切回掃碼，切換會保留兩邊資料。

### Android 版
- 需要的權限：麥克風（錄音）、相機（掃同步碼）、網路（送出錄音與文字、區網同步）。
- 金鑰用 Android Keystore 加密後存在 App 私有空間。App 已關閉 Android 雲端備份，金鑰、設定、詞庫與記錄都不會被備份出去。
- 口述記錄（原文與整理後文字）存在這支手機，不上傳、不同步。錄音會暫存在 App 私有空間；中斷、送出失敗或尚未插入文字時留著供重送，成功插入、取消或刪除全部記錄後移除。
- 轉錄時，Groq 會收到錄音與詞庫裡的正確寫法（有詞庫時）。
- **浮動麥克風（選用，預設關閉，Android 13 以上）**：需要你在 App 內同意，再到系統設定開啟「無障礙」服務。SayIt 用這個權限知道鍵盤是否開著、鍵盤的位置、輸入框的類型（用來避開密碼欄）與是否有選取文字，並把你說的話寫進輸入框。浮動麥克風不讀取、不保存、也不傳送畫面內容或你打的字。只有你按下麥克風才會開始錄音。你可以隨時在 App 按「停用」，或在系統設定關閉。
- 掃碼使用 Google Play 服務的條碼辨識（ML Kit），辨識在手機上進行；Google Play 服務本身的資料處理依 Google 政策。

### 不做的事
- 不放廣告、不用廣告追蹤工具、不賣資料、不建立使用者帳號。電腦版會用 Sentry 收集錯誤資訊，內容見上方「錯誤回報」。

### 聯絡
有問題請到 https://github.com/chenjackle45/SayIt/issues 回報，手機版也可以在「設定 → 關於 → 回報問題」寄信。

---

## English

SayIt (Mac, Windows, iOS keyboard, and Android keyboard) turns your speech into text. SayIt **has no servers of its own**, and the developer does not collect your audio, text, or API keys. When the computer app hits an error, it automatically sends error information that the developer can see and that may contain some text; see "Error reports" below.

### Data that leaves your device
- **Audio**: when you submit a recording, it goes directly from your device to your speech-to-text service (Groq by default).
- **Transcribed text**: if "AI cleanup" is on, the text is sent to the AI service you chose (Groq, OpenAI, Anthropic, or Google Gemini).
- **Text you select (phone keyboards)**: if you select text in a field and then tap the mic on the SayIt keyboard to say how to change it, the selected text is sent with your spoken instruction to the AI service you chose. If nothing is selected, SayIt does not send anything else in the field. SayIt does not save the original selected text. If dictation records are on, it saves your instruction and the edited result.
- **Text you select (computer)**: if you select text and then record how you want it changed, the selected text is sent with your spoken instruction to the AI service you chose. The original selected text, your instruction, and the edited result are saved in the history on that computer.
- **Text in the front window (Mac only, off by default)**: if you turn on "Use on-screen text" in settings, SayIt reads the visible text in the front window each time you record, up to 1,200 characters, and sends it with the transcribed text to the AI service you chose, to fix misheard names and terms. Text that is only partly visible may be read in full. It is sent only in Minimal and Active modes, not with a custom prompt or when you edit selected text. Fields the system marks as password fields are not read. The text is not saved to history or written to log files.
- **Smart Dictionary Learning (computer; on by default on Mac, off by default on Windows)**: after SayIt pastes text, it reads the text field you are typing in for up to about 20 seconds to see whether you corrected the pasted text. It reads 50 characters before and after the cursor. If it cannot find the cursor, it reads the end of the field instead: up to 100 characters on Mac and 600 on Windows. Only when it detects a correction does it send the full pasted text and the text it read to the AI service you chose, to find the corrected terms. Learned terms and their misheard spellings are saved in your vocabulary; the text it read is not saved to history. If you turn on debug logging, the log file keeps the first 80 characters of the text before and after your correction, and the AI response. You can turn this feature off in Settings → Transcription & AI.
- **Error reports (computer)**: when a public release of the computer app crashes or hits a program error, it automatically sends error information to Sentry, an error collection service. The developer can see it and uses it to find the cause. It includes the error message, where in the program the error happened, the SayIt version, the operating system version, the computer model, and the computer name. SayIt does not deliberately attach audio, transcripts, or API keys, but error messages are generated automatically and may contain part of the text being handled at that moment. There is currently no option in the app to turn error reports off. The phone apps do not use Sentry. Sentry privacy policy: https://sentry.io/privacy/
- **Reporting a problem (phones)**: when you tap the send button in Settings → About → Report a problem, SayIt opens your phone's mail app with your message and the technical details listed on the page already filled in, and you send it yourself. The details are the SayIt version, phone model and system version, the step, code, and time of the most recent connection error, whether a VPN is on, and the state of the SayIt keyboard; on Android also the name of the keyboard in use and whether the floating mic has been moved. You can turn off each item, and edit or delete anything before sending. Recordings, dictated text, API keys, vocabulary, cleanup instructions, the device name, and device identifiers are not included. Once you send it, the developer sees the message and your email address. The most recent connection error is otherwise stored on your phone (on iPhone it may be included in your device backup), and SayIt never sends it automatically.
- How these services store and use your data is governed by **their own policies. SayIt cannot control this and does not guarantee they do not retain data.** See:
  - Groq: https://groq.com/privacy-policy/
  - OpenAI: https://openai.com/policies/privacy-policy/
  - Anthropic: https://www.anthropic.com/legal/privacy
  - Google: https://policies.google.com/privacy

### Data stored on your device
- Settings, vocabulary, history, and recordings stay on your device. On Mac, recordings are deleted after 3 days by default (adjustable).
- Macs and iPhones using the iCloud (Mac) source sync API keys through iCloud Keychain. Windows stores keys in a local settings file.
- Custom prompts, cleanup settings, and vocabulary from your Mac also sync through iCloud Keychain. This sync is end-to-end encrypted, so the developer cannot see the synced data. This is the default source on iPhone. You can switch to the QR source described below. History and recordings **do not sync**.

### iOS local records
- Dictation records (original text, final text, and processing times) are stored on this phone. SayIt does not upload or sync these records. The records folder is marked as excluded from iCloud Backup.
- Saving is on by default, with retention set to forever. In Settings → Privacy you can turn saving off, choose forever / 30 days / 7 days / no retention, or delete individual or all records. Turning saving off keeps existing records. No retention prevents new records and clears existing readable records.
- Expired records are cleaned when the keyboard receives a new result, when the app launches or returns to the foreground, and when retention is shortened. Lists also filter expired records. Deletion is not guaranteed to happen on schedule while unused.
- The keyboard stores recordings temporarily on this iPhone in a folder excluded from backup. If recording is interrupted, sending fails, or text has yet to be inserted, the audio stays on the device for manual retry even with history off. It is removed after successful submission and text insertion, cancellation, discard, or deletion of all records. Retrying uses the current settings. SayIt asks for confirmation if the source or QR import version has changed or if the phone has a QR import and the original source is unknown.

### iOS keyboard
- The keyboard needs "Full Access" to send audio over the network. It does not record anything else you type.
- Transcription and cleanup require separate consent. Groq receives the audio and a Whisper prompt that may include correct spellings from your vocabulary. If you choose AI cleanup, the selected service (Groq, OpenAI, Anthropic, or Google Gemini) receives the transcript, cleanup instructions (including custom instructions), and any text you select to edit.
- Settings and vocabulary can come from iCloud (Mac) or a QR import (computer). SayIt asks you to renew older consent before first sending data from a QR import. Your choice is remembered separately for each cleanup service. You can choose transcription only and withdraw or grant consent for each task in the app. Withdrawing cleanup consent clears it for all services. Data already sent cannot be recalled.

### Syncing from your computer (QR code and Wi-Fi)
- When you click "Show sync code" on your computer, SayIt encrypts your API keys, settings, and vocabulary. The main iPhone app requests camera and local network access. Your phone can receive the data directly over the same Wi-Fi or scan a sequence of codes if the connection fails. Large vocabularies may require the local network. This transfer uses no cloud service or developer server.
- The decryption key exists only inside the on-screen code, changes every time, and the computer stops serving it after two minutes. **The sync code contains your API keys**: do not screenshot or share it, and keep your screen out of view in public places. If someone captures the code, rotate your keys in each provider's console. Captured codes can still decrypt captured data after the countdown ends.
- When scanning, the camera image is used on the phone only to read the code; it is not saved or uploaded.
- The app checks a new Groq key directly with Groq by requesting the model list without audio or text. After a QR import, keys stay in the local Keychain on this iPhone. Settings and vocabulary stay in a local folder shared by the app and keyboard and excluded from backup. These imports do not sync through iCloud.
- After import, the QR (computer) source stays active. Editing or deleting a key in this source affects only this iPhone. Switch between iCloud (Mac) and QR in Settings → Data Source. Switching keeps both sets of data.

### Android
- Permissions: microphone (recording), camera (scanning the sync code), network (sending audio and text, local-network sync).
- API keys are encrypted with Android Keystore and stored in the app's private storage. Android cloud backup is disabled, so keys, settings, vocabulary, and records are not backed up off the device.
- Dictation records (original and cleaned-up text) stay on this phone and are not uploaded or synced. Audio is stored temporarily in the app's private storage. If recording is interrupted, sending fails, or the text has yet to be inserted, it stays so you can retry; it is removed after a successful insert, when you cancel, or when you delete all records.
- For transcription, Groq receives the audio and, if you have a vocabulary, its correct spellings.
- **Floating mic (optional, off by default, Android 13 and later)**: you agree in the app first, then turn on the accessibility service in system settings. SayIt uses this permission to know whether a keyboard is open, where it is, what type of text field is active (to stay away from password fields), and whether text is selected, and to insert what you said into the field. The floating mic does not read, store, or send screen content or anything you type. Recording starts only when you tap the mic. You can turn it off at any time in the app or in system settings.
- Scanning uses Google Play services barcode scanning (ML Kit), which runs on the phone; Google Play services' own data handling follows Google's policies.

### What SayIt does not do
- No ads, no ad tracking, no selling data, no user accounts. The computer app uses Sentry to collect error information; see "Error reports" above.

### Contact
Please open an issue at https://github.com/chenjackle45/SayIt/issues. On phones you can also send an email from Settings → About → Report a problem.
