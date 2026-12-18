//! Who may read what: the personal projects.
//!
//! An event in a personal project carries that project's id in `events.scope`,
//! set once when it is appended. A reader sees an event when its scope is
//! empty, or names a project the reader owns or was invited to. The one
//! exception is `project.agent_removed`, which also reaches the agent that was
//! removed, so it can forget the project.

use rusqlite::{params, Connection, OptionalExtension};
use serde_json::Value;

use crate::error::Result;
use crate::events;
use crate::model::{Event, NewEvent, SYSTEM_ACTOR};
use crate::store::{Hidden, Snapshot};

use super::{append_event, project};

/// The events a reader may see, as a SQL condition on `events` aliased `e`,
/// for the reader bound to `?{reader}`.
pub fn visible_events(reader: usize) -> String {
    format!(
        "(e.scope IS NULL
          OR e.scope IN (SELECT id FROM projects WHERE owner_id = ?{reader}
                         UNION SELECT project_id FROM project_agents WHERE member_id = ?{reader})
          OR (e.kind = '{removed}' AND json_extract(e.payload, '$.member') = ?{reader}))",
        removed = events::PROJECT_AGENT_REMOVED,
    )
}

/// The personal project an event is about, if it is in one.
pub fn scope_of(
    conn: &Connection,
    kind: &str,
    issue_key: Option<&str>,
    payload: &Value,
) -> Result<Option<String>> {
    let text = |field: &str| payload.get(field).and_then(Value::as_str);
    let project_id: Option<String> = if kind == events::PROJECT_CREATED {
        return Ok(text("owner_id").and(text("id")).map(str::to_string));
    } else if kind.starts_with("project.") {
        text("id").map(str::to_string)
    } else if let Some((prefix, _)) = issue_key.and_then(|k| k.rsplit_once('-')) {
        conn.query_row("SELECT id FROM projects WHERE key = ?1", [prefix], |r| {
            r.get(0)
        })
        .optional()?
    } else if let Some(id) = text("project_id") {
        Some(id.to_string())
    } else if kind == events::EPIC_UPDATED {
        conn.query_row(
            "SELECT project_id FROM epics WHERE id = ?1",
            [text("id").unwrap_or_default()],
            |r| r.get(0),
        )
        .optional()?
    } else {
        None
    };
    let Some(id) = project_id else {
        return Ok(None);
    };
    Ok(conn
        .query_row(
            "SELECT id FROM projects WHERE id = ?1 AND owner_id IS NOT NULL",
            [id],
            |r| r.get(0),
        )
        .optional()?)
}

/// The personal projects `viewer` may not see. The system actor sees all.
pub fn hidden_from(conn: &Connection, viewer: &str) -> Result<Hidden> {
    let mut hidden = Hidden::default();
    if viewer == SYSTEM_ACTOR {
        return Ok(hidden);
    }
    let mut stmt = conn.prepare(
        "SELECT id, key FROM projects
         WHERE owner_id IS NOT NULL AND owner_id <> ?1
           AND id NOT IN (SELECT project_id FROM project_agents WHERE member_id = ?1)",
    )?;
    let rows = stmt.query_map([viewer], |r| {
        Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
    })?;
    for row in rows {
        let (id, key) = row?;
        hidden.project_ids.insert(id);
        hidden.project_keys.insert(key);
    }
    Ok(hidden)
}

/// Events after `after` that `viewer` may see, with the cursor to read on from:
/// it passes events the viewer may not see, so the stream never stalls on them.
pub fn events_after_for(
    conn: &Connection,
    viewer: &str,
    after: i64,
    limit: usize,
) -> Result<(Vec<Event>, i64)> {
    let limit = i64::try_from(limit).unwrap_or(i64::MAX);
    let mut stmt = conn.prepare(&format!(
        "SELECT {columns} FROM events e WHERE e.seq > ?1 AND {visible} ORDER BY e.seq LIMIT ?3",
        columns = super::EVENT_COLUMNS,
        visible = visible_events(2),
    ))?;
    let rows = stmt.query_map(params![after, viewer, limit], super::event_from_row)?;
    let events = rows.collect::<rusqlite::Result<Vec<Event>>>()?;
    let next = match events.last() {
        Some(last) if i64::try_from(events.len()).is_ok_and(|n| n >= limit) => last.seq,
        _ => after.max(super::feed::head_seq(conn)?),
    };
    Ok((events, next))
}

/// The read model as `viewer` may see it.
pub fn snapshot_for(conn: &Connection, viewer: &str) -> Result<Snapshot> {
    let mut snapshot = super::feed::snapshot(conn)?;
    let hidden = hidden_from(conn, viewer)?;
    if hidden.is_empty() {
        return Ok(snapshot);
    }
    snapshot.projects.retain(|p| !hidden.project(&p.id));
    snapshot.epics.retain(|e| !hidden.project(&e.project_id));
    snapshot.issues.retain(|i| !hidden.issue(&i.key));
    snapshot.comments.retain(|c| !hidden.issue(&c.issue_key));
    snapshot.requests.retain(|r| !hidden.issue(&r.issue_key));
    // Links stay inside one project, so one end says where both are. A mention
    // crosses projects: it is hidden when either end is.
    snapshot.links.retain(|l| !hidden.issue(&l.from));
    snapshot
        .mentions
        .retain(|m| !hidden.issue(&m.from) && !hidden.issue(&m.to));
    Ok(snapshot)
}

/// Give every member who has none a personal project, as the log would have
/// it had they joined with this version: one `project.created` by the member.
pub fn backfill_personal_projects(conn: &Connection, now: i64) -> Result<()> {
    // Only the columns migration 8 had: the backfill runs before later ones exist.
    let mut stmt = conn.prepare(
        "SELECT id, short FROM members m
         WHERE m.revoked_at IS NULL
           AND NOT EXISTS (SELECT 1 FROM projects p WHERE p.owner_id = m.id)
         ORDER BY m.created_at, m.id",
    )?;
    let members: Vec<(String, String)> = stmt
        .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?
        .collect::<rusqlite::Result<_>>()?;
    for (id, short) in members {
        let payload = crate::personal::project_created(&id, &short, |key| key_used(conn, key));
        let event = append_event(
            conn,
            NewEvent {
                at: now,
                actor: id,
                kind: events::PROJECT_CREATED.into(),
                issue_key: None,
                payload: serde_json::to_value(payload)?,
            },
        )?;
        project::project(conn, &event)?;
    }
    Ok(())
}

fn key_used(conn: &Connection, key: &str) -> bool {
    conn.query_row(
        "SELECT EXISTS (SELECT 1 FROM events WHERE kind = ?1 AND json_extract(payload, '$.key') = ?2)",
        params![events::PROJECT_CREATED, key],
        |r| r.get(0),
    )
    .unwrap_or(true)
}

#[cfg(test)]
mod tests {
    use rusqlite::Connection;

    use super::super::{SqliteStore, MIGRATIONS, PERSONAL_PROJECTS};
    use crate::store::Store;

    /// A database as the version before this one left it, with members in it.
    fn before_personal_projects(members: &[(&str, &str, &str)]) -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
        )
        .unwrap();
        for (version, sql) in MIGRATIONS.iter().filter(|(v, _)| *v < PERSONAL_PROJECTS) {
            conn.execute_batch(sql).unwrap();
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, 0)",
                [version],
            )
            .unwrap();
        }
        for (n, (id, kind, name)) in members.iter().enumerate() {
            let short = name.split(' ').next().unwrap();
            conn.execute(
                "INSERT INTO members (id, kind, name, short, avatar, created_at) VALUES (?1, ?2, ?3, ?4, 'orbit', ?5)",
                rusqlite::params![id, kind, name, short, n as i64],
            )
            .unwrap();
            let payload = serde_json::json!({
                "id": id, "kind": kind, "name": name, "short": short, "avatar": "orbit",
                "email": null, "role": null,
            });
            conn.execute(
                "INSERT INTO events (at, actor, kind, payload) VALUES (?1, 'system', 'member.joined', ?2)",
                rusqlite::params![n as i64, payload.to_string()],
            )
            .unwrap();
        }
        conn
    }

    #[test]
    fn members_who_were_here_before_get_a_personal_project_and_the_log_replays_to_the_same() {
        let conn = before_personal_projects(&[
            ("m_a", "human", "Ana Maria"),
            ("m_b", "agent", "Ana"),
            ("m_c", "agent", "Forge"),
        ]);
        // A second start finds the version recorded and adds nothing.
        let mut conn = conn;
        super::super::migrate(&mut conn).unwrap();
        let store = SqliteStore::init(conn).unwrap();

        let projects = store.projects().unwrap();
        let mut owned: Vec<_> = projects
            .iter()
            .map(|p| (p.owner_id.clone().unwrap(), p.name.clone(), p.key.clone()))
            .collect();
        owned.sort();
        assert_eq!(
            owned,
            [
                ("m_a".into(), "Ana".into(), "ANA".into()),
                ("m_b".into(), "Ana".into(), "ANA2".into()),
                ("m_c".into(), "Forge".into(), "FORGE".into()),
            ]
        );
        // The projects are in the log, written by their owners, so a rebuild keeps them.
        store.rebuild_projections().unwrap();
        assert_eq!(store.projects().unwrap(), projects);
        assert_eq!(projects.len(), 3);
    }
}
