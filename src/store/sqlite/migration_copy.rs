//! The copy of a database that is made before a migration changes it, so that
//! the operator can go back to the release that wrote it (`docs/deploy.md`, Data).

use std::fs::{self, DirBuilder, File, OpenOptions, Permissions};
use std::io;
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};

use rusqlite::backup::{Backup, StepResult};
use rusqlite::Connection;

use super::MIGRATIONS;
use crate::error::{Error, Result};

/// The folder of the copies, beside the database.
const BACKUPS_DIR: &str = "backups";
const KEPT: usize = 5;
/// A copy is `<PREFIX><schema>-<time><SUFFIX>`, the time as `STAMP` writes it.
const PREFIX: &str = "zirkular-schema";
const SUFFIX: &str = ".db";
const STAMP: &str = "%Y%m%dT%H%M%S%.3fZ";

/// Holds off every other opening of the database at `path` until dropped, so
/// that one process at a time copies and migrates it.
pub(super) fn lock(path: &Path) -> Result<File> {
    let mut name = path.as_os_str().to_owned();
    name.push(".lock");
    let locked = OpenOptions::new()
        .create(true)
        .truncate(false)
        .write(true)
        .mode(0o600)
        .open(&name)
        .and_then(|file| file.lock().map(|()| file));
    locked.map_err(|e| Error::Internal(format!("cannot lock {}: {e}", Path::new(&name).display())))
}

/// Copies the database to `home/backups` when opening it is about to migrate it.
/// A new database and an up to date one are not copied.
pub(super) fn before_migrating(conn: &Connection, home: &Path) -> Result<()> {
    let schema = schema_of(conn)?;
    if schema == 0 || MIGRATIONS.iter().all(|(version, _)| *version <= schema) {
        return Ok(());
    }
    let dir = home.join(BACKUPS_DIR);
    let now = jiff::Timestamp::now().strftime(STAMP);
    let copy = dir.join(format!("{PREFIX}{schema}-{now}{SUFFIX}"));
    private_dir(&dir)
        .and_then(|()| write_copy(conn, &copy))
        .map_err(|e| {
            Error::Internal(format!(
                "cannot copy the database to {} before migrating it, so nothing was migrated: {e}",
                dir.display()
            ))
        })?;
    tracing::info!(
        "copied the database to {} before migrating it from schema {schema}",
        copy.display()
    );
    prune(&dir, &copy);
    Ok(())
}

/// The newest migration the database has; 0 for one with none.
fn schema_of(conn: &Connection) -> Result<i64> {
    let migrated: bool = conn.query_row(
        "SELECT EXISTS (SELECT 1 FROM sqlite_master WHERE name = 'schema_migrations')",
        [],
        |r| r.get(0),
    )?;
    if !migrated {
        return Ok(0);
    }
    Ok(conn.query_row(
        "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
        [],
        |r| r.get(0),
    )?)
}

fn private_dir(dir: &Path) -> io::Result<()> {
    DirBuilder::new().recursive(true).mode(0o700).create(dir)?;
    fs::set_permissions(dir, Permissions::from_mode(0o700))
}

/// Writes `source` to `path`, which appears whole or not at all.
fn write_copy(source: &Connection, path: &Path) -> io::Result<()> {
    let partial = path.with_extension("db.partial");
    // The database holds password hashes and tokens: only its owner reads a copy.
    OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(&partial)?;
    let made = fill(source, &partial).and_then(|()| fs::rename(&partial, path));
    if made.is_err() {
        let _ = fs::remove_file(&partial);
    }
    made?;
    match path.parent() {
        Some(dir) => File::open(dir)?.sync_all(),
        None => Ok(()),
    }
}

fn fill(source: &Connection, file: &Path) -> io::Result<()> {
    let mut copy = Connection::open(file).map_err(io::Error::other)?;
    {
        let backup = Backup::new(source, &mut copy).map_err(io::Error::other)?;
        // Every page in one step, so that the copy is of one moment.
        let step = backup.step(-1).map_err(io::Error::other)?;
        if step != StepResult::Done {
            return Err(io::Error::other("another process holds the database"));
        }
    }
    // One plain file, with no -wal beside it.
    copy.pragma_update(None, "journal_mode", "DELETE")
        .map_err(io::Error::other)?;
    copy.close().map_err(|(_, e)| io::Error::other(e))?;
    File::open(file)?.sync_all()
}

/// Removes all but the newest copies. Only files named as copies are touched.
fn prune(dir: &Path, made: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    let mut older: Vec<(String, PathBuf)> = entries
        .filter_map(|entry| {
            let entry = entry.ok()?;
            let time = time_of(entry.file_name().to_str()?)?.to_string();
            Some((time, entry.path()))
        })
        .filter(|(_, path)| path != made)
        .collect();
    older.sort();
    let extra = older.len().saturating_sub(KEPT - 1);
    for (_, path) in &older[..extra] {
        if let Err(e) = fs::remove_file(path) {
            tracing::warn!("cannot remove the old copy {}: {e}", path.display());
        }
    }
}

/// The time in the name of a copy; None for every other file.
fn time_of(name: &str) -> Option<&str> {
    let (schema, time) = name
        .strip_prefix(PREFIX)?
        .strip_suffix(SUFFIX)?
        .split_once('-')?;
    let numbered = !schema.is_empty() && schema.bytes().all(|b| b.is_ascii_digit());
    // 20260102T030405.678Z
    let timed = time.len() == 20
        && time.bytes().enumerate().all(|(i, b)| match i {
            8 => b == b'T',
            15 => b == b'.',
            19 => b == b'Z',
            _ => b.is_ascii_digit(),
        });
    (numbered && timed).then_some(time)
}

#[cfg(test)]
mod tests {
    use std::os::unix::fs::PermissionsExt;
    use std::path::{Path, PathBuf};

    use rusqlite::Connection;

    use super::super::{SqliteStore, MIGRATIONS};

    /// A database file in `home` as the release before the newest migration left it.
    fn old_database(home: &Path) -> (PathBuf, i64) {
        let latest = MIGRATIONS.last().unwrap().0;
        let path = home.join("zirkular.db");
        let old = SqliteStore::before_version(latest);
        old.execute(
            "INSERT INTO members (id, kind, name, short, avatar, role, created_at)
             VALUES ('m_old', 'human', 'Ana', 'AN', 'blue', 'member', 1)",
            [],
        )
        .unwrap();
        old.backup("main", &path, None::<fn(rusqlite::backup::Progress)>)
            .unwrap();
        (path, latest - 1)
    }

    fn schema_of(path: &Path) -> i64 {
        Connection::open(path)
            .unwrap()
            .query_row("SELECT MAX(version) FROM schema_migrations", [], |r| {
                r.get(0)
            })
            .unwrap()
    }

    /// The names in `home/backups`, sorted; empty when there is no folder.
    fn backups(home: &Path) -> Vec<String> {
        let Ok(entries) = std::fs::read_dir(home.join("backups")) else {
            return Vec::new();
        };
        let mut names: Vec<String> = entries
            .map(|e| e.unwrap().file_name().into_string().unwrap())
            .collect();
        names.sort();
        names
    }

    fn mode(path: &Path) -> u32 {
        std::fs::metadata(path).unwrap().permissions().mode() & 0o777
    }

    #[test]
    fn an_old_database_is_copied_as_it_was_before_it_migrates() {
        let home = tempfile::tempdir().unwrap();
        let (path, old) = old_database(home.path());

        SqliteStore::open(&path).unwrap();

        assert_eq!(schema_of(&path), old + 1);
        let [name] = &backups(home.path())[..] else {
            panic!("not one copy: {:?}", backups(home.path()));
        };
        assert!(
            name.starts_with(&format!("zirkular-schema{old}-")) && name.ends_with("Z.db"),
            "{name}"
        );
        let dir = home.path().join("backups");
        assert_eq!(mode(&dir), 0o700);
        assert_eq!(mode(&dir.join(name)), 0o600);
        assert_eq!(schema_of(&dir.join(name)), old);
        let ana: String = Connection::open(dir.join(name))
            .unwrap()
            .query_row("SELECT name FROM members WHERE id = 'm_old'", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(ana, "Ana");
    }

    #[test]
    fn nothing_is_copied_when_nothing_migrates() {
        let home = tempfile::tempdir().unwrap();
        let path = home.path().join("zirkular.db");

        SqliteStore::open(&path).unwrap(); // a new database
        SqliteStore::open(&path).unwrap(); // one that is up to date
        SqliteStore::open_in_memory().unwrap();

        assert!(!home.path().join("backups").exists());
    }

    #[test]
    fn without_a_copy_nothing_migrates() {
        let home = tempfile::tempdir().unwrap();
        let (path, old) = old_database(home.path());
        let dir = home.path().join("backups");
        std::fs::write(&dir, "not a folder").unwrap();

        let error = SqliteStore::open(&path).err().expect("it opened");

        assert!(
            error.message().contains(dir.to_str().unwrap()),
            "{}",
            error.message()
        );
        assert!(error.message().contains("nothing was migrated"));
        assert_eq!(schema_of(&path), old);
    }

    #[test]
    fn a_copy_that_fails_half_way_leaves_no_file() {
        let home = tempfile::tempdir().unwrap();
        let (path, _) = old_database(home.path());
        // The final name is taken by a folder, so the last step cannot happen.
        let taken = home.path().join("copy.db");
        std::fs::create_dir_all(taken.join("full")).unwrap();

        let source = Connection::open(&path).unwrap();
        assert!(super::write_copy(&source, &taken).is_err());

        let left: Vec<_> = std::fs::read_dir(home.path())
            .unwrap()
            .map(|e| e.unwrap().file_name().into_string().unwrap())
            .filter(|name| name.starts_with("copy"))
            .collect();
        assert_eq!(left, ["copy.db"]);
    }

    #[test]
    fn the_newest_five_copies_are_kept_and_no_other_file_is_touched() {
        let home = tempfile::tempdir().unwrap();
        let (path, old) = old_database(home.path());
        let dir = home.path().join("backups");
        std::fs::create_dir(&dir).unwrap();
        // Schema 9 sorts after schema 36 by name: age is what the time says.
        let earlier = [
            "zirkular-schema9-20200101T000000.000Z.db",
            "zirkular-schema30-20210101T000000.000Z.db",
            "zirkular-schema31-20220101T000000.000Z.db",
            "zirkular-schema32-20230101T000000.000Z.db",
            "zirkular-schema33-20240101T000000.000Z.db",
            "zirkular-schema34-20250101T000000.000Z.db",
        ];
        let others = [
            "20190101-000000.db",
            "notes.txt",
            "zirkular-schema1-20190101T000000.000Z.db.partial",
            "zirkular-schema1-mine.db",
            "zirkular-schemaX-20190101T000000.000Z.db",
        ];
        for name in earlier.iter().chain(&others) {
            std::fs::write(dir.join(name), "x").unwrap();
        }

        SqliteStore::open(&path).unwrap();

        let kept = backups(home.path());
        let new = format!("zirkular-schema{old}-");
        assert!(kept.iter().any(|name| name.starts_with(&new)), "{kept:?}");
        for name in &earlier[..2] {
            assert!(!kept.contains(&name.to_string()), "{name} stayed");
        }
        for name in earlier[2..].iter().chain(&others) {
            assert!(kept.contains(&name.to_string()), "{name} is gone");
        }
    }

    /// Two processes are two connections and two file locks, as two threads are here.
    #[test]
    fn two_opening_an_old_database_at_once_migrate_and_copy_it_once() {
        for _ in 0..20 {
            let home = tempfile::tempdir().unwrap();
            let (path, _) = old_database(home.path());
            let start = std::sync::Barrier::new(2);
            std::thread::scope(|scope| {
                let open = || {
                    start.wait();
                    SqliteStore::open(&path).map(|_| ())
                };
                let (a, b) = (scope.spawn(open), scope.spawn(open));
                assert_eq!(a.join().unwrap(), Ok(()));
                assert_eq!(b.join().unwrap(), Ok(()));
            });
            assert_eq!(backups(home.path()).len(), 1);
        }
    }
}
