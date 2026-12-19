import { invoke } from "@tauri-apps/api/core";
import { ref } from "vue";
import { defineStore } from "pinia";
import { getDatabase } from "../lib/database";
import { buildSyncBundle, SYNC_PROVIDERS, type SyncBundleInput } from "../lib/syncBundle";
import { useSettingsStore } from "./useSettingsStore";
import { useVocabularyStore } from "./useVocabularyStore";

interface SyncSession {
  sid: string;
  host: string | null;
  candidates: string[];
  expiresAt: number;
  header: string;
  slices: string[];
  len: number;
  n: number;
  compressedBytes: number;
}

export const useSyncStore = defineStore("sync", () => {
  const sendInterrupted = ref(false);
  // 跨換頁共用，避免舊的建立指令晚於新一輪抵達 Rust。
  let pending = Promise.resolve();

  async function prepareSyncSession(display?: { preferred?: string; multi?: boolean; isCurrent: () => boolean }) {
    const settings = useSettingsStore();
    if (!settings.isLoaded) return { error: "SETTINGS_UNREADABLE" } as const;
    const keys: SyncBundleInput["keys"] = {};
    for (const provider of SYNC_PROVIDERS) {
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
    if (bundle.error) return { error: bundle.error };
    try {
      if (!display) {
        const n = await invoke<number>("estimate_sync_session", { json: bundle.json });
        return { summary: bundle.summary, n };
      }
      const creation = pending.then(() => {
        if (!display.isCurrent()) throw new Error("已取消同步");
        return invoke<SyncSession>("create_sync_session", { json: bundle.json, preferred: display.preferred, multi: display.multi ?? false });
      });
      pending = creation.then(() => {}, () => {});
      const session = await creation;
      return { session, summary: bundle.summary };
    } catch (cause) {
      const failure = cause as { code?: string; len?: number } | null;
      return { error: failure?.code ?? "SESSION_FAILED", len: failure?.len };
    }
  }

  function closeSyncSession(sid: string) {
    // 視窗卸載時 IPC 可能已中斷，Rust 仍會自行到期。
    return invoke<void>("close_sync_session", { sid }).catch(() => {});
  }

  return { prepareSyncSession, closeSyncSession, sendInterrupted };
});
