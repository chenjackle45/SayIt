import { readFileSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { resolve, sep } from "node:path";
import { spawnSync } from "node:child_process";
import { describe, expect, it } from "vitest";

const profilePath = "src-tauri/profiles/SayIt_Mac_Developer_ID.provisionprofile";
// security cms 可能匯入內含憑證；僅允許派工端提供暫存目錄內的隔離測試鑰匙圈。
// 此 sandbox 無法建立隔離鑰匙圈，預設不觸碰登入鑰匙圈。
const isolatedKeychain = process.env.SAYIT_TEST_KEYCHAIN_PATH;
const canDecodeIsolated = isolatedKeychain && resolve(isolatedKeychain).startsWith(resolve(tmpdir()) + sep);
const hasSecurity = spawnSync("security", ["help"], { encoding: "utf8" }).error === undefined;

describe("階段 1 的 macOS 簽章契約", () => {
  it("只增加已授權三鍵，保留原權限，profile 只由 macOS 設定內嵌", () => {
    const entitlements = readFileSync("src-tauri/Entitlements.plist", "utf8");
    expect(entitlements.match(/<key>/g)).toHaveLength(5);
    for (const [key, value] of [
      ["com.apple.application-identifier", "G9J8D2T6DV.tw.jackle.sayit"],
      ["com.apple.developer.team-identifier", "G9J8D2T6DV"],
    ]) expect(entitlements).toMatch(new RegExp(`<key>${key}</key>\\s*<string>${value}</string>`));
    expect(entitlements).toMatch(/<key>keychain-access-groups<\/key>\s*<array>\s*<string>G9J8D2T6DV.tw.jackle.sayit.shared<\/string>\s*<\/array>/);
    for (const key of ["com.apple.security.device.audio-input", "com.apple.security.automation.apple-events"]) {
      expect(entitlements).toMatch(new RegExp(`<key>${key}</key>\\s*<true/>`));
    }
    expect(existsSync(profilePath)).toBe(true);
    const embeddedContent = readFileSync(profilePath).toString("utf8");
    expect(embeddedContent).toContain("G9J8D2T6DV.tw.jackle.sayit");
    expect(embeddedContent).toContain("G9J8D2T6DV.*");
    const mac = JSON.parse(readFileSync("src-tauri/tauri.macos.conf.json", "utf8"));
    expect(mac.bundle.macOS.files).toEqual({ "embedded.provisionprofile": "./profiles/SayIt_Mac_Developer_ID.provisionprofile" });
    const base = JSON.parse(readFileSync("src-tauri/tauri.conf.json", "utf8"));
    expect(base.identifier).toBe("com.sayit.app");
    expect(base.bundle.macOS.files).toBeUndefined();
    const experiment = JSON.parse(readFileSync("src-tauri/tauri.keychain-exp.conf.json", "utf8"));
    expect(experiment.bundle.macOS.entitlements).toBe("./Entitlements.keychain-exp.plist");
    expect(experiment.bundle.macOS.files["embedded.provisionprofile"]).toBe("__PROFILE_PATH__");
  });

  it.skipIf(!hasSecurity || !canDecodeIsolated)("profile 的授權涵蓋固定身分與共享群組（只解碼，不存取鑰匙圈）", () => {
    const decoded = spawnSync("security", ["cms", "-D", "-k", isolatedKeychain!, "-i", profilePath], { encoding: "utf8" });
    expect(decoded.status).toBe(0);
    expect(decoded.stdout).toContain("G9J8D2T6DV.tw.jackle.sayit");
    expect(decoded.stdout).toContain("G9J8D2T6DV.*");
    expect(decoded.stdout).toMatch(/<key>com.apple.developer.team-identifier<\/key>\s*<string>G9J8D2T6DV<\/string>/);
  });
});
