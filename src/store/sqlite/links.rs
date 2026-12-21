//! Links between issues and the index of issue keys named in text: how both are
//! projected from the log and read back.

use rusqlite::{params, Connection};

use crate::error::Result;
use crate::events::{self, CommentCreated, IssueCreated, IssueLinkChanged, IssueUpdated, Kept};
use crate::mentions::issue_keys;
use crate::model::{Event, IssueLink, LinkKind, Mention};

/// What `comment_id` holds for a mention in the description.
const IN_DESCRIPTION: &str = "";

/// Whether the event changes links or mentions, and is projected here.
pub fn project(conn: &Connection, event: &Event) -> Result<bool> {
    match event.kind.as_str() {
        events::ISSUE_LINKED => {
            let p: IssueLinkChanged = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "INSERT OR IGNORE INTO issue_links (kind, from_key, to_key, seq) VALUES (?1, ?2, ?3, ?4)",
                params![p.kind.as_str(), p.from, p.to, event.seq],
            )?;
        }
        events::ISSUE_UNLINKED => {
            let p: IssueLinkChanged = serde_json::from_value(event.payload.clone())?;
            conn.execute(
                "DELETE FROM issue_links WHERE kind = ?1 AND from_key = ?2 AND to_key = ?3",
                params![p.kind.as_str(), p.from, p.to],
            )?;
        }
        _ => return Ok(false),
    }
    Ok(true)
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
    let mut stmt =
        conn.prepare("SELECT to_key FROM issue_mentions WHERE from_key = ?1 AND comment_id = ?2")?;
    let had = stmt
        .query_map(params![key, IN_DESCRIPTION], |r| r.get::<_, String>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    for gone in had.iter().filter(|to| !named.contains(to)) {
        conn.execute(
            "DELETE FROM issue_mentions WHERE from_key = ?1 AND to_key = ?2 AND comment_id = ?3",
            params![key, gone, IN_DESCRIPTION],
        )?;
    }
    for to in named.iter().filter(|to| !had.contains(to)) {
        insert(conn, event, key, to, IN_DESCRIPTION)?;
    }
    Ok(())
}

fn insert(conn: &Connection, event: &Event, from: &str, to: &str, comment_id: &str) -> Result<()> {
    conn.execute(
        "INSERT OR IGNORE INTO issue_mentions (from_key, to_key, comment_id, actor, at, seq)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
        params![from, to, comment_id, event.actor, event.at, event.seq],
    )?;
    Ok(())
}

/// A deleted issue leaves no link and no mention, its own or of it.
pub fn forget_issue(conn: &Connection, key: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM issue_links WHERE from_key = ?1 OR to_key = ?1",
        params![key],
    )?;
    conn.execute(
        "DELETE FROM issue_mentions WHERE from_key = ?1 OR to_key = ?1",
        params![key],
    )?;
    Ok(())
}

/// The same, for every issue of a project that is going.
pub fn forget_project(conn: &Connection, project_id: &str) -> Result<()> {
    conn.execute(
        "DELETE FROM issue_links WHERE from_key IN (SELECT key FROM issues WHERE project_id = ?1)
           OR to_key IN (SELECT key FROM issues WHERE project_id = ?1)",
        params![project_id],
    )?;
    conn.execute(
        "DELETE FROM issue_mentions WHERE from_key IN (SELECT key FROM issues WHERE project_id = ?1)
           OR to_key IN (SELECT key FROM issues WHERE project_id = ?1)",
        params![project_id],
    )?;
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

fn link_from_row(r: &rusqlite::Row) -> rusqlite::Result<IssueLink> {
    let kind: String = r.get(0)?;
    Ok(IssueLink {
        kind: LinkKind::parse(&kind).unwrap_or(LinkKind::Relates),
        from: r.get(1)?,
        to: r.get(2)?,
    })
}

/// Every link, oldest first.
pub fn links(conn: &Connection) -> Result<Vec<IssueLink>> {
    let mut stmt = conn.prepare(
        "SELECT kind, from_key, to_key FROM issue_links ORDER BY seq, kind, from_key, to_key",
    )?;
    let rows = stmt.query_map([], link_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The links an issue is in, either way round.
pub fn links_of(conn: &Connection, key: &str) -> Result<Vec<IssueLink>> {
    let mut stmt = conn.prepare(
        "SELECT kind, from_key, to_key FROM issue_links WHERE from_key = ?1 OR to_key = ?1
         ORDER BY seq, kind, from_key, to_key",
    )?;
    let rows = stmt.query_map([key], link_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The links an issue is in, either way round, each with its `seq`.
pub fn kept_links_of(conn: &Connection, key: &str) -> Result<Vec<Kept<IssueLink>>> {
    let mut stmt = conn.prepare(
        "SELECT kind, from_key, to_key, seq FROM issue_links WHERE from_key = ?1 OR to_key = ?1
         ORDER BY seq, kind, from_key, to_key",
    )?;
    let rows = stmt.query_map([key], |r| {
        Ok(Kept {
            seq: r.get(3)?,
            row: link_from_row(r)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The mentions an issue is in, either way round, each with its `seq`.
pub fn kept_mentions_of(conn: &Connection, key: &str) -> Result<Vec<Kept<Mention>>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS}, seq FROM issue_mentions WHERE from_key = ?1 OR to_key = ?1
         ORDER BY seq, from_key, to_key"
    ))?;
    let rows = stmt.query_map([key], |r| {
        Ok(Kept {
            seq: r.get(5)?,
            row: mention_from_row(r)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Put back the links and mentions a restore keeps, with their own `seq`.
pub fn restore(
    conn: &Connection,
    links: &[Kept<IssueLink>],
    mentions: &[Kept<Mention>],
) -> Result<()> {
    for l in links {
        conn.execute(
            "INSERT OR IGNORE INTO issue_links (kind, from_key, to_key, seq) VALUES (?1, ?2, ?3, ?4)",
            params![l.row.kind.as_str(), l.row.from, l.row.to, l.seq],
        )?;
    }
    for m in mentions {
        conn.execute(
            "INSERT OR IGNORE INTO issue_mentions (from_key, to_key, comment_id, actor, at, seq)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                m.row.from,
                m.row.to,
                m.row.comment_id.as_deref().unwrap_or(IN_DESCRIPTION),
                m.row.actor,
                m.row.at,
                m.seq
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
    })
}

const MENTION_COLUMNS: &str = "from_key, to_key, comment_id, actor, at";

/// Every mention, oldest first.
pub fn mentions(conn: &Connection) -> Result<Vec<Mention>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS} FROM issue_mentions ORDER BY seq, from_key, to_key"
    ))?;
    let rows = stmt.query_map([], mention_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Where `key` is named, oldest first.
pub fn mentions_of(conn: &Connection, key: &str) -> Result<Vec<Mention>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {MENTION_COLUMNS} FROM issue_mentions WHERE to_key = ?1 ORDER BY seq, from_key"
    ))?;
    let rows = stmt.query_map([key], mention_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}
