<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import type { LlmProviderId } from "@/lib/modelRegistry";
import { useSettingsStore } from "@/stores/useSettingsStore";

const VISIBLE_SECONDS = 60;
const PROVIDER_NAMES: Record<LlmProviderId, string> = {
  groq: "Groq",
  openai: "OpenAI",
  anthropic: "Anthropic",
  gemini: "Gemini",
};

const props = defineProps<{ open: boolean }>();
const emit = defineEmits<{ "update:open": [value: boolean] }>();

const { t } = useI18n();
const settingsStore = useSettingsStore();

const isLoading = ref(false);
const QUIET_ZONE = 4;
const qrSize = ref(0);
const qrPath = ref("");
const providers = ref<LlmProviderId[]>([]);
const unreadable = ref<LlmProviderId[]>([]);
const errorMessage = ref("");
const secondsLeft = ref(VISIBLE_SECONDS);
let timer: ReturnType<typeof setInterval> | null = null;
// 每次開或關都加一：讀金鑰是非同步的，上一輪晚回來的結果不能蓋到這一輪
let generation = 0;

function names(list: LlmProviderId[]): string {
  return list.map((provider) => PROVIDER_NAMES[provider]).join("、");
}

function clearQr() {
  generation += 1;
  if (timer) clearInterval(timer);
  timer = null;
  isLoading.value = false;
  qrSize.value = 0;
  qrPath.value = "";
  providers.value = [];
  unreadable.value = [];
  errorMessage.value = "";
}

async function showQr() {
  clearQr();
  const current = generation;
  isLoading.value = true;
  const result = await settingsStore.prepareAndroidKeyQr();
  if (current !== generation) return;
  isLoading.value = false;
  if (result.status !== "ok") {
    errorMessage.value = t(`settings.androidKeyQr.${result.status}`);
    return;
  }
  const { size, dark } = result.qr;
  let path = "";
  dark.forEach((isDark, index) => {
    if (isDark) path += `M${(index % size) + QUIET_ZONE} ${Math.floor(index / size) + QUIET_ZONE}h1v1h-1z`;
  });
  qrSize.value = size + QUIET_ZONE * 2;
  qrPath.value = path;
  providers.value = result.providers;
  unreadable.value = result.unreadable;
  // 以實際截止時間倒數：電腦睡眠或視窗在背景時計時器會被延後，不能靠「每秒減一」
  const deadline = Date.now() + VISIBLE_SECONDS * 1000;
  secondsLeft.value = VISIBLE_SECONDS;
  timer = setInterval(() => {
    secondsLeft.value = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
    if (secondsLeft.value === 0) {
      clearQr();
      emit("update:open", false);
    }
  }, 1000);
}

// 主視窗按關閉只是隱藏：隱藏時就收起 QR，重新打開不會再看到金鑰
function closeWhenHidden() {
  if (document.visibilityState === "hidden" && props.open) {
    clearQr();
    emit("update:open", false);
  }
}

watch(
  () => props.open,
  (open) => {
    if (open) void showQr();
    else clearQr();
  },
  { immediate: true },
);

document.addEventListener("visibilitychange", closeWhenHidden);
onBeforeUnmount(() => {
  document.removeEventListener("visibilitychange", closeWhenHidden);
  clearQr();
});
</script>

<template>
  <Dialog :open="open" @update:open="emit('update:open', $event)">
    <DialogContent class="max-h-[90vh] overflow-y-auto sm:max-w-md">
      <DialogHeader>
        <DialogTitle>{{ t("settings.androidKeyQr.title") }}</DialogTitle>
        <DialogDescription>{{ t("settings.androidKeyQr.description") }}</DialogDescription>
      </DialogHeader>

      <p v-if="isLoading" class="text-sm text-muted-foreground">{{ t("settings.androidKeyQr.loading") }}</p>
      <p v-else-if="errorMessage" role="alert" class="text-sm text-destructive">{{ errorMessage }}</p>
      <div v-else-if="qrPath" class="flex flex-col items-center gap-3">
        <!-- QR 碼必須白底黑格才掃得到，這裡刻意不跟主題色 -->
        <svg
          class="w-60 rounded-lg"
          :viewBox="`0 0 ${qrSize} ${qrSize}`"
          shape-rendering="crispEdges"
          role="img"
          :aria-label="t('settings.androidKeyQr.title')"
        >
          <rect :width="qrSize" :height="qrSize" fill="#ffffff" />
          <path :d="qrPath" fill="#000000" />
        </svg>
        <p class="text-sm text-foreground">
          {{ t("settings.androidKeyQr.includes", { providers: names(providers) }) }}
        </p>
        <p v-if="unreadable.length" class="text-sm text-muted-foreground">
          {{ t("settings.androidKeyQr.unreadableOthers", { providers: names(unreadable) }) }}
        </p>
        <p role="note" class="rounded-md border border-destructive/40 bg-destructive/10 px-3 py-2 text-sm text-foreground">
          {{ t("settings.androidKeyQr.warning") }}
        </p>
        <p class="text-xs text-muted-foreground" aria-live="polite">
          {{ t("settings.androidKeyQr.countdown", { seconds: secondsLeft }) }}
        </p>
      </div>

      <DialogFooter>
        <Button variant="outline" @click="emit('update:open', false)">{{ t("settings.androidKeyQr.close") }}</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
</template>
