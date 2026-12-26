//! Moving an issue to another project of its workspace (law 37).

use std::collections::{BTreeMap, BTreeSet};

use serde::Serialize;
use serde_json::Value;

use super::personal::member_sees;
use super::tracker::{self, LaneTops};
use super::{restore, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, IssueDeleted, IssueMoved, IssueSlice, RequestResolved, ResolveOutcome};
use crate::model::{
    Event, Issue, IssueId, IssueKey, IssueLink, LinkKind, MemberId, NewEvent, Project,
    RequestState, SYSTEM_ACTOR,
};
use crate::store::Tx;

/// Why a move withdraws a pending request.
const MOVED: &str = "the issue moved to another project";

/// What a move takes and what it leaves behind, for whoever moves: it names
/// both projects, so it goes to nobody else.
#[derive(Debug, Default, Clone, PartialEq, Serialize)]
pub struct MoveOutcome {
    /// The issue named first, then its sub-issues.
    pub issues: Vec<MovedIssue>,
    pub removed: Removed,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct MovedIssue {
    pub from: IssueKey,
    /// The new key. In a preview, the one it would get now.
    pub to: IssueKey,
    pub title: String,
}

/// What the new issues do not have. Every `key` is an old one.
#[derive(Debug, Default, Clone, PartialEq, Serialize)]
pub struct Removed {
    pub epics: Vec<LeftEpic>,
    pub links: Vec<IssueLink>,
    pub assignees: Vec<LeftAssignee>,
    /// The pending requests: a move withdraws every one.
    pub requests: Vec<LeftRequest>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct LeftEpic {
    pub key: IssueKey,
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct LeftAssignee {
    pub key: IssueKey,
    pub member: MemberId,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct LeftRequest {
    pub key: IssueKey,
    pub id: String,
    pub to: MemberId,
    pub title: String,
}

/// Reads a move from its events: each old issue as its delete took it against
/// the new one.
pub(super) fn outcome<'a>(
    tx: &mut dyn Tx,
    events: impl Iterator<Item = (&'a str, &'a Value)>,
) -> Result<MoveOutcome> {
    let mut old = BTreeMap::new();
    let mut new = vec![];
    for (kind, payload) in events {
        if kind == events::ISSUE_DELETED {
            let gone: IssueDeleted = serde_json::from_value(payload.clone())?;
            old.extend(gone.slice.map(|slice| (gone.key, slice)));
        } else if kind == events::ISSUE_MOVED {
            new.push(serde_json::from_value::<IssueMoved>(payload.clone())?);
        }
    }

    let moving: BTreeSet<&str> = new.iter().map(|m| m.from.as_str()).collect();
    let mut outcome = MoveOutcome::default();
    for moved in &new {
        let Some(before) = old.remove(&moved.from) else {
            continue;
        };
        let key = &moved.from;
        outcome.issues.push(MovedIssue {
            from: key.clone(),
            to: moved.slice.issue.key.clone(),
            title: moved.slice.issue.title.clone(),
        });
        let removed = &mut outcome.removed;
        if let Some(id) = &before.issue.epic_id {
            let epic = tracker::find_epic_in(tx, id, &before.issue.project_id)?;
            removed.epics.extend(epic.map(|epic| LeftEpic {
                key: key.clone(),
                id: epic.id,
                name: epic.name,
            }));
        }
        let stays =
            |l: &IssueLink| !(moving.contains(l.from.as_str()) && moving.contains(l.to.as_str()));
        let links = before.links.into_iter().map(|link| link.row);
        removed.links.extend(links.filter(stays));
        if moved.slice.issue.assignee_id.is_none() {
            let member = before.issue.assignee_id;
            removed.assignees.extend(member.map(|member| LeftAssignee {
                key: key.clone(),
                member,
            }));
        }
        for request in before.requests.into_iter().map(|r| r.row) {
            if !moved.slice.requests.iter().any(|r| r.row.id == request.id) {
                removed.requests.push(LeftRequest {
                    key: key.clone(),
                    id: request.id,
                    to: request.to,
                    title: request.title,
                });
            }
        }
    }
    Ok(outcome)
}

pub(super) fn move_to_project(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    project: &str,
) -> Result<Decision> {
    let issue = tracker::find_issue(tx, who, key)?;
    let target = tracker::named_project(tx, who, project)?;
    if target.id == issue.project_id {
        let (key, name) = (&target.key, &target.name);
        let refused = format!("{} is already in {key} ({name})", issue.key);
        return Err(Error::Conflict(refused));
    }
    let mut going = going(tx, &issue)?;
    let ids: Vec<IssueId> = going.iter().map(|s| s.issue.id()).collect();
    unheld(tx, who, now, &ids, Stopped::Move(&issue.key))?;

    let numbers = going.iter().zip(target.next_number..);
    let keys: BTreeMap<String, String> = numbers
        .map(|(s, number)| (s.issue.key.clone(), format!("{}-{number}", target.key)))
        .collect();
    let ranks = ranks_in(tx, &target, &going)?;

    let mut events = vec![];
    for slice in &mut going {
        let gone = IssueDeleted {
            moved: true,
            ..tracker::deletion(tx, &slice.issue)?
        };
        let id = slice.issue.id();
        events.extend(leave_behind(tx, who, now, &target, slice)?);
        events.push(who.event_on(now, events::ISSUE_DELETED, Some(&id), &gone)?);
    }
    for ((slice, rank), number) in going.into_iter().zip(ranks).zip(target.next_number..) {
        let from = slice.issue.key.clone();
        let id = IssueId::new(&target.id, &keys[&from]);
        let payload = IssueMoved {
            from,
            root: issue.key.clone(),
            slice: arriving(slice, &target, &keys, number, rank, now),
        };
        events.push(who.event_on(now, events::ISSUE_MOVED, Some(&id), &payload)?);
    }
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// The Undo of the move that deleted `key` (law 37): the old keys come back
/// and the copies it made go. For the member who moved, and only while nobody
/// else has changed a copy.
pub(super) fn undo(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    deleted: &Event,
) -> Result<Decision> {
    let what = format!("issue {key}");
    if deleted.actor != who.id {
        return Err(Error::Forbidden(format!(
            "{what} was moved to another project: only the member who moved it can undo the move"
        )));
    }
    let refused = |why: String| Error::Conflict(format!("{what} cannot be restored: {why}"));
    // Every event of one command has its time and actor.
    let same = |e: &Event| e.at == deleted.at && e.actor == deleted.actor;

    let mut moves = vec![];
    for event in tx.events_of_kinds_since(&[events::ISSUE_MOVED], deleted.at)? {
        if same(&event) && event.seq > deleted.seq {
            let moved: IssueMoved = serde_json::from_value(event.payload.clone())?;
            moves.push((event, moved));
        }
    }
    let root = moves.iter().find(|(_, m)| m.from == key);
    let Some(root) = root.map(|(_, m)| m.root.clone()) else {
        return Err(refused("you can no longer see where it moved".into()));
    };
    moves.retain(|(_, m)| m.root == root);

    let mut events = vec![];
    let mut copies = vec![];
    for (event, moved) in &moves {
        let copy = &moved.slice.issue.key;
        let id = event.issue.clone().unwrap_or_default();
        let Some(issue) = tx.issue(&id)? else {
            let why = format!("{copy} is gone. Restore it, or undo its move, first");
            return Err(refused(why));
        };
        let theirs = |e: &Event| e.actor != who.id && e.actor != SYSTEM_ACTOR;
        let history = tx.events_of_issue(&id)?;
        if history.iter().any(|e| e.seq > event.seq && theirs(e)) {
            let why = format!("{copy} was changed by someone else since the move");
            return Err(refused(why));
        }
        copies.push(id.clone());
        let gone = IssueDeleted {
            key: issue.key,
            title: issue.title,
            project_id: issue.project_id,
            slice: None,
            moved: false,
            undone: true,
        };
        events.push(who.event_on(now, events::ISSUE_DELETED, Some(&id), &gone)?);
    }

    // After the changes of others, which end the Undo for good: a claim that
    // stops it here is one that can be released first.
    unheld(tx, who, now, &copies, Stopped::Undo)?;

    let coming: BTreeSet<String> = moves.into_iter().map(|(_, m)| m.from).collect();
    let mut back = vec![];
    for event in tx.events_of_kinds_since(&[events::ISSUE_DELETED], deleted.at)? {
        if !same(&event) {
            continue;
        }
        let gone: IssueDeleted = serde_json::from_value(event.payload)?;
        if gone.moved && coming.contains(&gone.key) {
            back.extend(gone.slice.map(|slice| (event.issue, *slice)));
        }
    }
    events.extend(restore::together(tx, who, now, &coming, back)?);
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// What an active claim stops.
enum Stopped<'a> {
    /// The move of the issue with this key.
    Move(&'a str),
    Undo,
}

/// Refuses while one of `ids` has an active claim, the actor's own too: nobody
/// moves what someone holds (law 37).
fn unheld(tx: &mut dyn Tx, who: &Who, now: i64, ids: &[IssueId], stopped: Stopped) -> Result<()> {
    for id in ids {
        let Some(issue) = tx.issue(id)? else {
            continue;
        };
        let Some(claim) = issue.claim.filter(|c| !c.is_stale(now)) else {
            continue;
        };
        let (key, own) = (issue.key, claim.member == who.id);
        let holder = if own {
            format!("you (session {})", claim.session)
        } else {
            super::claims::holder_name(tx, &claim.member)?
        };
        let (cannot, then) = match stopped {
            Stopped::Move(root) if root == key => (
                "it cannot move".into(),
                "move it, then claim the new key".into(),
            ),
            Stopped::Move(root) => (
                format!("{root} cannot move"),
                format!("move {root}, then claim the new key"),
            ),
            Stopped::Undo => (
                "the move cannot be undone".to_string(),
                "then undo".to_string(),
            ),
        };
        let what = if own {
            format!("release it (release_issue), {then}")
        } else {
            format!("ask {holder} to release it, or a human releases it")
        };
        let message = format!("{key} is claimed by {holder}, so {cannot}: {what}");
        return Err(Error::Claimed(Box::new(claim), message));
    }
    Ok(())
}

/// Takes out of `slice` what does not move: an assignee who cannot use
/// `target`, and every request still pending, whoever asked and whoever was
/// asked, since who asked may not see where the issue goes. Those are withdrawn
/// where they are, so that who asked hears of it.
fn leave_behind(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    target: &Project,
    slice: &mut IssueSlice,
) -> Result<Vec<NewEvent>> {
    if let Some(assignee) = slice.issue.assignee_id.clone() {
        if !usable_by(tx, target, &assignee)? {
            slice.issue.assignee_id = None;
        }
    }
    let id = slice.issue.id();
    let mut events = vec![];
    let mut kept = vec![];
    for request in std::mem::take(&mut slice.requests) {
        if request.row.state != RequestState::Pending {
            kept.push(request);
            continue;
        }
        let payload = RequestResolved {
            id: request.row.id,
            outcome: ResolveOutcome::Withdrawn,
            answer: None,
            where_: None,
            reason: Some(MOVED.into()),
        };
        events.push(who.event_on(now, events::REQUEST_RESOLVED, Some(&id), &payload)?);
    }
    slice.requests = kept;
    Ok(events)
}

pub(super) fn usable_by(tx: &mut dyn Tx, project: &Project, member: &str) -> Result<bool> {
    let active = tx.member(member)?.is_some_and(|m| m.revoked_at.is_none());
    Ok(active && member_sees(tx, project, member)?)
}

/// What a move takes: the issue named, first, and its sub-issues.
fn going(tx: &mut dyn Tx, issue: &Issue) -> Result<Vec<IssueSlice>> {
    let links = tx.issue_links(&issue.id())?;
    let mut subs = vec![];
    for link in links {
        if link.kind == LinkKind::Parent && link.to == issue.key {
            subs.extend(tracker::unclaimed_slice(
                tx,
                &issue.id().beside(&link.from),
            )?);
        }
    }
    subs.sort_by_key(|s| s.issue.number);
    let named = tracker::unclaimed_slice(tx, &issue.id())?;
    let mut going = vec![named.ok_or_else(|| tracker::no_issue(&issue.key))?];
    going.extend(subs);
    Ok(going)
}

/// The rank each issue gets in `target`: the top of its status, in the order
/// they were in.
fn ranks_in(tx: &mut dyn Tx, target: &Project, going: &[IssueSlice]) -> Result<Vec<String>> {
    let mut bottom_first: Vec<usize> = (0..going.len()).collect();
    bottom_first.sort_by(|a, b| going[*b].issue.rank.cmp(&going[*a].issue.rank));
    let mut tops = LaneTops::default();
    let mut ranks = vec![String::new(); going.len()];
    for i in bottom_first {
        ranks[i] = tops.next(tx, &target.id, going[i].issue.status)?;
    }
    Ok(ranks)
}

/// The slice of an issue as it is in `target`. `keys` gives every issue that
/// moves its new key: only what stays true between them comes along.
fn arriving(
    mut slice: IssueSlice,
    target: &Project,
    keys: &BTreeMap<String, String>,
    number: i64,
    rank: String,
    now: i64,
) -> IssueSlice {
    let new_key = keys[&slice.issue.key].clone();
    let issue = &mut slice.issue;
    issue.key.clone_from(&new_key);
    issue.project_id.clone_from(&target.id);
    issue.number = number;
    issue.rank = rank;
    issue.updated_at = now;
    issue.epic_id = None;
    issue.recurrence_id = None;
    issue.occurrence_at = None;
    for comment in &mut slice.comments {
        comment.row.issue_key.clone_from(&new_key);
    }
    for request in &mut slice.requests {
        request.row.issue_key.clone_from(&new_key);
    }
    for file in &mut slice.files {
        file.row.issue_key.clone_from(&new_key);
    }
    slice.links = std::mem::take(&mut slice.links)
        .into_iter()
        .filter_map(|mut link| {
            link.row.from = keys.get(&link.row.from)?.clone();
            link.row.to = keys.get(&link.row.to)?.clone();
            Some(link)
        })
        .collect();
    // A mention is what a text says: the old keys name nothing any more.
    slice.mentions = std::mem::take(&mut slice.mentions)
        .into_iter()
        .filter_map(|mut mention| {
            mention.row.from = keys.get(&mention.row.from)?.clone();
            let names_something =
                !keys.contains_key(&mention.row.to) && mention.row.to != mention.row.from;
            names_something.then_some(mention)
        })
        .collect();
    slice
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::{payload_id, ByKey, Team, T0};
    use crate::apply::recurrences::create_due_copies;
    use crate::apply::restore::RESTORE_WINDOW_MS;
    use crate::apply::{move_outcome, preview_move};
    use crate::coalesce;
    use crate::events;
    use crate::model::{
        Actor, AnswerDraft, Block, BlockValue, Command, Comment, Issue, IssueDraft, IssueLink,
        IssuePatch, LinkKind, LinkRef, Mention, Project, RecurrenceDraft, Relation, Request,
        Status,
    };
    use crate::store::Store;
    use serde_json::json;
    use std::collections::BTreeSet;

    const NOW: i64 = T0 + 1000;

    /// A team with a second project, `OTH`.
    fn team() -> (Team, String) {
        let t = Team::new();
        let made = t
            .run(
                &t.human(),
                Command::CreateProject {
                    key: "OTH".into(),
                    name: "Other".into(),
                },
                T0,
            )
            .unwrap();
        (t, payload_id(&made[0]))
    }

    /// 15:00 in New York on a day the clocks there are on winter time.
    fn at_three() -> IssuePatch {
        IssuePatch {
            due_date: Some(Some("2027-01-15".into())),
            due_time: Some(Some("15:00".into())),
            due_tz: Some(Some("America/New_York".into())),
            ..Default::default()
        }
    }

    /// The day, time, zone and moment an issue is due.
    fn due(t: &Team, key: &str) -> (Option<String>, Option<String>, Option<String>, Option<i64>) {
        let issue = t.store.issue(&t.store.id_of(key)).unwrap().unwrap();
        (issue.due_date, issue.due_time, issue.due_tz, issue.due_at)
    }

    fn comment(t: &Team, key: &str, body: &str) {
        t.run(
            &t.agent(),
            Command::CreateComment {
                idempotency_key: None,
                issue_key: key.into(),
                body: body.into(),
                attachments: vec![],
                reply_to: None,
            },
            T0 + 1,
        )
        .unwrap();
    }

    fn move_to(key: &str, project: &str) -> Command {
        Command::MoveToProject {
            key: key.into(),
            project: project.into(),
        }
    }

    /// The comments of an issue, without the key that names it.
    fn comments(t: &Team, key: &str) -> Vec<Comment> {
        let mut comments = t.store.comments(&t.store.id_of(key)).unwrap();
        for c in &mut comments {
            c.issue_key = String::new();
            c.issue_id = Default::default();
        }
        comments
    }

    #[test]
    fn a_moved_issue_is_a_new_one_with_what_it_had() {
        let (t, other) = team();
        t.run(
            &t.human(),
            Command::UpdateIssue {
                key: t.issue.clone(),
                patch: IssuePatch {
                    description: Some("Why it matters".into()),
                    status: Some(Status::InReview),
                    ..at_three()
                },
            },
            T0 + 1,
        )
        .unwrap();
        comment(&t, &t.issue, "Found the cause");
        let old = t.store.issue(&t.store.id_of(&t.issue)).unwrap().unwrap();
        let said = comments(&t, &t.issue);

        let events = t.run(&t.agent(), move_to(&t.issue, "OTH"), NOW).unwrap();

        let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(kinds, [events::ISSUE_DELETED, events::ISSUE_MOVED]);
        assert_eq!(events[1].payload["from"], "TST-1");
        assert_eq!(events[1].issue_key.as_deref(), Some("OTH-1"));
        assert_eq!(t.store.issue(&t.store.id_of("TST-1")).unwrap(), None);
        let new = t.store.issue(&t.store.id_of("OTH-1")).unwrap().unwrap();
        assert_eq!(
            (new.project_id, new.number, new.updated_at),
            (other, 1, NOW)
        );
        assert_eq!(
            (new.title, new.description, new.status),
            (old.title, old.description, old.status)
        );
        assert_eq!(
            (new.creator_id, new.created_at),
            (old.creator_id, old.created_at)
        );
        assert_eq!(
            due(&t, "OTH-1"),
            (
                Some("2027-01-15".into()),
                Some("15:00".into()),
                Some("America/New_York".into()),
                Some(1_800_043_200_000)
            )
        );
        assert_eq!(comments(&t, "OTH-1"), said);
    }

    fn ask(t: &Team, key: &str, to: &str, title: &str) -> String {
        let events = t
            .run(
                &t.agent(),
                Command::CreateRequest {
                    issue_key: key.into(),
                    to: to.into(),
                    title: title.into(),
                    app: None,
                    blocks: vec![Block::Approval {
                        id: String::new(),
                        label: None,
                    }],
                },
                T0 + 2,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn answer(t: &Team, id: &str, at: i64) {
        let approval = BlockValue::Approval {
            approved: true,
            note: None,
        };
        let answer = Command::AnswerRequest {
            id: id.into(),
            answer: AnswerDraft::value("approval", approval),
        };
        t.run(&t.human(), answer, at).unwrap();
    }

    #[test]
    fn its_history_keeps_who_said_what_and_when_without_new_events() {
        let (t, _) = team();
        comment(&t, &t.issue, "Found the cause");
        let id = ask(&t, &t.issue, &t.ana, "Which one");
        answer(&t, &id, T0 + 3);
        let events = t.run(&t.human(), move_to(&t.issue, "OTH"), NOW).unwrap();
        assert_eq!(events.len(), 2);

        let history = coalesce::history(&t.store, &t.store.id_of("OTH-1")).unwrap();

        let told: Vec<(&str, &str, i64, Option<&str>)> = history
            .iter()
            .map(|e| {
                let key = e.issue_key.as_deref();
                (e.kind.as_str(), e.actor.as_str(), e.at, key)
            })
            .collect();
        let new = Some("OTH-1");
        assert_eq!(
            told,
            [
                (events::COMMENT_CREATED, t.bot.as_str(), T0 + 1, new),
                (events::REQUEST_CREATED, t.bot.as_str(), T0 + 2, new),
                (events::ISSUE_MOVED, t.ana.as_str(), NOW, new),
            ]
        );
        assert_eq!(
            history[2].payload,
            serde_json::json!({ "from": t.issue, "root": t.issue })
        );
    }

    #[test]
    fn a_repeating_issue_makes_its_next_copy_in_the_old_project() {
        const DAY: i64 = 24 * 60 * 60 * 1000;
        let (t, _) = team();
        let draft = RecurrenceDraft {
            project_id: project_of(&t, &t.issue),
            text: "every day at 9".into(),
            title: Some("Water the plants".into()),
            ..RecurrenceDraft::default()
        };
        let made = t
            .run(&t.human(), Command::CreateRecurrence(draft), T0)
            .unwrap();
        let recurrence = payload_id(&made[0]);
        let copy = |now| {
            let (written, failed) = create_due_copies(&t.store, now).unwrap();
            assert!(failed.is_empty(), "{failed:?}");
            written[0].issue_key.clone().unwrap()
        };
        let first = copy(T0 + 2 * DAY);

        t.run(&t.human(), move_to(&first, "OTH"), T0 + 2 * DAY)
            .unwrap();

        let next = copy(T0 + 3 * DAY);
        let of = |key: &str| t.store.issue(&t.store.id_of(key)).unwrap().unwrap();
        assert_eq!(of(&next).project_id, project_of(&t, &t.issue));
        assert_eq!(of(&next).recurrence_id, Some(recurrence));
        assert_eq!(of("OTH-1").recurrence_id, None);
    }

    fn project_of(t: &Team, key: &str) -> String {
        t.store
            .issue(&t.store.id_of(key))
            .unwrap()
            .unwrap()
            .project_id
    }

    fn create(t: &Team, project_id: &str, title: &str) -> String {
        let events = t
            .run(
                &t.human(),
                Command::CreateIssue(draft(project_id, title)),
                T0,
            )
            .unwrap();
        events[0].issue_key.clone().unwrap()
    }

    fn update(t: &Team, key: &str, patch: IssuePatch) {
        t.run(
            &t.human(),
            Command::UpdateIssue {
                key: key.into(),
                patch,
            },
            T0 + 1,
        )
        .unwrap();
    }

    fn link(t: &Team, key: &str, relation: Relation, other: &str) {
        let add_links = vec![LinkRef {
            relation,
            key: other.into(),
        }];
        update(
            t,
            key,
            IssuePatch {
                add_links,
                ..Default::default()
            },
        );
    }

    /// Every link, as (kind, from, to).
    fn links(t: &Team) -> Vec<(LinkKind, String, String)> {
        let links = t.store.snapshot().unwrap().links;
        links.into_iter().map(|l| (l.kind, l.from, l.to)).collect()
    }

    fn mentioned(t: &Team) -> Vec<(String, String)> {
        let mentions = t.store.snapshot().unwrap().mentions;
        mentions.into_iter().map(|m| (m.from, m.to)).collect()
    }

    /// `TST-1` with the sub-issue `TST-2`. `TST-1` blocks `TST-3`, `TST-2`
    /// relates to `TST-4`, and `TST-2` names `TST-1` and `TST-3`.
    fn family() -> (Team, String) {
        let (t, other) = team();
        let here = t.project().id;
        let sub = create(&t, &here, "Sub");
        let blocked = create(&t, &here, "Blocked");
        let related = create(&t, &here, "Related");
        link(&t, &sub, Relation::Parent, &t.issue);
        link(&t, &t.issue, Relation::Blocks, &blocked);
        link(&t, &sub, Relation::Relates, &related);
        update(
            &t,
            &sub,
            IssuePatch {
                description: Some("Part of TST-1, before TST-3".into()),
                ..Default::default()
            },
        );
        (t, other)
    }

    fn pair(from: &str, to: &str) -> (String, String) {
        (from.into(), to.into())
    }

    #[test]
    fn sub_issues_go_with_their_parent_and_links_to_those_left_go() {
        let (t, _) = family();

        let events = t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();

        let told: Vec<(&str, &str)> = events
            .iter()
            .map(|e| (e.kind.as_str(), e.issue_key.as_deref().unwrap()))
            .collect();
        assert_eq!(
            told,
            [
                (events::ISSUE_DELETED, "TST-1"),
                (events::ISSUE_DELETED, "TST-2"),
                (events::ISSUE_MOVED, "OTH-1"),
                (events::ISSUE_MOVED, "OTH-2"),
            ]
        );
        assert_eq!(events[3].payload["root"], "TST-1");
        assert_eq!(
            links(&t),
            [(LinkKind::Parent, "OTH-2".into(), "OTH-1".into())]
        );
        // The text is as it was: a key that names nothing any more is no mention.
        assert_eq!(mentioned(&t), [pair("OTH-2", "TST-3")]);
    }

    #[test]
    fn a_sub_issue_moved_alone_leaves_its_parent() {
        let (t, _) = family();

        t.run(&t.human(), move_to("TST-2", "OTH"), NOW).unwrap();

        assert_eq!(
            links(&t),
            [(LinkKind::Blocks, "TST-1".into(), "TST-3".into())]
        );
        assert!(t.store.issue(&t.store.id_of("TST-1")).unwrap().is_some());
    }

    fn personal(t: &Team, owner: &str) -> Project {
        let projects = t.store.snapshot().unwrap().projects;
        let mut theirs = projects
            .into_iter()
            .filter(|p| p.owner_id.as_deref() == Some(owner));
        theirs.next().unwrap()
    }

    #[test]
    fn what_someone_cannot_have_there_is_left_behind() {
        let (t, _) = team();
        let patch = IssuePatch {
            assignee_id: Some(Some(t.bo.clone())),
            ..Default::default()
        };
        update(&t, &t.issue, patch);
        let to_bo = ask(&t, &t.issue, &t.bo, "For Bo");
        let mine = personal(&t, &t.ana).key;

        let events = t.run(&t.human(), move_to("TST-1", &mine), NOW).unwrap();

        let new_key = format!("{mine}-1");
        let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(
            kinds,
            [
                events::REQUEST_RESOLVED,
                events::ISSUE_DELETED,
                events::ISSUE_MOVED
            ]
        );
        assert_eq!(events[0].payload["id"], to_bo);
        let snapshot = t.store.snapshot().unwrap();
        let moved = snapshot.issues.iter().find(|i| i.key == new_key);
        assert_eq!(moved.unwrap().assignee_id, None);
        assert_eq!(snapshot.requests, []);
    }

    #[test]
    fn no_pending_request_moves_and_answered_ones_do() {
        let (t, _) = team();
        let answered = ask(&t, &t.issue, &t.ana, "Answered");
        answer(&t, &answered, T0 + 3);
        ask(&t, &t.issue, &t.ana, "For who can see it there");

        let events = t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();

        let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
        assert_eq!(
            kinds,
            [
                events::REQUEST_RESOLVED,
                events::ISSUE_DELETED,
                events::ISSUE_MOVED
            ]
        );
        assert_eq!(
            events[0].payload["reason"],
            "the issue moved to another project"
        );
        let requests = t.store.snapshot().unwrap().requests;
        let kept: Vec<(&str, &str)> = requests
            .iter()
            .map(|r| (r.id.as_str(), r.issue_key.as_str()))
            .collect();
        assert_eq!(kept, [(answered.as_str(), "OTH-1")]);
    }

    #[test]
    fn an_answer_is_not_taken_back_where_who_asked_cannot_see() {
        let (t, _) = team();
        let id = ask(&t, &t.issue, &t.ana, "For Ana");
        answer(&t, &id, NOW);
        let mine = personal(&t, &t.ana).key;
        t.run(&t.human(), move_to("TST-1", &mine), NOW + 1).unwrap();
        let reopen = || Command::ReopenRequest { id: id.clone() };

        let (code, message) = refused(&t, &t.human(), reopen(), NOW + 2);

        assert_eq!(code, "conflict");
        assert_eq!(
            message,
            "who asked cannot see the project this issue is in, so the answer cannot be taken \
             back: nobody would read the next one. Write it in a comment"
        );

        // Where they can, it still is.
        t.run(&t.human(), restore("TST-1"), NOW + 3).unwrap();
        t.run(&t.human(), reopen(), NOW + 4).unwrap();
    }

    #[test]
    fn it_only_moves_to_another_project_of_its_workspace() {
        let (t, _) = team();
        let home = Command::CreateWorkspace {
            name: "Home".into(),
            slug: "home".into(),
        };
        t.run(&t.human(), home, T0).unwrap();
        let made = Command::CreateProject {
            key: "FAR".into(),
            name: "Far".into(),
        };
        let far = payload_id(&t.run_in(&t.human(), "home", made, T0).unwrap()[0]);

        let refused = |project: &str| {
            let command = move_to("TST-1", project);
            let workspace = &t.store.workspaces().unwrap()[0].slug;
            let error = t.run_in(&t.human(), workspace, command, NOW).unwrap_err();
            error.to_string()
        };

        assert_eq!(refused("TST"), "conflict: TST-1 is already in TST (Test)");
        // From inside a workspace, nothing of another one is there (law 30).
        assert_eq!(refused(&far), format!("not_found: project {far} not found"));
        assert_eq!(refused("NOPE"), "not_found: project NOPE not found");
    }

    /// What `member`'s feed says, as (kind, key).
    fn told(t: &Team, member: &str, after: i64) -> Vec<(String, String)> {
        let events = t.store.feed(member, after, 100).unwrap().events;
        events
            .into_iter()
            .filter_map(|e| Some((e.kind, e.issue_key?)))
            .collect()
    }

    #[test]
    fn who_asked_hears_of_the_withdrawal_also_when_they_cannot_follow() {
        let (t, _) = team();
        ask(&t, &t.issue, &t.ana, "For Ana");
        let before = t.store.feed(&t.bot, 0, 100).unwrap().next;
        let mine = personal(&t, &t.ana).key;

        t.run(&t.human(), move_to("TST-1", &mine), NOW).unwrap();

        let heard = |kind: &str| (kind.to_string(), "TST-1".to_string());
        assert_eq!(
            told(&t, &t.bot, before),
            [
                heard(events::REQUEST_RESOLVED),
                heard(events::ISSUE_DELETED)
            ]
        );
    }

    fn restore(key: &str) -> Command {
        Command::RestoreIssue { key: key.into() }
    }

    /// What a board shows: the issues (less when they changed), links, mentions
    /// and requests.
    fn board(t: &Team) -> (Vec<Issue>, Vec<IssueLink>, Vec<Mention>, Vec<Request>) {
        let mut snapshot = t.store.snapshot().unwrap();
        snapshot.issues.sort_by(|a, b| a.key.cmp(&b.key));
        snapshot
            .links
            .sort_by(|a, b| (&a.from, &a.to).cmp(&(&b.from, &b.to)));
        snapshot
            .mentions
            .sort_by(|a, b| (&a.from, &a.to).cmp(&(&b.from, &b.to)));
        snapshot.requests.sort_by(|a, b| a.id.cmp(&b.id));
        (
            snapshot.issues,
            snapshot.links,
            snapshot.mentions,
            snapshot.requests,
        )
    }

    #[test]
    fn the_mover_gets_the_old_keys_back_and_the_copies_go() {
        let (t, _) = family();
        ask(&t, "TST-2", &t.bo, "For Bo");
        comment(&t, "TST-2", "Before the move");
        let before = board(&t);
        let said = comments(&t, "TST-2");
        let mine = personal(&t, &t.ana).key;
        t.run(&t.human(), move_to("TST-1", &mine), NOW).unwrap();

        // Any of the old keys undoes the whole move.
        let events = t.run(&t.human(), restore("TST-2"), NOW + 1).unwrap();

        let done: Vec<(&str, &str)> = events
            .iter()
            .map(|e| (e.kind.as_str(), e.issue_key.as_deref().unwrap()))
            .collect();
        let (one, two) = (format!("{mine}-1"), format!("{mine}-2"));
        assert_eq!(
            done,
            [
                (events::ISSUE_DELETED, one.as_str()),
                (events::ISSUE_DELETED, two.as_str()),
                (events::ISSUE_RESTORED, "TST-1"),
                (events::ISSUE_RESTORED, "TST-2"),
            ]
        );
        assert_eq!(board(&t), before);
        assert_eq!(comments(&t, "TST-2"), said);
        let again = |key: &str| {
            let error = t.run(&t.human(), restore(key), NOW + 2).unwrap_err();
            error.to_string()
        };
        assert_eq!(again("TST-1"), "conflict: issue TST-1 is not deleted");
        assert_eq!(
            again(&one),
            format!("conflict: issue {one} cannot be restored: the move that made it was undone")
        );
    }

    #[test]
    fn an_undo_gives_back_the_time_each_issue_left_with() {
        let (t, _) = family();
        update(&t, "TST-1", at_three());
        update(&t, "TST-2", at_three());
        let left = due(&t, "TST-1");
        t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();
        assert_eq!(
            (due(&t, "OTH-1"), due(&t, "OTH-2")),
            (left.clone(), left.clone())
        );
        let later = IssuePatch {
            due_time: Some(Some("16:30".into())),
            due_tz: Some(Some("Europe/Madrid".into())),
            ..Default::default()
        };
        update(&t, "OTH-1", later);
        let no_day = IssuePatch {
            due_date: Some(None),
            ..Default::default()
        };
        update(&t, "OTH-2", no_day);

        t.run(&t.human(), restore("TST-1"), NOW + 1).unwrap();

        assert_eq!((due(&t, "TST-1"), due(&t, "TST-2")), (left.clone(), left));
    }

    /// Moves `TST-1` into Ana's personal project, lets `meanwhile` happen and
    /// gives what `actor` is told on restoring it, having changed nothing.
    fn refused_undo(meanwhile: impl Fn(&Team, &str), by_bo: bool, at: i64) -> String {
        let (t, _) = team();
        let mine = personal(&t, &t.ana).key;
        t.run(&t.human(), move_to("TST-1", &mine), NOW).unwrap();
        meanwhile(&t, &format!("{mine}-1"));
        let before = board(&t);
        let actor = if by_bo {
            Actor::Member(t.bo.clone())
        } else {
            t.human()
        };
        let error = t.run(&actor, restore("TST-1"), at).unwrap_err();
        assert_eq!(board(&t), before);
        error.to_string().replace(&mine, "MINE")
    }

    #[test]
    fn only_the_mover_undoes_a_move_and_within_ten_minutes() {
        let nothing = |_: &Team, _: &str| {};

        // Bo cannot see where it went, and still cannot make a second one.
        assert_eq!(
            refused_undo(nothing, true, NOW + 1),
            "forbidden: issue TST-1 was moved to another project: only the member who moved it \
             can undo the move"
        );
        assert_eq!(
            refused_undo(nothing, false, NOW + RESTORE_WINDOW_MS + 1),
            "not_found: issue TST-1 was not deleted in the last ten minutes"
        );
        let deleted = |t: &Team, copy: &str| {
            let delete = Command::DeleteIssue { key: copy.into() };
            t.run(&t.human(), delete, NOW + 1).unwrap();
        };
        assert_eq!(
            refused_undo(deleted, false, NOW + 2),
            "conflict: issue TST-1 cannot be restored: MINE-1 is gone. Restore it, or undo its \
             move, first"
        );
    }

    #[test]
    fn a_move_is_not_undone_once_someone_else_changed_a_copy() {
        let (changed, _) = team();
        changed
            .run(&changed.human(), move_to("TST-1", "OTH"), NOW)
            .unwrap();
        comment(&changed, "OTH-1", "Picked this up");

        let error = changed
            .run(&changed.human(), restore("TST-1"), NOW + 1)
            .unwrap_err();

        assert_eq!(
            error.to_string(),
            "conflict: issue TST-1 cannot be restored: OTH-1 was changed by someone else since \
             the move"
        );

        // A link made from another issue changes the copy too.
        let (linked, other) = team();
        linked
            .run(&linked.human(), move_to("TST-1", "OTH"), NOW)
            .unwrap();
        let beside = create(&linked, &other, "Beside");
        let relate = Command::UpdateIssue {
            key: beside,
            patch: IssuePatch {
                add_links: vec![LinkRef {
                    relation: Relation::Relates,
                    key: "OTH-1".into(),
                }],
                ..Default::default()
            },
        };
        let bo = Actor::Member(linked.bo.clone());
        linked.run(&bo, relate, NOW + 1).unwrap();

        let error = linked
            .run(&linked.human(), restore("TST-1"), NOW + 2)
            .unwrap_err();

        assert!(error.to_string().ends_with("since the move"), "{error}");
    }

    #[test]
    fn what_someone_else_takes_from_under_a_copy_does_not_end_the_undo() {
        for moved_away in [false, true] {
            let (t, other) = team();
            let third = Command::CreateProject {
                key: "THR".into(),
                name: "Third".into(),
            };
            t.run(&t.human(), third, T0).unwrap();
            t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();
            let sub = create(&t, &other, "Sub");
            link(&t, &sub, Relation::Parent, "OTH-1");
            let bo = Actor::Member(t.bo.clone());
            let take = if moved_away {
                move_to(&sub, "THR")
            } else {
                Command::DeleteIssue { key: sub.clone() }
            };
            t.run(&bo, take, NOW + 1).unwrap();

            t.run(&t.human(), restore("TST-1"), NOW + 2).unwrap();
            t.run(&bo, restore(&sub), NOW + 3).unwrap();

            assert!(t.store.issue(&t.store.id_of(&sub)).unwrap().is_some());
            assert_eq!(links(&t), [], "moved away: {moved_away}");
        }
    }

    #[test]
    fn issues_that_come_back_never_share_a_place() {
        let (t, _) = team();
        let here = t.project().id;
        let sub = create(&t, &here, "Sub");
        link(&t, &sub, Relation::Parent, &t.issue);
        t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();
        // It takes the place TST-1 had, and TST-2 had the one above that.
        create(&t, &here, "Meanwhile");

        t.run(&t.human(), restore("TST-1"), NOW + 1).unwrap();

        let ranks: BTreeSet<String> = (t.store.snapshot().unwrap().issues.into_iter())
            .filter(|i| i.project_id == here)
            .map(|i| i.rank)
            .collect();
        assert_eq!(ranks.len(), 3);
    }

    #[test]
    fn a_preview_says_what_goes_and_what_stays_behind_and_writes_nothing() {
        let (t, _) = family();
        let new_epic = Command::CreateEpic {
            project_id: t.project().id,
            name: "Launch".into(),
            description: None,
        };
        let epic = payload_id(&t.run(&t.human(), new_epic, T0).unwrap()[0]);
        let patch = IssuePatch {
            epic_id: Some(Some(epic.clone())),
            assignee_id: Some(Some(t.bo.clone())),
            ..Default::default()
        };
        update(&t, "TST-2", patch);
        let for_bo = ask(&t, "TST-2", &t.bo, "For Bo");
        let mine = personal(&t, &t.ana).key;
        let head = t.store.head_seq().unwrap();

        let ana = Actor::Member(t.ana.clone());
        let preview = preview_move(&t.store, &ana, None, "TST-1", &mine).unwrap();

        let moved = |from: &str, number: i64, title: &str| json!({"from": from, "to": format!("{mine}-{number}"), "title": title});
        let link = |from: &str, kind: &str, to: &str| json!({"from": from, "kind": kind, "to": to});
        let titled = |key: &str| {
            let issues = t.store.snapshot().unwrap().issues;
            issues.into_iter().find(|i| i.key == key).unwrap().title
        };
        let (parent_title, sub_title) = (titled("TST-1"), titled("TST-2"));
        assert_eq!(
            serde_json::to_value(&preview).unwrap(),
            json!({
                "issues": [moved("TST-1", 1, &parent_title), moved("TST-2", 2, &sub_title)],
                "removed": {
                    "epics": [{"key": "TST-2", "id": epic, "name": "Launch"}],
                    "links": [
                        link("TST-1", "blocks", "TST-3"),
                        link("TST-2", "relates", "TST-4"),
                    ],
                    "assignees": [{"key": "TST-2", "member": t.bo}],
                    "requests": [
                        {"key": "TST-2", "id": for_bo, "to": t.bo, "title": "For Bo"}
                    ],
                },
            })
        );
        assert_eq!(t.store.head_seq().unwrap(), head);

        let events = t.run(&t.human(), move_to("TST-1", &mine), NOW).unwrap();
        assert_eq!(move_outcome(&t.store, &events).unwrap(), preview);
    }

    #[test]
    fn a_preview_is_refused_as_the_move_would_be() {
        let (t, _) = team();
        let ana = Actor::Member(t.ana.clone());
        let refused = preview_move(&t.store, &ana, None, "TST-1", "TST").unwrap_err();
        assert!(refused
            .to_string()
            .starts_with("conflict: TST-1 is already in TST"));
    }

    fn claim(t: &Team, by: &Actor, key: &str, at: i64) {
        let command = Command::ClaimIssue {
            key: key.into(),
            session: "work".into(),
            label: None,
            url: None,
            ttl_secs: None,
        };
        t.run(by, command, at).unwrap();
    }

    fn release(t: &Team, key: &str) {
        let command = Command::ReleaseIssue { key: key.into() };
        t.run(&t.human(), command, T0 + 3).unwrap();
    }

    /// What refuses `actor`, having written nothing.
    fn refused(t: &Team, actor: &Actor, command: Command, at: i64) -> (&'static str, String) {
        let head = t.store.head_seq().unwrap();
        let before = board(t);
        let error = t.run(actor, command, at).unwrap_err();
        assert_eq!((t.store.head_seq().unwrap(), board(t)), (head, before));
        (error.code(), error.message())
    }

    #[test]
    fn a_claimed_issue_does_not_move_not_even_for_its_holder() {
        let (t, _) = team();
        // The preview reads the clock.
        let now = crate::now_ms();
        claim(&t, &t.agent(), &t.issue, now);
        let at = now + 1;

        let (code, message) = refused(&t, &t.agent(), move_to("TST-1", "OTH"), at);
        assert_eq!(code, "claimed");
        assert_eq!(
            message,
            "TST-1 is claimed by you (session work), so it cannot move: release it \
             (release_issue), move it, then claim the new key"
        );
        let (code, message) = refused(&t, &t.human(), move_to("TST-1", "OTH"), at);
        assert_eq!(code, "claimed");
        assert_eq!(
            message,
            "TST-1 is claimed by Forge, so it cannot move: ask Forge to release it, or a human \
             releases it"
        );
        let ana = Actor::Member(t.ana.clone());
        let preview = preview_move(&t.store, &ana, None, "TST-1", "OTH").unwrap_err();
        assert_eq!(preview.code(), "claimed");

        release(&t, "TST-1");
        t.run(&t.agent(), move_to("TST-1", "OTH"), at).unwrap();
    }

    #[test]
    fn a_claim_on_a_sub_issue_holds_its_parent_until_it_is_stale() {
        let (t, _) = family();
        let now = crate::now_ms();
        claim(&t, &t.agent(), "TST-2", now);

        let (_, message) = refused(&t, &t.human(), move_to("TST-1", "OTH"), now + 1);
        assert!(
            message.starts_with("TST-2 is claimed by Forge"),
            "{message}"
        );

        let claim = t.store.issue(&t.store.id_of("TST-2")).unwrap().unwrap();
        let stale = claim.claim.unwrap().expires_at;
        t.run(&t.human(), move_to("TST-1", "OTH"), stale).unwrap();
    }

    #[test]
    fn a_move_is_not_undone_while_a_copy_is_claimed() {
        let (t, _) = family();
        t.run(&t.agent(), move_to("TST-1", "OTH"), NOW).unwrap();
        claim(&t, &t.agent(), "OTH-2", NOW + 1);

        let (code, message) = refused(&t, &t.agent(), restore("TST-1"), NOW + 2);

        assert_eq!(code, "claimed");
        assert_eq!(
            message,
            "OTH-2 is claimed by you (session work), so the move cannot be undone: release it \
             (release_issue), then undo"
        );
        let own = Command::ReleaseIssue {
            key: "OTH-2".into(),
        };
        t.run(&t.agent(), own, NOW + 3).unwrap();
        t.run(&t.agent(), restore("TST-1"), NOW + 4).unwrap();
    }

    fn draft(project_id: &str, title: &str) -> IssueDraft {
        IssueDraft {
            project_id: project_id.into(),
            title: title.into(),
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
        }
    }
}
