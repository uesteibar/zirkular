fn main() {
    in_app_updates();
    // Naming the commands turns on the ACL for them: a page may call one only
    // when a capability grants it. `capabilities/` grants none to a remote page;
    // the app grants the notification and window commands to the chosen server alone.
    let commands = tauri_build::AppManifest::new().commands(&[
        "screen",
        "connect",
        "use_server",
        "notifications_state",
        "set_notifications",
        "show_notification",
        "clear_notification",
        "notifications_up",
        "use_top_bar",
        "move_window",
        "zoom_window",
        "change_server",
    ]);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(commands))
        .expect("cannot run the Tauri build script");
}

/// `cfg(in_app_updates)`: the macOS build made with the `updater` feature, which only the release
/// makes. Every other build has no updater, no menu item and needs no key.
fn in_app_updates() {
    println!("cargo::rustc-check-cfg=cfg(in_app_updates)");
    let macos = std::env::var("CARGO_CFG_TARGET_OS").is_ok_and(|os| os == "macos");
    if macos && std::env::var_os("CARGO_FEATURE_UPDATER").is_some() {
        println!("cargo::rustc-cfg=in_app_updates");
    }
}
