// @vitest-environment node
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";

const SCRIPT = resolve("scripts/ci-rust-os.mjs");
const BOTH = 'os=["macos-latest","windows-latest"]';
const WINDOWS_ONLY = 'os=["windows-latest"]';
let repo: string;
let base: string;

const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=t", "-c", "user.email=t@example.com", ...args], { cwd: repo, encoding: "utf8" }).trim();
const write = (path: string, text: string) => {
  mkdirSync(dirname(join(repo, path)), { recursive: true });
  writeFileSync(join(repo, path), text);
};
const commit = () => { git("add", "-A"); git("commit", "-qm", "test"); return git("rev-parse", "HEAD"); };
const pick = (from: string) => execFileSync(process.execPath, [SCRIPT, from], { cwd: repo, encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();

beforeEach(() => {
  repo = mkdtempSync(join(tmpdir(), "ci-rust-os-"));
  git("init", "-q");
  write("src-tauri/src/a.rs", "fn a() {}\n");
  write("docs/a.md", "說明\n");
  base = commit();
});
afterEach(() => rmSync(repo, { recursive: true, force: true }));

describe("GitHub 的 Rust 檢查要在哪些系統上跑", () => {
  it.each([
    "src-tauri/src/a.rs", "src-tauri/Cargo.toml", "src-tauri/Cargo.lock", "src-tauri/tauri.conf.json",
    "rust-toolchain.toml", ".github/workflows/ci.yml", "tests/fixtures/sync-v3.json",
  ])("改到 %s：Mac 與 Windows 都跑", path => {
    write(path, "改過\n");
    commit();
    expect(pick(base)).toBe(BOTH);
  });

  it.each(["docs/a.md", "src/App.vue", "ios/App/Foo.swift", "android/app/Foo.kt", "tests/unit/a.test.ts"])("只改 %s：只跑 Windows", path => {
    write(path, "改過\n");
    commit();
    expect(pick(base)).toBe(WINDOWS_ONLY);
  });

  it("一次推好幾筆，只有中間那筆改到 Rust：Mac 照跑", () => {
    write("docs/a.md", "一\n"); commit();
    write("src-tauri/src/a.rs", "fn b() {}\n"); commit();
    write("docs/a.md", "二\n"); commit();
    expect(pick(base)).toBe(BOTH);
  });

  it("把 Rust 檔搬到別的資料夾：Mac 照跑", () => {
    renameSync(join(repo, "src-tauri/src/a.rs"), join(repo, "docs/a.rs"));
    commit();
    expect(pick(base)).toBe(BOTH);
  });

  it("GitHub 給的舊提交不存在：比不出來，Mac 照跑", () => {
    write("docs/a.md", "改過\n");
    commit();
    expect(pick("0".repeat(40))).toBe(BOTH);
  });
});

it("ci.yml 真的照這支腳本的輸出決定系統，腳本失敗時不會被管線蓋掉", () => {
  const workflow = readFileSync(".github/workflows/ci.yml", "utf8");
  expect(workflow).toContain('run: node scripts/ci-rust-os.mjs "$BASE" >> "$GITHUB_OUTPUT"');
  expect(workflow).toContain("os: ${{ steps.pick.outputs.os }}");
  expect(workflow).toContain("os: ${{ fromJSON(needs.rust-os.outputs.os) }}");
  expect(workflow).toContain("runs-on: ${{ matrix.os }}");
});
