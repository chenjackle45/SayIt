# Changelog

SayIt 版本更新紀錄。

## [0.24.2] - 2026-12-31

### Fixed

- 免費額度不再高估：SayIt 原本用過時的免費上限計算，所以額度已經用完，畫面仍可能顯示剩很多。上限改成 2026-12-31 查到的數字：語音辨識每天 100 次，錄音每小時 30 分鐘、每天 2 小時；AI 整理每天 100 次、20 萬 tokens。次數優先採用 Groq 回報的數字，錄音長度和 tokens 用這台電腦的記錄估算，並標「這台估算」。付費帳號不套免費上限
- Groq 額度用完時會直接說：以前只顯示「請求過於頻繁」或「辨識失敗」。現在記錄頁和畫面上方的提示都會寫「Groq 額度用完」，Groq 有給等待時間時，也會寫大約多久後可再試；時間到了，記錄頁的額度會自動恢復。AI 整理遇到額度用完時，提示改成「AI 額度用完未整理」，原文照樣貼上

### Improved

- 辨識失敗的記錄會寫出原因：例如額度用完，並附上到 Groq 後台升級的連結。只記失敗種類和狀態碼，不存服務回傳的內容。更新前就有的失敗記錄沒有存原因，不會補上

## [0.24.0] - 2026-12-21

### Added

- 取消錄音的按鍵可以自己選：原本固定是 ESC，在終端機這類也用 ESC 的程式裡，取消錄音會連帶中斷正在跑的工作。現在到設定頁可以改成單鍵、組合鍵，或單獨一個 ⌥、Ctrl 這類按鍵，按下就取消。預設仍是 ESC
- 用 QR Code 把設定帶到手機時，多一道 4 位數確認：手機掃碼後，要輸入電腦畫面上的 4 位數才會開始傳，避免別人拍到碼就拿走你的金鑰。手機版要更新到 1.1.0（iPhone、Android）才能用這個方式同步

### Improved

- Wi-Fi 連不上時，不再自動切成多張 QR Code：電腦會先提示確認兩邊在同一個 Wi-Fi，要不要改用多張碼由你決定

## [0.23.0] - 2026-12-17

### Added

- 電腦設定一次帶到手機：在電腦版打開「同步到手機」，用手機掃畫面上的碼，金鑰、整理方式和整份詞庫一次帶過去。同一個 Wi-Fi 時直接從電腦傳到手機，連不上時改成輪播多張碼。資料全程加密，不經過任何伺服器；說過的話和錄音不同步。Mac 搭 iPhone 照舊用 iCloud 自動同步，不用掃。手機端的 Android App 與 iPhone 掃碼功能即將推出，同步頁已註明（#104）

### Fixed

- Windows 上用某些輸入法時 SayIt 會閃退（SAY-IT-6）：升級 Tauri 2.13 修正
- 設定頁補上說明：Windows 不能只用 Fn 一個鍵當快捷鍵（#106）

### Improved

- Mac 開機自動啟動改用系統原生的登入項目（macOS 13 以上，#107，感謝 @shuotao）：SayIt 會以自己的名字出現在「系統設定 → 一般 → 登入項目 → 登入時打開」，不再以開發者名稱出現在「App 背景活動」。升級時自動搬移舊設定；你之前在系統設定關掉的不會被重新打開。系統要求核准時，設定頁會提示你到哪裡核准

## [0.22.0] - 2026-12-08

### Added

- AI 整理可以參考你畫面上的文字（Mac，實驗功能，預設關閉）：語音辨識常把人名、產品名、術語聽錯，而正確寫法常常就在你正在看的視窗裡。到「設定 → 轉錄與整理」打開後，錄音時會讀取前景視窗看得到的文字（最多 1,200 字），連同逐字稿送到你設定的 AI 服務，只用來校正名詞。精簡、積極兩種整理模式生效；自訂指示與編輯模式不使用。密碼欄和完全在視窗範圍外的內容不讀，只露出一部分的文字可能會整段讀取，讀到的文字不存進歷史與記錄檔。限制：名字被聽成另一個常見人名時通常救不回來；畫面上有拼法相近的錯字時，偶爾會被帶著改錯

### Fixed

- AI 整理沒跑成時，會告訴你原因（#94）：以前整理失敗只會默默貼上原始逐字稿。現在畫面上方的提示會寫出是逾時、請求太多、改動過大、沒有回內容，還是讀不到鑰匙圈。Groq 的等待時間也從 5 秒延長到 15 秒；服務回空白時，歷史記錄不再標成「已整理」

## [0.21.0] - 2026-12-06

### Fixed

- 錄音裡沒人講話的片段，不會再冒出「謝謝觀看」「请不吝点赞 订阅 转发」這類假文字：Whisper 遇到空白或雜音時，會補上影片字幕常見的套話，SayIt 就照貼出去。現在第一次送出前，會先用內建的 Silero VAD 人聲偵測模型（MIT 授權，約 2 MB，直接包在 App 裡、不連網）剪掉沒人講話的部分，停頓不到 1 秒的不剪，每段人聲前後各留 0.5 秒；整段都沒人講話就不送出，改顯示「沒有偵測到語音」，錄音照樣保留、可以重送。手動重送一律送原始錄音，萬一判斷錯了還能救回來。以 42 段實測錄音比對，假文字從 12 段以上降到 0 段，短回答（「好」「OK」）和小聲說話都保留；1 分鐘的錄音約多花 0.1 秒處理。Whisper 用量改記實際送出的長度

## [0.20.0] - 2026-12-04

### Added

- 權限沒開會直接告訴你，補開後自動恢復：Mac 會檢查輔助使用、輸入監控、麥克風三項權限，Windows 檢查系統的麥克風隱私設定。缺哪一項，側欄、設定頁和詞庫頁就標出來，也寫出它會影響什麼（例如沒開輔助使用就不能貼上，改過的字也學不進詞庫），並附按鈕直接打開對應的系統設定頁。以前缺權限時只會看到錄音失敗，或改了字卻沒進詞庫，查不出原因。補開後兩秒內偵測到，自動重建快捷鍵與改字監聽，不用重開 App；主視窗隱藏時不查詢。App 也不再在啟動時主動跳出輔助使用的授權視窗，改由畫面引導
- 錄音最長 10 分鐘，時間到自動送出：原本錄音沒有時間上限，檔案超過 Groq 的 25 MB 才會失敗，講很久可能整段白講。現在錄滿 10 分鐘會自動停止並送出，畫面顯示「已錄滿 10 分鐘，已自動送出」；9:30 起 HUD 顯示剩餘秒數。送出的檔案一律是 16 kHz 單聲道，10 分鐘約 19 MB，已實測 Groq 收得下；麥克風不支援 16 kHz 時，先濾波再降取樣，避免高頻雜音
- 整理詞庫：詞庫頁新增「整理詞庫」，找出 AI 自動學到、但可能沒用的詞。檔名類的詞（結尾是 .md、.json、.pdf 這類）用規則找；被截斷的字和不成詞的半句話，交給你設定的 AI 整理服務判斷。只檢查 AI 學到、改正不到兩次、而且沒有正在套用的配對的詞，手動加的詞不會列出。每個詞都要你勾選才會刪，刪錯可以按復原。送出前可以展開看要送給 AI 的完整詞單：只送詞，不送轉錄內容。需要先設定 AI 整理服務與金鑰。判斷用的提示詞實測了 9 個模型，有回應的 8 個都沒把人名、品牌、術語誤列成片段

### Fixed

- 轉錄失敗不再丟掉錄音：缺金鑰、語音編輯失敗、貼上失敗時，那段錄音會留在歷史記錄，可以重送；錄音存檔失敗時，HUD 顯示原因，可以再存一次或放棄。轉文字途中按取消，則直接刪掉那段錄音

## [0.19.1] - 2026-12-02

### Improved

- 第一次設定 Groq 金鑰更好上手：首次啟動引導的金鑰步驟，現在列出三個小步驟（用 Google 登入 Groq、按 Create API Key、複製 gsk_ 開頭那串），附「到 Groq 申請金鑰」按鈕和官網圖文教學（jackle.pro/tools/sayIt-groq）；設定頁的 Groq 欄也加了教學連結
- 測試連線遇到 Groq 回 429（請求受限）時，引導不再卡住：金鑰會先存起來、標示「已儲存，尚未驗證」並可以繼續，因為 429 只代表當下請求受限，不代表金鑰無效；金鑰無效（401）時改成提醒確認貼的是 gsk_ 開頭的完整一串

### Fixed

- Gemini 做 AI 整理不再送 temperature：Gemini 3.6 起這個參數會被忽略，官方表示未來世代會直接回 400；Gemini 3.8 不支援 MINIMAL 思考等級，改送 LOW（目前清單還沒有 3.8，預先處理）

## [0.19.0] - 2026-12-01

### Added

- Mac 版會把 AI 整理設定帶到 iPhone：為即將推出的 iOS 語音鍵盤準備。AI 整理的服務、模型、整理指示、Whisper 提示與語言，以及詞庫有變動時，2 秒後寫進 iCloud 鑰匙圈（端對端加密，開發者看不到），同一 Apple 帳號的 iPhone 會自動讀到；內容沒變就不寫。iCloud 鑰匙圈單筆約 64 KB，所以設定上限 65,000 bytes（實測同步過的大小），整理指示太長時 iPhone 維持上一次成功的設定並在設定頁提示；詞庫超過 48 KB 時保留最新加入的詞。發布失敗會在設定頁顯示原因，下次變更時重試。只在 macOS 運作，Windows 不受影響

## [0.18.1] - 2026-11-30

> 0.18.0 因 Windows 版編譯失敗未公開，內容全數併入本版。

### Fixed

- Windows 版無法編譯：轉錄指令在 macOS 才需要的參數用了平台條件，但 Tauri 的指令巨集不認參數上的平台條件，Windows 仍多傳一個引數。改為各平台都接收、非 macOS 不使用

### Added

- Mac 版換了新的系統身分（`tw.jackle.sayit`）：新版第一次開啟時，自動從舊資料夾複製設定、詞庫、歷史記錄與錄音；是複製不是移動，舊資料夾原封不動。換身分後 macOS 會把它當成新 App，所以要重新開啟麥克風與輔助使用權限，主視窗會跳出說明帶你開。Windows 不受影響
- Mac 版的 API 金鑰改存 iCloud 鑰匙圈：相同 Apple 帳號的 Mac 會同步更換與刪除，Windows 維持本機儲存。升級時自動把目前的金鑰搬過去；與鑰匙圈衝突時採用鑰匙圈的值，不保留舊金鑰明文。退回使用明文設定的舊版後，需重新填入金鑰

### Improved

- 詞庫提示把名額留給真正需要的詞：Whisper 只讀得到約 50 個詞，現在 AI 學到的詞如果在最近 300 筆原始辨識裡已經正確出現 ≥ 3 次，就排到後面，名額讓給還常被聽錯的詞。以實際詞庫離線比對，需要提示的詞被送出的比例從 31.3% 升到 36.6%；讓出名額的詞若又被聽錯，改正一次就會回到前面

## [0.17.0] - 2026-11-28

### Added

- 首次啟動引導：全新安裝時，主視窗會帶你走完四步——開啟輔助使用權限（允許後自動偵測）、設定並測試 Groq 金鑰、確認觸發鍵、在輸入框說出第一句話。原本的「功能介紹」頁移除；偏好設定裡可以重新顯示引導。從舊版升級的使用者不會看到
- 指令面板：按 ⌘K（Windows 為 Ctrl+K）打開，可以搜尋記錄、複製上一句、把詞加進詞庫、切換精簡／積極整理，或直接跳到某個設定分類
- 詞庫收件匣：你改正 SayIt 貼上的錯字後，學到的詞會直接生效、列進 AI 推薦；同時記下「聽成 X → 改成 Y」的配對，放進詞庫頁的收件匣，等你按「套用」或「不要」。詞只是提示 AI「可能是這個詞」，配對是「遇到 X 一律改成 Y」的強制改寫，所以只有配對需要你確認

### Improved

- 詞庫送給語音辨識和 AI 整理的詞改成挑過的：辨識只送手動詞和真的被你改正過的詞，常被直接辨識對的詞先拿掉；AI 整理只送和這句話發音或拼法相近的詞（最多 20 個），已確認的配對優先。用五語言 256 句測試集實測，辨識專有名詞命中 174 → 182（繁中 23 → 29、簡中 19 → 27；英文 42 → 38、日文 37 → 35），誤改 2 → 1
- 精簡／積極兩種整理指示改版：說錯又改口時只留最後的說法，逐字稿會用標籤包起來，避免把你說的內容當成指令。同一份測試集上，整理誤改題數精簡 12 → 5、積極 9 → 3，改口句的字元錯誤率 65% → 24%、45% → 23%，專有名詞命中持平（213 → 210、210 → 208）；用真人 15 句錄音盲測，新版 5 勝、舊版 0 勝。自訂指示不受影響
- 改字學習可以用在 Chrome 網頁輸入框和 ChatGPT 桌面版：這兩種 App 預設不開放輔助使用介面，SayIt 讀不到文字就學不到。現在讀不到時會主動喚醒它們。限制：Chrome 或 ChatGPT 剛打開後的第一次改字學不到，從第二次開始就正常。讀回來的文字如果和剛貼上的內容不相關（例如你已經換到別的輸入框），就不分析、也不送 AI
- 觸發鍵設定的按鈕從「錄製」改為「更換按鍵」，避免被誤會成錄音

## [0.16.0] - 2026-11-27

### Added

- 記錄頁：合併原本的「儀表板」和「歷史」。上方一列統計（今天幾句幾字、本週字數、免費額度剩餘、累計省下的時間），下方左邊是記錄清單、右邊是細節窗格。可以直接搜尋，用 ↑↓ 選一句、按 Enter 複製；捲到底自動載入下一頁。辨識失敗的記錄會標出來，可以播放錄音、重試；有原文的失敗記錄也能複製原文、重新整理。用 9,751 筆真實資料量過，首次載入 46ms、捲到底補一頁 66ms
- 設定模式：偏好設定不再是一個長頁面，改成在主視窗裡切換的設定模式，分成一般、快捷鍵、轉錄與整理、麥克風、進階、關於六類。按 ⌘,（Windows 為 Ctrl+,）或 macOS 選單的「Settings…」直接進入，按 Esc 或「返回」回到原本的頁面
- 選單列（Windows 為系統匣）可以直接複製最近 5 句：點一下就把完整文字放進剪貼簿，太長的句子在選單上會截斷，但複製的是全文；失敗的記錄不會列出

### Improved

- 錄音浮窗說得更清楚：轉錄中、整理中（顯示目前的整理模式）、已貼上幾個字。切換整理模式的提示移到瀏海下方第二行，有瀏海的 MacBook 上也看得到完整句子；英文介面的「學到新詞」標題縮短成「Learned」，避免被瀏海擋住
- 辨識失敗時，只有在失敗記錄確實存進資料庫之後，才會提示「到記錄頁重試」；存檔失敗時不再給一個找不到的入口
- 新的配色與側欄；儲存、刪除、複製等成功訊息改成右下角淡出的通知，約 2.5 秒後自動消失

### Fixed

- 字典「新增詞」輸入框用注音選字時，按 Enter 會直接加入還沒選完的字：macOS 的 WebKit 在選字結束後會補送一次 Enter，原本沒有擋。現在選字的 Enter 不會被當成新增（v0.15.0 已修好編輯框的同一問題）
- 切換介面語言後，部分下拉選單（觸發鍵、轉錄語言、麥克風「系統預設」、佈景主題）的選項仍顯示舊語言

## [0.15.0] - 2026-11-26

### Added

- 字典可以搜尋、也能直接修改詞（#81）：字典以前一次列出全部的詞、沒有篩選，AI 學錯一個詞得在一百多個詞裡慢慢找；想改錯字只能刪掉重新新增，權重和新增時間都會歸零。現在頁首有搜尋框，「AI 推薦」和「手動新增」兩張表同時篩選；每列多了鉛筆鈕可以直接改，Enter 確認、Esc 取消，用注音或倉頡選字時按的 Enter 不會被當成存檔。改過的詞會轉成手動詞，送給 AI 時優先使用，權重與新增時間保留。限制：系統不記得舊的寫法，AI 之後聽到同樣的錯字，仍可能把它學回字典

### Fixed

- Windows 錄音框被其他視窗蓋住，或電腦休眠喚醒後就不再出現、要重開 SayIt 才回來（#88、#70）：錄音框「永遠在最上層」原本只在啟動時設一次，被其他程式蓋過就不會補回。現在每次錄音框出現（包括學到新詞的提示）都會重新拉到最上層，而且不搶走你正在打字的視窗焦點。兩位回報者已用測試版確認
- 字典裡加了人名或專有名詞，AI 整理還是沒照字典的寫法改（#84）：v0.14.2 已讓手動加的詞優先送出，但整理指示從沒告訴模型那份詞清單是做什麼用的。現在清單前多了一句用途說明，請模型把發音或拼法相近的詞改成字典寫法。用四家預設模型實測 1,200 次，同一組人名的修正次數明顯增加（例如 GPT-6 Luna 積極模式從 6/18 提高到 15/18）；字典仍只是提示，罕見拼法不保證每次都改對。說明句只用繁體中文實測過，其他四種介面語言是照語意翻譯的
- macOS 開了「隱藏 Dock 圖示」後，從應用程式資料夾、Spotlight 或 Launchpad 打開 SayIt，Dock 圖示又會回來（#82）：v0.14.2 修了開關主視窗的路徑，但沒處理「再打開一次正在執行的 App」，系統會把它轉回一般前景程式。現在會先維持隱藏，再把主視窗叫到前面並取得焦點。限制：打開瞬間圖示可能閃一下（不到 0.1 秒）

## [0.14.3] - 2026-11-13

### Fixed

- 使用 Anthropic（Claude）時，金鑰明明正確，測試連線卻顯示「API key 無效或已過期」，AI 整理與字典分析也一律失敗、退回原文：SayIt 的連線元件會在每個請求附上 `Origin` 標頭，Anthropic 因此把它當成瀏覽器請求，沒有附上 `anthropic-dangerous-direct-browser-access` 就回 401；而 401 在 SayIt 裡被顯示成金鑰無效。現在 Anthropic 請求會附上這個標頭。金鑰仍只存在你自己的電腦上，沒有額外風險

## [0.14.2] - 2026-11-13

### Fixed

- Windows 用 Hold 搭配 Alt／Shift 觸發時，Line、WeChat、PowerShell 會先多打一個 `C`、反引號或 `^C`，選了字也進不了編輯模式（#79、#80）：舊做法在錄音開始時替你按 Ctrl+C 讀選取，但你的手指還壓著 Alt，目標程式收到的是 Alt+Ctrl+C。改用 Windows 的 UI Automation 直接讀選取的文字，Windows 上不再模擬任何複製按鍵。限制：不支援 UI Automation 的程式（例如 Sublime Text）在 Windows 上不會進編輯模式；PowerShell 用 Toggle Alt 時，反白會被 PowerShell 自己清掉
- Windows 單獨用 Alt 當觸發鍵，貼上時會打開視窗的選單列、文字沒貼進去（#70）：單獨按放 Alt 會讓 Windows 把選單列設為待命，接著送出的 Ctrl+V 被當成選單快捷鍵。改成在 Alt 放開前送一個未指派的遮罩鍵（同 AutoHotkey 的做法）
- 辨識語言設為「自動」時，AI 整理會把內容翻成介面語言，被長度防呆擋下、重試也永遠失敗（#83）：改成保持你說話的語言、不翻譯；繁中／簡中介面只在說中文時統一字形
- 說中文時 AI 整理偶爾被判定「差異過大」而退回原文（#83）：守衛比對前沒有統一繁簡，模型回簡體時重疊率直接掉到門檻以下。改成比對前兩邊都轉繁體，整理結果也套用原文的繁體轉換
- 字典手動加的詞常常沒被修正（#84）：只有排序前 50 的詞會送進模型，手動新增的詞起始權重低、排不進去。改成手動加的詞優先送出，Whisper 提示也把優先詞放在最後（模型最看重的位置）
- macOS 開啟「隱藏 Dock 圖示」後，叫出主視窗再關掉，Dock 圖示又會回來（#82）：改用應用程式啟用策略來隱藏，開關主視窗不再影響
- 文字整理模型清單更新：Groq 預設的 Qwen3.6 已被 Groq 下架，換成官方替代的 Qwen3.8 27B；OpenAI 新增 GPT-6 Luna（預設，價格約 GPT-5.6 Luna 的一半），GPT-5.4 Nano（2027-04 下架）移除；Anthropic 新增 Claude Haiku 5.5（預設，約 Haiku 4.5 十分之一的價格），Haiku 4.5 保留；Gemini 改為 3.5 Flash-Lite（預設）與 3.6 Flash，原本的 3.5 Flash 已被 Google 自動轉到 3.6 Flash。選了已下架模型的人會自動換到同一家的替代模型

### Improved

- 內建根憑證清單移除 eMudhra 私鑰外洩事件涉及的三張 emSign 根憑證（webpki-roots 1.0.11）

## [0.14.1] - 2026-09-12

### Fixed

- Windows 錄製自訂觸發鍵時，若 SayIt 設定視窗還在前景，按什麼都錄不到、10 秒後逾時，要先點到別的視窗再按才行（#78、#70）：回報者的一鍵診斷紀錄顯示全域鍵盤 hook 在自家視窗有焦點時完全收不到事件。錄製期間改由設定頁自己的鍵盤事件補上（只在 Windows 啟用），規則與原本一致：先放開的修飾鍵不算、錄製前按住的不算、兩顆修飾鍵一起按放可錄成組合鍵；視窗失焦或遇到輸入法／AltGr 這類判不出鍵碼的按鍵，就交回原本的 hook 處理。錄製中的按鍵不會打進頁面欄位

## [0.14.0] - 2026-09-12

### Fixed

- Windows 自訂觸發鍵錄製（#30）：根因是錄製時判斷「哪些修飾鍵按著」靠 `GetKeyState`，在鍵盤 hook 執行緒上讀到的是上一個事件之前的狀態——按下讀到「沒按」、放開讀到「還按著」——所以 Ctrl＋C 只錄到 C、單獨一顆右 Ctrl／右 Alt 永遠逾時。改成兩平台各自從鍵盤事件維護「目前按著的實體修飾鍵」集合（鍵碼、左右分開），錄製與觸發都只看事件本身，`GetKeyState` 整個拿掉；macOS 以系統修飾旗標校正、失同步時家族全放開即自癒。回報者附的一鍵診斷紀錄是這次的證據
- 錄製組合鍵時，先放開的修飾鍵不會再被算進去（例：Ctrl↓ Alt↓ Ctrl↑ K↓ 錄成 Alt＋K）；錄製前就按住的鍵不算；錄製中畫面提示「請先放開所有按鍵」

### Added

- 純修飾鍵組合可以當觸發鍵（#30）：例如 Windows 的右 Alt＋右 Ctrl、macOS 的右 Option＋右 Control，錄製時同時按下兩顆再放開即可；左右鍵分開認、按下順序不拘、兩顆按齊開始、放開任一顆結束，Hold／Toggle／雙擊切換模式都適用；Fn 也可以和其他修飾鍵組合

### Changed

- 每次更新後首次開啟 Dashboard 的「更新摘要」彈窗換成 v0.14.0 內容（五語系，兩條）
- **降版注意**：純修飾鍵組合是新的設定型態，舊版不認得；若要退回 v0.13.x，請先在設定頁切回預設觸發鍵再降版
- ElevenLabs 轉錄服務順延至 v0.15

## [0.13.1] - 2026-09-11

### Fixed

- Windows 自訂觸發鍵錄製：前端改成先掛好事件監聽再叫 Rust 進入錄製模式，修掉一個會漏接「已錄到」事件的空窗；註冊期間取消不會再偷偷啟動錄製（#30）

### Added

- 自訂觸發鍵錄製失敗（逾時、無法開始、被拒）後，快捷鍵卡片出現「回報到 GitHub」與「複製診斷資訊」：一鍵整理版本、平台、觸發鍵設定與錄製期間的程式記錄，開已填好的 issue 頁或複製貼給開發者。內容只含錄製期間的按鍵代碼、設定與程式階段記錄，不含任何轉錄內容；不需要先開「除錯記錄」（#30）
- Windows 錄製路徑加診斷日誌（hook 收到的鍵只在錄製中記、鎖競爭只記階段），供上述回報使用

### Changed

- 每次更新後首次開啟 Dashboard 的「更新摘要」彈窗換成 v0.13.1 內容（五語系，一條）
- 開發規則：移除「UI 實作前先出 design.pen 設計稿」，改為小改動直接做、截圖驗收；大改版走拍板 demo

## [0.13.0] - 2026-09-11

### Added

- 轉錄語言新增「廣東話」（#74）：語音辨識送 `yue`（Groq whisper-large-v3 實測接受、粵語用字更準），內建「精簡」「積極」整理模式加粵語版，保留粵語用字與句式、不再改寫成書面語；簡→繁轉換對粵語同樣套用。自訂 prompt 內容不動；`whisper-large-v3-turbo` 對粵語會偏普通話，建議用預設模型
- 模型清單標示免費專案可用性（#71）：OpenAI 兩款與 Claude Haiku 4.5 標「需付費」、Gemini 3.5 Flash 標「免費額度少」，模型說明各多一句提示，避免免費專案選到就 429

### Changed

- 設定頁收成「語音轉錄」「文字整理」兩張功能卡：Groq API Key 與轉錄語言跟著語音轉錄走，LLM 服務／金鑰／模型收進文字整理；頁首獨立金鑰卡拿掉、應用程式設定不再有轉錄語言列（拍板 demo：`docs/demos/elevenlabs-settings/settings-redesign.html` 設計 A）
- 每次更新後首次開啟 Dashboard 的「更新摘要」彈窗換成 v0.13.0 內容（五語系，三條）

## [0.12.1] - 2026-09-11

### Fixed

- Windows 觸發鍵設為左 Ctrl（Hold 或 Toggle）時，v0.12.0 每次錄音都立刻停止、顯示「未偵測到語音」：v0.12.0 在錄音開始時模擬 Ctrl+C 做選取探測，模擬的 Ctrl↓／Ctrl↑ 被鍵盤 hook 當成觸發鍵動作。現在 SayIt 自己送出的按鍵一律帶記號，hook 直接放行；改鍵工具注入的按鍵不受影響（計畫：`docs/plan-windows-injected-key-guard.md`）

### Added

- 「啟動時隱藏主視窗」設定：手動或開機啟動後只保留選單列（系統列）圖示，從圖示選單或再開一次 SayIt 即可叫出（#76）。新功能隨 patch 版出是例外：已合入 main 且與修復不可分

### Changed

- 每次更新後首次開啟 Dashboard 的「更新摘要」彈窗換成 v0.12.1 內容（五語系，兩條）

## [0.12.0] - 2026-09-10

### Added

- 主題設定：淺色／深色／跟隨系統（預設跟隨系統），HUD 與 Dashboard 一致套用、跨視窗同步；Windows 由 Rust 讀登錄檔並輪詢廣播系統主題變化（#61，@lettucebo）
- 歷史紀錄每筆可「重新辨識」（用保存的錄音重送轉錄）或「重新整理」（用原文重跑 AI 整理）；重試鎖存於 store、編輯模式紀錄不允許重試以免清掉編輯結果；LLM 空回應時保留既有結果（#60，@lettucebo；#42、#75）
- 可選的除錯檔案日誌，預設關閉：設定頁「除錯記錄（進階）」開關，記錄檔寫入 app_log_dir()/sayit.log、可一鍵開啟資料夾；記錄檔含轉錄文字與 AI 整理結果，關閉開關即清除記錄檔（#58，@lettucebo）
- 字典單檔匯出／匯入：匯出帶版本的 JSON，匯入以詞條（不分大小寫）合併；也接受 .txt（一行一詞）與 .csv（取第一欄）方便從 Typeless 等工具遷移；權重上限 1000、單次上限 5000 筆（#41，@ASTROHSU；#40、#5）

### Fixed

- Windows 自動貼上回歸（#70、#72）：還原 v0.10.0 的選取探測時序，錄音開始時即做剪貼簿探測，避免觸發鍵放開後才送 Ctrl+C 導致瀏覽器貼上失焦。已知代價：Windows 上無選取時會複製整行的編輯器（#73）誤判率回到 v0.10.0 水準
- Sentry 不再收集 console breadcrumb，避免逐字稿內容進入錯誤回報

### Changed

- 每次更新後首次開啟 Dashboard 的「更新摘要」彈窗換成 v0.12.0 內容（五語系）
- IPC 契約表補 `get_os_theme` 指令與 `theme:os-changed` 事件

## [0.11.0] - 2026-07-12

### Added

- 「隱藏 Dock 圖示」設定（macOS）（#56）：啟用後 App 只留選單列圖示；切換即時生效（內建 `setDockVisibility` + capability），啟動時由 Rust 端讀取設定套用，全程 non-fatal
- Azure 之外四家供應商模型清單全面遷移（#68）：因應 Groq 2026-07-17 起下架舊模型與 claude-3-5-haiku retired，換上八個最新經濟型模型（Groq 預設 qwen3.6-27b、Gemini 預設 3.5-flash、OpenAI 預設 gpt-5.6-luna、Anthropic haiku-4-5）；`DECOMMISSIONED_MODEL_MAP` 鏈式解析讓舊設定自動遷移、不需重新設定
- 語意守衛 `hallucinationDetector`（#43）：偵測 AI 整理輸出與逐字稿語意脫鉤時自動改貼原始逐字稿，不再憑空輸出
- 轉譯結果簡→繁確定性轉換 `simplifiedToTraditional`（#39）
- 語音轉文字自動重試（#10）：429 尊重 `Retry-After`（上限 10 秒）、5xx／連線失敗走 1s/2s backoff、最多 3 次嘗試；timeout 與 4xx 不重試；連線測試不受影響
- 儀表板顯示付費 LLM 供應商今日用量（#62，@lettucebo）；用量趨勢圖零值補齊 + 稀疏資料座標軸修正（#59，@lettucebo）
- Windows UIA text-field reader + fail-closed guard，智慧字典基礎建設（#64，@lettucebo）
- 每次更新後首次開啟 Dashboard 彈出「更新摘要」，列出本版重點（沿用升級提示機制、五語系）

### Fixed

- 編輯模式選取偵測全面重寫（#24、#25、#36）：以 macOS Accessibility 被動查詢（`read_selection_state` 三態）取代「錄音開始就模擬 Cmd+C」，根治無選取誤觸發編輯模式與按住觸發鍵冒出「c」字的問題；AX 不可用的 App（如 Heptabase）自動退到「停止錄音後 250ms 剪貼簿後備」；錄音世代編號防跨錄音狀態污染
- 轉譯錯誤全被標成「操作失敗」的問題（#37、#38）：錯誤分類改能處理字串型錯誤並比對真實訊息，429／5xx／網路問題現在分級顯示
- OpenAI GPT-5.x 整理必定失敗的問題：停送 `temperature`、改送 `reasoning_effort: "none"`（5.6 世代已移除 `minimal`）；Gemini 3.x 以 `thinkingConfig.thinkingLevel: "MINIMAL"` 壓制思考輸出
- DB 遷移在 connection pool 下的競態（#65，@lettucebo）：connection-pool-safe migrations + `DATABASE_READY` handshake
- 轉譯 HTTP client 改用 rustls（#63，@lettucebo）：解決部分環境 TLS 連線問題
- Windows 端既有 clippy lint 錯誤清理（#57，@lettucebo）

### Improved

- API 用量 fallback 單價更新為 gemini-3.5-flash 天花板；Gemini 免費額度顯示改為「已使用 N 次」純用量（不再顯示誤導的剩餘進度條）

### Added

- 設定中的「測試連線」按鈕：可即時驗證當前 LLM Provider / Whisper 模型的 API key 與連線是否正常，失敗時顯示具體原因（API key 無效 / 額度不足 / 服務端問題 / 網路問題），讓使用者能自助 debug 設定問題（#34）
- 設定可選擇「自動貼上後還原原本剪貼簿內容」：之前 SayIt 把轉錄文字寫進剪貼簿後就留在那裡，使用者原本複製的東西被覆蓋。新增「將轉錄文字複製到剪貼簿」toggle（設定 → 一般），預設 ON 保留現行行為（避免回歸），關閉時 SayIt 會在貼上後 200ms 還原使用者原本的剪貼簿（純文字場景；圖片/檔案因 arboard 無法無損 snapshot 而保持不動）（#35）

### Fixed

- Gemini 2.5 系列做 AI 整理時長轉錄文字被截斷的問題（#23、#34）：根因是 Gemini 把 thinking tokens 計入 `maxOutputTokens` 配額，原本對所有 provider 統一給 2048 token 預算被 thinking 吃掉一部分後不夠用。改為 per-provider 預設：Gemini / OpenAI 16384、Anthropic / Groq 8192（後者模型上限 8192，給 16384 會被 API reject）
- 使用 OpenAI 或 Anthropic 整理時被 Content Security Policy 阻擋的問題：`connect-src` 加入 `api.openai.com` 與 `api.anthropic.com`
- 轉錄失敗 catch path 沒寫入 `rmsEnergyLevel` 的問題：補上 assignment，避免幻覺偵測 fallback 邏輯收到 undefined

### Improved

- LlmProviderId switch 加上 exhaustiveness assertion：未來新增 provider 時編譯期會抓到漏處理的 case
- 錯誤傳遞鏈保留 `cause`：debug 時能看到完整堆疊
- CI 升級：push/PR 觸發 ESLint + cargo clippy + cargo test，避免 lint/test 倒退被 merge

## [0.9.5] - 2026-05-01

### Fixed

- 同時啟動多個 SayIt 實例造成熱鍵觸發後重複錄音、重複貼上的問題（Windows 受影響，macOS 因 Launch Services 預設單例較少觸發）：導入 `tauri-plugin-single-instance`，第二個實例啟動時立即退出，並把現有實例的 Dashboard 視窗叫到前景

## [0.9.4] - 2026-04-07

### Fixed

- 自訂字典在某些 Windows 環境下新增詞彙時報「table vocabulary has no column named source」的問題（#27）：在 DB 初始化的關鍵表驗證階段新增冪等的 vocabulary column 自我修復邏輯，無論 schema_version 為何都會檢查並補上缺失的 weight/source 欄位

## [0.9.3] - 2026-03-28

### Fixed

- 簡易模式 Fn 快捷鍵在 Globe 鍵 MacBook 上一觸發就馬上送出的問題：FlagsChanged handler 從 toggle-based 改為 flag-based 偵測，只回應 keycode 63 事件

## [0.9.2] - 2026-03-28

### Added

- Google Gemini LLM Provider：支援 Gemini 2.5 Flash 和 Flash-Lite（有免費額度），新增 API Key 管理、request/response 格式轉換
- Gemini SAFETY block 偵測：`finishReason` 非 STOP 時拋出有意義的錯誤，不再靜默 fallback
- Gemini 單元測試：buildFetchParams + parseProviderResponse + helpers（6 個測試）
- Tauri HTTP scope + CSP 加入 `generativelanguage.googleapis.com`
- 升級通知合併 LLM provider 項目，新增 Gemini 說明
- OpenAI 標示「推薦」（5 語系）

### Changed

- Provider 排序：Groq → Gemini → OpenAI → Anthropic（免費的在前面）
- Provider RadioGroup 從 3 欄改 2 欄（4 個 provider 排 2×2）
- 5 語系 provider description 加入 Gemini 有免費額度

## [0.9.1] - 2026-03-28

### Fixed

- HUD notch 寬度加寬（350→420px），避免錄音中模式標籤被 MacBook camera 區域遮擋
- mode-switch notch 寬度加寬（200→350px），確保切換模式標籤完整顯示
- mode-switch 消失時新增 collapsing 縮小動畫（原為直接淡出）
- Tauri HUD 視窗與 Rust 定位常數同步更新（400→470px）

## [0.9.0] - 2026-03-28

### Added

- 編輯選取文字功能：選取文字後觸發 SayIt，語音變成 AI 指令（翻譯、改寫、摘要等），處理結果直接取代原文
- Rust `read_selected_text` command：macOS AXSelectedText 讀取選取文字，共用 `FocusedElementContext` AX 走訪結構
- 功能介紹頁面：側邊欄新增「功能介紹」（Lightbulb icon），展示 8 個操作功能卡片
- Edit mode prompt 模板：五語系編輯模式專用 prompt（`EDIT_MODE_PROMPTS`）
- `EnhanceOptions.maxTokens`：edit mode 使用 4096（既有增強為 2048）
- DB migration v7→v8：`is_edit_mode`、`edit_source_text` 欄位
- HUD 琥珀色「編輯」badge + `HudStatus: "editing"` 狀態
- 升級通知新增 item9（編輯選取文字）並依亮點重新排序

### Improved

- Rust `text_field_reader.rs` 重構：提取 `FocusedElementContext` struct 消除 ~50 行重複 AX 走訪邏輯
- `isEditMode` 改為 computed（從 `editSourceText` 推導），消除冗餘 state
- `read_selected_text` 非阻塞偵測（`.then()`），不延遲開始音效
- HUD badge CSS 提取 `.hud-badge` 共用 base class
- `useHistoryStore` SQL SELECT 欄位提取 `TRANSCRIPTION_SELECT_COLUMNS` 常數
- 功能介紹文案改為生活化口吻（五語系）

## [0.8.9] - 2026-03-19

### Fixed

- 修正 macOS 上選擇特定麥克風後停止錄音，麥克風指示燈（橘色圓點）不消失的安全問題：cpal 0.15.3 CoreAudio backend 對非預設裝置建立 disconnect listener 造成 Arc 循環引用，AudioUnit 永不釋放。修正方式為優先使用 default_input_device() 避免循環引用，並在停止時顯式呼叫 stream.pause() 作為兜底防禦

## [0.8.8] - 2026-03-18

### Added

- 麥克風選擇功能：設定中可指定錄音使用的輸入裝置（Rust `list_audio_input_devices` + `start_recording` 接受 `device_name`）
- Enhancement anomaly 偵測：LLM 輸出異常時自動重試（最多 3 次），仍異常則 fallback 到原始文字

### Improved

- Layer 2b peak energy escape hatch：peak >= 0.03 時跳過 RMS+NSP 檢查，減少小聲說話「未偵測到語音」誤報
- Enhancer temperature 從 0.3 降至 0.1，輸出更穩定
- Active prompt 規則：合併重複表達時保留語氣（問句仍是問句），新增禁止將問句改寫為肯定句

### Fixed

- `getMicrophoneErrorMessage` 支援 Rust AudioRecorderError 字串匹配（No input device / Failed to build audio stream / Failed to get input config）

## [0.8.7](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.7) - 2026-03-17

### Changed

- AI 整理預設模型切換為 Kimi K2（既有使用者首次更新自動遷移，可在設定中改回）
- 重寫積極模式 prompt（五語言）：修正 AI 整理會回答逐字稿中的問題而非整理文字

### Improved

- 簡化幻覺偵測系統：移除幻覺字典和自動學習機制，改為純物理信號二層偵測（語速異常 + 無人聲），不再誤判正常語句
- 移除 RMS 單獨判斷，所有 RMS 偵測需搭配 Whisper NSP 聯合確認，避免小聲說話被誤判

### Removed

- 移除幻覺字典功能（DB table、Store、管理頁面、Sidebar 導航、自動學習、HUD 通知）

## [0.8.6](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.6) - 2026-03-16

### Fixed

- 修正歷史紀錄播放錄音在正式版（production build）無聲的問題：macOS 上 convertFileSrc 產生的 asset:// URL 被 CSP 阻擋，改用 Rust IPC 讀取位元組 + Blob URL 播放，dev/production 行為一致
- 修正快速連點不同紀錄時播放與 UI 狀態不同步的 race condition
- 播放失敗時新增 Sentry 錯誤回報（原本靜默吞錯）
- 修正 read_recording_file command 的安全性：改為接受 id 參數，Rust 端組合路徑，避免任意檔案讀取風險

## [0.8.5](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.5) - 2026-03-16

### Fixed

- 徹底修正版本升級後資料庫初始化失敗（database is locked / no such table）：HUD 視窗不再呼叫 Database.load()，改用 connectToDatabase() 等待 Dashboard 建好連線池後複用，從架構層面消除連線池覆蓋的競態條件
- 自動恢復先前版本損壞導致遺失的 api_usage 表
- 升級提示彈窗新增資料庫修復說明

## [0.8.4](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.4) - 2026-03-16

### Fixed

- 修正版本升級後「no such table: api_usage」錯誤：HUD 視窗的 Database.load() 覆蓋 Dashboard 的連線池，導致 migration 中的 DROP TABLE 失去 transaction 保護
- 防止連線池覆蓋：第二個視窗改用 Database.get() 複用既有連線池
- 自動恢復遺失的 api_usage 表：migration 結束後驗證關鍵表是否存在，不存在則重建

## [0.8.3](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.3) - 2026-03-16

### Fixed

- 修正版本升級後首次啟動出現「database is locked (code: 5)」錯誤：HUD 與 Dashboard 雙視窗同時初始化資料庫導致競態條件，加入 Promise lock 序列化初始化 + PRAGMA busy_timeout 防護

## [0.8.2](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.2) - 2026-03-16

### Fixed

- 修正舊版升級（v0.6.0 以前、v0.7.x）資料庫初始化失敗：ALTER TABLE ADD COLUMN 在 transaction 內對後續語句不可見，導致 "no such column: weight" 或 "no such column: status" 錯誤
- 修正儀表板「平均每次字數」偏高：改用原始辨識字數計算，不再受 AI 整理後文字膨脹影響
- 修正儀表板「節省時間」高估：公式改為（打字時間 − 口述時間），而非僅計算打字時間

## [0.8.1](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.1) - 2026-03-16

### Fixed

- 修正資料庫升級（v2→v3、v3→v4）可能因重複欄位名而失敗，導致歷史記錄無法顯示的問題
- 修正語音辨識幻覺偵測誤判：Whisper noSpeechProbability 聚合策略從 MAX 改為 MIN，避免有說話卻被判定為「未偵測到語音」
- 修正升級後更新摘要未顯示：改為版本號比對機制，所有升級的使用者都能看到更新內容
- 修正自動更新通知彈在隱藏視窗：下載完成後自動顯示 Dashboard 視窗
- 修正自動更新只在啟動時檢查一次：恢復定時檢查機制（每 15 分鐘）

## [0.8.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.8.0) - 2026-03-16

### AI 整理模式切換

新增三種 AI 整理模式，可在設定頁快速切換：

- **精簡模式**：修錯字、去贅詞、補標點，保持原句結構
- **積極模式**（類似 Typeless）：理解語意後重新排版，以段落和列點呈現
- **自訂模式**：使用自訂 Prompt

舊版使用者升級後，自訂 Prompt 會自動保留；使用預設值的使用者將自動遷移至精簡模式。

### Added

- 錄音檔自動儲存，歷史記錄可播放與重新轉錄
- Whisper 幻覺偵測與自動學習，減少無聲時的錯誤文字
- 按 ESC 可隨時取消錄音、轉錄或 AI 整理
- 音效回饋：錄音開始、結束及錯誤時播放提示音（可在設定中開關）
- 歷史記錄展開後原始文字旁新增複製按鈕
- 升級提示 Dialog：舊版使用者首次開啟時顯示更新摘要

### Changed

- HUD 狀態顯示優化與輔助使用權限引導改善
- 幻覺偵測升級為 RMS 能量 + 4 層偵測機制，移除內建詞庫

## [0.7.3](https://github.com/chenjackle45/SayIt/releases/tag/v0.7.3) - 2026-03-13

### Fixed

- 修復英文語句含重複冠詞（the、and 等）被誤判為「未偵測到語音」的問題
- 移除 Whisper 幻聽攔截機制，非空轉錄結果一律貼上，讓使用者自行判斷模型輸出品質

## [0.7.2](https://github.com/chenjackle45/SayIt/releases/tag/v0.7.2) - 2026-03-11

### Added

- 字典分析模型獨立設定：文字整理與字典分析可分別選用最適合的 AI 模型
- 新增 Kimi K2 Instruct 模型選項（文字整理 + 字典分析皆可選）
- 模型下拉選單新增特色標籤（平衡 · 預設 / 穩定可靠 · 成本高 / 最快 · 最便宜 / 最聰明 · 較慢）

### Fixed

- 修復模型下拉選單選中後 Badge 文字與模型名稱黏在一起的問題

## [0.7.1](https://github.com/chenjackle45/SayIt/releases/tag/v0.7.1) - 2026-03-10

### Fixed

- 移除已下架的 Llama 4 Maverick 17B 模型選項（Groq 已停用），已選用的使用者自動遷移至 Qwen3 32B

## [0.7.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.7.0) - 2026-03-10

### 智慧字典學習

SayIt 現在會自動從你的修正中學習。每次語音輸入貼上後，如果你修改了文字，系統會偵測修正內容並透過 AI 分析，將專有名詞和術語自動加入字典。字典越豐富，語音辨識就越準確——你用得越多，它就越懂你。

- 貼上後自動偵測修正，AI 篩選出值得學習的詞彙
- 字典權重系統：常用詞優先送入辨識提示，越常被修正的詞權重越高
- 字典頁面改版：AI 推薦與手動新增分區顯示，附權重標示
- HUD 即時通知新學習的詞彙
- 設定中可開關（macOS 預設開啟）

## [0.6.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.6.0) - 2026-03-09

### Added

- 轉錄語言獨立設定：UI 語言與 Whisper 語言可分開選擇，支援「自動偵測」模式
- Sentry 錯誤監控全覆蓋：29 個 captureError 呼叫點 + 全域錯誤處理器（雙視窗）

### Changed

- macOS 貼上機制改為 CGEvent Cmd+V 模擬，修復 LINE 等無標準 Edit 選單的 App 貼上失敗問題

### Fixed

- 修復自動更新後 App 無法重新啟動的問題（_exit(0) 截殺 Tauri restart 邏輯）

## [0.5.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.5.0) - 2026-03-08

### Added

- 錄音開始／結束音效回饋，讓使用者明確感知錄音狀態

## [0.4.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.4.0) - 2026-03-08

### Added

- 多語言（i18n）支援：vue-i18n 基礎建設、所有 Vue 元件與 views 國際化、Stores/Lib/Rust 轉錄層整合

### Fixed

- 強化 Whisper 靜音幻覺偵測，減少無聲片段產生錯誤轉錄

## [0.3.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.3.0) - 2026-03-08

### Added

- 跨平台自動貼上功能（macOS AX API + Windows SendInput）
- 音訊錄製與轉錄遷移至 Rust 原生管線，提升效能與穩定性
- 優雅關機與持久化鍵盤監控機制

### Fixed

- 修正 Sentry sourcemap upload 指令與 release publish 設定

## [0.2.5](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.5) - 2026-03-06

### Added

- Sentry release 自動化整合

### Fixed

- 修復語音 fallback 機制與設定同步更新問題

## [0.2.4](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.4) - 2026-03-06

### Changed

- 優化預設 prompt 防護性，切換預設模型為 Qwen3 32B

## [0.2.3](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.3) - 2026-03-06

### Fixed

- Dashboard 額度文字修正與短文字門檻預設停用
- 停用 Dashboard 右鍵選單並移除重複的更新檢查

## [0.2.2](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.2) - 2026-03-06

### Fixed

- 重構自動更新流程，修復檢查更新無回應問題

## [0.2.1](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.1) - 2026-03-06

### Added

- 設定頁新增「關於 SayIt」區塊與社群連結

### Fixed

- 修正 stable-name asset 上傳路徑以支援 cross-compilation
- 新增 workflow_dispatch 觸發器並分離 tag 推送

## [0.2.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.2.0) - 2026-03-06

### Added

- 自動更新 UI 與定時檢查機制（啟動 5 秒後首次檢查，每 4 小時定期檢查）
- CI/CD stable-name asset 上傳至 GitHub Release

### Fixed

- 授予輔助使用權限後自動偵測並啟用快捷鍵

## [0.1.0](https://github.com/chenjackle45/SayIt/releases/tag/v0.1.0) - 2026-03-05

### Added

- 語音轉文字核心功能（Groq Whisper API）
- HUD + Dashboard 雙視窗架構
- 全域快捷鍵系統（OS 原生 API，支援自訂錄製）
- API Key 安全儲存（tauri-plugin-store）
- 轉錄歷史記錄與搜尋（SQLite）
- AI 文字強化（Groq LLM）
- API 用量追蹤與每日免費額度
- 多螢幕 HUD 追蹤定位
- 可調整文字強化門檻
- macOS Accessibility 權限導引
- CI/CD pipeline 與 Apple Code Signing
- 錄音自動靜音系統喇叭
