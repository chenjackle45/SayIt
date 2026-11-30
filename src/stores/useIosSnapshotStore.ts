import { defineStore } from "pinia";
import { ref, watch } from "vue";
import { invoke } from "@tauri-apps/api/core";
import { getDatabase } from "../lib/database";
import { selectWhisperVocabulary } from "../lib/vocabularySelection";
import { extractErrorMessage } from "../lib/errorUtils";
import { useSettingsStore } from "./useSettingsStore";
import { useVocabularyStore } from "./useVocabularyStore";
import {
  listenToEvent,
  SETTINGS_UPDATED,
  VOCABULARY_CHANGED,
  HISTORY_CHANGED,
} from "../composables/useTauriEvents";

interface ItemResult {
  identity: string | null;
  error: string | null;
}
interface PublishResult {
  snapshot: ItemResult;
  dictionary: ItemResult;
}

export const useIosSnapshotStore = defineStore("iosSnapshot", () => {
  const settings = useSettingsStore();
  const vocabulary = useVocabularyStore();
  const snapshotError = ref<string | null>(null);
  const dictionaryError = ref<string | null>(null);
  let previousSnapshot: string | null = null;
  let previousDictionary: string | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let started = false;
  let dirty = false;
  let inFlight: Promise<void> | null = null;

  async function publishOnce() {
    if (!settings.isLoaded) return;
    try {
      // 不走 getWhisperTermList 的吞錯退空陣列：讀取失敗時保留已同步的快照。
      await vocabulary.fetchTermList();
      const recent = await getDatabase().select<{ raw_text: string }[]>(
        "SELECT raw_text FROM transcriptions ORDER BY timestamp DESC LIMIT 300",
      );
      const result = await invoke<PublishResult>("build_ios_snapshot", {
        input: {
          vocabularyTermList: selectWhisperVocabulary(vocabulary.termList, recent.map((row) => row.raw_text), settings.isSmartDictionaryEnabled, Date.now()),
          whisperModel: settings.selectedWhisperModelId,
          language: settings.getWhisperLanguageCode(),
          transcriptLocale: settings.selectedTranscriptionLocale === "auto" ? settings.selectedLocale : settings.selectedTranscriptionLocale,
          provider: settings.selectedLlmProviderId,
          model: settings.selectedLlmModelId,
          systemPrompt: settings.getAiPrompt(),
          wrapTranscript: settings.promptMode === "minimal",
          threshold: settings.isEnhancementThresholdEnabled ? settings.enhancementThresholdCharCount : 0,
        },
        terms: vocabulary.termList.map((entry) => ({ term: entry.term, source: entry.source === "manual" ? "manual" : "auto", createdAt: entry.createdAt })),
        updatedAt: new Date().toISOString(),
        previousSnapshot,
        previousDictionary,
      });
      snapshotError.value = result.snapshot.error;
      dictionaryError.value = result.dictionary.error;
      if (result.snapshot.identity !== null) previousSnapshot = result.snapshot.identity;
      if (result.dictionary.identity !== null) previousDictionary = result.dictionary.identity;
    } catch (error) {
      snapshotError.value = extractErrorMessage(error);
      dictionaryError.value = extractErrorMessage(error);
    }
  }

  // 同一時間只做一次「讀取→組裝→發布」；執行中的變更合併到尾端再讀最新資料。
  function publishNow(): Promise<void> {
    dirty = true;
    if (inFlight) return inFlight;
    inFlight = (async () => {
      do {
        dirty = false;
        await publishOnce();
      } while (dirty);
    })().finally(() => { inFlight = null; });
    return inFlight;
  }

  function schedulePublish() {
    clearTimeout(timer);
    timer = setTimeout(() => { void publishNow(); }, 2000);
  }

  /** 僅主視窗在設定與 DB 初始化後啟動；HUD 不啟動發布者。 */
  async function start() {
    if (started || !settings.usesICloudKeychain) return;
    started = true;
    for (const event of [SETTINGS_UPDATED, VOCABULARY_CHANGED, HISTORY_CHANGED]) {
      await listenToEvent(event, schedulePublish);
    }
    // 跨視窗 refresh 完成時也排程，避免 settings:updated 早於非同步載入完成。
    watch(() => [settings.isLoaded, settings.selectedWhisperModelId, settings.selectedTranscriptionLocale,
      settings.selectedLocale, settings.selectedLlmProviderId, settings.selectedLlmModelId,
      settings.getAiPrompt(), settings.promptMode, settings.isEnhancementThresholdEnabled,
      settings.enhancementThresholdCharCount, settings.isSmartDictionaryEnabled], schedulePublish);
    await publishNow();
  }

  return { snapshotError, dictionaryError, start };
});
