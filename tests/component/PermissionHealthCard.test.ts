import { flushPromises, mount } from "@vue/test-utils";
import { beforeEach, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { createI18n } from "vue-i18n";
import { reactive } from "vue";
import PermissionHealthCard from "../../src/components/PermissionHealthCard.vue";
import { usePermissionStatusStore } from "../../src/stores/usePermissionStatusStore";
import type { PermissionState } from "../../src/stores/usePermissionStatusStore";
import zhTW from "../../src/i18n/locales/zh-TW.json";
import zhCN from "../../src/i18n/locales/zh-CN.json";
import en from "../../src/i18n/locales/en.json";
import ja from "../../src/i18n/locales/ja.json";
import ko from "../../src/i18n/locales/ko.json";
const mocks = vi.hoisted(() => ({ invoke: vi.fn(), push: vi.fn(), visible: false }));
vi.mock("@tauri-apps/api/core", () => ({ invoke: mocks.invoke }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: () => ({ isVisible: async () => mocks.visible }) }));
vi.mock("vue-router", () => ({ useRouter: () => ({ push: mocks.push }) }));
const settings = reactive({ isSmartDictionaryEnabled: true, hasLlmApiKey: true, hasApiKey: true, selectedLlmProviderId: "groq", keychainReadErrors: {} as Record<string, string> });
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings }));
beforeEach(() => { mocks.visible = false; setActivePinia(createPinia()); mocks.invoke.mockReset().mockResolvedValue(undefined); mocks.push.mockReset(); Object.assign(settings, { isSmartDictionaryEnabled: true, hasLlmApiKey: true, hasApiKey: true, keychainReadErrors: {} }); });
for (const [locale, messages] of Object.entries({ "zh-TW": zhTW, "zh-CN": zhCN, en, ja, ko })) {
  const render = () => mount(PermissionHealthCard, { global: { plugins: [createI18n({ legacy: false, locale, messages: { [locale]: messages } })] } });
  it.each(["notApplicable", "notDetermined", "unknown", "restricted", "denied"] as PermissionState[])(locale + "：%s 文案、計數、系統設定目的地", async state => {
    const store = usePermissionStatusStore();
    store.status = { accessibility: state, inputMonitoring: state, microphone: state, monitorsReady: true };
    const wrapper = render(); await flushPromises();
    expect(wrapper.text()).toContain(messages.permissionHealth.states[state]);
    const systemButtons = wrapper.findAll("button").filter(b => b.text() === messages.permissionHealth.actions.system);
    expect(systemButtons).toHaveLength(state === "restricted" || state === "notApplicable" ? 0 : 3);
    for (const [i, button] of systemButtons.entries()) { await button.trigger("click"); expect(mocks.invoke).toHaveBeenCalledWith("open_privacy_settings", { pane: ["accessibility", "inputMonitoring", "microphone"][i] }); }
    expect(wrapper.findAll(".text-warning")).toHaveLength(state === "denied" ? 3 : 0);
    wrapper.unmount();
  });
  it(locale + "：監聽失敗、學詞條件與 retry 目的地", async () => {
    usePermissionStatusStore().status = { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false };
    settings.isSmartDictionaryEnabled = false; settings.hasLlmApiKey = false;
    const wrapper = render();
    expect(wrapper.text()).toContain(messages.permissionHealth.impacts.monitors);
    expect(wrapper.findAll(".text-warning")).toHaveLength(3);
    await wrapper.findAll("button").find(b => b.text() === messages.permissionHealth.actions.retry)!.trigger("click"); await flushPromises();
    expect(mocks.invoke).toHaveBeenCalledWith("ensure_input_monitors");
    const target = document.createElement("div"); target.id = "smart-dictionary-toggle"; target.scrollIntoView = vi.fn(); document.body.append(target);
    const links = wrapper.findAll("button").filter(b => b.text() === messages.permissionHealth.actions.settings);
    await links[0].trigger("click"); await flushPromises(); expect(target.scrollIntoView).toHaveBeenCalledWith({ block: "center" }); target.remove(); expect(mocks.push).toHaveBeenCalledWith("/settings/ai#smart-dictionary-toggle");
    await links[1].trigger("click"); expect(mocks.push).toHaveBeenCalledWith("/settings/general#groq-api-key");
    await links[2].trigger("click"); expect(mocks.push).toHaveBeenCalledWith("/settings/ai");
    wrapper.unmount();
  });
  it(locale + "：Groq 缺金鑰與讀取失敗分開提示、計數與導向", async () => {
    settings.hasApiKey = false; const wrapper = render();
    expect(wrapper.text()).toContain(messages.permissionHealth.names.transcriptionKey);
    expect(wrapper.text()).toContain(messages.permissionHealth.impacts.transcriptionKey);
    expect(wrapper.findAll(".text-warning")).toHaveLength(1);
    const row = wrapper.findAll("tr").find(r => r.text().includes(messages.permissionHealth.names.transcriptionKey))!;
    expect(row.text()).toContain(messages.permissionHealth.states.denied);
    await row.get("button").trigger("click"); await flushPromises();
    expect(mocks.push).toHaveBeenCalledWith("/settings/general#groq-api-key");
    settings.keychainReadErrors = { groq: "-25308" }; await wrapper.vm.$nextTick();
    expect(row.text()).toContain(messages.errors.keychainReadFailed);
    expect(row.text()).toContain(messages.permissionHealth.states.error);
    expect(row.text()).not.toContain(messages.permissionHealth.impacts.transcriptionKey);
    wrapper.unmount();
  });
}
it("Windows denied 卡片使用與 HUD 相同的不確定措辭；restricted 無系統按鈕", async () => {
  const userAgent = vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Windows");
  const store = usePermissionStatusStore(); store.status = { accessibility: "notApplicable", inputMonitoring: "notApplicable", microphone: "denied", monitorsReady: true };
  const wrapper = mount(PermissionHealthCard, { global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] } });
  expect(wrapper.text()).toContain(zhTW.permissionHealth.windowsMicrophone);
  settings.keychainReadErrors = { groq: "-25308" };
  await wrapper.vm.$nextTick(); expect(wrapper.text()).toContain(zhTW.errors.keychainReadFailed);
  store.status = { ...store.status!, microphone: "restricted" }; await wrapper.vm.$nextTick();
  expect(wrapper.findAll("button").filter(b => b.text() === zhTW.permissionHealth.actions.system)).toHaveLength(0);
  wrapper.unmount(); userAgent.mockRestore();
});
it("隱藏期間 Rust 補建成功後，回前景清除舊恢復錯誤且不重複 ensure", async () => {
  vi.useFakeTimers(); mocks.visible = true;
  let status = { accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: false };
  mocks.invoke.mockImplementation(async (command: string) => { if (command === "get_permission_status") return status; if (command === "ensure_input_monitors") throw Error("first recovery failed"); });
  const wrapper = mount(PermissionHealthCard, { global: { plugins: [createI18n({ legacy: false, locale: "zh-TW", messages: { "zh-TW": zhTW } })] } });
  try {
    await flushPromises(); expect(wrapper.text()).toContain(zhTW.permissionHealth.restart);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(1);
    mocks.visible = false; await vi.advanceTimersByTimeAsync(4000);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "get_permission_status")).toHaveLength(1);
    status = { ...status, monitorsReady: true }; mocks.visible = true;
    window.dispatchEvent(new Event("focus")); await flushPromises();
    expect(usePermissionStatusStore().ready).toBe(true); expect(usePermissionStatusStore().recoveryFailed).toBe(false);
    expect(wrapper.text()).not.toContain(zhTW.permissionHealth.restart);
    expect(wrapper.findAll("button").some(b => b.text() === zhTW.permissionHealth.actions.retry)).toBe(false);
    expect(mocks.invoke.mock.calls.filter(c => c[0] === "ensure_input_monitors")).toHaveLength(1);
  } finally { wrapper.unmount(); vi.useRealTimers(); }
});
it("五語系不保留孤兒側欄 key，簡中智慧字典用詞一致", () => {
  for (const messages of [zhTW, zhCN, en, ja, ko]) for (const key of ["ready", "needsApiKey", "needsAccessibility"]) expect(messages.mainApp.status).not.toHaveProperty(key);
  expect(zhCN.permissionHealth.names.dictionary).toBe(zhCN.settings.smartDictionary.title);
});
