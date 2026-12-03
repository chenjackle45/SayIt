<script setup lang="ts">
import { usePermissionHealth } from "@/composables/usePermissionHealth";
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from "vue";
import {
  DICTIONARY_IMPORT_MAX_ENTRIES,
  DICTIONARY_IMPORT_MAX_FILE_BYTES,
  matchesTermQuery,
  useVocabularyStore,
} from "../stores/useVocabularyStore";
import type { VocabularyEntry } from "../types/vocabulary";
import { useSettingsStore } from "../stores/useSettingsStore";
import { extractErrorMessage } from "../lib/errorUtils";
import { useFeedbackMessage } from "../composables/useFeedbackMessage";
import { useI18n } from "vue-i18n";
import {
  Plus,
  Trash2,
  Bot,
  Hand,
  Info,
  Download,
  Upload,
  Search,
  Pencil,
  Check,
  X,
} from "lucide-vue-next";
import { Card, CardHeader, CardTitle, CardContent } from "@/components/ui/card";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import VocabularyCleanup from "@/components/vocabulary/VocabularyCleanup.vue";
import InboxSection from "@/components/vocabulary/InboxSection.vue";
import { captureError } from "../lib/sentry";

const { permissions } = usePermissionHealth();
const vocabularyStore = useVocabularyStore();
const settingsStore = useSettingsStore();
const { t, locale } = useI18n();

const newTermInput = ref("");
const isAdding = ref(false);
const removingTermIdSet = ref(new Set<string>());
const feedback = useFeedbackMessage();

const isExporting = ref(false);
const isImporting = ref(false);
const importFileInput = ref<HTMLInputElement | null>(null);

const isAddDisabled = computed(
  () => !newTermInput.value.trim() || isAdding.value,
);

const showDuplicateHint = computed(
  () =>
    newTermInput.value.trim() !== "" &&
    vocabularyStore.isDuplicateTerm(newTermInput.value),
);

// #81 搜尋：只存在本頁，離開即清空
const searchQuery = ref("");
const filteredAiTermList = computed(() =>
  vocabularyStore.aiSuggestedTermList.filter((entry) =>
    matchesTermQuery(entry.term, searchQuery.value),
  ),
);
const filteredManualTermList = computed(() =>
  vocabularyStore.manualTermList.filter((entry) =>
    matchesTermQuery(entry.term, searchQuery.value),
  ),
);

// #81 行內編輯：同一時間只編輯一列
const editingTermId = ref<string | null>(null);
const editingDraft = ref("");
const isSavingEdit = ref(false);

/** 只在按下鉛筆時聚焦一次；清單重抓或搜尋後重新出現不搶焦點 */
async function startEdit(entry: VocabularyEntry) {
  editingTermId.value = entry.id;
  editingDraft.value = entry.term;
  await nextTick();
  document.querySelector<HTMLInputElement>("[data-editing-input]")?.focus();
}

function cancelEdit() {
  editingTermId.value = null;
}

async function saveEdit(entry: VocabularyEntry) {
  const newTerm = editingDraft.value.trim();
  if (!newTerm || isSavingEdit.value) return;
  if (newTerm === entry.term) {
    cancelEdit();
    return;
  }

  try {
    isSavingEdit.value = true;
    await vocabularyStore.updateTerm(entry.id, newTerm);
    // 存檔期間編輯已鎖住（鉛筆、取消、Esc 停用、輸入框唯讀），編輯列與草稿不會變
    cancelEdit();
    feedback.show("success", t("dictionary.updated", { from: entry.term, to: newTerm }));
  } catch (err) {
    feedback.show("error", extractErrorMessage(err));
  } finally {
    isSavingEdit.value = false;
  }
}

/**
 * 輸入法組字中（注音、倉頡選字）的 Enter／Esc 不觸發存檔或取消。
 * macOS WebKit 在 compositionend 之後會補送一次確認用的 Enter（keyCode 229、isComposing false），
 * 只看 isComposing 會把選字的 Enter 當成存檔（2026-11-26 Safari＋注音實測）。
 */
function handleEditKeydown(event: KeyboardEvent, entry: VocabularyEntry) {
  if (event.isComposing || event.keyCode === 229 || isSavingEdit.value) return;
  if (event.key === "Enter") void saveEdit(entry);
  else if (event.key === "Escape") cancelEdit();
}

function getWeightVariant(weight: number): "default" | "secondary" | "outline" {
  if (weight >= 30) return "default";
  if (weight >= 10) return "secondary";
  return "outline";
}

/** 新增詞框的 Enter：與編輯框同一組字守衛（注音選字的 Enter 不新增半成品詞） */
function handleAddTermKeydown(event: KeyboardEvent) {
  if (event.isComposing || event.keyCode === 229) return;
  void handleAddTerm();
}

async function handleAddTerm() {
  const term = newTermInput.value.trim();
  if (!term) return;

  try {
    isAdding.value = true;
    await vocabularyStore.addTerm(term);
    newTermInput.value = "";
    feedback.show("success", t("dictionary.added", { term }));
  } catch (err) {
    feedback.show("error", extractErrorMessage(err));
  } finally {
    isAdding.value = false;
  }
}

async function handleRemoveTerm(id: string, term: string) {
  if (removingTermIdSet.value.has(id)) return;

  try {
    removingTermIdSet.value.add(id);
    await vocabularyStore.removeTerm(id);
    feedback.show("success", t("dictionary.removed", { term }));
  } catch (err) {
    feedback.show("error", extractErrorMessage(err));
  } finally {
    removingTermIdSet.value.delete(id);
  }
}

function downloadTextFile(filename: string, content: string, mime: string) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = filename;
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
  URL.revokeObjectURL(url);
}

async function handleExport() {
  if (isExporting.value) return;
  try {
    isExporting.value = true;
    const download = await vocabularyStore.buildExportDownload();
    if (!download) {
      feedback.show("error", t("dictionary.exportEmpty"));
      return;
    }
    downloadTextFile(download.filename, download.content, "application/json");
    feedback.show(
      "success",
      t("dictionary.exportSuccess", {
        count: download.count,
        filename: download.filename,
      }),
    );
  } catch (err) {
    feedback.show("error", extractErrorMessage(err));
    captureError(err, { source: "dictionary-export" });
  } finally {
    isExporting.value = false;
  }
}

function triggerImport() {
  importFileInput.value?.click();
}

async function handleImportFileSelected(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  // 清空 input，讓使用者能重複選同一個檔
  input.value = "";
  if (!file || isImporting.value) return;

  if (file.size > DICTIONARY_IMPORT_MAX_FILE_BYTES) {
    feedback.show("error", t("dictionary.importTooLarge"));
    return;
  }

  try {
    isImporting.value = true;
    const content = await file.text();
    const result = await vocabularyStore.importFromFileContent(file.name, content);
    if (!result) {
      feedback.show("error", t("dictionary.importEmpty"));
      return;
    }
    feedback.show(
      "success",
      t("dictionary.importSuccess", {
        added: result.added,
        merged: result.merged,
        skipped: result.skipped,
      }),
    );
  } catch (err) {
    const message = extractErrorMessage(err);
    const key =
      message === "INVALID_JSON" || message === "INVALID_FORMAT"
        ? "dictionary.importInvalidFile"
        : message === "TOO_MANY_ENTRIES"
          ? "dictionary.importTooManyEntries"
          : "dictionary.importFailed";
    feedback.show(
      "error",
      t(key, { error: message, limit: DICTIONARY_IMPORT_MAX_ENTRIES }),
    );
    captureError(err, { source: "dictionary-import" });
  } finally {
    isImporting.value = false;
  }
}

function formatDate(dateString: string): string {
  try {
    // SQLite created_at 儲存為 UTC 且不帶時區後綴，附加 "Z" 確保以 UTC 解析
    const date = new Date(dateString + "Z");
    return date.toLocaleDateString(locale.value, {
      year: "numeric",
      month: "2-digit",
      day: "2-digit",
    });
  } catch {
    return dateString;
  }
}

onMounted(async () => {
  try {
    await vocabularyStore.fetchTermList();
  } catch (err) {
    feedback.show("error", t("dictionary.loadFailed"));
    captureError(err, { source: "dictionary-view-mount" });
  }
});

onBeforeUnmount(() => {
  feedback.clearTimer();
});
</script>

<template>
  <div class="p-6">
    <p v-if="permissions.status?.accessibility === 'denied'" role="alert" class="text-sm text-warning">{{ $t('permissionHealth.impacts.accessibility') }}</p>
    <p v-if="permissions.status?.inputMonitoring === 'denied'" role="alert" class="text-sm text-warning">{{ $t('permissionHealth.impacts.inputMonitoring') }}</p>
    <p v-if="permissions.status?.accessibility === 'granted' && !permissions.status.monitorsReady" role="alert" class="text-sm text-warning">{{ $t('permissionHealth.impacts.monitors') }}</p>

    <InboxSection />

    <!-- Page header -->
    <div class="flex flex-wrap items-center justify-between gap-4">
      <div class="flex flex-wrap items-center gap-2">
        <VocabularyCleanup />
        <Badge variant="secondary">{{ $t("dictionary.termCount", { count: vocabularyStore.termCount }) }}</Badge>
        <Button
          variant="outline"
          size="sm"
          :disabled="isExporting"
          @click="handleExport"
        >
          <Download class="h-4 w-4 mr-1" />{{ $t("dictionary.export") }}
        </Button>
        <Button
          variant="outline"
          size="sm"
          :disabled="isImporting"
          @click="triggerImport"
        >
          <Upload class="h-4 w-4 mr-1" />{{ $t("dictionary.import") }}
        </Button>
        <input
          ref="importFileInput"
          type="file"
          accept=".json,.txt,.csv,application/json,text/plain,text/csv"
          class="hidden"
          @change="handleImportFileSelected"
        />
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <div class="relative">
          <Search class="pointer-events-none absolute left-2.5 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
          <Input
            v-model="searchQuery"
            :placeholder="$t('dictionary.searchPlaceholder')"
            class="w-48 pl-8"
          />
        </div>
        <div class="flex flex-col">
          <Input
            v-model="newTermInput"
            :placeholder="$t('dictionary.inputPlaceholder')"
            class="w-48"
            @keydown.enter="handleAddTermKeydown"
          />
          <p v-if="showDuplicateHint" class="mt-1 text-xs text-destructive">
            {{ $t("dictionary.duplicateEntry") }}
          </p>
        </div>
        <Button
          size="sm"
          :disabled="isAddDisabled || showDuplicateHint"
          @click="handleAddTerm"
        >
          <Plus class="h-4 w-4 mr-1" />{{ $t("dictionary.add") }}
        </Button>
      </div>
    </div>

    <!-- Description -->
    <div class="mt-4 rounded-lg border border-border bg-muted/50 p-4">
      <div class="flex gap-3">
        <Info class="mt-0.5 h-4 w-4 flex-shrink-0 text-muted-foreground" />
        <div class="space-y-1 text-sm text-muted-foreground">
          <p>{{ $t("dictionary.description") }}</p>
          <p>{{ $t("dictionary.weightDescription", { limit: 50 }) }}</p>
          <p>{{ $t("dictionary.transferHint") }}</p>
        </div>
      </div>
    </div>

    <!-- Feedback message -->
    <transition name="feedback-fade">
      <p
        v-if="feedback.message.value !== ''"
        class="mt-3 text-sm text-destructive"
      >
        {{ feedback.message.value }}
      </p>
    </transition>

    <!-- Loading state -->
    <div v-if="vocabularyStore.isLoading" class="mt-6 text-center text-muted-foreground">
      {{ $t("dictionary.loading") }}
    </div>

    <!-- Empty state -->
    <div v-else-if="vocabularyStore.termCount === 0" class="mt-6">
      <Card>
        <div class="px-4 py-8 text-center text-muted-foreground">
          {{ $t("dictionary.emptyState") }}
        </div>
      </Card>
    </div>

    <!-- Dictionary sections -->
    <div v-else class="mt-6 space-y-6">
      <!-- AI Recommended Section -->
      <Card>
        <CardHeader class="pb-3">
          <div class="flex items-center gap-2">
            <CardTitle class="text-base">
              <Bot class="inline h-4 w-4 mr-1" />
              {{ $t("dictionary.aiRecommended") }}
            </CardTitle>
            <Badge v-if="vocabularyStore.aiSuggestedTermList.length > 0" variant="secondary">
              {{ $t("dictionary.aiTermCount", { count: vocabularyStore.aiSuggestedTermList.length }) }}
            </Badge>
          </div>
        </CardHeader>
        <CardContent>
          <div
            v-if="vocabularyStore.aiSuggestedTermList.length === 0"
            class="py-4 text-center text-sm text-muted-foreground"
          >
            {{
              settingsStore.isSmartDictionaryEnabled
                ? $t("dictionary.noAiSuggestionsEnabled")
                : $t("dictionary.noAiSuggestions")
            }}
          </div>
          <div
            v-else-if="filteredAiTermList.length === 0"
            class="py-4 text-center text-sm text-muted-foreground"
          >
            {{ $t("dictionary.noSearchResults") }}
          </div>
          <Table v-else>
            <TableHeader>
              <TableRow>
                <TableHead class="w-full">{{ $t("dictionary.termHeader") }}</TableHead>
                <TableHead class="w-24 text-center">{{ $t("dictionary.weight") }}</TableHead>
                <TableHead class="w-40">{{ $t("dictionary.dateHeader") }}</TableHead>
                <TableHead class="w-24 text-right">{{ $t("dictionary.actionHeader") }}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="entry in filteredAiTermList" :key="entry.id">
                <TableCell class="font-medium text-foreground">
                  <Input
                    v-if="editingTermId === entry.id"
                    v-model="editingDraft"
                    data-editing-input
                    :readonly="isSavingEdit"
                    class="h-8"
                    @keydown="handleEditKeydown($event, entry)"
                  />
                  <template v-else>{{ entry.term }}</template>
                </TableCell>
                <TableCell class="text-center">
                  <Badge :variant="getWeightVariant(entry.weight)">{{ entry.weight }}</Badge>
                </TableCell>
                <TableCell class="text-muted-foreground">{{ formatDate(entry.createdAt) }}</TableCell>
                <TableCell class="text-right whitespace-nowrap">
                  <template v-if="editingTermId === entry.id">
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.save')"
                      :disabled="isSavingEdit || !editingDraft.trim()"
                      @click="saveEdit(entry)"
                    >
                      <Check class="h-4 w-4" />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.cancel')"
                      :disabled="isSavingEdit"
                      @click="cancelEdit"
                    >
                      <X class="h-4 w-4" />
                    </Button>
                  </template>
                  <template v-else>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.edit')"
                      :disabled="isSavingEdit"
                      @click="startEdit(entry)"
                    >
                      <Pencil class="h-4 w-4" />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      class="text-destructive"
                      :disabled="removingTermIdSet.has(entry.id)"
                      @click="handleRemoveTerm(entry.id, entry.term)"
                    >
                      <Trash2 class="h-4 w-4" />
                    </Button>
                  </template>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <!-- Manual Section -->
      <Card>
        <CardHeader class="pb-3">
          <CardTitle class="text-base">
            <Hand class="inline h-4 w-4 mr-1" />
            {{ $t("dictionary.manualAdded") }}
          </CardTitle>
        </CardHeader>
        <CardContent>
          <Table v-if="filteredManualTermList.length > 0">
            <TableHeader>
              <TableRow>
                <TableHead class="w-full">{{ $t("dictionary.termHeader") }}</TableHead>
                <TableHead class="w-24 text-center">{{ $t("dictionary.weight") }}</TableHead>
                <TableHead class="w-40">{{ $t("dictionary.dateHeader") }}</TableHead>
                <TableHead class="w-24 text-right">{{ $t("dictionary.actionHeader") }}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              <TableRow v-for="entry in filteredManualTermList" :key="entry.id">
                <TableCell class="font-medium text-foreground">
                  <Input
                    v-if="editingTermId === entry.id"
                    v-model="editingDraft"
                    data-editing-input
                    :readonly="isSavingEdit"
                    class="h-8"
                    @keydown="handleEditKeydown($event, entry)"
                  />
                  <template v-else>{{ entry.term }}</template>
                </TableCell>
                <TableCell class="text-center">
                  <Badge :variant="getWeightVariant(entry.weight)">{{ entry.weight }}</Badge>
                </TableCell>
                <TableCell class="text-muted-foreground">{{ formatDate(entry.createdAt) }}</TableCell>
                <TableCell class="text-right whitespace-nowrap">
                  <template v-if="editingTermId === entry.id">
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.save')"
                      :disabled="isSavingEdit || !editingDraft.trim()"
                      @click="saveEdit(entry)"
                    >
                      <Check class="h-4 w-4" />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.cancel')"
                      :disabled="isSavingEdit"
                      @click="cancelEdit"
                    >
                      <X class="h-4 w-4" />
                    </Button>
                  </template>
                  <template v-else>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      :title="$t('dictionary.edit')"
                      :disabled="isSavingEdit"
                      @click="startEdit(entry)"
                    >
                      <Pencil class="h-4 w-4" />
                    </Button>
                    <Button
                      variant="ghost"
                      size="icon-sm"
                      class="text-destructive"
                      :disabled="removingTermIdSet.has(entry.id)"
                      @click="handleRemoveTerm(entry.id, entry.term)"
                    >
                      <Trash2 class="h-4 w-4" />
                    </Button>
                  </template>
                </TableCell>
              </TableRow>
            </TableBody>
          </Table>
          <div v-else class="py-4 text-center text-sm text-muted-foreground">
            {{
              vocabularyStore.manualTermList.length > 0
                ? $t("dictionary.noSearchResults")
                : $t("dictionary.emptyState")
            }}
          </div>
        </CardContent>
      </Card>
    </div>
  </div>
</template>

<style scoped>
.feedback-fade-enter-active,
.feedback-fade-leave-active {
  transition: opacity 180ms ease;
}

.feedback-fade-enter-from,
.feedback-fade-leave-to {
  opacity: 0;
}
</style>
