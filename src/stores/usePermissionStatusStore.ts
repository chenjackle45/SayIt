import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { useSettingsStore } from "@/stores/useSettingsStore";
import { captureError } from "@/lib/sentry";

export type PermissionState = "granted" | "denied" | "notDetermined" | "restricted" | "unknown" | "notApplicable";
export interface PermissionStatus {
  accessibility: PermissionState;
  inputMonitoring: PermissionState;
  microphone: PermissionState;
  monitorsReady: boolean;
}
export const usePermissionStatusStore = defineStore("permission-status", () => {
  const settings = useSettingsStore();
  const status = ref<PermissionStatus | null>(null);
  const recovering = ref(false);
  const recoveryFailed = ref(false);
  const checked = ref(false);
  const revision = ref(0);
  let query: Promise<boolean> | null = null;
  let recovery: Promise<void> | null = null;
  let attempted = false;
  let subscribers = 0;
  let timer: ReturnType<typeof setInterval> | null = null;
  const ready = computed(() => checked.value && status.value?.accessibility === "granted" && status.value.monitorsReady && !recovering.value);

  function ensure(retry = false): Promise<void> {
    if (recovery) return recovery;
    if (retry) attempted = false;
    if (attempted) return Promise.resolve();
    attempted = true;
    recovering.value = true;
    recoveryFailed.value = false;
    recovery = invoke<void>("ensure_input_monitors").then(() => {
      attempted = false;
      if (status.value) status.value = { ...status.value, monitorsReady: true };
    }).catch((error: unknown) => {
      recoveryFailed.value = true;
      captureError(error, { source: "accessibility", step: "reinitialize" });
    }).finally(() => { recovering.value = false; recovery = null; });
    return recovery;
  }
  function refresh(): Promise<boolean> {
    if (query) return query;
    query = (async () => {
      try {
        const next = await invoke<PermissionStatus>("get_permission_status");
        if (next.monitorsReady || next.accessibility !== status.value?.accessibility || next.inputMonitoring !== status.value?.inputMonitoring) {
          attempted = false;
          recoveryFailed.value = false;
        }
        status.value = next;
        checked.value = true;
        if (next.accessibility === "granted" && !next.monitorsReady) await ensure();
        revision.value++;
        return true;
      } catch (error) { captureError(error, { source: "accessibility", step: "check-permission" }); return false; }
    })().finally(() => { query = null; });
    return query;
  }
  async function isVisible() {
    if (document.visibilityState === "hidden") return false;
    try { return await getCurrentWindow().isVisible(); } catch { return false; }
  }
  async function refreshVisible() {
    return await isVisible() ? refresh() : false;
  }
  function subscribe() {
    subscribers++;
    if (subscribers === 1) {
      let lastCheck = Date.now();
      timer = setInterval(async () => {
        if (await isVisible()) { lastCheck = Date.now(); await refresh(); return; }
        const pending = !status.value || !status.value.monitorsReady ||
          [status.value.accessibility, status.value.inputMonitoring, status.value.microphone].includes("denied") ||
          !settings.isSmartDictionaryEnabled || !settings.hasApiKey || !settings.hasLlmApiKey ||
          Boolean(settings.keychainReadErrors.groq || settings.keychainReadErrors[settings.selectedLlmProviderId]);
        if (pending && Date.now() - lastCheck >= 10000) {
          lastCheck = Date.now();
          await refresh();
        }
      }, 2000);
      document.addEventListener("visibilitychange", refreshVisible);
      window.addEventListener("focus", refreshVisible);
      void refreshVisible();
    }
    return () => {
      subscribers--;
      if (subscribers === 0) {
        if (timer) clearInterval(timer);
        timer = null;
        document.removeEventListener("visibilitychange", refreshVisible);
        window.removeEventListener("focus", refreshVisible);
      }
    };
  }
  async function openSettings(pane: "accessibility" | "inputMonitoring" | "microphone") {
    try { await invoke("open_privacy_settings", { pane }); }
    catch (error) { captureError(error, { source: "accessibility", step: "open-settings" }); }
  }
  return { status, recovering, recoveryFailed, checked, revision, ready, refresh, ensure, subscribe, openSettings, refreshVisible };
});
