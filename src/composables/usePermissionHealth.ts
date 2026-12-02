import { computed, onScopeDispose } from "vue";
import { usePermissionStatusStore } from "@/stores/usePermissionStatusStore";
import { useSettingsStore } from "@/stores/useSettingsStore";

export function usePermissionHealth() {
  const permissions = usePermissionStatusStore();
  const settings = useSettingsStore();
  onScopeDispose(permissions.subscribe());
  const rows = computed(() => {
    const status = permissions.status;
    const rows: { id: string; state: string; problem: boolean; action?: string; destination?: string }[] = [];
    for (const id of ["accessibility", "inputMonitoring", "microphone"] as const) {
      const state = status?.[id] ?? "unknown";
      rows.push({ id, state, problem: state === "denied", ...(state !== "restricted" && state !== "notApplicable" ? { action: "system", destination: id } : {}) });
    }
    if (status?.accessibility === "granted" && !status.monitorsReady) rows.push({ id: "monitors", state: "denied", problem: true, action: "retry" });
    rows.push({ id: "dictionary", state: settings.isSmartDictionaryEnabled ? "granted" : "denied", problem: !settings.isSmartDictionaryEnabled, action: "settings", destination: "/settings/ai#smart-dictionary-toggle" });
    const groqError = Boolean(settings.keychainReadErrors.groq);
    rows.push({ id: "transcriptionKey", state: groqError ? "error" : settings.hasApiKey ? "granted" : "denied", problem: groqError || !settings.hasApiKey, action: "settings", destination: "/settings/general#groq-api-key" });
    const keyError = Boolean(settings.keychainReadErrors[settings.selectedLlmProviderId]);
    rows.push({ id: "apiKey", state: keyError ? "error" : settings.hasLlmApiKey ? "granted" : "denied", problem: keyError || !settings.hasLlmApiKey, action: "settings", destination: "/settings/ai" });
    return rows;
  });
  const count = computed(() => rows.value.filter(row => row.problem).length);
  return { permissions, rows, count };
}
