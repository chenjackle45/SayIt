import { invoke } from "@tauri-apps/api/core";
import type { PermissionStatus } from "@/stores/usePermissionStatusStore";
// 只在錄音錯誤當下查詢，未知或查詢失敗沿用原錯誤。
export async function microphonePermissionMessage(original: string, denied: string): Promise<string> {
  try {
    const status = await invoke<PermissionStatus>("get_permission_status");
    return status.microphone === "denied" ? denied : original;
  } catch { return original; }
}
