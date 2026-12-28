//! Commands for projects, epics, labels, issues and comments.

use super::claims::release_on_close;
use super::restore::RESTORE_WINDOW_MS;
use super::{changed, required, Decision, Who};
use super::{issue_files, links};
use crate::error::{Error, Result};
use crate::events::{
    self, CommentCreated, Delta, EpicCreated, EpicDeleted, EpicUpdated, IssueCreated, IssueDeleted,
    IssueRanked, IssueSlice, IssueUpdated, LabelCreated, ProjectContents, ProjectCreated,
    ProjectDeleted, ProjectUpdated,
};
use crate::model::{
    sorted_labels, Complexity, Epic, EpicId, Event, Issue, IssueDraft, IssueId, IssuePatch, Kind,
    LaneEntry, MemberId, NewEvent, Project, Status, PROJECT_ICONS,
};
use crate::push::quiet;
use crate::refusal;
use crate::store::{IssueFilter, Tx};
use crate::{pull_request, rank};
use jiff::civil::DateTime;
use jiff::tz::TimeZone;
use jiff::Timestamp;
use std::collections::BTreeSet;

const MAX_NAME_CHARS: usize = 120;
const MAX_TITLE_CHARS: usize = 300;
const MAX_EPIC_DESCRIPTION_CHARS: usize = 1_000;
const MAX_TEXT_CHARS: usize = 100_000;
const MAX_IDEMPOTENCY_KEY: usize = 200;
const MENTION_OPEN: &str = "@{";
const NOTE_REQUIRED: &str =
    "Moving to waiting needs a `note`: what you are waiting for, and from whom \
(for example \"the staging deploy, from ops\"). Send it in the same call as `status: \"waiting\"`; \
it is posted as a comment. Waiting is for work blocked by something that is not you. If a human \
has to decide, move it to in_review instead.";
const NOTE_REFUSED: &str = "`note` goes only with a move into waiting, when the status changes. \
To say anything else, post a comment.";
const MIN_KEY_CHARS: usize = 2;
const MAX_KEY_CHARS: usize = 8;

/// A trimmed, non-empty name of at most `MAX_NAME_CHARS` characters.
fn name_field(value: &str, field: &str) -> Result<String> {
    let value = required(value, field)?;
    if value.chars().count() > MAX_NAME_CHARS {
        return Err(Error::Invalid(format!(
            "{field} must have at most {MAX_NAME_CHARS} characters"
        )));
    }
    Ok(value)
}

/// A project's icon: a name from `PROJECT_ICONS`, or empty for the default.
/// A personal project always shows its lock, so it takes none, not even "empty".
fn icon_field(project: &Project, value: &str) -> Result<String> {
    if project.owner_id.is_some() {
        return Err(Error::Unprocessable(
            "A personal project keeps its lock: its icon cannot be changed. \
Set the icon of a shared project instead."
                .into(),
        ));
    }
    let value = value.trim();
    if !value.is_empty() && !PROJECT_ICONS.contains(&value) {
        return Err(Error::Invalid(format!(
            "icon `{value}` is not one of the project icons. Use one of: {}. \
An empty icon puts the default box back.",
            PROJECT_ICONS.join(", ")
        )));
    }
    Ok(value.to_string())
}

/// An epic's description: trimmed, may be empty.
fn epic_description(value: &str) -> Result<String> {
    let value = value.trim();
    if value.chars().count() > MAX_EPIC_DESCRIPTION_CHARS {
        return Err(Error::Invalid(format!(
            "description must have at most {MAX_EPIC_DESCRIPTION_CHARS} characters"
        )));
    }
    Ok(value.to_string())
}

/// Whether `value` is a real calendar day written `YYYY-MM-DD`, nothing else.
pub fn is_calendar_day(value: &str) -> bool {
    let bytes = value.as_bytes();
    let shaped = bytes.len() == 10
        && bytes[4] == b'-'
        && bytes[7] == b'-'
        && bytes
            .iter()
            .enumerate()
            .all(|(i, b)| i == 4 || i == 7 || b.is_ascii_digit());
    if !shaped {
        return false;
    }
    let number = |range: std::ops::Range<usize>| value[range].parse::<u32>().unwrap_or(0);
    let (year, month, day) = (number(0..4), number(5..7), number(8..10));
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days = match month {
        2 if leap => 29,
        2 => 28,
        4 | 6 | 9 | 11 => 30,
        _ => 31,
    };
    year >= 1 && (1..=12).contains(&month) && (1..=days).contains(&day)
}

/// A due date: a real calendar day written `YYYY-MM-DD`, nothing else.
fn due_date(value: &str) -> Result<String> {
    if is_calendar_day(value) {
        return Ok(value.to_string());
    }
    Err(Error::Unprocessable(format!(
        "due_date must be a real date written YYYY-MM-DD, not {value:?}"
    )))
}

/// A time of day, `HH:MM` on a 24-hour clock, nothing else.
fn due_time(value: &str) -> Result<String> {
    if quiet::minutes(value).is_some() {
        return Ok(value.to_string());
    }
    Err(Error::Unprocessable(format!(
        "due_time must be HH:MM on a 24-hour clock, from 00:00 to 23:59, such as \"15:00\", \
         not {value:?}"
    )))
}

/// The zone database's name for a clock nobody has set: no place is in it.
const UNSET_ZONE: &str = "Factory";

/// An IANA time zone, in the spelling of the zone database: a phone reads
/// only that one.
fn due_tz(value: &str) -> Result<String> {
    zone_named(value)
        .and_then(|zone| zone.iana_name().map(str::to_string))
        .ok_or_else(|| {
            Error::Unprocessable(format!(
                "due_tz {value:?} is not a time zone: give an IANA name, such as \
                 \"Europe/Madrid\" or \"America/New_York\""
            ))
        })
}

/// The zone `value` names, when it is an IANA one this server knows.
pub(crate) fn zone_named(value: &str) -> Option<TimeZone> {
    TimeZone::get(value)
        .ok()
        .filter(|zone| !zone.is_unknown())
        .filter(|zone| zone.iana_name().is_some_and(|name| name != UNSET_ZONE))
}

/// The moment of a clock time in a zone (ms). A time the clocks skip moves
/// forward by the gap; one they repeat is the first.
fn due_moment(date: &str, time: &str, zone: &str) -> Result<i64> {
    format!("{date}T{time}")
        .parse::<DateTime>()
        .and_then(|local| {
            TimeZone::get(zone)?
                .to_ambiguous_timestamp(local)
                .compatible()
        })
        .map(Timestamp::as_millisecond)
        .map_err(|_| {
            Error::Unprocessable(format!(
                "due_date {date} is too far off to have a due_time: use an earlier day"
            ))
        })
}

/// When an issue is due: a day, and with it, or not, a moment of that day.
/// `time`, `tz` and `at` are all set or all unset, never without a `date`.
#[derive(Debug, Default)]
struct Due {
    date: Option<String>,
    time: Option<String>,
    tz: Option<String>,
    at: Option<i64>,
}

/// What a write says of each due field: nothing, `null`, or a value.
struct DueWrite<'a> {
    date: Option<Option<&'a str>>,
    time: Option<Option<&'a str>>,
    tz: Option<Option<&'a str>>,
}

/// The one rule of every write to the due fields, of a new issue and of an
/// existing one, by anybody: what `was` becomes when `write` is applied. No
/// zone is ever assumed.
fn due_after(was: Due, write: &DueWrite) -> Result<Due> {
    let refuse = |why: &str| Err(Error::Unprocessable(why.to_string()));
    if write.date == Some(None) && matches!(write.time, Some(Some(_))) {
        return refuse(
            "due_date: null removes the time too: send it without due_time, or send the day \
             the due_time is on as due_date",
        );
    }
    if write.time == Some(None) && matches!(write.tz, Some(Some(_))) {
        return refuse("due_time: null removes the zone too: send it without due_tz");
    }
    let date = match write.date {
        Some(value) => value.map(due_date).transpose()?,
        None => was.date.clone(),
    };
    let time = match write.time {
        Some(value) => value.map(due_time).transpose()?,
        None if date.is_none() => None,
        None => was.time.clone(),
    };
    if time.is_some() && date.is_none() {
        return refuse(
            "due_time needs a day: send due_date (YYYY-MM-DD) with due_time and due_tz (an IANA \
             zone, such as \"Europe/Madrid\")",
        );
    }
    let tz =
        match write.tz {
            Some(Some(_)) if time.is_none() => return refuse(
                "due_tz is the zone of a due_time and there is none: send due_time (HH:MM) with \
                 it, or leave due_tz out for a due date that is only a day",
            ),
            Some(None) if time.is_some() => {
                return refuse(
                    "a due_time needs its due_tz: to remove the time send due_time: null, which \
                 removes the zone too",
                )
            }
            Some(value) => value.map(due_tz).transpose()?,
            None if time.is_none() => None,
            None => {
                match &was.tz {
                    Some(zone) => Some(zone.clone()),
                    None => return refuse(
                        "due_time needs due_tz, the IANA name of the time zone the person meant, \
                     such as \"due_tz\": \"Europe/Madrid\" or \"America/New_York\"",
                    ),
                }
            }
        };
    // The moment stays as it was resolved unless what it is made of changed.
    let at = match (&date, &time, &tz) {
        _ if (&date, &time, &tz) == (&was.date, &was.time, &was.tz) => was.at,
        (Some(date), Some(time), Some(tz)) => Some(due_moment(date, time, tz)?),
        _ => None,
    };
    Ok(Due { date, time, tz, at })
}

/// Upper case letters and digits, starting with a letter: `ZIR`, `REF2`.
fn project_key(key: &str) -> Result<String> {
    let key = key.trim().to_uppercase();
    let well_formed = (MIN_KEY_CHARS..=MAX_KEY_CHARS).contains(&key.chars().count())
        && key.starts_with(|c: char| c.is_ascii_uppercase())
        && key
            .chars()
            .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit());
    if well_formed {
        Ok(key)
    } else {
        Err(Error::Invalid(format!(
            "project key must be {MIN_KEY_CHARS} to {MAX_KEY_CHARS} letters or digits and start with a letter"
        )))
    }
}

/// A project as a caller names it: by id, or by key (`ZIR`, in any case). A
/// key only means something inside one workspace.
pub(super) fn project_ref(tx: &mut dyn Tx, who: &Who, id_or_key: &str) -> Result<Option<Project>> {
    if let Some(project) = tx.project_by_id(id_or_key)? {
        return Ok(Some(project));
    }
    tx.project_by_key(&who.place()?.id, &id_or_key.trim().to_uppercase())
}

pub(super) fn named_project(tx: &mut dyn Tx, who: &Who, id_or_key: &str) -> Result<Project> {
    project_ref(tx, who, id_or_key)?.ok_or_else(|| no_project(id_or_key))
}

pub(super) fn find_project(tx: &mut dyn Tx, id: &str) -> Result<Project> {
    tx.project_by_id(id)?.ok_or_else(|| no_project(id))
}

fn no_project(id: &str) -> Error {
    Error::NotFound(format!("project {id} not found"))
}

pub(crate) fn no_epic(id: &str) -> String {
    format!(
        "epic {} not found; {}",
        refusal::shown(id),
        refusal::FIND_EPICS
    )
}

fn find_epic(tx: &mut dyn Tx, id: &str) -> Result<Epic> {
    tx.epic(id)?.ok_or_else(|| Error::NotFound(no_epic(id)))
}

/// The epic, when it is there and in this project.
pub(super) fn find_epic_in(tx: &mut dyn Tx, id: &str, project_id: &str) -> Result<Option<Epic>> {
    Ok(tx.epic(id)?.filter(|epic| epic.project_id == project_id))
}

pub(super) fn create_project(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    name: &str,
) -> Result<Decision> {
    let workspace = who.place()?.id.clone();
    let key = project_key(key)?;
    let name = name_field(name, "name")?;
    if tx.project_key_used(&workspace, &key)? {
        return Err(Error::Conflict(format!("project key {key} is taken")));
    }
    let payload = ProjectCreated {
        id: format!("p_{}", crate::auth::random_hex(6)),
        key,
        name,
        owner_id: None,
    };
    Ok(Decision {
        events: vec![who
            .event(now, events::PROJECT_CREATED, &payload)?
            .in_workspace(&workspace)],
        ..Decision::default()
    })
}

pub(super) fn update_project(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    name: Option<&str>,
    icon: Option<&str>,
) -> Result<Decision> {
    let project = named_project(tx, who, id)?;
    let name = match name {
        Some(name) => changed(&project.name, name_field(name, "name")?),
        None => None,
    };
    let icon = match icon {
        Some(icon) => changed(
            project.icon.as_deref().unwrap_or_default(),
            icon_field(&project, icon)?,
        ),
        None => None,
    };
    if name.is_none() && icon.is_none() {
        return Ok(Decision::default());
    }
    let payload = ProjectUpdated {
        id: project.id,
        name,
        icon,
        key: None,
    };
    Ok(Decision {
        events: vec![who.event(now, events::PROJECT_UPDATED, &payload)?],
        ..Decision::default()
    })
}

pub(super) fn delete_project(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    let project = named_project(tx, who, id)?;
    let filter = IssueFilter {
        project_id: Some(project.id.clone()),
        ..IssueFilter::default()
    };
    let mut issues = vec![];
    for issue in tx.issues_where(&filter)? {
        issues.extend(unclaimed_slice(tx, &issue.id())?);
    }
    let contents = ProjectContents {
        epics: tx.project_epics(&project.id)?,
        views: tx.project_views(&project.id)?,
        project: project.clone(),
        issues,
    };
    let payload = ProjectDeleted {
        never_used: false,
        issues: tx.project_issue_count(&project.id)?,
        id: project.id,
        key: project.key,
        name: project.name,
        contents: Some(Box::new(contents)),
    };
    Ok(Decision {
        events: vec![who.event(now, events::PROJECT_DELETED, &payload)?],
        ..Decision::default()
    })
}

pub(super) fn create_epic(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    name: &str,
    description: Option<&str>,
) -> Result<Decision> {
    let project = named_project(tx, who, project_id)?;
    let payload = EpicCreated {
        id: format!("e_{}", crate::auth::random_hex(6)),
        project_id: project.id,
        name: name_field(name, "name")?,
        description: epic_description(description.unwrap_or(""))?,
    };
    Ok(Decision {
        events: vec![who.event(now, events::EPIC_CREATED, &payload)?],
        ..Decision::default()
    })
}

pub(super) fn update_epic(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    name: Option<&str>,
    description: Option<&str>,
    archived: Option<bool>,
) -> Result<Decision> {
    let epic = find_epic(tx, id)?;
    let name = match name {
        Some(name) => changed(&epic.name, name_field(name, "name")?),
        None => None,
    };
    let description = match description {
        Some(text) => changed(&epic.description, epic_description(text)?),
        None => None,
    };
    let archived = archived.filter(|archived| *archived != epic.archived);
    if name.is_none() && description.is_none() && archived.is_none() {
        return Ok(Decision::default());
    }
    let payload = EpicUpdated {
        id: epic.id,
        name,
        description,
        archived,
    };
    Ok(Decision {
        events: vec![who.event(now, events::EPIC_UPDATED, &payload)?],
        ..Decision::default()
    })
}

/// Human-only, like deleting a project. The issues stay in the project with no
/// epic: each leaves it by its own `issue.updated` (so its history and its
/// involved members' feeds show it), then `epic.deleted` closes the epic.
pub(super) fn delete_epic(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    let epic = find_epic(tx, id)?;
    let keys = tx.epic_issue_keys(&epic.id)?;
    let mut events = Vec::with_capacity(keys.len() + 1);
    for key in &keys {
        let update = IssueUpdated {
            epic: Some(Delta {
                from: Some(epic.id.clone()),
                to: None,
            }),
            ..IssueUpdated::default()
        };
        let issue = IssueId::new(&epic.project_id, key);
        events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue), &update)?);
    }
    let payload = EpicDeleted {
        issues: i64::try_from(keys.len()).unwrap_or(i64::MAX),
        id: epic.id,
        project_id: epic.project_id,
        name: epic.name,
        description: epic.description,
        created_at: epic.created_at,
        archived: epic.archived,
        keys,
    };
    events.push(who.event(now, events::EPIC_DELETED, &payload)?);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

pub(super) fn create_label(tx: &mut dyn Tx, who: &Who, now: i64, name: &str) -> Result<Decision> {
    let workspace = &who.place()?.id;
    let name = name_field(name, "name")?;
    if tx.label(workspace, &name)?.is_some() {
        return Err(Error::Conflict(format!("label {name} already exists")));
    }
    Ok(Decision {
        events: vec![who
            .event(now, events::LABEL_CREATED, &LabelCreated { name })?
            .in_workspace(workspace)],
        ..Decision::default()
    })
}

pub(super) fn create_issue(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    draft: &IssueDraft,
) -> Result<Decision> {
    let project = project_ref(tx, who, &draft.project_id)?
        .ok_or_else(|| Error::Unprocessable(format!("project {} not found", draft.project_id)))?;
    let title = title_field(&draft.title)?;
    let description = text_field(draft.description.as_deref().unwrap_or(""), "description")?;
    let status = draft.status.unwrap_or(Status::Backlog);
    let note = note_text(draft.note.as_deref(), status == Status::Waiting)?;
    if status == Status::Waiting && note.is_none() {
        return Err(Error::Invalid(NOTE_REQUIRED.into()));
    }
    let assignee_id = match &draft.assignee_id {
        Some(id) => Some(resolve_assignee(tx, id)?),
        None => None,
    };
    let epic_id = match &draft.epic_id {
        Some(id) => Some(resolve_epic(tx, id, &project.id)?),
        None => None,
    };
    let due = due_after(
        Due::default(),
        &DueWrite {
            date: draft.due_date.as_deref().map(Some),
            time: draft.due_time.as_deref().map(Some),
            tz: draft.due_tz.as_deref().map(Some),
        },
    )?;
    let complexity = draft
        .complexity
        .as_deref()
        .map(Complexity::validate)
        .transpose()?;
    let labels = resolve_labels(tx, &draft.labels, &project)?;
    let rank = first_rank(tx, &project.id, status)?;

    let key = format!("{}-{}", project.key, project.next_number);
    let parent_link = match &draft.parent {
        Some(parent) => Some(links::parent_of_new(
            tx,
            who,
            now,
            &key,
            &project.id,
            parent,
        )?),
        None => None,
    };
    let id = IssueId::new(&project.id, &key);
    let payload = IssueCreated {
        project_id: project.id,
        number: project.next_number,
        epic_id,
        title,
        description,
        status,
        assignee_id,
        due_date: due.date,
        due_time: due.time,
        due_tz: due.tz,
        due_at: due.at,
        complexity,
        labels,
        rank,
        recurrence_id: None,
        occurrence_at: None,
    };
    let (file_events, effects) =
        issue_files::link_pending(tx, who, now, &id, &payload.description, &draft.files)?;
    let mut events = vec![who.event_on(now, events::ISSUE_CREATED, Some(&id), &payload)?];
    events.extend(file_events);
    events.extend(parent_link);
    if let Some(note) = note {
        events.push(comment_event(tx, who, now, &id, note, vec![], None, None)?);
    }
    Ok(Decision {
        repeat: None,
        events,
        effects,
    })
}

/// An issue assigned to an agent changes status only by that agent. Everyone
/// else may send it to Backlog, and from Backlog to Todo. Reordering inside a
/// status is not a status change and stays free.
fn check_ownership(tx: &mut dyn Tx, who: &Who, issue: &Issue, to: Status) -> Result<()> {
    if to == issue.status || to == Status::Backlog {
        return Ok(());
    }
    if issue.status == Status::Backlog && to == Status::Todo {
        return Ok(());
    }
    let Some(assignee_id) = &issue.assignee_id else {
        return Ok(());
    };
    if *assignee_id == who.id {
        return Ok(());
    }
    match tx.member(assignee_id)? {
        Some(assignee) if assignee.kind == Kind::Agent => Err(Error::Owned(format!(
            "Assigned to {name}. Only {name} moves it; you can move it to Backlog, or from Backlog to Todo.",
            name = assignee.name
        ))),
        _ => Ok(()),
    }
}

/// The `note` of a write as its comment's text; a blank one is none. `enters_waiting` says whether
/// the write puts the issue into Waiting, the only one that takes a note.
fn note_text(note: Option<&str>, enters_waiting: bool) -> Result<Option<String>> {
    match note.map(str::trim).filter(|note| !note.is_empty()) {
        Some(note) if enters_waiting => text_field(note, "note").map(Some),
        Some(_) => Err(Error::Invalid(NOTE_REFUSED.into())),
        None => Ok(None),
    }
}

/// The comment that rides with a status change. A move into Waiting says what
/// it waits for and from whom, and that text is posted as a comment by the
/// mover in the same decision. A note with any other change is refused, so the
/// comment exists iff the issue really moved into Waiting. Only a move that
/// puts back what the mover just took out of Waiting goes without one.
fn note_event(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue: &Issue,
    to: Option<Status>,
    note: Option<&str>,
) -> Result<Option<NewEvent>> {
    let into_waiting = to == Some(Status::Waiting) && issue.status != Status::Waiting;
    match note_text(note, into_waiting)? {
        Some(body) => comment_event(tx, who, now, &issue.id(), body, vec![], None, None).map(Some),
        None if !into_waiting => Ok(None),
        None if took_out_of_waiting(tx, who, now, &issue.id())? => Ok(None),
        None => Err(Error::Invalid(NOTE_REQUIRED.into())),
    }
}

/// Whether the last change of the issue's status was `who`'s, took it out of
/// Waiting and is recent enough to undo (law 22).
fn took_out_of_waiting(tx: &mut dyn Tx, who: &Who, now: i64, id: &IssueId) -> Result<bool> {
    for event in tx.events_of_issue(id)?.into_iter().rev() {
        if event.kind != events::ISSUE_UPDATED {
            continue;
        }
        let update: IssueUpdated = serde_json::from_value(event.payload)?;
        if let Some(status) = update.status {
            return Ok(status.from == Status::Waiting
                && event.actor == who.id
                && now - event.at <= RESTORE_WINDOW_MS);
        }
    }
    Ok(false)
}

pub(super) fn update_issue(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    patch: &IssuePatch,
) -> Result<Decision> {
    let issue = find_issue(tx, who, key)?;
    let mut update = IssueUpdated::default();
    if let Some(title) = &patch.title {
        update.title = delta(&issue.title, title_field(title)?);
    }
    if let Some(description) = &patch.description {
        update.description = delta(&issue.description, text_field(description, "description")?);
    }
    if let Some(status) = patch.status {
        check_ownership(tx, who, &issue, status)?;
        update.status = delta(&issue.status, status);
    }
    let note = note_event(tx, who, now, &issue, patch.status, patch.note.as_deref())?;
    if let Some(assignee) = &patch.assignee_id {
        let assignee = match assignee {
            Some(id) => Some(resolve_assignee(tx, id)?),
            None => None,
        };
        update.assignee = delta(&issue.assignee_id, assignee);
    }
    if let Some(epic) = &patch.epic_id {
        let epic = match epic {
            // Staying in an epic that was archived since is not an assignment.
            Some(id) if issue.epic_id.as_deref() == Some(id.as_str()) => Some(id.clone()),
            Some(id) => Some(resolve_epic(tx, id, &issue.project_id)?),
            None => None,
        };
        update.epic = delta(&issue.epic_id, epic);
    }
    let write = DueWrite {
        date: patch.due_date.as_ref().map(Option::as_deref),
        time: patch.due_time.as_ref().map(Option::as_deref),
        tz: patch.due_tz.as_ref().map(Option::as_deref),
    };
    if write.date.is_some() || write.time.is_some() || write.tz.is_some() {
        let was = Due {
            date: issue.due_date.clone(),
            time: issue.due_time.clone(),
            tz: issue.due_tz.clone(),
            at: issue.due_at,
        };
        let due = due_after(was, &write)?;
        update.due_date = delta(&issue.due_date, due.date);
        update.due_time = delta(&issue.due_time, due.time);
        update.due_tz = delta(&issue.due_tz, due.tz);
        update.due_at = delta(&issue.due_at, due.at);
    }
    if let Some(complexity) = &patch.complexity {
        let complexity = complexity
            .as_deref()
            .map(Complexity::validate)
            .transpose()?;
        update.complexity = delta(&issue.complexity, complexity);
    }
    if let Some(labels) = changed_labels(tx, &issue, patch)? {
        update.labels = delta(&issue.labels, labels);
    }
    if !patch.pull_requests_add.is_empty() || !patch.pull_requests_remove.is_empty() {
        let list = pull_request::apply_changes(
            &issue.pull_requests,
            &patch.pull_requests_add,
            &patch.pull_requests_remove,
        )?;
        update.pull_requests = delta(&issue.pull_requests, list);
    }
    let linked = links::plan(tx, who, now, &issue, patch)?;
    // Marking an issue a duplicate finishes it, unless it is finished already,
    // a status came with the patch, or it is an agent's to move.
    let open = !matches!(issue.status, Status::Done | Status::Canceled);
    if linked.made_duplicate
        && open
        && update.status.is_none()
        && check_ownership(tx, who, &issue, Status::Canceled).is_ok()
    {
        update.status = delta(&issue.status, Status::Canceled);
    }
    if update.is_empty() && linked.events.is_empty() {
        return Ok(Decision::default());
    }

    let mut events = vec![];
    if !update.is_empty() {
        events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue.id()), &update)?);
    }
    if let Some(Delta { to, .. }) = &update.status {
        let mut tops = LaneTops::default();
        let mut subs = vec![];
        if patch.close_sub_issues && matches!(to, Status::Done | Status::Canceled) {
            for sub in links::open_sub_issues(tx, &issue.id())? {
                // An agent's sub-issue stays open: only the agent moves it.
                if check_ownership(tx, who, &sub, *to).is_ok() {
                    let update = IssueUpdated {
                        status: delta(&sub.status, *to),
                        ..IssueUpdated::default()
                    };
                    let id = sub.id();
                    subs.push(who.event_on(now, events::ISSUE_UPDATED, Some(&id), &update)?);
                    subs.extend(close_events(tx, who, now, &sub, *to, &mut tops)?);
                }
            }
        }
        // Ranked last, so the issue closed by hand lands above its sub-issues.
        events.extend(close_events(tx, who, now, &issue, *to, &mut tops)?);
        events.extend(subs);
    }
    events.extend(note);
    events.extend(linked.events);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// What follows an issue's move to `to`: it starts at the top of its new
/// status, and Done or Canceled end a claim.
fn close_events(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue: &Issue,
    to: Status,
    tops: &mut LaneTops,
) -> Result<Vec<NewEvent>> {
    let ranked = IssueRanked {
        rank: tops.next(tx, &issue.project_id, to)?,
    };
    let mut events = vec![who.event_on(now, events::ISSUE_RANKED, Some(&issue.id()), &ranked)?];
    events.extend(release_on_close(who, now, issue, to)?);
    Ok(events)
}

/// Ranks above everything in a status, for several issues arriving in it in one
/// command: each lands above the one before, as the events are not applied yet.
#[derive(Default)]
pub(super) struct LaneTops(Vec<((String, Status), String)>);

impl LaneTops {
    pub(super) fn next(
        &mut self,
        tx: &mut dyn Tx,
        project_id: &str,
        status: Status,
    ) -> Result<String> {
        let at = self
            .0
            .iter()
            .position(|((p, s), _)| p == project_id && *s == status);
        let rank = match at {
            Some(i) => rank::between(None, Some(&self.0[i].1))?,
            None => first_rank(tx, project_id, status)?,
        };
        match at {
            Some(i) => self.0[i].1 = rank.clone(),
            None => self
                .0
                .push(((project_id.to_string(), status), rank.clone())),
        }
        Ok(rank)
    }
}

#[allow(clippy::too_many_arguments)]
pub(super) fn move_issue(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    status: Option<Status>,
    before: Option<&str>,
    after: Option<&str>,
    note: Option<&str>,
) -> Result<Decision> {
    let issue = find_issue(tx, who, key)?;
    let target = status.unwrap_or(issue.status);
    let status_changed = target != issue.status;
    check_ownership(tx, who, &issue, target)?;
    let note = note_event(tx, who, now, &issue, status, note)?;
    if before.is_none() && after.is_none() && !status_changed {
        return Err(Error::Invalid(
            "say where to move the issue: a new status, `before` or `after`".into(),
        ));
    }
    if before == Some(key) || after == Some(key) {
        return Err(Error::Invalid(
            "an issue cannot be placed next to itself".into(),
        ));
    }

    // The column the issue lands in, without the issue itself.
    let column: Vec<LaneEntry> = tx
        .lane(&issue.project_id, target)?
        .into_iter()
        .filter(|entry| entry.key != key)
        .collect();
    let position = |neighbor: &str| {
        column
            .iter()
            .position(|entry| entry.key == neighbor)
            .ok_or_else(|| {
                Error::Unprocessable(format!(
                    "{neighbor} is not in the {} column of this project",
                    target.as_str()
                ))
            })
    };
    let rank_at = |index: usize| column.get(index).map(|entry| entry.rank.as_str());

    let (lower, upper) = match (before.map(position), after.map(position)) {
        (Some(before), Some(after)) => {
            let (before, after) = (before?, after?);
            if after >= before {
                return Err(Error::Unprocessable(
                    "`after` must sit above `before`".into(),
                ));
            }
            (rank_at(after), rank_at(before))
        }
        (Some(before), None) => {
            let before = before?;
            (before.checked_sub(1).and_then(rank_at), rank_at(before))
        }
        (None, Some(after)) => {
            let after = after?;
            (rank_at(after), rank_at(after + 1))
        }
        (None, None) => (None, rank_at(0)),
    };

    let mut events = vec![];
    if status_changed {
        let update = IssueUpdated {
            status: delta(&issue.status, target),
            ..IssueUpdated::default()
        };
        events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue.id()), &update)?);
    } else if lower.is_none_or(|lower| lower < issue.rank.as_str())
        && upper.is_none_or(|upper| issue.rank.as_str() < upper)
    {
        return Ok(Decision::default()); // already exactly there
    }
    let ranked = IssueRanked {
        rank: rank::between(lower, upper)?,
    };
    events.push(who.event_on(now, events::ISSUE_RANKED, Some(&issue.id()), &ranked)?);
    if status_changed {
        events.extend(release_on_close(who, now, &issue, target)?);
    }
    events.extend(note);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

pub(super) fn delete_issue(tx: &mut dyn Tx, who: &Who, now: i64, key: &str) -> Result<Decision> {
    let issue = find_issue(tx, who, key)?;
    let payload = deletion(tx, &issue)?;
    let deleted = who.event_on(now, events::ISSUE_DELETED, Some(&issue.id()), &payload)?;
    Ok(Decision {
        events: vec![deleted],
        ..Decision::default()
    })
}

#[allow(clippy::too_many_arguments)]
pub(super) fn create_comment(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue_key: &str,
    body: &str,
    attachment_ids: &[String],
    reply_to: Option<&str>,
    key: Option<&str>,
) -> Result<Decision> {
    let issue = find_issue(tx, who, issue_key)?;
    let body = text_field(&required(body, "body")?, "body")?;
    let key = idempotency_key(key)?;
    // Before the files and the reply are checked: on a repeat the files are on
    // the first comment already.
    if let Some(key) = &key {
        if let Some(first) = sent_with(tx, who, &issue.id(), key)? {
            return repeated(first, &body, attachment_ids, reply_to);
        }
    }
    let attachments = super::issue_files::for_comment(tx, &issue, attachment_ids)?;
    let reply = reply_target(tx, &issue, reply_to)?;
    Ok(Decision {
        events: vec![comment_event(
            tx,
            who,
            now,
            &issue.id(),
            body,
            attachments,
            reply,
            key,
        )?],
        ..Decision::default()
    })
}

/// The writer's key for a comment: none when blank.
pub(crate) fn idempotency_key(key: Option<&str>) -> Result<Option<String>> {
    let Some(key) = key.map(str::trim).filter(|k| !k.is_empty()) else {
        return Ok(None);
    };
    if key.len() > MAX_IDEMPOTENCY_KEY || !key.bytes().all(|b| b.is_ascii_graphic()) {
        return Err(Error::Invalid(format!(
            "the idempotency key takes 1 to {MAX_IDEMPOTENCY_KEY} ASCII characters without \
             spaces, such as a UUID. Make up one per thing you write, or leave it out."
        )));
    }
    Ok(Some(key.to_string()))
}

/// The `comment.created` of the comment `who` posted on the issue with `key`.
fn sent_with(tx: &mut dyn Tx, who: &Who, issue: &IssueId, key: &str) -> Result<Option<Event>> {
    Ok(tx.events_of_issue(issue)?.into_iter().find(|e| {
        e.kind == events::COMMENT_CREATED
            && e.actor == who.id
            && e.payload["idempotency_key"] == key
    }))
}

/// A send whose key `first` has: the same content is answered with `first`,
/// other content is refused.
fn repeated(
    first: Event,
    body: &str,
    attachment_ids: &[String],
    reply_to: Option<&str>,
) -> Result<Decision> {
    let sent: CommentCreated = serde_json::from_value(first.payload.clone())?;
    let files = |ids: &[String]| ids.iter().cloned().collect::<BTreeSet<_>>();
    let reply_to = reply_to.map(str::trim).filter(|id| !id.is_empty());
    if sent.body != body
        || files(&sent.attachments) != files(attachment_ids)
        || sent.reply_to.as_deref() != reply_to
    {
        return Err(Error::Unprocessable(format!(
            "this idempotency key already posted comment {} with other content, so nothing was \
             written. Send a new comment with a new key.",
            sent.id
        )));
    }
    Ok(Decision {
        repeat: Some(first),
        ..Decision::default()
    })
}

/// The comment a new comment answers: its id and author. Blank means none.
/// One check for REST and MCP. A comment of another issue is refused with the
/// same words as a missing one, so the error does not say where it lives.
fn reply_target(
    tx: &mut dyn Tx,
    issue: &Issue,
    reply_to: Option<&str>,
) -> Result<Option<(String, MemberId)>> {
    let Some(id) = reply_to.map(str::trim).filter(|id| !id.is_empty()) else {
        return Ok(None);
    };
    match tx.comment(id)? {
        Some(c) if c.issue_id == issue.id() => Ok(Some((c.id, c.author_id))),
        _ => Err(Error::Unprocessable(format!(
            "reply_to {id:?} is not a comment of {}. It takes the id of an earlier \
             comment on this issue: read it from `get_issue` (`comments[].id`), or leave it out.",
            issue.key
        ))),
    }
}

/// A comment on an issue, with the members its text mentions.
#[allow(clippy::too_many_arguments)]
fn comment_event(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue: &IssueId,
    body: String,
    attachments: Vec<String>,
    reply: Option<(String, MemberId)>,
    idempotency_key: Option<String>,
) -> Result<NewEvent> {
    let mut mentions: Vec<MemberId> = vec![];
    for id in mentioned_ids(&body) {
        if !mentions.iter().any(|m| m == id) && tx.member(id)?.is_some() {
            mentions.push(id.to_string());
        }
    }
    let (reply_to, reply_to_author) = reply.unzip();
    let payload = CommentCreated {
        id: format!("c_{}", crate::auth::random_hex(6)),
        body,
        mentions,
        attachments,
        reply_to,
        reply_to_author,
        idempotency_key,
    };
    who.event_on(now, events::COMMENT_CREATED, Some(issue), &payload)
}

/// The ids in `@{id}` tokens, in order. A token is `@{`, an id and `}`.
pub(super) fn mentioned_ids(body: &str) -> Vec<&str> {
    body.match_indices(MENTION_OPEN)
        .filter_map(|(at, _)| {
            let rest = &body[at + MENTION_OPEN.len()..];
            let id = &rest[..rest.find('}')?];
            let is_id = !id.is_empty()
                && id
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-');
            is_id.then_some(id)
        })
        .collect()
}

/// The delete of an issue, with all a restore puts back.
pub(super) fn deletion(tx: &mut dyn Tx, issue: &Issue) -> Result<IssueDeleted> {
    Ok(IssueDeleted {
        key: issue.key.clone(),
        title: issue.title.clone(),
        project_id: issue.project_id.clone(),
        slice: unclaimed_slice(tx, &issue.id())?.map(Box::new),
        moved: false,
        undone: false,
    })
}

/// What a delete takes, for a restore to put back. A claim never comes back.
pub(super) fn unclaimed_slice(tx: &mut dyn Tx, id: &IssueId) -> Result<Option<IssueSlice>> {
    Ok(tx.issue_slice(id)?.map(|mut slice| {
        slice.issue.claim = None;
        slice
    }))
}

/// The issue a caller names by its key, in the workspace they work in.
pub(super) fn find_issue(tx: &mut dyn Tx, who: &Who, key: &str) -> Result<Issue> {
    tx.issue_in(&who.place()?.id, key)?
        .ok_or_else(|| no_issue(key))
}

pub(super) fn no_issue(key: &str) -> Error {
    Error::NotFound(format!("issue {key} not found"))
}

pub(super) fn title_field(value: &str) -> Result<String> {
    let value = required(value, "title")?;
    if value.chars().count() > MAX_TITLE_CHARS {
        return Err(Error::Invalid(format!(
            "title must have at most {MAX_TITLE_CHARS} characters"
        )));
    }
    Ok(value)
}

pub(super) fn text_field(value: &str, field: &str) -> Result<String> {
    if value.chars().count() > MAX_TEXT_CHARS {
        return Err(Error::Invalid(format!(
            "{field} must have at most {MAX_TEXT_CHARS} characters"
        )));
    }
    Ok(value.trim().to_string())
}

pub(super) fn resolve_assignee(tx: &mut dyn Tx, id: &str) -> Result<MemberId> {
    match tx.member(id)? {
        Some(member) if member.revoked_at.is_none() => Ok(member.id),
        _ => Err(Error::Unprocessable(format!(
            "assignee {} is not an active member; {}",
            refusal::shown(id),
            refusal::FIND_MEMBERS
        ))),
    }
}

pub(super) fn resolve_epic(tx: &mut dyn Tx, id: &str, project_id: &str) -> Result<EpicId> {
    match tx.epic(id)? {
        Some(epic) if epic.project_id == project_id && epic.archived => Err(Error::Unprocessable(
            format!("epic {id} is archived; {}", refusal::FIND_EPICS),
        )),
        Some(epic) if epic.project_id == project_id => Ok(epic.id),
        Some(_) => Err(Error::Unprocessable(format!(
            "epic {id} belongs to another project; {}",
            refusal::FIND_EPICS
        ))),
        None => Err(Error::Unprocessable(no_epic(id))),
    }
}

/// The set of labels the patch leaves on the issue, when it says anything about
/// them: the whole set, or what to add and then remove from what is there now,
/// so that two writers do not undo each other.
fn changed_labels(
    tx: &mut dyn Tx,
    issue: &Issue,
    patch: &IssuePatch,
) -> Result<Option<Vec<String>>> {
    let each = !patch.add_labels.is_empty() || !patch.remove_labels.is_empty();
    if !each && patch.labels.is_none() {
        return Ok(None);
    }
    if each && patch.labels.is_some() {
        return Err(Error::Invalid(
            "`labels` replaces the whole set, so send it or `add_labels` and `remove_labels`, not both"
                .into(),
        ));
    }
    let project = find_project(tx, &issue.project_id)?;
    if let Some(labels) = &patch.labels {
        return resolve_labels(tx, labels, &project).map(Some);
    }
    let mut labels = issue.labels.clone();
    labels.extend(resolve_labels(tx, &patch.add_labels, &project)?);
    for name in &patch.remove_labels {
        // A label nobody made is on no issue, so there is nothing to take off.
        if let Some(label) = tx.label(&project.workspace_id, name.trim())? {
            labels.retain(|l| *l != label.name);
        }
    }
    Ok(Some(sorted_labels(labels)))
}

/// The stored spelling of each label of the project's workspace, without
/// duplicates, in one stable order.
pub(super) fn resolve_labels(
    tx: &mut dyn Tx,
    names: &[String],
    project: &Project,
) -> Result<Vec<String>> {
    let mut labels = Vec::with_capacity(names.len());
    for name in names {
        let label = tx
            .label(&project.workspace_id, name.trim())?
            .ok_or_else(|| unknown_label(name.trim()))?;
        labels.push(label.name);
    }
    Ok(sorted_labels(labels))
}

fn unknown_label(name: &str) -> Error {
    Error::Unprocessable(format!(
        "label {} does not exist; list the labels with `get_workspace` or `GET /api/labels`, \
         and make one with `create_label` or `POST /api/labels`",
        refusal::shown(name)
    ))
}

/// A rank above every issue of the column.
pub(super) fn first_rank(tx: &mut dyn Tx, project_id: &str, status: Status) -> Result<String> {
    let lane = tx.lane(project_id, status)?;
    rank::between(None, lane.first().map(|entry| entry.rank.as_str()))
}

pub(super) fn delta<T: PartialEq + Clone>(from: &T, to: T) -> Option<Delta<T>> {
    (*from != to).then(|| Delta {
        from: from.clone(),
        to,
    })
}

#[cfg(test)]
mod tests {
    use crate::apply::apply;
    use crate::apply::fixtures::ByKey;
    use crate::events::{
        EPIC_CREATED, EPIC_DELETED, EPIC_UPDATED, LABEL_CREATED, PROJECT_CREATED, PROJECT_UPDATED,
    };
    use crate::model::{Actor, Command, Event};
    use crate::store::{SqliteStore, Store};

    fn store() -> SqliteStore {
        SqliteStore::open_in_memory().unwrap()
    }

    fn agent(store: &SqliteStore) -> Actor {
        let events = apply(
            store,
            &Actor::System,
            Command::JoinAgent {
                name: "Tenex".into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        Actor::Member(events[0].payload["id"].as_str().unwrap().to_string())
    }

    fn run(store: &SqliteStore, actor: &Actor, command: Command) -> Result<Vec<Event>, String> {
        apply(store, actor, command).map_err(|e| e.code().to_string())
    }

    fn project(store: &SqliteStore, actor: &Actor, key: &str) -> String {
        let events = apply(
            store,
            actor,
            Command::CreateProject {
                key: key.into(),
                name: "Zirkular".into(),
            },
        )
        .unwrap();
        events[0].payload["id"].as_str().unwrap().to_string()
    }

    #[test]
    fn a_project_gets_an_upper_case_key_and_starts_numbering_at_one() {
        let store = store();
        let actor = agent(&store);
        let id = project(&store, &actor, " zir ");
        let project = store.project_by_id(&id).unwrap().unwrap();
        assert_eq!(
            (
                project.key.as_str(),
                project.name.as_str(),
                project.next_number
            ),
            ("ZIR", "Zirkular", 1)
        );
        let events = store.events_after(0, 10).unwrap();
        assert_eq!(events.last().unwrap().kind, PROJECT_CREATED);
    }

    #[test]
    fn project_keys_must_be_well_formed_and_unique() {
        let store = store();
        let actor = agent(&store);
        project(&store, &actor, "ZIR");
        for (key, code) in [
            ("", "invalid"),
            ("Z", "invalid"),
            ("1AB", "invalid"),
            ("Z-R", "invalid"),
            ("ABCDEFGHI", "invalid"),
            ("zir", "conflict"),
        ] {
            let result = run(
                &store,
                &actor,
                Command::CreateProject {
                    key: key.into(),
                    name: "X".into(),
                },
            );
            assert_eq!(result.unwrap_err(), code, "{key}");
        }
    }

    #[test]
    fn renaming_a_project_records_from_and_to_and_a_no_op_writes_nothing() {
        let store = store();
        let actor = agent(&store);
        let id = project(&store, &actor, "ZIR");
        let renamed = run(
            &store,
            &actor,
            Command::UpdateProject {
                id: id.clone(),
                name: Some("Zirkular v2".into()),
                icon: None,
            },
        )
        .unwrap();
        assert_eq!(renamed[0].kind, PROJECT_UPDATED);
        assert_eq!(renamed[0].payload["name"]["from"], "Zirkular");
        assert_eq!(renamed[0].payload["name"]["to"], "Zirkular v2");
        assert_eq!(
            store.project_by_id(&id).unwrap().unwrap().name,
            "Zirkular v2"
        );

        let same = run(
            &store,
            &actor,
            Command::UpdateProject {
                id,
                name: Some("Zirkular v2".into()),
                icon: None,
            },
        )
        .unwrap();
        assert!(same.is_empty());
    }

    #[test]
    fn an_unknown_project_is_not_found() {
        let store = store();
        let actor = agent(&store);
        let result = run(
            &store,
            &actor,
            Command::UpdateProject {
                id: "nope".into(),
                name: Some("X".into()),
                icon: None,
            },
        );
        assert_eq!(result.unwrap_err(), "not_found");
    }

    #[test]
    fn epics_belong_to_a_project_and_can_be_renamed() {
        let store = store();
        let actor = agent(&store);
        let project_id = project(&store, &actor, "ZIR");
        let created = run(
            &store,
            &actor,
            Command::CreateEpic {
                project_id: project_id.clone(),
                name: "Web app".into(),
                description: None,
            },
        )
        .unwrap();
        assert_eq!(created[0].kind, EPIC_CREATED);
        let epic_id = created[0].payload["id"].as_str().unwrap().to_string();
        assert_eq!(store.epics(Some(&project_id)).unwrap().len(), 1);

        let renamed = run(
            &store,
            &actor,
            Command::UpdateEpic {
                id: epic_id.clone(),
                name: Some("Web".into()),
                description: None,
                archived: None,
            },
        )
        .unwrap();
        assert_eq!(renamed[0].kind, EPIC_UPDATED);
        assert_eq!(store.epic(&epic_id).unwrap().unwrap().name, "Web");

        for command in [
            Command::CreateEpic {
                project_id: "nope".into(),
                name: "X".into(),
                description: None,
            },
            Command::UpdateEpic {
                id: "nope".into(),
                name: Some("X".into()),
                description: None,
                archived: None,
            },
        ] {
            assert_eq!(run(&store, &actor, command).unwrap_err(), "not_found");
        }
        let blank = Command::CreateEpic {
            project_id,
            name: " ".into(),
            description: None,
        };
        assert_eq!(run(&store, &actor, blank).unwrap_err(), "invalid");
    }

    #[test]
    fn an_epic_has_a_description_that_anyone_can_set_and_a_no_op_writes_nothing() {
        let store = store();
        let actor = agent(&store);
        let project_id = project(&store, &actor, "ZIR");
        let created = run(
            &store,
            &actor,
            Command::CreateEpic {
                project_id,
                name: "Web".into(),
                description: Some("  The web app  ".into()),
            },
        )
        .unwrap();
        let id = created[0].payload["id"].as_str().unwrap().to_string();
        assert_eq!(store.epic(&id).unwrap().unwrap().description, "The web app");

        let update = |description: &str| Command::UpdateEpic {
            id: id.clone(),
            name: None,
            description: Some(description.into()),
            archived: None,
        };
        let edited = run(&store, &actor, update("Sign-in and settings")).unwrap();
        assert_eq!(edited[0].kind, EPIC_UPDATED);
        assert_eq!(edited[0].payload["description"]["from"], "The web app");
        assert_eq!(
            store.epic(&id).unwrap().unwrap().description,
            "Sign-in and settings"
        );
        assert!(run(&store, &actor, update("Sign-in and settings"))
            .unwrap()
            .is_empty());

        // An empty description is allowed: it clears the text.
        run(&store, &actor, update("")).unwrap();
        assert_eq!(store.epic(&id).unwrap().unwrap().description, "");
    }

    #[test]
    fn deleting_an_epic_is_for_humans_and_its_issues_stay_without_an_epic() {
        let w = World::new();
        let epic = w
            .do_as(
                &w.human,
                Command::CreateEpic {
                    project_id: w.project_id.clone(),
                    name: "Ingestion".into(),
                    description: None,
                },
            )
            .unwrap()[0]
            .payload["id"]
            .as_str()
            .unwrap()
            .to_string();
        let inside = |title: &str| {
            w.do_as(
                &w.human,
                Command::CreateIssue(IssueDraft {
                    epic_id: Some(epic.clone()),
                    ..w.draft(title)
                }),
            )
            .unwrap()[0]
                .issue_key
                .clone()
                .unwrap()
        };
        let (a, b) = (inside("A"), inside("B"));
        let outside = w.create("C", Status::Backlog);
        let before = w.store.issue(&w.store.id_of(&a)).unwrap().unwrap();

        let delete = Command::DeleteEpic { id: epic.clone() };
        assert_eq!(w.do_as(&w.agent, delete.clone()).unwrap_err(), "human_only");
        assert!(w.store.epic(&epic).unwrap().is_some());

        let events = w.do_as(&w.human, delete.clone()).unwrap();
        let kinds: Vec<_> = events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(kinds, [ISSUE_UPDATED, ISSUE_UPDATED, EPIC_DELETED]);
        assert_eq!(events[0].issue_key.as_deref(), Some(a.as_str()));
        assert_eq!(events[0].payload["epic"]["from"], epic.as_str());
        assert_eq!(events[0].payload["epic"]["to"], serde_json::Value::Null);
        assert_eq!(events[1].issue_key.as_deref(), Some(b.as_str()));
        assert_eq!(events[2].payload["id"], epic.as_str());
        assert_eq!(events[2].payload["name"], "Ingestion");
        assert_eq!(events[2].payload["issues"], 2);

        assert!(w.store.epic(&epic).unwrap().is_none());
        for key in [&a, &b] {
            let issue = w.store.issue(&w.store.id_of(key)).unwrap().unwrap();
            assert_eq!(issue.epic_id, None);
        }
        let after = w.store.issue(&w.store.id_of(&a)).unwrap().unwrap();
        assert_eq!((after.status, after.rank), (before.status, before.rank));
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&outside))
                .unwrap()
                .unwrap()
                .epic_id,
            None
        );

        assert_eq!(w.do_as(&w.human, delete).unwrap_err(), "not_found");
    }

    #[test]
    fn an_archived_epic_keeps_its_issues_and_takes_no_new_ones() {
        let w = World::new();
        let epic = w
            .do_as(
                &w.human,
                Command::CreateEpic {
                    project_id: w.project_id.clone(),
                    name: "Done".into(),
                    description: None,
                },
            )
            .unwrap()[0]
            .payload["id"]
            .as_str()
            .unwrap()
            .to_string();
        let inside = w
            .do_as(
                &w.human,
                Command::CreateIssue(IssueDraft {
                    epic_id: Some(epic.clone()),
                    ..w.draft("In")
                }),
            )
            .unwrap()[0]
            .issue_key
            .clone()
            .unwrap();
        let outside = w.create("Out", Status::Backlog);
        let archive = |archived| Command::UpdateEpic {
            id: epic.clone(),
            name: None,
            description: None,
            archived: Some(archived),
        };
        let patch_epic = |key: &str, epic_id: Option<&str>| Command::UpdateIssue {
            key: key.into(),
            patch: IssuePatch {
                epic_id: Some(epic_id.map(str::to_string)),
                ..IssuePatch::default()
            },
        };

        // An agent may archive; one event, and the issue is not touched.
        let events = w.do_as(&w.agent, archive(true)).unwrap();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, EPIC_UPDATED);
        assert_eq!(events[0].payload["archived"], true);
        assert!(w.store.epic(&epic).unwrap().unwrap().archived);
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&inside))
                .unwrap()
                .unwrap()
                .epic_id
                .as_deref(),
            Some(epic.as_str())
        );
        // Archiving what is archived writes nothing.
        assert!(w.do_as(&w.human, archive(true)).unwrap().is_empty());

        // Nothing new goes in, on create or on update.
        let create = Command::CreateIssue(IssueDraft {
            epic_id: Some(epic.clone()),
            ..w.draft("New")
        });
        assert_eq!(w.do_as(&w.human, create).unwrap_err(), "unprocessable");
        let into = patch_epic(&outside, Some(&epic));
        assert_eq!(w.do_as(&w.human, into).unwrap_err(), "unprocessable");
        // The one inside keeps working, and can leave.
        let same = Command::UpdateIssue {
            key: inside.clone(),
            patch: IssuePatch {
                epic_id: Some(Some(epic.clone())),
                title: Some("Renamed".into()),
                ..IssuePatch::default()
            },
        };
        w.do_as(&w.agent, same).unwrap();
        w.do_as(&w.human, patch_epic(&inside, None)).unwrap();
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&inside))
                .unwrap()
                .unwrap()
                .epic_id,
            None
        );

        // Unarchived, it takes issues again.
        w.do_as(&w.agent, archive(false)).unwrap();
        assert!(!w.store.epic(&epic).unwrap().unwrap().archived);
        w.do_as(&w.human, patch_epic(&outside, Some(&epic)))
            .unwrap();
    }

    #[test]
    fn deleting_an_empty_epic_writes_one_event() {
        let w = World::new();
        let epic = w
            .do_as(
                &w.human,
                Command::CreateEpic {
                    project_id: w.project_id.clone(),
                    name: "Empty".into(),
                    description: None,
                },
            )
            .unwrap()[0]
            .payload["id"]
            .as_str()
            .unwrap()
            .to_string();
        let events = w.do_as(&w.human, Command::DeleteEpic { id: epic }).unwrap();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, EPIC_DELETED);
        assert_eq!(events[0].payload["issues"], 0);
    }

    #[test]
    fn labels_are_unique_without_regard_to_case() {
        let store = store();
        let actor = agent(&store);
        let created = run(
            &store,
            &actor,
            Command::CreateLabel {
                name: " Bug ".into(),
            },
        )
        .unwrap();
        assert_eq!(created[0].kind, LABEL_CREATED);
        let names: Vec<String> = store
            .labels()
            .unwrap()
            .into_iter()
            .map(|l| l.name)
            .collect();
        assert_eq!(names, ["Bug"]);

        let again = run(&store, &actor, Command::CreateLabel { name: "bug".into() });
        assert_eq!(again.unwrap_err(), "conflict");
        let blank = run(&store, &actor, Command::CreateLabel { name: "".into() });
        assert_eq!(blank.unwrap_err(), "invalid");
    }

    // ---- issues, ranks and comments ----

    use super::NOTE_REQUIRED;
    use crate::events::{
        COMMENT_CREATED, ISSUE_CREATED, ISSUE_RANKED, ISSUE_UNLINKED, ISSUE_UPDATED,
    };
    use crate::model::{Complexity, IssueDraft, IssuePatch, LinkRef, Relation, Status};
    use crate::store::IssueFilter;

    /// The note of an issue the tests create in Waiting.
    const CREATE_NOTE: &str = "a reason to start with";

    /// A store with one project, an agent and a human, plus helpers.
    struct World {
        store: SqliteStore,
        agent: Actor,
        human: Actor,
        project_id: String,
    }

    impl World {
        fn new() -> World {
            let store = store();
            let agent = agent(&store);
            let joined = apply(
                &store,
                &Actor::System,
                Command::JoinHuman {
                    name: "Unai".into(),
                    email: "u@example.com".into(),
                    role: None,
                    password_hash: "h".into(),
                },
            )
            .unwrap();
            let human = Actor::Member(joined[0].payload["id"].as_str().unwrap().to_string());
            let project_id = project(&store, &agent, "ZIR");
            World {
                store,
                agent,
                human,
                project_id,
            }
        }

        fn do_as(&self, actor: &Actor, command: Command) -> Result<Vec<Event>, String> {
            run(&self.store, actor, command)
        }

        fn draft(&self, title: &str) -> IssueDraft {
            IssueDraft {
                project_id: self.project_id.clone(),
                title: title.into(),
                ..IssueDraft::default()
            }
        }

        fn create(&self, title: &str, status: Status) -> String {
            let events = self
                .do_as(
                    &self.agent,
                    Command::CreateIssue(IssueDraft {
                        status: Some(status),
                        note: (status == Status::Waiting).then(|| CREATE_NOTE.into()),
                        ..self.draft(title)
                    }),
                )
                .unwrap();
            events[0].issue_key.clone().unwrap()
        }

        fn update(&self, key: &str, patch: IssuePatch) -> Result<Vec<Event>, String> {
            self.do_as(
                &self.agent,
                Command::UpdateIssue {
                    key: key.into(),
                    patch,
                },
            )
        }

        fn move_issue(
            &self,
            key: &str,
            status: Option<Status>,
            before: Option<&str>,
            after: Option<&str>,
        ) -> Result<Vec<Event>, String> {
            self.do_as(
                &self.agent,
                Command::MoveIssue {
                    key: key.into(),
                    status,
                    before: before.map(str::to_string),
                    after: after.map(str::to_string),
                    note: None,
                },
            )
        }

        /// The issue's comments, without the note it may have been created with.
        fn later_comments(&self, key: &str) -> Vec<String> {
            let comments = self.store.comments(&self.store.id_of(key)).unwrap();
            (comments.into_iter())
                .map(|c| c.body)
                .filter(|body| body != CREATE_NOTE)
                .collect()
        }

        /// Issue keys of one status of the project, top to bottom.
        fn lane(&self, status: Status) -> Vec<String> {
            self.store
                .issues(&IssueFilter {
                    project_id: Some(self.project_id.clone()),
                    status: Some(status),
                    ..IssueFilter::default()
                })
                .unwrap()
                .into_iter()
                .map(|i| i.key)
                .collect()
        }

        fn member_id(actor: &Actor) -> String {
            actor.id().to_string()
        }
    }

    /// An issue in `status`, assigned to the world's agent.
    fn agent_issue(w: &World, status: Status) -> String {
        let key = w.create("Owned", status);
        w.update(
            &key,
            IssuePatch {
                assignee_id: Some(Some(w.agent.id().to_string())),
                ..IssuePatch::default()
            },
        )
        .unwrap();
        key
    }

    fn labelled(w: &World, names: &[&str]) -> String {
        for name in ["Bug", "blue", "red"] {
            let _ = w.do_as(&w.human, Command::CreateLabel { name: name.into() });
        }
        let key = w.create("Labelled", Status::Todo);
        w.update(
            &key,
            IssuePatch {
                labels: Some(names.iter().map(|n| n.to_string()).collect()),
                ..IssuePatch::default()
            },
        )
        .unwrap();
        key
    }

    fn change_labels(add: &[&str], remove: &[&str]) -> IssuePatch {
        IssuePatch {
            add_labels: add.iter().map(|n| n.to_string()).collect(),
            remove_labels: remove.iter().map(|n| n.to_string()).collect(),
            ..IssuePatch::default()
        }
    }

    fn labels_of(w: &World, key: &str) -> Vec<String> {
        w.store.issue(&w.store.id_of(key)).unwrap().unwrap().labels
    }

    #[test]
    fn two_writers_who_each_add_a_label_both_keep_theirs() {
        let w = World::new();
        let key = labelled(&w, &["Bug"]);

        // Neither has seen the other's write.
        w.update(&key, change_labels(&["blue"], &[])).unwrap();
        let events = w.update(&key, change_labels(&["red"], &[])).unwrap();

        assert_eq!(labels_of(&w, &key), ["blue", "Bug", "red"]);
        assert_eq!(
            events[0].payload["labels"],
            serde_json::json!({"from": ["blue", "Bug"], "to": ["blue", "Bug", "red"]})
        );
    }

    #[test]
    fn labels_are_added_and_removed_by_name_and_what_changes_nothing_writes_nothing() {
        let w = World::new();
        let key = labelled(&w, &["Bug", "blue"]);

        for patch in [
            change_labels(&[" BUG "], &[]),
            change_labels(&[], &["red", "nope"]),
        ] {
            assert!(w.update(&key, patch).unwrap().is_empty());
        }
        w.update(&key, change_labels(&[], &[" bug "])).unwrap();
        assert_eq!(labels_of(&w, &key), ["blue"]);
        // The same label in both: added, then removed.
        w.update(&key, change_labels(&["red"], &["RED", "blue"]))
            .unwrap();
        assert!(labels_of(&w, &key).is_empty());
    }

    #[test]
    fn a_label_change_that_cannot_be_read_is_refused_and_writes_nothing() {
        let w = World::new();
        let key = labelled(&w, &["Bug"]);

        let unknown = change_labels(&["blue", "nope"], &["Bug"]);
        assert_eq!(w.update(&key, unknown).unwrap_err(), "unprocessable");
        for patch in [change_labels(&["red"], &[]), change_labels(&[], &["Bug"])] {
            let both = IssuePatch {
                labels: Some(vec![]),
                ..patch
            };
            assert_eq!(w.update(&key, both).unwrap_err(), "invalid");
        }
        assert_eq!(labels_of(&w, &key), ["Bug"]);
    }

    #[test]
    fn only_the_assigned_agent_moves_its_issue_others_can_send_it_to_backlog_or_from_backlog_to_todo(
    ) {
        let w = World::new();
        let key = agent_issue(&w, Status::Todo);
        let move_as = |actor: &Actor, status| {
            w.do_as(
                actor,
                Command::MoveIssue {
                    key: key.clone(),
                    status: Some(status),
                    before: None,
                    after: None,
                    note: None,
                },
            )
        };
        let update_as = |actor: &Actor, status| {
            w.do_as(
                actor,
                Command::UpdateIssue {
                    key: key.clone(),
                    patch: IssuePatch {
                        status: Some(status),
                        ..IssuePatch::default()
                    },
                },
            )
        };

        assert_eq!(move_as(&w.human, Status::InReview).unwrap_err(), "owned");
        assert_eq!(update_as(&w.human, Status::Done).unwrap_err(), "owned");
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
            Status::Todo
        );

        move_as(&w.human, Status::Backlog).unwrap();
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
            Status::Backlog
        );
        assert_eq!(move_as(&w.human, Status::InProgress).unwrap_err(), "owned");
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
            Status::Backlog
        );

        move_as(&w.human, Status::Todo).unwrap();
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
            Status::Todo
        );

        move_as(&w.agent, Status::InProgress).unwrap();
        update_as(&w.agent, Status::InReview).unwrap();
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
            Status::InReview
        );
    }

    /// A move into Waiting as `actor`, through `move_issue` or through `update_issue`.
    fn into_waiting(
        w: &World,
        actor: &Actor,
        key: &str,
        by_update: bool,
        note: Option<&str>,
    ) -> crate::error::Result<Vec<Event>> {
        let note = note.map(str::to_string);
        let command = if by_update {
            Command::UpdateIssue {
                key: key.into(),
                patch: IssuePatch {
                    status: Some(Status::Waiting),
                    note,
                    ..IssuePatch::default()
                },
            }
        } else {
            Command::MoveIssue {
                key: key.into(),
                status: Some(Status::Waiting),
                before: None,
                after: None,
                note,
            }
        };
        crate::apply::apply(&w.store, actor, command)
    }

    #[test]
    fn a_move_into_waiting_posts_its_note_as_a_comment_by_the_mover() {
        for by_update in [false, true] {
            let w = World::new();
            let key = w.create("Blocked", Status::InProgress);
            let events = into_waiting(
                &w,
                &w.agent,
                &key,
                by_update,
                Some("  the deploy, from ops "),
            )
            .unwrap();
            let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
            assert_eq!(kinds, [ISSUE_UPDATED, ISSUE_RANKED, COMMENT_CREATED]);
            assert_eq!(events[0].payload["status"]["to"], "waiting");
            assert_eq!(events[2].actor, w.agent.id());

            let comments = w.store.comments(&w.store.id_of(&key)).unwrap();
            assert_eq!(comments.len(), 1);
            assert_eq!(comments[0].body, "the deploy, from ops");
            assert_eq!(comments[0].author_id, w.agent.id());
            assert_eq!(
                w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
                Status::Waiting
            );
        }
    }

    #[test]
    fn a_move_into_waiting_without_a_note_is_refused_and_changes_nothing() {
        for by_update in [false, true] {
            for note in [None, Some(""), Some("  \n ")] {
                let w = World::new();
                let key = w.create("Blocked", Status::InProgress);
                let error = into_waiting(&w, &w.agent, &key, by_update, note).unwrap_err();
                assert_eq!(error.code(), "invalid");
                assert!(error.message().contains("`note`"), "{}", error.message());
                assert!(error.message().contains("from whom"), "{}", error.message());
                assert_eq!(
                    w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().status,
                    Status::InProgress
                );
                assert!(w.store.comments(&w.store.id_of(&key)).unwrap().is_empty());
            }
        }
    }

    #[test]
    fn a_human_moving_their_own_issue_into_waiting_needs_the_note_too() {
        let w = World::new();
        let key = w.create("Mine", Status::InProgress);
        let error = into_waiting(&w, &w.human, &key, false, None).unwrap_err();
        assert_eq!(error.code(), "invalid");
        into_waiting(&w, &w.human, &key, false, Some("legal, from Ana")).unwrap();
        assert_eq!(
            w.store.comments(&w.store.id_of(&key)).unwrap()[0].author_id,
            w.human.id()
        );
    }

    #[test]
    fn a_note_goes_only_with_a_status_change_into_waiting() {
        let w = World::new();
        let key = w.create("Plain", Status::InProgress);
        let other = w.create("Other", Status::Waiting);
        let note = || Some("because".to_string());
        let attempts = [
            // Another status.
            Command::MoveIssue {
                key: key.clone(),
                status: Some(Status::Done),
                before: None,
                after: None,
                note: note(),
            },
            // No status at all.
            Command::MoveIssue {
                key: key.clone(),
                status: None,
                before: Some(other.clone()),
                after: None,
                note: note(),
            },
            // Already waiting.
            Command::MoveIssue {
                key: other.clone(),
                status: Some(Status::Waiting),
                before: None,
                after: None,
                note: note(),
            },
            Command::UpdateIssue {
                key: key.clone(),
                patch: IssuePatch {
                    title: Some("Renamed".into()),
                    note: note(),
                    ..IssuePatch::default()
                },
            },
        ];
        for command in attempts {
            let error = crate::apply::apply(&w.store, &w.agent, command).unwrap_err();
            assert_eq!(error.code(), "invalid");
            assert!(error.message().contains("comment"), "{}", error.message());
        }
        assert!(w.later_comments(&key).is_empty());
        assert!(w.later_comments(&other).is_empty());
        assert_eq!(
            w.store.issue(&w.store.id_of(&key)).unwrap().unwrap().title,
            "Plain"
        );
    }

    #[test]
    fn a_create_in_waiting_posts_its_note_as_a_comment_by_the_creator() {
        let w = World::new();
        for actor in [&w.agent, &w.human] {
            let create = Command::CreateIssue(IssueDraft {
                status: Some(Status::Waiting),
                note: Some("  legal, from Ana ".into()),
                ..w.draft("Banner")
            });
            let events = w.do_as(actor, create).unwrap();
            let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
            assert_eq!(kinds, [ISSUE_CREATED, COMMENT_CREATED]);
            let comments = w.store.comments(events[0].issue.as_ref().unwrap()).unwrap();
            assert_eq!(comments.len(), 1);
            assert_eq!(comments[0].body, "legal, from Ana");
            assert_eq!(comments[0].author_id, actor.id());
        }
    }

    #[test]
    fn a_create_with_the_note_its_status_does_not_take_writes_nothing() {
        let w = World::new();
        let parent = w.create("Parent", Status::Todo);
        let head = w.store.head_seq().unwrap();
        let cases = [
            (Status::Waiting, None),
            (Status::Waiting, Some("  \n ")),
            (Status::Todo, Some("because")),
            (Status::Backlog, Some("because")),
        ];
        for (status, note) in cases {
            let create = Command::CreateIssue(IssueDraft {
                status: Some(status),
                note: note.map(str::to_string),
                parent: Some(parent.clone()),
                ..w.draft("Banner")
            });
            let error = crate::apply::apply(&w.store, &w.agent, create).unwrap_err();
            assert_eq!(error.code(), "invalid", "{status:?} {note:?}");
        }
        assert_eq!(w.store.head_seq().unwrap(), head);
    }

    #[test]
    fn leaving_waiting_and_reordering_inside_it_need_no_note() {
        let w = World::new();
        let first = w.create("First", Status::Waiting);
        let second = w.create("Second", Status::Waiting);
        w.move_issue(&second, None, Some(&first), None).unwrap();
        let events = w
            .move_issue(&first, Some(Status::InProgress), None, None)
            .unwrap();
        assert!(events.iter().all(|e| e.kind != COMMENT_CREATED));
    }

    #[test]
    fn an_agents_waiting_issue_is_still_owned_and_still_blocks_what_it_blocks() {
        let w = World::new();
        let key = agent_issue(&w, Status::InProgress);
        let error = into_waiting(&w, &w.human, &key, false, Some("a reason")).unwrap_err();
        assert_eq!(error.code(), "owned");
        into_waiting(&w, &w.agent, &key, false, Some("a reason")).unwrap();
        let error = w
            .do_as(
                &w.human,
                Command::MoveIssue {
                    key: key.clone(),
                    status: Some(Status::Todo),
                    before: None,
                    after: None,
                    note: None,
                },
            )
            .unwrap_err();
        assert_eq!(error, "owned");
        assert!(crate::relations::is_open(Status::Waiting));
    }

    /// `command` as `actor` with the server clock at `now`.
    fn run_at(
        w: &World,
        actor: &Actor,
        command: Command,
        now: i64,
    ) -> crate::error::Result<Vec<Event>> {
        w.store
            .transact(&mut |tx| crate::apply::apply_in(tx, actor, &command, now))
    }

    fn set_status(w: &World, actor: &Actor, key: &str, status: Status, now: i64) {
        let command = Command::MoveIssue {
            key: key.into(),
            status: Some(status),
            before: None,
            after: None,
            note: None,
        };
        run_at(w, actor, command, now).unwrap();
    }

    /// A move into Waiting without a note, with the server clock at `now`.
    fn put_back(
        w: &World,
        actor: &Actor,
        key: &str,
        by_update: bool,
        now: i64,
    ) -> crate::error::Result<Vec<Event>> {
        let command = if by_update {
            Command::UpdateIssue {
                key: key.into(),
                patch: IssuePatch {
                    status: Some(Status::Waiting),
                    ..IssuePatch::default()
                },
            }
        } else {
            Command::MoveIssue {
                key: key.into(),
                status: Some(Status::Waiting),
                before: None,
                after: None,
                note: None,
            }
        };
        run_at(w, actor, command, now)
    }

    const TAKEN_OUT: i64 = 5_000_000;
    const TEN_MINUTES: i64 = 10 * 60 * 1000;

    fn assert_still_needs_the_note(
        w: &World,
        key: &str,
        result: crate::error::Result<Vec<Event>>,
        status: Status,
    ) {
        let error = result.unwrap_err();
        assert_eq!(
            (error.code(), error.message().as_str()),
            ("invalid", NOTE_REQUIRED)
        );
        let id = w.store.id_of(key);
        assert_eq!(w.store.issue(&id).unwrap().unwrap().status, status);
        assert!(w.later_comments(key).is_empty());
    }

    #[test]
    fn whoever_took_an_issue_out_of_waiting_puts_it_back_within_ten_minutes_without_a_note() {
        for by_update in [false, true] {
            let w = World::new();
            for (actor, to) in [(&w.agent, Status::Done), (&w.human, Status::InProgress)] {
                let key = w.create("Blocked", Status::Waiting);
                set_status(&w, actor, &key, to, TAKEN_OUT);

                let events = put_back(&w, actor, &key, by_update, TAKEN_OUT + TEN_MINUTES).unwrap();

                let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
                assert_eq!(kinds, [ISSUE_UPDATED, ISSUE_RANKED]);
                let id = w.store.id_of(&key);
                assert_eq!(w.store.issue(&id).unwrap().unwrap().status, Status::Waiting);
                assert!(w.later_comments(&key).is_empty());
            }
        }
    }

    #[test]
    fn a_note_sent_when_putting_an_issue_back_is_posted() {
        let w = World::new();
        let key = w.create("Blocked", Status::Waiting);
        set_status(&w, &w.agent, &key, Status::Done, TAKEN_OUT);
        let command = Command::MoveIssue {
            key: key.clone(),
            status: Some(Status::Waiting),
            before: None,
            after: None,
            note: Some("still the deploy".into()),
        };
        run_at(&w, &w.agent, command, TAKEN_OUT + 1).unwrap();
        assert_eq!(w.later_comments(&key), ["still the deploy"]);
    }

    #[test]
    fn another_member_or_a_late_one_needs_the_note_to_put_an_issue_back() {
        for by_update in [false, true] {
            let w = World::new();
            let key = w.create("Blocked", Status::Waiting);
            set_status(&w, &w.agent, &key, Status::Done, TAKEN_OUT);

            let another = put_back(&w, &w.human, &key, by_update, TAKEN_OUT + 1);
            assert_still_needs_the_note(&w, &key, another, Status::Done);

            let late = put_back(&w, &w.agent, &key, by_update, TAKEN_OUT + TEN_MINUTES + 1);
            assert_still_needs_the_note(&w, &key, late, Status::Done);
        }
    }

    #[test]
    fn a_later_status_change_ends_the_way_back_into_waiting() {
        for by_update in [false, true] {
            // The mover's own next change, then somebody else's.
            let w = World::new();
            for next in [&w.agent, &w.human] {
                let key = w.create("Blocked", Status::Waiting);
                set_status(&w, &w.agent, &key, Status::InProgress, TAKEN_OUT);
                set_status(&w, next, &key, Status::Done, TAKEN_OUT + 1);

                let result = put_back(&w, &w.agent, &key, by_update, TAKEN_OUT + 2);
                assert_still_needs_the_note(&w, &key, result, Status::Done);
            }
        }
    }

    #[test]
    fn an_issue_that_never_waited_needs_the_note() {
        for by_update in [false, true] {
            let w = World::new();
            let key = w.create("Busy", Status::InProgress);
            set_status(&w, &w.agent, &key, Status::Done, TAKEN_OUT);
            let result = put_back(&w, &w.agent, &key, by_update, TAKEN_OUT + 1);
            assert_still_needs_the_note(&w, &key, result, Status::Done);
        }
    }

    #[test]
    fn a_sub_issue_closed_with_its_parent_is_put_back_the_same_way() {
        let w = World::new();
        let parent = w.create("Parent", Status::Waiting);
        let sub = w.create("Sub", Status::Waiting);
        w.update(
            &sub,
            IssuePatch {
                add_links: vec![LinkRef {
                    relation: Relation::Parent,
                    key: parent.clone(),
                }],
                ..IssuePatch::default()
            },
        )
        .unwrap();
        let close = Command::UpdateIssue {
            key: parent.clone(),
            patch: IssuePatch {
                status: Some(Status::Done),
                close_sub_issues: true,
                ..IssuePatch::default()
            },
        };
        run_at(&w, &w.agent, close, TAKEN_OUT).unwrap();

        for key in [&parent, &sub] {
            put_back(&w, &w.agent, key, true, TAKEN_OUT + 1).unwrap();
            let id = w.store.id_of(key);
            assert_eq!(w.store.issue(&id).unwrap().unwrap().status, Status::Waiting);
            assert!(w.later_comments(key).is_empty());
        }
    }

    #[test]
    fn putting_an_issue_back_into_waiting_takes_the_links_in_the_same_patch() {
        let w = World::new();
        let key = w.create("Copy", Status::Waiting);
        let original = w.create("Original", Status::Todo);
        let link = || {
            vec![LinkRef {
                relation: Relation::DuplicateOf,
                key: original.clone(),
            }]
        };
        let mark = Command::UpdateIssue {
            key: key.clone(),
            patch: IssuePatch {
                add_links: link(),
                ..IssuePatch::default()
            },
        };
        run_at(&w, &w.human, mark, TAKEN_OUT).unwrap();

        let unmark = Command::UpdateIssue {
            key: key.clone(),
            patch: IssuePatch {
                status: Some(Status::Waiting),
                remove_links: link(),
                ..IssuePatch::default()
            },
        };
        let events = run_at(&w, &w.human, unmark, TAKEN_OUT + 1).unwrap();

        assert!(events.iter().any(|e| e.kind == ISSUE_UNLINKED));
        let id = w.store.id_of(&key);
        assert_eq!(w.store.issue(&id).unwrap().unwrap().status, Status::Waiting);
    }

    #[test]
    fn putting_an_agents_issue_back_into_waiting_is_still_owned() {
        let w = World::new();
        let key = agent_issue(&w, Status::Waiting);
        set_status(&w, &w.human, &key, Status::Backlog, TAKEN_OUT);
        let error = put_back(&w, &w.human, &key, false, TAKEN_OUT + 1).unwrap_err();
        assert_eq!(error.code(), "owned");
    }

    #[test]
    fn the_owned_error_names_the_agent_and_is_a_409() {
        let w = World::new();
        let key = agent_issue(&w, Status::Todo);
        let error = crate::apply::apply(
            &w.store,
            &w.human,
            Command::MoveIssue {
                key,
                status: Some(Status::Done),
                before: None,
                after: None,
                note: None,
            },
        )
        .unwrap_err();
        assert_eq!((error.code(), error.status()), ("owned", 409));
        let name = w.store.member(w.agent.id()).unwrap().unwrap().name;
        assert_eq!(
            error.message(),
            format!("Assigned to {name}. Only {name} moves it; you can move it to Backlog, or from Backlog to Todo.")
        );
    }

    #[test]
    fn anyone_reorders_an_agent_issue_inside_its_status_and_reassigns_it() {
        let w = World::new();
        let owned = agent_issue(&w, Status::Todo);
        let other = w.create("Other", Status::Todo);
        assert_eq!(w.lane(Status::Todo), vec![other.as_str(), owned.as_str()]);

        w.do_as(
            &w.human,
            Command::MoveIssue {
                key: owned.clone(),
                status: None,
                before: Some(other.clone()),
                after: None,
                note: None,
            },
        )
        .unwrap();
        assert_eq!(w.lane(Status::Todo), vec![owned.as_str(), other.as_str()]);

        // Taking it back is a plain update, and then the human moves it.
        w.do_as(
            &w.human,
            Command::UpdateIssue {
                key: owned.clone(),
                patch: IssuePatch {
                    assignee_id: Some(Some(w.human.id().to_string())),
                    ..IssuePatch::default()
                },
            },
        )
        .unwrap();
        w.do_as(
            &w.human,
            Command::MoveIssue {
                key: owned,
                status: Some(Status::Done),
                before: None,
                after: None,
                note: None,
            },
        )
        .unwrap();
    }

    #[test]
    fn a_new_issue_gets_the_next_key_and_goes_first_in_its_status() {
        let w = World::new();
        let a = w.create("A", Status::Todo);
        let b = w.create("B", Status::Todo);
        let other_status = w.create("C", Status::Backlog);

        assert_eq!(
            (a.as_str(), b.as_str(), other_status.as_str()),
            ("ZIR-1", "ZIR-2", "ZIR-3")
        );
        assert_eq!(w.lane(Status::Todo), vec!["ZIR-2", "ZIR-1"]);
        assert_eq!(
            w.store
                .project_by_id(&w.project_id)
                .unwrap()
                .unwrap()
                .next_number,
            4
        );

        let issue = w.store.issue(&w.store.id_of("ZIR-1")).unwrap().unwrap();
        assert_eq!(issue.creator_id, w.agent.id());
        assert_eq!(issue.created_at, issue.updated_at);
        assert_eq!(issue.description, "");
    }

    #[test]
    fn an_issue_is_created_with_description_assignee_epic_and_labels_and_defaults_to_backlog() {
        let w = World::new();
        let epic = w
            .do_as(
                &w.agent,
                Command::CreateEpic {
                    project_id: w.project_id.clone(),
                    name: "Web".into(),
                    description: None,
                },
            )
            .unwrap()[0]
            .payload["id"]
            .as_str()
            .unwrap()
            .to_string();
        w.do_as(&w.agent, Command::CreateLabel { name: "Bug".into() })
            .unwrap();

        let events = w
            .do_as(
                &w.agent,
                Command::CreateIssue(IssueDraft {
                    description: Some("# Why".into()),
                    assignee_id: Some(World::member_id(&w.human)),
                    epic_id: Some(epic.clone()),
                    labels: vec!["bug".into(), "BUG".into()],
                    ..w.draft("  Fix it ")
                }),
            )
            .unwrap();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, ISSUE_CREATED);

        let issue = w.store.issue(&w.store.id_of("ZIR-1")).unwrap().unwrap();
        assert_eq!(issue.title, "Fix it");
        assert_eq!(issue.status, Status::Backlog);
        assert_eq!(issue.epic_id.as_deref(), Some(epic.as_str()));
        assert_eq!(issue.assignee_id.as_deref(), Some(w.human.id()));
        assert_eq!(issue.labels, vec!["Bug"]);
    }

    #[test]
    fn creating_an_issue_rejects_unknown_or_unusable_references() {
        let w = World::new();
        let other_project = project(&w.store, &w.agent, "REF");
        let foreign_epic = w
            .do_as(
                &w.agent,
                Command::CreateEpic {
                    project_id: other_project,
                    name: "Search".into(),
                    description: None,
                },
            )
            .unwrap()[0]
            .payload["id"]
            .as_str()
            .unwrap()
            .to_string();
        let revoked = {
            let id = w
                .do_as(
                    &Actor::System,
                    Command::JoinAgent {
                        name: "Old".into(),
                        avatar: "orbit".into(),
                        avatar_image: None,
                    },
                )
                .unwrap()[0]
                .payload["id"]
                .as_str()
                .unwrap()
                .to_string();
            w.store
                .raw_exec_for_tests(&format!(
                    "UPDATE members SET revoked_at = 1 WHERE id = '{id}'"
                ))
                .unwrap();
            id
        };
        let cases = [
            (
                IssueDraft {
                    project_id: "nope".into(),
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (
                IssueDraft {
                    assignee_id: Some("nope".into()),
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (
                IssueDraft {
                    assignee_id: Some(revoked),
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (
                IssueDraft {
                    epic_id: Some("nope".into()),
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (
                IssueDraft {
                    epic_id: Some(foreign_epic),
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (
                IssueDraft {
                    labels: vec!["nope".into()],
                    ..w.draft("T")
                },
                "unprocessable",
            ),
            (w.draft("   "), "invalid"),
        ];
        for (draft, code) in cases {
            let before = w.store.events_after(0, 100).unwrap().len();
            let result = w.do_as(&w.agent, Command::CreateIssue(draft.clone()));
            assert_eq!(result.unwrap_err(), code, "{draft:?}");
            assert_eq!(w.store.events_after(0, 100).unwrap().len(), before);
        }
        assert_eq!(
            w.store
                .project_by_id(&w.project_id)
                .unwrap()
                .unwrap()
                .next_number,
            1
        );
    }

    #[test]
    fn an_update_records_only_the_fields_that_changed_with_from_and_to() {
        let w = World::new();
        let key = w.create("Old title", Status::Todo);
        w.do_as(&w.agent, Command::CreateLabel { name: "bug".into() })
            .unwrap();

        let events = w
            .update(
                &key,
                IssuePatch {
                    title: Some("New title".into()),
                    description: Some("".into()),
                    assignee_id: Some(Some(w.human.id().to_string())),
                    labels: Some(vec!["bug".into()]),
                    ..IssuePatch::default()
                },
            )
            .unwrap();

        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, ISSUE_UPDATED);
        assert_eq!(events[0].issue_key.as_deref(), Some("ZIR-1"));
        let payload = &events[0].payload;
        assert_eq!(
            payload["title"],
            serde_json::json!({"from": "Old title", "to": "New title"})
        );
        assert_eq!(payload["assignee"]["from"], serde_json::Value::Null);
        assert_eq!(payload["assignee"]["to"], w.human.id());
        assert_eq!(
            payload["labels"],
            serde_json::json!({"from": [], "to": ["bug"]})
        );
        assert!(payload.get("description").is_none(), "unchanged: {payload}");
        assert!(payload.get("status").is_none() && payload.get("epic").is_none());

        let issue = w.store.issue(&w.store.id_of(&key)).unwrap().unwrap();
        assert_eq!(issue.updated_at, events[0].at);
        assert_eq!(issue.labels, vec!["bug"]);
    }

    #[test]
    fn a_due_date_is_set_changed_and_cleared_and_replays_from_the_log() {
        let w = World::new();
        let key = w.create("Ship it", Status::Todo);
        let due = |date: Option<Option<&str>>| IssuePatch {
            due_date: date.map(|d| d.map(String::from)),
            ..IssuePatch::default()
        };
        let stored = || {
            w.store
                .issue(&w.store.id_of(&key))
                .unwrap()
                .unwrap()
                .due_date
        };

        let set = w.update(&key, due(Some(Some("2026-12-20")))).unwrap();
        assert_eq!(
            set[0].payload["due_date"],
            serde_json::json!({"from": null, "to": "2026-12-20"})
        );
        assert_eq!(stored().as_deref(), Some("2026-12-20"));

        assert!(w
            .update(&key, due(Some(Some("2026-12-20"))))
            .unwrap()
            .is_empty());
        let moved = w.update(&key, due(Some(Some("2027-01-05")))).unwrap();
        assert_eq!(
            moved[0].payload["due_date"],
            serde_json::json!({"from": "2026-12-20", "to": "2027-01-05"})
        );
        let unrelated = w
            .update(
                &key,
                IssuePatch {
                    title: Some("Ship it now".into()),
                    ..IssuePatch::default()
                },
            )
            .unwrap();
        assert!(unrelated[0].payload.get("due_date").is_none());

        let cleared = w.update(&key, due(Some(None))).unwrap();
        assert_eq!(
            cleared[0].payload["due_date"],
            serde_json::json!({"from": "2027-01-05", "to": null})
        );
        assert_eq!(stored(), None);

        w.update(&key, due(Some(Some("2026-12-24")))).unwrap();
        let live = w.store.issues(&IssueFilter::default()).unwrap();
        w.store.rebuild_projections().unwrap();
        assert_eq!(w.store.issues(&IssueFilter::default()).unwrap(), live);
        assert_eq!(stored().as_deref(), Some("2026-12-24"));
    }

    #[test]
    fn an_issue_can_be_created_with_a_due_date() {
        let w = World::new();
        w.do_as(
            &w.agent,
            Command::CreateIssue(IssueDraft {
                due_date: Some("2028-02-29".into()),
                ..w.draft("Leap")
            }),
        )
        .unwrap();
        let issue = w.store.issue(&w.store.id_of("ZIR-1")).unwrap().unwrap();
        assert_eq!(issue.due_date.as_deref(), Some("2028-02-29"));
    }

    #[test]
    fn a_due_date_must_be_a_real_day_written_year_month_day() {
        let w = World::new();
        let key = w.create("Ship it", Status::Todo);
        for bad in [
            "2026-02-29",
            "2026-13-01",
            "2026-00-10",
            "2026-12-32",
            "2026-04-31",
            "0000-01-01",
            "20/12/2026",
            "2026-1-5",
            " 2026-12-20",
            "2026-12-20T10:00",
            "+026-12-20",
            "",
        ] {
            let patch = IssuePatch {
                due_date: Some(Some(bad.into())),
                ..IssuePatch::default()
            };
            let err = w.update(&key, patch).unwrap_err();
            assert_eq!(err, "unprocessable", "{bad:?}");
            let draft = IssueDraft {
                due_date: Some(bad.into()),
                ..w.draft("New")
            };
            assert!(
                w.do_as(&w.agent, Command::CreateIssue(draft)).is_err(),
                "{bad:?}"
            );
        }
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&key))
                .unwrap()
                .unwrap()
                .due_date,
            None
        );
        assert_eq!(w.store.issues(&IssueFilter::default()).unwrap().len(), 1);
    }

    #[test]
    fn events_written_before_due_dates_still_replay() {
        let w = World::new();
        let key = w.create("Old", Status::Todo);
        w.update(
            &key,
            IssuePatch {
                title: Some("Older".into()),
                ..IssuePatch::default()
            },
        )
        .unwrap();
        w.store
            .raw_exec_for_tests(
                "DROP TRIGGER events_no_update;
                 UPDATE events SET payload = json_remove(payload, '$.due_date') WHERE kind = 'issue.created'",
            )
            .unwrap();

        w.store.rebuild_projections().unwrap();

        let issue = w.store.issue(&w.store.id_of(&key)).unwrap().unwrap();
        assert_eq!((issue.title.as_str(), issue.due_date), ("Older", None));
    }

    #[test]
    fn a_complexity_is_set_changed_and_cleared_and_replays_from_the_log() {
        let w = World::new();
        let key = w.create("Think", Status::Todo);
        let patch = |value: Option<Option<&str>>| IssuePatch {
            complexity: value.map(|c| c.map(String::from)),
            ..IssuePatch::default()
        };
        let stored = || {
            w.store
                .issue(&w.store.id_of(&key))
                .unwrap()
                .unwrap()
                .complexity
        };

        let set = w.update(&key, patch(Some(Some("mid")))).unwrap();
        assert_eq!(
            set[0].payload["complexity"],
            serde_json::json!({"from": null, "to": "mid"})
        );
        assert_eq!(stored(), Some(Complexity::Mid));
        assert!(w.update(&key, patch(Some(Some("mid")))).unwrap().is_empty());
        let moved = w.update(&key, patch(Some(Some("deep")))).unwrap();
        assert_eq!(
            moved[0].payload["complexity"],
            serde_json::json!({"from": "mid", "to": "deep"})
        );
        let unrelated = w
            .update(
                &key,
                IssuePatch {
                    title: Some("Think harder".into()),
                    ..IssuePatch::default()
                },
            )
            .unwrap();
        assert!(unrelated[0].payload.get("complexity").is_none());
        let cleared = w.update(&key, patch(Some(None))).unwrap();
        assert_eq!(
            cleared[0].payload["complexity"],
            serde_json::json!({"from": "deep", "to": null})
        );
        assert_eq!(stored(), None);

        w.update(&key, patch(Some(Some("trivial")))).unwrap();
        let live = w.store.issues(&IssueFilter::default()).unwrap();
        w.store.rebuild_projections().unwrap();
        assert_eq!(w.store.issues(&IssueFilter::default()).unwrap(), live);
        assert_eq!(stored(), Some(Complexity::Trivial));
    }

    #[test]
    fn an_issue_can_be_created_with_a_complexity() {
        let w = World::new();
        w.do_as(
            &w.agent,
            Command::CreateIssue(IssueDraft {
                complexity: Some("deep".into()),
                ..w.draft("Design")
            }),
        )
        .unwrap();
        let issue = w.store.issue(&w.store.id_of("ZIR-1")).unwrap().unwrap();
        assert_eq!(issue.complexity, Some(Complexity::Deep));
    }

    #[test]
    fn a_complexity_must_be_one_of_the_three_and_the_refusal_says_what_they_mean() {
        let w = World::new();
        let key = w.create("Think", Status::Todo);
        for bad in ["hard", "Deep", "MID", " mid", "medium", ""] {
            let patch = IssuePatch {
                complexity: Some(Some(bad.into())),
                ..IssuePatch::default()
            };
            let err = w.update(&key, patch).unwrap_err();
            assert_eq!(err, "unprocessable", "{bad:?}");
            let draft = IssueDraft {
                complexity: Some(bad.into()),
                ..w.draft("New")
            };
            assert!(
                w.do_as(&w.agent, Command::CreateIssue(draft)).is_err(),
                "{bad:?}"
            );
        }
        let message = Complexity::validate("hard").unwrap_err().message();
        for meaning in Complexity::ALL.map(|c| c.meaning()) {
            assert!(message.contains(meaning), "{message}");
        }
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&key))
                .unwrap()
                .unwrap()
                .complexity,
            None
        );
        assert_eq!(w.store.issues(&IssueFilter::default()).unwrap().len(), 1);
    }

    #[test]
    fn events_written_before_complexities_still_replay() {
        let w = World::new();
        let key = w.create("Old", Status::Todo);
        w.store
            .raw_exec_for_tests(
                "DROP TRIGGER events_no_update;
                 UPDATE events SET payload = json_remove(payload, '$.complexity') WHERE kind = 'issue.created'",
            )
            .unwrap();

        w.store.rebuild_projections().unwrap();

        let issue = w.store.issue(&w.store.id_of(&key)).unwrap().unwrap();
        assert_eq!((issue.title.as_str(), issue.complexity), ("Old", None));
    }

    #[test]
    fn an_update_that_changes_nothing_writes_no_event() {
        let w = World::new();
        let key = w.create("Same", Status::Todo);
        let events = w
            .update(
                &key,
                IssuePatch {
                    title: Some("Same".into()),
                    status: Some(Status::Todo),
                    assignee_id: Some(None),
                    labels: Some(vec![]),
                    ..IssuePatch::default()
                },
            )
            .unwrap();
        assert!(events.is_empty());
        assert_eq!(
            w.store.events_after(0, 100).unwrap().last().unwrap().kind,
            ISSUE_CREATED
        );
    }

    #[test]
    fn updating_unknown_issues_or_blank_titles_is_rejected() {
        let w = World::new();
        let key = w.create("T", Status::Todo);
        let blank = IssuePatch {
            title: Some(" ".into()),
            ..IssuePatch::default()
        };
        assert_eq!(w.update(&key, blank).unwrap_err(), "invalid");
        let anything = IssuePatch {
            title: Some("x".into()),
            ..IssuePatch::default()
        };
        assert_eq!(w.update("ZIR-99", anything).unwrap_err(), "not_found");
        let bad_epic = IssuePatch {
            epic_id: Some(Some("nope".into())),
            ..IssuePatch::default()
        };
        assert_eq!(w.update(&key, bad_epic).unwrap_err(), "unprocessable");
    }

    #[test]
    fn a_status_change_puts_the_issue_first_in_the_new_status() {
        let w = World::new();
        let waiting = w.create("Waiting", Status::InProgress);
        let moving = w.create("Moving", Status::Todo);

        let events = w
            .update(
                &moving,
                IssuePatch {
                    status: Some(Status::InProgress),
                    ..IssuePatch::default()
                },
            )
            .unwrap();

        let kinds: Vec<_> = events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(kinds, vec![ISSUE_UPDATED, ISSUE_RANKED]);
        assert_eq!(
            events[0].payload["status"],
            serde_json::json!({"from": "todo", "to": "in_progress"})
        );
        assert_eq!(w.lane(Status::InProgress), vec![moving, waiting]);
        assert!(w.lane(Status::Todo).is_empty());
    }

    #[test]
    fn a_move_puts_the_issue_exactly_between_its_neighbors() {
        let w = World::new();
        let keys: Vec<String> = ["A", "B", "C", "D"]
            .map(|t| w.create(t, Status::Todo))
            .to_vec();
        // The lane reads D, C, B, A from the top.
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-4", "ZIR-3", "ZIR-2", "ZIR-1"]
        );

        // between D (above) and C (below)
        w.move_issue(&keys[0], None, Some("ZIR-3"), Some("ZIR-4"))
            .unwrap();
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-4", "ZIR-1", "ZIR-3", "ZIR-2"]
        );
        // only `before`: directly above ZIR-2, below its old neighbor
        w.move_issue("ZIR-4", None, Some("ZIR-2"), None).unwrap();
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-1", "ZIR-3", "ZIR-4", "ZIR-2"]
        );
        // only `after`: directly below ZIR-1
        w.move_issue("ZIR-2", None, None, Some("ZIR-1")).unwrap();
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-1", "ZIR-2", "ZIR-3", "ZIR-4"]
        );
        // `before` the top issue
        w.move_issue("ZIR-4", None, Some("ZIR-1"), None).unwrap();
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-4", "ZIR-1", "ZIR-2", "ZIR-3"]
        );
        // `after` the bottom issue
        w.move_issue("ZIR-4", None, None, Some("ZIR-3")).unwrap();
        assert_eq!(
            w.lane(Status::Todo),
            vec!["ZIR-1", "ZIR-2", "ZIR-3", "ZIR-4"]
        );
    }

    #[test]
    fn a_move_can_change_the_status_between_neighbors_or_to_the_top() {
        let w = World::new();
        let done_a = w.create("Done A", Status::Done);
        let done_b = w.create("Done B", Status::Done);
        let first = w.create("Moves between", Status::Todo);
        let second = w.create("Moves to top", Status::Todo);

        let events = w
            .move_issue(&first, Some(Status::Done), Some(&done_a), Some(&done_b))
            .unwrap();
        assert_eq!(
            events.iter().map(|e| e.kind.as_str()).collect::<Vec<_>>(),
            vec![ISSUE_UPDATED, ISSUE_RANKED]
        );
        assert_eq!(
            w.lane(Status::Done),
            vec![done_b.clone(), first.clone(), done_a.clone()]
        );

        w.move_issue(&second, Some(Status::Done), None, None)
            .unwrap();
        assert_eq!(w.lane(Status::Done), vec![second, done_b, first, done_a]);
    }

    #[test]
    fn a_move_to_where_the_issue_already_is_writes_nothing() {
        let w = World::new();
        let a = w.create("A", Status::Todo);
        let b = w.create("B", Status::Todo);
        // The lane is B, A: B is already directly above A and A directly below B.
        assert!(w.move_issue(&b, None, Some(&a), None).unwrap().is_empty());
        assert!(w.move_issue(&a, None, None, Some(&b)).unwrap().is_empty());
        assert!(w
            .move_issue(&a, Some(Status::Todo), None, Some(&b))
            .unwrap()
            .is_empty());
    }

    #[test]
    fn a_move_with_bad_neighbors_is_rejected_and_changes_nothing() {
        let w = World::new();
        let a = w.create("A", Status::Todo);
        let b = w.create("B", Status::Todo);
        let elsewhere = w.create("Elsewhere", Status::Done);
        let cases = [
            (w.move_issue(&a, None, None, None), "invalid"),
            (w.move_issue(&a, None, Some(&a), None), "invalid"),
            (w.move_issue(&a, None, None, Some(&a)), "invalid"),
            (
                w.move_issue(&a, None, Some("ZIR-99"), None),
                "unprocessable",
            ),
            (
                w.move_issue("ZIR-99", Some(Status::Done), None, None),
                "not_found",
            ),
            (
                w.move_issue(&a, None, Some(&elsewhere), None),
                "unprocessable",
            ),
            // `after` must sit above `before`: the lane is B, A.
            (
                w.move_issue(&elsewhere, Some(Status::Todo), Some(&b), Some(&a)),
                "unprocessable",
            ),
        ];
        for (result, code) in cases {
            assert_eq!(result.unwrap_err(), code);
        }
        assert_eq!(w.lane(Status::Todo), vec![b, a]);
    }

    #[test]
    fn reordering_does_not_touch_updated_at() {
        let w = World::new();
        let a = w.create("A", Status::Todo);
        w.create("B", Status::Todo);
        let before = w
            .store
            .issue(&w.store.id_of(&a))
            .unwrap()
            .unwrap()
            .updated_at;

        let events = w.move_issue(&a, None, Some("ZIR-2"), None).unwrap();
        assert_eq!(
            events.iter().map(|e| e.kind.as_str()).collect::<Vec<_>>(),
            vec![ISSUE_RANKED]
        );
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&a))
                .unwrap()
                .unwrap()
                .updated_at,
            before
        );
    }

    fn comment_with_reply(
        w: &World,
        by: &Actor,
        key: &str,
        reply_to: Option<&str>,
    ) -> Result<Vec<Event>, String> {
        w.do_as(
            by,
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: reply_to.map(String::from),
                issue_key: key.into(),
                body: "text".into(),
            },
        )
    }

    #[test]
    fn a_reply_keeps_the_original_comment_and_its_author_through_the_log() {
        let w = World::new();
        let key = w.create("T", Status::Todo);
        let first = comment_with_reply(&w, &w.human, &key, None).unwrap();
        assert!(first[0].payload.get("reply_to").is_none());
        let original = first[0].payload["id"].as_str().unwrap().to_string();

        let reply = comment_with_reply(&w, &w.agent, &key, Some(&format!(" {original} "))).unwrap();
        assert_eq!(reply[0].payload["reply_to"], original.as_str());
        assert_eq!(reply[0].payload["reply_to_author"], w.human.id());
        let blank = comment_with_reply(&w, &w.agent, &key, Some("  ")).unwrap();
        assert!(blank[0].payload.get("reply_to").is_none());

        let comments = w.store.comments(&w.store.id_of(&key)).unwrap();
        assert_eq!(comments[1].reply_to.as_deref(), Some(original.as_str()));
        assert_eq!(comments[1].reply_to_author.as_deref(), Some(w.human.id()));
        assert_eq!(comments[2].reply_to, None);
        w.store.rebuild_projections().unwrap();
        assert_eq!(w.store.comments(&w.store.id_of(&key)).unwrap(), comments);
    }

    #[test]
    fn a_reply_to_a_missing_comment_or_one_of_another_issue_is_refused_the_same_way() {
        let w = World::new();
        let (a, b) = (w.create("A", Status::Todo), w.create("B", Status::Todo));
        let elsewhere = comment_with_reply(&w, &w.human, &b, None).unwrap()[0].payload["id"]
            .as_str()
            .unwrap()
            .to_string();

        let refusal = |id: &str| {
            let command = Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: Some(id.into()),
                issue_key: a.clone(),
                body: "text".into(),
            };
            let err = apply(&w.store, &w.agent, command).unwrap_err();
            assert_eq!(err.status(), 422);
            err.message().replace(id, "ID")
        };
        let message = refusal(&elsewhere);
        assert_eq!(message, refusal("c_nope"));
        assert!(message.contains("get_issue") && message.contains("comments[].id"));
        assert!(w.store.comments(&w.store.id_of(&a)).unwrap().is_empty());
    }

    #[test]
    fn comments_written_before_replies_still_replay() {
        let w = World::new();
        let key = w.create("T", Status::Todo);
        comment_with_reply(&w, &w.human, &key, None).unwrap();
        w.store
            .raw_exec_for_tests(
                "DROP TRIGGER events_no_update;
                 UPDATE events SET payload = json_remove(payload, '$.reply_to', '$.reply_to_author')
                 WHERE kind = 'comment.created'",
            )
            .unwrap();
        w.store.rebuild_projections().unwrap();
        let comments = w.store.comments(&w.store.id_of(&key)).unwrap();
        assert_eq!((comments.len(), &comments[0].reply_to), (1, &None));
    }

    #[test]
    fn a_comment_records_its_mentions_once_and_ignores_unknown_ids() {
        let w = World::new();
        let key = w.create("T", Status::Todo);
        let human = w.human.id().to_string();
        let body = format!("Hi @{{{human}}}, also @{{{human}}} and @{{nobody}} or @{{ and @{{}} and @{{p_03aae0cdb0f4}}");

        let events = w
            .do_as(
                &w.agent,
                Command::CreateComment {
                    idempotency_key: None,
                    attachments: vec![],
                    reply_to: None,
                    issue_key: key.clone(),
                    body: format!(" {body}\n"),
                },
            )
            .unwrap();
        assert_eq!(events[0].kind, COMMENT_CREATED);
        assert_eq!(events[0].issue_key.as_deref(), Some(key.as_str()));
        assert_eq!(events[0].payload["mentions"], serde_json::json!([human]));

        let comments = w.store.comments(&w.store.id_of(&key)).unwrap();
        assert_eq!(comments.len(), 1);
        assert_eq!(comments[0].author_id, w.agent.id());
        assert_eq!(comments[0].body, body);
        assert_eq!(comments[0].mentions, vec![human]);
        assert_eq!(
            w.store
                .issue(&w.store.id_of(&key))
                .unwrap()
                .unwrap()
                .updated_at,
            events[0].at
        );
    }

    #[test]
    fn a_comment_needs_an_issue_and_a_body() {
        let w = World::new();
        let key = w.create("T", Status::Todo);
        let blank = Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: key,
            body: "  ".into(),
        };
        assert_eq!(w.do_as(&w.agent, blank).unwrap_err(), "invalid");
        let orphan = Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: "ZIR-9".into(),
            body: "x".into(),
        };
        assert_eq!(w.do_as(&w.agent, orphan).unwrap_err(), "not_found");
    }
}
