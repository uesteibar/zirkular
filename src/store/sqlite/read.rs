//! Queries shared by write transactions (`SqliteTx`) and plain reads
//! (`SqliteStore`): both hold a `Connection`.

use std::collections::HashMap;

use rusqlite::{params, Connection, OptionalExtension, Row};

use super::links;
use crate::attachments::Attachment;
use crate::error::Result;
use crate::events::{self, IssueSlice, Kept};
use crate::model::{
    sorted_labels, AgentAccess, Answer, Claim, Code, CodeKind, Comment, Complexity, Epic, Issue,
    IssueFile, IssueId, Label, LaneEntry, PendingFile, Project, Recurrence, Request, RequestState,
    Status, Template,
};
use crate::recur::RuleKind;
use crate::store::{AssigneeFilter, IssueFilter, ParentFilter, RequestFilter};
use crate::views::View;

const PROJECT_COLUMNS: &str = "id, key, name, next_number, created_at, owner_id, agents_restricted,
    icon, (SELECT json_group_array(member_id) FROM
       (SELECT member_id FROM project_agents a WHERE a.project_id = projects.id ORDER BY position)),
    workspace_id";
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
        icon: r.get(7)?,
        agents: serde_json::from_str(&r.get::<_, String>(8)?).unwrap_or_default(),
        workspace_id: r.get::<_, Option<_>>(9)?.unwrap_or_default(),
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

pub fn project_by_key(conn: &Connection, workspace_id: &str, key: &str) -> Result<Option<Project>> {
    let sql =
        format!("SELECT {PROJECT_COLUMNS} FROM projects WHERE workspace_id = ?1 AND key = ?2");
    Ok(conn
        .query_row(&sql, [workspace_id, key], project_from_row)
        .optional()?)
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

const VIEW_COLUMNS: &str = "id, project_id, name, filters, display, rank, maker_id, created_at";

fn view_from_row(r: &Row) -> rusqlite::Result<View> {
    Ok(View {
        id: r.get(0)?,
        project_id: r.get(1)?,
        name: r.get(2)?,
        filters: serde_json::from_str(&r.get::<_, String>(3)?).unwrap_or_default(),
        display: serde_json::from_str(&r.get::<_, String>(4)?).unwrap_or_default(),
        rank: r.get(5)?,
        maker_id: r.get(6)?,
        created_at: r.get(7)?,
    })
}

pub fn view(conn: &Connection, id: &str) -> Result<Option<View>> {
    let sql = format!("SELECT {VIEW_COLUMNS} FROM views WHERE id = ?1");
    Ok(conn.query_row(&sql, [id], view_from_row).optional()?)
}

pub fn views(conn: &Connection, project_id: Option<&str>) -> Result<Vec<View>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {VIEW_COLUMNS} FROM views WHERE ?1 IS NULL OR project_id = ?1
         ORDER BY project_id, rank, id"
    ))?;
    let rows = stmt.query_map([project_id], view_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// The live projects of a workspace, personal ones too.
pub fn workspace_projects(conn: &Connection, workspace_id: &str) -> Result<Vec<Project>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {PROJECT_COLUMNS} FROM projects WHERE workspace_id = ?1 ORDER BY created_at, id"
    ))?;
    let rows = stmt.query_map([workspace_id], project_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

const LABELS: &str =
    "SELECT l.name, w.slug, w.id FROM labels l JOIN workspaces w ON w.id = l.workspace_id";

fn label_from_row(r: &Row) -> rusqlite::Result<Label> {
    Ok(Label {
        name: r.get(0)?,
        workspace: r.get(1)?,
        workspace_id: r.get(2)?,
    })
}

/// A label in its stored spelling, found without regard to case.
pub fn label(conn: &Connection, workspace_id: &str, name: &str) -> Result<Option<Label>> {
    Ok(conn
        .query_row(
            &format!("{LABELS} WHERE l.workspace_id = ?1 AND l.name = ?2"),
            [workspace_id, name],
            label_from_row,
        )
        .optional()?)
}

pub fn labels(conn: &Connection) -> Result<Vec<Label>> {
    let mut stmt = conn.prepare(&format!("{LABELS} ORDER BY l.created_at, l.name"))?;
    let rows = stmt.query_map([], label_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

const RECURRENCE_COLUMNS: &str = "r.id, r.project_id, r.text, r.rule, r.rule_kind, r.sentence,
    r.tz, r.starts_at, r.title, r.description, r.labels, r.assignee_id, r.epic_id, r.complexity,
    r.paused, r.maker_id, r.created_at, r.updated_at, r.counts_from, r.last_at";

fn recurrence_from_row(r: &Row) -> rusqlite::Result<Recurrence> {
    let kind: String = r.get(4)?;
    Ok(Recurrence {
        id: r.get(0)?,
        project_id: r.get(1)?,
        text: r.get(2)?,
        rule: r.get(3)?,
        rule_kind: RuleKind::parse(&kind).unwrap_or(RuleKind::Rrule),
        sentence: r.get(5)?,
        tz: r.get(6)?,
        starts_at: r.get(7)?,
        template: Template {
            title: r.get(8)?,
            description: r.get(9)?,
            labels: serde_json::from_str(&r.get::<_, String>(10)?).unwrap_or_default(),
            assignee_id: r.get(11)?,
            epic_id: r.get(12)?,
            complexity: r
                .get::<_, Option<String>>(13)?
                .as_deref()
                .and_then(Complexity::parse),
        },
        paused: r.get(14)?,
        maker_id: r.get(15)?,
        created_at: r.get(16)?,
        updated_at: r.get(17)?,
        counts_from: r.get(18)?,
        last_at: r.get(19)?,
    })
}

/// A recurrence that is not deleted, in a project that is not deleted.
pub fn recurrence(conn: &Connection, id: &str) -> Result<Option<Recurrence>> {
    let sql = format!(
        "SELECT {RECURRENCE_COLUMNS} FROM recurrences r JOIN projects p ON p.id = r.project_id
         WHERE r.id = ?1"
    );
    Ok(conn.query_row(&sql, [id], recurrence_from_row).optional()?)
}

/// The recurrences of one project, or of all, newest first. Those of a
/// deleted project are left out.
pub fn recurrences(conn: &Connection, project_id: Option<&str>) -> Result<Vec<Recurrence>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {RECURRENCE_COLUMNS} FROM recurrences r JOIN projects p ON p.id = r.project_id
         WHERE ?1 IS NULL OR r.project_id = ?1
         ORDER BY r.created_at DESC, r.id DESC"
    ))?;
    let rows = stmt.query_map([project_id], recurrence_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

const ISSUE_COLUMNS: &str = "i.key, i.project_id, i.number, i.epic_id, i.title, i.description,
    i.status, i.assignee_id, i.rank, i.creator_id, i.created_at, i.updated_at,
    i.paused_by, i.paused_at,
    i.claim_member, i.claim_session, i.claim_label, i.claim_expires_at, i.claim_at,
    i.due_date, i.complexity, i.claim_url, i.recurrence_id, i.occurrence_at,
    i.due_time, i.due_tz, i.due_at";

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
        due_time: r.get("due_time")?,
        due_tz: r.get("due_tz")?,
        due_at: r.get("due_at")?,
        complexity: r
            .get::<_, Option<String>>(20)?
            .as_deref()
            .and_then(Complexity::parse),
        labels: vec![],
        pull_requests: vec![],
        rank: r.get(8)?,
        creator_id: r.get(9)?,
        created_at: r.get(10)?,
        updated_at: r.get(11)?,
        paused_by: r.get(12)?,
        paused_at: r.get(13)?,
        claim: claim_from_row(r)?,
        recurrence_id: r.get(22)?,
        occurrence_at: r.get(23)?,
    })
}

/// The claim columns (14 to 18, and 21) of an issue row, if the issue is claimed.
fn claim_from_row(r: &Row) -> rusqlite::Result<Option<Claim>> {
    let Some(member) = r.get::<_, Option<String>>(14)? else {
        return Ok(None);
    };
    Ok(Some(Claim {
        member,
        session: r.get(15)?,
        label: r.get(16)?,
        url: r.get(21)?,
        expires_at: r.get(17)?,
        renewed_at: r.get(18)?,
    }))
}

/// Fill in the labels of `issues` with one query.
fn attach_labels(conn: &Connection, issues: &mut [Issue]) -> Result<()> {
    let mut stmt = conn.prepare("SELECT issue_id, label FROM issue_labels")?;
    let mut by_issue: HashMap<IssueId, Vec<String>> = HashMap::new();
    for row in stmt.query_map([], |r| {
        Ok((r.get::<_, IssueId>(0)?, r.get::<_, String>(1)?))
    })? {
        let (id, label) = row?;
        by_issue.entry(id).or_default().push(label);
    }
    for issue in issues {
        issue.labels = sorted_labels(by_issue.remove(&issue.id()).unwrap_or_default());
    }
    Ok(())
}

/// Fill in the pull requests of `issues` with one query, in the order they were added.
fn attach_pull_requests(conn: &Connection, issues: &mut [Issue]) -> Result<()> {
    let mut stmt =
        conn.prepare("SELECT issue_id, url FROM issue_pull_requests ORDER BY issue_id, position")?;
    let mut by_issue: HashMap<IssueId, Vec<String>> = HashMap::new();
    for row in stmt.query_map([], |r| {
        Ok((r.get::<_, IssueId>(0)?, r.get::<_, String>(1)?))
    })? {
        let (id, url) = row?;
        by_issue.entry(id).or_default().push(url);
    }
    for issue in issues {
        issue.pull_requests = by_issue.remove(&issue.id()).unwrap_or_default();
    }
    Ok(())
}

/// The issue with this key in a workspace.
pub fn issue_in(conn: &Connection, workspace_id: &str, key: &str) -> Result<Option<Issue>> {
    let project = key
        .rsplit_once('-')
        .map(|(project, _)| project_by_key(conn, workspace_id, project))
        .transpose()?
        .flatten();
    match project {
        Some(project) => issue(conn, &IssueId::new(&project.id, key)),
        None => Ok(None),
    }
}

pub fn issue(conn: &Connection, id: &IssueId) -> Result<Option<Issue>> {
    let sql = format!("SELECT {ISSUE_COLUMNS} FROM issues i WHERE i.id = ?1");
    let Some(mut issue) = conn.query_row(&sql, [id], issue_from_row).optional()? else {
        return Ok(None);
    };
    let mut stmt = conn.prepare("SELECT label FROM issue_labels WHERE issue_id = ?1")?;
    let labels = stmt
        .query_map([id], |r| r.get(0))?
        .collect::<rusqlite::Result<Vec<String>>>()?;
    issue.labels = sorted_labels(labels);
    let mut stmt =
        conn.prepare("SELECT url FROM issue_pull_requests WHERE issue_id = ?1 ORDER BY position")?;
    issue.pull_requests = stmt
        .query_map([id], |r| r.get(0))?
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
                (SELECT 1 FROM issue_labels l WHERE l.issue_id = i.id AND l.label = ?6))
           AND (?7 IS NULL
                OR ?7 = (i.claim_member IS NOT NULL AND i.claim_expires_at > ?8))
           AND (?9 IS NULL OR ?9 = EXISTS
                (SELECT 1 FROM issue_links k JOIN issues b ON b.id = k.from_id
                 WHERE k.kind = 'blocks' AND k.to_id = i.id
                   AND b.status NOT IN ('done', 'canceled')))
           AND (?10 IS NULL OR EXISTS
                (SELECT 1 FROM issue_links k
                 WHERE k.kind = 'parent' AND k.to_id = ?10 AND k.from_id = i.id))
           AND (?11 IS NULL OR NOT EXISTS
                (SELECT 1 FROM issue_links k
                 WHERE k.kind = 'parent' AND k.from_id = i.id))
           AND (?12 IS NULL OR i.due_date >= ?12)
           AND (?13 IS NULL OR i.due_date <= ?13)
           AND (?14 IS NULL OR i.recurrence_id = ?14)
         ORDER BY p.created_at, p.id,
           CASE i.status WHEN 'backlog' THEN 0 WHEN 'todo' THEN 1 WHEN 'in_progress' THEN 2
             WHEN 'waiting' THEN 3 WHEN 'in_review' THEN 4 WHEN 'done' THEN 5 ELSE 6 END,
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
            match &filter.parent {
                Some(ParentFilter::Of(id)) => Some(id.as_str()),
                _ => None,
            },
            (filter.parent == Some(ParentFilter::TopLevel)).then_some(1),
            filter.due_from,
            filter.due_to,
            filter.recurrence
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

const COMMENT_COLUMNS: &str =
    "id, issue_key, author_id, body, mentions, at, reply_to, reply_to_author, issue_id";

fn comment_from_row(r: &Row) -> rusqlite::Result<Comment> {
    let mentions: String = r.get(4)?;
    Ok(Comment {
        id: r.get(0)?,
        issue_key: r.get(1)?,
        author_id: r.get(2)?,
        body: r.get(3)?,
        mentions: serde_json::from_str(&mentions).unwrap_or_default(),
        at: r.get(5)?,
        reply_to: r.get(6)?,
        reply_to_author: r.get(7)?,
        issue_id: r.get(8)?,
    })
}

/// Comments of one issue, or of all issues, in the order they were written.
pub fn comments(conn: &Connection, issue: Option<&IssueId>) -> Result<Vec<Comment>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {COMMENT_COLUMNS} FROM comments
         WHERE ?1 IS NULL OR issue_id = ?1 ORDER BY seq"
    ))?;
    let rows = stmt.query_map([issue], comment_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn comment(conn: &Connection, id: &str) -> Result<Option<Comment>> {
    Ok(conn
        .query_row(
            &format!("SELECT {COMMENT_COLUMNS} FROM comments WHERE id = ?1"),
            [id],
            comment_from_row,
        )
        .optional()?)
}

const ATTACHMENT_COLUMNS: &str =
    "id, issue_key, comment_id, name, size, type, sha256, by_id, at, issue_id";

fn issue_file_from_row(r: &Row) -> rusqlite::Result<IssueFile> {
    Ok(IssueFile {
        id: r.get(0)?,
        issue_key: r.get(1)?,
        comment_id: r.get(2)?,
        name: r.get(3)?,
        size: r.get(4)?,
        content_type: r.get(5)?,
        sha256: r.get(6)?,
        by: r.get(7)?,
        at: r.get(8)?,
        issue_id: r.get(9)?,
    })
}

/// Files of one issue, or of all issues, in the order they were added.
pub fn issue_files(conn: &Connection, issue: Option<&IssueId>) -> Result<Vec<IssueFile>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {ATTACHMENT_COLUMNS} FROM issue_attachments
         WHERE ?1 IS NULL OR issue_id = ?1 ORDER BY seq"
    ))?;
    let rows = stmt.query_map([issue], issue_file_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn issue_file(conn: &Connection, id: &str) -> Result<Option<IssueFile>> {
    Ok(conn
        .query_row(
            &format!("SELECT {ATTACHMENT_COLUMNS} FROM issue_attachments WHERE id = ?1"),
            [id],
            issue_file_from_row,
        )
        .optional()?)
}

pub fn pending_file(conn: &Connection, id: &str) -> Result<Option<PendingFile>> {
    Ok(conn
        .query_row(
            "SELECT id, name, size, type, sha256, by_id, at FROM pending_files WHERE id = ?1",
            [id],
            |r| {
                Ok(PendingFile {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    size: r.get(2)?,
                    content_type: r.get(3)?,
                    sha256: r.get(4)?,
                    by: r.get(5)?,
                    at: r.get(6)?,
                })
            },
        )
        .optional()?)
}

/// Hashes of files that must stay: live attachments, pending files, and those
/// in a removal or a delete at or after `since`, which an Undo could bring back.
pub fn kept_hashes(conn: &Connection, since: i64) -> Result<std::collections::HashSet<String>> {
    let mut stmt = conn.prepare(
        "SELECT sha256 FROM issue_attachments
         UNION SELECT sha256 FROM pending_files
         UNION SELECT json_extract(payload, '$.sha256') FROM events
           WHERE kind = ?2 AND at >= ?1
         UNION SELECT json_extract(a.value, '$.sha256')
           FROM events e, json_each(e.payload, '$.slice.files') a
           WHERE e.kind = ?3 AND e.at >= ?1
         UNION SELECT json_extract(a.value, '$.sha256')
           FROM events e, json_each(e.payload, '$.contents.issues') i,
                json_each(i.value, '$.files') a
           WHERE e.kind = ?4 AND e.at >= ?1",
    )?;
    let rows = stmt.query_map(
        params![
            since,
            events::FILE_REMOVED,
            events::ISSUE_DELETED,
            events::PROJECT_DELETED
        ],
        |r| r.get::<_, Option<String>>(0),
    )?;
    let mut hashes = std::collections::HashSet::new();
    for hash in rows {
        hashes.extend(hash?);
    }
    Ok(hashes)
}

/// The issue and what hangs off it, each row with its `seq`.
pub fn issue_slice(conn: &Connection, id: &IssueId) -> Result<Option<IssueSlice>> {
    let Some(issue) = issue(conn, id)? else {
        return Ok(None);
    };
    let mut stmt = conn.prepare(&format!(
        "SELECT {COMMENT_COLUMNS}, seq FROM comments WHERE issue_id = ?1 ORDER BY seq"
    ))?;
    let comments = stmt
        .query_map([id], |r| {
            Ok(Kept {
                seq: r.get(9)?,
                row: comment_from_row(r)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    let mut stmt = conn.prepare(&format!(
        "SELECT {REQUEST_COLUMNS}, seq FROM requests WHERE issue_id = ?1 ORDER BY seq"
    ))?;
    let requests = stmt
        .query_map([id], |r| {
            Ok(Kept {
                seq: r.get(12)?,
                row: request_from_row(r)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    let mut stmt = conn.prepare(&format!(
        "SELECT {ATTACHMENT_COLUMNS}, seq FROM issue_attachments WHERE issue_id = ?1 ORDER BY seq"
    ))?;
    let files = stmt
        .query_map([id], |r| {
            Ok(Kept {
                seq: r.get(10)?,
                row: issue_file_from_row(r)?,
            })
        })?
        .collect::<rusqlite::Result<_>>()?;
    Ok(Some(IssueSlice {
        issue,
        comments,
        requests,
        files,
        links: links::kept_links_of(conn, id)?,
        mentions: links::kept_mentions_of(conn, id)?,
    }))
}

const REQUEST_COLUMNS: &str =
    "id, issue_key, from_id, to_id, title, app, blocks, state, answer, created_at, withdrawal,
     issue_id";

fn request_from_row(r: &Row) -> rusqlite::Result<Request> {
    let app: Option<String> = r.get(5)?;
    let blocks: String = r.get(6)?;
    let state: String = r.get(7)?;
    let answer: Option<String> = r.get(8)?;
    let answer = answer.and_then(|json| serde_json::from_str::<Answer>(&json).ok());
    let withdrawal: Option<String> = r.get(10)?;
    let withdrawal = withdrawal.and_then(|json| serde_json::from_str(&json).ok());
    Ok(Request {
        id: r.get(0)?,
        issue_key: r.get(1)?,
        from: r.get(2)?,
        to: r.get(3)?,
        title: r.get(4)?,
        app: app.and_then(|json| serde_json::from_str(&json).ok()),
        blocks: serde_json::from_str(&blocks).unwrap_or_default(),
        state: RequestState::parse(&state).unwrap_or(RequestState::Pending),
        answer,
        withdrawal,
        created_at: r.get(9)?,
        issue_id: r.get(11)?,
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

pub fn issue_requests(conn: &Connection, issue: &IssueId) -> Result<Vec<Request>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {REQUEST_COLUMNS} FROM requests WHERE issue_id = ?1 ORDER BY seq"
    ))?;
    let rows = stmt.query_map([issue], request_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

pub fn attachment(conn: &Connection, id: &str) -> Result<Option<Attachment>> {
    Ok(conn
        .query_row(
            "SELECT id, sha256, media_type, size, name, source_url, created_by, created_at
             FROM attachments WHERE id = ?1",
            [id],
            |r| {
                Ok(Attachment {
                    id: r.get(0)?,
                    sha256: r.get(1)?,
                    media_type: r.get(2)?,
                    size: r.get(3)?,
                    name: r.get(4)?,
                    source_url: r.get(5)?,
                    created_by: r.get(6)?,
                    created_at: r.get(7)?,
                })
            },
        )
        .optional()?)
}

/// Migration 0015: the rows of `requests_legacy` (question, choice, approval)
/// become decisions in `requests`, read the way old events are.
pub fn convert_legacy_requests(conn: &Connection) -> Result<()> {
    let rows: Vec<(i64, serde_json::Value)> = {
        let mut stmt = conn.prepare(
            "SELECT seq, id, issue_key, from_id, to_id, kind, title, body, options, state,
                    answer, created_at, withdrawal FROM requests_legacy",
        )?;
        let rows = stmt.query_map([], |r| {
            let json = |i: usize| -> rusqlite::Result<serde_json::Value> {
                let text: Option<String> = r.get(i)?;
                Ok(text
                    .and_then(|t| serde_json::from_str(&t).ok())
                    .unwrap_or(serde_json::Value::Null))
            };
            Ok((
                r.get::<_, i64>(0)?,
                serde_json::json!({
                    "id": r.get::<_, String>(1)?,
                    "issue_key": r.get::<_, String>(2)?,
                    "from": r.get::<_, String>(3)?,
                    "to": r.get::<_, String>(4)?,
                    "type": r.get::<_, String>(5)?,
                    "title": r.get::<_, String>(6)?,
                    "body": r.get::<_, String>(7)?,
                    "options": json(8)?,
                    "state": r.get::<_, String>(9)?,
                    "answer": json(10)?,
                    "created_at": r.get::<_, i64>(11)?,
                    "withdrawal": json(12)?,
                }),
            ))
        })?;
        rows.collect::<rusqlite::Result<_>>()?
    };
    for (seq, mut row) in rows {
        crate::decision::legacy::request_row(&mut row);
        let request: Request = serde_json::from_value(row)?;
        conn.execute(
            "INSERT INTO requests (id, seq, issue_key, from_id, to_id, title, app, blocks,
               state, answer, created_at, withdrawal)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, NULL, ?7, ?8, ?9, ?10, ?11)",
            params![
                request.id,
                seq,
                request.issue_key,
                request.from,
                request.to,
                request.title,
                serde_json::to_string(&request.blocks)?,
                request.state.as_str(),
                request
                    .answer
                    .as_ref()
                    .map(serde_json::to_string)
                    .transpose()?,
                request.created_at,
                request
                    .withdrawal
                    .as_ref()
                    .map(serde_json::to_string)
                    .transpose()?,
            ],
        )?;
    }
    conn.execute_batch("DROP TABLE requests_legacy")?;
    Ok(())
}

const CODE_COLUMNS: &str = "kind, created_by, created_at, expires_at, used_at, workspace_id";

fn code_from_row(r: &Row) -> rusqlite::Result<Code> {
    let kind: String = r.get(0)?;
    Ok(Code {
        kind: CodeKind::parse(&kind).unwrap_or(CodeKind::Invite),
        created_by: r.get(1)?,
        created_at: r.get(2)?,
        expires_at: r.get(3)?,
        used_at: r.get(4)?,
        workspace_id: r.get(5)?,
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
    let rows = stmt.query_map([], |r| Ok((r.get(6)?, code_from_row(r)?)))?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

#[cfg(test)]
mod legacy_request_tests {
    use rusqlite::{params, Connection};
    use serde_json::{json, Value};

    use super::super::{migrate, SqliteStore, DECISIONS_VERSION};
    use crate::events;
    use crate::store::{RequestFilter, Store};

    /// A database as the version before decisions left it: old requests rows
    /// and the old events they were projected from.
    fn before_decisions(log: &[(&str, &str, Value)], rows: &[Value]) -> Connection {
        let conn = SqliteStore::before_version(DECISIONS_VERSION);
        for (n, (actor, kind, payload)) in log.iter().enumerate() {
            conn.execute(
                "INSERT INTO events (at, actor, kind, scope, issue_key, payload)
                 VALUES (?1, ?2, ?3, 'p_zir', 'ZIR-1', ?4)",
                params![(n as i64 + 1) * 10, actor, kind, payload.to_string()],
            )
            .unwrap();
        }
        for row in rows {
            let text = |field: &str| {
                row.get(field)
                    .filter(|v| !v.is_null())
                    .map(Value::to_string)
            };
            conn.execute(
                "INSERT INTO requests (id, seq, issue_key, from_id, to_id, kind, title, body, options,
                   state, answer, created_at, withdrawal)
                 VALUES (?1, ?2, 'ZIR-1', 'm_a', 'm_b', ?3, ?4, ?5, ?6, ?7, ?8, ?2 * 10, ?9)",
                params![
                    row["id"].as_str(),
                    row["seq"].as_i64(),
                    row["kind"].as_str(),
                    row["title"].as_str(),
                    row["body"].as_str(),
                    row["options"].to_string(),
                    row["state"].as_str(),
                    text("answer"),
                    text("withdrawal"),
                ],
            )
            .unwrap();
        }
        conn
    }

    #[test]
    fn old_requests_become_decisions_that_match_a_replay_of_the_log() {
        let ab = json!([{"label": "A", "recommended": true}, {"label": "B"}]);
        let log = [
            (
                "m_a",
                events::REQUEST_CREATED,
                json!({"id": "r_pick", "to": "m_b", "type": "choice",
                "title": "Which?", "body": "Because", "options": ab}),
            ),
            (
                "m_b",
                events::REQUEST_ANSWERED,
                json!({"id": "r_pick", "request_type": "choice",
                "label": "B", "kind": "choose", "index": 1}),
            ),
            (
                "m_a",
                events::REQUEST_CREATED,
                json!({"id": "r_ship", "to": "m_b", "type": "approval",
                "title": "Ship?", "body": "", "options": []}),
            ),
            (
                "m_b",
                events::REQUEST_ANSWERED,
                json!({"id": "r_ship", "request_type": "approval",
                "kind": "reject", "note": "not yet"}),
            ),
            (
                "m_a",
                events::REQUEST_CREATED,
                json!({"id": "r_when", "to": "m_b", "type": "question",
                "title": "When?", "body": "Pick a day", "options": []}),
            ),
            (
                "m_a",
                events::REQUEST_CREATED,
                json!({"id": "r_gone", "to": "m_b", "type": "question",
                "title": "Still needed?", "body": "", "options": []}),
            ),
            (
                "m_a",
                events::REQUEST_RESOLVED,
                json!({"id": "r_gone", "outcome": "withdrawn",
                "request_type": "question", "reason": "done"}),
            ),
            (
                "m_a",
                events::REQUEST_CREATED,
                json!({"id": "r_slack", "to": "m_b", "type": "choice",
                "title": "Which tab?", "body": "", "options": ab}),
            ),
            (
                "m_a",
                events::REQUEST_RESOLVED,
                json!({"id": "r_slack", "outcome": "answered_elsewhere",
                "request_type": "choice", "answer": {"kind": "choose", "index": 0}, "label": "A",
                "where": "on Slack"}),
            ),
        ];
        // The rows as the old projection wrote them from that log.
        let rows = [
            json!({"id": "r_pick", "seq": 1, "kind": "choice", "title": "Which?", "body": "Because",
                "options": ab, "state": "answered", "answer": {"kind": "choose", "index": 1,
                "request_type": "choice", "label": "B", "at": 20, "by": "m_b"}}),
            json!({"id": "r_ship", "seq": 3, "kind": "approval", "title": "Ship?", "body": "",
                "options": [], "state": "answered", "answer": {"kind": "reject", "note": "not yet",
                "request_type": "approval", "at": 40, "by": "m_b"}}),
            json!({"id": "r_when", "seq": 5, "kind": "question", "title": "When?",
                "body": "Pick a day", "options": [], "state": "pending"}),
            json!({"id": "r_gone", "seq": 6, "kind": "question", "title": "Still needed?",
                "body": "", "options": [], "state": "withdrawn",
                "withdrawal": {"reason": "done", "at": 70, "by": "m_a"}}),
            json!({"id": "r_slack", "seq": 8, "kind": "choice", "title": "Which tab?", "body": "",
                "options": ab, "state": "answered", "answer": {"kind": "choose", "index": 0,
                "request_type": "choice", "label": "A", "via": "elsewhere", "where": "on Slack",
                "at": 90, "by": "m_a"}}),
        ];
        let mut conn = before_decisions(&log, &rows);
        migrate(&mut conn).unwrap();
        let store = SqliteStore::init(conn, crate::attachments::Files::memory()).unwrap();

        let migrated = store.requests(&RequestFilter::default()).unwrap();
        let by_id =
            |id: &str| serde_json::to_value(migrated.iter().find(|r| r.id == id).unwrap()).unwrap();
        assert_eq!(
            by_id("r_pick")["blocks"],
            json!([{"type": "text", "text": "Because"},
                {"type": "choice", "id": "choice", "options": [
                    {"id": "1", "label": "A", "recommended": true}, {"id": "2", "label": "B"}]}])
        );
        assert_eq!(
            by_id("r_pick")["answer"]["values"],
            json!({"choice": {"type": "choice", "option": "2", "label": "B"}})
        );
        assert_eq!(
            by_id("r_ship")["answer"]["values"],
            json!({"approval": {"type": "approval", "approved": false, "note": "not yet"}})
        );
        assert_eq!(
            by_id("r_when")["blocks"],
            json!([{"type": "text", "text": "Pick a day"}, {"type": "free_text", "id": "free_text"}])
        );
        assert_eq!(by_id("r_gone")["withdrawal"]["reason"], "done");
        assert_eq!(by_id("r_slack")["answer"]["where"], "on Slack");

        store.rebuild_projections().unwrap();
        assert_eq!(store.requests(&RequestFilter::default()).unwrap(), migrated);
        assert_eq!(migrated.len(), 5);
    }
}
