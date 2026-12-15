# SayIt 隱私權政策 / Privacy Policy

最後更新：2026-12-15

## 中文

SayIt（Mac、Windows、iOS 鍵盤、Android 鍵盤）是把你說的話轉成文字的工具。SayIt **沒有自己的伺服器**，開發者收不到你的錄音、文字或金鑰。

### 會送出去的資料
- **錄音**：你按下錄音後，這段錄音會直接從你的裝置送到你自己填入金鑰的語音辨識服務（預設 Groq）轉成文字。
- **轉出的文字**：如果你開了「AI 整理」，轉出的文字會送到你選的 AI 服務（Groq、OpenAI、Anthropic 或 Google Gemini）整理。
- 這些服務如何保存、使用你的資料，**依各服務自己的政策，SayIt 無法控制，也不保證它們不保留資料**。請參考：
  - Groq 隱私權政策：https://groq.com/privacy-policy/
  - OpenAI：https://openai.com/policies/privacy-policy/
  - Anthropic：https://www.anthropic.com/legal/privacy
  - Google：https://policies.google.com/privacy

### 存在你裝置上的資料
- 設定、詞庫、歷史記錄、錄音檔存在你的裝置上。Mac 版錄音預設 3 天後自動刪除，可在設定調整。
- API 金鑰：Mac 與 iOS 存在 iCloud 鑰匙圈，會在同一個 Apple 帳號的裝置之間同步；Windows 存在本機設定檔。
- 自訂提示詞、整理設定與詞庫透過 iCloud 鑰匙圈同步到你自己的裝置（端對端加密，開發者看不到）。歷史記錄與錄音**不同步**。

### iOS 本機記錄
- 口述記錄（原文、整理後文字與處理時間）存在這支手機，SayIt 不上傳、不同步；記錄資料夾已標記不納入 iCloud 備份。
- 預設保存記錄、保留永遠。你可以在 App 的「設定 → 隱私」關閉保存，選擇永遠／30 天／7 天／不保留，或刪除單筆與全部記錄。關閉保存不刪除既有記錄；「不保留」不新增並清除既有可讀記錄。
- 過期記錄在鍵盤收到新結果、App 啟動與回前景、縮短保留期間時清理；列表也會過濾過期記錄。沒打開時不保證準時刪除。本 App 不在手機上保存音訊。

### iOS 鍵盤
- 鍵盤需要「完整取用」才能連網送出錄音。鍵盤不記錄你打的其他字。
- 第一次錄音前會請你同意「錄音會送到 Groq」。文字整理另行詢問是否同意將文字送往 Mac 選定的服務（Groq、OpenAI、Anthropic 或 Google Gemini）；即使兩者都是 Groq，也分別取得同意；每個整理服務第一次用到時詢問，同意過的服務之後不再重問，撤回會清除所有整理服務的同意。你可只轉文字、不整理，也可在 SayIt App 分別撤回或重新同意；已送出的錄音與文字無法收回。

### 電腦同步到手機（掃碼與 Wi-Fi）
- 在電腦按「顯示同步碼」後，金鑰、整理設定與詞庫會加密後交給你的手機：同一個 Wi-Fi 時直接從電腦傳到手機，連不上時改用螢幕上的多張碼。資料不經過任何雲端或開發者的伺服器。
- 解密用的鑰匙只放在螢幕上的同步碼裡，每次都不同，兩分鐘後電腦停止提供。**同步碼包含你的金鑰**：請不要截圖或分享，在公共場所注意螢幕不要被旁人看到；如果有人拍下同步碼，請到各服務後台更換金鑰。
- 手機掃碼時，相機畫面只在手機上辨識同步碼，不會儲存或上傳。
- iPhone 掃碼帶進來的資料只存在那支 iPhone，不會經 iCloud 同步到其他裝置。

### Android 版
- 需要的權限：麥克風（錄音）、相機（掃同步碼）、網路（送出錄音與文字、區網同步）。
- 金鑰用 Android Keystore 加密後存在 App 私有空間。App 已關閉 Android 雲端備份，金鑰、設定、詞庫與記錄都不會被備份出去。
- 口述記錄（原文與整理後文字）存在這支手機，不上傳、不同步。錄音只在送出失敗時暫存供重送，成功插入或取消後刪除。
- 掃碼使用 Google Play 服務的條碼辨識（ML Kit），辨識在手機上進行；Google Play 服務本身的資料處理依 Google 政策。

### 不做的事
- 不放廣告、不用追蹤或分析工具、不賣資料、不建立使用者帳號。

### 聯絡
有問題請到 https://github.com/chenjackle45/SayIt/issues 回報。

---

## English

SayIt (Mac, Windows, iOS keyboard, and Android keyboard) turns your speech into text. SayIt **has no servers of its own**; the developer never receives your audio, text, or API keys.

### Data that leaves your device
- **Audio**: when you record, the audio is sent directly from your device to the speech-to-text service whose API key you entered (Groq by default).
- **Transcribed text**: if "AI cleanup" is on, the text is sent to the AI service you chose (Groq, OpenAI, Anthropic, or Google Gemini).
- How these services store and use your data is governed by **their own policies. SayIt cannot control this and does not guarantee they do not retain data.** See:
  - Groq: https://groq.com/privacy-policy/
  - OpenAI: https://openai.com/policies/privacy-policy/
  - Anthropic: https://www.anthropic.com/legal/privacy
  - Google: https://policies.google.com/privacy

### Data stored on your device
- Settings, vocabulary, history, and recordings stay on your device. On Mac, recordings are deleted after 3 days by default (adjustable).
- API keys: on Mac and iOS they are stored in iCloud Keychain and sync across devices signed in to the same Apple Account; on Windows they are stored in a local settings file.
- Custom prompts, cleanup settings, and vocabulary sync to your own devices through iCloud Keychain (end-to-end encrypted; the developer cannot see them). History and recordings **do not sync**.

### iOS local records
- Dictation records (original text, final text, and processing times) are stored on this phone. SayIt does not upload or sync these records. The records folder is marked as excluded from iCloud Backup.
- Saving is on by default, with retention set to forever. In Settings → Privacy you can turn saving off, choose forever / 30 days / 7 days / no retention, or delete individual or all records. Turning saving off keeps existing records. No retention prevents new records and clears existing readable records.
- Expired records are cleaned when the keyboard receives a new result, when the app launches or returns to the foreground, and when retention is shortened. Lists also filter expired records. Deletion is not guaranteed to happen on schedule while unused. The app does not save audio on this phone.

### iOS keyboard
- The keyboard needs "Full Access" to send audio over the network. It does not record anything else you type.
- Before your first recording, SayIt asks you to agree that audio will be sent to Groq. Text cleanup requires separate consent to send text to the service selected on your Mac (Groq, OpenAI, Anthropic, or Google Gemini), even when Groq performs both tasks. Each cleanup service is asked the first time it is used, and your answer for that service is remembered, so switching back to a service you already answered does not prompt again. You can choose transcription only and can withdraw or grant audio and text consent separately in the SayIt app; withdrawing text consent clears it for all cleanup services. Audio and text already sent cannot be recalled.

### Syncing from your computer (QR code and Wi-Fi)
- When you click "Show sync code" on your computer, your API keys, cleanup settings, and vocabulary are encrypted and handed to your phone: directly from the computer over the same Wi-Fi, or through a sequence of on-screen codes if Wi-Fi is unavailable. Nothing passes through any cloud or developer server.
- The decryption key exists only inside the on-screen code, changes every time, and the computer stops serving it after two minutes. **The sync code contains your API keys**: do not screenshot or share it, and keep your screen out of view in public places. If someone captures the code, rotate your keys in each provider's console.
- When scanning, the camera image is used on the phone only to read the code; it is not saved or uploaded.
- Data an iPhone receives by scanning stays on that iPhone and is not synced to other devices through iCloud.

### Android
- Permissions: microphone (recording), camera (scanning the sync code), network (sending audio and text, local-network sync).
- API keys are encrypted with Android Keystore and stored in the app's private storage. Android cloud backup is disabled, so keys, settings, vocabulary, and records are not backed up off the device.
- Dictation records (original and cleaned-up text) stay on this phone and are not uploaded or synced. Audio is kept temporarily only when sending fails, so you can retry; it is deleted after a successful insert or when you cancel.
- Scanning uses Google Play services barcode scanning (ML Kit), which runs on the phone; Google Play services' own data handling follows Google's policies.

### What SayIt does not do
- No ads, no tracking or analytics SDKs, no selling data, no user accounts.

### Contact
Please open an issue at https://github.com/chenjackle45/SayIt/issues.
