import { check, type Update } from "@tauri-apps/plugin-updater";
import { invoke } from "@tauri-apps/api/core";

export interface UpdateCheckResult {
  status: "up-to-date" | "update-available" | "error";
  version?: string;
  error?: string;
}

/** 只管檢查、不管下載。沒有它，伺服器不回應時更新按鈕會一直停在「檢查中」 */
const CHECK_TIMEOUT_MS = 30_000;

let pendingUpdate: Update | null = null;
let isInstalled = false;

/**
 * 檢查 App 更新（僅檢查，不下載）。
 * 找到更新時暫存 Update 物件供後續操作。
 */
export async function checkForAppUpdate(): Promise<UpdateCheckResult> {
  try {
    const update = await check({ timeout: CHECK_TIMEOUT_MS });
    if (!update) {
      console.log("[autoUpdater] No update available");
      pendingUpdate = null;
      return { status: "up-to-date" };
    }

    console.log(`[autoUpdater] Update available: v${update.version}`);
    pendingUpdate = update;
    isInstalled = false;
    return { status: "update-available", version: update.version };
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    console.error("[autoUpdater] Update check failed:", message);
    return { status: "error", error: message };
  }
}

/**
 * 靜默下載暫存的更新（不安裝、不重啟）。
 * 用於自動更新流程：背景下載完成後再通知使用者。
 */
export async function downloadUpdate(): Promise<void> {
  if (!pendingUpdate) {
    throw new Error("No pending update. Call checkForAppUpdate() first.");
  }

  console.log("[autoUpdater] Downloading update...");
  await pendingUpdate.download();
  console.log("[autoUpdater] Download complete");
}

/**
 * 安裝已下載的更新（不重啟；Windows 安裝時會直接結束程式）。
 * 裝過就不再裝：更新套件裝完即丟掉下載檔，再裝一次會丟錯。
 */
export async function installUpdate(): Promise<void> {
  if (isInstalled) return;
  if (!pendingUpdate) {
    throw new Error("No pending update.");
  }

  console.log("[autoUpdater] Installing update...");
  await pendingUpdate.install();
  isInstalled = true;
}

export async function relaunchApp(): Promise<void> {
  await invoke("request_app_restart");
}
