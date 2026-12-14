import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createI18n } from "vue-i18n";
import zhTW from "../../src/i18n/locales/zh-TW.json";
import AndroidKeyQrDialog from "../../src/components/AndroidKeyQrDialog.vue";

const { settings } = vi.hoisted(() => ({ settings: { prepareAndroidKeyQr: vi.fn() } }));
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings }));

function mountDialog() {
  return mount(AndroidKeyQrDialog, {
    props: { open: true },
    attachTo: document.body,
    global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] },
  });
}

describe("帶到 Android 手機對話框", () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => {
    vi.restoreAllMocks();
    settings.prepareAndroidKeyQr.mockReset();
    vi.useRealTimers();
    document.body.innerHTML = "";
  });

  it("畫出 QR、列出包含與讀取失敗的服務、顯示警語", async () => {
    settings.prepareAndroidKeyQr.mockResolvedValue({
      status: "ok",
      qr: { size: 2, dark: [true, false, false, true] },
      providers: ["groq", "openai"],
      unreadable: ["gemini"],
    });
    const wrapper = mountDialog();
    await flushPromises();
    const path = document.body.querySelector("svg[role=img] path");
    expect(path?.getAttribute("d")).toBe("M4 4h1v1h-1zM5 5h1v1h-1z");
    expect(document.body.textContent).toContain("包含：Groq、OpenAI");
    expect(document.body.textContent).toContain("Gemini 讀不到或格式不對");
    expect(document.body.textContent).toContain("這個 QR 碼等於你的金鑰");
    expect(document.body.textContent).toContain("60 秒後自動收起");
    wrapper.unmount();
  });

  it("沒有 Groq 金鑰時不畫 QR，顯示原因", async () => {
    settings.prepareAndroidKeyQr.mockResolvedValue({ status: "noGroq" });
    const wrapper = mountDialog();
    await flushPromises();
    expect(document.body.querySelector("svg[role=img] path")).toBeNull();
    expect(document.body.textContent).toContain("還沒有 Groq 金鑰");
    wrapper.unmount();
  });

  it("60 秒後要求關閉；關閉後清掉 QR", async () => {
    settings.prepareAndroidKeyQr.mockResolvedValue({
      status: "ok",
      qr: { size: 1, dark: [true] },
      providers: ["groq"],
      unreadable: [],
    });
    const wrapper = mountDialog();
    await flushPromises();
    vi.advanceTimersByTime(59_000);
    expect(wrapper.emitted("update:open")).toBeUndefined();
    vi.advanceTimersByTime(1_000);
    expect(wrapper.emitted("update:open")?.[0]).toEqual([false]);
    await wrapper.setProps({ open: false });
    await flushPromises();
    expect(document.body.querySelector("svg[role=img] path")).toBeNull();
    wrapper.unmount();
  });

  it("上一輪晚回來的結果不會蓋到這一輪，也不會多開計時器（審查 H3）", async () => {
    let resolveFirst!: (value: unknown) => void;
    settings.prepareAndroidKeyQr
      .mockReturnValueOnce(new Promise((resolve) => { resolveFirst = resolve; }))
      .mockResolvedValueOnce({ status: "ok", qr: { size: 1, dark: [true] }, providers: ["groq"], unreadable: [] });
    const wrapper = mountDialog();
    await wrapper.setProps({ open: false });
    await wrapper.setProps({ open: true });
    await flushPromises();
    resolveFirst({ status: "ok", qr: { size: 1, dark: [false] }, providers: ["groq", "openai"], unreadable: [] });
    await flushPromises();
    expect(document.body.textContent).toContain("包含：Groq");
    expect(document.body.textContent).not.toContain("OpenAI");
    vi.advanceTimersByTime(30_000);
    expect(wrapper.emitted("update:open")).toBeUndefined();
    vi.advanceTimersByTime(30_000);
    expect(wrapper.emitted("update:open")).toEqual([[false]]);
    vi.advanceTimersByTime(5_000);
    expect(wrapper.emitted("update:open")).toEqual([[false]]);
    wrapper.unmount();
  });

  it("倒數以實際時間計：計時器被延後時照樣在 60 秒到期收起", async () => {
    settings.prepareAndroidKeyQr.mockResolvedValue({ status: "ok", qr: { size: 1, dark: [true] }, providers: ["groq"], unreadable: [] });
    const wrapper = mountDialog();
    await flushPromises();
    vi.setSystemTime(Date.now() + 61_000);
    vi.advanceTimersByTime(1_000);
    expect(wrapper.emitted("update:open")?.[0]).toEqual([false]);
    wrapper.unmount();
  });

  it("視窗被隱藏時收起並清掉 QR", async () => {
    settings.prepareAndroidKeyQr.mockResolvedValue({ status: "ok", qr: { size: 1, dark: [true] }, providers: ["groq"], unreadable: [] });
    const wrapper = mountDialog();
    await flushPromises();
    vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    document.dispatchEvent(new Event("visibilitychange"));
    await flushPromises();
    expect(wrapper.emitted("update:open")?.[0]).toEqual([false]);
    expect(document.body.querySelector("svg[role=img] path")).toBeNull();
    wrapper.unmount();
  });
});

