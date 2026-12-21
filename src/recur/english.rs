//! English rule texts, read into an RRULE. The phrases the wire contract
//! lists, and the clauses `at`, `until`, `for N times` and `starting`.

use jiff::civil::{Date, Weekday};
use jiff::tz::TimeZone;

use super::civil::{self, WEEKDAYS};
use super::rrule::{ByDay, Freq, Rrule, Until};
use super::EXAMPLES;
use crate::error::{Error, Result};

const MAX_COUNT: u32 = 10_000;
const MAX_INTERVAL: u32 = 1_000;
const QUARTER_MONTHS: [i8; 4] = [1, 4, 7, 10];
const WEEKEND: [Weekday; 2] = [Weekday::Saturday, Weekday::Sunday];
/// Years tried forward for a date written without one (29 February waits for
/// a leap year).
const YEARS_AHEAD: i16 = 8;

pub(super) struct English {
    pub(super) rule: Rrule,
    /// The start the text names, as in "every monday starting 5 jan".
    pub(super) starts_on: Option<Date>,
}

/// Read an English rule. `now` (ms) places dates written without a year: the
/// next such day from today, in `tz`.
pub(super) fn read(text: &str, tz: &TimeZone, now: i64) -> Result<English> {
    let lower = text.to_lowercase().replace(',', " ");
    let words: Vec<&str> = lower.split_whitespace().collect();
    let mut reader = Reader {
        words: &words,
        at: 0,
        stuck: 0,
        today: civil::local(tz, now).date(),
    };
    if let Some(english) = reader.phrase()? {
        return Ok(english);
    }
    let message = match words.get(reader.stuck..) {
        Some(rest) if rest.len() == words.len() => format!("could not understand {text:?}"),
        Some(rest) if !rest.is_empty() => {
            format!("could not understand \"{}\" in {text:?}", rest.join(" "))
        }
        _ => format!("text {text:?} stops too soon: say what repeats and when"),
    };
    Err(Error::Invalid(format!("{message}. {EXAMPLES}")))
}

struct Reader<'a> {
    words: &'a [&'a str],
    at: usize,
    /// The furthest word a reading failed at.
    stuck: usize,
    today: Date,
}

impl<'a> Reader<'a> {
    fn peek(&self) -> Option<&'a str> {
        self.words.get(self.at).copied()
    }

    fn peek_is(&self, options: &[&str]) -> bool {
        self.peek().is_some_and(|w| options.contains(&w))
    }

    fn take(&mut self, options: &[&str]) -> bool {
        let found = self.peek_is(options);
        if found {
            self.at += 1;
        }
        found
    }

    fn fail<T>(&mut self) -> Option<T> {
        self.stuck = self.stuck.max(self.at);
        None
    }

    /// `None` when the text is not understood; `Err` for a text understood
    /// and refused.
    fn phrase(&mut self) -> Result<Option<English>> {
        let Some(mut rule) = self.head() else {
            return Ok(None);
        };
        let mut starts_on = None;
        let mut times = None;
        while self.at < self.words.len() {
            let read = if self.take(&["at"]) && times.is_none() {
                self.times().map(|t| times = Some(t))
            } else if self.take(&["until", "till", "through"]) && rule.until.is_none() {
                self.date().map(|day| rule.until = Some(Until::Day(day)))
            } else if self.take(&["starting", "from", "beginning", "starts"]) && starts_on.is_none()
            {
                self.take(&["on"]);
                self.date().map(|day| starts_on = Some(day))
            } else if rule.count.is_none() {
                self.take(&["for"]);
                self.count().map(|n| rule.count = Some(n))
            } else {
                None
            };
            if read.is_none() {
                return Ok(self.fail());
            }
        }
        if let Some(times) = times {
            if rule.freq < Freq::Daily {
                return Err(Error::Invalid(format!(
                    "\"at\" sets a time of day, so it goes with days, weeks, months or years, \
                     such as \"every day at 9\"; a rule every few minutes or hours runs all day. \
                     {EXAMPLES}"
                )));
            }
            set_times(&mut rule, &times)?;
        }
        if rule.count.is_some() && rule.until.is_some() {
            return Err(Error::Invalid(format!(
                "give \"until\" or \"for N times\", not both. {EXAMPLES}"
            )));
        }
        Ok(Some(English { rule, starts_on }))
    }

    fn head(&mut self) -> Option<Rrule> {
        let word = match self.peek() {
            Some(word) => word,
            None => return self.fail(),
        };
        self.at += 1;
        match word {
            "every" | "each" => self.every(),
            "daily" => Some(Rrule::new(Freq::Daily)),
            "hourly" => Some(Rrule::new(Freq::Hourly)),
            "weekly" => self.with_on(Rrule::new(Freq::Weekly)),
            "monthly" => self.with_on(Rrule::new(Freq::Monthly)),
            "yearly" | "annually" => self.with_on(Rrule::new(Freq::Yearly)),
            "quarterly" => self.with_on(quarter()),
            "weekdays" => Some(weekly(&WEEKDAYS)),
            "weekends" => Some(weekly(&WEEKEND)),
            "the" => self.of_every_month(),
            _ => {
                self.at -= 1;
                self.fail()
            }
        }
    }

    fn every(&mut self) -> Option<Rrule> {
        if self.take(&["weekday", "weekdays"]) {
            return Some(weekly(&WEEKDAYS));
        }
        if self.take(&["weekend", "weekends"]) {
            return Some(weekly(&WEEKEND));
        }
        if self.peek().and_then(weekday).is_some() {
            let days = self.weekdays()?;
            return Some(weekly(&days));
        }
        let interval = if self.take(&["other"]) {
            2
        } else {
            match self.peek().map(str::parse::<u32>) {
                Some(Ok(n)) if (1..=MAX_INTERVAL).contains(&n) => {
                    self.at += 1;
                    n
                }
                Some(Ok(_)) => return self.fail(),
                _ => 1,
            }
        };
        let freq = match self.peek() {
            Some("minute" | "minutes" | "min" | "mins") => Freq::Minutely,
            Some("hour" | "hours") => Freq::Hourly,
            Some("day" | "days") => Freq::Daily,
            Some("week" | "weeks") => Freq::Weekly,
            Some("month" | "months") => Freq::Monthly,
            Some("year" | "years") => Freq::Yearly,
            Some("quarter") if interval == 1 => {
                self.at += 1;
                return self.with_on(quarter());
            }
            _ => return self.fail(),
        };
        self.at += 1;
        let mut rule = Rrule::new(freq);
        rule.interval = interval;
        self.with_on(rule)
    }

    /// The `on …` that picks the days of a week, month or year.
    fn with_on(&mut self, mut rule: Rrule) -> Option<Rrule> {
        if !self.peek_is(&["on"]) {
            return Some(rule);
        }
        self.at += 1;
        match rule.freq {
            Freq::Weekly => {
                if self.take(&["weekdays", "weekday"]) {
                    rule.by_day = by_days(&WEEKDAYS);
                } else {
                    rule.by_day = by_days(&self.weekdays()?);
                }
            }
            Freq::Monthly => {
                self.take(&["the"]);
                let (month_days, days) = self.days_of_month()?;
                rule.by_month_day = month_days;
                rule.by_day = days;
            }
            Freq::Yearly => {
                self.take(&["the"]);
                let (month, day) = self.month_day()?;
                rule.by_month = vec![month];
                rule.by_month_day = vec![day];
            }
            _ => {
                self.at -= 1;
                return self.fail();
            }
        }
        Some(rule)
    }

    /// After "the": "2nd tuesday", "last day" or "1st" "of every month".
    fn of_every_month(&mut self) -> Option<Rrule> {
        let (month_days, days) = self.days_of_month()?;
        if !self.take(&["of"]) || !self.take(&["every", "each", "the"]) {
            return self.fail();
        }
        let interval = if self.take(&["other"]) {
            2
        } else {
            match self.peek().map(str::parse::<u32>) {
                Some(Ok(n)) if (1..=MAX_INTERVAL).contains(&n) => {
                    self.at += 1;
                    n
                }
                _ => 1,
            }
        };
        if !self.take(&["month", "months"]) {
            return self.fail();
        }
        let mut rule = Rrule::new(Freq::Monthly);
        rule.interval = interval;
        rule.by_month_day = month_days;
        rule.by_day = days;
        Some(rule)
    }

    /// "1st and 15th", "last day", "2nd tuesday", "last friday".
    fn days_of_month(&mut self) -> Option<(Vec<i8>, Vec<ByDay>)> {
        let mut month_days = Vec::new();
        let mut days = Vec::new();
        loop {
            let Some(n) = self.peek().and_then(nth) else {
                return self.fail();
            };
            self.at += 1;
            if let Some(day) = self.peek().and_then(weekday) {
                if !(-5..=5).contains(&n) {
                    return self.fail();
                }
                self.at += 1;
                days.push(ByDay { nth: Some(n), day });
            } else if n == -1 && self.take(&["day"]) {
                month_days.push(-1);
            } else if (1..=31).contains(&n) {
                self.take(&["day"]);
                month_days.push(i8::try_from(n).ok()?);
            } else {
                return self.fail();
            }
            let more = self.peek_is(&["and"])
                && self.words.get(self.at + 1).copied().and_then(nth).is_some();
            if !more {
                break;
            }
            self.at += 1;
        }
        month_days.sort_unstable();
        month_days.dedup();
        days.sort_by_key(|d| (d.day.to_monday_zero_offset(), d.nth));
        days.dedup();
        Some((month_days, days))
    }

    fn weekdays(&mut self) -> Option<Vec<Weekday>> {
        let mut days = Vec::new();
        loop {
            match self.peek().and_then(weekday) {
                Some(day) => {
                    days.push(day);
                    self.at += 1;
                }
                None => return self.fail(),
            }
            let next = |offset: usize| self.words.get(self.at + offset).copied().and_then(weekday);
            if next(0).is_some() {
                continue;
            }
            if self.peek_is(&["and"]) && next(1).is_some() {
                self.at += 1;
                continue;
            }
            return Some(days);
        }
    }

    fn times(&mut self) -> Option<Vec<(i8, i8)>> {
        let mut times = vec![self.time()?];
        while self.peek_is(&["and"]) {
            self.at += 1;
            times.push(self.time()?);
        }
        Some(times)
    }

    /// "9", "09:00", "8:30", "9am", "9:30 pm", "noon", "midnight".
    fn time(&mut self) -> Option<(i8, i8)> {
        let word = match self.peek() {
            Some(word) => word,
            None => return self.fail(),
        };
        let named = match word {
            "noon" | "midday" => Some((12, 0)),
            "midnight" => Some((0, 0)),
            _ => None,
        };
        if let Some(time) = named {
            self.at += 1;
            return Some(time);
        }
        let (clock, mut half) = match word.strip_suffix("am") {
            Some(clock) => (clock, Some(false)),
            None => match word.strip_suffix("pm") {
                Some(clock) => (clock, Some(true)),
                None => (word, None),
            },
        };
        let (hour, minute) = match clock.split_once(':') {
            Some((h, m)) if m.len() == 2 => (h.parse::<i8>().ok(), m.parse::<i8>().ok()),
            Some(_) => (None, None),
            None => (clock.parse::<i8>().ok(), Some(0)),
        };
        let (Some(mut hour), Some(minute)) = (hour, minute) else {
            return self.fail();
        };
        self.at += 1;
        if half.is_none() {
            if self.take(&["am"]) {
                half = Some(false);
            } else if self.take(&["pm"]) {
                half = Some(true);
            }
        }
        if let Some(pm) = half {
            if !(1..=12).contains(&hour) {
                self.at -= 1;
                return self.fail();
            }
            hour = hour % 12 + if pm { 12 } else { 0 };
        }
        if !(0..=23).contains(&hour) || !(0..=59).contains(&minute) {
            self.at -= 1;
            return self.fail();
        }
        Some((hour, minute))
    }

    /// "10 times", after an optional "for".
    fn count(&mut self) -> Option<u32> {
        let n = match self.peek().map(str::parse::<u32>) {
            Some(Ok(n)) if (1..=MAX_COUNT).contains(&n) => n,
            _ => return self.fail(),
        };
        self.at += 1;
        if !self.take(&["times", "time"]) {
            return self.fail();
        }
        Some(n)
    }

    /// "20 march", "march 20", "the 5th of january": a month and a day.
    fn month_day(&mut self) -> Option<(i8, i8)> {
        let (month, day) = if let Some(day) = self.peek().and_then(day_number) {
            self.at += 1;
            self.take(&["of"]);
            match self.peek().and_then(month) {
                Some(month) => (month, day),
                None => return self.fail(),
            }
        } else {
            let Some(month) = self.peek().and_then(month) else {
                return self.fail();
            };
            self.at += 1;
            self.take(&["the"]);
            match self.peek().and_then(day_number) {
                Some(day) => (month, day),
                None => return self.fail(),
            }
        };
        if Date::new(2000, month, day).is_err() {
            return self.fail();
        }
        self.at += 1;
        Some((month, day))
    }

    /// A day: `2027-01-05`, or a month and day with an optional year. Without
    /// a year it is the next such day from today.
    fn date(&mut self) -> Option<Date> {
        if let Some(day) = self.peek().and_then(|w| w.parse::<Date>().ok()) {
            self.at += 1;
            return Some(day);
        }
        self.take(&["the"]);
        let (month, day) = self.month_day()?;
        let year = self
            .peek()
            .filter(|w| w.len() == 4)
            .and_then(|w| w.parse::<i16>().ok());
        if let Some(year) = year {
            self.at += 1;
            return Date::new(year, month, day).ok().or_else(|| self.fail());
        }
        (0..=YEARS_AHEAD)
            .filter_map(|ahead| Date::new(self.today.year() + ahead, month, day).ok())
            .find(|d| *d >= self.today)
            .or_else(|| self.fail())
    }
}

fn quarter() -> Rrule {
    let mut rule = Rrule::new(Freq::Monthly);
    rule.by_month = QUARTER_MONTHS.to_vec();
    rule.by_month_day = vec![1];
    rule
}

fn weekly(days: &[Weekday]) -> Rrule {
    let mut rule = Rrule::new(Freq::Weekly);
    rule.by_day = by_days(days);
    rule
}

fn by_days(days: &[Weekday]) -> Vec<ByDay> {
    let mut days = days.to_vec();
    days.sort_by_key(|d| d.to_monday_zero_offset());
    days.dedup();
    days.into_iter().map(ByDay::every).collect()
}

/// Times of day become hours and minutes; they must be every pairing of them.
fn set_times(rule: &mut Rrule, times: &[(i8, i8)]) -> Result<()> {
    let mut hours: Vec<i8> = times.iter().map(|t| t.0).collect();
    let mut minutes: Vec<i8> = times.iter().map(|t| t.1).collect();
    hours.sort_unstable();
    hours.dedup();
    minutes.sort_unstable();
    minutes.dedup();
    let mut distinct = times.to_vec();
    distinct.sort_unstable();
    distinct.dedup();
    if hours.len() * minutes.len() != distinct.len() {
        return Err(Error::Invalid(format!(
            "the times of one rule share their minutes, such as \"at 9:00 and 17:00\" or \
             \"at 8:30 and 20:30\": make one recurrence per time. {EXAMPLES}"
        )));
    }
    rule.by_hour = hours;
    rule.by_minute = minutes;
    Ok(())
}

fn weekday(word: &str) -> Option<Weekday> {
    Some(match word {
        "monday" | "mondays" | "mon" => Weekday::Monday,
        "tuesday" | "tuesdays" | "tue" | "tues" => Weekday::Tuesday,
        "wednesday" | "wednesdays" | "wed" => Weekday::Wednesday,
        "thursday" | "thursdays" | "thu" | "thur" | "thurs" => Weekday::Thursday,
        "friday" | "fridays" | "fri" => Weekday::Friday,
        "saturday" | "saturdays" | "sat" => Weekday::Saturday,
        "sunday" | "sundays" | "sun" => Weekday::Sunday,
        _ => return None,
    })
}

fn month(word: &str) -> Option<i8> {
    let index = civil::MONTHS.iter().position(|name| {
        let name = name.to_ascii_lowercase();
        word == name || word == &name[..3] || (name == "september" && word == "sept")
    })?;
    i8::try_from(index + 1).ok()
}

/// "5", "5th", "1st": a day of the month.
fn day_number(word: &str) -> Option<i8> {
    let digits = word.trim_end_matches(|c: char| c.is_ascii_alphabetic());
    let suffix = &word[digits.len()..];
    if !matches!(suffix, "" | "st" | "nd" | "rd" | "th") {
        return None;
    }
    digits.parse::<i8>().ok().filter(|d| (1..=31).contains(d))
}

/// "2nd", "second", "last": a position, negative from the end.
fn nth(word: &str) -> Option<i16> {
    Some(match word {
        "first" => 1,
        "second" => 2,
        "third" => 3,
        "fourth" => 4,
        "fifth" => 5,
        "last" => -1,
        _ => i16::from(day_number(word)?),
    })
}
