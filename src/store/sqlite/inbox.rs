//! A member's Inbox: the issues where someone else mentioned them or answered
//! them, read from the log, with the read and archive marks they set.

use rusqlite::{params, Connection};
use serde_json::Value;

use crate::error::Result;
use crate::events;
use crate::model::{InboxRow, Notification, NotificationKind};

/// The text field whose new mentions notify.
const DESCRIPTION: &str = "description";

/// `member`'s rows, newest first. A notification is a comment by someone else
/// that mentions `member` or answers one of their comments, or a description
/// someone else settled that newly mentions them. Only issues that exist and
/// that `member` can see count.
pub fn rows(conn: &Connection, member: &str) -> Result<Vec<InboxRow>> {
    let hidden = super::scope::hidden_from(conn, member)?;
    let mut stmt = conn.prepare(
        "SELECT e.seq, e.at, e.actor, e.kind, e.issue_key, e.payload, i.description
         FROM events e JOIN issues i ON i.key = e.issue_key
         WHERE e.actor != ?1
           AND ((e.kind = ?2
                 AND (json_extract(e.payload, '$.reply_to_author') = ?1
                      OR EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') WHERE value = ?1)))
             OR (e.kind = ?3
                 AND json_extract(e.payload, '$.field') = ?4
                 AND EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') WHERE value = ?1)))
         ORDER BY e.seq",
    )?;
    let found = stmt.query_map(
        params![
            member,
            events::COMMENT_CREATED,
            events::ISSUE_TEXT_SETTLED,
            DESCRIPTION
        ],
        |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, i64>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, String>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, String>(6)?,
            ))
        },
    )?;
    let mut rows: Vec<InboxRow> = vec![];
    for row in found {
        let (seq, at, actor, kind, issue_key, payload, description) = row?;
        if hidden.issue(&issue_key) {
            continue;
        }
        let payload: Value = serde_json::from_str(&payload)?;
        let text = |field: &str| payload[field].as_str().map(str::to_string);
        let (kind, comment_id, text) = if kind == events::COMMENT_CREATED {
            let reply = payload["reply_to_author"].as_str() == Some(member);
            let kind = if reply {
                NotificationKind::Reply
            } else {
                NotificationKind::Mention
            };
            (kind, text("id"), text("body").unwrap_or_default())
        } else {
            (NotificationKind::Description, None, description)
        };
        let notification = Notification {
            seq,
            at,
            actor,
            kind,
            comment_id,
        };
        match rows.iter_mut().find(|r| r.issue_key == issue_key) {
            Some(row) => {
                row.latest = notification.clone();
                row.text = text;
                row.notifications.push(notification);
            }
            None => rows.push(InboxRow {
                issue_key,
                latest: notification.clone(),
                text,
                count: 0,
                unread: false,
                read_through: 0,
                archived_through: 0,
                notifications: vec![notification],
            }),
        }
    }
    for row in &mut rows {
        row.count = row.notifications.len();
        row.unread = row.latest.seq > row.read_through;
    }
    rows.sort_by_key(|r| std::cmp::Reverse(r.latest.seq));
    Ok(rows)
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::{payload_id, Team, T0};
    use crate::model::{Actor, AgentAccess, Command, InboxRow, IssuePatch, NotificationKind};
    use crate::store::Store;

    /// Long enough after a save for its run to settle.
    const QUIET: i64 = 2 * 60 * 1000;

    fn mention(id: &str) -> String {
        format!("@{{{id}}}")
    }

    fn comment(team: &Team, by: &str, body: &str, reply_to: Option<&str>, now: i64) -> String {
        let events = team
            .run(
                &Actor::Member(by.into()),
                Command::CreateComment {
                    attachments: vec![],
                    reply_to: reply_to.map(str::to_string),
                    issue_key: team.issue.clone(),
                    body: body.into(),
                },
                now,
            )
            .unwrap();
        payload_id(&events[0])
    }

    fn describe(team: &Team, by: &str, text: &str, now: i64) {
        let patch = IssuePatch {
            description: Some(text.into()),
            ..IssuePatch::default()
        };
        let key = team.issue.clone();
        team.run(
            &Actor::Member(by.into()),
            Command::UpdateIssue { key, patch },
            now,
        )
        .unwrap();
        team.run(&Actor::System, Command::SettleText, now + QUIET)
            .unwrap();
    }

    fn inbox(team: &Team, member: &str) -> Vec<InboxRow> {
        team.store.inbox(member).unwrap()
    }

    #[test]
    fn a_comment_that_mentions_a_member_brings_the_issue_to_their_inbox() {
        let team = Team::new();
        let body = format!("Can you look, {}?", mention(&team.ana));
        let id = comment(&team, &team.bo, &body, None, T0 + 1);

        let rows = inbox(&team, &team.ana);

        assert_eq!(rows.len(), 1);
        let row = &rows[0];
        assert_eq!(row.issue_key, team.issue);
        assert_eq!(row.latest.kind, NotificationKind::Mention);
        assert_eq!(row.latest.actor, team.bo);
        assert_eq!(row.latest.at, T0 + 1);
        assert_eq!(row.latest.comment_id.as_deref(), Some(id.as_str()));
        assert_eq!(row.text, body);
        assert_eq!((row.count, row.unread), (1, true));
        assert_eq!((row.read_through, row.archived_through), (0, 0));
        assert_eq!(row.notifications, vec![row.latest.clone()]);
        assert!(inbox(&team, &team.bo).is_empty());
    }

    #[test]
    fn a_reply_is_one_notification_even_when_it_also_mentions() {
        let team = Team::new();
        let original = comment(&team, &team.ana, "A plan", None, T0 + 1);
        comment(&team, &team.bo, "Agreed", Some(&original), T0 + 2);
        let both = format!("And {}, one more thing", mention(&team.ana));
        comment(&team, &team.bo, &both, Some(&original), T0 + 3);

        let rows = inbox(&team, &team.ana);

        assert_eq!(rows.len(), 1);
        let kinds: Vec<_> = rows[0].notifications.iter().map(|n| n.kind).collect();
        assert_eq!(
            kinds,
            vec![NotificationKind::Reply, NotificationKind::Reply]
        );
        assert_eq!((rows[0].count, rows[0].text.as_str()), (2, both.as_str()));
    }

    #[test]
    fn a_description_that_newly_mentions_a_member_reaches_them() {
        let team = Team::new();
        let text = format!("Owner: {}", mention(&team.ana));
        describe(&team, &team.bo, &text, T0 + 1);

        let rows = inbox(&team, &team.ana);

        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].latest.kind, NotificationKind::Description);
        assert_eq!(rows[0].latest.actor, team.bo);
        assert_eq!(rows[0].latest.comment_id, None);
        assert_eq!(rows[0].text, text);
    }

    #[test]
    fn a_members_own_comments_and_descriptions_never_reach_their_inbox() {
        let team = Team::new();
        let original = comment(&team, &team.ana, &mention(&team.ana), None, T0 + 1);
        comment(&team, &team.ana, "Me again", Some(&original), T0 + 2);
        describe(&team, &team.ana, &mention(&team.ana), T0 + 3);
        comment(&team, &team.bo, "No mention here", None, T0 + 4);

        assert!(inbox(&team, &team.ana).is_empty());
    }

    #[test]
    fn an_issue_the_member_can_no_longer_see_leaves_their_inbox() {
        let team = Team::new();
        comment(&team, &team.ana, &mention(&team.bot), None, T0 + 1);
        assert_eq!(inbox(&team, &team.bot).len(), 1);

        let project_id = team.store.project_by_key("TST").unwrap().unwrap().id;
        team.run(
            &team.human(),
            Command::SetProjectAgentAccess {
                project_id,
                access: AgentAccess::Selected,
                agents: vec![team.scout.clone()],
            },
            T0 + 2,
        )
        .unwrap();

        assert!(inbox(&team, &team.bot).is_empty());
    }

    #[test]
    fn a_deleted_issue_leaves_the_inbox_and_its_restore_brings_it_back() {
        let team = Team::new();
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
        let key = team.issue.clone();

        team.run(
            &team.human(),
            Command::DeleteIssue { key: key.clone() },
            T0 + 2,
        )
        .unwrap();
        assert!(inbox(&team, &team.ana).is_empty());

        team.run(&team.human(), Command::RestoreIssue { key }, T0 + 3)
            .unwrap();
        assert_eq!(inbox(&team, &team.ana).len(), 1);
    }
}
