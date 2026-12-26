use std::process::Command;

mod build_identity;

/// What CI says about a build; see `build_identity.rs`.
const BUILD_VARS: [&str; 4] = [
    "ZIRKULAR_BUILD_SHA",
    "ZIRKULAR_BUILD_VERSION",
    "ZIRKULAR_BUILD_CHANNEL",
    "ZIRKULAR_BUILD_NUMBER",
];
/// Set by CI so that both architectures and the channel file give one build time.
const BUILT_AT_VAR: &str = "ZIRKULAR_BUILD_TIME";

// rust-embed refuses to compile when its folder is missing. A fresh clone has
// no `web/dist` yet, so create it empty: the server then serves a notice.
fn main() {
    let _ = std::fs::create_dir_all("web/dist");
    println!("cargo:rerun-if-changed=web/dist");
    println!("cargo:rerun-if-changed=src");
    println!("cargo:rerun-if-changed=build_identity.rs");
    println!("cargo:rerun-if-changed=.git/HEAD");
    println!("cargo:rerun-if-changed=.git/index");
    for var in BUILD_VARS.iter().chain([&BUILT_AT_VAR]) {
        println!("cargo:rerun-if-env-changed={var}");
    }
    let id = build_identity::identity(|name| std::env::var(name).ok(), |args| run("git", args))
        .unwrap_or_else(|e| panic!("{e}"));
    let number = id.number.map(|n| n.to_string()).unwrap_or_default();
    println!("cargo:rustc-env=ZIRKULAR_SHA={}", id.sha);
    println!("cargo:rustc-env=ZIRKULAR_VERSION={}", id.version);
    println!("cargo:rustc-env=ZIRKULAR_CHANNEL={}", id.channel);
    println!("cargo:rustc-env=ZIRKULAR_NUMBER={number}");
    println!("cargo:rustc-env=ZIRKULAR_BUILT_AT={}", build_time());
}

fn run(cmd: &str, args: &[&str]) -> Option<String> {
    let out = Command::new(cmd).args(args).output().ok()?;
    out.status
        .success()
        .then(|| String::from_utf8_lossy(&out.stdout).trim().to_string())
}

fn build_time() -> String {
    std::env::var(BUILT_AT_VAR)
        .ok()
        .filter(|t| !t.is_empty())
        .or_else(|| run("date", &["-u", "+%Y-%m-%dT%H:%M:%SZ"]))
        .unwrap_or_else(|| "unknown".into())
}
