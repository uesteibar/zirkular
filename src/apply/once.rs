//! Law 40 for what a write makes: an issue, a recurring issue, an epic, a view,
//! a request or a file, sent with a key its writer made up, is made once. A
//! comment keeps its own key in `tracker`, under the same rules.

use serde_json::{json, Value};
use sha2::{Digest, Sha256};

use super::tracker::{find_issue, idempotency_key, named_project, project_ref};
use super::{decide_command, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, IDEMPOTENCY_KEY_FIELD, SENT_SHA256_FIELD};
use crate::model::{Command, Event, IssueDraft, IssueId, RecurrenceDraft};
use crate::store::Tx;

/// The command under `key`. The first one writes and notes the key and a hash
/// of what was sent beside what it made; a repeat is answered with that event.
///
/// The key is looked at right after who may write there: what the first send
/// wrote can make the same words fail now (its pending files are taken, its
/// source issue repeats already).
pub(super) fn keyed(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    command: &Command,
) -> Result<Decision> {
    let Some(key) = idempotency_key(Some(key))? else {
        return decide_command(tx, who, command, now);
    };
    let (kind, place) = match command {
        Command::CreateIssue(draft) => (
            events::ISSUE_CREATED,
            project_ref(tx, who, &draft.project_id)?.map(|p| Place::Project(p.id)),
        ),
        Command::CreateRecurrence(draft) => (
            events::RECURRENCE_CREATED,
            project_ref(tx, who, &draft.project_id)?.map(|p| Place::Project(p.id)),
        ),
        Command::CreateEpic { project_id, .. } => (
            events::EPIC_CREATED,
            Some(Place::Project(named_project(tx, who, project_id)?.id)),
        ),
        Command::CreateView { project_id, .. } => (
            events::VIEW_CREATED,
            Some(Place::Project(named_project(tx, who, project_id)?.id)),
        ),
        Command::CreateRequest { issue_key, .. } => (
            events::REQUEST_CREATED,
            Some(Place::Issue(find_issue(tx, who, issue_key)?.id())),
        ),
        Command::AddAttachment { issue_key, .. } => (
            events::FILE_ADDED,
            Some(Place::Issue(find_issue(tx, who, issue_key)?.id())),
        ),
        _ => return Err(Error::Internal("this command takes no key".into())),
    };
    // A project that is not there is for the command itself to refuse.
    let first = match &place {
        Some(place) => first_in(tx, place, kind, &who.id, &key)?,
        None => None,
    };
    let sent = fingerprint(command)?;
    if let Some(first) = first {
        return repeated(tx, first, &sent);
    }
    let mut decision = decide_command(tx, who, command, now)?;
    let made = decision.events.iter_mut().find(|e| e.kind == kind);
    if let Some(Value::Object(payload)) = made.map(|e| &mut e.payload) {
        payload.insert(IDEMPOTENCY_KEY_FIELD.into(), key.into());
        payload.insert(SENT_SHA256_FIELD.into(), sent.into());
    }
    Ok(decision)
}

/// Where a key counts: a project, or an issue.
enum Place {
    Project(String),
    Issue(IssueId),
}

/// The `kind` event of what `actor` made in `place` under `key`.
fn first_in(
    tx: &mut dyn Tx,
    place: &Place,
    kind: &str,
    actor: &str,
    key: &str,
) -> Result<Option<Event>> {
    for event in tx.events_keyed(kind, actor, key)? {
        let here = match place {
            Place::Project(id) => event.payload["project_id"] == id.as_str(),
            Place::Issue(issue) => {
                // A file or a closed request moves with its issue.
                let id = event.payload["id"].as_str().unwrap_or_default();
                let now = match kind {
                    events::REQUEST_CREATED => tx.request(id)?.map(|r| r.issue_id),
                    _ => tx.issue_file(id)?.map(|f| f.issue_id),
                };
                event.issue.as_ref() == Some(issue) || now.as_ref() == Some(issue)
            }
        };
        if here {
            return Ok(Some(event));
        }
    }
    Ok(None)
}

/// What a second send with the key of `first` is answered with.
fn repeated(tx: &mut dyn Tx, first: Event, sent: &str) -> Result<Decision> {
    let id = first.payload["id"].as_str().unwrap_or_default().to_string();
    let (what, name, there) = match first.kind.as_str() {
        events::ISSUE_CREATED => {
            let there = match &first.issue {
                Some(issue) => tx.issue(issue)?.is_some(),
                None => false,
            };
            ("issue", first.issue_key.clone().unwrap_or_default(), there)
        }
        events::RECURRENCE_CREATED => {
            ("recurring issue", id.clone(), tx.recurrence(&id)?.is_some())
        }
        events::EPIC_CREATED => ("epic", id.clone(), tx.epic(&id)?.is_some()),
        events::VIEW_CREATED => ("view", id.clone(), tx.view(&id)?.is_some()),
        events::REQUEST_CREATED => ("request", id.clone(), tx.request(&id)?.is_some()),
        _ => ("file", id.clone(), tx.issue_file(&id)?.is_some()),
    };
    if first.payload[SENT_SHA256_FIELD] != sent {
        return Err(Error::Unprocessable(format!(
            "this idempotency key already made {what} {name} with other content, so nothing was \
             written. Send a new {what} with a new key."
        )));
    }
    if !there {
        return Err(Error::Unprocessable(format!(
            "this idempotency key already made {what} {name}, which has been deleted or moved \
             since, so nothing was written. To make a new one, send it with a new key."
        )));
    }
    Ok(Decision {
        repeat: Some(first),
        ..Decision::default()
    })
}

/// A hash of what the caller sent, without the place it was sent to: absent and
/// null are the same, labels and files count as sets. What the server resolves
/// it to (defaults, ranks, ids) may change between two sends.
fn fingerprint(command: &Command) -> Result<String> {
    let set = |list: &[String]| {
        let mut list = list.to_vec();
        list.sort();
        list.dedup();
        list
    };
    let mut sent = match command {
        Command::CreateIssue(draft) => {
            // Named one by one, so that a new field cannot be left out unseen.
            let IssueDraft {
                project_id: _,
                title,
                description,
                status,
                note,
                assignee_id,
                epic_id,
                due_date,
                due_time,
                due_tz,
                complexity,
                labels,
                parent,
                files,
            } = draft;
            json!({
                "title": title, "description": description, "status": status, "note": note,
                "assignee_id": assignee_id, "epic_id": epic_id, "due_date": due_date,
                "due_time": due_time, "due_tz": due_tz, "complexity": complexity,
                "labels": set(labels), "parent": parent, "files": set(files),
            })
        }
        Command::CreateRecurrence(draft) => {
            let RecurrenceDraft {
                project_id: _,
                text,
                tz,
                starts_at,
                title,
                description,
                labels,
                assignee_id,
                epic_id,
                complexity,
                from_issue,
            } = draft;
            json!({
                "text": text, "tz": tz, "starts_at": starts_at, "title": title,
                "description": description, "labels": labels.as_deref().map(set),
                "assignee_id": assignee_id, "epic_id": epic_id, "complexity": complexity,
                "from_issue": from_issue,
            })
        }
        Command::CreateEpic {
            project_id: _,
            name,
            description,
        } => json!({"name": name, "description": description}),
        Command::CreateView {
            project_id: _,
            name,
            filters,
            display,
        } => json!({"name": name, "filters": filters, "display": display}),
        Command::CreateRequest {
            issue_key: _,
            to,
            title,
            app,
            blocks,
        } => json!({"to": to, "title": title, "app": app, "blocks": blocks}),
        // Its size and type come from the bytes and the name.
        Command::AddAttachment {
            issue_key: _,
            comment_id,
            name,
            size: _,
            content_type: _,
            sha256,
        } => json!({"name": name, "comment": comment_id, "sha256": sha256}),
        _ => return Err(Error::Internal("this command takes no key".into())),
    };
    if let Value::Object(fields) = &mut sent {
        fields.retain(|_, value| !value.is_null());
    }
    Ok(crate::auth::hex(&Sha256::digest(sent.to_string())))
}
