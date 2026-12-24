#!/usr/bin/env bash
# typecheck.sh — PostToolUse hook
# 在 .ts/.vue 檔案編輯後自動執行 vue-tsc 型別檢查
#
# Exit codes:
#   0 = 型別檢查通過（靜默）
#   2 = 型別錯誤（訊息寫到 stderr，Claude 看得到並自行修正；檔案已經改完，不會被撤銷）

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

# 排除測試檔案和型別定義檔（避免不必要的檢查）
case "$FILE_PATH" in
  *.test.ts|*.spec.ts|*.d.ts) exit 0 ;;
esac

# hook 是在開對話的那個資料夾執行的。在 worktree 裡改檔時，那裡是主資料夾，直接跑會查到主資料夾的程式，
# 所以先切到被改的檔所在的那一份。不屬於這個 repo 的檔（別的專案、暫存檔）不檢查
ROOT=$(git -C "$(dirname "$FILE_PATH")" rev-parse --show-toplevel 2>/dev/null) || exit 0
if [[ "$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir)" != "$(git rev-parse --path-format=absolute --git-common-dir 2>/dev/null)" ]]; then
  exit 0
fi
cd "$ROOT"

# 不用 npx：那一份還沒裝套件時，npx 會去網路抓另一個版本來跑
if [[ ! -x node_modules/.bin/vue-tsc ]]; then
  echo "⚠️ 型別檢查沒跑：$ROOT 還沒安裝套件，先在那裡執行 pnpm install" >&2
  exit 2
fi

# 執行 vue-tsc 型別檢查
# 不在這裡接 | head 與 || true：那樣拿到的結束碼永遠是 0，失敗不會回報。要截短等印的時候再截
OUTPUT=$(node_modules/.bin/vue-tsc --noEmit 2>&1)
EXIT_CODE=$?

if [[ $EXIT_CODE -ne 0 ]]; then
  {
    echo "❌ vue-tsc 型別檢查失敗："
    echo "$OUTPUT" | head -30
  } >&2
  exit 2
fi

# 型別檢查通過 → 靜默
exit 0
