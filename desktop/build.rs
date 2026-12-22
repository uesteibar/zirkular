fn main() {
    // Naming the commands turns on the ACL for them: a page may call one only
    // when a capability grants it. `capabilities/` grants none to a remote page;
    // the app grants the notification commands to the chosen server alone.
    let commands = tauri_build::AppManifest::new().commands(&[
        "screen",
        "connect",
        "use_server",
        "notifications_state",
        "set_notifications",
        "show_notification",
        "clear_notification",
        "notifications_up",
    ]);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(commands))
        .expect("cannot run the Tauri build script");
}
