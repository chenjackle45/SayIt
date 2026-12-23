import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { selectGroups } from "../../scripts/pre-merge-check.mjs";

const groupsFor = (...files: string[]) => [...selectGroups(files).keys()].sort();
const all = ["Android", "Rust", "iPhone", "桌面前端"].sort();

const cases: [string, string[]][] = [
  ["docs/development-process.md", []],
  ["README.md", []],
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
  ["scripts/test-ios-simulator.sh", ["iPhone"]],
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
});
