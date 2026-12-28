//! Event kinds and their typed payloads. The log stores JSON; projections
//! decode it through these types.

use serde::{Deserialize, Serialize};

use crate::model::{
    AgentAccess, Comment, Complexity, Epic, EpicId, InboxMark, Issue, IssueFile, IssueKey,
    IssueLink, Kind, LinkKind, MemberId, Mention, Project, ProjectId, Recurrence, RecurrenceId,
    ReleaseReason, Request, Status, WorkspaceId, WorkspaceRole,
};
use crate::recur::RuleKind;
use crate::views::{Display, Filter, View, ViewId};

/// The prefix of the kinds of events about an account, whose payload `id` is
/// the member.
pub const MEMBER_KINDS: &str = "member.";
/// The prefix of the kinds of events about a whole project, whose payload `id`
/// is the project.
pub const PROJECT_KINDS: &str = "project.";

pub const MEMBER_JOINED: &str = "member.joined";
pub const MEMBER_UPDATED: &str = "member.updated";
pub const MEMBER_REVOKED: &str = "member.revoked";
pub const PROJECT_CREATED: &str = "project.created";
pub const PROJECT_UPDATED: &str = "project.updated";
pub const PROJECT_DELETED: &str = "project.deleted";
pub const PROJECT_RESTORED: &str = "project.restored";
pub const PROJECT_AGENT_INVITED: &str = "project.agent_invited";
pub const PROJECT_AGENT_REMOVED: &str = "project.agent_removed";
pub const PROJECT_AGENT_ACCESS: &str = "project.agent_access";
/// A project went to another workspace, with everything in it.
pub const PROJECT_TRANSFERRED: &str = "project.transferred";
pub const EPIC_CREATED: &str = "epic.created";
pub const EPIC_UPDATED: &str = "epic.updated";
pub const EPIC_DELETED: &str = "epic.deleted";
pub const EPIC_RESTORED: &str = "epic.restored";
/// The payload of `view.created`, `view.deleted` and `view.restored` is the view.
pub const VIEW_CREATED: &str = "view.created";
pub const VIEW_UPDATED: &str = "view.updated";
pub const VIEW_DELETED: &str = "view.deleted";
pub const VIEW_RESTORED: &str = "view.restored";
pub const LABEL_CREATED: &str = "label.created";
pub const ISSUE_CREATED: &str = "issue.created";
pub const ISSUE_UPDATED: &str = "issue.updated";
pub const ISSUE_RANKED: &str = "issue.ranked";
pub const ISSUE_PAUSED: &str = "issue.paused";
pub const ISSUE_RESUMED: &str = "issue.resumed";
pub const ISSUE_DELETED: &str = "issue.deleted";
pub const ISSUE_RESTORED: &str = "issue.restored";
/// An issue arrived from another project, under a new key (law 37).
pub const ISSUE_MOVED: &str = "issue.moved";
pub const ISSUE_CLAIMED: &str = "issue.claimed";
pub const ISSUE_RELEASED: &str = "issue.released";
pub const ISSUE_LINKED: &str = "issue.linked";
pub const ISSUE_UNLINKED: &str = "issue.unlinked";
pub const ISSUE_TEXT_SETTLED: &str = "issue.text_settled";
pub const COMMENT_CREATED: &str = "comment.created";
pub const FILE_ADDED: &str = "file.added";
pub const FILE_REMOVED: &str = "file.removed";
pub const FILE_RESTORED: &str = "file.restored";
pub const REQUEST_CREATED: &str = "request.created";
pub const REQUEST_ANSWERED: &str = "request.answered";
pub const REQUEST_RESOLVED: &str = "request.resolved";
pub const REQUEST_REOPENED: &str = "request.reopened";
pub const INBOX_MARKED: &str = "inbox.marked";
/// A recurrence was made. The payload is the `Recurrence`, plus `from_issue`
/// when an issue became its first copy.
pub const RECURRENCE_CREATED: &str = "recurrence.created";
pub const RECURRENCE_UPDATED: &str = "recurrence.updated";
/// The payload is the `Recurrence` as it was, so a restore can bring it back.
pub const RECURRENCE_DELETED: &str = "recurrence.deleted";
/// The payload is the `Recurrence` as it comes back.
pub const RECURRENCE_RESTORED: &str = "recurrence.restored";
/// A human changed their push settings. The payload is the whole
/// `NotificationSettings` after the change; only the actor ever sees it.
pub const NOTIFICATIONS_UPDATED: &str = "notifications.updated";
pub const WORKSPACE_CREATED: &str = "workspace.created";
pub const WORKSPACE_UPDATED: &str = "workspace.updated";
/// Someone joined a workspace, or came back to it.
pub const WORKSPACE_MEMBER_ADDED: &str = "workspace.member_added";
pub const WORKSPACE_ROLE_CHANGED: &str = "workspace.role_changed";
pub const WORKSPACE_MEMBER_REMOVED: &str = "workspace.member_removed";
/// The payload is the workspace and who was in it, so a restore can bring it back.
pub const WORKSPACE_DELETED: &str = "workspace.deleted";
/// The payload is the workspace and who is in it as it comes back.
pub const WORKSPACE_RESTORED: &str = "workspace.restored";

/// What a write sent with a key (law 40) adds to the event of what it made: the
/// key, and a hash of what was sent. A comment has its key as a field and is
/// compared as it is.
pub const IDEMPOTENCY_KEY_FIELD: &str = "idempotency_key";
pub const SENT_SHA256_FIELD: &str = "sent_sha256";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceCreated {
    pub id: WorkspaceId,
    pub name: String,
    pub slug: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceUpdated {
    pub id: WorkspaceId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<Change>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub slug: Option<Change>,
    /// An empty `to` means the picture was removed. Absent in older events.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avatar_image: Option<ImageChange>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceMemberAdded {
    pub id: WorkspaceId,
    pub member: MemberId,
    pub role: WorkspaceRole,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceRoleChanged {
    pub id: WorkspaceId,
    pub member: MemberId,
    pub from: WorkspaceRole,
    pub to: WorkspaceRole,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceMemberRemoved {
    pub id: WorkspaceId,
    pub member: MemberId,
}

/// A workspace as its delete left it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceStanding {
    pub id: WorkspaceId,
    pub name: String,
    pub slug: String,
    /// Everyone who was in it.
    pub members: Vec<WorkspaceSeat>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WorkspaceSeat {
    pub member: MemberId,
    pub role: WorkspaceRole,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MemberJoined {
    pub id: MemberId,
    pub kind: Kind,
    pub name: String,
    pub short: String,
    pub avatar: String,
    /// Absent without an image, and in events from before images existed.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avatar_image: Option<String>,
    pub email: Option<String>,
    pub role: Option<String>,
    /// Who made the agent's connect code. Absent for a code of the operator's,
    /// and in events from before it was written down.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub connected_by: Option<MemberId>,
}

/// A changed field, as in the plan's `issue.updated`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Change {
    pub from: String,
    pub to: String,
}

/// A changed image: only the new one. Keeping the old as well would double an event of up to 44 KB.
/// Events written when it also had a `from` still read: the field is ignored.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ImageChange {
    pub to: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MemberUpdated {
    pub id: MemberId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<Change>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub short: Option<Change>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avatar: Option<Change>,
    /// An empty `to` means the image was cleared.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub avatar_image: Option<ImageChange>,
    /// Written once, by the system, for agents from before `member.joined` said
    /// it. No command changes it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub connected_by: Option<Change>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectCreated {
    pub id: ProjectId,
    pub key: String,
    pub name: String,
    /// Set on a personal project. Absent on a shared one, and in old events.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub owner_id: Option<MemberId>,
}

/// An agent let into, or taken out of, a project that only selected agents can use.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectAgent {
    pub id: ProjectId,
    /// The project's key, so an agent taken out knows which issues it lost.
    /// Missing on events written before it was added.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub key: Option<String>,
    pub member: MemberId,
}

/// The workspaces a project left and came to. What could not come along was
/// cleared by the events before this one in the same decision.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectTransferred {
    pub id: ProjectId,
    pub from: WorkspaceId,
    pub to: WorkspaceId,
}

/// A project opened to every agent, or closed to all but `agents`. Each agent
/// that loses the project by it gets its own `project.agent_removed` next.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectAgentAccess {
    pub id: ProjectId,
    pub key: String,
    pub access: AgentAccess,
    /// Empty when `access` is `all`.
    #[serde(default)]
    pub agents: Vec<MemberId>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectUpdated {
    pub id: ProjectId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<Change>,
    /// Empty strings stand for "none": the default box.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<Change>,
    /// Only an empty personal project changes its key, to make way for a
    /// project transferred in (law 11). No caller edits a key.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub key: Option<Change>,
}

/// What was deleted, so the event reads without the project, which is gone.
/// The key stays taken: no project ever gets it again.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectDeleted {
    pub id: ProjectId,
    pub key: String,
    pub name: String,
    pub issues: i64,
    /// What a restore puts back. Absent in events written before restores.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub contents: Option<Box<ProjectContents>>,
    /// Set when the server deleted an agent's personal project that never had
    /// an issue (law 15): its key keeps no project out of the workspace.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub never_used: bool,
}

/// A project as it stood, with everything in it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectContents {
    pub project: Project,
    pub epics: Vec<Epic>,
    /// Absent in events written before views existed.
    #[serde(default)]
    pub views: Vec<View>,
    pub issues: Vec<IssueSlice>,
}

/// `project.restored`: the project back as its delete left it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ProjectRestored {
    pub id: ProjectId,
    #[serde(flatten)]
    pub contents: ProjectContents,
}

/// A row as it stood, with the `seq` that orders it among the others.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Kept<T> {
    pub seq: i64,
    #[serde(flatten)]
    pub row: T,
}

/// An issue and everything that hangs off it, as a delete takes it and a
/// restore puts it back. It is also the payload of `issue.restored`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueSlice {
    pub issue: Issue,
    #[serde(default)]
    pub comments: Vec<Kept<Comment>>,
    #[serde(default)]
    pub requests: Vec<Kept<Request>>,
    #[serde(default)]
    pub links: Vec<Kept<IssueLink>>,
    #[serde(default)]
    pub mentions: Vec<Kept<Mention>>,
    /// Absent in events written before files existed.
    #[serde(default)]
    pub files: Vec<Kept<IssueFile>>,
}

/// What a change to a view changed, each with what it was.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ViewUpdated {
    pub id: ViewId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<Change>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub filters: Option<Delta<Vec<Filter>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub display: Option<Delta<Display>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rank: Option<Change>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EpicCreated {
    pub id: EpicId,
    pub project_id: ProjectId,
    pub name: String,
    /// Absent in events written before epics had one.
    #[serde(default)]
    pub description: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EpicUpdated {
    pub id: EpicId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<Change>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<Change>,
    /// The new state, written only when it changed.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub archived: Option<bool>,
}

/// What was deleted, so the event reads without the epic, which is gone. Its
/// issues stay: each one has its own `issue.updated` before this event.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct EpicDeleted {
    pub id: EpicId,
    pub project_id: ProjectId,
    pub name: String,
    pub issues: i64,
    /// The rest is what a restore puts back. Absent in events written before restores.
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub archived: bool,
    /// The issues that left the epic.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub keys: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LabelCreated {
    pub name: String,
}

/// The log row's `issue_key` holds the key, so the payload does not repeat it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueCreated {
    pub project_id: ProjectId,
    pub number: i64,
    pub epic_id: Option<EpicId>,
    pub title: String,
    pub description: String,
    pub status: Status,
    pub assignee_id: Option<MemberId>,
    /// Absent in events written before issues had a due date.
    #[serde(default)]
    pub due_date: Option<String>,
    /// The three of a due time are absent in events written before issues
    /// had one. `due_at` was resolved when the command ran, so replay never
    /// works it out again.
    #[serde(default)]
    pub due_time: Option<String>,
    #[serde(default)]
    pub due_tz: Option<String>,
    #[serde(default)]
    pub due_at: Option<i64>,
    /// Absent in events written before issues had a complexity.
    #[serde(default)]
    pub complexity: Option<Complexity>,
    pub labels: Vec<String>,
    pub rank: String,
    /// Set on a copy: the recurrence that made it. Absent on other issues.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recurrence_id: Option<RecurrenceId>,
    /// Set on a copy: the period it stands for (ms).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub occurrence_at: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecurrenceCreated {
    #[serde(flatten)]
    pub recurrence: Recurrence,
    /// The issue that became the first copy: it gets `recurrence_id`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub from_issue: Option<IssueKey>,
}

/// The fields an edit changed, each `{from, to}`. A field that stayed the
/// same is absent. Template fields sit at the top, by their own names.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecurrenceUpdated {
    pub id: RecurrenceId,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub text: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rule: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rule_kind: Option<Delta<RuleKind>>,
    /// Follows `rule`, so a replica need not read rules.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sentence: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tz: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub starts_at: Option<Delta<i64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub labels: Option<Delta<Vec<String>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub assignee_id: Option<Delta<Option<MemberId>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub epic_id: Option<Delta<Option<EpicId>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub complexity: Option<Delta<Option<Complexity>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub paused: Option<Delta<bool>>,
    /// The member who took over a recurrence whose maker left.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub maker_id: Option<Delta<MemberId>>,
}

impl RecurrenceUpdated {
    /// Whether periods count again from this edit: the rule or its zone or
    /// start changed, the recurrence was resumed, or a member took over from
    /// a maker who left.
    pub fn counts_again(&self) -> bool {
        self.rule.is_some()
            || self.rule_kind.is_some()
            || self.text.is_some()
            || self.tz.is_some()
            || self.starts_at.is_some()
            || self.maker_id.is_some()
            || self.paused.as_ref().is_some_and(|p| !p.to)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Delta<T> {
    pub from: T,
    pub to: T,
}

/// The fields an edit changed. A field that stayed the same is absent.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueUpdated {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub description: Option<Delta<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub status: Option<Delta<Status>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub assignee: Option<Delta<Option<MemberId>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub epic: Option<Delta<Option<EpicId>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub due_date: Option<Delta<Option<String>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub due_time: Option<Delta<Option<String>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub due_tz: Option<Delta<Option<String>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub due_at: Option<Delta<Option<i64>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub complexity: Option<Delta<Option<Complexity>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub labels: Option<Delta<Vec<String>>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pull_requests: Option<Delta<Vec<String>>>,
}

impl IssueUpdated {
    pub fn is_empty(&self) -> bool {
        *self == IssueUpdated::default()
    }
}

/// Reordering. It is not an edit: `updated_at` stays and history skips it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueRanked {
    pub rank: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CommentCreated {
    pub id: String,
    pub body: String,
    pub mentions: Vec<MemberId>,
    /// Files of the issue that the comment takes in, by id.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub attachments: Vec<String>,
    /// The earlier comment of the same issue this one answers.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_to: Option<String>,
    /// Who wrote that comment: a reply counts as a mention of them.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_to_author: Option<MemberId>,
    /// The writer's key for this comment: a send that repeats it is answered
    /// with this event again (law 40).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub idempotency_key: Option<String>,
}

/// A person stopped editing a title or a description. It closes one run of
/// saves (see `apply::settle`) and says who the run newly mentioned.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TextSettled {
    /// `title` or `description`.
    pub field: String,
    /// The `seq` of the last save of the run.
    pub through: i64,
    /// Members the run added to the text, once each. They are involved in the
    /// issue from here on, as with a comment that mentions them.
    pub mentions: Vec<MemberId>,
    /// Who has the issue when the run closes: its assignee and the member
    /// holding a live claim, once each. They hear about the run too, mentioned or not.
    pub owners: Vec<MemberId>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MemberRevoked {
    pub id: MemberId,
}

/// Pause and resume carry no fields: the event row has the issue, the actor
/// and the time.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssuePaused {}

/// A link added or removed. The event is on `from`'s issue.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueLinkChanged {
    pub kind: LinkKind,
    pub from: String,
    pub to: String,
}

/// What was deleted, so the event reads without the issue, which is gone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueDeleted {
    pub key: String,
    pub title: String,
    pub project_id: ProjectId,
    /// What a restore puts back. Absent in events written before restores.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub slice: Option<Box<IssueSlice>>,
    /// It moved to another project: a restore of it undoes the move.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub moved: bool,
    /// The copy a move made, gone with the Undo: nothing restores it.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub undone: bool,
}

/// The issue as it is in its new project, all it took with it, and the key it
/// had. The issue with that key is deleted just before, by the same command.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueMoved {
    pub from: String,
    /// The old key of the issue the move named: its sub-issues went with it,
    /// and an Undo brings all of them back.
    pub root: String,
    #[serde(flatten)]
    pub slice: IssueSlice,
}

/// An answer taken back: the request is pending again.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RequestReopened {
    pub id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RequestCreated {
    pub id: String,
    pub to: MemberId,
    pub title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub app: Option<crate::model::App>,
    pub blocks: Vec<crate::model::Block>,
}

/// The answer itself; who and when are the event's actor and time.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RequestAnswered {
    pub id: String,
    /// Values carry their option labels, so the answer reads without the request.
    #[serde(flatten)]
    pub answer: crate::model::AnswerDraft,
}

/// How the asker closed a request itself.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ResolveOutcome {
    AnsweredElsewhere,
    Withdrawn,
}

/// The asker (the event's actor) closes a pending request. Its own kind, not a
/// `request.answered`, because nobody was asked again and nobody has to wake:
/// the human sees it, the other agents do not.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RequestResolved {
    pub id: String,
    pub outcome: ResolveOutcome,
    /// `answered_elsewhere`: the answer, in the shape of a normal one.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub answer: Option<crate::model::AnswerDraft>,
    /// `answered_elsewhere`: where the human answered, in the asker's words.
    #[serde(default, rename = "where", skip_serializing_if = "Option::is_none")]
    pub where_: Option<String>,
    /// `withdrawn`: why it is not needed.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

/// A session claims an issue, or its holder renews the claim. The event's
/// actor is the claimer; `member` repeats it so the payload reads alone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueClaimed {
    pub member: MemberId,
    pub session: String,
    pub label: Option<String>,
    /// Absent in events logged before claims carried a link.
    #[serde(default)]
    pub url: Option<String>,
    pub expires_at: i64,
}

/// A claim ends. `member` is the holder, who may not be the event's actor.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueReleased {
    pub member: MemberId,
    pub reason: ReleaseReason,
}

/// A member set their read and archive marks on some issues of their Inbox.
/// The event's actor is that member; only they ever see it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxMarked {
    pub marks: Vec<InboxMark>,
}
