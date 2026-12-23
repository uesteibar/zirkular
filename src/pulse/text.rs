//! The words Pulse says: pieces of a sentence, and the little rules of English
//! and of time they are made with.

use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::{Timestamp, Unit, Zoned};
use serde::Serialize;

pub const MINUTE: i64 = 60 * 1000;
pub const HOUR: i64 = 60 * MINUTE;
pub const DAY: i64 = 24 * HOUR;

/// A selector inside the headline.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Slot {
    Period,
    Members,
    Projects,
}

/// Some words of a sentence, maybe with the issues behind them or the selector
/// they are.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Piece {
    pub text: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub issues: Option<Vec<String>>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub slot: Option<Slot>,
    /// The members or projects the words of a selector stand for, in their
    /// order: whose pictures go beside them. Empty when they stand for nobody
    /// in particular.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub ids: Vec<String>,
    /// What plain text says in place of `text`, for words that name one issue.
    #[serde(skip)]
    full: Option<String>,
}

impl Piece {
    pub fn text(text: impl Into<String>) -> Piece {
        Piece {
            text: text.into(),
            issues: None,
            slot: None,
            ids: Vec::new(),
            full: None,
        }
    }

    /// Words that open `issues`.
    pub fn issues(text: impl Into<String>, issues: Vec<String>) -> Piece {
        Piece {
            issues: Some(issues),
            ..Piece::text(text)
        }
    }

    pub fn slot(slot: Slot, text: impl Into<String>) -> Piece {
        Piece {
            slot: Some(slot),
            ..Piece::text(text)
        }
    }

    /// The same words, standing for those members or projects.
    pub fn standing_for(self, ids: Vec<String>) -> Piece {
        Piece { ids, ..self }
    }

    /// One issue by name: the page shows `short`, plain text says its key and
    /// whole title.
    pub fn title(short: impl Into<String>, title: &str, key: &str) -> Piece {
        Piece {
            full: Some(format!("{key} \"{title}\"")),
            ..Piece::issues(short, vec![key.to_string()])
        }
    }

    fn plain(&self) -> &str {
        self.full.as_deref().unwrap_or(&self.text)
    }
}

/// A sentence: its plain text and the pieces a page draws it from.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Line {
    pub text: String,
    pub pieces: Vec<Piece>,
}

impl Line {
    pub fn of(pieces: Vec<Piece>) -> Line {
        Line {
            text: pieces.iter().map(Piece::plain).collect(),
            pieces,
        }
    }
}

/// The pieces with a capital first letter. A title keeps its own.
pub fn capitalized(mut pieces: Vec<Piece>) -> Vec<Piece> {
    if let Some(first) = pieces.first_mut().filter(|p| p.full.is_none()) {
        first.text = capital(&first.text);
    }
    pieces
}

pub fn capital(text: &str) -> String {
    let mut chars = text.chars();
    match chars.next() {
        Some(first) => first.to_uppercase().chain(chars).collect(),
        None => String::new(),
    }
}

/// `text` in at most `max` characters, cut after a word when that keeps most of
/// it, with `…` where it was cut.
pub fn cut(text: &str, max: usize) -> String {
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= max {
        return text.to_string();
    }
    let kept = &chars[..max.saturating_sub(1)];
    let end = match kept.iter().rposition(|c| *c == ' ') {
        Some(space) if space * 10 > max * 6 => space,
        _ => kept.len(),
    };
    let kept: String = kept[..end].iter().collect();
    let kept = kept.trim_end_matches(|c: char| c.is_whitespace() || ",:·(".contains(c));
    format!("{kept}…")
}

/// `1 issue`, `2 issues`.
pub fn count(count: usize, word: &str) -> String {
    let plural = if count == 1 { "" } else { "s" };
    format!("{count} {word}{plural}")
}

/// `a`, `a and b`, `a, b and c`.
pub fn join(parts: Vec<Vec<Piece>>) -> Vec<Piece> {
    let last = parts.len().saturating_sub(1);
    let mut out = Vec::new();
    for (i, part) in parts.into_iter().enumerate() {
        if i > 0 {
            out.push(Piece::text(if i == last { " and " } else { ", " }));
        }
        out.extend(part);
    }
    out
}

/// How long something took, roughly.
pub fn duration(ms: i64) -> String {
    let rounded = |unit: i64| (ms + unit / 2) / unit;
    if ms < 50 * MINUTE {
        format!("about {} min", (rounded(10 * MINUTE) * 10).max(5))
    } else if ms < 90 * MINUTE {
        "about an hour".to_string()
    } else if ms < DAY {
        format!("{} h", rounded(HOUR))
    } else {
        count(usize::try_from(rounded(DAY)).unwrap_or(0), "day")
    }
}

/// The wall clock of one zone, as seen at one moment.
#[derive(Debug, Clone)]
pub struct Clock {
    tz: TimeZone,
    today: Date,
}

impl Clock {
    pub fn new(tz: TimeZone, now: i64) -> Clock {
        let today = zoned(&tz, now).date();
        Clock { tz, today }
    }

    pub fn date(&self, at: i64) -> Date {
        zoned(&self.tz, at).date()
    }

    pub fn hour(&self, at: i64) -> i8 {
        zoned(&self.tz, at).hour()
    }

    /// `08:28`.
    pub fn time(&self, at: i64) -> String {
        zoned(&self.tz, at).strftime("%H:%M").to_string()
    }

    pub fn weekday(&self, at: i64) -> String {
        zoned(&self.tz, at).strftime("%A").to_string()
    }

    /// How many days of the calendar `at` is before today.
    pub fn days_ago(&self, at: i64) -> i32 {
        self.date(at)
            .until((Unit::Day, self.today))
            .map_or(0, |span| span.get_days())
    }

    /// The day of `at`, when it is not today: its weekday, or its date once a
    /// weekday could mean two days.
    pub fn day(&self, at: i64) -> Option<String> {
        match self.days_ago(at) {
            0 => None,
            1..=6 => Some(self.weekday(at)),
            _ => Some(zoned(&self.tz, at).strftime("%-d %B").to_string()),
        }
    }

    /// `at 08:28`, `on Monday at 08:28`.
    pub fn when(&self, at: i64) -> String {
        match self.day(at) {
            None => format!("at {}", self.time(at)),
            Some(day) => format!("on {day} at {}", self.time(at)),
        }
    }

    /// What follows "Since": `08:28`, `Monday at 08:28`.
    pub fn since(&self, at: i64) -> String {
        match self.day(at) {
            None => self.time(at),
            Some(day) => format!("{day} at {}", self.time(at)),
        }
    }
}

/// A time on the wall clock of `tz`. A time out of range reads as the epoch.
fn zoned(tz: &TimeZone, at: i64) -> Zoned {
    Timestamp::from_millisecond(at)
        .unwrap_or(Timestamp::UNIX_EPOCH)
        .to_zoned(tz.clone())
}

#[cfg(test)]
mod tests {
    use super::*;

    // Tuesday 2026-12-22 12:00 in Madrid.
    const NOW: i64 = 1_797_937_200_000;

    fn madrid(now: i64) -> Clock {
        Clock::new(jiff::tz::TimeZone::get("Europe/Madrid").unwrap(), now)
    }

    #[test]
    fn a_long_text_is_cut_at_a_word() {
        assert_eq!(cut("Ship the login page", 40), "Ship the login page");
        assert_eq!(
            cut("Ship the login page: today", 22),
            "Ship the login page…"
        );
        assert_eq!(cut("Supercalifragilistic word", 10), "Supercali…");
        assert_eq!(cut("éééééé", 4), "ééé…");
    }

    #[test]
    fn counts_and_lists_read_as_english() {
        assert_eq!(count(1, "issue"), "1 issue");
        assert_eq!(count(2, "issue"), "2 issues");
        assert_eq!(count(0, "day"), "0 days");
        let joined = |words: &[&str]| {
            join(words.iter().map(|w| vec![Piece::text(*w)]).collect())
                .iter()
                .map(|p| p.text.clone())
                .collect::<String>()
        };
        assert_eq!(joined(&["a"]), "a");
        assert_eq!(joined(&["a", "b"]), "a and b");
        assert_eq!(joined(&["a", "b", "c"]), "a, b and c");
    }

    #[test]
    fn a_duration_is_said_roughly() {
        let cases = [
            (30_000, "about 5 min"),
            (34 * MINUTE, "about 30 min"),
            (70 * MINUTE, "about an hour"),
            (5 * HOUR + 20 * MINUTE, "5 h"),
            (25 * HOUR, "1 day"),
            (3 * DAY, "3 days"),
        ];
        for (ms, said) in cases {
            assert_eq!(duration(ms), said, "{ms}");
        }
    }

    #[test]
    fn a_time_says_its_day_only_when_it_is_not_today() {
        let clock = madrid(NOW);
        assert_eq!(clock.when(NOW - 3 * HOUR), "at 09:00");
        assert_eq!(clock.when(NOW - DAY), "on Monday at 12:00");
        assert_eq!(clock.when(NOW - 7 * DAY), "on 15 December at 12:00");
        assert_eq!(clock.since(NOW - 3 * HOUR), "09:00");
        assert_eq!(clock.since(NOW - DAY), "Monday at 12:00");
        assert_eq!(clock.since(NOW - 7 * DAY), "15 December at 12:00");
    }

    #[test]
    fn a_day_is_a_day_of_the_zone_and_a_clock_change_keeps_it_so() {
        // 2026-10-25, Madrid goes back an hour at 03:00. 00:30 local is 22:30Z
        // the day before.
        let after_midnight = 1_792_881_000_000;
        let clock = madrid(after_midnight + 20 * HOUR);
        assert_eq!(clock.weekday(after_midnight), "Sunday");
        assert_eq!(clock.hour(after_midnight), 0);
        assert_eq!(clock.time(after_midnight), "00:30");
        // Three hours later the wall clock has moved two.
        assert_eq!(clock.time(after_midnight + 3 * HOUR), "02:30");
        assert_eq!(clock.days_ago(after_midnight), 0);
    }

    #[test]
    fn a_line_shows_a_titles_short_form_and_says_its_key_in_plain_text() {
        let line = Line::of(vec![
            Piece::text("finished "),
            Piece::title("Ship it", "Ship it today", "WEB-4"),
        ]);
        assert_eq!(line.text, "finished WEB-4 \"Ship it today\"");
        let shown: String = line.pieces.iter().map(|p| p.text.as_str()).collect();
        assert_eq!(shown, "finished Ship it");
        assert_eq!(
            serde_json::to_value(&line.pieces).unwrap(),
            serde_json::json!([{"text": "finished "}, {"text": "Ship it", "issues": ["WEB-4"]}])
        );
    }

    #[test]
    fn a_line_starts_with_a_capital_when_asked_to() {
        let line = Line::of(capitalized(vec![Piece::text("mostly here")]));
        assert_eq!(line.text, "Mostly here");
    }
}
