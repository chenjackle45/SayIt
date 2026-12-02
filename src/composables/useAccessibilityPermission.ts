import { computed, ref, onScopeDispose, toValue, watch } from "vue";
import type { MaybeRefOrGetter } from "vue";
import { useI18n } from "vue-i18n";
import { usePermissionStatusStore } from "@/stores/usePermissionStatusStore";

// 舊介面轉接；所有觀察者共用查詢與恢復，完成前不回呼。
export function useAccessibilityPermission(active: MaybeRefOrGetter<boolean>, onGranted?: () => void) {
  const store = usePermissionStatusStore();
  const { t } = useI18n();
  const requiredRevision = ref(Infinity);
  let unsubscribe: (() => void) | undefined;
  watch(() => toValue(active), (enabled) => {
    requiredRevision.value = store.revision + 1;
    unsubscribe?.();
    unsubscribe = enabled ? store.subscribe() : undefined;
    if (enabled) void store.refreshVisible();
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => unsubscribe?.());
  watch(() => toValue(active) && store.revision >= requiredRevision.value && store.ready, (ready) => { if (ready) onGranted?.(); }, { immediate: true });
  return {
    hasPermission: computed(() => toValue(active) && store.revision >= requiredRevision.value && store.ready),
    hasCheckedPermission: computed(() => toValue(active) && store.checked),
    isReinitializing: computed(() => toValue(active) && store.recovering),
    reinitializeError: computed(() => toValue(active) && store.recoveryFailed ? t("accessibility.reinitializeError") : null),
    openSettings: () => store.openSettings("accessibility"),
  };
}
