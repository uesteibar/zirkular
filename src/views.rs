//! Saved views (ZIR-366): a name, filters and a display, kept by a project for
//! everyone who sees it. Here: what a view is, the shapes it is sent in, and
//! which issues it holds. The web and the phone hold the same issues: the cases
//! of `android/parity/view-filters.json` hold all three to one rule.

use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::{Timestamp, ToSpan};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Deserializer, Serialize};
use serde_json::Value;

use crate::error::{Error, Result};
use crate::model::{Complexity, Issue, MemberId, ProjectId, Status};

pub type ViewId = String;

pub const MAX_NAME_CHARS: usize = 80;
pub const MAX_VALUES: usize = 100;
/// `is_not` as some callers write it.
const SPACED_IS_NOT: &str = "is not";
/// The value of an `assignee` filter that stands for whoever reads the view.
pub const ME: &str = "me";
/// The value that stands for no assignee, epic, label, due date or complexity.
pub const NONE: &str = "none";
/// The days `next_7_days` covers after today.
const DAYS_AFTER_TODAY: i32 = 6;
/// A whole `filters` list, as the field docs and every refusal show it.
pub const EXAMPLE: &str = r#"[{"field":"status","op":"is_not","values":["done","canceled"]},{"field":"label","op":"is","values":["bug"]},{"field":"assignee","op":"is","values":["none"]}]"#;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct View {
    pub id: ViewId,
    pub project_id: ProjectId,
    pub name: String,
    pub filters: Vec<Filter>,
    pub display: Display,
    /// Fractional index string; the order of a project's views.
    pub rank: String,
    pub maker_id: MemberId,
    pub created_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Filter {
    pub field: Field,
    pub op: Op,
    pub values: Vec<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Field {
    Status,
    Assignee,
    Epic,
    Label,
    Due,
    Complexity,
}

impl Field {
    pub const ALL: [Field; 6] = [
        Field::Status,
        Field::Assignee,
        Field::Epic,
        Field::Label,
        Field::Due,
        Field::Complexity,
    ];

    pub fn as_str(self) -> &'static str {
        match self {
            Field::Status => "status",
            Field::Assignee => "assignee",
            Field::Epic => "epic",
            Field::Label => "label",
            Field::Due => "due",
            Field::Complexity => "complexity",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Op {
    Is,
    IsNot,
}

impl Op {
    pub const ALL: [Op; 2] = [Op::Is, Op::IsNot];

    pub fn as_str(self) -> &'static str {
        match self {
            Op::Is => "is",
            Op::IsNot => "is_not",
        }
    }
}

/// The words of a `due` filter.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Due {
    Overdue,
    Today,
    Next7Days,
    None,
}

impl Due {
    pub const ALL: [Due; 4] = [Due::Overdue, Due::Today, Due::Next7Days, Due::None];

    pub fn as_str(self) -> &'static str {
        match self {
            Due::Overdue => "overdue",
            Due::Today => "today",
            Due::Next7Days => "next_7_days",
            Due::None => NONE,
        }
    }

    pub fn parse(s: &str) -> Option<Due> {
        Due::ALL.into_iter().find(|due| due.as_str() == s)
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Layout {
    #[default]
    List,
    Board,
    Daily,
}

/// What List and Board are grouped by.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Group {
    #[default]
    None,
    Epic,
    Assignee,
}

/// What each person of Daily is grouped by.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DailyGroup {
    #[default]
    Status,
    None,
}

/// How a view is shown. `canceled` and `sub_issues` also say what it holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct Display {
    pub layout: Layout,
    pub group: Group,
    pub daily_group: DailyGroup,
    pub done: bool,
    pub canceled: bool,
    pub sub_issues: bool,
}

impl Default for Display {
    fn default() -> Display {
        Display {
            layout: Layout::default(),
            group: Group::default(),
            daily_group: DailyGroup::default(),
            done: false,
            canceled: false,
            sub_issues: true,
        }
    }
}

/// The keys of a display a write carries; the others stay as they are.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DisplayPatch {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub layout: Option<Layout>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub group: Option<Group>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub daily_group: Option<DailyGroup>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub done: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub canceled: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sub_issues: Option<bool>,
}

impl DisplayPatch {
    pub fn over(self, display: Display) -> Display {
        Display {
            layout: self.layout.unwrap_or(display.layout),
            group: self.group.unwrap_or(display.group),
            daily_group: self.daily_group.unwrap_or(display.daily_group),
            done: self.done.unwrap_or(display.done),
            canceled: self.canceled.unwrap_or(display.canceled),
            sub_issues: self.sub_issues.unwrap_or(display.sub_issues),
        }
    }
}

/// A filter as a caller writes it: `is not` and a single value are taken too.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct SentFilter {
    field: Field,
    op: Op,
    #[serde(deserialize_with = "one_or_many")]
    values: Vec<String>,
}

fn one_or_many<'de, D: Deserializer<'de>>(sent: D) -> std::result::Result<Vec<String>, D::Error> {
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum Values {
        One(String),
        Many(Vec<String>),
    }
    Ok(match Values::deserialize(sent)? {
        Values::One(value) => vec![value],
        Values::Many(values) => values,
    })
}

/// The `filters` a write sends, or a refusal that shows a list that works.
pub fn read_filters(sent: &Value) -> Result<Vec<Filter>> {
    #[derive(Deserialize)]
    struct Named {
        filters: Vec<SentFilter>,
    }
    let mut sent = sent.clone();
    for entry in sent.as_array_mut().into_iter().flatten() {
        if entry["op"] == SPACED_IS_NOT {
            entry["op"] = Op::IsNot.as_str().into();
        }
    }
    let read: Named = named("filters", sent)
        .map_err(|why| Error::Invalid(format!("{why}. `filters` is a list like {EXAMPLE}")))?;
    Ok((read.filters.into_iter())
        .map(|sent| Filter {
            field: sent.field,
            op: sent.op,
            values: sent.values,
        })
        .collect())
}

/// The `display` a write sends.
pub fn read_display(sent: &Value) -> Result<DisplayPatch> {
    #[derive(Deserialize)]
    struct Named {
        display: DisplayPatch,
    }
    let read: Named = named("display", sent.clone())
        .map_err(|why| Error::Invalid(format!("{why}. {DISPLAY_KEYS}")))?;
    Ok(read.display)
}

/// `sent` as the field `name` of a `T`, so a refusal says which field it was.
fn named<T: DeserializeOwned>(name: &str, sent: Value) -> std::result::Result<T, String> {
    let whole = Value::Object([(name.to_string(), sent)].into_iter().collect());
    crate::refusal::value(&whole, name)
}

/// What a `display` takes, for the field docs and a refusal.
pub const DISPLAY_KEYS: &str = "`display` takes `layout` (list, board, daily), `group` (none, \
     epic, assignee), `daily_group` (status, none), and the switches `done`, `canceled`, \
     `sub_issues` (true or false)";

/// Who reads a view and when: what `me` and the words of `due` stand for.
pub struct Reading<'a> {
    filters: &'a [Filter],
    display: Display,
    me: &'a str,
    now: i64,
    /// The reader's day and zone, when they gave a zone.
    local: Option<(Date, TimeZone)>,
}

impl<'a> Reading<'a> {
    /// A view as `me` reads it at `now`, in `tz` when they gave one. Refused
    /// when the view needs a zone and there is none: no zone is assumed
    /// (law 38).
    pub fn new(
        filters: &'a [Filter],
        display: Display,
        me: &'a str,
        now: i64,
        tz: Option<&str>,
    ) -> Result<Reading<'a>> {
        let local = match tz {
            Some(name) => Some(local_day(name, now)?),
            None if needs_zone(filters) => return Err(Error::Invalid(NO_ZONE.into())),
            None => None,
        };
        Ok(Reading {
            filters,
            display,
            me,
            now,
            local,
        })
    }

    /// Whether the view holds `issue`; `sub_issue` says it has a parent.
    pub fn holds(&self, issue: &Issue, sub_issue: bool) -> bool {
        let shown = (self.display.sub_issues || !sub_issue)
            && (issue.status != Status::Canceled
                || self.display.canceled
                || self.asks_for_canceled());
        shown && self.filters.iter().all(|filter| self.passes(filter, issue))
    }

    fn asks_for_canceled(&self) -> bool {
        (self.filters.iter()).any(|f| {
            f.field == Field::Status
                && f.op == Op::Is
                && f.values.iter().any(|v| v == Status::Canceled.as_str())
        })
    }

    fn passes(&self, filter: &Filter, issue: &Issue) -> bool {
        let has_one = (filter.values.iter()).any(|value| self.has(filter.field, value, issue));
        match filter.op {
            Op::Is => has_one,
            Op::IsNot => !has_one,
        }
    }

    /// Whether `issue` has this one value of `field`.
    fn has(&self, field: Field, value: &str, issue: &Issue) -> bool {
        let is = |held: Option<&str>| match value {
            NONE => held.is_none(),
            value => held == Some(value),
        };
        match field {
            Field::Status => issue.status.as_str() == value,
            Field::Assignee if value == ME => issue.assignee_id.as_deref() == Some(self.me),
            Field::Assignee => is(issue.assignee_id.as_deref()),
            Field::Epic => is(issue.epic_id.as_deref()),
            Field::Label if value == NONE => issue.labels.is_empty(),
            Field::Label => issue.labels.iter().any(|l| l.eq_ignore_ascii_case(value)),
            Field::Due => Due::parse(value).is_some_and(|due| self.is_due(due, issue)),
            Field::Complexity => is(issue.complexity.map(Complexity::as_str)),
        }
    }

    fn is_due(&self, due: Due, issue: &Issue) -> bool {
        if due == Due::None {
            return issue.due_date.is_none();
        }
        let Some((today, zone)) = &self.local else {
            return false;
        };
        let day = match issue.due_at {
            Some(at) => day_of(at, zone),
            None => issue.due_date.as_deref().and_then(|d| d.parse().ok()),
        };
        let Some(day) = day else { return false };
        match due {
            Due::Overdue => {
                !matches!(issue.status, Status::Done | Status::Canceled)
                    && issue.due_at.map_or(day < *today, |at| at <= self.now)
            }
            Due::Today => day == *today,
            Due::Next7Days => {
                let last = today.saturating_add(DAYS_AFTER_TODAY.days());
                (*today..=last).contains(&day)
            }
            Due::None => false,
        }
    }
}

/// Whether reading these filters takes a day, so a zone.
pub fn needs_zone(filters: &[Filter]) -> bool {
    (filters.iter())
        .filter(|f| f.field == Field::Due)
        .any(|f| f.values.iter().any(|v| v != Due::None.as_str()))
}

/// The words for a view that is not there, or not for this caller.
pub(crate) fn no_view(id: &str) -> String {
    format!(
        "view {} not found; {}",
        crate::refusal::shown(id),
        crate::refusal::FIND_VIEWS
    )
}

const NO_ZONE: &str = "this view filters by due day, so send `tz`, your IANA time zone: \
                       for example `tz=Europe/Madrid`";

fn day_of(at: i64, zone: &TimeZone) -> Option<Date> {
    let at = Timestamp::from_millisecond(at).ok()?;
    Some(at.to_zoned(zone.clone()).date())
}

/// Today in the zone called `name`, and that zone.
fn local_day(name: &str, now: i64) -> Result<(Date, TimeZone)> {
    let zone = crate::apply::zone_named(name).ok_or_else(|| {
        Error::Invalid(format!(
            "tz {name:?} is not a time zone: give an IANA name, such as \"Europe/Madrid\" or \
             \"America/New_York\""
        ))
    })?;
    let today = day_of(now, &zone).ok_or_else(|| Error::Internal("no day for now".into()))?;
    Ok((today, zone))
}

#[cfg(test)]
mod tests;
