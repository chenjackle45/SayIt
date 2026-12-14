import { invoke } from "@tauri-apps/api/core";
import { defineStore } from "pinia";
import { ANDROID_KEY_QR_PROVIDERS } from "../lib/androidKeyQr";
import { getDatabase } from "../lib/database";
import { buildSyncBundle, type SyncBundleInput } from "../lib/syncBundle";
import { useSettingsStore } from "./useSettingsStore";
import { useVocabularyStore } from "./useVocabularyStore";

interface SyncSession {
  header: string;
  slices: string[];
  len: number;
  n: number;
  compressedBytes: number;
  estimatedSeconds: number;
}

export const useSyncStore = defineStore("sync", () => {
  async function prepareSyncSession() {
    const settings = useSettingsStore();
    if (!settings.isLoaded) return { error: "SETTINGS_UNREADABLE" } as const;
    const keys: SyncBundleInput["keys"] = {};
    for (const provider of ANDROID_KEY_QR_PROVIDERS) {
      keys[provider] = await settings.readApiKeyForRequest(provider).catch(() => null);
    }

    let vocabulary: SyncBundleInput["vocabulary"] = null;
    try {
      const store = useVocabularyStore();
      await store.fetchTermList();
      const db = getDatabase();
      const applied = await db.select<{ vocabularyId: string; misheard: string }[]>(
        "SELECT vocabulary_id AS vocabularyId, misheard FROM vocabulary_replacements WHERE status = 'applied' ORDER BY created_at, id",
      );
      const recent = await db.select<{ raw_text: string }[]>(
        "SELECT raw_text FROM transcriptions ORDER BY timestamp DESC LIMIT 300",
      );
      vocabulary = { entries: store.termList, applied, recentRawTexts: recent.map((row) => row.raw_text) };
    } catch {
      // 失敗保留 null，傳空陣列會清掉手機上的電腦詞庫。
    }
    const bundle = buildSyncBundle({ keys, settings, vocabulary, now: Date.now() });
    if (bundle.error) return bundle;
    try {
      const session = await invoke<SyncSession>("create_sync_session", { json: bundle.json });
      return { session, summary: bundle.summary };
    } catch (cause) {
      const failure = cause as { code?: string; len?: number } | null;
      return { error: failure?.code ?? "SESSION_FAILED", len: failure?.len };
    }
  }

  return { prepareSyncSession };
});
