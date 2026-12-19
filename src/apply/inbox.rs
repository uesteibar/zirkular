//! A member's read and archive marks on the issues of their Inbox.

use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, InboxMarked};
use crate::model::InboxMark;
use crate::store::Tx;

/// One event for the whole list, so a bulk action and its Undo are one write
/// each. Marks name notifications already in the log: a mark past its head
/// would hide notifications that have not happened yet.
pub(super) fn mark(tx: &mut dyn Tx, who: &Who, now: i64, marks: &[InboxMark]) -> Result<Decision> {
    who.require_human()?;
    if marks.is_empty() {
        return Err(Error::Invalid(
            "marks is empty: give at least one {issue_key, read_through, archived_through}".into(),
        ));
    }
    let head = tx.head_seq()?;
    let mut checked: Vec<InboxMark> = Vec::with_capacity(marks.len());
    for m in marks {
        let key = &m.issue_key;
        for (field, seq) in [
            ("read_through", m.read_through),
            ("archived_through", m.archived_through),
        ] {
            if seq < 0 {
                return Err(Error::Invalid(format!(
                    "{field} of {key} is {seq}: a mark is the seq of a notification, or 0 for none"
                )));
            }
            if seq > head {
                return Err(Error::Invalid(format!(
                    "{field} of {key} is {seq}, past the newest event ({head}): a mark can only \
                     cover notifications already in the log"
                )));
            }
        }
        let issue = tx.issue(key)?.ok_or_else(|| {
            Error::NotFound(format!(
                "issue {key} not found: marks take the key of an issue you can see"
            ))
        })?;
        if checked.iter().any(|c| c.issue_key == issue.key) {
            return Err(Error::Invalid(format!(
                "{key} is in marks twice: give each issue once"
            )));
        }
        checked.push(InboxMark {
            issue_key: issue.key,
            ..m.clone()
        });
    }
    let payload = InboxMarked { marks: checked };
    Ok(Decision {
        events: vec![who.event(now, events::INBOX_MARKED, &payload)?],
        ..Decision::default()
    })
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{Team, T0};
    use crate::model::{Actor, Command, InboxMark, IssueDraft};
    use crate::store::Store;

    fn mark(key: &str, read_through: i64, archived_through: i64) -> InboxMark {
        InboxMark {
            issue_key: key.into(),
            read_through,
            archived_through,
        }
    }

    fn refused(team: &Team, actor: &Actor, marks: Vec<InboxMark>) -> &'static str {
        team.refused(actor, Command::MarkInbox { marks }, T0 + 1)
    }

    /// An issue in Bo's personal project, which Ana cannot see.
    fn bos_own_issue(team: &Team) -> String {
        let project = team
            .store
            .projects()
            .unwrap()
            .into_iter()
            .find(|p| p.owner_id.as_deref() == Some(team.bo.as_str()))
            .unwrap();
        let draft = IssueDraft {
            project_id: project.id,
            title: "Mine".into(),
            ..IssueDraft::default()
        };
        let events = team
            .run(
                &Actor::Member(team.bo.clone()),
                Command::CreateIssue(draft),
                T0,
            )
            .unwrap();
        events[0].issue_key.clone().unwrap()
    }

    #[test]
    fn marks_that_cannot_be_set_are_refused_with_a_reason() {
        let team = Team::new();
        let head = team.store.head_seq().unwrap();
        let ana = team.human();
        let issue = team.issue.as_str();

        assert_eq!(refused(&team, &ana, vec![]), "invalid");
        assert_eq!(refused(&team, &ana, vec![mark(issue, -1, 0)]), "invalid");
        assert_eq!(refused(&team, &ana, vec![mark(issue, 0, -1)]), "invalid");
        assert_eq!(
            refused(&team, &ana, vec![mark(issue, head + 1, 0)]),
            "invalid"
        );
        assert_eq!(
            refused(&team, &ana, vec![mark(issue, 0, head + 1)]),
            "invalid"
        );
        let twice = vec![mark(issue, 0, 0), mark(issue, head, head)];
        assert_eq!(refused(&team, &ana, twice), "invalid");
        assert_eq!(
            refused(&team, &ana, vec![mark("TST-99", 0, 0)]),
            "not_found"
        );
    }

    #[test]
    fn an_issue_the_member_cannot_see_is_refused_as_unknown() {
        let team = Team::new();
        let hidden = bos_own_issue(&team);

        let err = team
            .run(
                &team.human(),
                Command::MarkInbox {
                    marks: vec![mark(&hidden, 0, 0)],
                },
                T0 + 1,
            )
            .unwrap_err();

        assert_eq!(err.code(), "not_found");
        assert!(err.message().contains(&hidden));
    }

    #[test]
    fn an_agent_has_no_inbox_to_mark() {
        let team = Team::new();
        let marks = vec![mark(&team.issue, 0, 0)];

        assert_eq!(refused(&team, &team.agent(), marks), "human_only");
    }
}
