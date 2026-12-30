#!/bin/bash
# 在 iOS 模擬器跑 SayIt scheme 的測試，會一併編譯主 App 與鍵盤。
# 用法：在 repo 根目錄執行 bash scripts/test-ios-simulator.sh（需要 Xcode、iOS 17 以上模擬器、XcodeGen 2.46.0 以上、已安裝的 node_modules）
set -euo pipefail

# 已知失敗、先略過的測試，格式「類別/方法｜原因」。只能逐條列；修好一條就拿掉一條。
SKIPPED=(
  "RecordingUploadTests/testRecordingFilesUseUnlessOpenProtection｜只能在實機驗：模擬器讀不到檔案的加密保護屬性"
)

(cd ios && xcodegen generate)
# 執行機的機型與系統版本會換，從這個專案能用的裡面挑最新 iOS 的第一支 iPhone。iOS 17 的下限由 ios/project.yml 的 deploymentTarget 決定，太舊的不會列出來
# xcodebuild 偶爾正常結束、清單裡卻一台模擬器都沒有，所以查不到時再問，最多問三次
for attempt in 1 2 3; do
  LIST="$(xcodebuild -showdestinations -project ios/SayIt.xcodeproj -scheme SayIt)"
  DEVICE="$(sed -n '/Ineligible/,$d; s/.*platform:iOS Simulator,.* id:\([0-9A-F-]*\), OS:\([0-9.]*\), name:\(iPhone.*[^ ]\) *}.*/\2 \1 \3/p' <<< "$LIST" |
    sort -s -V -r -k1,1 | sed -n 1p)"
  [ -z "$DEVICE" ] || break
  echo "第 $attempt 次查不到 iPhone 模擬器，xcodebuild 列出的模擬器："
  grep 'platform:iOS Simulator' <<< "$LIST" || echo "（一台都沒有）"
done
[ -n "$DEVICE" ] || { echo "找不到 iOS 17 以上的 iPhone 模擬器，請先執行 xcodebuild -downloadPlatform iOS"; exit 1; }
echo "模擬器：iOS $DEVICE"
target=(-project ios/SayIt.xcodeproj -scheme SayIt -destination "id=$(cut -d' ' -f2 <<< "$DEVICE")")

xcodebuild build-for-testing "${target[@]}" CODE_SIGNING_ALLOWED=NO

# xcodebuild 遇到不存在的名稱不會報錯，所以拿編譯後實際有的測試核對，免得測試改名或停用後清單變成空話
# 模擬器連線出錯時，xcodebuild 也會回成功，清單卻少了測試。原始碼還有那一條、清單沒有，就重列一次
ROOT="$(mktemp -d "${TMPDIR:-/tmp}/sayit-ios-tests.XXXXXX")"
trap 'rm -rf "$ROOT"' EXIT
for attempt in 1 2; do
  # 輸出檔不能先存在，所以每次換檔名
  TESTS="$ROOT/tests-$attempt.txt"
  xcodebuild test-without-building "${target[@]}" -enumerate-tests -test-enumeration-style flat \
    -test-enumeration-format text -test-enumeration-output-path "$TESTS"
  missing=""
  skipArgs=()
  for entry in "${SKIPPED[@]}"; do
    test="${entry%%｜*}"
    name="SayItTests/$test"
    skipArgs+=("-skip-testing:$name")
    if grep -qF "	$name()" "$TESTS"; then continue; fi
    # 測試類別都放在同名的檔案裡
    grep -q "^[^/]*func ${test#*/}(" "ios/Tests/${test%%/*}.swift" ||
      { echo "略過清單裡的 $name 對不到現有測試，請更新 scripts/test-ios-simulator.sh"; exit 1; }
    missing="$name"
  done
  [ -n "$missing" ] || break
  echo "第 $attempt 次列測試，清單裡沒有 ${missing}。列到 SayItTests $(grep -c 'SayItTests/' "$TESTS" || true) 條、SayItUITests $(grep -c 'SayItUITests/' "$TESTS" || true) 條"
done
[ -z "$missing" ] || { echo "模擬器沒列出測試：原始碼裡有 ${missing}，兩次都沒列到。先看上面有沒有模擬器連線錯誤；沒有的話，看這條是不是被編譯條件停用"; exit 1; }

status=0
xcodebuild test-without-building "${target[@]}" "${skipArgs[@]}" || status=$?
printf '⚠️ 未測：%s\n' "${SKIPPED[@]}"
exit $status
