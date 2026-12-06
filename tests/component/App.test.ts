import { mount } from "@vue/test-utils";
import { reactive } from "vue";
import { describe, expect, it, vi } from "vitest";
import { createI18n } from "vue-i18n";
import App from "../../src/App.vue";

const { store, settings } = vi.hoisted(() => ({
  settings: {
    promptMode: "minimal",
    isScreenContextEnabled: true,
    refreshCrossWindowSettings: () => new Promise<void>(() => {}),
  },
  store: {
    hasUnsavedRecording: true,
    isSavingRecording: false,
    message: "錄音只存在記憶體，無法存檔：disk full",
    status: "error",
    recordingElapsedSeconds: 0,
    isTimeLimitReached: false,
    pasteUnenhancedReason: "AI 逾時未整理",
    retrySaveRecording: vi.fn(),
    discardUnsavedRecording: vi.fn(),
    cleanup: vi.fn(),
  },
}));
vi.mock("../../src/stores/useVoiceFlowStore", () => ({ useVoiceFlowStore: () => reactive(store) }));
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings }));
vi.mock("../../src/stores/useVocabularyStore", () => ({ useVocabularyStore: () => ({}) }));
vi.mock("../../src/lib/database", () => ({ connectToDatabase: vi.fn() }));
vi.mock("../../src/composables/useTauriEvents", () => ({
  listenToEvent: vi.fn(async () => vi.fn()),
  waitForDatabaseReady: () => new Promise(() => {}),
  SETTINGS_UPDATED: "settings:updated", VOCABULARY_CHANGED: "vocabulary:changed",
}));
vi.mock("../../src/components/NotchHud.vue", () => ({ default: { props: ["isTimeLimitReached", "pasteUnenhancedReason"], template: '<div data-testid="notch" :data-time-limit="isTimeLimitReached" :data-reason="pasteUnenhancedReason" />' } }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: vi.fn(), Window: {} }));

describe("記憶體錄音重存提示", () => {
  it("顯示原因與可操作按鈕，存檔進行時停用兩個按鈕", async () => {
    const wrapper = mount(App, { global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": { voiceFlow: { retrySave: "再試存檔", discard: "放棄" }, settings: { prompt: { modeMinimal: "基本" } } } } })] } });
    expect(wrapper.text()).toContain("disk full");
    const buttons = wrapper.findAll("button");
    expect(buttons.map(b => b.text())).toEqual(["再試存檔", "放棄"]);
    await buttons[0]!.trigger("click"); await buttons[1]!.trigger("click");
    expect(store.retrySaveRecording).toHaveBeenCalledOnce();
    expect(store.discardUnsavedRecording).toHaveBeenCalledOnce();
    reactive(store).isTimeLimitReached = true;
    await wrapper.vm.$nextTick();
    expect(wrapper.find('[data-testid="notch"]').attributes("data-time-limit")).toBe("true");
    expect(wrapper.find('[data-testid="notch"]').attributes("data-reason")).toBe("AI 逾時未整理");
    reactive(store).isSavingRecording = true;
    await wrapper.vm.$nextTick();
    expect(buttons.every(b => b.attributes("disabled") !== undefined)).toBe(true);
    wrapper.unmount();
  });
});

describe("HUD 設定同步（v0.22）", () => {
  it("收到畫面文字開關關閉的事件就立即生效，不等整批設定重讀", async () => {
    const { listenToEvent } = await import("../../src/composables/useTauriEvents");
    vi.mocked(listenToEvent).mockClear();
    const wrapper = mount(App, { global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": {} } })] } });
    await vi.waitFor(() => expect(vi.mocked(listenToEvent).mock.calls.some(([name]) => name === "settings:updated")).toBe(true));
    const handler = vi.mocked(listenToEvent).mock.calls.find(([name]) => name === "settings:updated")![1] as (event: unknown) => void;
    handler({ payload: { key: "screenContextEnabled", value: false } });
    expect(settings.isScreenContextEnabled).toBe(false);
    wrapper.unmount();
  });
});
