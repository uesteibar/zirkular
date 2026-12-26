//! `zirkular update` against a fake of the channel address. The binary it
//! replaces is a shell script in a temp folder, and the machine around it (its
//! servers and their units) is a fake too.

use std::cell::{Cell, RefCell};
use std::collections::{HashMap, VecDeque};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::SocketAddr;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use zirkular::releases::{Channel, Source};
use zirkular::update::{check, update, Host, Install, Owner, Probe, Server, Unit, UnitState};

const OLD: &str = "0.2.0";
const NEW: &str = "0.3.0";
const MINE: u64 = 100;
const UNIT: &str = "zirkular.service";
const PORT: u16 = 7790;

// --- The fake of the channel address ---

/// Status and body.
type Answers = VecDeque<(u16, Vec<u8>)>;

#[derive(Clone, Default)]
struct Fake {
    /// Path to the answers it gives in turn; the last one stays.
    answers: Arc<Mutex<HashMap<String, Answers>>>,
    asked: Arc<Mutex<Vec<String>>>,
    base: String,
}

impl Fake {
    async fn start() -> Fake {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let fake = Fake {
            base: format!("http://{}", listener.local_addr().unwrap()),
            ..Fake::default()
        };
        let served = fake.clone();
        let app = axum::Router::new().fallback(move |uri: axum::http::Uri| {
            let fake = served.clone();
            async move {
                let path = uri.path().to_string();
                fake.asked.lock().unwrap().push(path.clone());
                let mut answers = fake.answers.lock().unwrap();
                let (status, body) = match answers.get_mut(&path) {
                    Some(queue) if queue.len() > 1 => queue.pop_front().unwrap(),
                    Some(queue) => queue[0].clone(),
                    None => (404, b"Not Found".to_vec()),
                };
                (axum::http::StatusCode::from_u16(status).unwrap(), body)
            }
        });
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        fake
    }

    fn source(&self) -> Source {
        Source::at(&self.base).unwrap()
    }

    fn answer(&self, path: &str, answers: &[(u16, &[u8])]) {
        let queue = answers.iter().map(|(s, b)| (*s, b.to_vec())).collect();
        self.answers.lock().unwrap().insert(path.into(), queue);
    }

    fn asked_for(&self, path: &str) -> usize {
        self.asked
            .lock()
            .unwrap()
            .iter()
            .filter(|p| *p == path)
            .count()
    }

    /// Publishes `binary` as the newest of a channel.
    fn publish(&self, channel: &str, version: &str, build: u64, binary: &[u8]) -> Value {
        let gz = gzip(binary);
        let path = format!("/asset/{version}.gz");
        self.answer(&path, &[(200, &gz)]);
        let file = channel_file(
            channel,
            version,
            build,
            &format!("{}{path}", self.base),
            &gz,
            binary,
        );
        self.publish_file(channel, &file);
        file
    }

    fn publish_file(&self, channel: &str, file: &Value) {
        let body = serde_json::to_vec_pretty(file).unwrap();
        self.answer(&format!("/{channel}.json"), &[(200, &body)]);
    }
}

fn channel_file(
    channel: &str,
    version: &str,
    build: u64,
    url: &str,
    gz: &[u8],
    binary: &[u8],
) -> Value {
    let asset = json!({
        "url": url,
        "sha256": sha256(gz),
        "size": gz.len(),
        "unpacked_sha256": sha256(binary),
    });
    let mut file = json!({
        "channel": channel,
        "version": version,
        "build": build,
        "sha": sha_of(version),
        "commit": "0".repeat(40),
        "built_at": "2026-01-01T12:00:00Z",
        "image": "ghcr.io/acme/zirkular@sha256:00",
        "binaries": { "linux-x86_64": asset.clone(), "linux-aarch64": asset },
    });
    if channel == "release" {
        file["notes"] = json!(format!("https://github.com/acme/notes/{version}"));
    }
    file
}

fn gzip(bytes: &[u8]) -> Vec<u8> {
    let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
    encoder.write_all(bytes).unwrap();
    encoder.finish().unwrap()
}

fn sha256(bytes: &[u8]) -> String {
    Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

fn sha_of(version: &str) -> String {
    sha256(version.as_bytes())[..8].to_string()
}

/// A binary of `version`, as far as an update looks at it.
fn script(version: &str) -> Vec<u8> {
    format!("#!/bin/sh\necho 'zirkular {version}'\n").into_bytes()
}

// --- The install ---

struct Machine {
    dir: tempfile::TempDir,
}

impl Machine {
    fn new() -> Machine {
        let dir = tempfile::tempdir().unwrap();
        let machine = Machine { dir };
        machine.holds(OLD);
        machine.set_mode(&machine.binary(), 0o750);
        machine
    }

    fn set_mode(&self, path: &Path, mode: u32) {
        fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
    }

    fn binary(&self) -> PathBuf {
        self.dir.path().join("zirkular")
    }

    fn install(&self) -> Install {
        Install {
            binary: self.binary(),
            version: OLD.into(),
            sha: sha_of(OLD),
            channel: Some(Channel::Release),
            build: Some(MINE),
            container: false,
        }
    }

    fn holds(&self, version: &str) {
        fs::write(self.binary(), script(version)).unwrap();
    }

    /// The folder holds the binary and nothing an update left behind.
    fn untouched(&self) {
        assert_eq!(fs::read(self.binary()).unwrap(), script(OLD));
        assert_eq!(self.files(), ["zirkular"]);
    }

    fn files(&self) -> Vec<String> {
        let mut names: Vec<String> = fs::read_dir(self.dir.path())
            .unwrap()
            .map(|e| e.unwrap().file_name().into_string().unwrap())
            .collect();
        names.sort();
        names
    }
}

// --- The fake of the servers and their units ---

/// What a restarted unit does with a version.
#[derive(Clone, Copy)]
enum Start {
    Healthy,
    /// The unit is failed at once.
    Exits,
    /// systemd keeps starting it again.
    CrashLoops,
    /// It copies and migrates for this long before it listens.
    ListensAfter(u64),
    NeverListens,
    AnswersUnhealthy,
}

#[derive(Default)]
struct FakeHost {
    servers: Vec<Server>,
    binary: PathBuf,
    /// (unit, version) to what it does; anything else starts healthy.
    starts: HashMap<(String, String), Start>,
    /// Unit to the version it runs, since when and its main process.
    running: RefCell<HashMap<String, (String, Duration, u32)>>,
    restarts: RefCell<Vec<(String, String)>>,
    clock: Cell<Duration>,
}

fn unit(name: &str) -> Unit {
    Unit {
        name: name.into(),
        user: true,
    }
}

fn server(port: u16, owner: Owner) -> Server {
    Server {
        pid: 42,
        address: SocketAddr::from(([127, 0, 0, 1], port)),
        owner,
    }
}

impl FakeHost {
    fn with_unit(machine: &Machine) -> FakeHost {
        FakeHost {
            servers: vec![server(PORT, Owner::Unit(unit(UNIT)))],
            binary: machine.binary(),
            ..FakeHost::default()
        }
    }

    fn start_of(&self, name: &str, version: &str) -> Start {
        let key = (name.to_string(), version.to_string());
        self.starts.get(&key).copied().unwrap_or(Start::Healthy)
    }

    fn does(mut self, name: &str, version: &str, start: Start) -> FakeHost {
        self.starts.insert((name.into(), version.into()), start);
        self
    }

    fn restarted(&self) -> Vec<(String, String)> {
        self.restarts.borrow().clone()
    }
}

impl Host for FakeHost {
    fn servers(&self, binary: &Path) -> Vec<Server> {
        assert_eq!(binary, self.binary);
        self.servers.clone()
    }

    async fn restart(&self, restarted: &Unit) -> Result<(), String> {
        let text = fs::read_to_string(&self.binary).unwrap();
        let version = text.split(['\'', ' ']).rev().nth(1).unwrap().to_string();
        let mut restarts = self.restarts.borrow_mut();
        restarts.push((restarted.name.clone(), version.clone()));
        let process = u32::try_from(restarts.len()).unwrap();
        self.running
            .borrow_mut()
            .insert(restarted.name.clone(), (version, self.now(), process));
        Ok(())
    }

    fn state(&self, asked: &Unit) -> UnitState {
        let running = self.running.borrow();
        let (version, _, process) = &running[&asked.name];
        let (active, sub, main_pid) = match self.start_of(&asked.name, version) {
            Start::Exits => ("failed", "failed", 0),
            Start::CrashLoops => ("activating", "auto-restart", 0),
            _ => ("active", "running", *process),
        };
        UnitState {
            active: active.into(),
            sub: sub.into(),
            main_pid,
        }
    }

    async fn probe(&self, address: SocketAddr) -> Probe {
        let server = self.servers.iter().find(|s| s.address == address).unwrap();
        let Owner::Unit(owner) = &server.owner else {
            panic!("probed a server nobody restarted");
        };
        let running = self.running.borrow();
        let (version, since, _) = &running[&owner.name];
        match self.start_of(&owner.name, version) {
            Start::Healthy => Probe::Healthy(sha_of(version)),
            Start::Exits | Start::CrashLoops | Start::NeverListens => Probe::Refused,
            Start::ListensAfter(seconds) if self.now() - *since < Duration::from_secs(seconds) => {
                Probe::Refused
            }
            Start::ListensAfter(_) => Probe::Healthy(sha_of(version)),
            Start::AnswersUnhealthy => Probe::Unhealthy,
        }
    }

    async fn pause(&self, time: Duration) {
        self.clock.set(self.clock.get() + time);
    }

    fn now(&self) -> Duration {
        self.clock.get()
    }
}

async fn run(fake: &Fake, install: &Install, host: &FakeHost) -> Result<String, String> {
    update(install, &fake.source(), None, host)
        .await
        .map_err(|e| e.message())
}

async fn on_channel(
    fake: &Fake,
    install: &Install,
    host: &FakeHost,
    channel: Channel,
) -> Result<String, String> {
    update(install, &fake.source(), Some(channel), host)
        .await
        .map_err(|e| e.message())
}

/// A machine with a newer release published.
async fn newer() -> (Fake, Machine) {
    let fake = Fake::start().await;
    fake.publish("release", NEW, MINE + 1, &script(NEW));
    (fake, Machine::new())
}

// --- Newer, same, older ---

#[tokio::test]
async fn a_newer_build_replaces_the_binary_and_restarts_its_unit() {
    let (fake, machine) = newer().await;
    let host = FakeHost::with_unit(&machine);

    let said = run(&fake, &machine.install(), &host).await.unwrap();

    assert_eq!(
        said,
        "✓ Updated 0.2.0 → 0.3.0\n  release channel · healthy on port 7790"
    );
    assert_eq!(fs::read(machine.binary()).unwrap(), script(NEW));
    assert_eq!(
        fs::read(machine.dir.path().join("zirkular.prev")).unwrap(),
        script(OLD)
    );
    assert_eq!(machine.files(), ["zirkular", "zirkular.prev"]);
    assert_eq!(
        fs::metadata(machine.binary()).unwrap().mode() & 0o7777,
        0o750
    );
    assert_eq!(host.restarted(), [(UNIT.to_string(), NEW.to_string())]);
}

#[tokio::test]
async fn with_no_running_server_it_says_to_start_it_again() {
    let (fake, machine) = newer().await;
    let host = FakeHost {
        binary: machine.binary(),
        ..FakeHost::default()
    };

    let said = run(&fake, &machine.install(), &host).await.unwrap();

    assert_eq!(
        said,
        "✓ Updated 0.2.0 → 0.3.0\n  release channel\n→ start it again: zirkular serve"
    );
}

#[tokio::test]
async fn a_server_with_no_unit_is_left_running_to_be_restarted_by_hand() {
    let (fake, machine) = newer().await;
    let mut host = FakeHost::with_unit(&machine);
    host.servers = vec![server(PORT, Owner::ByHand)];

    let said = run(&fake, &machine.install(), &host).await.unwrap();

    assert_eq!(
        said,
        "✓ Updated 0.2.0 → 0.3.0\n  release channel\n→ restart it by hand: zirkular serve on port 7790 (pid 42)"
    );
    assert_eq!(host.restarted(), []);
}

#[tokio::test]
async fn the_same_or_an_older_build_of_the_channel_changes_nothing() {
    for (version, build) in [(OLD, MINE), ("0.1.0", MINE - 1)] {
        let fake = Fake::start().await;
        fake.publish("release", version, build, &script(version));
        let machine = Machine::new();
        let host = FakeHost::with_unit(&machine);

        let said = run(&fake, &machine.install(), &host).await.unwrap();

        assert_eq!(said, "✓ 0.2.0 is the newest on the release channel");
        assert_eq!(fake.asked_for(&format!("/asset/{version}.gz")), 0);
        assert_eq!(host.restarted(), []);
        machine.untouched();
    }
}

#[tokio::test]
async fn check_says_what_is_out_and_changes_nothing() {
    let (fake, machine) = newer().await;

    let found = check(&machine.install(), &fake.source(), None)
        .await
        .unwrap();

    assert_eq!(
        found.to_string(),
        "0.3.0 is out (you have 0.2.0)\n→ zirkular update\n  https://github.com/acme/notes/0.3.0"
    );
    assert_eq!(
        serde_json::to_value(&found).unwrap(),
        json!({
            "channel": "release",
            "current": "0.2.0",
            "newest": "0.3.0",
            "update_available": true,
            "notes": "https://github.com/acme/notes/0.3.0",
        })
    );
    machine.untouched();
}

// --- Channels ---

#[tokio::test]
async fn switching_to_a_channel_with_an_older_build_is_refused() {
    let fake = Fake::start().await;
    fake.publish("release", "0.1.0", MINE - 1, &script("0.1.0"));
    let machine = Machine::new();
    let install = Install {
        channel: Some(Channel::Main),
        version: "main-aaaaaaaa".into(),
        ..machine.install()
    };
    let host = FakeHost::with_unit(&machine);

    let refused = on_channel(&fake, &install, &host, Channel::Release)
        .await
        .unwrap_err();
    assert_eq!(
        refused,
        "the release channel is at 0.1.0, older than this build (main-aaaaaaaa): an older binary \
         may not know your database's schema. The next release will be newer."
    );
    machine.untouched();

    let found = check(&install, &fake.source(), Some(Channel::Release))
        .await
        .unwrap();
    assert!(!found.update_available);
    assert_eq!(
        found.to_string(),
        "✓ nothing newer on the release channel: it has 0.1.0, you have main-aaaaaaaa"
    );
}

#[tokio::test]
async fn the_same_build_of_another_channel_can_be_switched_to() {
    let fake = Fake::start().await;
    fake.publish("main", "main-bbbbbbbb", MINE, &script("main-bbbbbbbb"));
    let machine = Machine::new();
    let host = FakeHost::with_unit(&machine);

    let found = check(&machine.install(), &fake.source(), Some(Channel::Main))
        .await
        .unwrap();
    assert_eq!(
        found.to_string(),
        "main-bbbbbbbb is out (you have 0.2.0)\n→ zirkular update --channel main"
    );

    let said = on_channel(&fake, &machine.install(), &host, Channel::Main)
        .await
        .unwrap();
    assert_eq!(
        said,
        "✓ Updated 0.2.0 → main-bbbbbbbb\n  main channel · healthy on port 7790"
    );
}

#[tokio::test]
async fn a_source_build_has_no_channel_until_one_is_named() {
    let (fake, machine) = newer().await;
    let install = Install {
        channel: None,
        version: "source-cccccccc".into(),
        ..machine.install()
    };
    let host = FakeHost::with_unit(&machine);

    let refused = run(&fake, &install, &host).await.unwrap_err();
    assert_eq!(
        refused,
        "this build was made from source, so it has no channel: name one with --channel release \
         (or main)"
    );
    assert!(check(&install, &fake.source(), None).await.is_err());
    machine.untouched();

    machine.holds("source-cccccccc");
    on_channel(&fake, &install, &host, Channel::Release)
        .await
        .unwrap();
    assert_eq!(fs::read(machine.binary()).unwrap(), script(NEW));
}

#[tokio::test]
async fn a_container_is_updated_from_outside() {
    let (fake, machine) = newer().await;
    let install = Install {
        container: true,
        ..machine.install()
    };
    let host = FakeHost::with_unit(&machine);

    let said = run(&fake, &install, &host).await.unwrap_err();
    assert_eq!(
        said,
        "this server runs in a container, so update it from outside: docker compose pull && docker \
         compose up -d"
    );
    assert!(fake.asked.lock().unwrap().is_empty());
    machine.untouched();

    let found = check(&install, &fake.source(), None).await.unwrap();
    assert_eq!(
        found.to_string(),
        "0.3.0 is out (you have 0.2.0)\n→ docker compose pull && docker compose up -d\n  \
         https://github.com/acme/notes/0.3.0"
    );
}

#[tokio::test]
async fn a_channel_with_nothing_published_says_so() {
    let fake = Fake::start().await;
    let machine = Machine::new();
    let install = Install {
        channel: Some(Channel::Main),
        ..machine.install()
    };
    let host = FakeHost::with_unit(&machine);

    let found = check(&install, &fake.source(), Some(Channel::Release))
        .await
        .unwrap();
    assert_eq!(
        found.to_string(),
        "no release on the release channel yet (you have 0.2.0)"
    );
    assert_eq!(serde_json::to_value(&found).unwrap()["newest"], Value::Null);
    let refused = on_channel(&fake, &install, &host, Channel::Release)
        .await
        .unwrap_err();
    assert_eq!(
        refused,
        "no release on the release channel yet: nothing changed"
    );
    machine.untouched();
}

// --- The download ---

#[tokio::test]
async fn a_404_for_a_moment_is_tried_again() {
    let fake = Fake::start().await;
    let file = fake.publish("release", NEW, MINE + 1, &script(NEW));
    let body = serde_json::to_vec(&file).unwrap();
    fake.answer("/release.json", &[(404, b""), (200, &body)]);
    let gz = gzip(&script(NEW));
    fake.answer("/asset/0.3.0.gz", &[(404, b""), (503, b""), (200, &gz)]);
    let machine = Machine::new();

    run(&fake, &machine.install(), &FakeHost::with_unit(&machine))
        .await
        .unwrap();

    assert_eq!(fs::read(machine.binary()).unwrap(), script(NEW));
}

#[tokio::test]
async fn a_download_that_is_not_what_the_channel_file_says_changes_nothing() {
    let gz = gzip(&script(NEW));
    for (field, wrong, served, why) in [
        ("sha256", json!(sha256(b"other")), gz.clone(), "sha256"),
        (
            "unpacked_sha256",
            json!(sha256(b"other")),
            gz.clone(),
            "unpacked_sha256",
        ),
        // Cut short.
        (
            "size",
            json!(gz.len()),
            gz[..gz.len() - 4].to_vec(),
            "short",
        ),
        // Longer than it should be.
        ("size", json!(gz.len() - 4), gz.clone(), "too large"),
    ] {
        let fake = Fake::start().await;
        let mut file = fake.publish("release", NEW, MINE + 1, &script(NEW));
        for arch in ["linux-x86_64", "linux-aarch64"] {
            file["binaries"][arch][field] = wrong.clone();
        }
        fake.publish_file("release", &file);
        fake.answer("/asset/0.3.0.gz", &[(200, &served)]);
        let machine = Machine::new();
        let host = FakeHost::with_unit(&machine);

        let refused = run(&fake, &machine.install(), &host).await.unwrap_err();

        assert!(refused.contains(why), "{why}: {refused}");
        assert!(refused.ends_with("nothing changed"), "{refused}");
        assert_eq!(host.restarted(), []);
        machine.untouched();
    }
}

#[tokio::test]
async fn an_address_outside_the_channel_address_is_not_fetched() {
    let other = Fake::start().await;
    let binary = script(NEW);
    let gz = gzip(&binary);
    other.answer("/asset/0.3.0.gz", &[(200, &gz)]);
    let fake = Fake::start().await;
    let url = format!("{}/asset/0.3.0.gz", other.base);
    fake.publish_file(
        "release",
        &channel_file("release", NEW, MINE + 1, &url, &gz, &binary),
    );
    let machine = Machine::new();

    let refused = run(&fake, &machine.install(), &FakeHost::with_unit(&machine))
        .await
        .unwrap_err();

    assert!(refused.contains("will not download from"), "{refused}");
    assert!(other.asked.lock().unwrap().is_empty());
    machine.untouched();
}

#[tokio::test]
async fn a_folder_it_cannot_write_in_is_said_before_the_download() {
    let (fake, machine) = newer().await;
    machine.set_mode(machine.dir.path(), 0o555);
    // Root writes anywhere: nothing to see then.
    if fs::write(machine.dir.path().join("probe"), "").is_ok() {
        return;
    }
    let host = FakeHost::with_unit(&machine);

    let refused = run(&fake, &machine.install(), &host).await;
    machine.set_mode(machine.dir.path(), 0o755);

    let refused = refused.unwrap_err();
    assert!(
        refused.starts_with(&format!("cannot write in {}", machine.dir.path().display())),
        "{refused}"
    );
    assert_eq!(fake.asked_for("/asset/0.3.0.gz"), 0);
    machine.untouched();
}

#[tokio::test]
async fn a_system_unit_needs_root_before_anything_is_downloaded() {
    let (fake, machine) = newer().await;
    let mut host = FakeHost::with_unit(&machine);
    host.servers = vec![server(
        PORT,
        Owner::NeedsRoot(Unit {
            name: UNIT.into(),
            user: false,
        }),
    )];

    let refused = run(&fake, &machine.install(), &host).await.unwrap_err();

    assert_eq!(
        refused,
        format!(
            "the server runs as the system unit zirkular.service, which only root can restart: run \
             `sudo {} update`",
            machine.binary().display()
        )
    );
    assert_eq!(fake.asked_for("/asset/0.3.0.gz"), 0);
    machine.untouched();
}

#[tokio::test]
async fn a_new_binary_that_does_not_run_is_not_put_in_place() {
    for binary in [
        b"#!/bin/sh\nexit 3\n".to_vec(),
        b"not a program".to_vec(),
        script("9.9.9"),
    ] {
        let fake = Fake::start().await;
        fake.publish("release", NEW, MINE + 1, &binary);
        let machine = Machine::new();
        let host = FakeHost::with_unit(&machine);

        let refused = run(&fake, &machine.install(), &host).await.unwrap_err();

        assert!(refused.contains("nothing changed"), "{refused}");
        assert_eq!(host.restarted(), []);
        machine.untouched();
    }
}

#[tokio::test]
async fn the_second_of_two_updates_at_once_refuses() {
    let (fake, machine) = newer().await;
    let running = fs::File::open(machine.dir.path()).unwrap();
    running.lock().unwrap();

    let refused = run(&fake, &machine.install(), &FakeHost::with_unit(&machine))
        .await
        .unwrap_err();

    assert_eq!(refused, "another update of this binary is running");
    machine.untouched();
}

#[tokio::test]
async fn a_binary_that_changed_since_the_update_started_is_left_alone() {
    let (fake, machine) = newer().await;
    fs::write(machine.binary(), script("0.2.5")).unwrap();

    let refused = run(&fake, &machine.install(), &FakeHost::with_unit(&machine))
        .await
        .unwrap_err();

    assert!(refused.contains("is now zirkular 0.2.5"), "{refused}");
    assert_eq!(fs::read(machine.binary()).unwrap(), script("0.2.5"));
}

// --- The restart and the rollback ---

fn restarts(of: &[(&str, &str)]) -> Vec<(String, String)> {
    of.iter()
        .map(|(u, v)| (u.to_string(), v.to_string()))
        .collect()
}

#[tokio::test]
async fn a_build_that_does_not_start_is_rolled_back() {
    for (start, why, within) in [
        (Start::Exits, "zirkular.service stopped", 2),
        (Start::CrashLoops, "zirkular.service stopped", 2),
        (Start::AnswersUnhealthy, "not healthy after 30 s", 31),
        (Start::NeverListens, "not listening after 10 min", 601),
    ] {
        let (fake, machine) = newer().await;
        let host = FakeHost::with_unit(&machine).does(UNIT, NEW, start);

        let said = run(&fake, &machine.install(), &host).await.unwrap_err();

        assert_eq!(
            said,
            format!(
                "0.3.0 did not start ({why}): 0.2.0 runs again.\nlog: journalctl --user -u \
                 zirkular.service"
            )
        );
        assert_eq!(host.restarted(), restarts(&[(UNIT, NEW), (UNIT, OLD)]));
        assert!(host.now() <= Duration::from_secs(within), "{why}");
        machine.untouched();
    }
}

#[tokio::test]
async fn a_server_that_is_still_starting_is_waited_for() {
    let (fake, machine) = newer().await;
    let host = FakeHost::with_unit(&machine).does(UNIT, NEW, Start::ListensAfter(240));

    run(&fake, &machine.install(), &host).await.unwrap();

    assert_eq!(fs::read(machine.binary()).unwrap(), script(NEW));
    assert_eq!(host.restarted(), restarts(&[(UNIT, NEW)]));
}

#[tokio::test]
async fn every_unit_of_the_binary_is_restarted_and_one_that_fails_takes_them_all_back() {
    let (fake, machine) = newer().await;
    let mut host = FakeHost::with_unit(&machine);
    host.servers
        .push(server(7801, Owner::Unit(unit("second.service"))));

    let said = run(&fake, &machine.install(), &host).await.unwrap();
    assert_eq!(
        said,
        "✓ Updated 0.2.0 → 0.3.0\n  release channel · healthy on ports 7790, 7801"
    );

    let (fake, machine) = newer().await;
    let mut host = FakeHost::with_unit(&machine).does("second.service", NEW, Start::Exits);
    host.servers
        .push(server(7801, Owner::Unit(unit("second.service"))));

    let said = run(&fake, &machine.install(), &host).await.unwrap_err();

    assert!(said.starts_with("0.3.0 did not start"), "{said}");
    assert_eq!(
        host.restarted(),
        restarts(&[
            (UNIT, NEW),
            ("second.service", NEW),
            (UNIT, OLD),
            ("second.service", OLD),
        ])
    );
    machine.untouched();
}

#[tokio::test]
async fn an_old_version_that_is_not_healthy_again_is_said() {
    let (fake, machine) = newer().await;
    let host = FakeHost::with_unit(&machine)
        .does(UNIT, NEW, Start::Exits)
        .does(UNIT, OLD, Start::Exits);

    let said = run(&fake, &machine.install(), &host).await.unwrap_err();

    assert!(
        said.contains("0.2.0 is back in place but is not healthy either"),
        "{said}"
    );
    machine.untouched();
}

// --- The command itself ---

/// A copy of the test build, so that an update may replace it.
fn copy_of_the_binary(dir: &Path) -> PathBuf {
    let binary = dir.join("zirkular");
    fs::copy(env!("CARGO_BIN_EXE_zirkular"), &binary).unwrap();
    binary
}

fn command(binary: &Path, releases: &str) -> Command {
    let mut command = Command::new(binary);
    command
        .env("ZIRKULAR_DEV_RELEASES", releases)
        .env_remove("ZIRKULAR_CONTAINER")
        .env_remove("ZIRKULAR_HOME");
    command
}

/// Runs a binary that was just written, which a fork elsewhere in this process
/// can hold open for a moment.
fn output(command: &mut Command) -> std::process::Output {
    for _ in 0..50 {
        match command.output() {
            Err(e) if e.kind() == std::io::ErrorKind::ExecutableFileBusy => {
                std::thread::sleep(Duration::from_millis(20));
            }
            result => return result.unwrap(),
        }
    }
    panic!("the binary stayed busy");
}

#[tokio::test(flavor = "multi_thread")]
async fn the_command_checks_a_channel_and_refuses_what_it_cannot_do() {
    let fake = Fake::start().await;
    fake.publish("main", "main-dddddddd", u64::from(u32::MAX), &script("x"));
    let binary = Path::new(env!("CARGO_BIN_EXE_zirkular"));
    let said = |args: &[&str], container: &str| {
        let out = output(
            command(binary, &fake.base)
                .args(args)
                .env("ZIRKULAR_CONTAINER", container),
        );
        let text = |bytes| String::from_utf8(bytes).unwrap();
        (out.status.code(), text(out.stdout), text(out.stderr))
    };

    let (code, out, _) = said(&["update", "--check", "--channel", "main", "--json"], "");
    assert_eq!(code, Some(0));
    let found: Value = serde_json::from_str(&out).unwrap();
    assert_eq!(found["newest"], "main-dddddddd");
    assert_eq!(found["update_available"], true);

    let (code, _, err) = said(&["update"], "");
    assert_eq!(code, Some(1));
    assert!(
        err.starts_with("error: this build was made from source"),
        "{err}"
    );

    let (code, _, err) = said(&["update"], "1");
    assert_eq!(code, Some(1));
    assert!(err.contains("docker compose pull"), "{err}");

    // `--json` is for `--check`.
    assert_eq!(said(&["update", "--json"], "").0, Some(2));
}

#[tokio::test(flavor = "multi_thread")]
async fn a_server_started_by_hand_is_found_and_not_killed() {
    let dir = tempfile::tempdir().unwrap();
    let binary = copy_of_the_binary(dir.path());
    let home = dir.path().join("home");
    let fake = Fake::start().await;
    let new = script("main-eeeeeeee");
    fake.publish("main", "main-eeeeeeee", u64::from(u32::MAX), &new);

    let mut server = loop {
        let spawned = command(&binary, &fake.base)
            .arg("--home")
            .arg(&home)
            .args(["serve", "--init", "--port", "0"])
            .stdout(Stdio::piped())
            .spawn();
        match spawned {
            Err(e) if e.kind() == std::io::ErrorKind::ExecutableFileBusy => {
                std::thread::sleep(Duration::from_millis(20));
            }
            result => break result.unwrap(),
        }
    };
    let mut lines = BufReader::new(server.stdout.take().unwrap()).lines();
    let address = lines
        .by_ref()
        .map(Result::unwrap)
        .find_map(|l| l.strip_prefix("listening on http://").map(str::to_string))
        .unwrap();

    let out = output(command(&binary, &fake.base).args(["update", "--channel", "main"]));
    let said = String::from_utf8(out.stdout).unwrap();
    let mut health = String::new();
    let mut stream = std::net::TcpStream::connect(&address).unwrap();
    write!(
        stream,
        "GET /api/health HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"
    )
    .unwrap();
    stream.read_to_string(&mut health).unwrap();
    server.kill().unwrap();
    server.wait().unwrap();

    assert_eq!(out.status.code(), Some(0), "{said}");
    assert!(
        said.ends_with(&format!(
            "→ restart it by hand: zirkular serve (pid {})\n",
            server.id()
        )),
        "{said}"
    );
    assert!(health.starts_with("HTTP/1.1 200"), "{health}");
    assert_eq!(fs::read(&binary).unwrap(), new);
}
