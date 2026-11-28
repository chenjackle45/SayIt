# SayIt iOS 共用骨架

這是試作骨架，麥克風／金鑰／Groq 尚未接；不影響桌面版發版與 CI。
最低 iOS 17.0；包含 SwiftUI 主 App、UIKit 鍵盤 extension 與 XCTest。
沒有網路、App Group、Keychain 或麥克風權限；`RequestsOpenAccess` 為 `false`。

## 產生專案

需要 Xcode；重新產生專案需 XcodeGen 2.46.0 或以上。
`SayIt.xcodeproj` 一併納入版控，沒有 XcodeGen 也可以直接開啟。
在 repo 根目錄執行：

```sh
cd ios
xcodegen generate
```

## 模擬器建置與測試

以下指令從 repo 根目錄執行；不需設定 Development Team 或簽章。

```sh
xcodebuild -project ios/SayIt.xcodeproj -scheme SayIt -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build

xcrun simctl list devices available
# 將名稱替換成上面列出的可用 iPhone 模擬器。
xcodebuild test -project ios/SayIt.xcodeproj -scheme SayIt -sdk iphonesimulator \
  -destination 'platform=iOS Simulator,name=iPhone 17' CODE_SIGNING_ALLOWED=NO
```

如需將建置產物留在專案內，可加 `-derivedDataPath ios/build`。
沙箱若無法連上 CoreSimulatorService，需在可使用模擬器的本機終端重跑；
建置通過不代表模擬器測試或實機鍵盤驗收通過。

## 手機加入鍵盤

1. 在 Xcode 開啟 `ios/SayIt.xcodeproj`。實機安裝另需自行為兩個 target 設定有效簽章、
   Team 與可用的 Bundle ID，並開啟 iPhone Developer Mode；本骨架未設定 Team。
2. 安裝並開啟 SayIt，前往「設定 → 一般 → 鍵盤 → 鍵盤 → 新增鍵盤」，選擇 SayIt。
3. 回到主 App 的多行輸入框，使用地球鍵切換鍵盤。不需開啟「允許完整存取」。
4. 測試「測試」「SayIt」、空白、刪除、換行，以及地球鍵切換與長按選單。
   再到備忘錄、訊息、Safari 的一般文字欄位測試；關閉完整存取與離線時仍應可輸入。

專案預設 `CODE_SIGNING_ALLOWED=NO`；實機安裝時需自行覆寫為 `YES`。
此處尚未驗收三個 App 的實機操作。

## 共用插字狀態

`Shared/InsertionLedger.swift` 是無 I/O 的值型別，編入兩個產品及測試 target。
每次請求先由呼叫端產生新 UUID 並 `begin(id:)`，收到結果後呼叫 `receive(id:text:)`。
使用者按插入時 `consume(id:)` 只回傳一次文字；`cancel()`、新請求或消費後，
舊 ID 的晚到結果不會再可消費。呼叫端須在同一序列操作，且不得重用請求 ID。
目前固定文字按鈕直接呼叫 `textDocumentProxy`；ledger 尚未接入轉錄流程。
