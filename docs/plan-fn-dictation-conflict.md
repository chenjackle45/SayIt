# 計畫：Fn 觸發鍵與 macOS 內建聽寫衝突（輸出重複兩次）

狀態：已實作，待 PR 合併（2026-12-17）；計劃閘一輪（採納：只認確定編碼、未知不警告、可開鍵盤設定、回焦重查）、實作閘一輪（3 則 medium 已修）

## 要解決什麼

使用者以 Fn（按住）觸發 SayIt 時，輸入欄出現兩段幾乎相同的文字。實機證據（2026-12-17 13:42）：

| 來源 | 文字特徵 | 證據 |
|---|---|---|
| 第一段 | 「…用 Say it 的 FN 按鈕…。但你會發現，如果**我們**在…」大寫 FN、句號 | SayIt DB、ZeroType recordings 皆無此筆 → macOS 內建聽寫 |
| 第二段 | 「…用 Say it 的 Fn 按鈕…，但你會發現如果在…」 | SayIt `transcriptions` 74272eff 的 `processed_text`；ZeroType 擷取的剪貼簿同字 |

系統設定：`com.apple.HIToolbox AppleFnUsageType = 3`（按 🌐 鍵＝開始聽寫），`com.apple.symbolichotkeys` 164（聽寫快捷鍵）enabled、modifier 遮罩 `0x800000`（Fn）。SayIt 的 CGEventTap 為 `ListenOnly`，不吃事件，所以系統聽寫與 SayIt 同時啟動。

ZeroType（`RecordingHotkey = RightOption`、長錄音 `Ctrl+Shift+Space`）與 SayIt 的 Fn 不衝突；同一時段 ZeroType 只有使用者用右 Option 錄的另一段。

## 範圍

1. Rust `plugins/fn_dictation_conflict.rs`（macOS 實作；其他平台回「無衝突」、修正為 no-op）
   - `get_fn_dictation_conflict` → `{ fnStartsDictation, dictationShortcutUsesFn }`
     - 前者：`AppleFnUsageType == 3`
     - 後者：symbolichotkeys `164` enabled 且 `value.parameters[0]` 含 `0x800000`
     - 讀法：`defaults export <domain> -`（走 cfprefsd，不讀可能過期的 plist 檔）→ `plutil -convert json` → serde_json
   - `resolve_fn_dictation_conflict` → 只改有衝突的那項：`AppleFnUsageType` 寫 0（無動作）；164 保留原 `value`、`enabled` 改 false；再跑 `activateSettings -u` 讓設定即時生效；回傳修正後重讀的狀態
2. 前端 `useSettingsStore`：`fnDictationConflict` 狀態、`checkFnDictationConflict()`、`resolveFnDictationConflict()`
3. `SettingsView` 快捷鍵卡：macOS 且觸發鍵為 `fn` 且有衝突時顯示警告＋「一鍵修正」＋「開啟鍵盤設定」；進入快捷鍵頁與切換觸發鍵時重查
4. 五語系字串、IPC 契約表

## 不做

- 不把 tap 改成會吃事件的 filter：鍵盤卡死風險，且 Globe 鍵動作是否在 session tap 之前處理未證實
- 不自動改系統設定，一律使用者按鈕觸發
- 不偵測其他第三方 App 的熱鍵（ZeroType 已人工確認不衝突）

## 動工前要驗

- `activateSettings -u` 在 macOS 26.5 存在且回 0（已驗）
- 本機已手動套用同樣兩項修改並備份原設定；待使用者實測 Fn 只出一段
