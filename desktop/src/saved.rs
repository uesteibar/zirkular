//! What is kept between runs: the chosen server and the notification switch.

use std::{fs, io, path::Path};

use serde::{Deserialize, Serialize};
use url::Url;

use crate::address::server_origin;

const FILE: &str = "server.json";
const NOTIFY_FILE: &str = "notifications.json";

#[derive(Serialize, Deserialize)]
struct Saved {
    origin: String,
}

#[derive(Serialize, Deserialize)]
struct Notify {
    on: bool,
}

/// The saved server, if there is one the address rules still accept.
pub fn load(dir: &Path) -> Option<Url> {
    let content = fs::read(dir.join(FILE)).ok()?;
    let saved: Saved = serde_json::from_slice(&content).ok()?;
    server_origin(&saved.origin).ok()
}

/// Writes the origin only, in one step so a crash leaves the old file.
pub fn save(dir: &Path, server: &Url) -> io::Result<()> {
    let saved = Saved {
        origin: server.origin().ascii_serialization(),
    };
    write(dir, FILE, &saved)
}

fn write<T: Serialize>(dir: &Path, file: &str, content: &T) -> io::Result<()> {
    fs::create_dir_all(dir)?;
    let next = dir.join(format!("{file}.new"));
    fs::write(&next, serde_json::to_vec(content)?)?;
    fs::rename(next, dir.join(file))
}

/// Whether this computer shows notifications. On until the person turns it off.
pub fn notify(dir: &Path) -> bool {
    fs::read(dir.join(NOTIFY_FILE))
        .ok()
        .and_then(|content| serde_json::from_slice::<Notify>(&content).ok())
        .is_none_or(|saved| saved.on)
}

pub fn save_notify(dir: &Path, on: bool) -> io::Result<()> {
    write(dir, NOTIFY_FILE, &Notify { on })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scratch(name: &str) -> std::path::PathBuf {
        let dir = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("target/test-saved")
            .join(name);
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn keeps_the_origin_between_runs() {
        let dir = scratch("round-trip");
        assert_eq!(load(&dir), None);
        let server = Url::parse("http://localhost:7777/").unwrap();
        save(&dir, &server).unwrap();
        assert_eq!(load(&dir), Some(server));
        let written = fs::read_to_string(dir.join(FILE)).unwrap();
        assert_eq!(written, r#"{"origin":"http://localhost:7777"}"#);
    }

    #[test]
    fn ignores_a_file_it_cannot_trust() {
        let dir = scratch("broken");
        fs::create_dir_all(&dir).unwrap();
        for content in [
            "",
            "nonsense",
            r#"{"origin":"http://zirkular.example.com"}"#,
        ] {
            fs::write(dir.join(FILE), content).unwrap();
            assert_eq!(load(&dir), None, "{content}");
        }
    }

    #[test]
    fn notifications_are_on_until_turned_off() {
        let dir = scratch("notify");
        assert!(notify(&dir));
        save_notify(&dir, false).unwrap();
        assert!(!notify(&dir));
        save_notify(&dir, true).unwrap();
        assert!(notify(&dir));
    }
}
