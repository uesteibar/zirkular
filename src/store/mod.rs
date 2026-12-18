//! Storage adapter. SQLite today, Postgres later: nothing outside this module
//! knows which one is in use.

pub mod sqlite;

use crate::error::Result;
use crate::model::{
    Code, CodeKind, Comment, Effect, Epic, Event, Issue, LaneEntry, Member, MemberId, NewEvent,
    Project, ProjectId, Request, RequestState, Status,
};

pub use sqlite::SqliteStore;

/// A write transaction. Dropped without commit means rolled back.
pub trait Tx {
    fn member(&mut self, id: &str) -> Result<Option<Member>>;
    fn member_by_email(&mut self, email: &str) -> Result<Option<Member>>;
    fn project_by_id(&mut self, id: &str) -> Result<Option<Project>>;
    fn project_by_key(&mut self, key: &str) -> Result<Option<Project>>;
    /// Whether a project ever had this key, deleted ones included.
    fn project_key_used(&mut self, key: &str) -> Result<bool>;
    fn project_issue_count(&mut self, project_id: &str) -> Result<i64>;
    fn epic(&mut self, id: &str) -> Result<Option<Epic>>;
    /// Keys of the issues in an epic, in creation order.
    fn epic_issue_keys(&mut self, epic_id: &str) -> Result<Vec<String>>;
    /// The stored spelling of a label name, matched without regard to case.
    fn label(&mut self, name: &str) -> Result<Option<String>>;
    fn issue(&mut self, key: &str) -> Result<Option<Issue>>;
    fn request(&mut self, id: &str) -> Result<Option<Request>>;
    /// A one-time code of this kind, found by the hash of its plaintext.
    fn code(&mut self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>>;
    /// The issues of one status of one project, in rank order.
    fn lane(&mut self, project_id: &str, status: Status) -> Result<Vec<LaneEntry>>;
    /// Events of these kinds with `at >= since`, oldest first.
    fn events_of_kinds_since(&mut self, kinds: &[&str], since: i64) -> Result<Vec<Event>>;
    /// Append to the log and return the event with its assigned `seq`.
    fn append(&mut self, event: NewEvent) -> Result<Event>;
    /// Update the projection tables for an event already appended.
    fn project(&mut self, event: &Event) -> Result<()>;
    /// Write something that lives next to the log: credentials, tokens, codes.
    /// None of it is derived from events, so none of it appears in them.
    fn effect(&mut self, effect: &Effect) -> Result<()>;
}

pub trait Store: Send + Sync + 'static {
    /// Run `f` in one transaction. `Err` rolls everything back. `f` may be
    /// called more than once if a backend retries, so it must not keep state.
    fn transact(&self, f: &mut dyn FnMut(&mut dyn Tx) -> Result<Vec<Event>>) -> Result<Vec<Event>>;

    /// Throw away the projection tables and replay the whole log into them.
    fn rebuild_projections(&self) -> Result<()>;

    /// Events with `seq > after`, in order.
    fn events_after(&self, after: i64, limit: usize) -> Result<Vec<Event>>;

    fn member(&self, id: &str) -> Result<Option<Member>>;
    fn members(&self) -> Result<Vec<Member>>;

    fn projects(&self) -> Result<Vec<Project>>;
    fn project_by_id(&self, id: &str) -> Result<Option<Project>>;
    fn project_by_key(&self, key: &str) -> Result<Option<Project>>;
    /// Epics of one project, or of all of them.
    fn epics(&self, project_id: Option<&str>) -> Result<Vec<Epic>>;
    fn epic(&self, id: &str) -> Result<Option<Epic>>;
    fn labels(&self) -> Result<Vec<String>>;

    fn issue(&self, key: &str) -> Result<Option<Issue>>;
    /// In board order: by project, then status, then rank.
    fn issues(&self, filter: &IssueFilter) -> Result<Vec<Issue>>;
    fn request(&self, id: &str) -> Result<Option<Request>>;
    /// In the order they were asked.
    fn requests(&self, filter: &RequestFilter) -> Result<Vec<Request>>;
    /// Requests of one issue, in the order they were asked.
    fn issue_requests(&self, issue_key: &str) -> Result<Vec<Request>>;
    /// A one-time code of this kind, found by the hash of its plaintext.
    fn code(&self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>>;
    /// Every code ever issued, oldest first, with its hash.
    fn codes(&self) -> Result<Vec<(String, Code)>>;
    /// Comments of an issue in the order they were written.
    fn comments(&self, issue_key: &str) -> Result<Vec<Comment>>;
    /// What happened to an issue, oldest first. Reordering is left out.
    fn issue_history(&self, issue_key: &str) -> Result<Vec<Event>>;

    /// The sequence number of the last event, 0 for an empty log.
    fn head_seq(&self) -> Result<i64>;
    /// Events that matter to `member`, with the cursor for the next page.
    fn feed(&self, member: &str, after: i64, limit: usize) -> Result<Feed>;
    /// The whole read model at one point of the log.
    fn snapshot(&self) -> Result<Snapshot>;

    /// A non-revoked human with a password, for login.
    fn login_candidate(&self, email: &str) -> Result<Option<(Member, String)>>;

    fn create_session(
        &self,
        member_id: &str,
        secret_hash: &str,
        now: i64,
        expires_at: i64,
    ) -> Result<()>;
    fn session_member(&self, secret_hash: &str, now: i64) -> Result<Option<Member>>;
    fn delete_session(&self, secret_hash: &str) -> Result<()>;

    fn create_token(&self, member_id: &str, secret_hash: &str, now: i64) -> Result<()>;
    /// Whether the member still has a session or a token.
    fn has_access(&self, member_id: &str) -> Result<bool>;
    fn token_member(&self, secret_hash: &str) -> Result<Option<Member>>;

    /// Schema version, integrity check result and counts, for `doctor`.
    fn health(&self) -> Result<Health>;
}

/// One page of a member's feed. Pass `next` as `after` to read on: it never
/// skips an event, however many were written since.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize)]
pub struct Feed {
    pub events: Vec<Event>,
    pub next: i64,
}

/// The read model plus the `seq` of the last event it includes.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize)]
pub struct Snapshot {
    pub seq: i64,
    pub members: Vec<Member>,
    pub projects: Vec<Project>,
    pub epics: Vec<Epic>,
    pub labels: Vec<String>,
    pub issues: Vec<Issue>,
    pub comments: Vec<Comment>,
    pub requests: Vec<Request>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct IssueFilter {
    pub project_id: Option<ProjectId>,
    pub epic_id: Option<String>,
    pub status: Option<Status>,
    pub assignee: Option<AssigneeFilter>,
    pub label: Option<String>,
    /// `Some(true)`: has an active claim. `Some(false)`: none, or a stale one.
    pub claimed: Option<bool>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct RequestFilter {
    pub to: Option<MemberId>,
    pub from: Option<MemberId>,
    pub state: Option<RequestState>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AssigneeFilter {
    Member(MemberId),
    Unassigned,
}

#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize)]
pub struct Health {
    pub schema_version: i64,
    pub latest_schema_version: i64,
    pub integrity: String,
    pub events: i64,
    pub members: i64,
}
