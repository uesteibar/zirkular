//! How an issue reads its links and mentions: the other issues, seen from it.

use serde::Serialize;
use serde_json::{json, Value};

use crate::error::Result;
use crate::model::{Issue, IssueId, IssueLink, LinkKind, Status};
use crate::store::{Hidden, Store};

/// Whether a blocker still holds: Done and Canceled both finish it.
pub fn is_open(status: Status) -> bool {
    !matches!(status, Status::Done | Status::Canceled)
}

#[derive(Serialize)]
struct Ref {
    key: String,
    title: String,
    status: Status,
}

#[derive(Serialize)]
struct Mentioned {
    key: String,
    title: String,
    /// The comment that names it; absent when the description does.
    #[serde(skip_serializing_if = "Option::is_none")]
    comment_id: Option<String>,
    actor: String,
    at: i64,
}

fn reference(store: &dyn Store, id: &IssueId) -> Result<Option<Ref>> {
    Ok(store.issue(id)?.map(|i| Ref {
        key: i.key,
        title: i.title,
        status: i.status,
    }))
}

/// The other end of every link of `issue` that has the given kind and side.
fn others(
    store: &dyn Store,
    links: &[IssueLink],
    issue: &IssueId,
    kind: LinkKind,
    from_here: bool,
) -> Result<Vec<Ref>> {
    let mut found = vec![];
    for link in links.iter().filter(|l| l.kind == kind) {
        let (mine, other) = if from_here {
            (&link.from, &link.to)
        } else {
            (&link.to, &link.from)
        };
        if mine == issue.key() {
            found.extend(reference(store, &issue.beside(other))?);
        }
    }
    found.sort_by(|a, b| a.key.cmp(&b.key));
    Ok(found)
}

/// `parent`, `sub_issues`, `blocks`, `blocked_by`, `blocked`, `related`,
/// `duplicate_of` and `mentioned_in` of an issue, as the top-level fields of
/// its page. An issue in a personal project the reader cannot see is not
/// named as a mention (links never leave their project, so none can lead there).
pub fn view(store: &dyn Store, issue: &Issue, hidden: &Hidden) -> Result<Value> {
    let id = &issue.id();
    let links = store.issue_links(id)?;
    let parent = others(store, &links, id, LinkKind::Parent, true)?.pop();
    let blocked_by = others(store, &links, id, LinkKind::Blocks, false)?;
    let mut related = others(store, &links, id, LinkKind::Relates, true)?;
    related.extend(others(store, &links, id, LinkKind::Relates, false)?);
    let mut duplicate_of = others(store, &links, id, LinkKind::DuplicateOf, true)?;
    duplicate_of.extend(others(store, &links, id, LinkKind::DuplicateOf, false)?);
    let mut mentioned_in = vec![];
    for m in store.issue_mentions(id)? {
        if let Some(from) = store.issue(&m.from_id)?.filter(|i| !hidden.issue(&i.id())) {
            mentioned_in.push(Mentioned {
                key: from.key,
                title: from.title,
                comment_id: m.comment_id,
                actor: m.actor,
                at: m.at,
            });
        }
    }
    Ok(json!({
        "parent": parent,
        "sub_issues": others(store, &links, id, LinkKind::Parent, false)?,
        "blocks": others(store, &links, id, LinkKind::Blocks, true)?,
        "blocked": blocked_by.iter().any(|b| is_open(b.status)),
        "blocked_by": blocked_by,
        "related": related,
        "duplicate_of": duplicate_of,
        "mentioned_in": mentioned_in,
    }))
}
