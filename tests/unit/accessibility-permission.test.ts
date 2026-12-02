import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { defineComponent, h, reactive, ref } from "vue";
import { createI18n } from "vue-i18n";
import zhTW from "../../src/i18n/locales/zh-TW.json";
import type { PermissionStatus } from "../../src/stores/usePermissionStatusStore";
const settings = reactive({ isSmartDictionaryEnabled: true, hasApiKey: true, hasLlmApiKey: true, selectedLlmProviderId: "groq", keychainReadErrors: {} as Record<string, string> });
const mocks = vi.hoisted(() => ({ invoke: vi.fn(), visible: true }));
vi.mock("@tauri-apps/api/core", () => ({ invoke: mocks.invoke }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: () => ({ isVisible: async () => mocks.visible }) }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings }));
import { useAccessibilityPermission } from "../../src/composables/useAccessibilityPermission";
import { usePermissionStatusStore } from "../../src/stores/usePermissionStatusStore";
const granted: PermissionStatus = { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: true };
const wrappers: ReturnType<typeof mount>[] = [];
function observer(callback = vi.fn()) {
  let permission!: ReturnType<typeof useAccessibilityPermission>;
  const active = ref(true);
  const wrapper = mount(defineComponent({ setup() { permission = useAccessibilityPermission(active, callback); return () => h("div"); } }), {
    global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] },
  });
  wrappers.push(wrapper);
  return { permission, callback, active };
}
describe("共用權限狀態", () => {
  beforeEach(() => {
    setActivePinia(createPinia()); vi.useFakeTimers(); mocks.visible = true;
    mocks.invoke.mockReset().mockImplementation(async (command: string) => command === "get_permission_status" ? granted : undefined);
  });
  afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()); vi.useRealTimers(); });
  it("四個觀察者只有一筆在途查詢，同輪第二個觀察者恢復中仍未完成", async () => {
    let resolve!: () => void;
    mocks.invoke.mockImplementation((command: string) => command === "get_permission_status" ? Promise.resolve({ ...granted, monitorsReady: false }) : new Promise<void>(r => { resolve = r; }));
    const list = [observer(), observer(), observer(), observer()];
    await flushPromises();
    expect(mocks.invoke.mock.calls.map(c => c[0])).toEqual(["get_permission_status", "ensure_input_monitors"]);
    for (const o of list) { expect(o.permission.hasPermission.value).toBe(false); expect(o.callback).not.toHaveBeenCalled(); }
    resolve(); await flushPromises();
    for (const o of list) { expect(o.permission.hasPermission.value).toBe(true); expect(o.callback).toHaveBeenCalledOnce(); }
  });
  it.each(["熱鍵失敗", "改字失敗"])("Rust 聚合 %s 都會補建，成功前不稱正常", async () => {
    mocks.invoke.mockImplementation(async (command: string) => {
      if (command === "get_permission_status") return { ...granted, monitorsReady: false };
      throw new Error("tap failed");
    });
    const o = observer(); await flushPromises();
    expect(o.permission.hasPermission.value).toBe(false);
    expect(o.permission.reinitializeError.value).toBe(zhTW.accessibility.reinitializeError);
    await vi.advanceTimersByTimeAsync(10000);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(1);
    await usePermissionStatusStore().ensure(true);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(2);
    expect(o.callback).not.toHaveBeenCalled();
  });
  it("自動恢復與手動重試同時等待同一個 ensure Promise", async () => {
    let resolve!: () => void;
    mocks.invoke.mockImplementation(() => new Promise<void>(r => { resolve = r; }));
    const store = usePermissionStatusStore();
    store.status = { ...granted, monitorsReady: false };
    const first = store.ensure(); const second = store.ensure(true);
    expect(first).toBeInstanceOf(Promise); // Pinia action 包裝會另建回傳 Promise；檢查同一在途 invoke 與等待語意。
    let completed = false; void second.then(() => { completed = true; });
    await flushPromises(); expect(completed).toBe(false);
    expect(mocks.invoke).toHaveBeenCalledExactlyOnceWith("ensure_input_monitors");
    resolve(); await second; expect(completed).toBe(true);
  });
  it("文件隱藏不查權限，開設定失敗不漏出 reject", async () => {
    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden");
    observer(); await flushPromises(); expect(mocks.invoke).not.toHaveBeenCalled();
    visibility.mockRestore();
    mocks.invoke.mockRejectedValueOnce(Error("open failed"));
    await expect(usePermissionStatusStore().openSettings("microphone")).resolves.toBeUndefined();
  });
  it("成功恢復後同權限下再次失去 tap，仍可自動補建", async () => {
    mocks.invoke.mockImplementation(async (command: string) => command === "get_permission_status" ? { ...granted, monitorsReady: false } : undefined);
    observer(); await flushPromises();
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(2000);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(2);
  });
  it("首次 IPC reject 後輪詢成功，觀察者仍會完成", async () => {
    mocks.invoke.mockRejectedValueOnce(Error("first lookup failed"));
    const o = observer(); await flushPromises(); expect(o.callback).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(2000);
    expect(o.permission.hasPermission.value).toBe(true); expect(o.callback).toHaveBeenCalledOnce();
  });
  it("已有 granted 快照，重新啟用仍等本輪查詢，不能提早完成", async () => {
    const store = usePermissionStatusStore(); store.status = granted; store.checked = true; store.revision = 1;
    let resolve!: (status: PermissionStatus) => void;
    mocks.invoke.mockReturnValueOnce(new Promise<PermissionStatus>(r => { resolve = r; }));
    const o = observer(); await flushPromises(); expect(o.callback).not.toHaveBeenCalled(); expect(o.permission.hasPermission.value).toBe(false);
    resolve(granted); await flushPromises(); expect(o.callback).toHaveBeenCalledOnce();
  });
  it("授權撤銷持續更新，重新授權可再恢復；麥克風變更不重試", async () => {
    let status = { ...granted, monitorsReady: false };
    mocks.invoke.mockImplementation(async (command: string) => { if (command === "get_permission_status") return status; throw Error("failed"); });
    const o = observer(); await flushPromises();
    status = { ...status, microphone: "denied" }; await vi.advanceTimersByTimeAsync(2000);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(1);
    status = { ...status, accessibility: "denied" }; await vi.advanceTimersByTimeAsync(2000);
    expect(usePermissionStatusStore().status?.accessibility).toBe("denied"); expect(o.permission.hasPermission.value).toBe(false);
    status = { ...status, accessibility: "granted" }; await vi.advanceTimersByTimeAsync(2000);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(2);
  });
  it("原生視窗隱藏不查詢，回前景立即查詢，卸載後停輪詢", async () => {
    mocks.visible = false;
    const o = observer(); await flushPromises(); await vi.advanceTimersByTimeAsync(6000);
    expect(mocks.invoke).not.toHaveBeenCalled();
    mocks.visible = true; window.dispatchEvent(new Event("focus")); await flushPromises();
    expect(mocks.invoke).toHaveBeenCalledOnce();
    expect(o.permission.hasPermission.value).toBe(true); expect(o.callback).toHaveBeenCalledOnce();
    wrappers.splice(0).forEach(w => w.unmount()); await vi.advanceTimersByTimeAsync(6000);
    expect(mocks.invoke).toHaveBeenCalledOnce();
  });
  it("慢查詢跨十秒只有一筆；查詢失敗後仍可查", async () => {
    let reject!: (e: Error) => void;
    mocks.invoke.mockReturnValueOnce(new Promise((_r, fail) => { reject = fail; }));
    observer(); await flushPromises(); await vi.advanceTimersByTimeAsync(10000);
    expect(mocks.invoke).toHaveBeenCalledOnce();
    reject(Error("IPC")); await flushPromises(); await vi.advanceTimersByTimeAsync(2000);
    expect(mocks.invoke).toHaveBeenCalledTimes(2);
  });
});

it("隱藏且未就緒每十秒查詢並補建，全部就緒即停止", async () => {
  setActivePinia(createPinia()); vi.useFakeTimers(); mocks.visible = false;
  let status = { ...granted, accessibility: "denied", monitorsReady: false };
  mocks.invoke.mockReset().mockImplementation(async (command: string) => command === "get_permission_status" ? status : undefined);
  const store = usePermissionStatusStore(); const stop = store.subscribe();
  try {
    await vi.advanceTimersByTimeAsync(9999); expect(mocks.invoke).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1); expect(mocks.invoke).toHaveBeenCalledExactlyOnceWith("get_permission_status");
    status = { ...granted, monitorsReady: false };
    await vi.advanceTimersByTimeAsync(9999);
    expect(mocks.invoke).toHaveBeenCalledOnce();
    await vi.advanceTimersByTimeAsync(1);
    expect(mocks.invoke).toHaveBeenCalledWith("ensure_input_monitors");
    const count = mocks.invoke.mock.calls.length;
    await vi.advanceTimersByTimeAsync(30000); expect(mocks.invoke).toHaveBeenCalledTimes(count);
  } finally { stop(); vi.useRealTimers(); }
});

it.each(["monitors", "accessibility", "inputMonitoring", "microphone", "dictionary", "groq", "llm", "groqError", "llmError"])("隱藏時 %s 未就緒仍查詢，其餘全正常即停", async item => {
  setActivePinia(createPinia()); vi.useFakeTimers(); mocks.visible = false;
  Object.assign(settings, { isSmartDictionaryEnabled: true, hasApiKey: true, hasLlmApiKey: true, selectedLlmProviderId: "openai", keychainReadErrors: {} });
  const store = usePermissionStatusStore(); store.status = { ...granted };
  if (item === "monitors") store.status.monitorsReady = false;
  if (item === "accessibility" || item === "inputMonitoring" || item === "microphone") store.status[item] = "denied";
  if (item === "dictionary") settings.isSmartDictionaryEnabled = false;
  if (item === "groq") settings.hasApiKey = false;
  if (item === "llm") settings.hasLlmApiKey = false;
  if (item === "groqError") settings.keychainReadErrors.groq = "IPC";
  if (item === "llmError") settings.keychainReadErrors.openai = "IPC";
  mocks.invoke.mockReset().mockResolvedValue(granted);
  const stop = store.subscribe();
  try {
    await vi.advanceTimersByTimeAsync(10000);
    expect(mocks.invoke).toHaveBeenCalledExactlyOnceWith("get_permission_status");
    Object.assign(settings, { isSmartDictionaryEnabled: true, hasApiKey: true, hasLlmApiKey: true, keychainReadErrors: {} });
    await vi.advanceTimersByTimeAsync(10000);
    expect(mocks.invoke).toHaveBeenCalledOnce();
  } finally { stop(); vi.useRealTimers(); }
});

it("切到隱藏後仍等距上次可見查詢十秒", async () => {
  setActivePinia(createPinia()); vi.useFakeTimers(); mocks.visible = true;
  Object.assign(settings, { isSmartDictionaryEnabled: false, hasApiKey: true, hasLlmApiKey: true, keychainReadErrors: {} });
  mocks.invoke.mockReset().mockResolvedValue(granted);
  const stop = usePermissionStatusStore().subscribe();
  try {
    await vi.advanceTimersByTimeAsync(20000);
    const count = mocks.invoke.mock.calls.length;
    mocks.visible = false;
    await vi.advanceTimersByTimeAsync(9999); expect(mocks.invoke).toHaveBeenCalledTimes(count);
    await vi.advanceTimersByTimeAsync(1); expect(mocks.invoke).toHaveBeenCalledTimes(count + 1);
  } finally { stop(); vi.useRealTimers(); }
});
