import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { createPinia, setActivePinia } from "pinia";

const mockInvoke = vi.fn();

const mockStoreGet = vi.fn();
const mockStoreSet = vi.fn();
const mockStoreSave = vi.fn();
const mockStoreDelete = vi.fn();

vi.mock("@tauri-apps/plugin-store", () => ({
  load: vi.fn().mockResolvedValue({
    get: mockStoreGet,
    set: mockStoreSet,
    save: mockStoreSave,
    delete: mockStoreDelete,
  }),
}));

vi.mock("@tauri-apps/api/core", () => ({
  invoke: (...args: unknown[]) => mockInvoke(...args),
}));

vi.mock("../../src/composables/useTauriEvents", () => ({
  emitEvent: vi.fn().mockResolvedValue(undefined),
  SETTINGS_UPDATED: "settings:updated",
}));

describe("useSettingsStore — 自啟動功能", () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    mockInvoke.mockReset();
    mockStoreGet.mockReset();
    mockStoreSet.mockReset();
    mockStoreSave.mockReset();
    vi.spyOn(console, "log").mockImplementation(() => {});
    vi.spyOn(console, "error").mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.resetModules();
  });

  it.each(["requiresApproval", "notFound", "notRegistered"])(
    "讀取與啟用遇到 %s 時保留提示，成功後清除",
    async (status) => {
      const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
      const store = useSettingsStore();
      mockInvoke.mockResolvedValueOnce(true).mockRejectedValueOnce({ code: status, legacyEnabled: false })
        .mockResolvedValueOnce(false).mockRejectedValueOnce({ code: status, legacyEnabled: false })
        .mockResolvedValueOnce(undefined);
      await store.loadAutoStartStatus();
      await store.loadAutoStartStatus();
      expect(store.isAutoStartEnabled).toBe(false);
      expect(store.autoStartHint).toBe(status);
      await store.loadAutoStartStatus();
      expect(store.autoStartHint).toBe("");
      await store.toggleAutoStart();
      expect(store.isAutoStartEnabled).toBe(false);
      expect(store.autoStartHint).toBe(status);
      await store.toggleAutoStart();
      expect(store.autoStartHint).toBe("");
      expect(store.isAutoStartEnabled).toBe(true);
    },
  );

  it("新項目待核准但舊服務有效時仍可關閉", async () => {
    const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
    const store = useSettingsStore();
    mockInvoke.mockRejectedValue({ code: "requiresApproval", legacyEnabled: true });
    await store.loadAutoStartStatus();
    await store.loadAutoStartStatus();
    expect(store.isAutoStartEnabled).toBe(true);
    expect(store.autoStartHint).toBe("requiresApproval");
    mockInvoke.mockResolvedValueOnce(undefined);
    await store.toggleAutoStart();
    expect(mockInvoke).toHaveBeenLastCalledWith("set_auto_start_enabled", { enabled: false });
    expect(store.isAutoStartEnabled).toBe(false);
    expect(store.autoStartHint).toBe("");
  });

  it("刪除失敗時保留開啟狀態並交給畫面顯示錯誤", async () => {
    const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
    const store = useSettingsStore();
    mockInvoke.mockResolvedValueOnce(true).mockRejectedValueOnce("Permission denied");
    await store.loadAutoStartStatus();
    await expect(store.toggleAutoStart()).rejects.toBe("Permission denied");
    expect(store.isAutoStartEnabled).toBe(true);
  });

  it("macOS 舊版或開發模式首次啟用失敗，重啟仍會重試 plugin", async () => {
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Macintosh");
    const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
    mockStoreGet.mockImplementation(() => mockStoreSet.mock.calls[0]?.[1]);
    mockInvoke.mockRejectedValueOnce("plugin failed").mockResolvedValueOnce(true);

    await useSettingsStore().initializeAutoStart();
    expect(mockStoreSet).not.toHaveBeenCalled();
    setActivePinia(createPinia());
    await useSettingsStore().initializeAutoStart();
    expect(mockInvoke.mock.calls).toEqual([
      ["get_auto_start_enabled", { initialize: true }],
      ["get_auto_start_enabled", { initialize: true }],
    ]);
    expect(useSettingsStore().isAutoStartEnabled).toBe(true);
  });

  it("SMAppService 先保存首次嘗試，失敗後手動開關再重啟也不會自動開啟", async () => {
    vi.spyOn(navigator, "userAgent", "get").mockReturnValue("Macintosh");
    const { useSettingsStore } = await import("../../src/stores/useSettingsStore");
    const store = useSettingsStore();
    mockStoreGet.mockResolvedValueOnce(null).mockResolvedValueOnce(true);
    mockInvoke.mockRejectedValueOnce("denied").mockResolvedValueOnce(undefined)
      .mockResolvedValueOnce(undefined).mockResolvedValueOnce(false);
    await store.initializeAutoStart();
    expect(mockStoreSet).not.toHaveBeenCalled();
    await store.toggleAutoStart();
    await store.toggleAutoStart();
    await store.initializeAutoStart();
    expect(mockInvoke.mock.calls).toEqual([
      ["get_auto_start_enabled", { initialize: true }],
      ["set_auto_start_enabled", { enabled: true }],
      ["set_auto_start_enabled", { enabled: false }],
      ["get_auto_start_enabled"],
    ]);
    expect(store.isAutoStartEnabled).toBe(false);
  });

  describe("loadAutoStartStatus", () => {
    it("[P0] 應讀取當前自啟動狀態 — 已啟用", async () => {
      mockInvoke.mockResolvedValue(true);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();

      expect(mockInvoke).toHaveBeenCalledWith("get_auto_start_enabled");
      expect(store.isAutoStartEnabled).toBe(true);
    });

    it("[P0] 應讀取當前自啟動狀態 — 未啟用", async () => {
      mockInvoke.mockResolvedValue(false);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();

      expect(mockInvoke).toHaveBeenCalledWith("get_auto_start_enabled");
      expect(store.isAutoStartEnabled).toBe(false);
    });

    it("[P0] get_auto_start_enabled 失敗應靜默處理", async () => {
      mockInvoke.mockRejectedValue(new Error("Permission denied"));

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();

      expect(store.isAutoStartEnabled).toBe(false);
      expect(console.error).toHaveBeenCalled();
    });
  });

  describe("toggleAutoStart", () => {
    it("[P0] 啟用 → 關閉：應呼叫 set_auto_start_enabled(false)", async () => {
      mockInvoke
        .mockResolvedValueOnce(true)
        .mockResolvedValueOnce(undefined);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();
      expect(store.isAutoStartEnabled).toBe(true);

      await store.toggleAutoStart();

      expect(mockInvoke).toHaveBeenLastCalledWith("set_auto_start_enabled", {
        enabled: false,
      });
      expect(store.isAutoStartEnabled).toBe(false);
    });

    it("[P0] 關閉 → 啟用：應呼叫 set_auto_start_enabled(true)", async () => {
      mockInvoke
        .mockResolvedValueOnce(false)
        .mockResolvedValueOnce(undefined);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();
      expect(store.isAutoStartEnabled).toBe(false);

      await store.toggleAutoStart();

      expect(mockInvoke).toHaveBeenLastCalledWith("set_auto_start_enabled", {
        enabled: true,
      });
      expect(store.isAutoStartEnabled).toBe(true);
    });

    it("[P0] toggle 失敗應拋出錯誤", async () => {
      mockInvoke
        .mockResolvedValueOnce(false)
        .mockRejectedValueOnce(new Error("System error"));

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.loadAutoStartStatus();

      await expect(store.toggleAutoStart()).rejects.toThrow("System error");
      expect(store.isAutoStartEnabled).toBe(false);
    });
  });

  describe("initializeAutoStart", () => {
    it("[P0] 首次啟動應自動啟用自啟動", async () => {
      mockStoreGet.mockImplementation(async (key: string) => {
        if (key === "hasInitAutoStart") return null;
        return null;
      });
      mockInvoke.mockResolvedValue(undefined);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.initializeAutoStart();

      expect(mockInvoke).toHaveBeenCalledWith("set_auto_start_enabled", {
        enabled: true,
      });
      expect(mockStoreSet).toHaveBeenCalledWith("hasInitAutoStart", true);
      expect(mockStoreSave).toHaveBeenCalled();
      expect(store.isAutoStartEnabled).toBe(true);
    });

    it("[P0] 非首次啟動應讀取現有狀態", async () => {
      mockStoreGet.mockImplementation(async (key: string) => {
        if (key === "hasInitAutoStart") return true;
        return null;
      });
      mockInvoke.mockResolvedValue(true);

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.initializeAutoStart();

      expect(mockInvoke).toHaveBeenCalledOnce();
      expect(mockInvoke).toHaveBeenCalledWith("get_auto_start_enabled");
      expect(store.isAutoStartEnabled).toBe(true);
    });

    it("[P0] 初始化失敗應靜默處理", async () => {
      mockStoreGet.mockRejectedValue(new Error("Store error"));

      const { useSettingsStore } = await import(
        "../../src/stores/useSettingsStore"
      );
      const store = useSettingsStore();
      await store.initializeAutoStart();

      expect(store.isAutoStartEnabled).toBe(false);
      expect(console.error).toHaveBeenCalled();
    });
  });
});
