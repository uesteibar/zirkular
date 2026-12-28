//! Domain types shared by every layer: members, actors, commands and events.

use serde::{Deserialize, Serialize};
use serde_json::Value;

pub use crate::decision::{AnswerDraft, App, Block, BlockValue};
use crate::views::{DisplayPatch, Filter, ViewId};

pub type MemberId = String;
pub type ProjectId = String;
pub type EpicId = String;
/// `ZIR-12`: the project key and the issue number.
pub type IssueKey = String;
/// `rec_3f9a1c2b7d4e`.
pub type RecurrenceId = String;

/// Event `actor` value for writes that no member made (the operator CLI).
pub const SYSTEM_ACTOR: &str = "system";

/// The avatar glyphs an agent can pick: the keys of the prototype's `GLYPHS`.
pub const GLYPHS: [&str; 4] = ["orbit", "stack", "grid", "star"];

/// The icons a shared project can wear, Lucide names. Mirrored in
/// `web/src/ui/projectIcons.ts`; a web test fails when the two differ.
/// A project with none shows the box, which is also the first of them.
pub const PROJECT_ICONS: [&str; 56] = [
    "box",
    "rocket",
    "house",
    "wrench",
    "sparkles",
    "flask-conical",
    "book-open",
    "briefcase",
    "building-2",
    "calendar",
    "camera",
    "car",
    "cloud",
    "code",
    "cpu",
    "database",
    "dumbbell",
    "flag",
    "folder",
    "gamepad-2",
    "globe",
    "graduation-cap",
    "heart",
    "image",
    "key",
    "lamp",
    "landmark",
    "leaf",
    "lightbulb",
    "map",
    "megaphone",
    "music",
    "package",
    "palette",
    "pen-tool",
    "plane",
    "puzzle",
    "shield",
    "shopping-cart",
    "smartphone",
    "star",
    "sun",
    "target",
    "terminal",
    "trophy",
    "truck",
    "utensils",
    "wallet",
    "zap",
    "bike",
    "coffee",
    "paw-print",
    "shirt",
    "sofa",
    "tree-pine",
    "wifi",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Human,
    Agent,
}

impl Kind {
    pub fn as_str(self) -> &'static str {
        match self {
            Kind::Human => "human",
            Kind::Agent => "agent",
        }
    }

    pub fn parse(s: &str) -> Option<Kind> {
        match s {
            "human" => Some(Kind::Human),
            "agent" => Some(Kind::Agent),
            _ => None,
        }
    }
}

/// The member read model. Never carries credentials.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Member {
    pub id: MemberId,
    pub kind: Kind,
    pub name: String,
    pub short: String,
    /// Humans: initials. Agents: a glyph name, which is also what shows when
    /// there is no image or it does not load.
    pub avatar: String,
    /// An agent's own picture, as a `data:` URI. See `avatar_image`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub avatar_image: Option<String>,
    pub email: Option<String>,
    pub role: Option<String>,
    pub created_at: i64,
    pub revoked_at: Option<i64>,
    /// An agent's human: who made the connect code it first came in with.
    /// Absent for a human, and when nobody knows.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub connected_by: Option<MemberId>,
}

/// A project. Its `key` prefixes the keys of its issues and never changes.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Project {
    pub id: ProjectId,
    pub key: String,
    pub name: String,
    /// The number the next issue gets. Only grows, so keys are never reused.
    pub next_number: i64,
    pub created_at: i64,
    /// Set on a personal project: its owner, a human, who alone of the humans
    /// can see the project and everything in it. Agents are given none.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub owner_id: Option<MemberId>,
    /// Which agents can see the project and everything in it.
    #[serde(default)]
    pub agent_access: AgentAccess,
    /// The agents allowed in when `agent_access` is `selected`, in the order
    /// they came. Empty when it is `all`.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub agents: Vec<MemberId>,
    /// One of `PROJECT_ICONS`. Absent: the box. A personal project has none,
    /// it always shows the lock.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    /// The workspace it belongs to. Not part of its JSON: an event says it in
    /// `Event::workspace_id`, and the REST edge names it by slug.
    #[serde(skip)]
    pub workspace_id: WorkspaceId,
}

pub type WorkspaceId = String;

/// Which issue, on the whole instance: `<project_id>/<key>`. A key alone names
/// one only inside a workspace (law 11). Both parts never change, so an id
/// still says the project and the key of an issue that is gone.
#[derive(Debug, Clone, Default, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct IssueId(String);

impl IssueId {
    pub fn new(project_id: &str, key: &str) -> IssueId {
        IssueId(format!("{project_id}/{key}"))
    }

    /// An id read back from the database.
    pub(crate) fn stored(id: String) -> IssueId {
        IssueId(id)
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }

    pub fn project(&self) -> &str {
        self.parts().0
    }

    pub fn key(&self) -> &str {
        self.parts().1
    }

    /// The issue with another key of the same project.
    pub fn beside(&self, key: &str) -> IssueId {
        IssueId::new(self.project(), key)
    }

    fn parts(&self) -> (&str, &str) {
        self.0.split_once('/').unwrap_or_default()
    }
}

/// A workspace: it owns projects, labels, memberships and invite and connect codes.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Workspace {
    pub id: WorkspaceId,
    pub name: String,
    /// Names the workspace in a URL and in `workspace` fields. Unique on the
    /// instance among the live ones.
    pub slug: String,
    pub created_at: i64,
    pub deleted_at: Option<i64>,
}

/// What a member may do in a workspace.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum WorkspaceRole {
    Owner,
    Member,
}

impl WorkspaceRole {
    pub fn as_str(self) -> &'static str {
        match self {
            WorkspaceRole::Owner => "owner",
            WorkspaceRole::Member => "member",
        }
    }

    pub fn parse(s: &str) -> Option<Self> {
        match s {
            "owner" => Some(WorkspaceRole::Owner),
            "member" => Some(WorkspaceRole::Member),
            _ => None,
        }
    }
}

/// A workspace as one of its members sees it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct MyWorkspace {
    pub id: WorkspaceId,
    pub slug: String,
    pub name: String,
    /// The reader's own role.
    pub role: WorkspaceRole,
    /// Everyone else in it is a plain member.
    pub owners: Vec<MemberId>,
    /// The workspace's picture, as a `data:` URI. Absent: it shows its letter.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub avatar_image: Option<String>,
}

/// An issue label. Its workspace is named by slug.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Label {
    pub name: String,
    pub workspace: String,
    #[serde(skip)]
    pub workspace_id: WorkspaceId,
}

/// An account in a workspace, now or before.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Membership {
    pub workspace_id: WorkspaceId,
    pub member_id: MemberId,
    pub role: WorkspaceRole,
    pub joined_at: i64,
    pub ended_at: Option<i64>,
}

/// Which agents can use a project. A shared project starts open to all of
/// them, a personal one to none; either can be changed.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AgentAccess {
    /// Every agent, also the ones that join later.
    #[default]
    All,
    /// Only the agents in the project's list.
    Selected,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Epic {
    pub id: EpicId,
    pub project_id: ProjectId,
    pub name: String,
    pub description: String,
    pub created_at: i64,
    /// Hidden from every list and picker; its issues stay in it. Absent in
    /// events written before epics could be archived.
    #[serde(default)]
    pub archived: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Backlog,
    Todo,
    InProgress,
    Waiting,
    InReview,
    Done,
    Canceled,
}

impl Status {
    pub const ALL: [Status; 7] = [
        Status::Backlog,
        Status::Todo,
        Status::InProgress,
        Status::Waiting,
        Status::InReview,
        Status::Done,
        Status::Canceled,
    ];

    pub fn as_str(self) -> &'static str {
        match self {
            Status::Backlog => "backlog",
            Status::Todo => "todo",
            Status::InProgress => "in_progress",
            Status::Waiting => "waiting",
            Status::InReview => "in_review",
            Status::Done => "done",
            Status::Canceled => "canceled",
        }
    }

    pub fn parse(s: &str) -> Option<Status> {
        Status::ALL.into_iter().find(|status| status.as_str() == s)
    }
}

/// How much thought an issue needs. People and agents set it; a router can pick
/// a model and effort from it. Nothing in the server depends on its value.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Complexity {
    Trivial,
    Mid,
    Deep,
}

impl Complexity {
    pub const ALL: [Complexity; 3] = [Complexity::Trivial, Complexity::Mid, Complexity::Deep];

    pub fn as_str(self) -> &'static str {
        match self {
            Complexity::Trivial => "trivial",
            Complexity::Mid => "mid",
            Complexity::Deep => "deep",
        }
    }

    /// The meaning in words that assume no code, as shown to people and agents.
    pub fn meaning(self) -> &'static str {
        match self {
            Complexity::Trivial => "clear, small, mechanical",
            Complexity::Mid => "normal work with some judgement",
            Complexity::Deep => "ambiguous, high stakes, or new structure or design",
        }
    }

    pub fn parse(s: &str) -> Option<Complexity> {
        Complexity::ALL.into_iter().find(|c| c.as_str() == s)
    }

    /// The one validation REST and MCP share: a value that is none of the three
    /// is refused with an error that says what each means.
    pub fn validate(s: &str) -> crate::error::Result<Complexity> {
        Complexity::parse(s).ok_or_else(|| {
            let values: Vec<String> = Complexity::ALL
                .iter()
                .map(|c| format!("{}: {}", c.as_str(), c.meaning()))
                .collect();
            crate::error::Error::Unprocessable(format!(
                "complexity must be one of trivial, mid or deep, not {s:?}. {}. Send null to remove it.",
                values.join("; ")
            ))
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Issue {
    pub key: IssueKey,
    pub project_id: ProjectId,
    pub number: i64,
    pub epic_id: Option<EpicId>,
    pub title: String,
    /// Markdown.
    pub description: String,
    pub status: Status,
    pub assignee_id: Option<MemberId>,
    /// A calendar date, `YYYY-MM-DD`. Absent in issues written before it existed.
    /// With a `due_time`, it is the day in `due_tz`.
    #[serde(default)]
    pub due_date: Option<String>,
    /// `HH:MM`, 24 hours: the clock time in `due_tz`.
    #[serde(default)]
    pub due_time: Option<String>,
    /// The IANA zone the time was set in. Set exactly when `due_time` is.
    #[serde(default)]
    pub due_tz: Option<String>,
    /// The moment the day, time and zone make (ms since the epoch), resolved
    /// when they were written. Set exactly when `due_time` is.
    #[serde(default)]
    pub due_at: Option<i64>,
    /// Absent in issues written before it existed, and until someone sets it.
    #[serde(default)]
    pub complexity: Option<Complexity>,
    /// Sorted by `sorted_labels`.
    pub labels: Vec<String>,
    /// Normalised links (`pull_request::normalize`), in the order they were added.
    pub pull_requests: Vec<String>,
    /// Fractional index string; orders issues within one status of a project.
    pub rank: String,
    pub creator_id: String,
    pub created_at: i64,
    /// Changed by edits and comments, not by reordering.
    pub updated_at: i64,
    pub paused_by: Option<MemberId>,
    pub paused_at: Option<i64>,
    /// The session that handles the issue now, if any. Possibly stale. Never
    /// read back from JSON: a restored issue comes back unclaimed.
    #[serde(skip_deserializing)]
    pub claim: Option<Claim>,
    /// The recurrence that made this issue, or the one it was turned into.
    /// Absent on every other issue.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recurrence_id: Option<RecurrenceId>,
    /// The period of the recurrence this copy stands for (ms). Absent on an
    /// issue the recurrence did not make.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub occurrence_at: Option<i64>,
}

impl Issue {
    pub fn id(&self) -> IssueId {
        IssueId::new(&self.project_id, &self.key)
    }
}

/// A claim lasts this long unless the claimer asks for another time.
pub const DEFAULT_CLAIM_TTL_SECS: i64 = 24 * 60 * 60;
pub const MIN_CLAIM_TTL_SECS: i64 = 60;
pub const MAX_CLAIM_TTL_SECS: i64 = 7 * 24 * 60 * 60;
pub const MAX_SESSION_CHARS: usize = 200;
pub const MAX_CLAIM_LABEL_CHARS: usize = 80;
pub const MAX_CLAIM_URL_CHARS: usize = 500;

/// Which session handles an issue. `session` is opaque: the client chooses it
/// and Zirkular never reads it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Claim {
    pub member: MemberId,
    pub session: String,
    /// What a human reads ("PM chat").
    pub label: Option<String>,
    /// Where a human opens the session. Set by the claimer; stored and shown, never built.
    pub url: Option<String>,
    pub expires_at: i64,
    /// When the claim was made or last renewed.
    pub renewed_at: i64,
}

impl Claim {
    /// A claim past its expiry counts as free. Computed when read, never logged.
    pub fn is_stale(&self, now: i64) -> bool {
        self.expires_at <= now
    }

    /// Whether `member` renewing with `session` is the same claim again.
    pub fn is_held_by(&self, member: &str, session: &str) -> bool {
        self.member == member && self.session == session
    }
}

impl Serialize for Claim {
    /// Adds `stale`, computed against the clock at the moment of reading.
    fn serialize<S: serde::Serializer>(
        &self,
        serializer: S,
    ) -> std::result::Result<S::Ok, S::Error> {
        use serde::ser::SerializeStruct;
        let mut claim = serializer.serialize_struct("Claim", 7)?;
        claim.serialize_field("member", &self.member)?;
        claim.serialize_field("session", &self.session)?;
        claim.serialize_field("label", &self.label)?;
        claim.serialize_field("url", &self.url)?;
        claim.serialize_field("expires_at", &self.expires_at)?;
        claim.serialize_field("renewed_at", &self.renewed_at)?;
        claim.serialize_field("stale", &self.is_stale(crate::now_ms()))?;
        claim.end()
    }
}

/// Why a claim ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReleaseReason {
    /// Someone let go of it.
    Released,
    /// The issue moved to Done.
    Done,
    /// The issue moved to Canceled.
    Canceled,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Comment {
    pub id: String,
    pub issue_key: IssueKey,
    #[serde(skip)]
    pub issue_id: IssueId,
    pub author_id: String,
    /// Markdown. Mentions are `@{member_id}` tokens.
    pub body: String,
    /// Members the body mentions, in order, once each.
    pub mentions: Vec<MemberId>,
    /// The earlier comment of the same issue this one answers.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_to: Option<String>,
    /// Who wrote that comment.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reply_to_author: Option<MemberId>,
    pub at: i64,
}

/// A file attached to an issue, and maybe to one of its comments. The bytes
/// live on disk under their `sha256` (see `attachments`); this is the metadata
/// the log and the read model hold.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct IssueFile {
    pub id: String,
    pub issue_key: IssueKey,
    #[serde(skip)]
    pub issue_id: IssueId,
    /// The comment it belongs to, if it is linked to one.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub comment_id: Option<String>,
    /// The file name as it was uploaded, never used as a path.
    pub name: String,
    pub size: i64,
    /// Decided by the server from the file's first bytes (`issue_files::detect_type`).
    #[serde(rename = "type")]
    pub content_type: String,
    pub sha256: String,
    /// Who attached it.
    pub by: MemberId,
    pub at: i64,
}

/// A file uploaded before the issue that will hold it exists (law 24). Only
/// its uploader sees it. It is not in the log: `create_issue` turns it into an
/// `IssueFile` under the same id, or it is deleted or swept.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingFile {
    pub id: String,
    pub name: String,
    pub size: i64,
    #[serde(rename = "type")]
    pub content_type: String,
    pub sha256: String,
    /// The uploader, who alone can read, delete and link it.
    pub by: MemberId,
    pub at: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RequestState {
    Pending,
    Answered,
    /// The asker closed it: no answer is needed any more.
    Withdrawn,
}

impl RequestState {
    pub fn as_str(self) -> &'static str {
        match self {
            RequestState::Pending => "pending",
            RequestState::Answered => "answered",
            RequestState::Withdrawn => "withdrawn",
        }
    }

    pub fn parse(s: &str) -> Option<RequestState> {
        [
            RequestState::Pending,
            RequestState::Answered,
            RequestState::Withdrawn,
        ]
        .into_iter()
        .find(|state| state.as_str() == s)
    }
}

/// An answer as recorded: the draft plus when and by whom.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Answer {
    #[serde(flatten)]
    pub draft: AnswerDraft,
    /// Set when the asker recorded an answer given outside Zirkular; then `by`
    /// is the asker, not the human, and `where` says where it was given.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub via: Option<AnswerVia>,
    #[serde(default, rename = "where", skip_serializing_if = "Option::is_none")]
    pub where_: Option<String>,
    pub at: i64,
    pub by: MemberId,
}

/// How an answer reached Zirkular, when it did not come from the inbox.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum AnswerVia {
    Elsewhere,
}

/// A request its asker closed without an answer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Withdrawal {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    pub at: i64,
    pub by: MemberId,
}

/// How the asker closes a pending request itself.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Resolution {
    /// The human answered somewhere else; `note` says where.
    AnsweredElsewhere {
        answer: AnswerDraft,
        note: String,
    },
    Withdrawn {
        reason: Option<String>,
    },
}

/// An agent (or a member) asks a human something on an issue.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Request {
    pub id: String,
    pub issue_key: IssueKey,
    #[serde(skip)]
    pub issue_id: IssueId,
    /// The member who asked.
    pub from: MemberId,
    /// The human who is asked.
    pub to: MemberId,
    pub title: String,
    /// The external app it is about, if any.
    #[serde(default)]
    pub app: Option<App>,
    /// What to read, then what to answer.
    pub blocks: Vec<Block>,
    pub state: RequestState,
    pub answer: Option<Answer>,
    pub withdrawal: Option<Withdrawal>,
    pub created_at: i64,
}

/// Which flow a one-time code belongs to.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum CodeKind {
    /// A human joins with it. Valid for seven days.
    Invite,
    /// An agent connects with it. Valid for ten minutes.
    Connect,
    /// A human's phone signs in with it. Valid for ten minutes.
    Pair,
}

impl CodeKind {
    pub fn as_str(self) -> &'static str {
        match self {
            CodeKind::Invite => "invite",
            CodeKind::Connect => "connect",
            CodeKind::Pair => "pair",
        }
    }

    pub fn parse(s: &str) -> Option<CodeKind> {
        [CodeKind::Invite, CodeKind::Connect, CodeKind::Pair]
            .into_iter()
            .find(|kind| kind.as_str() == s)
    }

    /// How long a new code of this kind lives, in milliseconds.
    pub fn ttl_ms(self) -> i64 {
        match self {
            CodeKind::Invite => 7 * 24 * 60 * 60 * 1000,
            CodeKind::Connect | CodeKind::Pair => 10 * 60 * 1000,
        }
    }
}

/// An invite, connect or pairing code as stored. The plaintext is never kept.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Code {
    pub kind: CodeKind,
    /// The workspace an invite or connect code lets in to. A pairing code has none.
    pub workspace_id: Option<WorkspaceId>,
    /// A member id, or `system` for the operator CLI.
    pub created_by: String,
    pub created_at: i64,
    pub expires_at: i64,
    pub used_at: Option<i64>,
}

/// Why a code cannot be used.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum CodeProblem {
    Unknown,
    Used,
    Expired,
    /// Whoever made it left the workspace it lets in to, or it lets in to none.
    Revoked,
}

impl Code {
    pub fn problem(&self, now: i64) -> Option<CodeProblem> {
        if self.used_at.is_some() {
            Some(CodeProblem::Used)
        } else if self.expires_at <= now {
            Some(CodeProblem::Expired)
        } else {
            None
        }
    }

    /// `problem` for a code that lets in to a workspace, given `there`, the
    /// memberships of it, or `None` when the workspace is not there any more.
    pub fn entry_problem(&self, there: Option<&[Membership]>, now: i64) -> Option<CodeProblem> {
        let maker_stays = there.is_some_and(|there| {
            self.created_by == SYSTEM_ACTOR
                || (there.iter()).any(|m| m.member_id == self.created_by && m.ended_at.is_none())
        });
        self.problem(now)
            .or_else(|| (!maker_stays).then_some(CodeProblem::Revoked))
    }
}

/// What a device says it runs. Only Android for now.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Platform {
    Android,
}

impl Platform {
    pub const ALL: [Platform; 1] = [Platform::Android];

    pub fn as_str(self) -> &'static str {
        match self {
            Platform::Android => "android",
        }
    }

    pub fn parse(s: &str) -> Option<Platform> {
        Platform::ALL.into_iter().find(|p| p.as_str() == s)
    }
}

/// A human's signed-in device, such as a phone. Its bearer token is stored
/// only as a hash. Not in the log: credentials stay out of it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Device {
    pub id: String,
    pub member_id: MemberId,
    pub name: String,
    pub platform: Platform,
    pub created_at: i64,
    /// Noted at most once per `auth::DEVICE_TOUCH_MS`.
    pub last_used_at: i64,
    pub revoked_at: Option<i64>,
    /// Whether the device has a push subscription.
    pub push: bool,
}

/// Where Web Push delivers a human's pushes (law 28): the endpoint and the keys
/// each payload is encrypted to. A phone's belongs to its device, a browser's
/// to the session that registered it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PushSubscription {
    pub id: String,
    pub member_id: MemberId,
    pub endpoint: String,
    /// The receiver's P-256 public key, uncompressed.
    pub p256dh: Vec<u8>,
    pub auth: Vec<u8>,
    pub device_id: Option<String>,
    /// A browser's name for itself. A phone goes by its device's.
    pub name: Option<String>,
    pub created_at: i64,
}

/// A subscription as a client sent it, checked: an `https:` endpoint and keys
/// that encrypt.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NewPushSubscription {
    pub endpoint: String,
    pub p256dh: Vec<u8>,
    pub auth: Vec<u8>,
}

/// A write that is stored next to the log, never in it. Applied in the same
/// transaction as the events, after them.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Effect {
    /// The password hash of a new human.
    Credential {
        member_id: MemberId,
        password_hash: String,
    },
    /// The bearer token hash of a new agent.
    Token {
        member_id: MemberId,
        secret_hash: String,
        at: i64,
    },
    IssueCode {
        code_hash: String,
        code: Code,
    },
    /// A code is good for one use.
    UseCode {
        code_hash: String,
        at: i64,
    },
    /// A human signed in on a device: the device and its token hash.
    AddDevice {
        device: Device,
        secret_hash: String,
    },
    /// Drop the member's sessions, tokens and devices.
    EndAccess {
        member_id: MemberId,
    },
    /// A pending file became a file of an issue: its row goes.
    LinkPendingFile {
        id: String,
    },
    /// An undoable action waits in the queue for its moment.
    HoldAction {
        action: PendingAction,
    },
    /// A held action leaves the queue: applied, or taken back.
    DropAction {
        id: String,
    },
}

/// An action the server holds for a moment before applying it: a queue, not a
/// log. It sits beside the log, the applier writes its event when `due_at`
/// comes, and the row goes whether it was applied or taken back. A queued row
/// that is taken back leaves no trace in the log at all.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingAction {
    pub id: String,
    /// What to do: `request.answered` today.
    pub kind: String,
    /// The member whose action it is: the actor of the event it writes.
    pub actor: MemberId,
    /// What it acts on: a request id today.
    pub target: String,
    /// What the applier of `kind` needs, as JSON.
    pub action: Value,
    pub queued_at: i64,
    /// When it applies, by the server clock.
    pub due_at: i64,
}

/// One issue in a status column, in rank order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LaneEntry {
    pub key: IssueKey,
    pub rank: String,
}

/// Labels in one stable order, so two sets compare by value.
pub fn sorted_labels(mut labels: Vec<String>) -> Vec<String> {
    labels.sort_by_key(|label| label.to_lowercase());
    labels.dedup_by_key(|label| label.to_lowercase());
    labels
}

/// A new issue. It goes first in its status.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct IssueDraft {
    pub project_id: ProjectId,
    pub title: String,
    pub description: Option<String>,
    /// Defaults to backlog.
    pub status: Option<Status>,
    /// What the issue waits for, and from whom: with `waiting` alone, and then needed (law 22).
    pub note: Option<String>,
    pub assignee_id: Option<MemberId>,
    pub epic_id: Option<EpicId>,
    /// `YYYY-MM-DD`.
    pub due_date: Option<String>,
    /// `HH:MM`, with `due_tz`.
    pub due_time: Option<String>,
    /// An IANA zone name.
    pub due_tz: Option<String>,
    /// `trivial`, `mid` or `deep`, as sent: checked when the command runs.
    pub complexity: Option<String>,
    pub labels: Vec<String>,
    /// The key of the issue this one is a sub-issue of, in the same project.
    pub parent: Option<String>,
    /// Ids of the creator's own pending files to link to the new issue.
    pub files: Vec<String>,
}

/// How two issues are linked. `from <kind> to`: `from` blocks `to`; `from` is a
/// sub-issue of `to` (`parent`); `from` is a duplicate of `to`; the two relate.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LinkKind {
    Blocks,
    Relates,
    DuplicateOf,
    Parent,
}

impl LinkKind {
    pub fn as_str(self) -> &'static str {
        match self {
            LinkKind::Blocks => "blocks",
            LinkKind::Relates => "relates",
            LinkKind::DuplicateOf => "duplicate_of",
            LinkKind::Parent => "parent",
        }
    }

    pub fn parse(s: &str) -> Option<LinkKind> {
        [
            LinkKind::Blocks,
            LinkKind::Relates,
            LinkKind::DuplicateOf,
            LinkKind::Parent,
        ]
        .into_iter()
        .find(|kind| kind.as_str() == s)
    }
}

/// One link between two issues of a project.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct IssueLink {
    pub kind: LinkKind,
    pub from: IssueKey,
    pub to: IssueKey,
    /// The project of both.
    #[serde(skip)]
    pub project_id: ProjectId,
}

/// A link as one issue names it: what the other issue is to this one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Relation {
    /// This issue blocks the other.
    Blocks,
    /// The other issue blocks this one.
    BlockedBy,
    Relates,
    /// This issue is a duplicate of the other.
    DuplicateOf,
    /// The other issue is this one's parent.
    Parent,
    /// The other issue is a sub-issue of this one.
    SubIssue,
}

/// A link to add or remove, named from the issue being updated.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkRef {
    pub relation: Relation,
    /// The other issue.
    pub key: IssueKey,
}

/// An issue key named in the text of another issue (its description) or in a
/// comment of it: the backlink the target shows as "mentioned in".
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Mention {
    /// The issue whose text names `to`.
    pub from: IssueKey,
    #[serde(skip)]
    pub from_id: IssueId,
    /// The issue with this key in the workspace of `from`.
    pub to: IssueKey,
    /// The comment that names it, or `None` for the description.
    pub comment_id: Option<String>,
    pub actor: MemberId,
    pub at: i64,
}

/// Where one member's Inbox stands on one issue: the `seq` of the newest
/// notification read and of the newest archived, 0 for none. A row shows while
/// a notification is newer than `archived_through`, and is unread while one is
/// newer than `read_through`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxMark {
    pub issue_key: IssueKey,
    #[serde(skip)]
    pub issue_id: IssueId,
    pub read_through: i64,
    pub archived_through: i64,
}

impl InboxMark {
    /// A mark as a caller writes it, before its key is looked up.
    pub fn asked(issue_key: &str, read_through: i64, archived_through: i64) -> InboxMark {
        InboxMark {
            issue_key: issue_key.into(),
            issue_id: IssueId::default(),
            read_through,
            archived_through,
        }
    }
}

/// What a human has open on an issue, for a push (law 28).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OpenItemKind {
    /// A pending request to them, by id.
    Request(String),
    /// An unread, unarchived Inbox notification.
    Notification(NotificationKind),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpenItem {
    pub seq: i64,
    pub kind: OpenItemKind,
    /// Who asked, mentioned or answered.
    pub actor: MemberId,
    /// The request's title, the comment, or the description.
    pub text: String,
}

/// What the push notifier last worked out for a human and an issue.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PushIssue {
    pub member_id: MemberId,
    pub issue_id: IssueId,
    /// Open items whose kind the human gets pushes for.
    pub count: u32,
    /// The seq of the newest of them, 0 when there is none.
    pub newest_seq: i64,
    /// Something new waits to be shown: quiet hours hold it.
    pub due: bool,
    /// Their devices show a notification for the issue now.
    pub showing: bool,
    /// When the last `show` went out.
    pub shown_at: Option<i64>,
    /// The seq of the newest item in the last `show`: anything newer is not
    /// on their devices yet.
    pub shown_seq: i64,
    /// How many items the last `show` counted.
    pub shown_count: u32,
    /// The slug of the workspace the last `show` named.
    pub shown_workspace: String,
    /// What is up no longer says what is open: quiet hours hold the update.
    pub stale: bool,
    /// The due moment of the reminder up for the issue. It counts as one item.
    pub reminder_at: Option<i64>,
}

impl PushIssue {
    pub fn empty(member_id: &str, issue_id: &IssueId) -> PushIssue {
        PushIssue {
            member_id: member_id.into(),
            issue_id: issue_id.clone(),
            count: 0,
            newest_seq: 0,
            due: false,
            showing: false,
            shown_at: None,
            shown_seq: 0,
            shown_count: 0,
            shown_workspace: String::new(),
            stale: false,
            reminder_at: None,
        }
    }
}

/// What brought an issue to a member's Inbox.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NotificationKind {
    /// A comment mentions the member.
    Mention,
    /// A comment answers one of theirs (whether it mentions them or not).
    Reply,
    /// The description now mentions them.
    Description,
}

/// One event that reached a member's Inbox: a comment that mentions or answers
/// them, or a description that newly mentions them.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Notification {
    pub seq: i64,
    pub at: i64,
    pub actor: MemberId,
    pub kind: NotificationKind,
    /// The comment, or `None` for the description.
    pub comment_id: Option<String>,
}

/// One issue in a member's Inbox.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct InboxRow {
    pub issue_key: IssueKey,
    #[serde(skip)]
    pub issue_id: IssueId,
    /// The newest notification.
    pub latest: Notification,
    /// The newest notification's comment body, or the issue's description: Markdown with `@{id}` tokens.
    pub text: String,
    /// The notifications since the archive mark, `notifications.len()`.
    pub count: usize,
    pub unread: bool,
    pub read_through: i64,
    pub archived_through: i64,
    /// The notifications since the archive mark, oldest first.
    pub notifications: Vec<Notification>,
}

/// Changes to an issue. `None` leaves a field alone; for the nullable
/// fields, `Some(None)` clears it.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct IssuePatch {
    pub title: Option<String>,
    pub description: Option<String>,
    pub status: Option<Status>,
    pub assignee_id: Option<Option<MemberId>>,
    pub epic_id: Option<Option<EpicId>>,
    /// `YYYY-MM-DD`.
    pub due_date: Option<Option<String>>,
    /// `HH:MM`; `Some(None)` leaves the day alone.
    pub due_time: Option<Option<String>>,
    /// An IANA zone name. `Some(None)` only says what removing the time does.
    pub due_tz: Option<Option<String>>,
    /// `trivial`, `mid` or `deep`, as sent; `Some(None)` removes it.
    pub complexity: Option<Option<String>>,
    /// Replaces the whole set.
    pub labels: Option<Vec<String>>,
    /// Labels to put on, then to take off, leaving the others as they are.
    /// Never together with `labels`.
    pub add_labels: Vec<String>,
    pub remove_labels: Vec<String>,
    /// Pull request links to add, then to remove, as given (not yet normalised).
    pub pull_requests_add: Vec<String>,
    pub pull_requests_remove: Vec<String>,
    pub add_links: Vec<LinkRef>,
    pub remove_links: Vec<LinkRef>,
    /// With a status of Done or Canceled: close the open sub-issues too, except
    /// those the actor may not move (an agent's).
    pub close_sub_issues: bool,
    /// What a move into Waiting waits for, and from whom. Posted as a comment.
    pub note: Option<String>,
}

/// The fields each copy of a recurrence gets.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Template {
    pub title: String,
    /// Markdown.
    pub description: String,
    /// Sorted by `sorted_labels`.
    pub labels: Vec<String>,
    pub assignee_id: Option<MemberId>,
    pub epic_id: Option<EpicId>,
    pub complexity: Option<Complexity>,
}

/// A recurrence: a rule in a zone and the issue each of its periods makes.
/// What events carry and the snapshot holds; the read shape adds what is
/// derived from it (`api::recurrences::View`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Recurrence {
    pub id: RecurrenceId,
    pub project_id: ProjectId,
    /// As the member wrote it, kept for editing.
    pub text: String,
    /// The canonical form the server evaluates.
    pub rule: String,
    pub rule_kind: crate::recur::RuleKind,
    /// The rule in plain English, for display.
    pub sentence: String,
    /// An IANA time zone name.
    pub tz: String,
    /// The anchor of intervals and the earliest possible period (ms).
    pub starts_at: i64,
    pub template: Template,
    pub paused: bool,
    /// Who made it, or the member who took it over: the actor of its copies.
    pub maker_id: MemberId,
    pub created_at: i64,
    pub updated_at: i64,
    /// No period before this moment is ever created: it moves on when the
    /// recurrence is resumed, restored or given another rule. Kept by the
    /// projection, never sent.
    #[serde(skip)]
    pub counts_from: i64,
    /// The latest period a copy was created for, even when the copy was
    /// deleted since. Kept by the projection, never sent.
    #[serde(skip)]
    pub last_at: Option<i64>,
}

/// A new recurrence as sent. Template fields are checked like a new issue's.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RecurrenceDraft {
    pub project_id: ProjectId,
    pub text: String,
    /// Absent: the maker's zone.
    pub tz: Option<String>,
    pub starts_at: Option<i64>,
    /// Absent only with `from_issue`, which then gives it.
    pub title: Option<String>,
    pub description: Option<String>,
    pub labels: Option<Vec<String>>,
    pub assignee_id: Option<MemberId>,
    pub epic_id: Option<EpicId>,
    /// `trivial`, `mid` or `deep`, as sent.
    pub complexity: Option<String>,
    /// An issue of the project that becomes the first copy.
    pub from_issue: Option<IssueKey>,
}

/// Changes to a recurrence. `None` leaves a field alone; for the nullable
/// fields, `Some(None)` clears it.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RecurrencePatch {
    pub text: Option<String>,
    pub tz: Option<String>,
    pub starts_at: Option<i64>,
    pub title: Option<String>,
    pub description: Option<String>,
    pub labels: Option<Vec<String>>,
    pub assignee_id: Option<Option<MemberId>>,
    pub epic_id: Option<Option<EpicId>>,
    pub complexity: Option<Option<String>>,
    pub paused: Option<bool>,
}

/// Who issues a command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Actor {
    /// The operator CLI and tests. Not a member.
    System,
    Member(MemberId),
}

impl Actor {
    pub fn id(&self) -> &str {
        match self {
            Actor::System => SYSTEM_ACTOR,
            Actor::Member(id) => id,
        }
    }
}

/// Every write to the system is a command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Command {
    /// A create of an issue, a recurring issue, an epic or a request, or an
    /// upload to an issue, under its writer's key for it (law 40).
    Keyed {
        key: String,
        command: Box<Command>,
    },
    /// Add a human. The password is hashed by the caller, so it never enters the log.
    JoinHuman {
        name: String,
        email: String,
        role: Option<String>,
        password_hash: String,
    },
    /// The server makes an account for a new human, with a workspace of their
    /// own and in no other. The caller has decided that they may have one.
    SignUp {
        name: String,
        email: String,
        role: Option<String>,
        password_hash: String,
    },
    /// Add an agent profile.
    JoinAgent {
        name: String,
        avatar: String,
        avatar_image: Option<String>,
    },
    /// A member edits its own profile. `avatar_image`: `None` leaves it, an
    /// empty string clears it.
    UpdateMember {
        id: MemberId,
        name: Option<String>,
        short: Option<String>,
        avatar: Option<String>,
        avatar_image: Option<String>,
    },
    /// A human makes a one-time invite for a new human. Only the hash of the
    /// code is stored; the caller keeps the plaintext.
    CreateInvite {
        code_hash: String,
    },
    /// A human makes a one-time code for a new agent.
    CreateConnectCode {
        code_hash: String,
    },
    /// Whoever holds the invite joins as a human. The code is the credential.
    AcceptInvite {
        code_hash: String,
        name: String,
        email: String,
        password_hash: String,
    },
    /// Whoever holds the connect code joins as an agent. The caller hashes the
    /// token it hands out.
    Connect {
        code_hash: String,
        name: String,
        avatar: String,
        avatar_image: Option<String>,
        token_hash: String,
    },
    /// A human asks for a code to pair a phone with.
    CreatePairingCode {
        code_hash: String,
    },
    /// Whoever holds the pairing code signs in a device as the human who made
    /// it. The caller hashes the device token.
    PairDevice {
        code_hash: String,
        name: String,
        platform: Platform,
        token_hash: String,
    },
    /// The system signs in a device as a human whose password it checked.
    LoginDevice {
        member_id: MemberId,
        name: String,
        platform: Platform,
        token_hash: String,
    },
    /// A human makes a workspace and is its first owner.
    CreateWorkspace {
        name: String,
        slug: String,
    },
    /// An owner renames the workspace the command runs in, or changes its
    /// picture. `avatar_image`: `None` leaves it, an empty string removes it.
    UpdateWorkspace {
        name: Option<String>,
        slug: Option<String>,
        avatar_image: Option<String>,
    },
    /// An owner says what a member may do in the workspace the command runs in.
    SetWorkspaceRole {
        member: MemberId,
        role: WorkspaceRole,
    },
    /// An owner takes a member out of the workspace the command runs in. The
    /// member keeps their account, and what they wrote keeps their name.
    RemoveMember {
        member: MemberId,
    },
    /// An owner deletes the workspace the command runs in, once it has no
    /// shared project.
    DeleteWorkspace,
    /// Whoever owned a workspace when it was deleted brings it back.
    RestoreWorkspace {
        slug: String,
    },
    /// Move a shared project to another workspace, as an owner of both.
    TransferProject {
        /// The project's id or key.
        project: String,
        /// The slug of the workspace it goes to.
        to: String,
    },
    /// Whoever is signed in comes in to the workspace of a code: a human with
    /// an invite, an agent with a connect code.
    JoinWorkspace {
        kind: CodeKind,
        code_hash: String,
    },
    /// The operator ends an account: it leaves every workspace and loses its
    /// sessions, tokens and devices. The member stays in history.
    EndAccount {
        id: MemberId,
    },
    /// Ask a human something on an issue.
    CreateRequest {
        issue_key: IssueKey,
        to: MemberId,
        title: String,
        app: Option<App>,
        blocks: Vec<Block>,
    },
    /// The human a request is addressed to answers it, once.
    AnswerRequest {
        id: String,
        answer: AnswerDraft,
    },
    /// The same answer, held in the queue for `apply::queue::HOLD_MS` before
    /// it is written, so a take-back (`ReopenRequest`) in that time leaves no
    /// trace in the log.
    HoldAnswer {
        id: String,
        answer: AnswerDraft,
    },
    /// Write the held actions whose time has come (`apply::queue`). Only the
    /// system gives it, at start and on a timer; giving it again writes nothing.
    ApplyDueActions,
    /// The human who answered takes the answer back, within the restore
    /// window: the request is pending again. An answer still held is only
    /// dropped from the queue.
    ReopenRequest {
        id: String,
    },
    /// The member who asked closes a pending request: the human answered
    /// elsewhere, or it is not needed any more.
    ResolveRequest {
        id: String,
        resolution: Resolution,
    },
    PauseIssue {
        key: IssueKey,
    },
    ResumeIssue {
        key: IssueKey,
    },
    /// Close the runs of title and description saves that have gone quiet
    /// (`apply::settle`). Only the system gives it, on a timer; it is safe to
    /// give at any time and as often as wanted.
    SettleText,
    /// Remove an issue from the read model. The log keeps everything; the key
    /// is never handed out again.
    DeleteIssue {
        key: IssueKey,
    },
    /// Bring back an issue deleted on its own, within the restore window.
    RestoreIssue {
        key: IssueKey,
    },
    CreateProject {
        key: String,
        name: String,
    },
    /// The key is not editable: issue keys already carry it.
    UpdateProject {
        id: ProjectId,
        name: Option<String>,
        /// One of `PROJECT_ICONS`; empty puts the default back.
        icon: Option<String>,
    },
    /// Let an agent into a project only selected agents can use: it sees the
    /// project and can be assigned its issues. In a project open to all
    /// agents it is in already. A shared project's agents are chosen by any
    /// human, a personal project's by its owner.
    InviteProjectAgent {
        project_id: ProjectId,
        member: MemberId,
    },
    /// Take an agent out. What it was assigned there is unassigned and its
    /// claims are released. In a project open to all agents, the project
    /// becomes one for every other agent.
    RemoveProjectAgent {
        project_id: ProjectId,
        member: MemberId,
    },
    /// Open a project to every agent, or close it to all but `agents` (each
    /// agent left out loses it as by `RemoveProjectAgent`).
    SetProjectAgentAccess {
        project_id: ProjectId,
        access: AgentAccess,
        agents: Vec<MemberId>,
    },
    /// Remove a project and everything under it from the read model. Human-only.
    /// The log keeps it; the key is never handed out again.
    DeleteProject {
        id: ProjectId,
    },
    /// Bring back a deleted project with everything in it. Human-only.
    RestoreProject {
        id: ProjectId,
    },
    CreateEpic {
        project_id: ProjectId,
        name: String,
        description: Option<String>,
    },
    UpdateEpic {
        id: EpicId,
        name: Option<String>,
        description: Option<String>,
        archived: Option<bool>,
    },
    /// Remove an epic. Human-only. Its issues stay in the project, without an epic.
    DeleteEpic {
        id: EpicId,
    },
    /// Bring back a deleted epic and the issues it left. Human-only.
    RestoreEpic {
        id: EpicId,
    },
    CreateView {
        project_id: ProjectId,
        name: String,
        filters: Vec<Filter>,
        display: DisplayPatch,
    },
    /// `filters` replaces the whole list; `display` changes the keys it has;
    /// `before` or `after`, the id of another view, moves it there.
    UpdateView {
        id: ViewId,
        name: Option<String>,
        filters: Option<Vec<Filter>>,
        display: Option<DisplayPatch>,
        before: Option<ViewId>,
        after: Option<ViewId>,
    },
    DeleteView {
        id: ViewId,
    },
    /// Bring back a deleted view.
    RestoreView {
        id: ViewId,
    },
    /// Labels are workspace-wide names.
    CreateLabel {
        name: String,
    },
    CreateIssue(IssueDraft),
    UpdateIssue {
        key: IssueKey,
        patch: IssuePatch,
    },
    /// Place an issue between its neighbors, and optionally change its status
    /// in the same command. A status change without neighbors goes first.
    MoveIssue {
        key: IssueKey,
        status: Option<Status>,
        /// The issue that ends up directly below.
        before: Option<IssueKey>,
        /// The issue that ends up directly above.
        after: Option<IssueKey>,
        /// What a move into Waiting waits for, and from whom. Posted as a comment.
        note: Option<String>,
    },
    /// Move an issue and its sub-issues to another project of the workspace.
    /// They are new issues there, with new keys (law 37).
    MoveToProject {
        key: IssueKey,
        /// The id or the key of the project.
        project: String,
    },
    CreateComment {
        issue_key: IssueKey,
        body: String,
        /// Ids of files already on the issue and not yet in a comment: they
        /// belong to the new comment from its event on.
        attachments: Vec<String>,
        /// Id of an earlier comment of the same issue that this one answers.
        reply_to: Option<String>,
        /// Made up by the writer for one comment: sent again on the same issue,
        /// it writes nothing (law 40). Blank means none.
        idempotency_key: Option<String>,
    },
    /// Attach a file whose bytes are already stored under `sha256`.
    AddAttachment {
        issue_key: IssueKey,
        /// A comment of the same issue to link the file to.
        comment_id: Option<String>,
        name: String,
        size: i64,
        content_type: String,
        sha256: String,
    },
    /// Detach a file. Its bytes stay until nothing can bring it back.
    RemoveAttachment {
        id: String,
    },
    /// Bring back an attachment removed in the last ten minutes.
    RestoreAttachment {
        id: String,
    },
    /// A session takes the issue, or renews its own claim.
    ClaimIssue {
        key: IssueKey,
        session: String,
        label: Option<String>,
        url: Option<String>,
        ttl_secs: Option<i64>,
    },
    ReleaseIssue {
        key: IssueKey,
    },
    CreateRecurrence(RecurrenceDraft),
    UpdateRecurrence {
        id: RecurrenceId,
        patch: RecurrencePatch,
    },
    /// The copies stay; no period is created while it is deleted.
    DeleteRecurrence {
        id: RecurrenceId,
    },
    /// Bring a deleted recurrence back within the restore window. It counts
    /// periods from the restore.
    RestoreRecurrence {
        id: RecurrenceId,
    },
    /// Create the copy of the recurrence's earliest period not created yet,
    /// when its time has come and no copy is open (`apply::recurrences`).
    /// Only the system gives it, on a timer; giving it again writes nothing.
    CreateCopy {
        recurrence_id: RecurrenceId,
    },
    /// Set the actor's read and archive marks on some issues of their Inbox,
    /// in one event. Only a human has an Inbox.
    MarkInbox {
        marks: Vec<InboxMark>,
    },
    /// Change some of the actor's push settings; the rest stay. Only a human
    /// gets pushes.
    UpdateNotifications {
        patch: NotificationsPatch,
    },
}

/// The time zone quiet hours are in until a human picks theirs.
pub const DEFAULT_TZ: &str = "Europe/Madrid";

/// A human's push settings (law 28): which kinds of item push, and the quiet
/// hours that hold pushes back. Folded from their own private
/// `notifications.updated` events.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NotificationSettings {
    /// Requests addressed to them.
    pub requests: bool,
    /// Comments and descriptions that mention them.
    pub mentions: bool,
    /// Comments that answer one of theirs.
    pub replies: bool,
    /// The due time of an open issue assigned to them. Settings kept from
    /// before it read as on.
    #[serde(default = "due_by_default")]
    pub due: bool,
    pub quiet: QuietHours,
}

/// A daily window, `from` to `to` in `tz`, and optionally the weekend, during
/// which pushes wait.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QuietHours {
    pub enabled: bool,
    /// `HH:MM`, 24-hour clock. `from` after `to` crosses midnight.
    pub from: String,
    pub to: String,
    pub weekend: bool,
    /// An IANA time zone name.
    pub tz: String,
}

fn due_by_default() -> bool {
    true
}

impl Default for NotificationSettings {
    fn default() -> NotificationSettings {
        NotificationSettings {
            requests: true,
            mentions: true,
            replies: true,
            due: due_by_default(),
            quiet: QuietHours {
                enabled: false,
                from: "22:00".into(),
                to: "08:00".into(),
                weekend: false,
                tz: DEFAULT_TZ.into(),
            },
        }
    }
}

/// Some of the settings; what is left out stays.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NotificationsPatch {
    pub requests: Option<bool>,
    pub mentions: Option<bool>,
    pub replies: Option<bool>,
    pub due: Option<bool>,
    pub quiet: Option<QuietPatch>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct QuietPatch {
    pub enabled: Option<bool>,
    pub from: Option<String>,
    pub to: Option<String>,
    pub weekend: Option<bool>,
    pub tz: Option<String>,
}

impl NotificationSettings {
    /// These settings with the patch laid over them, unchecked.
    pub fn patched(&self, patch: &NotificationsPatch) -> NotificationSettings {
        let quiet = patch.quiet.clone().unwrap_or_default();
        let q = &self.quiet;
        NotificationSettings {
            requests: patch.requests.unwrap_or(self.requests),
            mentions: patch.mentions.unwrap_or(self.mentions),
            replies: patch.replies.unwrap_or(self.replies),
            due: patch.due.unwrap_or(self.due),
            quiet: QuietHours {
                enabled: quiet.enabled.unwrap_or(q.enabled),
                from: quiet
                    .from
                    .map_or_else(|| q.from.clone(), |t| t.trim().to_string()),
                to: quiet
                    .to
                    .map_or_else(|| q.to.clone(), |t| t.trim().to_string()),
                weekend: quiet.weekend.unwrap_or(q.weekend),
                tz: quiet
                    .tz
                    .map_or_else(|| q.tz.clone(), |t| t.trim().to_string()),
            },
        }
    }
}

/// An event as stored: the unit of the append-only log.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Event {
    pub seq: i64,
    /// Unix milliseconds.
    pub at: i64,
    pub actor: String,
    pub kind: String,
    pub issue_key: Option<String>,
    /// The issue `issue_key` means.
    #[serde(skip)]
    pub issue: Option<IssueId>,
    pub payload: Value,
    /// The workspace, only where no project says it (`workspace.*`,
    /// `label.created`, `inbox.marked`, `project.created`).
    #[serde(skip)]
    pub workspace_id: Option<WorkspaceId>,
}

/// An event before the log assigns its `seq`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NewEvent {
    pub at: i64,
    pub actor: String,
    pub kind: String,
    pub issue: Option<IssueId>,
    pub payload: Value,
    /// See `Event::workspace_id`.
    pub workspace_id: Option<WorkspaceId>,
}

impl NewEvent {
    pub fn in_workspace(mut self, id: &str) -> NewEvent {
        self.workspace_id = Some(id.to_string());
        self
    }
}
