import { describe, expect, it } from "vitest";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
const source = (path: string) => readFileSync(resolve(process.cwd(), path), "utf8");

describe("iPhone快照接線契約", () => {
  it("只有主視窗在DB與設定初始化後啟動發布", () => {
    const main = source("src/main-window.ts");
    expect(main).toContain('import { useIosSnapshotStore }');
    expect(main).toMatch(/if \(isDatabaseReady\) \{[^}]*await useIosSnapshotStore\(\).start\(\);/s);
    expect(main.indexOf("await settingsStore.loadSettings()")).toBeLessThan(main.indexOf("await useIosSnapshotStore().start()"));
    expect(source("src/main.ts")).not.toContain("useIosSnapshotStore");
  });
  it("command註冊、原生writer及既有Whisper formatter接線齊全", () => {
    const rust = source("src-tauri/src/lib.rs");
    expect(rust).toContain("mod ios_snapshot;");
    expect(rust).toContain("ios_snapshot::build_ios_snapshot,");
    expect(source("src-tauri/src/ios_snapshot.rs")).toContain("crate::api_key::write_ios_sync");
    expect(source("src-tauri/src/api_key.rs")).toContain("native::write_sync_item(account, value)");
    expect(source("src-tauri/src/plugins/transcription.rs")).toContain("pub(crate) use whisper_prompt::format_whisper_prompt");
    expect(source("src-tauri/src/plugins/transcription/whisper_prompt.rs")).toContain("pub(crate) fn format_whisper_prompt");
  });
});
