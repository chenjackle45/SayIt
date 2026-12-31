import { ref } from "vue";
import { emitToWindow, listenToEvent, VOICE_FLOW_PROGRESS_REPLY, VOICE_FLOW_PROGRESS_REQUEST } from "./useTauriEvents";
import type { VoiceFlowProgressReplyPayload } from "../types/events";

const ASK_INTERVAL_MS = 1_000;
/** 錄音視窗沒啟動好或已當掉時不會回答；沒有這條，更新會永遠等下去 */
const REPLY_TIMEOUT_MS = 5_000;
/** 單次轉錄最長 120 秒、整理每次最長 30 秒，超過這麼久多半是卡住了 */
const LONG_WAIT_MS = 5 * 60_000;

/**
 * 更新會重啟 App：重啟前先等錄音視窗把手上的錄音處理完，否則那段話會不見。
 * 每次都當場問，不記舊狀態，避免錄音剛開始、通知還沒到就重啟。
 */
export function useRecordingWait() {
  const waitingFor = ref<Exclude<VoiceFlowProgressReplyPayload["phase"], "idle"> | null>(null);
  const canSkipWait = ref(false);
  // 上次知道的狀況。按「先不更新」後再按一次也要記得，錄音視窗沒回應時才不會當成沒有錄音
  let last: VoiceFlowProgressReplyPayload | null = null;
  let phaseSince = 0;
  // 使用者選擇放棄的那一輪；之後新錄的一輪照樣要等
  let skippedRound: number | null = null;
  let requestId = 0;
  let isCancelled = false;
  let wake = () => {};

  /** 沒回答時回 null；上一次晚到的回答編號不同，不算數。 */
  async function askProgress(): Promise<VoiceFlowProgressReplyPayload | null> {
    const id = ++requestId;
    let finish: (reply: VoiceFlowProgressReplyPayload | null) => void = () => {};
    const reply = new Promise<VoiceFlowProgressReplyPayload | null>((resolve) => { finish = resolve; });
    const unlisten = await listenToEvent<VoiceFlowProgressReplyPayload>(VOICE_FLOW_PROGRESS_REPLY, ({ payload }) => {
      if (payload.requestId === id) finish(payload);
    });
    const ask = () => emitToWindow("main", VOICE_FLOW_PROGRESS_REQUEST, { requestId: id });
    const timer = setTimeout(() => finish(null), REPLY_TIMEOUT_MS);
    // 錄音視窗可能這幾秒內才啟動好，只問一次會漏掉
    const repeater = setInterval(ask, ASK_INTERVAL_MS);
    try {
      await ask();
      return await reply;
    } finally {
      clearTimeout(timer);
      clearInterval(repeater);
      unlisten();
    }
  }

  /** 沒有錄音要等（或使用者選擇不等）回 true；使用者取消回 false。 */
  async function waitForRecording(): Promise<boolean> {
    isCancelled = false;
    try {
      while (true) {
        const woken = new Promise<"woken">((resolve) => { wake = () => resolve("woken"); });
        const reply = await Promise.race([askProgress(), woken]);
        if (isCancelled) return false;
        // 按「直接更新」後重問一次：這段時間可能已開始新的一輪
        if (reply === "woken") continue;
        const current: VoiceFlowProgressReplyPayload | null = reply ?? last;
        if (!current || current.phase === "idle" || current.round === skippedRound) {
          last = null;
          return true;
        }

        if (current.phase !== last?.phase || current.round !== last.round) phaseSince = Date.now();
        last = current;
        waitingFor.value = current.phase;
        canSkipWait.value = !reply || (current.phase === "processing" && Date.now() - phaseSince >= LONG_WAIT_MS);

        await Promise.race([new Promise((resolve) => setTimeout(resolve, ASK_INTERVAL_MS)), woken]);
        if (isCancelled) return false;
      }
    } finally {
      waitingFor.value = null;
    }
  }

  function cancelWait() {
    isCancelled = true;
    wake();
  }

  function skipWait() {
    skippedRound = last?.round ?? null;
    wake();
  }

  return { waitingFor, canSkipWait, waitForRecording, cancelWait, skipWait };
}
