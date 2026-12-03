import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { useSettingsStore } from "./useSettingsStore";
import { useVocabularyStore } from "./useVocabularyStore";
import { requestCleanup } from "../lib/vocabularyCleanup";
import { extractErrorMessage } from "../lib/errorUtils";
import type { VocabularyEntry, VocabularySnapshot } from "../types/vocabulary";
import type { LlmProviderId } from "../lib/modelRegistry";
import i18n from "../i18n";

export const useVocabularyCleanupStore = defineStore("vocabularyCleanup", () => {
  const vocabulary = useVocabularyStore();
  const settings = useSettingsStore();
  const extension = ref<VocabularyEntry[]>([]);
  const batches = ref<{ entries: VocabularyEntry[]; fragments: string[]; done: boolean; error: string }[]>([]);
  const provider = ref<LlmProviderId>(settings.selectedLlmProviderId);
  const providerName = ref("");
  const model = ref("");
  const callCount = ref(0);
  const busy = ref(false);
  const started = ref(false);
  const selected = ref<string[]>([]);
  const error = ref("");
  const skippedCount = ref(0);
  const sendTerms = computed(() => batches.value.flatMap((batch) => batch.entries.map((entry) => entry.term)));
  const fragment = computed(() => batches.value.flatMap((batch) => batch.entries.filter((entry) => batch.fragments.includes(entry.term))));
  const failed = computed(() => batches.value.some((batch) => !batch.done));

  async function prepare() {
    busy.value = true;
    error.value = "";
    started.value = false;
    extension.value = [];
    batches.value = [];
    selected.value = [];
    callCount.value = 0;
    provider.value = settings.selectedLlmProviderId;
    providerName.value = settings.llmProviderDisplayName;
    model.value = settings.selectedLlmModelId;
    try {
      const candidates = await vocabulary.getCleanupCandidates();
      extension.value = candidates.extension;
      for (let i = 0; i < candidates.ai.length; i += 100) {
        batches.value.push({ entries: candidates.ai.slice(i, i + 100), fragments: [], done: false, error: "" });
      }
    } catch (cause) {
      error.value = extractErrorMessage(cause);
    } finally { busy.value = false; }
  }

  async function run() {
    if (busy.value) return;
    busy.value = true;
    started.value = true;
    for (const batch of batches.value.filter((item) => !item.done)) {
      try {
        const key = await settings.readApiKeyForRequest(provider.value);
        if (!key) throw new Error(i18n.global.t("dictionary.cleanup.keyRequired"));
        callCount.value++;
        const result = await requestCleanup(batch.entries.map((entry) => entry.term), provider.value, model.value, key);
        if (result === null) throw new Error(i18n.global.t("dictionary.cleanup.invalidResponse"));
        batch.fragments = result;
        batch.done = true;
        batch.error = "";
      } catch (cause) { batch.error = extractErrorMessage(cause); }
    }
    busy.value = false;
  }

  async function removeSelected() {
    busy.value = true;
    error.value = "";
    skippedCount.value = 0;
    const snapshots: VocabularySnapshot[] = [];
    try {
      for (const entry of [...extension.value, ...fragment.value].filter((item) => selected.value.includes(item.id))) {
        const snapshot = await vocabulary.removeTermWithUndo(entry.id, entry);
        if (snapshot) {
          snapshots.push(snapshot);
          extension.value = extension.value.filter((item) => item.id !== entry.id);
          for (const batch of batches.value) batch.fragments = batch.fragments.filter((term) => term !== entry.term);
        } else { skippedCount.value++; }
        selected.value = selected.value.filter((id) => id !== entry.id);
      }
    } catch (cause) { error.value = extractErrorMessage(cause); }
    finally { busy.value = false; }
    return snapshots;
  }

  async function restore(snapshots: VocabularySnapshot[]) {
    const skipped: string[] = [];
    const errors: string[] = [];
    for (const snapshot of snapshots) {
      try { await vocabulary.restoreTerm(snapshot); }
      catch (cause) {
        const message = extractErrorMessage(cause);
        if (message === i18n.global.t("dictionary.inbox.restoreConflict")) skipped.push(snapshot.entry.term);
        else errors.push(i18n.global.t("dictionary.cleanup.restoreError", { term: snapshot.entry.term, message }));
      }
    }
    return { skipped, errors };
  }

  return { extension, batches, providerName, model, callCount, busy, started, selected, error,
    sendTerms, fragment, failed, skippedCount, prepare, run, removeSelected, restore };
});
