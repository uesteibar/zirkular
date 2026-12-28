//! Saved views (ZIR-366). Humans and agents write them alike (law 7), and no
//! write of a view writes to an issue: it only says which ones it holds.

use std::collections::HashSet;

use super::restore::undoable;
use super::tracker::{find_epic_in, find_project, named_project};
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, Change, Delta, ViewUpdated};
use crate::model::{Command, Complexity, Event, NewEvent, Project, Status};
use crate::rank;
use crate::refusal;
use crate::store::Tx;
use crate::views::{DisplayPatch, Due, Field, Filter, View, MAX_NAME_CHARS, MAX_VALUES, ME, NONE};

/// What one of the views commands writes.
pub(super) fn decide(tx: &mut dyn Tx, who: &Who, command: &Command, now: i64) -> Result<Decision> {
    match command {
        Command::CreateView {
            project_id,
            name,
            filters,
            display,
        } => create(tx, who, now, project_id, name, filters, *display),
        Command::UpdateView {
            id,
            name,
            filters,
            display,
            before,
            after,
        } => {
            let change = Changes {
                name: name.as_deref(),
                filters: filters.as_deref(),
                display: *display,
                place: (before.as_deref(), after.as_deref()),
            };
            update(tx, who, now, id, change)
        }
        Command::DeleteView { id } => delete(tx, who, now, id),
        Command::RestoreView { id } => restore(tx, who, now, id),
        _ => Err(Error::Internal("not a view command".into())),
    }
}

fn one(event: NewEvent) -> Result<Decision> {
    Ok(Decision {
        events: vec![event],
        ..Decision::default()
    })
}

fn create(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    name: &str,
    filters: &[Filter],
    display: DisplayPatch,
) -> Result<Decision> {
    let project = named_project(tx, who, project_id)?;
    let last = tx.project_views(&project.id)?.pop().map(|view| view.rank);
    let view = View {
        id: format!("v_{}", crate::auth::random_hex(6)),
        name: view_name(name)?,
        filters: written(tx, &project, filters, &[])?,
        display: display.over(Default::default()),
        rank: rank::between(last.as_deref(), None)?,
        maker_id: who.id.clone(),
        created_at: now,
        project_id: project.id,
    };
    one(who.event(now, events::VIEW_CREATED, &view)?)
}

/// What an update asks for.
struct Changes<'a> {
    name: Option<&'a str>,
    filters: Option<&'a [Filter]>,
    display: Option<DisplayPatch>,
    /// The view to go before, or the one to go after.
    place: (Option<&'a str>, Option<&'a str>),
}

fn update(tx: &mut dyn Tx, who: &Who, now: i64, id: &str, change: Changes) -> Result<Decision> {
    let view = find(tx, id)?;
    let project = find_project(tx, &view.project_id)?;
    let name = match change.name {
        Some(name) => {
            let to = view_name(name)?;
            (to != view.name).then(|| Change {
                from: view.name.clone(),
                to,
            })
        }
        None => None,
    };
    let filters = match change.filters {
        Some(sent) => {
            let to = written(tx, &project, sent, &view.filters)?;
            delta(&view.filters, to)
        }
        None => None,
    };
    let display = change
        .display
        .and_then(|patch| delta(&view.display, patch.over(view.display)));
    let rank = moved(tx, &view, change.place)?;
    if name.is_none() && filters.is_none() && display.is_none() && rank.is_none() {
        return Ok(Decision::default());
    }
    let payload = ViewUpdated {
        id: view.id,
        name,
        filters,
        display,
        rank,
    };
    one(who.event(now, events::VIEW_UPDATED, &payload)?)
}

fn delta<T: Clone + PartialEq>(from: &T, to: T) -> Option<Delta<T>> {
    (*from != to).then(|| Delta {
        from: from.clone(),
        to,
    })
}

fn delete(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    let view = find(tx, id)?;
    one(who.event(now, events::VIEW_DELETED, &view)?)
}

/// The view as its delete left it; last when another has its place since.
fn restore(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    let what = format!("view {id}");
    if tx.view(id)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    let about = |e: &Event| e.payload["id"].as_str() == Some(id);
    let kinds = [events::VIEW_DELETED, events::VIEW_RESTORED];
    let deleted = undoable(tx, now, kinds, about, &what)?;
    let mut view: View = serde_json::from_value(deleted.payload)?;
    find_project(tx, &view.project_id)?;
    let others = tx.project_views(&view.project_id)?;
    if others.iter().any(|other| other.rank == view.rank) {
        view.rank = rank::between(others.last().map(|o| o.rank.as_str()), None)?;
    }
    one(who.event(now, events::VIEW_RESTORED, &view)?)
}

/// The rank that puts `view` where `before` or `after` says, when that is not
/// where it is.
fn moved(
    tx: &mut dyn Tx,
    view: &View,
    place: (Option<&str>, Option<&str>),
) -> Result<Option<Change>> {
    let (target, after) = match place {
        (None, None) => return Ok(None),
        (Some(before), None) => (before, false),
        (None, Some(after)) => (after, true),
        (Some(_), Some(_)) => {
            return Err(Error::Invalid(
                "send `before` or `after`, not both".to_string(),
            ))
        }
    };
    if target == view.id {
        return Err(Error::Invalid(
            "`before` and `after` take the id of another view".into(),
        ));
    }
    let all = tx.project_views(&view.project_id)?;
    let here = all.iter().position(|v| v.id == view.id);
    let others: Vec<&View> = all.iter().filter(|v| v.id != view.id).collect();
    let Some(found) = others.iter().position(|v| v.id == target) else {
        return Err(Error::Unprocessable(format!(
            "{} is not a view of this project; {}",
            refusal::shown(target),
            refusal::FIND_VIEWS
        )));
    };
    // Its place among the others, which is where it is now when it stays.
    let slot = found + usize::from(after);
    if here == Some(slot) {
        return Ok(None);
    }
    let rank_at = |i: usize| others.get(i).map(|v| v.rank.as_str());
    let lower = slot.checked_sub(1).and_then(rank_at);
    Ok(Some(Change {
        from: view.rank.clone(),
        to: rank::between(lower, rank_at(slot))?,
    }))
}

pub(super) fn find(tx: &mut dyn Tx, id: &str) -> Result<View> {
    tx.view(id)?.ok_or_else(|| no_view(id))
}

fn no_view(id: &str) -> Error {
    Error::NotFound(crate::views::no_view(id))
}

fn view_name(name: &str) -> Result<String> {
    let name = name.trim();
    if name.is_empty() {
        return Err(Error::Invalid("name is required".into()));
    }
    let chars = name.chars().count();
    if chars > MAX_NAME_CHARS {
        return Err(Error::Invalid(format!(
            "name is {chars} characters; a view's name takes at most {MAX_NAME_CHARS}"
        )));
    }
    Ok(name.to_string())
}

/// `sent` as it is stored: one filter a field, each with 1 to 100 values. A
/// value the view `had` stays as it is, whether it still points at anything or
/// not; a new one must exist.
fn written(
    tx: &mut dyn Tx,
    project: &Project,
    sent: &[Filter],
    had: &[Filter],
) -> Result<Vec<Filter>> {
    let mut fields = HashSet::new();
    (sent.iter())
        .map(|filter| {
            let field = filter.field.as_str();
            if !fields.insert(filter.field) {
                return Err(Error::Invalid(format!(
                    "filters: {field} comes twice; a view takes one filter a field, with all its \
                     values in `values`"
                )));
            }
            let count = filter.values.len();
            if count == 0 || count > MAX_VALUES {
                return Err(Error::Invalid(format!(
                    "filters: {field} has {count} values; a filter takes 1 to {MAX_VALUES}"
                )));
            }
            let kept = had.iter().find(|h| h.field == filter.field);
            let mut values: Vec<String> = Vec::with_capacity(count);
            for sent in &filter.values {
                let value = match kept.is_some_and(|k| k.values.contains(sent)) {
                    true => sent.clone(),
                    false => new_value(tx, project, filter.field, sent)?,
                };
                if values.contains(&value) {
                    return Err(Error::Invalid(format!(
                        "filters: {field} has {} twice",
                        refusal::shown(&value)
                    )));
                }
                values.push(value);
            }
            Ok(Filter {
                field: filter.field,
                op: filter.op,
                values,
            })
        })
        .collect()
}

/// A value a view did not have, as it is stored: it names something there is.
fn new_value(tx: &mut dyn Tx, project: &Project, field: Field, sent: &str) -> Result<String> {
    let value = sent.to_string();
    match field {
        Field::Status => listed(
            field,
            sent,
            Status::parse(sent),
            &Status::ALL.map(Status::as_str),
        ),
        Field::Due => listed(field, sent, Due::parse(sent), &Due::ALL.map(Due::as_str)),
        Field::Complexity if sent == NONE => Ok(value),
        Field::Complexity => {
            let mut valid = Complexity::ALL.map(Complexity::as_str).to_vec();
            valid.push(NONE);
            listed(field, sent, Complexity::parse(sent), &valid)
        }
        Field::Assignee if sent == ME || sent == NONE => Ok(value),
        Field::Assignee => {
            let member = (tx.memberships(&project.workspace_id)?.into_iter())
                .any(|m| m.member_id == value && m.ended_at.is_none());
            found(member, value, || refusal::no_member(sent))
        }
        Field::Epic if sent == NONE => Ok(value),
        Field::Epic => {
            let epic = find_epic_in(tx, sent, &project.id)?.is_some();
            found(epic, value, || crate::apply::no_epic(sent))
        }
        Field::Label if sent == NONE => Ok(value),
        Field::Label => tx
            .label(&project.workspace_id, sent.trim())?
            .map(|label| label.name)
            .ok_or_else(|| {
                Error::Unprocessable(format!(
                    "label {} not found; {}",
                    refusal::shown(sent),
                    refusal::FIND_LABELS
                ))
            }),
    }
}

/// `sent`, when it is one of a field's fixed words.
fn listed<T>(field: Field, sent: &str, known: Option<T>, valid: &[&str]) -> Result<String> {
    match known {
        Some(_) => Ok(sent.to_string()),
        None => Err(Error::Invalid(refusal::not_one_of(
            &format!("filters: {}", field.as_str()),
            sent,
            valid,
        ))),
    }
}

fn found(there: bool, value: String, missing: impl Fn() -> String) -> Result<String> {
    match there {
        true => Ok(value),
        false => Err(Error::Unprocessable(missing())),
    }
}
