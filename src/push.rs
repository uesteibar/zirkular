//! Web Push to a human's devices and browsers: what reaches them, when, and how.

pub mod crypto;
pub mod notify;
pub mod payload;
pub mod quiet;
pub mod send;
pub mod stream;
pub mod subscription;

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use crate::error::{Error, Result};
use crypto::Vapid;

pub const BROWSER_PUSH_ID_PREFIX: &str = "pb_";
pub const DEVICE_PUSH_ID_PREFIX: &str = "pd_";

/// What the server signs and sends pushes with.
#[derive(Clone)]
pub struct Push {
    vapid: Arc<Vapid>,
    backoff: Duration,
}

impl Push {
    pub fn new(vapid: Vapid) -> Push {
        Push {
            vapid: Arc::new(vapid),
            backoff: send::BACKOFF,
        }
    }

    /// The same, waiting `backoff` before a second try. Tests shorten it.
    pub fn with_backoff(self, backoff: Duration) -> Push {
        Push { backoff, ..self }
    }

    pub fn vapid(&self) -> &Vapid {
        &self.vapid
    }

    pub fn backoff(&self) -> Duration {
        self.backoff
    }
}

/// The server's VAPID private key, in its home beside the database. It is not
/// in the database, so a copy of prod (pre, a preview) never signs as prod.
pub const VAPID_KEY_FILE: &str = "push-vapid.key";

/// The server's VAPID key pair, made on first use and kept in `home`.
pub fn vapid_in(home: &Path) -> Result<Vapid> {
    let path = home.join(VAPID_KEY_FILE);
    let failed = |e: std::io::Error| {
        Error::Internal(format!(
            "cannot keep the VAPID key in {}: {e}",
            path.display()
        ))
    };
    match std::fs::read_to_string(&path) {
        Ok(saved) => return Vapid::from_secret_b64(&saved),
        Err(e) if e.kind() != std::io::ErrorKind::NotFound => return Err(failed(e)),
        Err(_) => {}
    }
    let vapid = Vapid::generate();
    // Written aside and renamed, so a crash never leaves a half-written key.
    let partial = home.join(format!("{VAPID_KEY_FILE}.partial"));
    write_private(&partial, &format!("{}\n", vapid.secret_b64()))
        .and_then(|()| std::fs::rename(&partial, &path))
        .map_err(failed)?;
    Ok(vapid)
}

fn write_private(path: &Path, text: &str) -> std::io::Result<()> {
    let mut options = std::fs::OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
    let mut file = options.open(path)?;
    std::io::Write::write_all(&mut file, text.as_bytes())?;
    file.sync_all()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_vapid_key_is_made_once_and_kept_in_the_home() {
        let home = tempfile::tempdir().unwrap();

        let first = vapid_in(home.path()).unwrap();
        let again = vapid_in(home.path()).unwrap();

        assert_eq!(again.public_key_b64(), first.public_key_b64());
    }

    #[cfg(unix)]
    #[test]
    fn only_the_server_user_can_read_the_vapid_key() {
        use std::os::unix::fs::PermissionsExt;
        let home = tempfile::tempdir().unwrap();

        vapid_in(home.path()).unwrap();

        let mode = std::fs::metadata(home.path().join(VAPID_KEY_FILE))
            .unwrap()
            .permissions()
            .mode();
        assert_eq!(mode & 0o777, 0o600);
    }
}
