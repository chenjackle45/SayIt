import { createApp, nextTick } from "vue";
import { createPinia } from "pinia";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import MainApp from "./MainApp.vue";
import router from "./router";
import { initializeDatabase, setDatabaseInitError } from "./lib/database";
import {
  emitEvent,
  listenToEvent,
  DATABASE_READY,
  DATABASE_READY_PING,
} from "./composables/useTauriEvents";
import { extractErrorMessage } from "./lib/errorUtils";
import { initSentryForDashboard, captureError } from "./lib/sentry";
import { initThemeFromStore } from "./lib/theme";
import { useSettingsStore } from "./stores/useSettingsStore";
import { useIosSnapshotStore } from "./stores/useIosSnapshotStore";
import { useHistoryStore } from "./stores/useHistoryStore";
import { installConsoleForwarding } from "./lib/logger";
import i18n from "./i18n";
import "./style.css";

// 停用 WebView 預設右鍵選單（Back / Reload），讓 app 行為更接近原生
document.addEventListener("contextmenu", (e) => e.preventDefault());

async function bootstrap() {
  // 最早期安裝 console → plugin-log 轉送，涵蓋之後所有 console 輸出
  installConsoleForwarding();
  // mount 前套用持久化主題，避免閃白
  await initThemeFromStore();

  const pinia = createPinia();
  const app = createApp(MainApp);

  initSentryForDashboard(app, router);

  window.addEventListener("unhandledrejection", (event) => {
    captureError(event.reason, { source: "dashboard-unhandled-rejection" });
  });

  app.config.errorHandler = (err, _instance, info) => {
    console.error("[Dashboard] Vue error:", err);
    captureError(err, { source: "dashboard-vue-error", info });
  };

  app.use(pinia).use(i18n).use(router);

  // DB 必須在 mount 之前初始化，否則 View 的 onMounted 會因 getDatabase() 拋錯而全部失敗
  let isDatabaseReady = false;
  try {
    await initializeDatabase();
    isDatabaseReady = true;
    // migration 完成：先註冊 ping 回應再廣播，通知 HUD 可安全存取連線池
    await listenToEvent(DATABASE_READY_PING, () => {
      void emitEvent(DATABASE_READY);
    });
    await emitEvent(DATABASE_READY);
  } catch (err) {
    const message = extractErrorMessage(err);
    console.error("[main-window] Database init failed:", message);
    captureError(err, { source: "database-init" });
    setDatabaseInitError(message);
  }

  app.mount("#app");
  await router.isReady();

  const settingsStore = useSettingsStore();
  await settingsStore.loadSettings(true);
  const showMigrationNoticeOnStartup = settingsStore.migrationNoticePending;
  await settingsStore.prepareOnboarding();
  await settingsStore.initializeAutoStart();

  // 選單列最近 5 句：設定載入後（語系已定）才建，標題才是使用者的語言
  if (isDatabaseReady) {
    await useHistoryStore().startTrayRecentSync();
    await useIosSnapshotStore().start();
  }

  if (showMigrationNoticeOnStartup || settingsStore.onboardingState === "showing" || !settingsStore.hasApiKey) {
    if (settingsStore.onboardingState !== "showing" && !settingsStore.hasApiKey) await router.push("/settings/ai");
    await nextTick();
    const currentWindow = getCurrentWindow();
    await currentWindow.show();
    await currentWindow.setFocus();
    console.log("[main-window] Opened onboarding or API key settings");
  }

  // 錄音檔自動清理（背景執行，不阻斷啟動）
  if (settingsStore.isRecordingAutoCleanupEnabled) {
    queueMicrotask(() => {
      void (async () => {
        try {
          const days = settingsStore.recordingAutoCleanupDays;
          const deletedIdList = await invoke<string[]>(
            "cleanup_old_recordings",
            { days },
          );
          if (deletedIdList.length > 0) {
            const { useHistoryStore } = await import(
              "./stores/useHistoryStore"
            );
            const historyStore = useHistoryStore();
            await historyStore.clearAudioFilePathByIdList(deletedIdList);
            console.log(
              `[main-window] Auto cleanup: removed ${deletedIdList.length} old recordings (>${days} days)`,
            );
          }
        } catch (err) {
          console.error(
            "[main-window] Auto cleanup failed:",
            extractErrorMessage(err),
          );
          captureError(err, { source: "auto-cleanup" });
        }
      })();
    });
  }

  // 更新檢查由 MainApp.vue onMounted 的 autoCheckAndDownload() 處理
  console.log("[main-window] Dashboard initialized");
}

bootstrap().catch((err) => {
  console.error("[main-window] Failed to initialize:", err);
  captureError(err, { source: "bootstrap" });
});
