//! Wakes the live sync streams when events are written, and hands the
//! notification streams what each turn of the push notifier sends.

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use tokio::sync::{broadcast, watch, Notify};

use crate::error::Result;
use crate::push::notify::Outgoing;
use crate::push::stream::{Turn, BACKLOG};

/// How far the clock may stand behind the last turn and still be taken for
/// that turn's millisecond rather than for a clock set back.
const SAME_MOMENT_MS: i64 = 1000;

#[derive(Debug)]
pub struct Hub {
    written: Notify,
    closed: watch::Sender<bool>,
    turns: broadcast::Sender<Arc<Turn>>,
    /// When the notifier's last turn ran. Held through a turn and while a
    /// stream joins, so a turn is wholly before a stream or wholly after it.
    last_turn: Mutex<i64>,
}

impl Default for Hub {
    fn default() -> Self {
        Hub {
            written: Notify::new(),
            closed: watch::channel(false).0,
            turns: broadcast::channel(BACKLOG).0,
            last_turn: Mutex::new(0),
        }
    }
}

impl Hub {
    /// Tell every waiting stream that the log has grown.
    pub fn wrote(&self) {
        self.written.notify_waiters();
    }

    /// Resolves after the next `wrote`. Only wakes for writes that happen after
    /// the future is first polled or `enable`d, so create it before reading.
    pub fn next_write(&self) -> tokio::sync::futures::Notified<'_> {
        self.written.notified()
    }

    /// End every stream, now and for streams opened later. Used on shutdown,
    /// which would otherwise wait for open connections forever.
    pub fn close(&self) {
        self.closed.send_replace(true);
    }

    pub fn closing(&self) -> watch::Receiver<bool> {
        self.closed.subscribe()
    }

    /// Runs a turn of the notifier, told its time and that of the last turn (0
    /// before the first), and hands the streams what it sends. No two turns get
    /// the same time, which the streams' ids rest on.
    pub fn turn(
        &self,
        now: i64,
        run: impl FnOnce(i64, i64) -> Result<Vec<Outgoing>>,
    ) -> Result<Vec<Outgoing>> {
        let mut last = self.between_turns();
        let at = if now <= *last && *last - now < SAME_MOMENT_MS {
            *last + 1
        } else {
            now
        };
        let outgoing = run(at, *last)?;
        *last = at;
        if !outgoing.is_empty() {
            let turn = Turn {
                at,
                outgoing: outgoing.clone(),
            };
            // No stream open is no error.
            let _ = self.turns.send(Arc::new(turn));
        }
        Ok(outgoing)
    }

    /// Every turn from now on, and what `read` sees before the first of them.
    pub fn join<T>(&self, read: impl FnOnce() -> T) -> (broadcast::Receiver<Arc<Turn>>, T) {
        let _between = self.between_turns();
        (self.turns.subscribe(), read())
    }

    fn between_turns(&self) -> MutexGuard<'_, i64> {
        self.last_turn
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
    }
}
