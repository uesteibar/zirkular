//! Undo of a delete or an answer (law 17): an issue, an epic or a project back
//! as its delete left it, and an answer taken back. Each undoes one delete (or
//! answer), within `RESTORE_WINDOW_MS` by the server clock. The delete event
//! carries what the delete took, so the log alone holds what comes back.

use std::collections::BTreeSet;

use super::personal::{member_sees, withdrawal, ASKED_GONE, ASKER_GONE};
use super::relocate::usable_by;
use super::tracker::{find_epic_in, find_project, first_rank};
use super::transfer::{missing_labels, spelled};
use super::{links, relocate, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, Delta, EpicDeleted, IssueDeleted, IssueSlice, IssueUpdated, Kept, ProjectDeleted,
    ProjectRestored, RequestReopened,
};
use crate::model::{
    sorted_labels, Epic, Event, IssueId, IssueLink, NewEvent, Project, RequestState,
};
use crate::rank;
use crate::store::Tx;

/// How long a delete, an answer or a move out of Waiting can be undone.
pub const RESTORE_WINDOW_MS: i64 = 10 * 60 * 1000;

/// The delete a restore would undo: the last delete or restore (`kinds`) of
/// the thing in the window, when it is a delete.
pub(super) fn undoable(
    tx: &mut dyn Tx,
    now: i64,
    kinds: [&str; 2],
    about: impl Fn(&Event) -> bool,
    what: &str,
) -> Result<Event> {
    tx.events_of_kinds_since(&kinds, now - RESTORE_WINDOW_MS)?
        .into_iter()
        .rev()
        .find(|e| about(e))
        .filter(|e| e.kind == kinds[0])
        .ok_or_else(|| not_deleted_lately(what))
}

pub(super) fn not_deleted_lately(what: &str) -> Error {
    Error::NotFound(format!("{what} was not deleted in the last ten minutes"))
}

/// Whether what was deleted then can still be restored.
pub(super) fn restorable(deleted_at: i64, now: i64) -> bool {
    deleted_at >= now - RESTORE_WINDOW_MS
}

fn too_old(what: &str) -> Error {
    Error::NotFound(format!("{what} was deleted before it could be restored"))
}

pub(super) fn restore_issue(tx: &mut dyn Tx, who: &Who, now: i64, key: &str) -> Result<Decision> {
    let what = format!("issue {key}");
    let workspace = &who.place()?.id;
    if tx.issue_in(workspace, key)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    // The issue is gone, its project is not: together they say which it was.
    let prefix = key.rsplit_once('-').map_or("", |(prefix, _)| prefix);
    let id = tx
        .project_by_key(workspace, prefix)?
        .map(|project| IssueId::new(&project.id, key));
    let about = |e: &Event| id.is_some() && e.issue == id;
    let deleted = undoable(
        tx,
        now,
        [events::ISSUE_DELETED, events::ISSUE_RESTORED],
        about,
        &what,
    )?;
    let gone: IssueDeleted = serde_json::from_value(deleted.payload.clone())?;
    if gone.moved {
        return relocate::undo(tx, who, now, key, &deleted);
    }
    if gone.undone {
        return Err(Error::Conflict(format!(
            "{what} cannot be restored: the move that made it was undone"
        )));
    }
    let slice = gone.slice.ok_or_else(|| too_old(&what))?;
    let project = find_project(tx, &slice.issue.project_id)?;
    let mut slice = fitted(tx, &project, *slice, &Back::Alone)?;
    // Its project may have gone to another workspace since.
    let mut events = missing_labels(tx, who, now, &project, slice.issue.labels.clone())?;
    slice.issue.labels = spelled(tx, &project, &slice.issue.labels)?;
    events.push(who.event_on(now, events::ISSUE_RESTORED, id.as_ref(), &slice)?);
    events.extend(unheard(tx, who, now, &project, &slice)?);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// Brings back several issues of one project that were deleted together, at
/// the keys they had.
pub(super) fn together(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    coming: &BTreeSet<String>,
    gone: Vec<(Option<IssueId>, IssueSlice)>,
) -> Result<Vec<NewEvent>> {
    let Some((_, first)) = gone.first() else {
        return Ok(vec![]);
    };
    let project = find_project(tx, &first.issue.project_id)?;
    let mut back = vec![];
    for (id, slice) in gone {
        back.push((id, fitted(tx, &project, slice, &Back::Together(coming))?));
    }
    apart(tx, &project, &mut back)?;
    let labels = back.iter().flat_map(|(_, s)| s.issue.labels.clone());
    let labels = sorted_labels(labels.collect());
    let mut events = missing_labels(tx, who, now, &project, labels)?;
    for (id, mut slice) in back {
        slice.issue.labels = spelled(tx, &project, &slice.issue.labels)?;
        events.push(who.event_on(now, events::ISSUE_RESTORED, id.as_ref(), &slice)?);
        events.extend(unheard(tx, who, now, &project, &slice)?);
    }
    Ok(events)
}

/// Each was given a free place on its own: a new one must not be the one
/// another of them keeps (law 8).
fn apart(
    tx: &mut dyn Tx,
    project: &Project,
    back: &mut [(Option<IssueId>, IssueSlice)],
) -> Result<()> {
    for i in 1..back.len() {
        let status = back[i].1.issue.status;
        let rank = &back[i].1.issue.rank;
        if !back[..i]
            .iter()
            .any(|(_, s)| s.issue.status == status && s.issue.rank == *rank)
        {
            continue;
        }
        let theirs = back.iter().filter(|(_, s)| s.issue.status == status);
        let lane = tx.lane(&project.id, status)?;
        let top = theirs
            .map(|(_, s)| s.issue.rank.as_str())
            .chain(lane.first().map(|entry| entry.rank.as_str()))
            .min();
        back[i].1.issue.rank = rank::between(None, top)?;
    }
    Ok(())
}

/// Human-only, like the delete. The epic comes back first, then each issue
/// that left it and is still in its project with no epic joins it again by
/// its own `issue.updated`, the way it left.
pub(super) fn restore_epic(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    let what = format!("epic {id}");
    if tx.epic(id)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    let about = |e: &Event| e.payload["id"].as_str() == Some(id);
    let deleted = undoable(
        tx,
        now,
        [events::EPIC_DELETED, events::EPIC_RESTORED],
        about,
        &what,
    )?;
    let deleted: EpicDeleted = serde_json::from_value(deleted.payload)?;
    let project = find_project(tx, &deleted.project_id)?;
    let epic = Epic {
        id: deleted.id,
        project_id: project.id,
        name: deleted.name,
        description: deleted.description,
        created_at: deleted.created_at,
        archived: deleted.archived,
    };
    let mut events = vec![who.event(now, events::EPIC_RESTORED, &epic)?];
    for key in &deleted.keys {
        let issue = IssueId::new(&epic.project_id, key);
        let rejoins = tx.issue(&issue)?.is_some_and(|i| i.epic_id.is_none());
        if rejoins {
            let update = IssueUpdated {
                epic: Some(Delta {
                    from: None,
                    to: Some(epic.id.clone()),
                }),
                ..IssueUpdated::default()
            };
            events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue), &update)?);
        }
    }
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// Human-only, like the delete. The project comes back with its agents, its
/// epics and its issues, in one event.
pub(super) fn restore_project(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    let what = format!("project {id}");
    if tx.project_by_id(id)?.is_some() {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    let about = |e: &Event| e.payload["id"].as_str() == Some(id);
    let deleted = undoable(
        tx,
        now,
        [events::PROJECT_DELETED, events::PROJECT_RESTORED],
        about,
        &what,
    )?;
    let deleted: ProjectDeleted = serde_json::from_value(deleted.payload)?;
    let mut contents = *deleted.contents.ok_or_else(|| too_old(&what))?;
    let keys: BTreeSet<String> = contents
        .issues
        .iter()
        .map(|s| s.issue.key.clone())
        .collect();
    // A payload does not say the workspace, and whoever left it since is not
    // let in again.
    contents.project.workspace_id = tx.workspace_of_project(id)?.unwrap_or_default();
    let project = contents.project.clone();
    let mut stay = vec![];
    for agent in std::mem::take(&mut contents.project.agents) {
        if member_sees(tx, &project, &agent)? {
            stay.push(agent);
        }
    }
    contents.project.agents = stay;
    contents.issues = std::mem::take(&mut contents.issues)
        .into_iter()
        .map(|slice| fitted(tx, &project, slice, &Back::Project(&keys)))
        .collect::<Result<_>>()?;
    let mut closed = vec![];
    for slice in &contents.issues {
        closed.extend(unheard(tx, who, now, &project, slice)?);
    }
    let payload = ProjectRestored {
        id: project.id,
        contents,
    };
    let mut events = vec![who.event(now, events::PROJECT_RESTORED, &payload)?];
    events.extend(closed);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// The slice as a restore puts it back, less what the store no longer allows:
/// a claim, an epic or assignee that is gone, a taken rank, and links and
/// mentions whose other end is gone or that the link rules refuse now.
/// `with` holds the keys of a project coming back together; `None` is an
/// issue restored on its own, whose project and epics are where they are.
/// What comes back with a slice.
enum Back<'a> {
    Alone,
    /// These issues of one project, which may hold others.
    Together(&'a BTreeSet<String>),
    /// The whole project, with these issues and nothing else in it.
    Project(&'a BTreeSet<String>),
}

fn fitted(
    tx: &mut dyn Tx,
    project: &Project,
    mut slice: IssueSlice,
    back: &Back,
) -> Result<IssueSlice> {
    let issue = &mut slice.issue;
    issue.claim = None;
    if let Some(assignee) = issue.assignee_id.clone() {
        let active = tx
            .member(&assignee)?
            .is_some_and(|m| m.revoked_at.is_none());
        let sees = member_sees(tx, project, &assignee)?;
        if !(active && sees) {
            issue.assignee_id = None;
        }
    }
    let coming: BTreeSet<String> = match back {
        Back::Alone => BTreeSet::from([issue.key.clone()]),
        Back::Together(keys) | Back::Project(keys) => (*keys).clone(),
    };
    let within = |l: &Kept<IssueLink>| coming.contains(&l.row.from) && coming.contains(&l.row.to);
    if matches!(back, Back::Project(_)) {
        slice.links.retain(within);
    } else {
        if let Some(epic) = issue.epic_id.clone() {
            if find_epic_in(tx, &epic, &issue.project_id)?.is_none() {
                issue.epic_id = None;
            }
        }
        let lane = tx.lane(&issue.project_id, issue.status)?;
        if lane.iter().any(|entry| entry.rank == issue.rank) {
            issue.rank = first_rank(tx, &issue.project_id, issue.status)?;
        }
        let issue = issue.clone();
        // A link between two that come back together was true when they left.
        let (between, others) = std::mem::take(&mut slice.links)
            .into_iter()
            .partition::<Vec<_>, _>(within);
        slice.links = links::allowed(tx, project, &issue, others)?;
        slice.links.extend(between);
    }
    let mut mentions = vec![];
    for mention in std::mem::take(&mut slice.mentions) {
        let ends = [&mention.row.from, &mention.row.to];
        if present(tx, project, &coming, ends[0])? && present(tx, project, &coming, ends[1])? {
            mentions.push(mention);
        }
    }
    slice.mentions = mentions;
    Ok(slice)
}

/// A request comes back as it left, but does not go on waiting once whoever
/// asked could not read the answer, or whoever was asked could not give it.
fn unheard(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    slice: &IssueSlice,
) -> Result<Vec<NewEvent>> {
    let mut events = vec![];
    for Kept { row: request, .. } in &slice.requests {
        if request.state != RequestState::Pending {
            continue;
        }
        let why = if !usable_by(tx, project, &request.from)? {
            ASKER_GONE
        } else if !usable_by(tx, project, &request.to)? {
            ASKED_GONE
        } else {
            continue;
        };
        let id = request.id.clone();
        events.push(withdrawal(who, now, &slice.issue.id(), id, why)?);
    }
    Ok(events)
}

/// Whether an issue is there once the restore is done.
fn present(
    tx: &mut dyn Tx,
    project: &Project,
    coming: &BTreeSet<String>,
    key: &str,
) -> Result<bool> {
    Ok(coming.contains(key) || tx.issue_in(&project.workspace_id, key)?.is_some())
}

/// The human who answered takes the answer back, within the window: the
/// request is pending again. An answer given elsewhere (`via`) stays.
pub(super) fn reopen_request(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    // The request as the caller sees it comes first: one they may not see, or
    // one deleted meanwhile, is not found whether an answer is held or not, and
    // the held answer stays (laws 3 and 15).
    let request = tx
        .request(id)?
        .ok_or_else(|| Error::NotFound(format!("request {id} not found")))?;
    // Still held: it never reached the log, so taking it back writes nothing.
    if let Some(decision) = super::queue::take_back(tx, who, &request.id)? {
        return Ok(decision);
    }
    let answer = match &request.answer {
        Some(answer) if request.state == RequestState::Answered && answer.via.is_none() => answer,
        _ => {
            return Err(Error::Conflict(format!(
                "this request is {}, not answered here",
                request.state.as_str()
            )))
        }
    };
    if answer.by != who.id {
        return Err(Error::Forbidden(
            "only the human who answered a request can take the answer back".into(),
        ));
    }
    if now - answer.at > RESTORE_WINDOW_MS {
        return Err(Error::Conflict(
            "an answer can be taken back for ten minutes".into(),
        ));
    }
    // A move can take the answered request where who asked cannot follow.
    let issue = tx.issue(&request.issue_id)?;
    if let Some(issue) = issue {
        let project = super::tracker::find_project(tx, &issue.project_id)?;
        if !usable_by(tx, &project, &request.from)? {
            return Err(Error::Conflict(
                "who asked cannot see the project this issue is in, so the answer cannot be \
                 taken back: nobody would read the next one. Write it in a comment"
                    .into(),
            ));
        }
    }
    let payload = RequestReopened { id: request.id };
    Ok(Decision {
        events: vec![who.event_on(
            now,
            events::REQUEST_REOPENED,
            Some(&request.issue_id),
            &payload,
        )?],
        ..Decision::default()
    })
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{payload_id, Team, T0};
    use super::RESTORE_WINDOW_MS;
    use crate::apply::fixtures::ByKey;
    use crate::model::{
        Actor, AgentAccess, AnswerDraft, Block, BlockValue, Command, IssueDraft, IssuePatch,
        LinkRef, Relation, RequestState,
    };
    use crate::store::Store;

    fn second_issue(team: &Team) -> String {
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        let events = team
            .run(
                &team.human(),
                Command::CreateIssue(IssueDraft {
                    project_id,
                    title: "Second".into(),
                    description: None,
                    status: None,
                    note: None,
                    assignee_id: None,
                    epic_id: None,
                    due_date: None,
                    due_time: None,
                    due_tz: None,
                    complexity: None,
                    labels: vec![],
                    parent: None,
                    files: vec![],
                }),
                T0,
            )
            .unwrap();
        events[0].issue_key.clone().unwrap()
    }

    fn ask_bo(team: &Team) -> String {
        let events = team
            .run(
                &team.agent(),
                Command::CreateRequest {
                    issue_key: team.issue.clone(),
                    to: team.bo.clone(),
                    title: "Which one?".into(),
                    app: None,
                    blocks: vec![Block::FreeText {
                        id: String::new(),
                        label: None,
                        placeholder: None,
                        optional: false,
                    }],
                },
                T0,
            )
            .unwrap();
        payload_id(&events[0])
    }

    #[test]
    fn a_deleted_issue_comes_back_whole_once_and_only_within_the_window() {
        let team = Team::new();
        let other = second_issue(&team);
        let blocks = IssuePatch {
            add_links: vec![LinkRef {
                relation: Relation::Blocks,
                key: other.clone(),
            }],
            ..IssuePatch::default()
        };
        let key = team.issue.clone();
        let human = team.human();
        team.run(
            &human,
            Command::UpdateIssue {
                key: key.clone(),
                patch: blocks,
            },
            T0,
        )
        .unwrap();
        let comment = Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: key.clone(),
            body: "Looks right".into(),
        };
        team.run(&human, comment, T0).unwrap();
        ask_bo(&team);
        let before = team.store.issue(&team.store.id_of(&key)).unwrap().unwrap();

        team.run(&human, Command::DeleteIssue { key: key.clone() }, T0 + 1)
            .unwrap();
        let restore = || Command::RestoreIssue { key: key.clone() };
        team.run(&team.agent(), restore(), T0 + 2).unwrap();

        assert_eq!(
            team.store.issue(&team.store.id_of(&key)).unwrap(),
            Some(before)
        );
        assert_eq!(
            team.store.comments(&team.store.id_of(&key)).unwrap().len(),
            1
        );
        assert_eq!(
            team.store
                .issue_requests(&team.store.id_of(&key))
                .unwrap()
                .len(),
            1
        );
        assert_eq!(
            team.store
                .issue(&team.store.id_of(&other))
                .unwrap()
                .unwrap()
                .key,
            other
        );
        assert_eq!(
            crate::store::Store::issue_links(&team.store, &team.store.id_of(&other))
                .unwrap()
                .len(),
            1
        );
        assert_eq!(team.refused(&human, restore(), T0 + 3), "conflict");

        team.run(&human, Command::DeleteIssue { key: key.clone() }, T0 + 4)
            .unwrap();
        let late = T0 + 4 + RESTORE_WINDOW_MS + 1;
        assert_eq!(team.refused(&human, restore(), late), "not_found");
        assert_eq!(team.store.issue(&team.store.id_of(&key)).unwrap(), None);
    }

    #[test]
    fn a_restored_issue_keeps_which_comment_each_reply_answers() {
        let team = Team::new();
        let human = team.human();
        let key = team.issue.clone();
        let post = |reply_to: Option<String>| {
            let command = Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to,
                issue_key: key.clone(),
                body: "text".into(),
            };
            payload_id(&team.run(&human, command, T0).unwrap()[0])
        };
        let original = post(None);
        post(Some(original));
        let before = team.store.comments(&team.store.id_of(&key)).unwrap();
        assert!(before[1].reply_to.is_some() && before[1].reply_to_author.is_some());

        team.run(&human, Command::DeleteIssue { key: key.clone() }, T0 + 1)
            .unwrap();
        team.run(&human, Command::RestoreIssue { key: key.clone() }, T0 + 2)
            .unwrap();

        assert_eq!(
            team.store.comments(&team.store.id_of(&key)).unwrap(),
            before
        );
    }

    #[test]
    fn a_restored_issue_is_named_again_by_the_texts_that_named_it() {
        let team = Team::new();
        let human = team.human();
        let named = second_issue(&team);
        let comment = Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: team.issue.clone(),
            body: format!("See {named}"),
        };
        team.run(&human, comment, T0).unwrap();
        let id = team.store.id_of(&named);
        let before = team.store.issue_mentions(&id).unwrap();
        assert_eq!(before.len(), 1);

        let key = named.clone();
        team.run(&human, Command::DeleteIssue { key }, T0 + 1)
            .unwrap();
        team.run(&human, Command::RestoreIssue { key: named }, T0 + 2)
            .unwrap();

        assert_eq!(team.store.issue_mentions(&id).unwrap(), before);
    }

    #[test]
    fn only_the_human_who_answered_takes_the_answer_back_within_the_window() {
        let team = Team::new();
        let id = ask_bo(&team);
        let bo = Actor::Member(team.bo.clone());
        let answer = AnswerDraft::value(
            "free_text",
            BlockValue::FreeText {
                text: "The first".into(),
            },
        );
        let answered_at = T0 + 1;
        let answering = Command::AnswerRequest {
            id: id.clone(),
            answer,
        };
        team.run(&bo, answering, answered_at).unwrap();
        let reopen = || Command::ReopenRequest { id: id.clone() };

        assert_eq!(
            team.refused(&team.human(), reopen(), answered_at + 1),
            "forbidden"
        );
        assert_eq!(
            team.refused(&team.agent(), reopen(), answered_at + 1),
            "human_only"
        );
        let late = answered_at + RESTORE_WINDOW_MS + 1;
        assert_eq!(team.refused(&bo, reopen(), late), "conflict");

        team.run(&bo, reopen(), answered_at + 2).unwrap();
        let request = team.store.request(&id).unwrap().unwrap();
        assert_eq!(
            (request.state, request.answer),
            (RequestState::Pending, None)
        );
        assert_eq!(team.refused(&bo, reopen(), answered_at + 3), "conflict");
    }

    #[test]
    fn a_deleted_epic_takes_back_its_issues_and_a_deleted_project_comes_back_with_them() {
        let team = Team::new();
        let human = team.human();
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        let created = Command::CreateEpic {
            project_id: project_id.clone(),
            name: "Launch".into(),
            description: Some("Ship it".into()),
        };
        let epic = payload_id(&team.run(&human, created, T0).unwrap()[0]);
        let into_epic = IssuePatch {
            epic_id: Some(Some(epic.clone())),
            ..IssuePatch::default()
        };
        let key = team.issue.clone();
        team.run(
            &human,
            Command::UpdateIssue {
                key: key.clone(),
                patch: into_epic,
            },
            T0,
        )
        .unwrap();
        let epic_of = || {
            team.store
                .issue(&team.store.id_of(&key))
                .unwrap()
                .unwrap()
                .epic_id
        };

        let archive = Command::UpdateEpic {
            id: epic.clone(),
            name: None,
            description: None,
            archived: Some(true),
        };
        team.run(&human, archive, T0).unwrap();
        let archived = || team.store.epic(&epic).unwrap().unwrap().archived;

        team.run(&human, Command::DeleteEpic { id: epic.clone() }, T0 + 1)
            .unwrap();
        assert_eq!(epic_of(), None);
        team.run(&human, Command::RestoreEpic { id: epic.clone() }, T0 + 2)
            .unwrap();
        assert_eq!(epic_of(), Some(epic.clone()));
        assert!(archived());
        assert_eq!(
            team.store.epic(&epic).unwrap().unwrap().description,
            "Ship it"
        );

        team.run(
            &human,
            Command::DeleteProject {
                id: project_id.clone(),
            },
            T0 + 3,
        )
        .unwrap();
        let restore = || Command::RestoreProject {
            id: project_id.clone(),
        };
        assert_eq!(team.refused(&team.agent(), restore(), T0 + 4), "human_only");
        team.run(&human, restore(), T0 + 4).unwrap();
        assert_eq!(epic_of(), Some(epic.clone()));
        assert!(archived());
        assert!(team.store.project_by_id(&project_id).unwrap().is_some());
    }

    #[test]
    fn what_another_workspace_deleted_restores_like_something_that_never_was() {
        let team = Team::new();
        let human = team.human();
        let home = Command::CreateWorkspace {
            name: "Home".into(),
            slug: "home".into(),
        };
        team.run(&human, home, T0).unwrap();
        let join = Command::JoinHuman {
            name: "Kim".into(),
            email: "kim@example.com".into(),
            role: None,
            password_hash: "x".into(),
        };
        let joined = team.run_in(&Actor::System, "home", join, T0).unwrap();
        let kim = Actor::Member(payload_id(&joined[0]));

        let key = team.issue.clone();
        let project_id = team
            .store
            .issue(&team.store.id_of(&key))
            .unwrap()
            .unwrap()
            .project_id;
        let epic = Command::CreateEpic {
            project_id: project_id.clone(),
            name: "Launch".into(),
            description: None,
        };
        let epic = payload_id(&team.run_in(&human, "zirkular", epic, T0).unwrap()[0]);
        for (delete, restore) in [
            (
                Command::DeleteIssue { key: key.clone() },
                Command::RestoreIssue { key: key.clone() },
            ),
            (
                Command::DeleteEpic { id: epic.clone() },
                Command::RestoreEpic { id: epic.clone() },
            ),
            (
                Command::DeleteProject {
                    id: project_id.clone(),
                },
                Command::RestoreProject {
                    id: project_id.clone(),
                },
            ),
        ] {
            assert_eq!(team.refused(&kim, restore.clone(), T0), "not_found");
            team.run_in(&human, "zirkular", delete, T0).unwrap();
            assert_eq!(team.refused(&kim, restore.clone(), T0), "not_found");
            team.run_in(&human, "zirkular", restore, T0).unwrap();
        }
    }

    #[test]
    fn a_restored_project_does_not_let_back_in_an_agent_who_left_the_workspace() {
        let team = Team::new();
        let human = team.human();
        let project_id = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap()
            .project_id;
        let only_listed = Command::SetProjectAgentAccess {
            project_id: project_id.clone(),
            access: AgentAccess::Selected,
            agents: vec![team.scout.clone(), team.bot.clone()],
        };
        team.run(&human, only_listed, T0).unwrap();
        let delete = Command::DeleteProject {
            id: project_id.clone(),
        };
        team.run(&human, delete, T0).unwrap();
        let remove = Command::RemoveMember {
            member: team.scout.clone(),
        };
        team.run(&human, remove, T0).unwrap();

        let restore = Command::RestoreProject {
            id: project_id.clone(),
        };
        team.run(&human, restore, T0).unwrap();
        let project = team.store.project_by_id(&project_id).unwrap().unwrap();
        assert_eq!(project.agents, std::slice::from_ref(&team.bot));
    }
}
