import { mount } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createI18n } from "vue-i18n";
import NotchHud from "../../src/components/NotchHud.vue";
import zhTW from "../../src/i18n/locales/zh-TW.json";

const { mockListen } = vi.hoisted(() => ({
  mockListen: vi.fn().mockResolvedValue(vi.fn()),
}));

vi.mock("@tauri-apps/api/event", () => ({
  listen: mockListen,
  emit: vi.fn().mockResolvedValue(undefined),
}));

const i18n = createI18n({
  legacy: false,
  locale: "zh-TW",
  messages: {
    "zh-TW": {
      voiceFlow: {
        timeLimit: "已錄滿 10 分鐘，已自動送出",
        vocabularyLearned: "已學習：{terms}",
        vocabularyLearnedTruncated: "已學習：{terms} 等 {count} 個詞",
        hud: {
          transcribing: "轉錄中",
          enhancingWithMode: "整理中・{mode}",
          editing: "編輯中",
          pasted: "已貼上・{count} 字",
          pastedWithReason: "已貼上・{count} 字・{reason}",
          failedGoRetry: "辨識失敗・到記錄重試",
        },
      },
    },
  },
});

function mountNotchHud(props: Record<string, unknown>) {
  return mount(NotchHud, {
    props: { isEditMode: false, pastedCharacterCount: 0, promptModeLabel: "", isRetryInRecordsHintVisible: false, ...props },
    global: {
      plugins: [i18n],
    },
  });
}

describe("NotchHud", () => {
  afterEach(() => {
    vi.useRealTimers();
    mockListen.mockReset();
    mockListen.mockResolvedValue(vi.fn());
  });

  it("[P0] recording 狀態應顯示波形元素和計時器", () => {
    const wrapper = mountNotchHud({
      status: "recording",
      recordingElapsedSeconds: 3,
      message: "",
    });

    expect(wrapper.find(".waveform-container").exists()).toBe(true);
    expect(wrapper.findAll(".waveform-element").length).toBe(6);
    expect(wrapper.find(".elapsed-timer").text()).toBe("0:03");
  });

  it.each([[569, "9:29"], [570, "0:30"], [599, "0:01"], [600, "0:00"]])("%s 秒錄音顯示 %s", (elapsed, text) => {
    const wrapper = mountNotchHud({ status: "recording", recordingElapsedSeconds: elapsed, message: "" });
    expect(wrapper.find(".elapsed-timer").text()).toBe(text);
  });

  it("確實錄滿並送出時顯示到時提示", () => {
    const wrapper = mountNotchHud({ status: "transcribing", recordingElapsedSeconds: 0, message: "無關文字", isTimeLimitReached: true });
    expect(wrapper.text()).toContain("已錄滿 10 分鐘，已自動送出");
  });

  it("翻譯字串相同但沒有錄滿旗標時仍顯示轉錄中", () => {
    const wrapper = mountNotchHud({ status: "transcribing", message: "已錄滿 10 分鐘，已自動送出" });
    expect(wrapper.text()).toContain("轉錄中");
    expect(wrapper.text()).not.toContain("已錄滿");
    wrapper.unmount();
  });

  it("[P0] transcribing 狀態應顯示脈衝 dots", async () => {
    const wrapper = mountNotchHud({
      status: "recording",
      recordingElapsedSeconds: 0,
      message: "",
    });

    await wrapper.setProps({ status: "transcribing" });
    expect(wrapper.find(".waveform-container").exists()).toBe(true);
  });

  it("[P0] success 狀態應顯示 SVG checkmark 和 converge dots", async () => {
    const wrapper = mountNotchHud({
      status: "success",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".checkmark-svg").exists()).toBe(true);
    expect(wrapper.findAll(".waveform-converge").length).toBe(6);
  });

  it("[P0] 剛存了失敗記錄的轉錄錯誤應顯示 scatter dots、retry icon 與「辨識失敗・到記錄重試」", () => {
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "未偵測到語音",
      canRetry: true,
      isRetryInRecordsHintVisible: true,
    });

    expect(wrapper.findAll(".waveform-scatter").length).toBe(6);
    expect(wrapper.find(".retry-icon").exists()).toBe(true);
    expect(wrapper.find(".error-message").text()).toBe("辨識失敗・到記錄重試");
  });

  it("[P0] error 狀態 canRetry=false 不應顯示 retry icon", () => {
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "",
      canRetry: false,
    });

    expect(wrapper.findAll(".waveform-scatter").length).toBe(6);
    expect(wrapper.find(".retry-icon").exists()).toBe(false);
  });

  it("[P0] error 狀態有 message 應在瀏海下方顯示錯誤訊息", () => {
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "API Key 未設定",
    });

    // scatter dots 仍在上排顯示
    expect(wrapper.findAll(".waveform-scatter").length).toBe(6);
    // 訊息在獨立的下排
    expect(wrapper.find(".error-message-row").exists()).toBe(true);
    expect(wrapper.find(".error-message").text()).toBe("API Key 未設定");
    // notch 應展開
    expect(wrapper.find(".notch-hud").classes()).toContain(
      "notch-hud-expanded",
    );
  });

  it("[P0] idle 狀態應隱藏整個 HUD", () => {
    const wrapper = mountNotchHud({
      status: "idle",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".notch-wrapper").exists()).toBe(false);
  });

  it("[P1] error 狀態的 retry icon 應 emit retry 事件", async () => {
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "",
      canRetry: true,
    });

    await wrapper.find(".retry-icon").trigger("click");
    expect(wrapper.emitted("retry")).toHaveLength(1);
  });

  it("[P1] success 狀態不應帶有 notch-green-flash class（底色 flash 已移除）", () => {
    const wrapper = mountNotchHud({
      status: "success",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".notch-hud").classes()).not.toContain(
      "notch-green-flash",
    );
  });

  it("[P1] error 狀態應帶有 notch-shake class", () => {
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".notch-hud").classes()).toContain("notch-shake");
  });

  it("[P1] error → idle 應先進入 collapsing 再隱藏", async () => {
    vi.useFakeTimers();
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);

    await wrapper.setProps({ status: "idle" });
    await wrapper.vm.$nextTick();

    // collapsing 狀態中仍可見
    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);
    expect(wrapper.find(".notch-hud").classes()).toContain("notch-collapsing");

    // 動畫結束後隱藏
    vi.advanceTimersByTime(400);
    await wrapper.vm.$nextTick();
    expect(wrapper.find(".notch-wrapper").exists()).toBe(false);
  });

  it("[P1] success → idle 應先進入 collapsing 再隱藏", async () => {
    vi.useFakeTimers();
    const wrapper = mountNotchHud({
      status: "success",
      recordingElapsedSeconds: 0,
      message: "",
    });

    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);

    await wrapper.setProps({ status: "idle" });
    await wrapper.vm.$nextTick();

    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);
    expect(wrapper.find(".notch-hud").classes()).toContain("notch-collapsing");

    vi.advanceTimersByTime(400);
    await wrapper.vm.$nextTick();
    expect(wrapper.find(".notch-wrapper").exists()).toBe(false);
  });

  it("[P1] collapsing 期間切換到 recording 應取消收縮", async () => {
    vi.useFakeTimers();
    const wrapper = mountNotchHud({
      status: "error",
      recordingElapsedSeconds: 0,
      message: "",
    });

    await wrapper.setProps({ status: "idle" });
    await wrapper.vm.$nextTick();
    expect(wrapper.find(".notch-hud").classes()).toContain("notch-collapsing");

    // 收縮期間切換到 recording
    await wrapper.setProps({ status: "recording" });
    await wrapper.vm.$nextTick();
    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);
    expect(wrapper.find(".notch-hud").classes()).not.toContain(
      "notch-collapsing",
    );

    // 推進時間後不應隱藏
    vi.advanceTimersByTime(400);
    await wrapper.vm.$nextTick();
    expect(wrapper.find(".notch-wrapper").exists()).toBe(true);
  });

  it("[P1] 波形 listener 晚到時應立即解除，避免殘留監聽", async () => {
    let resolveListen!: (unlisten: () => void) => void;
    const deferredListen = new Promise<() => void>((resolve) => {
      resolveListen = resolve;
    });
    const mockUnlisten = vi.fn();
    mockListen.mockImplementationOnce(async () => deferredListen);

    const wrapper = mountNotchHud({
      status: "recording",
      recordingElapsedSeconds: 0,
      message: "",
    });

    await wrapper.setProps({ status: "idle" });
    resolveListen(mockUnlisten);
    await Promise.resolve();
    await Promise.resolve();

    expect(mockUnlisten).toHaveBeenCalledTimes(1);
  });

  describe("C3 狀態文字", () => {
    it("transcribing／enhancing／editing 分別說轉錄中、整理中・模式、編輯中", async () => {
      const wrapper = mountNotchHud({ status: "transcribing", recordingElapsedSeconds: 0, message: "", promptModeLabel: "積極" });
      expect(wrapper.get("[data-testid='hud-processing-label']").text()).toBe("轉錄中");
      await wrapper.setProps({ status: "enhancing" });
      expect(wrapper.get("[data-testid='hud-processing-label']").text()).toBe("整理中・積極");
      await wrapper.setProps({ status: "editing" });
      expect(wrapper.get("[data-testid='hud-processing-label']").text()).toBe("編輯中");
    });

    it("success 顯示言標與實際貼上的字數", () => {
      const wrapper = mountNotchHud({ status: "success", recordingElapsedSeconds: 0, message: "已貼上 ✓", pastedCharacterCount: 11 });
      const label = wrapper.get("[data-testid='hud-success-label']");
      expect(label.find(".hud-mark").text()).toBe("言");
      expect(label.text()).toContain("已貼上・11 字");
    });

    it("正式繁中譯文：429 說請求過多、不說忙碌（#94）", () => {
      const wrapper = mount(NotchHud, {
        props: { status: "success", recordingElapsedSeconds: 0, message: "", canRetry: false, promptModeLabel: "", modeSwitchLabel: "", isEditMode: false, isRetryInRecordsHintVisible: false, pastedCharacterCount: 11, pasteUnenhancedReason: zhTW.voiceFlow.hud.unenhanced.rateLimited },
        global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] },
      });
      expect(wrapper.get("[data-testid='hud-success-label']").text()).toBe("言 已貼上・11 字・AI 請求過多未整理");
    });

    it("success 有未整理原因時接在字數後面；沒有原因時維持原樣（#94）", async () => {
      const wrapper = mountNotchHud({ status: "success", recordingElapsedSeconds: 0, message: "已貼上（未整理）", pastedCharacterCount: 11, pasteUnenhancedReason: "AI 逾時未整理" });
      const label = wrapper.get("[data-testid='hud-success-label']");
      expect(label.text()).toBe("言 已貼上・11 字・AI 逾時未整理");
      await wrapper.setProps({ pasteUnenhancedReason: null });
      expect(wrapper.get("[data-testid='hud-success-label']").text()).toBe("言 已貼上・11 字");
    });

    it("模式切換提示放瀏海下方第二行（右欄放不下），HUD 展開成兩行高", async () => {
      const wrapper = mountNotchHud({ status: "idle", recordingElapsedSeconds: 0, message: "", modeSwitchLabel: "" });
      await wrapper.setProps({ modeSwitchLabel: "已切換至積極模式" });
      expect(wrapper.get(".status-row [data-testid='hud-mode-switch-label']").text()).toBe("已切換至積極模式");
      expect(wrapper.find(".notch-right").text()).not.toContain("已切換");
      expect(wrapper.find(".notch-hud").classes()).toContain("notch-hud-expanded");
    });

    it.each([
      ["recording", "0:03"],
      ["transcribing", "轉錄中"],
    ])("模式切換提示收掉後，%s 還在進行就回到原本的畫面", async (status, text) => {
      vi.useFakeTimers();
      const wrapper = mountNotchHud({ status, recordingElapsedSeconds: 3, message: "", modeSwitchLabel: "" });
      expect(wrapper.text()).toContain(text);
      await wrapper.setProps({ modeSwitchLabel: "已切換至積極模式" });
      expect(wrapper.text()).toBe("已切換至積極模式");
      await wrapper.setProps({ modeSwitchLabel: "" });
      await vi.advanceTimersByTimeAsync(1000);
      expect(wrapper.text()).toContain(text);
    });

    it("沒有導流提示的錯誤照原本的具體文案（即使 canRetry 仍為 true）", () => {
      const wrapper = mountNotchHud({ status: "error", recordingElapsedSeconds: 0, message: "需要輔助使用權限", canRetry: true });
      expect(wrapper.find(".error-message").text()).toBe("需要輔助使用權限");
    });
  });
});
