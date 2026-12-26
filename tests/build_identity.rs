//! What `build.rs` bakes into the binary, from CI's variables or from git.

#[path = "../build_identity.rs"]
mod build_identity;

use std::collections::HashMap;

use build_identity::{identity, Identity};

const COMMIT: &str = "0a83b0e9f3c1d2b4a5968778695a4b3c2d1e0f12";

/// A checkout at `COMMIT`: `dirty` has uncommitted changes, `shallow` lacks history.
fn checkout(dirty: bool, shallow: bool) -> impl Fn(&[&str]) -> Option<String> {
    move |args| {
        Some(match args {
            ["rev-parse", "HEAD"] => COMMIT.into(),
            ["rev-parse", "--is-shallow-repository"] => shallow.to_string(),
            ["rev-list", "--count", "HEAD"] => "812".into(),
            ["status", ..] => (if dirty { " M src/lib.rs" } else { "" }).into(),
            _ => panic!("git {args:?}"),
        })
    }
}

fn no_git(_: &[&str]) -> Option<String> {
    None
}

fn env(pairs: &[(&str, &str)]) -> impl Fn(&str) -> Option<String> {
    let map: HashMap<String, String> = pairs
        .iter()
        .map(|(k, v)| (k.to_string(), v.to_string()))
        .collect();
    move |name| map.get(name).cloned()
}

fn expect(sha: &str, version: &str, channel: &str, number: Option<u64>) -> Identity {
    Identity {
        sha: sha.into(),
        version: version.into(),
        channel: channel.into(),
        number,
    }
}

#[test]
fn a_local_build_is_source_with_the_sha_and_commit_count_of_its_checkout() {
    assert_eq!(
        identity(env(&[]), checkout(false, false)).unwrap(),
        expect("0a83b0e9", "source-0a83b0e9", "source", Some(812))
    );
    assert_eq!(
        identity(env(&[]), checkout(true, false)).unwrap(),
        expect(
            "0a83b0e9-dirty",
            "source-0a83b0e9-dirty",
            "source",
            Some(812)
        )
    );
    // A shallow clone counts only what it has.
    assert_eq!(
        identity(env(&[]), checkout(false, true)).unwrap().number,
        None
    );
    assert_eq!(
        identity(env(&[]), no_git).unwrap(),
        expect("unknown", "source-unknown", "source", None)
    );
}

#[test]
fn ci_says_what_it_builds_and_git_is_not_asked() {
    let main = [
        ("ZIRKULAR_BUILD_SHA", COMMIT),
        ("ZIRKULAR_BUILD_CHANNEL", "main"),
        ("ZIRKULAR_BUILD_NUMBER", "812"),
    ];
    assert_eq!(
        identity(env(&main), no_git).unwrap(),
        expect("0a83b0e9", "main-0a83b0e9", "main", Some(812))
    );
    let release = [
        ("ZIRKULAR_BUILD_SHA", COMMIT),
        ("ZIRKULAR_BUILD_CHANNEL", "release"),
        ("ZIRKULAR_BUILD_VERSION", "1.2.3"),
        ("ZIRKULAR_BUILD_NUMBER", "812"),
    ];
    assert_eq!(
        identity(env(&release), no_git).unwrap(),
        expect("0a83b0e9", "1.2.3", "release", Some(812))
    );
    // A docker build passes nothing it was not given: empty means unset.
    let empty = [
        ("ZIRKULAR_BUILD_SHA", ""),
        ("ZIRKULAR_BUILD_CHANNEL", ""),
        ("ZIRKULAR_BUILD_NUMBER", ""),
    ];
    assert_eq!(
        identity(env(&empty), no_git).unwrap(),
        expect("unknown", "source-unknown", "source", None)
    );
}

#[test]
fn a_variable_that_cannot_be_meant_fails_the_build() {
    for wrong in [
        &[("ZIRKULAR_BUILD_CHANNEL", "nightly")][..],
        &[("ZIRKULAR_BUILD_CHANNEL", "release")],
        &[("ZIRKULAR_BUILD_SHA", "0a83b0")],
        &[("ZIRKULAR_BUILD_SHA", "not-a-commit-sha")],
        &[("ZIRKULAR_BUILD_NUMBER", "many")],
    ] {
        assert!(identity(env(wrong), no_git).is_err(), "{wrong:?}");
    }
}
