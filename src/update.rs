//! `zirkular update`: replaces the binary that runs it with the newest build of
//! a channel, restarts the servers' units and goes back to the old binary when
//! the new one does not start (`docs/deploy.md`, "Updating").

use std::fs::{self, File, TryLockError};
use std::io::{ErrorKind, Write};
use std::net::SocketAddr;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

use serde::Serialize;

use crate::error::{Error, Result};
use crate::releases::{self, Channel, Release, Source};

pub mod host;

pub(crate) const UPDATE: &str = "zirkular update";
pub(crate) const COMPOSE_UPDATE: &str = "docker compose pull && docker compose up -d";
/// How long a restarted server has to answer healthy.
const HEALTH_LIMIT: Duration = Duration::from_secs(30);
/// How long it has when it is still not listening after that: it copies and
/// migrates its database before it does (ZIR-343).
const STARTING_LIMIT: Duration = Duration::from_secs(600);
const POLL: Duration = Duration::from_millis(500);
/// How long `--version` of a new binary may take.
const RUN_LIMIT: Duration = Duration::from_secs(30);

/// The build that is running the update, and the file it is.
pub struct Install {
    /// With symlinks resolved.
    pub binary: PathBuf,
    pub version: String,
    pub sha: String,
    /// None for a build from source.
    pub channel: Option<Channel>,
    pub build: Option<u64>,
    pub container: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Unit {
    pub name: String,
    /// A unit of the user's own systemd, not of the system's.
    pub user: bool,
}

/// Who can start a running server again.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Owner {
    Unit(Unit),
    NeedsRoot(Unit),
    ByHand,
}

#[derive(Debug, Clone)]
pub struct Server {
    pub pid: u32,
    /// Where to ask for its health. Port 0 when the command line does not say.
    pub address: SocketAddr,
    pub owner: Owner,
}

#[derive(Debug, Clone, Default)]
pub struct UnitState {
    pub active: String,
    pub sub: String,
    pub main_pid: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Probe {
    /// 200 from `/api/health`, with the build's sha.
    Healthy(String),
    /// Nothing accepts connections there.
    Refused,
    /// It accepted and has not answered yet.
    Busy,
    Unhealthy,
}

/// The machine around the binary: the servers running from it and their units.
#[allow(async_fn_in_trait)]
pub trait Host {
    fn servers(&self, binary: &Path) -> Vec<Server>;
    async fn restart(&self, unit: &Unit) -> std::result::Result<(), String>;
    fn state(&self, unit: &Unit) -> UnitState;
    async fn probe(&self, address: SocketAddr) -> Probe;
    async fn pause(&self, time: Duration);
    /// Time since the host was made.
    fn now(&self) -> Duration;
}

/// What a channel's newest build means for this one.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Verdict {
    Update,
    Newest,
    /// Another channel, whose newest build is behind this one.
    Older,
}

fn verdict(install: &Install, channel: Channel, release: &Release) -> Verdict {
    if release.version == install.version {
        return Verdict::Newest;
    }
    match install.build {
        Some(mine) if release.build > mine => Verdict::Update,
        Some(_) if install.channel == Some(channel) => Verdict::Newest,
        Some(mine) if release.build < mine => Verdict::Older,
        _ => Verdict::Update,
    }
}

/// What `--check` found.
#[derive(Debug, Serialize)]
pub struct Check {
    pub channel: Channel,
    pub current: String,
    /// None when the channel has no build yet.
    pub newest: Option<String>,
    pub update_available: bool,
    pub notes: Option<String>,
    /// What to run to get it.
    #[serde(skip)]
    next: String,
}

impl std::fmt::Display for Check {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let Check {
            channel,
            current,
            next,
            ..
        } = self;
        match &self.newest {
            None => write!(
                f,
                "no release on the {channel} channel yet (you have {current})"
            ),
            Some(newest) if self.update_available => {
                write!(f, "{newest} is out (you have {current})\n→ {next}")?;
                match &self.notes {
                    Some(notes) => write!(f, "\n  {notes}"),
                    None => Ok(()),
                }
            }
            Some(newest) if newest == current => f.write_str(&is_newest(current, *channel)),
            Some(newest) => write!(
                f,
                "✓ nothing newer on the {channel} channel: it has {newest}, you have {current}"
            ),
        }
    }
}

fn is_newest(version: &str, channel: Channel) -> String {
    format!("✓ {version} is the newest on the {channel} channel")
}

fn refused(message: impl Into<String>) -> Error {
    Error::Unprocessable(message.into())
}

fn nothing_changed(why: impl std::fmt::Display) -> Error {
    refused(format!("{why}: nothing changed"))
}

fn channel_of(install: &Install, named: Option<Channel>) -> Result<Channel> {
    named.or(install.channel).ok_or_else(|| {
        refused(
            "this build was made from source, so it has no channel: name one with --channel \
             release (or main)",
        )
    })
}

/// `update` as it has to be typed to reach `channel`.
fn update_args(install: &Install, channel: Channel) -> String {
    if install.channel == Some(channel) {
        "update".into()
    } else {
        format!("update --channel {channel}")
    }
}

pub async fn check(install: &Install, source: &Source, channel: Option<Channel>) -> Result<Check> {
    let channel = channel_of(install, channel)?;
    let release = releases::newest(source, channel).await?;
    let update_available = release
        .as_ref()
        .is_some_and(|r| verdict(install, channel, r) == Verdict::Update);
    Ok(Check {
        channel,
        current: install.version.clone(),
        update_available,
        notes: release.as_ref().and_then(|r| r.notes.clone()),
        newest: release.map(|r| r.version),
        next: if install.container {
            COMPOSE_UPDATE.into()
        } else {
            format!("zirkular {}", update_args(install, channel))
        },
    })
}

/// What an update did, as the lines to print.
pub async fn update<H: Host>(
    install: &Install,
    source: &Source,
    channel: Option<Channel>,
    host: &H,
) -> Result<String> {
    if install.container {
        return Err(refused(format!(
            "this server runs in a container, so update it from outside: {COMPOSE_UPDATE}"
        )));
    }
    let channel = channel_of(install, channel)?;
    let _lock = lock(&install.binary)?;
    let release = releases::newest(source, channel)
        .await?
        .ok_or_else(|| nothing_changed(format!("no release on the {channel} channel yet")))?;
    match verdict(install, channel, &release) {
        Verdict::Update => {}
        Verdict::Newest => return Ok(is_newest(&install.version, channel)),
        Verdict::Older => {
            let next = match channel {
                Channel::Release => "release",
                Channel::Main => "build of main",
            };
            return Err(refused(format!(
                "the {channel} channel is at {}, older than this build ({}): an older binary may \
                 not know your database's schema. The next {next} will be newer.",
                release.version, install.version
            )));
        }
    }
    // Before the swap, while each server's executable is still this file.
    let servers = host.servers(&install.binary);
    refuse_what_needs_root(install, channel, &servers)?;
    still_is(install)?;
    let staged = Staged::beside(install, channel)?;
    let platform = format!("{}-{}", std::env::consts::OS, std::env::consts::ARCH);
    let asset = release.binaries.get(&platform).ok_or_else(|| {
        nothing_changed(format!("{} has no binary for {platform}", release.version))
    })?;
    let bytes = releases::download(source, asset)
        .await
        .map_err(|e| nothing_changed(e.message()))?;
    staged.fill(&bytes)?;
    staged.runs_as(&release.version)?;
    let previous = staged.swap()?;
    restart_or_roll_back(install, &release, channel, &previous, &servers, host).await
}

/// One update of a binary at a time. The lock is on its folder, so there is no
/// lock file to leave behind.
fn lock(binary: &Path) -> Result<File> {
    let folder = folder_of(binary);
    let file = File::open(folder)
        .map_err(|e| nothing_changed(format!("cannot open {}: {e}", folder.display())))?;
    match file.try_lock() {
        Ok(()) => Ok(file),
        Err(TryLockError::WouldBlock) => Err(refused("another update of this binary is running")),
        Err(TryLockError::Error(e)) => Err(nothing_changed(format!(
            "cannot lock {}: {e}",
            folder.display()
        ))),
    }
}

fn folder_of(binary: &Path) -> &Path {
    binary.parent().unwrap_or(Path::new("/"))
}

/// The binary's path with `.suffix` added to its name, and `prefix` before it.
fn beside(binary: &Path, prefix: &str, suffix: &str) -> PathBuf {
    let mut name = std::ffi::OsString::from(prefix);
    name.push(binary.file_name().unwrap_or_default());
    name.push(suffix);
    binary.with_file_name(name)
}

fn refuse_what_needs_root(install: &Install, channel: Channel, servers: &[Server]) -> Result<()> {
    for server in servers {
        if let Owner::NeedsRoot(unit) = &server.owner {
            return Err(refused(format!(
                "the server runs as the system unit {}, which only root can restart: run `sudo {} \
                 {}`",
                unit.name,
                install.binary.display(),
                update_args(install, channel)
            )));
        }
    }
    Ok(())
}

/// Runs `binary --version`, giving up after [`RUN_LIMIT`].
fn version_of(binary: &Path) -> std::result::Result<String, String> {
    let started = Instant::now();
    let mut child = loop {
        let spawned = Command::new(binary)
            .arg("--version")
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn();
        match spawned {
            // Someone still has it open for writing, for a moment.
            Err(e)
                if e.kind() == ErrorKind::ExecutableFileBusy && started.elapsed() < RUN_LIMIT =>
            {
                std::thread::sleep(Duration::from_millis(20));
            }
            result => break result.map_err(|e| e.to_string())?,
        }
    };
    while child.try_wait().map_err(|e| e.to_string())?.is_none() {
        if started.elapsed() > RUN_LIMIT {
            let _ = child.kill();
            let _ = child.wait();
            return Err(format!("no answer in {} s", RUN_LIMIT.as_secs()));
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    let out = child.wait_with_output().map_err(|e| e.to_string())?;
    if !out.status.success() {
        let said = String::from_utf8_lossy(&out.stderr);
        let said = crate::fetch::loggable(said.as_bytes(), 300);
        return Err(format!("{} {said}", out.status).trim_end().to_string());
    }
    Ok(String::from_utf8_lossy(&out.stdout).trim().to_string())
}

fn version_line(version: &str) -> String {
    format!("zirkular {version}")
}

/// Another update, or a hand, may have replaced the file since this process
/// started from it.
fn still_is(install: &Install) -> Result<()> {
    let said = version_of(&install.binary)
        .map_err(|e| nothing_changed(format!("{} does not run: {e}", install.binary.display())))?;
    if said != version_line(&install.version) {
        return Err(nothing_changed(format!(
            "{} is now {said}, not {}, so run the update again",
            install.binary.display(),
            install.version
        )));
    }
    Ok(())
}

/// The new binary next to the old one, removed unless it takes its place.
struct Staged {
    path: PathBuf,
    binary: PathBuf,
}

impl Staged {
    /// Makes the empty file, which is also how a folder that cannot be written
    /// in is found out before anything is downloaded.
    fn beside(install: &Install, channel: Channel) -> Result<Staged> {
        let path = beside(&install.binary, ".", ".new");
        // One left behind by an update that was killed.
        let _ = fs::remove_file(&path);
        match File::create_new(&path) {
            Ok(_) => Ok(Staged {
                path,
                binary: install.binary.clone(),
            }),
            Err(e) => Err(cannot_write(install, channel, &e)),
        }
    }

    /// Writes the binary with the mode and, where allowed, the owner of the
    /// one it replaces.
    fn fill(&self, bytes: &[u8]) -> Result<()> {
        let written = (|| {
            let old = fs::metadata(&self.binary)?;
            let mut file = fs::OpenOptions::new().write(true).open(&self.path)?;
            file.write_all(bytes)?;
            // Only root can give a file away; others already own it or keep
            // their own name on it.
            let _ = std::os::unix::fs::fchown(&file, Some(old.uid()), Some(old.gid()));
            file.set_permissions(fs::Permissions::from_mode(old.mode() & 0o7777))?;
            file.sync_all()
        })();
        written
            .map_err(|e| nothing_changed(format!("could not write {}: {e}", self.path.display())))
    }

    fn runs_as(&self, version: &str) -> Result<()> {
        let failed = match version_of(&self.path) {
            Ok(said) if said == version_line(version) => return Ok(()),
            Ok(said) => format!("it says {said:?}"),
            Err(e) => e,
        };
        Err(nothing_changed(format!(
            "the downloaded {version} does not run here ({failed})"
        )))
    }

    /// Keeps the old binary as `<name>.prev` and puts the new one in its
    /// place. The path holds a whole binary at every step.
    fn swap(self) -> Result<PathBuf> {
        let previous = beside(&self.binary, "", ".prev");
        let swapped = (|| {
            match fs::remove_file(&previous) {
                Err(e) if e.kind() != ErrorKind::NotFound => return Err(e),
                _ => {}
            }
            if fs::hard_link(&self.binary, &previous).is_err() {
                fs::copy(&self.binary, &previous)?;
            }
            fs::rename(&self.path, &self.binary)
        })();
        swapped.map_err(|e| {
            nothing_changed(format!("could not replace {}: {e}", self.binary.display()))
        })?;
        Ok(previous)
    }
}

impl Drop for Staged {
    fn drop(&mut self) {
        // Gone already after a swap.
        let _ = fs::remove_file(&self.path);
    }
}

fn cannot_write(install: &Install, channel: Channel, error: &std::io::Error) -> Error {
    let folder = folder_of(&install.binary);
    let owner = fs::metadata(folder).map(|m| m.uid()).ok();
    let me = fs::metadata("/proc/self").map(|m| m.uid()).ok();
    let args = update_args(install, channel);
    let sudo = format!("run `sudo {} {args}`", install.binary.display());
    let advice = match (owner, me) {
        (Some(0), Some(me)) if me != 0 => format!(": {sudo}"),
        (Some(owner), Some(me)) if owner != me => match user_name(owner) {
            Some(name) => format!(": run the update as {name}, who owns it, or {sudo}"),
            None => format!(": run the update as its owner (uid {owner}), or {sudo}"),
        },
        _ => format!(" ({error})"),
    };
    nothing_changed(format!("cannot write in {}{advice}", folder.display()))
}

fn user_name(uid: u32) -> Option<String> {
    let users = fs::read_to_string("/etc/passwd").ok()?;
    users.lines().find_map(|line| {
        let mut fields = line.split(':');
        let name = fields.next()?;
        (fields.nth(1)? == uid.to_string()).then(|| name.to_string())
    })
}

async fn start<H: Host>(host: &H, unit: &Unit) -> std::result::Result<(), String> {
    host.restart(unit)
        .await
        .map_err(|e| format!("{} would not restart: {e}", unit.name))
}

/// Waits until a restarted unit's server answers healthy with `sha`, or says
/// why it will not.
async fn healthy<H: Host>(
    host: &H,
    unit: &Unit,
    address: SocketAddr,
    sha: &str,
) -> std::result::Result<(), String> {
    let since = host.now();
    let mut process = 0;
    loop {
        let state = host.state(unit);
        // A second main process means the first one died.
        let died = process != 0 && state.main_pid != 0 && state.main_pid != process;
        let stopped = matches!(
            state.active.as_str(),
            "failed" | "inactive" | "deactivating"
        ) || state.sub == "auto-restart";
        if died || stopped {
            return Err(format!("{} stopped", unit.name));
        }
        if state.main_pid != 0 {
            process = state.main_pid;
        }
        let probe = host.probe(address).await;
        if state.active == "active" && probe == Probe::Healthy(sha.to_string()) {
            return Ok(());
        }
        let waited = host.now() - since;
        if waited >= HEALTH_LIMIT {
            // Not answering yet is a server that may still be starting.
            if !matches!(probe, Probe::Refused | Probe::Busy) {
                return Err(format!("not healthy after {} s", HEALTH_LIMIT.as_secs()));
            }
            if waited >= STARTING_LIMIT {
                return Err(format!(
                    "not listening after {} min",
                    STARTING_LIMIT.as_secs() / 60
                ));
            }
        }
        host.pause(POLL).await;
    }
}

/// Restarts the servers that have a unit. If one does not come up, puts the old
/// binary back and restarts those again.
async fn restart_or_roll_back<H: Host>(
    install: &Install,
    release: &Release,
    channel: Channel,
    previous: &Path,
    servers: &[Server],
    host: &H,
) -> Result<String> {
    let mut units: Vec<(&Unit, SocketAddr)> = Vec::new();
    for server in servers {
        if let Owner::Unit(unit) = &server.owner {
            if !units.iter().any(|(u, _)| *u == unit) {
                units.push((unit, server.address));
            }
        }
    }
    for (index, (unit, address)) in units.iter().enumerate() {
        let mut started = start(host, unit).await;
        if started.is_ok() {
            started = healthy(host, unit, *address, &release.sha).await;
        }
        if let Err(why) = started {
            let restarted = &units[..=index];
            return Err(roll_back(install, release, previous, restarted, unit, &why, host).await);
        }
    }
    Ok(updated(install, release, channel, &units, servers))
}

async fn roll_back<H: Host>(
    install: &Install,
    release: &Release,
    previous: &Path,
    units: &[(&Unit, SocketAddr)],
    failed: &Unit,
    why: &str,
    host: &H,
) -> Error {
    let (new, old) = (&release.version, &install.version);
    let journal = if failed.user {
        "journalctl --user -u"
    } else {
        "sudo journalctl -u"
    };
    let log = format!("log: {journal} {}", failed.name);
    if let Err(e) = fs::rename(previous, &install.binary) {
        return refused(format!(
            "{new} did not start ({why}), and {old} could not be put back ({e}): run `mv {} {}` \
             and restart {}.\n{log}",
            previous.display(),
            install.binary.display(),
            failed.name
        ));
    }
    let mut trouble = None;
    let mut waiting = Vec::new();
    for (unit, address) in units {
        match start(host, unit).await {
            Ok(()) => waiting.push((unit, *address)),
            Err(e) => trouble = Some(e),
        }
    }
    for (unit, address) in waiting {
        if let Err(e) = healthy(host, unit, address, &install.sha).await {
            trouble = Some(e);
        }
    }
    refused(match trouble {
        None => format!("{new} did not start ({why}): {old} runs again.\n{log}"),
        Some(trouble) => format!(
            "{new} did not start ({why}). {old} is back in place but is not healthy either \
             ({trouble}).\n{log}"
        ),
    })
}

fn updated(
    install: &Install,
    release: &Release,
    channel: Channel,
    units: &[(&Unit, SocketAddr)],
    servers: &[Server],
) -> String {
    let mut said = format!(
        "✓ Updated {} → {}\n  {channel} channel",
        install.version, release.version
    );
    if !units.is_empty() {
        let ports: Vec<String> = units.iter().map(|(_, a)| a.port().to_string()).collect();
        let many = if ports.len() > 1 { "s" } else { "" };
        said.push_str(&format!(" · healthy on port{many} {}", ports.join(", ")));
    }
    if servers.is_empty() {
        said.push_str("\n→ start it again: zirkular serve");
    }
    for server in servers.iter().filter(|s| s.owner == Owner::ByHand) {
        let port = match server.address.port() {
            0 => String::new(),
            port => format!(" on port {port}"),
        };
        said.push_str(&format!(
            "\n→ restart it by hand: zirkular serve{port} (pid {})",
            server.pid
        ));
    }
    said
}
