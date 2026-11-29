import { afterEach, describe, expect, it } from "vitest";
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";

const roots: string[] = [];
afterEach(() => roots.splice(0).forEach((root) => rmSync(root, { recursive: true, force: true })));

// 全部使用假 profile、簽章與建置工具；不讀取本機憑證，也不產生或啟動真實 App。
function runBuild(overrides: Record<string, string> = {}) {
  const root = mkdtempSync(join(tmpdir(), "sayit-keychain-build-")); roots.push(root);
  mkdirSync(join(root, "scripts")); mkdirSync(join(root, "src-tauri")); mkdirSync(join(root, "bin"));
  copyFileSync("scripts/keychain-exp-build.sh", join(root, "scripts/build.sh"));
  for (const file of ["tauri.conf.json", "tauri.macos.conf.json", "tauri.keychain-exp.conf.json", "Entitlements.keychain-exp.plist"]) {
    copyFileSync(join("src-tauri", file), join(root, "src-tauri", file));
  }
  if (overrides.EXPERIMENT_BUNDLE_ID) {
    writeFileSync(join(root, "src-tauri/tauri.keychain-exp.conf.json"), JSON.stringify({
      identifier: overrides.EXPERIMENT_BUNDLE_ID,
      bundle: { macOS: { entitlements: "", files: {} } },
    }));
  }
  writeFileSync(join(root, "profile"), "fixture profile");
  const fake = `#!/usr/bin/env python3
import json, os, pathlib, plistlib, sys
root = pathlib.Path(os.environ['FIXTURE_ROOT'])
name = pathlib.Path(sys.argv[0]).name
bundle = os.environ.get('EXPERIMENT_BUNDLE_ID', 'tw.jackle.sayit')
application = 'PREFIX.' + bundle
if name == 'security':
    sys.stdout.buffer.write(plistlib.dumps({'ApplicationIdentifierPrefix':['PREFIX'], 'TeamIdentifier':['TEAM'], 'Entitlements':{'com.apple.application-identifier':os.environ.get('PROFILE_ID', application), 'com.apple.developer.team-identifier':'TEAM', 'keychain-access-groups':[application]}}))
elif name == 'pnpm':
    app = root / 'src-tauri/target/release/bundle/macos/SayIt.app/Contents'
    app.mkdir(parents=True)
    (app / 'Info.plist').write_bytes(plistlib.dumps({'CFBundleIdentifier':os.environ.get('BUNDLE_ID', bundle)}))
    (app / 'embedded.provisionprofile').write_bytes((root / 'profile').read_bytes())
else:
    if '--entitlements' in sys.argv:
        ent = plistlib.loads((root / 'src-tauri/target/keychain-exp/Entitlements.plist').read_bytes())
        ent['com.apple.application-identifier'] = os.environ.get('APPLICATION_ID', application)
        sys.stdout.buffer.write(plistlib.dumps(ent))
    else:
        print('Identifier=' + os.environ.get('SIGNATURE_ID', bundle))
`;
  for (const name of ["security", "pnpm", "codesign"]) writeFileSync(join(root, "bin", name), fake, { mode: 0o755 });
  return spawnSync("bash", [join(root, "scripts/build.sh"), join(root, "profile")], {
    encoding: "utf8", env: { ...process.env, PATH: `${join(root, "bin")}:${process.env.PATH}`, FIXTURE_ROOT: root, ...overrides },
  });
}

describe.skipIf(process.platform === "win32")("鑰匙圈實驗建置的 macOS 有效身分", () => {
  it("基本設定仍為舊 ID，合併 macOS ID 後四項一致才通過", () => {
    const result = runBuild();
    expect(result.stderr).toBe("");
    expect(result.status).toBe(0);
    expect(result.stdout).toContain("最終四項身分一致");
    expect(result.stdout).toContain("PREFIX.tw.jackle.sayit");
  });
  it("實驗 --config 的 identifier 最後生效", () => {
    const result = runBuild({ EXPERIMENT_BUNDLE_ID: "tw.jackle.sayit.experiment" });
    expect(result.status).toBe(0);
    expect(result.stdout).toContain("PREFIX.tw.jackle.sayit.experiment");
  });
  it("wildcard profile 不能冒充一致的 explicit App ID", () => {
    const result = runBuild({ PROFILE_ID: "PREFIX.*" });
    expect(result.status).not.toBe(0);
    expect(result.stderr).toContain("profile 的 application identifier 與有效 macOS ID 不符");
  });
  it.each(["BUNDLE_ID", "SIGNATURE_ID", "APPLICATION_ID", "PROFILE_ID"])("%s 不一致即失敗", (key) => {
    const result = runBuild({ [key]: key.includes("APPLICATION") || key === "PROFILE_ID" ? "PREFIX.wrong.id" : "wrong.id" });
    expect(result.status).not.toBe(0);
    expect(result.stdout).not.toContain("最終四項身分一致");
  });
});
