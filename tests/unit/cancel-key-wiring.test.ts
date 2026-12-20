import { readFileSync } from "node:fs";
import { expect, it } from "vitest";

// 靜態接線檢查。比對與雙擊狀態由 Rust 單測驗證，實際鍵盤事件仍需平台驗收。
const source = readFileSync("src-tauri/src/plugins/hotkey_listener.rs", "utf8").replace(/\s+/g, " ").replace(/ \./g, ".");

it("兩平台都只在錄製觸發鍵時拒絕 ESC", () => {
  expect(source).toContain("shared.recording.start(for_cancel)");
  expect(source).toContain("if shared.recording.rejects_escape(keycode, macos_keycodes::ESCAPE)");
  expect(source).toContain("s.recording.rejects_escape(vk, VK_ESCAPE)");
  expect(source).toContain("reject_escape: bool");
  expect(source).toContain("handle_recording_event_windows(ctx, vk, is_key_down, reject_escape)");
  expect(source).toContain("if reject_escape {");
});

it("兩平台取消鍵命中後沿用 escape:pressed 並放行", () => {
  expect(source).toContain('if (matches!(event_type, CGEventType::KeyDown) || transition.added.contains(&keycode)) && shared.cancel_macos_key_down( keycode, event.get_flags(), event.get_integer_value_field(EventField::EVENT_SOURCE_UNIX_PROCESS_ID), ) { drop(shared); let _ = app_handle.emit("escape:pressed", ()); return None;');
  expect(source).toMatch(/if kbd\.dwExtraInfo == crate::plugins::clipboard_paste::SAYIT_INJECTED_EXTRA_INFO \{ return CallNextHookEx.*?if shared\.cancel_on_key_down\(vk/);
  expect(source).toContain("if shared.cancel_on_key_down(vk, is_key_down) { drop(shared); (ctx.escape_handler)(); return CallNextHookEx(");
  expect(source).toContain('app_handle_escape.emit("escape:pressed", ())');
});

it("macOS 錄製按鍵時略過自家模擬的貼上", () => {
  expect(source).toMatch(/if is_recording \{ [^{]*if event\.get_integer_value_field\(EventField::EVENT_SOURCE_UNIX_PROCESS_ID\) == i64::from\(std::process::id\(\)\) \{ return None; \} if let Some\(payload\) = recording_captured/);
});
