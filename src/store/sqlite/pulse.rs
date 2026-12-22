//! What the Pulse is written from: the part of the log and of the read model
//! that one reader may see in one workspace. It writes nothing.

use std::collections::{HashMap, HashSet};

use rusqlite::{params, Connection, ToSql};

use crate::error::Result;
use crate::events;
use crate::model::{Event, IssueId, RequestState};
use crate::pulse::{left_at, Board, Since, CHOICE_AGE, IGNORED_KINDS, MAX_AGE};
use crate::store::{IssueFilter, RequestFilter, Viewer};

use super::{event_from_row, links, read, scope};

/// The activity on issues up to the time of read (`?1`), as a SQL condition.
/// The kinds left out follow it, one parameter each.
fn activity() -> String {
    let ignored = (0..IGNORED_KINDS.len())
        .map(|at| format!("?{}", at + 2))
        .collect::<Vec<_>>()
        .join(", ");
    format!("issue_id IS NOT NULL AND at <= ?1 AND kind NOT IN ({ignored})")
}

/// The columns of `EVENT_COLUMNS`, with the payload only of an event that moved a
/// status: the rules read nothing else from it, and parsing every text is most
/// of the time a Pulse would take.
fn columns() -> String {
    format!(
        "seq, at, actor, kind, issue_key,
         CASE WHEN kind = '{updated}' AND instr(payload, '\"status\"') > 0
              THEN payload ELSE '{{}}' END,
         issue_id, workspace_id",
        updated = events::ISSUE_UPDATED,
    )
}

/// `now` and the ignored kinds, then `more`: what a query on `activity` binds.
fn bound<'a>(now: &'a i64, more: &[&'a dyn ToSql]) -> Vec<&'a dyn ToSql> {
    let mut values: Vec<&dyn ToSql> = vec![now];
    values.extend(IGNORED_KINDS.iter().map(|kind| kind as &dyn ToSql));
    values.extend_from_slice(more);
    values
}

pub fn board(conn: &Connection, viewer: Viewer, since: Since, now: i64) -> Result<Board> {
    let hidden = scope::hidden_in(conn, viewer)?;
    let mut projects = read::projects(conn)?;
    projects.retain(|p| !hidden.project(&p.id));
    let mut issues = read::issues(conn, &IssueFilter::default())?;
    issues.retain(|i| !hidden.project(&i.project_id));
    let seen: HashSet<IssueId> = issues.iter().map(|i| i.id()).collect();
    let mut links = links::links(conn)?;
    links.retain(|l| !hidden.project(&l.project_id));
    let pending = RequestFilter {
        state: Some(RequestState::Pending),
        ..RequestFilter::default()
    };
    let mut requests = read::requests(conn, &pending)?;
    requests.retain(|r| seen.contains(&r.issue_id));

    let left = left(conn, viewer.member, &seen, now)?;
    let (_, start) = since.start(left, now);
    // The choices of projects look further back than a short period does.
    let events = events_after(conn, start.min(now - CHOICE_AGE), &seen, now)?;
    let moves = moves(conn, &issues, start, now)?;
    let last_seen = last_seen(conn, &seen, now)?;
    Ok(Board {
        members: scope::members_in(conn, viewer)?,
        projects,
        issues,
        links,
        requests,
        events,
        moves,
        left,
        last_seen,
    })
}

/// When the reader left, from what they did on the issues they see here.
fn left(conn: &Connection, reader: &str, seen: &HashSet<IssueId>, now: i64) -> Result<Option<i64>> {
    let after = now - MAX_AGE;
    let first = IGNORED_KINDS.len() + 2;
    let mut stmt = conn.prepare(&format!(
        "SELECT at, issue_id FROM events WHERE {} AND actor = ?{first} AND at >= ?{second}
         ORDER BY at",
        activity(),
        second = first + 1,
    ))?;
    let mut rows = stmt.query(bound(&now, &[&reader, &after]).as_slice())?;
    let mut own = vec![];
    while let Some(row) = rows.next()? {
        if seen.contains(&row.get(1)?) {
            own.push(row.get(0)?);
        }
    }
    Ok(left_at(&own, now))
}

fn events_after(
    conn: &Connection,
    after: i64,
    seen: &HashSet<IssueId>,
    now: i64,
) -> Result<Vec<Event>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT {} FROM events WHERE {} AND at > ?{} ORDER BY seq",
        columns(),
        activity(),
        IGNORED_KINDS.len() + 2,
    ))?;
    let rows = stmt.query_map(bound(&now, &[&after]).as_slice(), event_from_row)?;
    let mut found = vec![];
    for event in rows {
        let event = event?;
        if event.issue.as_ref().is_some_and(|id| seen.contains(id)) {
            found.push(event);
        }
    }
    Ok(found)
}

/// Every change of the issues that are done and were touched in the period:
/// how long each took is said from them, however far back they started.
fn moves(
    conn: &Connection,
    issues: &[crate::model::Issue],
    start: i64,
    now: i64,
) -> Result<Vec<Event>> {
    let done: Vec<String> = (issues.iter())
        .filter(|i| i.status == crate::model::Status::Done && i.updated_at > start)
        .map(|i| i.id().as_str().to_string())
        .collect();
    let done = serde_json::to_string(&done)?;
    let mut stmt = conn.prepare(&format!(
        "SELECT {} FROM events
         WHERE issue_id IN (SELECT value FROM json_each(?1)) AND kind = ?2 AND at <= ?3
         ORDER BY seq",
        columns(),
    ))?;
    let rows = stmt.query_map(params![done, events::ISSUE_UPDATED, now], event_from_row)?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

/// Each member's latest activity on the issues the reader sees.
fn last_seen(conn: &Connection, seen: &HashSet<IssueId>, now: i64) -> Result<HashMap<String, i64>> {
    let mut stmt = conn.prepare(&format!(
        "SELECT actor, issue_id, MAX(at) FROM events WHERE {} GROUP BY actor, issue_id",
        activity(),
    ))?;
    let mut rows = stmt.query(bound(&now, &[]).as_slice())?;
    let mut latest: HashMap<String, i64> = HashMap::new();
    while let Some(row) = rows.next()? {
        if seen.contains(&row.get(1)?) {
            let at: i64 = row.get(2)?;
            let kept = latest.entry(row.get(0)?).or_insert(at);
            *kept = (*kept).max(at);
        }
    }
    Ok(latest)
}
