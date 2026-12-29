//! What each release brings: the shape of the `changelog.json` files, and the
//! server's own list, which is built in. `tools/changelog.sh` checks the files.

use std::sync::LazyLock;

use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Change {
    pub title: String,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Entry {
    pub version: String,
    pub date: String,
    pub changes: Vec<Change>,
    /// The release also has "a bunch of bug fixes".
    pub fixes: bool,
}

/// One platform's releases, newest first.
#[derive(Debug, Serialize, Deserialize)]
pub struct Changelog {
    pub releases: Vec<Entry>,
}

/// The releases of `releases` that came after `version`. One whose version is
/// not three numbers is left out, and so is all when `version` is not.
pub fn newer_than(releases: &[Entry], version: &str) -> Vec<Entry> {
    let Some(running) = numbers(version) else {
        return Vec::new();
    };
    releases
        .iter()
        .filter(|entry| numbers(&entry.version).is_some_and(|v| v > running))
        .cloned()
        .collect()
}

fn numbers(version: &str) -> Option<[u64; 3]> {
    let parts: Option<Vec<u64>> = version.split('.').map(|n| n.parse().ok()).collect();
    parts?.try_into().ok()
}

pub fn server() -> &'static Changelog {
    static SERVER: LazyLock<Changelog> = LazyLock::new(|| {
        serde_json::from_str(include_str!("../changelog.json"))
            .expect("changelog.json is as tools/changelog.sh checks it")
    });
    &SERVER
}
