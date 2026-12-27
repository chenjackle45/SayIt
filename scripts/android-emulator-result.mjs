// 判讀 Android 模擬器端到端測試的輸出（adb shell am instrument -w -r）。
// 測試失敗、測試類別找不到、App 中途被殺、一條都沒跑的時候，那個指令一樣回傳 0，所以要逐條看：
// 原始碼裡的每一條都跑完、沒有失敗、略過的只有已知那幾條，才算通過。認不得的一律算失敗。
// 用法：node scripts/android-emulator-result.mjs <輸出檔> <測試指令的結束碼> [重跑的那一條]
//       多帶 --rerunnable 時不判讀，只印出可以重跑的那一條；不符合就什麼都不印
import { readdirSync, readFileSync } from "node:fs";
import { basename, join } from "node:path";

// 已知會略過的測試與原因。只能逐條列；名字對不到現有測試會判失敗。
export const KNOWN_SKIPS = {
  "tw.jackle.sayit.e2e.FloatingMicE2eTest#missingMic":
    "要在給麥克風權限之前單獨跑；整套跑的時候，前面的測試已經給了權限",
  "tw.jackle.sayit.e2e.OnboardingKeyImportE2eTest#selectsWifiEvenWhenAnotherNetworkIsDefault":
    "要行動網路是預設網路、同時又連著 Wi-Fi，模擬器上不成立",
};

// 原始碼裡的每一條 @Test，寫成「類別全名#方法」。一個檔一個測試類別
export function listSourceTests(root) {
  const tests = [];
  for (const file of readdirSync(root, { recursive: true }).filter(name => name.endsWith(".kt"))) {
    const text = readFileSync(join(root, file), "utf8");
    const packageName = text.match(/^package\s+([\w.]+)/m)?.[1];
    const className = text.match(/^class\s+(\w+)/m)?.[1];
    // @Test 和 fun 之間可以有參數、換行、註解、別的標註，只要還沒進到函式本體（大括號）
    for (const match of text.matchAll(/@Test[^{}]*?fun\s+(\w+)\s*\(/g)) {
      tests.push(`${packageName}.${className}#${match[1]}`);
    }
  }
  return tests;
}

// 每條測試結束時的狀態碼，只收在真實輸出裡看過的。1 是「開始」，另外處理；其他數字一律當認不得
const OUTCOMES = { "0": "通過", "-2": "失敗", "-4": "略過" };
const list = names => `${names.length} 條：${names.join("、")}`;

export function judge(output, exitCode, expected, knownSkips = KNOWN_SKIPS) {
  const problems = [];
  // 照輸出的順序全部留著，不讓後面的結果蓋掉前面的
  const started = [];
  const results = [];
  const current = {};
  for (const line of output.split("\n")) {
    const field = line.match(/^INSTRUMENTATION_STATUS: (class|test)=(.*)$/);
    if (field) current[field[1]] = field[2];
    const code = line.match(/^INSTRUMENTATION_STATUS_CODE: (-?\d+)$/)?.[1];
    if (code === undefined) continue;
    const name = `${current.class}#${current.test}`;
    if (code === "1") started.push(name);
    else if (!OUTCOMES[code]) problems.push(`${name} 回了認不得的狀態碼 ${code}`);
    else results.push([name, OUTCOMES[code]]);
  }
  const finished = results.map(([name]) => name);
  const ran = new Set(finished);
  const namesWith = outcome => results.filter(([, value]) => value === outcome).map(([name]) => name);
  const failed = namesWith("失敗");
  const skipped = namesWith("略過");
  const times = (names, name) => names.filter(other => other === name).length;
  const endLines = output.match(/^INSTRUMENTATION_CODE: .*$/gm) ?? [];

  if (String(exitCode) !== "0") problems.push(`測試指令的結束碼是 ${exitCode}`);
  // App 中途被殺時這一行是 0；沒有這一行是輸出被截斷；超過一行是兩次的輸出接在一起
  if (endLines.join("、") !== "INSTRUMENTATION_CODE: -1") {
    problems.push(`結束行應該只有一行 INSTRUMENTATION_CODE: -1，實際是 ${endLines.join("、") || "沒有"}`);
  }
  if (!results.length) problems.push("一條測試都沒有跑");
  const unfinished = [...new Set(started)].filter(name => times(started, name) > times(finished, name));
  if (unfinished.length) problems.push(`開始了卻沒有結果 ${list(unfinished)}`);
  if (failed.length) problems.push(`失敗 ${list(failed)}`);
  const missing = expected.filter(name => !ran.has(name));
  if (missing.length) problems.push(`原始碼裡有、這次沒跑到 ${list(missing)}`);
  const unknown = [...ran].filter(name => !expected.includes(name));
  if (unknown.length) problems.push(`跑到了原始碼裡沒有的 ${list(unknown)}`);
  const unlisted = skipped.filter(name => !(name in knownSkips));
  if (unlisted.length) problems.push(`略過了不在已知清單裡的 ${list(unlisted)}`);
  const stale = Object.keys(knownSkips).filter(name => !expected.includes(name));
  if (stale.length) problems.push(`已知略過清單裡的名字對不到現有測試，請更新 scripts/android-emulator-result.mjs：${list(stale)}`);

  return {
    passed: problems.length === 0,
    problems,
    // 只有「剛好一條失敗、其他全對」才能重跑那一條。斷線、沒跑到、紅兩條以上都會多出別的問題
    rerunnable: problems.length === 1 && failed.length === 1 ? failed[0] : null,
    summary: `通過 ${namesWith("通過").length} 條、失敗 ${failed.length} 條、略過 ${skipped.length} 條；原始碼共 ${expected.length} 條`,
    skipped: skipped.map(name => `${name}（${knownSkips[name] ?? "不在已知清單裡"}）`),
  };
}

// 不用 import.meta.main，理由同 pre-merge-check.mjs
if (basename(process.argv[1] ?? "") === "android-emulator-result.mjs") {
  const askRerunnable = process.argv.includes("--rerunnable");
  const [file, exitCode, only] = process.argv.slice(2).filter(argument => argument !== "--rerunnable");
  const output = readFileSync(file, "utf8");
  // 重跑時那一條一定要真的跑過而且通過，略過也不算，所以不套用已知略過清單
  const result = only ? judge(output, exitCode, [only], {}) : judge(output, exitCode, listSourceTests("android/app/src/androidTest"));
  if (askRerunnable) {
    if (result.rerunnable) console.log(result.rerunnable);
    process.exit(0);
  }
  console.log(`\nAndroid 模擬器${only ? "（只重跑一條）" : ""}：${result.summary}`);
  for (const problem of result.problems) console.log(`❌ ${problem}`);
  for (const entry of result.skipped) console.log(`⚠️ 未測：${entry}`);
  process.exitCode = result.passed ? 0 : 1;
}
