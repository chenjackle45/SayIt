<script setup lang="ts">
import { computed, nextTick } from "vue";
import { useI18n } from "vue-i18n";
import { Button } from "@/components/ui/button";
import { usePermissionHealth } from "@/composables/usePermissionHealth";
import { useRouter } from "vue-router";
import { useSettingsStore } from "@/stores/useSettingsStore";

// 側欄底部狀態：是否就緒、怎麼開始說話、目前整理服務與模式。
// 一律讀實際設定（不寫死 Right ⌘），快捷鍵或模式在任何視窗改了都會跟著更新。
const { t } = useI18n();
const settingsStore = useSettingsStore();
const { count } = usePermissionHealth();
const router = useRouter();
async function openPermissionHealth() {
  await router.push("/settings/general#permission-health");
  await nextTick();
  document.getElementById("permission-health")?.scrollIntoView({ block: "center" });
}

const triggerKeyLabel = computed(() => {
  const key = settingsStore.hotkeyConfig?.triggerKey;
  return key ? settingsStore.getTriggerKeyDisplayName(key) : "";
});

const talkHint = computed(() =>
  settingsStore.triggerMode === "toggle"
    ? t("mainApp.status.pressToTalk")
    : t("mainApp.status.holdToTalk"),
);

const promptModeLabel = computed(() => {
  switch (settingsStore.promptMode) {
    case "active":
      return t("settings.prompt.modeActive");
    case "custom":
      return t("settings.prompt.modeCustom");
    default:
      return t("settings.prompt.modeMinimal");
  }
});
</script>

<template>
  <div class="flex flex-col gap-1 text-xs" data-testid="sidebar-status">
    <Button v-if="count" size="sm" variant="ghost" class="justify-start text-warning" @click="openPermissionHealth">
      {{ t('permissionHealth.count', { count }) }}
    </Button>
    <div v-if="triggerKeyLabel" class="flex flex-wrap items-center gap-1 text-muted-foreground">
      <span>{{ talkHint }}</span>
      <kbd
        class="rounded border border-sidebar-border bg-sidebar-accent px-1.5 py-px font-sans text-[11px] text-sidebar-foreground"
      >{{ triggerKeyLabel }}</kbd>
    </div>
    <div class="text-muted-foreground">
      {{ settingsStore.llmProviderDisplayName }} · {{ promptModeLabel }}
    </div>
  </div>
</template>
