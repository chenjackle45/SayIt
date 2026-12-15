import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { nextTick } from "vue";
let MainApp: typeof import("../../src/MainApp.vue").default;
import PreferencesView from "../../src/views/PreferencesView.vue";
let useSettingsStore: typeof import("../../src/stores/useSettingsStore").useSettingsStore;
import i18n from "../../src/i18n";

const h = vi.hoisted(() => ({
  data: new Map<string, unknown>(), invoke: vi.fn(), download: vi.fn(), save: vi.fn(),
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
vi.mock("@tauri-apps/api/event", () => ({ emit: vi.fn(), listen: vi.fn(async (event: string, callback: (event: unknown) => void) => {
  h.listeners.set(event, callback); return () => h.listeners.delete(event);
}) }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: () => ({ show: vi.fn(), setFocus: vi.fn(), isVisible: async () => h.visible }) }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
vi.mock("../../src/lib/database", () => ({ getDatabaseInitError: () => null, getDatabase: () => ({ select: async () => [{ count: 0 }] }) }));
vi.mock("../../src/stores/useVocabularyStore", () => ({ useVocabularyStore: () => ({ fetchTermList: vi.fn().mockResolvedValue(undefined), inboxCount: 0 }) }));
vi.mock("../../src/composables/useCrossWindowSettingsSync", () => ({ useCrossWindowSettingsSync: vi.fn() }));
vi.mock("../../src/lib/autoUpdater", () => ({
  checkForAppUpdate: vi.fn(async () => ({ status: "update-available", version: "0.18.0" })), downloadUpdate: h.download,
}));

const slot = { template: "<div><slot /></div>" };
const stubs = Object.fromEntries(["SidebarProvider", "Sidebar", "SidebarHeader", "SidebarContent", "SidebarGroup", "SidebarGroupContent", "SidebarMenu", "SidebarMenuItem", "SidebarMenuButton", "SidebarInset", "SidebarFooter"].map((s) => [s, slot]));
const wrappers: VueWrapper[] = [];
const modals = () => Array.from(document.querySelectorAll('[role="dialog"], [role="alertdialog"]'));
const press = (key: string) => window.dispatchEvent(new KeyboardEvent("keydown", { key, metaKey: true, bubbles: true, cancelable: true }));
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
  h.save.mockReset().mockResolvedValue(undefined); h.invoke.mockReset().mockResolvedValue(false); h.download.mockReset().mockResolvedValue(undefined);
  vi.stubGlobal("__APP_VERSION__", "0.17.0");
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Macintosh");
  vi.stubGlobal("ResizeObserver", class { observe() {} unobserve() {} disconnect() {} });
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "setInterval", "clearInterval"] });
  Element.prototype.scrollIntoView = vi.fn();
  i18n.global.locale.value = "zh-TW";
});
afterEach(() => { wrappers.splice(0).forEach((w) => w.unmount()); document.body.innerHTML = ""; vi.useRealTimers(); vi.restoreAllMocks(); vi.unstubAllGlobals(); });

it.each(["upgrade", "manual-update", "auto-install"])("%s 開著時，側欄觀察缺權限後授權仍重啟一次", async (modal) => {
  let granted = false;
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: granted ? "granted" : "denied", inputMonitoring: "granted", microphone: "granted", monitorsReady: false } : undefined);
  const settings = useSettingsStore();
  settings.onboardingState = "done";
  const { wrapper } = await render(true);
  wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$emit("close");
  await flushPromises();
  if (modal === "upgrade") settings.showPromptUpgradeNotice = true;
  else if (modal === "manual-update") {
    const checkUpdate = Array.from(wrapper.element.querySelectorAll("button")).find((button) => button.textContent?.trim() === i18n.global.t("mainApp.update.checkUpdate"))!;
    checkUpdate.click();
  } else await vi.advanceTimersByTimeAsync(5000);
  await flushPromises();
  await vi.waitFor(() => expect(modals()).toHaveLength(1));
  const title = modal === "upgrade" ? "mainApp.upgradeNotice.title" : modal === "manual-update" ? "mainApp.update.newVersionTitle" : "mainApp.update.autoInstallTitle";
  expect(modals()[0].textContent).toContain(i18n.global.t(title));
  expect(wrapper.get('[data-testid="sidebar-status"]').text()).toContain(i18n.global.t("permissionHealth.count", { count: 4 }));
  granted = true;
  await vi.advanceTimersByTimeAsync(2000);
  expect(h.invoke.mock.calls.filter(([command]) => command === "ensure_input_monitors")).toHaveLength(1);
  expect(wrapper.get('[data-testid="sidebar-status"]').text()).not.toContain(i18n.global.t("permissionHealth.count", { count: 4 }));
  expect(modals()).toHaveLength(1);
  expect(modals()[0].textContent).toContain(i18n.global.t(title));
});

it("慢載入、權限false先回、引導中快捷鍵／原生導頁與下載完成：最多一個模態；done先權限後更新", async () => {
  const { wrapper, router } = await render();
  const settings = useSettingsStore();
  expect(settings.onboardingState).toBe("pending"); expect(modals()).toHaveLength(0);
  // pending 期間不啟動獨立權限檢查，不讓false先回搶開AccessibilityGuide。
  expect(h.invoke).not.toHaveBeenCalledWith("get_permission_status");
  press("k"); press(","); h.listeners.get("main-window:navigate")!({ payload: { path: "/settings" } });
  await flushPromises(); expect(router.currentRoute.value.path).toBe("/records"); expect(modals()).toHaveLength(0);
  let finishSaving!: () => void;
  h.save.mockReturnValueOnce(new Promise<void>((resolve) => { finishSaving = resolve; }));
  const preparing = settings.prepareOnboarding(); await flushPromises();
  expect(settings.onboardingState).toBe("pending");
  finishSaving(); await preparing; await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain("先開啟輔助使用權限");
  press("k"); press(","); h.listeners.get("main-window:navigate")!({ payload: {} });
  await vi.advanceTimersByTimeAsync(5000);
  await vi.waitFor(() => expect(h.download).toHaveBeenCalledOnce()); await flushPromises();
  expect(router.currentRoute.value.path).toBe("/records"); expect(modals()).toHaveLength(1);
  expect(document.body.textContent).not.toContain("更新已下載完成");
  let finishPermission!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((resolve) => { finishPermission = resolve; }) : Promise.resolve());
  await settings.completeOnboarding(); await flushPromises();
  expect(modals()).toHaveLength(0); // 等待權限，不先搶開更新
  finishPermission(false); await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain("需要輔助使用權限");
  wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$emit("close"); await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain(i18n.global.t("mainApp.update.autoInstallTitle"));
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("mainApp.update.later"))!.click();
  await flushPromises(); expect(modals()).toHaveLength(0);
  expect(router.currentRoute.value.path).toBe("/records"); // 暫緩的導頁不補執行
});
it("舊權限檢查晚回不蓋過重新開啟的引導；showing關閉已開面板", async () => {
  const settings = useSettingsStore(); settings.onboardingState = "done";
  h.invoke.mockResolvedValue(true);
  await render(); press("k"); await flushPromises();
  expect(modals()).toHaveLength(1);
  expect(document.querySelector('[data-slot="dialog-content"] input')).not.toBeNull();
  settings.reopenOnboarding(); await flushPromises();
  expect(modals()).toHaveLength(1); expect(document.querySelector('[data-slot="dialog-content"] input')).toBeNull();
  let oldPermission!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((resolve) => { oldPermission = resolve; }) : Promise.resolve());
  await settings.completeOnboarding(); settings.reopenOnboarding();
  oldPermission(false); await flushPromises();
  expect(modals()).toHaveLength(1); expect(document.body.textContent).not.toContain("需要輔助使用權限");
});
it("done後權限、更新摘要與下載提示逐個顯示，不疊窗", async () => {
  const settings = useSettingsStore(); await render();
  await vi.advanceTimersByTimeAsync(5000);
  await vi.waitFor(() => expect(h.download).toHaveBeenCalledOnce()); await flushPromises();
  settings.showPromptUpgradeNotice = true; settings.onboardingState = "done"; await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain("需要輔助使用權限");
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === "稍後設定")!.click(); await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain(i18n.global.t("mainApp.upgradeNotice.title"));
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("mainApp.upgradeNotice.dismiss"))!.click(); await flushPromises();
  expect(modals()).toHaveLength(1); expect(modals()[0].textContent).toContain(i18n.global.t("mainApp.update.autoInstallTitle"));
});
it("關於的重新顯示入口只開引導、不清完成旗標", async () => {
  h.data.set("onboardingCompleted", true);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/settings/about", component: { template: "<p />" } }] });
  await router.push("/settings/about");
  const wrapper = mount(PreferencesView, { props: { tab: "about" }, global: { plugins: [i18n, router], stubs: { SettingsView: true } } }); wrappers.push(wrapper);
  await wrapper.get('[data-testid="reopen-onboarding"]').trigger("click");
  expect(useSettingsStore().onboardingState).toBe("showing"); expect(h.data.get("onboardingCompleted")).toBe(true); expect(h.save).not.toHaveBeenCalled();
});

it("重開並關閉引導後，舊輪權限晚回不能蓋過新輪已授權結果", async () => {
  const resolvers: Array<(value: boolean) => void> = [];
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((resolve) => { resolvers.push(resolve); }) : Promise.resolve());
  const settings = useSettingsStore(); settings.onboardingState = "done"; await render();
  settings.reopenOnboarding(); await flushPromises();
  await settings.completeOnboarding(); await flushPromises();
  // 單一在途查詢跨引導生命週期共用，沒有第二、第三份請求。
  expect(resolvers).toHaveLength(1);
  resolvers[0](true); await flushPromises(); expect(modals()).toHaveLength(0);
});
it("更新接管已開面板後，關閉更新不重播面板", async () => {
  h.invoke.mockResolvedValue(true); const settings = useSettingsStore(); settings.onboardingState = "done";
  await render(); press("k"); await flushPromises(); expect(modals()).toHaveLength(1);
  await vi.advanceTimersByTimeAsync(5000); await vi.waitFor(() => expect(h.download).toHaveBeenCalledOnce()); await flushPromises();
  expect(modals()).toHaveLength(1); expect(document.querySelector('[data-slot="dialog-content"] input')).toBeNull();
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("mainApp.update.later"))!.click(); await flushPromises();
  expect(modals()).toHaveLength(0); expect(document.querySelector('[data-slot="dialog-content"] input')).toBeNull();
});

it("手動更新提示也經過單一模態排程", async () => {
  h.invoke.mockResolvedValue(true); useSettingsStore().onboardingState = "done"; await render();
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("mainApp.update.checkUpdate"))!.click();
  await vi.waitFor(() => expect(modals()).toHaveLength(1));
  expect(modals()[0].textContent).toContain(i18n.global.t("mainApp.update.newVersionTitle"));
});

it("前次已驗權限，重開引導後done仍須等這次權限才顯示排隊更新", async () => {
  h.invoke.mockResolvedValue(true); const settings = useSettingsStore(); settings.onboardingState = "done"; await render();
  settings.reopenOnboarding(); await flushPromises();
  await vi.advanceTimersByTimeAsync(5000); await vi.waitFor(() => expect(h.download).toHaveBeenCalledOnce()); await flushPromises();
  let resolve!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((r) => { resolve = r; }) : Promise.resolve());
  await settings.completeOnboarding(); await flushPromises(); expect(modals()).toHaveLength(0);
  resolve(false); await flushPromises(); expect(modals()).toHaveLength(1);
  expect(modals()[0].textContent).toContain("需要輔助使用權限");
});

it("遷移提示優先於一般權限／更新；稍後只關本次，重新掛載仍顯示", async () => {
  const settings = useSettingsStore();
  settings.onboardingState = "done";
  settings.migrationNoticePending = true;
  const { wrapper } = await render();
  expect(modals()).toHaveLength(1);
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.title"));
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.microphone"));
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.description"));
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.accessibility"));
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.oldApp"));
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("accessibility.openSettings"))!.click();
  await flushPromises(); expect(h.invoke).toHaveBeenCalledWith("open_privacy_settings", { pane: "accessibility" });
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("migrationNotice.later"))!.click();
  await flushPromises();
  expect(modals()).toHaveLength(0); expect(settings.migrationNoticePending).toBe(true);
  expect(h.save).not.toHaveBeenCalled();
  wrapper.unmount();
  await render();
  expect(modals()).toHaveLength(1);
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.title"));
});

it("遷移提示輪詢授權成功才持久清旗標，重開不再出現", async () => {
  h.data.set("migrationNoticePending", true);
  h.data.set("onboardingCompleted", true);
  const settings = useSettingsStore();
  await settings.loadSettings(); await settings.prepareOnboarding();
  const { wrapper } = await render();
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.title"));
  expect(h.data.get("migrationNoticePending")).toBe(true);
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false } : undefined);
  await vi.advanceTimersByTimeAsync(2000); await flushPromises();
  expect(h.invoke).toHaveBeenCalledWith("ensure_input_monitors");
  expect(h.data.get("migrationNoticePending")).toBe(false);
  expect(settings.migrationNoticePending).toBe(false);
  expect(h.save).toHaveBeenCalled(); expect(modals()).toHaveLength(0);
  wrapper.unmount(); await render(); expect(modals()).toHaveLength(0);
});

it("未授權時即使關閉 Dialog 也不清旗標；卸載後晚回的授權不得清除", async () => {
  const settings = useSettingsStore(); settings.onboardingState = "done"; settings.migrationNoticePending = true;
  const { wrapper } = await render();
  document.querySelector<HTMLButtonElement>('[data-slot="dialog-close"]')?.click();
  await flushPromises(); expect(modals()).toHaveLength(0); expect(settings.migrationNoticePending).toBe(true); expect(h.save).not.toHaveBeenCalled();
  wrapper.unmount();
  let resolve!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status" ? new Promise<boolean>((r) => { resolve = r; }) : Promise.resolve());
  const second = await render(); second.wrapper.unmount(); resolve(true); await flushPromises();
  expect(settings.migrationNoticePending).toBe(true); expect(h.save).not.toHaveBeenCalled();
});

it("遷移稍後不擋更新提示，持久化失敗也不誤清旗標", async () => {
  const settings = useSettingsStore(); settings.onboardingState = "done"; settings.migrationNoticePending = true;
  const { wrapper } = await render();
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("migrationNotice.later"))!.click();
  await flushPromises();
  await vi.advanceTimersByTimeAsync(5000); await flushPromises();
  expect(modals()).toHaveLength(1);
  expect(modals()[0].textContent).toContain(i18n.global.t("mainApp.update.autoInstallTitle"));
  wrapper.unmount();
  h.save.mockRejectedValueOnce(new Error("disk full"));
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false } : undefined);
  await render(); await flushPromises();
  expect(settings.migrationNoticePending).toBe(true);
  expect(modals()[0].textContent).toContain(i18n.global.t("migrationNotice.saveError"));
  // 重試必須重新檢查系統授權，不能沿用存檔失敗前的 true。
  h.invoke.mockResolvedValue(false);
  Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("records.retry"))!.click();
  await flushPromises(); expect(settings.migrationNoticePending).toBe(true);
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false } : undefined);
  await vi.advanceTimersByTimeAsync(2000); await flushPromises();
  expect(settings.migrationNoticePending).toBe(false);
});

it("Windows 即使設定中有遷移旗標也不啟動 macOS 提示", async () => {
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Windows");
  h.data.set("migrationNoticePending", true);
  const settings = useSettingsStore(); await settings.loadSettings();
  expect(settings.migrationNoticePending).toBe(false);
  expect(h.data.get("migrationNoticePending")).toBe(true);
});

it("遷移授權檢查為真時沿用重新初始化流程，失敗顯示既有錯誤且不清旗標", async () => {
  const settings = useSettingsStore(); settings.onboardingState = "done"; settings.migrationNoticePending = true;
  let reject!: (error: Error) => void;
  h.invoke.mockImplementation((command: string) => {
    if (command === "get_permission_status") return Promise.resolve({ accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false });
    if (command === "ensure_input_monitors") return new Promise<void>((_resolve, fail) => { reject = fail; });
    return Promise.resolve();
  });
  await render();
  expect(modals()[0].textContent).toContain(i18n.global.t("accessibility.reinitializing"));
  const open = Array.from(document.querySelectorAll("button")).find((b) => b.textContent?.trim() === i18n.global.t("accessibility.openSettings"))!;
  expect(open.disabled).toBe(true); expect(settings.migrationNoticePending).toBe(true);
  reject(new Error("fixture reinitialization failure")); await flushPromises();
  expect(modals()[0].textContent).toContain(i18n.global.t("accessibility.reinitializeError"));
  expect(settings.migrationNoticePending).toBe(true); expect(h.save).not.toHaveBeenCalled();
});

it("設定尚在載入時即使遷移旗標已讀到，也等啟動快照與引導判定後才檢查授權", async () => {
  const settings = useSettingsStore(); settings.migrationNoticePending = true;
  h.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false } : undefined);
  await render();
  expect(settings.onboardingState).toBe("pending");
  expect(modals()).toHaveLength(0); expect(settings.migrationNoticePending).toBe(true);
  expect(h.invoke).not.toHaveBeenCalledWith("get_permission_status");
  settings.onboardingState = "done"; await flushPromises();
  expect(settings.migrationNoticePending).toBe(false);
});

it("隱藏啟動仍查 AX，顯示主視窗時重新判斷並顯示引導", async () => {
  h.visible = false; h.invoke.mockResolvedValue(false);
  useSettingsStore().onboardingState = "done";
  const { wrapper } = await render();
  expect(h.invoke).toHaveBeenCalledWith("get_permission_status");
  wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$emit("close");
  await flushPromises();
  h.visible = true; window.dispatchEvent(new Event("focus")); await flushPromises();
  expect(wrapper.findComponent({ name: "AccessibilityGuide" }).exists()).toBe(true);
  expect(h.invoke.mock.calls.filter(([command]) => command === "get_permission_status").length).toBeGreaterThanOrEqual(2);
});

it("視窗可見性變更也重新判斷輔助使用引導", async () => {
  h.visible = false; h.invoke.mockResolvedValue(false); useSettingsStore().onboardingState = "done";
  const { wrapper } = await render();
  wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$emit("close"); await flushPromises();
  h.visible = true; document.dispatchEvent(new Event("visibilitychange")); await flushPromises();
  expect(wrapper.findComponent({ name: "AccessibilityGuide" }).exists()).toBe(true);
});

it("卸載會解除新增的可見性訂閱", async () => {
  const removeFocus = vi.spyOn(window, "removeEventListener");
  const removeVisibility = vi.spyOn(document, "removeEventListener");
  const { wrapper } = await render(); wrapper.unmount();
  expect(removeFocus).toHaveBeenCalledWith("focus", expect.any(Function));
  expect(removeVisibility).toHaveBeenCalledWith("visibilitychange", expect.any(Function));
});


it.each(["focus", "visibilitychange"].flatMap((event) => ["upgrade", "manual-update", "auto-install"].map((modal) => [modal, event])))("%s 更新對話框在 %s 查詢期間與完成後均不卸載", async (modal, event) => {
  h.invoke.mockResolvedValue(true);
  const settings = useSettingsStore(); settings.onboardingState = "done";
  const { wrapper } = await render();
  if (modal === "upgrade") settings.showPromptUpgradeNotice = true;
  else if (modal === "manual-update") {
    Array.from(wrapper.element.querySelectorAll("button")).find((button) => button.textContent?.trim() === i18n.global.t("mainApp.update.checkUpdate"))!.click();
  } else await vi.advanceTimersByTimeAsync(5000);
  await flushPromises();
  const dialog = modals()[0];
  expect(dialog).toBeDefined();
  let finish!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((resolve) => { finish = resolve; }) : Promise.resolve());
  (event === "focus" ? window : document).dispatchEvent(new Event(event));
  await flushPromises();
  expect(dialog.isConnected).toBe(true);
  expect(modals()).toEqual([dialog]);
  finish(true); await flushPromises();
  expect(modals()).toEqual([dialog]);
});

it.each(["reinitializing", "reinitializeError"])("輔助使用引導在焦點查詢期間保留 %s 與元件實例", async (state) => {
  useSettingsStore().onboardingState = "done";
  const { wrapper } = await render();
  const { usePermissionStatusStore } = await import("../../src/stores/usePermissionStatusStore");
  const store = usePermissionStatusStore();
  let reject!: (error: Error) => void;
  h.invoke.mockImplementation((command: string) => command === "ensure_input_monitors"
    ? new Promise<void>((_resolve, fail) => { reject = fail; }) : Promise.resolve(false));
  const recovering = store.ensure(); await flushPromises();
  if (state === "reinitializeError") {
    reject(new Error("fixture recovery failure")); await recovering; await flushPromises();
  }
  const guide = wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$.uid;
  const dialog = modals()[0];
  const message = i18n.global.t(`accessibility.${state}`);
  expect(dialog.textContent).toContain(message);
  let finish!: (value: boolean) => void;
  h.invoke.mockImplementation((command: string) => command === "get_permission_status"
    ? new Promise<boolean>((resolve) => { finish = resolve; }) : Promise.resolve());
  window.dispatchEvent(new Event("focus")); await flushPromises();
  expect(dialog.isConnected).toBe(true);
  expect(wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$.uid).toBe(guide);
  expect(dialog.textContent).toContain(message);
  finish(false); await flushPromises();
  expect(wrapper.getComponent({ name: "AccessibilityGuide" }).vm.$.uid).toBe(guide);
  expect(dialog.textContent).toContain(message);
  if (state === "reinitializing") {
    reject(new Error("fixture recovery failure")); await recovering; await flushPromises();
    expect(dialog.textContent).toContain(i18n.global.t("accessibility.reinitializeError"));
  }
});

it.each([["Macintosh", "iPhone 自動同步"], ["Windows", "用手機掃碼"]])("%s 常態側欄第三項顯示同步副標，頁標題不變，進設定後隱藏", async (ua, subtitle) => {
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue(ua);
  const { wrapper, router } = await render();
  const link = wrapper.findAll('a')[2];
  expect(link.attributes("href")).toBe("/sync");
  expect(link.element.parentElement?.getAttribute("size")).toBe("lg");
  expect(link.get("small").text()).toBe(subtitle);
  expect(link.text()).toBe("同步到手機" + subtitle);
  expect(wrapper.findAll("a small")).toHaveLength(1);
  expect(link.find(".lucide-smartphone").exists()).toBe(true);
  const appRouter = (await import("../../src/router")).default;
  const sync = appRouter.resolve("/sync").matched[0];
  expect(sync.components?.default).toBe((await import("../../src/views/SyncView.vue")).default);
  await router.push("/sync");
  expect(wrapper.getComponent({ name: "SiteHeader" }).props("title")).toBe("同步到手機");
  await router.push("/settings/general");
  expect(wrapper.find('a[href="/sync"]').exists()).toBe(false);
});
