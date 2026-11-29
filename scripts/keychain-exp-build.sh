#!/bin/bash
# 只產生未公證的實驗 .app；不修改正式設定、版本或原始 profile。
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "用法：$0 <Developer ID provisioning profile 路徑>" >&2
  exit 2
fi

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
python3 - "$repo_root" "$1" <<'PY'
import json
import os
import pathlib
import plistlib
import subprocess
import sys

root = pathlib.Path(sys.argv[1])
profile_path = pathlib.Path(sys.argv[2]).expanduser().resolve(strict=True)
tauri = root / "src-tauri"
output = tauri / "target/keychain-exp"
output.mkdir(parents=True, exist_ok=True)
profile = plistlib.loads(subprocess.check_output(["security", "cms", "-D", "-i", str(profile_path)]))
prefix = profile["ApplicationIdentifierPrefix"][0].rstrip(".")
team = profile["TeamIdentifier"][0]
# Tauri 平台設定覆寫基本 ID，實驗 --config 再覆寫平台 ID。
mac_config = json.loads((tauri / "tauri.macos.conf.json").read_text())
config = json.loads((tauri / "tauri.keychain-exp.conf.json").read_text())
bundle_id = config.get("identifier", mac_config["identifier"])
application_id = f"{prefix}.{bundle_id}"
if profile["Entitlements"].get("com.apple.application-identifier") != application_id:
    sys.exit("profile 的 application identifier 與有效 macOS ID 不符。")
entitlements = plistlib.loads((tauri / "Entitlements.keychain-exp.plist").read_bytes())
entitlements["com.apple.application-identifier"] = f"{prefix}.{bundle_id}"
entitlements["com.apple.developer.team-identifier"] = team
entitlements["keychain-access-groups"] = [f"{prefix}.{bundle_id}"]

def compare_restricted(declared, label):
    grants = profile["Entitlements"]
    valid = True
    print(f"\n{label}：受管制權限對照", flush=True)
    for key, value in declared.items():
        if not (key.startswith("com.apple.developer.") or key in ("com.apple.application-identifier", "keychain-access-groups")):
            continue
        allowed = grants.get(key)
        values = value if isinstance(value, list) else [value]
        choices = allowed if isinstance(allowed, list) else [allowed]
        # profile 的尾端 * 是前綴授權；App ID prefix 不假設等於 Team ID。
        matches = all(any(v == a or (isinstance(v, str) and isinstance(a, str) and a.endswith("*") and v.startswith(a[:-1])) for a in choices) for v in values)
        valid = valid and matches
        print(f"{'通過' if matches else '不符'} {key}: 簽章={value!r} / profile={allowed!r}", flush=True)
    if not valid:
        sys.exit("受管制權限未獲 profile 授權，已停止。")

compare_restricted(entitlements, "打包前")
entitlements_path = output / "Entitlements.plist"
entitlements_path.write_bytes(plistlib.dumps(entitlements))
config["bundle"]["macOS"]["entitlements"] = str(entitlements_path)
config["bundle"]["macOS"]["files"]["embedded.provisionprofile"] = str(profile_path)
config_path = output / "tauri.conf.json"
config_path.write_text(json.dumps(config, indent=2) + "\n")

env = os.environ.copy()
env["SAYIT_KEYCHAIN_EXPERIMENT"] = "1"
# 本卡不公證：移除 Tauri 使用的兩組公證憑證，不影響 Developer ID 簽章身分。
for key in ("APPLE_ID", "APPLE_PASSWORD", "APPLE_API_ISSUER", "APPLE_API_KEY", "APPLE_API_KEY_PATH"):
    env.pop(key, None)
subprocess.run(["pnpm", "tauri", "build", "--config", str(config_path), "--bundles", "app"], cwd=root, env=env, check=True)
app = tauri / "target/release/bundle/macos/SayIt.app"
signed = subprocess.check_output(["codesign", "-d", "--entitlements", ":-", str(app)])
print("\n最終 codesign -d --entitlements :-：", flush=True)
print(signed.decode(), flush=True)
signed_entitlements = plistlib.loads(signed)
compare_restricted(signed_entitlements, "最終簽章")
info = plistlib.loads((app / "Contents/Info.plist").read_bytes())
signature_details = subprocess.check_output(["codesign", "-dv", str(app)], stderr=subprocess.STDOUT).decode()
signature_id = next((line.removeprefix("Identifier=") for line in signature_details.splitlines() if line.startswith("Identifier=")), None)
identities = {
    "CFBundleIdentifier": info.get("CFBundleIdentifier"),
    "簽章 identifier": signature_id,
    "application identifier": signed_entitlements.get("com.apple.application-identifier"),
    "profile": profile["Entitlements"].get("com.apple.application-identifier"),
}
if list(identities.values()) != [bundle_id, bundle_id, application_id, application_id]:
    sys.exit(f"最終四項身分不一致：{identities!r}")
print(f"\n最終四項身分一致：{identities!r}", flush=True)
embedded = app / "Contents/embedded.provisionprofile"
if embedded.read_bytes() != profile_path.read_bytes():
    sys.exit("內嵌 profile 與輸入檔案不符。")
print(f"\n實驗 .app（未公證）：{app}\n內嵌 profile 與輸入一致。", flush=True)
PY
