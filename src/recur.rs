//! Recurrence rules: what a member types (English, cron or an RRULE), the
//! canonical rule the server keeps, and the periods that rule gives in a time
//! zone.
//!
//! Rules run on the local clock of their zone. A local time that does not
//! exist moves forward to the first valid instant; an ambiguous one takes the
//! earlier instant. A rule without a time means 00:00.

mod civil;
mod cron;
mod english;
mod rrule;

use jiff::civil::DateTime;
use jiff::tz::TimeZone;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};
use crate::model::Recurrence;

/// Two consecutive periods are at least this many minutes apart.
pub const MIN_GAP_MINUTES: i64 = 15;
/// How many periods a preview shows.
pub const PREVIEW_PERIODS: usize = 5;
/// One working example of each form, ending every error about a rule text.
pub const EXAMPLES: &str = "Write it in English, such as \"every weekday at 9\"; as cron, such \
as \"0 9 * * 1-5\"; or as an RRULE, such as \"FREQ=WEEKLY;BYDAY=MO;BYHOUR=9\".";
/// How many periods the 15-minute check looks at past the first.
const GAP_SAMPLE: usize = 400;
/// The most queued periods a read counts.
pub const MAX_QUEUED: usize = 1000;

/// The form a rule is kept in. English is kept as an RRULE.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, schemars::JsonSchema)]
#[serde(rename_all = "lowercase")]
pub enum RuleKind {
    Rrule,
    Cron,
}

impl RuleKind {
    pub fn as_str(self) -> &'static str {
        match self {
            RuleKind::Rrule => "rrule",
            RuleKind::Cron => "cron",
        }
    }

    pub fn parse(value: &str) -> Option<RuleKind> {
        match value {
            "rrule" => Some(RuleKind::Rrule),
            "cron" => Some(RuleKind::Cron),
            _ => None,
        }
    }
}

/// What a text reads as.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Reading {
    pub rule: String,
    pub kind: RuleKind,
    /// The start the text names itself, as in "every monday starting 5 jan".
    pub starts_at: Option<i64>,
}

/// Read what a member typed. `now` (ms) places dates written without a year.
pub fn read(text: &str, tz: &TimeZone, now: i64) -> Result<Reading> {
    let text = text.trim();
    if text.is_empty() {
        return Err(Error::Invalid(format!("text is empty. {EXAMPLES}")));
    }
    if rrule::looks_like(text) {
        let rule = rrule::Rrule::parse(text)?;
        return Ok(Reading {
            rule: rule.to_string(),
            kind: RuleKind::Rrule,
            starts_at: None,
        });
    }
    if cron::looks_like(text) {
        let cron = cron::Cron::parse(text)?;
        return Ok(Reading {
            rule: cron.to_string(),
            kind: RuleKind::Cron,
            starts_at: None,
        });
    }
    let english = english::read(text, tz, now)?;
    Ok(Reading {
        rule: english.rule.to_string(),
        kind: RuleKind::Rrule,
        starts_at: english
            .starts_on
            .map(|day| civil::instant(tz, day.to_datetime(jiff::civil::Time::midnight()))),
    })
}

/// The zone named `tz`, or a teaching error.
pub fn zone(tz: &str) -> Result<TimeZone> {
    TimeZone::get(tz).map_err(|_| {
        Error::Invalid(format!(
            "tz {tz:?} is not a time zone: give an IANA name, such as \"Europe/Madrid\" or \
             \"America/New_York\""
        ))
    })
}

/// A text read and checked: what a preview shows and a recurrence keeps.
pub struct Plan {
    pub rule: String,
    pub kind: RuleKind,
    pub starts_at: i64,
    pub schedule: Schedule,
}

/// Read `text` in zone `tz` from `starts_at` (default: `now`), and refuse a
/// rule that cannot be kept, with a teaching error.
pub fn plan(text: &str, tz: &str, starts_at: Option<i64>, now: i64) -> Result<Plan> {
    let zone = zone(tz)?;
    let reading = read(text, &zone, now)?;
    let starts_at = match (reading.starts_at, starts_at) {
        (Some(_), Some(_)) => {
            return Err(Error::Invalid(format!(
                "text {text:?} names its own start and starts_at is set too: give the start \
                 once, either in the text (\"starting 5 jan\") or as starts_at"
            )))
        }
        (Some(at), None) | (None, Some(at)) => at,
        (None, None) => now,
    };
    let schedule = Schedule::new(&reading.rule, reading.kind, tz, starts_at)?;
    schedule.check(text)?;
    Ok(Plan {
        rule: reading.rule,
        kind: reading.kind,
        starts_at,
        schedule,
    })
}

/// The schedule of a kept recurrence.
pub fn schedule_of(recurrence: &Recurrence) -> Result<Schedule> {
    Schedule::new(
        &recurrence.rule,
        recurrence.rule_kind,
        &recurrence.tz,
        recurrence.starts_at,
    )
}

/// The earliest moment a recurrence's next copy may stand for. Every period
/// before it was created already or skipped: by a pause, a rule change, a
/// delete or a maker who left.
pub fn floor(recurrence: &Recurrence) -> i64 {
    let after_last = recurrence.last_at.map_or(i64::MIN, |at| at + 1);
    recurrence
        .starts_at
        .max(recurrence.counts_from)
        .max(after_last)
}

/// The period the next copy is for, once its time has come.
pub fn due(recurrence: &Recurrence, now: i64) -> Result<Option<i64>> {
    let schedule = schedule_of(recurrence)?;
    let next = schedule.periods_from(floor(recurrence)).next();
    Ok(next.filter(|at| *at <= now))
}

/// Where a recurrence stands, as a read shows it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Progress {
    /// The next period not created yet; in the past while it is queued.
    pub next_at: Option<i64>,
    /// Periods whose time has come and that are not created yet.
    pub queued: usize,
    /// No period is left.
    pub ended: bool,
}

/// Where `recurrence` stands at `now`. A stopped one (paused, or its maker
/// left) queues nothing: it shows the period it would make next if it went
/// on now, since going on counts from that moment.
pub fn progress(recurrence: &Recurrence, stopped: bool, now: i64) -> Result<Progress> {
    let schedule = schedule_of(recurrence)?;
    let from = if stopped {
        floor(recurrence).max(now)
    } else {
        floor(recurrence)
    };
    let mut periods = schedule.periods_from(from);
    let next_at = periods.next();
    let queued = match next_at {
        Some(at) if !stopped && at <= now => {
            1 + periods
                .take_while(|at| *at <= now)
                .take(MAX_QUEUED - 1)
                .count()
        }
        _ => 0,
    };
    Ok(Progress {
        next_at,
        queued,
        ended: next_at.is_none(),
    })
}

enum Rule {
    Rrule(rrule::Rrule),
    Cron(cron::Cron),
}

/// A kept rule in its zone, from its start.
pub struct Schedule {
    rule: Rule,
    tz: TimeZone,
    starts_at: i64,
    /// The local day of `starts_at`: intervals count from its midnight.
    anchor: jiff::civil::Date,
}

impl Schedule {
    /// A rule as kept. It was checked when it was written, so this only fails
    /// on a rule that never was valid.
    pub fn new(rule: &str, kind: RuleKind, tz: &str, starts_at: i64) -> Result<Schedule> {
        let zone = zone(tz)?;
        let rule = match kind {
            RuleKind::Rrule => Rule::Rrule(rrule::Rrule::parse(rule)?),
            RuleKind::Cron => Rule::Cron(cron::Cron::parse(rule)?),
        };
        let anchor = civil::local(&zone, starts_at).date();
        Ok(Schedule {
            rule,
            tz: zone,
            starts_at,
            anchor,
        })
    }

    /// The rule in plain English, for display.
    pub fn sentence(&self) -> String {
        match &self.rule {
            Rule::Rrule(rule) => rule.sentence(self.anchor, &self.tz),
            Rule::Cron(cron) => cron.sentence(),
        }
    }

    /// The calendar day of `at` (ms) in the zone.
    pub fn date(&self, at: i64) -> jiff::civil::Date {
        civil::local(&self.tz, at).date()
    }

    /// The calendar day of `at` (ms) in the zone, `YYYY-MM-DD`.
    pub fn day(&self, at: i64) -> String {
        self.date(at).to_string()
    }

    /// The first instant of a calendar day in the zone (ms).
    pub fn start_of(&self, day: jiff::civil::Date) -> i64 {
        civil::instant(&self.tz, day.to_datetime(jiff::civil::Time::midnight()))
    }

    /// The periods at or after `from` (ms), in order.
    pub fn periods_from(&self, from: i64) -> impl Iterator<Item = i64> + '_ {
        let lower = from.max(self.starts_at);
        let (counted, until) = match &self.rule {
            Rule::Rrule(rule) => (rule.count, rule.until),
            Rule::Cron(_) => (None, None),
        };
        // A counted rule counts from its first period; any other starts a day
        // early, since a local time in a gap lands later than it reads.
        let start = match counted {
            Some(_) => self.anchor.to_datetime(jiff::civil::Time::midnight()),
            None => civil::local(&self.tz, lower)
                .checked_sub(jiff::Span::new().days(1))
                .unwrap_or(DateTime::MIN),
        };
        Periods {
            civil: self.civil_from(start),
            tz: &self.tz,
            starts_at: self.starts_at,
            lower,
            last: None,
            left: counted,
            until,
        }
    }

    /// The local times the rule gives from `start` on, before zones and starts.
    fn civil_from(&self, start: DateTime) -> Box<dyn Iterator<Item = DateTime> + '_> {
        match &self.rule {
            Rule::Rrule(rule) => Box::new(rule.civil_from(self.anchor, start)),
            Rule::Cron(cron) => Box::new(cron.civil_from(start)),
        }
    }

    /// Refuse a rule faster than every 15 minutes, or one that never happens.
    fn check(&self, text: &str) -> Result<()> {
        if self.periods_from(self.starts_at).next().is_none() {
            return Err(Error::Invalid(format!(
                "text {text:?} never happens from its start: check its dates. {EXAMPLES}"
            )));
        }
        let times: Vec<DateTime> = self
            .civil_from(self.anchor.to_datetime(jiff::civil::Time::midnight()))
            .take(GAP_SAMPLE)
            .collect();
        let fastest = times
            .windows(2)
            .filter_map(|pair| civil::minutes_between(pair[0], pair[1]))
            .chain(self.daily_gap())
            .min();
        match fastest {
            Some(gap) if gap < MIN_GAP_MINUTES => Err(Error::Invalid(format!(
                "text {text:?} repeats {gap} minutes apart: two periods must be at least \
                 {MIN_GAP_MINUTES} minutes apart, such as \"every 15 minutes\" or \
                 \"*/15 * * * *\""
            ))),
            _ => Ok(()),
        }
    }

    /// The smallest gap between two times of one day, for rules that set them.
    fn daily_gap(&self) -> Option<i64> {
        let mut times = match &self.rule {
            Rule::Rrule(rule) => rule.times_of_day()?,
            Rule::Cron(cron) => cron.times_of_day(),
        };
        times.sort_unstable();
        times.windows(2).map(|pair| pair[1] - pair[0]).min()
    }
}

/// The periods of a schedule from a moment: local times turned into instants,
/// the same instant once, none before the start, and an end by count or date.
struct Periods<'a> {
    civil: Box<dyn Iterator<Item = DateTime> + 'a>,
    tz: &'a TimeZone,
    starts_at: i64,
    lower: i64,
    last: Option<i64>,
    left: Option<u32>,
    until: Option<rrule::Until>,
}

impl Iterator for Periods<'_> {
    type Item = i64;

    fn next(&mut self) -> Option<i64> {
        loop {
            let local = self.civil.next()?;
            if let Some(until) = self.until {
                if until.ends_before(local) {
                    return None;
                }
            }
            let at = civil::instant(self.tz, local);
            if let Some(rrule::Until::Utc(end)) = self.until {
                if at > end {
                    return None;
                }
            }
            if self.last.is_some_and(|last| at <= last) || at < self.starts_at {
                continue;
            }
            self.last = Some(at);
            if let Some(left) = self.left.as_mut() {
                if *left == 0 {
                    return None;
                }
                *left -= 1;
            }
            if at >= self.lower {
                return Some(at);
            }
        }
    }
}

#[cfg(test)]
mod tests;
