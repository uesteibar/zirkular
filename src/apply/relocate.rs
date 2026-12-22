//! Moving an issue to another project of its workspace (law 37).

use std::collections::BTreeMap;

use super::personal::member_sees;
use super::tracker::{self, LaneTops};
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, IssueMoved, IssueSlice, RequestResolved, ResolveOutcome};
use crate::model::{Issue, IssueId, LinkKind, NewEvent, Project, RequestState};
use crate::store::Tx;

/// Why a request to someone who cannot use the target project is withdrawn.
const MOVED: &str = "the issue moved to a project they cannot see";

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

    let numbers = going.iter().zip(target.next_number..);
    let keys: BTreeMap<String, String> = numbers
        .map(|(s, number)| (s.issue.key.clone(), format!("{}-{number}", target.key)))
        .collect();
    let ranks = ranks_in(tx, &target, &going)?;

    let mut events = vec![];
    for slice in &mut going {
        let deleted = tracker::deleted_event(tx, who, now, &slice.issue)?;
        events.extend(leave_outsiders(tx, who, now, &target, slice)?);
        events.push(deleted);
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

/// Takes out of `slice` what is for someone who cannot use `target`: an
/// assignee, and the requests still pending to them. Those are withdrawn where
/// they are, so that who asked hears of it.
fn leave_outsiders(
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
        let pending = request.row.state == RequestState::Pending;
        if !pending || usable_by(tx, target, &request.row.to)? {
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

fn usable_by(tx: &mut dyn Tx, project: &Project, member: &str) -> Result<bool> {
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
    use crate::coalesce;
    use crate::events;
    use crate::model::{
        AnswerDraft, Block, BlockValue, Command, Comment, IssueDraft, IssuePatch, LinkKind,
        LinkRef, Project, Relation, Resolution, Status,
    };
    use crate::store::Store;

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

    fn comment(t: &Team, key: &str, body: &str) {
        t.run(
            &t.agent(),
            Command::CreateComment {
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
                    ..Default::default()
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

    #[test]
    fn its_history_keeps_who_said_what_and_when_without_new_events() {
        let (t, _) = team();
        comment(&t, &t.issue, "Found the cause");
        ask(&t, &t.issue, &t.ana, "Which one");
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
        let to_ana = ask(&t, &t.issue, &t.ana, "For Ana");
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
        let requests: Vec<(String, String)> = snapshot
            .requests
            .into_iter()
            .map(|r| (r.id, r.issue_key))
            .collect();
        assert_eq!(requests, [(to_ana, new_key)]);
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
    fn who_asked_still_hears_the_answer_to_a_request_that_moved() {
        let (t, _) = team();
        let answered = ask(&t, &t.issue, &t.ana, "For Ana");
        let resolved = ask(&t, &t.issue, &t.bo, "For Bo");
        let before = t.store.feed(&t.bot, 0, 100).unwrap().next;

        t.run(&t.human(), move_to("TST-1", "OTH"), NOW).unwrap();
        let approval = BlockValue::Approval {
            approved: true,
            note: None,
        };
        let answer = Command::AnswerRequest {
            id: answered,
            answer: AnswerDraft::value("approval", approval),
        };
        t.run(&t.human(), answer, NOW + 1).unwrap();
        let resolve = Command::ResolveRequest {
            id: resolved,
            resolution: Resolution::Withdrawn { reason: None },
        };
        t.run(&t.agent(), resolve, NOW + 2).unwrap();

        let heard = |kind: &str, key: &str| (kind.to_string(), key.to_string());
        assert_eq!(
            told(&t, &t.bot, before),
            [
                heard(events::ISSUE_DELETED, "TST-1"),
                heard(events::ISSUE_MOVED, "OTH-1"),
                heard(events::REQUEST_ANSWERED, "OTH-1"),
            ]
        );
        assert!(told(&t, &t.bo, before).contains(&heard(events::REQUEST_RESOLVED, "OTH-1")));
        assert_eq!(told(&t, &t.scout, before), []);
    }

    fn draft(project_id: &str, title: &str) -> IssueDraft {
        IssueDraft {
            project_id: project_id.into(),
            title: title.into(),
            description: None,
            status: None,
            assignee_id: None,
            epic_id: None,
            due_date: None,
            complexity: None,
            labels: vec![],
            parent: None,
            files: vec![],
        }
    }
}
