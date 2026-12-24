#!/usr/bin/env bash
# eslint.sh — PostToolUse hook
# 在 .ts/.vue 檔案編輯後自動執行 eslint --fix
#
# Exit codes:
#   0 = lint 通過或非目標檔案（靜默）
#   2 = lint 錯誤（訊息寫到 stderr，Claude 看得到並自行修正；檔案已經改完，不會被撤銷）

set -uo pipefail

INPUT=$(cat)
FILE_PATH=$(echo "$INPUT" | jq -r '.tool_input.file_path // empty')

# 無 file_path → 靜默通過
if [[ -z "$FILE_PATH" ]]; then
  exit 0
fi

# 僅對 .ts / .vue 檔案觸發
case "$FILE_PATH" in
  *.ts|*.vue) ;;
  *) exit 0 ;;
esac

# 跳過 shadcn-vue 生成元件
case "$FILE_PATH" in
  */components/ui/*) exit 0 ;;
esac

# 確認檔案存在
if [[ ! -f "$FILE_PATH" ]]; then
  exit 0
fi

# 不屬於這個 repo 的檔（別的專案、暫存檔）不檢查：eslint 從被改的檔往上找設定檔，找不到會當成錯誤
ROOT=$(git -C "$(dirname "$FILE_PATH")" rev-parse --show-toplevel 2>/dev/null) || exit 0
if [[ "$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)" != "$(git rev-parse --path-format=absolute --git-common-dir 2>/dev/null)" ]]; then
  exit 0
fi

# 執行 eslint --fix
# 不接 || true：接了之後 $? 拿到的是 true 的 0，失敗永遠不會回報
OUTPUT=$(npx eslint --fix "$FILE_PATH" 2>&1)
EXIT_CODE=$?

if [[ $EXIT_CODE -ne 0 ]]; then
  {
    echo "⚠️ eslint 發現問題："
    echo "$OUTPUT" | head -20
  } >&2
  exit 2
fi

exit 0
