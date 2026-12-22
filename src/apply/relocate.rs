//! Moving an issue to another project of its workspace (law 37).

use std::collections::BTreeMap;

use super::tracker::{self, LaneTops};
use super::{Decision, Who};
use crate::error::Result;
use crate::events::{self, IssueMoved, IssueSlice};
use crate::model::{IssueId, Project};
use crate::store::Tx;

pub(super) fn move_to_project(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    key: &str,
    project: &str,
) -> Result<Decision> {
    let issue = tracker::find_issue(tx, who, key)?;
    let target = tracker::named_project(tx, who, project)?;
    let slice = tracker::unclaimed_slice(tx, &issue.id())?.ok_or_else(|| tracker::no_issue(key))?;
    let new_key = format!("{}-{}", target.key, target.next_number);
    let keys = BTreeMap::from([(issue.key.clone(), new_key.clone())]);
    let rank = LaneTops::default().next(tx, &target.id, issue.status)?;
    let payload = IssueMoved {
        from: issue.key.clone(),
        root: issue.key.clone(),
        slice: arriving(slice, &target, &keys, target.next_number, rank, now),
    };
    let id = IssueId::new(&target.id, &new_key);
    Ok(Decision {
        events: vec![
            tracker::deleted_event(tx, who, now, &issue)?,
            who.event_on(now, events::ISSUE_MOVED, Some(&id), &payload)?,
        ],
        ..Decision::default()
    })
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
    use crate::model::{Block, Command, Comment, IssueDraft, Status};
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
                patch: crate::model::IssuePatch {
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

    #[allow(dead_code)]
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
