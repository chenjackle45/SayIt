// 註：cases.json 除 `wr` 案外，同步包裡的 wr 排名是手寫輸入（給 Android 照同一份排名組 Whisper prompt），
// 不一定是電腦實際算得出的組合；電腦真實排名只由 `wr` 案（wr-source.json）驗證。
// 產生器與 Vitest 共用。只組請求，不載入偏好檔、資料庫或呼叫網路。
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { buildEnhanceRequest } from "../src/lib/enhancer";
import { getDefaultModelIdForProvider } from "../src/lib/modelRegistry";
import { buildSyncBundle, SYNC_PROVIDERS, type SyncBundleInput } from "../src/lib/syncBundle";
import { formatAiVocabularyCandidate, selectAiVocabulary } from "../src/lib/vocabularySelection";
import { useSettingsStore } from "../src/stores/useSettingsStore";
import { applyTranscriptTextTransforms, getEnhancementPromptOptions } from "../src/stores/useVoiceFlowStore";
import cases from "../tests/fixtures/sync-alignment/cases.json";
import source from "../tests/fixtures/sync-alignment/wr-source.json";

export { cases };
export const wrBundle = JSON.parse(buildSyncBundle(source as SyncBundleInput).json!);

function buildRequests({ rawText, bundle }: (typeof cases)[keyof typeof cases]) {
  setActivePinia(createPinia());
  const { settings, vocab, keys } = bundle;
  Object.assign(useSettingsStore(), {
    selectedLocale: settings.uiLocale,
    selectedTranscriptionLocale: settings.transcriptionLocale,
    promptMode: settings.promptMode,
    aiPrompt: settings.customPrompt,
  });

  const text = applyTranscriptTextTransforms(rawText);
  // 同步包省略資料庫 ID，直接用唯一詞名串回已確認配對，保留 vocab 和 r 原順序。
  const entries = vocab.map(({ t, s, c }) => ({
    id: t, term: t, source: s as "manual" | "ai", correctionCount: c,
  }));
  const pairs = vocab.flatMap(({ t, r }) => r.map((misheard) => ({
    vocabularyId: t, misheard, status: "applied" as const,
  })));
  const vocabularyTermList = selectAiVocabulary(entries, pairs, text).map(formatAiVocabularyCandidate);
  return Object.fromEntries(SYNC_PROVIDERS.map((provider) => {
    const { providerId, init } = buildEnhanceRequest(text, keys[provider], {
      ...getEnhancementPromptOptions(),
      vocabularyTermList,
      modelId: getDefaultModelIdForProvider(provider),
    });
    const body = JSON.parse(init.body as string);
    const fields = ["messages", "system", "contents", "system_instruction"];
    return [providerId, Object.fromEntries(Object.entries(body).filter(([key]) => fields.includes(key)))];
  }));
}

export function buildDesktopOutputs() {
  const dir = mkdtempSync(join(tmpdir(), "sync-whisper-"));
  try {
    const binary = join(dir, "whisper.exe");
    execFileSync("rustc", ["--edition", "2021", "scripts/sync-whisper.rs", "-o", binary]);
    return Object.fromEntries(Object.entries(cases).map(([id, input]) => {
      const terms = input.bundle.vocab
        .filter(({ wr }) => wr !== null)
        .sort((a, b) => a.wr! - b.wr!)
        .map(({ t }) => t);
      // 桌機在空清單時省略 multipart prompt，沒有呼叫組字函式。
      const whisperPrompt = terms.length ? execFileSync(binary, terms, { encoding: "utf8" }) : null;
      return [id, { whisperPrompt, requests: buildRequests(input) }];
    }));
  } finally {
    rmSync(dir, { recursive: true });
  }
}
