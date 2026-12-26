import { resolve } from "node:path";
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
const read = (name: string) => readFileSync(resolve(process.cwd(), "src-tauri/src", name), "utf8");
// 方法鏈與引數怎麼斷行由排版工具決定，比這類片段前先去掉空白
const flat = (text: string) => text.replace(/\s+/g, "");
it("隱藏主視窗的 correction 入口先補建，啟動也走相同入口", () => {
  const keyboard = read("plugins/keyboard_monitor.rs");
  const start = keyboard.indexOf("pub fn start_correction_monitor");
  const ensure = keyboard.indexOf("ensure_input_monitors(app.clone())", start);
  expect(ensure).toBeGreaterThan(start);
  expect(ensure).toBeLessThan(keyboard.indexOf("start_correction_session(app.clone())", start));
  const lib = read("lib.rs");
  expect(lib.indexOf("permission_health::start_input_monitors(handle)")).toBeGreaterThan(lib.indexOf("app.manage(plugins::keyboard_monitor::KeyboardMonitorState::new())"));
});
it("新 IPC commands 註冊且參數不以 cfg 切平台", () => {
  const lib = read("lib.rs"); const source = read("plugins/permission_health.rs");
  for (const name of ["get_permission_status", "ensure_input_monitors", "open_privacy_settings"]) {
    expect(lib).toContain(`plugins::permission_health::${name},`);
    const signature = source.slice(source.indexOf(`pub fn ${name}`), source.indexOf("{", source.indexOf(`pub fn ${name}`)));
    expect(signature).not.toContain("#[cfg");
  }
  const recoveryReset = source.indexOf("hotkey.prepare_tap_recovery()", source.indexOf("lifecycle::ensure_pair"));
  expect(recoveryReset).toBeGreaterThan(source.indexOf("lifecycle::ensure_pair"));
  expect(recoveryReset).toBeLessThan(source.indexOf("super::hotkey_listener::start_event_tap", source.indexOf("lifecycle::ensure_pair")));
  const finalization = source.slice(source.indexOf("let result = receiver"), source.indexOf("pub fn ensure_pair"));
  expect(finalization.indexOf("drop(receiver)")).toBeGreaterThan(finalization.indexOf("recv_timeout"));
  expect(finalization.indexOf("drop(receiver)")).toBeLessThan(finalization.indexOf("self.0.lock()"));
  expect(source).toContain("RegGetValueW"); expect(source).toContain("RRF_RT_REG_SZ");
});

it("啟動保留 prompt 與 AX 錯誤事件，恢復路徑不送；command 不阻塞主執行緒", () => {
  const lib = read("lib.rs"); const health = read("plugins/permission_health.rs");
  const startup = health.slice(health.indexOf("pub fn start_input_monitors"), health.indexOf("#[tauri::command(async)]"));
  expect(lib).toContain("permission_health::start_input_monitors(handle)");
  expect(startup).toContain("prompt_accessibility_permission()");
  const hotkey = read("plugins/hotkey_listener.rs");
  expect(hotkey).toContain('CFString::new("AXTrustedCheckOptionPrompt")');
  expect(hotkey).toContain("CFBoolean::true_value()");
  expect(hotkey).toContain("AXIsProcessTrustedWithOptions(options.as_concrete_TypeRef()");
  expect(startup).toContain("if !super::hotkey_listener::check_accessibility_permission_command()");
  expect(startup).toContain('emit("hotkey:error"');
  expect(startup).toContain('"error": "accessibility_permission"');
  expect(startup).toContain('"message": "CGEventTap creation failed. Grant Accessibility permission."');
  expect(flat(startup)).toContain("run_loop_ref.ready()");
  expect(flat(startup)).toContain("report_startup_result(result,");
  expect(health.slice(health.indexOf("pub fn ensure_input_monitors"))).not.toContain('emit("hotkey:error"');
  for (const [source, name] of [[health, "ensure_input_monitors"], [read("plugins/keyboard_monitor.rs"), "start_correction_monitor"]]) {
    expect(source).toContain("#[tauri::command(async)]\npub fn " + name);
  }
  const query = health.slice(health.indexOf("pub fn get_permission_status"), health.indexOf("pub fn open_privacy_settings"));
  expect(query).toContain("AXIsProcessTrusted()");
  expect(query).not.toContain("check_accessibility_permission_command");
  expect(query).toContain("accessibility == PermissionState::Denied");
  expect(flat(query)).toContain("run_loop_ref.stop()");
  expect(flat(query)).toContain(".tap.stop()");
  expect(health).toContain(".creation_flags(0x08000000)");
});
