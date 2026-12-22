//! Links between issues and the index of issue keys named in text: how both are
//! projected from the log and read back.

use rusqlite::{params, Connection, OptionalExtension};

use crate::error::Result;
use crate::events::{self, CommentCreated, IssueCreated, IssueLinkChanged, IssueUpdated, Kept};
use crate::mentions::issue_keys;
use crate::model::{Event, IssueId, IssueLink, LinkKind, Mention};

use super::project::issue_id;

/// What `comment_id` holds for a mention in the description.
const IN_DESCRIPTION: &str = "";

/// The mentions of the issue `?1` with the key `?2`, on `issue_mentions`
/// aliased `m`: a text means the issue of its own workspace (law 11).
const OF_ISSUE: &str = "(m.to_key = ?2 AND EXISTS (
  SELECT 1 FROM issues i JOIN projects p ON p.id = i.project_id
  WHERE i.id = m.from_id AND p.workspace_id IS (
    SELECT o.workspace_id FROM projects o WHERE o.id = substr(?1, 1, instr(?1, '/') - 1))))";

/// Whether the event changes links or mentions, and is projected here.
pub fn project(conn: &Connection, event: &Event) -> Result<bool> {
    match event.kind.as_str() {
        events::ISSUE_LINKED => {
            let p: IssueLinkChanged = serde_json::from_value(event.payload.clone())?;
            insert_link(conn, issue_id(event)?, p.kind, &p.from, &p.to, event.seq)?;
        }
        events::ISSUE_UNLINKED => {
            let p: IssueLinkChanged = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "DELETE FROM issue_links WHERE kind = ?1 AND from_id = ?2 AND to_id = ?3",
                params![
                    p.kind.as_str(),
                    issue_id(event)?.beside(&p.from),
                    issue_id(event)?.beside(&p.to)
                ],
            )?;
        }
        _ => return Ok(false),
    }
    Ok(true)
}

/// Links stay inside one project: `beside` is any issue of it.
fn insert_link(
    conn: &Connection,
    beside: &IssueId,
    kind: LinkKind,
    from: &str,
    to: &str,
    seq: i64,
) -> Result<()> {
    conn.execute(
        "INSERT OR IGNORE INTO issue_links (kind, from_key, to_key, seq, from_id, to_id)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
        params![
            kind.as_str(),
            from,
            to,
            seq,
            beside.beside(from),
            beside.beside(to)
        ],
    )?;
    Ok(())
}

/// Keep the mention index in step with an event that wrote text.
pub fn index_text(conn: &Connection, event: &Event) -> Result<()> {
    let Some(key) = event.issue_key.as_deref() else {
        return Ok(());
    };
    match event.kind.as_str() {
        events::ISSUE_CREATED => {
            let p: IssueCreated = serde_json::from_value(event.payload.clone())?;
            set_description_mentions(conn, event, key, &p.description)?;
        }
        events::ISSUE_UPDATED => {
            let p: IssueUpdated = serde_json::from_value(event.payload.clone())?;
            if let Some(d) = p.description {
                set_description_mentions(conn, event, key, &d.to)?;
            }
        }
        events::COMMENT_CREATED => {
            let p: CommentCreated = serde_json::from_value(event.payload.clone())?;
            for to in issue_keys(&p.body).iter().filter(|to| *to != key) {
                insert(conn, event, key, to, &p.id)?;
            }
        }
        _ => {}
    }
    Ok(())
}

/// The description names exactly `text`'s keys: a key it dropped goes, a key it
/// still names keeps the time it was first written.
fn set_description_mentions(conn: &Connection, event: &Event, key: &str, text: &str) -> Result<()> {
    let named: Vec<String> = issue_keys(text)
        .into_iter()
        .filter(|to| to != key)
        .collect();
    // The backfill of version 9 runs before issues had ids.
    let (column, from) = match &event.issue {
        Some(id) => ("from_id", id.as_str()),
        None => ("from_key", key),
    };
    let mut stmt = conn.prepare(&format!(
        "SELECT to_key FROM issue_mentions WHERE {column} = ?1 AND comment_id = ?2"
    ))?;
    let had = stmt
        .query_map(params![from, IN_DESCRIPTION], |r| r.get::<_, String>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    for gone in had.iter().filter(|to| !named.contains(to)) {
        conn.execute(
            &format!(
                "DELETE FROM issue_mentions
                 WHERE {column} = ?1 AND to_key = ?2 AND comment_id = ?3"
            ),
            params![from, gone, IN_DESCRIPTION],
        )?;
    }
    for to in named.iter().filter(|to| !had.contains(to)) {
        insert(conn, event, key, to, IN_DESCRIPTION)?;
    }
    Ok(())
}

fn insert(conn: &Connection, event: &Event, from: &str, to: &str, comment_id: &str) -> Result<()> {
    let row = params![from, to, comment_id, event.actor, event.at, event.seq];
    match &event.issue {
        None => conn.execute(
            "INSERT OR IGNORE INTO issue_mentions (from_key, to_key, comment_id, actor, at, seq)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            row,
        )?,
        Some(id) => conn.execute(
            "INSERT OR IGNORE INTO issue_mentions
               (from_key, to_key, comment_id, actor, at, seq, from_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![from, to, comment_id, event.actor, event.at, event.seq, id],
        )?,
    };
    Ok(())
}

/// A deleted issue leaves no link and no mention, its own or of it. The issue
/// must still be there.
pub fn forget_issue(conn: &Connection, id: &IssueId) -> Result<()> {
    conn.execute(
        "DELETE FROM issue_links WHERE from_id = ?1 OR to_id = ?1",
        params![id],
    )?;
    conn.execute(
        &format!("DELETE FROM issue_mentions AS m WHERE m.from_id = ?1 OR {OF_ISSUE}"),
        params![id, id.key()],
    )?;
    Ok(())
}

/// The same, for every issue of a project that is going.
pub fn forget_project(conn: &Connection, project_id: &str) -> Result<()> {
    let issues = conn
        .prepare("SELECT id FROM issues WHERE project_id = ?1")?
        .query_map([project_id], |r| r.get(0))?
        .collect::<rusqlite::Result<Vec<IssueId>>>()?;
    for id in &issues {
        forget_issue(conn, id)?;
    }
    Ok(())
}

/// Build the mention index from the log, for a database that had issues before
/// the index existed.
pub fn backfill_mentions(conn: &Connection) -> Result<()> {
    let mut stmt = conn.prepare(
        "SELECT seq, at, actor, kind, issue_key, payload FROM events
         WHERE kind IN (?1, ?2, ?3) ORDER BY seq",
    )?;
    let rows = stmt.query_map(
        params![
            events::ISSUE_CREATED,
            events::ISSUE_UPDATED,
            events::COMMENT_CREATED
        ],
        |r| {
            let payload: String = r.get(5)?;
            Ok(Event {
                seq: r.get(0)?,
                at: r.get(1)?,
                actor: r.get(2)?,
                kind: r.get(3)?,
                issue_key: r.get(4)?,
                issue: None,
                payload: serde_json::from_str(&payload).unwrap_or(serde_json::Value::Null),
                workspace_id: None,
            })
        },
    )?;
    for event in rows.collect::<rusqlite::Result<Vec<_>>>()? {
        index_text(conn, &event)?;
    }
    // Issues deleted since took their text with them.
    conn.execute(
        "DELETE FROM issue_mentions
         WHERE from_key NOT IN (SELECT key FROM issues) OR to_key NOT IN (SELECT key FROM issues)",
        [],
    )?;
    Ok(())
}

const LINK_COLUMNS: &str = "kind, from_key, to_key, from_id";
const LINK_ORDER: &str = "seq, kind, from_key, to_key, from_id";

fn link_from_row(r: &rusqlite::Row) -> rusqlite::Result<IssueLink> {
    let kind: String = r.get(0)?;
    Ok(IssueLink {
        kind: LinkKind::parse(&kind).unwrap_or(LinkKind::Relates),
        from: r.get(1)?,
        to: r.get(2)?,
        project_id: r.get::<_, IssueId>(3)?.project().to_string(),
    })
}

/// Every link, oldest first.
pub fn links(conn: &Connection) -> Result<Vec<IssueLink>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {LINK_COLUMNS} FROM issue_links ORDER BY {LINK_ORDER}"
    ))?;
    let rows = stmt.query_map([], link_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The links an issue is in, either way round.
pub fn links_of(conn: &Connection, id: &IssueId) -> Result<Vec<IssueLink>> {
    let kept = kept_links_of(conn, id)?;
    Ok(kept.into_iter().map(|k| k.row).collect())
}

/// The links an issue is in, either way round, each with its `seq`.
pub fn kept_links_of(conn: &Connection, id: &IssueId) -> Result<Vec<Kept<IssueLink>>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {LINK_COLUMNS}, seq FROM issue_links WHERE from_id = ?1 OR to_id = ?1
         ORDER BY {LINK_ORDER}"
    ))?;
    let rows = stmt.query_map([id], |r| {
        Ok(Kept {
            seq: r.get(4)?,
            row: link_from_row(r)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The mentions an issue is in, either way round, each with its `seq`.
pub fn kept_mentions_of(conn: &Connection, id: &IssueId) -> Result<Vec<Kept<Mention>>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS}, seq FROM issue_mentions m WHERE m.from_id = ?1 OR {OF_ISSUE}
         ORDER BY {MENTION_ORDER}"
    ))?;
    let rows = stmt.query_map(params![id, id.key()], |r| {
        Ok(Kept {
            seq: r.get(6)?,
            row: mention_from_row(r)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Put back the links and mentions a restore keeps, with their own `seq`.
/// `issue` is the one that comes back; its project is there.
pub fn restore(
    conn: &Connection,
    issue: &IssueId,
    links: &[Kept<IssueLink>],
    mentions: &[Kept<Mention>],
) -> Result<()> {
    for l in links {
        insert_link(conn, issue, l.row.kind, &l.row.from, &l.row.to, l.seq)?;
    }
    let project_of = |key: &str| key.rsplit_once('-').map(|(project, _)| project.to_string());
    for m in mentions {
        // The issue that names it may be of another project of the workspace.
        let from: Option<String> = conn
            .query_row(
                "SELECT id FROM projects WHERE key = ?1
                   AND workspace_id IS (SELECT workspace_id FROM projects WHERE id = ?2)",
                params![project_of(&m.row.from), issue.project()],
                |r| r.get(0),
            )
            .optional()?;
        let Some(from) = from else { continue };
        conn.execute(
            "INSERT OR IGNORE INTO issue_mentions
               (from_key, to_key, comment_id, actor, at, seq, from_id)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
            params![
                m.row.from,
                m.row.to,
                m.row.comment_id.as_deref().unwrap_or(IN_DESCRIPTION),
                m.row.actor,
                m.row.at,
                m.seq,
                IssueId::new(&from, &m.row.from)
            ],
        )?;
    }
    Ok(())
}

fn mention_from_row(r: &rusqlite::Row) -> rusqlite::Result<Mention> {
    let comment_id: String = r.get(2)?;
    Ok(Mention {
        from: r.get(0)?,
        to: r.get(1)?,
        comment_id: (comment_id != IN_DESCRIPTION).then_some(comment_id),
        actor: r.get(3)?,
        at: r.get(4)?,
        from_id: r.get(5)?,
    })
}

const MENTION_COLUMNS: &str = "from_key, to_key, comment_id, actor, at, from_id";
const MENTION_ORDER: &str = "seq, from_key, to_key, from_id";

/// Every mention, oldest first.
pub fn mentions(conn: &Connection) -> Result<Vec<Mention>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS} FROM issue_mentions ORDER BY {MENTION_ORDER}"
    ))?;
    let rows = stmt.query_map([], mention_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Where an issue is named, oldest first.
pub fn mentions_of(conn: &Connection, id: &IssueId) -> Result<Vec<Mention>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS} FROM issue_mentions m WHERE {OF_ISSUE} ORDER BY {MENTION_ORDER}"
    ))?;
    let rows = stmt.query_map(params![id, id.key()], mention_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}
