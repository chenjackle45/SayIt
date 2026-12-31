import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
let MainApp: typeof import("../../src/MainApp.vue").default;
let useSettingsStore: typeof import("../../src/stores/useSettingsStore").useSettingsStore;
import i18n from "../../src/i18n";

const h = vi.hoisted(() => ({
  data: new Map<string, unknown>(), invoke: vi.fn(), save: vi.fn(), check: vi.fn(), emitTo: vi.fn(),
  listeners: new Map<string, (event: unknown) => void>(), visible: true,
}));
vi.mock("@tauri-apps/plugin-store", () => ({ load: async () => ({
  get: async (key: string) => h.data.get(key), set: async (key: string, value: unknown) => { h.data.set(key, value); }, save: h.save,
}) }));

vi.mock("@tauri-apps/api/core", () => ({ invoke: async (...args: unknown[]) => {
  const result = await h.invoke(...args);
  if (args[0] === "get_permission_status" && typeof result === "boolean") return { accessibility: result ? "granted" : "denied", inputMonitoring: "granted", microphone: "granted", monitorsReady: false };
  return result;
} }));
vi.mock("@tauri-apps/api/event", () => ({ emit: vi.fn(), emitTo: h.emitTo, listen: vi.fn(async (event: string, callback: (event: unknown) => void) => {
  h.listeners.set(event, callback); return () => h.listeners.delete(event);
}) }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: () => ({ show: vi.fn(), setFocus: vi.fn(), isVisible: async () => h.visible }) }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
vi.mock("../../src/lib/database", () => ({ getDatabaseInitError: () => null, getDatabase: () => ({ select: async () => [{ count: 0 }] }) }));
vi.mock("../../src/stores/useVocabularyStore", () => ({ useVocabularyStore: () => ({ fetchTermList: vi.fn().mockResolvedValue(undefined), inboxCount: 0 }) }));
vi.mock("../../src/composables/useCrossWindowSettingsSync", () => ({ useCrossWindowSettingsSync: vi.fn() }));
vi.mock("@tauri-apps/plugin-updater", () => ({ check: h.check }));

const slot = { template: "<div><slot /></div>" };
const stubs = Object.fromEntries(["SidebarProvider", "Sidebar", "SidebarHeader", "SidebarContent", "SidebarGroup", "SidebarGroupContent", "SidebarMenu", "SidebarMenuItem", "SidebarMenuButton", "SidebarInset", "SidebarFooter"].map((s) => [s, slot]));
const wrappers: VueWrapper[] = [];
const modals = () => Array.from(document.querySelectorAll('[role="dialog"], [role="alertdialog"]'));
async function render(realSidebar = false) {
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: "/records", component: { template: "<p>記錄</p>" } },
    { path: "/dictionary", component: { template: "<p>詞庫</p>" } },
    { path: "/sync", component: slot },
    { path: "/settings/:tab", component: { template: "<p>設定</p>" } },
    { path: "/settings", redirect: "/settings/general" },
  ] });
  await router.push("/records");
  const wrapper = mount(MainApp, { attachTo: document.body, global: { plugins: [i18n, router], stubs: { ...stubs, SidebarStatus: !realSidebar, SiteHeader: true, Toaster: true } } });
  wrappers.push(wrapper); await flushPromises(); return { wrapper, router };
}
beforeEach(async () => {
  vi.resetModules();
  MainApp = (await import("../../src/MainApp.vue")).default;
  ({ useSettingsStore } = await import("../../src/stores/useSettingsStore"));
  h.visible = true;
  setActivePinia(createPinia()); h.data.clear(); h.listeners.clear();
  h.save.mockReset().mockResolvedValue(undefined); h.invoke.mockReset().mockResolvedValue(false); h.check.mockReset(); h.emitTo.mockReset();
  vi.stubGlobal("__APP_VERSION__", "0.17.0");
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Macintosh");
  vi.stubGlobal("ResizeObserver", class { observe() {} unobserve() {} disconnect() {} });
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval", "Date"] });
  Element.prototype.scrollIntoView = vi.fn();
  i18n.global.locale.value = "zh-TW";
});
afterEach(() => { wrappers.splice(0).forEach((w) => w.unmount()); document.body.innerHTML = ""; vi.useRealTimers(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

type Phase = "idle" | "recording" | "processing" | "unsaved";
const text = (key: string) => i18n.global.t(`mainApp.update.${key}`);
const button = (label: string, root: ParentNode = document) => Array.from(root.querySelectorAll("button")).find((b) => b.textContent?.trim() === text(label));
const restarts = () => h.invoke.mock.calls.filter(([command]) => command === "request_app_restart").length;
const pass = async (ms = 0) => { await vi.advanceTimersByTimeAsync(ms); await flushPromises(); };

/** 假的錄音視窗：phase 是 null 就不回答。 */
function setupHud(phase: Phase | null, round = 1) {
  const hud = { phase, round, requestIds: [] as number[] };
  h.emitTo.mockImplementation(async (target: string, event: string, payload: { requestId: number }) => {
    if (target !== "main" || event !== "voice-flow:progress-request") return;
    hud.requestIds.push(payload.requestId);
    if (hud.phase) reply(payload.requestId, hud.phase, hud.round);
  });
  return hud;
}
const reply = (requestId: number, phase: Phase, round = 1) => h.listeners.get("voice-flow:progress-reply")?.({ payload: { requestId, phase, round } });

function makeUpdate() {
  let isDownloaded = false;
  return {
    version: "0.18.0",
    download: vi.fn(async () => { isDownloaded = true; }),
    install: vi.fn(async () => {
      if (!isDownloaded) throw new Error("Update.install called before Update.download");
      isDownloaded = false;
    }),
  };
}

async function open(update = makeUpdate()) {
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: true } : undefined);
  h.check.mockResolvedValue(update);
  useSettingsStore().onboardingState = "done";
  const { wrapper } = await render();
  return { wrapper, update };
}
/** 走到按下「安裝並重啟」或「開始更新」為止。 */
async function startUpdate(flow: string, update = makeUpdate()) {
  await open(update);
  if (flow === "自動") await pass(5000); else { button("checkUpdate")!.click(); await pass(); }
  const label = flow === "自動" ? "installRestart" : "startUpdate";
  await vi.waitFor(() => expect(button(label)).toBeDefined());
  button(label)!.click(); await pass();
  return update;
}

it.each(["自動", "手動"])("%s更新：沒在錄音就直接安裝並重啟一次，不跳等待畫面", async (flow) => {
  setupHud("idle");
  const update = await startUpdate(flow);
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce();
  expect(document.body.textContent).not.toContain(text("waitTitle"));
});

it.each(["自動", "手動"])("%s更新：說清楚在等什麼，錄音處理完才安裝並重啟一次", async (flow) => {
  const hud = setupHud("recording");
  const update = await startUpdate(flow);
  for (const phase of ["recording", "processing", "unsaved"] as const) {
    hud.phase = phase; await pass(1000);
    await vi.waitFor(() => expect(modals()[0]?.textContent).toContain(text(`wait.${phase}`)));
    expect(modals()).toHaveLength(1);
    expect(button("waitSkip")).toBeUndefined();
  }
  expect(update.install).not.toHaveBeenCalled(); expect(restarts()).toBe(0);
  expect(button("installing")!.disabled).toBe(true);
  hud.phase = "idle"; await pass(1000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce(); expect(modals()).toHaveLength(0);
  expect(h.listeners.has("voice-flow:progress-reply")).toBe(false);
});

it("手動更新下載期間開始錄音，下載完不安裝", async () => {
  const hud = setupHud("idle");
  const update = makeUpdate();
  let finishDownload!: () => void;
  const download = update.download.getMockImplementation()!;
  update.download.mockImplementation(async () => { await new Promise<void>((resolve) => { finishDownload = resolve; }); await download(); });
  await startUpdate("手動", update);
  hud.phase = "recording"; finishDownload(); await pass(1000);
  expect(update.install).not.toHaveBeenCalled();
  hud.phase = "idle"; await pass(1000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
});

it("安裝途中開始錄音：等完才重啟，不重裝；此時先不更新，下次按只重啟", async () => {
  const hud = setupHud("idle");
  const update = makeUpdate();
  const install = update.install.getMockImplementation()!;
  update.install.mockImplementation(async () => { await install(); hud.phase = "recording"; });
  await startUpdate("自動", update); await pass(1000);
  expect(update.install).toHaveBeenCalledOnce(); expect(restarts()).toBe(0);
  button("waitCancel")!.click(); await pass();
  hud.phase = "idle"; await pass(5000);
  expect(restarts()).toBe(0);
  button("installNow")!.click(); await pass();
  button("installRestart")!.click(); await pass();
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce();
});

it.each(["自動", "手動"])("%s更新按「先不更新」：馬上收起、之後也不安裝，再按一次可以更新", async (flow) => {
  const hud = setupHud("recording");
  const update = await startUpdate(flow); await pass(1000);
  button("waitCancel")!.click(); await pass();
  expect(modals()).toHaveLength(0);
  hud.phase = "idle"; await pass(5000);
  expect(update.install).not.toHaveBeenCalled();
  button("installNow")!.click(); await pass();
  button("installRestart")!.click(); await pass();
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce();
});

it("錄音再久都不催；處理中連續 5 分鐘才能選直接更新，按了才更新", async () => {
  const hud = setupHud("recording");
  const update = await startUpdate("自動");
  await pass(600_000);
  expect(button("waitSkip")).toBeUndefined();
  hud.phase = "processing"; await pass(298_000);
  expect(button("waitSkip")).toBeUndefined();
  await pass(4_000);
  expect(modals()[0].textContent).toContain(text("waitLong"));
  expect(update.install).not.toHaveBeenCalled();
  button("waitSkip")!.click(); await pass();
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce();
});

it("處理中換成下一輪錄音，5 分鐘重新算", async () => {
  const hud = setupHud("processing");
  await startUpdate("自動"); await pass(200_000);
  hud.round = 2; await pass(200_000);
  expect(button("waitSkip")).toBeUndefined();
  await pass(105_000);
  expect(button("waitSkip")).toBeDefined();
});

it("選直接更新後，安裝途中新錄的一輪照樣要等", async () => {
  const hud = setupHud("processing");
  const update = makeUpdate();
  const install = update.install.getMockImplementation()!;
  update.install.mockImplementation(async () => { await install(); hud.round = 2; hud.phase = "recording"; });
  await startUpdate("自動", update); await pass(302_000);
  button("waitSkip")!.click(); await pass(1000);
  expect(update.install).toHaveBeenCalledOnce(); expect(restarts()).toBe(0);
  expect(modals()[0].textContent).toContain(text("wait.recording"));
  hud.phase = "idle"; await pass(1000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
});

it("錄音視窗從頭到尾沒回答：5 秒後照常更新；別次的回答不算數", async () => {
  const hud = setupHud(null);
  const update = await startUpdate("自動");
  await pass(4000);
  reply(hud.requestIds[0] + 99, "recording"); await pass();
  expect(update.install).not.toHaveBeenCalled(); expect(modals()).toHaveLength(0);
  await pass(1000); await pass(5000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
});

it("上一次晚到的「沒在錄音」不算數", async () => {
  const hud = setupHud("recording");
  const update = await startUpdate("自動");
  const staleId = hud.requestIds[0];
  hud.phase = null; await pass(1000);
  reply(staleId, "idle"); await pass(1000);
  expect(update.install).not.toHaveBeenCalled();
});

it("已知在錄音、之後錄音視窗沒回應：不自己裝，改成讓使用者選", async () => {
  const hud = setupHud("recording");
  const update = await startUpdate("自動");
  hud.phase = null; await pass(7000);
  expect(update.install).not.toHaveBeenCalled();
  expect(modals()[0].textContent).toContain(text("waitLong"));
  button("waitSkip")!.click(); await pass(10_000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
});

it.each([1500, 6500])("錄音視窗沒回應、等了 %i 毫秒按「先不更新」，馬上收起", async (waited) => {
  const hud = setupHud("recording");
  const update = await startUpdate("自動");
  hud.phase = null; await pass(waited);
  button("waitCancel")!.click(); await pass();
  expect(modals()).toHaveLength(0); expect(button("installNow")).toBeDefined();
  expect(update.install).not.toHaveBeenCalled();
});

it("已知有錄音沒存好、錄音視窗沒回應：先不更新後再按一次，也不自己裝", async () => {
  const hud = setupHud("unsaved");
  const update = await startUpdate("自動");
  hud.phase = null; await pass(1500);
  button("waitCancel")!.click(); await pass();
  button("installNow")!.click(); await pass();
  button("installRestart")!.click(); await pass(10_000);
  expect(update.install).not.toHaveBeenCalled(); expect(restarts()).toBe(0);
  expect(modals()[0].textContent).toContain(text("waitLong"));
});

it("處理中先不更新、馬上再按一次：不會提早出現「直接更新」", async () => {
  setupHud("processing");
  await startUpdate("自動"); await pass(1500);
  button("waitCancel")!.click(); await pass();
  button("installNow")!.click(); await pass();
  button("installRestart")!.click(); await pass(1500);
  expect(modals()[0].textContent).toContain(text("wait.processing"));
  expect(button("waitSkip")).toBeUndefined();
});

it("安裝前等過的錄音已處理完，重啟前錄音視窗沒回應：照常重啟", async () => {
  const hud = setupHud("recording");
  const update = makeUpdate();
  const install = update.install.getMockImplementation()!;
  update.install.mockImplementation(async () => { await install(); hud.phase = null; });
  await startUpdate("自動", update); await pass(1000);
  hud.phase = "idle"; await pass(8000);
  await vi.waitFor(() => expect(restarts()).toBe(1));
});

it("按「直接更新」時下一輪已經開始、回答還沒到：那一輪照樣要等", async () => {
  const hud = setupHud("processing");
  const update = await startUpdate("自動"); await pass(302_000);
  hud.phase = null; await pass(1000);
  button("waitSkip")!.click(); await pass();
  reply(hud.requestIds.at(-1)!, "recording", 2); await pass();
  expect(update.install).not.toHaveBeenCalled();
  expect(modals()[0].textContent).toContain(text("wait.recording"));
});

it("錄音視窗較晚才啟動好：5 秒內開始回答就算數", async () => {
  const hud = setupHud(null);
  const update = await startUpdate("自動"); await pass(1500);
  hud.phase = "recording"; await pass(10_000);
  expect(update.install).not.toHaveBeenCalled();
  expect(modals()[0].textContent).toContain(text("wait.recording"));
});

it("背景檢查一直沒回來：30 秒後放開，可以手動更新", async () => {
  setupHud("idle");
  const { update } = await open();
  // 更新套件：有給逾時才會放棄
  h.check.mockReset().mockImplementationOnce((options?: { timeout?: number }) => new Promise((_, reject) => {
    if (options?.timeout) setTimeout(() => reject(new Error("timed out")), options.timeout);
  })).mockResolvedValue(update);
  await pass(5000); await vi.waitFor(() => expect(button("checking")).toBeDefined());
  await pass(30_000);
  button("checkUpdate")!.click(); await pass();
  await vi.waitFor(() => expect(button("startUpdate")).toBeDefined());
  button("startUpdate")!.click(); await pass();
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce();
});

it("背景檢查還沒回來時不能再手動檢查，下載好的更新不會被換掉", async () => {
  setupHud("idle");
  const { update } = await open();
  let finishCheck!: (value: unknown) => void;
  h.check.mockReset().mockImplementationOnce(() => new Promise((resolve) => { finishCheck = resolve; })).mockResolvedValue(makeUpdate());
  await pass(5000);
  await vi.waitFor(() => expect(h.check).toHaveBeenCalledOnce());
  expect(button("checking")!.disabled).toBe(true);
  finishCheck(update); await pass();
  await vi.waitFor(() => expect(button("installRestart")).toBeDefined());
  button("installRestart")!.click(); await pass();
  await vi.waitFor(() => expect(restarts()).toBe(1));
  expect(update.install).toHaveBeenCalledOnce(); expect(h.check).toHaveBeenCalledOnce();
});

it("手動的「發現新版本」還開著時，背景不另外檢查；沒有更新時檢查鈕恢復可按", async () => {
  setupHud("idle");
  await open();
  button("checkUpdate")!.click(); await pass();
  await vi.waitFor(() => expect(button("startUpdate")).toBeDefined());
  await pass(5000);
  expect(h.check).toHaveBeenCalledOnce();
  button("cancel")!.click(); h.check.mockResolvedValue(null);
  await pass(15 * 60_000);
  expect(h.check).toHaveBeenCalledTimes(2);
  expect(button("checkUpdate")!.disabled).toBe(false);
});
