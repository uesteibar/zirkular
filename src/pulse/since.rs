//! Which period a read covers: the `since` parameter, "you left" and the words
//! for both.

use std::str::FromStr;

use crate::error::{Error, Result};

use super::text::{Clock, DAY, HOUR};

/// How far back `since` may go.
pub const MAX_AGE: i64 = 30 * DAY;

/// The `since` a read takes by its name.
const LEFT: &str = "left";

/// Silence this long ends a sitting: what came before it is what you left.
const AWAY: i64 = HOUR;

/// What a refused `since` is told.
const FORMS: &str = "since takes 24h (the default), 7d, left (since you last left), \
    <n>h or <n>d up to 30 days such as 36h or 3d, or a time up to 30 days ago as \
    epoch ms or RFC 3339 such as 2026-12-01T09:00:00Z";

/// What the caller asked for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Since {
    Left,
    /// This long before now, in ms.
    Span(i64),
    /// This time, in epoch ms.
    At(i64),
}

/// The period a read ended up covering.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PeriodId {
    Left,
    Day,
    Week,
    /// Another span, in ms: a whole number of hours.
    Span(i64),
    At,
}

impl Since {
    pub fn parse(given: Option<&str>, now: i64) -> Result<Since> {
        let Some(given) = given else {
            return Ok(Since::Span(DAY));
        };
        let given = given.trim();
        let refused = || Error::Invalid(format!("since {given:?} is not a period: {FORMS}"));
        if given == LEFT {
            return Ok(Since::Left);
        }
        if let Some(span) = span_of(given) {
            return match span {
                span if span > 0 && span <= MAX_AGE => Ok(Since::Span(span)),
                _ => Err(refused()),
            };
        }
        let at = if !given.is_empty() && given.bytes().all(|b| b.is_ascii_digit()) {
            given.parse::<i64>().ok()
        } else if given.contains('T') {
            jiff::Timestamp::from_str(given)
                .ok()
                .map(|t| t.as_millisecond())
        } else {
            None
        };
        match at {
            Some(at) if at <= now && at >= now - MAX_AGE => Ok(Since::At(at)),
            _ => Err(refused()),
        }
    }

    /// Where the period starts, `left` being when the reader left, if they did.
    pub fn start(self, left: Option<i64>, now: i64) -> (PeriodId, i64) {
        match self {
            Since::Left => match left {
                Some(left) => (PeriodId::Left, left),
                None => (PeriodId::Day, now - DAY),
            },
            Since::Span(span) => (PeriodId::of(span), now - span),
            Since::At(at) => (PeriodId::At, at),
        }
    }
}

/// `36h` or `3d` as ms, also written `-36h`: agents often count back that way.
/// Too long to count is still a span, so it is refused.
fn span_of(given: &str) -> Option<i64> {
    let given = given.strip_prefix('-').unwrap_or(given);
    let (count, unit) = match given.strip_suffix('h') {
        Some(count) => (count, HOUR),
        None => (given.strip_suffix('d')?, DAY),
    };
    if count.is_empty() || !count.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let count = count.parse::<i64>().unwrap_or(i64::MAX);
    Some(count.saturating_mul(unit))
}

/// The reader's last own event before a gap of an hour or more, the gap since
/// their last one included. `own` is in time order. `None` when there is no
/// such gap in the last 30 days.
pub fn left_at(own: &[i64], now: i64) -> Option<i64> {
    let mut after = now;
    for &at in own.iter().rev() {
        if at < now - MAX_AGE {
            break;
        }
        if after - at >= AWAY {
            return Some(at);
        }
        after = at;
    }
    None
}

impl PeriodId {
    fn of(span: i64) -> PeriodId {
        match span {
            span if span == DAY => PeriodId::Day,
            span if span == 7 * DAY => PeriodId::Week,
            span => PeriodId::Span(span),
        }
    }

    pub fn id(self) -> String {
        match self {
            PeriodId::Left => LEFT.to_string(),
            PeriodId::Day => "24h".to_string(),
            PeriodId::Week => "7d".to_string(),
            PeriodId::Span(span) if span % DAY == 0 => format!("{}d", span / DAY),
            PeriodId::Span(span) => format!("{}h", span / HOUR),
            PeriodId::At => "since".to_string(),
        }
    }

    /// What the headline says before the period's words.
    pub fn lead(self) -> &'static str {
        match self {
            PeriodId::Left | PeriodId::At => "Since ",
            _ => "In the ",
        }
    }

    /// The period's words: `last 24 hours`, `you left at 08:28`.
    pub fn words(self, start: i64, clock: &Clock) -> String {
        match self {
            PeriodId::Left => format!("you left {}", clock.when(start)),
            PeriodId::Day => "last 24 hours".to_string(),
            PeriodId::Week => "last 7 days".to_string(),
            PeriodId::Span(span) if span == HOUR => "last hour".to_string(),
            PeriodId::Span(span) if span % DAY == 0 => format!("last {} days", span / DAY),
            PeriodId::Span(span) => format!("last {} hours", span / HOUR),
            PeriodId::At => clock.since(start),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: i64 = 1_800_000_000_000;
    const M: i64 = 60_000;
    const H: i64 = 60 * M;
    const D: i64 = 24 * H;

    #[test]
    fn since_takes_the_named_forms_and_a_time() {
        let cases = [
            (None, Since::Span(24 * H)),
            (Some("24h"), Since::Span(24 * H)),
            (Some("1d"), Since::Span(D)),
            (Some("7d"), Since::Span(7 * D)),
            (Some("168h"), Since::Span(7 * D)),
            (Some("36h"), Since::Span(36 * H)),
            (Some("-24h"), Since::Span(24 * H)),
            (Some("-3d"), Since::Span(3 * D)),
            (Some("30d"), Since::Span(30 * D)),
            (Some("720h"), Since::Span(30 * D)),
            (Some("left"), Since::Left),
            (Some("1799999000000"), Since::At(1_799_999_000_000)),
            (Some("2027-01-15T07:00:00Z"), Since::At(1_799_996_400_000)),
            (
                Some("2027-01-15T08:00:00+01:00"),
                Since::At(1_799_996_400_000),
            ),
        ];
        for (given, expected) in cases {
            assert_eq!(Since::parse(given, NOW).unwrap(), expected, "{given:?}");
        }
    }

    #[test]
    fn since_refuses_the_rest_and_says_what_works() {
        let too_old = (NOW - 31 * D).to_string();
        let future = (NOW + H).to_string();
        for given in [
            "",
            "0h",
            "0d",
            "31d",
            "721h",
            "2w",
            "yesterday",
            "--1h",
            "-0h",
            "-31d",
            "-1797838135086",
            "1.5h",
            "2027-01-15",
            &too_old,
            &future,
        ] {
            let error = Since::parse(Some(given), NOW).unwrap_err();
            assert_eq!(error.code(), "invalid", "{given:?}");
            let message = error.to_string();
            for form in ["24h", "7d", "left", "30 days"] {
                assert!(message.contains(form), "{given:?}: {message}");
            }
        }
    }

    #[test]
    fn you_left_at_your_last_event_before_a_gap_of_an_hour() {
        // The gap since the last one counts.
        assert_eq!(left_at(&[NOW - 5 * H, NOW - 3 * H], NOW), Some(NOW - 3 * H));
        // You are back: what you did last before the gap.
        assert_eq!(
            left_at(&[NOW - 9 * H, NOW - 5 * H, NOW - 2 * M, NOW - M], NOW),
            Some(NOW - 5 * H)
        );
        // Exactly an hour is a gap.
        assert_eq!(left_at(&[NOW - H], NOW), Some(NOW - H));
        // No gap, no events, and a last event older than 30 days.
        assert_eq!(left_at(&[NOW - 30 * M, NOW - M], NOW), None);
        assert_eq!(left_at(&[], NOW), None);
        assert_eq!(left_at(&[NOW - 31 * D], NOW), None);
    }

    #[test]
    fn a_period_starts_at_its_time_and_left_without_a_gap_is_the_last_24_hours() {
        let left = Some(NOW - 3 * H);
        assert_eq!(Since::Left.start(left, NOW), (PeriodId::Left, NOW - 3 * H));
        assert_eq!(Since::Left.start(None, NOW), (PeriodId::Day, NOW - D));
        assert_eq!(Since::Span(D).start(left, NOW), (PeriodId::Day, NOW - D));
        assert_eq!(
            Since::Span(7 * D).start(left, NOW),
            (PeriodId::Week, NOW - 7 * D)
        );
        assert_eq!(
            Since::Span(36 * H).start(left, NOW),
            (PeriodId::Span(36 * H), NOW - 36 * H)
        );
        assert_eq!(Since::At(NOW - H).start(left, NOW), (PeriodId::At, NOW - H));
    }
}
