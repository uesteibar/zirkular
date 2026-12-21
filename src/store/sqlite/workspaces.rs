//! Workspaces and who is in them.

use rusqlite::{params, Connection, Row};
use serde::Serialize;

use super::{append_event, scope};
use crate::error::Result;
use crate::events::{self, WorkspaceCreated, WorkspaceMemberAdded, WorkspaceMemberRemoved};
use crate::model::{
    Kind, MemberId, Membership, MyWorkspace, NewEvent, Workspace, WorkspaceRole, SYSTEM_ACTOR,
};
use crate::workspace;

const WORKSPACE_COLUMNS: &str = "id, name, slug, created_at";
const MEMBERSHIP_COLUMNS: &str = "workspace_id, member_id, role, joined_at, ended_at";

fn workspace_from_row(r: &Row) -> rusqlite::Result<Workspace> {
    Ok(Workspace {
        id: r.get(0)?,
        name: r.get(1)?,
        slug: r.get(2)?,
        created_at: r.get(3)?,
    })
}

fn membership_from_row(r: &Row) -> rusqlite::Result<Membership> {
    let role: String = r.get(2)?;
    Ok(Membership {
        workspace_id: r.get(0)?,
        member_id: r.get(1)?,
        role: WorkspaceRole::parse(&role).unwrap_or(WorkspaceRole::Member),
        joined_at: r.get(3)?,
        ended_at: r.get(4)?,
    })
}

/// Every workspace, the oldest first.
pub fn workspaces(conn: &Connection) -> Result<Vec<Workspace>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {WORKSPACE_COLUMNS} FROM workspaces ORDER BY rowid"
    ))?;
    let rows = stmt.query_map([], workspace_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Every membership of a workspace, ended ones included, in the order they joined.
pub fn memberships(conn: &Connection, workspace_id: &str) -> Result<Vec<Membership>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MEMBERSHIP_COLUMNS} FROM memberships WHERE workspace_id = ?1
         ORDER BY joined_at, rowid"
    ))?;
    let rows = stmt.query_map([workspace_id], membership_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The workspaces a member is in now, the oldest first.
pub fn of_member(conn: &Connection, member: &str) -> Result<Vec<MyWorkspace>> {
    let mut stmt = conn.prepare(
        "SELECT w.id, w.slug, w.name, m.role,
                (SELECT json_group_array(member_id) FROM
                   (SELECT o.member_id FROM memberships o
                    WHERE o.workspace_id = w.id AND o.role = 'owner' AND o.ended_at IS NULL
                    ORDER BY o.joined_at, o.rowid))
         FROM workspaces w JOIN memberships m ON m.workspace_id = w.id
         WHERE m.member_id = ?1 AND m.ended_at IS NULL ORDER BY w.rowid",
    )?;
    let rows = stmt.query_map([member], |r| {
        let role: String = r.get(3)?;
        Ok(MyWorkspace {
            id: r.get(0)?,
            slug: r.get(1)?,
            name: r.get(2)?,
            role: WorkspaceRole::parse(&role).unwrap_or(WorkspaceRole::Member),
            owners: serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or_default(),
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Make what is there one workspace, "Zirkular", with everybody in it. The
/// memberships are real events, so the log replays to the same state.
pub fn backfill(conn: &Connection, now: i64) -> Result<()> {
    let created = WorkspaceCreated {
        id: workspace::new_id(),
        name: workspace::FIRST_NAME.into(),
        slug: workspace::FIRST_SLUG.into(),
    };
    // What happened stays as written: only where it happened is added, with
    // the guard lifted for this transaction alone.
    conn.execute_batch("DROP TRIGGER events_no_update")?;
    conn.execute(
        "UPDATE events SET workspace_id = ?1 WHERE kind IN (?2, ?3, ?4)",
        params![
            created.id,
            events::PROJECT_CREATED,
            events::LABEL_CREATED,
            events::INBOX_MARKED
        ],
    )?;
    conn.execute_batch(scope::NO_UPDATE)?;
    for table in ["projects", "deleted_projects", "labels", "codes"] {
        conn.execute(
            &format!("UPDATE {table} SET workspace_id = ?1"),
            [&created.id],
        )?;
    }
    conn.execute(
        "UPDATE codes SET workspace_id = NULL WHERE kind = 'pair'",
        [],
    )?;

    append(conn, now, events::WORKSPACE_CREATED, &created.id, &created)?;
    // Written here and not by the projection, which may know later columns.
    conn.execute(
        "INSERT INTO workspaces (id, name, slug, created_at) VALUES (?1, ?2, ?3, ?4)",
        params![created.id, created.name, created.slug, now],
    )?;

    let members: Vec<(MemberId, String, bool)> = conn
        .prepare("SELECT id, kind, revoked_at IS NULL FROM members ORDER BY created_at, id")?
        .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?
        .collect::<rusqlite::Result<_>>()?;
    let owner = members
        .iter()
        .find(|(_, kind, active)| *active && kind == Kind::Human.as_str())
        .map(|(id, ..)| id.clone());
    for (member, _, active) in members {
        let role = if owner.as_ref() == Some(&member) {
            WorkspaceRole::Owner
        } else {
            WorkspaceRole::Member
        };
        let added = WorkspaceMemberAdded {
            id: created.id.clone(),
            member: member.clone(),
            role,
        };
        append(
            conn,
            now,
            events::WORKSPACE_MEMBER_ADDED,
            &created.id,
            &added,
        )?;
        if !active {
            let removed = WorkspaceMemberRemoved {
                id: created.id.clone(),
                member: member.clone(),
            };
            append(
                conn,
                now,
                events::WORKSPACE_MEMBER_REMOVED,
                &created.id,
                &removed,
            )?;
        }
        conn.execute(
            "INSERT INTO memberships (workspace_id, member_id, role, joined_at, ended_at)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![
                created.id,
                member,
                role.as_str(),
                now,
                (!active).then_some(now)
            ],
        )?;
    }
    Ok(())
}

fn append(
    conn: &Connection,
    at: i64,
    kind: &str,
    workspace_id: &str,
    payload: &impl Serialize,
) -> Result<()> {
    append_event(
        conn,
        NewEvent {
            at,
            actor: SYSTEM_ACTOR.into(),
            kind: kind.into(),
            issue_key: None,
            payload: serde_json::to_value(payload)?,
            workspace_id: Some(workspace_id.into()),
        },
    )?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use rusqlite::{params, Connection};
    use serde_json::{json, Value};

    use super::super::{SqliteStore, MIGRATIONS};
    use crate::store::Store;

    /// The last version without workspaces.
    const BEFORE: i64 = 28;

    /// A database as the version before workspaces left it, empty.
    fn before_workspaces() -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
        )
        .unwrap();
        for (version, sql) in MIGRATIONS.iter().filter(|(v, _)| *v <= BEFORE) {
            conn.execute_batch(sql).unwrap();
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, 0)",
                [version],
            )
            .unwrap();
        }
        conn
    }

    fn event(conn: &Connection, at: i64, actor: &str, kind: &str, scope: Option<&str>, p: &Value) {
        conn.execute(
            "INSERT INTO events (at, actor, kind, payload, scope) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![at, actor, kind, p.to_string(), scope],
        )
        .unwrap();
    }

    fn member(conn: &Connection, at: i64, id: &str, kind: &str, revoked_at: Option<i64>) {
        conn.execute(
            "INSERT INTO members (id, kind, name, short, avatar, created_at, revoked_at)
             VALUES (?1, ?2, ?1, ?1, 'orbit', ?3, ?4)",
            params![id, kind, at, revoked_at],
        )
        .unwrap();
        let joined = json!({ "id": id, "kind": kind, "name": id, "short": id, "avatar": "orbit",
                             "email": null, "role": null });
        event(conn, at, "system", "member.joined", None, &joined);
        if let Some(at) = revoked_at {
            event(
                conn,
                at,
                "system",
                "member.revoked",
                None,
                &json!({ "id": id }),
            );
        }
        project(conn, at, &format!("p_{id}"), id, Some(id));
    }

    fn project(conn: &Connection, at: i64, id: &str, actor: &str, owner: Option<&str>) {
        conn.execute(
            "INSERT INTO projects (id, key, name, created_at, owner_id, agents_restricted)
             VALUES (?1, upper(?1), ?1, ?2, ?3, ?3 IS NOT NULL)",
            params![id, at, owner],
        )
        .unwrap();
        let mut created = json!({ "id": id, "key": id.to_uppercase(), "name": id });
        if let Some(owner) = owner {
            created["owner_id"] = json!(owner);
        }
        event(conn, at, actor, "project.created", Some(id), &created);
    }

    fn rows(conn: &Connection, sql: &str) -> Vec<Vec<String>> {
        let mut stmt = conn.prepare(sql).unwrap();
        let columns = stmt.column_count();
        let rows = stmt
            .query_map([], |r| {
                (0..columns)
                    .map(|i| Ok(format!("{:?}", r.get_ref(i)?)))
                    .collect::<rusqlite::Result<Vec<String>>>()
            })
            .unwrap();
        rows.collect::<rusqlite::Result<_>>().unwrap()
    }

    /// Everything the log makes of workspaces, and of what belongs to one.
    fn projected(conn: &Connection) -> Vec<Vec<Vec<String>>> {
        [
            "SELECT * FROM workspaces ORDER BY id",
            "SELECT * FROM memberships ORDER BY workspace_id, member_id",
            "SELECT id, workspace_id FROM projects ORDER BY id",
            "SELECT id, workspace_id FROM deleted_projects ORDER BY id",
            "SELECT name, workspace_id FROM labels ORDER BY name",
        ]
        .iter()
        .map(|sql| rows(conn, sql))
        .collect()
    }

    fn text(conn: &Connection, sql: &str) -> String {
        conn.query_row(sql, [], |r| r.get(0)).unwrap()
    }

    #[test]
    fn data_from_before_becomes_one_workspace_and_its_log_replays_to_the_same() {
        let conn = before_workspaces();
        member(&conn, 1, "m_gone", "human", Some(9));
        member(&conn, 2, "m_bot", "agent", None);
        member(&conn, 3, "m_ana", "human", None);
        member(&conn, 4, "m_bo", "human", None);
        project(&conn, 5, "p_shared", "m_ana", None);
        project(&conn, 6, "p_deleted", "m_ana", None);
        event(
            &conn,
            7,
            "m_ana",
            "project.deleted",
            Some("p_deleted"),
            &json!({ "id": "p_deleted", "key": "P_DELETED", "name": "p_deleted", "issues": 0 }),
        );
        conn.execute_batch(
            "INSERT INTO deleted_projects (id, owner_id, agents_restricted) VALUES ('p_deleted', NULL, 0);
             DELETE FROM projects WHERE id = 'p_deleted';
             INSERT INTO labels (name, created_at) VALUES ('Bug', 8);
             INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at)
               VALUES ('i', 'invite', 'm_ana', 1, 2), ('p', 'pair', 'm_ana', 1, 2);",
        )
        .unwrap();
        event(
            &conn,
            8,
            "m_ana",
            "label.created",
            None,
            &json!({ "name": "Bug" }),
        );
        event(
            &conn,
            9,
            "m_ana",
            "inbox.marked",
            None,
            &json!({ "marks": [] }),
        );
        let log = "SELECT seq, at, actor, kind, issue_key, payload, scope FROM events ORDER BY seq";
        let before = rows(&conn, log);

        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

        {
            let conn = &store.conn();
            let after = rows(conn, log);
            assert_eq!(after[..before.len()], before[..], "no old event changes");
            assert_eq!(
                after.len() - before.len(),
                1 + 4 + 1,
                "the workspace, a membership each, one ended"
            );
            assert_eq!(
                text(conn, "SELECT name || '/' || slug FROM workspaces"),
                "Zirkular/zirkular"
            );
            assert_eq!(
                text(
                    conn,
                    "SELECT group_concat(member_id || ' ' || role || ' ' || (ended_at IS NULL), ', ')
                     FROM (SELECT * FROM memberships ORDER BY member_id)"
                ),
                "m_ana owner 1, m_bo member 1, m_bot member 1, m_gone member 0"
            );
            let homeless = "SELECT CAST(count(*) AS TEXT) FROM (
                 SELECT workspace_id FROM projects UNION ALL SELECT workspace_id FROM deleted_projects
                 UNION ALL SELECT workspace_id FROM labels
                 UNION ALL SELECT workspace_id FROM codes WHERE kind <> 'pair'
                 UNION ALL SELECT workspace_id FROM events
                   WHERE kind IN ('project.created', 'label.created', 'inbox.marked')
               ) WHERE workspace_id IS NOT (SELECT id FROM workspaces)";
            assert_eq!(text(conn, homeless), "0");
        }

        let live = projected(&store.conn());
        store.rebuild_projections().unwrap();
        assert_eq!(projected(&store.conn()), live);
    }

    #[test]
    fn an_empty_database_gets_the_workspace_too() {
        let store = SqliteStore::open_in_memory().unwrap();
        let conn = &store.conn();
        assert_eq!(text(conn, "SELECT slug FROM workspaces"), "zirkular");
        assert_eq!(rows(conn, "SELECT * FROM memberships").len(), 0);
    }
}
