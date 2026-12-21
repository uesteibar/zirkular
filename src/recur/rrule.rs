//! RRULE (RFC 5545): the subset recurrences keep, its periods and its sentence.
//!
//! Parts a rule leaves out come from the local day of the start, as RFC 5545
//! takes them from `DTSTART`, except the time of day: no time means 00:00.

use std::collections::VecDeque;
use std::fmt;

use jiff::civil::{Date, DateTime, Time, Weekday};
use jiff::tz::TimeZone;

use super::civil::{
    self, clock, clock_list, epoch_day, from_epoch_day, is_weekdays, join, long_date,
    minute_of_day, month_name, ordinal, position, week_start, weekday_list, MINUTES_PER_DAY,
};
use super::EXAMPLES;
use crate::error::{Error, Result};

/// Periods in a row without a match before a search gives up, about a
/// century of them: a rule whose parts never meet has ended.
const fn max_empty_periods(freq: Freq) -> u32 {
    match freq {
        Freq::Yearly => 100,
        Freq::Monthly => 1_200,
        Freq::Weekly => 5_300,
        Freq::Daily | Freq::Hourly | Freq::Minutely => 36_600,
    }
}
const MAX_COUNT: u32 = 10_000;
const MAX_INTERVAL: u32 = 1_000;
const PREFIX: &str = "RRULE:";

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(super) enum Freq {
    Minutely,
    Hourly,
    Daily,
    Weekly,
    Monthly,
    Yearly,
}

impl Freq {
    fn parse(value: &str) -> Option<Freq> {
        Some(match value {
            "MINUTELY" => Freq::Minutely,
            "HOURLY" => Freq::Hourly,
            "DAILY" => Freq::Daily,
            "WEEKLY" => Freq::Weekly,
            "MONTHLY" => Freq::Monthly,
            "YEARLY" => Freq::Yearly,
            _ => return None,
        })
    }

    fn as_str(self) -> &'static str {
        match self {
            Freq::Minutely => "MINUTELY",
            Freq::Hourly => "HOURLY",
            Freq::Daily => "DAILY",
            Freq::Weekly => "WEEKLY",
            Freq::Monthly => "MONTHLY",
            Freq::Yearly => "YEARLY",
        }
    }
}

/// The last moment a rule may give.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Until {
    /// Through the end of that local day.
    Day(Date),
    /// A local time in the rule's zone.
    Local(DateTime),
    /// An instant (ms).
    Utc(i64),
}

impl Until {
    /// Whether the rule has ended before local time `at`. An instant is
    /// compared once `at` has one.
    pub(super) fn ends_before(self, at: DateTime) -> bool {
        match self {
            Until::Day(day) => at.date() > day,
            Until::Local(end) => at > end,
            Until::Utc(_) => false,
        }
    }
}

/// One `BYDAY` entry: a weekday, or the n-th one (`2TU`, `-1FR`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) struct ByDay {
    pub(super) nth: Option<i16>,
    pub(super) day: Weekday,
}

impl ByDay {
    pub(super) fn every(day: Weekday) -> ByDay {
        ByDay { nth: None, day }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(super) struct Rrule {
    pub(super) freq: Freq,
    pub(super) interval: u32,
    pub(super) count: Option<u32>,
    pub(super) until: Option<Until>,
    pub(super) by_month: Vec<i8>,
    pub(super) by_month_day: Vec<i8>,
    pub(super) by_day: Vec<ByDay>,
    pub(super) by_hour: Vec<i8>,
    pub(super) by_minute: Vec<i8>,
    pub(super) by_set_pos: Vec<i32>,
    pub(super) wkst: Weekday,
}

/// Whether a text is meant as an RRULE.
pub(super) fn looks_like(text: &str) -> bool {
    text.contains('=') || strip_prefix(text).is_some()
}

fn strip_prefix(text: &str) -> Option<&str> {
    text.get(..PREFIX.len())
        .filter(|head| head.eq_ignore_ascii_case(PREFIX))
        .map(|_| &text[PREFIX.len()..])
}

fn refuse(part: &str, problem: &str) -> Error {
    Error::Invalid(format!("RRULE part {part:?}: {problem}. {EXAMPLES}"))
}

fn number<T: TryFrom<i64>>(part: &str, value: &str, low: i64, high: i64) -> Result<T> {
    value
        .parse::<i64>()
        .ok()
        .filter(|n| (low..=high).contains(n) && (*n != 0 || low == 0))
        .and_then(|n| T::try_from(n).ok())
        .ok_or_else(|| {
            refuse(
                part,
                &format!("{value} is not a number from {low} to {high}"),
            )
        })
}

/// A comma list, sorted, each item once.
fn list<T: Ord>(value: &str, one: impl Fn(&str) -> Result<T>) -> Result<Vec<T>> {
    let mut items = value
        .split(',')
        .map(|v| one(v.trim()))
        .collect::<Result<Vec<T>>>()?;
    items.sort();
    items.dedup();
    Ok(items)
}

fn weekday(value: &str) -> Option<Weekday> {
    Some(match value {
        "MO" => Weekday::Monday,
        "TU" => Weekday::Tuesday,
        "WE" => Weekday::Wednesday,
        "TH" => Weekday::Thursday,
        "FR" => Weekday::Friday,
        "SA" => Weekday::Saturday,
        "SU" => Weekday::Sunday,
        _ => return None,
    })
}

fn weekday_code(day: Weekday) -> &'static str {
    match day {
        Weekday::Monday => "MO",
        Weekday::Tuesday => "TU",
        Weekday::Wednesday => "WE",
        Weekday::Thursday => "TH",
        Weekday::Friday => "FR",
        Weekday::Saturday => "SA",
        Weekday::Sunday => "SU",
    }
}

fn by_day(part: &str, value: &str) -> Result<ByDay> {
    let bad = || {
        refuse(
            part,
            &format!("{value} is not a weekday such as MO, 2TU or -1FR"),
        )
    };
    let split = value.len().checked_sub(2).ok_or_else(bad)?;
    let (nth, code) = value.split_at(split);
    let day = weekday(code).ok_or_else(bad)?;
    let nth = match nth {
        "" => None,
        n => Some(
            n.trim_start_matches('+')
                .parse::<i16>()
                .ok()
                .filter(|n| *n != 0 && (-53..=53).contains(n))
                .ok_or_else(bad)?,
        ),
    };
    Ok(ByDay { nth, day })
}

fn digits(value: &str, range: std::ops::Range<usize>) -> Option<i64> {
    value.get(range)?.parse().ok()
}

fn until(part: &str, value: &str) -> Result<Until> {
    let bad = || {
        refuse(
            part,
            &format!("{value} is not a date such as 20270331, 20270331T090000 or 20270331T090000Z"),
        )
    };
    let day = || -> Option<Date> {
        Date::new(
            i16::try_from(digits(value, 0..4)?).ok()?,
            i8::try_from(digits(value, 4..6)?).ok()?,
            i8::try_from(digits(value, 6..8)?).ok()?,
        )
        .ok()
    };
    let time = || -> Option<Time> {
        if value.get(8..9)? != "T" {
            return None;
        }
        Time::new(
            i8::try_from(digits(value, 9..11)?).ok()?,
            i8::try_from(digits(value, 11..13)?).ok()?,
            i8::try_from(digits(value, 13..15)?).ok()?,
            0,
        )
        .ok()
    };
    match value.len() {
        8 => day().map(Until::Day).ok_or_else(bad),
        15 => Some(Until::Local(
            day().ok_or_else(bad)?.to_datetime(time().ok_or_else(bad)?),
        ))
        .ok_or_else(bad),
        16 if value.ends_with('Z') => {
            let local = day().ok_or_else(bad)?.to_datetime(time().ok_or_else(bad)?);
            let at = local
                .to_zoned(TimeZone::UTC)
                .map_err(|_| bad())?
                .timestamp()
                .as_millisecond();
            Ok(Until::Utc(at))
        }
        _ => Err(bad()),
    }
}

impl Rrule {
    pub(super) fn new(freq: Freq) -> Rrule {
        Rrule {
            freq,
            interval: 1,
            count: None,
            until: None,
            by_month: Vec::new(),
            by_month_day: Vec::new(),
            by_day: Vec::new(),
            by_hour: Vec::new(),
            by_minute: Vec::new(),
            by_set_pos: Vec::new(),
            wkst: Weekday::Monday,
        }
    }

    pub(super) fn parse(text: &str) -> Result<Rrule> {
        let text = text.trim();
        let body = strip_prefix(text).unwrap_or(text).trim();
        if body.contains(['\n', '\r']) {
            return Err(refuse(
                body,
                "give one RRULE line, without DTSTART, RDATE or EXDATE",
            ));
        }
        let mut rule = Rrule::new(Freq::Daily);
        let mut freq = None;
        let mut seen: Vec<String> = Vec::new();
        for part in body.split(';').map(str::trim).filter(|p| !p.is_empty()) {
            let (key, value) = part
                .split_once('=')
                .ok_or_else(|| refuse(part, "write each part as KEY=VALUE"))?;
            let key = key.trim().to_ascii_uppercase();
            let value = value.trim().to_ascii_uppercase();
            if seen.contains(&key) {
                return Err(refuse(part, &format!("{key} is given twice")));
            }
            seen.push(key.clone());
            match key.as_str() {
                "FREQ" => {
                    freq = Some(Freq::parse(&value).ok_or_else(|| {
                        refuse(
                            part,
                            &format!(
                                "{value} is not a FREQ: use MINUTELY, HOURLY, DAILY, WEEKLY, \
                                 MONTHLY or YEARLY"
                            ),
                        )
                    })?)
                }
                "INTERVAL" => rule.interval = number(part, &value, 1, i64::from(MAX_INTERVAL))?,
                "COUNT" => rule.count = Some(number(part, &value, 1, i64::from(MAX_COUNT))?),
                "UNTIL" => rule.until = Some(until(part, &value)?),
                "BYMONTH" => rule.by_month = list(&value, |v| number(part, v, 1, 12))?,
                "BYMONTHDAY" => rule.by_month_day = list(&value, |v| number(part, v, -31, 31))?,
                "BYDAY" => {
                    let mut days = value
                        .split(',')
                        .map(|v| by_day(part, v.trim()))
                        .collect::<Result<Vec<_>>>()?;
                    days.sort_by_key(|d| (d.day.to_monday_zero_offset(), d.nth));
                    days.dedup();
                    rule.by_day = days;
                }
                "BYHOUR" => rule.by_hour = list(&value, |v| number(part, v, 0, 23))?,
                "BYMINUTE" => rule.by_minute = list(&value, |v| number(part, v, 0, 59))?,
                "BYSETPOS" => rule.by_set_pos = list(&value, |v| number(part, v, -366, 366))?,
                "WKST" => {
                    rule.wkst = weekday(&value).ok_or_else(|| {
                        refuse(part, &format!("{value} is not a weekday such as MO"))
                    })?
                }
                "DTSTART" => {
                    return Err(refuse(
                        part,
                        "DTSTART is not accepted in the text: write \"starting 5 jan\" in \
                         English, or send starts_at",
                    ))
                }
                "BYSECOND" | "BYYEARDAY" | "BYWEEKNO" => {
                    return Err(refuse(part, &format!("{key} is not supported")))
                }
                _ => {
                    return Err(refuse(
                        part,
                        &format!(
                            "{key} is not a part Zirkular reads: use FREQ, INTERVAL, COUNT, \
                             UNTIL, BYMONTH, BYMONTHDAY, BYDAY, BYHOUR, BYMINUTE, BYSETPOS or WKST"
                        ),
                    ))
                }
            }
        }
        rule.freq = freq.ok_or_else(|| {
            refuse(
                body,
                "there is no FREQ: start with FREQ=DAILY, FREQ=WEEKLY, FREQ=MONTHLY, \
                 FREQ=YEARLY, FREQ=HOURLY or FREQ=MINUTELY",
            )
        })?;
        if rule.count.is_some() && rule.until.is_some() {
            return Err(refuse(body, "give COUNT or UNTIL, not both"));
        }
        if rule.by_day.iter().any(|d| d.nth.is_some())
            && !matches!(rule.freq, Freq::Monthly | Freq::Yearly)
        {
            return Err(refuse(
                body,
                "a BYDAY with a number, such as 2TU, needs FREQ=MONTHLY or FREQ=YEARLY",
            ));
        }
        if rule.freq == Freq::Weekly && !rule.by_month_day.is_empty() {
            return Err(refuse(body, "BYMONTHDAY does not go with FREQ=WEEKLY"));
        }
        Ok(rule)
    }

    /// The parts that pick days and times, with what the rule leaves out taken
    /// from the start's local day.
    fn filters(&self, anchor: Date) -> Filters {
        let mut f = Filters {
            months: self.by_month.clone(),
            month_days: self.by_month_day.clone(),
            days: self.by_day.clone(),
            hours: self.by_hour.clone(),
            minutes: self.by_minute.clone(),
        };
        if self.by_month_day.is_empty() && self.by_day.is_empty() {
            match self.freq {
                Freq::Weekly => f.days = vec![ByDay::every(anchor.weekday())],
                Freq::Monthly => f.month_days = vec![anchor.day()],
                Freq::Yearly => {
                    if f.months.is_empty() {
                        f.months = vec![anchor.month()];
                    }
                    f.month_days = vec![anchor.day()];
                }
                _ => {}
            }
        }
        if self.freq >= Freq::Daily && f.hours.is_empty() {
            f.hours = vec![0];
        }
        if self.freq >= Freq::Hourly && f.minutes.is_empty() {
            f.minutes = vec![0];
        }
        f
    }

    /// The minutes of the day a daily or slower rule gives.
    pub(super) fn times_of_day(&self) -> Option<Vec<i64>> {
        if self.freq < Freq::Daily {
            return None;
        }
        let f = self.filters(Date::constant(2000, 1, 1));
        Some(
            f.hours
                .iter()
                .flat_map(|h| {
                    f.minutes
                        .iter()
                        .map(move |m| i64::from(*h) * 60 + i64::from(*m))
                })
                .collect(),
        )
    }

    fn day_matches(&self, f: &Filters, day: Date) -> bool {
        (f.months.is_empty() || f.months.contains(&day.month()))
            && (f.month_days.is_empty() || f.month_days.iter().any(|md| month_day_is(day, *md)))
            && (f.days.is_empty() || f.days.iter().any(|d| self.by_day_is(*d, day)))
    }

    fn by_day_is(&self, by: ByDay, day: Date) -> bool {
        if day.weekday() != by.day {
            return false;
        }
        let Some(nth) = by.nth else { return true };
        let in_year = self.freq == Freq::Yearly && self.by_month.is_empty();
        let (index, total) = if in_year {
            (day.day_of_year(), day.days_in_year())
        } else {
            (i16::from(day.day()), i16::from(day.days_in_month()))
        };
        nth == (index - 1) / 7 + 1 || nth == -((total - index) / 7 + 1)
    }

    /// The period holding local time `at`, counted from the start's day.
    fn index_at(&self, anchor: Date, at: DateTime) -> i64 {
        let interval = i64::from(self.interval);
        let days = epoch_day(at.date()) - epoch_day(anchor);
        let minutes = days * MINUTES_PER_DAY + minute_of_day(at);
        let periods = match self.freq {
            Freq::Minutely => minutes.div_euclid(interval),
            Freq::Hourly => minutes.div_euclid(interval * 60),
            Freq::Daily => days.div_euclid(interval),
            Freq::Weekly => {
                let weeks = (epoch_day(week_start(at.date(), self.wkst))
                    - epoch_day(week_start(anchor, self.wkst)))
                    / 7;
                weeks.div_euclid(interval)
            }
            Freq::Monthly => {
                (civil::month_index(at.date()) - civil::month_index(anchor)).div_euclid(interval)
            }
            Freq::Yearly => (i64::from(at.year()) - i64::from(anchor.year())).div_euclid(interval),
        };
        periods.max(0)
    }

    /// The local times of period `k`, and the next period worth a look.
    fn period(&self, f: &Filters, anchor: Date, k: i64) -> Option<(Vec<DateTime>, i64)> {
        let step = k.checked_mul(i64::from(self.interval))?;
        let mut found = Vec::new();
        if self.freq <= Freq::Hourly {
            let unit = if self.freq == Freq::Hourly { 60 } else { 1 };
            let length = i64::from(self.interval) * unit;
            let start = step.checked_mul(unit)?;
            let offset = start.div_euclid(MINUTES_PER_DAY);
            let minute = start.rem_euclid(MINUTES_PER_DAY);
            let day = from_epoch_day(epoch_day(anchor) + offset)?;
            let first_at = |boundary: i64| ((boundary + length - 1).div_euclid(length)).max(k + 1);
            if !self.day_matches(f, day) {
                return Some((found, first_at((offset + 1) * MINUTES_PER_DAY)));
            }
            let hour = minute / 60;
            if !f.hours.is_empty() && !f.hours.iter().any(|h| i64::from(*h) == hour) {
                return Some((found, first_at((start.div_euclid(60) + 1) * 60)));
            }
            let at =
                |m: i64| Some(day.at(i8::try_from(m / 60).ok()?, i8::try_from(m % 60).ok()?, 0, 0));
            if self.freq == Freq::Hourly {
                found.extend(
                    f.minutes
                        .iter()
                        .filter_map(|m| at(hour * 60 + i64::from(*m))),
                );
            } else if f.minutes.is_empty() || f.minutes.iter().any(|m| i64::from(*m) == minute % 60)
            {
                found.extend(at(minute));
            }
        } else {
            let (first, last) = self.days_of(anchor, step)?;
            let mut day = first;
            while day <= last {
                if self.day_matches(f, day) {
                    for h in &f.hours {
                        for m in &f.minutes {
                            found.push(day.at(*h, *m, 0, 0));
                        }
                    }
                }
                day = day.tomorrow().ok()?;
            }
            found.sort();
        }
        Some((pick(found, &self.by_set_pos), k + 1))
    }

    /// The first and last day of the period `step` periods after the start's.
    fn days_of(&self, anchor: Date, step: i64) -> Option<(Date, Date)> {
        Some(match self.freq {
            Freq::Daily => {
                let day = from_epoch_day(epoch_day(anchor) + step)?;
                (day, day)
            }
            Freq::Weekly => {
                let first = from_epoch_day(epoch_day(week_start(anchor, self.wkst)) + 7 * step)?;
                (first, from_epoch_day(epoch_day(first) + 6)?)
            }
            Freq::Monthly => {
                let first = civil::first_of_month_index(civil::month_index(anchor) + step)?;
                (first, first.last_of_month())
            }
            Freq::Yearly => {
                let year = i16::try_from(i64::from(anchor.year()) + step).ok()?;
                (Date::new(year, 1, 1).ok()?, Date::new(year, 12, 31).ok()?)
            }
            Freq::Minutely | Freq::Hourly => return None,
        })
    }

    /// The local times the rule gives from the period holding `start` on.
    pub(super) fn civil_from(&self, anchor: Date, start: DateTime) -> Civil<'_> {
        Civil {
            rule: self,
            filters: self.filters(anchor),
            anchor,
            k: self.index_at(anchor, start),
            ready: VecDeque::new(),
            empty: 0,
        }
    }

    /// The rule in plain English.
    pub(super) fn sentence(&self, anchor: Date, tz: &TimeZone) -> String {
        let f = self.filters(anchor);
        let mut s = self.base(&f);
        if let Some(times) = self.times_of_day() {
            let mut times = times;
            times.sort_unstable();
            times.dedup();
            s.push_str(" at ");
            s.push_str(&clock_list(&times));
        }
        match self.until {
            Some(Until::Day(day)) => s.push_str(&format!(", until {}", long_date(day))),
            Some(Until::Local(at)) => s.push_str(&format!(
                ", until {} at {}",
                long_date(at.date()),
                clock(minute_of_day(at))
            )),
            Some(Until::Utc(at)) => {
                let local = civil::local(tz, at);
                s.push_str(&format!(
                    ", until {} at {}",
                    long_date(local.date()),
                    clock(minute_of_day(local))
                ));
            }
            None => {}
        }
        if let Some(count) = self.count {
            s.push_str(&format!(
                ", {count} time{}",
                if count == 1 { "" } else { "s" }
            ));
        }
        s
    }

    fn base(&self, f: &Filters) -> String {
        let n = self.interval;
        let weekdays: Vec<Weekday> = f
            .days
            .iter()
            .filter(|d| d.nth.is_none())
            .map(|d| d.day)
            .collect();
        let plain_days = f.days.iter().all(|d| d.nth.is_none());
        let days_phrase = || {
            if is_weekdays(&weekdays) {
                "weekday".to_string()
            } else {
                weekday_list(&weekdays)
            }
        };
        if !self.by_set_pos.is_empty() {
            let positions: Vec<String> = self
                .by_set_pos
                .iter()
                .map(|p| position(i64::from(*p)))
                .collect();
            let of = if !f.days.is_empty() && plain_days {
                if is_weekdays(&weekdays) {
                    "its weekdays".to_string()
                } else {
                    format!("its {}", plural_days(&weekdays))
                }
            } else {
                "its periods".to_string()
            };
            return format!(
                "{} on the {} of {of}",
                every(n, unit(self.freq)),
                join(&positions)
            );
        }
        match self.freq {
            Freq::Minutely => format!("{}{}", every(n, "minute"), self.limits(f, true)),
            Freq::Hourly => {
                let minutes = if f.minutes == [0] {
                    String::new()
                } else {
                    let list: Vec<String> = f.minutes.iter().map(i8::to_string).collect();
                    format!(" at minute {}", join(&list))
                };
                format!("{}{minutes}{}", every(n, "hour"), self.limits(f, true))
            }
            Freq::Daily => {
                if n == 1 && !f.days.is_empty() && f.month_days.is_empty() && plain_days {
                    format!("Every {}{}", days_phrase(), months_phrase(&f.months))
                } else {
                    format!("{}{}", every(n, "day"), self.limits(f, false))
                }
            }
            Freq::Weekly => {
                let months = months_phrase(&f.months);
                if self.by_day.is_empty() {
                    format!("{} on {}{months}", every(n, "week"), days_phrase())
                } else if n == 1 {
                    format!("Every {}{months}", days_phrase())
                } else {
                    format!("{} on {}{months}", every(n, "week"), days_phrase())
                }
            }
            Freq::Monthly => {
                let months = &f.months;
                if !f.days.is_empty() && f.month_days.is_empty() && !plain_days {
                    let of = if months.is_empty() {
                        if n == 1 {
                            "every month".to_string()
                        } else {
                            format!("every {n} months")
                        }
                    } else {
                        month_list(months)
                    };
                    format!("The {} of {of}", nth_days(&f.days))
                } else if !f.days.is_empty() && f.month_days.is_empty() {
                    format!(
                        "{} on {}{}",
                        every(n, "month"),
                        plural_days(&weekdays),
                        months_phrase(months)
                    )
                } else {
                    let on = month_days(&f.month_days);
                    let when = if f.days.is_empty() {
                        String::new()
                    } else {
                        format!(" when it is a {}", weekday_list(&weekdays))
                    };
                    if n == 1 && *months == [1, 4, 7, 10] {
                        format!("Every quarter on the {on}{when}")
                    } else if months.is_empty() {
                        format!("{} on the {on}{when}", every(n, "month"))
                    } else {
                        format!(
                            "{} on the {on} of {}{when}",
                            every(n, "month"),
                            month_list(months)
                        )
                    }
                }
            }
            Freq::Yearly => {
                let months = month_list(&f.months);
                let what = if !f.days.is_empty() && f.month_days.is_empty() && !plain_days {
                    if f.months.is_empty() {
                        format!("the {}", nth_days(&f.days))
                    } else {
                        format!("the {} of {months}", nth_days(&f.days))
                    }
                } else if f.month_days.len() == 1 && f.month_days[0] > 0 && f.days.is_empty() {
                    format!("{} {months}", f.month_days[0])
                } else if f.days.is_empty() {
                    format!("the {} of {months}", month_days(&f.month_days))
                } else {
                    format!("{} in {months}", plural_days(&weekdays))
                };
                format!("{} on {what}", every(n, "year"))
            }
        }
    }

    /// The day, month and hour limits of a daily or faster rule.
    fn limits(&self, f: &Filters, hours: bool) -> String {
        let mut s = String::new();
        if hours && !f.hours.is_empty() {
            let list: Vec<String> = f.hours.iter().map(|h| format!("{h:02}")).collect();
            s.push_str(&format!(" in hour {}", join(&list)));
        }
        let weekdays: Vec<Weekday> = f.days.iter().map(|d| d.day).collect();
        if !weekdays.is_empty() {
            if is_weekdays(&weekdays) {
                s.push_str(" on weekdays");
            } else {
                s.push_str(&format!(" on {}", weekday_list(&weekdays)));
            }
        }
        if !f.month_days.is_empty() {
            s.push_str(&format!(" on the {}", month_days(&f.month_days)));
        }
        s.push_str(&months_phrase(&f.months));
        s
    }
}

impl fmt::Display for Rrule {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result {
        let numbers = |items: &[i8]| {
            items
                .iter()
                .map(i8::to_string)
                .collect::<Vec<_>>()
                .join(",")
        };
        write!(out, "FREQ={}", self.freq.as_str())?;
        if self.interval != 1 {
            write!(out, ";INTERVAL={}", self.interval)?;
        }
        if let Some(count) = self.count {
            write!(out, ";COUNT={count}")?;
        }
        match self.until {
            Some(Until::Day(day)) => write!(out, ";UNTIL={}", day.strftime("%Y%m%d"))?,
            Some(Until::Local(at)) => write!(out, ";UNTIL={}", at.strftime("%Y%m%dT%H%M%S"))?,
            Some(Until::Utc(at)) => {
                let at = civil::local(&TimeZone::UTC, at);
                write!(out, ";UNTIL={}Z", at.strftime("%Y%m%dT%H%M%S"))?;
            }
            None => {}
        }
        if !self.by_month.is_empty() {
            write!(out, ";BYMONTH={}", numbers(&self.by_month))?;
        }
        if !self.by_month_day.is_empty() {
            write!(out, ";BYMONTHDAY={}", numbers(&self.by_month_day))?;
        }
        if !self.by_day.is_empty() {
            let days: Vec<String> = self
                .by_day
                .iter()
                .map(|d| {
                    format!(
                        "{}{}",
                        d.nth.map(|n| n.to_string()).unwrap_or_default(),
                        weekday_code(d.day)
                    )
                })
                .collect();
            write!(out, ";BYDAY={}", days.join(","))?;
        }
        if !self.by_hour.is_empty() {
            write!(out, ";BYHOUR={}", numbers(&self.by_hour))?;
        }
        if !self.by_minute.is_empty() {
            write!(out, ";BYMINUTE={}", numbers(&self.by_minute))?;
        }
        if !self.by_set_pos.is_empty() {
            let positions: Vec<String> = self.by_set_pos.iter().map(i32::to_string).collect();
            write!(out, ";BYSETPOS={}", positions.join(","))?;
        }
        if self.wkst != Weekday::Monday {
            write!(out, ";WKST={}", weekday_code(self.wkst))?;
        }
        Ok(())
    }
}

struct Filters {
    months: Vec<i8>,
    month_days: Vec<i8>,
    days: Vec<ByDay>,
    hours: Vec<i8>,
    minutes: Vec<i8>,
}

/// The local times of a rule, period by period.
pub(super) struct Civil<'a> {
    rule: &'a Rrule,
    filters: Filters,
    anchor: Date,
    k: i64,
    ready: VecDeque<DateTime>,
    /// Periods in a row that gave nothing.
    empty: u32,
}

impl Iterator for Civil<'_> {
    type Item = DateTime;

    fn next(&mut self) -> Option<DateTime> {
        loop {
            if let Some(at) = self.ready.pop_front() {
                return Some(at);
            }
            if self.empty >= max_empty_periods(self.rule.freq) {
                return None;
            }
            let (found, next) = self.rule.period(&self.filters, self.anchor, self.k)?;
            self.empty = if found.is_empty() { self.empty + 1 } else { 0 };
            self.ready.extend(found);
            self.k = next;
        }
    }
}

fn month_day_is(day: Date, month_day: i8) -> bool {
    if month_day > 0 {
        day.day() == month_day
    } else {
        day.day() == day.days_in_month() + month_day + 1
    }
}

/// The `BYSETPOS` picks of one period's sorted times.
fn pick(found: Vec<DateTime>, positions: &[i32]) -> Vec<DateTime> {
    if positions.is_empty() {
        return found;
    }
    let n = i64::try_from(found.len()).unwrap_or(i64::MAX);
    let mut picked: Vec<DateTime> = positions
        .iter()
        .filter_map(|p| {
            let p = i64::from(*p);
            let i = if p > 0 { p - 1 } else { n + p };
            usize::try_from(i).ok().and_then(|i| found.get(i)).copied()
        })
        .collect();
    picked.sort();
    picked.dedup();
    picked
}

fn unit(freq: Freq) -> &'static str {
    match freq {
        Freq::Minutely => "minute",
        Freq::Hourly => "hour",
        Freq::Daily => "day",
        Freq::Weekly => "week",
        Freq::Monthly => "month",
        Freq::Yearly => "year",
    }
}

fn every(n: u32, unit: &str) -> String {
    if n == 1 {
        format!("Every {unit}")
    } else {
        format!("Every {n} {unit}s")
    }
}

fn plural_days(days: &[Weekday]) -> String {
    let mut days = days.to_vec();
    days.sort_by_key(|d| d.to_monday_zero_offset());
    days.dedup();
    join(
        &days
            .iter()
            .map(|d| format!("{}s", civil::weekday_name(*d)))
            .collect::<Vec<_>>(),
    )
}

fn nth_days(days: &[ByDay]) -> String {
    join(
        &days
            .iter()
            .map(|d| match d.nth {
                Some(n) => format!("{} {}", position(i64::from(n)), civil::weekday_name(d.day)),
                None => civil::weekday_name(d.day).to_string(),
            })
            .collect::<Vec<_>>(),
    )
}

fn month_days(days: &[i8]) -> String {
    let mut positive: Vec<String> = days
        .iter()
        .filter(|d| **d > 0)
        .map(|d| ordinal(i64::from(*d)))
        .collect();
    let negative = days
        .iter()
        .filter(|d| **d < 0)
        .map(|d| format!("{} day", position(i64::from(*d))));
    positive.extend(negative);
    join(&positive)
}

fn month_list(months: &[i8]) -> String {
    join(
        &months
            .iter()
            .map(|m| month_name(*m).to_string())
            .collect::<Vec<_>>(),
    )
}

fn months_phrase(months: &[i8]) -> String {
    if months.is_empty() {
        String::new()
    } else {
        format!(" in {}", month_list(months))
    }
}
