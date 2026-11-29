# SayIt iOS（方案 A：鍵盤內 WebKit 收音）

更新：2026-11-30。正式版進度：`docs/plan-ios-release.md`；試作規格與實機紀錄：`docs/plan-ios-keyboard-trial.md`。

## 目前能做什麼
- 鍵盤按「🎙 錄音」→ 說話 → 按「停止」→ 音訊包成 WAV 送 Groq `whisper-large-v3` → 鍵盤顯示文字 → 按「插入」打進當下游標，每筆結果只能插一次。
- **只有按「停止」才上傳**。取消、收起鍵盤、切 App、心跳逾時、30 秒上限都直接丟掉錄音、不送出；已送出的請求無法撤回。
- 首次錄音前，鍵盤內顯示「同意傳送 Groq 並錄音／取消」；主 App 可撤回同意。
- 主 App 正式 ID 為 `tw.jackle.sayit`（只支援 iPhone），鍵盤為 `tw.jackle.sayit.keyboard`（保留 iPhone／iPad）。
- Groq 金鑰可在主 App 手動輸入，存在共用群組 `$(AppIdentifierPrefix)tw.jackle.sayit.shared`；service `tw.jackle.sayit.apikey`、account `groq`、`Synchronizable=true`、`UseDataProtectionKeychain=true`、`AfterFirstUnlock`，與 Mac 共用 iCloud 鑰匙圈契約。讀取分有值／確定沒有／OSStatus 失敗；不把失敗當未設定。
- 傳送同意、哨兵與「上次確認完整取用已開」時間使用同群組的 `tw.jackle.sayit.local` service（不同步、`WhenUnlockedThisDeviceOnly`）；確認時間只在完整取用開啟時更新，寫入失敗不影響本機按鍵。主 App 的「寫入哨兵」用來先驗共用群組讀得到。
- 沒開完整取用時不載入 WebView；固定字元、空白、刪除、換行、地球鍵照常可用（App Review 4.4.1）。
- 本 App 不在手機上保存音訊；Groq 的資料留存依其政策（可靠性／濫用調查可能留存，ZDR 需另申請）。

## 建置
需要 Xcode 與 XcodeGen 2.46.0 以上。從 repo 根目錄：

```sh
(cd ios && xcodegen generate)
# 模擬器（不簽章）
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -sdk iphonesimulator CODE_SIGNING_ALLOWED=NO build
# 實機（Team G9J8D2T6DV，自動簽章）
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'id=<裝置 UDID>' -allowProvisioningUpdates build
xcrun devicectl device install app --device <裝置 UDID> <DerivedData>/Build/Products/Release-iphoneos/SayIt.app
```

測試：
- JS 收音邏輯：`node ios/Tests/web-audio-capture.test.cjs`
- 共用 Swift（Ledger、WAV、multipart、錄音狀態、鑰匙圈純契約）：模擬器跑 `xcodebuild test`；無法連模擬器時可在 macOS 用 `swiftc -emit-library` 將 `ios/Shared/*.swift` 與 `ios/Tests/*Tests.swift` 編成 XCTest bundle，再用 `xcrun xctest` 執行。鑰匙圈測試只組查詢／轉換結果與注入假寫入，不接觸真實鑰匙圈。

## 實機驗收（Release、不接 Xcode）
1. 加入鍵盤：第一次從「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」；之後主 App「前往設定加入鍵盤」可直達開關完整取用。
2. 主 App 允許麥克風 → 按「寫入哨兵」→ 鍵盤狀態列應顯示「哨兵：一致」（完整取用關閉時記下 OSStatus）→ 通過才儲存真金鑰。
3. 首次錄音：按取消不啟動；按同意才開始；主 App 撤回後再錄會重新詢問。
4. 備忘錄、訊息、Safari 各連續 5 次「說話 → 停止 → 插入」：文字正確、不重複、插入連按只插一次。
5. 非手動停止不送出：錄音中收起鍵盤／切 App／取消／等 30 秒 → 不出現結果。
6. 錄 A 後立刻再錄 B：A 的晚到結果不能顯示或插入。
7. 沒金鑰、離線、金鑰錯誤（401）各一次：顯示具體原因、不插字。
8. 30 秒錄音連續 3 次：鍵盤不被系統關掉。

## 已驗證（實機 iPhone 14 Pro／iOS 27.2）
- 鍵盤收音（RMS > 0、累計樣本增加）、停止鍵／收起鍵盤／切 App 停止、30 秒上限：Debug 與 Release 皆通過。
- Groq 接線、Keychain 共用、同意流程：**尚未實機驗證**。
