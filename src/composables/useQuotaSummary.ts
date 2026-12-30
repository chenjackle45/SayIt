import { computed, onScopeDispose, ref, watch } from "vue";
import { useI18n } from "vue-i18n";
import { useHistoryStore } from "../stores/useHistoryStore";
import { useSettingsStore } from "../stores/useSettingsStore";
import { formatDurationFromMs, formatNumber, formatWaitTime } from "../lib/formatUtils";
import {
  findLlmModelConfig,
  findWhisperModelConfig,
} from "../lib/modelRegistry";

const NOW_TICK_MS = 10_000;

interface QuotaDimension {
  /** 剩餘百分比，0–100 的整數（往下取，不高報） */
  remainingPercent: number;
  label: string;
  /** true＝只看得到這台電腦的用量，手機或其他裝置用掉的不在裡面 */
  isLocalEstimate: boolean;
}

/**
 * Groq 額度摘要。次數以 Groq 回應標頭為準（含所有裝置）；沒有標頭、以及 Groq 不提供的
 * 錄音長度與 tokens，用這台最近 1 小時／24 小時的記錄估算。
 */
export function useQuotaSummary() {
  const { t } = useI18n();
  const historyStore = useHistoryStore();
  const settingsStore = useSettingsStore();

  // 等待時間要自己倒數、時間到要自己變回來
  const nowMs = ref(Date.now());
  const ticker = setInterval(() => { nowMs.value = Date.now(); }, NOW_TICK_MS);
  onScopeDispose(() => clearInterval(ticker));
  // 剛收到新資料時立刻對時，等待時間才不會多算
  watch(() => historyStore.dashboardStats, () => { nowMs.value = Date.now(); }, { flush: "sync" });

  const quotaByModel = computed(() => historyStore.dashboardStats.groqQuotaByModel ?? {});
  const usageByModel = computed(() => historyStore.dashboardStats.recentUsageByModel ?? {});

  /** Groq 回報的每天上限高於免費方案＝付費。這個模型還沒回報過時，看同帳號的其他模型。 */
  function isPaidGroqModel(modelId: string, freeRpd: number): boolean {
    const limit = quotaByModel.value[modelId]?.limitRequests;
    return limit ? limit > freeRpd : Object.values(quotaByModel.value).some((quota) => (quota.limitRequests ?? 0) > freeRpd);
  }

  const isPaidWhisperProvider = computed(() => {
    const modelId = settingsStore.selectedWhisperModelId;
    return isPaidGroqModel(modelId, findWhisperModelConfig(modelId)?.freeQuotaRpd ?? Infinity);
  });

  // 付費偵測依 LLM provider id：openai / anthropic 為計費方案（無免費額度）；
  // groq / gemini 提供免費額度，groq 另看標頭判斷是不是付費帳號。
  const isPaidLlmProvider = computed(() => {
    const providerId = settingsStore.selectedLlmProviderId;
    if (providerId === "groq") {
      const modelId = settingsStore.selectedLlmModelId;
      return isPaidGroqModel(modelId, findLlmModelConfig(modelId)?.freeQuotaRpd ?? Infinity);
    }
    return providerId !== "gemini";
  });

  /** 正在被 Groq 擋住的模型；語音優先，因為語音被擋就完全不能用 */
  const blockedQuota = computed(() => {
    const modelIdList: string[] = [settingsStore.selectedWhisperModelId];
    if (settingsStore.selectedLlmProviderId === "groq") modelIdList.push(settingsStore.selectedLlmModelId);
    return modelIdList
      .map((modelId) => quotaByModel.value[modelId])
      .find((quota) => (quota?.blockedUntil ?? 0) > nowMs.value) ?? null;
  });
  const isQuotaBlocked = computed(() => blockedQuota.value !== null);
  const quotaBlockedLabel = computed(() => {
    const quota = blockedQuota.value;
    if (!quota) return "";
    return quota.isWaitKnown && quota.blockedUntil !== null
      ? t("records.quotaBlockedWait", { wait: formatWaitTime(quota.blockedUntil - nowMs.value) })
      : t("records.quotaBlocked");
  });

  function getUsedRequests(modelId: string, freeRpd: number) {
    const quota = quotaByModel.value[modelId];
    const limit = quota?.limitRequests ?? freeRpd;
    if (quota && quota.remainingRequests !== null) {
      const isRefilled = quota.resetAt !== null && quota.resetAt <= nowMs.value;
      return { used: isRefilled ? 0 : limit - quota.remainingRequests, limit, isLocalEstimate: false };
    }
    return { used: usageByModel.value[modelId]?.requestCount ?? 0, limit, isLocalEstimate: true };
  }

  function createDimension(used: number, limit: number, label: string, isLocalEstimate: boolean): QuotaDimension {
    return {
      remainingPercent: Math.max(0, Math.floor(((limit - used) * 100) / limit)),
      label: isLocalEstimate ? t("dashboard.quotaLocalEstimate", { label }) : label,
      isLocalEstimate,
    };
  }

  const hasAnyPaidProvider = computed(
    () => isPaidWhisperProvider.value || isPaidLlmProvider.value,
  );

  // Gemini 免費額度已不公開（依帳號浮動、僅能在 AI Studio 查詢）：
  // registry 將其 freeQuotaRpd 設 0 → 額度條自動略過，改以「今日用量」呈現
  const isQuotaHiddenLlmProvider = computed(() => {
    if (isPaidLlmProvider.value) return false;
    const lConfig = findLlmModelConfig(settingsStore.selectedLlmModelId);
    return (lConfig?.freeQuotaRpd ?? 0) === 0;
  });

  const quotaDimensionList = computed(() => {
    const dimensionList: QuotaDimension[] = [];

    const whisperModelId = settingsStore.selectedWhisperModelId;
    const whisperConfig = findWhisperModelConfig(whisperModelId);
    if (whisperConfig && !isPaidWhisperProvider.value) {
      const requests = getUsedRequests(whisperModelId, whisperConfig.freeQuotaRpd);
      dimensionList.push(createDimension(
        requests.used,
        requests.limit,
        t("dashboard.quotaWhisperRequests", { used: requests.used, limit: formatNumber(requests.limit) }),
        requests.isLocalEstimate,
      ));
      const usage = usageByModel.value[whisperModelId];
      const audioWindowList = [
        { key: "dashboard.quotaAudioHour", usedMs: usage?.lastHourBilledAudioMs ?? 0, limitMs: whisperConfig.freeQuotaAudioSecondsPerHour * 1000 },
        { key: "dashboard.quotaAudioDay", usedMs: usage?.billedAudioMs ?? 0, limitMs: whisperConfig.freeQuotaAudioSecondsPerDay * 1000 },
      ];
      for (const { key, usedMs, limitMs } of audioWindowList) {
        dimensionList.push(createDimension(
          usedMs,
          limitMs,
          t(key, { used: formatDurationFromMs(usedMs), limit: formatDurationFromMs(limitMs) }),
          true,
        ));
      }
    }

    const llmModelId = settingsStore.selectedLlmModelId;
    const llmConfig = findLlmModelConfig(llmModelId);
    if (llmConfig && llmConfig.freeQuotaRpd > 0 && !isPaidLlmProvider.value) {
      const requests = getUsedRequests(llmModelId, llmConfig.freeQuotaRpd);
      dimensionList.push(createDimension(
        requests.used,
        requests.limit,
        t("dashboard.quotaLlmRequests", { used: requests.used, limit: formatNumber(requests.limit) }),
        requests.isLocalEstimate,
      ));
      const usedTokens = usageByModel.value[llmModelId]?.totalTokens ?? 0;
      dimensionList.push(createDimension(
        usedTokens,
        llmConfig.freeQuotaTpd,
        t("dashboard.quotaLlmTokens", { used: formatNumber(usedTokens), limit: formatNumber(llmConfig.freeQuotaTpd) }),
        true,
      ));
    }

    return dimensionList;
  });

  const hasFreeQuota = computed(() => quotaDimensionList.value.length > 0);

  // 計費方案（OpenAI/Anthropic）無免費額度，改顯示今日實際用量
  const paidUsageList = computed(() => {
    const usage = historyStore.dashboardStats.dailyQuotaUsage;
    const list: { label: string }[] = [];
    if (isPaidWhisperProvider.value) {
      list.push({
        label: t("dashboard.usageWhisper", {
          requests: formatNumber(usage.whisperRequestCount),
          audio: formatDurationFromMs(usage.whisperBilledAudioMs),
        }),
      });
    }
    if (isPaidLlmProvider.value || isQuotaHiddenLlmProvider.value) {
      list.push({
        label: t("dashboard.usageLlm", {
          requests: formatNumber(usage.llmRequestCount),
          tokens: formatNumber(usage.llmTotalTokens),
        }),
      });
    }
    return list;
  });

  /** 剩最少的那一項，決定主列顯示的數字 */
  const quotaBottleneck = computed(() =>
    quotaDimensionList.value.reduce<QuotaDimension | null>(
      (lowest, dim) => (lowest === null || dim.remainingPercent < lowest.remainingPercent ? dim : lowest),
      null,
    ),
  );
  const quotaRemainingPercent = computed(() => quotaBottleneck.value?.remainingPercent ?? 0);
  const quotaBottleneckLabel = computed(() => quotaBottleneck.value?.label ?? "");
  const quotaLeftLabel = computed(() =>
    t(quotaBottleneck.value?.isLocalEstimate ? "records.quotaLeftEstimate" : "records.quotaLeft", {
      pct: `${quotaRemainingPercent.value}%`,
    }),
  );

  const quotaBarColorClass = computed(() => {
    if (isQuotaBlocked.value) return "bg-destructive";
    const pct = quotaRemainingPercent.value / 100;
    if (pct >= 0.5) return "bg-success";
    if (pct >= 0.2) return "bg-warning";
    return "bg-destructive";
  });

  return {
    hasAnyPaidProvider,
    isQuotaHiddenLlmProvider,
    quotaDimensionList,
    hasFreeQuota,
    paidUsageList,
    isQuotaBlocked,
    quotaBlockedLabel,
    quotaLeftLabel,
    quotaBottleneckLabel,
    quotaBarColorClass,
  };
}
