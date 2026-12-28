mod agent_projects;
mod connected_by;
mod feed;
mod inbox;
mod links;
mod migration_copy;
mod project;
mod pulse;
mod push;
mod queue;
mod read;
mod scope;
mod workspaces;

use std::path::Path;
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::time::Duration;

use rusqlite::backup::Backup;
use rusqlite::{params, Connection, OptionalExtension, Row, TransactionBehavior};

use super::{Feed, Hidden, IssueFilter, RequestFilter, Snapshot, Viewer};
use super::{Health, Store, Tx};
use crate::app_icon::AppIcon;
use crate::attachments::{Attachment, Files};
use crate::error::Result;
use crate::events::IssueSlice;
use crate::model::{
    Code, CodeKind, Comment, Device, Effect, Epic, Event, InboxRow, Issue, IssueFile, IssueId,
    IssueLink, Kind, Label, LaneEntry, Member, MemberId, Membership, Mention, MyWorkspace,
    NewEvent, NewPushSubscription, NotificationSettings, OpenItem, PendingAction, PendingFile,
    Platform, Project, ProjectId, PushIssue, PushSubscription, Recurrence, Request, RequestState,
    Status, Workspace, WorkspaceId,
};
use crate::placed::Places;
use crate::pulse::{Board, Since};
use crate::views::View;

/// The migration that brought personal projects: what it backfills comes next.
const PERSONAL_PROJECTS: i64 = 8;

/// Versioned, embedded migrations. Append new files; never edit applied ones.
const MIGRATIONS: &[(i64, &str)] = &[
    (1, include_str!("migrations/0001_init.sql")),
    (2, include_str!("migrations/0002_tracker.sql")),
    (3, include_str!("migrations/0003_issues.sql")),
    (4, include_str!("migrations/0004_agents.sql")),
    (5, include_str!("migrations/0005_claims.sql")),
    (6, include_str!("migrations/0006_epic_description.sql")),
    (7, include_str!("migrations/0007_request_withdrawn.sql")),
    (8, include_str!("migrations/0008_personal.sql")),
    (9, include_str!("migrations/0009_issue_links.sql")),
    (10, include_str!("migrations/0010_pull_requests.sql")),
    (11, include_str!("migrations/0011_avatar_image.sql")),
    (12, include_str!("migrations/0012_due_date.sql")),
    (13, include_str!("migrations/0013_agent_access.sql")),
    (14, include_str!("migrations/0014_epic_archived.sql")),
    (15, include_str!("migrations/0015_decisions.sql")),
    (16, include_str!("migrations/0016_attachments.sql")),
    (17, include_str!("migrations/0017_status_waiting.sql")),
    (18, include_str!("migrations/0018_complexity.sql")),
    (19, include_str!("migrations/0019_claim_url.sql")),
    (20, include_str!("migrations/0020_comment_reply.sql")),
    (21, include_str!("migrations/0021_pending_files.sql")),
    (22, include_str!("migrations/0022_inbox.sql")),
    (23, include_str!("migrations/0023_devices.sql")),
    (24, include_str!("migrations/0024_project_icon.sql")),
    (25, include_str!("migrations/0025_pending_actions.sql")),
    (26, include_str!("migrations/0026_push.sql")),
    (27, include_str!("migrations/0027_recurrences.sql")),
    (28, include_str!("migrations/0028_deleted_recurrences.sql")),
    (29, include_str!("migrations/0029_workspaces.sql")),
    (30, include_str!("migrations/0030_issue_ids.sql")),
    (31, include_str!("migrations/0031_workspace_keys.sql")),
    (32, include_str!("migrations/0032_deleted_workspaces.sql")),
    (33, include_str!("migrations/0033_transferred_projects.sql")),
    (34, include_str!("migrations/0034_due_time.sql")),
    (35, include_str!("migrations/0035_push_shown.sql")),
    (36, include_str!("migrations/0036_workspace_picture.sql")),
    (37, include_str!("migrations/0037_connected_by.sql")),
    (38, include_str!("migrations/0038_due_notification.sql")),
    (39, include_str!("migrations/0039_views.sql")),
];

/// The migration that gave every project an agent access mode: from it on,
/// every event of a project names it in `events.scope`, so the events written
/// before get theirs from the log once.
const AGENT_ACCESS: i64 = 13;

/// The migration that made the instance hold several workspaces: what is there
/// becomes the first one.
const WORKSPACES: i64 = 29;

/// The migration that added who connected an agent: agents from before get it
/// from their used connect code.
const CONNECTED_BY: i64 = 37;

/// The migration that made requests decisions: old rows are converted.
const DECISIONS_VERSION: i64 = 15;

/// The migration that added the mention index: a database from before it has
/// text that names issues, so the index is built from the log once.
const MENTION_INDEX_VERSION: i64 = 9;

const MEMBER_COLUMNS: &str =
    "id, kind, name, short, avatar, email, role, created_at, revoked_at, avatar_image, connected_by";
const EVENT_COLUMNS: &str = "seq, at, actor, kind, issue_key, payload, issue_id, workspace_id";
const DEVICE_COLUMNS: &str =
    "d.id, d.member_id, d.name, d.platform, d.created_at, d.last_used_at, d.revoked_at,
     EXISTS (SELECT 1 FROM push_subscriptions p WHERE p.device_id = d.id)";

const BUSY_TIMEOUT: Duration = Duration::from_secs(5);

/// A migrated in-memory database is a few hundred pages: one step copies it.
const BACKUP_PAGES_PER_STEP: std::os::raw::c_int = 1024;

/// The folder beside the database file that holds attachment bytes.
const FILES_DIR: &str = "attachments";

pub struct SqliteStore {
    conn: Mutex<Connection>,
    files: Files,
}

impl SqliteStore {
    pub fn open(path: &Path) -> Result<Self> {
        let dir = path.parent().unwrap_or_else(|| Path::new("."));
        // Held until the migrations are done.
        let _lock = migration_copy::lock(path)?;
        let conn = Connection::open(path)?;
        configure(&conn)?;
        migration_copy::before_migrating(&conn, dir)?;
        Self::init(conn, Files::disk(dir.join(FILES_DIR)))
    }

    pub fn open_in_memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?, Files::memory())
    }

    /// For tests that open many stores; same result as `open_in_memory`.
    /// Migrates one database per process and copies it with SQLite's backup API.
    pub fn open_in_memory_copy() -> Result<Self> {
        static MIGRATED: OnceLock<Mutex<Connection>> = OnceLock::new();
        let template = match MIGRATED.get() {
            Some(template) => template,
            None => {
                let mut conn = Connection::open_in_memory()?;
                configure(&conn)?;
                migrate(&mut conn)?;
                MIGRATED.get_or_init(|| Mutex::new(conn))
            }
        };
        let mut conn = Connection::open_in_memory()?;
        {
            let template = template.lock().unwrap_or_else(|e| e.into_inner());
            let backup = Backup::new(&template, &mut conn)?;
            backup.run_to_completion(BACKUP_PAGES_PER_STEP, Duration::ZERO, None)?;
        }
        configure(&conn)?;
        Ok(SqliteStore {
            conn: Mutex::new(conn),
            files: Files::memory(),
        })
    }

    fn init(mut conn: Connection, files: Files) -> Result<Self> {
        configure(&conn)?;
        migrate(&mut conn)?;
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        workspaces::repair(&tx, crate::now_ms())?;
        agent_projects::delete_empty(&tx, crate::now_ms())?;
        tx.commit()?;
        Ok(SqliteStore {
            conn: Mutex::new(conn),
            files,
        })
    }

    fn conn(&self) -> MutexGuard<'_, Connection> {
        // A panic while holding the lock leaves the connection usable: SQLite
        // rolls back the open transaction when it is dropped.
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }
}

/// The settings every connection gets before it is used.
fn configure(conn: &Connection) -> Result<()> {
    conn.pragma_update(None, "journal_mode", "WAL")?;
    conn.pragma_update(None, "synchronous", "NORMAL")?;
    conn.pragma_update(None, "foreign_keys", "ON")?;
    conn.busy_timeout(BUSY_TIMEOUT)?;
    Ok(())
}

fn migrate(conn: &mut Connection) -> Result<()> {
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS schema_migrations (
           version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
    )?;
    let current: i64 = conn.query_row(
        "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
        [],
        |r| r.get(0),
    )?;
    for (version, sql) in MIGRATIONS.iter().filter(|(v, _)| *v > current) {
        let tx = conn.transaction()?;
        tx.execute_batch(sql)?;
        if *version == PERSONAL_PROJECTS {
            scope::backfill_personal_projects(&tx, crate::now_ms())?;
        }
        if *version == MENTION_INDEX_VERSION {
            links::backfill_mentions(&tx)?;
        }
        if *version == AGENT_ACCESS {
            scope::backfill_scopes(&tx)?;
        }
        if *version == DECISIONS_VERSION {
            read::convert_legacy_requests(&tx)?;
        }
        if *version == WORKSPACES {
            workspaces::backfill(&tx, crate::now_ms())?;
        }
        if *version == CONNECTED_BY {
            connected_by::backfill(&tx, crate::now_ms())?;
        }
        tx.execute(
            "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, ?2)",
            params![version, crate::now_ms()],
        )?;
        tx.commit()?;
    }
    Ok(())
}

fn member_from_row(r: &Row) -> rusqlite::Result<Member> {
    let kind: String = r.get(1)?;
    Ok(Member {
        id: r.get(0)?,
        kind: Kind::parse(&kind).unwrap_or(Kind::Human),
        name: r.get(2)?,
        short: r.get(3)?,
        avatar: r.get(4)?,
        email: r.get(5)?,
        role: r.get(6)?,
        created_at: r.get(7)?,
        revoked_at: r.get(8)?,
        avatar_image: r.get(9)?,
        connected_by: r.get(10)?,
    })
}

/// A device from `DEVICE_COLUMNS`, starting at column `at`.
fn device_from_row(r: &Row, at: usize) -> rusqlite::Result<Device> {
    let platform: String = r.get(at + 3)?;
    Ok(Device {
        id: r.get(at)?,
        member_id: r.get(at + 1)?,
        name: r.get(at + 2)?,
        platform: Platform::parse(&platform).unwrap_or(Platform::Android),
        created_at: r.get(at + 4)?,
        last_used_at: r.get(at + 5)?,
        revoked_at: r.get(at + 6)?,
        push: r.get(at + 7)?,
    })
}

fn event_from_row(r: &Row) -> rusqlite::Result<Event> {
    let kind: String = r.get(3)?;
    let payload: String = r.get(5)?;
    let payload = serde_json::from_str(&payload).unwrap_or(serde_json::Value::Null);
    Ok(Event {
        seq: r.get(0)?,
        at: r.get(1)?,
        actor: r.get(2)?,
        // Requests from before decisions are read in today's shape.
        payload: crate::decision::legacy::upcast(&kind, payload),
        kind,
        issue_key: r.get(4)?,
        issue: r.get(6)?,
        workspace_id: r.get(7)?,
    })
}

/// Every member, revoked ones included, in the order they joined.
fn all_members(conn: &Connection) -> Result<Vec<Member>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MEMBER_COLUMNS} FROM members ORDER BY created_at, id"
    ))?;
    let rows = stmt.query_map([], member_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

fn find_member(conn: &Connection, where_clause: &str, arg: &str) -> Result<Option<Member>> {
    let sql = format!("SELECT {MEMBER_COLUMNS} FROM members WHERE {where_clause}");
    Ok(conn.query_row(&sql, [arg], member_from_row).optional()?)
}

/// Write an event to the log, stamped with the project it belongs to.
fn append_event(conn: &Connection, e: NewEvent) -> Result<Event> {
    let scope = scope::scope_of(conn, &e.kind, e.issue.as_ref(), &e.payload)?;
    let issue_key = e.issue.as_ref().map(|i| i.key().to_string());
    let payload = serde_json::to_string(&e.payload)?;
    match &e.workspace_id {
        // The backfill of version 8 appends before the column exists.
        None => conn.execute(
            "INSERT INTO events (at, actor, kind, issue_key, payload, scope)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![e.at, e.actor, e.kind, issue_key, payload, scope],
        )?,
        Some(workspace) => conn.execute(
            "INSERT INTO events (at, actor, kind, issue_key, payload, scope, workspace_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![e.at, e.actor, e.kind, issue_key, payload, scope, workspace],
        )?,
    };
    Ok(Event {
        seq: conn.last_insert_rowid(),
        at: e.at,
        actor: e.actor,
        kind: e.kind,
        issue_key,
        issue: e.issue,
        payload: e.payload,
        workspace_id: e.workspace_id,
    })
}

impl rusqlite::ToSql for IssueId {
    fn to_sql(&self, to: rusqlite::types::Assign) -> rusqlite::Result<()> {
        self.as_str().to_sql(to)
    }
}

impl rusqlite::types::FromSql for IssueId {
    fn column_result(v: rusqlite::types::ValueRef<'_>) -> rusqlite::types::FromSqlResult<Self> {
        String::column_result(v).map(IssueId::stored)
    }
}

struct SqliteTx<'a>(rusqlite::Transaction<'a>);

/// Throw away the projection tables and replay the whole log into them. Runs
/// inside a transaction of the caller.
fn rebuild(conn: &Connection) -> Result<()> {
    // Sessions and tokens keep pointing at members while those are rebuilt.
    conn.pragma_update(None, "defer_foreign_keys", "ON")?;
    for table in project::PROJECTION_TABLES {
        conn.execute(&format!("DELETE FROM {table}"), [])?;
    }
    let events = {
        let mut stmt = conn.prepare(&format!("SELECT {EVENT_COLUMNS} FROM events ORDER BY seq"))?;
        let rows = stmt.query_map([], event_from_row)?;
        rows.collect::<rusqlite::Result<Vec<_>>>()?
    };
    for event in &events {
        project::project(conn, event)?;
    }
    Ok(())
}

impl Tx for SqliteTx<'_> {
    fn member(&mut self, id: &str) -> Result<Option<Member>> {
        find_member(&self.0, "id = ?1", id)
    }

    fn member_by_email(&mut self, email: &str) -> Result<Option<Member>> {
        find_member(&self.0, "email = ?1", email)
    }

    fn members(&mut self) -> Result<Vec<Member>> {
        all_members(&self.0)
    }

    fn workspaces(&mut self) -> Result<Vec<Workspace>> {
        workspaces::workspaces(&self.0)
    }

    fn workspace_by_slug(&mut self, slug: &str) -> Result<Option<Workspace>> {
        workspaces::by_slug(&self.0, slug)
    }

    fn workspaces_of(&mut self, member: &str) -> Result<Vec<MyWorkspace>> {
        workspaces::of_member(&self.0, member)
    }

    fn memberships(&mut self, workspace_id: &str) -> Result<Vec<Membership>> {
        workspaces::memberships(&self.0, workspace_id)
    }

    fn workspace_projects(&mut self, workspace_id: &str) -> Result<Vec<Project>> {
        read::workspace_projects(&self.0, workspace_id)
    }

    fn project_by_id(&mut self, id: &str) -> Result<Option<Project>> {
        read::project_by_id(&self.0, id)
    }

    fn project_by_key(&mut self, workspace_id: &str, key: &str) -> Result<Option<Project>> {
        read::project_by_key(&self.0, workspace_id, key)
    }

    fn projects_ever_keyed(&mut self, workspace_id: &str, key: &str) -> Result<Vec<ProjectId>> {
        workspaces::projects_ever_keyed(&self.0, workspace_id, key)
    }

    fn project_issue_count(&mut self, project_id: &str) -> Result<i64> {
        Ok(self.0.query_row(
            "SELECT COUNT(*) FROM issues WHERE project_id = ?1",
            [project_id],
            |r| r.get(0),
        )?)
    }

    fn epic(&mut self, id: &str) -> Result<Option<Epic>> {
        read::epic(&self.0, id)
    }

    fn epic_issue_keys(&mut self, epic_id: &str) -> Result<Vec<String>> {
        let mut stmt = self
            .0
            .prepare("SELECT key FROM issues WHERE epic_id = ?1 ORDER BY project_id, number")?;
        let rows = stmt.query_map([epic_id], |r| r.get(0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    fn label(&mut self, workspace_id: &str, name: &str) -> Result<Option<Label>> {
        read::label(&self.0, workspace_id, name)
    }

    fn issue(&mut self, id: &IssueId) -> Result<Option<Issue>> {
        read::issue(&self.0, id)
    }

    fn issue_in(&mut self, workspace_id: &str, key: &str) -> Result<Option<Issue>> {
        read::issue_in(&self.0, workspace_id, key)
    }

    fn issues_where(&mut self, filter: &IssueFilter) -> Result<Vec<Issue>> {
        read::issues(&self.0, filter)
    }

    fn issue_links(&mut self, id: &IssueId) -> Result<Vec<IssueLink>> {
        links::links_of(&self.0, id)
    }

    fn comment(&mut self, id: &str) -> Result<Option<Comment>> {
        read::comment(&self.0, id)
    }

    fn issue_file(&mut self, id: &str) -> Result<Option<IssueFile>> {
        read::issue_file(&self.0, id)
    }

    fn pending_file(&mut self, id: &str) -> Result<Option<PendingFile>> {
        read::pending_file(&self.0, id)
    }

    fn issue_attachments(&mut self, id: &IssueId) -> Result<Vec<IssueFile>> {
        read::issue_files(&self.0, Some(id))
    }

    fn issue_slice(&mut self, id: &IssueId) -> Result<Option<IssueSlice>> {
        read::issue_slice(&self.0, id)
    }

    fn events_of_issue(&mut self, id: &IssueId) -> Result<Vec<Event>> {
        feed::history(&self.0, id)
    }

    fn events_keyed(&mut self, kind: &str, actor: &str, key: &str) -> Result<Vec<Event>> {
        let mut stmt = self.0.prepare(&format!(
            "SELECT {EVENT_COLUMNS} FROM events WHERE kind = ?1 AND actor = ?2
             AND json_extract(payload, '$.idempotency_key') = ?3 ORDER BY seq"
        ))?;
        let rows = stmt.query_map([kind, actor, key], event_from_row)?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    fn pending_requests(&mut self, project_id: &str) -> Result<Vec<Request>> {
        let mut pending = read::requests(
            &self.0,
            &RequestFilter {
                state: Some(RequestState::Pending),
                ..RequestFilter::default()
            },
        )?;
        pending.retain(|r| r.issue_id.project() == project_id);
        pending.sort_by_key(|r| r.created_at);
        Ok(pending)
    }

    fn recurrences_of(&mut self, project_id: &str) -> Result<Vec<Recurrence>> {
        read::recurrences(&self.0, Some(project_id))
    }

    fn view(&mut self, id: &str) -> Result<Option<View>> {
        read::view(&self.0, id)
    }

    fn project_views(&mut self, project_id: &str) -> Result<Vec<View>> {
        read::views(&self.0, Some(project_id))
    }

    fn project_epics(&mut self, project_id: &str) -> Result<Vec<Epic>> {
        read::epics(&self.0, Some(project_id))
    }

    fn recurrence(&mut self, id: &str) -> Result<Option<Recurrence>> {
        read::recurrence(&self.0, id)
    }

    fn request(&mut self, id: &str) -> Result<Option<Request>> {
        read::request(&self.0, id)
    }

    fn attachment(&mut self, id: &str) -> Result<Option<Attachment>> {
        read::attachment(&self.0, id)
    }

    fn code(&mut self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>> {
        read::code(&self.0, kind, code_hash)
    }

    fn lane(&mut self, project_id: &str, status: Status) -> Result<Vec<LaneEntry>> {
        read::lane(&self.0, project_id, status)
    }

    fn head_seq(&mut self) -> Result<i64> {
        feed::head_seq(&self.0)
    }

    fn notification_settings(&mut self, member_id: &str) -> Result<NotificationSettings> {
        push::settings(&self.0, member_id)
    }

    fn events_of_kinds_since(&mut self, kinds: &[&str], since: i64) -> Result<Vec<Event>> {
        let marks = vec!["?"; kinds.len()].join(", ");
        let mut stmt = self.0.prepare(&format!(
            "SELECT {EVENT_COLUMNS} FROM events WHERE at >= ?1 AND kind IN ({marks}) ORDER BY seq"
        ))?;
        let args = std::iter::once(&since as &dyn rusqlite::ToSql)
            .chain(kinds.iter().map(|k| k as &dyn rusqlite::ToSql));
        let rows = stmt.query_map(rusqlite::params_from_iter(args), event_from_row)?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    fn append(&mut self, e: NewEvent) -> Result<Event> {
        append_event(&self.0, e)
    }

    fn hidden_in(&mut self, viewer: Viewer) -> Result<Hidden> {
        scope::hidden_in(&self.0, viewer)
    }

    fn workspace_of_project(&mut self, id: &str) -> Result<Option<WorkspaceId>> {
        scope::workspace_of_project(&self.0, id)
    }

    fn event_scope(&mut self, e: &NewEvent) -> Result<Option<String>> {
        scope::scope_of(&self.0, &e.kind, e.issue.as_ref(), &e.payload)
    }

    fn project(&mut self, event: &Event) -> Result<()> {
        project::project(&self.0, event)
    }

    fn effect(&mut self, effect: &Effect) -> Result<()> {
        let conn = &self.0;
        match effect {
            Effect::Credential {
                member_id,
                password_hash,
            } => {
                conn.execute(
                    "INSERT OR REPLACE INTO credentials (member_id, password_hash) VALUES (?1, ?2)",
                    params![member_id, password_hash],
                )?;
            }
            Effect::Token {
                member_id,
                secret_hash,
                at,
            } => {
                conn.execute(
                    "INSERT INTO tokens (secret_hash, member_id, created_at) VALUES (?1, ?2, ?3)",
                    params![secret_hash, member_id, at],
                )?;
            }
            Effect::IssueCode { code_hash, code } => {
                conn.execute(
                    "INSERT INTO codes
                       (code_hash, kind, created_by, created_at, expires_at, workspace_id)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
                    params![
                        code_hash,
                        code.kind.as_str(),
                        code.created_by,
                        code.created_at,
                        code.expires_at,
                        code.workspace_id
                    ],
                )?;
            }
            Effect::UseCode { code_hash, at } => {
                conn.execute(
                    "UPDATE codes SET used_at = ?2 WHERE code_hash = ?1",
                    params![code_hash, at],
                )?;
            }
            Effect::LinkPendingFile { id } => {
                conn.execute("DELETE FROM pending_files WHERE id = ?1", [id])?;
            }
            Effect::AddDevice {
                device,
                secret_hash,
            } => {
                conn.execute(
                    "INSERT INTO devices
                       (id, member_id, name, platform, secret_hash, created_at, last_used_at)
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
                    params![
                        device.id,
                        device.member_id,
                        device.name,
                        device.platform.as_str(),
                        secret_hash,
                        device.created_at,
                        device.last_used_at
                    ],
                )?;
            }
            Effect::EndAccess { member_id } => {
                conn.execute("DELETE FROM sessions WHERE member_id = ?1", [member_id])?;
                conn.execute("DELETE FROM tokens WHERE member_id = ?1", [member_id])?;
                push::delete_for_member(conn, member_id)?;
                conn.execute("DELETE FROM devices WHERE member_id = ?1", [member_id])?;
            }
            Effect::HoldAction { action } => queue::insert(conn, action)?,
            Effect::DropAction { id } => queue::delete(conn, id)?,
        }
        Ok(())
    }

    fn queued_action(&mut self, kind: &str, target: &str) -> Result<Option<PendingAction>> {
        queue::find(&self.0, kind, target)
    }

    fn due_actions(&mut self, now: i64) -> Result<Vec<PendingAction>> {
        queue::due(&self.0, now)
    }
}

impl Store for SqliteStore {
    fn transact(&self, f: &mut dyn FnMut(&mut dyn Tx) -> Result<Vec<Event>>) -> Result<Vec<Event>> {
        let mut conn = self.conn();
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut tx = SqliteTx(tx);
        let events = f(&mut tx)?; // on Err, `tx` drops and rolls back
        tx.0.commit()?;
        Ok(events)
    }

    fn rebuild_projections(&self) -> Result<()> {
        let mut conn = self.conn();
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        rebuild(&tx)?;
        tx.commit()?;
        Ok(())
    }

    fn events_after(&self, after: i64, limit: usize) -> Result<Vec<Event>> {
        let conn = self.conn();
        let mut stmt = conn.prepare(&format!(
            "SELECT {EVENT_COLUMNS} FROM events WHERE seq > ?1 ORDER BY seq LIMIT ?2"
        ))?;
        let limit = i64::try_from(limit).unwrap_or(i64::MAX);
        let rows = stmt.query_map(params![after, limit], event_from_row)?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    fn member(&self, id: &str) -> Result<Option<Member>> {
        find_member(&self.conn(), "id = ?1", id)
    }

    fn members(&self) -> Result<Vec<Member>> {
        all_members(&self.conn())
    }

    fn workspaces(&self) -> Result<Vec<Workspace>> {
        workspaces::workspaces(&self.conn())
    }

    fn workspaces_of(&self, member: &str) -> Result<Vec<MyWorkspace>> {
        workspaces::of_member(&self.conn(), member)
    }

    fn memberships(&self, workspace_id: &str) -> Result<Vec<Membership>> {
        workspaces::memberships(&self.conn(), workspace_id)
    }

    fn projects(&self) -> Result<Vec<Project>> {
        read::projects(&self.conn())
    }

    fn project_by_id(&self, id: &str) -> Result<Option<Project>> {
        read::project_by_id(&self.conn(), id)
    }

    fn project_by_key(&self, workspace_id: &str, key: &str) -> Result<Option<Project>> {
        read::project_by_key(&self.conn(), workspace_id, key)
    }

    fn epics(&self, project_id: Option<&str>) -> Result<Vec<Epic>> {
        read::epics(&self.conn(), project_id)
    }

    fn epic(&self, id: &str) -> Result<Option<Epic>> {
        read::epic(&self.conn(), id)
    }

    fn views(&self, project_id: Option<&str>) -> Result<Vec<View>> {
        read::views(&self.conn(), project_id)
    }

    fn view(&self, id: &str) -> Result<Option<View>> {
        read::view(&self.conn(), id)
    }

    fn recurrence(&self, id: &str) -> Result<Option<Recurrence>> {
        read::recurrence(&self.conn(), id)
    }

    fn recurrences(&self, project_id: Option<&str>) -> Result<Vec<Recurrence>> {
        read::recurrences(&self.conn(), project_id)
    }

    fn labels(&self) -> Result<Vec<Label>> {
        read::labels(&self.conn())
    }

    fn issue(&self, id: &IssueId) -> Result<Option<Issue>> {
        read::issue(&self.conn(), id)
    }

    fn issue_in(&self, workspace_id: &str, key: &str) -> Result<Option<Issue>> {
        read::issue_in(&self.conn(), workspace_id, key)
    }

    fn issue_links(&self, id: &IssueId) -> Result<Vec<IssueLink>> {
        links::links_of(&self.conn(), id)
    }

    fn issue_mentions(&self, id: &IssueId) -> Result<Vec<Mention>> {
        links::mentions_of(&self.conn(), id)
    }

    fn issues(&self, filter: &IssueFilter) -> Result<Vec<Issue>> {
        read::issues(&self.conn(), filter)
    }

    fn request(&self, id: &str) -> Result<Option<Request>> {
        read::request(&self.conn(), id)
    }

    fn requests(&self, filter: &RequestFilter) -> Result<Vec<Request>> {
        read::requests(&self.conn(), filter)
    }

    fn issue_requests(&self, id: &IssueId) -> Result<Vec<Request>> {
        read::issue_requests(&self.conn(), id)
    }

    fn code(&self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>> {
        read::code(&self.conn(), kind, code_hash)
    }

    fn codes(&self) -> Result<Vec<(String, Code)>> {
        read::codes(&self.conn())
    }

    fn comments(&self, id: &IssueId) -> Result<Vec<Comment>> {
        read::comments(&self.conn(), Some(id))
    }

    fn issue_file(&self, id: &str) -> Result<Option<IssueFile>> {
        read::issue_file(&self.conn(), id)
    }

    fn issue_files(&self, id: &IssueId) -> Result<Vec<IssueFile>> {
        read::issue_files(&self.conn(), Some(id))
    }

    fn pending_file(&self, id: &str) -> Result<Option<PendingFile>> {
        read::pending_file(&self.conn(), id)
    }

    fn add_pending_file(&self, f: &PendingFile) -> Result<()> {
        self.conn().execute(
            "INSERT INTO pending_files (id, name, size, type, sha256, by_id, at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![f.id, f.name, f.size, f.content_type, f.sha256, f.by, f.at],
        )?;
        Ok(())
    }

    fn delete_pending_file(&self, id: &str, by: &str) -> Result<bool> {
        let gone = self.conn().execute(
            "DELETE FROM pending_files WHERE id = ?1 AND by_id = ?2",
            params![id, by],
        )?;
        Ok(gone > 0)
    }

    fn expire_pending_files(&self, before: i64) -> Result<usize> {
        Ok(self
            .conn()
            .execute("DELETE FROM pending_files WHERE at < ?1", [before])?)
    }

    fn kept_hashes(&self, since: i64) -> Result<std::collections::HashSet<String>> {
        read::kept_hashes(&self.conn(), since)
    }

    fn issue_history(&self, id: &IssueId) -> Result<Vec<Event>> {
        feed::history(&self.conn(), id)
    }

    fn head_seq(&self) -> Result<i64> {
        feed::head_seq(&self.conn())
    }

    fn notification_settings(&self, member_id: &str) -> Result<NotificationSettings> {
        push::settings(&self.conn(), member_id)
    }

    fn feed_in(&self, viewer: Viewer, after: i64, limit: usize) -> Result<Feed> {
        feed::feed(&self.conn(), viewer, after, limit)
    }

    fn project_feed_in(
        &self,
        viewer: Viewer,
        project_id: &str,
        after: i64,
        limit: usize,
    ) -> Result<Feed> {
        scope::project_feed(&self.conn(), viewer, project_id, after, limit)
    }

    fn pulse_in(&self, viewer: Viewer, since: Since, now: i64) -> Result<Board> {
        pulse::board(&self.conn(), viewer, since, now)
    }

    fn inbox_in(&self, viewer: Viewer) -> Result<Vec<InboxRow>> {
        inbox::rows(&self.conn(), viewer)
    }

    fn open_items(&self, member: &str, issue: &IssueId, through: i64) -> Result<Vec<OpenItem>> {
        push::open_items(&self.conn(), member, issue, through)
    }

    fn push_cursor(&self) -> Result<i64> {
        push::cursor(&self.conn())
    }

    fn push_issue(&self, member: &str, issue: &IssueId) -> Result<Option<PushIssue>> {
        push::issue(&self.conn(), member, issue)
    }

    fn push_issues_of(&self, member: &str) -> Result<Vec<PushIssue>> {
        push::issues_of(&self.conn(), member)
    }

    fn open_push_issues(&self) -> Result<Vec<PushIssue>> {
        push::open_issues(&self.conn())
    }

    fn push_looked_at(&self) -> Result<i64> {
        push::looked_at(&self.conn())
    }

    fn due_between(&self, after: i64, through: i64) -> Result<Vec<(MemberId, IssueId)>> {
        push::due_between(&self.conn(), after, through)
    }

    fn reminder_due(&self, member: &str, issue: &IssueId) -> Result<Option<i64>> {
        push::reminder_due(&self.conn(), member, issue)
    }

    fn save_push(&self, rows: &[PushIssue], cursor: i64, looked_at: i64) -> Result<()> {
        let mut conn = self.conn();
        let tx = conn.transaction_with_behavior(TransactionBehavior::Immediate)?;
        push::save(&tx, rows, cursor, looked_at)?;
        tx.commit()?;
        Ok(())
    }

    fn snapshot(&self) -> Result<Snapshot> {
        feed::snapshot(&self.conn())
    }

    fn snapshot_in(&self, viewer: Viewer) -> Result<Snapshot> {
        scope::snapshot_in(&self.conn(), viewer)
    }

    fn members_in(&self, viewer: Viewer) -> Result<Vec<Member>> {
        scope::members_in(&self.conn(), viewer)
    }

    fn workspace_of_project(&self, id: &str) -> Result<Option<WorkspaceId>> {
        scope::workspace_of_project(&self.conn(), id)
    }

    fn places(&self) -> Result<Places> {
        scope::places(&self.conn())
    }

    fn events_as_read(&self, events: Vec<Event>) -> Result<Vec<Event>> {
        scope::events_as_read(&self.conn(), events)
    }

    fn hidden_in(&self, viewer: Viewer) -> Result<Hidden> {
        scope::hidden_in(&self.conn(), viewer)
    }

    fn events_after_in(
        &self,
        viewer: Viewer,
        after: i64,
        limit: usize,
    ) -> Result<(Vec<Event>, i64)> {
        scope::events_after_in(&self.conn(), viewer, after, limit)
    }

    fn login_candidate(&self, email: &str) -> Result<Option<(Member, String)>> {
        let conn = self.conn();
        let columns = prefixed_member_columns();
        let sql = format!(
            "SELECT {columns}, c.password_hash FROM members m
             JOIN credentials c ON c.member_id = m.id
             WHERE m.email = ?1 AND m.kind = 'human' AND m.revoked_at IS NULL"
        );
        Ok(conn
            .query_row(&sql, [email], |r| {
                Ok((
                    member_from_row(r)?,
                    r.get(MEMBER_COLUMNS.split(", ").count())?,
                ))
            })
            .optional()?)
    }

    fn create_session(
        &self,
        member_id: &str,
        secret_hash: &str,
        now: i64,
        expires_at: i64,
    ) -> Result<()> {
        self.conn().execute(
            "INSERT INTO sessions (secret_hash, member_id, created_at, expires_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![secret_hash, member_id, now, expires_at],
        )?;
        Ok(())
    }

    fn session_member(&self, secret_hash: &str, now: i64) -> Result<Option<Member>> {
        let conn = self.conn();
        let columns = prefixed_member_columns();
        let sql = format!(
            "SELECT {columns} FROM sessions s JOIN members m ON m.id = s.member_id
             WHERE s.secret_hash = ?1 AND s.expires_at > ?2 AND m.revoked_at IS NULL"
        );
        Ok(conn
            .query_row(&sql, params![secret_hash, now], member_from_row)
            .optional()?)
    }

    fn delete_session(&self, secret_hash: &str) -> Result<()> {
        self.conn()
            .execute("DELETE FROM sessions WHERE secret_hash = ?1", [secret_hash])?;
        Ok(())
    }

    fn create_token(&self, member_id: &str, secret_hash: &str, now: i64) -> Result<()> {
        self.conn().execute(
            "INSERT INTO tokens (secret_hash, member_id, created_at) VALUES (?1, ?2, ?3)",
            params![secret_hash, member_id, now],
        )?;
        Ok(())
    }

    fn has_access(&self, member_id: &str) -> Result<bool> {
        let conn = self.conn();
        Ok(conn.query_row(
            "SELECT EXISTS (SELECT 1 FROM sessions WHERE member_id = ?1)
                 OR EXISTS (SELECT 1 FROM tokens WHERE member_id = ?1)
                 OR EXISTS (SELECT 1 FROM devices WHERE member_id = ?1 AND revoked_at IS NULL)",
            [member_id],
            |r| r.get(0),
        )?)
    }

    fn token_member(&self, secret_hash: &str) -> Result<Option<Member>> {
        let conn = self.conn();
        let columns = prefixed_member_columns();
        let sql = format!(
            "SELECT {columns} FROM tokens t JOIN members m ON m.id = t.member_id
             WHERE t.secret_hash = ?1 AND m.kind = 'agent' AND m.revoked_at IS NULL"
        );
        Ok(conn
            .query_row(&sql, [secret_hash], member_from_row)
            .optional()?)
    }

    fn device_for_token(&self, secret_hash: &str) -> Result<Option<(Member, Device)>> {
        let conn = self.conn();
        let columns = prefixed_member_columns();
        let sql = format!(
            "SELECT {columns}, {DEVICE_COLUMNS} FROM devices d JOIN members m ON m.id = d.member_id
             WHERE d.secret_hash = ?1 AND d.revoked_at IS NULL
               AND m.kind = 'human' AND m.revoked_at IS NULL"
        );
        let member_columns = MEMBER_COLUMNS.split(", ").count();
        Ok(conn
            .query_row(&sql, [secret_hash], |r| {
                Ok((member_from_row(r)?, device_from_row(r, member_columns)?))
            })
            .optional()?)
    }

    fn touch_device(&self, id: &str, at: i64) -> Result<()> {
        self.conn().execute(
            "UPDATE devices SET last_used_at = ?2 WHERE id = ?1 AND last_used_at < ?2",
            params![id, at],
        )?;
        Ok(())
    }

    fn devices(&self, member_id: &str) -> Result<Vec<Device>> {
        let conn = self.conn();
        let mut stmt = conn.prepare(&format!(
            "SELECT {DEVICE_COLUMNS} FROM devices d
             WHERE d.member_id = ?1 AND d.revoked_at IS NULL
             ORDER BY d.last_used_at DESC, d.created_at DESC, d.id"
        ))?;
        let rows = stmt.query_map([member_id], |r| device_from_row(r, 0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    fn revoke_device(&self, member_id: &str, id: &str, at: i64) -> Result<bool> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        let changed = tx.execute(
            "UPDATE devices SET revoked_at = ?3
             WHERE id = ?1 AND member_id = ?2 AND revoked_at IS NULL",
            params![id, member_id, at],
        )?;
        push::delete_for_device(&tx, id)?;
        tx.commit()?;
        Ok(changed > 0)
    }

    fn put_device_push(
        &self,
        member_id: &str,
        device_id: &str,
        sub: &NewPushSubscription,
        now: i64,
    ) -> Result<PushSubscription> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        let row = push::put_for_device(&tx, member_id, device_id, sub, now)?;
        tx.commit()?;
        Ok(row)
    }

    fn delete_device_push(&self, device_id: &str) -> Result<()> {
        push::delete_for_device(&self.conn(), device_id)
    }

    fn put_browser_push(
        &self,
        id: &str,
        member_id: &str,
        session_hash: &str,
        sub: &NewPushSubscription,
        name: &str,
        now: i64,
    ) -> Result<PushSubscription> {
        let mut conn = self.conn();
        let tx = conn.transaction()?;
        let row = push::put_for_browser(&tx, id, member_id, session_hash, sub, name, now)?;
        tx.commit()?;
        Ok(row)
    }

    fn delete_browser_push(&self, member_id: &str, endpoint: &str) -> Result<()> {
        push::delete_for_browser(&self.conn(), member_id, endpoint)
    }

    fn push_subscriptions(&self, member_id: &str, now: i64) -> Result<Vec<PushSubscription>> {
        push::live(&self.conn(), member_id, now)
    }

    fn delete_push_subscription(&self, id: &str) -> Result<()> {
        push::delete(&self.conn(), id)
    }

    fn health(&self) -> Result<Health> {
        let conn = self.conn();
        let count = |table: &str| -> Result<i64> {
            Ok(conn.query_row(&format!("SELECT COUNT(*) FROM {table}"), [], |r| r.get(0))?)
        };
        let integrity: String = conn.query_row("PRAGMA integrity_check", [], |r| r.get(0))?;
        let schema_version = conn.query_row(
            "SELECT COALESCE(MAX(version), 0) FROM schema_migrations",
            [],
            |r| r.get(0),
        )?;
        Ok(Health {
            schema_version,
            latest_schema_version: MIGRATIONS.last().map_or(0, |(v, _)| *v),
            integrity,
            events: count("events")?,
            members: count("members")?,
        })
    }

    fn queued_actions(&self) -> Result<Vec<PendingAction>> {
        queue::all(&self.conn())
    }

    fn add_attachment(&self, a: &Attachment) -> Result<()> {
        self.conn().execute(
            "INSERT INTO attachments (id, sha256, media_type, size, name, source_url, created_by, created_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                a.id,
                a.sha256,
                a.media_type,
                a.size,
                a.name,
                a.source_url,
                a.created_by,
                a.created_at
            ],
        )?;
        Ok(())
    }

    fn attachment(&self, id: &str) -> Result<Option<Attachment>> {
        read::attachment(&self.conn(), id)
    }

    fn attachment_visible_to(&self, id: &str, viewer: Viewer) -> Result<bool> {
        let conn = self.conn();
        let Some(attachment) = read::attachment(&conn, id)? else {
            return Ok(false);
        };
        // Ids are quoted in the blocks' JSON, so one id never matches inside another.
        let shown = any_issue_visible(
            &conn,
            viewer,
            "SELECT issue_id FROM requests WHERE instr(blocks, ?1) > 0",
            &format!("\"{id}\""),
        )?;
        Ok(shown.unwrap_or(attachment.created_by == viewer.member))
    }

    fn files(&self) -> &Files {
        &self.files
    }

    fn add_demo_ticket(
        &self,
        hash: &str,
        attachment_id: &str,
        member_id: &str,
        expires_at: i64,
    ) -> Result<()> {
        let conn = self.conn();
        // Expired tickets are swept as new ones are made.
        conn.execute(
            "DELETE FROM demo_tickets WHERE expires_at <= ?1",
            [crate::now_ms()],
        )?;
        conn.execute(
            "INSERT INTO demo_tickets (hash, attachment_id, member_id, expires_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![hash, attachment_id, member_id, expires_at],
        )?;
        Ok(())
    }

    fn demo_ticket(&self, hash: &str, now: i64) -> Result<Option<(String, String)>> {
        Ok(self
            .conn()
            .query_row(
                "SELECT attachment_id, member_id FROM demo_tickets
                 WHERE hash = ?1 AND expires_at > ?2",
                params![hash, now],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?)
    }

    fn app_visible_to(&self, domain: &str, viewer: &str) -> Result<bool> {
        any_issue_visible(
            &self.conn(),
            Viewer::everywhere(viewer),
            "SELECT issue_id FROM requests WHERE json_extract(app, '$.domain') = ?1",
            domain,
        )
        .map(|visible| visible == Some(true))
    }

    fn app_icon(&self, domain: &str) -> Result<Option<AppIcon>> {
        Ok(self
            .conn()
            .query_row(
                "SELECT domain, sha256, media_type, fetched_at FROM app_icons WHERE domain = ?1",
                [domain],
                |r| {
                    Ok(AppIcon {
                        domain: r.get(0)?,
                        sha256: r.get(1)?,
                        media_type: r.get(2)?,
                        fetched_at: r.get(3)?,
                    })
                },
            )
            .optional()?)
    }

    fn put_app_icon(&self, icon: &AppIcon) -> Result<()> {
        self.conn().execute(
            "INSERT OR REPLACE INTO app_icons (domain, sha256, media_type, fetched_at)
             VALUES (?1, ?2, ?3, ?4)",
            params![icon.domain, icon.sha256, icon.media_type, icon.fetched_at],
        )?;
        Ok(())
    }
}

/// Whether any issue the query finds for `arg` is visible to the viewer, or
/// nothing when it finds none.
fn any_issue_visible(
    conn: &Connection,
    viewer: Viewer,
    sql: &str,
    arg: &str,
) -> Result<Option<bool>> {
    let hidden = scope::hidden_in(conn, viewer)?;
    let mut stmt = conn.prepare(sql)?;
    let issues = stmt.query_map([arg], |r| r.get::<_, IssueId>(0))?;
    let mut found = None;
    for issue in issues {
        if !hidden.issue(&issue?) {
            return Ok(Some(true));
        }
        found = Some(false);
    }
    Ok(found)
}

fn prefixed_member_columns() -> String {
    MEMBER_COLUMNS
        .split(", ")
        .map(|c| format!("m.{c}"))
        .collect::<Vec<_>>()
        .join(", ")
}

#[cfg(test)]
impl SqliteStore {
    /// Lets tests try writes that the application never makes.
    pub fn raw_exec_for_tests(&self, sql: &str) -> Result<()> {
        self.conn().execute_batch(sql)?;
        Ok(())
    }

    /// This database as a server that starts again finds it.
    pub(crate) fn restarted(self) -> SqliteStore {
        let conn = self.conn.into_inner().unwrap();
        SqliteStore::init(conn, Files::memory()).unwrap()
    }

    /// An empty database as the version before `version` left it.
    pub(super) fn before_version(version: i64) -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
        )
        .unwrap();
        for (version, sql) in MIGRATIONS.iter().filter(|(v, _)| *v < version) {
            conn.execute_batch(sql).unwrap();
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, 0)",
                [version],
            )
            .unwrap();
        }
        conn
    }
}

#[cfg(test)]
mod waiting_migration_tests {
    use rusqlite::Connection;

    use super::{migrate, MIGRATIONS};

    const WAITING_VERSION: i64 = 17;

    /// A database as the version before Waiting left it, with one issue per status.
    fn before_waiting() -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)",
        )
        .unwrap();
        for (version, sql) in MIGRATIONS.iter().filter(|(v, _)| *v < WAITING_VERSION) {
            conn.execute_batch(sql).unwrap();
            conn.execute(
                "INSERT INTO schema_migrations (version, applied_at) VALUES (?1, 0)",
                [version],
            )
            .unwrap();
        }
        for (n, status) in [
            "backlog",
            "todo",
            "in_progress",
            "in_review",
            "done",
            "canceled",
        ]
        .iter()
        .enumerate()
        {
            conn.execute(
                "INSERT INTO issues (key, project_id, number, epic_id, title, description, status,
                   assignee_id, rank, creator_id, created_at, updated_at, paused_by, paused_at,
                   claim_member, claim_session, claim_label, claim_expires_at, claim_at, due_date)
                 VALUES (?1, 'p_1', ?2, 'e_1', ?3, 'text', ?4, 'm_1', ?5, 'm_2', 10, 20, 'm_3', 30,
                   'm_1', 'pi:1', 'label', 40, 50, '2026-01-02')",
                rusqlite::params![
                    format!("ZIR-{}", n + 1),
                    n as i64 + 1,
                    format!("Issue {n}"),
                    status,
                    format!("m{n}")
                ],
            )
            .unwrap();
        }
        conn
    }

    type Row = Vec<rusqlite::types::Value>;

    fn issue_rows(conn: &Connection) -> Vec<Row> {
        // The columns of the version that rebuilt the table: later migrations add more.
        let mut stmt = conn
            .prepare(
                "SELECT key, project_id, number, epic_id, title, description, status, assignee_id,
                   rank, creator_id, created_at, updated_at, paused_by, paused_at, claim_member,
                   claim_session, claim_label, claim_expires_at, claim_at, due_date
                 FROM issues ORDER BY key",
            )
            .unwrap();
        let width = stmt.column_count();
        stmt.query_map([], |r| (0..width).map(|i| r.get(i)).collect())
            .unwrap()
            .collect::<rusqlite::Result<_>>()
            .unwrap()
    }

    #[test]
    fn rebuilding_issues_keeps_every_row_column_and_index_and_admits_waiting() {
        let mut conn = before_waiting();
        let rows = issue_rows(&conn);
        let indexes = |conn: &Connection| -> Vec<(String, String)> {
            let mut stmt = conn
                .prepare("SELECT name, sql FROM sqlite_master WHERE tbl_name = 'issues' AND type = 'index' AND sql IS NOT NULL ORDER BY name")
                .unwrap();
            stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))
                .unwrap()
                .collect::<rusqlite::Result<_>>()
                .unwrap()
        };
        let indexes_before = indexes(&conn);
        assert_eq!(indexes_before.len(), 3);

        migrate(&mut conn).unwrap();

        assert_eq!(issue_rows(&conn), rows);
        // Later migrations may add indexes of their own.
        let kept: Vec<_> = indexes(&conn)
            .into_iter()
            .filter(|index| indexes_before.iter().any(|(name, _)| *name == index.0))
            .collect();
        assert_eq!(kept, indexes_before);
        let violations: i64 = conn
            .query_row("SELECT COUNT(*) FROM pragma_foreign_key_check", [], |r| {
                r.get(0)
            })
            .unwrap();
        assert_eq!(violations, 0);

        let status = |value: &str| {
            conn.execute("UPDATE issues SET status = ?1 WHERE key = 'ZIR-1'", [value])
        };
        status("waiting").unwrap();
        assert!(
            status("paused").is_err(),
            "the CHECK still guards the column"
        );
    }
}

#[cfg(test)]
mod copy_tests {
    use rusqlite::Connection;

    use super::SqliteStore;

    fn schema(conn: &Connection) -> Vec<(String, String, Option<String>)> {
        let mut stmt = conn
            .prepare("SELECT type, name, sql FROM sqlite_master ORDER BY type, name")
            .unwrap();
        let rows = stmt
            .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))
            .unwrap();
        rows.map(|r| r.unwrap()).collect()
    }

    fn migrations(conn: &Connection) -> Vec<i64> {
        let mut stmt = conn
            .prepare("SELECT version FROM schema_migrations ORDER BY version")
            .unwrap();
        let rows = stmt.query_map([], |r| r.get(0)).unwrap();
        rows.map(|r| r.unwrap()).collect()
    }

    fn foreign_keys(conn: &Connection) -> i64 {
        conn.query_row("PRAGMA foreign_keys", [], |r| r.get(0))
            .unwrap()
    }

    fn member_count(conn: &Connection) -> i64 {
        conn.query_row("SELECT COUNT(*) FROM members", [], |r| r.get(0))
            .unwrap()
    }

    #[test]
    fn a_copy_equals_a_freshly_migrated_store() {
        let fresh = SqliteStore::open_in_memory().unwrap();
        let copy = SqliteStore::open_in_memory_copy().unwrap();
        let (fresh, copy) = (fresh.conn(), copy.conn());
        assert_eq!(schema(&copy), schema(&fresh));
        assert_eq!(migrations(&copy), migrations(&fresh));
        assert_eq!(foreign_keys(&copy), 1);
        assert_eq!(member_count(&copy), member_count(&fresh));
    }

    #[test]
    fn two_copies_are_independent() {
        let first = SqliteStore::open_in_memory_copy().unwrap();
        let second = SqliteStore::open_in_memory_copy().unwrap();
        let before = member_count(&second.conn());
        first
            .conn()
            .execute(
                "INSERT INTO members (id, kind, name, short, avatar, role, created_at)
                 VALUES ('m_copy', 'human', 'Copy', 'CP', 'blue', 'member', 1)",
                [],
            )
            .unwrap();
        assert_eq!(member_count(&first.conn()), before + 1);
        assert_eq!(member_count(&second.conn()), before);
    }
}
