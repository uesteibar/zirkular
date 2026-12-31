//! `GET /api/sync`: the event log as server-sent events. The stream ends with
//! the sign-in that opened it (law 39).
//!
//! A client that asks with `?activity=1` also gets a message that is no event
//! of the log: what the agents do now (law 42). It has no id, so it never
//! moves the cursor. Nobody else gets it: an app from before it would take its
//! data for an event.

use std::collections::VecDeque;
use std::convert::Infallible;
use std::sync::Arc;
use std::time::Duration;

use axum::extract::State;
use axum::http::request::Parts;
use axum::response::sse::{Event as Message, KeepAlive, Sse};
use futures_util::stream::{self, Stream};
use serde::Deserialize;
use serde_json::json;
use tokio::sync::watch;

use crate::activity::{Activities, Shown};
use crate::error::Result;
use crate::model::Event;
use crate::reader::Reader;
use crate::server::{blocking, query, AppState, Auth, Params, SignIn};
use crate::store::Store;

/// Events read from the log per query while replaying.
const REPLAY_CHUNK: usize = 500;
/// How often to look at the log when nothing in this process wrote to it, for
/// writers in other processes (the seed command).
const POLL_INTERVAL: Duration = Duration::from_millis(500);
pub(crate) const KEEP_ALIVE_INTERVAL: Duration = Duration::from_secs(15);
pub(crate) const KEEP_ALIVE_TEXT: &str = "keep-alive";
const LAST_EVENT_ID: &str = "last-event-id";
/// The SSE event name of the message that holds the reader's activities.
const ACTIVITY: &str = "activity";

#[derive(Deserialize)]
pub struct SyncQuery {
    after: Option<i64>,
    /// `1`: also send the activities.
    activity: Option<u8>,
}

pub(crate) async fn sync(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<SyncQuery>,
    parts: Parts,
) -> Result<Sse<impl Stream<Item = std::result::Result<Message, Infallible>>>> {
    let SyncQuery { after, activity } = query(params)?;
    // A reconnecting EventSource resumes from the id of the last message.
    let after = after
        .or_else(|| {
            (parts.headers)
                .get(LAST_EVENT_ID)
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.trim().parse().ok())
        })
        .unwrap_or(0)
        .max(0);
    let follower = Follower {
        store: state.store.clone(),
        hub: state.hub.clone(),
        closing: state.hub.closing(),
        activities: (activity == Some(1)).then(|| state.activities.clone()),
        told: None,
        sign_in: SignIn::new(state, parts, me.id.clone()),
        me,
        after,
        pending: VecDeque::new(),
    };
    let messages = stream::unfold(follower, Follower::next_message);
    Ok(Sse::new(messages).keep_alive(
        KeepAlive::new()
            .interval(KEEP_ALIVE_INTERVAL)
            .text(KEEP_ALIVE_TEXT),
    ))
}

struct Follower {
    store: Arc<dyn Store>,
    hub: Arc<crate::hub::Hub>,
    closing: watch::Receiver<bool>,
    /// Whose stream this is: it carries what they may see, and nothing else.
    me: Reader,
    sign_in: SignIn,
    /// For a client that asked for them.
    activities: Option<Arc<Activities>>,
    /// The activities last sent. `None` before the first time.
    told: Option<Vec<Shown>>,
    /// The seq of the last event handed out.
    after: i64,
    /// Read, not handed out yet: the seq and the message of each. What is no
    /// event has no seq.
    pending: VecDeque<(Option<i64>, Message)>,
}

/// What one look found: the events with the cursor after them, and the
/// activities for a client that asked for them.
type Look = (VecDeque<(Option<i64>, Message)>, i64, Option<Vec<Shown>>);

/// Every event as the stream sends it, with its seq.
fn messages(store: &dyn Store, events: &[Event]) -> Result<VecDeque<(Option<i64>, Message)>> {
    if events.is_empty() {
        return Ok(VecDeque::new());
    }
    let places = store.places()?;
    let message = |event: &Event| {
        Message::default()
            .id(event.seq.to_string())
            .json_data(places.of(event))
            .unwrap_or_else(|_| Message::default().comment("unserializable event"))
    };
    Ok((events.iter())
        .map(|event| (Some(event.seq), message(event)))
        .collect())
}

/// The reader's whole set of activities, as one message.
fn activity_message(shown: &[Shown]) -> Message {
    Message::default()
        .event(ACTIVITY)
        .json_data(json!({ "activities": shown }))
        .unwrap_or_else(|_| Message::default().comment("unserializable activities"))
}

impl Follower {
    async fn look(&self) -> Result<Look> {
        let (store, after, me) = (self.store.clone(), self.after, self.me.clone());
        let activities = self.activities.clone();
        blocking(move || {
            let (events, next) = store.events_after_in(me.viewer(), after, REPLAY_CHUNK)?;
            let shown = (activities)
                .map(|all| all.seen_by(&*store, me.viewer(), crate::now_ms()))
                .transpose()?;
            Ok((messages(&*store, &events)?, next, shown))
        })
        .await
    }

    /// Queues what a look found: whether it found something new.
    fn take(&mut self, (batch, next, shown): Look) -> bool {
        // Nothing to show, but the log went on: do not read it again.
        let passed = batch.is_empty() && next > self.after;
        if passed {
            self.after = next;
        }
        self.pending = batch;
        if let Some(shown) = shown.filter(|shown| self.told.as_ref() != Some(shown)) {
            self.pending.push_back((None, activity_message(&shown)));
            self.told = Some(shown);
        }
        passed || !self.pending.is_empty()
    }

    async fn next_message(mut self) -> Option<(std::result::Result<Message, Infallible>, Self)> {
        loop {
            if let Some((seq, message)) = self.pending.pop_front() {
                self.after = seq.unwrap_or(self.after);
                return Some((Ok(message), self));
            }
            if *self.closing.borrow() {
                return None;
            }
            // Register for wake-ups before reading, so a write between the
            // read and the wait is not missed.
            let hub = self.hub.clone();
            let mut written = std::pin::pin!(hub.next_write());
            written.as_mut().enable();

            let read = self.look().await;
            // Asked after the read: what was written once the sign-in ended
            // is in a batch that is then dropped, never handed out.
            if !self.sign_in.holds().await {
                return None;
            }
            match read {
                Ok(found) => {
                    if self.take(found) {
                        continue;
                    }
                    tokio::select! {
                        () = &mut written => {}
                        () = tokio::time::sleep(POLL_INTERVAL) => {}
                        _ = self.closing.changed() => {}
                    }
                }
                Err(e) => {
                    tracing::error!("sync stream ended: {}", e.message());
                    return None;
                }
            }
        }
    }
}
