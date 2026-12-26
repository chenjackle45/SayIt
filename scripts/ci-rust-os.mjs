// GitHub 的 rust-check 要在哪些系統上跑。在 ci.yml 裡執行：node scripts/ci-rust-os.mjs <改動前的提交>
// Windows 每次都跑；Mac 只在改到 Rust 或會影響它的檔時跑，規則跟合併前檢查的 Rust 那一組共用。
import { execFileSync } from "node:child_process";
import { selectGroups } from "./pre-merge-check.mjs";

let needsMac = true;
try {
  // 關掉改名偵測：把檔案搬出 src-tauri 時，舊路徑也要算
  const files = execFileSync("git", ["diff", "--name-only", "--no-renames", "-z", process.argv[2], "HEAD"], { encoding: "utf8" }).split("\0").filter(Boolean);
  needsMac = selectGroups(files).has("Rust");
} catch (error) {
  // 新分支或改寫歷史時，GitHub 給的舊提交可能不存在：比不出來就照跑
  console.error(`比不出改了哪些檔，Mac 照跑：${error.message}`);
}
console.log(`os=${JSON.stringify(needsMac ? ["macos-latest", "windows-latest"] : ["windows-latest"])}`);
