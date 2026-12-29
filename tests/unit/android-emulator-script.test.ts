import { type ChildProcess, spawn, spawnSync } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { KNOWN_SKIPS } from "../../scripts/android-emulator-result.mjs";
import { afterAll, describe, expect, it, vi } from "vitest";

// 用假的 adb、假的模擬器、假的 lsof 和假的 gradlew 跑真的 scripts/test-android-emulator.sh，不碰任何裝置。
// 假 adb 把每一次呼叫記下來。要驗的是：什麼情況下，腳本對那個序號下了哪些指令、有沒有收乾淨。
const SERIAL = "-s emulator-5584";
const BOOT = `${SERIAL} shell getprop sys.boot_completed`;
const AVD_NAME = `${SERIAL} shell getprop ro.boot.qemu.avd_name`;
const INSTALL_APP = `${SERIAL} install -r -t android/app/build/outputs/apk/debug/app-debug.apk`;
const INSTALL_TESTS = `${SERIAL} install -r -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`;
const LOGCAT = `${SERIAL} logcat -v threadtime -T 1`;
const RUN_TESTS = `${SERIAL} shell am instrument -w -r tw.jackle.sayit.test/androidx.test.runner.AndroidJUnitRunner`;

// 99999 代表「不是這支腳本啟動的行程」
const FAKE_EMULATOR = `#!/bin/sh
if [ "$1" = -list-avds ]; then cat "$LAB/avds"; exit 0; fi
echo "$$" > "$LAB/emulator-pid"
if [ -f "$LAB/leaves-daemon" ]; then sleep 20 >/dev/null 2>&1 & fi
echo "假的模擬器輸出"
case "$(cat "$LAB/emulator-mode")" in
  dies) exit 1 ;;
  port-taken) echo 99999 > "$LAB/port-5584"; echo 99999 > "$LAB/port-5585"; sleep 1; exit 1 ;;
  ignores-term) trap '' TERM ;;
  *) trap 'echo 1 > "$LAB/asked-to-stop"; exit 0' TERM ;;
esac
echo "$$" > "$LAB/port-5584"; echo "$$" > "$LAB/port-5585"
while :; do sleep 0.1; done
`;
const FAKE_LSOF = `#!/bin/sh
cat "$LAB/port-\${2##*:}" 2>/dev/null
exit 0
`;
const FAKE_ADB = `#!/bin/sh
echo "$*" >> "$LAB/calls"
if [ "$1" = devices ]; then cat "$LAB/devices"; exit 0; fi
[ "$1" = -s ] && [ "$2" = emulator-5584 ] || exit 90
shift 2
case "$*" in
  "shell getprop sys.boot_completed")
    for port in $(cat "$LAB/swap-after-boot" 2>/dev/null); do echo 99999 > "$LAB/port-$port"; done
    cat "$LAB/boot" ;;
  "shell getprop ro.boot.qemu.avd_name") cat "$LAB/avd-name" ;;
  install*)
    if [ -f "$LAB/leaves-daemon" ]; then sleep 20 >/dev/null 2>&1 & fi
    count=$(($(cat "$LAB/installs" 2>/dev/null || echo 0) + 1)); echo "$count" > "$LAB/installs"
    if [ "$count" = "$(cat "$LAB/fail-install")" ]; then
      echo "Performing Streamed Install"; echo "adb: failed to install: Failure [INSTALL_FAILED_INSUFFICIENT_STORAGE]"; exit 1
    fi
    echo "Performing Streamed Install"; echo Success ;;
  "logcat -v threadtime -T 1") if [ -f "$LAB/leaves-daemon" ]; then sleep 20 >/dev/null 2>&1 & fi
    echo "$$" > "$LAB/logcat-pid"; sleep "$(cat "$LAB/logcat-delay")"; echo "假的模擬器紀錄"; exec sleep 60 ;;
  "shell am instrument -w -r -e class "*) cat "$LAB/rerun-output"; exit 0 ;;
  "shell am instrument"*) cat "$LAB/instrument-output"; exit "$(cat "$LAB/instrument-exit")" ;;
  *) exit 91 ;;
esac
`;
// 真的判讀程式另外有測試；這裡只記下腳本交給它什麼
const FAKE_JUDGE = `import { readFileSync, writeFileSync } from "node:fs";
const [file, exitCode] = process.argv.slice(2);
if (file === "--rerunnable") process.exit(0);
writeFileSync("judge-called", JSON.stringify({ output: readFileSync(file, "utf8"), exitCode }));
process.exitCode = Number(readFileSync("judge-exit", "utf8"));
`;

const labs: string[] = [];
afterAll(() => labs.forEach(lab => rmSync(lab, { recursive: true, force: true })));

function makeLab(overrides: Record<string, string> = {}) {
  const lab = mkdtempSync(join(tmpdir(), "sayit-emulator-script-"));
  labs.push(lab);
  const put = (path: string, text: string, executable = false) => {
    mkdirSync(dirname(join(lab, path)), { recursive: true });
    writeFileSync(join(lab, path), text);
    if (executable) chmodSync(join(lab, path), 0o755);
  };
  // 鎖改放進這次的暫存資料夾，才不會撞到同一台電腦上真的在跑的那一份
  const script = readFileSync("scripts/test-android-emulator.sh", "utf8");
  const relocated = script.replace('LOCK="/tmp/', `LOCK="${lab}/`);
  expect(relocated).not.toBe(script);
  put("scripts/test-android-emulator.sh", relocated);
  put("scripts/prepare-android-opencc.mjs", "");
  put("scripts/android-emulator-result.mjs", FAKE_JUDGE);
  put("android/gradlew", "#!/bin/sh\nexit 0\n", true);
  put("bin/lsof", FAKE_LSOF, true);
  put("sdk/platform-tools/adb", FAKE_ADB, true);
  put("sdk/emulator/emulator", FAKE_EMULATOR, true);
  const state: Record<string, string> = {
    avds: "sayit-api36\n",
    devices: "List of devices attached\n",
    "emulator-mode": "ok",
    boot: "1\n",
    "avd-name": "sayit-api36\n",
    "fail-install": "",
    "instrument-output": "假的測試輸出\n",
    "instrument-exit": "0",
    "logcat-delay": "0",
    "judge-exit": "0",
    calls: "",
    ...overrides,
  };
  for (const [name, text] of Object.entries(state)) put(name, text);
  return lab;
}

const lockOf = (lab: string) => `${lab}/sayit-android-emulator-5584.lock`;
const read = (lab: string, name: string) => readFileSync(join(lab, name), "utf8");
// 腳本把模擬器的輸出和測試的原始輸出放在暫存區的這個資料夾（鎖的名字是 -5584.lock，不會混到）
const keptOutput = (lab: string) => readdirSync(lab).filter(name => name.startsWith("sayit-android-emulator."));
const deviceCalls = (lab: string) => read(lab, "calls").split("\n").filter(line => line.startsWith("-s "));
function emulatorAlive(lab: string) {
  if (!existsSync(join(lab, "emulator-pid"))) return false;
  try {
    process.kill(Number(read(lab, "emulator-pid")), 0);
    return true;
  } catch {
    return false;
  }
}

function runScript(lab: string, { sdk = `${lab}/sdk`, interruptOnceListening = false, stopReadingOnceListening = false, onOutput = (_output: string, _child: ChildProcess): unknown => undefined } = {}) {
  return new Promise<{ status: number | null; output: string }>(resolve => {
    const child = spawn("bash", ["scripts/test-android-emulator.sh"], {
      cwd: lab,
      // HOME 也換掉，才不會去排這台電腦上真的測試執行器
      env: { ...process.env, HOME: lab, LAB: lab, ANDROID_HOME: sdk, PATH: `${lab}/bin:${process.env.PATH}`, TMPDIR: lab, SAYIT_RERUN_PASSED_FILE: `${lab}/rerun-passed` },
    });
    let output = "";
    child.stdout.on("data", chunk => {
      output += chunk;
      onOutput(output, child);
    });
    child.stderr.on("data", chunk => (output += chunk));
    if (interruptOnceListening || stopReadingOnceListening) {
      const timer = setInterval(() => {
        if (!existsSync(join(lab, "port-5585"))) return;
        clearInterval(timer);
        if (interruptOnceListening) child.kill("SIGTERM");
        else [child.stdout, child.stderr].forEach(stream => stream.destroy());
      }, 50);
      child.on("close", () => clearInterval(timer));
    }
    child.on("close", status => resolve({ status, output }));
  });
}

// 腳本結束後，鎖要收掉、自己開的模擬器要停掉。被強制停止的行程要等系統回收，所以等一下再看
async function expectCleanedUp(lab: string) {
  expect(existsSync(lockOf(lab))).toBe(false);
  await vi.waitFor(() => expect(emulatorAlive(lab)).toBe(false), 2000);
}
// 每一種「該停」的情況都要：結束碼 1、說出原因、收乾淨
async function expectStopped(lab: string, run: { status: number | null; output: string }, reason: string) {
  expect(run.output).toContain(`❌ ${reason}`);
  expect(run.status).toBe(1);
  await expectCleanedUp(lab);
}

describe.skipIf(process.platform === "win32")("scripts/test-android-emulator.sh", { concurrent: true, timeout: 30_000 }, () => {
  it("正常：只對自己的序號下指令，依序開機確認、核對映像、裝兩包、存紀錄、跑測試，把輸出和結束碼交給判讀", async () => {
    const lab = makeLab();
    const run = await runScript(lab);

    const calls = deviceCalls(lab);
    expect(calls.slice(0, 4)).toEqual([BOOT, AVD_NAME, INSTALL_APP, INSTALL_TESTS]);
    expect(calls.slice(4).sort()).toEqual([LOGCAT, RUN_TESTS].sort()); // 存紀錄在背景，先後不一定
    expect(JSON.parse(read(lab, "judge-called"))).toEqual({ output: "假的測試輸出\n", exitCode: "0" });
    expect(run.status).toBe(0);
    await expectCleanedUp(lab);
  });

  // 強制停止的模擬器來不及刪暫存檔，實測每次留下約 220 MB
  it("收尾先請模擬器自己停，讓它有機會刪掉暫存檔", async () => {
    const lab = makeLab();
    await runScript(lab);

    expect(existsSync(join(lab, "asked-to-stop"))).toBe(true);
  });

  it("判讀說不通過：腳本的結束碼跟著不是 0", async () => {
    const lab = makeLab({ "judge-exit": "1" });

    expect((await runScript(lab)).status).toBe(1);
  });

  it("通過：暫存的輸出刪掉", async () => {
    const lab = makeLab();
    await runScript(lab);

    expect(keptOutput(lab)).toEqual([]);
  });

  // 測試跑到一半斷線時，要靠這兩份輸出查是模擬器自己結束，還是連線斷了
  it("沒通過：模擬器的輸出和測試的原始輸出留著，並說出放在哪", async () => {
    const lab = makeLab({ "judge-exit": "1" });
    const run = await runScript(lab);

    const [kept] = keptOutput(lab);
    expect(run.output).toContain(`模擬器的輸出與測試的原始輸出留在 ${join(lab, kept)}\n`);
    expect(read(lab, `${kept}/emulator.log`)).toBe("假的模擬器輸出\n");
    expect(read(lab, `${kept}/instrument.txt`)).toBe("假的測試輸出\n");
    expect(run.output).toContain(`模擬器紀錄（logcat）：${join(lab, kept, "logcat.txt")}\n`);
    expect(read(lab, `${kept}/logcat.txt`)).toBe("假的模擬器紀錄\n");
  });

  it("一開跑就斷線、紀錄又晚一點才開始：斷線前的模擬器紀錄照樣留著，存紀錄的行程也停掉", async () => {
    const lab = makeLab({ "logcat-delay": "0.4", "instrument-output": "", "instrument-exit": "1", "judge-exit": "1" });
    await runScript(lab);

    expect(read(lab, `${keptOutput(lab)[0]}/logcat.txt`)).toBe("假的模擬器紀錄\n");
    const pid = Number(read(lab, "logcat-pid"));
    await vi.waitFor(() => expect(() => process.kill(pid, 0)).toThrow(), 2000);
  });

  it("看輸出的人中途走了、訊息印不出去：模擬器照樣關掉，鎖照樣收掉", async () => {
    const lab = makeLab({ "judge-exit": "1" });
    await runScript(lab, { stopReadingOnceListening: true });

    await expectCleanedUp(lab);
  });

  it("測試通過但鎖收不掉：不算成功", async () => {
    const lab = makeLab();
    // 鎖裡多一個檔，rmdir 就會失敗
    writeFileSync(join(lab, "scripts/prepare-android-opencc.mjs"), `import { writeFileSync } from "node:fs"; writeFileSync(${JSON.stringify(`${lockOf(lab)}/x`)}, "");`);

    expect((await runScript(lab)).status).toBe(1);
  });

  it("模擬器紀錄一直沒開始：說一聲，照樣跑測試", async () => {
    const lab = makeLab({ "logcat-delay": "60" });
    const run = await runScript(lab);

    expect(run.output).toContain("⚠️ 模擬器紀錄（logcat）10 秒內沒有開始");
    expect(run.status).toBe(0);
  });

  it("測試指令自己的結束碼不是 0：原樣交給判讀", async () => {
    const lab = makeLab({ "instrument-exit": "7" });
    await runScript(lab);

    expect(JSON.parse(read(lab, "judge-called")).exitCode).toBe("7");
  });

  describe("只重跑沒過的那一條（用真的判讀程式）", () => {
    const [a, b] = ["demo.DemoTest#a", "demo.DemoTest#b"];
    // 原始碼裡有的測試：a、b，加上已知會略過的那幾條
    const names = [a, b, ...Object.keys(KNOWN_SKIPS)];
    const block = (name: string, code: number) => {
      const [className, test] = name.split("#");
      const status = `INSTRUMENTATION_STATUS: class=${className}\nINSTRUMENTATION_STATUS: test=${test}\n`;
      return `${status}INSTRUMENTATION_STATUS_CODE: 1\n${status}INSTRUMENTATION_STATUS_CODE: ${code}\n`;
    };
    const DONE = "INSTRUMENTATION_CODE: -1\n";
    const skips = Object.keys(KNOWN_SKIPS).map(name => block(name, -4)).join("");
    const rerunLab = (first: string, second: string) => {
      const lab = makeLab({ "instrument-output": first, "rerun-output": second });
      writeFileSync(join(lab, "scripts/android-emulator-result.mjs"), readFileSync("scripts/android-emulator-result.mjs"));
      const root = join(lab, "android/app/src/androidTest");
      mkdirSync(root, { recursive: true });
      for (const className of new Set(names.map(name => name.split("#")[0]))) {
        const dot = className.lastIndexOf(".");
        const tests = names.filter(name => name.startsWith(`${className}#`)).map(name => `  @Test fun ${name.split("#")[1]}() {}\n`);
        writeFileSync(join(root, `${className}.kt`), `package ${className.slice(0, dot)}\nclass ${className.slice(dot + 1)} {\n${tests.join("")}}\n`);
      }
      return lab;
    };
    const rerunCalls = (lab: string) => deviceCalls(lab).filter(line => line.includes(" -e class "));
    const RERUN_A = `${SERIAL} shell am instrument -w -r -e class ${a} tw.jackle.sayit.test/androidx.test.runner.AndroidJUnitRunner`;

    it("一條沒過、重跑過了：算通過，寫明重跑才過和是哪一條，兩次的輸出與紀錄都留著", async () => {
      const lab = rerunLab(block(a, -2) + block(b, 0) + skips + DONE, block(a, 0) + DONE);
      const run = await runScript(lab);

      expect(rerunCalls(lab)).toEqual([RERUN_A]);
      expect(run.output).toContain(`⚠️ 重跑才過：${a}\n`);
      expect(run.status).toBe(0);
      const [kept] = keptOutput(lab);
      expect(read(lab, `${kept}/instrument.txt`)).toContain("INSTRUMENTATION_STATUS_CODE: -2");
      expect(read(lab, `${kept}/instrument-rerun.txt`)).toBe(block(a, 0) + DONE);
      expect(run.output).toContain(`模擬器紀錄（logcat）：${join(lab, kept, "logcat.txt")}`);
      expect(read(lab, "rerun-passed")).toBe(`${a}\n`);
      await expectCleanedUp(lab);
    });

    it.each([
      ["還是沒過", block(a, -2) + DONE],
      ["這次被略過", block(a, -4) + DONE],
      ["中途斷線", ""],
    ])("一條沒過、重跑%s：算沒過，只重跑一次", async (_name, second) => {
      const lab = rerunLab(block(a, -2) + block(b, 0) + skips + DONE, second);
      const run = await runScript(lab);

      expect(rerunCalls(lab)).toEqual([RERUN_A]);
      expect(run.output).not.toContain("重跑才過");
      expect(run.status).toBe(1);
      expect(existsSync(join(lab, "rerun-passed"))).toBe(false);
    });

    it.each([
      ["兩條沒過", block(a, -2) + block(b, -2) + skips + DONE],
      ["一條沒過後中途斷線", block(a, -2) + block(b, 0)],
      ["一條沒過，另有一條沒跑到", block(a, -2) + skips + DONE],
    ])("%s：不重跑，算沒過", async (_name, first) => {
      const lab = rerunLab(first, block(a, 0) + DONE);
      const run = await runScript(lab);

      expect(rerunCalls(lab)).toEqual([]);
      expect(run.status).toBe(1);
    });

    it("一條沒過，但沒錄到模擬器紀錄：不重跑，算沒過", async () => {
      const lab = rerunLab(block(a, -2) + block(b, 0) + skips + DONE, block(a, 0) + DONE);
      writeFileSync(join(lab, "logcat-delay"), "60");
      const run = await runScript(lab);

      expect(rerunCalls(lab)).toEqual([]);
      expect(run.status).toBe(1);
    });

    it("全部通過：不重跑", async () => {
      const lab = rerunLab(block(a, 0) + block(b, 0) + skips + DONE, "");
      const run = await runScript(lab);

      expect(rerunCalls(lab)).toEqual([]);
      expect(run.status).toBe(0);
      expect(keptOutput(lab)).toEqual([]);
    });
  });

  // 執行器跑一份工作時，會鎖住 slot-1.lock 或 slot-2.lock 其中一個
  describe.skipIf(process.platform !== "darwin")("和這台電腦的測試執行器錯開跑", () => {
    const slots = ["nowaylm-runner/slot-1.lock", "nowaylm-runner/slot-2.lock"];
    const runnerLab = (state: Record<string, string> = {}) => makeLab({ [slots[0]]: "", [slots[1]]: "", ...state });
    const isFree = (lab: string, slot: string) => spawnSync("/usr/bin/lockf", ["-k", "-s", "-t", "0", join(lab, slot), "true"]).status === 0;

    // 假的執行器工作：佔住一個名額，直到被停掉
    async function occupy(lab: string, slot: string) {
      const job = spawn("/usr/bin/lockf", ["-k", join(lab, slot), "sleep", "25"]);
      await vi.waitFor(() => expect(isFree(lab, slot)).toBe(false), 5000);
      return job;
    }
    const WAITING = "測試執行器正在跑，等它跑完才開模擬器";

    it.each([
      ["第 1 個名額", slots[0], runnerLab],
      ["第 2 個名額", slots[1], runnerLab],
      ["第 1 個名額，第 2 個的鎖檔還沒建立", slots[0], () => makeLab({ [slots[0]]: "" })],
    ])("執行器佔著%s：先不開模擬器並說在等，放開後才開", async (_name, slot, labOf) => {
      const lab = labOf();
      const job = await occupy(lab, slot);
      let startedEarly: boolean | undefined;
      const run = await runScript(lab, {
        onOutput: output => {
          if (startedEarly !== undefined || !output.includes(WAITING)) return;
          startedEarly = existsSync(join(lab, "emulator-pid"));
          job.kill();
        },
      });
      job.kill();

      expect(run.output).toContain(WAITING);
      expect(startedEarly).toBe(false);
      expect(run.status).toBe(0);
      expect(existsSync(join(lab, "emulator-pid"))).toBe(true);
    });

    it("模擬器開著時，執行器兩個名額都拿不到", async () => {
      const lab = runnerLab({ "logcat-delay": "2" });
      const running = runScript(lab);
      await vi.waitFor(() => expect(existsSync(join(lab, "logcat-pid"))).toBe(true), 10_000);
      const free = slots.map(slot => isFree(lab, slot));
      await running;

      expect(free).toEqual([false, false]);
    });

    // adb 會留下常駐行程。它要是帶著鎖，執行器之後就永遠拿不到名額
    it("跑完就放開名額，就算 adb 和模擬器留下還活著的行程", async () => {
      const lab = runnerLab({ "leaves-daemon": "" });
      const run = await runScript(lab);

      expect(run.status).toBe(0);
      expect(slots.map(slot => isFree(lab, slot))).toEqual([true, true]);
    });

    it.each([
      ["第 1 個", slots[0], slots[1]],
      ["第 2 個", slots[1], slots[0]],
    ])("等%s名額時被中斷：不開模擬器，另一個名額和鎖都放開", async (_name, busy, other) => {
      const lab = runnerLab();
      const job = await occupy(lab, busy);
      const run = await runScript(lab, { onOutput: (output, child) => output.includes(WAITING) && child.kill("SIGTERM") });
      const jobStillRunning = !isFree(lab, busy);
      job.kill();

      expect(jobStillRunning).toBe(true);
      expect(run.status).toBe(130);
      expect(existsSync(join(lab, "emulator-pid"))).toBe(false);
      expect(isFree(lab, other)).toBe(true);
      await expectCleanedUp(lab);
    });
  });

  it("找不到 Android SDK：停，什麼都不做", async () => {
    const lab = makeLab();
    const run = await runScript(lab, { sdk: `${lab}/no-such-sdk` });

    await expectStopped(lab, run, "找不到 Android SDK");
    expect(read(lab, "calls")).toBe("");
  });

  it("沒有專用的模擬器映像：停，不開模擬器", async () => {
    const lab = makeLab({ avds: "Pixel_9\n" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "找不到模擬器映像 sayit-api36");
    expect(existsSync(join(lab, "emulator-pid"))).toBe(false);
  });

  it("另一份正在跑（鎖已經在）：停，不開模擬器，也不刪別人的鎖", async () => {
    const lab = makeLab();
    mkdirSync(lockOf(lab));
    const run = await runScript(lab);

    expect(run.output).toContain("❌ 另一份 test-android-emulator.sh 正在用埠 5584");
    expect(run.status).toBe(1);
    expect(existsSync(lockOf(lab))).toBe(true);
    expect(existsSync(join(lab, "emulator-pid"))).toBe(false);
  });

  it.each([
    ["那個序號已經在裝置清單裡", { devices: "List of devices attached\nemulator-5584\tdevice\n" }],
    ["主控台的埠有人在聽", { "port-5584": "99999\n" }],
    ["adb 的埠有人在聽", { "port-5585": "99999\n" }],
  ])("開模擬器之前%s：停，不開模擬器、不對它下指令", async (_name, state) => {
    const lab = makeLab(state);
    const run = await runScript(lab);

    await expectStopped(lab, run, "emulator-5584 已經存在，不是這支腳本開的");
    expect(existsSync(join(lab, "emulator-pid"))).toBe(false);
    expect(deviceCalls(lab)).toEqual([]);
    // 還沒有任何輸出：不留空資料夾，也不說「留在哪」
    expect(keptOutput(lab)).toEqual([]);
    expect(run.output).not.toContain("留在");
  });

  it("模擬器自己結束：停，不對那個序號下指令", async () => {
    const lab = makeLab({ "emulator-mode": "dies" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "模擬器沒開起來");
    expect(deviceCalls(lab)).toEqual([]);
  });

  it("別人的模擬器搶先佔了埠：停，不對那個序號下任何指令", async () => {
    const lab = makeLab({ "emulator-mode": "port-taken" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "模擬器沒開起來");
    expect(deviceCalls(lab)).toEqual([]);
  });

  it.each([
    ["兩個埠都", "5584 5585"],
    ["主控台的埠", "5584"],
    ["adb 的埠", "5585"],
  ])("確認開機之後，%s換成別的行程在聽：停，之後不再對那個序號下指令", async (_name, ports) => {
    const lab = makeLab({ "swap-after-boot": ports });
    const run = await runScript(lab);

    expect(deviceCalls(lab)).toEqual([BOOT]);
    await expectStopped(lab, run, "埠 5584 上的不是這支腳本開的那一台，不下指令");
  });

  it("那個序號回報的映像不是專用的那一個：停，不安裝", async () => {
    const lab = makeLab({ "avd-name": "Pixel_9\n" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "emulator-5584 回報的映像不是 sayit-api36");
    expect(deviceCalls(lab)).toEqual([BOOT, AVD_NAME]);
  });

  it("App 那一包裝不上：停，不裝測試包、不跑測試", async () => {
    const lab = makeLab({ "fail-install": "1" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "安裝 android/app/build/outputs/apk/debug/app-debug.apk 失敗");
    expect(deviceCalls(lab)).toEqual([BOOT, AVD_NAME, INSTALL_APP]);
  });

  it("測試那一包裝不上：停，不跑裝置上留著的舊測試", async () => {
    const lab = makeLab({ "fail-install": "2" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "安裝 android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk 失敗");
    expect(deviceCalls(lab)).toEqual([BOOT, AVD_NAME, INSTALL_APP, INSTALL_TESTS]);
  });

  it("模擬器不理會停止的要求：等 15 秒後強制停掉，鎖照樣收掉", async () => {
    const lab = makeLab({ "emulator-mode": "ignores-term", "avd-name": "Pixel_9\n" });
    const run = await runScript(lab);

    await expectStopped(lab, run, "emulator-5584 回報的映像不是 sayit-api36");
  });

  it("跑到一半被中斷：照樣把鎖收掉、把自己開的模擬器停掉", async () => {
    const lab = makeLab({ boot: "0\n" });
    const run = await runScript(lab, { interruptOnceListening: true });

    expect(run.status).toBe(130);
    await expectCleanedUp(lab);
  });
});
