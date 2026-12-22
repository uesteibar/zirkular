//! Where a downloaded file goes.

use std::path::{Path, PathBuf};

/// The folder under home for a system that names no download folder.
const FALLBACK_FOLDER: &str = "Downloads";

/// `proposed` is where the webview would put the file. `system` is the download
/// folder the system names; without one, the webview proposes a file in the
/// folder the app was started from.
pub fn destination(
    proposed: &Path,
    system: Option<&Path>,
    home: &Path,
    taken: impl Fn(&Path) -> bool,
) -> PathBuf {
    let name = match (system, proposed.file_name()) {
        (None, Some(name)) => name.to_string_lossy(),
        _ => return proposed.to_path_buf(),
    };
    let folder = home.join(FALLBACK_FOLDER);
    // Numbered before the extensions, as the webview does: `site (1).tar.gz`.
    let (stem, extensions) = name.split_at(name.find('.').unwrap_or(name.len()));
    let mut path = folder.join(&*name);
    let mut copy = 0;
    while taken(&path) {
        copy += 1;
        path = folder.join(format!("{stem} ({copy}){extensions}"));
    }
    path
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_download_never_lands_where_the_app_was_started() {
        let home = Path::new("/home/ada");
        let named = Path::new("/data/incoming");
        let free = |_: &Path| false;

        let kept = named.join("notes.pdf");
        assert_eq!(destination(&kept, Some(named), home, free), kept);

        let started_from = Path::new("/notes.pdf");
        assert_eq!(
            destination(started_from, None, home, free),
            home.join("Downloads/notes.pdf")
        );

        let taken = [
            home.join("Downloads/site.tar.gz"),
            home.join("Downloads/site (1).tar.gz"),
        ];
        assert_eq!(
            destination(Path::new("/site.tar.gz"), None, home, |path| taken
                .iter()
                .any(|t| t == path)),
            home.join("Downloads/site (2).tar.gz")
        );
    }
}
