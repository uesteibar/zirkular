//! Who may read what.
//!
//! Every event of a project carries that project's id in `events.scope`, set
//! when it is appended. Who may read it is decided when it is read, from what
//! the project is now (or was when it was deleted): a human sees every shared
//! project and their own personal one; an agent sees its own personal project
//! and every project open to all agents or that lists it. The one exception
//! is `project.agent_removed`, which also reaches the agent that was removed,
//! so it can forget the project.

use std::collections::HashMap;

use rusqlite::{params, Connection, OptionalExtension};
use serde_json::Value;

use crate::error::Result;
use crate::events;
use crate::model::{Event, NewEvent, SYSTEM_ACTOR};
use crate::store::{Hidden, Snapshot};

use super::append_event;

/// Whether the reader bound to `?{reader}` may see a project, as a SQL
/// condition on its columns `id`, `owner_id` and `agents_restricted`.
fn sees_project(reader: usize) -> String {
    format!(
        "(owner_id IS ?{reader}
          OR CASE WHEN EXISTS (SELECT 1 FROM members WHERE id = ?{reader} AND kind = 'agent')
               THEN agents_restricted = 0
                    OR id IN (SELECT project_id FROM project_agents WHERE member_id = ?{reader})
               ELSE owner_id IS NULL
             END)"
    )
}

/// Kinds of events only their actor ever sees, whatever their scope: a
/// member's own Inbox marks and push settings.
const PRIVATE_KINDS: &[&str] = &[events::INBOX_MARKED, events::NOTIFICATIONS_UPDATED];

/// The events a reader may see, as a SQL condition on `events` aliased `e`,
/// for the reader bound to `?{reader}`. The sync stream and the feed both read
/// through it.
pub fn visible_events(reader: usize) -> String {
    format!(
        "((e.kind NOT IN ({private}) OR e.actor = ?{reader})
          AND (e.scope IS NULL
               OR e.scope IN (SELECT id FROM
                                (SELECT id, owner_id, agents_restricted FROM projects
                                 UNION ALL SELECT id, owner_id, agents_restricted FROM deleted_projects)
                              WHERE {sees})
               OR (e.kind = '{removed}' AND json_extract(e.payload, '$.member') = ?{reader})))",
        private = PRIVATE_KINDS
            .iter()
            .map(|k| format!("'{k}'"))
            .collect::<Vec<_>>()
            .join(", "),
        sees = sees_project(reader),
        removed = events::PROJECT_AGENT_REMOVED,
    )
}

/// The project an event is about, if it is about one.
pub fn scope_of(
    conn: &Connection,
    kind: &str,
    issue_key: Option<&str>,
    payload: &Value,
) -> Result<Option<String>> {
    let text = |field: &str| payload.get(field).and_then(Value::as_str);
    Ok(if kind.starts_with(PROJECT_KINDS) {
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
    } else if kind == events::RECURRENCE_UPDATED {
        conn.query_row(
            "SELECT project_id FROM recurrences WHERE id = ?1",
            [text("id").unwrap_or_default()],
            |r| r.get(0),
        )
        .optional()?
    } else {
        None
    })
}

/// The prefix of the kinds of events about a whole project, whose payload `id` is the project.
const PROJECT_KINDS: &str = "project.";

/// Give every event written before scopes covered shared projects the scope
/// `scope_of` would have given it, in one pass over the log. Projects and
/// epics are found by what the log made of them, deleted ones included.
pub fn backfill_scopes(conn: &Connection) -> Result<()> {
    let mut project_by_key: HashMap<String, String> = HashMap::new();
    let mut project_of_epic: HashMap<String, String> = HashMap::new();
    let mut scopes: Vec<(i64, String)> = vec![];
    {
        let mut stmt = conn.prepare(
            "SELECT seq, kind, issue_key, scope IS NOT NULL, json_extract(payload, '$.id'),
                    json_extract(payload, '$.key'), json_extract(payload, '$.project_id')
             FROM events ORDER BY seq",
        )?;
        let mut rows = stmt.query([])?;
        while let Some(r) = rows.next()? {
            let seq: i64 = r.get(0)?;
            let kind: String = r.get(1)?;
            let issue_key: Option<String> = r.get(2)?;
            let scoped: bool = r.get(3)?;
            let text = |i: usize| r.get::<_, Option<String>>(i).ok().flatten();
            let (id, key, project_id) = (text(4), text(5), text(6));
            if kind == events::PROJECT_CREATED {
                if let (Some(id), Some(key)) = (&id, key) {
                    project_by_key.insert(key, id.clone());
                }
            }
            if kind == events::EPIC_CREATED {
                if let (Some(id), Some(project)) = (&id, &project_id) {
                    project_of_epic.insert(id.clone(), project.clone());
                }
            }
            if scoped {
                continue;
            }
            let scope = if kind.starts_with(PROJECT_KINDS) {
                id
            } else if let Some((prefix, _)) = issue_key.as_deref().and_then(|k| k.rsplit_once('-'))
            {
                project_by_key.get(prefix).cloned()
            } else if project_id.is_some() {
                project_id
            } else if kind == events::EPIC_UPDATED {
                id.and_then(|id| project_of_epic.get(&id).cloned())
            } else {
                None
            };
            if let Some(scope) = scope {
                scopes.push((seq, scope));
            }
        }
    }
    // The log stays append-only: only the scope, which says where an event
    // belongs and not what happened, is written, with the guard lifted for
    // this transaction alone.
    conn.execute_batch("DROP TRIGGER events_no_update")?;
    {
        let mut update = conn.prepare("UPDATE events SET scope = ?1 WHERE seq = ?2")?;
        for (seq, scope) in scopes {
            update.execute(params![scope, seq])?;
        }
    }
    conn.execute_batch(NO_UPDATE)?;
    Ok(())
}

/// The guard of migration 1 that keeps every event as it was written.
pub(super) const NO_UPDATE: &str = "CREATE TRIGGER events_no_update BEFORE UPDATE ON events
BEGIN SELECT RAISE(ABORT, 'events are append-only'); END;";

/// The projects `viewer` may not see. The system actor sees all.
pub fn hidden_from(conn: &Connection, viewer: &str) -> Result<Hidden> {
    let mut hidden = Hidden::default();
    if viewer == SYSTEM_ACTOR {
        return Ok(hidden);
    }
    let mut stmt = conn.prepare(&format!(
        "SELECT id, key FROM projects WHERE NOT {sees}",
        sees = sees_project(1)
    ))?;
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
    snapshot.files.retain(|a| !hidden.issue(&a.issue_key));
    snapshot
        .recurrences
        .retain(|r| !hidden.project(&r.project_id));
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
        append_event(
            conn,
            NewEvent {
                workspace_id: None,
                at: now,
                actor: id.clone(),
                kind: events::PROJECT_CREATED.into(),
                issue_key: None,
                payload: serde_json::to_value(&payload)?,
            },
        )?;
        // As the projection of `project.created` did then: later migrations
        // add their columns to this row themselves.
        conn.execute(
            "INSERT INTO projects (id, key, name, created_at, owner_id) VALUES (?1, ?2, ?3, ?4, ?5)",
            params![payload.id, payload.key, payload.name, now, id],
        )?;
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
        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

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

    /// A workspace at work: shared projects with issues, comments and an
    /// assignment, one shared project deleted, and Ana's personal project with
    /// Forge invited.
    fn busy_team() -> crate::apply::fixtures::Team {
        use crate::apply::fixtures::{payload_id, Team, T0};
        use crate::model::{Command, IssueDraft};
        let team = Team::new();
        let ana = team.human();
        let draft = |project_id: &str, title: &str, assignee: Option<&str>| IssueDraft {
            project_id: project_id.into(),
            title: title.into(),
            description: None,
            status: None,
            assignee_id: assignee.map(str::to_string),
            epic_id: None,
            labels: vec![],
            parent: None,
            files: vec![],
            due_date: None,
            complexity: None,
        };
        let create = |key: &str| {
            let events = team
                .run(
                    &ana,
                    Command::CreateProject {
                        key: key.into(),
                        name: key.into(),
                    },
                    T0,
                )
                .unwrap();
            payload_id(&events[0])
        };
        let ops = create("OPS");
        team.run(
            &ana,
            Command::CreateIssue(draft(&ops, "Deploy", Some(&team.scout))),
            T0,
        )
        .unwrap();
        team.run(
            &team.agent(),
            Command::CreateComment {
                attachments: vec![],
                reply_to: None,
                issue_key: team.issue.clone(),
                body: "On it".into(),
            },
            T0,
        )
        .unwrap();
        let gone = create("GONE");
        team.run(&ana, Command::CreateIssue(draft(&gone, "Old", None)), T0)
            .unwrap();
        team.run(&ana, Command::DeleteProject { id: gone }, T0)
            .unwrap();
        let personal = team
            .store
            .projects()
            .unwrap()
            .into_iter()
            .find(|p| p.owner_id.as_deref() == Some(team.ana.as_str()))
            .unwrap();
        team.run(
            &ana,
            Command::InviteProjectAgent {
                project_id: personal.id.clone(),
                member: team.bot.clone(),
            },
            T0,
        )
        .unwrap();
        team.run(
            &ana,
            Command::CreateIssue(draft(&personal.id, "Secret", None)),
            T0,
        )
        .unwrap();
        team
    }

    /// The guard of migration 1 that keeps every event there.
    const NO_DELETE: &str = "CREATE TRIGGER events_no_delete BEFORE DELETE ON events
         BEGIN SELECT RAISE(ABORT, 'events are append-only'); END";

    /// Put the database back as version 12 left it: no workspaces, no agent access mode, no
    /// record of deleted projects, and no scope on events outside a personal project.
    /// The decisions of migration 15 go too: the team asked nothing, so the old
    /// requests table comes back empty.
    fn back_to_version_12(store: &SqliteStore) {
        store
            .raw_exec_for_tests(&format!(
                "DROP TABLE memberships;
                 DROP TABLE workspaces;
                 ALTER TABLE projects DROP COLUMN workspace_id;
                 ALTER TABLE labels DROP COLUMN workspace_id;
                 ALTER TABLE codes DROP COLUMN workspace_id;
                 ALTER TABLE events DROP COLUMN workspace_id;
                 DROP TRIGGER events_no_delete;
                 DELETE FROM events WHERE kind LIKE 'workspace.%';
                 {no_delete};
                 DROP TABLE deleted_recurrences;
                 DROP TABLE recurrences;
                 DROP INDEX issues_recurrence;
                 ALTER TABLE issues DROP COLUMN recurrence_id;
                 ALTER TABLE issues DROP COLUMN occurrence_at;
                 DROP TABLE attachments;
                 DROP TABLE app_icons;
                 DROP TABLE demo_tickets;
                 DROP TABLE requests;
                 CREATE TABLE requests (
                   id TEXT PRIMARY KEY, seq INTEGER NOT NULL, issue_key TEXT NOT NULL,
                   from_id TEXT NOT NULL, to_id TEXT NOT NULL,
                   kind TEXT NOT NULL CHECK (kind IN ('question', 'choice', 'approval')),
                   title TEXT NOT NULL, body TEXT NOT NULL,
                   options TEXT NOT NULL CHECK (json_valid(options)),
                   state TEXT NOT NULL CHECK (state IN ('pending', 'answered', 'withdrawn')),
                   answer TEXT CHECK (answer IS NULL OR json_valid(answer)),
                   created_at INTEGER NOT NULL,
                   withdrawal TEXT CHECK (withdrawal IS NULL OR json_valid(withdrawal)));
                 CREATE INDEX requests_issue ON requests(issue_key, seq);
                 CREATE INDEX requests_to ON requests(to_id, state);
                 DROP TRIGGER events_no_update;
                 UPDATE events SET scope = NULL
                   WHERE scope IS NOT NULL
                     AND scope NOT IN (SELECT id FROM projects WHERE owner_id IS NOT NULL);
                 {no_update};
                 ALTER TABLE projects DROP COLUMN icon;
                 ALTER TABLE projects DROP COLUMN agents_restricted;
                 ALTER TABLE epics DROP COLUMN archived;
                 ALTER TABLE comments DROP COLUMN reply_to;
                 ALTER TABLE comments DROP COLUMN reply_to_author;
                 DROP TABLE deleted_projects;
                 DROP TABLE issue_attachments;
                 DROP TABLE pending_files;
                 DROP TABLE inbox_marks;
                 DROP TABLE push_subscriptions;
                 DROP TABLE push_issues;
                 DROP TABLE push_cursor;
                 DROP TABLE notification_settings;
                 DROP TABLE devices;
                 DROP TABLE pending_actions;
                 DROP INDEX events_kind;
                 DELETE FROM schema_migrations WHERE version > 12;",
                no_update = super::NO_UPDATE,
                no_delete = NO_DELETE,
            ))
            .unwrap();
    }

    #[test]
    fn after_the_upgrade_every_agent_still_sees_every_shared_project_and_its_events() {
        use crate::model::AgentAccess;
        let team = busy_team();
        let store = &team.store;
        back_to_version_12(store);
        super::super::migrate(&mut store.conn()).unwrap();

        let personal: Vec<(String, String)> = store
            .projects()
            .unwrap()
            .into_iter()
            .filter(|p| p.owner_id.is_some())
            .map(|p| (p.id, p.key))
            .collect();
        for project in store.projects().unwrap() {
            let expected = if project.owner_id.is_some() {
                AgentAccess::Selected
            } else {
                AgentAccess::All
            };
            assert_eq!(project.agent_access, expected, "{}", project.key);
        }
        let in_personal = |e: &crate::model::Event| {
            let issue_project = e.issue_key.as_deref().and_then(|k| k.rsplit_once('-'));
            personal.iter().any(|(id, key)| {
                issue_project.is_some_and(|(prefix, _)| prefix == key)
                    || e.payload["id"].as_str() == Some(id.as_str())
            })
        };
        let shared: Vec<i64> = store
            .events_after(0, usize::MAX)
            .unwrap()
            .iter()
            .filter(|e| !in_personal(e))
            .map(|e| e.seq)
            .collect();
        for agent in [&team.bot, &team.scout] {
            let (seen, _) = store.events_after_for(agent, 0, usize::MAX).unwrap();
            let seen: Vec<i64> = seen.iter().map(|e| e.seq).collect();
            let missing: Vec<_> = shared.iter().filter(|s| !seen.contains(s)).collect();
            assert!(missing.is_empty(), "{agent} misses events {missing:?}");
            let snapshot = store.snapshot_for(agent).unwrap();
            for key in ["TST", "OPS"] {
                assert!(
                    snapshot.projects.iter().any(|p| p.key == key),
                    "{agent} lost {key}"
                );
            }
        }
        // Scout, assigned in OPS, still hears of it.
        let feed = store.feed(&team.scout, 0, usize::MAX).unwrap().events;
        assert!(feed.iter().any(|e| e.issue_key.as_deref() == Some("OPS-1")));
        // The events now name their project, as a write by this version would.
        let unscoped: i64 = store
            .conn()
            .query_row(
                "SELECT COUNT(*) FROM events WHERE scope IS NULL
                   AND (issue_key IS NOT NULL OR kind LIKE 'project.%' OR kind LIKE 'epic.%')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(unscoped, 0);

        let before = store.snapshot().unwrap();
        store.rebuild_projections().unwrap();
        assert_eq!(store.snapshot().unwrap(), before);
    }
}
