//! Workspaces and who is in them.

use rusqlite::{params, Connection, OptionalExtension, Row, ToSql};
use serde::Serialize;

use super::{append_event, scope};
use crate::error::Result;
use crate::events::{
    self, WorkspaceCreated, WorkspaceMemberAdded, WorkspaceMemberRemoved, WorkspaceRoleChanged,
};
use crate::model::{
    CodeKind, Kind, MemberId, Membership, MyWorkspace, NewEvent, Workspace, WorkspaceRole,
    SYSTEM_ACTOR,
};
use crate::workspace;

const WORKSPACE_COLUMNS: &str = "id, name, slug, created_at, deleted_at";
const MEMBERSHIP_COLUMNS: &str = "workspace_id, member_id, role, joined_at, ended_at";

fn workspace_from_row(r: &Row) -> rusqlite::Result<Workspace> {
    Ok(Workspace {
        id: r.get(0)?,
        name: r.get(1)?,
        slug: r.get(2)?,
        created_at: r.get(3)?,
        deleted_at: r.get(4)?,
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

/// Every live workspace, the oldest first.
pub fn workspaces(conn: &Connection) -> Result<Vec<Workspace>> {
    let mut all = ever(conn)?;
    all.retain(|w| w.deleted_at.is_none());
    Ok(all)
}

/// Every workspace there was, deleted ones too, the oldest first.
fn ever(conn: &Connection) -> Result<Vec<Workspace>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {WORKSPACE_COLUMNS} FROM workspaces ORDER BY rowid"
    ))?;
    let rows = stmt.query_map([], workspace_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The live workspace with this slug, else the last deleted one that had it.
pub fn by_slug(conn: &Connection, slug: &str) -> Result<Option<Workspace>> {
    let found = conn.query_row(
        &format!(
            "SELECT {WORKSPACE_COLUMNS} FROM workspaces WHERE slug = ?1
             ORDER BY deleted_at IS NULL DESC, deleted_at DESC, rowid DESC LIMIT 1"
        ),
        [slug],
        workspace_from_row,
    );
    Ok(found.optional()?)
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
                    ORDER BY o.joined_at, o.rowid)),
                w.avatar_image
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
            avatar_image: r.get(5)?,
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
    append(conn, now, events::WORKSPACE_CREATED, &created.id, &created)?;
    // Written here and not by the projection, which may know later columns.
    conn.execute(
        "INSERT INTO workspaces (id, name, slug, created_at) VALUES (?1, ?2, ?3, ?4)",
        params![created.id, created.name, created.slug, now],
    )?;
    adopt(conn, &created.id, now)
}

/// After a rollback, an older binary wrote on this database without knowing
/// workspaces. What it made goes to the only workspace there ever was. With
/// more than one, deleted or not, nobody can tell which, so it stays out of
/// sight and the operator is told. The rows it wrote name their issue by key alone: they get its id
/// from the log.
pub fn repair(conn: &Connection, now: i64) -> Result<()> {
    let ever = ever(conn)?;
    if let [only @ Workspace {
        deleted_at: None, ..
    }] = ever.as_slice()
    {
        adopt(conn, &only.id, now)?;
    } else if let Some(rows) = homeless(conn, now)? {
        tracing::warn!(
            "an older binary made these without a workspace, so nobody sees them until the operator assigns them to one: {rows}"
        );
    }
    identify(conn)
}

/// The projections that name an issue by its id, and the column.
const IDENTIFIED: &[(&str, &str)] = &[
    ("comments", "issue_id"),
    ("requests", "issue_id"),
    ("issue_attachments", "issue_id"),
    ("issue_labels", "issue_id"),
    ("issue_pull_requests", "issue_id"),
    ("involvement", "issue_id"),
    ("inbox_marks", "issue_id"),
    ("issue_links", "from_id"),
    ("issue_mentions", "from_id"),
];

/// Give every row that names its issue only by key the id of that issue:
/// after migration 30, and after an older binary wrote.
fn identify(conn: &Connection) -> Result<()> {
    // Not a projection: the newest event with that key says which issue.
    conn.execute(
        "UPDATE OR REPLACE push_issues SET issue_id =
           (SELECT e.issue_id FROM events e
            WHERE e.issue_key = push_issues.issue_key AND e.issue_id IS NOT NULL
            ORDER BY e.seq DESC LIMIT 1)
         WHERE issue_id IS NULL",
        [],
    )?;
    conn.execute("DELETE FROM push_issues WHERE issue_id IS NULL", [])?;
    for (table, column) in IDENTIFIED {
        let missing: bool = conn.query_row(
            &format!("SELECT EXISTS (SELECT 1 FROM {table} WHERE {column} IS NULL)"),
            [],
            |r| r.get(0),
        )?;
        if missing {
            return super::rebuild(conn);
        }
    }
    Ok(())
}

/// Every project with this key that ever was in the workspace. One made in no
/// workspace counts everywhere: it may still land here. A project's key is the
/// last it was given: an empty personal project may have given one up (law 11).
pub fn projects_ever_keyed(
    conn: &Connection,
    workspace_id: &str,
    key: &str,
) -> Result<Vec<String>> {
    let mut stmt = conn.prepare(
        "SELECT json_extract(e.payload, '$.id') FROM events e
         WHERE e.kind = ?1
           AND ?2 = COALESCE(
                 (SELECT json_extract(u.payload, '$.key.to') FROM events u
                  WHERE u.scope = json_extract(e.payload, '$.id') AND u.kind = ?5
                    AND json_extract(u.payload, '$.key.to') IS NOT NULL
                  ORDER BY u.seq DESC LIMIT 1),
                 json_extract(e.payload, '$.key'))
           AND (e.workspace_id IS NULL OR e.workspace_id = ?3
                OR EXISTS (SELECT 1 FROM events t
                           WHERE t.kind = ?4 AND t.scope = json_extract(e.payload, '$.id')
                             AND json_extract(t.payload, '$.to') = ?3))",
    )?;
    let (created, moved) = (events::PROJECT_CREATED, events::PROJECT_TRANSFERRED);
    let params = params![created, key, workspace_id, moved, events::PROJECT_UPDATED];
    let rows = stmt.query_map(params, |r| r.get(0))?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Put everything and everybody without a workspace in this one.
fn adopt(conn: &Connection, workspace: &str, now: i64) -> Result<()> {
    let kinds = [
        events::PROJECT_CREATED,
        events::LABEL_CREATED,
        events::INBOX_MARKED,
    ];
    let unplaced: bool = conn.query_row(
        "SELECT EXISTS (SELECT 1 FROM events WHERE kind IN (?1, ?2, ?3) AND workspace_id IS NULL)",
        kinds,
        |r| r.get(0),
    )?;
    if unplaced {
        // What happened stays as written: only where it happened is added,
        // with the guard lifted for this transaction alone.
        conn.execute_batch("DROP TRIGGER events_no_update")?;
        conn.execute(
            "UPDATE events SET workspace_id = ?4
             WHERE kind IN (?1, ?2, ?3) AND workspace_id IS NULL",
            params![kinds[0], kinds[1], kinds[2], workspace],
        )?;
        conn.execute_batch(scope::NO_UPDATE)?;
    }
    for table in ["projects", "deleted_projects", "labels"] {
        conn.execute(
            &format!("UPDATE {table} SET workspace_id = ?1 WHERE workspace_id IS NULL"),
            [workspace],
        )?;
    }
    conn.execute(
        "UPDATE codes SET workspace_id = ?1 WHERE workspace_id IS NULL AND kind <> ?2",
        [workspace, CodeKind::Pair.as_str()],
    )?;
    adopt_members(conn, workspace, now)
}

/// Every member who never was in a workspace joins this one, and the ones who
/// are revoked leave it. The first human who is there owns it if nobody does.
fn adopt_members(conn: &Connection, workspace: &str, now: i64) -> Result<()> {
    let members: Vec<(MemberId, bool, bool)> = conn
        .prepare("SELECT id, kind = ?1, revoked_at IS NULL FROM members ORDER BY created_at, id")?
        .query_map([Kind::Human.as_str()], |r| {
            Ok((r.get(0)?, r.get(1)?, r.get(2)?))
        })?
        .collect::<rusqlite::Result<_>>()?;
    let there = memberships(conn, workspace)?;
    let active = |id: &str| members.iter().any(|(m, _, active)| m == id && *active);
    let owned = (there.iter())
        .any(|m| m.role == WorkspaceRole::Owner && m.ended_at.is_none() && active(&m.member_id));
    let left = |id: &str| (there.iter()).any(|m| m.member_id == id && m.ended_at.is_some());
    let owner = (members.iter())
        .find(|(id, human, active)| !owned && *human && *active && !left(id))
        .map(|(id, ..)| id.as_str());

    for (member, _, active) in &members {
        let current = there.iter().find(|m| m.member_id == *member);
        let role = if owner == Some(member) {
            WorkspaceRole::Owner
        } else {
            WorkspaceRole::Member
        };
        match current {
            None => {
                let added = WorkspaceMemberAdded {
                    id: workspace.into(),
                    member: member.clone(),
                    role,
                };
                append(conn, now, events::WORKSPACE_MEMBER_ADDED, workspace, &added)?;
                conn.execute(
                    "INSERT INTO memberships (workspace_id, member_id, role, joined_at)
                     VALUES (?1, ?2, ?3, ?4)",
                    params![workspace, member, role.as_str(), now],
                )?;
            }
            Some(m) if role == WorkspaceRole::Owner => {
                let changed = WorkspaceRoleChanged {
                    id: workspace.into(),
                    member: member.clone(),
                    from: m.role,
                    to: role,
                };
                append(
                    conn,
                    now,
                    events::WORKSPACE_ROLE_CHANGED,
                    workspace,
                    &changed,
                )?;
                conn.execute(
                    "UPDATE memberships SET role = ?3 WHERE workspace_id = ?1 AND member_id = ?2",
                    params![workspace, member, role.as_str()],
                )?;
            }
            Some(_) => {}
        }
        if !active && current.is_none_or(|m| m.ended_at.is_none()) {
            let removed = WorkspaceMemberRemoved {
                id: workspace.into(),
                member: member.clone(),
            };
            append(
                conn,
                now,
                events::WORKSPACE_MEMBER_REMOVED,
                workspace,
                &removed,
            )?;
            conn.execute(
                "UPDATE memberships SET ended_at = ?3 WHERE workspace_id = ?1 AND member_id = ?2",
                params![workspace, member, now],
            )?;
        }
    }
    Ok(())
}

/// What is in no workspace, named for the operator. A code is named by its
/// maker, never by its hash.
fn homeless(conn: &Connection, now: i64) -> Result<Option<String>> {
    let named = |what: &str, sql: &str, args: &[&dyn ToSql]| -> Result<Option<String>> {
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map(args, |r| r.get::<_, String>(0))?;
        let names = rows.collect::<rusqlite::Result<Vec<_>>>()?.join(", ");
        Ok((!names.is_empty()).then(|| format!("{what} {names}")))
    };
    let found = [
        named(
            "projects",
            "SELECT key || ' (' || id || ')' FROM projects WHERE workspace_id IS NULL
             ORDER BY created_at, id",
            &[],
        )?,
        named(
            "labels",
            "SELECT name FROM labels WHERE workspace_id IS NULL ORDER BY created_at, name",
            &[],
        )?,
        named(
            "codes",
            "SELECT kind || ' by ' || created_by FROM codes
             WHERE workspace_id IS NULL AND kind <> ?1 AND used_at IS NULL AND expires_at > ?2
             ORDER BY created_at",
            &[&CodeKind::Pair.as_str(), &now],
        )?,
        named(
            "members",
            "SELECT name || ' (' || id || ')' FROM members
             WHERE id NOT IN (SELECT member_id FROM memberships) ORDER BY created_at, id",
            &[],
        )?,
    ];
    let found: Vec<String> = found.into_iter().flatten().collect();
    Ok((!found.is_empty()).then(|| found.join("; ")))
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
            issue: None,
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

    use super::super::SqliteStore;
    use super::IDENTIFIED;
    use crate::apply::fixtures::{ByKey, Team, T0};
    use crate::model::{
        Actor, Block, Command, InboxMark, IssueDraft, IssuePatch, LinkRef, Relation,
    };
    use crate::push::notify;
    use crate::store::Store;

    /// The version that brought workspaces.
    const WORKSPACES_VERSION: i64 = 29;
    /// The version from which one can be deleted.
    const DELETED_VERSION: i64 = 32;

    /// A database as the version before workspaces left it, empty.
    fn before_workspaces() -> Connection {
        SqliteStore::before_version(WORKSPACES_VERSION)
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

    /// What the busy issue has none of.
    const UNUSED: &[&str] = &["issue_attachments"];

    /// How many rows and events should be in the only workspace and are not.
    const HOMELESS: &str = "SELECT CAST(count(*) AS TEXT) FROM (
         SELECT workspace_id FROM projects UNION ALL SELECT workspace_id FROM deleted_projects
         UNION ALL SELECT workspace_id FROM labels
         UNION ALL SELECT workspace_id FROM codes WHERE kind <> 'pair'
         UNION ALL SELECT workspace_id FROM events
           WHERE kind IN ('project.created', 'label.created', 'inbox.marked')
       ) WHERE workspace_id IS NOT (SELECT id FROM workspaces)";

    const MEMBERSHIPS: &str =
        "SELECT group_concat(member_id || ' ' || role || ' ' || (ended_at IS NULL), ', ')
         FROM (SELECT * FROM memberships ORDER BY member_id)";

    fn count(conn: &Connection, table: &str) -> i64 {
        conn.query_row(&format!("SELECT count(*) FROM {table}"), [], |r| r.get(0))
            .unwrap()
    }

    /// The server starts again on the same database.
    fn restarted(store: SqliteStore) -> SqliteStore {
        let conn = store.conn.into_inner().unwrap();
        SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap()
    }

    /// What a binary from before workspaces writes on a migrated database,
    /// when it is put back for a while.
    fn older_binary_writes(conn: &Connection) {
        member(conn, 20, "m_late", "agent", None);
        member(conn, 21, "m_left", "agent", Some(22));
        project(conn, 23, "p_new", "m_ana", None);
        conn.execute_batch(
            "INSERT INTO labels (name, created_at) VALUES ('Late', 24);
             INSERT INTO codes (code_hash, kind, created_by, created_at, expires_at)
               VALUES ('c', 'connect', 'm_ana', 24, 9999999999999),
                      ('p', 'pair', 'm_ana', 24, 9999999999999);",
        )
        .unwrap();
        let (label, marks) = (json!({ "name": "Late" }), json!({ "marks": [] }));
        event(conn, 24, "m_ana", "label.created", None, &label);
        event(conn, 25, "m_ana", "inbox.marked", None, &marks);
    }

    fn revoke(conn: &Connection, at: i64, id: &str) {
        conn.execute(
            "UPDATE members SET revoked_at = ?1 WHERE id = ?2",
            params![at, id],
        )
        .unwrap();
        let gone = json!({ "id": id });
        event(conn, at, "system", "member.revoked", None, &gone);
    }

    #[test]
    fn what_an_older_binary_made_goes_to_the_only_workspace() {
        let conn = before_workspaces();
        member(&conn, 1, "m_ana", "human", None);
        member(&conn, 2, "m_bo", "human", None);
        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();
        older_binary_writes(&store.conn());
        revoke(&store.conn(), 26, "m_bo");
        let log = "SELECT seq, at, actor, kind, issue_key, payload, scope FROM events ORDER BY seq";
        let before = rows(&store.conn(), log);

        let store = restarted(store);

        {
            let conn = &store.conn();
            assert_eq!(rows(conn, log)[..before.len()], before[..]);
            assert_eq!(text(conn, HOMELESS), "0");
            assert_eq!(
                text(conn, MEMBERSHIPS),
                "m_ana owner 1, m_bo member 0, m_late member 1, m_left member 0"
            );
            let pairing = "SELECT count(*) FROM codes WHERE kind = 'pair' AND workspace_id IS NULL";
            assert_eq!(conn.query_row(pairing, [], |r| r.get(0)), Ok(1));
        }
        let live = projected(&store.conn());
        store.rebuild_projections().unwrap();
        assert_eq!(projected(&store.conn()), live);

        let events = count(&store.conn(), "events");
        let store = restarted(store);
        assert_eq!(count(&store.conn(), "events"), events, "once is enough");
    }

    /// An issue with something of every kind that names an issue.
    fn busy_issue() -> Team {
        let team = Team::new();
        let (ana, bo) = (team.human(), Actor::Member(team.bo.clone()));
        let run = |actor: &Actor, command| team.run(actor, command, T0 + 1).unwrap();
        run(&ana, Command::CreateLabel { name: "bug".into() });
        run(
            &ana,
            Command::CreateIssue(IssueDraft {
                project_id: team.project().id,
                title: "Second".into(),
                description: Some(format!("Like {}", team.issue)),
                labels: vec!["bug".into()],
                ..IssueDraft::default()
            }),
        );
        let link = LinkRef {
            relation: Relation::Relates,
            key: "TST-2".into(),
        };
        run(
            &ana,
            Command::UpdateIssue {
                key: team.issue.clone(),
                patch: IssuePatch {
                    add_links: vec![link],
                    pull_requests_add: vec!["https://github.com/a/b/pull/1".into()],
                    ..IssuePatch::default()
                },
            },
        );
        run(
            &bo,
            Command::CreateComment {
                idempotency_key: None,
                issue_key: team.issue.clone(),
                body: format!("@{{{}}} see TST-2", team.ana),
                attachments: vec![],
                reply_to: None,
            },
        );
        let ask = Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: team.ana.clone(),
            title: "Which?".into(),
            app: None,
            blocks: vec![Block::FreeText {
                id: String::new(),
                label: None,
                placeholder: None,
                optional: false,
            }],
        };
        run(&team.agent(), ask);
        let head = team.store.head_seq().unwrap();
        let marks = vec![InboxMark::asked(&team.issue, head - 1, 0)];
        run(&ana, Command::MarkInbox { marks });
        notify::step(&team.store, T0 + 2, 0).unwrap();
        team
    }

    #[test]
    fn a_row_that_names_its_issue_by_key_alone_gets_its_id_at_the_next_start() {
        let mut team = busy_issue();
        let ids = |conn: &Connection| -> Vec<Vec<Vec<String>>> {
            (IDENTIFIED.iter().chain(&[("push_issues", "issue_id")]))
                .map(|(table, id)| rows(conn, &format!("SELECT {id} FROM {table} ORDER BY 1")))
                .collect()
        };
        let named = ids(&team.store.conn());
        let seen = team.store.snapshot().unwrap();
        for (table, column) in IDENTIFIED {
            // As the migration leaves them, and an older binary writes them.
            let cleared = team
                .store
                .conn()
                .execute(&format!("UPDATE {table} SET {column} = NULL"), [])
                .unwrap();
            assert!(cleared > 0 || UNUSED.contains(table), "nothing in {table}");
        }
        team.store
            .raw_exec_for_tests("UPDATE push_issues SET issue_id = NULL")
            .unwrap();

        team.store = restarted(team.store);

        assert_eq!(ids(&team.store.conn()), named);
        assert_eq!(team.store.snapshot().unwrap(), seen);
        let issue = team.store.id_of(&team.issue);
        assert_eq!(team.store.issue_links(&issue).unwrap().len(), 1);
        assert_eq!(team.store.issue_mentions(&issue).unwrap().len(), 1);
    }

    #[test]
    fn a_workspace_an_older_binary_left_without_an_owner_gets_one() {
        // The first human of all joins.
        let store = SqliteStore::open_in_memory().unwrap();
        member(&store.conn(), 1, "m_bot", "agent", None);
        member(&store.conn(), 2, "m_ana", "human", None);
        let store = restarted(store);
        assert_eq!(
            text(&store.conn(), MEMBERSHIPS),
            "m_ana owner 1, m_bot member 1"
        );

        // The only owner is revoked. Someone was there before the newcomer,
        // and before them someone who left.
        member(&store.conn(), 3, "m_al", "human", None);
        member(&store.conn(), 4, "m_bo", "human", None);
        let store = restarted(store);
        {
            let conn = &store.conn();
            let id = text(conn, "SELECT id FROM workspaces");
            let left = json!({ "id": id, "member": "m_al" });
            let removed = crate::events::WORKSPACE_MEMBER_REMOVED;
            super::append(conn, 4, removed, &id, &left).unwrap();
            conn.execute_batch("UPDATE memberships SET ended_at = 4 WHERE member_id = 'm_al'")
                .unwrap();
            revoke(conn, 4, "m_ana");
        }
        member(&store.conn(), 5, "m_cy", "human", None);
        let store = restarted(store);
        assert_eq!(
            text(&store.conn(), MEMBERSHIPS),
            "m_al member 0, m_ana owner 0, m_bo owner 1, m_bot member 1, m_cy member 1"
        );
        let live = projected(&store.conn());
        store.rebuild_projections().unwrap();
        assert_eq!(projected(&store.conn()), live);
    }

    #[test]
    fn with_two_workspaces_what_an_older_binary_made_is_named_and_left() {
        let conn = before_workspaces();
        member(&conn, 1, "m_ana", "human", None);
        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();
        assert_eq!(super::homeless(&store.conn(), 100).unwrap(), None);
        store
            .conn()
            .execute_batch(
                "INSERT INTO workspaces (id, name, slug, created_at) VALUES ('w_2', 'Home', 'home', 9)",
            )
            .unwrap();
        older_binary_writes(&store.conn());
        let events = count(&store.conn(), "events");

        let store = restarted(store);

        let conn = &store.conn();
        assert_eq!(count(conn, "events"), events);
        assert_eq!(text(conn, MEMBERSHIPS), "m_ana owner 1");
        assert_eq!(
            super::homeless(conn, 100).unwrap().unwrap(),
            "projects P_M_LATE (p_m_late), P_M_LEFT (p_m_left), P_NEW (p_new); labels Late; \
             codes connect by m_ana; members m_late (m_late), m_left (m_left)"
        );
    }

    #[test]
    fn a_start_with_one_live_workspace_left_brings_nobody_from_a_deleted_one_to_it() {
        let team = Team::new();
        let home = Command::CreateWorkspace {
            name: "Home".into(),
            slug: "home".into(),
        };
        team.run(&team.human(), home, T0).unwrap();
        let guest = Command::JoinAgent {
            name: "Guest".into(),
            avatar: "orbit".into(),
            avatar_image: None,
        };
        team.run_in(&team.human(), "home", guest, T0).unwrap();
        team.run_in(&team.human(), "home", Command::DeleteWorkspace, T0)
            .unwrap();
        let before = projected(&team.store.conn());

        let store = restarted(team.store);

        assert_eq!(projected(&store.conn()), before);
    }

    #[test]
    fn workspaces_from_before_a_delete_was_possible_are_all_live_and_unique_by_slug() {
        let conn = SqliteStore::before_version(DELETED_VERSION);
        conn.execute_batch(
            "INSERT INTO workspaces (id, name, slug, created_at)
             VALUES ('w_2', 'Zirkular', 'zirkular', 7), ('w_1', 'Home', 'home', 9)",
        )
        .unwrap();

        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

        let conn = &store.conn();
        let kept =
            "SELECT group_concat(concat_ws(' ', id, name, slug, created_at, deleted_at), ', ')
                    FROM (SELECT * FROM workspaces ORDER BY rowid)";
        assert_eq!(text(conn, kept), "w_2 Zirkular zirkular 7, w_1 Home home 9");
        let another = |slug: &str| {
            conn.execute(
                "INSERT INTO workspaces (id, name, slug, created_at) VALUES ('w_3', 'X', ?1, 9)",
                [slug],
            )
        };
        another("home").unwrap_err();
        conn.execute_batch("UPDATE workspaces SET deleted_at = 10 WHERE slug = 'home'")
            .unwrap();
        another("home").unwrap();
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
                1 + 4 + 1 + 1,
                "the workspace, a membership each, one ended, the agent's project deleted"
            );
            assert_eq!(
                text(conn, "SELECT name || '/' || slug FROM workspaces"),
                "Zirkular/zirkular"
            );
            assert_eq!(
                text(conn, MEMBERSHIPS),
                "m_ana owner 1, m_bo member 1, m_bot member 1, m_gone member 0"
            );
            assert_eq!(text(conn, HOMELESS), "0");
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
