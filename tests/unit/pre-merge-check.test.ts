import { execFileSync, spawnSync } from "node:child_process";
import { chmodSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterAll, describe, expect, it } from "vitest";
import { STEPS, selectGroups } from "../../scripts/pre-merge-check.mjs";

const groupsFor = (...files: string[]) => [...selectGroups(files).keys()].sort();
const all = ["Android", "Rust", "iPhone", "桌面前端"].sort();

const cases: [string, string[]][] = [
  ["docs/development-process.md", []],
  ["README.md", []],
  [".claude/settings.json", []],
  ["android/README.md", ["Android"]],
  [".github/workflows/android.yml", ["Android", "桌面前端"]],
  [".github/workflows/ios.yml", ["iPhone", "桌面前端"]],
  ["ios/project.yml", ["iPhone", "桌面前端"]],
  ["docs/demos/ios-keyboard/v2.html", ["iPhone"]],
  ["ios/Shared/SyncBundle.swift", ["iPhone"]],
  ["android/app/build.gradle.kts", ["Android", "Android 模擬器"]],
  ["android/app/src/main/java/tw/jackle/sayit/ime/ProcessRecording.kt", ["Android", "Android 模擬器"]],
  ["android/app/src/androidTest/java/tw/jackle/sayit/e2e/ImeE2eTest.kt", ["Android", "Android 模擬器"]],
  ["scripts/prepare-android-opencc.mjs", ["Android", "Android 模擬器"]],
  ["scripts/test-android-emulator.sh", ["Android 模擬器", "桌面前端"]],
  ["scripts/android-emulator-result.mjs", ["Android 模擬器", "桌面前端"]],
  ["src/stores/useVoiceFlowStore.ts", ["Android", "桌面前端"]],
  ["src/views/SettingsView.vue", ["桌面前端"]],
  ["src-tauri/src/lib.rs", ["Rust", "桌面前端"]],
  ["src-tauri/src/plugins/transcription/whisper_prompt.rs", ["Android", "Rust", "桌面前端"]],
  ["tests/fixtures/sync-v3.json", all],
  ["tests/fixtures/sync-ios/models.json", all],
  ["ios/Tests/Fixtures/opencc-golden.json", ["Android", "iPhone"]],
  ["scripts/prepare-ios-opencc.mjs", ["iPhone"]],
  ["scripts/test-ios-simulator.sh", ["iPhone", "桌面前端"]],
  ["scripts/test-ios-macos.sh", ["iPhone"]],
  ["package.json", ["Android", "iPhone", "桌面前端"]],
  ["pnpm-lock.yaml", ["Android", "iPhone", "桌面前端"]],
  ["pnpm-workspace.yaml", ["Android", "iPhone", "桌面前端"]],
  [".nvmrc", ["Android", "iPhone", "桌面前端"]],
];

describe("合併前檢查選組", () => {
  it.each(cases)("%s", (file, expected) => {
    expect(groupsFor(file)).toEqual([...expected].sort());
  });

  it("對不到規則的檔案全跑，多個檔案取聯集", () => {
    expect(groupsFor("沒見過的檔案.toml")).toEqual(all);
    expect(groupsFor("docs/a.md", "src/main.ts", "ios/project.yml")).toEqual(["iPhone", "桌面前端"].sort());
  });

  it("現有的每一支 hook 都會跑桌面前端", () => {
    const hooks = readdirSync(".claude/hooks");
    expect(hooks.length).toBeGreaterThan(0);
    for (const name of hooks) expect(groupsFor(`.claude/hooks/${name}`), name).toEqual(["桌面前端"]);
  });

  it("改合併前檢查自己，連 Android 模擬器都跑", () => {
    expect(groupsFor("scripts/pre-merge-check.mjs")).toEqual([...all, "Android 模擬器"].sort());
  });

  it.each([["android.yml", "Android"], ["ios.yml", "iPhone"]])("%s 監看的路徑都會跑 %s", (name, group) => {
    const workflow = readFileSync(`.github/workflows/${name}`, "utf8");
    const [push, pullRequest] = workflow.split("  pull_request:").map(part =>
      [...part.matchAll(/^ {6}- "(.+)"$/gm)].map(([, path]) => path.replace("**", "x.kt")));
    expect(push.length).toBeGreaterThan(10);
    expect(pullRequest).toEqual(push);
    for (const path of push) expect(groupsFor(path), path).toContain(group);
  });

  it("要跑 iPhone 的檔案，ios.yml 都有監看", () => {
    const watched = [...readFileSync(".github/workflows/ios.yml", "utf8").matchAll(/^ {6}- "(.+)"$/gm)].map(([, path]) => path);
    const isWatched = (file: string) => watched.some(path => path.endsWith("**") ? file.startsWith(path.slice(0, -2)) : file === path);
    const files = cases.filter(([, groups]) => groups.includes("iPhone")).map(([file]) => file);
    expect(files.filter(file => !isWatched(file))).toEqual([]);
  });

  it("iOS 專案引用的根目錄資源都會跑 iPhone", () => {
    const project = readFileSync("ios/project.yml", "utf8");
    const paths = [...project.matchAll(/\.\.\/((?:tests|scripts)\/[\w./-]+|\.nvmrc)/g)].map(([, path]) => path);
    expect(new Set(paths).size).toBeGreaterThan(3);
    for (const path of paths) expect(groupsFor(path), path).toContain("iPhone");
  });

  // Android 這一組的 node 測試是照檔名一個一個列的，新加的檔沒列進去就永遠不會跑
  it("android/ 底下的 node 測試檔都列在 Android 這一組的 node --test 後面", () => {
    const listed = STEPS.Android.filter(([command, args]) => command === "node" && args[0] === "--test").flatMap(([, args]) => args);
    // 連子資料夾與還沒提交的新檔一起找，編譯產物不算
    const tests = execFileSync("git", ["ls-files", "--cached", "--others", "--exclude-standard", "android"], { encoding: "utf8" })
      .split("\n").filter(file => /\.test\.[cm]?js$/.test(file));
    expect(tests.length).toBeGreaterThan(0);
    for (const file of tests) expect(listed, file).toContain(file);
  });
});

describe.skipIf(process.platform === "win32")("合併前檢查的輸出", { timeout: 30_000 }, () => {
  const lab = realpathSync(mkdtempSync(join(tmpdir(), "sayit-pre-merge-")));
  afterAll(() => rmSync(lab, { recursive: true, force: true }));
  const env = {
    ...process.env, HOME: lab, GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null",
    GIT_AUTHOR_NAME: "Tester", GIT_AUTHOR_EMAIL: "tester@example.invalid",
    GIT_COMMITTER_NAME: "Tester", GIT_COMMITTER_EMAIL: "tester@example.invalid",
  };
  const git = (cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, env, encoding: "utf8" }).trim();

  it("只改文件：開頭與總結都印受檢的資料夾（家目錄印成 ~）與分支，結果是沒有需要跑的檢查", () => {
    const seed = join(lab, "seed");
    const work = join(lab, "work");
    mkdirSync(join(seed, "scripts"), { recursive: true });
    mkdirSync(join(seed, "docs"));
    writeFileSync(join(seed, ".nvmrc"), `${process.versions.node.split(".")[0]}\n`);
    writeFileSync(join(seed, "scripts/pre-merge-check.mjs"), readFileSync("scripts/pre-merge-check.mjs"));
    writeFileSync(join(seed, "docs/a.md"), "說明\n");
    git(seed, "init", "-q", "-b", "main");
    git(seed, "add", "-A");
    git(seed, "commit", "-q", "-m", "start");
    git(lab, "clone", "-q", seed, work);
    const base = git(work, "rev-parse", "HEAD");
    // 分支名每次都不一樣，寫死的名字不會剛好對上
    const branch = `card-${process.pid}`;
    git(work, "switch", "-q", "-c", branch);
    writeFileSync(join(work, "docs/a.md"), "說明改過\n");
    git(work, "commit", "-q", "-am", "docs");
    const head = git(work, "rev-parse", "HEAD");

    const { status, stdout } = spawnSync(process.execPath, ["scripts/pre-merge-check.mjs"], { cwd: work, env, encoding: "utf8" });
    const lines = stdout.trim().split("\n");
    const summary = lines.slice(lines.lastIndexOf("══ 合併前檢查 ══"));
    expect(lines[0]).toBe(`受檢位置：~/work，分支 ${branch}，提交 ${head}`);
    expect(summary).toContain(`受檢位置：~/work，分支 ${branch}`);
    // 推送指令會逐字比對「受檢版本」這一行、核對「比較基準」開頭的那一行，不能把別的資訊併進來
    expect(summary).toContain(`受檢版本：${head}`);
    expect(summary).toContain(`比較基準：${base}（與 origin/main 的共同祖先），改動 1 個檔`);
    expect(lines.at(-1)).toBe("結果：沒有需要跑的檢查");
    expect(status).toBe(0);
  });

  // 每一步都換成假的，只看模擬器那一步說「重跑才過」時，總結怎麼寫
  function runWithEmulatorStep(name: string, emulatorStep: string) {
    const seed = join(lab, `${name}-seed`);
    const work = join(lab, `${name}-work`);
    const put = (path: string, text: string) => {
      mkdirSync(join(seed, path, ".."), { recursive: true });
      writeFileSync(join(seed, path), text);
      chmodSync(join(seed, path), 0o755);
    };
    put(".nvmrc", `${process.versions.node.split(".")[0]}\n`);
    put("scripts/pre-merge-check.mjs", readFileSync("scripts/pre-merge-check.mjs", "utf8"));
    put("scripts/test-android-emulator.sh", emulatorStep);
    for (const tool of ["node_modules/.bin/vue-tsc", "node_modules/.bin/eslint", "node_modules/.bin/vitest", "bin/corepack"]) put(tool, "#!/bin/sh\nexit 0\n");
    git(seed, "init", "-q", "-b", "main");
    git(seed, "add", "-Af");
    git(seed, "commit", "-q", "-m", "start");
    git(lab, "clone", "-q", seed, work);
    writeFileSync(join(work, "scripts/test-android-emulator.sh"), `${emulatorStep}# 改過\n`);
    git(work, "commit", "-q", "-am", "change");
    const { status, stdout } = spawnSync(process.execPath, ["scripts/pre-merge-check.mjs"], {
      cwd: work, env: { ...env, PATH: `${work}/bin:${process.env.PATH}` }, encoding: "utf8",
    });
    const lines = stdout.trim().split("\n");
    return { status, summary: lines.slice(lines.lastIndexOf("══ 合併前檢查 ══")) };
  }

  it("模擬器有一條重跑才過：總結與結果那一行都寫出是哪一條", () => {
    const { status, summary } = runWithEmulatorStep("rerun", 'echo "a.B#c" >> "$SAYIT_RERUN_PASSED_FILE"\n');

    expect(summary).toContain("⚠️ 重跑才過：a.B#c（第一次沒過，紀錄的位置在上面的輸出）");
    expect(summary.at(-1)).toBe("結果：通過（有 1 條重跑才過：a.B#c）");
    expect(status).toBe(0);
  });

  it("沒有重跑：結果那一行只寫通過", () => {
    const { summary } = runWithEmulatorStep("clean", "exit 0\n");

    expect(summary.at(-1)).toBe("結果：通過");
    expect(summary.join("\n")).not.toContain("重跑才過");
  });
});
