//! The picture of who wrote, as the page drew it, kept as a file for as long as
//! its notification is up. Nothing in it is trusted: what is not a small PNG is
//! dropped, and the notification shows without it.

use std::{
    fs,
    io::{self, Write},
    os::unix::fs::{DirBuilderExt, OpenOptionsExt},
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

use base64::{engine::general_purpose::STANDARD, Engine};

const PREFIX: &str = "data:image/png;base64,";
const MAX_BYTES: usize = 256 * 1024;
/// A small file can still decode to a huge image.
const MAX_SIDE: u32 = 1024;
const SIGNATURE: &[u8] = b"\x89PNG\r\n\x1a\n";
/// The signature, then the length and name of the first chunk, then its width and height.
const WIDTH_AT: usize = 16;
const HEIGHT_AT: usize = 20;
const HEADER: [u8; 4] = *b"IHDR";

/// A file that goes when this does.
#[derive(Debug, PartialEq, Eq)]
pub struct Picture(PathBuf);

impl Picture {
    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for Picture {
    fn drop(&mut self) {
        // macOS has moved an attached file into its own store by now.
        let _ = fs::remove_file(&self.0);
    }
}

/// The bytes of a `data:` URI that holds a PNG of a sensible size.
fn png(uri: &str) -> Option<Vec<u8>> {
    let encoded = uri.strip_prefix(PREFIX)?;
    if encoded.len() > MAX_BYTES.div_ceil(3) * 4 {
        return None;
    }
    let bytes = STANDARD.decode(encoded).ok()?;
    let side = |at: usize| Some(u32::from_be_bytes(bytes.get(at..at + 4)?.try_into().ok()?));
    let fits = |side: u32| (1..=MAX_SIDE).contains(&side);
    (bytes.len() <= MAX_BYTES
        && bytes.starts_with(SIGNATURE)
        && bytes.get(12..WIDTH_AT)? == HEADER
        && fits(side(WIDTH_AT)?)
        && fits(side(HEIGHT_AT)?))
    .then_some(bytes)
}

/// Writes the picture in `uri` to a new file in `dir`, for this user's eyes only.
/// A new name each time: a service may keep what it read under the old one.
pub fn save(dir: &Path, uri: &str) -> Option<Picture> {
    static NEXT: AtomicU64 = AtomicU64::new(0);
    let bytes = png(uri)?;
    let name = format!(
        "{}-{}.png",
        std::process::id(),
        NEXT.fetch_add(1, Ordering::Relaxed)
    );
    write(dir, &dir.join(name), &bytes)
        .map_err(|e| eprintln!("notifications: cannot keep a picture: {e}"))
        .ok()
}

fn write(dir: &Path, path: &Path, bytes: &[u8]) -> io::Result<Picture> {
    fs::DirBuilder::new()
        .recursive(true)
        .mode(0o700)
        .create(dir)?;
    let mut file = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(path)?;
    // Held from here, so that half a file goes too.
    let picture = Picture(path.to_path_buf());
    file.write_all(bytes)?;
    Ok(picture)
}

/// Removes what an earlier run left in `dir`.
pub fn sweep(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let _ = fs::remove_file(entry.path());
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;

    /// The header of a PNG of this size: as much as is checked.
    pub fn uri(width: u32, height: u32, padding: usize) -> String {
        let mut bytes = SIGNATURE.to_vec();
        bytes.extend(13u32.to_be_bytes());
        bytes.extend(HEADER);
        bytes.extend(width.to_be_bytes());
        bytes.extend(height.to_be_bytes());
        bytes.resize(bytes.len() + padding, 0);
        format!("{PREFIX}{}", STANDARD.encode(bytes))
    }

    /// A folder of this test's own, under `target/`.
    pub fn folder(name: &str) -> PathBuf {
        let dir = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("target/test-pictures")
            .join(name);
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    fn files(dir: &Path) -> usize {
        fs::read_dir(dir).map_or(0, |entries| entries.count())
    }

    #[test]
    fn keeps_a_png_in_a_new_private_file_until_dropped() {
        let dir = folder("keeps");
        let first = save(&dir, &uri(192, 192, 0)).unwrap();
        let second = save(&dir, &uri(192, 192, 0)).unwrap();
        assert_ne!(first.path(), second.path());
        let mode = |path: &Path| fs::metadata(path).unwrap().permissions().mode() & 0o777;
        assert_eq!((mode(&dir), mode(first.path())), (0o700, 0o600));
        drop(first);
        assert_eq!(files(&dir), 1);
    }

    #[test]
    fn writes_nothing_for_what_is_not_a_small_png() {
        let dir = folder("refuses");
        for bad in [
            String::new(),
            "/etc/passwd".into(),
            "data:image/jpeg;base64,/9j/".into(),
            format!("{PREFIX}not base64!"),
            format!("{PREFIX}{}", STANDARD.encode("GIF89a, not a PNG at all")),
            format!("{PREFIX}{}", STANDARD.encode(SIGNATURE)),
            uri(0, 192, 0),
            uri(192, 100_000, 0),
            uri(192, 192, MAX_BYTES),
        ] {
            assert_eq!(save(&dir, &bad), None, "{}", &bad[..bad.len().min(40)]);
        }
        assert_eq!(files(&dir), 0);
    }

    #[test]
    fn a_folder_that_cannot_be_made_costs_only_the_picture() {
        let dir = folder("blocked");
        fs::create_dir_all(dir.parent().unwrap()).unwrap();
        fs::write(&dir, "a file in the way").unwrap();
        assert_eq!(save(&dir, &uri(192, 192, 0)), None);
        fs::remove_file(dir).unwrap();
    }

    #[test]
    fn sweeps_what_an_earlier_run_left() {
        let dir = folder("sweeps");
        std::mem::forget(save(&dir, &uri(192, 192, 0)).unwrap());
        sweep(&dir);
        assert_eq!(files(&dir), 0);
        sweep(&folder("never-made"));
    }
}
