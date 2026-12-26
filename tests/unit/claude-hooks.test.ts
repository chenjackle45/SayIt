import { execFileSync, spawnSync } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { afterAll, describe, expect, it } from "vitest";

// 改檔後自動檢查的三支 hook。約定：工具失敗就回結束碼 2、訊息寫到 stderr（這樣 AI 才看得到）；通過就不出聲、回 0。
const HOOKS = resolve(".claude/hooks");

// 假的 eslint（經 npx）與 rustfmt：記下自己被叫過，訊息寫到 stderr（真的 rustfmt 就是這樣），照 FAKE_EXIT 結束
const FAKE_TOOL = [
  "#!/bin/sh",
  'echo "$(basename "$0") $*" >> "$LAB/calls.log"',
  'echo "假工具輸出：$(basename "$0") 找到問題" >&2',
  'exit "${FAKE_EXIT:-0}"',
  "",
].join("\n");
// 假的 vue-tsc：所在的那一份有 broken 這個檔才報錯，訊息帶那一份的資料夾名
const FAKE_VUE_TSC = [
  "#!/bin/sh",
  'echo "vue-tsc $*" >> "$LAB/calls.log"',
  "[ -f broken ] || exit 0",
  'echo "$(basename "$PWD")/src/a.ts(1,1): error TS0000: 假的型別錯"',
  "exit 1",
  "",
].join("\n");

describe.skipIf(process.platform === "win32")("改檔後自動檢查的 hook", { timeout: 30_000 }, () => {
  const lab = realpathSync(mkdtempSync(join(tmpdir(), "sayit-hooks-")));
  afterAll(() => rmSync(lab, { recursive: true, force: true }));
  const env = {
    ...process.env, PATH: `${lab}/bin:${process.env.PATH}`, LAB: lab,
    GIT_CONFIG_NOSYSTEM: "1", GIT_CONFIG_GLOBAL: "/dev/null",
    GIT_AUTHOR_NAME: "Tester", GIT_AUTHOR_EMAIL: "tester@example.invalid",
    GIT_COMMITTER_NAME: "Tester", GIT_COMMITTER_EMAIL: "tester@example.invalid",
  };
  const git = (cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, env });
  const executable = (path: string, body: string) => {
    mkdirSync(resolve(path, ".."), { recursive: true });
    writeFileSync(path, body);
    chmodSync(path, 0o755);
  };
  const sources = (tree: string) => {
    mkdirSync(join(tree, "src"), { recursive: true });
    for (const name of ["a.ts", "a.vue", "a.rs"]) writeFileSync(join(tree, "src", name), "");
  };

  // main：開對話的資料夾，hook 都從這裡啟動。card：同一個 repo 的 worktree，有裝套件。fresh：剛開的 worktree，還沒裝套件。
  // other：另一個 repo。plain：不在任何 repo 裡。
  const main = join(lab, "main");
  const card = join(main, ".claude/worktrees/card");
  const fresh = join(main, ".claude/worktrees/fresh");
  const other = join(lab, "other");
  const plain = join(lab, "plain");
  for (const name of ["npx", "rustfmt"]) executable(join(lab, "bin", name), FAKE_TOOL);
  for (const repo of [main, other]) {
    mkdirSync(repo);
    git(repo, "init", "-q", "-b", "main");
    git(repo, "commit", "-q", "--allow-empty", "-m", "start");
  }
  for (const tree of [card, fresh]) git(main, "worktree", "add", "-q", tree);
  for (const tree of [main, card, fresh, other, plain]) sources(tree);
  for (const tree of [main, card, other]) executable(join(tree, "node_modules/.bin/vue-tsc"), FAKE_VUE_TSC);

  const setBroken = (tree: string, broken: boolean) => {
    if (broken) writeFileSync(join(tree, "broken"), "");
    else rmSync(join(tree, "broken"), { force: true });
  };
  const run = (hook: string, file: string, fakeExit = 0) => {
    const log = join(lab, "calls.log");
    rmSync(log, { force: true });
    const { status, stdout, stderr } = spawnSync("bash", [join(HOOKS, hook)], {
      cwd: main, encoding: "utf8", env: { ...env, FAKE_EXIT: String(fakeExit) },
      input: JSON.stringify({ tool_name: "Edit", tool_input: { file_path: file } }),
    });
    return { status, stdout, stderr, calls: existsSync(log) ? readFileSync(log, "utf8") : "" };
  };
  const silent = { status: 0, stdout: "", stderr: "", calls: "" };

  describe("typecheck.sh", () => {
    it("主資料夾有型別錯、worktree 沒有：改 worktree 的檔不報，改主資料夾的檔才報", () => {
      setBroken(main, true);
      setBroken(card, false);
      expect(run("typecheck.sh", join(card, "src/a.ts"))).toMatchObject({ status: 0, stdout: "", stderr: "" });
      const result = run("typecheck.sh", join(main, "src/a.ts"));
      expect(result.status).toBe(2);
      expect(result.stderr).toContain("main/src/a.ts(1,1): error TS0000");
    });

    it.each(["a.ts", "a.vue"])("worktree 有型別錯、主資料夾沒有：改 worktree 的 %s 會報，改主資料夾的檔不報", name => {
      setBroken(main, false);
      setBroken(card, true);
      const result = run("typecheck.sh", join(card, "src", name));
      expect(result.status).toBe(2);
      expect(result.stderr).toContain("card/src/a.ts(1,1): error TS0000");
      expect(result.stderr).not.toContain("main/src/a.ts");
      expect(run("typecheck.sh", join(main, "src/a.ts"))).toMatchObject({ status: 0, stdout: "", stderr: "" });
    });

    it("那一份還沒裝套件：只印一行要先裝套件，不叫 npx 去下載，也不拿別份的 vue-tsc 來跑", () => {
      setBroken(main, true);
      const result = run("typecheck.sh", join(fresh, "src/a.ts"));
      expect(result.status).toBe(2);
      expect(result.stderr.trim().split("\n")).toHaveLength(1);
      expect(result.stderr).toContain("pnpm install");
      expect(result.calls).toBe("");
    });

    it.each([["另一個 repo", other], ["不在任何 repo 裡", plain]])("%s的檔不檢查", (_, tree) => {
      setBroken(main, true);
      setBroken(other, true);
      expect(run("typecheck.sh", join(tree, "src/a.ts"))).toEqual(silent);
    });
  });

  describe("eslint.sh", () => {
    it.each(["a.ts", "a.vue"])("eslint 對 %s 失敗：回 2，訊息在 stderr", name => {
      const result = run("eslint.sh", join(card, "src", name), 1);
      expect(result.status).toBe(2);
      expect(result.stderr).toContain("假工具輸出：npx 找到問題");
      for (const part of ["eslint", "--fix", join(card, "src", name)]) expect(result.calls).toContain(part);
    });

    it("eslint 通過：回 0，不出聲", () => {
      expect(run("eslint.sh", join(card, "src/a.ts"))).toMatchObject({ status: 0, stdout: "", stderr: "" });
    });

    it.each([["另一個 repo", other], ["不在任何 repo 裡", plain]])("%s的檔不檢查", (_, tree) => {
      expect(run("eslint.sh", join(tree, "src/a.ts"), 1)).toEqual(silent);
    });
  });

  describe("rustfmt.sh", () => {
    it("rustfmt 失敗：回 2，訊息在 stderr", () => {
      const result = run("rustfmt.sh", join(card, "src/a.rs"), 1);
      expect(result.status).toBe(2);
      expect(result.stderr).toContain("假工具輸出：rustfmt 找到問題");
    });

    it("rustfmt 通過：回 0，不出聲", () => {
      expect(run("rustfmt.sh", join(card, "src/a.rs"))).toMatchObject({ status: 0, stdout: "", stderr: "" });
    });

    // 單獨叫 rustfmt 預設照 2015 版解析，專案裡的 async fn 會被當成語法錯
    it("照 Cargo.toml 的 Rust 版本叫 rustfmt", () => {
      const edition = /^edition = "(\d+)"$/m.exec(readFileSync("src-tauri/Cargo.toml", "utf8"))?.[1];
      expect(edition).toBeDefined();
      expect(run("rustfmt.sh", join(card, "src/a.rs")).calls).toContain(`--edition ${edition} `);
    });
  });
});
