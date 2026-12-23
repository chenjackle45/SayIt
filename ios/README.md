# SayIt iOS（方案 A：鍵盤內 WebKit 收音）

更新：2026-12-03。正式版進度：`docs/plan-ios-release.md`；試作規格與實機紀錄：`docs/plan-ios-keyboard-trial.md`。

## 目前能做什麼
- 鍵盤按「🎙 錄音」→ 說話 → 按「停止」→ 音訊包成 WAV 送 Groq（採 Mac 快照的 Whisper 模型／提示／語言；無快照用 `whisper-large-v3`）→ 整理文字（服務與模型以 iPhone 本機選擇優先，其次採用 Mac 快照，兩者皆無時預設用 Groq `qwen/qwen3.8-27b`） → 沿原有自動／待插入判定，每筆結果只能插一次。
- 按「停止」或確實錄滿 **10 分鐘**時上傳，錄滿提示「已錄滿 10 分鐘，已自動送出」；9:30 起顯示倒數。收起鍵盤、切 App、心跳／啟動逾時、收音或寫檔失敗只保存，不自動上傳；明確取消／放棄才丟棄。已送出的請求無法撤回。
- 首次錄音前先詢問 Groq 音訊傳送同意，再獨立詢問所選服務的文字整理同意；可選「只轉文字、不整理」。每家服務各記一筆（Mac 切走再切回不重問，只有第一次用到的服務才問），主 App 可分別撤回或改同意；撤回整理同意會清除所有服務。整理送出前重讀同意、金鑰與錄音資格；無快照時也會在取得同意後整理。缺少整理金鑰、拒絕、未達門檻、錯誤與逾時會用原文並在頂列顯示原因 4 秒。
- 選一段字再按麥克風，說的話就是修改指令（例：翻成英文），結果直接換掉選取的字，可按「復原」。只送出選取的字和指令，前後的字不送。舊的整理同意不包含選取的字，第一次修改時每家服務補問一次；撤回整理同意時一併清除。只改讀得完整的選取：iOS 對太長的選取只給頭尾、中間用兩個空格接起來，這時不錄音、不動原文，提示一次只選一段。寫完會把游標退一格再移回來，讀回核對過才給復原、刪錄音；看不出有沒有寫完就保留錄音。網頁自己用程式選的字，鍵盤讀不到，會當成一般聽寫。
- 主 App 正式 ID 為 `tw.jackle.sayit`（只支援 iPhone），鍵盤為 `tw.jackle.sayit.keyboard`（保留 iPhone／iPad）。
- Groq 金鑰可在主 App 手動輸入，存在共用群組 `$(AppIdentifierPrefix)tw.jackle.sayit.shared`；service `tw.jackle.sayit.apikey`、account `groq`、`Synchronizable=true`、`UseDataProtectionKeychain=true`、`AfterFirstUnlock`，與 Mac 共用 iCloud 鑰匙圈契約。讀取分有值／確定沒有／OSStatus 失敗；不把失敗當未設定。
- 傳送同意、哨兵與「上次確認完整取用已開」時間使用同群組的 `tw.jackle.sayit.local` service（不同步、`WhenUnlockedThisDeviceOnly`）；確認時間只在完整取用開啟時更新，寫入失敗不影響本機按鍵。正式主 App 不再提供「寫入哨兵」。
- 沒開完整取用時不載入 WebView；固定字元、空白、刪除、換行、地球鍵照常可用（App Review 4.4.1）。
- 主 App 首次引導後提供頂部「記錄｜詞庫」與五組設定。鍵盤在結果交回時將逐筆 JSON 原子寫入 App Group `group.tw.jackle.sayit/records/`；保存與清理在背景執行，不等待插字。預設保存開啟、保留永遠，可選 30 天／7 天／不保留及刪除；App 啟動、回前景、改期限與鍵盤寫前清理，沒使用時不保證準時刪除。資料夾建立時標記排除備份，不代表裝置限定保證。
- 未完成的錄音以 16 kHz、單聲道 Int16 PCM 即時追加保存在 App Group `recordings/<id>.pcm`，不在記憶體累積整段音訊。重開只按檔長恢復待重送（無狀態檔）；有待重送時麥克風停用。所有失敗、撤回同意、缺金鑰、401 與撤完整取用都保留原檔；HTTP 成功但文字仍待插入也保留，只有文字已插入或明確放棄才刪除。送出時分塊產生 WAV＋multipart 暫存檔，用前景 `uploadTask(with:fromFile:)`，請求與資源皆 120 秒、不自動重試；只自動清理超過一天的 multipart 暫存檔，PCM 永不自動刪。Groq 的資料留存依其政策（可靠性／濫用調查可能留存，ZDR 需另申請）。

## 建置
需要 Node.js 24、已安裝 repo 依賴（含 lockfile 的 `opencc-js`）、Xcode 與 XcodeGen 2.46.0 以上。從 repo 根目錄：

```sh
# 從本機 node_modules 匯出字表，不下載或安裝套件；xcodegen 與每次 build 也會執行
node scripts/prepare-ios-opencc.mjs
(cd ios && xcodegen generate)
# 模擬器（不簽章）
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -sdk iphonesimulator CODE_SIGNING_ALLOWED=NO build
# 實機（Team G9J8D2T6DV，自動簽章）
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -configuration Release \
  -destination 'id=<裝置 UDID>' -allowProvisioningUpdates build
xcrun devicectl device install app --device <裝置 UDID> <DerivedData>/Build/Products/Release-iphoneos/SayIt.app
```

OpenCC 依已安裝版本的 `configs.s2tw` 匯出 `cn2tw.bin`（緊湊 trie）與 MIT／第三方字表授權至 `ios/Generated/OpenCC/`（不進 Git），只有鍵盤 target 包入字表。純 Swift 依序正規化相容字、切詞、各詞段簡轉繁與台灣字形轉換；正式程式從 `Bundle.main` 延後載入並重用，整理流程在背景執行轉換。主 App 不包字表；Shared 測試直接從 repo 路徑讀。

`ios/Tests/Fixtures/opencc-golden.json` 的 240 筆預期值由 Mac 正式 converter 產生並存檔；建置不更新。只有刻意更新基準時才執行 `node --experimental-strip-types scripts/generate-ios-opencc-fixtures.mjs`，並審查 fixture 差異。macOS XCTest 用 `#filePath` 定位 repo 中的 fixture 與已生成資源，先執行匯出腳本即可。

測試：
- 真正 `Bundle.main` 路徑：`node ios/Tools/check-opencc-bundle.mjs`。在暫存目錄編譯純 Foundation/Swift `.app`，用獨立 ID 直接執行 binary（不經 LaunchServices、不碰鑰匙圈／API）；驗三例與 Mac golden 相同，並驗真正整理入口的背景轉換、延後載入與重用、非繁中不載入、門檻／拒絕退路先轉原文。另編譯預設 URL=nil 與移除背景 Task 變體，兩者必須被檢查攔下。
- JS 收音邏輯：`node ios/Tests/web-audio-capture.test.cjs`
- 共用 Swift（Ledger、WAV、multipart、錄音狀態、鑰匙圈純契約）：在 macOS 用 `swiftc -emit-library` 將 `ios/Shared/*.swift` 與 `ios/Tests/*Tests.swift` 編成 XCTest bundle，再用 `xcrun xctest` 執行。鑰匙圈測試只組查詢／轉換結果與注入假寫入，不接觸真實鑰匙圈。字表測試依 repo 路徑讀取（只有鍵盤 target 包字表），實機讀不到。
- 鍵盤畫面與正式版的 Swift 測試（不含實驗版和只能在 macOS 跑的）：`bash scripts/test-ios-simulator.sh`，在 iOS 模擬器執行，會一併編譯主 App 與鍵盤。需要先裝 iOS 17 以上的模擬器。已知失敗、先略過的測試逐條列在腳本開頭，修好一條就拿掉一條；檔案保護那條只能在實機驗，會一直留著。如果清單真的清空，要連同名稱核對和略過參數那段一起拿掉，否則 macOS 內建的 bash 會中止。改到 iPhone 的檔案時，GitHub 的 `iOS` 檢查會跑同一支。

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

無模擬器時的 macOS XCTest（不接觸真實鑰匙圈）。正式版直接跑 `bash scripts/test-ios-macos.sh`；要加實驗旗標或單跑一條時用下面這段：

```sh
node scripts/prepare-ios-opencc.mjs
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
# 可單跑記憶體測試，避免其他測試先載入字表影響量測
xcrun xctest -XCTest SayItSharedTests.TraditionalChineseConverterTests/testMemoryFootprint "$IOS_XCTEST_ROOT/SharedTests.xctest"
node --test ios/Tests/web-audio-capture.test.cjs
```

macOS 測試驗共用資料／請求契約、Swift 逐字向量與注入式非同步整理／插入交錯，不能取代鍵盤／WebKit／Network／iCloud 鑰匙圈的實機觀察。

## 實機驗收（Release、不接 Xcode）
1. 加入鍵盤：第一次從「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」；之後主 App「前往設定加入鍵盤」可直達開關完整取用。
2. 主 App 引導中允許麥克風、帶入／儲存金鑰，切到 SayIt 鍵盤更新完整取用的上次確認時間；完成一次實際語音插入。金鑰頁的 Groq 驗證只查模型清單，不送錄音或文字。
3. 首次錄音：按取消不啟動；按同意才開始；主 App 撤回後再錄會重新詢問。
4. 備忘錄、訊息、Safari 各連續 5 次「說話 → 停止 → 插入」：文字正確、不重複、插入連按只插一次。
5. 錄音中收起鍵盤／切 App → 回來看到原時長的待重送列，不自動 HTTP 或插字；按放棄才刪。撤回同意、缺金鑰、401、撤完整取用後再開仍可重送原檔。
6. A 待重送或待插入時，麥克風不可開始 B；放棄 A 後可開始 B，A 晚到結果不可顯示或插入。
7. 沒金鑰、離線、金鑰錯誤（401）各一次：顯示具體原因、不插字。
8. Release、不接 Xcode 各錄 1、5、10 分鐘；10 分鐘自動送出與提示、Groq 接受檔案且文字完整。App Group `recording-memory.log` 記錄 `os_proc_available_memory()`（開始、每 10 秒、組包前後、上傳開始）；另查裝置分析無 Jetsam。這些實機項目尚未驗收。

## 舊版已驗證（實機 iPhone 14 Pro／iOS 27.2；不代表本次 10 分鐘驗收）
- 鍵盤收音（RMS > 0、累計樣本增加）、停止鍵／收起鍵盤／切 App 停止、30 秒上限：Debug 與 Release 皆通過。
- Groq 接線、Keychain 共用、同意流程：**尚未實機驗證**。
