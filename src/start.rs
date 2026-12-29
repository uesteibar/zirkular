//! `/start/<code>`: the pages an agent reads to join and set up a workspace.
//! Plain Markdown, no sign-in. The texts are in `docs/start/`.
//!
//! An agent reads a page as instructions, and a page says nothing about a
//! workspace or a code: the server does not look the code up. The only values
//! in it are this server's address and a code of the right shape.
//!
//! `/start/again` is for an agent that joined and then stopped: the same pages
//! with another first step.

use axum::http::{header, HeaderMap, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use axum::routing::get;
use axum::Router;

use crate::access::is_connect_code;
use crate::server::{public_base, VERSION};

const PREFIX: &str = "/start";

const PROPOSE: &str = include_str!("../docs/start/propose.md");
const SELF: &str = include_str!("../docs/start/self.md");
const AUTO: &str = include_str!("../docs/start/auto.md");

/// Stands where the code goes, for an agent that needs none any more.
const AGAIN: &str = "again";
const JOIN: &str = include_str!("../docs/start/join.md");
const GO_ON: &str = include_str!("../docs/start/again.md");

/// The parts more than one page has, by the name a page asks for them with.
const PARTS: [(&str, &str); 4] = [
    ("{question}", include_str!("../docs/start/question.md")),
    ("{working}", include_str!("../docs/start/working.md")),
    ("{waiting}", include_str!("../docs/start/waiting.md")),
    ("{first_line}", include_str!("../docs/start/first_line.md")),
];

const NO_PAGE: &str =
    "There is no page here. A connect code comes from your human: they get one at /connect on this server.\n";

const RELEASE_CHANNEL: &str = "release";

pub fn routes<S: Clone + Send + Sync + 'static>() -> Router<S> {
    // Every address under the prefix answers here, so that none of them gets the web app.
    Router::new()
        .route(PREFIX, get(start))
        .route(&format!("{PREFIX}/"), get(start))
        .route(&format!("{PREFIX}/{{*rest}}"), get(start))
}

async fn start(uri: Uri, headers: HeaderMap) -> Response {
    let asked = uri.path().strip_prefix(PREFIX).unwrap_or_default();
    match page_at(asked) {
        Some((template, code)) => answer(
            StatusCode::OK,
            filled(template, &public_base(&headers), code),
        ),
        None => answer(StatusCode::NOT_FOUND, NO_PAGE.into()),
    }
}

/// The page of `/<code>` and what may follow it, with the code. Nothing is
/// decoded: a code never needs it.
fn page_at(asked: &str) -> Option<(&'static str, &str)> {
    let asked = asked.strip_prefix('/')?;
    let (code, template) = match asked.split_once('/') {
        None => (asked, PROPOSE),
        Some((code, "self")) => (code, SELF),
        Some((code, "auto")) => (code, AUTO),
        Some(_) => return None,
    };
    (code == AGAIN || is_connect_code(code)).then_some((template, code))
}

/// Never kept, since the address holds a code, and always shown as text.
fn answer(status: StatusCode, text: String) -> Response {
    (
        status,
        [
            (header::CONTENT_TYPE, "text/plain; charset=utf-8"),
            (header::CACHE_CONTROL, "no-store"),
            (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
            (header::HeaderName::from_static("x-robots-tag"), "noindex"),
        ],
        text,
    )
        .into_response()
}

fn filled(template: &str, base: &str, code: &str) -> String {
    let (git_ref, folder) = zk_auto_source(env!("ZIRKULAR_CHANNEL"), VERSION);
    let join = if code == AGAIN { GO_ON } else { JOIN };
    PARTS
        .iter()
        .fold(
            template.replace("{join}", join.trim_end()),
            |text, (name, part)| text.replace(name, part.trim_end()),
        )
        .replace("{ref}", &git_ref)
        .replace("{folder}", &folder)
        .replace("{code}", code)
        // Last: the address comes from the request.
        .replace("{url}", base)
}

/// Where zk-auto comes from, so that it fits this server: the git ref of the
/// archive to fetch, and the folder that archive holds.
fn zk_auto_source(channel: &str, version: &str) -> (String, String) {
    if channel == RELEASE_CHANNEL {
        let tag = format!("server-v{version}");
        (format!("tags/{tag}"), format!("zirkular-{tag}"))
    } else {
        ("heads/main".into(), "zirkular-main".into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_release_takes_zk_auto_from_its_own_tag_and_any_other_build_from_main() {
        for (channel, version, git_ref, folder) in [
            (
                "release",
                "1.2.3",
                "tags/server-v1.2.3",
                "zirkular-server-v1.2.3",
            ),
            ("main", "main-0a1b2c3d", "heads/main", "zirkular-main"),
            ("source", "source-0a1b2c3d", "heads/main", "zirkular-main"),
        ] {
            assert_eq!(
                zk_auto_source(channel, version),
                (git_ref.into(), folder.into())
            );
        }
    }
}
