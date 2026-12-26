import { execFile, execFileSync } from "node:child_process";
import { chmodSync, cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { afterAll, describe, expect, it } from "vitest";
import { addedLines, classify, judge, scan, waitForGitHub } from "../../scripts/push-to-main.mjs";

describe("哪些檔可以不問就推", () => {
  const free = [
    "tests/unit/a.test.ts",
    "tests/fixtures/sync-v3.json",
    "src-tauri/tests/smoke.rs",
    "android/app/src/test/java/tw/jackle/sayit/FooTest.kt",
    "android/app/src/androidTest/java/tw/jackle/sayit/e2e/ImeE2eTest.kt",
    "ios/Tests/FooTests.swift",
    "docs/plan-something.md",
    "docs/demos/ios-keyboard/v2.html",
    "README.md",
    "android/README.md",
  ];
  const ask = [
    "src/App.vue",
    "src-tauri/src/lib.rs",
    "src-tauri/Cargo.toml",
    "android/app/src/main/java/tw/jackle/sayit/Foo.kt",
    "ios/App/Foo.swift",
    "ios/project.yml",
    "package.json",
    "scripts/release.sh",
    // 這支指令自己，和授權文字所在的兩份檔
    "scripts/push-to-main.mjs",
    "AGENTS.md",
    "docs/development-process.md",
    // 放在測試資料夾，但會被打包進 iPhone App 與鍵盤
    "tests/fixtures/sync-alignment/prompts.json",
    "tests/fixtures/sync-ios/models.json",
    // App 裡的隱私說明連到它
    "PRIVACY.md",
    // Android 裝置測試會刪金鑰：守門的檢查與守它的測試
    "android/app/src/androidTest/java/tw/jackle/sayit/e2e/OnboardingKeyImportE2eTest.kt",
    "android/app/src/androidTest/java/tw/jackle/sayit/e2e/E2eKeyGuardTest.kt",
    "android/app/src/androidTest/E2eKeyGuardTest.kt",
    // 流程檔分不出改的是檢查還是密鑰、權限
    ".github/workflows/ci.yml",
    ".github/workflows/android.yml",
    ".github/workflows/release.yml",
    // 規則檔、工具設定、發版的第一步
    "CLAUDE.md",
    ".claude/rules/ipc.md",
    ".claude/settings.json",
    "CHANGELOG.md",
    // 規則檔放在子資料夾、或檔名大小寫不同，工具照樣會讀
    "ios/CLAUDE.md",
    "android/AGENTS.md",
    "src-tauri/claude.md",
    "ios/.claude/rules/keyboard.md",
    ".agents/skills/review/SKILL.md",
    "changelog.md",
    // .github 底下的不只流程檔，說明檔也算
    ".github/copilot-instructions.md",
    // 合併前檢查與它呼叫的測試腳本：改它的分支是用改過的那一份驗自己
    "scripts/pre-merge-check.mjs",
    "scripts/test-android-emulator.sh",
    "scripts/android-emulator-result.mjs",
    "scripts/test-ios-macos.sh",
    "scripts/test-ios-simulator.sh",
    // 這個檔決定 git 把哪些檔當成文字。在不分大小寫的磁碟上，檔名大小寫不同 git 照樣會讀
    "docs/.gitattributes",
    "tests/fixtures/.GitAttributes",
    // SVG 是文字檔，git 不會把它當成非文字，但它是圖片。PDF 開頭可以整段是文字，git 也可能放過
    "docs/demos/logo.svg",
    "tests/fixtures/icon.SVG",
    "docs/reports/summary.pdf",
    "docs/demos/Guide.PDF",
    // 測試工具的設定檔：把測試範圍改小，檢查照樣印「通過」
    "vitest.config.ts",
    "eslint.config.js",
    "playwright.config.ts",
  ];
  it.each(free)("%s 不用問", path => expect(classify(path)).toBe("free"));
  it.each(ask)("%s 要先問", path => expect(classify(path)).toBe("ask"));

  it("ios/project.yml 打包進 App 的外部檔案，都要先問", () => {
    const packaged = [...readFileSync("ios/project.yml", "utf8").matchAll(/^\s*- path: \.\.\/(.+)$/gm)].map(match => match[1].trim());
    expect(packaged.length).toBeGreaterThan(0);
    expect(packaged.filter(path => classify(path) !== "ask")).toEqual([]);
  });

  it("Rust 只在測試模組裡讀測試資料與文件", () => {
    const sources = (readdirSync("src-tauri/src", { recursive: true }) as string[]).filter(file => file.endsWith(".rs"));
    const offenders = sources.filter(file => {
      const text = readFileSync(join("src-tauri/src", file), "utf8");
      const tests = text.search(/#\[cfg\(test\)\]\n(pub\(super\) )?mod /);
      return /\.\.\/(tests|docs)\/|\.md"/.test(tests < 0 ? text : text.slice(0, tests));
    });
    expect(sources.length).toBeGreaterThan(10);
    expect(offenders).toEqual([]);
  });
});

describe("找新增的行", () => {
  it("只取內容區以 + 開頭的行，檔頭不算，開頭是 ++ 的內容也算", () => {
    const patch = [
      "diff --git a/docs/a.md b/docs/a.md",
      "--- a/docs/a.md",
      "+++ b/docs/a.md",
      "@@ -1 +1,2 @@",
      "-舊的一行",
      "+新的一行",
      "+++ 開頭是兩個加號",
      "diff --git a/docs/b.md b/docs/b.md",
      "new file mode 100644",
      "--- /dev/null",
      "+++ b/docs/b.md",
      "@@ -0,0 +1 @@",
      "+第二個檔",
    ].join("\n");
    expect(addedLines(patch)).toEqual([
      { file: "docs/a.md", text: "新的一行\n++ 開頭是兩個加號" },
      { file: "docs/b.md", text: "第二個檔" },
    ]);
  });
});

describe("掃不該公開的內容", () => {
  const options = { home: "/Users/someone", words: ["內部代號", "SecretName"] };
  // 樣本在執行時拼出來，這個檔自己的文字才不會被掃到
  const keys = [
    "gsk_" + "a1B2".repeat(13),
    "sk-" + "c3D4".repeat(12),
    "sk-ant-" + "e5F6".repeat(12),
    "AIza" + "g7H8i".repeat(7),
    "ghp_" + "j9K0".repeat(9),
    "github_pat_" + "l1M2".repeat(8),
    "-----BEGIN " + "OPENSSH PRIVATE KEY-----",
  ];
  it("乾淨的文字沒有命中", () => expect(scan("一般的說明文字，金鑰範例 gsk_xxxxxxxxxxxx", options)).toEqual([]));
  it("家目錄路徑", () => expect(scan("見 /Users/someone/notes.txt", options)).toEqual(["家目錄路徑"]));
  it.each(keys)("金鑰樣式 %#", key => expect(scan(`key = ${key}`, options)).toEqual(["金鑰樣式"]));
  it("清單裡的字，不分大小寫", () => {
    expect(scan("這是內部代號的說明", options)).toEqual(["清單裡的字"]);
    expect(scan("see secretname", options)).toEqual(["清單裡的字"]);
  });
});

describe("判讀 GitHub 的結果", () => {
  const job = (conclusion: string, runner_id = 7) => ({ name: "job", conclusion, runner_id });
  const run = (path: string, jobs: object[], more = {}) => ({ path, event: "push", head_branch: "main", status: "completed", conclusion: "success", jobs, ...more });
  const ci = (...jobs: object[]) => run(".github/workflows/ci.yml", jobs);
  const green = ci(job("success"), job("success"), job("success"));

  const cases: [string, object[], string][] = [
    ["全過", [green, run(".github/workflows/android.yml", [job("success")])], "pass"],
    ["一個真的紅", [ci(job("success"), job("failure"))], "red"],
    ["排不到機器", [ci(job("success"), job("cancelled", 0))], "unverified"],
    ["有分到機器的取消算紅", [ci(job("cancelled", 7))], "red"],
    ["被略過", [ci(job("success"), job("skipped", 0))], "unverified"],
    ["沒改到 Rust，Mac 那一格沒建立：不用跑，算通過", [ci({ name: "rust-os", conclusion: "success", runner_id: 1 }, { name: "rust-check (windows-latest)", conclusion: "success", runner_id: 2 })], "pass"],
    ["Mac 那一格建立了但排不到機器：沒驗到，不是不用跑", [ci({ name: "rust-os", conclusion: "success", runner_id: 1 }, { name: "rust-check (macos-latest)", conclusion: "cancelled", runner_id: 0 }, { name: "rust-check (windows-latest)", conclusion: "success", runner_id: 2 })], "unverified"],
    ["決定要不要跑 Mac 的那一格排不到機器，Rust 整組被略過：沒驗到", [ci({ name: "rust-os", conclusion: "cancelled", runner_id: 0 }, { name: "rust-check", conclusion: "skipped", runner_id: 0 })], "unverified"],
    ["決定要不要跑 Mac 的那一格失敗：紅", [ci({ name: "rust-os", conclusion: "failure", runner_id: 1 }, { name: "rust-check", conclusion: "skipped", runner_id: 0 })], "red"],
    ["工作都過、整次卻失敗（有工作沒建立起來）：紅", [run(".github/workflows/ci.yml", [job("success"), job("success")], { conclusion: "failure" })], "red"],
    ["紅和排不到機器同時有", [ci(job("failure"), job("cancelled", 0))], "red"],
    ["別的流程紅", [green, run(".github/workflows/ios.yml", [job("failure")])], "red"],
    ["還在跑", [run(".github/workflows/ci.yml", [job("success")], { status: "in_progress", conclusion: null })], "pending"],
    ["一個流程已經紅、另一個還在排隊", [ci(job("failure")), run(".github/workflows/android.yml", [], { status: "queued", conclusion: null })], "red"],
    ["別的流程已經紅、ci 還沒出現", [run(".github/workflows/android.yml", [job("failure")])], "red"],
    ["還沒有紀錄", [], "pending"],
    ["只有 Android 的紀錄，ci 還沒出現", [run(".github/workflows/android.yml", [job("success")])], "pending"],
    ["只有手動觸發的綠燈", [run(".github/workflows/ci.yml", [job("success")], { event: "workflow_dispatch" })], "pending"],
    ["只有別的分支的綠燈", [run(".github/workflows/ci.yml", [job("success")], { head_branch: "card" })], "pending"],
    ["失敗但沒有任何工作", [run(".github/workflows/ci.yml", [], { conclusion: "startup_failure" })], "red"],
  ];
  it.each(cases)("%s", (_name, runs, state) => expect(judge(runs).state).toBe(state));

  it("沒過的工作要列出名字", () => {
    const { lines } = judge([ci({ name: "rust-check (windows-latest)", conclusion: "failure", runner_id: 3 })]);
    expect(lines.join("\n")).toContain("rust-check (windows-latest)");
  });

  const clock = () => {
    let time = 0;
    return { now: () => time, sleep: async (ms: number) => { time += ms; } };
  };
  it("一直排著沒跑完，到上限算沒驗到", async () => {
    let queries = 0;
    const queued = run(".github/workflows/ci.yml", [], { status: "queued", conclusion: null });
    const result = await waitForGitHub({ query: async () => { queries += 1; return [queued]; }, ...clock(), limitMs: 90_000, everyMs: 30_000, log: () => {} });
    expect(result.state).toBe("unverified");
    expect(queries).toBe(4);
  });
  it("一開始沒有紀錄，後來出現就照結果判", async () => {
    const answers = [[], [], [green]];
    const result = await waitForGitHub({ query: async () => answers.shift() ?? [green], ...clock(), limitMs: 600_000, everyMs: 30_000, log: () => {} });
    expect(result.state).toBe("pass");
    expect(answers).toEqual([]);
  });
});

// 以下用暫存資料夾裡的假遠端跑真的指令：一個 bare repo 當 GitHub、一個 clone 當工作目錄、
// 假的合併前檢查（印真的那兩行編號）、假的 gh。家目錄指到暫存資料夾，所以清單檔也是假的。
const SCRIPT = resolve("scripts/push-to-main.mjs");
const WORD = "PRIVATEWORD";
const CJK_WORD = "內部代號";
const FAKE_CHECK = `import { execFileSync } from "node:child_process";
import { appendFileSync, existsSync, readFileSync } from "node:fs";
const git = (...args) => execFileSync("git", args, { encoding: "utf8" }).trim();
const lab = process.env.LAB;
const mode = existsSync(lab + "/check-mode") ? readFileSync(lab + "/check-mode", "utf8").trim() : "ok";
let head = git("rev-parse", "HEAD");
let base = git("merge-base", "HEAD", "origin/main");
appendFileSync(lab + "/check-calls", head + " " + base + "\\n");
if (existsSync(lab + "/during-check.sh")) execFileSync("sh", [lab + "/during-check.sh"], { stdio: "ignore" });
if (mode === "wrong-head") head = "0".repeat(40);
if (mode === "wrong-base") base = "0".repeat(40);
console.log("⚠️ 未測（總結之前的雜訊）：這一行不在總結裡");
console.log("══ 合併前檢查 ══\\n受檢版本：" + head + (mode === "uncommitted" ? "，含未提交變更，不代表這個提交已通過" : "")
  + "\\n比較基準：" + base + "（與 origin/main 的共同祖先），改動 1 個檔\\n- Rust：未測，改動沒有碰到"
  + "\\n⚠️ 未測（桌面前端）：Playwright 端對端測試（tests/e2e）\\n結果：" + (mode === "fail" ? "失敗" : "通過"));
process.exitCode = mode === "fail" ? 1 : 0;
`;
const FAKE_GH = `#!/bin/sh
echo "$*" >> "$LAB/gh-calls"
[ -f "$LAB/gh-fail" ] && { echo "gh: 連不上 GitHub" >&2; exit 1; }
case "$2" in
  */jobs*) id=\${2%%/jobs*}; cat "$LAB/gh-jobs-\${id##*/}.json" ;;
  *) cat "$LAB/gh-runs.json" ;;
esac
`;

type Lab = { dir: string; work: string; other: string; remote: string; env: NodeJS.ProcessEnv; base: string };
type Files = Record<string, string | Buffer | null>;
const labs: string[] = [];
afterAll(() => labs.forEach(lab => rmSync(lab, { recursive: true, force: true })));

const git = (lab: Lab, cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, env: lab.env, encoding: "utf8" }).trim();
const read = (lab: Lab, name: string) => (existsSync(join(lab.dir, name)) ? readFileSync(join(lab.dir, name), "utf8") : "");
const remoteMain = (lab: Lab) => git(lab, lab.remote, "rev-parse", "main");
const remoteRefs = (lab: Lab) => git(lab, lab.remote, "for-each-ref", "--format=%(refname)").split("\n");

function commit(lab: Lab, cwd: string, files: Files, message: string, env: NodeJS.ProcessEnv = {}) {
  for (const [name, content] of Object.entries(files)) {
    const path = join(cwd, name);
    if (content === null) rmSync(path);
    else {
      mkdirSync(dirname(path), { recursive: true });
      writeFileSync(path, content);
    }
  }
  execFileSync("git", ["add", "-A"], { cwd, env: lab.env });
  execFileSync("git", ["commit", "-qm", message], { cwd, env: { ...lab.env, ...env } });
  return git(lab, cwd, "rev-parse", "HEAD");
}

function github(lab: Lab, jobs: object[]) {
  const run = { id: 11, path: ".github/workflows/ci.yml", event: "push", head_branch: "main", status: "completed", conclusion: "success" };
  writeFileSync(join(lab.dir, "gh-runs.json"), JSON.stringify({ workflow_runs: [run] }));
  writeFileSync(join(lab.dir, "gh-jobs-11.json"), JSON.stringify({ jobs }));
}

function buildLab(dir: string): Lab {
  const env = {
    PATH: `${dir}/bin:${process.env.PATH}`, HOME: dir, LAB: dir, LC_ALL: "C",
    GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null", GIT_ALLOW_PROTOCOL: "file",
    GIT_AUTHOR_NAME: "Tester", GIT_AUTHOR_EMAIL: "tester@example.invalid",
    GIT_COMMITTER_NAME: "Tester", GIT_COMMITTER_EMAIL: "tester@example.invalid",
  };
  return { dir, work: join(dir, "work"), other: join(dir, "other"), remote: join(dir, "remote.git"), env, base: "" };
}

// 每條測試都要一組乾淨的 repo。蓋一次範本再整個複製，比每次重跑十幾個 git 指令快
let template: Lab | undefined;
function buildTemplate() {
  const lab = buildLab(mkdtempSync(join(tmpdir(), "sayit-push-to-main-")));
  const seed = mkdtempSync(join(tmpdir(), "sayit-push-to-main-seed-"));
  labs.push(lab.dir, seed);
  mkdirSync(join(lab.dir, "bin"));
  writeFileSync(join(lab.dir, "bin/gh"), FAKE_GH);
  chmodSync(join(lab.dir, "bin/gh"), 0o755);
  mkdirSync(join(lab.dir, ".config/sayit"), { recursive: true });
  writeFileSync(join(lab.dir, ".config/sayit/private-words.txt"), `${WORD}\n${CJK_WORD}\n`);
  github(lab, [{ name: "check", conclusion: "success", runner_id: 5 }]);
  git(lab, seed, "init", "-q", "-b", "main");
  lab.base = commit(lab, seed, {
    "scripts/pre-merge-check.mjs": FAKE_CHECK,
    "src/app.ts": "export const app = 1;\n",
    "docs/a.md": `說明\n舊的一行提到 ${WORD}\n`,
    "tests/unit/a.test.ts": "// 測試\n",
  }, "start");
  git(lab, lab.dir, "clone", "-q", "--bare", seed, lab.remote);
  git(lab, lab.dir, "clone", "-q", lab.remote, lab.work);
  git(lab, lab.dir, "clone", "-q", lab.remote, lab.other);
  git(lab, lab.work, "switch", "-qc", "card");
  return lab;
}

function makeLab(): Lab {
  template ??= buildTemplate();
  const lab = { ...buildLab(mkdtempSync(join(tmpdir(), "sayit-push-to-main-"))), base: template.base };
  labs.push(lab.dir);
  cpSync(template.dir, lab.dir, { recursive: true });
  // 兩個 clone 記的遠端位址是範本的，換成自己這一份
  for (const clone of [lab.work, lab.other]) {
    const config = join(clone, ".git/config");
    writeFileSync(config, readFileSync(config, "utf8").replaceAll(template.dir, lab.dir));
  }
  return lab;
}

function pushFrom(lab: Lab, cwd: string, ...args: string[]) {
  // 這些測試會真的執行 git push：先確定遠端是暫存資料夾裡的那一個
  if (!git(lab, lab.work, "remote", "get-url", "origin").startsWith(lab.dir)) throw new Error("origin 不在暫存資料夾裡，不跑");
  return new Promise<{ code: number; out: string }>(done => {
    execFile(process.execPath, [SCRIPT, ...args], { cwd, env: lab.env, encoding: "utf8", maxBuffer: 1 << 24 },
      (error, stdout, stderr) => done({ code: error ? Number(error.code) : 0, out: stdout + stderr }));
  });
}
const push = (lab: Lab, ...args: string[]) => pushFrom(lab, lab.work, ...args);
const REVIEWED = ["--reviewed", "只改測試，不用審"];

describe.skipIf(process.platform === "win32")("scripts/push-to-main.mjs", { concurrent: true, timeout: 60_000 }, () => {
  it("只改測試：檢查過就推上去，回報齊全", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新測試\n" }, "test: 加一條");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("GitHub：通過");
    expect(code).toBe(0);
    expect(remoteMain(lab)).toBe(sha);
    expect(remoteRefs(lab)).toEqual(["refs/heads/main"]);
    expect(read(lab, "check-calls")).toBe(`${sha} ${lab.base}\n`);
    expect(read(lab, "gh-calls")).toContain(`head_sha=${sha}`);
    // 合併前檢查要跑很久，它的輸出要照樣印出來；所以回報只看推完之後的那一段
    expect(out).toContain("總結之前的雜訊");
    const report = out.slice(out.indexOf("已推上 main"));
    expect(report).toContain(`原本的 main：${lab.base}`);
    expect(report).toContain(`推上去的提交：${sha}`);
    expect(report).toContain("test: 加一條");
    expect(report).toContain("- Rust：未測，改動沒有碰到");
    expect(report).toContain("⚠️ 未測（桌面前端）：Playwright 端對端測試（tests/e2e）");
    expect(report).not.toContain("總結之前的雜訊");
    expect(report).toContain("怎麼審的：只改測試，不用審");

    // 回報裡的退回指令照抄就能用：做完之後內容等於原本的 main
    const undo = out.split("\n").filter(line => line.startsWith("  git ")).map(line => line.trim());
    expect(undo.length).toBeGreaterThan(0);
    mkdirSync(join(lab.work, "docs/deep"), { recursive: true });
    execFileSync("sh", ["-ec", undo.join("\n")], { cwd: join(lab.work, "docs/deep"), env: lab.env });
    expect(git(lab, lab.work, "rev-parse", "HEAD^{tree}")).toBe(git(lab, lab.work, "rev-parse", `${lab.base}^{tree}`));
  });

  it("沒給 --push：檢查照跑，只說會推什麼", async () => {
    const lab = makeLab();
    // 測試資料有幾 MB 的大檔，所以帶一個（內容是文字；錄音那種不是文字的要先問）；人也常在子資料夾裡下指令
    const files = { "tests/unit/b.test.ts": "// 新\n", "docs/b.md": "新文件\n", "README.md": "說明\n", "tests/fixtures/big.bin": Buffer.alloc(3 << 20, "a") };
    const sha = commit(lab, lab.work, files, "docs: 各類各一個");
    const { code, out } = await pushFrom(lab, join(lab.work, "docs"), ...REVIEWED);

    expect(out).toContain(`會推：${sha}`);
    expect(code).toBe(0);
    expect(read(lab, "check-calls")).toBe(`${sha} ${lab.base}\n`);
    expect(remoteMain(lab)).toBe(lab.base);
    expect(read(lab, "gh-calls")).toBe("");
  });

  const stops: [string, (lab: Lab) => string[]][] = [
    ["有沒提交的改動", lab => { writeFileSync(join(lab.work, "docs/a.md"), "改了沒提交\n"); return REVIEWED; }],
    ["有沒追蹤的檔", lab => { writeFileSync(join(lab.work, "docs/new.md"), "新檔\n"); return REVIEWED; }],
    ["目前分支是 main", lab => { git(lab, lab.work, "switch", "-q", "-C", "main"); return REVIEWED; }],
    ["沒給 --reviewed", () => ["--push"]],
    ["沒有要推的提交", lab => { git(lab, lab.work, "reset", "-q", "--hard", lab.base); return REVIEWED; }],
    ["清單檔不存在", lab => { rmSync(join(lab.dir, ".config/sayit/private-words.txt")); return REVIEWED; }],
    ["清單檔只有空白行", lab => { writeFileSync(join(lab.dir, ".config/sayit/private-words.txt"), "\n  \n"); return REVIEWED; }],
    ["抓不到 main", lab => { git(lab, lab.work, "remote", "set-url", "origin", join(lab.dir, "nope.git")); return REVIEWED; }],
  ];
  it.each(stops)("%s：停，沒跑檢查也沒推", async (_name, arrange) => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    const { code } = await push(lab, ...arrange(lab), "--push");

    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  const needsAsking: [string, (lab: Lab) => void][] = [
    ["改到 App 程式，同一筆混著文件", lab => { commit(lab, lab.work, { "src/app.ts": "export const app = 2;\n", "docs/b.md": "文件\n" }, "feat: 改 App"); }],
    ["把 App 檔搬進測試資料夾", lab => { git(lab, lab.work, "mv", "src/app.ts", "tests/unit/app.ts"); commit(lab, lab.work, {}, "refactor: 搬檔"); }],
    ["刪掉 App 檔", lab => { commit(lab, lab.work, { "src/app.ts": null }, "chore: 刪檔"); }],
    ["只改 App 檔的權限", lab => { chmodSync(join(lab.work, "src/app.ts"), 0o755); commit(lab, lab.work, {}, "chore: 改權限"); }],
    ["中途改到 App 程式，下一筆改回去", lab => {
      commit(lab, lab.work, { "src/app.ts": "export const app = 2;\n" }, "feat: 改 App");
      commit(lab, lab.work, { "src/app.ts": "export const app = 1;\n", "docs/b.md": "文件\n" }, "docs: 改回去");
    }],
    ["本機有一條也叫 origin/main 的分支，停在改了 App 之後", lab => {
      commit(lab, lab.work, { "src/app.ts": "export const app = 2;\n" }, "feat: 改 App");
      git(lab, lab.work, "branch", "origin/main");
      commit(lab, lab.work, { "docs/b.md": "文件\n" }, "docs: 文件");
    }],
  ];
  it.each(needsAsking)("%s：沒人准就停", async (_name, arrange) => {
    const lab = makeLab();
    arrange(lab);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("這筆要先問");
    expect(out).toContain("src/app.ts");
    expect(out).not.toContain("docs/b.md");
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  // 內容掃描看不懂圖片、錄音這類檔。照 git 的判定：它當成不是文字的就算，放在文件或測試資料夾裡也一樣
  const PNG = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d]);
  const notText: [string, string, (lab: Lab) => void][] = [
    ["文件資料夾裡加一張圖", "docs/shot.png", lab => { commit(lab, lab.work, { "docs/shot.png": PNG, "docs/b.md": "文件\n" }, "docs: 加圖"); }],
    ["測試資料夾裡加一段錄音", "tests/fixtures/clip.wav", lab => { commit(lab, lab.work, { "tests/fixtures/clip.wav": PNG, "docs/b.md": "文件\n" }, "test: 加錄音"); }],
    ["加了圖，下一筆刪掉，再補一筆文件", "docs/shot.png", lab => {
      commit(lab, lab.work, { "docs/shot.png": PNG }, "docs: 加圖");
      commit(lab, lab.work, { "docs/shot.png": null }, "docs: 拿掉圖");
      commit(lab, lab.work, { "docs/b.md": "文件\n" }, "docs: 文件");
    }],
    ["存成 UTF-16 的文字檔", "docs/b.txt", lab => { commit(lab, lab.work, { "docs/b.txt": Buffer.from("筆記\n", "utf16le"), "docs/b.md": "文件\n" }, "docs: 筆記"); }],
  ];
  it.each(notText)("%s：git 當成非文字檔，沒人准就停", async (_name, file, arrange) => {
    const lab = makeLab();
    arrange(lab);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("這筆要先問");
    expect(out).toContain(`  ${file}（git 當成非文字檔）\n`);
    expect(out).not.toContain("docs/b.md");
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("文件資料夾裡放 .gitattributes 叫 git 把圖當成文字：沒人准就停", async () => {
    const lab = makeLab();
    commit(lab, lab.work, { "docs/.gitattributes": "*.png diff\n", "docs/shot.png": PNG, "docs/b.md": "文件\n" }, "docs: 加圖");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("這筆要先問");
    expect(out).toContain("  docs/.gitattributes\n");
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("要先問的改動給了 --approved：照常走，回報印出那句話", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "src/app.ts": "export const app = 2;\n" }, "feat: 改 App");
    const { code, out } = await push(lab, ...REVIEWED, "--approved", "負責人 12/23 14:00 准", "--push");

    expect(out).toContain("誰准的：負責人 12/23 14:00 准");
    expect(code).toBe(0);
    expect(remoteMain(lab)).toBe(sha);
  });

  it("有人准了，掃描或檢查沒過照樣停", async () => {
    const leaky = makeLab();
    commit(leaky, leaky.work, { "src/app.ts": `export const app = "${WORD}";\n` }, "feat: 改 App");
    const failing = makeLab();
    commit(failing, failing.work, { "src/app.ts": "export const app = 2;\n" }, "feat: 改 App");
    writeFileSync(join(failing.dir, "check-mode"), "fail");

    for (const lab of [leaky, failing]) {
      const { code } = await push(lab, ...REVIEWED, "--approved", "負責人准", "--push");
      expect(code).toBe(3);
      expect(remoteMain(lab)).toBe(lab.base);
    }
  });

  // 樣本在執行時拼出來，這個檔自己的文字才不會被掃到
  const leaks: [string, string, (lab: Lab) => string[]][] = [
    ["新增的行有家目錄路徑", "家目錄路徑", lab => [commit(lab, lab.work, { "docs/b.md": `見 ${lab.dir}/notes\n` }, "docs: 筆記"), "docs/b.md"]],
    ["新增的行有金鑰樣式", "金鑰樣式", lab => [commit(lab, lab.work, { "docs/b.md": `key = ${"gsk_" + "a1B2".repeat(13)}\n` }, "docs: 範例"), "docs/b.md"]],
    ["新增的行有清單裡的字", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.md": `提到 ${WORD}\n` }, "docs: 筆記"), "docs/b.md"]],
    ["新增的行有清單裡的中文詞", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.md": `提到${CJK_WORD}\n` }, "docs: 筆記"), "docs/b.md"]],
    ["開頭是兩個加號的行", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.md": `++ ${WORD}\n` }, "docs: 筆記"), "docs/b.md"]],
    ["中文檔名的檔", "清單裡的字", lab => [commit(lab, lab.work, { "docs/筆記.md": `提到 ${WORD}\n` }, "docs: 筆記"), "docs/筆記.md"]],
    ["新檔名", "清單裡的字", lab => [commit(lab, lab.work, { [`docs/${WORD.toLowerCase()}-notes.md`]: "筆記\n" }, "docs: 筆記"), "檔名"]],
    ["中文詞當檔名", "清單裡的字", lab => [commit(lab, lab.work, { [`docs/${CJK_WORD}.md`]: "筆記\n" }, "docs: 筆記"), "檔名"]],
    ["資料夾名", "清單裡的字", lab => [commit(lab, lab.work, { [`docs/${WORD}/b.md`]: "筆記\n" }, "docs: 筆記"), "檔名"]],
    ["提交訊息", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.md": "筆記\n" }, `docs: 給 ${WORD} 看的`), "提交訊息"]],
    ["作者名", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.md": "筆記\n" }, "docs: 筆記", { GIT_AUTHOR_NAME: WORD }), "作者或提交者"]],
    ["中途加了又刪掉的檔", "清單裡的字", lab => {
      const first = commit(lab, lab.work, { "docs/draft.md": `草稿 ${WORD}\n` }, "docs: 草稿");
      commit(lab, lab.work, { "docs/draft.md": null, "docs/b.md": "定稿\n" }, "docs: 定稿");
      return [first, "docs/draft.md"];
    }],
    ["git 設定成輸出一律上色", "清單裡的字", lab => {
      git(lab, lab.work, "config", "color.ui", "always");
      return [commit(lab, lab.work, { "docs/b.md": `提到 ${WORD}\n` }, "docs: 筆記"), "docs/b.md"];
    }],
    ["檔名裡底線後面接著金鑰樣式", "金鑰樣式", lab => [commit(lab, lab.work, { [`docs/backup_${"sk-proj-" + "a".repeat(48)}.txt`]: "匯出\n" }, "docs: 匯出"), "檔名"]],
  ];
  it.each(leaks)("%s：停，指出哪一筆、哪裡", async (_name, kind, arrange) => {
    const lab = makeLab();
    const [sha, where] = arrange(lab);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain(`${sha.slice(0, 7)} ${where}：${kind}`);
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  // git 當成非文字的檔要有人准才推得了。准了之後，裡面的字照樣要掃
  const approvedLeaks: [string, string, (lab: Lab) => string[]][] = [
    ["二進位檔", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.bin": Buffer.concat([Buffer.from([0, 1, 2, 0]), Buffer.from(WORD)]) }, "docs: 附件"), "docs/b.bin"]],
    ["UTF-16 的檔", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.txt": Buffer.from(`筆記 ${WORD}\n`, "utf16le") }, "docs: 筆記"), "docs/b.txt"]],
    ["UTF-16 的檔裡的中文詞", "清單裡的字", lab => [commit(lab, lab.work, { "docs/b.txt": Buffer.from(`\ufeff${CJK_WORD}`, "utf16le") }, "docs: 筆記"), "docs/b.txt"]],
    ["UTF-16 的檔後來加的一行有中文詞", "清單裡的字", lab => {
      commit(lab, lab.work, { "docs/b.txt": Buffer.from("第一行\n", "utf16le") }, "docs: 筆記");
      return [commit(lab, lab.work, { "docs/b.txt": Buffer.from(`第一行\n提到${CJK_WORD}\n`, "utf16le") }, "docs: 補一行"), "docs/b.txt"];
    }],
  ];
  it.each(approvedLeaks)("%s（有人准了）：照樣掃，停，指出哪一筆、哪裡", async (_name, kind, arrange) => {
    const lab = makeLab();
    const [sha, where] = arrange(lab);
    const { code, out } = await push(lab, ...REVIEWED, "--approved", "負責人准", "--push");

    expect(out).toContain(`${sha.slice(0, 7)} ${where}：${kind}`);
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("清單裡的字只出現在被刪掉的舊行：不擋", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "docs/a.md": "說明\n" }, "docs: 刪掉舊的一行");
    const { code, out } = await push(lab, ...REVIEWED);

    expect(out).toContain(`會推：${sha}`);
    expect(code).toBe(0);
  });

  const badChecks: [string, string][] = [
    ["合併前檢查失敗", "fail"],
    ["合併前檢查驗的不是記下的那個提交", "wrong-head"],
    ["合併前檢查的比較基準不是最新的 main", "wrong-base"],
    ["合併前檢查說含未提交變更", "uncommitted"],
  ];
  it.each(badChecks)("%s：停，遠端不變", async (_name, mode) => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    writeFileSync(join(lab.dir, "check-mode"), mode);
    const { code } = await push(lab, ...REVIEWED, "--push");

    expect(read(lab, "check-calls")).not.toBe("");
    expect(code).toBe(3);
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("在大小寫不同的 MAIN 上執行：停，本機的 main 不動", async () => {
    const lab = makeLab();
    commit(lab, lab.other, { "docs/theirs.md": "別人的\n" }, "docs: 別人的");
    git(lab, lab.other, "push", "-q", "origin", "main");
    // 不分大小寫的磁碟上 MAIN 就是 main；分大小寫的磁碟上要另外建
    try { git(lab, lab.work, "branch", "MAIN", "main"); } catch { /* 已經有了 */ }
    git(lab, lab.work, "switch", "-q", "MAIN");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("目前在 main");
    expect(code).toBe(3);
    expect(git(lab, lab.work, "rev-parse", "main")).toBe(lab.base);
  });

  it("一次併三條分支的合併提交：它自己加的內容掃不到，有人准也停", async () => {
    const lab = makeLab();
    git(lab, lab.work, "switch", "-qc", "one");
    commit(lab, lab.work, { "docs/one.md": "一\n" }, "docs: 一");
    git(lab, lab.work, "switch", "-qc", "two", "main");
    commit(lab, lab.work, { "docs/two.md": "二\n" }, "docs: 二");
    git(lab, lab.work, "switch", "-q", "card");
    commit(lab, lab.work, { "docs/three.md": "三\n" }, "docs: 三");
    git(lab, lab.work, "merge", "-q", "--no-commit", "one", "two");
    const merge = commit(lab, lab.work, { "src/app.ts": `export const app = "${WORD}";\n` }, "merge: 一次併兩條");
    const { code, out } = await push(lab, ...REVIEWED, "--approved", "負責人准", "--push");

    expect(out).toContain(`一次併了三條以上的分支（${merge.slice(0, 7)}）`);
    expect(code).toBe(3);
    expect(read(lab, "check-calls")).toBe("");
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("檢查開始後工作目錄被切到別的提交：停，遠端不變", async () => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    writeFileSync(join(lab.dir, "during-check.sh"), `cd "${lab.work}" && git switch -q main\n`);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("工作目錄被切到別的提交");
    expect(code).toBe(3);
    expect(remoteMain(lab)).toBe(lab.base);
  });

  it("檢查跑到一半別人先推了同一個提交：說這次沒推", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    writeFileSync(join(lab.dir, "during-check.sh"), `cd "${lab.work}" && git push -q origin ${sha}:refs/heads/main\n`);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("別人先推了同一個提交");
    expect(out).not.toContain("已推上 main");
    expect(code).toBe(3);
    expect(remoteMain(lab)).toBe(sha);
    expect(read(lab, "gh-calls")).toBe("");
  });

  it("檢查跑到一半別人先推了一筆：推送被拒，遠端停在別人那筆", async () => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    const theirs = commit(lab, lab.other, { "docs/theirs.md": "別人的\n" }, "docs: 別人的");
    writeFileSync(join(lab.dir, "during-check.sh"), `cd "${lab.other}" && git push -q origin main\n`);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("main 變了");
    expect(code).toBe(3);
    expect(remoteMain(lab)).toBe(theirs);
  });

  it("main 有新提交、沒衝突：驗的和推的都是併好的那一份，別人改的檔不算進這一筆", async () => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    const theirs = commit(lab, lab.other, { "src/app.ts": "export const app = 3;\n" }, "feat: 別人改 App");
    git(lab, lab.other, "push", "-q", "origin", "main");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).not.toContain("這筆要先問");
    expect(code).toBe(0);
    const merged = remoteMain(lab);
    expect(read(lab, "check-calls")).toBe(`${merged} ${theirs}\n`);
    expect(git(lab, lab.remote, "rev-list", "--parents", "-n", "1", merged).split(" ")).toContain(theirs);
    expect(out).toContain(`原本的 main：${theirs}`);
  });

  it("本機的 fetch 設定不追 main：照樣拿最新的 main 來併", async () => {
    const lab = makeLab();
    commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    git(lab, lab.work, "config", "remote.origin.fetch", "+refs/heads/card:refs/remotes/origin/card");
    const theirs = commit(lab, lab.other, { "docs/theirs.md": "別人的\n" }, "docs: 別人的");
    git(lab, lab.other, "push", "-q", "origin", "main");
    const { code } = await push(lab, ...REVIEWED);

    expect(code).toBe(0);
    expect(read(lab, "check-calls").trim().split(" ")[1]).toBe(theirs);
  });

  // 別人在 main 上的那一行本來就有清單裡的字。自己併 main、手動解衝突之後再執行
  const resolutions: [string, string, number][] = [
    ["留下 main 上本來就有的那一行：不擋", `說明\n我改的一行\n別人改的一行，仍提到 ${WORD}\n`, 0],
    ["解衝突時自己新寫了清單裡的字：擋", `說明\n我改的一行，順手寫了 ${WORD}\n`, 3],
  ];
  it.each(resolutions)("自己併 main 解衝突，%s", async (_name, resolution, expected) => {
    const lab = makeLab();
    commit(lab, lab.work, { "docs/a.md": "說明\n我改的一行\n" }, "docs: 我改");
    commit(lab, lab.other, { "docs/a.md": `說明\n別人改的一行，仍提到 ${WORD}\n` }, "docs: 別人改");
    git(lab, lab.other, "push", "-q", "origin", "main");
    git(lab, lab.work, "fetch", "-q", "origin");
    expect(() => git(lab, lab.work, "merge", "origin/main")).toThrow();
    const merge = commit(lab, lab.work, { "docs/a.md": resolution }, "merge: 併 main");
    const { code, out } = await push(lab, ...REVIEWED);

    expect(code).toBe(expected);
    if (expected) expect(out).toContain(`${merge.slice(0, 7)} docs/a.md：清單裡的字`);
  });

  it("併 main 有衝突：還原成併之前的樣子", async () => {
    const lab = makeLab();
    const mine = commit(lab, lab.work, { "docs/a.md": "我改的\n" }, "docs: 我改");
    commit(lab, lab.other, { "docs/a.md": "別人改的\n" }, "docs: 別人改");
    git(lab, lab.other, "push", "-q", "origin", "main");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain("衝突");
    expect(code).toBe(3);
    expect(git(lab, lab.work, "rev-parse", "HEAD")).toBe(mine);
    expect(git(lab, lab.work, "status", "--porcelain")).toBe("");
    expect(existsSync(join(lab.work, ".git/MERGE_HEAD"))).toBe(false);
    expect(read(lab, "check-calls")).toBe("");
  });

  it("git 設定開著順帶推 tag：遠端只多 main 的更新", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    git(lab, lab.work, "tag", "-a", "v0.0.0-test", "-m", "測試用");
    git(lab, lab.work, "config", "push.followTags", "true");
    const { code } = await push(lab, ...REVIEWED, "--push");

    expect(code).toBe(0);
    expect(remoteMain(lab)).toBe(sha);
    expect(remoteRefs(lab)).toEqual(["refs/heads/main"]);
  });

  const outcomes: [string, object[], number, string][] = [
    ["一個真的紅", [{ name: "check", conclusion: "success", runner_id: 5 }, { name: "rust-check (windows-latest)", conclusion: "failure", runner_id: 6 }], 1, "GitHub：紅了"],
    ["排不到機器", [{ name: "rust-check (macos-latest)", conclusion: "cancelled", runner_id: 0 }], 2, "GitHub：沒驗到"],
  ];
  it.each(outcomes)("推上去之後 GitHub %s：回報照樣印完", async (_name, jobs, expected, verdict) => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    github(lab, jobs);
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain(verdict);
    expect(out).toContain((jobs.at(-1) as { name: string }).name);
    expect(out).toContain(`推上去的提交：${sha}`);
    expect(code).toBe(expected);
    expect(remoteMain(lab)).toBe(sha);
  });

  it("推上去之後查不到 GitHub：說已經推了，算沒驗到", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    writeFileSync(join(lab.dir, "gh-fail"), "");
    const { code, out } = await push(lab, ...REVIEWED, "--push");

    expect(out).toContain(`推上去的提交：${sha}`);
    expect(out).toContain("已經推上 main");
    expect(code).toBe(2);
    expect(remoteMain(lab)).toBe(sha);
  });

  it("--watch 只等 GitHub 結果：不合併、不檢查、不推", async () => {
    const lab = makeLab();
    const sha = commit(lab, lab.work, { "tests/unit/b.test.ts": "// 新\n" }, "test: 加一條");
    commit(lab, lab.other, { "docs/theirs.md": "別人的\n" }, "docs: 別人的");
    git(lab, lab.other, "push", "-q", "origin", "main");
    const remoteBefore = remoteMain(lab);
    const { code, out } = await push(lab, "--watch", sha);

    expect(out).toContain("GitHub：通過");
    expect(code).toBe(0);
    expect(read(lab, "gh-calls")).toContain(`head_sha=${sha}`);
    expect(read(lab, "check-calls")).toBe("");
    expect(git(lab, lab.work, "rev-parse", "HEAD")).toBe(sha);
    expect(remoteMain(lab)).toBe(remoteBefore);
  });

  it("--watch 給了不存在的提交編號：停，不說已經推了", async () => {
    const lab = makeLab();
    const { code, out } = await push(lab, "--watch", "0123456789abcdef");

    expect(out).toContain("本機找不到提交 0123456789abcdef");
    expect(out).not.toContain("已經推上 main");
    expect(code).toBe(3);
    expect(read(lab, "gh-calls")).toBe("");
  });
});
