//! `GET /api/sync`: the event log as server-sent events. The stream ends with
//! the sign-in that opened it (law 39).

use std::collections::VecDeque;
use std::convert::Infallible;
use std::sync::Arc;
use std::time::Duration;

use axum::extract::{Query, State};
use axum::http::request::Parts;
use axum::response::sse::{Event as Message, KeepAlive, Sse};
use futures_util::stream::{self, Stream};
use serde::Deserialize;
use tokio::sync::watch;

use crate::error::{Error, Result};
use crate::model::Event;
use crate::reader::Reader;
use crate::server::{blocking, AppState, Auth, SignIn};
use crate::store::Store;

/// Events read from the log per query while replaying.
const REPLAY_CHUNK: usize = 500;
/// How often to look at the log when nothing in this process wrote to it, for
/// writers in other processes (the seed command).
const POLL_INTERVAL: Duration = Duration::from_millis(500);
pub(crate) const KEEP_ALIVE_INTERVAL: Duration = Duration::from_secs(15);
pub(crate) const KEEP_ALIVE_TEXT: &str = "keep-alive";
const LAST_EVENT_ID: &str = "last-event-id";

#[derive(Deserialize)]
pub struct SyncQuery {
    after: Option<i64>,
}

pub async fn sync(
    Auth(me): Auth,
    State(state): State<AppState>,
    query: std::result::Result<Query<SyncQuery>, axum::extract::rejection::QueryRejection>,
    parts: Parts,
) -> Result<Sse<impl Stream<Item = std::result::Result<Message, Infallible>>>> {
    let Query(SyncQuery { after }) =
        query.map_err(|e| Error::Invalid(format!("bad query: {}", e.body_text())))?;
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
    /// The seq of the last event handed out.
    after: i64,
    /// Read, not handed out yet: the seq and the message of each.
    pending: VecDeque<(i64, Message)>,
}

/// Every event as the stream sends it, with its seq.
fn messages(store: &dyn Store, events: &[Event]) -> Result<VecDeque<(i64, Message)>> {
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
        .map(|event| (event.seq, message(event)))
        .collect())
}

impl Follower {
    async fn next_message(mut self) -> Option<(std::result::Result<Message, Infallible>, Self)> {
        loop {
            if let Some((seq, message)) = self.pending.pop_front() {
                self.after = seq;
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

            let (store, after, me) = (self.store.clone(), self.after, self.me.clone());
            let batch = blocking(move || {
                let (events, next) = store.events_after_in(me.viewer(), after, REPLAY_CHUNK)?;
                Ok((messages(&*store, &events)?, next))
            });
            let read = batch.await;
            // Asked after the read: what was written once the sign-in ended
            // is in a batch that is then dropped, never handed out.
            if !self.sign_in.holds().await {
                return None;
            }
            match read {
                Ok((batch, _)) if !batch.is_empty() => self.pending = batch,
                // Nothing to show, but the log went on: do not read it again.
                Ok((_, next)) if next > self.after => self.after = next,
                Ok(_) => {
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
