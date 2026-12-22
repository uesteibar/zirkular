//! Is it a Zirkular server that answers `GET /api/version`?

use std::{fmt, time::Duration};

use serde::Deserialize;
use url::Url;

const VERSION_PATH: &str = "/api/version";
const TIMEOUT: Duration = Duration::from_secs(10);
/// A version answer is a few hundred bytes; the rest of a longer body is not read.
const BODY_LIMIT: usize = 16 * 1024;

#[derive(Debug, PartialEq, Eq)]
pub enum Refusal {
    /// No answer: the reason in words.
    Unreachable(String),
    Certificate,
    NotZirkular,
    Status(u16),
    Redirect(String),
}

impl fmt::Display for Refusal {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Unreachable(why) => {
                write!(f, "Cannot reach that address: {why}.")
            }
            Self::Certificate => f.write_str(
                "That server's certificate is not trusted. Check the address, and that the server's certificate is valid for it.",
            ),
            Self::NotZirkular => {
                f.write_str("No Zirkular server answers there. Check the address.")
            }
            Self::Status(status) => write!(
                f,
                "The server answered with error {status}. Check that Zirkular runs, then try again."
            ),
            Self::Redirect(origin) => {
                write!(
                    f,
                    "That address redirects to {origin}. Enter that one instead."
                )
            }
        }
    }
}

/// Asks `server` for its version. Redirects are not followed, so the saved
/// origin is always the one that answered.
pub async fn ask(server: &Url) -> Result<(), Refusal> {
    let url = server
        .join(VERSION_PATH)
        .map_err(|_| Refusal::NotZirkular)?;
    let client = reqwest::Client::builder()
        .timeout(TIMEOUT)
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .map_err(unreachable)?;
    let mut response = client.get(url).send().await.map_err(unreachable)?;
    let status = response.status().as_u16();
    let location = response
        .headers()
        .get(reqwest::header::LOCATION)
        .and_then(|to| to.to_str().ok())
        .map(str::to_owned);
    let mut body = Vec::new();
    while body.len() <= BODY_LIMIT {
        match response.chunk().await.map_err(unreachable)? {
            Some(chunk) => body.extend_from_slice(&chunk),
            None => break,
        }
    }
    check(server, status, location.as_deref(), &body)
}

fn unreachable(error: reqwest::Error) -> Refusal {
    if error.is_timeout() {
        return Refusal::Unreachable("it did not answer in time".into());
    }
    // The last cause says what happened: "Connection refused", a bad certificate.
    let mut cause: &dyn std::error::Error = &error;
    while let Some(next) = cause.source() {
        cause = next;
    }
    unanswered(&cause.to_string())
}

/// Why there was no answer, from what the TLS or network library says.
fn unanswered(cause: &str) -> Refusal {
    // Neither TLS library says it in a type, only in words.
    if cause.to_lowercase().contains("certificate") {
        return Refusal::Certificate;
    }
    Refusal::Unreachable(cause.to_string())
}

/// The answer of `GET /api/version`: its status, `Location` header and body.
pub fn check(
    server: &Url,
    status: u16,
    location: Option<&str>,
    body: &[u8],
) -> Result<(), Refusal> {
    match status {
        200 if serde_json::from_slice::<Version>(body).is_ok() => Ok(()),
        300..=399 => Err(elsewhere(server, location)),
        500..=599 => Err(Refusal::Status(status)),
        _ => Err(Refusal::NotZirkular),
    }
}

/// What a Zirkular server says about itself.
#[derive(Deserialize)]
struct Version {
    #[serde(rename = "version")]
    _version: String,
    #[serde(rename = "sha")]
    _sha: String,
    #[serde(rename = "built_at")]
    _built_at: String,
}

fn elsewhere(server: &Url, location: Option<&str>) -> Refusal {
    match location.and_then(|to| server.join(to).ok()) {
        Some(to) if to.origin() != server.origin() => {
            Refusal::Redirect(to.origin().ascii_serialization())
        }
        _ => Refusal::NotZirkular,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ANSWER: &[u8] =
        br#"{"version":"0.1.0","sha":"abc1234","built_at":"2026-01-01T00:00:00Z"}"#;

    fn server() -> Url {
        Url::parse("https://zirkular.example.com/").unwrap()
    }

    #[test]
    fn accepts_a_zirkular_server() {
        assert_eq!(check(&server(), 200, None, ANSWER), Ok(()));
    }

    #[test]
    fn refuses_anything_else() {
        for (status, location, body, refusal) in [
            (
                200,
                None,
                &b"<!doctype html><p>hello"[..],
                Refusal::NotZirkular,
            ),
            (200, None, br#"{"version":"1.2.3"}"#, Refusal::NotZirkular),
            (
                200,
                None,
                br#"{"version":1,"sha":2,"built_at":3}"#,
                Refusal::NotZirkular,
            ),
            (404, None, ANSWER, Refusal::NotZirkular),
            (502, None, b"bad gateway", Refusal::Status(502)),
            (
                301,
                Some("https://www.example.com/api/version"),
                b"",
                Refusal::Redirect("https://www.example.com".into()),
            ),
            // A relative or same-origin redirect names nothing the person could type.
            (302, Some("/login"), b"", Refusal::NotZirkular),
            (302, None, b"", Refusal::NotZirkular),
        ] {
            assert_eq!(
                check(&server(), status, location, body),
                Err(refusal),
                "{status}"
            );
        }
    }

    #[test]
    fn a_bad_certificate_says_what_to_fix() {
        // What OpenSSL says, on Linux.
        let openssl = "error:0A000086:SSL routines:tls_post_process_server_certificate:certificate verify failed:ssl/statem/statem_clnt.c:2124:";
        assert_eq!(unanswered(openssl), Refusal::Certificate);
        let refused = "Connection refused (os error 111)";
        assert_eq!(unanswered(refused), Refusal::Unreachable(refused.into()));
    }
}
