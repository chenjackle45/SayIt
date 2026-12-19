import { enableAutoUnmount, flushPromises, mount } from "@vue/test-utils";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { createI18n } from "vue-i18n";
import zhTW from "../../src/i18n/locales/zh-TW.json";
import { Select } from "../../src/components/ui/select";
import SyncView from "../../src/views/SyncView.vue";

const { listen, unlisten } = vi.hoisted(() => ({ listen: vi.fn(), unlisten: vi.fn() }));
vi.mock("@tauri-apps/api/event", () => ({ listen }));
const { prepare, invoke, close } = vi.hoisted(() => ({ close: vi.fn(), prepare: vi.fn(), invoke: vi.fn() }));
const syncStore = { prepareSyncSession: prepare, closeSyncSession: close, sendInterrupted: false };
vi.mock("../../src/stores/useSyncStore", () => ({ useSyncStore: () => syncStore }));
vi.mock("@tauri-apps/api/core", () => ({ invoke }));

const summary = { providers: ["groq", "openai"], skipped: ["anthropic", "gemini"], keyCount: 2, settingsCount: 8, vocabCount: 162 };
const session = { sid: "12345678", candidates: [] as string[], host: null as string | null,
  get expiresAt() { return Date.now() + 120000; }, header: "0", slices: ["1", "2", "3"], n: 3 };
const qr = 'svg[role="img"]';
enableAutoUnmount(afterEach);
beforeEach(() => {
  vi.useFakeTimers();
  listen.mockReset().mockResolvedValue(unlisten.mockReset());
  close.mockReset();
  syncStore.sendInterrupted = false;
  prepare.mockReset().mockImplementation(async display => display
    ? { session: { ...session }, summary }
    : { n: session.n, summary });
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
  for (const text of ["手機請先更新到 iPhone 1.1／Android 1.1", "金鑰2把", "設定8項", "詞庫162筆",
    "Groq", "OpenAI", "Anthropic, Gemini 金鑰讀不到或格式不對",
    "別截圖或分享", "不經雲端", "不會收到聽錯的寫法", "錯字和正確寫法，以及自訂提示詞"]) {
    expect(w.text()).toContain(text);
  }
  expect(w.text()).not.toContain("Wi-Fi");
  expect(w.find(qr).exists()).toBe(false);
  expect(invoke).not.toHaveBeenCalled();
});

it("出碼重讀，先顯示頭碼，每四片插一次，切片循環且每張只編一次", async () => {
  prepare.mockResolvedValueOnce({ n: 2, summary });
  const w = await display();
  expect(prepare).toHaveBeenCalledTimes(2);
  expect(w.text()).toContain("正在輪播同步碼");
  expect(w.text()).toContain("循環播放");
  expect(w.get('[data-slot="badge"]').text()).toBe("多張碼");
  expect(w.find(".lucide-qr-code").exists()).toBe(true);
  expect(w.text()).not.toContain("改用多張碼");
  expect(w.text()).toContain("更換金鑰");
  expect(w.text()).toContain("不會讓已拍下的碼失效");
  expect(w.text()).not.toMatch(/Wi-Fi|已送出/);
  expect(w.text()).toContain("請保持對準螢幕，等手機顯示已收齊。漏掃的碼會再出現。");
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
  expect(close).toHaveBeenCalledWith(session.sid);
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
  expect(close).toHaveBeenCalledWith(session.sid);
  expect(remove).toHaveBeenCalledWith("visibilitychange", expect.any(Function));
});

it("恢復可見不關碼，隱藏即清掉 QR", async () => {
  const w = await display();
  document.dispatchEvent(new Event("visibilitychange"));
  await flushPromises();
  expect(w.find(qr).exists()).toBe(true);
  hide();
  await flushPromises();
  expect(close).toHaveBeenCalledWith(session.sid);
  expect(w.find(qr).exists()).toBe(false);
  expect(vi.getTimerCount()).toBe(0);
});

it("只收到原生隱藏事件也會關碼、清摘要，恢復不自動出碼", async () => {
  const w = await display();
  expect(listen).toHaveBeenCalledWith("main-window:visibility", expect.any(Function));
  const notify = listen.mock.calls[0][1];
  notify({ payload: false });
  expect(close).toHaveBeenCalledWith(session.sid);
  notify({ payload: true });
  await vi.advanceTimersByTimeAsync(200);
  expect(w.find(qr).exists()).toBe(false);
  expect(w.text()).not.toContain("略過");
  expect(w.text()).toContain("同步碼已關閉");
  expect(vi.getTimerCount()).toBe(0);
  w.unmount();
  await flushPromises();
  expect(unlisten).toHaveBeenCalledTimes(3);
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
  fresh.resolve({ n: 3, summary: { ...summary, vocabCount: 321 } });
  await flushPromises();
  pending.resolve({ n: 3, summary });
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
  expect(prepare.mock.calls.at(-1)![0].isCurrent()).toBe(false);
  pending.resolve({ session, summary });
  await flushPromises();
  expect(close).toHaveBeenCalledWith(session.sid);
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
  expect(close).toHaveBeenCalledWith(session.sid);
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
  expect(w.get('[data-slot="card"]').text()).toContain("iPhone");
  expect(w.get('[role="alert"]').text()).toBe(message.replace("{bytes}", "42001"));
  expect(w.find(qr).exists()).toBe(false);
  expect(invoke).not.toHaveBeenCalled();
});

it("大包無法開入口時顯示密文大小與原因，不出碼", async () => {
  prepare.mockResolvedValueOnce({ summary, n: 61 }).mockResolvedValueOnce({ error: "TOO_MANY_SLICES_NO_LAN", len: 42001 });
  const w = await render();
  expect(w.text()).toContain(zhTW.sync.wifiOnly);
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.get('[role="alert"]').text()).toMatch(/42001 位元組.*Wi-Fi.*無法開啟區網/);
  expect(invoke).not.toHaveBeenCalled();
  expect(w.find(qr).exists()).toBe(false);
});

it("n=0 只畫一張頭碼，倒數時持續顯示 Wi-Fi 引導", async () => {
  prepare.mockResolvedValueOnce({ summary, n: 61 })
    .mockResolvedValueOnce({ summary, session: { ...session, n: 0, slices: [], host: "10.0.0.1", candidates: ["10.0.0.1"] } });
  const w = await display();
  await vi.advanceTimersByTimeAsync(11200);
  expect(w.text()).not.toMatch(/改用多張碼|輪播/);
  expect(w.text()).toContain("單張同步碼");
  expect(w.get(qr + " path").attributes("d")).toBe("M4 4h1v1h-1z");
  expect(w.text()).toContain("詞庫較大，請讓手機與電腦連同一個 Wi-Fi");
  expect(w.text()).not.toContain("預估 0");
  expect(w.text()).not.toContain(zhTW.sync.changeNetwork);
  expect(invoke).toHaveBeenCalledTimes(1);
});

it("首張矩陣晚於 Rust 截止時間，關閉入口且不顯示過期頭碼", async () => {
  const pending = Promise.withResolvers<unknown>();
  invoke.mockReturnValueOnce(pending.promise);
  const w = await display();
  vi.setSystemTime(Date.now() + 121000);
  pending.resolve({ size: 1, dark: [true] });
  await flushPromises();
  expect(w.find(qr).exists()).toBe(false);
  expect(close).toHaveBeenCalledWith(session.sid);
  expect(vi.getTimerCount()).toBe(0);
});

it.each([
  ["Macintosh", "iPhone 已透過 iCloud 自動同步，不用掃碼", "金鑰透過 iCloud 鑰匙圈同步，詞庫透過 iCloud 同步。", "Android 手機掃碼同步（Android App 測試中）", "cloud"],
  ["Windows", "Android 和 iPhone 都用掃碼", "在手機的 SayIt App 裡點「從電腦同步」，掃描下方顯示的同步碼。Android App 目前在封閉測試中。", "用手機掃碼同步", "smartphone"],
])("%s 先說明 iPhone 再顯示掃碼標題", async (ua, title, detail, heading, icon) => {
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue(ua);
  const w = await render();
  const card = w.get('[data-slot="card"]');
  expect(card.text()).toBe(title + detail);
  expect(card.find(".lucide-" + icon).exists()).toBe(true);
  expect(w.get("h2").text()).toBe(heading);
  expect(w.text().indexOf(title)).toBeLessThan(w.text().indexOf(heading));
  expect(w.text()).not.toContain("預估");
});

const lan = { host: "192.168.1.2", candidates: ["192.168.1.2", "10.0.0.1"] };
const fallback = "手機連不上？改用多張碼";

async function wifi() {
  prepare.mockResolvedValueOnce({ summary, n: 3 }).mockResolvedValueOnce({ summary, session: { ...session, ...lan, slices: [] } });
  return display();
}

function progress(state: string, pin?: string) {
  listen.mock.calls.find(([name]) => name === "sync:progress")![1]({ payload: { sid: session.sid, state, pin } });
}

it("Wi-Fi 永不輪播，收到 hello 才顯示大字確認碼，傳送中不可切換", async () => {
  const w = await wifi();
  await vi.advanceTimersByTimeAsync(115000);
  expect(w.text()).toContain("單張同步碼");
  expect(w.text()).not.toContain("0073");
  progress("pin", "0073");
  await flushPromises();
  expect(w.get(".text-5xl").text()).toBe("0073");
  progress("sending");
  await flushPromises();
  expect(w.text()).toContain("傳送中");
  expect(w.get("button").attributes("disabled")).toBeDefined();
  progress("closed");
  await flushPromises();
  expect(w.text()).toContain("傳送失敗，請按「顯示同步碼」再試一次");
  expect(w.find(qr).exists()).toBe(false);
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.text()).not.toContain("傳送中");
});

it("手動切換建立獨立多張碼輪次並忽略舊事件", async () => {
  const w = await wifi();
  progress("pin", "0073");
  prepare.mockResolvedValueOnce({ summary, session: { ...session, sid: "abcdef01" } });
  await w.findAll("button").find(b => b.text() === fallback)!.trigger("click");
  await flushPromises();
  expect(close).toHaveBeenCalledWith(session.sid);
  expect(prepare).toHaveBeenLastCalledWith(expect.objectContaining({ multi: true }));
  progress("pin", "0073");
  progress("closed");
  await vi.advanceTimersByTimeAsync(200);
  expect(w.text()).toContain("這幾張碼被拍到就等於金鑰外流");
  expect(w.text()).not.toContain("0073");
  expect(w.get(qr + " path").attributes("d")).toBe("M5 4h1v1h-1z");
});

it.each(["sent", "closed"])("傳送中倒數結束，等待 Rust 的 %s", async result => {
  const w = await wifi();
  progress("sending");
  vi.setSystemTime(Date.now() + 121000);
  await vi.advanceTimersByTimeAsync(200);
  expect(w.text()).toContain("剩下 0:00");
  expect(close).not.toHaveBeenCalled();
  expect(w.text()).toContain("傳送中");
  expect(w.text()).not.toContain("傳送失敗");
  expect(vi.getTimerCount()).toBe(0);
  if (result === "sent") {
    listen.mock.calls.find(([name]) => name === "sync:sent")![1]({ payload: { sid: session.sid } });
  } else progress("closed");
  await flushPromises();
  expect(close).toHaveBeenCalledExactlyOnceWith(session.sid);
  expect(w.text()).toContain(result === "sent" ? "已送出" : "傳送失敗，請按「顯示同步碼」再試一次");
});

it.each(["hide", "close"])("傳送中中止 %s", async reason => {
  const w = await wifi();
  progress("sending");
  await flushPromises();
  if (reason === "hide") hide();
  else await w.findAll("button").find(b => b.text() === "關閉同步碼")!.trigger("click");
  await flushPromises();
  expect(close).toHaveBeenCalledWith(session.sid);
  expect(w.text()).toContain("傳送失敗，請按「顯示同步碼」再試一次");
});

it("只有 Wi-Fi 的大詞庫有多個網路可選，無多張碼按鈕", async () => {
  prepare.mockResolvedValueOnce({ summary, n: 61 }).mockResolvedValueOnce({ summary, session: { ...session, ...lan, n: 0, slices: [] } });
  const w = await display();
  expect(w.get("#sync-network").text()).toContain(lan.host);
  expect(w.text()).not.toContain(fallback);
});

it("n=0 送出即關閉入口", async () => {
  prepare.mockResolvedValueOnce({ summary, n: 61 }).mockResolvedValueOnce({ summary, session: { ...session, ...lan, n: 0, slices: [] } });
  const w = await display();
  const notify = listen.mock.calls.find(([name]) => name === "sync:sent")![1];
  notify({ payload: { sid: session.sid } });
  await vi.advanceTimersByTimeAsync(5000);
  notify({ payload: { sid: session.sid } });
  await flushPromises();
  expect(close).toHaveBeenCalledExactlyOnceWith(session.sid);
  expect(prepare).toHaveBeenCalledTimes(2);
  expect(w.get('[role="status"]').text()).toBe("已送出");
  expect(w.find(qr).exists()).toBe(false);
  expect(w.text()).not.toContain("略過");
  expect(vi.getTimerCount()).toBe(0);
  hide();
  await flushPromises();
  expect(close).toHaveBeenCalledExactlyOnceWith(session.sid);
  expect(w.get('[role="status"]').text()).toBe("已送出");
});

it("關閉後、下一輪尚未建立時的舊送出事件不污染新狀態", async () => {
  const w = await display();
  await w.get("button").trigger("click");
  const notify = listen.mock.calls.find(([name]) => name === "sync:sent")![1];
  notify({ payload: { sid: session.sid } });
  prepare.mockResolvedValueOnce({ summary, session: { ...session, sid: "abcdef01" } });
  await w.get("button").trigger("click");
  await flushPromises();
  expect(w.get('[role="status"]').text()).toBe("正在輪播同步碼");
});

it("換網路先關舊入口，只接受新一輪送出事件", async () => {
  const first = { ...session, ...lan };
  const next = { ...first, host: lan.candidates[1], sid: "abcdef01", header: "2" };
  prepare.mockResolvedValueOnce({ summary, n: 3 }).mockResolvedValueOnce({ summary, session: first })
    .mockResolvedValueOnce({ summary, session: next });
  const w = await display();
  expect(w.text()).toContain(fallback);
  expect(w.text()).toContain("手機連不上？換一個網路");
  expect(w.get("#sync-network").text()).toContain(first.host);
  await vi.advanceTimersByTimeAsync(8000);
  expect(w.get(qr + " path").attributes("d")).toBe("M4 4h1v1h-1z");
  const notify = listen.mock.calls.find(([name]) => name === "sync:sent")![1];
  const select = w.getComponent(Select);
  select.vm.$emit("update:modelValue", first.host);
  expect(close).not.toHaveBeenCalled();
  select.vm.$emit("update:modelValue", next.host);
  await flushPromises();
  expect(close).toHaveBeenCalledExactlyOnceWith(first.sid);
  expect(close.mock.invocationCallOrder[0]).toBeLessThan(prepare.mock.invocationCallOrder[2]);
  expect(prepare).toHaveBeenLastCalledWith(expect.objectContaining({ preferred: next.host }));
  expect(w.get("#sync-network").text()).toContain(next.host);
  expect(w.get(qr + " path").attributes("d")).toBe("M4 5h1v1h-1z");
  notify({ payload: { sid: first.sid } });
  await vi.advanceTimersByTimeAsync(9999);
  expect(w.get('[role="status"]').text()).toBe(zhTW.sync.waiting);
  notify({ payload: { sid: next.sid } });
  await flushPromises();
  expect(w.get('[role="status"]').text()).toBe("已送出");
  await vi.advanceTimersByTimeAsync(11000);
  expect(w.text()).toContain("請在手機上確認是否已收齊。");
  expect(w.find(qr).exists()).toBe(false);
  expect(vi.getTimerCount()).toBe(0);
  expect(close).toHaveBeenLastCalledWith(next.sid);
  expect(w.get("button").text()).toBe("返回同步頁");
  const back = w.get("button");
  await Promise.all([back.trigger("click"), back.trigger("click")]);
  await flushPromises();
  expect(close).toHaveBeenLastCalledWith(next.sid);
  expect(prepare).toHaveBeenCalledTimes(4);
  expect(prepare).toHaveBeenLastCalledWith(undefined);
  expect(w.text()).toContain(zhTW.sync.notice);
  expect(w.find(qr).exists()).toBe(false);
});

it("待命隱藏不誤報逾時，重讀後只列出最新略過名單", async () => {
  const w = await render();
  hide();
  await flushPromises();
  expect(w.text()).toContain(zhTW.sync.notice);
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

it("傳送中離頁，返回同步頁顯示重新產生", async () => {
  const w = await wifi();
  progress("sending");
  w.unmount();
  expect(close).toHaveBeenCalledWith(session.sid);
  const back = await render();
  expect(back.text()).toContain("傳送失敗，請按「顯示同步碼」再試一次");
  expect(back.find(qr).exists()).toBe(false);
});

it("Wi-Fi 等待期間過期也須重新產生", async () => {
  const w = await wifi();
  await vi.advanceTimersByTimeAsync(120000);
  expect(w.text()).toContain("傳送失敗，請按「顯示同步碼」再試一次");
});
