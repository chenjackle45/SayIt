import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

describe("macOS 打包身分與遷移時機", () => {
  it("只覆寫 macOS ID，正式設定不啟用不安全 updater transport", () => {
    const base = readFileSync("src-tauri/tauri.conf.json", "utf8");
    const mac = readFileSync("src-tauri/tauri.macos.conf.json", "utf8");
    expect(JSON.parse(mac).identifier).toBe("tw.jackle.sayit");
    expect(JSON.parse(base).identifier).toBe("com.sayit.app");
    for (const config of [base, mac]) expect(config).not.toContain("dangerousInsecureTransportProtocol");
  });

  it("macOS 遷移外掛在 single-instance 之後、sql/store 之前", () => {
    const source = readFileSync("src-tauri/src/lib.rs", "utf8");
    const single = source.indexOf(".plugin(tauri_plugin_single_instance");
    const migration = source.indexOf(".plugin(plugins::legacy_migration::init())");
    expect(single).toBeGreaterThan(-1);
    expect(migration).toBeGreaterThan(single);
    expect(migration).toBeLessThan(source.indexOf(".plugin(tauri_plugin_sql"));
    expect(migration).toBeLessThan(source.indexOf(".plugin(tauri_plugin_store"));
    expect(source.slice(single, migration)).toContain('#[cfg(target_os = "macos")]');
  });

  it("遷移結果存入 app state，log 掛上後才取出輸出", () => {
    const migration = readFileSync("src-tauri/src/plugins/legacy_migration.rs", "utf8");
    const source = readFileSync("src-tauri/src/lib.rs", "utf8");
    const setup = migration.slice(migration.indexOf("pub fn init"), migration.indexOf("#[cfg(test)]"));
    // 只有正式打包會搬：debug（pnpm tauri dev）與鑰匙圈實驗打包都排除
    expect(setup.replace(/\s+/g, "")).toContain(
      "migrate_for_identifier(&app.config().identifier,!cfg!(debug_assertions)&&!cfg!(sayit_keychain_exp),",
    );
    expect(setup).toContain("app.manage(result)");
    expect(setup.indexOf("app.manage(result)")).toBeGreaterThan(setup.indexOf("retry_migration("));
    expect(migration).not.toContain("log::info!");
    expect(migration).not.toContain("log::error!");
    const logged = source.indexOf('"[legacy-migration] {:?}"');
    expect(logged).toBeGreaterThan(source.indexOf("tauri_plugin_log::attach_logger("));
    // 去掉空白再比：這一段怎麼斷行由排版工具決定
    expect(source.slice(logged, logged + 200).replace(/\s+/g, "")).toContain("app.state::<plugins::legacy_migration::MigrationResult>().inner()");
    expect(source.match(/\[legacy-migration\]/g)).toHaveLength(1);
  });

  it("等待接點保留首次取得的物件，查 isTerminated 並轉動原生 run loop", () => {
    const source = readFileSync("src-tauri/src/plugins/legacy_migration.rs", "utf8");
    const capture = source.slice(source.indexOf("fn legacy_applications"), source.indexOf("fn run_wait_loop"));
    expect(capture).toContain("StrongPtr::retain(app)");
    expect(capture.indexOf("StrongPtr::retain(app)")).toBeLessThan(capture.indexOf("msg_send![pool, drain]"));
    const setup = source.slice(source.indexOf("pub fn init"), source.indexOf("#[cfg(test)]"));
    expect(setup).toContain(".get_or_insert_with(legacy_applications)");
    expect(setup).toContain("msg_send![**app, isTerminated]");
    expect(setup).toContain("terminated == objc::runtime::NO");
    expect(setup).toContain("run_wait_loop,");
    const wait = source.slice(source.indexOf("fn run_wait_loop"), source.indexOf("fn retry_alert"));
    expect(wait).toContain("msg_send![class!(NSRunLoop), currentRunLoop]");
    expect(wait).toContain("dateWithTimeIntervalSinceNow: 0.5_f64");
    expect(wait).toContain("runMode: NSDefaultRunLoopMode beforeDate: deadline");
    expect(source).not.toContain("thread::sleep");
  });
});
