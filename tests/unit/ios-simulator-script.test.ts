import { spawnSync } from "node:child_process";
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { afterAll, describe, expect, it } from "vitest";

// 用假的 xcodebuild 和 xcodegen 跑真的 scripts/test-ios-simulator.sh，不碰任何模擬器。
const SKIPPED = "SayItTests/RecordingUploadTests/testRecordingFilesUseUnlessOpenProtection";
const UNIT = `\t${SKIPPED}()\n\tSayItTests/RecordingUploadTests/testOther()\n`;
const UI = "\tSayItUITests/OnboardingUITests/testHint()\n";
const SOURCE = readFileSync("ios/Tests/RecordingUploadTests.swift", "utf8");

// 第 N 次列清單時交出 list-N；清單不完整時跟真的一樣回成功
const FAKE_XCODEBUILD = `#!/bin/bash
case "$*" in
  *-showdestinations*) echo "{ platform:iOS Simulator, arch:arm64, id:ABC-1, OS:27.2, name:iPhone 17 }" ;;
  *-enumerate-tests*)
    echo x >> "$LAB/lists"
    [ ! -e "\${!#}" ] || { echo "輸出檔已經存在"; exit 65; }
    cat "$LAB/list-$(grep -c x "$LAB/lists")" > "\${!#}"
    echo "** TEST EXECUTE SUCCEEDED **" ;;
  test-without-building*) echo "$*" > "$LAB/ran"; exit "$(cat "$LAB/test-exit")" ;;
esac
`;

const labs: string[] = [];
afterAll(() => labs.forEach(lab => rmSync(lab, { recursive: true, force: true })));

function run(lists: string[], { source = SOURCE, testExit = 0 } = {}) {
  const lab = mkdtempSync(join(tmpdir(), "sayit-ios-script-"));
  labs.push(lab);
  for (const dir of ["bin", "ios/Tests", "tmp"]) mkdirSync(join(lab, dir), { recursive: true });
  for (const [name, text] of [["xcodebuild", FAKE_XCODEBUILD], ["xcodegen", "#!/bin/sh\nexit 0\n"]]) {
    writeFileSync(join(lab, "bin", name), text);
    chmodSync(join(lab, "bin", name), 0o755);
  }
  writeFileSync(join(lab, "ios/Tests/RecordingUploadTests.swift"), source);
  writeFileSync(join(lab, "test-exit"), String(testExit));
  lists.forEach((list, index) => writeFileSync(join(lab, `list-${index + 1}`), list));
  const result = spawnSync("bash", [resolve("scripts/test-ios-simulator.sh")], {
    cwd: lab, encoding: "utf8", env: { ...process.env, LAB: lab, TMPDIR: join(lab, "tmp"), PATH: `${join(lab, "bin")}:${process.env.PATH}` },
  });
  const read = (name: string) => (existsSync(join(lab, name)) ? readFileSync(join(lab, name), "utf8") : "");
  return { status: result.status, output: result.stdout + result.stderr, listed: read("lists").split("x").length - 1, ran: read("ran") };
}

describe("iPhone 模擬器腳本：核對略過清單", () => {
  it("清單完整：只列一次，照常跑測試並略過那一條", () => {
    const result = run([UNIT + UI]);
    expect(result).toMatchObject({ status: 0, listed: 1 });
    expect(result.ran).toContain(`-skip-testing:${SKIPPED}`);
  });

  it("測試沒過：結果照樣是紅的", () => {
    expect(run([UNIT + UI], { testExit: 65 }).status).toBe(65);
  });

  it.each([
    ["空的", ""],
    ["只有畫面測試", UI],
    ["單元測試只列到一部分", UNIT.split("\n")[1] + "\n" + UI],
  ])("第一次的清單%s：重列一次，完整了就照常跑", (_name, first) => {
    const result = run([first, UNIT + UI]);
    expect(result).toMatchObject({ status: 0, listed: 2 });
    expect(result.ran.match(/-skip-testing:\S+/g)).toEqual([`-skip-testing:${SKIPPED}`]);
  });

  it("兩次都不完整：說模擬器沒列出測試和各列到幾條，不怪略過清單，也不跑測試", () => {
    const result = run([UI, UI, UNIT + UI]);
    expect(result).toMatchObject({ status: 1, listed: 2, ran: "" });
    expect(result.output).toContain("模擬器沒列出測試");
    expect(result.output).toContain("SayItTests 0 條、SayItUITests 1 條");
    expect(result.output).not.toContain("請更新");
  });

  it.each([
    ["改名", SOURCE.replace("testRecordingFilesUseUnlessOpenProtection", "testRenamed")],
    ["註解掉", SOURCE.replace("func testRecordingFilesUse", "// func testRecordingFilesUse")],
  ])("測試在原始碼裡%s：不重列，要求更新略過清單", (_name, source) => {
    const result = run([UNIT.split("\n")[1] + "\n" + UI], { source });
    expect(result).toMatchObject({ status: 1, listed: 1, ran: "" });
    expect(result.output).toContain(`略過清單裡的 ${SKIPPED} 對不到現有測試，請更新`);
  });
});
