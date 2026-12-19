//! Queries shared by write transactions (`SqliteTx`) and plain reads
//! (`SqliteStore`): both hold a `Connection`.

use std::collections::HashMap;

use rusqlite::{params, Connection, OptionalExtension, Row};

use super::links;
use crate::error::Result;
use crate::events::{IssueSlice, Kept};
use crate::model::{
    sorted_labels, AgentAccess, Answer, Claim, Code, CodeKind, Comment, Epic, Issue, LaneEntry,
    Project, Request, RequestKind, RequestState, Status,
};
use crate::store::{AssigneeFilter, IssueFilter, RequestFilter};

const PROJECT_COLUMNS: &str = "id, key, name, next_number, created_at, owner_id, agents_restricted,
    (SELECT json_group_array(member_id) FROM
       (SELECT member_id FROM project_agents a WHERE a.project_id = projects.id ORDER BY position))";
const EPIC_COLUMNS: &str = "id, project_id, name, description, created_at, archived";

fn project_from_row(r: &Row) -> rusqlite::Result<Project> {
    Ok(Project {
        id: r.get(0)?,
        key: r.get(1)?,
        name: r.get(2)?,
        next_number: r.get(3)?,
        created_at: r.get(4)?,
        owner_id: r.get(5)?,
        agent_access: if r.get(6)? {
            AgentAccess::Selected
        } else {
            AgentAccess::All
        },
        agents: serde_json::from_str(&r.get::<_, String>(7)?).unwrap_or_default(),
    })
}

fn epic_from_row(r: &Row) -> rusqlite::Result<Epic> {
    Ok(Epic {
        id: r.get(0)?,
        project_id: r.get(1)?,
        name: r.get(2)?,
        description: r.get(3)?,
        created_at: r.get(4)?,
        archived: r.get(5)?,
    })
}

pub fn project_by_id(conn: &Connection, id: &str) -> Result<Option<Project>> {
    let sql = format!("SELECT {PROJECT_COLUMNS} FROM projects WHERE id = ?1");
    Ok(conn.query_row(&sql, [id], project_from_row).optional()?)
}

pub fn project_by_key(conn: &Connection, key: &str) -> Result<Option<Project>> {
    let sql = format!("SELECT {PROJECT_COLUMNS} FROM projects WHERE key = ?1");
    Ok(conn.query_row(&sql, [key], project_from_row).optional()?)
}

pub fn projects(conn: &Connection) -> Result<Vec<Project>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {PROJECT_COLUMNS} FROM projects ORDER BY created_at, id"
    ))?;
    let rows = stmt.query_map([], project_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn epic(conn: &Connection, id: &str) -> Result<Option<Epic>> {
    let sql = format!("SELECT {EPIC_COLUMNS} FROM epics WHERE id = ?1");
    Ok(conn.query_row(&sql, [id], epic_from_row).optional()?)
}

pub fn epics(conn: &Connection, project_id: Option<&str>) -> Result<Vec<Epic>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {EPIC_COLUMNS} FROM epics WHERE ?1 IS NULL OR project_id = ?1
         ORDER BY created_at, id"
    ))?;
    let rows = stmt.query_map([project_id], epic_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The stored spelling of a label, found without regard to case.
pub fn label(conn: &Connection, name: &str) -> Result<Option<String>> {
    Ok(conn
        .query_row("SELECT name FROM labels WHERE name = ?1", [name], |r| {
            r.get(0)
        })
        .optional()?)
}

pub fn labels(conn: &Connection) -> Result<Vec<String>> {
    let mut stmt = conn.prepare("SELECT name FROM labels ORDER BY created_at, name")?;
    let rows = stmt.query_map([], |r| r.get(0))?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

const ISSUE_COLUMNS: &str = "i.key, i.project_id, i.number, i.epic_id, i.title, i.description,
    i.status, i.assignee_id, i.rank, i.creator_id, i.created_at, i.updated_at,
    i.paused_by, i.paused_at,
    i.claim_member, i.claim_session, i.claim_label, i.claim_expires_at, i.claim_at,
    i.due_date";

fn issue_from_row(r: &Row) -> rusqlite::Result<Issue> {
    let status: String = r.get(6)?;
    Ok(Issue {
        key: r.get(0)?,
        project_id: r.get(1)?,
        number: r.get(2)?,
        epic_id: r.get(3)?,
        title: r.get(4)?,
        description: r.get(5)?,
        status: Status::parse(&status).unwrap_or(Status::Backlog),
        assignee_id: r.get(7)?,
        due_date: r.get(19)?,
        labels: vec![],
        pull_requests: vec![],
        rank: r.get(8)?,
        creator_id: r.get(9)?,
        created_at: r.get(10)?,
        updated_at: r.get(11)?,
        paused_by: r.get(12)?,
        paused_at: r.get(13)?,
        claim: claim_from_row(r)?,
    })
}

/// The claim columns (14 to 18) of an issue row, if the issue is claimed.
fn claim_from_row(r: &Row) -> rusqlite::Result<Option<Claim>> {
    let Some(member) = r.get::<_, Option<String>>(14)? else {
        return Ok(None);
    };
    Ok(Some(Claim {
        member,
        session: r.get(15)?,
        label: r.get(16)?,
        expires_at: r.get(17)?,
        renewed_at: r.get(18)?,
    }))
}

/// Fill in the labels of `issues` with one query.
fn attach_labels(conn: &Connection, issues: &mut [Issue]) -> Result<()> {
    let mut stmt = conn.prepare("SELECT issue_key, label FROM issue_labels")?;
    let mut by_issue: HashMap<String, Vec<String>> = HashMap::new();
    for row in stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))? {
        let (key, label) = row?;
        by_issue.entry(key).or_default().push(label);
    }
    for issue in issues {
        issue.labels = sorted_labels(by_issue.remove(&issue.key).unwrap_or_default());
    }
    Ok(())
}

/// Fill in the pull requests of `issues` with one query, in the order they were added.
fn attach_pull_requests(conn: &Connection, issues: &mut [Issue]) -> Result<()> {
    let mut stmt = conn
        .prepare("SELECT issue_key, url FROM issue_pull_requests ORDER BY issue_key, position")?;
    let mut by_issue: HashMap<String, Vec<String>> = HashMap::new();
    for row in stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))? {
        let (key, url) = row?;
        by_issue.entry(key).or_default().push(url);
    }
    for issue in issues {
        issue.pull_requests = by_issue.remove(&issue.key).unwrap_or_default();
    }
    Ok(())
}

pub fn issue(conn: &Connection, key: &str) -> Result<Option<Issue>> {
    let sql = format!("SELECT {ISSUE_COLUMNS} FROM issues i WHERE i.key = ?1");
    let Some(mut issue) = conn.query_row(&sql, [key], issue_from_row).optional()? else {
        return Ok(None);
    };
    let mut stmt = conn.prepare("SELECT label FROM issue_labels WHERE issue_key = ?1")?;
    let labels = stmt
        .query_map([key], |r| r.get(0))?
        .collect::<rusqlite::Result<Vec<String>>>()?;
    issue.labels = sorted_labels(labels);
    let mut stmt =
        conn.prepare("SELECT url FROM issue_pull_requests WHERE issue_key = ?1 ORDER BY position")?;
    issue.pull_requests = stmt
        .query_map([key], |r| r.get(0))?
        .collect::<rusqlite::Result<Vec<String>>>()?;
    Ok(Some(issue))
}

/// Issues in board order: by project, then status, then rank.
pub fn issues(conn: &Connection, filter: &IssueFilter) -> Result<Vec<Issue>> {
    let (mode, assignee) = match &filter.assignee {
        None => (0, None),
        Some(AssigneeFilter::Member(id)) => (1, Some(id.as_str())),
        Some(AssigneeFilter::Unassigned) => (2, None),
    };
    let sql = format!(
        "SELECT {ISSUE_COLUMNS} FROM issues i JOIN projects p ON p.id = i.project_id
         WHERE (?1 IS NULL OR i.project_id = ?1)
           AND (?2 IS NULL OR i.epic_id = ?2)
           AND (?3 IS NULL OR i.status = ?3)
           AND (?4 = 0 OR (?4 = 1 AND i.assignee_id = ?5) OR (?4 = 2 AND i.assignee_id IS NULL))
           AND (?6 IS NULL OR EXISTS
                (SELECT 1 FROM issue_labels l WHERE l.issue_key = i.key AND l.label = ?6))
           AND (?7 IS NULL
                OR ?7 = (i.claim_member IS NOT NULL AND i.claim_expires_at > ?8))
           AND (?9 IS NULL OR ?9 = EXISTS
                (SELECT 1 FROM issue_links k JOIN issues b ON b.key = k.from_key
                 WHERE k.kind = 'blocks' AND k.to_key = i.key
                   AND b.status NOT IN ('done', 'canceled')))
           AND (?10 IS NULL OR EXISTS
                (SELECT 1 FROM issue_links k
                 WHERE k.kind = 'parent' AND k.to_key = ?10 AND k.from_key = i.key))
         ORDER BY p.created_at, p.id,
           CASE i.status WHEN 'backlog' THEN 0 WHEN 'todo' THEN 1 WHEN 'in_progress' THEN 2
             WHEN 'in_review' THEN 3 WHEN 'done' THEN 4 ELSE 5 END,
           i.rank"
    );
    let mut stmt = conn.prepare(&sql)?;
    let rows = stmt.query_map(
        params![
            filter.project_id,
            filter.epic_id,
            filter.status.map(Status::as_str),
            mode,
            assignee,
            filter.label,
            filter.claimed,
            crate::now_ms(),
            filter.blocked,
            filter.parent
        ],
        issue_from_row,
    )?;
    let mut issues = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    attach_labels(conn, &mut issues)?;
    attach_pull_requests(conn, &mut issues)?;
    Ok(issues)
}

pub fn lane(conn: &Connection, project_id: &str, status: Status) -> Result<Vec<LaneEntry>> {
    let mut stmt = conn.prepare(
        "SELECT key, rank FROM issues WHERE project_id = ?1 AND status = ?2 ORDER BY rank",
    )?;
    let rows = stmt.query_map(params![project_id, status.as_str()], |r| {
        Ok(LaneEntry {
            key: r.get(0)?,
            rank: r.get(1)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

fn comment_from_row(r: &Row) -> rusqlite::Result<Comment> {
    let mentions: String = r.get(4)?;
    Ok(Comment {
        id: r.get(0)?,
        issue_key: r.get(1)?,
        author_id: r.get(2)?,
        body: r.get(3)?,
        mentions: serde_json::from_str(&mentions).unwrap_or_default(),
        at: r.get(5)?,
    })
}

/// Comments of one issue, or of all issues, in the order they were written.
pub fn comments(conn: &Connection, issue_key: Option<&str>) -> Result<Vec<Comment>> {
    let mut stmt = conn.prepare(
        "SELECT id, issue_key, author_id, body, mentions, at FROM comments
         WHERE ?1 IS NULL OR issue_key = ?1 ORDER BY seq",
    )?;
    let rows = stmt.query_map([issue_key], comment_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The issue and what hangs off it, each row with its `seq`.
pub fn issue_slice(conn: &Connection, key: &str) -> Result<Option<IssueSlice>> {
    let Some(issue) = issue(conn, key)? else {
        return Ok(None);
    };
    let mut stmt = conn.prepare(
        "SELECT id, issue_key, author_id, body, mentions, at, seq FROM comments
         WHERE issue_key = ?1 ORDER BY seq",
    )?;
    let comments = stmt
        .query_map([key], |r| {
            Ok(Kept {
                seq: r.get(6)?,
                row: comment_from_row(r)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    let mut stmt = conn.prepare(&format!(
        "SELECT {REQUEST_COLUMNS}, seq FROM requests WHERE issue_key = ?1 ORDER BY seq"
    ))?;
    let requests = stmt
        .query_map([key], |r| {
            Ok(Kept {
                seq: r.get(12)?,
                row: request_from_row(r)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    Ok(Some(IssueSlice {
        issue,
        comments,
        requests,
        links: links::kept_links_of(conn, key)?,
        mentions: links::kept_mentions_of(conn, key)?,
    }))
}

const REQUEST_COLUMNS: &str =
    "id, issue_key, from_id, to_id, kind, title, body, options, state, answer, created_at, withdrawal";

fn request_from_row(r: &Row) -> rusqlite::Result<Request> {
    let kind: String = r.get(4)?;
    let options: String = r.get(7)?;
    let state: String = r.get(8)?;
    let answer: Option<String> = r.get(9)?;
    let answer = answer.and_then(|json| serde_json::from_str::<Answer>(&json).ok());
    let withdrawal: Option<String> = r.get(11)?;
    let withdrawal = withdrawal.and_then(|json| serde_json::from_str(&json).ok());
    Ok(Request {
        id: r.get(0)?,
        issue_key: r.get(1)?,
        from: r.get(2)?,
        to: r.get(3)?,
        kind: RequestKind::parse(&kind).unwrap_or(RequestKind::Question),
        title: r.get(5)?,
        body: r.get(6)?,
        options: serde_json::from_str(&options).unwrap_or_default(),
        state: RequestState::parse(&state).unwrap_or(RequestState::Pending),
        answer,
        withdrawal,
        created_at: r.get(10)?,
    })
}

pub fn request(conn: &Connection, id: &str) -> Result<Option<Request>> {
    let sql = format!("SELECT {REQUEST_COLUMNS} FROM requests WHERE id = ?1");
    Ok(conn.query_row(&sql, [id], request_from_row).optional()?)
}

/// Requests in the order they were asked, narrowed by the filter.
pub fn requests(conn: &Connection, filter: &RequestFilter) -> Result<Vec<Request>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {REQUEST_COLUMNS} FROM requests
         WHERE (?1 IS NULL OR to_id = ?1) AND (?2 IS NULL OR from_id = ?2)
           AND (?3 IS NULL OR state = ?3)
         ORDER BY seq"
    ))?;
    let rows = stmt.query_map(
        params![
            filter.to,
            filter.from,
            filter.state.map(RequestState::as_str)
        ],
        request_from_row,
    )?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn issue_requests(conn: &Connection, issue_key: &str) -> Result<Vec<Request>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {REQUEST_COLUMNS} FROM requests WHERE issue_key = ?1 ORDER BY seq"
    ))?;
    let rows = stmt.query_map([issue_key], request_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

const CODE_COLUMNS: &str = "kind, created_by, created_at, expires_at, used_at";

fn code_from_row(r: &Row) -> rusqlite::Result<Code> {
    let kind: String = r.get(0)?;
    Ok(Code {
        kind: CodeKind::parse(&kind).unwrap_or(CodeKind::Invite),
        created_by: r.get(1)?,
        created_at: r.get(2)?,
        expires_at: r.get(3)?,
        used_at: r.get(4)?,
    })
}

pub fn code(conn: &Connection, kind: CodeKind, code_hash: &str) -> Result<Option<Code>> {
    let sql = format!("SELECT {CODE_COLUMNS} FROM codes WHERE code_hash = ?1 AND kind = ?2");
    Ok(conn
        .query_row(&sql, params![code_hash, kind.as_str()], code_from_row)
        .optional()?)
}

pub fn codes(conn: &Connection) -> Result<Vec<(String, Code)>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {CODE_COLUMNS}, code_hash FROM codes ORDER BY rowid"
    ))?;
    let rows = stmt.query_map([], |r| Ok((r.get(5)?, code_from_row(r)?)))?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}
