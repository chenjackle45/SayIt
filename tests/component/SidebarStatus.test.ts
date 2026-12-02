import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { reactive } from "vue";
import i18n from "../../src/i18n";
import SidebarStatus from "../../src/components/SidebarStatus.vue";
const mocks = vi.hoisted(() => ({ push: vi.fn(), invoke: vi.fn() }));
vi.mock("vue-router", () => ({ useRouter: () => ({ push: mocks.push }) }));
vi.mock("@tauri-apps/api/core", () => ({ invoke: mocks.invoke }));
vi.mock("@tauri-apps/api/window", () => ({ getCurrentWindow: () => ({ isVisible: async () => true }) }));
const settings = reactive({ isSmartDictionaryEnabled: true, hasLlmApiKey: true, hasApiKey: true, selectedLlmProviderId: "groq", keychainReadErrors: {}, hotkeyConfig: { triggerKey: "fn" }, triggerMode: "hold", promptMode: "minimal", llmProviderDisplayName: "Groq", getTriggerKeyDisplayName: () => "Fn" });
vi.mock("../../src/stores/useSettingsStore", () => ({ useSettingsStore: () => settings }));
let wrapper: ReturnType<typeof mount>;
beforeEach(() => { setActivePinia(createPinia()); mocks.invoke.mockReset().mockResolvedValue({ accessibility: "granted", inputMonitoring: "granted", microphone: "granted", monitorsReady: true }); Object.assign(settings, { isSmartDictionaryEnabled: true, hasLlmApiKey: true, hasApiKey: true, triggerMode: "hold", promptMode: "minimal" }); });
afterEach(() => wrapper?.unmount());
it("全部正常不顯示警示，仍顯示實際觸發鍵與模式", async () => { wrapper = mount(SidebarStatus, { global: { plugins: [i18n] } }); await flushPromises(); expect(wrapper.find("button").exists()).toBe(false); expect(wrapper.text()).toContain("Fn"); expect(wrapper.text()).toContain("按住說話"); });
it("學詞條件各計一項，側欄導向權限卡", async () => { settings.isSmartDictionaryEnabled = false; settings.hasLlmApiKey = false; wrapper = mount(SidebarStatus, { global: { plugins: [i18n] } }); await flushPromises(); expect(wrapper.text()).toContain("有 2 項需要處理"); const target = document.createElement("div"); target.id = "permission-health"; target.scrollIntoView = vi.fn(); document.body.append(target); await wrapper.get("button").trigger("click"); await flushPromises(); expect(target.scrollIntoView).toHaveBeenCalledWith({ block: "center" }); target.remove(); expect(mocks.push).toHaveBeenCalledWith("/settings/general#permission-health"); });

it("切換 toggle 與整理模式即時更新既有提示", async () => {
  wrapper = mount(SidebarStatus, { global: { plugins: [i18n] } });
  settings.triggerMode = "toggle"; settings.promptMode = "active";
  await wrapper.vm.$nextTick();
  expect(wrapper.text()).toContain("按一下開始說話"); expect(wrapper.text()).toContain("Groq · 積極");
});
