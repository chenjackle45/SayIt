// 在 repo 根目錄執行 node scripts/generate-sync-ios.mjs，資料、時鐘和寫入端均隔離。
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { runnerImport } from "vite";
import { createPinia, setActivePinia } from "pinia";

const read = path => readFileSync(path, "utf8");
const source = JSON.parse(read("tests/fixtures/sync-alignment/wr-source.json"));
// 保留 publishOnce 的完整設定轉換，僅注入資料庫、詞庫、時鐘及 Tauri 邊界。
const { module: store } = await runnerImport("./src/stores/useIosSnapshotStore.ts", {
  configFile: false,
  plugins: [{
    name: "ios-fixture",
    enforce: "pre",
    transform(code, id) {
      if (!id.endsWith("/useIosSnapshotStore.ts")) return;
      for (const [target, replacement] of [
        ['import { invoke } from "@tauri-apps/api/core";', ""],
        ['import { getDatabase } from "../lib/database";', ""],
        ['import { useVocabularyStore } from "./useVocabularyStore";', ""],
        ["return { snapshotError,", "return { publishNow, snapshotError,"],
        ["Date.now()", "source.now"],
      ]) {
        assert(code.includes(target), `useIosSnapshotStore.ts 找不到替換目標：${target}`);
        code = code.replace(target, replacement);
      }
      return code + '\n' + [
          'export { LLM_MODEL_LIST, WHISPER_MODEL_LIST } from "../lib/modelRegistry";',
          'import { buildSyncBundle } from "../lib/syncBundle";',
          'export { useSettingsStore, buildSyncBundle };',
          'export let source, input;',
          'export function prepare(data) { source = data; input = null; }',
          'const useVocabularyStore = () => ({ termList: source.vocabulary.entries, fetchTermList() {} });',
          'const getDatabase = () => ({ select: () => source.vocabulary.recentRawTexts.map(raw_text => ({ raw_text })) });',
          'const invoke = (_, args) => { input = args.input; return { snapshot: {}, dictionary: {} }; };',
        ].join("\n");
    },
  }],
});

const cases = {
  auto: { selectedTranscriptionLocale: "auto", selectedLocale: "ja", selectedWhisperModelId: "whisper-large-v3-turbo" },
  yue: { selectedTranscriptionLocale: "yue", promptMode: "active", isEnhancementThresholdEnabled: true },
  custom: { selectedTranscriptionLocale: "zh-CN", promptMode: "custom", aiPrompt: "請只改錯字。\n保留英文。", selectedLlmProviderId: "openai", selectedLlmModelId: "gpt-6-luna" },
  tooLong: {},
  oversize: { promptMode: "custom", aiPrompt: "🍏".repeat(17000) },
};
const results = {};
for (const [name, settings] of Object.entries(cases)) {
  const data = structuredClone(source);
  Object.assign(data.settings, settings);
  if (name === "tooLong") {
    data.vocabulary.entries = [{ ...data.vocabulary.entries[0], term: "漢".repeat(300), source: "manual" }];
  }
  setActivePinia(createPinia());
  store.prepare(data);
  Object.assign(store.useSettingsStore(), data.settings, { isLoaded: true });
  await store.useIosSnapshotStore().publishNow();
  results[name] = { bundle: JSON.parse(store.buildSyncBundle(data).json), input: store.input };
}

// 直接編入正式 Rust 純函式，截在 Tauri 入口之前，不載入金鑰或連線。
const dir = mkdtempSync(join(tmpdir(), "sync-ios-"));
try {
  writeFileSync(join(dir, "Cargo.toml"), '[package]\nname="sync-ios"\nversion="0.1.0"\nedition="2021"\n[dependencies]\nserde={version="1",features=["derive"]}\nserde_json="1"\n');
  mkdirSync(join(dir, "src"));
  const rust = read("src-tauri/src/ios_snapshot.rs").split("#[tauri::command]")[0];
  const whisper = read("src-tauri/src/plugins/transcription/whisper_prompt.rs");
  writeFileSync(join(dir, "src/main.rs"), rust + '\nmod plugins { pub mod transcription {\n' + whisper + '\n}}\n' + `
fn main() {
    let cases: Vec<SnapshotInput> = serde_json::from_reader(std::io::stdin()).unwrap();
    for input in cases {
        let time = "2026-12-01T00:00:00.000Z";
        let json = snapshot_json(&input, time);
        let result = publish(input, vec![], time.into(), None, None, |_, _| Ok(()));
        println!("{}", serde_json::json!({"snapshot":serde_json::from_str::<serde_json::Value>(&json).unwrap(),
            "bytes":json.len(), "publishError":result.snapshot.error}));
    }
}
`);
  const rows = execFileSync("cargo", ["run", "--offline", "--quiet"], {
    cwd: dir, input: JSON.stringify(Object.values(results).map(row => row.input)), encoding: "utf8",
  }).trim().split("\n");
  for (const row of Object.values(results)) {
    delete row.input;
    Object.assign(row, JSON.parse(rows.shift()));
  }
  mkdirSync("tests/fixtures/sync-ios", { recursive: true });
  const llm = {};
  for (const { providerId, id, displayName, isDefault } of store.LLM_MODEL_LIST) {
    (llm[providerId] ??= []).push({ id, displayName, isDefault });
  }
  const models = { llm, whisper: store.WHISPER_MODEL_LIST.map(model => model.id) };
  writeFileSync("tests/fixtures/sync-ios/models.json", JSON.stringify(models, null, 2) + "\n");
  writeFileSync("tests/fixtures/sync-ios/expected.json", JSON.stringify(results, null, 2) + "\n");
} finally {
  rmSync(dir, { recursive: true, force: true });
}
