import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createPinia, setActivePinia } from "pinia";

// ── Mocks ────────────────────────────────────────────────────────────────────

const resetNotice = vi.fn();
vi.mock("vue-sonner", () => ({ toast: { warning: resetNotice } }));
const mockStoreData = new Map<string, unknown>();
const mockStoreGet = vi.fn(async (key: string) => mockStoreData.get(key));
const mockStoreSet = vi.fn(async (key: string, value: unknown) => {
  mockStoreData.set(key, value);
});
const mockStoreDelete = vi.fn(async (key: string) => {
  mockStoreData.delete(key);
});
const mockStoreSave = vi.fn().mockResolvedValue(undefined);

vi.mock("@tauri-apps/plugin-store", () => ({
  load: vi.fn(async () => ({
    get: mockStoreGet,
    set: mockStoreSet,
    delete: mockStoreDelete,
    save: mockStoreSave,
  })),
}));

const mockInvoke = vi.fn().mockResolvedValue(undefined);
vi.mock("@tauri-apps/api/core", () => ({
  invoke: mockInvoke,
}));

const mockEmit = vi.fn().mockResolvedValue(undefined);
vi.mock("@tauri-apps/api/event", () => ({
  emit: mockEmit,
}));

describe("useSettingsStore", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    resetNotice.mockClear();
    mockStoreData.clear();
    mockStoreGet.mockClear();
    mockStoreSet.mockClear();
    mockStoreDelete.mockClear();
    mockStoreSave.mockClear();
    mockInvoke.mockClear().mockResolvedValue(undefined);
    mockEmit.mockClear().mockResolvedValue(undefined);
    vi.resetModules();
  });

  // ==========================================================================
  // loadSettings
  // ==========================================================================

  describe("取消錄音鍵", () => {
    beforeEach(() => { mockStoreData.set("selectedLocale", "zh-TW"); });
    const esc = { keycode: 27, modifiers: [] };
    const f13 = { keycode: 124, modifiers: [] };
    const combo = { keycode: 124, modifiers: ["option"] } as const;

    it("預設 ESC，錄製組合後重開、跨視窗刷新都沿用新鍵", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.cancelKey).toEqual(esc);
      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", expect.objectContaining({ cancelKey: esc }));
      await store.refreshCrossWindowSettings();
      expect(store.cancelKey).toEqual(esc);
      await store.saveCancelKey({ keycode: 124, modifiers: ["option"] });
      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", expect.objectContaining({ cancelKey: combo }));
      setActivePinia(createPinia());
      const reopened = useSettingsStore();
      await reopened.loadSettings(true);
      expect(resetNotice).not.toHaveBeenCalled();
      expect(reopened.cancelKey).toEqual(combo);
      expect(mockInvoke).toHaveBeenLastCalledWith("update_hotkey_config", expect.objectContaining({ cancelKey: combo }));
      await reopened.saveCancelKey(esc);
      await store.refreshCrossWindowSettings();
      expect(store.cancelKey).toEqual(esc);
    });

    it("雙向擋同主鍵，拒絕修飾鍵和弦，保留原自訂槽", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      await store.loadSettings();
      await store.saveCancelKey(f13);
      mockStoreSet.mockClear();
      await expect(store.saveCustomTriggerKey(124, "F13", "hold")).rejects.toThrow("取消錄音鍵");
      await expect(store.saveComboTriggerKey({ combo: { keycode: 124, modifiers: ["shift"] } }, "F13", "hold")).rejects.toThrow("取消錄音鍵");
      await expect(store.saveCancelKey({ keycode: 165, modifiers: [] })).rejects.toThrow("取消錄音鍵");
      for (const keycode of [164, 165]) {
        const chord = { keycode, modifiers: [], chordKeycodes: [163, keycode] };
        await expect(store.saveCancelKey(chord)).rejects.toThrow("請只按一個修飾鍵，或按一個一般鍵（可搭配修飾鍵）");
      }
      expect(mockStoreSet).not.toHaveBeenCalled();
      await store.saveCancelKey(esc);
      await store.saveComboTriggerKey({ combo: { keycode: 124, modifiers: ["shift"] } }, "F13", "hold");
      await expect(store.saveCancelKey(f13)).rejects.toThrow("取消錄音鍵");
      expect(store.cancelKey).toEqual(esc);
    });

    it("首次載入完成前從設定頁錄製，沿用平台預設觸發鍵", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      await store.saveCancelKey(f13);
      expect(store.hotkeyConfig?.triggerKey).toBe("rightAlt");
    });

    it("Mac 預設 Fn 互斥，換 F13 可存 Fn，切回 Fn 重設 ESC", async () => {
      const spy = vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Mac");
      try {
        const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
        const store = useSettingsStore();
        await store.loadSettings();
        expect(store.cancelKey.keycode).toBe(53);
        await expect(store.saveCancelKey({ keycode: 63, modifiers: [] })).rejects.toThrow("取消錄音鍵");
        await store.saveCustomTriggerKey(105, "F13", "hold");
        await store.saveCancelKey({ keycode: 63, modifiers: [] });
        await store.switchToPresetMode("fn", "hold");
        expect(store.cancelKey).toEqual({ keycode: 53, modifiers: [] });
        expect(resetNotice).toHaveBeenCalledTimes(1);
      } finally {
        spy.mockRestore();
      }
    });

    it("兩平台預設觸發鍵依實體左右鍵碼互斥", async () => {
      const { getTriggerKeycodes } = await import("../../src/lib/keycodeMap");
      const spy = vi.spyOn(navigator, "userAgent", "get");
      try {
        spy.mockReturnValue("Mac");
        expect(getTriggerKeycodes("fn")).toEqual([63]);
        expect(getTriggerKeycodes("option")).toEqual([58]);
        expect(getTriggerKeycodes("rightOption")).toEqual([61]);
        expect(getTriggerKeycodes("command")).toEqual([55]);
        expect(getTriggerKeycodes("control")).toEqual([59]);
        expect(getTriggerKeycodes("rightControl")).toEqual([62]);
        expect(getTriggerKeycodes("shift")).toEqual([56]);
        spy.mockReturnValue("Windows");
        expect(getTriggerKeycodes("leftAlt")).toEqual([164]);
        expect(getTriggerKeycodes("rightAlt")).toEqual([165]);
        expect(getTriggerKeycodes("control")).toEqual([162]);
        expect(getTriggerKeycodes("rightControl")).toEqual([163]);
        expect(getTriggerKeycodes("shift")).toEqual([160]);
      } finally {
        spy.mockRestore();
      }
    });

    it("單顆左 Alt 可存並重開，錄觸發單鍵與和弦都擋，搭配一般鍵可用", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const left = { keycode: 164, modifiers: [] };
      await useSettingsStore().saveCancelKey({ ...left, chordKeycodes: [] });
      expect(mockStoreData.get("hotkeyCancelKey")).toEqual(left);
      setActivePinia(createPinia());
      const store = useSettingsStore();
      await store.loadSettings(true);
      expect(store.cancelKey).toEqual(left);
      mockStoreSet.mockClear();
      await expect(store.saveCustomTriggerKey(164, "AltLeft", "hold")).rejects.toThrow("取消錄音鍵");
      await expect(store.saveComboTriggerKey({ chord: { keycodes: [164, 163] } }, "", "hold")).rejects.toThrow("取消錄音鍵");
      expect(mockStoreSet).not.toHaveBeenCalled();
      await store.saveComboTriggerKey({ combo: { keycode: 190, modifiers: ["option"] } }, "Period", "hold");
      await store.saveCancelKey(left);
      expect(store.cancelKey).toEqual(left);
    });

    it("錄取消鍵檢查和弦每顆鍵，恢復自訂和弦時重設衝突", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      const chord = { chord: { keycodes: [163, 165] } };
      await store.saveComboTriggerKey(chord, "", "hold");
      for (const keycode of chord.chord.keycodes) {
        await expect(store.saveCancelKey({ keycode, modifiers: [] })).rejects.toThrow("取消錄音鍵");
      }
      await store.switchToPresetMode("leftAlt", "hold");
      await store.saveCancelKey({ keycode: 165, modifiers: [] });
      await store.switchToCustomMode("hold");
      expect(store.hotkeyConfig?.triggerKey).toEqual(chord);
      expect(store.cancelKey).toEqual(esc);
      expect(resetNotice).toHaveBeenCalledTimes(1);
    });

    it.each(["rightAlt", { chord: { keycodes: [163, 165] } }])("載入 %j 與右 Alt 衝突時修正", async (key) => {
      mockStoreData.set("hotkeyTriggerKey", key);
      mockStoreData.set("hotkeyCancelKey", { keycode: 165, modifiers: [] });
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      await useSettingsStore().loadSettings(true);
      expect(mockStoreData.get("hotkeyCancelKey")).toEqual(esc);
      expect(resetNotice).toHaveBeenCalledTimes(1);
    });

    it("F13 觸發→預設→取消 F13→恢復自訂，保留觸發並重設一次", async () => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      await store.loadSettings();
      await store.saveCustomTriggerKey(124, "F13", "hold");
      await expect(store.saveCancelKey({ keycode: 124, modifiers: ["shift"] })).rejects.toThrow("取消錄音鍵");
      await store.switchToPresetMode("rightAlt", "hold");
      await store.saveCancelKey(f13);
      mockInvoke.mockClear();
      await store.switchToCustomMode("hold");
      expect(mockStoreData.get("hotkeyCancelKey")).toEqual(esc);
      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", {
        triggerKey: { custom: { keycode: 124 } }, triggerMode: "hold", cancelKey: esc,
      });
      await store.switchToCustomMode("hold");
      expect(resetNotice).toHaveBeenCalledTimes(1);
      expect(resetNotice.mock.calls[0][0]).toContain("取消錄音鍵重設為 ESC");
    });

    it("啟動時 HUD 先讀也不搶走主視窗的重設提示", async () => {
      mockStoreData.set("hotkeyTriggerKey", { custom: { keycode: 124 } });
      mockStoreData.set("hotkeyCancelKey", combo);
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      await useSettingsStore().loadSettings();
      expect(resetNotice).not.toHaveBeenCalled();
      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", expect.objectContaining({ cancelKey: esc }));
      setActivePinia(createPinia());
      await useSettingsStore().loadSettings(true);
      expect(mockStoreData.get("hotkeyCancelKey")).toEqual(esc);
      expect(resetNotice).toHaveBeenCalledTimes(1);
    });
  });

  describe("loadSettings", () => {
    it("[P0] 應從 store 載入已儲存的 hotkey config", async () => {
      mockStoreData.set("hotkeyTriggerKey", "option");
      mockStoreData.set("hotkeyTriggerMode", "toggle");
      mockStoreData.set("groqApiKey", "gsk_test123");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();

      expect(store.hotkeyConfig).toEqual({
        triggerKey: "option",
        triggerMode: "toggle",
      });
      expect(store.triggerMode).toBe("toggle");
      expect(store.hasApiKey).toBe(true);
    });

    it("[P0] 無儲存值時應使用平台預設值", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();

      // 在 Node.js 環境中 navigator.userAgent 不含 "Mac"，預設為 rightAlt
      expect(store.hotkeyConfig?.triggerKey).toBeDefined();
      expect(store.hotkeyConfig?.triggerMode).toBe("hold");
    });

    it("[P1] 載入後應同步 hotkey config 到 Rust", async () => {
      mockStoreData.set("hotkeyTriggerKey", "control");
      mockStoreData.set("hotkeyTriggerMode", "hold");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();

      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", {
        cancelKey: { keycode: 27, modifiers: [] },
        triggerKey: "control",
        triggerMode: "hold",
      });
    });

    it("[P1] store 載入失敗時應 fallback 到預設值", async () => {
      mockStoreGet.mockRejectedValueOnce(new Error("store corrupted"));

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();

      expect(store.hotkeyConfig).not.toBeNull();
      expect(store.hotkeyConfig?.triggerMode).toBe("hold");
    });

    it("[P2] 重複呼叫 loadSettings 應只執行一次", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();
      await store.loadSettings();

      // store.get 在第一次 loadSettings 中被呼叫多次（key, mode, apiKey, prompt）
      // 第二次不應再呼叫
      const callCountAfterFirst = mockStoreGet.mock.calls.length;
      await store.loadSettings();
      expect(mockStoreGet.mock.calls.length).toBe(callCountAfterFirst);
    });
  });

  // ==========================================================================
  // saveHotkeyConfig
  // ==========================================================================

  describe("saveHotkeyConfig", () => {
    it("[P0] 應持久化 triggerKey 和 triggerMode 到 store", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHotkeyConfig("command", "toggle");

      expect(mockStoreSet).toHaveBeenCalledWith("hotkeyTriggerKey", "command");
      expect(mockStoreSet).toHaveBeenCalledWith("hotkeyTriggerMode", "toggle");
      expect(mockStoreSave).toHaveBeenCalled();
    });

    it("[P0] 應更新 hotkeyConfig ref", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHotkeyConfig("shift", "hold");

      expect(store.hotkeyConfig).toEqual({
        triggerKey: "shift",
        triggerMode: "hold",
      });
      expect(store.triggerMode).toBe("hold");
    });

    it("[P0] 應透過 invoke 同步 config 到 Rust", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHotkeyConfig("fn", "toggle");

      expect(mockInvoke).toHaveBeenCalledWith("update_hotkey_config", {
        cancelKey: { keycode: 27, modifiers: [] },
        triggerKey: "fn",
        triggerMode: "toggle",
      });
    });

    it("[P0] 應發送 SETTINGS_UPDATED 事件廣播", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHotkeyConfig("option", "hold");

      expect(mockEmit).toHaveBeenCalledWith("settings:updated", {
        key: "hotkey",
        value: { triggerKey: "option", triggerMode: "hold" },
      });
    });

    it("[P1] SETTINGS_UPDATED payload 應包含正確的 key 和 value", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHotkeyConfig("control", "toggle");

      const emitCall = mockEmit.mock.calls[0];
      expect(emitCall[0]).toBe("settings:updated");
      expect(emitCall[1]).toEqual({
        key: "hotkey",
        value: { triggerKey: "control", triggerMode: "toggle" },
      });
    });
  });

  // ==========================================================================
  // saveApiKey
  // ==========================================================================

  describe("saveApiKey", () => {
    it("[P0] 應儲存 trimmed API key", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveApiKey("  gsk_abc123  ");

      expect(mockStoreSet).toHaveBeenCalledWith("groqApiKey", "gsk_abc123");
      expect(store.hasApiKey).toBe(true);
    });

    it("[P0] 空白 API key 應拋出錯誤", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await expect(store.saveApiKey("   ")).rejects.toThrow(
        "API Key 不可為空白",
      );
    });
  });

  // ==========================================================================
  // deleteApiKey
  // ==========================================================================

  describe("deleteApiKey", () => {
    it("[P0] 應從 store 刪除 API key 並清空狀態", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveApiKey("gsk_test");
      expect(store.hasApiKey).toBe(true);

      await store.deleteApiKey();

      expect(mockStoreDelete).toHaveBeenCalledWith("groqApiKey");
      expect(mockStoreSave).toHaveBeenCalled();
      expect(store.hasApiKey).toBe(false);
    });
  });

  // ==========================================================================
  // saveAiPrompt / resetAiPrompt
  // ==========================================================================

  describe("saveAiPrompt", () => {
    it("[P0] 應儲存自訂 prompt", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      // 先切到 custom 模式，getAiPrompt() 才回傳 aiPrompt ref 值
      await store.savePromptMode("custom");
      await store.saveAiPrompt("自訂 prompt 內容");

      expect(mockStoreSet).toHaveBeenCalledWith("aiPrompt", "自訂 prompt 內容");
      expect(store.getAiPrompt()).toBe("自訂 prompt 內容");
    });

    it("[P0] 空白 prompt 應拋出錯誤", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await expect(store.saveAiPrompt("  ")).rejects.toThrow(
        "Prompt 不可為空白",
      );
    });
  });

  describe("resetAiPrompt", () => {
    it("[P0] 應重置為預設 prompt", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveAiPrompt("自訂內容");
      await store.resetAiPrompt();

      // 應恢復為當前語言的預設 prompt（非空）
      expect(store.getAiPrompt()).not.toBe("自訂內容");
      expect(store.getAiPrompt().length).toBeGreaterThan(0);
      expect(mockStoreSet).toHaveBeenCalledWith(
        "aiPrompt",
        expect.stringContaining("繁體中文"),
      );
    });
  });

  // ==========================================================================
  // saveEnhancementThreshold
  // ==========================================================================

  describe("saveEnhancementThreshold", () => {
    it("[P0] 應持久化 enabled 和 charCount 到 store", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveEnhancementThreshold(false, 20);

      expect(mockStoreSet).toHaveBeenCalledWith(
        "enhancementThresholdEnabled",
        false,
      );
      expect(mockStoreSet).toHaveBeenCalledWith(
        "enhancementThresholdCharCount",
        20,
      );
      expect(mockStoreSave).toHaveBeenCalled();
    });

    it("[P0] 應更新 reactive refs", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveEnhancementThreshold(false, 25);

      expect(store.isEnhancementThresholdEnabled).toBe(false);
      expect(store.enhancementThresholdCharCount).toBe(25);
    });

    it("[P0] 應發送 SETTINGS_UPDATED 事件廣播", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveEnhancementThreshold(true, 15);

      expect(mockEmit).toHaveBeenCalledWith("settings:updated", {
        key: "enhancementThreshold",
        value: { enabled: true, charCount: 15 },
      });
    });

    it("[P1] charCount < 1 應 fallback 到預設值", async () => {
      const { useSettingsStore, DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT } =
        await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();

      await store.saveEnhancementThreshold(true, 0);

      expect(store.enhancementThresholdCharCount).toBe(
        DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT,
      );
      expect(mockStoreSet).toHaveBeenCalledWith(
        "enhancementThresholdCharCount",
        DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT,
      );
    });

    it("[P1] 非整數 charCount 應 fallback 到預設值", async () => {
      const { useSettingsStore, DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT } =
        await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();

      await store.saveEnhancementThreshold(true, 3.5);

      expect(store.enhancementThresholdCharCount).toBe(
        DEFAULT_ENHANCEMENT_THRESHOLD_CHAR_COUNT,
      );
    });

    it("[P1] store 儲存失敗時應拋出錯誤", async () => {
      mockStoreSave.mockRejectedValueOnce(new Error("disk full"));

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await expect(store.saveEnhancementThreshold(true, 10)).rejects.toThrow(
        "disk full",
      );
    });
  });

  // ==========================================================================
  // refreshCrossWindowSettings
  // ==========================================================================

  describe("saveHideDockIcon (gh-56)", () => {
    let uaSpy: ReturnType<typeof vi.spyOn> | null = null;

    function stubMacUserAgent() {
      uaSpy = vi
        .spyOn(window.navigator, "userAgent", "get")
        .mockReturnValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)");
    }

    afterEach(() => {
      uaSpy?.mockRestore();
      uaSpy = null;
    });

    it("[P1] 應持久化 hideDockIcon 並 emit settings:updated", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHideDockIcon(true);

      expect(mockStoreSet).toHaveBeenCalledWith("hideDockIcon", true);
      expect(mockStoreSave).toHaveBeenCalled();
      expect(store.isHideDockIconEnabled).toBe(true);
      expect(mockEmit).toHaveBeenCalledWith("settings:updated", {
        key: "hideDockIcon",
        value: true,
      });
    });

    it("[P1] macOS 上切換隱藏應呼叫 set_dock_icon_hidden（gh-82）", async () => {
      stubMacUserAgent();
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHideDockIcon(true);
      expect(mockInvoke).toHaveBeenLastCalledWith("set_dock_icon_hidden", {
        hidden: true,
      });

      await store.saveHideDockIcon(false);
      expect(mockInvoke).toHaveBeenLastCalledWith("set_dock_icon_hidden", {
        hidden: false,
      });
    });

    it("[P2] 非 macOS 不呼叫 set_dock_icon_hidden", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveHideDockIcon(true);

      expect(mockInvoke).not.toHaveBeenCalledWith(
        "set_dock_icon_hidden",
        expect.anything(),
      );
    });

    it("[P2] set_dock_icon_hidden 失敗不應讓儲存失敗", async () => {
      stubMacUserAgent();
      mockInvoke.mockRejectedValueOnce(new Error("boom"));
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await expect(store.saveHideDockIcon(true)).resolves.toBeUndefined();
      expect(store.isHideDockIconEnabled).toBe(true);
      expect(mockStoreSet).toHaveBeenCalledWith("hideDockIcon", true);
    });

    it("[P2] loadSettings 應載入已儲存的 hideDockIcon", async () => {
      mockStoreData.set("hideDockIcon", true);
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.isHideDockIconEnabled).toBe(true);
    });

    it("[P2] loadSettings 未存過 hideDockIcon 時預設 false", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.isHideDockIconEnabled).toBe(false);
    });
  });

  // ==========================================================================
  // startHidden（gh-76：啟動時隱藏主視窗）
  // ==========================================================================

  describe("startHidden", () => {
    it("[P1] 應持久化 startHidden 並 emit settings:updated", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveStartHidden(true);

      expect(mockStoreSet).toHaveBeenCalledWith("startHidden", true);
      expect(mockStoreSave).toHaveBeenCalled();
      expect(store.isStartHiddenEnabled).toBe(true);
      expect(mockEmit).toHaveBeenCalledWith("settings:updated", {
        key: "startHidden",
        value: true,
      });
    });

    it("[P1] loadSettings 應載入已儲存的 startHidden", async () => {
      mockStoreData.set("startHidden", true);
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.isStartHiddenEnabled).toBe(true);
    });

    it("[P2] loadSettings 未存過 startHidden 時預設 false", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.isStartHiddenEnabled).toBe(false);
    });

    it("[P1] refreshCrossWindowSettings 應同步另一視窗改過的 startHidden", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      expect(store.isStartHiddenEnabled).toBe(false);

      mockStoreData.set("startHidden", true);
      await store.refreshCrossWindowSettings();
      expect(store.isStartHiddenEnabled).toBe(true);
    });
  });

  describe("hideDockIcon 跨視窗同步（gh-82）", () => {
    let uaSpy: ReturnType<typeof vi.spyOn> | null = null;

    afterEach(() => {
      uaSpy?.mockRestore();
      uaSpy = null;
    });

    it("[P1] macOS 上另一視窗改了 hideDockIcon，應呼叫 set_dock_icon_hidden", async () => {
      uaSpy = vi
        .spyOn(window.navigator, "userAgent", "get")
        .mockReturnValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)");
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();
      mockInvoke.mockClear();

      mockStoreData.set("hideDockIcon", true);
      await store.refreshCrossWindowSettings();
      await vi.waitFor(() =>
        expect(mockInvoke).toHaveBeenCalledWith("set_dock_icon_hidden", {
          hidden: true,
        }),
      );
    });
  });

  describe("refreshCrossWindowSettings", () => {
    it("[P0] 應整包重新讀取跨視窗會用到的設定", async () => {
      mockStoreData.set("hotkeyTriggerKey", "command");
      mockStoreData.set("hotkeyTriggerMode", "toggle");
      mockStoreData.set("customTriggerKey", { custom: { keycode: 321 } });
      mockStoreData.set("customTriggerKeyDomCode", "F13");
      mockStoreData.set("groqApiKey", "  gsk_sync  ");
      mockStoreData.set("aiPrompt", "  同步後 prompt  ");
      mockStoreData.set("promptMode", "custom");
      mockStoreData.set("enhancementThresholdEnabled", true);
      mockStoreData.set("enhancementThresholdCharCount", 42);
      mockStoreData.set("llmModelId", "openai/gpt-oss-120b");
      mockStoreData.set("whisperModelId", "whisper-large-v3-turbo");
      mockStoreData.set("muteOnRecording", false);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.refreshCrossWindowSettings();

      expect(store.hotkeyConfig).toEqual({
        triggerKey: "command",
        triggerMode: "toggle",
      });
      expect(store.customTriggerKey).toEqual({ custom: { keycode: 321 } });
      expect(store.customTriggerKeyDomCode).toBe("F13");
      expect(store.getApiKey()).toBe("gsk_sync");
      expect(store.getAiPrompt()).toBe("同步後 prompt");
      expect(store.isEnhancementThresholdEnabled).toBe(true);
      expect(store.enhancementThresholdCharCount).toBe(42);
      expect(store.selectedLlmModelId).toBe("openai/gpt-oss-120b");
      expect(store.selectedWhisperModelId).toBe("whisper-large-v3-turbo");
      expect(store.isMuteOnRecordingEnabled).toBe(false);
    });
  });

  // ==========================================================================
  // selectedTranscriptionLocale
  // ==========================================================================

  describe("selectedTranscriptionLocale", () => {
    it("[P0] loadSettings 應從 store 載入已儲存的 transcriptionLocale", async () => {
      mockStoreData.set("selectedLocale", "en");
      mockStoreData.set("selectedTranscriptionLocale", "ja");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();

      expect(store.selectedTranscriptionLocale).toBe("ja");
    });

    it("[P0] store 無 selectedTranscriptionLocale 時應預設為 selectedLocale（遷移）", async () => {
      mockStoreData.set("selectedLocale", "ko");
      // 不設定 selectedTranscriptionLocale 以觸發遷移邏輯

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();

      expect(store.selectedTranscriptionLocale).toBe("ko");
      expect(mockStoreSet).toHaveBeenCalledWith(
        "selectedTranscriptionLocale",
        "ko",
      );
    });

    it("[P0] getWhisperLanguageCode 應讀取 selectedTranscriptionLocale（非 selectedLocale）", async () => {
      mockStoreData.set("selectedLocale", "en");
      mockStoreData.set("selectedTranscriptionLocale", "ja");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();

      // transcriptionLocale 是 ja，不是 UI locale en
      expect(store.getWhisperLanguageCode()).toBe("ja");
    });

    it("[P0] getWhisperLanguageCode 在 auto 模式下應回傳 null", async () => {
      mockStoreData.set("selectedLocale", "zh-TW");
      mockStoreData.set("selectedTranscriptionLocale", "auto");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadSettings();

      expect(store.getWhisperLanguageCode()).toBeNull();
    });

    it("[P0] refreshCrossWindowSettings 應同步 selectedTranscriptionLocale", async () => {
      mockStoreData.set("selectedLocale", "en");
      mockStoreData.set("selectedTranscriptionLocale", "ja");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.refreshCrossWindowSettings();

      expect(store.selectedTranscriptionLocale).toBe("ja");
    });
  });

  // ==========================================================================
  // saveLocale
  // ==========================================================================

  describe("saveLocale", () => {
    it("[P0] saveLocale('en') should persist to store", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveLocale("en");

      expect(mockStoreSet).toHaveBeenCalledWith("selectedLocale", "en");
      expect(mockStoreSave).toHaveBeenCalled();
    });

    it("[P0] saveLocale should emit SETTINGS_UPDATED event", async () => {
      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.saveLocale("ja");

      expect(mockEmit).toHaveBeenCalledWith("settings:updated", {
        key: "locale",
        value: "ja",
      });
    });
  });

  // ==========================================================================
  // loadSettings locale
  // ==========================================================================

  describe("loadSettings locale", () => {
    it("[P0] should load saved locale from store", async () => {
      mockStoreData.set("selectedLocale", "en");

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();

      await store.loadSettings();

      // When a saved locale exists, loadSettings should NOT re-set it
      // (the "first launch" path calls store.set("selectedLocale", detected))
      const selectedLocaleSetCallList = mockStoreSet.mock.calls.filter(
        ([key]: [string]) => key === "selectedLocale",
      );
      expect(selectedLocaleSetCallList).toHaveLength(0);
    });
  });
});
