# Windows 麥克風權限實機驗證

狀態：**未驗證**。macOS 的 cargo check 不會編譯 cfg(windows) 區塊；須先由 Windows CI 編譯，再由社群測試者在已安裝版測試。

1. 記錄 Windows 版本、SayIt 版本、安裝來源、測試時間與 PID。保持同一 SayIt 程序，固定錄音裝置。
2. 開啟「設定 → 隱私權與安全性 → 麥克風」，依下表四種組合測試。若整體關閉導致桌面開關無法操作，先在整體開啟時設定桌面開關，再關整體，記錄系統實際可操作情況。
3. 每種組合讀取 HKCU 兩個 REG_SZ Value，記錄原值／缺值／型別：
   - `Software\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\microphone`
   - 同路徑下的 `NonPackaged`
4. 開主視窗一般設定，記錄查詢狀態、項目數；只有任一 Value 精確為 `Deny` 才應顯示 denied，其他應 unknown。unknown 不計入警示，不能稱已授權。
5. 從權限卡按麥克風設定，確認進入 `ms-settings:privacy-microphone`。
6. 每組用快捷鍵錄固定句、停止；另測無聲錄音。記錄是否錄到聲音、HUD 原錯誤與顯示文案。denied 的卡片與 HUD 必須同為「Windows 麥克風權限可能被關閉」；unknown 沿用原錄音錯誤。

| 整體開關 | 桌面 App | 根 Value | NonPackaged Value | 查詢狀態 | 錄音結果／HUD |
|---|---|---|---|---|---|
| 開 | 開 | 待測 | 待測 | 待測 | 待測 |
| 開 | 關 | 待測 | 待測 | 待測 | 待測 |
| 關 | 開 | 待測 | 待測 | 待測 | 待測 |
| 關 | 關 | 待測 | 待測 | 待測 | 待測 |

測完恢復測試前的系統設定。登錄值觀察只讀，不手改正式使用者的登錄資料。
