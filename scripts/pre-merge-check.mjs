// 合併前檢查：在 repo 根目錄執行 node scripts/pre-merge-check.mjs
// 比較基準是 HEAD 與 origin/main 的共同祖先；依改到的檔案決定跑哪幾組，對不到規則的檔案一律全跑。
import { execFileSync, spawnSync } from "node:child_process";
import { existsSync, mkdtempSync, readFileSync, rmSync, statSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { basename, join } from "node:path";

const WEB = "桌面前端";
const RUST = "Rust";
const ANDROID = "Android";
const IOS = "iPhone";
// 要開模擬器跑端到端整套，約 15 分鐘，所以不放進 ALL：只有規則明列的改動才跑
const ANDROID_EMULATOR = "Android 模擬器";
const ALL = [WEB, RUST, ANDROID, IOS];
const GROUPS = [...ALL, ANDROID_EMULATOR];

// 由上往下，第一條符合的生效。改 .github/workflows/android.yml、ios.yml 的 paths 或 ios/project.yml 的來源時，這裡要跟著改。
const RULES = [
  // iPhone 測試直接讀這份 demo 的色票
  [/^docs\/demos\/ios-keyboard\/v2\.html$/, [IOS]],
  // hook 是腳本，有一份前端測試會實際執行它們
  [/^\.claude\/hooks\//, [WEB]],
  [/^(docs|assets|_bmad-output|\.claude)\//, []],
  [/^[^/]+\.md$|^(LICENSE|design\.pen|\.gitignore)$/, []],

  // 三端共用的測試資料
  [/^tests\/fixtures\//, ALL],
  [/^ios\/Tests\/Fixtures\/opencc-golden\.json$/, [IOS, ANDROID]],
  // 字表由 node_modules 的 opencc-js 產生，套件或 Node 版本一變，兩支手機都要重跑
  [/^(package\.json|pnpm-lock\.yaml|pnpm-workspace\.yaml|\.nvmrc)$/, [WEB, ANDROID, IOS]],
  // 字表會打包進安裝檔，單元測試驗不到打包結果
  [/^scripts\/prepare-android-opencc\.mjs$/, [ANDROID, ANDROID_EMULATOR]],
  // 這兩支各有一份前端測試直接跑它
  [/^scripts\/(test-android-emulator\.sh|android-emulator-result\.mjs)$/, [WEB, ANDROID_EMULATOR]],
  [/^scripts\/(prepare-ios-opencc\.mjs|test-ios-macos\.sh)$/, [IOS]],
  // 有一份前端測試直接跑它
  [/^scripts\/test-ios-simulator\.sh$/, [WEB, IOS]],

  // Android 對齊桌面組出的請求，清單同 android.yml
  [/^src\/(lib\/(enhanceMessages|enhancer|vocabularySelection|vocabularyMatching|transcriptTextTransforms|llmProvider)|i18n\/prompts|stores\/(useVocabularyStore|useVoiceFlowStore))\.ts$/, [WEB, ANDROID]],
  [/^src-tauri\/src\/plugins\/transcription\//, [WEB, RUST, ANDROID]],

  // 這三份是上面規則的依據，前端測試會拿它們核對規則有沒有漏
  [/^\.github\/workflows\/android\.yml$/, [WEB, ANDROID]],
  [/^\.github\/workflows\/ios\.yml$/, [WEB, IOS]],
  [/^ios\/project\.yml$/, [WEB, IOS]],
  [/^android\/.*\.md$/, [ANDROID]],
  [/^android\//, [ANDROID, ANDROID_EMULATOR]],
  [/^ios\//, [IOS]],
  // 前端測試會讀 Rust 原始碼與 Tauri 設定
  [/^src-tauri\/|^\.github\/workflows\/ci\.yml$/, [WEB, RUST]],
  [/^scripts\/pre-merge-check\.mjs$/, GROUPS],
  [/^(src|tests|scripts)\//, [WEB]],
  [/^(index|main-window)\.html$|^(vite|vitest|playwright|eslint)\.config\.(ts|js)$|^(tsconfig|components)\.json$/, [WEB]],
];

export function selectGroups(files) {
  const reasons = new Map();
  for (const file of files) {
    const rule = RULES.find(([pattern]) => pattern.test(file));
    for (const group of rule ? rule[1] : ALL) {
      if (!reasons.has(group)) reasons.set(group, file);
    }
  }
  return reasons;
}

const bin = name => `node_modules/.bin/${name}`;
export const STEPS = {
  [WEB]: [
    [bin("vue-tsc"), ["--noEmit"]],
    [bin("eslint"), ["src"]],
    [bin("vitest"), ["run"]],
  ],
  [RUST]: [
    ["cargo", ["clippy", "--workspace", "--all-targets", "--", "-D", "warnings"], "src-tauri"],
    ["cargo", ["test", "--workspace"], "src-tauri"],
  ],
  [ANDROID]: [
    ["node", ["scripts/prepare-android-opencc.mjs"]],
    ["node", ["--test", "android/open-app.test.cjs"]],
    // 測試讀的共用資料不在 Gradle 的輸入清單裡，沒有 --rerun 會沿用上次的通過結果
    ["./gradlew", ["testDebugUnitTest", "--rerun"], "android"],
  ],
  [IOS]: [
    ["node", ["--test", "ios/Tests/*.test.cjs"]],
    ["node", ["ios/Tools/check-opencc-bundle.mjs"]],
    ["bash", ["scripts/test-ios-macos.sh"]],
    ["bash", ["scripts/test-ios-simulator.sh"]],
  ],
  [ANDROID_EMULATOR]: [
    ["bash", ["scripts/test-android-emulator.sh"]],
  ],
};
const UNTESTED = {
  [WEB]: "Playwright 端對端測試（tests/e2e）；Mac 簽章描述檔的內容核對，要另外提供隔離的鑰匙圈才會跑",
  [RUST]: "Windows 專用程式碼在 Mac 不會編譯，要看 GitHub 的 windows 檢查",
  [ANDROID]: "模擬器上的端到端測試（androidTest）：這次改到的檔案不在會開模擬器的規則裡。要跑就執行 bash scripts/test-android-emulator.sh",
  [IOS]: "只能在實機驗的測試（清單在上面 scripts/test-ios-simulator.sh 的輸出）；實驗版（SAYIT_EXPERIMENT）的測試",
  [ANDROID_EMULATOR]: "只能在實機驗的行為；略過的測試列在上面 scripts/test-android-emulator.sh 的輸出",
};

const git = (...args) => execFileSync("git", args, { encoding: "utf8", maxBuffer: 1 << 28 }).trim();
const lines = text => text.split("\0").filter(Boolean);

function main() {
  process.chdir(git("rev-parse", "--show-toplevel"));
  const nodeMajor = readFileSync(".nvmrc", "utf8").trim();
  if (process.versions.node.split(".")[0] !== nodeMajor) {
    console.error(`需要 Node ${nodeMajor}，目前是 ${process.versions.node}`);
    process.exitCode = 1;
    return;
  }
  const head = git("rev-parse", "HEAD");
  // 一開始就印：在別的資料夾或別條分支上跑，結果再綠也不是這張卡的
  // 家目錄印成 ~：這份輸出常被照抄進回報，不要把使用者名稱帶出去
  const where = `受檢位置：${process.cwd().replace(homedir(), "~")}，分支 ${git("branch", "--show-current")}`;
  console.log(`${where}，提交 ${head}`);
  const base = git("merge-base", "HEAD", "origin/main");
  const untracked = () => lines(git("ls-files", "--others", "--exclude-standard", "-z"));
  // 含內容（新檔用修改時刻），所以本來就改過的檔案再改一次也看得出來
  const snapshot = () => [git("rev-parse", "HEAD"), git("diff", "--binary", "HEAD"), ...untracked().map(file => `${file} ${statSync(file).mtimeMs}`)].join("\0");
  const before = snapshot();
  const uncommitted = git("status", "--porcelain") !== "";
  const files = [...new Set([
    ...lines(git("diff", "--name-only", "--no-renames", "-z", base)),
    ...untracked(),
  ])];
  const selected = selectGroups(files);
  const groups = GROUPS.filter(group => selected.has(group));

  const results = [];
  // 「第一次沒過、重跑才過」的測試，由各步驟寫進這個檔，一行一條
  const rerunDir = mkdtempSync(join(tmpdir(), "sayit-rerun-"));
  const rerunFile = join(rerunDir, "passed.txt");
  const run = (group, [command, args, cwd = "."]) => {
    const label = [command, ...args].join(" ");
    console.log(`\n▶ ${group}：${label}`);
    const { status, error } = spawnSync(command, args, { cwd, stdio: "inherit", env: { ...process.env, SAYIT_RERUN_PASSED_FILE: rerunFile } });
    if (error) console.error(`無法執行 ${command}：${error.message}`);
    results.push([status === 0, group, label]);
    return status === 0;
  };
  // vue-tsc、vitest 與字表產生都用 node_modules，先確認它和 lockfile 一致；失敗就不往下跑
  const ready = groups.length > 0 && run("安裝套件", ["corepack", ["pnpm", "install", "--frozen-lockfile"]]);
  if (ready) for (const group of groups) for (const step of STEPS[group]) run(group, step);

  const reruns = existsSync(rerunFile) ? readFileSync(rerunFile, "utf8").split("\n").filter(Boolean) : [];
  rmSync(rerunDir, { recursive: true, force: true });

  // 跑的途中有人改檔、提交，或工具改寫 lock 檔，結果就對不上開始時的版本
  const changed = snapshot() !== before;
  const passed = !changed && results.every(([ok]) => ok);
  console.log(`\n══ 合併前檢查 ══
${where}
受檢版本：${head}${uncommitted ? "，含未提交變更，不代表這個提交已通過" : ""}
比較基準：${base}（與 origin/main 的共同祖先），改動 ${files.length} 個檔`);
  for (const group of GROUPS) {
    if (!selected.has(group)) console.log(`- ${group}：未測，改動沒有碰到`);
    else console.log(`- ${group}：${ready ? "已跑" : "未測，套件安裝失敗"}，因為改到 ${selected.get(group)}`);
  }
  for (const [ok, group, label] of results) console.log(`${ok ? "✅" : "❌"} ${group}：${label}`);
  for (const group of groups) {
    // 模擬器那組有跑的時候，Android 這組沒有另外要提醒的
    if (group === ANDROID && selected.has(ANDROID_EMULATOR)) continue;
    console.log(`⚠️ 未測（${group}）：${UNTESTED[group]}`);
  }
  for (const name of reruns) console.log(`⚠️ 重跑才過：${name}（第一次沒過，紀錄的位置在上面的輸出）`);
  if (changed) console.log("❌ 檢查途中提交或檔案變了，結果作廢，請重跑");
  if (passed && !groups.length) console.log("結果：沒有需要跑的檢查");
  else if (!passed) console.log("結果：失敗");
  else console.log(`結果：通過${reruns.length ? `（有 ${reruns.length} 條重跑才過：${reruns.join("、")}）` : ""}`);
  process.exitCode = passed ? 0 : 1;
}

// 不用 import.meta.main：舊版 Node 沒有它，會什麼都沒跑就回傳成功
if (basename(process.argv[1] ?? "") === "pre-merge-check.mjs") main();
