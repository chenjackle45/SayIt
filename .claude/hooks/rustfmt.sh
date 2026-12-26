#!/usr/bin/env bash
# rustfmt.sh — PostToolUse hook
# 在 .rs 檔案編輯後自動執行 rustfmt 格式化
#
# Exit codes:
#   0 = 格式化成功或非 .rs 檔案（靜默）
#   2 = 格式化失敗（訊息寫到 stderr，Claude 看得到；檔案已經改完，不會被撤銷）

set -uo pipefail

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | jq -r '.tool_input.file_path // empty')

# 無 file_path → 靜默通過
if [[ -z "$FILE_PATH" ]]; then
  exit 0
fi

# 僅對 .rs 檔案觸發
case "$FILE_PATH" in
  *.rs) ;;
  *) exit 0 ;;
esac

# 確認檔案存在
if [[ ! -f "$FILE_PATH" ]]; then
  exit 0
fi

# 執行 rustfmt
# 不接 || true：接了之後 $? 拿到的是 true 的 0，失敗永遠不會回報
# 單獨叫 rustfmt 預設照 2015 版解析，會把 async fn 當成語法錯。版本要跟 src-tauri/Cargo.toml 的 edition 一致
OUTPUT=$(rustfmt --edition 2021 "$FILE_PATH" 2>&1)
EXIT_CODE=$?

if [[ $EXIT_CODE -ne 0 ]]; then
  {
    echo "❌ rustfmt 格式化失敗："
    echo "$OUTPUT"
  } >&2
  exit 2
fi

exit 0
