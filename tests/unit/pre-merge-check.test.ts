import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { selectGroups } from "../../scripts/pre-merge-check.mjs";

const groupsFor = (...files: string[]) => [...selectGroups(files).keys()].sort();
const all = ["Android", "Rust", "iPhone", "桌面前端"].sort();

describe("合併前檢查選組", () => {
  it.each([
    ["docs/development-process.md", []],
    ["README.md", []],
    ["android/README.md", ["Android"]],
    [".github/workflows/android.yml", ["Android", "桌面前端"]],
    ["ios/project.yml", ["iPhone", "桌面前端"]],
    ["docs/demos/ios-keyboard/v2.html", ["iPhone"]],
    ["ios/Shared/SyncBundle.swift", ["iPhone"]],
    ["android/app/build.gradle.kts", ["Android"]],
    ["src/views/SettingsView.vue", ["桌面前端"]],
    ["src-tauri/src/lib.rs", ["Rust", "桌面前端"]],
    ["src-tauri/src/plugins/transcription/whisper_prompt.rs", ["Android", "Rust", "桌面前端"]],
    ["tests/fixtures/sync-v3.json", all],
    ["ios/Tests/Fixtures/opencc-golden.json", ["Android", "iPhone"]],
    ["scripts/prepare-ios-opencc.mjs", ["iPhone"]],
    ["pnpm-lock.yaml", ["Android", "iPhone", "桌面前端"]],
  ])("%s", (file, expected) => {
    expect(groupsFor(file)).toEqual([...expected].sort());
  });

  it("對不到規則的檔案全跑，多個檔案取聯集", () => {
    expect(groupsFor("沒見過的檔案.toml")).toEqual(all);
    expect(groupsFor("docs/a.md", "src/main.ts", "ios/project.yml")).toEqual(["iPhone", "桌面前端"].sort());
  });

  it("android.yml 監看的路徑都會跑 Android", () => {
    const workflow = readFileSync(".github/workflows/android.yml", "utf8");
    const paths = [...workflow.matchAll(/^ {6}- "(.+)"$/gm)].map(([, path]) => path.replace("**", "x.kt"));
    expect(paths.length).toBeGreaterThan(10);
    for (const path of paths) expect(groupsFor(path), path).toContain("Android");
  });

  it("iOS 專案引用的根目錄資源都會跑 iPhone", () => {
    const project = readFileSync("ios/project.yml", "utf8");
    const paths = [...project.matchAll(/\.\.\/((?:tests|scripts)\/[\w./-]+|\.nvmrc)/g)].map(([, path]) => path);
    expect(new Set(paths).size).toBeGreaterThan(3);
    for (const path of paths) expect(groupsFor(path), path).toContain("iPhone");
  });
});
