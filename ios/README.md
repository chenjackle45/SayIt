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

## 2a 實驗版本（不進正式版）
所有實驗程式以 `#if SAYIT_EXPERIMENT` 隔離；`project.yml` 不預設開啟。從 repo 根目錄建置（兩個 DerivedData 分開，避免裝錯版本）：

```sh
(cd ios && xcodegen generate)
# 正式版：原介面與原流程
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO \
  -derivedDataPath /private/tmp/sayit-ios-2a/release-build build
# 實驗版：App／鍵盤／測試都繼承此旗標
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO \
  SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) SAYIT_EXPERIMENT' \
  -derivedDataPath /private/tmp/sayit-ios-2a/experiment-build build
```

本機受限環境若在未改動的主 App 出現 `SwiftUIMacros.StateMacro`／`swift-plugin-server produced malformed response`，兩條建置命令可另外帶 `OTHER_SWIFT_FLAGS='$(inherited) -Xfrontend -disable-sandbox'`，只調整該次 Swift compiler 子程序的啟動方式、不改專案預設；仍在外層執行環境限制內。標準命令的失敗與此補驗成功要分開記，不能報成標準命令已通過。

上面是不簽章的編譯檢查，不能直接裝機。裝機沿用前節實機指令，拿掉 `CODE_SIGNING_ALLOWED=NO`、指定實機 UDID、保留實驗旗標；安裝該次建置的 `Release-iphoneos/SayIt.app`。不用新增 entitlement 或改 ID。鍵盤出現「實驗」鍵才是實驗版。

「實驗」開啟可捲動的純文字面板；「關閉」回原鍵盤跑錄音／插入。「讀取」重讀金鑰三態、上下文長度、選取與文件 ID；金鑰只顯示字元長度與最多前四碼加遮罩，四碼以下全遮。字元數採 Swift `String.count`，`nil` 與空字串分開。

回呼分段：先「歸零」，關閉面板按原鍵盤按鍵，再開面板截④；宿主測試先「歸零」→「觀察宿主點游標」→直接在宿主點游標→「讀取」截④。面板按鈕不切回鍵盤段，原鍵盤按鍵會切回。這是**手動觀察條件，不是系統提供的來源證明**；宿主不一定回報通知。

「開設定」每按一次只試一種：第一次 `extensionContext.open`，返回鍵盤後先按「目視：有跳轉／未跳轉」並截⑤，再按同一顆鍵試 responder chain 的公開 `openURL`。後者已棄用，刻意保留為負向對照；不把 API 回傳當成目視跳轉。若鍵盤被系統重建，紀錄會清空、順序回第一種，請在結果表註記，不能把兩次第一種算成兩種。所有紀錄僅在此次鍵盤記憶體，不落盤。

⑥保留 WebKit 既有失敗原文；⑦最後一筆為網路目前狀態，其餘為每次回呼時間；⑧按「讀取」看當下尺寸與安全區；⑨關閉面板按原「換行」再開，讀 return 原始值與上下文的即時／下一個 main loop 差異（長度差及相等性，不顯示正文）。是否送出／搜尋另由使用者目視，下一個 main loop 也不保證宿主已更新。完整四個 App 操作與空白結果表見 `docs/plan-ios-release.md` 末尾。

無模擬器時的 macOS XCTest（不接觸真實鑰匙圈）：

```sh
IOS_XCTEST_ROOT="$(mktemp -d /private/tmp/sayit-ios-xctest.XXXXXX)"
IOS_XCTEST_PLATFORM="$(xcrun --sdk macosx --show-sdk-platform-path)/Developer"
mkdir -p "$IOS_XCTEST_ROOT/SharedTests.xctest/Contents/MacOS"
cat > "$IOS_XCTEST_ROOT/SharedTests.xctest/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict><key>CFBundleIdentifier</key><string>tw.jackle.sayit.tests.fixture</string><key>CFBundleExecutable</key><string>SharedTests</string><key>CFBundlePackageType</key><string>BNDL</string></dict></plist>
PLIST
xcrun --sdk macosx swiftc -emit-library -module-name SayItSharedTests \
  -D SAYIT_EXPERIMENT -module-cache-path "$IOS_XCTEST_ROOT/module-cache" \
  -I "$IOS_XCTEST_PLATFORM/usr/lib" -L "$IOS_XCTEST_PLATFORM/usr/lib" \
  -F "$IOS_XCTEST_PLATFORM/Library/Frameworks" \
  -Xlinker -rpath -Xlinker "$IOS_XCTEST_PLATFORM/Library/Frameworks" \
  -Xlinker -rpath -Xlinker "$IOS_XCTEST_PLATFORM/usr/lib" \
  ios/Shared/*.swift ios/Tests/*Tests.swift \
  -o "$IOS_XCTEST_ROOT/SharedTests.xctest/Contents/MacOS/SharedTests"
xcrun xctest "$IOS_XCTEST_ROOT/SharedTests.xctest"
node --test ios/Tests/web-audio-capture.test.cjs
```

移除 `-D SAYIT_EXPERIMENT` 再執行同一段，可驗正式版既有 Swift 測試；macOS 測試只驗純值邏輯，不能取代鍵盤／WebKit／Network 的實機觀察。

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
