<script setup lang="ts">
import { invoke } from "@tauri-apps/api/core";
import { BookOpen, KeyRound, LockKeyhole, QrCode, SlidersHorizontal, TriangleAlert } from "lucide-vue-next";
import { onBeforeUnmount, ref, shallowRef } from "vue";
import { useI18n } from "vue-i18n";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { listenToEvent, MAIN_WINDOW_VISIBILITY, SYNC_SENT } from "@/composables/useTauriEvents";
import type { MainWindowVisibilityPayload, SyncSentPayload } from "@/types/events";
import { useSyncStore } from "@/stores/useSyncStore";

const FPS = 5;
const SLICES_PER_HEADER = 4;
const QUIET_ZONE = 4;
const PROVIDERS: Record<string, string> = {
  groq: "Groq", openai: "OpenAI", anthropic: "Anthropic", gemini: "Gemini",
};

const { t } = useI18n();
const store = useSyncStore();
const summary = shallowRef<Awaited<ReturnType<typeof store.prepareSyncSession>>["summary"]>();
const estimate = ref("");
const error = ref("");
const phase = ref("idle");
let hasSeenSummary = false;
const seconds = ref(0);
const sent = ref(false);
const candidates = shallowRef<string[]>([]);
const host = ref<string | null>(null);
const wifiOnly = ref(false);
let sid: string | undefined;
const frame = shallowRef();
let generation = 0;
let timer: ReturnType<typeof setInterval>;

async function encodeFrame(text: string) {
  const { size, dark } = await invoke<{ size: number; dark: boolean[] }>("encode_qr_matrix", { text });
  let path = "";
  dark.forEach((black, i) => {
    if (black) path += `M${i % size + QUIET_ZONE} ${Math.floor(i / size) + QUIET_ZONE}h1v1h-1z`;
  });
  return { size: size + 2 * QUIET_ZONE, path };
}

function close() {
  generation++;
  clearInterval(timer);
  if (sid) void store.closeSyncSession(sid);
  sid = undefined;
  sent.value = false;
  frame.value = undefined;
  phase.value = "idle";
  summary.value = undefined;
}

function play(frames: Awaited<ReturnType<typeof encodeFrame>>[], deadline: number) {
  let tick = 0;
  let slice = 0;
  function advance() {
    seconds.value = Math.ceil((deadline - Date.now()) / 1000);
    if (seconds.value <= 0) return close();
    frame.value = frames.length === 1 || tick++ % (SLICES_PER_HEADER + 1) === 0
      ? frames[0]
      : frames[1 + slice++ % (frames.length - 1)];
  }
  timer = setInterval(advance, 1000 / FPS);
  advance();
}

async function prepare(preferred?: string) {
  if (phase.value !== "idle") return;
  const display = hasSeenSummary;
  const current = generation;
  phase.value = display ? "display" : "summary";
  summary.value = undefined;
  error.value = "";
  const result = await store.prepareSyncSession(display ? { preferred, isCurrent: () => current === generation } : undefined);
  if (current !== generation) {
    if (result.session) void store.closeSyncSession(result.session.sid);
    return;
  }
  if (result.error !== undefined) {
    phase.value = "idle";
    error.value = t(`sync.errors.${result.error}`, { bytes: result.len });
    return;
  }
  const session = result.session;
  if (!session) {
    phase.value = "idle";
    hasSeenSummary = true;
    summary.value = result.summary;
    const n = result.n;
    estimate.value = n > 60 ? t("sync.wifiOnly") : t("sync.estimate", { n, seconds: Math.ceil(n / 4) });
    return;
  }

  // 先接管入口，第一張矩陣尚未回來也能關閉。
  sid = session.sid;
  const frames = [];
  for (const text of [session.header, ...session.slices]) {
    const encoded = await encodeFrame(text).catch(() => null);
    if (current !== generation) return;
    if (!encoded) {
      close();
      error.value = t("sync.errors.SESSION_FAILED");
      return;
    }
    frames.push(encoded);
  }
  summary.value = result.summary;
  candidates.value = session.candidates;
  host.value = session.host;
  wifiOnly.value = session.n === 0;
  estimate.value = t("sync.estimate", { n: session.n, seconds: session.estimatedSeconds });
  play(frames, session.expiresAt);
}

function changeNetwork(value: unknown) {
  if (typeof value !== "string" || value === host.value) return;
  close();
  void prepare(value);
}

function setVisible(visible: boolean) {
  if (visible) {
    if (phase.value === "paused") {
      phase.value = "idle";
      void prepare();
    }
  } else if (phase.value === "display") {
    close();
  } else if (phase.value === "summary") {
    generation++;
    phase.value = "paused";
  }
}

function onVisibilityChange() {
  setVisible(document.visibilityState === "visible");
}

const unlisten = listenToEvent<MainWindowVisibilityPayload>(MAIN_WINDOW_VISIBILITY, ({ payload }) => setVisible(payload));
const unlistenSent = listenToEvent<SyncSentPayload>(SYNC_SENT, ({ payload }) => {
  if (payload.sid === sid) sent.value = true;
});
document.addEventListener("visibilitychange", onVisibilityChange);
onBeforeUnmount(() => {
  void unlisten.then(stop => stop());
  void unlistenSent.then(stop => stop());
  document.removeEventListener("visibilitychange", onVisibilityChange);
  close();
});
void prepare();
</script>

<template>
  <section class="flex min-h-full flex-col items-center justify-center px-4 py-5 text-center text-sm">
    <template v-if="frame">
      <div class="flex w-full flex-wrap items-center justify-center gap-[18px]">
        <div class="w-[360px] shrink-0">
          <svg
            role="img" :aria-label="t('sync.display')" class="size-[360px] rounded-2xl ring-1 ring-border"
            :viewBox="`0 0 ${frame.size} ${frame.size}`"
          >
            <rect width="100%" height="100%" fill="white" />
            <path :d="frame.path" fill="black" shape-rendering="crispEdges" />
          </svg>
          <div class="mt-2 flex flex-wrap justify-center gap-x-3 text-[13px] tabular-nums">
            <span>{{ host ? (wifiOnly ? "Wi-Fi" : "QR + Wi-Fi") : "QR" }}</span>
            <span v-if="!wifiOnly">{{ estimate }}</span>
            <span>{{ t("sync.remaining", { time: Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0') }) }}</span>
          </div>
        </div>
        <div class="w-[212px] text-left">
          <h2 role="status" class="text-lg font-semibold">{{ t(sent ? "sync.sent" : "sync.waiting") }}</h2>
          <p v-if="wifiOnly" class="mt-2 font-medium">{{ t("sync.wifiOnly") }}</p>
          <ol class="my-4 list-decimal space-y-3 pl-5 text-muted-foreground">
            <li>{{ t("sync.open") }}</li>
            <li>{{ t("sync.camera") }}</li>
            <li>{{ t("sync.aim") }}</li>
          </ol>
          <div v-if="candidates.length >= 2" class="mb-4 space-y-2">
            <Label for="sync-network">{{ t("sync.changeNetwork") }}</Label>
            <Select :model-value="host" @update:model-value="changeNetwork">
              <SelectTrigger id="sync-network" class="w-full">
                <SelectValue placeholder="QR" />
              </SelectTrigger>
              <SelectContent>
                <SelectItem v-for="ip in candidates" :key="ip" :value="ip">{{ ip }}</SelectItem>
              </SelectContent>
            </Select>
          </div>
          <Button variant="outline" @click="close">{{ t("sync.close") }}</Button>
        </div>
      </div>
      <p class="mt-3 flex max-w-2xl gap-2 rounded-xl bg-destructive/10 px-3.5 py-3 text-left text-[13px] leading-relaxed text-destructive">
        <TriangleAlert class="size-5 shrink-0" />{{ t("sync.warning") }}
      </p>
    </template>
    <template v-else>
      <p v-if="phase !== 'idle'" role="status">{{ t("sync.loading") }}</p>
      <p v-else-if="error" role="alert" class="mb-5 max-w-md text-destructive">{{ error }}</p>
      <h2 v-else-if="!summary" class="mb-6 text-2xl font-semibold">{{ t("sync.expired") }}</h2>
      <template v-else>
        <h2 class="mb-2 text-2xl font-semibold tracking-tight">{{ t("sync.heading") }}</h2>
        <p>{{ t("sync.update") }}</p>
        <div class="mt-[22px] flex w-full max-w-[410px] divide-x">
          <div
            v-for="item in [
              { icon: KeyRound, label: 'keys', count: summary.keyCount },
              { icon: SlidersHorizontal, label: 'settings', count: summary.settingsCount },
              { icon: BookOpen, label: 'vocab', count: summary.vocabCount },
            ]" :key="item.label" class="flex-1 text-[13px]"
          >
            <span class="flex items-center justify-center gap-1.5 text-muted-foreground">
              <component :is="item.icon" class="size-4" />{{ t('sync.' + item.label) }}
            </span>
            <b class="mr-1 text-2xl font-semibold">{{ item.count }}</b>{{ t('sync.' + item.label + 'Unit') }}
          </div>
        </div>
        <div class="my-5 grid w-full max-w-[398px] grid-cols-2 gap-x-6 gap-y-2 border-y px-5 py-4 font-medium">
          <span v-for="id in summary.providers" :key="id">{{ PROVIDERS[id] }}</span>
        </div>
        <p class="mb-1.5 text-muted-foreground">{{ estimate }}</p>
        <p class="mb-2.5 text-[13px] font-semibold text-destructive">{{ t("sync.notice") }}</p>
      </template>
      <Button v-if="phase === 'idle'" class="h-11 min-w-[215px] text-base" @click="prepare()">
        <QrCode />{{ t("sync.display") }}
      </Button>
      <p class="mt-2.5 flex items-center gap-1.5 text-[13px] text-muted-foreground">
        <LockKeyhole class="size-4" />{{ t("sync.privacy") }}
      </p>
      <div class="mt-3.5 max-w-[420px] border-t pt-2.5 text-left text-[13px] leading-relaxed text-muted-foreground">
        <strong class="mb-1 block text-foreground">{{ t("sync.voice") }}</strong>
        {{ t("sync.transcription") }}<br>{{ t("sync.enhancement") }}
      </div>
    </template>
    <p v-if="summary?.skipped.length" class="mt-2 text-destructive">
      {{ t("sync.skipped", { providers: summary.skipped.map(id => PROVIDERS[id]).join(", ") }) }}
    </p>
  </section>
</template>
