//! Quiet hours: when a human's pushes wait.

use crate::error::{Error, Result};
use crate::model::QuietHours;

/// A time of day as minutes after midnight, from `HH:MM` on a 24-hour clock.
pub fn minutes(time: &str) -> Option<u32> {
    let (h, m) = time.split_once(':')?;
    let two_digits = |part: &str| part.len() == 2 && part.bytes().all(|b| b.is_ascii_digit());
    if !two_digits(h) || !two_digits(m) {
        return None;
    }
    let (h, m): (u32, u32) = (h.parse().ok()?, m.parse().ok()?);
    (h < 24 && m < 60).then_some(h * 60 + m)
}

/// The rules settings must keep, each told the way to fix it.
pub fn check(quiet: &QuietHours) -> Result<()> {
    for (field, time) in [("from", &quiet.from), ("to", &quiet.to)] {
        if minutes(time).is_none() {
            return Err(Error::Invalid(format!(
                "quiet.{field} is {time:?}: a time is HH:MM on a 24-hour clock, from 00:00 to \
                 23:59, such as \"22:00\""
            )));
        }
    }
    if quiet.enabled && quiet.from == quiet.to {
        return Err(Error::Invalid(format!(
            "quiet.from and quiet.to are both {:?}: while quiet hours are enabled they need a \
             window, such as from \"22:00\" to \"08:00\"; to keep none, set quiet.enabled to false",
            quiet.from
        )));
    }
    if jiff::tz::TimeZone::get(&quiet.tz).is_err() {
        return Err(Error::Invalid(format!(
            "quiet.tz {:?} is not a time zone: give an IANA name, such as \"Europe/Madrid\" or \
             \"America/New_York\"",
            quiet.tz
        )));
    }
    Ok(())
}

/// Whether pushes wait at `at` (ms since the epoch): inside the daily window,
/// or on the weekend, in the human's time zone.
pub fn holds(quiet: &QuietHours, at: i64) -> bool {
    let (Some(from), Some(to)) = (minutes(&quiet.from), minutes(&quiet.to)) else {
        return false;
    };
    let tz = jiff::tz::TimeZone::get(&quiet.tz).unwrap_or(jiff::tz::TimeZone::UTC);
    let Ok(local) = jiff::Timestamp::from_millisecond(at).map(|t| t.to_zoned(tz)) else {
        return false;
    };
    let now =
        u32::from(local.hour().unsigned_abs()) * 60 + u32::from(local.minute().unsigned_abs());
    let nightly = quiet.enabled
        && if from < to {
            from <= now && now < to
        } else {
            now >= from || now < to
        };
    // The weekend ends when Monday's window does, or at Monday 00:00 without one.
    let weekend = quiet.weekend
        && match local.weekday() {
            jiff::civil::Weekday::Saturday | jiff::civil::Weekday::Sunday => true,
            jiff::civil::Weekday::Monday => quiet.enabled && now < to,
            _ => false,
        };
    nightly || weekend
}

#[cfg(test)]
mod tests {
    use super::*;

    const MADRID: &str = "Europe/Madrid";
    const NEW_YORK: &str = "America/New_York";

    fn quiet(enabled: bool, from: &str, to: &str, weekend: bool, tz: &str) -> QuietHours {
        QuietHours {
            enabled,
            from: from.into(),
            to: to.into(),
            weekend,
            tz: tz.into(),
        }
    }

    /// A local time, `2026-12-21T07:59` style, in `tz`, as ms since the epoch.
    fn at(local: &str, tz: &str) -> i64 {
        format!("{local}:00[{tz}]")
            .parse::<jiff::Zoned>()
            .unwrap()
            .timestamp()
            .as_millisecond()
    }

    // 2026-12-19 is a Saturday, 2026-12-21 a Monday.

    #[test]
    fn a_night_window_holds_across_midnight_and_ends_at_its_to() {
        let night = quiet(true, "22:00", "08:00", false, MADRID);

        let held: Vec<bool> = [
            "2026-12-22T21:59",
            "2026-12-22T22:00",
            "2026-12-23T00:30",
            "2026-12-23T07:59",
            "2026-12-23T08:00",
        ]
        .iter()
        .map(|local| holds(&night, at(local, MADRID)))
        .collect();

        assert_eq!(held, [false, true, true, true, false]);
    }

    #[test]
    fn a_day_window_holds_only_between_its_times() {
        let lunch = quiet(true, "13:00", "15:00", false, MADRID);

        let held: Vec<bool> = ["2026-12-22T12:59", "2026-12-22T13:00", "2026-12-22T15:00"]
            .iter()
            .map(|local| holds(&lunch, at(local, MADRID)))
            .collect();

        assert_eq!(held, [false, true, false]);
    }

    #[test]
    fn nothing_holds_while_quiet_hours_are_off() {
        let off = quiet(false, "22:00", "08:00", false, MADRID);

        assert!(!holds(&off, at("2026-12-23T00:30", MADRID)));
        assert!(!holds(&off, at("2026-12-19T12:00", MADRID)));
    }

    #[test]
    fn the_weekend_holds_from_saturday_until_the_window_ends_on_monday() {
        let both = quiet(true, "22:00", "08:00", true, MADRID);

        let held: Vec<bool> = [
            "2026-12-18T21:59",
            "2026-12-19T00:00",
            "2026-12-19T12:00",
            "2026-12-20T15:00",
            "2026-12-21T07:59",
            "2026-12-21T08:00",
        ]
        .iter()
        .map(|local| holds(&both, at(local, MADRID)))
        .collect();

        assert_eq!(held, [false, true, true, true, true, false]);
    }

    #[test]
    fn a_weekend_without_a_daily_window_ends_at_monday_midnight() {
        let weekend = quiet(false, "22:00", "08:00", true, MADRID);

        let held: Vec<bool> = [
            "2026-12-18T23:59",
            "2026-12-19T00:00",
            "2026-12-20T23:59",
            "2026-12-21T00:00",
        ]
        .iter()
        .map(|local| holds(&weekend, at(local, MADRID)))
        .collect();

        assert_eq!(held, [false, true, true, false]);
    }

    #[test]
    fn the_window_is_read_on_the_humans_own_clock() {
        let night_in_new_york = quiet(true, "22:00", "08:00", false, NEW_YORK);
        let night_in_madrid = quiet(true, "22:00", "08:00", false, MADRID);
        // 23:00 in New York is 05:00 the next morning in Madrid.
        let instant = at("2026-12-22T23:00", NEW_YORK);

        assert!(holds(&night_in_new_york, instant));
        assert!(holds(&night_in_madrid, instant));
        // 09:00 in Madrid is 03:00 in New York.
        let morning = at("2026-12-23T09:00", MADRID);
        assert!(holds(&night_in_new_york, morning));
        assert!(!holds(&night_in_madrid, morning));
    }
}
