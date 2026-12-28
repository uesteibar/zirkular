//! Storage adapter. SQLite today, Postgres later: nothing outside this module
//! knows which one is in use.

pub mod sqlite;

use crate::app_icon::AppIcon;
use crate::attachments::{Attachment, Files};
use crate::error::Result;
use crate::events::IssueSlice;
use crate::model::{
    Code, CodeKind, Comment, Device, Effect, Epic, Event, InboxRow, Issue, IssueFile, IssueId,
    IssueLink, Label, LaneEntry, Member, MemberId, Membership, Mention, MyWorkspace, NewEvent,
    NewPushSubscription, NotificationSettings, OpenItem, PendingAction, PendingFile, Project,
    ProjectId, PushIssue, PushSubscription, Recurrence, Request, RequestState, Status, Workspace,
    WorkspaceId,
};
use crate::views::View;

use crate::placed::Places;
use crate::pulse::{Board, Since};

pub use sqlite::SqliteStore;

/// A write transaction. Dropped without commit means rolled back.
pub trait Tx {
    fn member(&mut self, id: &str) -> Result<Option<Member>>;
    fn member_by_email(&mut self, email: &str) -> Result<Option<Member>>;
    /// Every member, revoked ones included, in the order they joined.
    fn members(&mut self) -> Result<Vec<Member>>;
    /// Every live workspace, the oldest first.
    fn workspaces(&mut self) -> Result<Vec<Workspace>>;
    /// The live workspace with this slug, else the last deleted one that had it.
    fn workspace_by_slug(&mut self, slug: &str) -> Result<Option<Workspace>>;
    /// The workspaces a member is in now, the oldest first.
    fn workspaces_of(&mut self, member: &str) -> Result<Vec<MyWorkspace>>;
    /// Every membership of a workspace, ended ones too, in the order they joined.
    fn memberships(&mut self, workspace_id: &str) -> Result<Vec<Membership>>;
    /// Every live project of a workspace, personal ones too.
    fn workspace_projects(&mut self, workspace_id: &str) -> Result<Vec<Project>>;
    fn project_by_id(&mut self, id: &str) -> Result<Option<Project>>;
    /// Keys and labels belong to a workspace: a lookup by one always says which.
    fn project_by_key(&mut self, workspace_id: &str, key: &str) -> Result<Option<Project>>;
    /// Every project with this key that ever was in the workspace: made there or
    /// transferred to it, deleted ones and those that left included.
    fn projects_ever_keyed(&mut self, workspace_id: &str, key: &str) -> Result<Vec<ProjectId>>;
    fn project_key_used(&mut self, workspace_id: &str, key: &str) -> Result<bool> {
        Ok(!self.projects_ever_keyed(workspace_id, key)?.is_empty())
    }
    fn project_issue_count(&mut self, project_id: &str) -> Result<i64>;
    fn epic(&mut self, id: &str) -> Result<Option<Epic>>;
    /// Keys of the issues in an epic, in creation order.
    fn epic_issue_keys(&mut self, epic_id: &str) -> Result<Vec<String>>;
    /// The stored spelling of a label name, matched without regard to case.
    fn label(&mut self, workspace_id: &str, name: &str) -> Result<Option<Label>>;
    fn issue(&mut self, id: &IssueId) -> Result<Option<Issue>>;
    fn issue_in(&mut self, workspace_id: &str, key: &str) -> Result<Option<Issue>>;
    /// Issues in board order, as `Store::issues`.
    fn issues_where(&mut self, filter: &IssueFilter) -> Result<Vec<Issue>>;
    /// The links an issue is in, either way round.
    fn issue_links(&mut self, id: &IssueId) -> Result<Vec<IssueLink>>;
    fn comment(&mut self, id: &str) -> Result<Option<Comment>>;
    fn issue_file(&mut self, id: &str) -> Result<Option<IssueFile>>;
    /// A file uploaded before its issue exists, whoever uploaded it.
    fn pending_file(&mut self, id: &str) -> Result<Option<PendingFile>>;
    /// The files of an issue, in the order they were added.
    fn issue_attachments(&mut self, id: &IssueId) -> Result<Vec<IssueFile>>;
    /// The issue and everything that hangs off it, as a delete takes it.
    fn issue_slice(&mut self, id: &IssueId) -> Result<Option<IssueSlice>>;
    /// What happened to an issue, oldest first, as `Store::issue_history`.
    fn events_of_issue(&mut self, id: &IssueId) -> Result<Vec<Event>>;
    /// The `kind` events `actor` wrote under the idempotency `key` (law 40),
    /// oldest first: one per project or issue the key was used in.
    fn events_keyed(&mut self, kind: &str, actor: &str, key: &str) -> Result<Vec<Event>>;
    /// The requests of a project still to be answered, oldest first.
    fn pending_requests(&mut self, project_id: &str) -> Result<Vec<Request>>;
    /// The recurrences of a project that are not deleted.
    fn recurrences_of(&mut self, project_id: &str) -> Result<Vec<Recurrence>>;
    /// The epics of a project, oldest first.
    fn view(&mut self, id: &str) -> Result<Option<View>>;
    /// A project's views, in their order.
    fn project_views(&mut self, project_id: &str) -> Result<Vec<View>>;
    fn project_epics(&mut self, project_id: &str) -> Result<Vec<Epic>>;
    /// A recurrence that is not deleted, in a project that is not deleted.
    fn recurrence(&mut self, id: &str) -> Result<Option<Recurrence>>;
    fn request(&mut self, id: &str) -> Result<Option<Request>>;
    fn attachment(&mut self, id: &str) -> Result<Option<Attachment>>;
    /// A one-time code of this kind, found by the hash of its plaintext.
    fn code(&mut self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>>;
    /// The issues of one status of one project, in rank order.
    fn lane(&mut self, project_id: &str, status: Status) -> Result<Vec<LaneEntry>>;
    /// Events of these kinds with `at >= since`, oldest first.
    /// The sequence number of the last event, 0 for an empty log.
    fn head_seq(&mut self) -> Result<i64>;
    /// A member's push settings, the defaults when they never changed them.
    fn notification_settings(&mut self, member_id: &str) -> Result<NotificationSettings>;
    fn events_of_kinds_since(&mut self, kinds: &[&str], since: i64) -> Result<Vec<Event>>;
    /// The personal projects `viewer` may not see.
    fn hidden_in(&mut self, viewer: Viewer) -> Result<Hidden>;
    /// The workspace of a project, a deleted one included.
    fn workspace_of_project(&mut self, id: &str) -> Result<Option<WorkspaceId>>;
    /// The personal project an event is about, if it is in one.
    fn event_scope(&mut self, event: &NewEvent) -> Result<Option<ProjectId>>;
    /// Append to the log and return the event with its assigned `seq`.
    fn append(&mut self, event: NewEvent) -> Result<Event>;
    /// Update the projection tables for an event already appended.
    fn project(&mut self, event: &Event) -> Result<()>;
    /// Write something that lives next to the log: credentials, tokens, codes.
    /// None of it is derived from events, so none of it appears in them.
    fn effect(&mut self, effect: &Effect) -> Result<()>;
    /// The held action of this kind still waiting on this target, if any.
    /// Held actions are queued and dropped by `effect`.
    fn queued_action(&mut self, kind: &str, target: &str) -> Result<Option<PendingAction>>;
    /// The held actions due at `now`, oldest due first.
    fn due_actions(&mut self, now: i64) -> Result<Vec<PendingAction>>;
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
    /// Every live workspace, the oldest first.
    fn workspaces(&self) -> Result<Vec<Workspace>>;
    /// The workspaces a member is in now, the oldest first.
    fn workspaces_of(&self, member: &str) -> Result<Vec<MyWorkspace>>;
    /// Every membership of a workspace, ended ones too, in the order they joined.
    fn memberships(&self, workspace_id: &str) -> Result<Vec<Membership>>;

    fn projects(&self) -> Result<Vec<Project>>;
    fn project_by_id(&self, id: &str) -> Result<Option<Project>>;
    fn project_by_key(&self, workspace_id: &str, key: &str) -> Result<Option<Project>>;
    /// Epics of one project, or of all of them.
    fn epics(&self, project_id: Option<&str>) -> Result<Vec<Epic>>;
    fn epic(&self, id: &str) -> Result<Option<Epic>>;
    /// The views of a project, or of every one, each project's in its order.
    fn views(&self, project_id: Option<&str>) -> Result<Vec<View>>;
    fn view(&self, id: &str) -> Result<Option<View>>;
    /// A recurrence that is not deleted, in a project that is not deleted.
    fn recurrence(&self, id: &str) -> Result<Option<Recurrence>>;
    /// The recurrences of one project, or of all, newest first; deleted ones
    /// and those of deleted projects are left out.
    fn recurrences(&self, project_id: Option<&str>) -> Result<Vec<Recurrence>>;
    fn labels(&self) -> Result<Vec<Label>>;

    fn issue(&self, id: &IssueId) -> Result<Option<Issue>>;
    /// The issue with this key in a workspace.
    fn issue_in(&self, workspace_id: &str, key: &str) -> Result<Option<Issue>>;
    /// The links an issue is in, either way round.
    fn issue_links(&self, id: &IssueId) -> Result<Vec<IssueLink>>;
    /// The places that name this issue, oldest first.
    fn issue_mentions(&self, id: &IssueId) -> Result<Vec<Mention>>;
    /// In board order: by project, then status, then rank.
    fn issues(&self, filter: &IssueFilter) -> Result<Vec<Issue>>;
    fn request(&self, id: &str) -> Result<Option<Request>>;
    /// In the order they were asked.
    fn requests(&self, filter: &RequestFilter) -> Result<Vec<Request>>;
    /// Requests of one issue, in the order they were asked.
    fn issue_requests(&self, id: &IssueId) -> Result<Vec<Request>>;
    /// A one-time code of this kind, found by the hash of its plaintext.
    fn code(&self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>>;
    /// Every code ever issued, oldest first, with its hash.
    fn codes(&self) -> Result<Vec<(String, Code)>>;
    /// Comments of an issue in the order they were written.
    fn comments(&self, id: &IssueId) -> Result<Vec<Comment>>;
    /// One attachment's metadata, if it is on a live issue.
    fn issue_file(&self, id: &str) -> Result<Option<IssueFile>>;
    /// Files of an issue in the order they were added.
    fn issue_files(&self, id: &IssueId) -> Result<Vec<IssueFile>>;
    /// A file uploaded before its issue exists, whoever uploaded it.
    fn pending_file(&self, id: &str) -> Result<Option<PendingFile>>;
    fn add_pending_file(&self, file: &PendingFile) -> Result<()>;
    /// Delete a pending file of `by`. Whether there was one.
    fn delete_pending_file(&self, id: &str, by: &str) -> Result<bool>;
    /// Delete the pending files uploaded before `before`. How many went.
    fn expire_pending_files(&self, before: i64) -> Result<usize>;
    /// Content hashes that must stay on disk: those of live attachments, of
    /// pending files, and of the ones a delete or a removal since `since`
    /// could still bring back.
    fn kept_hashes(&self, since: i64) -> Result<std::collections::HashSet<String>>;
    /// What happened to an issue, oldest first. Reordering is left out.
    fn issue_history(&self, id: &IssueId) -> Result<Vec<Event>>;

    /// The sequence number of the last event, 0 for an empty log.
    fn head_seq(&self) -> Result<i64>;
    /// A member's push settings, the defaults when they never changed them.
    fn notification_settings(&self, member_id: &str) -> Result<NotificationSettings>;
    /// What `member` has open on `issue` up to `through`, oldest first: the
    /// pending requests to them and their unread, unarchived Inbox
    /// notifications. Nothing when they cannot see the issue.
    fn open_items(&self, member: &str, issue: &IssueId, through: i64) -> Result<Vec<OpenItem>>;
    /// The last event the push notifier has read.
    fn push_cursor(&self) -> Result<i64>;
    fn push_issue(&self, member: &str, issue: &IssueId) -> Result<Option<PushIssue>>;
    /// Every row the push notifier keeps for a member.
    fn push_issues_of(&self, member: &str) -> Result<Vec<PushIssue>>;
    /// The push notifier's rows with something open.
    fn open_push_issues(&self) -> Result<Vec<PushIssue>>;
    /// How far the notifier has looked at due times (ms).
    fn push_looked_at(&self) -> Result<i64>;
    /// Who each issue due after `after` and no later than `through` is
    /// assigned to.
    fn due_between(&self, after: i64, through: i64) -> Result<Vec<(MemberId, IssueId)>>;
    /// When `issue` is due, if it can remind `member` of it: it is open,
    /// assigned to them, due at a time and they can see it.
    fn reminder_due(&self, member: &str, issue: &IssueId) -> Result<Option<i64>>;
    /// Keeps the rows, moves the cursor to `cursor` and records how far due
    /// times have been looked at, together.
    fn save_push(&self, rows: &[PushIssue], cursor: i64, looked_at: i64) -> Result<()>;
    /// Events that matter to `viewer`, with the cursor for the next page.
    fn feed_in(&self, viewer: Viewer, after: i64, limit: usize) -> Result<Feed>;
    /// Every event of one project that `viewer` may see, their own included,
    /// with the cursor for the next page.
    fn project_feed_in(
        &self,
        viewer: Viewer,
        project_id: &str,
        after: i64,
        limit: usize,
    ) -> Result<Feed>;
    /// What the Pulse of `viewer`'s workspace over `since` is written from:
    /// only what they may see there.
    fn pulse_in(&self, viewer: Viewer, since: Since, now: i64) -> Result<Board>;
    /// `viewer`'s Inbox: one row per issue they can see with a notification
    /// newer than its archive mark, newest first.
    fn inbox_in(&self, viewer: Viewer) -> Result<Vec<InboxRow>>;
    /// The whole read model at one point of the log.
    fn snapshot(&self) -> Result<Snapshot>;
    /// The read model as `viewer` may see it: their workspaces, without the
    /// projects they cannot see and everything in them.
    fn snapshot_in(&self, viewer: Viewer) -> Result<Snapshot>;
    /// The members `viewer` knows of. Whoever left every workspace the two
    /// shared has `revoked_at`, the day they left.
    fn members_in(&self, viewer: Viewer) -> Result<Vec<Member>>;
    /// What `viewer` may not see (nothing for the system actor).
    fn hidden_in(&self, viewer: Viewer) -> Result<Hidden>;
    /// The workspace of a project, a deleted one included.
    fn workspace_of_project(&self, id: &str) -> Result<Option<WorkspaceId>>;
    fn places(&self) -> Result<Places>;
    /// The same events with their workspace said wherever they have one, as
    /// every reader query gives them.
    fn events_as_read(&self, events: Vec<Event>) -> Result<Vec<Event>>;
    /// Events with `seq > after` that `viewer` may see, and the cursor to read
    /// on from, which also passes the ones they may not.
    fn events_after_in(
        &self,
        viewer: Viewer,
        after: i64,
        limit: usize,
    ) -> Result<(Vec<Event>, i64)>;

    // The same reads over every workspace of a member.
    fn feed(&self, member: &str, after: i64, limit: usize) -> Result<Feed> {
        self.feed_in(Viewer::everywhere(member), after, limit)
    }
    fn inbox(&self, member: &str) -> Result<Vec<InboxRow>> {
        self.inbox_in(Viewer::everywhere(member))
    }
    fn snapshot_for(&self, member: &str) -> Result<Snapshot> {
        self.snapshot_in(Viewer::everywhere(member))
    }
    fn hidden_from(&self, member: &str) -> Result<Hidden> {
        self.hidden_in(Viewer::everywhere(member))
    }
    fn events_after_for(
        &self,
        member: &str,
        after: i64,
        limit: usize,
    ) -> Result<(Vec<Event>, i64)> {
        self.events_after_in(Viewer::everywhere(member), after, limit)
    }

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
    /// Whether the member still has a session, a token or a live device.
    fn has_access(&self, member_id: &str) -> Result<bool>;
    fn token_member(&self, secret_hash: &str) -> Result<Option<Member>>;
    /// The live device with this token hash, and its human.
    fn device_for_token(&self, secret_hash: &str) -> Result<Option<(Member, Device)>>;
    /// Note that a device was used at `at`.
    fn touch_device(&self, id: &str, at: i64) -> Result<()>;
    /// A member's live devices, the most recently used first.
    fn devices(&self, member_id: &str) -> Result<Vec<Device>>;
    /// End one of the member's live devices. False when there is none by that id.
    fn revoke_device(&self, member_id: &str, id: &str, at: i64) -> Result<bool>;

    /// Point a device's pushes at `sub`, in place of what it had. Any other
    /// subscription with that endpoint goes: an endpoint is one receiver.
    fn put_device_push(
        &self,
        member_id: &str,
        device_id: &str,
        sub: &NewPushSubscription,
        now: i64,
    ) -> Result<PushSubscription>;
    fn delete_device_push(&self, device_id: &str) -> Result<()>;
    /// Register a browser's subscription on its session. The same endpoint
    /// keeps its row and id; `id` names a new one.
    fn put_browser_push(
        &self,
        id: &str,
        member_id: &str,
        session_hash: &str,
        sub: &NewPushSubscription,
        name: &str,
        now: i64,
    ) -> Result<PushSubscription>;
    /// Drop the member's browser subscription with this endpoint, if any.
    fn delete_browser_push(&self, member_id: &str, endpoint: &str) -> Result<()>;
    /// The member's subscriptions still in use at `now`: on a live device or an
    /// unexpired session.
    fn push_subscriptions(&self, member_id: &str, now: i64) -> Result<Vec<PushSubscription>>;
    /// Drop a subscription its push service no longer knows.
    fn delete_push_subscription(&self, id: &str) -> Result<()>;

    /// Schema version, integrity check result and counts, for `doctor`.
    fn health(&self) -> Result<Health>;

    /// The actions the server is still holding, in the order they will apply.
    fn queued_actions(&self) -> Result<Vec<PendingAction>>;

    /// Attachments are kept beside the log, never in it: requests name them.
    fn add_attachment(&self, attachment: &Attachment) -> Result<()>;
    fn attachment(&self, id: &str) -> Result<Option<Attachment>>;
    /// Whether the viewer may see the attachment: a request on an issue they
    /// can see shows it, or no request does and they uploaded it.
    fn attachment_visible_to(&self, id: &str, viewer: Viewer) -> Result<bool>;
    /// Where attachment and icon bytes are kept.
    fn files(&self) -> &Files;

    /// A key to view one demo until `expires_at`, kept by its hash.
    fn add_demo_ticket(
        &self,
        hash: &str,
        attachment_id: &str,
        member_id: &str,
        expires_at: i64,
    ) -> Result<()>;
    /// The attachment and member of a ticket that has not expired at `now`.
    fn demo_ticket(&self, hash: &str, now: i64) -> Result<Option<(String, String)>>;

    /// Whether a request on an issue the viewer can see names this app domain.
    fn app_visible_to(&self, domain: &str, viewer: &str) -> Result<bool>;
    /// The cached icon of an app domain, once fetched.
    fn app_icon(&self, domain: &str) -> Result<Option<AppIcon>>;
    fn put_app_icon(&self, icon: &AppIcon) -> Result<()>;
}

/// Who reads: a member, in every workspace they are in or, when `workspace`
/// has an id, in that one alone.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Viewer<'a> {
    pub member: &'a str,
    pub workspace: Option<&'a str>,
}

impl<'a> Viewer<'a> {
    /// The member, in every workspace they are in.
    pub fn everywhere(member: &'a str) -> Viewer<'a> {
        Viewer {
            member,
            workspace: None,
        }
    }
}

/// What a reader may not see: projects, deleted ones included, and the
/// people they share no workspace with.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Hidden {
    pub project_ids: std::collections::HashSet<ProjectId>,
    pub member_ids: std::collections::HashSet<MemberId>,
}

impl Hidden {
    pub fn project(&self, id: &str) -> bool {
        self.project_ids.contains(id)
    }

    pub fn member(&self, id: &str) -> bool {
        self.member_ids.contains(id)
    }

    /// Whether an issue is in a hidden project. An id nobody filled in is
    /// hidden too.
    pub fn issue(&self, id: &IssueId) -> bool {
        id.project().is_empty() || self.project(id.project())
    }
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
    /// The reader's own. Empty when nobody reads: the whole read model.
    pub workspaces: Vec<MyWorkspace>,
    pub members: Vec<Member>,
    pub projects: Vec<Project>,
    pub epics: Vec<Epic>,
    pub views: Vec<View>,
    /// The names alone, for clients from before workspaces.
    pub labels: Vec<String>,
    pub workspace_labels: Vec<Label>,
    pub issues: Vec<Issue>,
    pub comments: Vec<Comment>,
    pub requests: Vec<Request>,
    pub links: Vec<IssueLink>,
    pub mentions: Vec<Mention>,
    pub files: Vec<IssueFile>,
    /// Definitions only: what is derived from them is read through REST.
    pub recurrences: Vec<Recurrence>,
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
    /// `Some(true)`: some blocker is still open. `Some(false)`: none is.
    pub blocked: Option<bool>,
    pub parent: Option<ParentFilter>,
    /// Inclusive `YYYY-MM-DD` bounds on the stored `due_date` (with a time, the day
    /// in `due_tz`); an issue with none never matches.
    pub due_from: Option<String>,
    pub due_to: Option<String>,
    /// Only the copies of this recurrence (and the issue it was made from).
    pub recurrence: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ParentFilter {
    /// The sub-issues of this issue.
    Of(IssueId),
    /// Only issues that are no one's sub-issue.
    TopLevel,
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
