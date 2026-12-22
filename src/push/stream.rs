//! The live stream of a human's notifications (law 28), for an app that Web
//! Push does not reach while it is open. It carries what `notify` decides,
//! unchanged, and decides nothing itself.
//!
//! The first message says which issues have a notification up. Every message
//! has an id, the time its turn of the notifier ran in milliseconds; all but
//! a turn's last one for the human take the millisecond before, so a break in
//! the middle of a turn replays it whole.

use std::collections::VecDeque;
use std::convert::Infallible;
use std::sync::Arc;
use std::time::Duration;

use axum::extract::{FromRequestParts, Query};
use axum::http::request::Parts;
use axum::response::sse::{Event, KeepAlive, Sse};
use axum::response::IntoResponse;
use futures_util::stream;
use serde_json::{json, Value};
use tokio::sync::{broadcast, watch};
use tokio::time::Interval;

use crate::error::{Error, Result};
use crate::model::MemberId;
use crate::push::notify::{self, Outgoing};
use crate::push::payload::VERSION;
use crate::server::{blocking, AppState, Caller};
use crate::sync::{KEEP_ALIVE_INTERVAL, KEEP_ALIVE_TEXT};

pub const PATH: &str = "/api/me/notifications/stream";
/// How many turns of the notifier a stream may fall behind before it is ended.
pub const BACKLOG: usize = 64;
/// The query parameter for the last id a client got, beside the header.
const AFTER: &str = "after";
const LAST_EVENT_ID: &str = "last-event-id";
const UP: &str = "up";
/// How often an idle stream checks that whoever opened it is still signed in.
const CHECK_INTERVAL: Duration = Duration::from_secs(1);

/// What one turn of the notifier sends, as the open streams get it.
#[derive(Debug)]
pub struct Turn {
    /// When it ran: the `shown_at` of what it showed.
    pub at: i64,
    pub outgoing: Vec<Outgoing>,
}

/// The stream of `member`, who `parts` is the request of.
pub async fn open(state: AppState, member: MemberId, parts: Parts) -> Result<impl IntoResponse> {
    let after = resume_after(&parts)?;
    let closing = state.hub.closing();
    let (turns, up) = {
        let (hub, store, member) = (state.hub.clone(), state.store.clone(), member.clone());
        blocking(move || {
            let (turns, up) = hub.join(|| notify::up(&*store, &member, after, crate::now_ms()));
            Ok((turns, up?))
        })
        .await?
    };
    let issues: Vec<Value> = up
        .issues
        .iter()
        .map(|(workspace, issue)| json!({ "workspace": workspace, "issue": issue.key() }))
        .collect();
    let first = json!({ "v": VERSION, "type": UP, "issues": issues });
    let mut queue = VecDeque::from([event(after.unwrap_or(up.shown_at), &first)]);
    let replay: Vec<(i64, Value)> = up
        .replay
        .iter()
        .map(|(at, message)| (*at, message.json()))
        .collect();
    queue.extend(numbered(&replay));

    let live = Live {
        state,
        parts,
        member,
        turns,
        closing,
        check: tokio::time::interval(CHECK_INTERVAL),
        queue,
    };
    let events = stream::unfold(live, |mut live| async move {
        let event = live.next().await?;
        Some((Ok::<_, Infallible>(event), live))
    });
    Ok(Sse::new(events).keep_alive(
        KeepAlive::new()
            .interval(KEEP_ALIVE_INTERVAL)
            .text(KEEP_ALIVE_TEXT),
    ))
}

/// The id to replay from: `?after=`, else `Last-Event-ID`.
fn resume_after(parts: &Parts) -> Result<Option<i64>> {
    let refused = || {
        Error::Invalid(format!(
            "to resume, send the id of the last message this stream gave you, a whole number, \
             as the Last-Event-ID header or as ?{AFTER}=<id>; send neither to get what is up \
             now and what comes next"
        ))
    };
    let Query(query) =
        Query::<Vec<(String, String)>>::try_from_uri(&parts.uri).map_err(|_| refused())?;
    let after = match query.as_slice() {
        [] => match parts.headers.get(LAST_EVENT_ID) {
            Some(value) => value.to_str().map_err(|_| refused())?,
            None => return Ok(None),
        },
        [(name, value)] if name == AFTER => value,
        _ => return Err(refused()),
    };
    let id: u64 = after.parse().map_err(|_| refused())?;
    i64::try_from(id).map(Some).map_err(|_| refused())
}

fn event(id: i64, message: &Value) -> Event {
    Event::default()
        .id(id.to_string())
        .data(message.to_string())
}

/// The messages with their ids, from each one's time, oldest first.
fn numbered(messages: &[(i64, Value)]) -> impl Iterator<Item = Event> + '_ {
    messages.iter().enumerate().map(|(n, (at, message))| {
        let more = messages.get(n + 1).is_some_and(|(next, _)| next == at);
        event(at - i64::from(more), message)
    })
}

struct Live {
    state: AppState,
    /// The request, to ask again who it is from.
    parts: Parts,
    member: MemberId,
    turns: broadcast::Receiver<Arc<Turn>>,
    closing: watch::Receiver<bool>,
    check: Interval,
    queue: VecDeque<Event>,
}

impl Live {
    /// The next message, or `None` to end the stream: on shutdown, once the
    /// session or token no longer works, and when the client reads too slowly
    /// to get everything, so that it reconnects and catches up.
    async fn next(&mut self) -> Option<Event> {
        loop {
            if let Some(event) = self.queue.pop_front() {
                return Some(event);
            }
            if *self.closing.borrow() {
                return None;
            }
            tokio::select! {
                biased;
                changed = self.closing.changed() => changed.ok()?,
                turn = self.turns.recv() => {
                    let turn = turn.ok()?;
                    let mine: Vec<(i64, Value)> = turn
                        .outgoing
                        .iter()
                        .filter(|out| out.member == self.member)
                        .map(|out| (turn.at, out.message.json()))
                        .collect();
                    if !mine.is_empty() {
                        if !self.signed_in().await {
                            return None;
                        }
                        self.queue.extend(numbered(&mine));
                    }
                }
                _ = self.check.tick() => {
                    if !self.signed_in().await {
                        return None;
                    }
                }
            }
        }
    }

    async fn signed_in(&mut self) -> bool {
        Caller::from_request_parts(&mut self.parts, &self.state)
            .await
            .is_ok_and(|caller| caller.member.id == self.member)
    }
}
