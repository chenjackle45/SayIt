fn main() {
    println!("cargo:rustc-check-cfg=cfg(sayit_keychain_exp)");
    println!("cargo:rerun-if-env-changed=SAYIT_KEYCHAIN_EXPERIMENT");
    if std::env::var("SAYIT_KEYCHAIN_EXPERIMENT").as_deref() == Ok("1") {
        println!("cargo:rustc-cfg=sayit_keychain_exp");
    }

    #[cfg(target_os = "macos")]
    println!("cargo:rustc-link-lib=framework=CoreAudio");

    tauri_build::build()
}
