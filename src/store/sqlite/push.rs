//! Push subscriptions (law 28): where each human's pushes go. Kept beside the
//! log like devices and sessions, which they belong to.

use rusqlite::{params, Connection, OptionalExtension, Row};

use crate::error::Result;
use crate::model::{
    IssueId, MemberId, NewPushSubscription, NotificationKind, NotificationSettings, OpenItem,
    OpenItemKind, PushIssue, PushSubscription, RequestState, Status,
};
use crate::store::Viewer;

const COLUMNS: &str =
    "p.id, p.member_id, p.endpoint, p.p256dh, p.auth, p.device_id, p.name, p.created_at";

fn from_row(r: &Row) -> rusqlite::Result<PushSubscription> {
    Ok(PushSubscription {
        id: r.get(0)?,
        member_id: r.get(1)?,
        endpoint: r.get(2)?,
        p256dh: r.get(3)?,
        auth: r.get(4)?,
        device_id: r.get(5)?,
        name: r.get(6)?,
        created_at: r.get(7)?,
    })
}

fn by_endpoint(conn: &Connection, endpoint: &str) -> Result<PushSubscription> {
    Ok(conn.query_row(
        &format!("SELECT {COLUMNS} FROM push_subscriptions p WHERE p.endpoint = ?1"),
        [endpoint],
        from_row,
    )?)
}

/// The device's row keeps its id and time while the endpoint stays the same;
/// a new endpoint is a new subscription.
pub fn put_for_device(
    conn: &Connection,
    member_id: &str,
    device_id: &str,
    sub: &NewPushSubscription,
    now: i64,
) -> Result<PushSubscription> {
    let kept: Option<String> = conn
        .query_row(
            "SELECT id FROM push_subscriptions WHERE device_id = ?1 AND endpoint = ?2",
            params![device_id, sub.endpoint],
            |r| r.get(0),
        )
        .optional()?;
    match kept {
        Some(id) => {
            conn.execute(
                "UPDATE push_subscriptions SET p256dh = ?2, auth = ?3 WHERE id = ?1",
                params![id, sub.p256dh, sub.auth],
            )?;
        }
        None => {
            conn.execute(
                "DELETE FROM push_subscriptions WHERE device_id = ?1 OR endpoint = ?2",
                params![device_id, sub.endpoint],
            )?;
            conn.execute(
                "INSERT INTO push_subscriptions
                   (id, member_id, endpoint, p256dh, auth, device_id, created_at)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                params![
                    format!(
                        "{}{}",
                        crate::push::DEVICE_PUSH_ID_PREFIX,
                        crate::auth::random_hex(6)
                    ),
                    member_id,
                    sub.endpoint,
                    sub.p256dh,
                    sub.auth,
                    device_id,
                    now
                ],
            )?;
        }
    }
    by_endpoint(conn, &sub.endpoint)
}

pub fn put_for_browser(
    conn: &Connection,
    id: &str,
    member_id: &str,
    session_hash: &str,
    sub: &NewPushSubscription,
    name: &str,
    now: i64,
) -> Result<PushSubscription> {
    conn.execute(
        "INSERT INTO push_subscriptions
           (id, member_id, endpoint, p256dh, auth, session_hash, name, created_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT (endpoint) DO UPDATE SET
           member_id = excluded.member_id, p256dh = excluded.p256dh, auth = excluded.auth,
           device_id = NULL, session_hash = excluded.session_hash, name = excluded.name",
        params![
            id,
            member_id,
            sub.endpoint,
            sub.p256dh,
            sub.auth,
            session_hash,
            name,
            now
        ],
    )?;
    by_endpoint(conn, &sub.endpoint)
}

pub fn delete_for_device(conn: &Connection, device_id: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions WHERE device_id = ?1",
        [device_id],
    )?;
    Ok(())
}

pub fn delete_for_browser(conn: &Connection, member_id: &str, endpoint: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions
         WHERE member_id = ?1 AND endpoint = ?2 AND session_hash IS NOT NULL",
        params![member_id, endpoint],
    )?;
    Ok(())
}

pub fn delete_for_member(conn: &Connection, member_id: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM push_subscriptions WHERE member_id = ?1",
        [member_id],
    )?;
    Ok(())
}

pub fn delete(conn: &Connection, id: &str) -> Result<()> {
    conn.execute("DELETE FROM push_subscriptions WHERE id = ?1", [id])?;
    Ok(())
}

pub fn live(conn: &Connection, member_id: &str, now: i64) -> Result<Vec<PushSubscription>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {COLUMNS} FROM push_subscriptions p
         LEFT JOIN devices d ON d.id = p.device_id
         LEFT JOIN sessions s ON s.secret_hash = p.session_hash
         WHERE p.member_id = ?1
           AND (d.revoked_at IS NULL AND d.id IS NOT NULL OR s.expires_at > ?2)
         ORDER BY p.created_at, p.id"
    ))?;
    let rows = stmt.query_map(params![member_id, now], from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn settings(conn: &Connection, member_id: &str) -> Result<NotificationSettings> {
    let saved: Option<String> = conn
        .query_row(
            "SELECT settings FROM notification_settings WHERE member_id = ?1",
            [member_id],
            |r| r.get(0),
        )
        .optional()?;
    Ok(match saved {
        Some(json) => serde_json::from_str(&json)?,
        None => NotificationSettings::default(),
    })
}

/// Pending requests to `member` and their unread Inbox notifications on
/// `issue`, as far as `through`, oldest first.
pub fn open_items(
    conn: &Connection,
    member: &str,
    issue: &IssueId,
    through: i64,
) -> Result<Vec<OpenItem>> {
    if super::scope::hidden_in(conn, Viewer::everywhere(member))?.issue(issue) {
        return Ok(vec![]);
    }
    let mut stmt = conn.prepare(
        "SELECT seq, id, from_id, title FROM requests
         WHERE to_id = ?1 AND issue_id = ?2 AND state = ?3 AND seq <= ?4",
    )?;
    let requests = stmt.query_map(
        params![member, issue, RequestState::Pending.as_str(), through],
        |r| {
            Ok(OpenItem {
                seq: r.get(0)?,
                kind: OpenItemKind::Request(r.get(1)?),
                actor: r.get(2)?,
                text: r.get(3)?,
            })
        },
    )?;
    let mut items = requests.collect::<rusqlite::Result<Vec<_>>>()?;
    for row in super::inbox::rows_on(conn, Viewer::everywhere(member), Some(issue))? {
        for n in row.notifications {
            if n.seq <= row.read_through || n.seq > through {
                continue;
            }
            let text = match &n.comment_id {
                Some(id) => conn
                    .query_row("SELECT body FROM comments WHERE id = ?1", [id], |r| {
                        r.get(0)
                    })
                    .optional()?
                    .unwrap_or_default(),
                None if n.kind == NotificationKind::Description => row.text.clone(),
                None => String::new(),
            };
            items.push(OpenItem {
                seq: n.seq,
                kind: OpenItemKind::Notification(n.kind),
                actor: n.actor,
                text,
            });
        }
    }
    items.sort_by_key(|item| item.seq);
    Ok(items)
}

pub fn cursor(conn: &Connection) -> Result<i64> {
    Ok(conn.query_row("SELECT seq FROM push_cursor WHERE id = 1", [], |r| r.get(0))?)
}

pub fn looked_at(conn: &Connection) -> Result<i64> {
    Ok(
        conn.query_row("SELECT looked_at FROM push_cursor WHERE id = 1", [], |r| {
            r.get(0)
        })?,
    )
}

/// Who each issue due in the window is assigned to. The window alone picks the
/// index, so the lookup stays small however many issues are assigned.
pub fn due_between(
    conn: &Connection,
    after: i64,
    through: i64,
) -> Result<Vec<(MemberId, IssueId)>> {
    let mut stmt = conn.prepare_cached(
        "SELECT assignee_id, id FROM issues WHERE due_at > ?1 AND due_at <= ?2 ORDER BY due_at",
    )?;
    let rows = stmt.query_map([after, through], |r| {
        Ok((r.get::<_, Option<MemberId>>(0)?, r.get(1)?))
    })?;
    let rows = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(rows
        .into_iter()
        .filter_map(|(assignee, issue)| Some((assignee?, issue)))
        .collect())
}

pub fn reminder_due(conn: &Connection, member: &str, issue: &IssueId) -> Result<Option<i64>> {
    if super::scope::hidden_in(conn, Viewer::everywhere(member))?.issue(issue) {
        return Ok(None);
    }
    Ok(conn
        .query_row(
            "SELECT due_at FROM issues
             WHERE id = ?1 AND assignee_id = ?2 AND due_at IS NOT NULL AND status NOT IN (?3, ?4)",
            params![
                issue,
                member,
                Status::Done.as_str(),
                Status::Canceled.as_str()
            ],
            |r| r.get(0),
        )
        .optional()?)
}

const ISSUE_COLUMNS: &str =
    "member_id, issue_id, count, newest_seq, due, showing, shown_at, shown_seq, \
     shown_count, shown_workspace, stale, reminder_at";

fn issue_from_row(r: &Row) -> rusqlite::Result<PushIssue> {
    Ok(PushIssue {
        member_id: r.get(0)?,
        issue_id: r.get(1)?,
        count: r.get(2)?,
        newest_seq: r.get(3)?,
        due: r.get(4)?,
        showing: r.get(5)?,
        shown_at: r.get(6)?,
        shown_seq: r.get(7)?,
        shown_count: r.get(8)?,
        shown_workspace: r.get(9)?,
        stale: r.get(10)?,
        reminder_at: r.get(11)?,
    })
}

pub fn issue(conn: &Connection, member: &str, issue: &IssueId) -> Result<Option<PushIssue>> {
    Ok(conn
        .query_row(
            &format!(
                "SELECT {ISSUE_COLUMNS} FROM push_issues WHERE member_id = ?1 AND issue_id = ?2"
            ),
            params![member, issue],
            issue_from_row,
        )
        .optional()?)
}

pub fn issues_of(conn: &Connection, member: &str) -> Result<Vec<PushIssue>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {ISSUE_COLUMNS} FROM push_issues WHERE member_id = ?1 ORDER BY issue_id"
    ))?;
    let rows = stmt.query_map(params![member], issue_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn open_issues(conn: &Connection) -> Result<Vec<PushIssue>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {ISSUE_COLUMNS} FROM push_issues WHERE count > 0 ORDER BY member_id, issue_id"
    ))?;
    let rows = stmt.query_map([], issue_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// A row that has nothing open and shows nothing is only kept for the time
/// of its last `show`, which decides whether the next one alerts.
pub fn save(conn: &Connection, rows: &[PushIssue], cursor: i64, looked_at: i64) -> Result<()> {
    for row in rows {
        conn.execute(
            &format!(
                "INSERT INTO push_issues
                   (member_id, issue_key, issue_id, count, newest_seq, due, showing, shown_at,
                    shown_seq, shown_count, shown_workspace, stale, reminder_at)
                 VALUES (?1, {}, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
                 ON CONFLICT (member_id, issue_id) DO UPDATE SET
                   count = excluded.count, newest_seq = excluded.newest_seq,
                   due = excluded.due, showing = excluded.showing, shown_at = excluded.shown_at,
                   shown_seq = excluded.shown_seq, shown_count = excluded.shown_count,
                   shown_workspace = excluded.shown_workspace, stale = excluded.stale,
                   reminder_at = excluded.reminder_at",
                super::project::key_once("push_issues")
            ),
            params![
                row.member_id,
                row.issue_id.key(),
                row.issue_id,
                row.count,
                row.newest_seq,
                row.due,
                row.showing,
                row.shown_at,
                row.shown_seq,
                row.shown_count,
                row.shown_workspace,
                row.stale,
                row.reminder_at
            ],
        )?;
    }
    // Unchanged values write no page: an idle pass leaves the file alone.
    conn.execute(
        "UPDATE push_cursor SET seq = ?1, looked_at = ?2 WHERE id = 1",
        [cursor, looked_at],
    )?;
    Ok(())
}

#[cfg(test)]
mod shown_migration_tests {
    use crate::store::sqlite::{migrate, SqliteStore};

    const SHOWN_VERSION: i64 = 35;

    #[test]
    fn what_is_up_at_an_upgrade_is_right_unless_its_newest_item_was_never_shown() {
        let mut conn = SqliteStore::before_version(SHOWN_VERSION);
        // `right` shows its newest item, `behind` does not, and `down` shows
        // nothing. The last one's project is deleted.
        conn.execute_batch(
            "INSERT INTO workspaces (id, name, slug, created_at) VALUES ('w_h', 'Home', 'home', 1);
             INSERT INTO projects (id, key, name, created_at, workspace_id)
               VALUES ('p_1', 'ONE', 'One', 1, 'w_h');
             INSERT INTO deleted_projects (id, owner_id, agents_restricted, workspace_id)
               VALUES ('p_2', NULL, 0, 'w_h');
             INSERT INTO push_issues (member_id, issue_key, issue_id, count, newest_seq, due,
               showing, shown_at, shown_seq)
             VALUES ('m_1', 'ONE-1', 'p_1/ONE-1', 2, 7, 0, 1, 5, 7),
                    ('m_1', 'ONE-2', 'p_1/ONE-2', 1, 3, 0, 1, 5, 4),
                    ('m_1', 'TWO-1', 'p_2/TWO-1', 1, 9, 0, 0, 5, 8);",
        )
        .unwrap();

        migrate(&mut conn).unwrap();

        let rows = super::issues_of(&conn, "m_1").unwrap();
        let got: Vec<(u32, &str, bool)> = rows
            .iter()
            .map(|r| (r.shown_count, &*r.shown_workspace, r.stale))
            .collect();
        assert_eq!(
            got,
            [(2, "home", false), (1, "home", true), (1, "home", false)]
        );
    }
}

#[cfg(test)]
mod due_migration_tests {
    use crate::push::notify::step;
    use crate::push::payload::Message;
    use crate::store::sqlite::{migrate, SqliteStore};

    const DUE_VERSION: i64 = 38;
    /// Due times long past and far off, in 2020 and 2100.
    const PAST: i64 = 1_600_000_000_000;
    const TO_COME: i64 = 4_100_000_000_000;

    #[test]
    fn an_upgrade_rings_only_the_due_times_still_to_come() {
        let mut conn = SqliteStore::before_version(DUE_VERSION);
        conn.execute_batch(&format!(
            "INSERT INTO members (id, kind, name, short, avatar, created_at)
               VALUES ('m_1', 'human', 'Ana', 'A', 'a', 1);
             INSERT INTO workspaces (id, name, slug, created_at) VALUES ('w_h', 'Home', 'home', 1);
             INSERT INTO memberships (workspace_id, member_id, role, joined_at)
               VALUES ('w_h', 'm_1', 'owner', 1);
             INSERT INTO projects (id, key, name, created_at, workspace_id)
               VALUES ('p_1', 'ONE', 'One', 1, 'w_h');
             INSERT INTO issues (key, project_id, number, title, description, status, assignee_id,
               rank, creator_id, created_at, updated_at, due_date, due_time, due_tz, due_at)
             VALUES ('ONE-1', 'p_1', 1, 'Past', '', 'todo', 'm_1', 'a', 'm_1', 1, 1,
                       '2020-09-13', '12:26', 'UTC', {PAST}),
                    ('ONE-2', 'p_1', 2, 'To come', '', 'todo', 'm_1', 'b', 'm_1', 1, 1,
                       '2099-12-03', '04:26', 'UTC', {TO_COME});"
        ))
        .unwrap();

        migrate(&mut conn).unwrap();
        let store = SqliteStore {
            conn: std::sync::Mutex::new(conn),
            files: super::super::Files::memory(),
        };

        assert_eq!(step(&store, crate::now_ms(), 0).unwrap(), []);
        let rang: Vec<String> = step(&store, TO_COME, 0)
            .unwrap()
            .into_iter()
            .map(|out| match out.message {
                Message::Show(show) => show.title,
                Message::Clear { .. } => String::new(),
            })
            .collect();
        assert_eq!(rang, ["To come"]);
    }

    #[test]
    fn settings_saved_before_due_times_read_as_on() {
        let mut conn = SqliteStore::before_version(DUE_VERSION);
        conn.execute_batch(
            r#"INSERT INTO notification_settings (member_id, settings) VALUES ('m_1',
                 '{"requests":false,"mentions":true,"replies":true,"quiet":{"enabled":false,
                   "from":"22:00","to":"08:00","weekend":false,"tz":"Europe/Madrid"}}');"#,
        )
        .unwrap();

        migrate(&mut conn).unwrap();

        let settings = super::settings(&conn, "m_1").unwrap();
        assert_eq!((settings.requests, settings.due), (false, true));
    }
}
