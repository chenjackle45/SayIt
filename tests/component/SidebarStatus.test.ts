import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi, beforeEach } from "vitest";
import { reactive } from "vue";
import i18n from "../../src/i18n";
let Button: typeof import("../../src/components/ui/button").Button;

const { mockInvoke } = vi.hoisted(() => ({ mockInvoke: vi.fn() }));

vi.mock("@tauri-apps/api/core", () => ({ invoke: mockInvoke }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));

const settingsState = reactive({
  hasApiKey: true,
  keychainReadErrors: {} as Record<string, string>,
  hotkeyConfig: { triggerKey: "fn", triggerMode: "hold" } as {
    triggerKey: string;
    triggerMode: string;
  } | null,
  triggerMode: "hold",
  promptMode: "minimal",
  llmProviderDisplayName: "OpenAI",
  getTriggerKeyDisplayName: (key: string) => (key === "fn" ? "Fn" : key),
});

vi.mock("../../src/stores/useSettingsStore", () => ({
  useSettingsStore: () => settingsState,
}));

let SidebarStatus: typeof import("../../src/components/SidebarStatus.vue").default;
let AccessibilityGuide: typeof import("../../src/components/AccessibilityGuide.vue").default;

const wrapperList: ReturnType<typeof mount>[] = [];

function mountStatus() {
  const wrapper = mount(SidebarStatus, { global: { plugins: [i18n] } });
  wrapperList.push(wrapper);
  return wrapper;
}

beforeEach(async () => {
  vi.resetModules();
  ({ Button } = await import("../../src/components/ui/button"));
  SidebarStatus = (await import("../../src/components/SidebarStatus.vue")).default;
  AccessibilityGuide = (await import("../../src/components/AccessibilityGuide.vue")).default;
  vi.useFakeTimers();
  vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Windows");
  mockInvoke.mockReset().mockImplementation((command: string) =>
    Promise.resolve(command === "check_accessibility_permission_command" ? false : undefined),
  );
});

afterEach(() => {
  wrapperList.splice(0).forEach((wrapper) => wrapper.unmount());
  vi.clearAllTimers();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe("SidebarStatus 側欄狀態", () => {
  beforeEach(() => {
    i18n.global.locale.value = "zh-TW";
    Object.assign(settingsState, {
      hasApiKey: true,
      keychainReadErrors: {},
      hotkeyConfig: { triggerKey: "fn", triggerMode: "hold" },
      triggerMode: "hold",
      promptMode: "minimal",
      llmProviderDisplayName: "OpenAI",
    });
  });

  it("有金鑰時顯示就緒，並讀實際觸發鍵（不寫死 Right ⌘）", () => {
    const text = mountStatus().text();
    expect(text).toContain("就緒");
    expect(text).toContain("按住說話");
    expect(text).toContain("Fn");
    expect(text).not.toContain("Right");
  });

  it("沒有 Groq 金鑰時提示尚未設定", () => {
    settingsState.hasApiKey = false;
    expect(mountStatus().text()).toContain("尚未設定 API 金鑰");
  });

  it("切換模式顯示「按一下開始說話」", () => {
    settingsState.triggerMode = "toggle";
    expect(mountStatus().text()).toContain("按一下開始說話");
  });

  it("顯示目前整理服務與整理模式，模式改了跟著變", async () => {
    const wrapper = mountStatus();
    expect(wrapper.text()).toContain("OpenAI · 精簡");
    settingsState.promptMode = "active";
    await wrapper.vm.$nextTick();
    expect(wrapper.text()).toContain("OpenAI · 積極");
  });
});

it("鑰匙圈讀取失敗顯示讀取錯誤，不稱未設定", () => {
  settingsState.hasApiKey = false;
  settingsState.keychainReadErrors = { groq: "-25308" };
  const text = mountStatus().text();
  expect(text).toContain("無法讀取鑰匙圈");
  expect(text).not.toContain("尚未設定 API 金鑰");
});

describe("SidebarStatus 輔助使用權限", () => {
  beforeEach(() => {
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Macintosh");
    i18n.global.locale.value = "zh-TW";
    settingsState.hasApiKey = true;
    settingsState.keychainReadErrors = {};
  });

  it.each([
    ["zh-TW", "缺輔助使用權限", "開啟系統設定"],
    ["zh-CN", "缺少辅助功能权限", "打开系统设置"],
    ["en", "Accessibility permission needed", "Open System Settings"],
    ["ja", "アクセシビリティ権限が必要", "システム設定を開く"],
    ["ko", "손쉬운 사용 권한 필요", "시스템 설정 열기"],
  ] as const)("%s：macOS 缺權限顯示警示與系統設定 Button，點擊呼叫原生命令", async (locale, warning, buttonLabel) => {
    i18n.global.locale.value = locale;
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).toContain(warning);
    expect(wrapper.find(".size-2").classes()).toContain("bg-warning");
    const button = wrapper.getComponent(Button);
    expect(button.text()).toBe(buttonLabel);
    expect(button.props("size")).toBe("sm");
    expect(button.props("variant")).toBe("outline");
    await button.trigger("click");
    expect(mockInvoke).toHaveBeenCalledWith("open_accessibility_settings");
  });

  it("兩秒輪詢授權後回到就緒，隱藏按鈕、停止輪詢且重啟一次", async () => {
    const wrapper = mountStatus();
    await flushPromises();
    await vi.advanceTimersByTimeAsync(1999);
    expect(mockInvoke).toHaveBeenCalledExactlyOnceWith("check_accessibility_permission_command");
    mockInvoke.mockResolvedValueOnce(true);
    await vi.advanceTimersByTimeAsync(1);
    expect(mockInvoke.mock.calls.filter(([command]) => command === "reinitialize_hotkey_listener")).toHaveLength(1);
    expect(wrapper.text()).toContain("就緒");
    expect(wrapper.find(".size-2").classes()).toContain("bg-success");
    expect(wrapper.findComponent(Button).exists()).toBe(false);
    await vi.advanceTimersByTimeAsync(6000);
    expect(mockInvoke).toHaveBeenCalledTimes(3);
  });

  it("初始已授權顯示就緒、不再輪詢且不重啟", async () => {
    mockInvoke.mockResolvedValueOnce(true);
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).toContain("就緒");
    expect(wrapper.findComponent(Button).exists()).toBe(false);
    expect(mockInvoke).toHaveBeenNthCalledWith(1, "check_accessibility_permission_command");
    expect(mockInvoke).not.toHaveBeenCalledWith("reinitialize_hotkey_listener");
    await vi.advanceTimersByTimeAsync(6000);
    expect(mockInvoke).toHaveBeenCalledTimes(1);
  });

  it.each([true, false])("首次查詢結果 %s 回來前不顯示權限警示或按鈕", async (granted) => {
    let resolveCheck!: (value: boolean) => void;
    mockInvoke.mockReturnValueOnce(new Promise<boolean>((resolve) => { resolveCheck = resolve; }));
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).not.toContain("缺輔助使用權限");
    expect(wrapper.findComponent(Button).exists()).toBe(false);
    resolveCheck(granted);
    await flushPromises();
    expect(wrapper.text().includes("缺輔助使用權限")).toBe(!granted);
    expect(wrapper.findComponent(Button).exists()).toBe(!granted);
    expect(mockInvoke).not.toHaveBeenCalledWith("reinitialize_hotkey_listener");
  });

  it("對話框先偵測授權重啟並關閉，側欄稍後偵測共只重啟一次", async () => {
    let granted = false;
    mockInvoke.mockImplementation((command: string) => Promise.resolve(
      command === "check_accessibility_permission_command" ? granted : undefined,
    ));
    const guide = mount(AccessibilityGuide, { props: { visible: true }, global: { plugins: [i18n] } });
    wrapperList.push(guide);
    await flushPromises();
    await vi.advanceTimersByTimeAsync(500);
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).toContain("缺輔助使用權限");
    granted = true;
    await vi.advanceTimersByTimeAsync(1500);
    expect(guide.emitted("close")).toHaveLength(1);
    guide.unmount();
    expect(wrapper.text()).toContain("缺輔助使用權限");
    await vi.advanceTimersByTimeAsync(500);
    expect(wrapper.text()).toContain("就緒");
    expect(mockInvoke.mock.calls.filter(([command]) => command === "reinitialize_hotkey_listener")).toHaveLength(1);
  });

  it("查詢失敗後首次成功已授權，未確認缺權限就不重啟", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {});
    mockInvoke.mockRejectedValueOnce(new Error("暫時查不到")).mockResolvedValueOnce(true);
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).not.toContain("缺輔助使用權限");
    await vi.advanceTimersByTimeAsync(2000);
    expect(wrapper.text()).toContain("就緒");
    expect(mockInvoke).not.toHaveBeenCalledWith("reinitialize_hotkey_listener");
  });

  it("Windows 掛載與計時後不呼叫權限命令，也不顯示權限警示", async () => {
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Windows");
    const wrapper = mountStatus();
    await flushPromises();
    await vi.advanceTimersByTimeAsync(6000);
    expect(mockInvoke).not.toHaveBeenCalled();
    expect(wrapper.text()).toContain("就緒");
    expect(wrapper.text()).not.toContain("缺輔助使用權限");
    expect(wrapper.find(".size-2").classes()).toContain("bg-success");
    expect(wrapper.findComponent(Button).exists()).toBe(false);
  });

  it("優先順序為鑰匙圈錯誤、缺權限、缺金鑰、就緒，金鑰存在仍顯示錯誤色", async () => {
    settingsState.keychainReadErrors = { groq: "-25308" };
    const wrapper = mountStatus();
    await flushPromises();
    expect(wrapper.text()).toContain("無法讀取鑰匙圈");
    expect(wrapper.text()).not.toContain("缺輔助使用權限");
    expect(wrapper.find(".size-2").classes()).toContain("bg-warning");

    settingsState.keychainReadErrors = {};
    settingsState.hasApiKey = false;
    await wrapper.vm.$nextTick();
    expect(wrapper.text()).toContain("缺輔助使用權限");
    expect(wrapper.text()).not.toContain("尚未設定 API 金鑰");
    expect(wrapper.find(".size-2").classes()).toContain("bg-warning");

    mockInvoke.mockResolvedValueOnce(true);
    await vi.advanceTimersByTimeAsync(2000);
    expect(wrapper.text()).toContain("尚未設定 API 金鑰");
    expect(wrapper.find(".size-2").classes()).toContain("bg-warning");
    expect(wrapper.findComponent(Button).exists()).toBe(false);

    settingsState.hasApiKey = true;
    await wrapper.vm.$nextTick();
    expect(wrapper.text()).toContain("就緒");
    expect(wrapper.find(".size-2").classes()).toContain("bg-success");

    settingsState.keychainReadErrors = { groq: "-25308" };
    await wrapper.vm.$nextTick();
    expect(wrapper.text()).toContain("無法讀取鑰匙圈");
    expect(wrapper.find(".size-2").classes()).toContain("bg-warning");
  });

  it("卸載缺權限的側欄後停止輪詢", async () => {
    const wrapper = mountStatus();
    await flushPromises();
    wrapper.unmount();
    await vi.advanceTimersByTimeAsync(6000);
    expect(mockInvoke).toHaveBeenCalledExactlyOnceWith("check_accessibility_permission_command");
  });
});
