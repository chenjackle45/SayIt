import { spawnSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { judge, listSourceTests } from "../../scripts/android-emulator-result.mjs";

// 這個資料夾的 .txt 都是從專用模擬器擷取的真實輸出（adb shell am instrument -w -r），沒有手改。
// 六份的測試指令結束碼都是 0，連測試失敗、類別找不到、App 中途被殺、一條都沒跑的也是。
const dir = "tests/unit/android-emulator-output";
const real = (name: string) => readFileSync(`${dir}/${name}.txt`, "utf8");

const snapshot = "tw.jackle.sayit.core.sync.DesktopSnapshotTest#roundTripWithPlatformJson";
const keyGuard = "tw.jackle.sayit.e2e.E2eKeyGuardTest#refusedRunLeavesKeysAndOnboardingUntouched";
const mic = (test: string) => `tw.jackle.sayit.e2e.FloatingMicE2eTest#${test}`;
// floating-mic-class 那一次要跑的 22 條
const floatingMic = [
  ...new Set([...real("floating-mic-class").matchAll(/^INSTRUMENTATION_STATUS: test=(\w+)$/gm)].map(match => mic(match[1]))),
];
const micSkip = { [mic("missingMic")]: "這台模擬器已經給過麥克風權限" };
// 把真實輸出裡某一條的結果換成別的狀態碼
const withCode = (output: string, test: string, code: number) => {
  const changed = output.replace(new RegExp(`(test=${test}\\nINSTRUMENTATION_STATUS_CODE: )(0|-4)\\n`), `$1${code}\n`);
  expect(changed).not.toBe(output);
  return changed;
};

describe("判讀 Android 模擬器的測試輸出", () => {
  it("該跑的都跑完、沒有失敗、略過的在已知清單裡：通過，並列出略過的那條和原因", () => {
    expect(floatingMic).toHaveLength(22);
    const result = judge(real("floating-mic-class"), 0, floatingMic, micSkip);

    expect(result.problems).toEqual([]);
    expect(result.passed).toBe(true);
    expect(result.summary).toContain("通過 21 條、失敗 0 條、略過 1 條");
    expect(result.skipped).toEqual([`${mic("missingMic")}（這台模擬器已經給過麥克風權限）`]);
  });

  it("有一條測試失敗：不通過，指出是哪一條", () => {
    const result = judge(real("one-pass-one-fail"), 0, [snapshot, keyGuard], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`失敗 1 條：${snapshot}`]);
    expect(result.summary).toContain("通過 1 條、失敗 1 條、略過 0 條");
  });

  it("測試類別找不到：不通過", () => {
    const result = judge(real("class-not-found"), 0, [snapshot], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toContain("失敗 1 條：tw.jackle.sayit.e2e.NoSuchTestClass#initializationError");
  });

  it("App 中途被殺：不通過，指出停在哪一條", () => {
    const result = judge(real("killed-midway"), 0, floatingMic, micSkip);

    expect(result.passed).toBe(false);
    expect(result.problems).toContain("結束行應該只有一行 INSTRUMENTATION_CODE: -1，實際是 INSTRUMENTATION_CODE: 0");
    expect(result.problems).toContain(`開始了卻沒有結果 1 條：${mic("noInputStateBeforeConsent")}`);
  });

  it("只跑了該跑的一部分：不通過，列出沒跑到的", () => {
    const result = judge(real("floating-mic-class"), 0, [...floatingMic, snapshot], micSkip);

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`原始碼裡有、這次沒跑到 1 條：${snapshot}`]);
  });

  it("跑到了原始碼名單以外的測試：不通過", () => {
    const result = judge(real("one-pass-one-fail"), 0, [snapshot], {});

    expect(result.problems).toContain(`跑到了原始碼裡沒有的 1 條：${keyGuard}`);
  });

  it("一條都沒跑：不通過，就算原始碼名單也是空的", () => {
    const result = judge(real("zero-tests"), 0, [], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual(["一條測試都沒有跑"]);
  });

  it("略過的那條不在已知清單裡：不通過", () => {
    const result = judge(real("floating-mic-class"), 0, floatingMic, {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`略過了不在已知清單裡的 1 條：${mic("missingMic")}`]);
  });

  it("比已知清單多略過一條：不通過", () => {
    const output = withCode(real("floating-mic-class"), "noInputStateBeforeConsent", -4);
    const result = judge(output, 0, floatingMic, micSkip);

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`略過了不在已知清單裡的 1 條：${mic("noInputStateBeforeConsent")}`]);
  });

  it("已知清單裡的名字對不到要跑的測試：不通過", () => {
    const result = judge(real("floating-mic-class"), 0, floatingMic, { ...micSkip, [mic("renamedAway")]: "已經改名" });

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([
      `已知略過清單裡的名字對不到現有測試，請更新 scripts/android-emulator-result.mjs：1 條：${mic("renamedAway")}`,
    ]);
  });

  it("已知會略過的那條這次跑了而且通過：通過", () => {
    const output = withCode(real("floating-mic-class"), "missingMic", 0);
    const result = judge(output, 0, floatingMic, micSkip);

    expect(result.passed).toBe(true);
    expect(result.skipped).toEqual([]);
  });

  it("出現認不得的狀態碼：不通過", () => {
    const output = withCode(real("floating-mic-class"), "noInputStateBeforeConsent", -3);
    const result = judge(output, 0, floatingMic, micSkip);

    expect(result.passed).toBe(false);
    expect(result.problems).toContain(`${mic("noInputStateBeforeConsent")} 回了認不得的狀態碼 -3`);
  });

  // 下面三條的輸入是把兩份真實輸出接起來。現在的測試不會把同一條跑兩次；接起來是要確認判讀不是「最後一次算數」
  const statusBlocks = (output: string) => output.slice(0, output.indexOf("INSTRUMENTATION_RESULT:"));
  const ending = (output: string) => output.slice(output.indexOf("INSTRUMENTATION_RESULT:"));

  it("同一條先失敗、後面又回報通過：不通過，失敗不會被後來的結果蓋掉", () => {
    const output = statusBlocks(real("one-pass-one-fail")) + real("one-test-pass");
    const result = judge(output, 0, [snapshot, keyGuard], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`失敗 1 條：${snapshot}`]);
  });

  it("已經有結果的測試又開始一次、這次沒有結果：不通過", () => {
    const start = "INSTRUMENTATION_STATUS_CODE: 1\n";
    const pass = real("one-test-pass");
    const output = statusBlocks(pass) + pass.slice(0, pass.indexOf(start) + start.length) + ending(pass);
    const result = judge(output, 0, [snapshot], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([`開始了卻沒有結果 1 條：${snapshot}`]);
  });

  it("正常結束之後又接著一段 App 被殺的結尾：不通過", () => {
    const output = real("one-test-pass") + ending(real("killed-midway"));
    const result = judge(output, 0, [snapshot], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual([
      "結束行應該只有一行 INSTRUMENTATION_CODE: -1，實際是 INSTRUMENTATION_CODE: -1、INSTRUMENTATION_CODE: 0",
    ]);
  });

  it("輸出在結束行之前就斷了：不通過", () => {
    const result = judge(statusBlocks(real("one-test-pass")), 0, [snapshot], {});

    expect(result.problems).toEqual(["結束行應該只有一行 INSTRUMENTATION_CODE: -1，實際是 沒有"]);
  });

  it("測試指令的結束碼不是 0：不通過，就算輸出看起來全過", () => {
    expect(judge(real("one-test-pass"), 0, [snapshot], {}).passed).toBe(true);

    const result = judge(real("one-test-pass"), 1, [snapshot], {});

    expect(result.passed).toBe(false);
    expect(result.problems).toEqual(["測試指令的結束碼是 1"]);
  });

  it("剛好一條失敗、其他全對：指出可以重跑的那一條", () => {
    expect(judge(real("one-pass-one-fail"), 0, [snapshot, keyGuard], {}).rerunnable).toBe(snapshot);
  });

  it.each([
    ["全部通過", real("one-test-pass"), 0, [snapshot]],
    ["一條失敗，另有一條沒跑到", real("one-pass-one-fail"), 0, [snapshot, keyGuard, mic("dragged")]],
    ["一條失敗，測試指令也異常結束", real("one-pass-one-fail"), 1, [snapshot, keyGuard]],
    ["測試類別找不到", real("class-not-found"), 0, [snapshot]],
    ["App 中途被殺", real("killed-midway"), 0, floatingMic],
  ])("%s：不能重跑", (_name, output, exitCode, expected) => {
    expect(judge(output, exitCode, expected, {}).rerunnable).toBeNull();
  });
});

describe("從原始碼取測試名單", () => {
  // 樣本裡還有一條名字用反引號包起來的，取不到；它後面那個不是測試的函式也不能被算進來
  it("五種 @Test 寫法都取得到，不是測試的函式不算", () => {
    expect(listSourceTests(`${dir}/source`)).toEqual([
      "tw.example.SampleTest#sameLine",
      "tw.example.SampleTest#nextLine",
      "tw.example.SampleTest#afterAnotherAnnotation",
      "tw.example.SampleTest#withArguments",
      "tw.example.SampleTest#afterComment",
    ]);
  });
});

describe("直接執行 android-emulator-result.mjs", () => {
  it("判定不通過時結束碼是 1，並印出原因", () => {
    const run = spawnSync(process.execPath, ["scripts/android-emulator-result.mjs", `${dir}/killed-midway.txt`, "0"], {
      encoding: "utf8",
    });

    expect(run.status).toBe(1);
    expect(run.stdout).toContain("❌ 結束行應該只有一行 INSTRUMENTATION_CODE: -1，實際是 INSTRUMENTATION_CODE: 0");
  });
});
