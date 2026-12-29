//! The operator CLI, run as a real process.

use std::io::{BufRead, BufReader, Read, Write};
use std::process::{Command, Output, Stdio};

use serde_json::Value;
use zirkular::store::Store;

fn zirkular(home: &std::path::Path, args: &[&str], stdin: Option<&str>) -> Output {
    zirkular_at(None, home, args, stdin)
}

/// The same, with `ZIRKULAR_PUBLIC_URL` as said.
fn zirkular_at(
    public_url: Option<&str>,
    home: &std::path::Path,
    args: &[&str],
    stdin: Option<&str>,
) -> Output {
    let mut command = Command::new(env!("CARGO_BIN_EXE_zirkular"));
    command.env_remove("ZIRKULAR_PUBLIC_URL");
    command.envs(public_url.map(|url| ("ZIRKULAR_PUBLIC_URL", url)));
    let mut child = command
        .arg("--home")
        .arg(home)
        .args(args)
        .env_remove("ZIRKULAR_HOME")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child
        .stdin
        .take()
        .unwrap()
        .write_all(stdin.unwrap_or("").as_bytes())
        .unwrap();
    child.wait_with_output().unwrap()
}

#[test]
fn init_then_create_a_user_then_doctor_reports_the_state() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path().join("home");

    assert_eq!(zirkular(&home, &["init"], None).status.code(), Some(0));
    let created = zirkular(
        &home,
        &[
            "user",
            "create",
            "--email",
            "u@example.com",
            "--name",
            "Unai Esteibar",
            "--json",
        ],
        Some("a long password\n"),
    );
    assert_eq!(
        created.status.code(),
        Some(0),
        "{}",
        String::from_utf8_lossy(&created.stderr)
    );
    let member: Value = serde_json::from_slice(&created.stdout).unwrap();
    assert_eq!(member["email"], "u@example.com");
    assert_eq!(member["role"], "Member");

    let doctor = zirkular(&home, &["doctor", "--json"], None);
    assert_eq!(doctor.status.code(), Some(0));
    let report: Value = serde_json::from_slice(&doctor.stdout).unwrap();
    // The first workspace, the member, their membership and personal project.
    assert_eq!(
        (report["events"].as_i64(), report["members"].as_i64()),
        (Some(4), Some(1))
    );
    assert_eq!(report["problems"].as_array().unwrap().len(), 0);
}

#[test]
fn creating_a_user_ends_by_saying_where_to_connect_an_agent() {
    let dir = tempfile::tempdir().unwrap();
    zirkular(dir.path(), &["init"], None);
    for (public_url, email, end) in [
        (
            Some("https://tracker.example.com/"),
            "ana@example.com",
            "connect an agent: open https://tracker.example.com/connect",
        ),
        (
            None,
            "bo@example.com",
            "connect an agent: open /connect in the web app",
        ),
    ] {
        let args = ["user", "create", "--email", email, "--name", "Someone"];
        let created = zirkular_at(public_url, dir.path(), &args, Some("a long password\n"));

        let said = String::from_utf8(created.stdout).unwrap();
        assert_eq!(said.lines().last(), Some(end), "{said}");
    }
}

#[test]
fn a_short_password_or_a_duplicate_email_exits_1_and_creates_nothing() {
    let dir = tempfile::tempdir().unwrap();
    zirkular(dir.path(), &["init"], None);
    let create = |password: &str| {
        zirkular(
            dir.path(),
            &[
                "user",
                "create",
                "--email",
                "u@example.com",
                "--name",
                "Unai",
            ],
            Some(password),
        )
    };
    assert_eq!(create("short\n").status.code(), Some(1));
    assert_eq!(create("a long password\n").status.code(), Some(0));
    assert_eq!(create("a long password\n").status.code(), Some(1));
    let report: Value =
        serde_json::from_slice(&zirkular(dir.path(), &["doctor", "--json"], None).stdout).unwrap();
    assert_eq!(report["members"], 1);
}

#[test]
fn doctor_and_serve_on_an_uninitialized_home_exit_1() {
    let dir = tempfile::tempdir().unwrap();
    let empty = dir.path().join("nothing");
    assert_eq!(zirkular(&empty, &["doctor"], None).status.code(), Some(1));
    assert_eq!(
        zirkular(dir.path(), &["serve", "--port", "0"], None)
            .status
            .code(),
        Some(1)
    );
}

/// Runs `serve` until it listens, then stops it. False when it exits instead.
fn starts_serving(home: &std::path::Path, args: &[&str]) -> bool {
    let mut server = Command::new(env!("CARGO_BIN_EXE_zirkular"))
        .arg("--home")
        .arg(home)
        .args(["serve", "--port", "0"])
        .args(args)
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let listening = BufReader::new(server.stdout.take().unwrap())
        .lines()
        .any(|line| line.is_ok_and(|l| l.starts_with("listening on ")));
    let _ = server.kill();
    server.wait().unwrap();
    listening
}

#[test]
fn serve_with_init_creates_a_missing_database_and_keeps_an_existing_one() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path().join("not/there/yet");
    assert!(!starts_serving(&home, &[]));
    assert!(
        !home.exists(),
        "a typo in --home must not make an empty board"
    );

    assert!(starts_serving(&home, &["--init"]));
    let created = zirkular(
        &home,
        &["user", "create", "--email", "a@acme.test", "--name", "Ana"],
        Some("a long password\n"),
    );
    assert_eq!(created.status.code(), Some(0));

    assert!(starts_serving(&home, &["--init"]));
    let report: Value =
        serde_json::from_slice(&zirkular(&home, &["doctor", "--json"], None).stdout).unwrap();
    assert_eq!(report["members"], 1);
}

#[test]
fn bad_usage_exits_2() {
    let dir = tempfile::tempdir().unwrap();
    assert_eq!(
        zirkular(dir.path(), &["user", "create"], None)
            .status
            .code(),
        Some(2)
    );
    assert_eq!(
        zirkular(dir.path(), &["frobnicate"], None).status.code(),
        Some(2)
    );
}

#[test]
fn seed_demo_fills_an_empty_database_once_and_prints_tokens_as_json() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path().join("home");
    zirkular(&home, &["init"], None);

    assert_eq!(zirkular(&home, &["seed"], None).status.code(), Some(2));

    let seeded = zirkular(&home, &["seed", "--demo", "--json"], None);
    assert_eq!(seeded.status.code(), Some(0));
    let report: Value = serde_json::from_slice(&seeded.stdout).unwrap();
    let members = report["members"].as_array().unwrap();
    assert_eq!(report["issues"], 25);
    assert_eq!(members.iter().filter(|m| m["token"].is_string()).count(), 3);

    assert_eq!(
        zirkular(&home, &["seed", "--demo"], None).status.code(),
        Some(1)
    );
}

#[test]
fn invite_and_connect_code_make_one_time_codes_for_the_operator() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path().join("home");
    assert_eq!(zirkular(&home, &["init"], None).status.code(), Some(0));

    let invite = zirkular(
        &home,
        &["invite", "--json", "--url", "https://z.example/"],
        None,
    );
    assert_eq!(invite.status.code(), Some(0));
    let invite: Value = serde_json::from_slice(&invite.stdout).unwrap();
    let code = invite["code"].as_str().unwrap();
    assert_eq!(invite["url"], format!("https://z.example/invite/{code}"));

    let store = zirkular::store::SqliteStore::open(&home.join("zirkular.db")).unwrap();
    let status = zirkular::access::invite_status(&store, code, zirkular::now_ms()).unwrap();
    assert!(status.valid);
    assert!(status.invited_by.is_none());

    let connect = zirkular(&home, &["connect-code", "--json"], None);
    assert_eq!(connect.status.code(), Some(0));
    let connect: Value = serde_json::from_slice(&connect.stdout).unwrap();
    let zirkular::access::Connected {
        token: agent,
        member,
        ..
    } = zirkular::access::connect(
        &store,
        connect["code"].as_str().unwrap(),
        "Forge",
        "orbit",
        None,
    )
    .unwrap();
    assert!(agent.starts_with("zkt_"));
    assert_eq!(member.name, "Forge");
}

/// `zirkular ... --json`, which must work, and what it printed.
fn answer(home: &std::path::Path, args: &[&str], stdin: Option<&str>) -> Value {
    let out = zirkular(home, &[args, &["--json"]].concat(), stdin);
    let err = String::from_utf8_lossy(&out.stderr);
    assert_eq!(out.status.code(), Some(0), "{args:?}: {err}");
    serde_json::from_slice(&out.stdout).unwrap()
}

fn create_user(home: &std::path::Path, name: &str, more: &[&str]) -> Value {
    let email = format!("{}@example.com", name.to_lowercase());
    let args = ["user", "create", "--email", &email, "--name", name];
    answer(home, &[&args, more].concat(), Some("a long password\n"))
}

#[test]
fn a_human_the_operator_creates_has_a_workspace_of_their_own_unless_one_is_named() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path();
    zirkular(home, &["init"], None);
    let created = [
        // The first human of an instance takes the workspace it starts with.
        ("Ana", vec![], "zirkular", "owner"),
        ("Bo", vec![], "bo", "owner"),
        ("Cy", vec!["--workspace", "zirkular"], "zirkular", "member"),
    ];
    for (name, more, slug, role) in created {
        let member = create_user(home, name, &more);
        let store = zirkular::store::SqliteStore::open(&home.join("zirkular.db")).unwrap();
        let mine = store.workspaces_of(member["id"].as_str().unwrap()).unwrap();
        let mine: Vec<_> = (mine.iter())
            .map(|w| (w.slug.as_str(), w.role.as_str()))
            .collect();
        assert_eq!(mine, [(slug, role)], "{name}");
    }
}

#[test]
fn the_operator_ends_an_account_by_id_or_email_and_never_the_last_owners() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path();
    zirkular(home, &["init"], None);
    create_user(home, "Ana", &[]);
    let there = ["--workspace", "zirkular"];
    let bo = create_user(home, "Bo", &there);
    create_user(home, "Cy", &there);

    let ended = answer(home, &["end-account", bo["id"].as_str().unwrap()], None);
    assert_eq!(ended["id"], bo["id"]);
    assert!(ended["revoked_at"].is_i64(), "{ended}");
    let ended = answer(home, &["end-account", "CY@example.com"], None);
    assert!(ended["revoked_at"].is_i64(), "{ended}");

    for (who, why) in [("ana@example.com", "owner"), ("nobody", "not found")] {
        let refused = zirkular(home, &["end-account", who], None);
        assert_eq!(refused.status.code(), Some(1));
        let said = String::from_utf8_lossy(&refused.stderr);
        assert!(said.contains(why), "{who}: {said}");
    }
}

#[test]
fn the_operator_deletes_a_persons_own_workspace_and_then_ends_their_account() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path();
    zirkular(home, &["init"], None);
    create_user(home, "Ana", &[]);
    create_user(home, "Bo", &[]);
    let refused = zirkular(home, &["end-account", "bo@example.com"], None);
    assert_eq!(refused.status.code(), Some(1));
    let said = String::from_utf8_lossy(&refused.stderr);
    assert!(said.contains("Bo (bo)"), "{said}");

    let deleted = answer(home, &["delete-workspace", "bo"], None);
    assert_eq!(deleted["slug"], "bo");
    assert!(deleted["deleted_at"].is_i64(), "{deleted}");
    let ended = answer(home, &["end-account", "bo@example.com"], None);
    assert!(ended["revoked_at"].is_i64(), "{ended}");

    let again = zirkular(home, &["delete-workspace", "bo"], None);
    assert_eq!(again.status.code(), Some(1));
}

#[test]
fn without_a_workspace_left_the_first_human_gets_one_of_their_own() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path();
    zirkular(home, &["init"], None);
    answer(home, &["delete-workspace", "zirkular"], None);
    let ana = create_user(home, "Ana", &[]);
    let store = zirkular::store::SqliteStore::open(&home.join("zirkular.db")).unwrap();
    let mine = store.workspaces_of(ana["id"].as_str().unwrap()).unwrap();
    assert_eq!(mine.len(), 1);
    assert_eq!(mine[0].slug, "ana");
    assert_eq!(mine[0].role.as_str(), "owner");
}

#[test]
fn the_operator_names_the_workspace_a_code_or_a_user_is_for() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path();
    zirkular(home, &["init"], None);
    create_user(home, "Ana", &["--workspace", "zirkular"]);
    answer(home, &["invite", "--workspace", "zirkular"], None);
    answer(home, &["connect-code", "--workspace", "zirkular"], None);
    for args in [
        &["invite", "--workspace", "nope"][..],
        &["connect-code", "--workspace", "nope"],
    ] {
        let refused = zirkular(home, args, None);
        assert_eq!(refused.status.code(), Some(1), "{args:?}");
        let said = String::from_utf8_lossy(&refused.stderr);
        assert!(said.contains("nope"), "{said}");
    }
}

#[test]
fn version_prints_the_build_sha_without_touching_any_data() {
    let dir = tempfile::tempdir().unwrap();
    let home = dir.path().join("home");
    let out = zirkular(&home, &["version"], None);
    assert_eq!(out.status.code(), Some(0));
    assert_eq!(
        String::from_utf8(out.stdout).unwrap().trim(),
        zirkular::server::BUILD_SHA
    );
    assert!(!home.exists());
}

#[test]
fn the_version_flag_says_the_version_the_server_reports() {
    let dir = tempfile::tempdir().unwrap();
    let out = zirkular(&dir.path().join("home"), &["--version"], None);
    assert_eq!(out.status.code(), Some(0));
    assert_eq!(
        String::from_utf8(out.stdout).unwrap().trim(),
        format!("zirkular source-{}", zirkular::server::BUILD_SHA)
    );
}

/// After a rollback and with two workspaces, only the operator knows where
/// what the older binary made belongs, so the server must tell them.
#[test]
fn the_server_names_at_start_what_an_older_binary_left_in_no_workspace() {
    let home = tempfile::tempdir().unwrap();
    assert!(zirkular(home.path(), &["init"], None).status.success());
    rusqlite::Connection::open(home.path().join("zirkular.db"))
        .unwrap()
        .execute_batch(
            "INSERT INTO workspaces (id, name, slug, created_at) VALUES ('w_2', 'Home', 'home', 9);
             INSERT INTO events (at, actor, kind, payload)
               VALUES (9, 'system', 'label.created', '{\"name\":\"adrift\"}');
             INSERT INTO labels (name, created_at) VALUES ('adrift', 9);",
        )
        .unwrap();

    let mut server = Command::new(env!("CARGO_BIN_EXE_zirkular"))
        .arg("--home")
        .arg(home.path())
        .args(["serve", "--port", "0"])
        .env_remove("RUST_LOG")
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut before_listening: Vec<String> = Vec::new();
    for line in BufReader::new(server.stdout.take().unwrap()).lines() {
        let line = line.unwrap();
        if line.starts_with("listening") {
            break;
        }
        before_listening.push(line);
    }
    server.kill().unwrap();
    server.wait().unwrap();

    let [warning] = before_listening.as_slice() else {
        panic!("not one warning: {before_listening:?}");
    };
    assert!(warning.contains("WARN"), "{warning}");
    assert!(warning.contains("labels adrift"), "{warning}");
}

/// `GET /api/signup` of a server started with `env`.
fn signup_state(home: &std::path::Path, env: Option<&str>) -> String {
    let mut server = Command::new(env!("CARGO_BIN_EXE_zirkular"));
    server
        .arg("--home")
        .arg(home)
        .args(["serve", "--port", "0"])
        .env_remove("ZIRKULAR_OPEN_SIGNUP")
        .stdout(Stdio::piped());
    if let Some(value) = env {
        server.env("ZIRKULAR_OPEN_SIGNUP", value);
    }
    let mut server = server.spawn().unwrap();
    let address = BufReader::new(server.stdout.take().unwrap())
        .lines()
        .find_map(|line| Some(line.ok()?.split_once("listening on http://")?.1.to_string()));
    let mut answer = String::new();
    if let Some(address) = &address {
        let mut stream = std::net::TcpStream::connect(address).unwrap();
        let ask =
            format!("GET /api/signup HTTP/1.1\r\nHost: {address}\r\nConnection: close\r\n\r\n");
        stream.write_all(ask.as_bytes()).unwrap();
        stream.read_to_string(&mut answer).unwrap();
    }
    server.kill().unwrap();
    server.wait().unwrap();
    answer.lines().last().unwrap_or_default().to_string()
}

#[test]
fn only_the_operators_switch_opens_sign_up() {
    let home = tempfile::tempdir().unwrap();
    assert!(zirkular(home.path(), &["init"], None).status.success());
    for (env, answer) in [
        (None, r#"{"open":false}"#),
        (Some("0"), r#"{"open":false}"#),
        (Some("1"), r#"{"open":true}"#),
    ] {
        assert_eq!(signup_state(home.path(), env), answer, "{env:?}");
    }
}
