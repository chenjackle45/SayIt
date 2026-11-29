<script setup lang="ts">
import { ref } from "vue";
import { useI18n } from "vue-i18n";
import { Button } from "@/components/ui/button";
import {
  Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle,
} from "@/components/ui/dialog";
import { useAccessibilityPermission } from "@/composables/useAccessibilityPermission";
import { useSettingsStore } from "@/stores/useSettingsStore";
import { captureError } from "@/lib/sentry";

const emit = defineEmits<{ later: [] }>();
const { t } = useI18n();
const settingsStore = useSettingsStore();
const isPermissionCheckActive = ref(true);
const hasSaveError = ref(false);
const { isReinitializing, reinitializeError, openSettings } = useAccessibilityPermission(
  isPermissionCheckActive,
  () => {
    void settingsStore.clearMigrationNotice().catch((error) => {
      isPermissionCheckActive.value = false;
      hasSaveError.value = true;
      console.error("[migration-notice] 無法儲存授權完成狀態：", error);
      captureError(error, { source: "migration-notice", step: "save" });
    });
  },
);
</script>

<template>
  <Dialog :open="true" @update:open="emit('later')">
    <DialogContent>
      <DialogHeader>
        <DialogTitle>{{ t("migrationNotice.title") }}</DialogTitle>
        <DialogDescription>{{ t("migrationNotice.description") }}</DialogDescription>
      </DialogHeader>
      <p class="text-sm text-foreground">{{ t("migrationNotice.microphone") }}</p>
      <p class="text-sm text-foreground">{{ t("migrationNotice.accessibility") }}</p>
      <p class="text-sm text-muted-foreground">{{ t("migrationNotice.oldApp") }}</p>
      <p v-if="isReinitializing" class="text-sm text-muted-foreground">{{ t("accessibility.reinitializing") }}</p>
      <p v-if="reinitializeError" class="text-sm text-destructive">{{ reinitializeError }}</p>
      <p v-if="hasSaveError" class="text-sm text-destructive">{{ t("migrationNotice.saveError") }}</p>
      <DialogFooter>
        <Button variant="ghost" @click="emit('later')">{{ t("migrationNotice.later") }}</Button>
        <Button v-if="hasSaveError" @click="hasSaveError = false; isPermissionCheckActive = true">{{ t("records.retry") }}</Button>
        <Button v-else :disabled="isReinitializing" @click="openSettings">{{ t("accessibility.openSettings") }}</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
