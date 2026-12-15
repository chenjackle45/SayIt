import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { createI18n } from "vue-i18n";
import zhTW from "../../src/i18n/locales/zh-TW.json";
import SyncView from "../../src/views/SyncView.vue";

const { listen, unlisten } = vi.hoisted(() => ({ listen: vi.fn(), unlisten: vi.fn() }));
vi.mock("@tauri-apps/api/event", () => ({ listen }));
const { prepare, invoke } = vi.hoisted(() => ({ prepare: vi.fn(), invoke: vi.fn() }));
vi.mock("../../src/stores/useSyncStore", () => ({ useSyncStore: () => ({ prepareSyncSession: prepare }) }));
vi.mock("@tauri-apps/api/core", () => ({ invoke }));

const summary = { providers: ["groq", "openai"], skipped: ["anthropic", "gemini"], keyCount: 2, settingsCount: 8, vocabCount: 162 };
const session = { header: "0", slices: ["1", "2", "3"], n: 3, estimatedSeconds: 1 };
const qr = 'svg[role="img"]';
enableAutoUnmount(afterEach);
beforeEach(() => {
  vi.useFakeTimers();
  listen.mockReset().mockResolvedValue(unlisten.mockReset());
  prepare.mockReset().mockResolvedValue({ session, summary });
  invoke.mockReset().mockImplementation(async (_, { text }) => ({
    size: 2, dark: [0, 1, 2, 3].map(i => i === Number(text)),
  }));
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.useRealTimers();
});

async function render() {
  const wrapper = mount(SyncView, {
    global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] },
  });
  await flushPromises();
  return wrapper;
}

async function display() {
  const wrapper = await render();
  await wrapper.get("button").trigger("click");
  await flushPromises();
  return wrapper;
}

function hide() {
  vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
  document.dispatchEvent(new Event("visibilitychange"));
  vi.restoreAllMocks();
  document.dispatchEvent(new Event("visibilitychange"));
}

it("待命只顯示摘要、略過名單、提醒與隱私說明", async () => {
  const w = await render();
  for (const text of ["先在電腦顯示同步碼", "手機上的 SayIt 請先更新到最新版", "金鑰2把", "設定8項", "詞庫162筆",
    "Groq", "OpenAI", "Anthropic, Gemini 金鑰讀不到或格式不對", "預估 3 張同步碼，掃描約 1 秒",
    "別截圖或分享", "不經雲端", "不會收到聽錯的寫法", "錯字和正確寫法，以及自訂提示詞"]) {
    expect(w.text()).toContain(text);
  }
  expect(w.text()).not.toContain("Wi-Fi");
  expect(w.find(qr).exists()).toBe(false);
  expect(invoke).not.toHaveBeenCalled();
});

it("出碼重讀，先顯示頭碼，每四片插一次，切片循環且每張只編一次", async () => {
  prepare.mockResolvedValueOnce({ session: { ...session, header: "old" }, summary });
  const w = await display();
  expect(prepare).toHaveBeenCalledTimes(2);
  expect(w.text()).toContain("等待手機掃碼");
  expect(w.text()).toContain("更換金鑰");
  expect(w.text()).toContain("不會讓已拍下的碼失效");
  expect(w.text()).not.toMatch(/Wi-Fi|已送出/);
  expect(w.findAll("li")).toHaveLength(3);
  expect(w.get(qr).attributes("viewBox")).toBe("0 0 10 10");
  expect(w.get(qr).classes()).toContain("size-[360px]");
  for (const i of [0, 1, 2, 3, 1, 0, 2, 3, 1, 2, 0]) {
    expect(w.get(qr + " path").attributes("d")).toBe(`M${4 + i % 2} ${4 + Math.floor(i / 2)}h1v1h-1z`);
    await vi.advanceTimersByTimeAsync(200);
  }
  expect(invoke.mock.calls).toEqual(["0", "1", "2", "3"].map(text => ["encode_qr_matrix", { text }]));
});

it("兩分鐘到期清掉 QR、停止輪播，重新顯示從兩分鐘開始", async () => {
  const w = await display();
  expect(w.text()).toContain("剩下 2:00");
  await vi.advanceTimersByTimeAsync(119800);
  expect(w.text()).toContain("剩下 0:01");
  await vi.advanceTimersByTimeAsync(200);
  expect(w.text()).toContain("同步碼已關閉，請重新顯示");
  expect(w.find(qr).exists()).toBe(false);
  expect(vi.getTimerCount()).toBe(0);
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.text()).toContain("剩下 2:00");
  await w.get("button").trigger("click");
  expect(w.find(qr).exists()).toBe(false);
});

it("睡眠超過期限後第一幀即關碼", async () => {
  const w = await display();
  vi.setSystemTime(Date.now() + 121000);
  await vi.advanceTimersByTimeAsync(200);
  expect(w.find(qr).exists()).toBe(false);
});

it("換頁停止計時並解除監聽", async () => {
  const remove = vi.spyOn(document, "removeEventListener");
  const w = await display();
  w.unmount();
  expect(vi.getTimerCount()).toBe(0);
  expect(remove).toHaveBeenCalledWith("visibilitychange", expect.any(Function));
});

it("恢復可見不關碼，隱藏即清掉 QR", async () => {
  const w = await display();
  document.dispatchEvent(new Event("visibilitychange"));
  await flushPromises();
  expect(w.find(qr).exists()).toBe(true);
  hide();
  await flushPromises();
  expect(w.find(qr).exists()).toBe(false);
  expect(vi.getTimerCount()).toBe(0);
});

it("只收到原生隱藏事件也會關碼、清摘要，恢復不自動出碼", async () => {
  const w = await display();
  expect(listen).toHaveBeenCalledWith("main-window:visibility", expect.any(Function));
  const notify = listen.mock.calls[0][1];
  notify({ payload: false });
  notify({ payload: true });
  await vi.advanceTimersByTimeAsync(200);
  expect(w.find(qr).exists()).toBe(false);
  expect(w.text()).not.toContain("略過");
  expect(w.text()).toContain("同步碼已關閉");
  expect(vi.getTimerCount()).toBe(0);
  w.unmount();
  await flushPromises();
  expect(unlisten).toHaveBeenCalledOnce();
});

it.each(["DOM", "原生"])("%s 隱藏打斷待命讀取，恢復後重讀摘要與警語才能出碼", async (source) => {
  const pending = Promise.withResolvers<unknown>();
  const fresh = Promise.withResolvers<unknown>();
  prepare.mockReturnValueOnce(pending.promise).mockReturnValueOnce(fresh.promise);
  const w = await render();
  const visibility = vi.spyOn(document, "visibilityState", "get");
  for (const [visible, calls] of [[true, 1], [false, 1], [false, 1], [true, 2]] as const) {
    if (source === "DOM") {
      visibility.mockReturnValue(visible ? "visible" : "hidden");
      document.dispatchEvent(new Event("visibilitychange"));
    } else {
      listen.mock.calls[0][1]({ payload: visible });
    }
    await flushPromises();
    expect(w.text()).not.toContain("同步碼已關閉");
    expect(w.find("button").exists()).toBe(false);
    expect(prepare).toHaveBeenCalledTimes(calls);
  }
  fresh.resolve({ session, summary: { ...summary, vocabCount: 321 } });
  await flushPromises();
  pending.resolve({ session, summary });
  await flushPromises();
  expect(w.text()).toContain("詞庫321筆");
  expect(w.text()).toContain(zhTW.sync.notice);
  expect(invoke).not.toHaveBeenCalled();
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.find(qr).exists()).toBe(true);
});

it("恢復後重讀失敗，重試成功先顯示摘要和警語", async () => {
  prepare.mockReturnValueOnce(new Promise(() => {})).mockResolvedValueOnce({ error: "SETTINGS_UNREADABLE" });
  const w = await render();
  hide();
  await flushPromises();
  expect(w.get('[role="alert"]').text()).toBe(zhTW.sync.errors.SETTINGS_UNREADABLE);
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.text()).toContain(zhTW.sync.notice);
  expect(invoke).not.toHaveBeenCalled();
});

it("同一輪雙觸發只準備一次，關閉後不再出碼，卸載不留計時器", async () => {
  const w = await render();
  const button = w.get("button");
  await Promise.all([button.trigger("click"), button.trigger("click")]);
  await flushPromises();
  expect.soft(prepare).toHaveBeenCalledTimes(2);
  expect.soft(vi.getTimerCount()).toBe(1);
  await w.get("button").trigger("click");
  await vi.advanceTimersByTimeAsync(200);
  expect.soft(w.find(qr).exists()).toBe(false);
  w.unmount();
  expect(vi.getTimerCount()).toBe(0);
});

it("等待讀取時隱藏，晚回的 session 不進 IPC", async () => {
  const w = await render();
  const pending = Promise.withResolvers<unknown>();
  prepare.mockReturnValueOnce(pending.promise);
  await w.get("button").trigger("click");
  expect(w.text()).toContain("正在準備同步碼");
  expect(w.find("button").exists()).toBe(false);
  hide();
  pending.resolve({ session, summary });
  await flushPromises();
  expect(invoke).not.toHaveBeenCalled();
  expect(w.get("button").text()).toBe("顯示同步碼");
});

it.each([true, false])("舊的矩陣完成或失敗都不干擾重開的輪播 %s", async (success) => {
  const pending = Promise.withResolvers<unknown>();
  invoke.mockReturnValueOnce(pending.promise);
  const w = await display();
  hide();
  await flushPromises();
  await w.get("button").trigger("click");
  await flushPromises();
  if (success) pending.resolve({ size: 1, dark: [true] });
  else pending.reject("secret");
  await flushPromises();
  expect(invoke).toHaveBeenCalledTimes(5);
  expect(vi.getTimerCount()).toBe(1);
  expect(w.get(qr).attributes("viewBox")).toBe("0 0 10 10");
  await w.get("button").trigger("click");
  expect(w.text()).toContain("同步碼已關閉");
});

it("矩陣失敗只顯示通用原因，可重新出碼", async () => {
  invoke.mockRejectedValueOnce("secret");
  const w = await display();
  expect(w.get('[role="alert"]').text()).toBe(zhTW.sync.errors.SESSION_FAILED);
  expect(w.text()).not.toContain("secret");
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.find(qr).exists()).toBe(true);
  await w.get("button").trigger("click");
  expect(w.text()).toContain("同步碼已關閉");
});

it.each(Object.entries(zhTW.sync.errors))("顯示 %s 的具體原因，不出碼", async (error, message) => {
  prepare.mockResolvedValue({ error, len: 42001 });
  const w = await display();
  expect(w.get('[role="alert"]').text()).toBe(message.replace("{n}", "61"));
  expect(w.find(qr).exists()).toBe(false);
  expect(invoke).not.toHaveBeenCalled();
});

it("n=0 不畫頭碼，只顯示實際張數與上限", async () => {
  prepare.mockResolvedValue({ summary, session: { ...session, n: 0, slices: [], len: 43400 } });
  const w = await display();
  expect(w.get('[role="alert"]').text()).toBe("詞庫太大：需要 62 張碼，超過一次最多 60 張的上限。");
  expect(invoke).not.toHaveBeenCalled();
});

it("待命隱藏不誤報逾時，重讀後只列出最新略過名單", async () => {
  const w = await render();
  hide();
  await flushPromises();
  expect(w.text()).toContain("先在電腦顯示同步碼");
  prepare.mockResolvedValueOnce({ session, summary: { ...summary, skipped: [] } });
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.text()).not.toContain("略過");
});

it("編碼中不能重複出碼，失敗或關碼後不留舊摘要", async () => {
  const pending = Promise.withResolvers<unknown>();
  invoke.mockReturnValueOnce(pending.promise);
  const w = await display();
  expect(w.find("button").exists()).toBe(false);
  expect(w.text()).not.toContain("略過");
  pending.reject("secret");
  await flushPromises();
  expect(w.text()).not.toContain("略過");
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.text()).toContain("略過");
  hide();
  await flushPromises();
  expect(w.text()).not.toContain("略過");
});

it("換頁後才收到頭碼矩陣，不再編碼切片或啟動計時器", async () => {
  const pending = Promise.withResolvers<unknown>();
  invoke.mockReturnValueOnce(pending.promise);
  const w = await display();
  w.unmount();
  pending.resolve({ size: 1, dark: [true] });
  await flushPromises();
  expect(invoke).toHaveBeenCalledTimes(1);
  expect(vi.getTimerCount()).toBe(0);
});
