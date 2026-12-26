//! A member's Inbox: the issues where someone else mentioned them or answered
//! them, read from the log, with the read and archive marks they set.

use std::collections::HashMap;

use rusqlite::{params, Connection};
use serde_json::Value;

use crate::error::Result;
use crate::events;
use crate::model::{InboxRow, IssueId, Notification, NotificationKind};
use crate::store::Viewer;

/// The text field whose new mentions notify.
const DESCRIPTION: &str = "description";

/// The viewer's rows, newest first. A notification is a comment by someone
/// else that mentions them or answers one of their comments, or a description
/// someone else settled that newly mentions them. Only issues that exist and
/// that they can see count.
pub fn rows(conn: &Connection, viewer: Viewer) -> Result<Vec<InboxRow>> {
    rows_on(conn, viewer, None)
}

/// [`rows`], on one issue only when `issue` names one.
pub fn rows_on(
    conn: &Connection,
    viewer: Viewer,
    issue: Option<&IssueId>,
) -> Result<Vec<InboxRow>> {
    let hidden = super::scope::hidden_in(conn, viewer)?;
    let member = viewer.member;
    let marks = marks(conn, member)?;
    let mut stmt = conn.prepare(
        "SELECT e.seq, e.at, e.actor, e.kind, e.issue_id, e.payload, i.description
         FROM events e JOIN issues i ON i.id = e.issue_id
         WHERE e.actor != ?1
           AND ((e.kind = ?2
                 AND (json_extract(e.payload, '$.reply_to_author') = ?1
                      OR EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') WHERE value = ?1)))
             OR (e.kind = ?3
                 AND json_extract(e.payload, '$.field') = ?4
                 AND EXISTS (SELECT 1 FROM json_each(e.payload, '$.mentions') WHERE value = ?1)))
           AND (?5 IS NULL OR e.issue_id = ?5)
         ORDER BY e.seq",
    )?;
    let found = stmt.query_map(
        params![
            member,
            events::COMMENT_CREATED,
            events::ISSUE_TEXT_SETTLED,
            DESCRIPTION,
            issue
        ],
        |r| {
            Ok((
                r.get::<_, i64>(0)?,
                r.get::<_, i64>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, String>(3)?,
                r.get::<_, IssueId>(4)?,
                r.get::<_, String>(5)?,
                r.get::<_, String>(6)?,
            ))
        },
    )?;
    let mut rows: Vec<InboxRow> = vec![];
    for row in found {
        let (seq, at, actor, kind, issue_id, payload, description) = row?;
        let (read_through, archived_through) = marks.get(&issue_id).copied().unwrap_or_default();
        if hidden.issue(&issue_id) || seq <= archived_through {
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
        match rows.iter_mut().find(|r| r.issue_id == issue_id) {
            Some(row) => {
                row.latest = notification.clone();
                row.text = text;
                row.notifications.push(notification);
            }
            None => rows.push(InboxRow {
                issue_key: issue_id.key().to_string(),
                issue_id,
                latest: notification.clone(),
                text,
                count: 0,
                unread: false,
                read_through,
                archived_through,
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

/// `member`'s marks by issue: `(read_through, archived_through)`.
fn marks(conn: &Connection, member: &str) -> Result<HashMap<IssueId, (i64, i64)>> {
    let mut stmt = conn.prepare(
        "SELECT issue_id, read_through, archived_through FROM inbox_marks WHERE member_id = ?1",
    )?;
    let rows = stmt.query_map([member], |r| Ok((r.get(0)?, (r.get(1)?, r.get(2)?))))?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::{payload_id, Team, T0};
    use crate::apply::SETTLE_MS;
    use crate::events;
    use crate::model::{
        Actor, AgentAccess, Command, Event, InboxMark, InboxRow, IssueDraft, IssuePatch,
        NotificationKind,
    };
    use crate::store::Store;

    /// Long enough after a save for its run to settle.
    const QUIET: i64 = SETTLE_MS + 1;

    fn mention(id: &str) -> String {
        format!("@{{{id}}}")
    }

    fn comment(team: &Team, by: &str, body: &str, reply_to: Option<&str>, now: i64) -> String {
        let events = team
            .run(
                &Actor::Member(by.into()),
                Command::CreateComment {
                    idempotency_key: None,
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

    fn marks(key: &str, read_through: i64, archived_through: i64) -> InboxMark {
        InboxMark::asked(key, read_through, archived_through)
    }

    fn set(team: &Team, member: &str, marks: Vec<InboxMark>, now: i64) -> Vec<Event> {
        team.run(
            &Actor::Member(member.into()),
            Command::MarkInbox { marks },
            now,
        )
        .unwrap()
    }

    fn second_issue(team: &Team) -> String {
        let project_id = team.project().id;
        let draft = IssueDraft {
            project_id,
            title: "Second".into(),
            ..IssueDraft::default()
        };
        let events = team
            .run(&team.human(), Command::CreateIssue(draft), T0)
            .unwrap();
        events[0].issue_key.clone().unwrap()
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

        let project_id = team.project().id;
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

    #[test]
    fn reading_clears_unread_and_marking_unread_brings_it_back() {
        let team = Team::new();
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
        let newest = inbox(&team, &team.ana)[0].latest.seq;

        set(
            &team,
            &team.ana,
            vec![marks(&team.issue, newest, 0)],
            T0 + 2,
        );
        let row = &inbox(&team, &team.ana)[0];
        assert_eq!((row.unread, row.read_through), (false, newest));

        set(
            &team,
            &team.ana,
            vec![marks(&team.issue, newest - 1, 0)],
            T0 + 3,
        );
        assert!(inbox(&team, &team.ana)[0].unread);
    }

    #[test]
    fn archiving_hides_the_row_until_a_new_notification_brings_it_back_unread() {
        let team = Team::new();
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 2);
        let newest = inbox(&team, &team.ana)[0].latest.seq;
        set(
            &team,
            &team.ana,
            vec![marks(&team.issue, newest, newest)],
            T0 + 3,
        );
        assert!(inbox(&team, &team.ana).is_empty());

        let id = comment(&team, &team.bo, &mention(&team.ana), None, T0 + 4);

        let rows = inbox(&team, &team.ana);
        assert_eq!(rows.len(), 1);
        assert_eq!((rows[0].unread, rows[0].count), (true, 1));
        assert_eq!(rows[0].archived_through, newest);
        assert_eq!(rows[0].latest.comment_id.as_deref(), Some(id.as_str()));
    }

    #[test]
    fn a_bulk_mark_and_its_undo_are_one_event_each() {
        let team = Team::new();
        let other = second_issue(&team);
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
        team.run(
            &Actor::Member(team.bo.clone()),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: other.clone(),
                body: mention(&team.ana),
            },
            T0 + 2,
        )
        .unwrap();
        let before = inbox(&team, &team.ana);
        let all_read: Vec<_> = before
            .iter()
            .map(|r| marks(&r.issue_key, r.latest.seq, r.archived_through))
            .collect();

        let done = set(&team, &team.ana, all_read, T0 + 3);
        assert_eq!(done.len(), 1);
        assert_eq!(done[0].kind, events::INBOX_MARKED);
        assert!(inbox(&team, &team.ana).iter().all(|r| !r.unread));

        let undo: Vec<_> = before
            .iter()
            .map(|r| marks(&r.issue_key, r.read_through, r.archived_through))
            .collect();
        assert_eq!(set(&team, &team.ana, undo, T0 + 4).len(), 1);
        assert_eq!(inbox(&team, &team.ana), before);
    }

    #[test]
    fn marks_are_per_member() {
        let team = Team::new();
        let both = format!("{} {}", mention(&team.ana), mention(&team.bo));
        comment(&team, &team.scout, &both, None, T0 + 1);
        let newest = inbox(&team, &team.ana)[0].latest.seq;

        set(
            &team,
            &team.ana,
            vec![marks(&team.issue, newest, newest)],
            T0 + 2,
        );

        assert!(inbox(&team, &team.ana).is_empty());
        assert!(inbox(&team, &team.bo)[0].unread);
    }

    #[test]
    fn an_archived_issue_stays_archived_through_a_delete_and_restore() {
        let team = Team::new();
        comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
        let newest = inbox(&team, &team.ana)[0].latest.seq;
        set(
            &team,
            &team.ana,
            vec![marks(&team.issue, newest, newest)],
            T0 + 2,
        );
        let key = team.issue.clone();

        team.run(
            &team.human(),
            Command::DeleteIssue { key: key.clone() },
            T0 + 3,
        )
        .unwrap();
        team.run(&team.human(), Command::RestoreIssue { key }, T0 + 4)
            .unwrap();

        assert!(inbox(&team, &team.ana).is_empty());
    }

    mod privacy {
        use super::*;

        /// Ana and the agent Forge both work on the issue; Ana marks it.
        fn marked(team: &Team) -> Event {
            comment(team, &team.bot, &mention(&team.ana), None, T0 + 1);
            comment(team, &team.ana, &mention(&team.bot), None, T0 + 2);
            let newest = inbox(team, &team.ana)[0].latest.seq;
            set(team, &team.ana, vec![marks(&team.issue, newest, 0)], T0 + 3).remove(0)
        }

        #[test]
        fn the_actors_own_sync_stream_carries_their_marks() {
            let team = Team::new();
            let event = marked(&team);

            let (events, _) = team.store.events_after_for(&team.ana, 0, 1000).unwrap();

            assert!(events.contains(&event));
        }

        #[test]
        fn marks_change_no_ones_snapshot() {
            let team = Team::new();
            comment(&team, &team.bo, &mention(&team.ana), None, T0 + 1);
            let before = |team: &Team| {
                [&team.ana, &team.bo, &team.bot].map(|m| {
                    let mut s = team.store.snapshot_for(m).unwrap();
                    s.seq = 0;
                    s
                })
            };
            let was = before(&team);

            let newest = inbox(&team, &team.ana)[0].latest.seq;
            set(
                &team,
                &team.ana,
                vec![marks(&team.issue, newest, newest)],
                T0 + 2,
            );

            assert_eq!(before(&team), was);
        }
    }
}
