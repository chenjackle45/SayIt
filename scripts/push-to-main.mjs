// 把檢查過的改動推上 main。在工作分支上、repo 裡執行：
//   node scripts/push-to-main.mjs --reviewed "<這筆怎麼審的>" [--approved "<誰在何時准的>"] [--push]
//   node scripts/push-to-main.mjs --watch <提交編號>      只等 GitHub 對 main 跑的檢查
// 任何一步不成立就停，停的時候什麼都沒推。沒給 --push 只跑到推送前，印出會推哪個提交。
// 結束碼：0 通過（或預覽完成）、1 已推但 GitHub 紅了、2 已推但 GitHub 沒驗到、3 停在推送前。
import { execFileSync, spawn } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { basename, join } from "node:path";

const USAGE = '用法：node scripts/push-to-main.mjs --reviewed "<這筆怎麼審的>" [--approved "<誰在何時准的>"] [--push]，或 --watch <提交編號>';

// 只改到這些的提交可以不問就推：測試、文件。對不到的一律要先問；不是文字的檔另外在 main 裡照 git 的判定擋。
const FREE = [
  /^(tests|src-tauri\/tests|android\/app\/src\/(test|androidTest)|ios\/Tests|docs)\//,
  /\.md$/,
];
// 上面對得到、但仍要先問的
const ASK = [
  // 「可以不問就推」的授權文字在這一份和 AGENTS.md 裡（AGENTS.md 由最後一條擋）
  /^docs\/development-process\.md$/,
  // 放在測試資料夾，但 ios/project.yml 把它們打包進 iPhone App 與鍵盤
  /^tests\/fixtures\/(sync-alignment\/prompts|sync-ios\/models)\.json$/,
  // iPhone 與 Android App 裡的隱私說明連到它
  /^PRIVACY\.md$/,
  // Android 裝置測試會刪掉裝置上的金鑰：「有真的金鑰就拒跑」的檢查，和守它的測試
  /^android\/app\/src\/androidTest\/(.*\/)?(OnboardingKeyImportE2eTest|E2eKeyGuardTest)\.kt$/,
  // SVG 是文字檔，git 不會把它當成非文字（那一種在 main 裡擋），但它是圖片：圖片一律先問。PDF 開頭可以整段是文字，git 也可能放過
  /\.(svg|pdf)$/i,
  // 這個檔決定 git 把哪些檔當成文字：放進可以不問的資料夾，就能叫 git 把圖片當成文字，躲過 main 裡的判定
  /(^|\/)\.gitattributes$/i,
  // 規則檔、工具設定、發版的第一步。規則檔放在子資料夾或檔名大小寫不同，工具照樣會讀；.github 底下的說明檔也算
  /(^|\/)(AGENTS|CLAUDE)\.md$|^CHANGELOG\.md$|(^|\/)\.(claude|agents)\/|^\.github\//i,
];
export const classify = path => (FREE.some(rule => rule.test(path)) && !ASK.some(rule => rule.test(path)) ? "free" : "ask");

// 從 git 的 patch 取出每個檔新增的行。只有內容區（@@ 之後）以 + 開頭的才算，所以開頭是 ++ 的內容不會被當成檔頭略過。
export function addedLines(patch) {
  const files = [];
  let inBody = false;
  for (const line of patch.split("\n")) {
    if (line.startsWith("diff --git ")) {
      files.push({ file: line.replace(/^diff --git a\/.* b\//, ""), lines: [] });
      inBody = false;
    } else if (line.startsWith("@@")) inBody = true;
    else if (inBody && line.startsWith("+")) files.at(-1).lines.push(line.slice(1));
  }
  return files.filter(({ lines }) => lines.length).map(({ file, lines }) => ({ file, text: lines.join("\n") }));
}

// Groq、OpenAI 與 Anthropic、Google、GitHub 的金鑰開頭，以及私鑰檔頭
const KEYS = [
  /gsk_[A-Za-z0-9]{40,}/,
  /(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]{32,}/,
  /AIza[0-9A-Za-z_-]{35}/,
  /gh[pousr]_[A-Za-z0-9]{36,}/,
  /github_pat_[A-Za-z0-9_]{22,}/,
  /-----BEGIN [A-Z ]*PRIVATE KEY-----/,
];
// 回傳命中的種類
export function scan(text, { home, words }) {
  const lower = text.toLowerCase();
  const hits = [];
  if (text.includes(home)) hits.push("家目錄路徑");
  if (KEYS.some(key => key.test(text))) hits.push("金鑰樣式");
  if (words.some(word => lower.includes(word.toLowerCase()))) hits.push("清單裡的字");
  return hits;
}

// runs：GitHub 對這個提交的每一次執行，各帶最新一次嘗試的 jobs。只看「推到 main」這個事件。
// 排不到機器時整次執行的 conclusion 也是 failure，所以要看到工作這一層：cancelled 而且沒分到機器才是排不到。
export function judge(runs) {
  const mine = runs.filter(run => run.event === "push" && run.head_branch === "main");
  const lines = [];
  let state = "pass";
  const note = (next, line) => {
    lines.push(`${next === "red" ? "❌" : "⚠️"} ${line}`);
    if (next === "red" || state === "pass") state = next;
  };
  for (const run of mine.filter(run => run.status === "completed")) {
    const workflow = basename(run.path);
    // 每個工作都過、整次卻沒成功：有工作沒建立起來（例：決定在哪些系統上跑的輸出是空的），不能當成不用跑
    if (run.conclusion !== "success" && run.jobs.every(job => job.conclusion === "success")) note("red", `${workflow}：${run.conclusion}，但沒有任何工作是紅的`);
    for (const job of run.jobs) {
      if (job.conclusion === "success") continue;
      if (job.conclusion === "skipped") note("unverified", `${workflow} ${job.name}：被略過`);
      else if (job.conclusion === "cancelled" && !job.runner_id) note("unverified", `${workflow} ${job.name}：排不到機器`);
      else note("red", `${workflow} ${job.name}：${job.conclusion}`);
    }
  }
  // 已經有紅的就不用等：其他流程還在排隊或還沒出現，結果也不會變
  if (state !== "red") {
    if (!mine.some(run => run.path === ".github/workflows/ci.yml")) return { state: "pending", lines: ["還沒看到 ci.yml 對這個提交的紀錄"] };
    if (mine.some(run => run.status !== "completed")) return { state: "pending", lines: ["檢查還在跑"] };
  }
  return { state, lines };
}

// 主線的 ci.yml 平常 3 到 13 分鐘跑完，排不到機器時 GitHub 等 15 分鐘後自己取消
export async function waitForGitHub({ query, sleep, now, log, limitMs = 25 * 60_000, everyMs = 30_000 }) {
  const start = now();
  for (;;) {
    const result = judge(await query());
    if (result.state !== "pending") return result;
    if (now() - start >= limitMs) return { state: "unverified", lines: [`⚠️ 等了 ${Math.round(limitMs / 60_000)} 分鐘：${result.lines[0]}`] };
    log(result.lines[0]);
    await sleep(everyMs);
  }
}

const git = (...args) => execFileSync("git", args, { encoding: "utf8", maxBuffer: 1 << 28 }).trim();
const gitWorks = (...args) => {
  try {
    git(...args);
    return true;
  } catch {
    return false;
  }
};
const stop = message => {
  throw new Error(message);
};
let pushed = false;

function parse(args) {
  const options = {};
  for (let index = 0; index < args.length; index += 1) {
    const name = args[index].replace(/^--/, "");
    if (name === "push") options.push = true;
    else if (["reviewed", "approved", "watch"].includes(name) && args[index + 1]) options[name] = args[++index];
    else stop(USAGE);
  }
  return options;
}

const github = path => JSON.parse(execFileSync("gh", ["api", path], { encoding: "utf8", maxBuffer: 1 << 26 }));
async function watch(sha) {
  const { state, lines } = await waitForGitHub({
    query: async () => github(`repos/{owner}/{repo}/actions/runs?head_sha=${sha}&per_page=100`).workflow_runs
      .map(run => ({ ...run, jobs: github(`repos/{owner}/{repo}/actions/runs/${run.id}/jobs?per_page=100`).jobs })),
    sleep: ms => new Promise(resolve => { setTimeout(resolve, ms); }),
    now: Date.now,
    log: line => console.log(`等 GitHub：${line}`),
  });
  for (const line of lines) console.log(line);
  console.log(`GitHub：${{ pass: "通過", red: "紅了", unverified: "沒驗到" }[state]}`);
  process.exitCode = { pass: 0, red: 1, unverified: 2 }[state];
}

// 邊印邊收：合併前檢查要跑很久，結尾那幾行等一下要核對
const runCheck = () => new Promise(resolve => {
  let out = "";
  const child = spawn(process.execPath, ["scripts/pre-merge-check.mjs"], { stdio: ["inherit", "pipe", "inherit"] });
  child.stdout.on("data", chunk => {
    process.stdout.write(chunk);
    out += chunk;
  });
  child.on("close", code => resolve({ code, out }));
});

async function main() {
  const options = parse(process.argv.slice(2));
  process.chdir(git("rev-parse", "--show-toplevel"));
  if (options.watch) {
    // 編號要先在本機認得出來，才談得上「已經推上去」
    if (!gitWorks("rev-parse", "--verify", "--quiet", `${options.watch}^{commit}`)) stop(`本機找不到提交 ${options.watch}。剛推上去的話先 git fetch`);
    pushed = true;
    return watch(git("rev-parse", `${options.watch}^{commit}`));
  }
  if (!options.reviewed) stop(USAGE);
  // 不分大小寫的磁碟上，MAIN 和 main 是同一條分支
  if (git("branch", "--show-current").toLowerCase() === "main") stop("目前在 main，請在工作分支上執行");
  if (git("status", "--porcelain", "--untracked-files=all")) stop("工作目錄有沒提交的改動或沒追蹤的檔，請先提交或清掉");

  // 明寫來源與目的：本機的 fetch 設定不追 main 時，git fetch origin main 不會更新 origin/main
  if (!gitWorks("fetch", "origin", "+refs/heads/main:refs/remotes/origin/main")) stop("抓不到最新的 main");
  // 寫完整的名稱：本機有一條也叫 origin/main 的分支時，短的寫法會拿到那一條
  const REMOTE_MAIN = "refs/remotes/origin/main";
  if (!gitWorks("merge-base", "--is-ancestor", REMOTE_MAIN, "HEAD") && !gitWorks("merge", "--no-edit", REMOTE_MAIN)) {
    gitWorks("merge", "--abort");
    stop("併最新的 main 有衝突，已還原成併之前的樣子。請先自己併好再執行");
  }
  // 之後每一步都針對這兩個編號，不看 HEAD 也不看分支名
  const sha = git("rev-parse", "HEAD");
  const main = git("rev-parse", REMOTE_MAIN);
  const commits = git("rev-list", "--reverse", `${main}..${sha}`).split("\n").filter(Boolean);
  if (!commits.length) stop("沒有要推的提交");
  const octopus = git("rev-list", "--min-parents=3", `${main}..${sha}`).split("\n").filter(Boolean);
  if (octopus.length) stop(`有合併提交一次併了三條以上的分支（${octopus.map(commit => commit.slice(0, 7)).join("、")}），git 給不出它自己多改的部分，掃不到。請改成一次併一條`);

  // 逐筆提交看，不只看最後的差異：中途改到又改回去的，推上去之後歷史裡讀得到。合併提交只算它自己多改的部分
  // 內容照位元組取回（latin1：一個字元一個位元組），要用的時候才解碼。不上色：git 設定成一律上色時，色碼會讓下面認不出檔頭
  const show = (commit, ...args) => execFileSync("git", ["-c", "core.quotePath=false", "show", "--no-color", "--no-renames", "--diff-merges=remerge", "--format=", ...args, commit], { encoding: "latin1", maxBuffer: 1 << 28 });
  const utf8 = text => Buffer.from(text, "latin1").toString("utf8");
  // Windows 存成「Unicode」的文字檔是 UTF-16：再照它讀兩次（起點差一個位元組），裡面的中文才比得到
  const readings = text => [utf8(text), ...[0, 1].map(skip => Buffer.from(text, "latin1").subarray(skip).toString("utf16le"))];
  const changes = commits.map(commit => ({ commit, files: utf8(show(commit, "--name-only", "-z")).split("\0").filter(Boolean) }));
  // 圖片、錄音這類不是文字的檔，下面的掃描讀不懂：放在哪個資料夾都要先問。照 git 的判定，--numstat 對它們印的是 -
  const notText = new Set(commits.flatMap(commit => utf8(show(commit, "--numstat", "-z")).split("\0").filter(row => row.startsWith("-\t-\t")).map(row => row.slice(4))));
  const ask = [...new Set(changes.flatMap(({ files }) => files))].filter(file => classify(file) === "ask" || notText.has(file)).map(file => (notText.has(file) ? `${file}（git 當成非文字檔）` : file));
  if (ask.length && !options.approved) stop(`這筆要先問。改到的檔不在「可以不問就推」的名單裡：\n${ask.map(file => `  ${file}`).join("\n")}\n問過之後加上 --approved "<誰在何時准的>" 再執行`);

  // 少了清單，掃描會什麼都沒比對就回報通過
  const wordsFile = join(homedir(), ".config/sayit/private-words.txt");
  const words = existsSync(wordsFile) ? readFileSync(wordsFile, "utf8").split("\n").map(word => word.trim()).filter(Boolean) : [];
  if (!words.length) stop(`找不到不該公開的名稱清單，或清單裡沒有字：${wordsFile}（一行一個）`);
  const leaks = [];
  for (const { commit, files } of changes) {
    const parts = [
      ...addedLines(show(commit, "--text", "-U0")).map(({ file, text }) => [utf8(file), readings(text)]),
      ["檔名", [files.join("\n")]],
      ["提交訊息", [git("show", "-s", "--format=%B", commit)]],
      ["作者或提交者", [git("show", "-s", "--format=%an%n%ae%n%cn%n%ce", commit)]],
    ];
    for (const [where, texts] of parts) for (const text of texts) for (const kind of scan(text, { home: homedir(), words })) leaks.push(`  ${commit.slice(0, 7)} ${where}：${kind}`);
  }
  if (leaks.length) stop(`有不該公開的內容：\n${leaks.join("\n")}`);

  const check = await runCheck();
  const summary = check.out.slice(check.out.lastIndexOf("══ 合併前檢查 ══")).split("\n");
  if (check.code !== 0) stop("合併前檢查沒過");
  if (!summary.includes(`受檢版本：${sha}`)) stop(`合併前檢查驗的不是 ${sha}，或含未提交變更`);
  if (!summary.some(line => line.startsWith(`比較基準：${main}（`))) stop(`合併前檢查的比較基準不是最新的 main（${main}）`);
  // 檢查先讀版本、後看檔案：中間工作目錄被切走，它印的編號還是對的，驗的卻是別的內容
  if (git("rev-parse", "HEAD") !== sha) stop(`檢查期間工作目錄被切到別的提交，驗的不一定是 ${sha}。切回來再執行`);

  if (!options.push) {
    console.log(`\n檢查都過了。沒給 --push，所以沒推。\n會推：${sha}\n現在的 main：${main}`);
    return undefined;
  }
  // 不帶 tag：git 設定開著 push.followTags 時，只推 main 也會把指到這個提交的 tag 帶上去，可能觸發發版
  let result = "";
  try {
    result = git("push", "--porcelain", "--no-follow-tags", "origin", `${sha}:refs/heads/main`);
  } catch {
    stop("推送沒成功（見上面 git 的訊息）。如果是 main 變了，重新執行這支指令");
  }
  // 開頭是 = 的那一行：遠端本來就是這個提交，git 回成功但什麼都沒推
  if (result.split("\n").some(line => line.startsWith("="))) stop(`遠端的 main 已經是 ${sha}：檢查期間別人先推了同一個提交。要看 GitHub 的結果用 --watch`);
  pushed = true;
  console.log(`\n══ 已推上 main ══
原本的 main：${main}
推上去的提交：${sha}
${git("log", "--format=  %h %s", `${main}..${sha}`)}
合併前檢查沒驗到的：
${summary.filter(line => line.includes("未測")).map(line => `  ${line}`).join("\n")}
怎麼審的：${options.reviewed}${options.approved ? `\n誰准的：${options.approved}` : ""}
要退回（main 沒有再前進時適用，做完內容等於原本的 main）：
  git fetch origin +refs/heads/main:refs/remotes/origin/main
  git switch -c revert-${sha.slice(0, 7)} origin/main
  git restore --source=${main} --staged --worktree -- :/
  git commit -m "revert: 回到 ${main.slice(0, 7)}"
再用這支指令把這個分支推上去。\n`);
  return watch(sha);
}

// 不用 import.meta.main：舊版 Node 沒有它，會什麼都沒跑就回傳成功
if (basename(process.argv[1] ?? "") === "push-to-main.mjs") {
  main().catch(error => {
    console.error(`\n❌ ${error.message}`);
    if (pushed) console.error("已經推上 main，GitHub 的結果沒驗到。稍後用 --watch <提交編號> 再查一次");
    else console.error("沒推。");
    process.exitCode = pushed ? 2 : 3;
  });
}
