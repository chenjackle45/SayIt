#!/bin/bash
# 在專用的 Android 模擬器跑端到端測試整套（androidTest），會先編出 App 與測試兩個安裝檔。
# 用法：在 repo 根目錄執行 bash scripts/test-android-emulator.sh
# 需要：Android SDK（ANDROID_HOME，沒設就用 ~/Library/Android/sdk）、名為 sayit-api36 的模擬器映像、已安裝的 node_modules、lsof
#
# 這些測試會存假金鑰、刪錄音、換輸入法，而測試版 App 的識別名稱跟正式版相同。
# 所以只准碰這支腳本自己開的那一台模擬器，接在電腦上的手機和別人開的模擬器都不能碰：
# - Gradle 只編安裝檔，不用 connected、install 開頭這類會自己找裝置的任務
# - 碰裝置的 adb 指令一律走下面的 adb 函式：固定帶自己的序號，而且每次送出前都確認那兩個埠還是自己開的行程在聽
# - 模擬器用唯讀模式開，測試留下的變動不寫回映像
# - 不用 adb emu：它連的是模擬器主控台，會卡住好幾分鐘
set -euo pipefail

AVD=sayit-api36
PORT=5584
SERIAL="emulator-${PORT}"
RUNNER=tw.jackle.sayit.test/androidx.test.runner.AndroidJUnitRunner
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="${ANDROID_HOME}/platform-tools/adb"
EMULATOR="${ANDROID_HOME}/emulator/emulator"
stop() { echo "❌ $1"; exit 1; }
listening() { lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | sort -u; }

[ -x "$ADB" ] && [ -x "$EMULATOR" ] || stop "找不到 Android SDK，請把 ANDROID_HOME 設成 SDK 的路徑"
# 先收進變數再比對：接成管線的話，grep 一比對到就結束，前一個指令會被當成失敗
avds="$("$EMULATOR" -list-avds)"
grep -qx "$AVD" <<< "$avds" ||
  stop "找不到模擬器映像 ${AVD}。建法見 android/README.md 的「模擬器上的端到端測試」"

# 同一時間只准一份在跑。建資料夾只有一個人會成功，先到的佔住這個埠
LOCK="/tmp/sayit-android-emulator-${PORT}.lock"
mkdir "$LOCK" 2>/dev/null ||
  stop "另一份 test-android-emulator.sh 正在用埠 ${PORT}。確定它已經結束、也沒有模擬器在跑，才刪掉 ${LOCK} 重跑"
WORK=""
EMULATOR_PID=""
LOGCAT_PID=""
RERUN_PASSED=""
cleanup() {
  local code=$?
  # 看輸出的人先走了也要收完：印不出訊息時不能停在半路，留下鎖和模擬器
  trap '' PIPE
  if [ -n "$LOGCAT_PID" ]; then kill "$LOGCAT_PID" 2>/dev/null || true; fi
  # 只停自己啟動的那個行程，不對序號下指令：身分對不上時，那個序號是別人的
  if [ -n "$EMULATOR_PID" ]; then
    kill "$EMULATOR_PID" 2>/dev/null || true
    for _ in $(seq 1 15); do kill -0 "$EMULATOR_PID" 2>/dev/null || break; sleep 1; done
    kill -9 "$EMULATOR_PID" 2>/dev/null || true
  fi
  # 沒通過、或重跑才過時留著模擬器的輸出與測試的原始輸出，查原因用。還沒有任何輸出就照樣刪掉
  if [ "$code" = 0 ] && [ -z "$RERUN_PASSED" ]; then
    rm -rf "$WORK"
  else
    rmdir "$WORK" 2>/dev/null || echo "模擬器的輸出與測試的原始輸出留在 ${WORK}" || true
    if [ -s "$WORK/logcat.txt" ]; then echo "模擬器紀錄（logcat）：${WORK}/logcat.txt" || true; fi
  fi
  rmdir "$LOCK"
}
trap cleanup EXIT
trap 'exit 130' INT TERM
WORK="$(mktemp -d "${TMPDIR:-/tmp}/sayit-android-emulator.XXXXXX")"

# 這個序號或這兩個埠已經有人在用：那一台不是這支腳本開的，不碰
devices="$("$ADB" devices)"
if grep -q "^${SERIAL}[[:space:]]" <<< "$devices" || [ -n "$(listening "$PORT")$(listening $((PORT + 1)))" ]; then
  stop "${SERIAL} 已經存在，不是這支腳本開的。等它關掉再跑"
fi

node scripts/prepare-android-opencc.mjs
(cd android && ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest)
APP_APK=android/app/build/outputs/apk/debug/app-debug.apk
TEST_APK=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

"$EMULATOR" -avd "$AVD" -port "$PORT" -read-only -no-window -no-audio -no-boot-anim -no-snapshot-save > "$WORK/emulator.log" 2>&1 &
EMULATOR_PID=$!
# 在聽這兩個埠的，必須就是剛啟動的那個行程。別人的模擬器搶先佔了埠、或自己這台中途退出換別台接手時，這裡會對不上
mine() { [ "$(listening "$PORT")" = "$EMULATOR_PID" ] && [ "$(listening $((PORT + 1)))" = "$EMULATOR_PID" ]; }
adb() {
  if ! mine; then echo "❌ 埠 ${PORT} 上的不是這支腳本開的那一台，不下指令" >&2; return 1; fi
  "$ADB" -s "$SERIAL" "$@"
}
booted=""
for _ in $(seq 1 120); do
  kill -0 "$EMULATOR_PID" 2>/dev/null || break
  if [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then booted=1; break; fi
  sleep 2
done
if [ -z "$booted" ]; then
  tail -5 "$WORK/emulator.log"
  stop "模擬器沒開起來，或埠 ${PORT} 上的不是這支腳本開的那一台"
fi
[ "$(adb shell getprop ro.boot.qemu.avd_name | tr -d '\r')" = "$AVD" ] || stop "${SERIAL} 回報的映像不是 ${AVD}"

for apk in "$APP_APK" "$TEST_APK"; do
  # 安裝失敗就停：不能接著跑裝置上留著的舊版測試
  installed="$(adb install -r -t "$apk" 2>&1)" || true
  echo "$installed"
  grep -qx Success <<< "$installed" || stop "安裝 ${apk} 失敗"
done

# 邊跑邊存：測試中途斷線時，等到失敗才去抓就抓不到了。映像裡有以前存下的舊紀錄，-T 1 只從最後一行接著錄
{ mine && exec "$ADB" -s "$SERIAL" logcat -v threadtime -T 1; } > "$WORK/logcat.txt" 2>&1 &
LOGCAT_PID=$!
# 等第一行寫出來才開跑，不然一開跑就斷線時什麼都沒留下
for _ in $(seq 1 100); do [ -s "$WORK/logcat.txt" ] && break; sleep 0.1; done
has_log=1
[ -s "$WORK/logcat.txt" ] || { has_log=0; echo "⚠️ 模擬器紀錄（logcat）10 秒內沒有開始，照樣跑測試，但沒過時不重跑"; }
RAW="$WORK/instrument.txt"
status=0
adb shell am instrument -w -r "$RUNNER" 2>&1 | tee "$RAW" || status=$?
result=0
node scripts/android-emulator-result.mjs "$RAW" "$status" || result=$?
if [ "$result" != 0 ] && [ "$has_log" = 1 ]; then
  # 剛好一條沒過、其他全對，才重跑那一條，而且只重跑一次。第一次的輸出不覆蓋；沒錄到第一次的模擬器紀錄就不重跑
  only="$(node scripts/android-emulator-result.mjs --rerunnable "$RAW" "$status")"
  if [ -n "$only" ]; then
    echo "只有一條沒過，重跑一次：${only}"
    adb shell am instrument -w -r -e class "$only" "$RUNNER" 2>&1 | tee "$WORK/instrument-rerun.txt" || status=$?
    if node scripts/android-emulator-result.mjs "$WORK/instrument-rerun.txt" "$status" "$only"; then
      result=0
      RERUN_PASSED="$only"
      echo "⚠️ 重跑才過：${only}"
      # 合併前檢查靠這個檔知道有重跑，寫進總結
      if [ -n "${SAYIT_RERUN_PASSED_FILE:-}" ]; then echo "$only" >> "$SAYIT_RERUN_PASSED_FILE"; fi
    fi
  fi
fi
echo "耗時 ${SECONDS} 秒（含編譯與開機）"
exit "$result"
