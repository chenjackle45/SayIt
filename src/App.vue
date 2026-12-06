<script setup lang="ts">
import { Button } from "./components/ui/button";
import { computed, onMounted, onUnmounted } from "vue";
import type { UnlistenFn } from "@tauri-apps/api/event";
import NotchHud from "./components/NotchHud.vue";
import { getCurrentWindow, Window } from "@tauri-apps/api/window";
import { useVoiceFlowStore } from "./stores/useVoiceFlowStore";
import { useSettingsStore } from "./stores/useSettingsStore";
import { useVocabularyStore } from "./stores/useVocabularyStore";
import { connectToDatabase } from "./lib/database";
import {
  listenToEvent,
  SETTINGS_UPDATED,
  VOCABULARY_CHANGED,
  waitForDatabaseReady,
} from "./composables/useTauriEvents";
import type { SettingsUpdatedPayload } from "./types/events";
import { useI18n } from "vue-i18n";

const { t } = useI18n();
const voiceFlowStore = useVoiceFlowStore();
const settingsStore = useSettingsStore();
const vocabularyStore = useVocabularyStore();
let unlistenSettingsUpdated: UnlistenFn | null = null;
let unlistenVocabularyChanged: UnlistenFn | null = null;

const promptModeLabel = computed(() => {
  const mode = settingsStore.promptMode;
  switch (mode) {
    case "minimal":
      return t("settings.prompt.modeMinimal");
    case "active":
      return t("settings.prompt.modeActive");
    case "custom":
      return t("settings.prompt.modeCustom");
    default:
      return "";
  }
});

onMounted(async () => {
  console.log("[App] Mounted, initializing voice flow...");

  // 設定變更監聽須在任何 await 前註冊，避免啟動期錯過 Dashboard 的主題/設定同步
  unlistenSettingsUpdated = await listenToEvent<SettingsUpdatedPayload>(SETTINGS_UPDATED, (event) => {
    // 畫面文字開關立即生效：整批重讀要等金鑰刷新，期間錄音結束仍會讀到舊值
    if (event.payload?.key === "screenContextEnabled") {
      settingsStore.isScreenContextEnabled = event.payload.value === true;
    }
    void settingsStore.refreshCrossWindowSettings();
  });

  // 初始化 DB（供 vocabularyStore 使用）
  let isDatabaseReady = false;
  try {
    // 等 Dashboard 完成 migration 再存取連線池，避免併發破壞 migration。
    // 逾時（Dashboard 缺席或 migration 過久）才 fallback 直接連線；
    // connectToDatabase() 自帶 retry，HUD 的 DB 讀取亦各有錯誤處理。
    const databaseReady = await waitForDatabaseReady();
    if (!databaseReady) {
      console.warn("[App] DATABASE_READY 逾時，改用 connectToDatabase fallback");
    }
    await connectToDatabase();
    isDatabaseReady = true;
  } catch (err) {
    console.error("[App] Database init failed:", err);
  }

  // 載入詞彙（供 transcriber + enhancer 使用），DB 初始化失敗時跳過
  if (isDatabaseReady) {
    try {
      await vocabularyStore.fetchTermList();
    } catch (err) {
      console.error("[App] Vocabulary fetch failed:", err);
    }
  }

  // 監聽詞彙變更（Main Window 新增/刪除詞彙時同步）
  unlistenVocabularyChanged = await listenToEvent(
    VOCABULARY_CHANGED,
    () => {
      void vocabularyStore.fetchTermList();
    },
  );

  const appWindow = getCurrentWindow();
  await appWindow.show();
  await voiceFlowStore.initialize();

  // 啟動時直接顯示 main-window（dashboard），然後隱藏 overlay
  // gh-76：使用者開了「啟動時隱藏主視窗」就跳過；托盤選單／Reopen／再開一次仍可叫出
  if (!settingsStore.isStartHiddenEnabled) {
    try {
      const mainWindow = await Window.getByLabel("main-window");
      if (mainWindow) {
        await mainWindow.show();
        await mainWindow.setFocus();
      }
    } catch (err) {
      console.error("[App] startup: show main-window failed:", err);
    }
  }

  await appWindow.hide();
});

function handleRetry() {
  void voiceFlowStore.handleRetryTranscription();
}

onUnmounted(() => {
  unlistenSettingsUpdated?.();
  unlistenVocabularyChanged?.();
  voiceFlowStore.cleanup();
});
</script>

<template>
  <div class="h-screen w-screen bg-transparent">
    <div v-if="voiceFlowStore.hasUnsavedRecording" class="fixed inset-0 z-50 flex flex-col items-start justify-center gap-1 bg-background p-2 text-foreground">
      <span class="max-h-12 overflow-y-auto break-all text-xs">{{ voiceFlowStore.message }}</span>
      <div class="flex gap-2">
        <Button size="sm" :disabled="voiceFlowStore.isSavingRecording" @click="voiceFlowStore.retrySaveRecording()">{{ $t('voiceFlow.retrySave') }}</Button>
        <Button size="sm" variant="destructive" :disabled="voiceFlowStore.isSavingRecording" @click="voiceFlowStore.discardUnsavedRecording()">{{ $t('voiceFlow.discard') }}</Button>
      </div>
    </div>
    <NotchHud
      :status="voiceFlowStore.status"
      :is-time-limit-reached="voiceFlowStore.isTimeLimitReached"
      :message="voiceFlowStore.message"
      :recording-elapsed-seconds="voiceFlowStore.recordingElapsedSeconds"
      :can-retry="voiceFlowStore.canRetry"
      :pasted-character-count="voiceFlowStore.pastedCharacterCount"
      :paste-unenhanced-reason="voiceFlowStore.pasteUnenhancedReason"
      :is-retry-in-records-hint-visible="voiceFlowStore.isRetryInRecordsHintVisible"
      :prompt-mode-label="promptModeLabel"
      :mode-switch-label="voiceFlowStore.modeSwitchLabel"
      :is-edit-mode="voiceFlowStore.isEditMode"
      @retry="handleRetry"
    />
  </div>
</template>
