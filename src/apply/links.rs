//! Links between issues: blocks, relates, duplicate of, sub-issue of.
//!
//! A link is `from <kind> to` (see `LinkKind`). `update_issue` names links from
//! the issue it changes (`Relation`), and this module turns them into
//! `issue.linked` and `issue.unlinked` events after checking the rules:
//! same project, never itself, one link between two issues, one level of
//! sub-issues with one parent each, and no cycle of blockers.

use super::tracker::{find_issue, find_project, no_issue};
use super::Who;
use crate::error::{Error, Result};
use crate::events::{self, IssueLinkChanged, Kept};
use crate::model::{
    Issue, IssueId, IssueLink, IssuePatch, LinkKind, LinkRef, NewEvent, Project, Relation, Status,
};
use crate::store::Tx;

/// What the link part of an update decided.
#[derive(Default)]
pub(super) struct Planned {
    pub events: Vec<NewEvent>,
    /// The issue was named a duplicate of another by this update.
    pub made_duplicate: bool,
}

/// The links of one project as they will stand once the events decided so far
/// are applied.
struct Graph<'a> {
    project: &'a Project,
    removed: Vec<IssueLink>,
    added: Vec<IssueLink>,
}

impl<'a> Graph<'a> {
    fn new(project: &'a Project) -> Self {
        Self {
            project,
            removed: vec![],
            added: vec![],
        }
    }

    fn of(&self, tx: &mut dyn Tx, key: &str) -> Result<Vec<IssueLink>> {
        let mut links: Vec<IssueLink> = tx
            .issue_links(&IssueId::new(&self.project.id, key))?
            .into_iter()
            .filter(|l| !self.removed.contains(l))
            .collect();
        links.extend(
            self.added
                .iter()
                .filter(|l| l.from == key || l.to == key)
                .cloned(),
        );
        Ok(links)
    }

    /// Whether `target` is reached from `start` by following `blocks` links.
    fn blocks_reach(&self, tx: &mut dyn Tx, start: &str, target: &str) -> Result<bool> {
        let mut seen = vec![start.to_string()];
        let mut open = vec![start.to_string()];
        while let Some(key) = open.pop() {
            for link in self.of(tx, &key)? {
                if link.kind != LinkKind::Blocks || link.from != key {
                    continue;
                }
                if link.to == target {
                    return Ok(true);
                }
                if !seen.contains(&link.to) {
                    seen.push(link.to.clone());
                    open.push(link.to);
                }
            }
        }
        Ok(false)
    }
}

/// The link as `issue` names it, from `from` to `to`.
fn resolved(issue: &Issue, r: &LinkRef) -> IssueLink {
    let project_id = issue.project_id.clone();
    let (issue, other) = (issue.key.as_str(), r.key.as_str());
    let (kind, from, to) = match r.relation {
        Relation::Blocks => (LinkKind::Blocks, issue, other),
        Relation::BlockedBy => (LinkKind::Blocks, other, issue),
        Relation::Relates => (LinkKind::Relates, issue, other),
        Relation::DuplicateOf => (LinkKind::DuplicateOf, issue, other),
        Relation::Parent => (LinkKind::Parent, issue, other),
        Relation::SubIssue => (LinkKind::Parent, other, issue),
    };
    IssueLink {
        project_id,
        kind,
        from: from.to_string(),
        to: to.to_string(),
    }
}

/// Whether the two links say the same thing: `relates` reads both ways.
fn same(a: &IssueLink, b: &IssueLink) -> bool {
    a == b
        || (a.kind == LinkKind::Relates
            && b.kind == LinkKind::Relates
            && a.from == b.to
            && a.to == b.from)
}

fn event(who: &Who, now: i64, kind: &str, link: &IssueLink) -> Result<NewEvent> {
    let payload = IssueLinkChanged {
        kind: link.kind,
        from: link.from.clone(),
        to: link.to.clone(),
    };
    let from = IssueId::new(&link.project_id, &link.from);
    who.event_on(now, kind, Some(&from), &payload)
}

/// The events for the links `patch` removes and adds on `issue`. Removals come
/// first, so a patch can swap one kind of link for another. A link already
/// there, and one already gone, change nothing.
pub(super) fn plan(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    issue: &Issue,
    patch: &IssuePatch,
) -> Result<Planned> {
    let mut planned = Planned::default();
    let project = find_project(tx, &issue.project_id)?;
    let mut graph = Graph::new(&project);
    for r in &patch.remove_links {
        let wanted = resolved(issue, r);
        let found = graph
            .of(tx, &issue.key)?
            .into_iter()
            .find(|l| same(l, &wanted));
        if let Some(link) = found {
            planned
                .events
                .push(event(who, now, events::ISSUE_UNLINKED, &link)?);
            graph.added.retain(|l| *l != link);
            graph.removed.push(link);
        }
    }
    for r in &patch.add_links {
        let link = resolved(issue, r);
        if graph.of(tx, &issue.key)?.iter().any(|l| same(l, &link)) {
            continue;
        }
        check(tx, &graph, issue, &link)?;
        planned.made_duplicate |= link.kind == LinkKind::DuplicateOf;
        planned
            .events
            .push(event(who, now, events::ISSUE_LINKED, &link)?);
        graph.added.push(link);
    }
    Ok(planned)
}

/// The event that makes the new issue `key` a sub-issue of `parent`, checked
/// against the same rules as a `parent` link on an update.
pub(super) fn parent_of_new(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    project_id: &str,
    parent: &str,
) -> Result<NewEvent> {
    let parent = find_issue(tx, who, parent)?;
    if parent.project_id != project_id {
        return Err(Error::Invalid(
            "issues link only inside the same project".into(),
        ));
    }
    let parent_is_sub_issue = tx
        .issue_links(&parent.id())?
        .iter()
        .any(|l| l.kind == LinkKind::Parent && l.from == parent.key);
    if parent_is_sub_issue {
        return Err(Error::Conflict(format!(
            "{} is a sub-issue itself; sub-issues go one level deep",
            parent.key
        )));
    }
    let link = IssueLink {
        project_id: parent.project_id,
        kind: LinkKind::Parent,
        from: key.to_string(),
        to: parent.key,
    };
    event(who, now, events::ISSUE_LINKED, &link)
}

fn check(tx: &mut dyn Tx, graph: &Graph, issue: &Issue, link: &IssueLink) -> Result<()> {
    if link.from == link.to {
        return Err(Error::Invalid("an issue cannot link to itself".into()));
    }
    let other_key = if link.from == issue.key {
        &link.to
    } else {
        &link.from
    };
    let other = tx
        .issue_in(&graph.project.workspace_id, other_key)?
        .ok_or_else(|| no_issue(other_key))?;
    if other.project_id != issue.project_id {
        return Err(Error::Invalid(
            "issues link only inside the same project".into(),
        ));
    }
    let (from_links, to_links) = (graph.of(tx, &link.from)?, graph.of(tx, &link.to)?);
    if from_links.iter().any(|l| {
        (l.from == link.to && l.to == link.from) || (l.from == link.from && l.to == link.to)
    }) {
        return Err(Error::Conflict(format!(
            "{} and {} are linked already",
            link.from, link.to
        )));
    }
    match link.kind {
        LinkKind::Parent => {
            let is_sub_issue = |links: &[IssueLink], key: &str| {
                links
                    .iter()
                    .any(|l| l.kind == LinkKind::Parent && l.from == key)
            };
            if is_sub_issue(&to_links, &link.to) {
                return Err(Error::Conflict(format!(
                    "{} is a sub-issue itself; sub-issues go one level deep",
                    link.to
                )));
            }
            if from_links
                .iter()
                .any(|l| l.kind == LinkKind::Parent && l.to == link.from)
            {
                return Err(Error::Conflict(format!(
                    "{} has sub-issues; sub-issues go one level deep",
                    link.from
                )));
            }
            if is_sub_issue(&from_links, &link.from) {
                return Err(Error::Conflict(format!(
                    "{} is a sub-issue of another issue already",
                    link.from
                )));
            }
        }
        LinkKind::Blocks => {
            if graph.blocks_reach(tx, &link.to, &link.from)? {
                return Err(Error::Conflict(format!(
                    "{} already blocks {}, directly or through others",
                    link.to, link.from
                )));
            }
        }
        LinkKind::Relates | LinkKind::DuplicateOf => {}
    }
    Ok(())
}

/// The links of the deleted `issue` it may have again, in order: those the
/// rules still allow with the ones taken before them.
pub(super) fn allowed(
    tx: &mut dyn Tx,
    project: &Project,
    issue: &Issue,
    candidates: Vec<Kept<IssueLink>>,
) -> Result<Vec<Kept<IssueLink>>> {
    let mut graph = Graph::new(project);
    let mut kept = vec![];
    for mut candidate in candidates {
        // A payload does not say the project of a link.
        candidate.row.project_id.clone_from(&project.id);
        match check(tx, &graph, issue, &candidate.row) {
            Ok(()) => {
                graph.added.push(candidate.row.clone());
                kept.push(candidate);
            }
            Err(Error::Invalid(_) | Error::Conflict(_) | Error::NotFound(_)) => {}
            Err(other) => return Err(other),
        }
    }
    Ok(kept)
}

/// The sub-issues of an issue that are not finished.
pub(super) fn open_sub_issues(tx: &mut dyn Tx, parent: &IssueId) -> Result<Vec<Issue>> {
    let mut open = vec![];
    for link in tx.issue_links(parent)? {
        if link.kind == LinkKind::Parent && link.to == parent.key() {
            let sub = tx.issue(&parent.beside(&link.from))?;
            open.extend(sub.filter(|s| !matches!(s.status, Status::Done | Status::Canceled)));
        }
    }
    open.sort_by_key(|sub| sub.number);
    Ok(open)
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::ByKey;
    use crate::apply::fixtures::{payload_id, Team, T0};
    use crate::events;
    use crate::model::{
        Actor, Command, IssueDraft, IssuePatch, LinkKind, LinkRef, Relation, Status,
    };
    use crate::store::Store;

    fn new_issue(t: &Team, project: &str, assignee: Option<&str>) -> String {
        let events = t
            .run(
                &t.human(),
                Command::CreateIssue(IssueDraft {
                    project_id: project.into(),
                    title: "Another".into(),
                    description: None,
                    status: Some(Status::Todo),
                    note: None,
                    assignee_id: assignee.map(str::to_string),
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

    fn project_id(t: &Team) -> String {
        t.store
            .issue(&t.store.id_of(&t.issue))
            .unwrap()
            .unwrap()
            .project_id
    }

    fn other_project(t: &Team) -> String {
        let events = t
            .run(
                &t.human(),
                Command::CreateProject {
                    key: "OTH".into(),
                    name: "Other".into(),
                },
                T0,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn link(relation: Relation, key: &str) -> LinkRef {
        LinkRef {
            relation,
            key: key.into(),
        }
    }

    fn patch_links(add: Vec<LinkRef>, remove: Vec<LinkRef>) -> IssuePatch {
        IssuePatch {
            add_links: add,
            remove_links: remove,
            ..IssuePatch::default()
        }
    }

    fn update(
        t: &Team,
        actor: &Actor,
        key: &str,
        patch: IssuePatch,
    ) -> crate::error::Result<Vec<crate::model::Event>> {
        t.run(
            actor,
            Command::UpdateIssue {
                key: key.into(),
                patch,
            },
            T0 + 10,
        )
    }

    fn add(t: &Team, key: &str, relation: Relation, other: &str) -> crate::error::Result<()> {
        update(
            t,
            &t.human(),
            key,
            patch_links(vec![link(relation, other)], vec![]),
        )
        .map(|_| ())
    }

    fn status_of(t: &Team, key: &str) -> Status {
        t.store.issue(&t.store.id_of(key)).unwrap().unwrap().status
    }

    #[test]
    fn a_link_is_logged_on_the_issue_that_names_it_and_read_from_both_ends() {
        let t = Team::new();
        let b = new_issue(&t, &project_id(&t), None);
        let events = update(
            &t,
            &t.human(),
            &t.issue,
            patch_links(vec![link(Relation::Blocks, &b)], vec![]),
        )
        .unwrap();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, events::ISSUE_LINKED);
        assert_eq!(events[0].issue_key.as_deref(), Some(t.issue.as_str()));
        let expected = (LinkKind::Blocks, t.issue.clone(), b.clone());
        for end in [&t.issue, &b] {
            let links = t.store.issue_links(&t.store.id_of(end)).unwrap();
            assert_eq!(links.len(), 1);
            assert_eq!(
                (links[0].kind, links[0].from.clone(), links[0].to.clone()),
                expected
            );
        }
    }

    #[test]
    fn blocked_by_names_the_same_link_from_the_other_end() {
        let t = Team::new();
        let b = new_issue(&t, &project_id(&t), None);
        add(&t, &b, Relation::BlockedBy, &t.issue).unwrap();
        let links = t.store.issue_links(&t.store.id_of(&b)).unwrap();
        assert_eq!(
            (links[0].kind, links[0].from.as_str()),
            (LinkKind::Blocks, t.issue.as_str())
        );
    }

    #[test]
    fn adding_a_link_again_changes_nothing_and_removing_one_that_is_not_there_neither() {
        let t = Team::new();
        let b = new_issue(&t, &project_id(&t), None);
        add(&t, &t.issue, Relation::Relates, &b).unwrap();
        let again = update(
            &t,
            &t.human(),
            &b,
            patch_links(vec![link(Relation::Relates, &t.issue)], vec![]),
        )
        .unwrap();
        assert!(again.is_empty());
        let none = update(
            &t,
            &t.human(),
            &b,
            patch_links(vec![], vec![link(Relation::Blocks, &t.issue)]),
        )
        .unwrap();
        assert!(none.is_empty());
    }

    #[test]
    fn a_link_is_removed_from_either_end() {
        let t = Team::new();
        let b = new_issue(&t, &project_id(&t), None);
        add(&t, &t.issue, Relation::Blocks, &b).unwrap();
        let events = update(
            &t,
            &t.human(),
            &b,
            patch_links(vec![], vec![link(Relation::BlockedBy, &t.issue)]),
        )
        .unwrap();
        assert_eq!(events[0].kind, events::ISSUE_UNLINKED);
        assert!(t.store.issue_links(&t.store.id_of(&b)).unwrap().is_empty());
    }

    #[test]
    fn links_that_cannot_be_made_are_refused() {
        let t = Team::new();
        let pid = project_id(&t);
        let (b, c) = (new_issue(&t, &pid, None), new_issue(&t, &pid, None));
        let elsewhere = {
            let other = other_project(&t);
            new_issue(&t, &other, None)
        };
        let refused = |key: &str, relation: Relation, other: &str| {
            add(&t, key, relation, other).unwrap_err().code()
        };
        assert_eq!(
            refused(&t.issue, Relation::Blocks, &t.issue),
            "invalid",
            "itself"
        );
        assert_eq!(
            refused(&t.issue, Relation::Blocks, "TST-99"),
            "not_found",
            "unknown"
        );
        assert_eq!(
            refused(&t.issue, Relation::Relates, &elsewhere),
            "invalid",
            "other project"
        );

        add(&t, &t.issue, Relation::Blocks, &b).unwrap();
        assert_eq!(
            refused(&b, Relation::Blocks, &t.issue),
            "conflict",
            "already linked, other way"
        );
        assert_eq!(
            refused(&t.issue, Relation::Relates, &b),
            "conflict",
            "already linked, other kind"
        );

        add(&t, &b, Relation::Blocks, &c).unwrap();
        assert_eq!(
            refused(&c, Relation::Blocks, &t.issue),
            "conflict",
            "a cycle of blockers"
        );
    }

    #[test]
    fn sub_issues_go_one_level_deep_and_have_one_parent() {
        let t = Team::new();
        let pid = project_id(&t);
        let (b, c, d) = (
            new_issue(&t, &pid, None),
            new_issue(&t, &pid, None),
            new_issue(&t, &pid, None),
        );
        add(&t, &b, Relation::Parent, &t.issue).unwrap();
        let refused = |key: &str, relation: Relation, other: &str| {
            add(&t, key, relation, other).unwrap_err().code()
        };
        assert_eq!(
            refused(&c, Relation::Parent, &b),
            "conflict",
            "a parent that is a sub-issue"
        );
        assert_eq!(
            refused(&t.issue, Relation::Parent, &c),
            "conflict",
            "a sub-issue that has sub-issues"
        );
        assert_eq!(
            refused(&b, Relation::Parent, &d),
            "conflict",
            "a second parent"
        );
        add(&t, &t.issue, Relation::SubIssue, &c).unwrap();
        assert_eq!(
            t.store.issue_links(&t.store.id_of(&t.issue)).unwrap().len(),
            2
        );
    }

    #[test]
    fn a_duplicate_is_canceled_unless_an_agent_has_it() {
        let t = Team::new();
        let pid = project_id(&t);
        let (mine, theirs) = (new_issue(&t, &pid, None), new_issue(&t, &pid, Some(&t.bot)));
        add(&t, &mine, Relation::DuplicateOf, &t.issue).unwrap();
        assert_eq!(status_of(&t, &mine), Status::Canceled);

        add(&t, &theirs, Relation::DuplicateOf, &t.issue).unwrap();
        assert_eq!(status_of(&t, &theirs), Status::Todo, "only the link");
        assert_eq!(
            t.store.issue_links(&t.store.id_of(&theirs)).unwrap().len(),
            1
        );
    }

    #[test]
    fn closing_a_parent_closes_the_sub_issues_only_when_asked_and_not_an_agents() {
        let t = Team::new();
        let pid = project_id(&t);
        let (mine, theirs, done) = (
            new_issue(&t, &pid, None),
            new_issue(&t, &pid, Some(&t.bot)),
            new_issue(&t, &pid, None),
        );
        for sub in [&mine, &theirs, &done] {
            add(&t, sub, Relation::Parent, &t.issue).unwrap();
        }
        t.run(
            &t.human(),
            Command::MoveIssue {
                key: done.clone(),
                status: Some(Status::Done),
                before: None,
                after: None,
                note: None,
            },
            T0 + 5,
        )
        .unwrap();

        let plain = IssuePatch {
            status: Some(Status::Done),
            ..IssuePatch::default()
        };
        update(&t, &t.human(), &t.issue, plain).unwrap();
        assert_eq!(status_of(&t, &mine), Status::Todo, "not asked");

        update(
            &t,
            &t.human(),
            &t.issue,
            IssuePatch {
                status: Some(Status::Canceled),
                close_sub_issues: true,
                ..IssuePatch::default()
            },
        )
        .unwrap();
        assert_eq!(status_of(&t, &mine), Status::Canceled);
        assert_eq!(
            status_of(&t, &theirs),
            Status::Todo,
            "the agent keeps it open"
        );
        assert_eq!(status_of(&t, &done), Status::Done, "already finished");
    }

    #[test]
    fn sub_issues_closed_together_keep_distinct_ranks() {
        let t = Team::new();
        let pid = project_id(&t);
        let subs: Vec<String> = (0..3).map(|_| new_issue(&t, &pid, None)).collect();
        for sub in &subs {
            add(&t, sub, Relation::Parent, &t.issue).unwrap();
        }
        update(
            &t,
            &t.human(),
            &t.issue,
            IssuePatch {
                status: Some(Status::Done),
                close_sub_issues: true,
                ..IssuePatch::default()
            },
        )
        .unwrap();
        let mut ranks: Vec<String> = subs
            .iter()
            .chain([&t.issue])
            .map(|k| t.store.issue(&t.store.id_of(k)).unwrap().unwrap().rank)
            .collect();
        ranks.sort();
        ranks.dedup();
        assert_eq!(ranks.len(), 4);
    }

    #[test]
    fn deleting_an_issue_takes_its_links_and_mentions_with_it() {
        let t = Team::new();
        let b = new_issue(&t, &project_id(&t), None);
        add(&t, &t.issue, Relation::Blocks, &b).unwrap();
        update(
            &t,
            &t.human(),
            &b,
            IssuePatch {
                description: Some(format!("see {}", t.issue)),
                ..IssuePatch::default()
            },
        )
        .unwrap();
        assert_eq!(
            t.store
                .issue_mentions(&t.store.id_of(&t.issue))
                .unwrap()
                .len(),
            1
        );
        t.run(&t.human(), Command::DeleteIssue { key: b.clone() }, T0 + 20)
            .unwrap();
        assert!(t
            .store
            .issue_links(&t.store.id_of(&t.issue))
            .unwrap()
            .is_empty());
        assert!(t
            .store
            .issue_mentions(&t.store.id_of(&t.issue))
            .unwrap()
            .is_empty());
    }

    #[test]
    fn a_text_that_names_an_issue_is_indexed_and_kept_up_to_date() {
        let t = Team::new();
        let pid = project_id(&t);
        let (b, c) = (new_issue(&t, &pid, None), new_issue(&t, &pid, None));
        let say = |key: &str, text: &str| {
            update(
                &t,
                &t.human(),
                key,
                IssuePatch {
                    description: Some(text.into()),
                    ..IssuePatch::default()
                },
            )
            .unwrap()
        };

        say(&b, &format!("Needs {} first, not {}.", t.issue, b));
        let found = t.store.issue_mentions(&t.store.id_of(&t.issue)).unwrap();
        assert_eq!(
            (
                found.len(),
                found[0].from.as_str(),
                found[0].comment_id.clone()
            ),
            (1, b.as_str(), None)
        );
        assert!(
            t.store
                .issue_mentions(&t.store.id_of(&b))
                .unwrap()
                .is_empty(),
            "never itself"
        );

        t.run(
            &t.human(),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: c.clone(),
                body: format!("same as {} and {}", t.issue, b),
            },
            T0 + 30,
        )
        .unwrap();
        assert_eq!(
            t.store
                .issue_mentions(&t.store.id_of(&t.issue))
                .unwrap()
                .len(),
            2
        );
        assert!(t
            .store
            .issue_mentions(&t.store.id_of(&t.issue))
            .unwrap()
            .iter()
            .any(|m| m.from == c && m.comment_id.is_some()));

        say(&b, "No keys now");
        let left: Vec<String> = t
            .store
            .issue_mentions(&t.store.id_of(&t.issue))
            .unwrap()
            .into_iter()
            .map(|m| m.from)
            .collect();
        assert_eq!(left, [c]);
    }
}
