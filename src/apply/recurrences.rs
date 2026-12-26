//! Recurrences (law 29): a rule on a project that the server turns into a new
//! issue, a copy, for each period, one open copy at a time.
//!
//! A recurrence keeps no list of periods. The projection keeps two moments:
//! `counts_from`, before which no period is ever created (it moves on with a
//! resume, a rule change, a restore or a new maker), and `last_at`, the
//! latest period a copy was made for. The next copy is for the first period
//! at or after both, once its time has come and no copy is open. The server
//! gives `CreateCopy` on a timer; the command decides again, in the
//! transaction that writes the copy, so two passes never make one period twice.

use super::personal::can_see;
use super::restore::undoable;
use super::tracker::{
    delta, find_issue, find_project, first_rank, project_ref, resolve_assignee, resolve_epic,
    resolve_labels, text_field, title_field,
};
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, IssueCreated, RecurrenceCreated, RecurrenceUpdated};
use crate::model::{
    Actor, Command, Complexity, Event, Issue, IssueId, IssueKey, Member, Membership, NewEvent,
    NotificationSettings, Project, Recurrence, RecurrenceDraft, RecurrenceId, RecurrencePatch,
    Status, Template, DEFAULT_TZ,
};
use crate::recur;
use crate::store::{IssueFilter, Store, Tx};

pub(super) fn create_recurrence(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    draft: &RecurrenceDraft,
) -> Result<Decision> {
    if who.kind.is_none() {
        return Err(Error::Forbidden("a recurrence is made by a member".into()));
    }
    let project = project_ref(tx, who, &draft.project_id)?
        .ok_or_else(|| Error::NotFound(format!("project {} not found", draft.project_id)))?;
    let settings = tx.notification_settings(&who.id)?;
    let tz = zone_given_or_default(draft.tz.as_deref(), who.is_agent(), &settings);
    let text = draft.text.trim();
    let plan = recur::plan(text, &tz, draft.starts_at, now)?;
    let source = match &draft.from_issue {
        Some(key) => Some(source_issue(tx, who, key, &project)?),
        None => None,
    };
    let inherited = match &source {
        Some(issue) => inherited_template(tx, issue, &project)?,
        None => Template::default(),
    };
    let title = match (&draft.title, &source) {
        (Some(title), _) => title_field(title)?,
        (None, Some(_)) => inherited.title,
        (None, None) => title_field("")?,
    };
    let description = match &draft.description {
        Some(description) => text_field(description, "description")?,
        None => inherited.description,
    };
    let labels = match &draft.labels {
        Some(labels) => resolve_labels(tx, labels, &project)?,
        None => inherited.labels,
    };
    let assignee_id = match &draft.assignee_id {
        Some(id) => Some(resolve_assignee(tx, id)?),
        None => inherited.assignee_id,
    };
    let epic_id = match &draft.epic_id {
        Some(id) => Some(resolve_epic(tx, id, &project.id)?),
        None => inherited.epic_id,
    };
    let complexity = match &draft.complexity {
        Some(value) => Some(Complexity::validate(value)?),
        None => inherited.complexity,
    };
    let recurrence = Recurrence {
        id: format!("rec_{}", crate::auth::random_hex(6)),
        project_id: project.id,
        text: text.to_string(),
        rule: plan.rule,
        rule_kind: plan.kind,
        sentence: plan.schedule.sentence(),
        tz,
        starts_at: plan.starts_at,
        template: Template {
            title,
            description,
            labels,
            assignee_id,
            epic_id,
            complexity,
        },
        paused: false,
        maker_id: who.id.clone(),
        created_at: now,
        updated_at: now,
        counts_from: now,
        last_at: None,
    };
    let payload = RecurrenceCreated {
        recurrence,
        from_issue: source.map(|issue| issue.key),
    };
    Ok(Decision {
        repeat: None,
        events: vec![who.event(now, events::RECURRENCE_CREATED, &payload)?],
        effects: vec![],
    })
}

/// The zone a member's rule reads in: the one given, else a human's quiet
/// hours zone, else the default.
pub fn zone_given_or_default(
    given: Option<&str>,
    agent: bool,
    settings: &NotificationSettings,
) -> String {
    match given {
        Some(tz) => tz.trim().to_string(),
        None if agent => DEFAULT_TZ.to_string(),
        None => settings.quiet.tz.clone(),
    }
}

/// The issue a recurrence is made from: in its project, a copy of nothing.
fn source_issue(tx: &mut dyn Tx, who: &Who, key: &str, project: &Project) -> Result<Issue> {
    let issue = find_issue(tx, who, &key.trim().to_uppercase())?;
    if issue.project_id != project.id {
        return Err(Error::Unprocessable(format!(
            "from_issue {} is in another project: give an issue of {}",
            issue.key, project.key
        )));
    }
    if let Some(id) = &issue.recurrence_id {
        return Err(Error::Unprocessable(format!(
            "from_issue {} already belongs to the recurrence {id}",
            issue.key
        )));
    }
    Ok(issue)
}

/// The template fields an issue gives, less what a new issue could not have.
fn inherited_template(tx: &mut dyn Tx, issue: &Issue, project: &Project) -> Result<Template> {
    Ok(Template {
        title: issue.title.clone(),
        description: issue.description.clone(),
        labels: issue.labels.clone(),
        assignee_id: usable_assignee(tx, issue.assignee_id.as_deref(), project)?,
        epic_id: usable_epic(tx, issue.epic_id.as_deref(), project)?,
        complexity: issue.complexity,
    })
}

/// The assignee, when they are still active and see the project.
fn usable_assignee(tx: &mut dyn Tx, id: Option<&str>, project: &Project) -> Result<Option<String>> {
    let Some(id) = id else { return Ok(None) };
    let there = tx.memberships(&project.workspace_id)?;
    Ok(tx
        .member(id)?
        .filter(|m| makes_in(m, project, &there))
        .map(|m| m.id))
}

/// The epic, when it is still in the project and not archived.
fn usable_epic(tx: &mut dyn Tx, id: Option<&str>, project: &Project) -> Result<Option<String>> {
    let Some(id) = id else { return Ok(None) };
    Ok(tx
        .epic(id)?
        .filter(|epic| epic.project_id == project.id && !epic.archived)
        .map(|epic| epic.id))
}

/// The labels that still exist, in their stored spelling.
fn usable_labels(tx: &mut dyn Tx, names: &[String], project: &Project) -> Result<Vec<String>> {
    let mut labels = vec![];
    for name in names {
        labels.extend(tx.label(&project.workspace_id, name)?.map(|l| l.name));
    }
    Ok(labels)
}

/// Whether a member is active and sees the project, given `there`, the
/// memberships of its workspace: a maker who copies, or an assignee who can
/// take a copy.
fn makes_in(member: &Member, project: &Project, there: &[Membership]) -> bool {
    member.revoked_at.is_none() && can_see(project, &member.id, member.kind, there)
}

fn find_recurrence(tx: &mut dyn Tx, id: &str) -> Result<Recurrence> {
    tx.recurrence(id)?
        .ok_or_else(|| Error::NotFound(format!("recurrence {id} not found")))
}

pub(super) fn update_recurrence(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
    patch: &RecurrencePatch,
) -> Result<Decision> {
    let recurrence = find_recurrence(tx, id)?;
    let project = find_project(tx, &recurrence.project_id)?;
    let mut update = RecurrenceUpdated {
        id: recurrence.id.clone(),
        ..RecurrenceUpdated::default()
    };
    rule_changes(&mut update, &recurrence, patch, now)?;
    let template = &recurrence.template;
    if let Some(title) = &patch.title {
        update.title = delta(&template.title, title_field(title)?);
    }
    if let Some(description) = &patch.description {
        update.description = delta(
            &template.description,
            text_field(description, "description")?,
        );
    }
    if let Some(labels) = &patch.labels {
        update.labels = delta(&template.labels, resolve_labels(tx, labels, &project)?);
    }
    if let Some(assignee) = &patch.assignee_id {
        let to = match assignee {
            Some(id) => Some(resolve_assignee(tx, id)?),
            None => None,
        };
        update.assignee_id = delta(&template.assignee_id, to);
    }
    if let Some(epic) = &patch.epic_id {
        let to = match epic {
            Some(id) => Some(resolve_epic(tx, id, &project.id)?),
            None => None,
        };
        update.epic_id = delta(&template.epic_id, to);
    }
    if let Some(complexity) = &patch.complexity {
        let to = complexity
            .as_deref()
            .map(Complexity::validate)
            .transpose()?;
        update.complexity = delta(&template.complexity, to);
    }
    if let Some(paused) = patch.paused {
        update.paused = delta(&recurrence.paused, paused);
    }
    // A member who edits or resumes a recurrence whose maker left takes it over.
    if who.kind.is_some() && !maker_makes(tx, &recurrence, &project)? {
        update.maker_id = delta(&recurrence.maker_id, who.id.clone());
    }
    if update
        == (RecurrenceUpdated {
            id: recurrence.id.clone(),
            ..RecurrenceUpdated::default()
        })
    {
        return Ok(Decision::default());
    }
    Ok(Decision {
        repeat: None,
        events: vec![who.event(now, events::RECURRENCE_UPDATED, &update)?],
        effects: vec![],
    })
}

/// The changes to the rule, its zone and its start, read again as a whole.
fn rule_changes(
    update: &mut RecurrenceUpdated,
    recurrence: &Recurrence,
    patch: &RecurrencePatch,
    now: i64,
) -> Result<()> {
    if patch.text.is_none() && patch.tz.is_none() && patch.starts_at.is_none() {
        return Ok(());
    }
    let text = patch
        .text
        .as_deref()
        .map_or(recurrence.text.as_str(), str::trim);
    let tz = patch
        .tz
        .as_deref()
        .map_or(recurrence.tz.as_str(), str::trim);
    // A text that names its start ("starting 5 jan") gives it; any other keeps
    // the start it had, unless the patch sets one.
    let names_start = recur::read(text, &recur::zone(tz)?, now)?
        .starts_at
        .is_some();
    let starts_at = match (patch.starts_at, names_start) {
        (Some(at), _) => Some(at),
        (None, true) => None,
        (None, false) => Some(recurrence.starts_at),
    };
    let plan = recur::plan(text, tz, starts_at, now)?;
    update.text = delta(&recurrence.text, text.to_string());
    update.rule = delta(&recurrence.rule, plan.rule);
    update.rule_kind = delta(&recurrence.rule_kind, plan.kind);
    update.sentence = delta(&recurrence.sentence, plan.schedule.sentence());
    update.tz = delta(&recurrence.tz, tz.to_string());
    update.starts_at = delta(&recurrence.starts_at, plan.starts_at);
    Ok(())
}

/// Whether the maker is still active and sees the project: copies are made in
/// their name, so without them the recurrence stops.
fn maker_makes(tx: &mut dyn Tx, recurrence: &Recurrence, project: &Project) -> Result<bool> {
    let there = tx.memberships(&project.workspace_id)?;
    Ok(tx
        .member(&recurrence.maker_id)?
        .is_some_and(|m| makes_in(&m, project, &there)))
}

pub(super) fn delete_recurrence(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
) -> Result<Decision> {
    let recurrence = find_recurrence(tx, id)?;
    Ok(Decision {
        repeat: None,
        events: vec![who.event(now, events::RECURRENCE_DELETED, &recurrence)?],
        effects: vec![],
    })
}

/// Bring back a recurrence deleted within the restore window (law 17), as it
/// was, less what the store no longer allows. It counts periods from now.
pub(super) fn restore_recurrence(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    id: &str,
) -> Result<Decision> {
    let what = format!("recurrence {id}");
    if tx.recurrence(id)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    let about = |e: &Event| e.payload["id"].as_str() == Some(id);
    let deleted = undoable(
        tx,
        now,
        [events::RECURRENCE_DELETED, events::RECURRENCE_RESTORED],
        about,
        &what,
    )?;
    let mut recurrence: Recurrence = serde_json::from_value(deleted.payload)?;
    let project = find_project(tx, &recurrence.project_id)?;
    let template = &recurrence.template;
    recurrence.template = Template {
        labels: usable_labels(tx, &template.labels, &project)?,
        assignee_id: usable_assignee(tx, template.assignee_id.as_deref(), &project)?,
        epic_id: usable_epic(tx, template.epic_id.as_deref(), &project)?,
        ..template.clone()
    };
    if who.kind.is_some() && !maker_makes(tx, &recurrence, &project)? {
        recurrence.maker_id = who.id.clone();
    }
    Ok(Decision {
        repeat: None,
        events: vec![who.event(now, events::RECURRENCE_RESTORED, &recurrence)?],
        effects: vec![],
    })
}

/// Make the copy of the recurrence's earliest period not created yet, when
/// its time has come, no copy is open and its maker can still make it.
/// Otherwise write nothing, so a second pass after the first is harmless.
pub(super) fn create_copy(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    if who.kind.is_some() {
        return Err(Error::Forbidden("only the server creates copies".into()));
    }
    let Some(recurrence) = tx.recurrence(id)? else {
        return Ok(Decision::default());
    };
    let project = find_project(tx, &recurrence.project_id)?;
    if recurrence.paused
        || !maker_makes(tx, &recurrence, &project)?
        || open_copy_in(tx, &recurrence.id)?.is_some()
    {
        return Ok(Decision::default());
    }
    let Some(at) = recur::due(&recurrence, now)? else {
        return Ok(Decision::default());
    };
    let schedule = recur::schedule_of(&recurrence)?;
    let template = &recurrence.template;
    let payload = IssueCreated {
        project_id: project.id.clone(),
        number: project.next_number,
        epic_id: usable_epic(tx, template.epic_id.as_deref(), &project)?,
        title: template.title.clone(),
        description: template.description.clone(),
        status: Status::Todo,
        assignee_id: usable_assignee(tx, template.assignee_id.as_deref(), &project)?,
        due_date: Some(schedule.day(at)),
        // A copy is due on its day: a recurrence has no time of its own.
        due_time: None,
        due_tz: None,
        due_at: None,
        complexity: template.complexity,
        labels: usable_labels(tx, &template.labels, &project)?,
        rank: first_rank(tx, &project.id, Status::Todo)?,
        recurrence_id: Some(recurrence.id.clone()),
        occurrence_at: Some(at),
    };
    let key = format!("{}-{}", project.key, project.next_number);
    // The copy is the maker's, as if they had made it at the period's time.
    let event = NewEvent {
        workspace_id: None,
        at: now,
        actor: recurrence.maker_id.clone(),
        kind: events::ISSUE_CREATED.to_string(),
        issue: Some(IssueId::new(&project.id, &key)),
        payload: serde_json::to_value(&payload)?,
    };
    Ok(Decision {
        repeat: None,
        events: vec![event],
        effects: vec![],
    })
}

fn open_copy_in(tx: &mut dyn Tx, id: &str) -> Result<Option<IssueKey>> {
    let copies = tx.issues_where(&IssueFilter {
        recurrence: Some(id.to_string()),
        ..IssueFilter::default()
    })?;
    Ok(first_open(copies))
}

/// The open copy of a recurrence, as a read shows it.
pub fn open_copy(store: &dyn Store, id: &str) -> Result<Option<IssueKey>> {
    let copies = store.issues(&IssueFilter {
        recurrence: Some(id.to_string()),
        ..IssueFilter::default()
    })?;
    Ok(first_open(copies))
}

fn first_open(copies: Vec<Issue>) -> Option<IssueKey> {
    copies
        .into_iter()
        .filter(|issue| crate::relations::is_open(issue.status))
        .min_by_key(|issue| issue.number)
        .map(|issue| issue.key)
}

/// Whether a recurrence is stopped: paused, or its maker left (the instance,
/// or the workspace, or no longer sees the project).
pub fn stopped(store: &dyn Store, recurrence: &Recurrence) -> Result<bool> {
    if recurrence.paused {
        return Ok(true);
    }
    let maker = store.member(&recurrence.maker_id)?;
    let Some(project) = store.project_by_id(&recurrence.project_id)? else {
        return Ok(true);
    };
    let there = store.memberships(&project.workspace_id)?;
    Ok(!maker.is_some_and(|m| makes_in(&m, &project, &there)))
}

/// The recurrences whose next copy is due at `now`, by reads alone. The
/// command decides again when it writes.
pub fn due(store: &dyn Store, now: i64) -> Result<Vec<RecurrenceId>> {
    let mut due = vec![];
    for recurrence in store.recurrences(None)? {
        if stopped(store, &recurrence)?
            || recur::due(&recurrence, now)?.is_none()
            || open_copy(store, &recurrence.id)?.is_some()
        {
            continue;
        }
        due.push(recurrence.id);
    }
    Ok(due)
}

/// One scheduler pass: the copy of every recurrence that is due, each in its
/// own transaction, so one that fails holds up no other. Returns the events
/// written and the failures.
pub fn create_due_copies(store: &dyn Store, now: i64) -> Result<(Vec<Event>, Vec<Error>)> {
    let mut written = vec![];
    let mut failed = vec![];
    for id in due(store, now)? {
        let command = Command::CreateCopy { recurrence_id: id };
        match store.transact(&mut |tx| super::apply_in(tx, &Actor::System, &command, now)) {
            Ok(events) => written.extend(events),
            Err(e) => failed.push(e),
        }
    }
    Ok((written, failed))
}

#[cfg(test)]
mod tests;
