//! cron, five fields: minute, hour, day of month, month, day of week. When
//! both day fields are restricted, a day matches either one (standard cron).

use std::collections::VecDeque;
use std::fmt;

use jiff::civil::{Date, DateTime, Weekday};

use super::civil::{self, clock, clock_list, is_weekdays, join, month_name, ordinal, weekday_list};
use super::EXAMPLES;
use crate::error::{Error, Result};

const FIELDS: [&str; 5] = ["minute", "hour", "day-of-month", "month", "day-of-week"];
const MONTH_NAMES: [&str; 12] = [
    "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec",
];
const DAY_NAMES: [&str; 7] = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"];
/// Days in a row without a match before a search gives up: a day of month
/// that no month has never comes.
const MAX_EMPTY_DAYS: u32 = 366 * 30;
/// Up to this many times a day are listed one by one in a sentence.
const LISTED_TIMES: usize = 4;

pub(super) struct Cron {
    fields: Vec<String>,
    minutes: Vec<u8>,
    hours: Vec<u8>,
    month_days: Vec<u8>,
    months: Vec<u8>,
    /// 0 is Sunday.
    weekdays: Vec<u8>,
    any_month_day: bool,
    any_weekday: bool,
}

fn is_atom(atom: &str) -> bool {
    atom == "*"
        || (!atom.is_empty() && atom.bytes().all(|b| b.is_ascii_digit()))
        || MONTH_NAMES.contains(&atom)
        || DAY_NAMES.contains(&atom)
}

/// Whether a text is meant as cron: five fields, starting with a number or `*`.
pub(super) fn looks_like(text: &str) -> bool {
    let fields: Vec<&str> = text.split_whitespace().collect();
    fields.len() == FIELDS.len()
        && text.starts_with(|c: char| c.is_ascii_digit() || c == '*')
        && fields.iter().all(|field| {
            field
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || "*,-/?#".contains(c))
        })
}

fn refuse(field: &str, value: &str, problem: &str) -> Error {
    Error::Invalid(format!("cron {field} {value:?}: {problem}. {EXAMPLES}"))
}

fn value(field: &str, text: &str, low: u8, high: u8, names: &[&str], base: u8) -> Result<u8> {
    let named = names
        .iter()
        .position(|n| *n == text)
        .and_then(|i| u8::try_from(i).ok())
        .map(|i| i + base);
    named
        .or_else(|| text.parse::<u8>().ok())
        .filter(|v| (low..=high).contains(v))
        .ok_or_else(|| refuse(field, text, &format!("{text} is outside {low}-{high}")))
}

fn field(name: &str, text: &str, low: u8, high: u8, names: &[&str], base: u8) -> Result<Vec<u8>> {
    if let Some(atom) = text
        .split([',', '-', '/'])
        .find(|a| !a.is_empty() && !is_atom(a))
    {
        let problem = if atom.contains(['l', 'w', '#', '?']) {
            "L, W, # and ? are not supported".to_string()
        } else {
            format!("{atom} is not a number or a name")
        };
        return Err(refuse(name, text, &problem));
    }
    let mut values = Vec::new();
    for item in text.split(',') {
        let (range, step) = match item.split_once('/') {
            Some((range, step)) => {
                let step: u8 = step.parse().ok().filter(|s| *s > 0).ok_or_else(|| {
                    refuse(
                        name,
                        text,
                        &format!("step {step} is not a whole number above 0"),
                    )
                })?;
                (range, step)
            }
            None => (item, 1),
        };
        let (first, last) = if range == "*" {
            (low, high)
        } else if let Some((a, b)) = range.split_once('-') {
            (
                value(name, a, low, high, names, base)?,
                value(name, b, low, high, names, base)?,
            )
        } else {
            let a = value(name, range, low, high, names, base)?;
            (a, if item.contains('/') { high } else { a })
        };
        if first > last {
            return Err(refuse(
                name,
                text,
                &format!("the range {range} runs backwards"),
            ));
        }
        values.extend((first..=last).step_by(usize::from(step)));
    }
    values.sort_unstable();
    values.dedup();
    Ok(values)
}

impl Cron {
    pub(super) fn parse(text: &str) -> Result<Cron> {
        let fields: Vec<String> = text.split_whitespace().map(str::to_string).collect();
        if fields.len() != FIELDS.len() {
            return Err(Error::Invalid(format!(
                "cron {text:?} has {} fields: cron takes five, minute hour day-of-month month \
                 day-of-week. {EXAMPLES}",
                fields.len()
            )));
        }
        let lower: Vec<String> = fields.iter().map(|f| f.to_ascii_lowercase()).collect();
        let mut weekdays = field(FIELDS[4], &lower[4], 0, 7, &DAY_NAMES, 0)?;
        if weekdays.contains(&7) {
            weekdays.retain(|d| *d != 7);
            weekdays.push(0);
            weekdays.sort_unstable();
            weekdays.dedup();
        }
        Ok(Cron {
            minutes: field(FIELDS[0], &lower[0], 0, 59, &[], 0)?,
            hours: field(FIELDS[1], &lower[1], 0, 23, &[], 0)?,
            month_days: field(FIELDS[2], &lower[2], 1, 31, &[], 0)?,
            months: field(FIELDS[3], &lower[3], 1, 12, &MONTH_NAMES, 1)?,
            weekdays,
            any_month_day: lower[2].starts_with('*'),
            any_weekday: lower[4].starts_with('*'),
            fields,
        })
    }

    pub(super) fn times_of_day(&self) -> Vec<i64> {
        let mut times: Vec<i64> = self
            .hours
            .iter()
            .flat_map(|h| {
                self.minutes
                    .iter()
                    .map(move |m| i64::from(*h) * 60 + i64::from(*m))
            })
            .collect();
        times.sort_unstable();
        times
    }

    fn month_matches(&self, day: Date) -> bool {
        u8::try_from(day.month()).is_ok_and(|m| self.months.contains(&m))
    }

    fn day_matches(&self, day: Date) -> bool {
        let by_month_day = u8::try_from(day.day()).is_ok_and(|d| self.month_days.contains(&d));
        let by_weekday = u8::try_from(day.weekday().to_sunday_zero_offset())
            .is_ok_and(|d| self.weekdays.contains(&d));
        if self.any_month_day || self.any_weekday {
            by_month_day && by_weekday
        } else {
            by_month_day || by_weekday
        }
    }

    /// The local times from the day of `start` on.
    pub(super) fn civil_from(&self, start: DateTime) -> Civil<'_> {
        Civil {
            cron: self,
            times: self.times_of_day(),
            day: Some(start.date()),
            ready: VecDeque::new(),
            empty: 0,
        }
    }

    fn weekday_set(&self) -> Vec<Weekday> {
        self.weekdays
            .iter()
            .filter_map(|d| Weekday::from_sunday_zero_offset(i8::try_from(*d).ok()?).ok())
            .collect()
    }

    /// The rule in plain English.
    pub(super) fn sentence(&self) -> String {
        let times = self.times_of_day();
        let weekdays = self.weekday_set();
        let all_weekdays = weekdays.len() == 7;
        let all_month_days = self.month_days.len() == 31;
        let named_days = if is_weekdays(&weekdays) {
            ("weekday".to_string(), "weekdays".to_string())
        } else {
            let list = weekday_list(&weekdays);
            (list.clone(), list)
        };
        let month_days = join(
            &self
                .month_days
                .iter()
                .map(|d| ordinal(i64::from(*d)))
                .collect::<Vec<_>>(),
        );
        let by_month_day = self.any_weekday || (!self.any_month_day && !all_month_days);
        let by_weekday = self.any_month_day || (!self.any_weekday && !all_weekdays);
        // (`Every …` before a time, ` on …` after a frequency)
        let (every, on) = match (
            !all_month_days && by_month_day,
            !all_weekdays && by_weekday,
            self.any_month_day || self.any_weekday,
        ) {
            (false, false, _) => ("Every day".to_string(), String::new()),
            (false, true, _) => (
                format!("Every {}", named_days.0),
                format!(" on {}", named_days.1),
            ),
            (true, false, _) => (
                format!("Every month on the {month_days}"),
                format!(" on the {month_days} of the month"),
            ),
            (true, true, false) => (
                format!(
                    "Every month on the {month_days}, or every {},",
                    named_days.0
                ),
                format!(" on the {month_days} of the month or on {}", named_days.1),
            ),
            (true, true, true) => (
                format!(
                    "Every {} that is the {month_days} of the month",
                    named_days.0
                ),
                format!(
                    " on {} that are the {month_days} of the month",
                    named_days.1
                ),
            ),
        };
        let months = if self.months.len() == 12 {
            String::new()
        } else {
            let names: Vec<String> = self
                .months
                .iter()
                .map(|m| month_name(i8::try_from(*m).unwrap_or(0)).to_string())
                .collect();
            format!(" in {}", join(&names))
        };
        if times.len() <= LISTED_TIMES {
            return format!("{every} at {}{months}", clock_list(&times));
        }
        let gaps: Vec<i64> = times.windows(2).map(|p| p[1] - p[0]).collect();
        let (first, last) = (times[0], times[times.len() - 1]);
        let span = |whole_day: bool| {
            if whole_day {
                String::new()
            } else {
                format!(" from {} to {}", clock(first), clock(last))
            }
        };
        match gaps.first() {
            Some(gap) if gaps.iter().all(|g| g == gap) => {
                let whole_day = first < *gap && last + gap >= civil::MINUTES_PER_DAY;
                let every_gap = if gap % 60 == 0 {
                    match gap / 60 {
                        1 => "Every hour".to_string(),
                        n => format!("Every {n} hours"),
                    }
                } else {
                    format!("Every {gap} minutes")
                };
                format!("{every_gap}{}{on}{months}", span(whole_day && first == 0))
            }
            _ => format!("{} times a day{}{on}{months}", times.len(), span(false)),
        }
    }
}

impl fmt::Display for Cron {
    fn fmt(&self, out: &mut fmt::Formatter<'_>) -> fmt::Result {
        out.write_str(&self.fields.join(" "))
    }
}

/// The local times of a cron, day by day.
pub(super) struct Civil<'a> {
    cron: &'a Cron,
    times: Vec<i64>,
    day: Option<Date>,
    ready: VecDeque<DateTime>,
    empty: u32,
}

impl Iterator for Civil<'_> {
    type Item = DateTime;

    fn next(&mut self) -> Option<DateTime> {
        loop {
            if let Some(at) = self.ready.pop_front() {
                return Some(at);
            }
            if self.empty >= MAX_EMPTY_DAYS {
                return None;
            }
            let day = self.day?;
            if !self.cron.month_matches(day) {
                self.empty += u32::from(day.days_in_month().unsigned_abs());
                self.day = day.last_of_month().tomorrow().ok();
                continue;
            }
            if self.cron.day_matches(day) {
                self.empty = 0;
                for minute in &self.times {
                    let (h, m) = (
                        i8::try_from(minute / 60).ok()?,
                        i8::try_from(minute % 60).ok()?,
                    );
                    self.ready.push_back(day.at(h, m, 0, 0));
                }
            } else {
                self.empty += 1;
            }
            self.day = day.tomorrow().ok();
        }
    }
}
