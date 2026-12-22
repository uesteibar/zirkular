//! The operator CLI, run as a real process.

use std::io::Write;
use std::process::{Command, Output, Stdio};

use serde_json::Value;

fn zirkular(home: &std::path::Path, args: &[&str], stdin: Option<&str>) -> Output {
    let mut child = Command::new(env!("CARGO_BIN_EXE_zirkular"))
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
    let (agent, member) = zirkular::access::connect(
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
