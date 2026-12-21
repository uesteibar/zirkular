//! Local clock arithmetic and the words sentences are made of.

use jiff::civil::{Date, DateTime, Weekday};
use jiff::tz::{AmbiguousOffset, TimeZone};
use jiff::{Span, Timestamp};

const EPOCH: Date = Date::constant(1970, 1, 1);
pub(super) const MINUTES_PER_DAY: i64 = 24 * 60;

/// The local time of `at` (ms) in `tz`.
pub(super) fn local(tz: &TimeZone, at: i64) -> DateTime {
    Timestamp::from_millisecond(at)
        .unwrap_or(Timestamp::UNIX_EPOCH)
        .to_zoned(tz.clone())
        .datetime()
}

/// The instant (ms) of a local time: one in a gap moves forward to the first
/// valid instant, an ambiguous one takes the earlier instant.
pub(super) fn instant(tz: &TimeZone, local: DateTime) -> i64 {
    let at = match tz.to_ambiguous_timestamp(local).offset() {
        AmbiguousOffset::Unambiguous { offset } | AmbiguousOffset::Fold { before: offset, .. } => {
            offset.to_timestamp(local).ok()
        }
        AmbiguousOffset::Gap { before, .. } => before
            .to_timestamp(local)
            .ok()
            .and_then(|past_the_gap| tz.preceding(past_the_gap).next())
            .map(|transition| transition.timestamp()),
    };
    at.map_or(i64::MAX, Timestamp::as_millisecond)
}

pub(super) fn epoch_day(day: Date) -> i64 {
    i64::from((day - EPOCH).get_days())
}

pub(super) fn from_epoch_day(n: i64) -> Option<Date> {
    EPOCH.checked_add(Span::new().try_days(n).ok()?).ok()
}

/// Minutes of local clock from `a` to `b`.
pub(super) fn minutes_between(a: DateTime, b: DateTime) -> Option<i64> {
    let days = epoch_day(b.date()) - epoch_day(a.date());
    Some(days * MINUTES_PER_DAY + minute_of_day(b) - minute_of_day(a))
}

pub(super) fn minute_of_day(at: DateTime) -> i64 {
    i64::from(at.hour()) * 60 + i64::from(at.minute())
}

/// The first day of the week holding `day`, for weeks that start on `start`.
pub(super) fn week_start(day: Date, start: Weekday) -> Date {
    let back = (day.weekday().to_monday_zero_offset() - start.to_monday_zero_offset() + 7) % 7;
    from_epoch_day(epoch_day(day) - i64::from(back)).unwrap_or(day)
}

/// Months since year 0, so months subtract.
pub(super) fn month_index(day: Date) -> i64 {
    i64::from(day.year()) * 12 + i64::from(day.month()) - 1
}

pub(super) fn first_of_month_index(index: i64) -> Option<Date> {
    let year = i16::try_from(index.div_euclid(12)).ok()?;
    let month = i8::try_from(index.rem_euclid(12) + 1).ok()?;
    Date::new(year, month, 1).ok()
}

/// `HH:MM` for a minute of the day.
pub(super) fn clock(minute: i64) -> String {
    format!("{:02}:{:02}", minute / 60, minute % 60)
}

pub(super) fn weekday_name(day: Weekday) -> &'static str {
    match day {
        Weekday::Monday => "Monday",
        Weekday::Tuesday => "Tuesday",
        Weekday::Wednesday => "Wednesday",
        Weekday::Thursday => "Thursday",
        Weekday::Friday => "Friday",
        Weekday::Saturday => "Saturday",
        Weekday::Sunday => "Sunday",
    }
}

pub(super) const MONTHS: [&str; 12] = [
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
];

pub(super) fn month_name(month: i8) -> &'static str {
    usize::try_from(month - 1)
        .ok()
        .and_then(|i| MONTHS.get(i))
        .copied()
        .unwrap_or("?")
}

/// `31 March 2027`.
pub(super) fn long_date(day: Date) -> String {
    format!("{} {} {}", day.day(), month_name(day.month()), day.year())
}

/// `1st`, `2nd`, `3rd`, `4th`, `11th`, `22nd`.
pub(super) fn ordinal(n: i64) -> String {
    let suffix = match (n % 10, n % 100) {
        (_, 11..=13) => "th",
        (1, _) => "st",
        (2, _) => "nd",
        (3, _) => "rd",
        _ => "th",
    };
    format!("{n}{suffix}")
}

/// `last`, `2nd to last` for negative positions, `2nd` for positive ones.
pub(super) fn position(n: i64) -> String {
    match n {
        -1 => "last".into(),
        n if n < 0 => format!("{} to last", ordinal(-n)),
        n => ordinal(n),
    }
}

/// `a`, `a and b`, `a, b and c`.
pub(super) fn join(items: &[String]) -> String {
    match items {
        [] => String::new(),
        [one] => one.clone(),
        [rest @ .., last] => format!("{} and {last}", rest.join(", ")),
    }
}

pub(super) const WEEKDAYS: [Weekday; 5] = [
    Weekday::Monday,
    Weekday::Tuesday,
    Weekday::Wednesday,
    Weekday::Thursday,
    Weekday::Friday,
];

/// `Monday and Thursday`, in week order from Monday.
pub(super) fn weekday_list(days: &[Weekday]) -> String {
    let mut days = days.to_vec();
    days.sort_by_key(|d| d.to_monday_zero_offset());
    days.dedup();
    join(
        &days
            .iter()
            .map(|d| weekday_name(*d).to_string())
            .collect::<Vec<_>>(),
    )
}

pub(super) fn is_weekdays(days: &[Weekday]) -> bool {
    let mut days = days.to_vec();
    days.sort_by_key(|d| d.to_monday_zero_offset());
    days.dedup();
    days == WEEKDAYS
}

/// `09:00`, `08:00 and 20:00`.
pub(super) fn clock_list(minutes: &[i64]) -> String {
    join(&minutes.iter().map(|m| clock(*m)).collect::<Vec<_>>())
}
