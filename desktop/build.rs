fn main() {
    // Naming the commands turns on the ACL for them: a page may call one only
    // when a capability grants it, and `capabilities/` grants none to a remote page.
    let commands = tauri_build::AppManifest::new().commands(&["screen", "connect", "use_server"]);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(commands))
        .expect("cannot run the Tauri build script");
}
