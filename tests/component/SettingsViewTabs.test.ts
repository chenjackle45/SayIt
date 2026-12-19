import { createPinia, setActivePinia } from "pinia";
import { flushPromises, mount } from "@vue/test-utils";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { h, reactive, ref } from "vue";
import i18n from "../../src/i18n";
import { toast } from "vue-sonner";
import SettingsView from "../../src/views/SettingsView.vue";

// 主視窗設定模式分頁生命週期（C1）：麥克風預覽只在「麥克風」分頁、錄鍵離開「快捷鍵」分頁就停；Esc 離開設定

const iosSnapshotState = reactive<{ snapshotError: string | null; dictionaryError: string | null }>({ snapshotError: null, dictionaryError: null });
vi.mock("../../src/stores/useIosSnapshotStore", () => ({ useIosSnapshotStore: () => iosSnapshotState }));

const startPreview = vi.fn().mockResolvedValue(undefined);
const stopPreview = vi.fn().mockResolvedValue(undefined);
vi.mock("../../src/composables/useAudioPreview", () => ({
  useAudioPreview: () => ({
    previewLevel: ref(0),
    isPreviewActive: ref(false),
    startPreview,
    stopPreview,
  }),
}));

const saveCancelKey = vi.fn();
const startKeyRecording = vi.fn();
let timeoutKey: () => void;
let captureKey: (payload: unknown) => void;
const stopKeyRecording = vi.fn();
const isKeyRecording = ref(false);
vi.mock("../../src/composables/useHotkeyRecordingSession", () => ({
  useHotkeyRecordingSession: (options: { onCaptured: typeof captureKey; onTimeout: typeof timeoutKey }) => {
    captureKey = options.onCaptured;
    timeoutKey = options.onTimeout;
    return { isRecording: isKeyRecording, start: startKeyRecording, stop: stopKeyRecording };
  },
}));

let resolveDeviceList: (list: unknown[]) => void = () => {};
const invokeMock = vi.fn(async (cmd: string) => {
  if (cmd === "list_audio_input_devices") {
    return new Promise((resolve) => {
      resolveDeviceList = resolve;
    });
  }
  return null;
});
vi.mock("@tauri-apps/api/core", () => ({ invoke: (cmd: string) => invokeMock(cmd) }));
vi.mock("@tauri-apps/plugin-shell", () => ({ open: vi.fn() }));
vi.mock("../../src/lib/sentry", () => ({ captureError: vi.fn() }));
vi.mock("../../src/stores/useHistoryStore", () => ({ useHistoryStore: () => ({}) }));

// 只提供四個分頁會讀到的欄位；其餘欄位回傳 undefined，函式回傳 vi.fn
const loadAutoStartStatus = vi.fn().mockResolvedValue(undefined);
const settingsState = reactive<Record<string, unknown>>({
  selectedAudioInputDeviceName: "",
  hotkeyConfig: { triggerKey: "fn", triggerMode: "hold" },
  customTriggerKey: null,
  cancelKey: { keycode: 27, modifiers: [] },
  getTriggerKeyDisplayName: () => "Esc",
  saveCancelKey,
  getHotkeyRecordingTimeoutMessage: () => i18n.global.t("errors.hotkey.recordingTimeout"),
  promptMode: "minimal",
  isMuteOnRecordingEnabled: true,
  isSoundEffectsEnabled: true,
  isHideDockIconEnabled: false,
  isStartHiddenEnabled: false,
  isAutoStartEnabled: false,
  isCopyTranscriptionToClipboardEnabled: false,
  themeMode: "system",
  selectedLocale: "zh-TW",
  hasApiKey: true,
  usesICloudKeychain: false,
  keychainReadErrors: {},
  getAiPrompt: () => "",
  getApiKey: () => "",
  loadAutoStartStatus,
});
vi.mock("../../src/stores/useSettingsStore", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../../src/stores/useSettingsStore")>()),
  useSettingsStore: () =>
    new Proxy(settingsState, {
      get(target, key: string) {
        if (key in target) return target[key];
        return undefined;
      },
    }),
}));

function mountTab(tab: string) {
  return mount(SettingsView, {
    props: { tab },
    global: {
      plugins: [i18n],
      stubs: { AlertDialog: true, ConnectionTestButton: true, Select: true },
    },
  });
}

beforeEach(() => {
  setActivePinia(createPinia());
  iosSnapshotState.snapshotError = null;
  iosSnapshotState.dictionaryError = null;
  i18n.global.locale.value = "zh-TW";
  settingsState.usesICloudKeychain = false;
  settingsState.keychainReadErrors = {};
  settingsState.keychainConflictNoticePending = false;
  settingsState.getApiKey = () => "";
  startPreview.mockClear();
  stopPreview.mockClear();
  stopKeyRecording.mockClear();
  invokeMock.mockClear();
  isKeyRecording.value = false;
});

describe("SettingsView 分頁生命週期", () => {
  it("在麥克風分頁：裝置清單載完才開預覽；離開分頁就停預覽", async () => {
    const wrapper = mountTab("mic");
    await flushPromises();
    expect(startPreview).not.toHaveBeenCalled();

    resolveDeviceList([]);
    await flushPromises();
    expect(startPreview).toHaveBeenCalledTimes(1);

    await wrapper.setProps({ tab: "general" });
    expect(stopPreview).toHaveBeenCalledTimes(1);
    wrapper.unmount();
  });

  it("裝置清單還沒載完就切走 → 不會開預覽", async () => {
    const wrapper = mountTab("mic");
    await flushPromises();
    await wrapper.setProps({ tab: "about" });
    resolveDeviceList([]);
    await flushPromises();
    expect(startPreview).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("預覽清單載入中就離開設定（卸載）→ 不會開預覽", async () => {
    const wrapper = mountTab("mic");
    await flushPromises();
    wrapper.unmount();
    resolveDeviceList([]);
    await flushPromises();
    expect(startPreview).not.toHaveBeenCalled();
  });

  it("按重新整理後、清單回來前切走 → 不會重開預覽", async () => {
    const wrapper = mountTab("mic");
    await flushPromises();
    resolveDeviceList([]);
    await flushPromises();
    startPreview.mockClear();

    await wrapper.get("button[aria-label='重新整理']").trigger("click");
    await flushPromises();
    await wrapper.setProps({ tab: "general" });
    resolveDeviceList([]);
    await flushPromises();
    expect(startPreview).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("不在麥克風分頁 → 完全不碰麥克風", async () => {
    const wrapper = mountTab("general");
    await flushPromises();
    expect(invokeMock).not.toHaveBeenCalledWith("list_audio_input_devices");
    expect(startPreview).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("離開快捷鍵分頁就停止錄鍵", async () => {
    const wrapper = mountTab("hotkey");
    await flushPromises();
    stopKeyRecording.mockClear();
    await wrapper.setProps({ tab: "ai" });
    expect(stopKeyRecording).toHaveBeenCalledTimes(1);
    wrapper.unmount();
  });

  it("只顯示目前分頁的卡片", async () => {
    const wrapper = mountTab("about");
    await flushPromises();
    expect(wrapper.text()).toContain("關於 SayIt");
    expect(wrapper.text()).not.toContain("快捷鍵設定");
    wrapper.unmount();
  });

  it("Esc 離開設定；錄鍵中、焦點在輸入框或下拉控制項時讓位；卸載後不再觸發", async () => {
    const onExit = vi.fn();
    const wrapper = mount(SettingsView, {
      props: { tab: "general", onExit },
      attachTo: document.body,
      global: { plugins: [i18n], stubs: { AlertDialog: true, ConnectionTestButton: true, Select: true } },
    });
    await flushPromises();
    const pressEscape = (target: EventTarget = window) =>
      target.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));

    pressEscape();
    expect(onExit).toHaveBeenCalledTimes(1);

    isKeyRecording.value = true;
    pressEscape();
    expect(onExit).toHaveBeenCalledTimes(1);
    isKeyRecording.value = false;

    const combobox = document.createElement("button");
    combobox.setAttribute("role", "combobox");
    document.body.appendChild(combobox);
    pressEscape(combobox);
    expect(onExit).toHaveBeenCalledTimes(1);
    combobox.remove();

    const input = document.createElement("input");
    document.body.appendChild(input);
    pressEscape(input);
    expect(onExit).toHaveBeenCalledTimes(1);
    input.remove();

    wrapper.unmount();
    pressEscape();
    expect(onExit).toHaveBeenCalledTimes(1);
  });
});

describe("SettingsView 下拉選單跟著介面語言換字", () => {
  it("切換介面語言後，佈景主題選單顯示的選項文字跟著換（不殘留舊語言）", async () => {
    const wrapper = mount(SettingsView, {
      props: { tab: "general" },
      attachTo: document.body,
      global: { plugins: [i18n], stubs: { AlertDialog: true, ConnectionTestButton: true } },
    });
    await flushPromises();
    expect(wrapper.get("#theme-select").text()).toContain("跟隨系統");

    i18n.global.locale.value = "en";
    await flushPromises();
    expect(wrapper.get("#theme-select").text()).toContain("System");
    expect(wrapper.get("#theme-select").text()).not.toContain("跟隨系統");
    wrapper.unmount();
  });
});


it("衝突提示只在金鑰頁顯示並消費一次，其他設定頁先不消費", async () => {
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = true;
  settingsState.refreshAllApiKeys = vi.fn().mockResolvedValue(undefined);
  const consume = vi.fn(async () => { settingsState.keychainConflictNoticePending = false; });
  settingsState.consumeKeychainConflictNotice = consume;
  const wrapper = mountTab("general");
  await flushPromises();
  expect(consume).not.toHaveBeenCalled();
  await wrapper.setProps({ tab: "ai" });
  await flushPromises();
  expect(wrapper.text()).toContain("本機舊金鑰與 iCloud 不同，已改用 iCloud 的");
  expect(wrapper.text()).toContain("Windows 版不同步");
  expect(consume).toHaveBeenCalledTimes(1);
  wrapper.unmount();
  const next = mountTab("ai");
  await flushPromises();
  expect(next.text()).not.toContain("本機舊金鑰與 iCloud 不同，已改用 iCloud 的");
  next.unmount();
  settingsState.usesICloudKeychain = false;
});

it.each(["ai", "general"])("%s 開啟金鑰頁：先等雲端刷新，再顯示與儲存最新值", async (initialTab) => {
  let cachedKey = "old-cache";
  let releaseRefresh!: () => void;
  let shouldWait = initialTab === "ai";
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = false;
  settingsState.getApiKey = () => cachedKey;
  const saveKey = vi.fn().mockResolvedValue(undefined);
  settingsState.saveApiKey = saveKey;
  settingsState.refreshAllApiKeys = vi.fn(async () => {
    if (!shouldWait) return;
    await new Promise<void>((resolve) => { releaseRefresh = resolve; });
    cachedKey = "new-cloud";
  });
  const wrapper = mountTab(initialTab);
  await flushPromises();
  if (initialTab === "general") {
    shouldWait = true;
    await wrapper.setProps({ tab: "ai" });
    await flushPromises();
  }
  const input = wrapper.get<HTMLInputElement>("#groq-api-key");
  const saveButton = wrapper.findAll("button").find((button) => button.text() === i18n.global.t("common.save"))!;
  expect(input.attributes("disabled")).toBeDefined();
  if (initialTab === "ai") expect(input.element.value).toBe("");
  expect(saveButton.attributes("disabled")).toBeDefined();
  const deleteButton = wrapper.findAll("button").find((button) => button.text() === i18n.global.t("settings.apiKey.delete"))!;
  expect(deleteButton.attributes("disabled")).toBeDefined();
  expect(saveKey).not.toHaveBeenCalled();
  releaseRefresh();
  await flushPromises();
  expect(input.element.value).toBe("new-cloud");
  await saveButton.trigger("click");
  await flushPromises();
  expect(saveKey).toHaveBeenCalledExactlyOnceWith("new-cloud");
  wrapper.unmount();
  settingsState.usesICloudKeychain = false;
});

it("掛載與切頁刷新合併成一次；遠端刪除後清空舊輸入", async () => {
  let cachedKey = "old-cache";
  let releaseRefresh!: () => void;
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = false;
  settingsState.getApiKey = () => cachedKey;
  const refresh = vi.fn(async () => {
    await new Promise<void>((resolve) => { releaseRefresh = resolve; });
    cachedKey = "";
  });
  settingsState.refreshAllApiKeys = refresh;
  const wrapper = mountTab("general");
  await flushPromises();
  await wrapper.setProps({ tab: "ai" });
  await flushPromises();
  expect(refresh).toHaveBeenCalledTimes(1);
  const saveButton = wrapper.findAll("button").find((button) => button.text() === i18n.global.t("common.save"))!;
  expect(saveButton.attributes("disabled")).toBeDefined();
  releaseRefresh();
  await flushPromises();
  expect(wrapper.get<HTMLInputElement>("#groq-api-key").element.value).toBe("");
  expect(saveButton.attributes("disabled")).toBeUndefined();
  wrapper.unmount();
  settingsState.usesICloudKeychain = false;
});


it("Windows 金鑰仍從原快取預填，編輯與儲存維持可用", async () => {
  settingsState.usesICloudKeychain = false;
  settingsState.getApiKey = () => "windows-json-key";
  const save = vi.fn().mockResolvedValue(undefined);
  settingsState.saveApiKey = save;
  const wrapper = mountTab("ai");
  await flushPromises();
  const input = wrapper.get<HTMLInputElement>("#groq-api-key");
  expect(input.element.value).toBe("windows-json-key");
  expect(input.attributes("disabled")).toBeUndefined();
  const saveButton = wrapper.findAll("button").find((button) => button.text() === i18n.global.t("common.save"))!;
  expect(saveButton.attributes("disabled")).toBeUndefined();
  await input.setValue("windows-new-key");
  await saveButton.trigger("click");
  await flushPromises();
  expect(save).toHaveBeenCalledExactlyOnceWith("windows-new-key");
  wrapper.unmount();
});


it.each(["已卸載", "父層排隊卸載"])("%s：刷新回覆不能消費尚未看見的衝突提示", async (mode) => {
  let release!: () => void;
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = true;
  settingsState.refreshAllApiKeys = () => new Promise<void>((resolve) => { release = resolve; });
  const consume = vi.fn(async () => { settingsState.keychainConflictNoticePending = false; });
  settingsState.consumeKeychainConflictNotice = consume;
  const show = ref(true);
  const Parent = () => show.value ? h(SettingsView, { tab: "ai" }) : null;
  const wrapper = mount(Parent, { global: { plugins: [i18n], stubs: { AlertDialog: true, ConnectionTestButton: true, Select: true } } });
  await flushPromises();
  if (mode === "已卸載") {
    wrapper.unmount();
    release();
  } else {
    release();
    show.value = false;
  }
  await flushPromises();
  expect(consume).not.toHaveBeenCalled();
  expect(settingsState.keychainConflictNoticePending).toBe(true);
  if (mode !== "已卸載") wrapper.unmount();
  settingsState.refreshAllApiKeys = vi.fn().mockResolvedValue(undefined);
  const next = mountTab("ai");
  await flushPromises();
  expect(next.text()).toContain("本機舊金鑰與 iCloud 不同，已改用 iCloud 的");
  expect(consume).toHaveBeenCalledTimes(1);
  next.unmount();
});


it("衝突提示寫入已消費前，必須已出現在 DOM", async () => {
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = true;
  settingsState.refreshAllApiKeys = vi.fn().mockResolvedValue(undefined);
  let textAtConsumption = "";
  settingsState.consumeKeychainConflictNotice = vi.fn(async () => {
    textAtConsumption = wrapper.text();
    settingsState.keychainConflictNoticePending = false;
  });
  const wrapper = mountTab("ai");
  await flushPromises();
  expect(settingsState.consumeKeychainConflictNotice).toHaveBeenCalledTimes(1);
  expect(textAtConsumption).toContain("本機舊金鑰與 iCloud 不同，已改用 iCloud 的");
  wrapper.unmount();
});


it("父層切離 AI 已排隊時不消費提示，回 AI 才顯示一次", async () => {
  let release!: () => void;
  settingsState.usesICloudKeychain = true;
  settingsState.keychainConflictNoticePending = true;
  settingsState.refreshAllApiKeys = () => new Promise<void>((resolve) => { release = resolve; });
  const consume = vi.fn(async () => { settingsState.keychainConflictNoticePending = false; });
  settingsState.consumeKeychainConflictNotice = consume;
  const tab = ref("ai");
  const Parent = () => h(SettingsView, { tab: tab.value as "ai" | "general" });
  const wrapper = mount(Parent, { global: { plugins: [i18n], stubs: { AlertDialog: true, ConnectionTestButton: true, Select: true } } });
  await flushPromises();
  release();
  tab.value = "general";
  await flushPromises();
  expect(consume).not.toHaveBeenCalled();
  expect(settingsState.keychainConflictNoticePending).toBe(true);
  settingsState.refreshAllApiKeys = vi.fn().mockResolvedValue(undefined);
  tab.value = "ai";
  await flushPromises();
  expect(wrapper.text()).toContain("本機舊金鑰與 iCloud 不同，已改用 iCloud 的");
  expect(consume).toHaveBeenCalledTimes(1);
  wrapper.unmount();
});

it("Mac設定頁的快照容量與兩項發布錯誤皆有五語系提示；Windows不顯示", async () => {
  const userAgent = vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Mac");
  try {
    for (const locale of ["zh-TW", "zh-CN", "en", "ja", "ko"] as const) {
      i18n.global.locale.value = locale;
      iosSnapshotState.snapshotError = "IOS_SNAPSHOT_TOO_LARGE";
      iosSnapshotState.dictionaryError = "fixture-dictionary";
      const wrapper = mountTab("general");
      await flushPromises();
      const alert = wrapper.get('[role="alert"]');
      expect(alert.text()).toContain(i18n.global.t("settings.iosSync.promptTooLong"));
      expect(alert.text()).toContain(i18n.global.t("settings.iosSync.dictionaryFailed"));
      expect(alert.text()).not.toContain("settings.iosSync.");
      iosSnapshotState.snapshotError = "fixture-write";
      await flushPromises();
      expect(alert.text()).toContain(i18n.global.t("settings.iosSync.snapshotFailed"));
      wrapper.unmount();
    }
    userAgent.mockReturnValue("Windows");
    const wrapper = mountTab("general");
    expect(wrapper.find('[role="alert"]').exists()).toBe(false);
    wrapper.unmount();
  } finally { userAgent.mockRestore(); }
});

it("參考螢幕文字的開關只在 Mac 顯示（v0.22）", async () => {
  const userAgent = vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Mac");
  try {
    i18n.global.locale.value = "zh-TW";
    settingsState.isScreenContextEnabled = false;
    const wrapper = mountTab("ai");
    await flushPromises();
    expect(wrapper.find("#screen-context-toggle").exists()).toBe(true);
    expect(wrapper.text()).toContain(i18n.global.t("settings.screenContext.title"));
    wrapper.unmount();

    userAgent.mockReturnValue("Windows");
    const windowsWrapper = mountTab("ai");
    await flushPromises();
    expect(windowsWrapper.find("#screen-context-toggle").exists()).toBe(false);
    expect(windowsWrapper.text()).not.toContain(i18n.global.t("settings.screenContext.title"));
    windowsWrapper.unmount();
  } finally { userAgent.mockRestore(); }
});

it("自動啟動待核准時顯示系統路徑，關閉失敗顯示原因，兩者皆不報成功", async () => {
  const success = vi.spyOn(toast, "success");
  settingsState.toggleAutoStart = vi.fn().mockImplementationOnce(async () => {
    settingsState.autoStartHint = "requiresApproval";
  }).mockRejectedValueOnce("Permission denied");
  const wrapper = mountTab("general");
  await flushPromises();
  const toggle = wrapper.get("#auto-start");
  const hint = "請到系統設定 › 一般 › 登入項目核准 SayIt";
  expect(wrapper.text()).not.toContain(hint);
  await toggle.trigger("click");
  await flushPromises();
  expect(wrapper.text()).toContain(hint);
  settingsState.autoStartHint = "";
  settingsState.isAutoStartEnabled = true;
  await toggle.trigger("click");
  await flushPromises();
  expect(wrapper.text()).toContain("Permission denied");
  expect(success).not.toHaveBeenCalled();
  wrapper.unmount();
  success.mockRestore();
  settingsState.isAutoStartEnabled = false;
});

it("只在待核准時於視窗回焦重查，核准後移除提示並開啟開關", async () => {
  settingsState.autoStartHint = "requiresApproval";
  const wrapper = mountTab("general");
  await flushPromises();
  const hint = "請到系統設定 › 一般 › 登入項目核准 SayIt";
  const toggle = wrapper.get("#auto-start");
  expect(wrapper.text()).toContain(hint);
  expect(toggle.attributes("aria-checked")).toBe("false");

  loadAutoStartStatus.mockClear().mockImplementationOnce(async () => {
    settingsState.autoStartHint = "";
    settingsState.isAutoStartEnabled = true;
  });
  window.dispatchEvent(new Event("focus"));
  await flushPromises();
  expect(loadAutoStartStatus).toHaveBeenCalledWith();
  expect(wrapper.text()).not.toContain(hint);
  expect(toggle.attributes("aria-checked")).toBe("true");

  window.dispatchEvent(new Event("focus"));
  settingsState.autoStartHint = "notFound";
  window.dispatchEvent(new Event("focus"));
  wrapper.unmount();
  settingsState.autoStartHint = "requiresApproval";
  window.dispatchEvent(new Event("focus"));
  expect(loadAutoStartStatus).toHaveBeenCalledOnce();
  settingsState.autoStartHint = "";
  settingsState.isAutoStartEnabled = false;
});

it("快捷鍵頁可獨立錄製取消鍵，顯示建議和拒絕原因", async () => {
  const wrapper = mountTab("hotkey");
  expect(wrapper.text()).toContain("取消錄音鍵");
  expect(wrapper.text()).toContain("Esc");
  expect(wrapper.text()).toContain("Claude Code");
  await wrapper.findAll("button").find(b => b.text() === i18n.global.t("settings.hotkey.custom"))!.trigger("click");
  const trigger = wrapper.findAll("button").find(b => b.text() === i18n.global.t("settings.hotkey.record"))!;
  await trigger.trigger("click");
  expect(startKeyRecording).toHaveBeenCalledWith(false);
  isKeyRecording.value = true;
  await flushPromises();
  expect(wrapper.get("#cancel-key").attributes("disabled")).toBeDefined();
  expect(trigger.text()).toBe(i18n.global.t("settings.hotkey.pressKey"));
  isKeyRecording.value = false;
  await flushPromises();
  await wrapper.get("#cancel-key").trigger("click");
  expect(startKeyRecording).toHaveBeenCalledWith(true);
  isKeyRecording.value = true;
  await flushPromises();
  expect(trigger.attributes("disabled")).toBeDefined();
  expect(trigger.text()).toBe(i18n.global.t("settings.hotkey.record"));
  expect(trigger.classes()).not.toContain("animate-pulse");
  expect(trigger.classes()).not.toContain("bg-destructive");
  expect(wrapper.get("#cancel-key").classes()).toContain("bg-destructive");
  expect(wrapper.text()).not.toContain(i18n.global.t("settings.hotkey.releaseAllHint"));
  expect(wrapper.get("#cancel-key").text()).toBe(i18n.global.t("settings.hotkey.pressKey"));
  await wrapper.get("#cancel-key").trigger("click");
  expect(stopKeyRecording).toHaveBeenCalled();
  isKeyRecording.value = false;
  await wrapper.get("#cancel-key").trigger("click");
  saveCancelKey.mockRejectedValueOnce(new Error("主鍵衝突"));
  const payload = { keycode: 124, modifiers: [], chordKeycodes: [] };
  captureKey(payload);
  await flushPromises();
  expect(settingsState.saveCancelKey).toHaveBeenCalledWith(payload);
  expect(wrapper.text()).toContain("主鍵衝突");
  wrapper.unmount();
});

it("取消鍵逾時五語系只建議換鍵，觸發鍵仍可選簡易模式", async () => {
  for (const [locale, message] of [
    ["zh-TW", "未偵測到按鍵。請嘗試其他按鍵。"],
    ["zh-CN", "未检测到按键。请尝试其他按键。"],
    ["en", "No key detected. Try another key."],
    ["ja", "キーが検出されませんでした。別のキーを試してください。"],
    ["ko", "키가 감지되지 않았습니다. 다른 키를 사용해 보세요."],
  ] as const) {
    i18n.global.locale.value = locale;
    const wrapper = mountTab("hotkey");
    await wrapper.get("#cancel-key").trigger("click");
    timeoutKey();
    await flushPromises();
    expect(wrapper.text()).toContain(message);
    expect(wrapper.text()).not.toContain(i18n.global.t("errors.hotkey.recordingTimeout"));
    await wrapper.findAll("button").find(b => b.text() === i18n.global.t("settings.hotkey.custom"))!.trigger("click");
    await wrapper.findAll("button").find(b => b.text() === i18n.global.t("settings.hotkey.record"))!.trigger("click");
    timeoutKey();
    await flushPromises();
    expect(wrapper.text()).toContain(i18n.global.t("errors.hotkey.recordingTimeout"));
    wrapper.unmount();
  }
});
