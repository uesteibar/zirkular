//! `zirkular seed --demo`: the prototype's demo data (`prototype/src/data.js`)
//! written through the normal write path, backdated so the board looks lived in.
//!
//! That includes the requests (pending and answered) and the paused issue.

use std::collections::BTreeMap;

use serde::Serialize;

use crate::apply::apply_in;
use crate::auth;
use crate::error::{Error, Result};
use crate::model::{
    Actor, AnswerDraft, Block, BlockValue, Command, Event, IssueDraft, IssuePatch, Status,
};
use crate::store::{IssueFilter, SqliteStore, Store};

pub const DEMO_PASSWORD: &str = "devdevdev";
const MINUTE_MS: i64 = 60_000;

struct Person {
    /// The id used inside the prototype data.
    key: &'static str,
    name: &'static str,
    /// Humans: email and role. Agents: avatar glyph.
    detail: Detail,
}

enum Detail {
    Human {
        email: &'static str,
        role: &'static str,
    },
    Agent {
        avatar: &'static str,
    },
}

const PEOPLE: [Person; 5] = [
    Person {
        key: "u1",
        name: "Unai Esteibar",
        detail: Detail::Human {
            email: "unai@zirkular.test",
            role: "Admin",
        },
    },
    Person {
        key: "u2",
        name: "Ane Goikoetxea",
        detail: Detail::Human {
            email: "ane@zirkular.test",
            role: "Member",
        },
    },
    Person {
        key: "a1",
        name: "Tenex",
        detail: Detail::Agent { avatar: "orbit" },
    },
    Person {
        key: "a2",
        name: "Forge",
        detail: Detail::Agent { avatar: "stack" },
    },
    Person {
        key: "a3",
        name: "Scout",
        detail: Detail::Agent { avatar: "grid" },
    },
];

/// The member that creates projects, epics and labels.
const ADMIN: &str = "u1";

const LABELS: [&str; 6] = ["backend", "frontend", "design", "bug", "docs", "infra"];

/// (prototype id, key, name)
const PROJECTS: [(&str, &str, &str); 2] = [("p1", "ZIR", "Zirkular"), ("p2", "REF", "uirefs")];

/// (prototype id, project, name)
const EPICS: [(&str, &str, &str); 6] = [
    ("e1", "p1", "Change log & sync"),
    ("e2", "p1", "Agent API"),
    ("e3", "p1", "Web app"),
    ("e4", "p1", "Inbox"),
    ("e5", "p2", "Search"),
    ("e6", "p2", "Ingestion"),
];

struct Raw {
    /// The key in the prototype. Keys here are assigned in order per project,
    /// so REF-21 becomes REF-1.
    key: &'static str,
    project: &'static str,
    epic: Option<&'static str>,
    title: &'static str,
    status: Status,
    assignee: Option<&'static str>,
    labels: &'static [&'static str],
    /// Minutes before now.
    updated: i64,
    creator: &'static str,
}

/// One row of the prototype's `RAW` table, in its column order.
macro_rules! raw {
    ($key:expr, $project:expr, $epic:expr, $title:expr, $status:expr, $assignee:expr, $labels:expr, $updated:expr, $creator:expr $(,)?) => {
        Raw {
            key: $key,
            project: $project,
            epic: $epic,
            title: $title,
            status: $status,
            assignee: $assignee,
            labels: $labels,
            updated: $updated,
            creator: $creator,
        }
    };
}

use Status::{Backlog, Canceled, Done, InProgress, InReview, Todo};

/// In board order within each lane.
const RAW: [Raw; 25] = [
    raw!(
        "ZIR-1",
        "p1",
        None,
        "Repository and CI skeleton for the Rust binary",
        Done,
        Some("a2"),
        &["backend"],
        8640,
        "u1",
    ),
    raw!(
        "ZIR-2",
        "p1",
        Some("e1"),
        "Storage adapter trait with a SQLite implementation",
        Done,
        Some("a2"),
        &["backend"],
        1100,
        "u1",
    ),
    raw!(
        "ZIR-3",
        "p1",
        Some("e1"),
        "Append-only changes table with a monotonic seq",
        Done,
        Some("a2"),
        &["backend"],
        5760,
        "u1",
    ),
    raw!(
        "ZIR-4",
        "p1",
        None,
        "Email and password sign-in with invite links",
        InReview,
        Some("a1"),
        &["backend"],
        95,
        "u1",
    ),
    raw!(
        "ZIR-5",
        "p1",
        Some("e1"),
        "SSE endpoint that streams changes after a cursor",
        InProgress,
        Some("a2"),
        &["backend"],
        42,
        "u1",
    ),
    raw!(
        "ZIR-6",
        "p1",
        Some("e3"),
        "IndexedDB store and delta apply in the web client",
        InProgress,
        Some("a1"),
        &["frontend"],
        18,
        "u2",
    ),
    raw!(
        "ZIR-7",
        "p1",
        Some("e3"),
        "Issue list with keyboard navigation",
        Todo,
        Some("u2"),
        &["frontend", "design"],
        300,
        "u2",
    ),
    raw!(
        "ZIR-8",
        "p1",
        Some("e2"),
        "GET /me/events with a cursor and typed events",
        InProgress,
        Some("a3"),
        &["backend"],
        64,
        "u1",
    ),
    raw!(
        "ZIR-9",
        "p1",
        Some("e2"),
        "MCP server on top of the REST API",
        Todo,
        Some("a3"),
        &["backend"],
        180,
        "u1",
    ),
    raw!(
        "ZIR-10",
        "p1",
        Some("e2"),
        "Connect flow: one-time code and POST /connect",
        Todo,
        Some("u1"),
        &["backend", "design"],
        1440,
        "u1",
    ),
    raw!(
        "ZIR-11",
        "p1",
        Some("e4"),
        "Request types: question, choice and approval",
        Todo,
        Some("a1"),
        &["backend"],
        720,
        "u1",
    ),
    raw!(
        "ZIR-12",
        "p1",
        Some("e1"),
        "Change-log schema for history, feeds and sync",
        InReview,
        Some("a2"),
        &["backend"],
        25,
        "u1",
    ),
    raw!(
        "ZIR-13",
        "p1",
        Some("e4"),
        "Inbox counter in the sidebar and tab bar",
        Backlog,
        None,
        &["frontend"],
        2880,
        "u2",
    ),
    raw!(
        "ZIR-14",
        "p1",
        Some("e1"),
        "Postgres implementation of the storage adapter",
        Backlog,
        None,
        &["backend"],
        4320,
        "u1",
    ),
    raw!(
        "ZIR-15",
        "p1",
        Some("e4"),
        "Inbox order and grouping",
        InProgress,
        Some("a1"),
        &["design"],
        60,
        "u1",
    ),
    raw!(
        "ZIR-16",
        "p1",
        Some("e3"),
        "Agent profile with name and avatar",
        Todo,
        Some("u2"),
        &["frontend"],
        900,
        "u2",
    ),
    raw!(
        "ZIR-17",
        "p1",
        Some("e2"),
        "Labels over REST",
        Done,
        Some("a3"),
        &["backend"],
        300,
        "u1",
    ),
    raw!(
        "ZIR-20",
        "p1",
        Some("e3"),
        "Seed script with demo data",
        Done,
        Some("u2"),
        &["frontend"],
        130,
        "u2",
    ),
    raw!(
        "ZIR-18",
        "p1",
        Some("e3"),
        "PWA manifest and install prompt",
        Backlog,
        Some("u1"),
        &["frontend"],
        5000,
        "u1",
    ),
    raw!(
        "ZIR-19",
        "p1",
        None,
        "Spike: ElectricSQL for sync",
        Canceled,
        Some("u1"),
        &[],
        6000,
        "u1",
    ),
    raw!(
        "REF-21",
        "p2",
        Some("e5"),
        "Rank tag matches above description matches",
        InProgress,
        Some("a3"),
        &["backend"],
        180,
        "u1",
    ),
    raw!(
        "REF-22",
        "p2",
        Some("e6"),
        "Thumbnail cache for list views",
        Todo,
        Some("a2"),
        &["backend"],
        1300,
        "u1",
    ),
    raw!(
        "REF-23",
        "p2",
        Some("e6"),
        "Detect duplicates when saving a reference",
        Backlog,
        Some("u1"),
        &["backend"],
        7000,
        "u1",
    ),
    raw!(
        "REF-24",
        "p2",
        Some("e5"),
        "Filter search results by type",
        Done,
        Some("a3"),
        &["frontend"],
        3000,
        "u2",
    ),
    raw!(
        "REF-25",
        "p2",
        Some("e6"),
        "Ingestion fails on X posts with video",
        InReview,
        Some("a1"),
        &["bug"],
        40,
        "u2",
    ),
];

/// (prototype key, description in HTML)
const DESCS: [(&str, &str); 4] = [
    ("ZIR-12", "<p>One table is the source for three things: the history of each issue, the event feed of each actor, and the sync of the web client.</p><p>Every write appends one row. Clients and agents read forward from a cursor, so <code>seq</code> must be monotonic and gapless.</p>"),
    ("ZIR-9", "<p>Expose the same operations as the REST API as MCP tools, one tool per operation. No logic of its own: it calls the API with the agent token.</p>"),
    ("ZIR-15", "<p>Decide how requests are ordered in the inbox, and whether they group by issue or by agent.</p>"),
    ("REF-21", "<p>A tag hit and a description hit score the same today. Searches for a concept return weak matches first.</p>"),
];

/// One thing that happened to an issue after it was created.
#[derive(Clone)]
enum Beat {
    Assign {
        by: &'static str,
        at: i64,
        to: &'static str,
    },
    Status {
        by: &'static str,
        at: i64,
        from: Status,
        to: Status,
    },
    Comment {
        by: &'static str,
        at: i64,
        html: &'static str,
    },
    Pause {
        by: &'static str,
        at: i64,
    },
    Ask(&'static Req),
    /// The answer to a request that has one.
    Answer(&'static Req),
}

impl Beat {
    fn at(&self) -> i64 {
        match self {
            Beat::Assign { at, .. }
            | Beat::Status { at, .. }
            | Beat::Comment { at, .. }
            | Beat::Pause { at, .. } => *at,
            Beat::Ask(req) => req.at,
            Beat::Answer(req) => req.answer.as_ref().map_or(req.at, |a| a.at),
        }
    }
}

/// A request of the prototype (`REQUESTS` in `data.js`). Times are minutes before now.
struct Req {
    id: &'static str,
    issue: &'static str,
    from: &'static str,
    to: &'static str,
    at: i64,
    title: &'static str,
    /// The context, shown first as a text block.
    html: &'static str,
    /// The answer blocks, as JSON.
    ask: &'static str,
    answer: Option<Ans>,
}

/// An approval's answer.
struct Ans {
    approved: bool,
    note: &'static str,
    at: i64,
}

const REQUESTS: [Req; 5] = [
    Req {
        id: "r1",
        issue: "ZIR-12",
        from: "a2",
        to: "u1",
        at: 24,
        title: "Approve the change-log schema",
        html: "<p>One <code>changes</code> table: <code>seq</code> (the cursor), <code>actor</code>, <code>entity</code>, <code>entity_id</code>, <code>op</code>, <code>data</code> (JSON diff) and <code>at</code>.</p><p>Feeds filter by relevance at read time, so a write is always one insert. If you approve, I merge the migration. If not, tell me what to change.</p>",
        ask: r#"[{"type": "approval", "label": "Merge the migration"}]"#,
        answer: None,
    },
    Req {
        id: "r2",
        issue: "ZIR-15",
        from: "a1",
        to: "u1",
        at: 58,
        title: "How should the inbox order requests?",
        html: "<p>An agent blocks while it waits, so waiting time matters more than recency.</p>",
        ask: r#"[{"type": "choice", "options": [
            {"label": "Oldest first: the agent that has waited longest comes first", "recommended": true},
            {"label": "Newest first"},
            {"label": "Group by issue, then oldest first"}
        ]}]"#,
        answer: None,
    },
    Req {
        id: "r3",
        issue: "REF-21",
        from: "a3",
        to: "u1",
        at: 175,
        title: "Which tags should rank above description matches?",
        html: "<p>I can boost only <code>concept:</code> tags, all tags, or a list you give me.</p>",
        ask: r#"[{"type": "multi", "label": "Rank above description matches", "options": [
            {"label": "concept: tags", "recommended": true},
            {"label": "topic: tags"},
            {"label": "person: tags"}
        ]}]"#,
        answer: None,
    },
    Req {
        id: "r4",
        issue: "REF-25",
        from: "a1",
        to: "u2",
        at: 38,
        title: "Retry failed video downloads with the yt-dlp fallback?",
        html: "<p>The main downloader fails on 4 of 9 test posts. The fallback fixes all of them, but adds 3 s per post.</p>",
        ask: r#"[{"type": "approval", "label": "Use the fallback"}]"#,
        answer: None,
    },
    Req {
        id: "r5",
        issue: "ZIR-3",
        from: "a2",
        to: "u1",
        at: 5900,
        title: "Use one SQLite file in WAL mode?",
        html: "<p>WAL lets readers keep reading while one writer appends.</p>",
        ask: r#"[{"type": "approval"}]"#,
        answer: Some(Ans {
            approved: true,
            note: "Yes. Keep the path configurable.",
            at: 5880,
        }),
    },
];

const APPROVAL: &str = "approval";

fn request_blocks(req: &Req) -> Result<Vec<Block>> {
    let mut blocks = vec![Block::Text {
        text: markdown(req.html),
    }];
    let ask: Vec<Block> = serde_json::from_str(req.ask)
        .map_err(|e| Error::Internal(format!("seed: request {}: {e}", req.id)))?;
    blocks.extend(ask);
    Ok(blocks)
}

/// The handcrafted histories: (key, created by, created at, beats).
/// Times are minutes before now.
fn crafted(key: &str) -> Option<(&'static str, i64, Vec<Beat>)> {
    use Beat::{Assign, Comment, Pause, Status as St};
    Some(match key {
        "ZIR-12" => ("u1", 2880, vec![
            Assign { by: "u1", at: 2870, to: "a2" },
            St { by: "a2", at: 1500, from: Todo, to: InProgress },
            Comment { by: "a2", at: 1490, html: "<p>Starting from ZIR-3. The open question is whether feeds are stored per actor or filtered on read. I will try filter-on-read first: it keeps each write to one insert.</p>" },
            Comment { by: "u2", at: 900, html: "<p>Filter-on-read sounds right for v1, @{a2}. Make sure <code>seq</code> has no gaps under concurrent writes, because clients use it as their cursor.</p>" },
            Comment { by: "a2", at: 120, html: "<p>No gaps with one writer: SQLite serializes writes, and on Postgres <code>seq</code> comes from one sequence inside the same transaction. With 10k changes, reading one actor\u{2019}s feed takes 4 ms.</p>" },
            St { by: "a2", at: 30, from: InProgress, to: InReview },
        ]),
        "ZIR-9" => ("u1", 4300, vec![
            Assign { by: "u1", at: 4290, to: "a3" },
            St { by: "a3", at: 1400, from: Backlog, to: Todo },
            Comment { by: "a3", at: 300, html: "<p>I can start as soon as the REST routes for issues and comments are stable.</p>" },
            Pause { by: "u1", at: 180 },
            Comment { by: "u1", at: 179, html: "<p>Pausing until ZIR-8 lands. @{a3}, the MCP tools should mirror the final event types.</p>" },
        ]),
        "ZIR-15" => ("u1", 1500, vec![
            Assign { by: "u1", at: 1490, to: "a1" },
            St { by: "a1", at: 300, from: Todo, to: InProgress },
            Comment { by: "a1", at: 90, html: "<p>I drafted three orders and asked @{u1} which one to build.</p>" },
        ]),
        "REF-21" => ("u1", 2000, vec![
            Assign { by: "u1", at: 1990, to: "a3" },
            St { by: "a3", at: 600, from: Todo, to: InProgress },
        ]),
        "REF-25" => ("u2", 900, vec![
            Assign { by: "u2", at: 890, to: "a1" },
            St { by: "a1", at: 400, from: Todo, to: InProgress },
            St { by: "a1", at: 41, from: InProgress, to: InReview },
        ]),
        "ZIR-3" => ("u1", 7000, vec![
            Assign { by: "u1", at: 6990, to: "a2" },
            St { by: "a2", at: 6000, from: Todo, to: InProgress },
            St { by: "a2", at: 5760, from: InProgress, to: Done },
        ]),
        _ => return None,
    })
}

/// Created, assigned and moved once, like the prototype does for issues
/// without a handcrafted history.
fn generated(item: &Raw) -> (&'static str, i64, Vec<Beat>) {
    let created = item.updated + 600 + i64::try_from(item.key.len() * 97 % 900).unwrap_or(0);
    let mut beats = vec![];
    if let Some(to) = item.assignee {
        beats.push(Beat::Assign {
            by: item.creator,
            at: created - 5,
            to,
        });
    }
    match item.status {
        Backlog | Todo => {}
        Canceled => beats.push(Beat::Status {
            by: item.creator,
            at: item.updated,
            from: Backlog,
            to: Canceled,
        }),
        status => beats.push(Beat::Status {
            by: item.assignee.unwrap_or(item.creator),
            at: item.updated,
            from: Todo,
            to: status,
        }),
    }
    (item.creator, created, beats)
}

/// The prototype writes bodies in HTML; the tracker stores markdown.
fn markdown(html: &str) -> String {
    html.replace("</p><p>", "\n\n")
        .replace("<p>", "")
        .replace("</p>", "")
        .replace("<code>", "`")
        .replace("</code>", "`")
}

/// One member the seed created. Agents carry the one-time token.
#[derive(Debug, Serialize)]
pub struct SeededMember {
    pub id: String,
    pub name: String,
    pub kind: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub email: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub password: Option<&'static str>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub token: Option<String>,
}

#[derive(Debug, Serialize)]
pub struct Seeded {
    pub members: Vec<SeededMember>,
    pub projects: usize,
    pub epics: usize,
    pub labels: usize,
    pub issues: usize,
    pub comments: usize,
    pub requests: usize,
    pub paused: usize,
}

struct Writer<'a> {
    store: &'a SqliteStore,
}

impl Writer<'_> {
    fn apply(&self, actor: &Actor, command: &Command, at: i64) -> Result<Vec<Event>> {
        self.store
            .transact(&mut |tx| apply_in(tx, actor, command, at))
    }
}

/// Everything happened before `now`: members first, then the board, then the stories.
const FOUNDING_MINUTES: i64 = 20_000;

pub fn seed_demo(store: &SqliteStore, now: i64) -> Result<Seeded> {
    if !store.projects()?.is_empty() {
        return Err(Error::Conflict(
            "the database already has projects: seed an empty one".into(),
        ));
    }
    let write = Writer { store };
    let ago = |minutes: i64| now - minutes * MINUTE_MS;
    let founding = ago(FOUNDING_MINUTES);
    let created_id = |events: &[Event]| -> Result<String> {
        events
            .first()
            .and_then(|e| e.payload["id"].as_str())
            .map(String::from)
            .ok_or_else(|| Error::Internal("seed: a command made no event".into()))
    };

    let mut ids: BTreeMap<&str, String> = BTreeMap::new();
    let mut members = vec![];
    for person in &PEOPLE {
        let (command, kind, email, password) = match person.detail {
            Detail::Human { email, role } => (
                Command::JoinHuman {
                    name: person.name.into(),
                    email: email.into(),
                    role: Some(role.into()),
                    password_hash: auth::hash_password(DEMO_PASSWORD)?,
                },
                "human",
                Some(email.to_string()),
                Some(DEMO_PASSWORD),
            ),
            Detail::Agent { avatar } => (
                Command::JoinAgent {
                    name: person.name.into(),
                    avatar: avatar.into(),
                    avatar_image: None,
                },
                "agent",
                None,
                None,
            ),
        };
        let id = created_id(&write.apply(&Actor::System, &command, founding)?)?;
        let token = (kind == "agent")
            .then(|| auth::mint_token(store, &id, now))
            .transpose()?;
        ids.insert(person.key, id.clone());
        members.push(SeededMember {
            id,
            name: person.name.into(),
            kind,
            email,
            password,
            token,
        });
    }
    let member_id = |key: &str| -> Result<String> {
        ids.get(key)
            .cloned()
            .ok_or_else(|| Error::Internal(format!("seed: unknown person {key}")))
    };
    let admin = Actor::Member(member_id(ADMIN)?);

    for name in LABELS {
        write.apply(
            &admin,
            &Command::CreateLabel { name: name.into() },
            founding,
        )?;
    }
    let mut project_ids = BTreeMap::new();
    for (proto, key, name) in PROJECTS {
        let events = write.apply(
            &admin,
            &Command::CreateProject {
                key: key.into(),
                name: name.into(),
            },
            founding,
        )?;
        project_ids.insert(proto, created_id(&events)?);
    }
    let mut epic_ids = BTreeMap::new();
    for (proto, project, name) in EPICS {
        let events = write.apply(
            &admin,
            &Command::CreateEpic {
                project_id: project_ids[project].clone(),
                name: name.into(),
                description: None,
            },
            founding,
        )?;
        epic_ids.insert(proto, created_id(&events)?);
    }

    // Keys are assigned in creation order, so create in the prototype's numeric order.
    let number = |item: &&Raw| -> u32 { item.key[4..].parse().unwrap_or(0) };
    let mut in_key_order: Vec<&Raw> = RAW.iter().collect();
    in_key_order.sort_by_key(|item| (item.project, number(item)));

    let mut real_keys: BTreeMap<&str, String> = BTreeMap::new();
    let mut stories: Vec<(String, Beat)> = vec![];
    for item in in_key_order {
        let (creator, created, beats) = crafted(item.key).unwrap_or_else(|| generated(item));
        let first_status = beats.iter().find_map(|b| match b {
            Beat::Status { from, .. } => Some(*from),
            _ => None,
        });
        let description = DESCS
            .iter()
            .find(|(key, _)| *key == item.key)
            .map(|(_, html)| markdown(html));
        let events = write.apply(
            &Actor::Member(member_id(creator)?),
            &Command::CreateIssue(IssueDraft {
                project_id: project_ids[item.project].clone(),
                title: item.title.into(),
                description,
                status: Some(first_status.unwrap_or(item.status)),
                note: None,
                assignee_id: None,
                epic_id: item.epic.map(|e| epic_ids[e].clone()),
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: item.labels.iter().map(|l| l.to_string()).collect(),
                parent: None,
                files: vec![],
            }),
            ago(created),
        )?;
        let key = events
            .first()
            .and_then(|e| e.issue_key.clone())
            .ok_or_else(|| Error::Internal("seed: an issue was created without a key".into()))?;
        real_keys.insert(item.key, key.clone());
        stories.extend(beats.into_iter().map(|beat| (key.clone(), beat)));
    }

    for req in &REQUESTS {
        let key = real_keys[req.issue].clone();
        stories.push((key.clone(), Beat::Ask(req)));
        if req.answer.is_some() {
            stories.push((key, Beat::Answer(req)));
        }
    }

    // Oldest first, so every issue's history is in order and the log is nearly so.
    stories.sort_by_key(|(_, beat)| std::cmp::Reverse(beat.at()));
    let mut comments = 0;
    let mut request_ids: BTreeMap<&str, String> = BTreeMap::new();
    for (key, beat) in &stories {
        let (by, at, command) = match beat {
            Beat::Assign { by, at, to } => (
                by,
                at,
                Command::UpdateIssue {
                    key: key.clone(),
                    patch: IssuePatch {
                        assignee_id: Some(Some(member_id(to)?)),
                        ..IssuePatch::default()
                    },
                },
            ),
            Beat::Status { by, at, to, .. } => (
                by,
                at,
                Command::UpdateIssue {
                    key: key.clone(),
                    patch: IssuePatch {
                        status: Some(*to),
                        ..IssuePatch::default()
                    },
                },
            ),
            Beat::Comment { by, at, html } => {
                comments += 1;
                let mut body = markdown(html);
                for (person, id) in &ids {
                    body = body.replace(&format!("@{{{person}}}"), &format!("@{{{id}}}"));
                }
                (
                    by,
                    at,
                    Command::CreateComment {
                        idempotency_key: None,
                        attachments: vec![],
                        reply_to: None,
                        issue_key: key.clone(),
                        body,
                    },
                )
            }
            Beat::Pause { by, at } => (by, at, Command::PauseIssue { key: key.clone() }),
            Beat::Ask(req) => (
                &req.from,
                &req.at,
                Command::CreateRequest {
                    issue_key: key.clone(),
                    to: member_id(req.to)?,
                    title: req.title.into(),
                    app: None,
                    blocks: request_blocks(req)?,
                },
            ),
            Beat::Answer(req) => {
                let answer = req
                    .answer
                    .as_ref()
                    .ok_or_else(|| Error::Internal("seed: a request has no answer".into()))?;
                let id = request_ids
                    .get(req.id)
                    .cloned()
                    .ok_or_else(|| Error::Internal("seed: answer before request".into()))?;
                (
                    &req.to,
                    &answer.at,
                    Command::AnswerRequest {
                        id,
                        answer: AnswerDraft::value(
                            APPROVAL,
                            BlockValue::Approval {
                                approved: answer.approved,
                                note: Some(answer.note.into()),
                            },
                        ),
                    },
                )
            }
        };
        let events = write.apply(&Actor::Member(member_id(by)?), &command, ago(*at))?;
        if let Beat::Ask(req) = beat {
            request_ids.insert(req.id, created_id(&events)?);
        }
    }

    // Arrange every lane like the prototype's list: walking the list backwards,
    // each issue goes on top of its lane.
    for item in RAW.iter().rev() {
        let key = &real_keys[item.key];
        let lane = store.issues(&IssueFilter {
            project_id: Some(project_ids[item.project].clone()),
            status: Some(item.status),
            ..IssueFilter::default()
        })?;
        let top = lane
            .iter()
            .filter(|i| &i.key != key)
            .min_by(|a, b| a.rank.cmp(&b.rank));
        let already_first = lane
            .iter()
            .min_by(|a, b| a.rank.cmp(&b.rank))
            .map(|i| &i.key)
            == Some(key);
        if let (Some(top), false) = (top, already_first) {
            write.apply(
                &admin,
                &Command::MoveIssue {
                    key: key.clone(),
                    status: None,
                    before: Some(top.key.clone()),
                    after: None,
                    note: None,
                },
                now,
            )?;
        }
    }

    Ok(Seeded {
        members,
        projects: PROJECTS.len(),
        epics: EPICS.len(),
        labels: LABELS.len(),
        issues: RAW.len(),
        comments,
        requests: REQUESTS.len(),
        paused: stories
            .iter()
            .filter(|(_, beat)| matches!(beat, Beat::Pause { .. }))
            .count(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::apply::fixtures::ByKey;
    use crate::model::{Member, RequestState};
    use crate::store::RequestFilter;

    const NOW: i64 = 1_800_000_000_000;

    fn seeded() -> (SqliteStore, Seeded) {
        let store = SqliteStore::open_in_memory().unwrap();
        let report = seed_demo(&store, NOW).unwrap();
        (store, report)
    }

    fn member(store: &SqliteStore, name: &str) -> Member {
        store
            .members()
            .unwrap()
            .into_iter()
            .find(|m| m.name == name)
            .unwrap()
    }

    /// The key an issue of the prototype gets here: numbered in order per
    /// project, so REF-21 is REF-1.
    fn seeded_key(item: &Raw) -> String {
        let (prefix, number) = item.key.split_once('-').unwrap();
        let number: usize = number.parse().unwrap();
        let first = if prefix == "REF" { 21 } else { 1 };
        format!("{prefix}-{}", number - first + 1)
    }

    #[test]
    fn creates_the_demo_team_and_board() {
        let (store, report) = seeded();
        assert_eq!(report.members.len(), 5);
        // The two projects, and a personal one for each of the two humans.
        assert_eq!(store.projects().unwrap().len(), 4);
        assert_eq!(store.epics(None).unwrap().len(), 6);
        assert_eq!(store.labels().unwrap().len(), 6);
        assert_eq!(store.issues(&IssueFilter::default()).unwrap().len(), 25);
    }

    #[test]
    fn every_issue_ends_as_the_prototype_has_it() {
        let (store, _) = seeded();
        for item in &RAW {
            let issue = store
                .issue(&store.id_of(&seeded_key(item)))
                .unwrap()
                .unwrap();
            assert_eq!(issue.title, item.title);
            assert_eq!(issue.status, item.status, "{}", item.title);
            let assignee = issue
                .assignee_id
                .map(|id| store.member(&id).unwrap().unwrap().name);
            let expected = item
                .assignee
                .map(|k| PEOPLE.iter().find(|p| p.key == k).unwrap().name.to_string());
            assert_eq!(assignee, expected, "{}", item.title);
            let mut labels: Vec<_> = item.labels.iter().map(|l| l.to_string()).collect();
            labels.sort();
            assert_eq!(issue.labels, labels, "{}", item.title);
        }
    }

    #[test]
    fn mentions_name_the_created_members() {
        let (store, _) = seeded();
        let forge = member(&store, "Forge");
        let comments = store.comments(&store.id_of("ZIR-12")).unwrap();
        let mentioning: Vec<_> = comments.iter().filter(|c| !c.mentions.is_empty()).collect();
        assert_eq!(mentioning.len(), 1);
        assert_eq!(mentioning[0].mentions, vec![forge.id.clone()]);
        assert!(mentioning[0].body.contains(&format!("@{{{}}}", forge.id)));
        assert!(!mentioning[0].body.contains('<'));
    }

    #[test]
    fn lanes_keep_the_prototype_order() {
        let (store, _) = seeded();
        for (_, key, _) in PROJECTS {
            let project = store
                .project_by_id(store.id_of(&format!("{key}-1")).project())
                .unwrap()
                .unwrap();
            for status in Status::ALL {
                let expected: Vec<String> = RAW
                    .iter()
                    .filter(|r| r.project == project_proto(&project.key) && r.status == status)
                    .map(seeded_key)
                    .collect();
                let mut lane = store
                    .issues(&IssueFilter {
                        project_id: Some(project.id.clone()),
                        status: Some(status),
                        ..IssueFilter::default()
                    })
                    .unwrap();
                lane.sort_by(|a, b| a.rank.cmp(&b.rank));
                let keys: Vec<String> = lane.into_iter().map(|i| i.key).collect();
                assert_eq!(keys, expected);
            }
        }
    }

    fn project_proto(key: &str) -> &'static str {
        PROJECTS.iter().find(|p| p.1 == key).unwrap().0
    }

    #[test]
    fn history_is_backdated_from_now() {
        let (store, _) = seeded();
        let issue = store.issue(&store.id_of("ZIR-12")).unwrap().unwrap();
        assert_eq!(issue.created_at, NOW - 2880 * MINUTE_MS);
        // The latest thing on it is request r1, asked 24 minutes ago.
        assert_eq!(issue.updated_at, NOW - 24 * MINUTE_MS);
    }

    #[test]
    fn the_prototype_requests_are_pending_or_answered_as_it_has_them() {
        let (store, report) = seeded();
        assert_eq!(report.requests, 5);
        let human = |name: &str| member(&store, name).id;
        let (unai, ane) = (human("Unai Esteibar"), human("Ane Goikoetxea"));

        let pending = |to: &str| {
            let mut titles: Vec<String> = store
                .requests(&RequestFilter {
                    to: Some(to.into()),
                    state: Some(RequestState::Pending),
                    ..RequestFilter::default()
                })
                .unwrap()
                .into_iter()
                .map(|r| r.title)
                .collect();
            titles.sort();
            titles
        };
        assert_eq!(
            pending(&unai),
            [
                "Approve the change-log schema",
                "How should the inbox order requests?",
                "Which tags should rank above description matches?",
            ]
        );
        assert_eq!(
            pending(&ane),
            ["Retry failed video downloads with the yt-dlp fallback?"]
        );

        let all = store.requests(&RequestFilter::default()).unwrap();
        let answered: Vec<_> = all
            .iter()
            .filter(|r| r.state == RequestState::Answered)
            .collect();
        assert_eq!(answered.len(), 1);
        let answer = answered[0].answer.as_ref().unwrap();
        assert_eq!(
            answer.draft.values[APPROVAL],
            BlockValue::Approval {
                approved: true,
                note: Some("Yes. Keep the path configurable.".into())
            }
        );
        assert_eq!((&answer.by, answer.at), (&unai, NOW - 5880 * MINUTE_MS));

        let options = all
            .iter()
            .flat_map(|r| &r.blocks)
            .find_map(|b| match b {
                Block::Choice { options, .. } => Some(options),
                _ => None,
            })
            .unwrap();
        assert_eq!(options.len(), 3);
        assert!(options[0].recommended);
    }

    #[test]
    fn zir_9_is_paused_by_unai_180_minutes_ago() {
        let (store, report) = seeded();
        assert_eq!(report.paused, 1);
        let issue = store.issue(&store.id_of("ZIR-9")).unwrap().unwrap();
        assert_eq!(issue.paused_by, Some(member(&store, "Unai Esteibar").id));
        assert_eq!(issue.paused_at, Some(NOW - 180 * MINUTE_MS));
    }

    #[test]
    fn agents_get_working_tokens_and_humans_a_password() {
        let (store, report) = seeded();
        for seeded in &report.members {
            match seeded.kind {
                "agent" => {
                    let token = seeded.token.as_deref().unwrap();
                    let found = auth::member_for_token(&store, token).unwrap().unwrap();
                    assert_eq!(found.id, seeded.id);
                }
                _ => {
                    let email = seeded.email.as_deref().unwrap();
                    assert!(auth::login(&store, email, DEMO_PASSWORD, NOW).is_ok());
                }
            }
        }
    }

    #[test]
    fn seeded_state_replays_from_the_log() {
        let (store, _) = seeded();
        let live = store.snapshot().unwrap();
        store.rebuild_projections().unwrap();
        assert_eq!(store.snapshot().unwrap(), live);
    }

    #[test]
    fn refuses_to_seed_a_board_that_already_has_projects() {
        let (store, _) = seeded();
        assert!(matches!(seed_demo(&store, NOW), Err(Error::Conflict(_))));
    }
}
