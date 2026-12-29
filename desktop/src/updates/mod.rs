//! The in-app updater: what it says and when it says nothing.

use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, SystemTime};

#[cfg(in_app_updates)]
mod macos;
#[cfg(in_app_updates)]
pub use macos::{check, start};

/// The way out when the app cannot update itself.
const RELEASES: &str = "https://github.com/uesteibar/zirkular/releases";
const RESTART: &str = "Zirkular restarts to finish the update.";
/// How old the last look is before the window's focus brings another.
const LOOK_AGAIN_AFTER: Duration = Duration::from_secs(60 * 60);

/// What a dialog says.
#[derive(Debug, PartialEq, Eq)]
pub struct Message {
    pub title: String,
    pub text: String,
}

fn message(title: impl Into<String>, text: impl Into<String>) -> Message {
    Message {
        title: title.into(),
        text: text.into(),
    }
}

/// `notes`: what is new in it, as latest.json has it.
pub fn offer(version: &str, notes: Option<&str>) -> Message {
    let text = match notes.map(str::trim) {
        Some(notes) if !notes.is_empty() => format!("{notes}\n\n{RESTART}"),
        _ => RESTART.into(),
    };
    message(format!("Zirkular {version} is available"), text)
}

pub fn download_failed(version: &str) -> Message {
    message(
        format!("Zirkular {version} could not be downloaded"),
        format!("Try again later, or get it from {RELEASES}"),
    )
}

pub fn install_failed(version: &str) -> Message {
    message(
        format!("Zirkular {version} could not be installed"),
        format!(
            "Move Zirkular to the Applications folder and try again, or get it from {RELEASES}"
        ),
    )
}

/// What a check leads to.
#[derive(Debug, PartialEq, Eq)]
pub enum Next<U> {
    Offer(U),
    Say(Message),
}

/// `None`: show nothing. Only who asked is told that there is nothing, or that the check failed.
pub fn next<U, E>(found: Result<Option<U>, E>, asked: bool, current: &str) -> Option<Next<U>> {
    match found {
        Ok(Some(update)) => Some(Next::Offer(update)),
        Ok(None) => asked.then(|| {
            Next::Say(message(
                "You have the newest version",
                format!("Zirkular {current} is up to date."),
            ))
        }),
        Err(_) => asked.then(|| {
            Next::Say(message(
                "Could not check for updates",
                format!("Check your connection and try again. Releases are at {RELEASES}"),
            ))
        }),
    }
}

/// What this run remembers of its checks.
#[derive(Default)]
pub struct Looks(Mutex<Seen>);

#[derive(Default)]
struct Seen {
    /// The wall clock, so that the time asleep counts.
    last: Option<SystemTime>,
    /// The version last answered with "Later".
    later: Option<String>,
}

impl Looks {
    /// Whether it is time to look without being asked.
    pub fn due(&self, now: SystemTime) -> bool {
        // An error is a clock set back since the last look.
        self.seen().last.is_none_or(|last| {
            now.duration_since(last)
                .map_or(true, |since| since >= LOOK_AGAIN_AFTER)
        })
    }

    pub fn looked(&self, now: SystemTime) {
        self.seen().last = Some(now);
    }

    pub fn later(&self, version: &str) {
        self.seen().later = Some(version.into());
    }

    /// A version put off is offered again only to who asks.
    pub fn offers(&self, version: &str, asked: bool) -> bool {
        asked || self.seen().later.as_deref() != Some(version)
    }

    fn seen(&self) -> MutexGuard<'_, Seen> {
        self.0.lock().expect("the update lock is poisoned")
    }
}

/// One check, with its dialog and its update, at a time.
#[derive(Default)]
pub struct Gate(Mutex<State>);

#[derive(Default)]
enum State {
    #[default]
    Idle,
    Checking {
        asked: bool,
    },
    /// The check is over; its dialog or its update is not.
    Answering,
}

impl Gate {
    /// `None` while another check holds the gate. If that one is still looking, it now answers
    /// aloud when `asked`.
    pub fn enter(&self, asked: bool) -> Option<Turn<'_>> {
        let mut state = self.state();
        match &mut *state {
            State::Idle => {
                *state = State::Checking { asked };
                Some(Turn(self))
            }
            State::Checking { asked: already } => {
                *already |= asked;
                None
            }
            State::Answering => None,
        }
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.0.lock().expect("the update lock is poisoned")
    }
}

/// The gate is free again when this is dropped.
pub struct Turn<'a>(&'a Gate);

impl Turn<'_> {
    /// The check is over: whether the person asked, when it started or while it ran.
    pub fn answer(&self) -> bool {
        let before = std::mem::replace(&mut *self.0.state(), State::Answering);
        matches!(before, State::Checking { asked: true })
    }
}

impl Drop for Turn<'_> {
    fn drop(&mut self) {
        *self.0.state() = State::Idle;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn said(next: Option<Next<&str>>) -> Message {
        match next {
            Some(Next::Say(message)) => message,
            other => panic!("expected a message, got {other:?}"),
        }
    }

    #[test]
    fn the_check_at_start_shows_nothing_without_a_newer_version() {
        assert_eq!(next::<&str, ()>(Ok(None), false, "1.0.0"), None);
        assert_eq!(next::<&str, _>(Err(()), false, "1.0.0"), None);
    }

    #[test]
    fn a_check_the_person_asked_for_is_answered() {
        let newest = said(next::<&str, ()>(Ok(None), true, "1.0.0"));
        assert_eq!(newest.title, "You have the newest version");
        assert!(newest.text.contains("1.0.0"));
        let failed = said(next::<&str, _>(Err("tls handshake eof"), true, "1.0.0"));
        assert_eq!(failed.title, "Could not check for updates");
        assert!(!failed.text.contains("tls"));
    }

    #[test]
    fn a_newer_version_is_offered_whoever_asked() {
        for asked in [false, true] {
            let found = next::<_, ()>(Ok(Some("update")), asked, "1.0.0");
            assert_eq!(found, Some(Next::Offer("update")));
        }
        assert_eq!(offer("1.2.3", None).title, "Zirkular 1.2.3 is available");
    }

    #[test]
    fn the_offer_says_what_is_new_above_the_restart() {
        let cases = [
            (
                Some("• Reminders: clearer.\n\nAnd a bunch of bug fixes.\n"),
                "• Reminders: clearer.\n\nAnd a bunch of bug fixes.\n\nZirkular restarts to finish the update.",
            ),
            (Some("  \n"), "Zirkular restarts to finish the update."),
            // A latest.json from before it carried notes.
            (None, "Zirkular restarts to finish the update."),
        ];
        for (notes, text) in cases {
            assert_eq!(offer("1.2.3", notes).text, text, "{notes:?}");
        }
    }

    #[test]
    fn a_failed_update_leaves_the_releases_page_as_the_way_out() {
        for message in [download_failed("1.2.3"), install_failed("1.2.3")] {
            assert!(message.text.contains(RELEASES), "{}", message.text);
        }
        // An app run from the disk image cannot be written to.
        assert!(install_failed("1.2.3").text.contains("Applications"));
    }

    #[test]
    fn checks_never_overlap_and_a_click_during_one_is_answered_by_it() {
        let gate = Gate::default();
        let turn = gate.enter(false).expect("nothing is running");
        assert!(gate.enter(true).is_none());
        assert!(turn.answer());
    }

    #[test]
    fn a_check_nobody_clicked_during_stays_unasked() {
        let gate = Gate::default();
        let turn = gate.enter(false).expect("nothing is running");
        assert!(!turn.answer());
    }

    #[test]
    fn nothing_starts_until_the_dialog_is_done_with() {
        let gate = Gate::default();
        let turn = gate.enter(false).expect("nothing is running");
        turn.answer();
        assert!(gate.enter(true).is_none());
        drop(turn);
        assert!(gate.enter(true).is_some());
    }

    #[test]
    fn the_app_looks_again_an_hour_after_the_last_look() {
        let looks = Looks::default();
        let start = SystemTime::UNIX_EPOCH + Duration::from_secs(1_000_000);
        assert!(looks.due(start), "it has never looked");
        looks.looked(start);
        for (later, due) in [(0, false), (3599, false), (3600, true), (86_400, true)] {
            assert_eq!(
                looks.due(start + Duration::from_secs(later)),
                due,
                "{later}"
            );
        }
        // A clock set back would otherwise put the next look off for as long.
        assert!(looks.due(start - Duration::from_secs(1)));
    }

    #[test]
    fn a_version_answered_with_later_is_offered_again_only_when_asked() {
        let looks = Looks::default();
        assert!(looks.offers("1.2.3", false));
        looks.later("1.2.3");
        assert!(!looks.offers("1.2.3", false));
        assert!(looks.offers("1.2.3", true));
        assert!(looks.offers("1.2.4", false), "a newer one");
    }
}
