//! Who may read what.
//!
//! Every event of a project carries that project's id in `events.scope`, set
//! when it is appended, and an event of a workspace that no project says
//! carries its `workspace_id`. Who may read it is decided when it is read,
//! from what the project and the memberships are now (or what the project was
//! when it was deleted). A reader sees nothing outside the workspaces they are
//! in. Inside them, a human sees every shared project and their own personal
//! one; an agent sees every project open to all agents or that lists it, and
//! the personal one it still has from before agents had none. A personal project whose owner left is seen by
//! nobody. Four events also reach whoever they put out, so that they can
//! forget what they had: `project.agent_removed`, while they are still in the
//! workspace, `project.transferred`, for the humans of the workspace the
//! project left, `workspace.member_removed` and `workspace.deleted`.

use std::collections::{HashMap, HashSet};

use rusqlite::{params, Connection, OptionalExtension, ToSql};
use serde_json::Value;

use crate::error::Result;
use crate::events::{self, MEMBER_KINDS, PROJECT_KINDS};
use crate::model::{Event, IssueId, Member, NewEvent, SYSTEM_ACTOR};
use crate::placed::Places;
use crate::store::{Feed, Hidden, Snapshot, Viewer};

use super::append_event;

/// Where a query binds its reader: the member, and the one workspace they
/// narrow to (null for all of theirs).
#[derive(Clone, Copy)]
pub struct Reader {
    pub member: usize,
    pub workspace: usize,
}

impl Reader {
    /// The workspaces the reader reads: those they are in now.
    fn mine(self) -> String {
        let Reader { member, workspace } = self;
        format!(
            "(SELECT mine.workspace_id FROM memberships mine
              WHERE mine.member_id = ?{member} AND mine.ended_at IS NULL
                AND (?{workspace} IS NULL OR mine.workspace_id = ?{workspace}))"
        )
    }

    /// Whether the reader may see a project, as a SQL condition on its columns
    /// `id`, `owner_id`, `agents_restricted` and `workspace_id`.
    fn sees_project(self) -> String {
        let member = self.member;
        format!(
            "(workspace_id IN {mine}
              AND (owner_id IS NULL
                   OR (workspace_id, owner_id) IN
                      (SELECT m.workspace_id, m.member_id FROM memberships m WHERE m.ended_at IS NULL))
              AND (owner_id IS ?{member}
                   OR CASE WHEN EXISTS (SELECT 1 FROM members WHERE id = ?{member} AND kind = 'agent')
                        THEN agents_restricted = 0
                             OR id IN (SELECT project_id FROM project_agents WHERE member_id = ?{member})
                        ELSE owner_id IS NULL
                      END))",
            mine = self.mine()
        )
    }

    /// Themself, and who is or was in one of their workspaces. A SQL list of ids.
    fn sharing_a_workspace(self) -> String {
        format!(
            "(SELECT ?{member} UNION ALL
              SELECT known.member_id FROM memberships known WHERE known.workspace_id IN {mine})",
            member = self.member,
            mine = self.mine()
        )
    }

    /// The members the reader knows of: those above, and the people a project
    /// they see brought from another workspace. A SQL list of ids.
    fn known_members(self) -> String {
        format!(
            "(SELECT * FROM {sharing} UNION ALL
              SELECT brought.member_id FROM project_people brought
              WHERE brought.project_id IN (SELECT id FROM {ALL_PROJECTS} WHERE {sees}))",
            sharing = self.sharing_a_workspace(),
            sees = self.sees_project()
        )
    }
}

/// Every project, a deleted one as it was, with what says who may see it.
const ALL_PROJECTS: &str = "(SELECT id, owner_id, agents_restricted, workspace_id FROM projects
  UNION ALL SELECT id, owner_id, agents_restricted, workspace_id FROM deleted_projects)";

/// The workspace the project of an event `e` is in now, as a SQL value.
fn workspace_now() -> String {
    format!("(SELECT p.workspace_id FROM {ALL_PROJECTS} p WHERE p.id = e.scope)")
}

/// The workspace the project of an event `e` was in at the event (the one it
/// left, for a transfer): what the next transfer left, else where it is now.
fn workspace_then() -> String {
    format!(
        "COALESCE((SELECT json_extract(t.payload, '$.from') FROM events t
                   WHERE t.kind = '{transferred}' AND t.scope = e.scope AND t.seq >= e.seq
                   ORDER BY t.seq LIMIT 1),
                  {now})",
        transferred = events::PROJECT_TRANSFERRED,
        now = workspace_now()
    )
}

/// Kinds of events only their actor ever sees, whatever their scope: a
/// member's own Inbox marks and push settings.
const PRIVATE_KINDS: &[&str] = &[events::INBOX_MARKED, events::NOTIFICATIONS_UPDATED];

/// The events a reader may see, as a SQL condition on `events` aliased `e`.
/// The sync stream and the feed both read through it.
pub fn visible_events(reader: Reader) -> String {
    let Reader { member, workspace } = reader;
    format!(
        "(((e.kind NOT IN ({private}) OR e.actor = ?{member})
           AND CASE
                 WHEN e.scope IS NOT NULL THEN
                   e.scope IN (SELECT id FROM {ALL_PROJECTS} WHERE {sees})
                 WHEN e.workspace_id IS NOT NULL THEN e.workspace_id IN {mine}
                 WHEN e.kind LIKE '{MEMBER_KINDS}%' THEN json_extract(e.payload, '$.id') IN {known}
                 ELSE e.actor = ?{member}
               END)
          OR (e.kind = '{agent_removed}' AND json_extract(e.payload, '$.member') = ?{member}
              AND {then} IN {mine})
          OR (e.kind = '{transferred}' AND {then} IN {mine}
              AND EXISTS (SELECT 1 FROM members WHERE id = ?{member} AND kind = 'human'))
          OR ((e.kind = '{member_removed}' AND json_extract(e.payload, '$.member') = ?{member}
               OR e.kind = '{deleted}' AND {had_a_seat})
              AND (?{workspace} IS NULL OR e.workspace_id = ?{workspace})))",
        private = PRIVATE_KINDS
            .iter()
            .map(|k| format!("'{k}'"))
            .collect::<Vec<_>>()
            .join(", "),
        sees = reader.sees_project(),
        mine = reader.mine(),
        known = reader.sharing_a_workspace(),
        then = workspace_then(),
        agent_removed = events::PROJECT_AGENT_REMOVED,
        transferred = events::PROJECT_TRANSFERRED,
        member_removed = events::WORKSPACE_MEMBER_REMOVED,
        deleted = events::WORKSPACE_DELETED,
        had_a_seat = had_a_seat(member),
    )
}

/// Whether the member bound at `member` was in the workspace that the event
/// `e` deletes or restores, as a SQL condition.
pub fn had_a_seat(member: usize) -> String {
    format!(
        "EXISTS (SELECT 1 FROM json_each(e.payload, '$.members') seat
                 WHERE json_extract(seat.value, '$.member') = ?{member})"
    )
}

/// `EVENT_COLUMNS` of `events` aliased `e`: the workspace is said for every
/// event that has one. An event of a project is where the project is now, or,
/// for a `reader` who is not there, where it was at the event: they are not
/// told where it went.
pub fn placed_event_columns(reader: Option<Reader>) -> String {
    let now = workspace_now();
    let of_project = match reader {
        None => now,
        Some(reader) => format!(
            "CASE WHEN {now} IN {mine} THEN {now} ELSE {then} END",
            mine = reader.mine(),
            then = workspace_then()
        ),
    };
    super::EVENT_COLUMNS.replace(
        "workspace_id",
        &format!("CASE WHEN e.scope IS NULL THEN e.workspace_id ELSE {of_project} END"),
    )
}

/// The project an event is about, if it is about one.
pub fn scope_of(
    conn: &Connection,
    kind: &str,
    issue: Option<&IssueId>,
    payload: &Value,
) -> Result<Option<String>> {
    let text = |field: &str| payload.get(field).and_then(Value::as_str);
    Ok(if kind.starts_with(PROJECT_KINDS) {
        text("id").map(str::to_string)
    } else if let Some(issue) = issue {
        Some(issue.project().to_string())
    } else if let Some(id) = text("project_id") {
        Some(id.to_string())
    } else if let Some(table) = updated_table(kind) {
        conn.query_row(
            &format!("SELECT project_id FROM {table} WHERE id = ?1"),
            [text("id").unwrap_or_default()],
            |r| r.get(0),
        )
        .optional()?
    } else {
        None
    })
}

/// The table that says which project an update without one is about.
fn updated_table(kind: &str) -> Option<&'static str> {
    match kind {
        events::EPIC_UPDATED => Some("epics"),
        events::RECURRENCE_UPDATED => Some("recurrences"),
        events::VIEW_UPDATED => Some("views"),
        _ => None,
    }
}

/// The scope of an old event, from its `(id, project_id)` and from the projects,
/// epics and views the log made before it.
fn scope_from_log(
    kind: &str,
    issue_key: Option<&str>,
    (id, project_id): (Option<String>, Option<String>),
    project_by_key: &HashMap<String, String>,
    project_of: &HashMap<String, String>,
) -> Option<String> {
    if kind.starts_with(PROJECT_KINDS) {
        id
    } else if let Some((prefix, _)) = issue_key.and_then(|k| k.rsplit_once('-')) {
        project_by_key.get(prefix).cloned()
    } else if project_id.is_some() {
        project_id
    } else if kind == events::EPIC_UPDATED || kind == events::VIEW_UPDATED {
        id.and_then(|id| project_of.get(&id).cloned())
    } else {
        None
    }
}

/// Give every event written before scopes covered shared projects the scope
/// `scope_of` would have given it, in one pass over the log. Projects and
/// epics and views are found by what the log made of them, deleted ones included.
pub fn backfill_scopes(conn: &Connection) -> Result<()> {
    let mut project_by_key: HashMap<String, String> = HashMap::new();
    let mut project_of: HashMap<String, String> = HashMap::new();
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
            if kind == events::EPIC_CREATED || kind == events::VIEW_CREATED {
                if let (Some(id), Some(project)) = (&id, &project_id) {
                    project_of.insert(id.clone(), project.clone());
                }
            }
            if scoped {
                continue;
            }
            let scope = scope_from_log(
                &kind,
                issue_key.as_deref(),
                (id, project_id),
                &project_by_key,
                &project_of,
            );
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

/// What `viewer` may not see. The system actor sees every member and, unless
/// narrowed to a workspace, every project.
pub fn hidden_in(conn: &Connection, viewer: Viewer) -> Result<Hidden> {
    let system = viewer.member == SYSTEM_ACTOR;
    let reader = Reader {
        member: 1,
        workspace: 2,
    };
    let sees = if system {
        "(?1 IS NOT NULL AND (?2 IS NULL OR workspace_id = ?2))".to_string()
    } else {
        reader.sees_project()
    };
    let who = params![viewer.member, viewer.workspace];
    let mut hidden = Hidden::default();
    // Not `NOT`: with no workspace the condition is null, and that hides too.
    let mut stmt = conn.prepare(&format!(
        "SELECT id FROM {ALL_PROJECTS} WHERE {sees} IS NOT TRUE"
    ))?;
    let mut rows = stmt.query(who)?;
    while let Some(row) = rows.next()? {
        hidden.project_ids.insert(row.get(0)?);
    }
    if !system {
        let mut stmt = conn.prepare(&format!(
            "SELECT id FROM members WHERE id NOT IN {known}",
            known = reader.known_members()
        ))?;
        let mut rows = stmt.query(who)?;
        while let Some(row) = rows.next()? {
            hidden.member_ids.insert(row.get(0)?);
        }
    }
    Ok(hidden)
}

/// The members `viewer` knows of, in the order they joined the instance. To
/// them, whoever left every workspace the two shared is gone since that day,
/// and whoever they know only by a project from elsewhere since it came, and
/// without an email.
pub fn members_in(conn: &Connection, viewer: Viewer) -> Result<Vec<Member>> {
    let reader = Reader {
        member: 1,
        workspace: 2,
    };
    let mut stmt = conn.prepare(&format!(
        "SELECT {columns},
                (SELECT CASE WHEN SUM(m.ended_at IS NULL) = 0 THEN MAX(m.ended_at) END
                 FROM memberships m WHERE m.member_id = members.id AND m.workspace_id IN {mine}),
                CASE WHEN id NOT IN {sharing} THEN
                  (SELECT MAX(at) FROM project_people brought WHERE brought.member_id = members.id)
                END
         FROM members WHERE id IN {known} ORDER BY created_at, id",
        columns = super::MEMBER_COLUMNS,
        mine = reader.mine(),
        sharing = reader.sharing_a_workspace(),
        known = reader.known_members(),
    ))?;
    let left = super::MEMBER_COLUMNS.split(", ").count();
    let rows = stmt.query_map(params![viewer.member, viewer.workspace], |r| {
        let mut member = super::member_from_row(r)?;
        let brought: Option<i64> = r.get(left + 1)?;
        if brought.is_some() {
            member.email = None;
        }
        member.revoked_at = member.revoked_at.or(r.get(left)?).or(brought);
        Ok(member)
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn places(conn: &Connection) -> Result<Places> {
    let map = |sql: &str| -> Result<HashMap<String, String>> {
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    };
    Ok(Places {
        slugs: map("SELECT id, slug FROM workspaces")?,
        projects: map(&format!(
            "SELECT id, workspace_id FROM {ALL_PROJECTS} WHERE workspace_id IS NOT NULL"
        ))?,
    })
}

/// Written events, with the workspace `placed_event_columns` gives them.
pub fn events_as_read(conn: &Connection, mut events: Vec<Event>) -> Result<Vec<Event>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {} FROM events e WHERE e.seq = ?1",
        placed_event_columns(None)
    ))?;
    for event in &mut events {
        *event = stmt.query_row([event.seq], super::event_from_row)?;
    }
    Ok(events)
}

/// The workspace of a project, a deleted one included.
pub fn workspace_of_project(conn: &Connection, id: &str) -> Result<Option<String>> {
    Ok(conn
        .query_row(
            &format!("SELECT workspace_id FROM {ALL_PROJECTS} WHERE id = ?1"),
            [id],
            |r| r.get(0),
        )
        .optional()?)
}

/// Events after `after` that `viewer` may see, with the cursor to read on from:
/// it passes events the viewer may not see, so the stream never stalls on them.
pub fn events_after_in(
    conn: &Connection,
    viewer: Viewer,
    after: i64,
    limit: usize,
) -> Result<(Vec<Event>, i64)> {
    page_of_events(conn, viewer, None, after, limit)
}

/// The events of one project that `viewer` may see, their own included, with
/// the cursor to read on from. The caller refuses a project they may not see.
pub fn project_feed(
    conn: &Connection,
    viewer: Viewer,
    project_id: &str,
    after: i64,
    limit: usize,
) -> Result<Feed> {
    let (events, next) = page_of_events(conn, viewer, Some(project_id), after, limit)?;
    Ok(Feed { events, next })
}

/// One page of the log as `viewer` may see it, of one project or of all of it.
fn page_of_events(
    conn: &Connection,
    viewer: Viewer,
    project_id: Option<&str>,
    after: i64,
    limit: usize,
) -> Result<(Vec<Event>, i64)> {
    let limit = i64::try_from(limit).unwrap_or(i64::MAX);
    let reader = Reader {
        member: 2,
        workspace: 4,
    };
    // Said only when there is one, so the index on `scope` serves it.
    let of_project = project_id.map_or("", |_| "AND e.scope = ?5");
    let mut stmt = conn.prepare(&format!(
        "SELECT {columns} FROM events e WHERE e.seq > ?1 {of_project} AND {visible}
         ORDER BY e.seq LIMIT ?3",
        columns = placed_event_columns(Some(reader)),
        visible = visible_events(reader),
    ))?;
    let mut values: Vec<&dyn ToSql> = vec![&after, &viewer.member, &limit, &viewer.workspace];
    if let Some(id) = &project_id {
        values.push(id);
    }
    let rows = stmt.query_map(values.as_slice(), super::event_from_row)?;
    let events = rows.collect::<rusqlite::Result<Vec<Event>>>()?;
    let next = match events.last() {
        Some(last) if i64::try_from(events.len()).is_ok_and(|n| n >= limit) => last.seq,
        _ => after.max(super::feed::head_seq(conn)?),
    };
    Ok((events, next))
}

/// The read model as `viewer` may see it.
pub fn snapshot_in(conn: &Connection, viewer: Viewer) -> Result<Snapshot> {
    let mut snapshot = super::feed::snapshot(conn)?;
    let hidden = hidden_in(conn, viewer)?;
    snapshot.workspaces = super::workspaces::of_member(conn, viewer.member)?;
    if let Some(only) = viewer.workspace {
        snapshot.workspaces.retain(|w| w.id == only);
    }
    let mine = |id: &str| snapshot.workspaces.iter().any(|w| w.id == id);
    snapshot.workspace_labels.retain(|l| mine(&l.workspace_id));
    snapshot.labels = snapshot
        .workspace_labels
        .iter()
        .map(|l| l.name.clone())
        .collect();
    snapshot.members = members_in(conn, viewer)?;
    let (hidden_projects, projects): (Vec<_>, Vec<_>) = std::mem::take(&mut snapshot.projects)
        .into_iter()
        .partition(|p| hidden.project(&p.id));
    snapshot.projects = projects;
    snapshot.epics.retain(|e| !hidden.project(&e.project_id));
    snapshot.views.retain(|v| !hidden.project(&v.project_id));
    snapshot.issues.retain(|i| !hidden.project(&i.project_id));
    snapshot.comments.retain(|c| !hidden.issue(&c.issue_id));
    snapshot.requests.retain(|r| !hidden.issue(&r.issue_id));
    snapshot.files.retain(|a| !hidden.issue(&a.issue_id));
    snapshot
        .recurrences
        .retain(|r| !hidden.project(&r.project_id));
    // Links stay inside one project, so one end says where both are. A mention
    // crosses projects: it is hidden when either end is. A key no project has
    // yet stays, for a client that sees the project made later.
    snapshot.links.retain(|l| !hidden.project(&l.project_id));
    // What is left of `projects` is what the viewer sees.
    let place: HashMap<&str, &str> = snapshot
        .projects
        .iter()
        .map(|p| (p.id.as_str(), p.workspace_id.as_str()))
        .collect();
    let hidden_keys: HashSet<(&str, &str)> = hidden_projects
        .iter()
        .map(|p| (p.workspace_id.as_str(), p.key.as_str()))
        .collect();
    snapshot.mentions.retain(|m| {
        let to = m.to.rsplit_once('-').map(|(project, _)| project);
        match (place.get(m.from_id.project()), to) {
            (Some(workspace), Some(project)) => !hidden_keys.contains(&(*workspace, project)),
            _ => false,
        }
    });
    Ok(snapshot)
}

/// Give every member who has none a personal project, as the log would have
/// it had they joined then: one `project.created` by the member. Agents too,
/// as it was; the start of the server deletes theirs (`agent_projects`).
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
                issue: None,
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
    use crate::apply::apply;
    use crate::model::{Actor, Command};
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
    fn humans_who_were_here_before_get_a_personal_project_and_the_log_replays_to_the_same() {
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
        // The migration made one for the agents too; the start deleted those.
        assert_eq!(owned, [("m_a".into(), "Ana".into(), "ANA".into())]);
        // The projects are in the log, written by their owners, so a rebuild keeps them.
        store.rebuild_projections().unwrap();
        assert_eq!(store.projects().unwrap(), projects);
        assert_eq!(projects.len(), 1);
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
            note: None,
            assignee_id: assignee.map(str::to_string),
            epic_id: None,
            labels: vec![],
            parent: None,
            files: vec![],
            due_date: None,
            due_time: None,
            due_tz: None,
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
                idempotency_key: None,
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

    /// The team's database as version 12 left it: no workspaces, no agent access mode, no
    /// record of deleted projects, and no scope on events outside a personal project.
    /// Only the columns both versions have are copied. The team asked nothing, so
    /// requests, whose table has another shape there, stay empty.
    fn back_to_version_12(store: &SqliteStore) -> Connection {
        let old = SqliteStore::before_version(13);
        let new = store.conn();
        let names = |conn: &Connection, sql: &str| -> Vec<String> {
            let mut stmt = conn.prepare(sql).unwrap();
            let names = stmt.query_map([], |r| r.get(0)).unwrap();
            names.map(|n| n.unwrap()).collect()
        };
        let tables = names(
            &old,
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'
               AND name NOT IN ('schema_migrations', 'requests')",
        );
        for table in tables {
            let columns = format!("SELECT name FROM pragma_table_info('{table}')");
            let kept = names(&new, &columns);
            let mut shared = names(&old, &columns);
            shared.retain(|c| kept.contains(c));
            let list = shared.join(", ");
            let holes = vec!["?"; shared.len()].join(", ");
            let mut rows = new.prepare(&format!("SELECT {list} FROM {table}")).unwrap();
            let mut rows = rows.query([]).unwrap();
            while let Some(row) = rows.next().unwrap() {
                let values: Vec<rusqlite::types::Value> =
                    (0..shared.len()).map(|i| row.get(i).unwrap()).collect();
                old.execute(
                    &format!("INSERT INTO {table} ({list}) VALUES ({holes})"),
                    rusqlite::params_from_iter(values),
                )
                .unwrap();
            }
        }
        old.execute_batch(&format!(
            "DROP TRIGGER events_no_delete;
             DELETE FROM events WHERE kind LIKE 'workspace.%';
             DROP TRIGGER events_no_update;
             UPDATE events SET scope = NULL
               WHERE scope NOT IN (SELECT id FROM projects WHERE owner_id IS NOT NULL);
             {no_update};
             CREATE TRIGGER events_no_delete BEFORE DELETE ON events
               BEGIN SELECT RAISE(ABORT, 'events are append-only'); END;",
            no_update = super::NO_UPDATE,
        ))
        .unwrap();
        old
    }

    #[test]
    fn the_backfill_scopes_an_update_by_what_the_log_made_before_it() {
        use crate::apply::fixtures::payload_id;
        let team = busy_team();
        let store = &team.store;
        let ana = team.human();
        let project = store.projects().unwrap().into_iter();
        let project = project.map(|p| (p.key, p.id)).find(|(k, _)| k == "TST");
        let project = project.unwrap().1;
        let run = |command| apply(store, &ana, command).unwrap();
        let first = |command| run(command).remove(0);
        let epic = payload_id(&first(Command::CreateEpic {
            project_id: project.clone(),
            name: "Launch".into(),
            description: None,
        }));
        run(Command::UpdateEpic {
            id: epic,
            name: Some("Ship".into()),
            description: None,
            archived: None,
        });
        let view = payload_id(&first(Command::CreateView {
            project_id: project.clone(),
            name: "Mine".into(),
            filters: vec![],
            display: Default::default(),
        }));
        run(Command::UpdateView {
            id: view,
            name: Some("Ours".into()),
            filters: None,
            display: None,
            before: None,
            after: None,
        });

        let conn = store.conn();
        let scopes = || -> Vec<(String, Option<String>)> {
            let mut stmt = conn
                .prepare(
                    "SELECT kind, scope FROM events
                     WHERE kind LIKE 'epic.%' OR kind LIKE 'view.%' ORDER BY seq",
                )
                .unwrap();
            let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)));
            rows.unwrap().map(|r| r.unwrap()).collect()
        };
        let written = scopes();
        assert_eq!(written.len(), 4);
        assert!(written.iter().all(|(_, s)| s.as_ref() == Some(&project)));
        conn.execute_batch(&format!(
            "DROP TRIGGER events_no_update; UPDATE events SET scope = NULL; {};",
            super::NO_UPDATE
        ))
        .unwrap();
        super::backfill_scopes(&conn).unwrap();
        assert_eq!(scopes(), written);
    }

    #[test]
    fn after_the_upgrade_every_agent_still_sees_every_shared_project_and_its_events() {
        use crate::model::AgentAccess;
        let team = busy_team();
        let mut conn = back_to_version_12(&team.store);
        super::super::migrate(&mut conn).unwrap();
        let store = &SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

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
                   AND (issue_key IS NOT NULL OR kind LIKE 'project.%' OR kind LIKE 'epic.%' OR kind LIKE 'view.%')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(unscoped, 0);

        let before = store.snapshot().unwrap();
        store.rebuild_projections().unwrap();
        assert_eq!(store.snapshot().unwrap(), before);
    }

    /// A binary from before workspaces, put back by a rollback, makes projects
    /// that say no workspace.
    #[test]
    fn a_project_of_no_workspace_is_hidden_from_everybody() {
        let store = SqliteStore::open_in_memory().unwrap();
        let join = Command::JoinAgent {
            name: "Bot".into(),
            avatar: "orbit".into(),
            avatar_image: None,
        };
        let joined = apply(&store, &Actor::System, join).unwrap();
        let bot = joined[0].payload["id"].as_str().unwrap();
        let create = Command::CreateProject {
            key: "OLD".into(),
            name: "Old".into(),
        };
        apply(&store, &Actor::System, create).unwrap();
        let sees_it = || {
            let seen = store.snapshot_for(bot).unwrap().projects;
            seen.iter().any(|p| p.key == "OLD")
        };
        assert!(sees_it());
        store
            .conn()
            .execute(
                "UPDATE projects SET workspace_id = NULL WHERE key = 'OLD'",
                [],
            )
            .unwrap();

        assert!(!sees_it());
    }
}
