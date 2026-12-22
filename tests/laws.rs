//! Property tests for the laws in `LAWS.md`.
//!
//! Each case runs a random sequence of commands from random actors against a
//! fresh in-memory store, then checks the laws on the result.
//!
//! To cover a new command:
//!   1. add a variant to `CommandSpec`,
//!   2. add its strategy to `command_spec()`,
//!   3. add its `Command` to `CommandSpec::resolve()`.
//!
//! Specs name members, projects, epics, issues and labels by an index into what
//! exists at that moment (wrapping around), so they stay valid whatever ids get
//! generated and often hit real things. Time is a synthetic clock, one tick per
//! step, so `updated_at` can be checked against the log; a step that applies
//! held actions may first let the hold pass (`clock`).

use std::collections::{BTreeMap, BTreeSet};

use axum::http::{header, Request as HttpRequest, StatusCode};
use http_body_util::BodyExt;
use proptest::prelude::*;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply_to_in;
use zirkular::apply::queue::{ANSWERED as HELD_ANSWER, HOLD_MS};
use zirkular::apply::restore::RESTORE_WINDOW_MS;
use zirkular::attachments::{self, Attachment};
use zirkular::auth::hash_secret;
use zirkular::decision::{self, attachment_uses};
use zirkular::events;
use zirkular::model::{
    Actor, AgentAccess, AnswerDraft, Block, BlockValue, Code, CodeKind, Command, Event, InboxMark,
    InboxRow, Issue, IssueDraft, IssueId, IssuePatch, Kind, LinkKind, LinkRef, Member, Membership,
    NotificationSettings, NotificationsPatch, PendingAction, PendingFile, Platform, Project,
    QuietPatch, RecurrenceDraft, RecurrencePatch, Relation, Request, RequestState, Resolution,
    Status, Workspace, WorkspaceRole, DEFAULT_CLAIM_TTL_SECS, DEFAULT_TZ, GLYPHS,
    MAX_CLAIM_TTL_SECS, MAX_SESSION_CHARS, MIN_CLAIM_TTL_SECS, PROJECT_ICONS,
};
use zirkular::pulse::{compose, Ask, Board, Since};
use zirkular::push::payload::{Message, Open};
use zirkular::push::{notify, quiet};
use zirkular::store::{IssueFilter, Snapshot, SqliteStore, Store, Tx, Viewer};
use zirkular::workspace::FIRST_SLUG;
use zirkular::Error;

const CASES: u32 = 256;
const MAX_STEPS: usize = 40;
const ALL: usize = usize::MAX;
const CLOCK_START: i64 = 1_000;
const CLOCK_TICK: i64 = 10;
const NOBODY: &str = "ghost";
const NO_ISSUE: &str = "ZIR-0";
/// The keys and labels a town picks from: few, so that workspaces share them.
const TOWN_KEYS: [&str; 4] = ["ZIR", "OPS", "WEB", "APP"];
const TOWN_LABELS: [&str; 2] = ["bug", "chore"];
/// An issue no town ever makes.
const NO_TOWN_ISSUE: &str = "NONE-1";
/// The index that stands for something unknown, where one is meaningful.
const UNKNOWN: usize = 7;

/// For a law in one workspace, where a key is enough to name an issue.
trait ByKey {
    fn id_of(&self, key: &str) -> IssueId;
}

impl ByKey for SqliteStore {
    fn id_of(&self, key: &str) -> IssueId {
        let (project, _) = key.rsplit_once('-').unwrap();
        let workspace = &self.workspaces().unwrap()[0].id;
        let found = self.project_by_key(workspace, project).unwrap();
        found.map_or_else(IssueId::default, |p| IssueId::new(&p.id, key))
    }
}

#[derive(Debug, Clone)]
enum ActorSpec {
    System,
    /// The n-th member created so far, wrapping around. System when there is none.
    Member(usize),
    /// Not a member at all.
    Ghost,
    /// Whoever owns the n-th project, when it is a personal one: the owner is
    /// the only one who can invite agents, so runs need to reach that often.
    OwnerOf(usize),
}

/// What a request asks for, as answer blocks.
#[derive(Debug, Clone, Copy)]
enum Shape {
    Question,
    Approval,
    Choice,
    Multi,
    Number,
    Draft,
    /// A choice, a number and a free text, set together.
    Several,
    /// Something every request is refused for.
    Broken,
}

/// What a request shows, by whose upload.
#[derive(Debug, Clone, Copy)]
enum Picture {
    /// An image the asker uploaded.
    Own,
    /// A demo the asker uploaded.
    OwnDemo,
    /// The n-th member's image: refused unless the asker is that member.
    Theirs(usize),
    /// The asker's image, shown as a demo: refused.
    WrongType,
}

/// What a human sends to answer a request.
#[derive(Debug, Clone)]
struct AnswerSpec {
    /// Give a value that fits every answer block, rather than a guess.
    fits: bool,
    /// Answer in own words instead of the controls.
    words: bool,
    /// Leave out an optional free_text when the rest fits.
    omit_optional: bool,
    pick: usize,
    approved: bool,
    text: Option<String>,
    note: Option<String>,
}

#[derive(Debug, Clone)]
enum CommandSpec {
    JoinHuman {
        name: String,
        email: String,
        role: Option<String>,
    },
    JoinAgent {
        name: String,
        avatar: String,
        image: Option<String>,
    },
    UpdateMember {
        /// `None` is the acting member itself.
        target: Option<usize>,
        name: Option<String>,
        avatar: Option<String>,
        image: Option<String>,
    },
    CreateProject {
        key: String,
        name: String,
    },
    UpdateProject {
        project: usize,
        name: Option<String>,
        icon: Option<String>,
    },
    DeleteProject {
        project: usize,
    },
    InviteAgent {
        project: usize,
        member: usize,
    },
    RemoveAgent {
        project: usize,
        member: usize,
    },
    SetAgentAccess {
        project: usize,
        all: bool,
        agents: Vec<usize>,
    },
    CreateEpic {
        project: usize,
        name: String,
        description: Option<String>,
    },
    UpdateEpic {
        epic: usize,
        name: Option<String>,
        description: Option<String>,
        archived: Option<bool>,
    },
    DeleteEpic {
        epic: usize,
    },
    CreateLabel {
        name: String,
    },
    CreateIssue {
        project: usize,
        title: String,
        description: Option<String>,
        status: Option<Status>,
        assignee: Option<usize>,
        epic: Option<usize>,
        due_date: Option<usize>,
        due_time: Option<usize>,
        due_tz: Option<usize>,
        complexity: Option<usize>,
        labels: Vec<usize>,
    },
    UpdateIssue {
        issue: usize,
        title: Option<String>,
        description: Option<String>,
        status: Option<Status>,
        assignee: Option<Option<usize>>,
        epic: Option<Option<usize>>,
        due_date: Option<Option<usize>>,
        due_time: Option<Option<usize>>,
        due_tz: Option<Option<usize>>,
        complexity: Option<Option<usize>>,
        labels: Option<Vec<usize>>,
        pr_add: Vec<usize>,
        pr_remove: Vec<usize>,
        /// Links to add and remove, by relation and the index of the other issue.
        add_link: Option<(Relation, usize)>,
        remove_link: Option<(Relation, usize)>,
        close_sub_issues: bool,
        note: Option<String>,
    },
    MoveIssue {
        issue: usize,
        status: Option<Status>,
        before: Option<usize>,
        after: Option<usize>,
        note: Option<String>,
    },
    CreateComment {
        issue: usize,
        text: String,
        mentions: Vec<usize>,
        /// Files of `world.files` to put on the comment; `UNKNOWN` is one
        /// that does not exist.
        attachments: Vec<usize>,
        /// A comment of `world.comments`, of any issue, to answer;
        /// `UNKNOWN` is one that does not exist.
        reply: Option<usize>,
    },
    AddAttachment {
        issue: usize,
        /// A comment of that issue; `UNKNOWN`, one that does not exist.
        comment: Option<usize>,
        name: usize,
        content: usize,
    },
    RemoveAttachment {
        attachment: usize,
    },
    /// Undo a removal: the nth removed attachment, and now and then one that
    /// was never removed.
    RestoreAttachment {
        removed: usize,
    },
    CreateInvite,
    CreateConnectCode,
    AcceptInvite {
        code: usize,
        name: String,
        email: String,
    },
    Connect {
        code: usize,
        name: String,
        avatar: String,
        image: Option<String>,
    },
    /// Whoever acts comes in, back or not, with a code for their kind.
    JoinWorkspace {
        code: usize,
        invite: bool,
    },
    /// End a membership.
    RemoveMember {
        target: usize,
    },
    /// End an account, which only the system may.
    EndAccount {
        target: usize,
    },
    CreateRequest {
        issue: usize,
        to: usize,
        /// On an issue of a personal project the actor can see, to a human who
        /// can see it, so attachments land where not everyone may look.
        private: bool,
        shape: Shape,
        title: String,
        body: String,
        options: Vec<(String, bool)>,
        picture: Option<Picture>,
    },
    AnswerRequest {
        request: usize,
        /// Answer as the human the request is addressed to, when it exists.
        as_addressee: bool,
        answer: AnswerSpec,
    },
    /// The same answer, held in the queue before it is written: what the apps
    /// send with `?hold=1`.
    HoldAnswer {
        request: usize,
        /// Answer as the human the request is addressed to, when it exists.
        as_addressee: bool,
        answer: AnswerSpec,
    },
    /// The server writes the held answers whose time has come.
    ApplyDueActions {
        /// The hold passes first (`HOLD_MS`), so what is held comes due.
        later: bool,
        /// Given by the server itself; otherwise by whoever the step's actor is,
        /// who must be refused.
        as_system: bool,
    },
    ResolveRequest {
        request: usize,
        /// Act as the member who asked, when the request exists.
        as_asker: bool,
        withdraw: bool,
        answer: AnswerSpec,
        note: String,
    },
    PauseIssue {
        issue: usize,
    },
    ResumeIssue {
        issue: usize,
    },
    DeleteIssue {
        issue: usize,
    },
    MoveToProject {
        issue: usize,
        project: usize,
    },
    ClaimIssue {
        issue: usize,
        /// A session out of a few, so renewals and conflicts both happen.
        session: ClaimSession,
        label: Option<String>,
        /// A link, now and then one the validation refuses.
        url: Option<&'static str>,
        ttl_secs: Option<i64>,
    },
    ReleaseIssue {
        issue: usize,
    },
    /// The n-th issue deleted on its own, as the log has them.
    RestoreIssue {
        deleted: usize,
    },
    RestoreEpic {
        deleted: usize,
    },
    RestoreProject {
        deleted: usize,
    },
    ReopenRequest {
        request: usize,
        /// Act as the member who answered, when the request has an answer.
        as_answerer: bool,
    },
    /// Inbox marks on issues of `world.issues`: (issue, read through,
    /// archived through). None at all is refused.
    MarkInbox {
        marks: Vec<(usize, MarkSeq, MarkSeq)>,
        /// Act as a human, who has an Inbox, when there is one.
        as_human: bool,
    },
    /// Push settings: kinds turned on or off, quiet hours, or a time the
    /// rules refuse.
    UpdateNotifications {
        patch: NotificationsPatch,
        /// Act as a human, who gets pushes, when there is one.
        as_human: bool,
    },
}

/// The `seq` a mark names: none, an event counted back from the newest, the
/// newest, or one the rules refuse.
#[derive(Debug, Clone)]
enum MarkSeq {
    Zero,
    Back(usize),
    Head,
    Negative,
    PastHead,
}

impl MarkSeq {
    fn resolve(&self, log: &[Event]) -> i64 {
        let head = log.last().map_or(0, |e| e.seq);
        match self {
            MarkSeq::Zero => 0,
            MarkSeq::Back(n) => log.iter().rev().nth(*n).map_or(0, |e| e.seq),
            MarkSeq::Head => head,
            MarkSeq::Negative => -1,
            // Far enough ahead to cover notifications still to come.
            MarkSeq::PastHead => head + MAX_STEPS as i64,
        }
    }
}

fn mark_seq() -> impl Strategy<Value = MarkSeq> {
    prop_oneof![
        3 => Just(MarkSeq::Zero),
        4 => index().prop_map(MarkSeq::Back),
        8 => Just(MarkSeq::Head),
        1 => Just(MarkSeq::Negative),
        1 => Just(MarkSeq::PastHead),
    ]
}

/// The session a claim names: mostly one of three, now and then one the limits refuse.
#[derive(Debug, Clone)]
enum ClaimSession {
    Known(usize),
    Empty,
    TooLong,
}

impl ClaimSession {
    fn text(&self) -> String {
        match self {
            ClaimSession::Known(n) => format!("session-{n}"),
            ClaimSession::Empty => "  ".into(),
            ClaimSession::TooLong => "s".repeat(MAX_SESSION_CHARS + 1),
        }
    }
}

#[derive(Debug, Clone)]
struct Step {
    actor: ActorSpec,
    command: CommandSpec,
}

fn text() -> impl Strategy<Value = String> {
    // Includes blank values, which every command rejects.
    prop_oneof![
        1 => Just(String::new()),
        1 => Just("  ".into()),
        10 => "[A-Za-z]{1,8}( [A-Za-z]{1,8})?"
    ]
}

/// Mostly valid titles and bodies.
fn title() -> impl Strategy<Value = String> {
    prop_oneof![
        1 => Just(String::new()),
        15 => "[A-Za-z]{1,8}( [A-Za-z]{1,8})?"
    ]
}

/// Mostly a glyph the prototype knows; now and then anything.
fn avatar() -> impl Strategy<Value = String> {
    prop_oneof![
        6 => prop::sample::select(GLYPHS.to_vec()).prop_map(String::from),
        1 => text(),
    ]
}

/// Mostly no image; now and then a real one, or one the server must refuse.
fn image() -> impl Strategy<Value = Option<String>> {
    const PNG: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
    const WEBP: &str = "data:image/webp;base64,UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==";
    const SVG: &str = "data:image/svg+xml;base64,PHN2Zy8+";
    prop_oneof![
        6 => Just(None),
        2 => prop::sample::select(vec![PNG, WEBP]).prop_map(|uri| Some(uri.to_string())),
        1 => Just(Some(SVG.to_string())),
    ]
}

/// A request's shape, with options that mostly suit it, and now and then a picture.
fn request_shape() -> impl Strategy<Value = (Shape, Vec<(String, bool)>, Option<Picture>)> {
    use Shape::*;
    let shape = prop_oneof![
        3 => Just(Question),
        3 => Just(Approval),
        4 => Just(Choice),
        2 => Just(Multi),
        2 => Just(Number),
        2 => Just(Draft),
        2 => Just(Several),
        1 => Just(Broken),
    ];
    // Mostly two to three options, now and then one, which a choice refuses.
    let options = prop::collection::vec(
        (title(), prop_oneof![3 => Just(false), 1 => Just(true)]),
        1..4usize,
    );
    let picture = prop_oneof![
        6 => Just(None),
        2 => Just(Some(Picture::Own)),
        1 => Just(Some(Picture::OwnDemo)),
        1 => index().prop_map(|n| Some(Picture::Theirs(n))),
        1 => Just(Some(Picture::WrongType)),
    ];
    (shape, options, picture)
}

fn answer_spec() -> impl Strategy<Value = AnswerSpec> {
    (
        prop_oneof![4 => Just(true), 1 => Just(false)],
        prop_oneof![3 => Just(false), 1 => Just(true)],
        any::<bool>(),
        0..4usize,
        any::<bool>(),
        prop::option::of(text()),
        prop::option::of(text()),
    )
        .prop_map(
            |(fits, words, omit_optional, pick, approved, text, note)| AnswerSpec {
                fits,
                words,
                omit_optional,
                pick,
                approved,
                text,
                note,
            },
        )
}

fn email() -> impl Strategy<Value = String> {
    // A small pool, so duplicates are common, plus malformed values.
    prop_oneof![
        8 => prop::sample::select(vec!["a@x.io", "b@x.io", "C@x.io", "d@x.io", "e@x.io", "f@x.io"]).prop_map(String::from),
        1 => Just("not-an-email".to_string()),
    ]
}

fn status() -> impl Strategy<Value = Status> {
    // Few statuses, so lanes fill up and neighbors are common.
    prop::sample::select(vec![
        Status::Backlog,
        Status::Todo,
        Status::Todo,
        Status::InProgress,
        Status::Waiting,
        Status::Done,
    ])
}

/// The note of a move: usually none, often a reason, now and then blank.
fn note() -> impl Strategy<Value = Option<String>> {
    prop_oneof![
        6 => Just(None),
        4 => Just(Some("the deploy, from ops".to_string())),
        1 => Just(Some("  ".to_string())),
    ]
}

fn relation() -> impl Strategy<Value = Relation> {
    prop_oneof![
        Just(Relation::Blocks),
        Just(Relation::BlockedBy),
        Just(Relation::Relates),
        Just(Relation::DuplicateOf),
        Just(Relation::Parent),
        Just(Relation::SubIssue),
    ]
}

fn index() -> impl Strategy<Value = usize> {
    0..=UNKNOWN
}

fn project_key() -> impl Strategy<Value = String> {
    prop_oneof![
        8 => prop::sample::select(vec!["ZIR", "REF", "OPS", "zir", "ab"]).prop_map(String::from),
        1 => prop::sample::select(vec!["X", "TOOLONGKEY", "a b", ""]).prop_map(String::from),
    ]
}

/// A project icon: a real one, empty (the default), or one that does not exist.
fn project_icon() -> impl Strategy<Value = String> {
    prop_oneof![
        6 => prop::sample::select(PROJECT_ICONS.to_vec()).prop_map(String::from),
        1 => Just(String::new()),
        1 => Just("unicorn".to_string()),
    ]
}

fn label_name() -> impl Strategy<Value = String> {
    prop::sample::select(vec!["bug", "Bug", "feature", "docs", "Docs", "ux", "  "])
        .prop_map(String::from)
}

/// Which due date: real days, and some that are no date.
fn due_date_index() -> impl Strategy<Value = usize> {
    0..DUE_DATES.len()
}

/// Names a file may have, the last two not allowed.
const ATTACHMENT_NAMES: [&str; 6] = [
    "shot.png",
    "report final.pdf",
    "../notes.txt",
    "ñandú.svg",
    "",
    " ",
];
/// Different contents, so that some files share their bytes and some do not.
const ATTACHMENT_CONTENTS: usize = 3;

/// Which complexity: the three, and some that are none.
fn complexity_index() -> impl Strategy<Value = usize> {
    0..COMPLEXITIES.len()
}

const COMPLEXITIES: [&str; 5] = ["trivial", "mid", "deep", "hard", "Deep"];

/// The first `GOOD_DATES` are days; the last two of them are when Madrid's
/// clocks change.
const DUE_DATES: [&str; 8] = [
    "2026-12-20",
    "2026-12-21",
    "2028-02-29",
    "2027-03-28",
    "2027-10-31",
    "2026-02-29",
    "2026-13-01",
    "20/12/2026",
];
const GOOD_DATES: usize = 5;

/// The first `GOOD_TIMES` are times.
const DUE_TIMES: [&str; 6] = ["00:00", "02:30", "15:00", "23:59", "24:00", "3pm"];
const GOOD_TIMES: usize = 4;

/// The first `GOOD_ZONES` name a zone, the last of them in another spelling.
const DUE_ZONES: [&str; 6] = [
    "Europe/Madrid",
    "America/New_York",
    "Pacific/Auckland",
    "europe/madrid",
    "+01:00",
    "Madrid",
];
const GOOD_ZONES: usize = 4;

/// Mostly one of the first `good` of `all`.
fn mostly(good: usize, all: usize) -> impl Strategy<Value = usize> {
    prop_oneof![8 => 0..good, 1 => good..all]
}

fn due_time_index() -> impl Strategy<Value = usize> {
    mostly(GOOD_TIMES, DUE_TIMES.len())
}

fn due_zone_index() -> impl Strategy<Value = usize> {
    mostly(GOOD_ZONES, DUE_ZONES.len())
}

/// The time and zone of a new issue: most have neither, so that the other laws
/// still get their issues.
fn new_due_time() -> impl Strategy<Value = (Option<usize>, Option<usize>)> {
    prop_oneof![
        7 => Just((None, None)),
        2 => (due_time_index(), due_zone_index()).prop_map(|(t, z)| (Some(t), Some(z))),
        1 => (prop::option::of(due_time_index()), prop::option::of(due_zone_index())),
    ]
}

type DueChange = Option<Option<usize>>;

/// What a patch says of the time and the zone: mostly nothing.
fn changed_due_time() -> impl Strategy<Value = (DueChange, DueChange)> {
    let time = || prop::option::of(prop::option::weighted(0.8, due_time_index()));
    let zone = || prop::option::of(prop::option::weighted(0.8, due_zone_index()));
    prop_oneof![7 => Just((None, None)), 3 => (time(), zone())]
}

/// What one write says of each due field.
#[derive(Debug, Clone)]
struct DueSpec {
    date: DueChange,
    time: DueChange,
    tz: DueChange,
}

/// Every field alone and together, set and cleared.
fn due_spec() -> impl Strategy<Value = DueSpec> {
    let date = prop::option::of(prop::option::weighted(
        0.8,
        mostly(GOOD_DATES, DUE_DATES.len()),
    ));
    let time = prop::option::of(prop::option::weighted(0.8, due_time_index()));
    let tz = prop::option::of(prop::option::weighted(0.8, due_zone_index()));
    (date, time, tz).prop_map(|(date, time, tz)| DueSpec { date, time, tz })
}

/// A due date the server takes: a day, half of the time with a time on it.
fn good_due() -> impl Strategy<Value = DueSpec> {
    let time = prop::option::of((0..GOOD_TIMES, 0..GOOD_ZONES));
    (0..GOOD_DATES, time).prop_map(|(date, time)| DueSpec {
        date: Some(Some(date)),
        time: time.map(|(time, _)| Some(time)),
        tz: time.map(|(_, zone)| Some(zone)),
    })
}

impl DueSpec {
    fn date(&self) -> Option<Option<String>> {
        self.date.map(|d| d.map(|n| DUE_DATES[n].into()))
    }

    fn time(&self) -> Option<Option<String>> {
        self.time.map(|t| t.map(|n| DUE_TIMES[n].into()))
    }

    fn tz(&self) -> Option<Option<String>> {
        self.tz.map(|z| z.map(|n| DUE_ZONES[n].into()))
    }

    /// What an issue that had `was` has after this write was taken: a field
    /// it names is as it says, and one it does not is as before, unless what
    /// it hangs on is gone.
    fn check(&self, was: &Issue, is: &Issue) -> Result<(), String> {
        let date = self.date().unwrap_or_else(|| was.due_date.clone());
        let time = self
            .time()
            .unwrap_or_else(|| was.due_time.clone().filter(|_| date.is_some()));
        let tz = self
            .tz()
            .map(|z| z.map(|z| z.replace("europe/madrid", "Europe/Madrid")))
            .unwrap_or_else(|| was.due_tz.clone().filter(|_| time.is_some()));
        let has = (&is.due_date, &is.due_time, &is.due_tz);
        if has != (&date, &time, &tz) {
            return Err(format!("{self:?} on {:?} gave {has:?}", due_of(was)));
        }
        Ok(())
    }
}

fn due_of(
    issue: &Issue,
) -> (
    &Option<String>,
    &Option<String>,
    &Option<String>,
    Option<i64>,
) {
    (
        &issue.due_date,
        &issue.due_time,
        &issue.due_tz,
        issue.due_at,
    )
}

/// The time, zone and moment are all there or none is, never without a day,
/// and the moment is that time of that day in that zone.
fn whole_due(issue: &Issue) -> Result<(), String> {
    match due_of(issue) {
        (_, None, None, None) => Ok(()),
        (Some(date), Some(time), Some(tz), Some(at)) => {
            let local: jiff::civil::DateTime = format!("{date}T{time}").parse().unwrap();
            let moment = local.in_tz(tz).unwrap().timestamp().as_millisecond();
            (at == moment)
                .then_some(())
                .ok_or_else(|| format!("{} is due at {at} and not {moment}", issue.key))
        }
        due => Err(format!("{} is due {due:?}", issue.key)),
    }
}

/// Which pull request link: several spellings of a few pull requests, and some that are no link.
fn pr_index() -> impl Strategy<Value = usize> {
    0..PULL_REQUEST_LINKS.len()
}

const PULL_REQUEST_LINKS: [&str; 14] = [
    "https://github.com/o/r/pull/1",
    "http://www.github.com/o/r/pull/1/files",
    "https://github.com/o/r/pull/2#issuecomment-1",
    "https://github.com/o/r/pull/3",
    "https://github.com/o/r/pull/4",
    "https://github.com/o/r/pull/5",
    "https://gitlab.com/g/p/-/merge_requests/6/",
    "https://gitlab.com/g/p/-/merge_requests/6",
    "https://git.example.org/o/r/pulls/7",
    "https://github.com/o/r/pull/8",
    "https://github.com/o/r/pull/9",
    "https://github.com/o/r/pull/10",
    "https://github.com/o/r/issues/11",
    "not a link",
];

fn actor_spec() -> impl Strategy<Value = ActorSpec> {
    prop_oneof![
        3 => Just(ActorSpec::System),
        6 => (0..8usize).prop_map(ActorSpec::Member),
        1 => Just(ActorSpec::Ghost),
        4 => (0..8usize).prop_map(ActorSpec::OwnerOf),
    ]
}

fn command_spec() -> impl Strategy<Value = CommandSpec> {
    // Weighted so that most runs get members, a project and plenty of issues to
    // reorder, while still hitting the rejections.
    prop_oneof![
        2 => (text(), email(), prop::option::of(text()))
            .prop_map(|(name, email, role)| CommandSpec::JoinHuman { name, email, role }),
        4 => (text(), avatar(), image()).prop_map(|(name, avatar, image)| CommandSpec::JoinAgent {
            name,
            avatar,
            image
        }),
        1 => (
            prop::option::of(0..8usize),
            prop::option::of(text()),
            prop::option::of(avatar()),
            prop::option::of(image().prop_map(Option::unwrap_or_default))
        )
            .prop_map(|(target, name, avatar, image)| CommandSpec::UpdateMember {
                target,
                name,
                avatar,
                image
            }),
        3 => (project_key(), title()).prop_map(|(key, name)| CommandSpec::CreateProject { key, name }),
        1 => (index(), prop::option::of(text()), prop::option::of(project_icon()))
            .prop_map(|(project, name, icon)| CommandSpec::UpdateProject { project, name, icon }),
        1 => index().prop_map(|project| CommandSpec::DeleteProject { project }),
        3 => (index(), index()).prop_map(|(project, member)| CommandSpec::InviteAgent { project, member }),
        1 => (index(), index()).prop_map(|(project, member)| CommandSpec::RemoveAgent { project, member }),
        4 => (index(), any::<bool>(), prop::collection::vec(index(), 0..2))
            .prop_map(|(project, all, agents)| CommandSpec::SetAgentAccess { project, all, agents }),
        2 => (index(), title(), prop::option::of(text()))
            .prop_map(|(project, name, description)| CommandSpec::CreateEpic { project, name, description }),
        2 => (index(), prop::option::of(text()), prop::option::of(text()))
            .prop_map(|(epic, name, description)| CommandSpec::UpdateEpic { epic, name, description, archived: None }),
        4 => (index(), any::<bool>())
            .prop_map(|(epic, archived)| CommandSpec::UpdateEpic { epic, name: None, description: None, archived: Some(archived) }),
        1 => index().prop_map(|epic| CommandSpec::DeleteEpic { epic }),
        3 => label_name().prop_map(|name| CommandSpec::CreateLabel { name }),
        14 => (
            index(),
            title(),
            prop::option::of(text()),
            prop::option::of(status()),
            prop::option::of(index()),
            prop::option::of(index()),
            (
                prop::option::of(due_date_index()),
                new_due_time(),
                prop::option::of(complexity_index()),
            ),
            prop::collection::vec(index(), 0..3),
        )
            .prop_map(
                |(project, title, description, status, assignee, epic, (due_date, (due_time, due_tz), complexity), labels)| {
                    CommandSpec::CreateIssue {
                        project,
                        title,
                        description,
                        status,
                        assignee,
                        epic,
                        due_date,
                        due_time,
                        due_tz,
                        complexity,
                        labels,
                    }
                }
            ),
        8 => (
            index(),
            prop::option::of(text()),
            prop::option::of(text()),
            prop::option::of(status()),
            prop::option::of(prop::option::of(index())),
            prop::option::of(prop::option::of(index())),
            prop::option::of(prop::collection::vec(index(), 0..3)),
            prop::collection::vec(pr_index(), 0..4),
            prop::collection::vec(pr_index(), 0..3),
            prop::option::of((relation(), index())),
            prop::option::of((relation(), index())),
            (any::<bool>(), prop::option::of(prop::option::of(due_date_index())), changed_due_time(), prop::option::of(prop::option::of(complexity_index())), note()),
        )
            .prop_map(
                |(issue, title, description, status, assignee, epic, labels, pr_add, pr_remove, add_link, remove_link, (close_sub_issues, due_date, (due_time, due_tz), complexity, note))| {
                    CommandSpec::UpdateIssue {
                        issue,
                        title,
                        description,
                        status,
                        assignee,
                        epic,
                        due_date,
                        due_time,
                        due_tz,
                        complexity,
                        labels,
                        pr_add,
                        pr_remove,
                        add_link,
                        remove_link,
                        close_sub_issues,
                        note,
                    }
                }
            ),
        8 => (index(), relation(), index(), prop::option::of(status()), any::<bool>()).prop_map(
            |(issue, relation, other, status, close_sub_issues)| CommandSpec::UpdateIssue {
                note: None,
                issue,
                title: None,
                description: None,
                status,
                assignee: None,
                epic: None,
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: None,
                pr_add: vec![],
                pr_remove: vec![],
                add_link: Some((relation, other)),
                remove_link: None,
                close_sub_issues,
            }
        ),
        14 => (
            index(),
            prop::option::of(status()),
            prop::option::of(index()),
            prop::option::of(index()),
            note(),
        )
            .prop_map(|(issue, status, before, after, note)| CommandSpec::MoveIssue {
                issue,
                status,
                before,
                after,
                note
            }),
        8 => (
            index(),
            title(),
            prop::collection::vec(index(), 0..3),
            prop::collection::vec(index(), 0..3),
            prop::option::of(index()),
        )
            .prop_map(
                |(issue, text, mentions, attachments, reply)| CommandSpec::CreateComment {
                    issue,
                    text,
                    mentions,
                    attachments,
                    reply
                }
            ),
        6 => (index(), prop::option::of(index()), index(), 0..ATTACHMENT_CONTENTS)
            .prop_map(|(issue, comment, name, content)| CommandSpec::AddAttachment {
                issue,
                comment,
                name,
                content
            }),
        3 => index().prop_map(|attachment| CommandSpec::RemoveAttachment { attachment }),
        2 => index().prop_map(|removed| CommandSpec::RestoreAttachment { removed }),
        2 => Just(CommandSpec::CreateInvite),
        2 => Just(CommandSpec::CreateConnectCode),
        4 => (index(), text(), email())
            .prop_map(|(code, name, email)| CommandSpec::AcceptInvite { code, name, email }),
        3 => (index(), text(), avatar(), image())
            .prop_map(|(code, name, avatar, image)| CommandSpec::Connect {
                code,
                name,
                avatar,
                image
            }),
        1 => index().prop_map(|target| CommandSpec::RemoveMember { target }),
        1 => (index(), any::<bool>())
            .prop_map(|(code, invite)| CommandSpec::JoinWorkspace { code, invite }),
        1 => index().prop_map(|target| CommandSpec::EndAccount { target }),
        10 => (
            index(),
            index(),
            prop_oneof![2 => Just(false), 1 => Just(true)],
            request_shape(),
            title(),
            title()
        )
            .prop_map(
            |(issue, to, private, (shape, options, picture), title, body)| CommandSpec::CreateRequest {
                issue,
                to,
                private,
                shape,
                title,
                body,
                options,
                picture
            }
        ),
        10 => (index(), prop_oneof![3 => Just(true), 1 => Just(false)], answer_spec()).prop_map(
            |(request, as_addressee, answer)| CommandSpec::AnswerRequest {
                request,
                as_addressee,
                answer
            }
        ),
        // Held answers, interleaved with reopens and resolutions of the same
        // requests, and the server writing them when they come due.
        10 => (index(), prop_oneof![3 => Just(true), 1 => Just(false)], answer_spec()).prop_map(
            |(request, as_addressee, answer)| CommandSpec::HoldAnswer {
                request,
                as_addressee,
                answer
            }
        ),
        6 => (
            prop_oneof![2 => Just(true), 1 => Just(false)],
            prop_oneof![3 => Just(true), 1 => Just(false)],
        )
            .prop_map(|(later, as_system)| CommandSpec::ApplyDueActions { later, as_system }),
        6 => (
            index(),
            prop_oneof![3 => Just(true), 1 => Just(false)],
            prop_oneof![1 => Just(true), 2 => Just(false)],
            answer_spec(),
            text()
        )
            .prop_map(|(request, as_asker, withdraw, answer, note)| {
                CommandSpec::ResolveRequest {
                    request,
                    as_asker,
                    withdraw,
                    answer,
                    note,
                }
            }),
        4 => index().prop_map(|issue| CommandSpec::PauseIssue { issue }),
        4 => index().prop_map(|issue| CommandSpec::ResumeIssue { issue }),
        3 => index().prop_map(|issue| CommandSpec::DeleteIssue { issue }),
        3 => (index(), index())
            .prop_map(|(issue, project)| CommandSpec::MoveToProject { issue, project }),
        10 => (
            index(),
            prop_oneof![
                12 => (0..3usize).prop_map(ClaimSession::Known),
                1 => Just(ClaimSession::Empty),
                1 => Just(ClaimSession::TooLong),
            ],
            prop::option::of(text()),
            prop::option::of(prop_oneof![
                4 => Just("hermes://open/abc?profile=p"),
                2 => Just("https://example.test/chat/1"),
                1 => Just("javascript:alert(1)"),
                1 => Just("no scheme"),
                1 => Just("  "),
            ]),
            prop::option::of(prop_oneof![
                Just(MIN_CLAIM_TTL_SECS - 1),
                Just(MIN_CLAIM_TTL_SECS),
                Just(DEFAULT_CLAIM_TTL_SECS),
                Just(MAX_CLAIM_TTL_SECS),
                Just(MAX_CLAIM_TTL_SECS + 1),
            ]),
        )
            .prop_map(|(issue, session, label, url, ttl_secs)| CommandSpec::ClaimIssue {
                issue,
                session,
                label,
                url,
                ttl_secs
            }),
        4 => index().prop_map(|issue| CommandSpec::ReleaseIssue { issue }),
        3 => index().prop_map(|deleted| CommandSpec::RestoreIssue { deleted }),
        1 => index().prop_map(|deleted| CommandSpec::RestoreEpic { deleted }),
        1 => index().prop_map(|deleted| CommandSpec::RestoreProject { deleted }),
        4 => (index(), prop_oneof![3 => Just(true), 1 => Just(false)])
            .prop_map(|(request, as_answerer)| CommandSpec::ReopenRequest { request, as_answerer }),
        6 => (
            prop_oneof![
                1 => Just(vec![]),
                8 => prop::collection::vec((index(), mark_seq(), mark_seq()), 1..3),
            ],
            prop_oneof![3 => Just(true), 1 => Just(false)],
        )
            .prop_map(|(marks, as_human)| CommandSpec::MarkInbox { marks, as_human }),
        2 => (notifications_patch(), prop_oneof![3 => Just(true), 1 => Just(false)])
            .prop_map(|(patch, as_human)| CommandSpec::UpdateNotifications { patch, as_human }),
    ]
}

/// Some push settings: each kind on, off or left, and quiet hours that start,
/// stop or name a time the rules refuse.
fn notifications_patch() -> impl Strategy<Value = NotificationsPatch> {
    let toggle = || prop::option::of(any::<bool>());
    let time = prop_oneof![
        2 => Just(None),
        1 => Just(Some("23:00".to_string())),
        1 => Just(Some("7:00".to_string())),
    ];
    (toggle(), toggle(), toggle(), toggle(), time).prop_map(
        |(requests, mentions, replies, enabled, from)| NotificationsPatch {
            requests,
            mentions,
            replies,
            quiet: (enabled.is_some() || from.is_some()).then(|| QuietPatch {
                enabled,
                from,
                ..QuietPatch::default()
            }),
        },
    )
}

/// A team, a project, an issue to work on and a question on it, so that runs
/// reach requests, held answers and pauses instead of mostly being rejected
/// for having nothing to act on.
fn setup() -> Vec<Step> {
    let by = |actor, command| Step { actor, command };
    vec![
        by(
            ActorSpec::System,
            CommandSpec::JoinHuman {
                name: "Ada".into(),
                email: "ada@x.io".into(),
                role: None,
            },
        ),
        by(
            ActorSpec::System,
            CommandSpec::JoinAgent {
                name: "Bot".into(),
                avatar: GLYPHS[0].into(),
                image: None,
            },
        ),
        by(
            ActorSpec::System,
            CommandSpec::CreateProject {
                key: "ZIR".into(),
                name: "Zirkular".into(),
            },
        ),
        by(
            ActorSpec::Member(1),
            CommandSpec::CreateIssue {
                // After the personal projects of Ada and Bot.
                project: 2,
                title: "First".into(),
                description: None,
                status: None,
                assignee: Some(1),
                epic: None,
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: vec![],
            },
        ),
        by(
            ActorSpec::Member(1),
            CommandSpec::ClaimIssue {
                issue: 0,
                session: ClaimSession::Known(0),
                label: None,
                url: None,
                ttl_secs: None,
            },
        ),
        // Bot asks Ada.
        by(
            ActorSpec::Member(1),
            CommandSpec::CreateRequest {
                issue: 0,
                to: 0,
                private: false,
                shape: Shape::Question,
                title: "Which one?".into(),
                body: "Pick one".into(),
                options: vec![],
                picture: None,
            },
        ),
        // And a choice, whose answer the server records with the label of
        // the option picked, so held answers are not only free text.
        by(
            ActorSpec::Member(1),
            CommandSpec::CreateRequest {
                issue: 0,
                to: 0,
                private: false,
                shape: Shape::Choice,
                title: "Which database?".into(),
                body: String::new(),
                options: vec![("Postgres".into(), true), ("SQLite".into(), false)],
                picture: None,
            },
        ),
    ]
}

fn steps() -> impl Strategy<Value = Vec<Step>> {
    let random = prop::collection::vec(
        (actor_spec(), command_spec()).prop_map(|(actor, command)| Step { actor, command }),
        0..MAX_STEPS,
    );
    // Half the runs start from the setup, half from nothing.
    (any::<bool>(), random).prop_map(|(with_setup, mut steps)| {
        if with_setup {
            steps.splice(0..0, setup());
        }
        steps
    })
}

/// Quiet hours on or off for a human (every run's clock is inside the
/// default window), and answers given and taken back.
fn overnight_step() -> impl Strategy<Value = Step> {
    let quiet = any::<bool>().prop_map(|on| CommandSpec::UpdateNotifications {
        patch: NotificationsPatch {
            quiet: Some(QuietPatch {
                enabled: Some(on),
                ..QuietPatch::default()
            }),
            ..NotificationsPatch::default()
        },
        as_human: true,
    });
    let answer =
        (0..3usize, answer_spec()).prop_map(|(request, answer)| CommandSpec::AnswerRequest {
            request,
            as_addressee: true,
            answer,
        });
    let take_back = (0..3usize).prop_map(|request| CommandSpec::ReopenRequest {
        request,
        as_answerer: true,
    });
    prop_oneof![3 => quiet, 3 => answer, 1 => take_back].prop_map(|command| Step {
        actor: ActorSpec::Member(0),
        command,
    })
}

/// `steps`, half the time with the setup's requests and overnight steps
/// among them, so that what is up changes while quiet hours hold.
fn push_steps() -> impl Strategy<Value = Vec<Step>> {
    let overnight = prop::collection::vec((any::<prop::sample::Index>(), overnight_step()), 1..12);
    (steps(), prop::option::of(overnight)).prop_map(|(mut steps, overnight)| {
        let Some(overnight) = overnight else {
            return steps;
        };
        // A run that already began with the setup gets it twice: the second
        // only adds more of the same.
        let after_setup = setup().len();
        steps.splice(0..0, setup());
        for (at, step) in overnight {
            let at = after_setup + at.index(steps.len() - after_setup + 1);
            steps.insert(at, step);
        }
        steps
    })
}

fn nth<T>(items: &[T], n: usize) -> Option<&T> {
    (!items.is_empty()).then(|| &items[n % items.len()])
}

impl CommandSpec {
    /// `codes` are the codes issued so far; `nonce` makes the secrets this
    /// command mints unique, so two commands never collide on a hash.
    fn resolve(
        &self,
        world: &Snapshot,
        log: &[Event],
        codes: &[(String, Code)],
        actor: &Actor,
        nonce: &str,
    ) -> Command {
        let member = |n: usize| nth(&world.members, n).map_or(NOBODY.into(), |m| m.id.clone());
        let project = |n: usize| nth(&world.projects, n).map_or(NOBODY.into(), |p| p.id.clone());
        let epic = |n: usize| nth(&world.epics, n).map_or(NOBODY.into(), |e| e.id.clone());
        let issue = |n: usize| nth(&world.issues, n).map_or(NO_ISSUE.into(), |i| i.key.clone());
        // Mostly someone who exists, now and then someone who does not.
        let assignee_of = |n: usize| {
            (n == UNKNOWN)
                .then(|| NOBODY.into())
                .or_else(|| nth(&world.members, n).map(|m| m.id.clone()))
        };
        // An epic of the issue's project when there is one; an epic of another
        // project or an unknown one now and then, which must be rejected.
        let epic_of = |project_id: &str, n: usize| -> Option<String> {
            if n == UNKNOWN {
                return Some(NOBODY.into());
            }
            let own: Vec<_> = world
                .epics
                .iter()
                .filter(|e| e.project_id == project_id)
                .collect();
            if n >= UNKNOWN - 2 {
                return nth(&world.epics, n).map(|e| e.id.clone());
            }
            nth(&own, n).map(|e| e.id.clone())
        };
        let linked = |relation: Relation, n: usize| LinkRef {
            relation,
            key: issue(n),
        };
        let subject_project =
            |n: usize| nth(&world.issues, n).map_or(NOBODY.into(), |i| i.project_id.clone());
        // Existing labels, the odd ones in capitals (the store must find them
        // anyway); an unknown one now and then.
        let label = |n: usize| -> Option<String> {
            if n == UNKNOWN {
                return Some(NOBODY.into());
            }
            nth(&world.labels, n).map(|name| {
                if n % 2 == 1 {
                    name.to_uppercase()
                } else {
                    name.clone()
                }
            })
        };
        // Neighbors of a move: mostly issues of the lane the issue lands in.
        let neighbor = |subject: usize, status: Option<Status>, n: usize| -> String {
            let Some(moving) = nth(&world.issues, subject) else {
                return NO_ISSUE.into();
            };
            let target = status.unwrap_or(moving.status);
            let lane: Vec<_> = world
                .issues
                .iter()
                .filter(|i| {
                    i.project_id == moving.project_id && i.status == target && i.key != moving.key
                })
                .collect();
            if n < UNKNOWN - 1 {
                if let Some(i) = nth(&lane, n) {
                    return i.key.clone();
                }
            }
            issue(n)
        };
        let request = |n: usize| nth(&world.requests, n).map_or("r_none".into(), |r| r.id.clone());
        let unknown_code = || hash_secret("no such code");
        let code_of = |kind: CodeKind, n: usize| -> String {
            let of_kind: Vec<_> = codes.iter().filter(|(_, c)| c.kind == kind).collect();
            match nth(&of_kind, n) {
                Some((hash, _)) if n != UNKNOWN => hash.clone(),
                _ => unknown_code(),
            }
        };
        // Mostly a human, now and then anyone, and someone who does not exist.
        let addressee = |n: usize| -> String {
            if n == UNKNOWN {
                return NOBODY.into();
            }
            let humans: Vec<_> = world
                .members
                .iter()
                .filter(|m| m.kind == Kind::Human)
                .collect();
            if n < UNKNOWN - 1 {
                if let Some(h) = nth(&humans, n) {
                    return h.id.clone();
                }
            }
            member(n)
        };
        match self {
            CommandSpec::JoinHuman { name, email, role } => Command::JoinHuman {
                name: name.clone(),
                email: email.clone(),
                role: role.clone(),
                password_hash: "hash".into(),
            },
            CommandSpec::JoinAgent {
                name,
                avatar,
                image,
            } => Command::JoinAgent {
                name: name.clone(),
                avatar: avatar.clone(),
                avatar_image: image.clone(),
            },
            CommandSpec::UpdateMember {
                target,
                name,
                avatar,
                image,
            } => Command::UpdateMember {
                short: None,
                // No target means the actor edits itself, the one allowed case.
                id: target.map_or_else(|| actor.id().to_string(), member),
                name: name.clone(),
                avatar: avatar.clone(),
                avatar_image: image.clone(),
            },
            CommandSpec::CreateProject { key, name } => Command::CreateProject {
                key: key.clone(),
                name: name.clone(),
            },
            CommandSpec::UpdateProject {
                project: p,
                name,
                icon,
            } => Command::UpdateProject {
                id: project(*p),
                name: name.clone(),
                icon: icon.clone(),
            },
            CommandSpec::DeleteProject { project: p } => Command::DeleteProject { id: project(*p) },
            CommandSpec::InviteAgent {
                project: p,
                member: m,
            } => Command::InviteProjectAgent {
                project_id: project(*p),
                member: member(*m),
            },
            CommandSpec::RemoveAgent {
                project: p,
                member: m,
            } => Command::RemoveProjectAgent {
                project_id: project(*p),
                member: member(*m),
            },
            CommandSpec::SetAgentAccess {
                project: p,
                all,
                agents,
            } => Command::SetProjectAgentAccess {
                project_id: project(*p),
                access: if *all {
                    AgentAccess::All
                } else {
                    AgentAccess::Selected
                },
                agents: agents.iter().map(|m| member(*m)).collect(),
            },
            CommandSpec::CreateEpic {
                project: p,
                name,
                description,
            } => Command::CreateEpic {
                project_id: project(*p),
                name: name.clone(),
                description: description.clone(),
            },
            CommandSpec::UpdateEpic {
                epic: e,
                name,
                description,
                archived,
            } => Command::UpdateEpic {
                id: epic(*e),
                name: name.clone(),
                description: description.clone(),
                archived: *archived,
            },
            CommandSpec::DeleteEpic { epic: e } => Command::DeleteEpic { id: epic(*e) },
            CommandSpec::CreateLabel { name } => Command::CreateLabel { name: name.clone() },
            CommandSpec::CreateIssue {
                project: p,
                title,
                description,
                status,
                assignee,
                epic: e,
                due_date,
                due_time,
                due_tz,
                complexity,
                labels,
            } => Command::CreateIssue(IssueDraft {
                project_id: project(*p),
                title: title.clone(),
                description: description.clone(),
                status: *status,
                assignee_id: assignee.and_then(assignee_of),
                epic_id: e.and_then(|n| epic_of(&project(*p), n)),
                due_date: due_date.map(|n| DUE_DATES[n].into()),
                due_time: due_time.map(|n| DUE_TIMES[n].into()),
                due_tz: due_tz.map(|n| DUE_ZONES[n].into()),
                complexity: complexity.map(|n| COMPLEXITIES[n].into()),
                labels: labels.iter().filter_map(|n| label(*n)).collect(),
                parent: None,
                files: vec![],
            }),
            CommandSpec::UpdateIssue {
                issue: i,
                title,
                description,
                status,
                assignee,
                epic: e,
                due_date,
                due_time,
                due_tz,
                complexity,
                labels,
                pr_add,
                pr_remove,
                add_link,
                remove_link,
                close_sub_issues,
                note,
            } => Command::UpdateIssue {
                key: issue(*i),
                patch: IssuePatch {
                    title: title.clone(),
                    description: description.clone(),
                    status: *status,
                    assignee_id: assignee.map(|a| a.and_then(assignee_of)),
                    epic_id: e.map(|e| e.and_then(|n| epic_of(&subject_project(*i), n))),
                    due_date: due_date.map(|d| d.map(|n| DUE_DATES[n].into())),
                    due_time: due_time.map(|t| t.map(|n| DUE_TIMES[n].into())),
                    due_tz: due_tz.map(|z| z.map(|n| DUE_ZONES[n].into())),
                    complexity: complexity.map(|c| c.map(|n| COMPLEXITIES[n].into())),
                    labels: labels
                        .as_ref()
                        .map(|names| names.iter().filter_map(|n| label(*n)).collect()),
                    pull_requests_add: pr_add
                        .iter()
                        .map(|n| PULL_REQUEST_LINKS[*n].into())
                        .collect(),
                    pull_requests_remove: pr_remove
                        .iter()
                        .map(|n| PULL_REQUEST_LINKS[*n].into())
                        .collect(),
                    add_links: add_link.iter().map(|(r, n)| linked(*r, *n)).collect(),
                    remove_links: remove_link.iter().map(|(r, n)| linked(*r, *n)).collect(),
                    close_sub_issues: *close_sub_issues,
                    note: note.clone(),
                },
            },
            CommandSpec::MoveIssue {
                issue: i,
                status,
                before,
                after,
                note,
            } => Command::MoveIssue {
                key: issue(*i),
                status: *status,
                before: before.map(|n| neighbor(*i, *status, n)),
                after: after.map(|n| neighbor(*i, *status, n)),
                note: note.clone(),
            },
            CommandSpec::CreateComment {
                issue: i,
                text,
                mentions,
                attachments,
                reply,
            } => {
                let tokens: Vec<String> = mentions
                    .iter()
                    .map(|n| format!("@{{{}}}", member(*n)))
                    .collect();
                Command::CreateComment {
                    attachments: attachments
                        .iter()
                        .map(|n| {
                            nth(&world.files, *n)
                                .filter(|_| *n != UNKNOWN)
                                .map_or("a_none".into(), |a| a.id.clone())
                        })
                        .collect(),
                    reply_to: reply.map(|n| {
                        nth(&world.comments, n)
                            .filter(|_| n != UNKNOWN)
                            .map_or("c_none".into(), |c| c.id.clone())
                    }),
                    issue_key: issue(*i),
                    body: format!("{text} {}", tokens.join(" ")),
                }
            }
            CommandSpec::AddAttachment {
                issue: i,
                comment,
                name,
                content,
            } => {
                let key = issue(*i);
                let of_issue: Vec<_> = world
                    .comments
                    .iter()
                    .filter(|c| c.issue_key == key)
                    .collect();
                Command::AddAttachment {
                    comment_id: comment.map(|n| {
                        nth(&of_issue, n)
                            .filter(|_| n != UNKNOWN)
                            .map_or("c_none".into(), |c| c.id.clone())
                    }),
                    issue_key: key,
                    name: ATTACHMENT_NAMES[name % ATTACHMENT_NAMES.len()].into(),
                    size: i64::try_from(*content).unwrap() + 1,
                    content_type: "image/png".into(),
                    sha256: hash_secret(&format!("content {content}")),
                }
            }
            CommandSpec::RemoveAttachment { attachment } => Command::RemoveAttachment {
                id: nth(&world.files, *attachment).map_or("a_none".into(), |a| a.id.clone()),
            },
            CommandSpec::RestoreAttachment { removed } => Command::RestoreAttachment {
                id: if *removed == UNKNOWN - 1 {
                    nth(&world.files, 0).map_or("a_none".into(), |a| a.id.clone())
                } else {
                    nth(&deleted_ids(log, events::FILE_REMOVED), *removed)
                        .map_or("a_none".into(), Clone::clone)
                },
            },
            CommandSpec::CreateInvite => Command::CreateInvite {
                code_hash: hash_secret(&format!("invite {nonce}")),
            },
            CommandSpec::CreateConnectCode => Command::CreateConnectCode {
                code_hash: hash_secret(&format!("connect {nonce}")),
            },
            CommandSpec::AcceptInvite { code, name, email } => Command::AcceptInvite {
                code_hash: code_of(CodeKind::Invite, *code),
                name: name.clone(),
                email: email.clone(),
                password_hash: "hash".into(),
            },
            CommandSpec::Connect {
                code,
                name,
                avatar,
                image,
            } => Command::Connect {
                code_hash: code_of(CodeKind::Connect, *code),
                name: name.clone(),
                avatar: avatar.clone(),
                avatar_image: image.clone(),
                token_hash: hash_secret(&format!("token {nonce}")),
            },
            CommandSpec::JoinWorkspace { code, invite } => {
                let kind = if *invite {
                    CodeKind::Invite
                } else {
                    CodeKind::Connect
                };
                Command::JoinWorkspace {
                    kind,
                    code_hash: code_of(kind, *code),
                }
            }
            CommandSpec::RemoveMember { target } => Command::RemoveMember {
                member: member(*target),
            },
            CommandSpec::EndAccount { target } => Command::EndAccount {
                id: member(*target),
            },
            CommandSpec::CreateRequest {
                issue: i,
                to,
                private,
                shape,
                title,
                body,
                options,
                picture,
            } => {
                let asker = match actor {
                    Actor::Member(id) => id.as_str(),
                    _ => NOBODY,
                };
                let personal =
                    |key: &str| issue_project(world, key).is_some_and(|p| p.owner_id.is_some());
                let near: Vec<_> = world
                    .issues
                    .iter()
                    .filter(|i| personal(&i.key) && may_see_issue(world, asker, &i.key))
                    .collect();
                let issue_key = match nth(&near, *i) {
                    Some(near) if *private => near.key.clone(),
                    _ => issue(*i),
                };
                let seeing: Vec<_> = world
                    .members
                    .iter()
                    .filter(|m| m.kind == Kind::Human && may_see_issue(world, &m.id, &issue_key))
                    .collect();
                let to = match nth(&seeing, *to) {
                    Some(human) if *private => human.id.clone(),
                    _ => addressee(*to),
                };
                let uploader = match (picture, actor) {
                    (Some(Picture::Theirs(n)), _) => member(*n),
                    (_, Actor::Member(id)) => id.clone(),
                    _ => NOBODY.into(),
                };
                let picture = picture.map(|p| match p {
                    Picture::Own | Picture::Theirs(_) => {
                        json!({"type": "image", "attachment": image_of(&uploader)})
                    }
                    Picture::OwnDemo => json!({"type": "demo", "attachment": demo_of(&uploader)}),
                    Picture::WrongType => {
                        json!({"type": "demo", "attachment": image_of(&uploader)})
                    }
                });
                Command::CreateRequest {
                    issue_key,
                    to,
                    title: title.clone(),
                    app: None,
                    blocks: request_blocks(*shape, body, options, picture),
                }
            }
            CommandSpec::AnswerRequest {
                request: r, answer, ..
            } => Command::AnswerRequest {
                id: request(*r),
                answer: answer_draft(world, *r, answer),
            },
            CommandSpec::HoldAnswer {
                request: r, answer, ..
            } => Command::HoldAnswer {
                id: request(*r),
                answer: answer_draft(world, *r, answer),
            },
            CommandSpec::ApplyDueActions { .. } => Command::ApplyDueActions,
            CommandSpec::ResolveRequest {
                request: r,
                withdraw,
                answer,
                note,
                ..
            } => Command::ResolveRequest {
                id: request(*r),
                resolution: if *withdraw {
                    Resolution::Withdrawn {
                        reason: Some(note.clone()),
                    }
                } else {
                    Resolution::AnsweredElsewhere {
                        answer: answer_draft(world, *r, answer),
                        note: note.clone(),
                    }
                },
            },
            CommandSpec::PauseIssue { issue: i } => Command::PauseIssue { key: issue(*i) },
            CommandSpec::ResumeIssue { issue: i } => Command::ResumeIssue { key: issue(*i) },
            CommandSpec::DeleteIssue { issue: i } => Command::DeleteIssue { key: issue(*i) },
            CommandSpec::MoveToProject {
                issue: i,
                project: p,
            } => Command::MoveToProject {
                key: issue(*i),
                project: project(*p),
            },
            CommandSpec::ClaimIssue {
                issue: i,
                session,
                label,
                url,
                ttl_secs,
            } => Command::ClaimIssue {
                key: issue(*i),
                session: session.text(),
                label: label.clone(),
                url: url.map(str::to_string),
                ttl_secs: *ttl_secs,
            },
            CommandSpec::ReleaseIssue { issue: i } => Command::ReleaseIssue { key: issue(*i) },
            // Mostly what was deleted; now and then something that is there.
            CommandSpec::RestoreIssue { deleted: n } => Command::RestoreIssue {
                key: if *n == UNKNOWN - 1 {
                    issue(0)
                } else {
                    nth(&deleted_ids(log, events::ISSUE_DELETED), *n)
                        .map_or(NO_ISSUE.into(), Clone::clone)
                },
            },
            CommandSpec::RestoreEpic { deleted: n } => Command::RestoreEpic {
                id: if *n == UNKNOWN - 1 {
                    epic(0)
                } else {
                    nth(&deleted_ids(log, events::EPIC_DELETED), *n)
                        .map_or(NOBODY.into(), Clone::clone)
                },
            },
            CommandSpec::RestoreProject { deleted: n } => Command::RestoreProject {
                id: if *n == UNKNOWN - 1 {
                    project(0)
                } else {
                    nth(&deleted_ids(log, events::PROJECT_DELETED), *n)
                        .map_or(NOBODY.into(), Clone::clone)
                },
            },
            CommandSpec::ReopenRequest { request: r, .. } => {
                Command::ReopenRequest { id: request(*r) }
            }
            CommandSpec::UpdateNotifications { patch, .. } => Command::UpdateNotifications {
                patch: patch.clone(),
            },
            CommandSpec::MarkInbox { marks, .. } => Command::MarkInbox {
                marks: marks
                    .iter()
                    .map(|(i, read, archived)| {
                        InboxMark::asked(&issue(*i), read.resolve(log), archived.resolve(log))
                    })
                    .collect(),
            },
        }
    }
}

/// The attachments every member has uploaded: one image, one demo.
fn image_of(member: &str) -> String {
    format!("att_{member}_png")
}

fn demo_of(member: &str) -> String {
    format!("att_{member}_html")
}

/// The blocks a shape stands for: the body as context, the picture, then what to answer.
fn request_blocks(
    shape: Shape,
    body: &str,
    options: &[(String, bool)],
    picture: Option<Value>,
) -> Vec<Block> {
    let options: Vec<Value> = options
        .iter()
        .map(|(label, recommended)| json!({"label": label, "recommended": recommended}))
        .collect();
    let mut blocks: Vec<Value> = vec![];
    if !body.is_empty() {
        blocks.push(json!({"type": "text", "text": body}));
    }
    blocks.extend(picture);
    match shape {
        Shape::Question => blocks.push(json!({"type": "free_text"})),
        Shape::Approval => blocks.push(json!({"type": "approval", "label": "Ship it"})),
        Shape::Choice => blocks.push(json!({"type": "choice", "options": options})),
        Shape::Multi => blocks.push(json!({"type": "multi", "options": options, "max": 2})),
        Shape::Number => {
            blocks.push(json!({"type": "number", "min": 0, "max": 10, "step": 2, "suggested": 4}))
        }
        Shape::Draft => blocks.push(json!({"type": "draft", "text": "Hello all"})),
        Shape::Several => blocks.extend([
            json!({"type": "choice", "options": options}),
            json!({"type": "range", "id": "band", "min": 1, "max": 5}),
            json!({"type": "free_text", "id": "why", "optional": true}),
        ]),
        Shape::Broken => blocks.push(json!({"type": "range", "min": 5, "max": 1})),
    }
    serde_json::from_value(Value::Array(blocks)).unwrap()
}

/// Whether `b` is a free_text left optional, read from its wire shape.
fn is_optional_free_text(b: &Block) -> bool {
    matches!(b, Block::FreeText { .. })
        && serde_json::to_value(b).is_ok_and(|v| v["optional"] == true)
}

/// A value that fits the block, as far as the spec lets it.
fn fitting_value(block: &Block, answer: &AnswerSpec) -> Option<BlockValue> {
    let text = answer.text.clone().unwrap_or_else(|| "Because".into());
    Some(match block {
        Block::Choice { options, .. } => BlockValue::Choice {
            option: options[answer.pick % options.len()].id.clone(),
            label: String::new(),
        },
        Block::Multi { options, min, .. } => BlockValue::Multi {
            options: options
                .iter()
                .take(min.unwrap_or(1))
                .map(|o| o.id.clone())
                .collect(),
            labels: vec![],
        },
        Block::Number { min, .. } => BlockValue::Number {
            value: min.clone(),
            unit: None,
            unit_first: false,
        },
        Block::Range { min, max, .. } => BlockValue::Range {
            min: min.clone(),
            max: max.clone(),
            unit: None,
            unit_first: false,
        },
        Block::FreeText { .. } => BlockValue::FreeText { text },
        Block::Approval { .. } => BlockValue::Approval {
            approved: answer.approved,
            note: answer.note.clone(),
        },
        Block::Draft { .. } => BlockValue::Draft {
            approved: answer.approved,
            text: answer.text.clone(),
            changed: false,
            note: answer.note.clone(),
        },
        _ => return None,
    })
}

/// The answer a spec stands for: own words, a value for every answer block,
/// or a guess that often does not fit.
fn answer_draft(world: &Snapshot, r: usize, answer: &AnswerSpec) -> AnswerDraft {
    if answer.words {
        return AnswerDraft {
            words: Some(answer.text.clone().unwrap_or_default()),
            ..AnswerDraft::default()
        };
    }
    match nth(&world.requests, r) {
        Some(asked) if answer.fits => AnswerDraft {
            values: asked
                .blocks
                .iter()
                .filter_map(|b| {
                    if answer.omit_optional && is_optional_free_text(b) {
                        return None;
                    }
                    Some((b.answer_id()?.to_string(), fitting_value(b, answer)?))
                })
                .collect(),
            words: None,
        },
        _ => AnswerDraft::value(
            "choice",
            BlockValue::Choice {
                option: (answer.pick + 1).to_string(),
                label: String::new(),
            },
        ),
    }
}

/// Whether a recorded answer fits the request: own words (never alone on an
/// approval), or exactly one value per answer block, typed like it and inside
/// its bounds, with the labels of what was picked.
fn fits(asked: &Request, answer: &Value) -> bool {
    let answering: Vec<&Block> = asked
        .blocks
        .iter()
        .filter(|b| b.answer_id().is_some())
        .collect();
    let values = answer.get("values").and_then(Value::as_object);
    let words = answer.get("words").and_then(Value::as_str);
    match (values, words) {
        (None, Some(words)) => {
            !words.trim().is_empty() && !answering.iter().any(|b| b.is_approval())
        }
        (Some(values), None) => {
            let known = |key: &String| {
                answering
                    .iter()
                    .any(|b| b.answer_id() == Some(key.as_str()))
            };
            values.keys().all(known)
                && answering.iter().all(|b| {
                    let id = b.answer_id().unwrap();
                    match values.get(id) {
                        Some(v) => value_fits(b, v),
                        None => is_optional_free_text(b),
                    }
                })
        }
        _ => false,
    }
}

fn value_fits(block: &Block, v: &Value) -> bool {
    if v["type"] != block.type_name() {
        return false;
    }
    let number = |v: &Value| v.as_f64().unwrap_or(f64::NAN);
    let within = |x: f64, min: &serde_json::Number, max: &serde_json::Number| {
        number(&json!(min)) <= x && x <= number(&json!(max))
    };
    match block {
        Block::Choice { options, .. } => options
            .iter()
            .any(|o| v["option"] == o.id.as_str() && v["label"] == o.label.as_str()),
        Block::Variants { options, .. } => options
            .iter()
            .any(|o| v["option"] == o.id.as_str() && v["label"] == o.label.as_str()),
        Block::Multi {
            options, min, max, ..
        } => {
            let picked: Vec<&str> = v["options"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
                .collect();
            let labels: Vec<&str> = v["labels"]
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(Value::as_str)
                .collect();
            let expected: Vec<&str> = options
                .iter()
                .filter(|o| picked.contains(&o.id.as_str()))
                .map(|o| o.label.as_str())
                .collect();
            let unique: BTreeSet<&str> = picked.iter().copied().collect();
            unique.len() == picked.len()
                && expected.len() == picked.len()
                && labels == expected
                && (min.unwrap_or(1)..=max.unwrap_or(options.len())).contains(&picked.len())
        }
        Block::Number { min, max, .. } => within(number(&v["value"]), min, max),
        Block::Range { min, max, .. } => {
            let (low, high) = (number(&v["min"]), number(&v["max"]));
            within(low, min, max) && within(high, min, max) && low <= high
        }
        Block::FreeText { .. } => v["text"].as_str().is_some_and(|t| !t.trim().is_empty()),
        Block::Approval { .. } => v["approved"].is_boolean(),
        Block::Draft { text, .. } => {
            let last = v["text"].as_str().unwrap_or(text);
            v["approved"].is_boolean()
                && !(v["approved"] == true && last.trim().is_empty())
                && v["changed"] == (last != text)
        }
        _ => false,
    }
}

/// Whether the member may see the project (laws 15 and 18): everyone sees their
/// own personal project; a human sees every shared project, an agent every
/// project open to all agents, personal ones included, and those that list it.
fn may_see_project(world: &Snapshot, member: &str, project: &Project) -> bool {
    let here = |id: &str| (world.members.iter()).any(|m| m.id == id && m.revoked_at.is_none());
    if !here(member) || project.owner_id.as_deref().is_some_and(|o| !here(o)) {
        return false;
    }
    let agent = world
        .members
        .iter()
        .any(|m| m.id == member && m.kind == Kind::Agent);
    project.owner_id.as_deref() == Some(member)
        || if agent {
            project.agent_access == AgentAccess::All || project.agents.iter().any(|a| a == member)
        } else {
            project.owner_id.is_none()
        }
}

/// Whether the member may see the issue: it is in a project they may see.
fn may_see_issue(world: &Snapshot, member: &str, key: &str) -> bool {
    issue_project(world, key).is_some_and(|p| may_see_project(world, member, p))
}

fn issue_project<'a>(world: &'a Snapshot, key: &str) -> Option<&'a zirkular::model::Project> {
    let issue = issue(world, key)?;
    world.projects.iter().find(|p| p.id == issue.project_id)
}

impl Step {
    /// Who acts. A human answer comes from the human it is addressed to, and a
    /// resolution from the member who asked, when there is such a request, so
    /// they often get through.
    fn actor(&self, world: &Snapshot) -> Actor {
        if let CommandSpec::ResolveRequest {
            request,
            as_asker: true,
            ..
        } = &self.command
        {
            if let Some(asked) = nth(&world.requests, *request) {
                return Actor::Member(asked.from.clone());
            }
        }
        if let CommandSpec::AnswerRequest {
            request,
            as_addressee: true,
            ..
        }
        | CommandSpec::HoldAnswer {
            request,
            as_addressee: true,
            ..
        } = &self.command
        {
            if let Some(asked) = nth(&world.requests, *request) {
                return Actor::Member(asked.to.clone());
            }
        }
        if let CommandSpec::ReopenRequest {
            request,
            as_answerer: true,
        } = &self.command
        {
            if let Some(asked) = nth(&world.requests, *request) {
                let by = asked.answer.as_ref().map_or(&asked.to, |a| &a.by);
                return Actor::Member(by.clone());
            }
        }
        if let CommandSpec::ApplyDueActions {
            as_system: true, ..
        } = &self.command
        {
            return Actor::System;
        }
        if let CommandSpec::MarkInbox { as_human: true, .. }
        | CommandSpec::UpdateNotifications { as_human: true, .. } = &self.command
        {
            let human = world
                .members
                .iter()
                .find(|m| m.kind == Kind::Human && m.revoked_at.is_none());
            if let Some(human) = human {
                return Actor::Member(human.id.clone());
            }
        }
        if let ActorSpec::OwnerOf(n) = &self.actor {
            let owner = nth(&world.projects, *n).and_then(|p| p.owner_id.clone());
            return owner.map_or(Actor::System, Actor::Member);
        }
        self.actor.resolve(&world.members)
    }
}

impl ActorSpec {
    fn resolve(&self, members: &[Member]) -> Actor {
        match self {
            ActorSpec::System => Actor::System,
            ActorSpec::Ghost => Actor::Member(NOBODY.into()),
            ActorSpec::OwnerOf(_) => Actor::System,
            ActorSpec::Member(_) if members.is_empty() => Actor::System,
            ActorSpec::Member(n) => Actor::Member(members[n % members.len()].id.clone()),
        }
    }
}

/// The events of one project the member reads (law 35), as the log says: those
/// of the project itself, of its issues, and of its epics and recurrences, less
/// another member's Inbox marks.
fn expected_project_feed(events: &[Event], member: &str, project: &str) -> Vec<i64> {
    // The project of each epic and recurrence: an update names only its id.
    let mut made: BTreeMap<&str, &str> = BTreeMap::new();
    let mut feed = vec![];
    for event in events {
        let text = |field: &str| event.payload[field].as_str();
        let of = if event.kind.starts_with("project.") {
            text("id")
        } else if let Some(issue) = &event.issue {
            Some(issue.project())
        } else {
            text("project_id").or_else(|| text("id").and_then(|id| made.get(id).copied()))
        };
        if let (Some(id), Some(of)) = (text("id"), text("project_id")) {
            made.insert(id, of);
        }
        let private = event.kind == events::INBOX_MARKED && event.actor != member;
        if of == Some(project) && !private {
            feed.push(event.seq);
        }
    }
    feed
}

fn log(store: &SqliteStore) -> Vec<Event> {
    store.events_after(0, ALL).unwrap()
}

/// State that is not in the snapshot: the codes (with whether each is spent),
/// whether each member can still get in, each member's Inbox, the actions held
/// beside the log, and every workspace with who is and was in it.
type Extras = (
    Vec<(String, Code)>,
    Vec<(String, bool)>,
    Vec<(String, Vec<InboxRow>)>,
    Vec<PendingAction>,
    Vec<(Workspace, Vec<Membership>)>,
);

fn extras(store: &SqliteStore) -> Extras {
    let members = store.members().unwrap();
    let access = members
        .iter()
        .map(|m| (m.id.clone(), store.has_access(&m.id).unwrap()))
        .collect();
    let inboxes = members
        .iter()
        .map(|m| (m.id.clone(), store.inbox(&m.id).unwrap()))
        .collect();
    (
        store.codes().unwrap(),
        access,
        inboxes,
        store.queued_actions().unwrap(),
        places(store),
    )
}

fn places(store: &SqliteStore) -> Vec<(Workspace, Vec<Membership>)> {
    let workspaces = store.workspaces().unwrap().into_iter();
    workspaces
        .map(|w| (w.clone(), store.memberships(&w.id).unwrap()))
        .collect()
}

/// Everything about one executed step.
struct Outcome<'a> {
    step: Step,
    actor: Actor,
    command: Command,
    log_before: &'a [Event],
    world_before: &'a Snapshot,
    /// Read only by the laws that run with `Reads::Everything`.
    extras_before: Option<Extras>,
    /// The synthetic clock the step ran at.
    now: i64,
    result: Result<Vec<Event>, Error>,
}

impl Outcome<'_> {
    /// The extras before the step; only a run with `Reads::Everything` has them.
    fn extras_before(&self) -> &Extras {
        self.extras_before
            .as_ref()
            .expect("this run did not read the extras; use Reads::Everything")
    }

    fn events(&self) -> &[Event] {
        self.result.as_deref().unwrap_or(&[])
    }
}

/// The synthetic clock at step `index`: a tick per step, and the whole hold of
/// an answer before every step that lets it pass, so time only moves forward.
fn clock(steps: &[Step], index: usize) -> i64 {
    let waits = steps[..=index.min(steps.len().saturating_sub(1))]
        .iter()
        .filter(|s| matches!(s.command, CommandSpec::ApplyDueActions { later: true, .. }))
        .count();
    CLOCK_START
        + CLOCK_TICK * i64::try_from(index).unwrap()
        + HOLD_MS * i64::try_from(waits).unwrap()
}

/// The clock once every step has run.
fn clock_after(steps: &[Step]) -> i64 {
    if steps.is_empty() {
        return CLOCK_START;
    }
    clock(steps, steps.len() - 1) + CLOCK_TICK
}

/// What the harness reads from the store before each step, beyond what the
/// commands need to be built. The laws that never look at the rest skip it.
#[derive(Clone, Copy, PartialEq)]
enum Reads {
    /// The snapshot, the log and the codes: what a command is built from.
    Commands,
    /// Also the access, Inboxes and held actions of the extras.
    Everything,
}

/// What the harness has read from the store so far, so a step reads only what
/// changed: the events appended since the last step, and the snapshot again
/// only when there are any (the snapshot is a projection of the log).
#[derive(Default)]
struct Trail {
    log: Vec<Event>,
    /// The snapshot at the end of `log`.
    world: Option<Snapshot>,
}

impl Trail {
    /// Catch up with the store: append the new events and refresh the snapshot
    /// if there are some.
    fn catch_up(&mut self, store: &SqliteStore) {
        let seen = self.log.last().map_or(0, |e| e.seq);
        let new = store.events_after(seen, ALL).unwrap();
        if self.world.is_none() || !new.is_empty() {
            self.world = Some(world_of(store));
        }
        self.log.extend(new);
    }
}

/// A command in a run in one workspace. Someone who came in with an invite also
/// has a workspace of their own, so what they do says that it is not there.
fn apply_here(
    tx: &mut dyn Tx,
    actor: &Actor,
    command: &Command,
    now: i64,
) -> Result<Vec<Event>, Error> {
    let here = tx.workspaces()?.remove(0);
    let elsewhere = match actor {
        Actor::Member(id) => tx.workspaces_of(id)?.iter().any(|w| w.id != here.id),
        Actor::System => false,
    };
    // Whoever redeems a code is not in its workspace yet.
    let named = elsewhere && !matches!(command, Command::JoinWorkspace { .. });
    apply_to_in(tx, actor, named.then_some(&here.slug), command, now)
}

/// The read model of a run in one workspace, where a member who left it is as
/// gone as one whose account ended, and an invitee's own workspace is left out.
fn world_of(store: &SqliteStore) -> Snapshot {
    let mut world = store.snapshot().unwrap();
    let here = &store.workspaces().unwrap()[0];
    world.projects.retain(|p| p.workspace_id == here.id);
    for left in store.memberships(&here.id).unwrap() {
        let member = world.members.iter_mut().find(|m| m.id == left.member_id);
        let member = member.unwrap();
        member.revoked_at = member.revoked_at.or(left.ended_at);
    }
    world
}

/// Execute step number `index` of `steps` on the synthetic clock.
fn execute<'a>(
    store: &SqliteStore,
    steps: &[Step],
    index: usize,
    reads: Reads,
    trail: &'a mut Trail,
) -> Outcome<'a> {
    let step = &steps[index];
    trail.catch_up(store);
    let (log, world_before) = (&trail.log, trail.world.as_ref().unwrap());
    let extras_before = match reads {
        Reads::Commands => None,
        Reads::Everything => Some(extras(store)),
    };
    let codes = match &extras_before {
        Some(extras) => extras.0.clone(),
        None => store.codes().unwrap(),
    };
    let actor = step.actor(world_before);
    let command = step
        .command
        .resolve(world_before, log, &codes, &actor, &format!("step {index}"));
    let now = clock(steps, index);
    let result = store.transact(&mut |tx| apply_here(tx, &actor, &command, now));
    Outcome {
        step: step.clone(),
        actor,
        command,
        log_before: log,
        world_before,
        extras_before,
        now,
        result,
    }
}

/// Run the steps one by one, calling `after_each(store, outcome)`.
fn run(steps: &[Step], after_each: impl FnMut(&SqliteStore, &Outcome)) -> SqliteStore {
    run_reading(steps, Reads::Commands, after_each)
}

fn run_reading(
    steps: &[Step],
    reads: Reads,
    mut after_each: impl FnMut(&SqliteStore, &Outcome),
) -> SqliteStore {
    let store = SqliteStore::open_in_memory_copy().unwrap();
    let mut trail = Trail::default();
    let mut uploaded = BTreeSet::new();
    for index in 0..steps.len() {
        let outcome = execute(&store, steps, index, reads, &mut trail);
        upload_for_newcomers(&store, &mut uploaded);
        after_each(&store, &outcome);
    }
    store
}

/// Every member has uploaded an image and a demo, so requests can show them.
/// Uploads are kept beside the log, not in it.
const PICTURE: &[u8] = &[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
const DEMO: &[u8] = b"<!doctype html><script>document.cookie; fetch('/api/me')</script>";

/// `uploaded` holds the members that have their uploads already: members are
/// only ever added, so nothing is read for them again.
fn upload_for_newcomers(store: &SqliteStore, uploaded: &mut BTreeSet<String>) {
    for member in store.members().unwrap() {
        if !uploaded.insert(member.id.clone()) {
            continue;
        }
        for (id, media_type, bytes) in [
            (image_of(&member.id), attachments::PNG, PICTURE),
            (demo_of(&member.id), attachments::HTML, DEMO),
        ] {
            if store.attachment(&id).unwrap().is_none() {
                store
                    .add_attachment(&Attachment {
                        id,
                        sha256: store.files().put(bytes).unwrap(),
                        media_type: media_type.into(),
                        size: i64::try_from(bytes.len()).unwrap(),
                        name: None,
                        source_url: None,
                        created_by: member.id.clone(),
                        created_at: CLOCK_START,
                    })
                    .unwrap();
            }
        }
    }
}

fn state(store: &SqliteStore) -> (Vec<Event>, Snapshot, Extras) {
    (log(store), store.snapshot().unwrap(), extras(store))
}

fn lane<'a>(world: &'a Snapshot, project_id: &str, status: Status) -> Vec<&'a Issue> {
    world
        .issues
        .iter()
        .filter(|i| i.project_id == project_id && i.status == status)
        .collect()
}

fn lane_keys(world: &Snapshot, project_id: &str, status: Status) -> Vec<String> {
    lane(world, project_id, status)
        .into_iter()
        .map(|i| i.key.clone())
        .collect()
}

fn issue<'a>(world: &'a Snapshot, key: &str) -> Option<&'a Issue> {
    world.issues.iter().find(|i| i.key == key)
}

/// Who is involved in which issue, computed from the raw log alone. An event
/// is relevant to a member who is involved just before or just after it, when
/// someone else caused it, except reorders, which are never news; member
/// events are relevant to the member they are about. Requests are the
/// exception: a new one reaches the human it is addressed to and the involved
/// humans, an answer only the member who asked, and a request the asker closed itself
/// only the humans (the one asked and the involved ones).
///
/// Events of a project reach only the members who can see it, decided when
/// they are read. A page read at any point after an event may hold it, so this
/// is every event the member could see at some point from when it was written
/// on: an agent taken out of a project and let back in reads what was written
/// while it was out.
fn expected_feed(events: &[Event], member: &str) -> Vec<i64> {
    feed_model(events, member, Reach::Sometime)
}

/// The events every reading order must give the member: those it could see at
/// every point from when each was written on. A page read while it could not
/// see one moves the cursor past it.
fn expected_feed_always(events: &[Event], member: &str) -> Vec<i64> {
    feed_model(events, member, Reach::Throughout)
}

/// What a member sees reading from the start once the whole log is written:
/// `expected_feed` without the personal projects it was removed from since.
fn expected_feed_now(events: &[Event], member: &str) -> Vec<i64> {
    feed_model(events, member, Reach::Now)
}

/// Which agents of a project decide who may see its events.
#[derive(Clone, Copy, PartialEq)]
enum Reach {
    /// The agents that could use it at some point from the event on.
    Sometime,
    /// The agents that could use it at every point from the event on.
    Throughout,
    /// The agents that can use it at the end of the log.
    Now,
}

/// Who can see each project, as the log says so.
#[derive(Clone, Default)]
struct Projects<'a> {
    /// Project key to project id, for every project, deleted ones included.
    ids: BTreeMap<&'a str, &'a str>,
    /// The owner of each personal project.
    owners: BTreeMap<&'a str, &'a str>,
    /// The projects only selected agents can use, with those agents.
    closed: BTreeMap<&'a str, BTreeSet<&'a str>>,
    /// The members who are agents.
    agents: BTreeSet<&'a str>,
    /// The members who are in the workspace.
    here: BTreeSet<&'a str>,
}

impl<'a> Projects<'a> {
    fn of(events: &'a [Event]) -> Projects<'a> {
        let mut projects = Projects::default();
        events.iter().for_each(|e| projects.apply(e));
        projects
    }

    fn apply(&mut self, event: &'a Event) {
        let text = |field: &str| event.payload[field].as_str();
        let listed = |agents: &'a serde_json::Value| -> BTreeSet<&'a str> {
            agents
                .as_array()
                .into_iter()
                .flatten()
                .filter_map(|a| a.as_str())
                .collect()
        };
        match event.kind.as_str() {
            events::MEMBER_JOINED => {
                if text("kind") == Some("agent") {
                    self.agents.insert(text("id").unwrap());
                }
            }
            events::WORKSPACE_MEMBER_ADDED => {
                self.here.insert(text("member").unwrap());
            }
            events::WORKSPACE_MEMBER_REMOVED => {
                self.here.remove(text("member").unwrap());
            }
            events::PROJECT_CREATED => {
                let (id, key) = (text("id").unwrap(), text("key").unwrap());
                self.ids.insert(key, id);
                if let Some(owner) = text("owner_id") {
                    self.owners.insert(id, owner);
                    self.closed.insert(id, BTreeSet::new());
                }
            }
            events::PROJECT_AGENT_ACCESS => {
                let id = text("id").unwrap();
                if text("access") == Some("selected") {
                    self.closed.insert(id, listed(&event.payload["agents"]));
                } else {
                    self.closed.remove(id);
                }
            }
            events::PROJECT_AGENT_INVITED => {
                if let Some(agents) = self.closed.get_mut(text("id").unwrap()) {
                    agents.insert(text("member").unwrap());
                }
            }
            events::PROJECT_AGENT_REMOVED => {
                if let Some(agents) = self.closed.get_mut(text("id").unwrap()) {
                    agents.remove(text("member").unwrap());
                }
            }
            // A project comes back closed to the agents it was closed to.
            events::PROJECT_RESTORED => {
                let project = &event.payload["project"];
                let id = project["id"].as_str().unwrap();
                if project["agent_access"].as_str() == Some("selected") {
                    self.closed.insert(id, listed(&project["agents"]));
                } else {
                    self.closed.remove(id);
                }
            }
            _ => {}
        }
    }

    /// Of those in the workspace, humans see every shared project and their own;
    /// an agent, every project open to all agents and those that let it in.
    /// Nobody sees the personal project of someone who left.
    fn sees_project(&self, member: &str, id: &str) -> bool {
        let owner = self.owners.get(id);
        if !self.here.contains(member) || owner.is_some_and(|o| !self.here.contains(o)) {
            return false;
        }
        if self.owners.get(id) == Some(&member) {
            return true;
        }
        if !self.agents.contains(member) {
            return !self.owners.contains_key(id);
        }
        self.closed
            .get(id)
            .is_none_or(|agents| agents.contains(member))
    }

    fn sees(&self, member: &str, issue_key: &str) -> bool {
        let key = issue_key.rsplit_once('-').map_or(issue_key, |(key, _)| key);
        self.ids
            .get(key)
            .is_none_or(|id| self.sees_project(member, id))
    }
}

fn feed_model(events: &[Event], member: &str, reach: Reach) -> Vec<i64> {
    // Who could see what after each event.
    let states: Vec<Projects> = events
        .iter()
        .scan(Projects::default(), |projects, event| {
            projects.apply(event);
            Some(projects.clone())
        })
        .collect();
    let at_end = Projects::of(events);
    let reaches = |index: usize, sees: &dyn Fn(&Projects) -> bool| match reach {
        Reach::Sometime => states[index..].iter().any(sees),
        Reach::Throughout => states[index..].iter().all(sees),
        Reach::Now => sees(&at_end),
    };
    let mut humans: BTreeSet<&str> = BTreeSet::new();
    let mut askers: BTreeMap<&str, &str> = BTreeMap::new();
    let mut addressees: BTreeMap<&str, &str> = BTreeMap::new();
    let mut permanent: BTreeMap<&str, BTreeSet<String>> = BTreeMap::new();
    let mut assignee: BTreeMap<&str, Option<String>> = BTreeMap::new();
    let involved = |permanent: &BTreeMap<&str, BTreeSet<String>>,
                    assignee: &BTreeMap<&str, Option<String>>,
                    key: &str| {
        permanent.get(key).is_some_and(|s| s.contains(member))
            || assignee
                .get(key)
                .and_then(Option::as_ref)
                .is_some_and(|a| a == member)
    };
    let mut feed = vec![];
    for (index, event) in events.iter().enumerate() {
        if event.kind == events::MEMBER_JOINED && event.payload["kind"].as_str() == Some("human") {
            humans.insert(event.payload["id"].as_str().unwrap());
        }
        let about_me = [events::MEMBER_JOINED, events::MEMBER_UPDATED]
            .contains(&event.kind.as_str())
            && event.payload["id"].as_str() == Some(member);
        // A project comes back with its issues: each keeps the assignee the
        // restore left it, like an issue restored on its own.
        if event.kind == events::PROJECT_RESTORED {
            for slice in event.payload["issues"].as_array().into_iter().flatten() {
                let key = slice["issue"]["key"].as_str().unwrap();
                assignee.insert(
                    key,
                    slice["issue"]["assignee_id"].as_str().map(String::from),
                );
            }
        }
        let Some(key) = event.issue_key.as_deref() else {
            // An agent let into a project, or taken out of it, is told so: the
            // first only while it still can use the project, the second while it
            // is in the workspace. Whoever is put out of the workspace is told in
            // any case.
            let told = event.payload["member"].as_str() == Some(member)
                && match event.kind.as_str() {
                    events::PROJECT_AGENT_INVITED => reaches(index, &|p| {
                        p.sees_project(member, event.payload["id"].as_str().unwrap())
                    }),
                    events::PROJECT_AGENT_REMOVED | events::WORKSPACE_ROLE_CHANGED => {
                        reaches(index, &|p| p.here.contains(member))
                    }
                    events::WORKSPACE_MEMBER_REMOVED => true,
                    _ => false,
                };
            if (about_me || told) && event.actor != member {
                feed.push(event.seq);
            }
            continue;
        };
        let was = involved(&permanent, &assignee, key);
        match event.kind.as_str() {
            events::ISSUE_CREATED => {
                permanent
                    .entry(key)
                    .or_default()
                    .insert(event.actor.clone());
                assignee.insert(key, event.payload["assignee_id"].as_str().map(String::from));
            }
            events::ISSUE_UPDATED => {
                if let Some(change) = event.payload.get("assignee") {
                    assignee.insert(key, change["to"].as_str().map(String::from));
                }
            }
            // A moved issue keeps who was involved in it (law 37).
            events::ISSUE_MOVED => {
                let from = event.payload["from"].as_str().unwrap();
                let came = permanent.get(from).cloned().unwrap_or_default();
                permanent.insert(key, came);
                let to = event.payload["issue"]["assignee_id"].as_str();
                assignee.insert(key, to.map(String::from));
            }
            events::ISSUE_RESTORED => {
                assignee.insert(
                    key,
                    event.payload["issue"]["assignee_id"]
                        .as_str()
                        .map(String::from),
                );
            }
            events::COMMENT_CREATED => {
                let set = permanent.entry(key).or_default();
                set.insert(event.actor.clone());
                for m in event.payload["mentions"].as_array().into_iter().flatten() {
                    set.insert(m.as_str().unwrap().to_string());
                }
            }
            events::FILE_ADDED | events::FILE_RESTORED => {
                permanent
                    .entry(key)
                    .or_default()
                    .insert(event.actor.clone());
            }
            events::ISSUE_CLAIMED => {
                permanent
                    .entry(key)
                    .or_default()
                    .insert(event.payload["member"].as_str().unwrap().to_string());
            }
            events::REQUEST_CREATED => {
                permanent
                    .entry(key)
                    .or_default()
                    .insert(event.actor.clone());
                askers.insert(event.payload["id"].as_str().unwrap(), &event.actor);
                addressees.insert(
                    event.payload["id"].as_str().unwrap(),
                    event.payload["to"].as_str().unwrap(),
                );
            }
            _ => {}
        }
        let is = involved(&permanent, &assignee, key);
        let relevant = match event.kind.as_str() {
            events::REQUEST_CREATED => {
                event.payload["to"].as_str() == Some(member)
                    || (humans.contains(member) && (was || is))
            }
            events::REQUEST_ANSWERED | events::REQUEST_REOPENED => {
                askers.get(event.payload["id"].as_str().unwrap()) == Some(&member)
            }
            // The asker too, when someone else closed it (laws 34 and 37).
            events::REQUEST_RESOLVED => {
                let id = event.payload["id"].as_str().unwrap();
                askers.get(id) == Some(&member)
                    || (humans.contains(member)
                        && (addressees.get(id) == Some(&member) || was || is))
            }
            _ => was || is,
        };
        let reader_sees = reaches(index, &|p| p.sees(member, key));
        if event.actor != member && event.kind != events::ISSUE_RANKED && relevant && reader_sees {
            feed.push(event.seq);
        }
    }
    feed
}

/// What `member` reads of a project, by where it read it: anything of its
/// issues, the project itself or its epics, except being told it was taken
/// out of it.
fn traces(store: &SqliteStore, member: &str, project_id: &str, key: &str) -> Vec<String> {
    let prefix = format!("{key}-");
    let of_project = |e: &Event| {
        let told_out = e.kind == events::PROJECT_AGENT_REMOVED && e.payload["member"] == member;
        !told_out
            && (e
                .issue_key
                .as_deref()
                .is_some_and(|k| k.starts_with(&prefix))
                || e.payload["id"] == project_id
                || e.payload["project_id"] == project_id
                || e.payload["epic"]["project_id"] == project_id)
    };
    let mut found = vec![];
    let (streamed, _) = store.events_after_for(member, 0, ALL).unwrap();
    found.extend(
        streamed
            .iter()
            .filter(|e| of_project(e))
            .map(|e| format!("stream {}", e.kind)),
    );
    let fed = store.feed(member, 0, ALL).unwrap().events;
    found.extend(
        fed.iter()
            .filter(|e| of_project(e))
            .map(|e| format!("feed {}", e.kind)),
    );
    let seen = store.snapshot_for(member).unwrap();
    if seen.projects.iter().any(|p| p.id == project_id) {
        found.push("snapshot project".into());
    }
    if seen.issues.iter().any(|i| i.project_id == project_id)
        || seen.epics.iter().any(|e| e.project_id == project_id)
        || seen
            .comments
            .iter()
            .any(|c| c.issue_key.starts_with(&prefix))
        || seen.files.iter().any(|a| a.issue_key.starts_with(&prefix))
        || seen
            .requests
            .iter()
            .any(|r| r.issue_key.starts_with(&prefix))
    {
        found.push("snapshot content".into());
    }
    found
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 38. A due time is one moment: time, zone and moment are all set or
    /// all unset, never without a day. A write keeps what it does not name, a
    /// refused one changes nothing, and delete, restore and replay give it
    /// back as it was.
    #[test]
    fn law_38_due_time(
        steps in steps(),
        new in due_spec(),
        writes in prop::collection::vec((due_spec(), any::<bool>()), 1..12),
    ) {
        let mut failure: Option<String> = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = world_of(store).issues.iter().try_for_each(whole_due) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        // One issue, written to in every way.
        let store = run(&setup(), |_, _| {});
        let first = store.snapshot().unwrap().issues[0].clone();
        let run_as = |member: &str, command: Command| {
            let actor = Actor::Member(member.into());
            store.transact(&mut |tx| apply_here(tx, &actor, &command, CLOCK_START))
        };
        let read = |key: &str| {
            let issues = store.snapshot().unwrap().issues;
            issues.into_iter().find(|i| i.key == key).unwrap()
        };
        let draft = IssueDraft {
            project_id: first.project_id.clone(),
            title: "Due".into(),
            due_date: new.date().flatten(),
            due_time: new.time().flatten(),
            due_tz: new.tz().flatten(),
            ..IssueDraft::default()
        };
        let member = first.creator_id.clone();
        let before = state(&store);
        let key = match run_as(&member, Command::CreateIssue(draft)) {
            Ok(_) => {
                let key = store.snapshot().unwrap().issues.iter()
                    .find(|i| i.title == "Due").unwrap().key.clone();
                let said = DueSpec {
                    date: new.date.filter(Option::is_some),
                    time: new.time.filter(Option::is_some),
                    tz: new.tz.filter(Option::is_some),
                };
                let mut none = read(&key);
                (none.due_date, none.due_time, none.due_tz) = (None, None, None);
                prop_assert_eq!(said.check(&none, &read(&key)), Ok(()));
                prop_assert_eq!(whole_due(&read(&key)), Ok(()));
                key
            }
            Err(_) => {
                prop_assert_eq!(state(&store), before);
                first.key.clone()
            }
        };

        for (n, (write, deleted)) in writes.iter().enumerate() {
            let was = read(&key);
            let before = state(&store);
            let patch = IssuePatch {
                // Another change in the same call, which goes with it or not.
                title: Some(format!("Due {n}")),
                due_date: write.date(),
                due_time: write.time(),
                due_tz: write.tz(),
                ..IssuePatch::default()
            };
            match run_as(&member, Command::UpdateIssue { key: key.clone(), patch }) {
                Ok(_) => {
                    let is = read(&key);
                    prop_assert_eq!(write.check(&was, &is), Ok(()));
                    prop_assert_eq!(whole_due(&is), Ok(()));
                }
                Err(_) => prop_assert_eq!(state(&store), before),
            }
            if *deleted {
                let was = read(&key);
                run_as(&member, Command::DeleteIssue { key: key.clone() }).unwrap();
                run_as(&member, Command::RestoreIssue { key: key.clone() }).unwrap();
                let is = read(&key);
                prop_assert_eq!(due_of(&is), due_of(&was));
            }
        }

        let live = state(&store);
        store.rebuild_projections().unwrap();
        prop_assert_eq!(state(&store), live);
    }

    /// Law 1. Replay: rebuilding the projections from the log gives the live state.
    #[test]
    fn law_1_replay(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let live = state(&store);

        store.rebuild_projections().unwrap();

        prop_assert_eq!(state(&store), live);
    }

    /// Law 2. Append-only: earlier events never change, `seq` rises with no gaps.
    #[test]
    fn law_2_append_only(steps in steps()) {
        let mut failure = None;
        run(&steps, |store, o| {
            let now = log(store);
            let ok = now.starts_with(o.log_before)
                && now.iter().enumerate().all(|(i, e)| e.seq == i as i64 + 1);
            if !ok && failure.is_none() {
                failure = Some(format!("after {:?}: {:?} -> {now:?}", o.step, o.log_before));
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 3. Atomic commands: a rejected command writes no events and changes no
    /// state, including when it fails after its events were already written.
    #[test]
    fn law_3_atomic_commands(steps in steps()) {
        let mut failure = None;
        let store = run_reading(&steps, Reads::Everything, |store, o| {
            let unchanged = (log(store), world_of(store), extras(store))
                == (o.log_before.to_vec(), o.world_before.clone(), o.extras_before().clone());
            if o.result.is_err() && !unchanged && failure.is_none() {
                failure = Some(format!("rejected {:?} changed state", o.step));
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        // Fail late: run each command's events through the write path, then abort.
        for step in &steps {
            let before = state(&store);
            let actor = step.actor(&before.1);
            let command = step
                .command
                .resolve(&before.1, &before.0, &before.2 .0, &actor, "late");
            let aborted = store.transact(&mut |tx| {
                apply_here(tx, &actor, &command, 1)?;
                Err(Error::Internal("abort after writing".into()))
            });
            prop_assert!(aborted.is_err());
            prop_assert_eq!(state(&store), before);
        }
    }

    /// Law 4. Feed cursor: reading a feed page by page with `after = next`
    /// returns each relevant event exactly once, in order, however many events
    /// are written between the pages.
    #[test]
    fn law_4_feed_cursor(steps in steps(), limit in 1..6usize, every in 1..4usize) {
        let store = SqliteStore::open_in_memory_copy().unwrap();
        // Per member: the cursor and what its pages returned so far.
        let mut readers: BTreeMap<String, (i64, Vec<i64>)> = BTreeMap::new();
        let mut read_page = |store: &SqliteStore| -> Result<(), TestCaseError> {
            for member in store.members().unwrap() {
                let (after, seen) = readers.entry(member.id.clone()).or_default();
                let page = store.feed(&member.id, *after, limit).unwrap();
                prop_assert!(page.events.len() <= limit);
                prop_assert!(page.next >= *after);
                prop_assert!(page.events.iter().all(|e| e.seq > *after && e.seq <= page.next));
                seen.extend(page.events.iter().map(|e| e.seq));
                *after = page.next;
            }
            Ok(())
        };
        let mut kept = Trail::default();
        for index in 0..steps.len() {
            execute(&store, &steps, index, Reads::Commands, &mut kept);
            if index % every == 0 {
                read_page(&store)?;
            }
        }
        // Drain: every member reads until a page comes back empty.
        for _ in 0..=steps.len() * 2 + 2 {
            read_page(&store)?;
        }

        let events = log(&store);
        for member in store.members().unwrap() {
            let (after, seen) = &readers[&member.id];
            prop_assert!(seen.windows(2).all(|w| w[0] < w[1]), "out of order: {:?}", seen);
            // Who may read a project's events is decided at the read. A page read
            // while the member could see an event may hold it, one read while it
            // could not moves past it, and an agent let back in reads what was
            // written while it was out.
            let written = expected_feed(&events, &member.id);
            let kept = expected_feed_always(&events, &member.id);
            prop_assert!(
                kept.iter().all(|s| seen.contains(s)) && seen.iter().all(|s| written.contains(s)),
                "seen {:?}, between {:?} and {:?}", seen, kept, written
            );
            prop_assert_eq!(*after, events.last().map_or(0, |e| e.seq));
        }
    }

    /// Law 35. Project feed: reading a project page by page with `after = next`
    /// returns every event of it that the reader may see, their own included,
    /// each once and in order, however many are written between the pages.
    #[test]
    fn law_35_project_feed(steps in steps(), limit in 1..6usize, every in 1..4usize) {
        let store = SqliteStore::open_in_memory_copy().unwrap();
        // Per member and project: the cursor and what its pages returned.
        let mut readers: BTreeMap<(String, String), (i64, Vec<i64>)> = BTreeMap::new();
        // One page for everyone who may see a project now: whoever may not is
        // refused, so their cursor stays. Says whether any page held an event.
        let mut read_page = |store: &SqliteStore| -> Result<bool, TestCaseError> {
            let world = world_of(store);
            let mut more = false;
            for member in &world.members {
                for project in &world.projects {
                    if !may_see_project(&world, &member.id, project) {
                        continue;
                    }
                    let reader = (member.id.clone(), project.id.clone());
                    let (after, seen) = readers.entry(reader).or_default();
                    let viewer = Viewer::everywhere(&member.id);
                    let page = store.project_feed_in(viewer, &project.id, *after, limit).unwrap();
                    prop_assert!(page.events.len() <= limit);
                    prop_assert!(page.next >= *after);
                    prop_assert!(page.events.iter().all(|e| e.seq > *after && e.seq <= page.next));
                    if page.events.len() < limit {
                        prop_assert_eq!(page.next, store.head_seq().unwrap());
                    }
                    more |= !page.events.is_empty();
                    seen.extend(page.events.iter().map(|e| e.seq));
                    *after = page.next;
                }
            }
            Ok(more)
        };
        let mut kept = Trail::default();
        for index in 0..steps.len() {
            execute(&store, &steps, index, Reads::Commands, &mut kept);
            if index % every == 0 {
                read_page(&store)?;
            }
        }
        while read_page(&store)? {}

        let events = log(&store);
        let world = world_of(&store);
        for member in &world.members {
            for project in &world.projects {
                if !may_see_project(&world, &member.id, project) {
                    continue;
                }
                let (_, seen) = &readers[&(member.id.clone(), project.id.clone())];
                let expected = expected_project_feed(&events, &member.id, &project.id);
                prop_assert_eq!(seen, &expected, "{} reads {}", &member.name, &project.key);
            }
        }
    }

    /// Law 5. Feed relevance: the feed holds exactly the events of issues the
    /// member is involved in (assignee, creator, commenter, mentioned, claimer),
    /// never one the member caused and never a reorder.
    #[test]
    fn law_5_feed_relevance(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        for member in store.members().unwrap() {
            let feed = store.feed(&member.id, 0, ALL).unwrap().events;
            prop_assert!(feed.iter().all(|e| e.actor != member.id), "own event in feed");
            prop_assert!(feed.iter().all(|e| e.kind != events::ISSUE_RANKED), "reorder in feed");
            let seqs: Vec<i64> = feed.iter().map(|e| e.seq).collect();
            prop_assert_eq!(seqs, expected_feed_now(&events, &member.id));
        }
    }

    /// Law 6. Human-only: answering, pausing, resuming, inviting, connect codes,
    /// revoking, adding members and marking an Inbox succeed only for humans (or the operator),
    /// and an agent is always told so. Requests only go to humans.
    #[test]
    fn law_6_human_only(steps in steps()) {
        let mut failure = None;
        let store = run(&steps, |_, o| {
            // Applying held actions is the server's alone: no member, human or not.
            if failure.is_none()
                && matches!(o.command, Command::ApplyDueActions)
                && o.actor != Actor::System
                && o.result.is_ok()
            {
                failure = Some(format!("{:?} applied held actions", o.actor));
            }
            if failure.is_some() || !human_only(&o.command) {
                return;
            }
            let acting = match &o.actor {
                Actor::System => None,
                Actor::Member(id) => o.world_before.members.iter().find(|m| &m.id == id),
            };
            let live_agent = acting.is_some_and(|m| m.kind == Kind::Agent && m.revoked_at.is_none());
            if live_agent && !matches!(o.result, Err(Error::HumanOnly)) {
                failure = Some(format!("an agent got past {:?}: {:?}", o.command, o.result));
            }
            if o.result.is_ok() && acting.is_some_and(|m| m.kind != Kind::Human) {
                failure = Some(format!("a non-human did {:?}", o.command));
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        let world = world_of(&store);
        for request in &world.requests {
            let to = world.members.iter().find(|m| m.id == request.to);
            prop_assert_eq!(to.map(|m| m.kind), Some(Kind::Human));
        }
    }

    /// Law 7. Parity: every other command gives an agent the same result as a
    /// human, from the same state.
    #[test]
    fn law_7_parity(steps in steps()) {
        let store = SqliteStore::open_in_memory_copy().unwrap();
        let mut trail = Trail::default();
        for index in 0..steps.len() {
            if let Some(difference) = parity_difference(&store, &steps, index, &mut trail) {
                prop_assert!(false, "{difference}");
            }
            execute(&store, &steps, index, Reads::Commands, &mut trail);
        }
    }

    /// Law 10. Requests: a request is closed at most once, and only while
    /// pending. The human it is addressed to answers it, and the answer fits it
    /// (law 20). Its asker may instead record an answer given elsewhere (the
    /// same fit, and where) or withdraw it.
    #[test]
    fn law_10_requests(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        let world = world_of(&store);
        // A held answer is the answer of the human the request is addressed
        // to, one at a time per request, on a request that is not yet closed
        // by it: it writes nothing until it is due.
        let mut held: BTreeSet<String> = BTreeSet::new();
        for action in store.queued_actions().unwrap() {
            prop_assert_eq!(action.kind.as_str(), HELD_ANSWER);
            prop_assert!(held.insert(action.target.clone()), "{} held twice", action.target);
            prop_assert_eq!(action.due_at, action.queued_at + HOLD_MS);
            if let Some(asked) = world.requests.iter().find(|r| r.id == action.target) {
                prop_assert_eq!(&action.actor, &asked.to, "{} held by someone it is not addressed to", asked.id);
            }
        }
        let mut closed: BTreeSet<&str> = BTreeSet::new();
        let mut answered: BTreeSet<&str> = BTreeSet::new();
        let mut withdrawn: BTreeSet<&str> = BTreeSet::new();
        // Answered by the human it is addressed to: only they take it back.
        let mut answered_by: BTreeMap<&str, &str> = BTreeMap::new();
        // A move (law 37) withdraws what it leaves behind, and its Undo puts
        // every request back as it was.
        let moves: BTreeSet<i64> = (events.iter())
            .filter(|e| e.kind == events::ISSUE_MOVED)
            .map(|e| e.at)
            .collect();
        let mut moved_away: BTreeSet<&str> = BTreeSet::new();
        let closing = events.iter().filter(|e| {
            [events::REQUEST_ANSWERED, events::REQUEST_RESOLVED, events::REQUEST_REOPENED,
             events::ISSUE_DELETED, events::ISSUE_RESTORED]
                .contains(&e.kind.as_str())
        });
        for event in closing {
            if event.kind == events::ISSUE_DELETED {
                if event.payload["moved"] == true {
                    moved_away.insert(event.issue_key.as_deref().unwrap());
                }
                continue;
            }
            if event.kind == events::ISSUE_RESTORED {
                if moved_away.remove(event.issue_key.as_deref().unwrap()) {
                    for back in event.payload["requests"].as_array().into_iter().flatten() {
                        let id = back["id"].as_str().unwrap();
                        let state = back["state"].as_str();
                        for (set, is) in [(&mut answered, "answered"), (&mut withdrawn, "withdrawn")] {
                            set.remove(id);
                            if state == Some(is) {
                                set.insert(id);
                            }
                        }
                        closed.remove(id);
                        if state != Some("pending") {
                            closed.insert(id);
                        }
                    }
                }
                continue;
            }
            let id = event.payload["id"].as_str().unwrap();
            if event.kind == events::REQUEST_REOPENED {
                prop_assert_eq!(answered_by.remove(id), Some(event.actor.as_str()), "{} reopened by someone who did not answer it", id);
                answered.remove(id);
                closed.remove(id);
                continue;
            }
            prop_assert!(closed.insert(id), "{id} closed twice");
            if event.kind == events::REQUEST_ANSWERED {
                answered_by.insert(id, &event.actor);
            }
            let outcome = event.payload["outcome"].as_str();
            if outcome == Some("withdrawn") {
                withdrawn.insert(id);
            } else {
                answered.insert(id);
            }
            let Some(asked) = world.requests.iter().find(|r| r.id == id) else {
                // Only an issue's deletion takes a request away.
                prop_assert!(deleted_keys(&events).contains(event.issue_key.as_deref().unwrap()));
                continue;
            };
            match outcome {
                None => {
                    prop_assert_eq!(&event.actor, &asked.to);
                    prop_assert!(fits(asked, &event.payload), "{id} has an answer that does not fit: {:?}", event.payload);
                }
                Some("answered_elsewhere") => {
                    prop_assert_eq!(&event.actor, &asked.from);
                    prop_assert!(fits(asked, &event.payload["answer"]), "{id}: {:?}", event.payload);
                    prop_assert!(event.payload["where"].as_str().is_some_and(|w| !w.trim().is_empty()));
                }
                Some(other) => {
                    prop_assert_eq!(other, "withdrawn");
                    if !moves.contains(&event.at) {
                        prop_assert_eq!(&event.actor, &asked.from);
                    }
                }
            }
        }
        for request in &world.requests {
            let id = request.id.as_str();
            prop_assert_eq!(request.answer.is_some(), answered.contains(id), "{}", id);
            prop_assert_eq!(request.withdrawal.is_some(), withdrawn.contains(id), "{}", id);
            let state = match (answered.contains(id), withdrawn.contains(id)) {
                (true, _) => RequestState::Answered,
                (_, true) => RequestState::Withdrawn,
                _ => RequestState::Pending,
            };
            prop_assert_eq!(request.state, state, "{}", id);
        }
    }

    /// Law 27. Held actions, step by step: holding writes nothing, changes no
    /// projection, feed or Inbox, and queues exactly that answer; another answer
    /// while one is held is refused; taking it back drops only its row, writes
    /// nothing, and only its human does it; a pass of `ApplyDueActions` leaves
    /// what is not due alone, writes one `request.answered` for each due answer
    /// that still fits and none for the rest, drops every due row, and a second
    /// pass right after changes nothing; a pass that fails after writing, run
    /// whenever something is held, leaves the log and the queue as they were.
    #[test]
    fn law_27_held_actions(steps in steps()) {
        let mut failure: Option<String> = None;
        run_reading(&steps, Reads::Everything, |store, o| {
            if failure.is_none() {
                if let Err(why) = held_action_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 20. Decisions: every answer is typed per required answer block (a
    /// `free_text` with `optional: true` may be left out), or is the human's own
    /// words; a request needs at least one required answer block; the log and
    /// the read model carry the same answer, and the asker's feed does while the
    /// asker may see the project it was written in (never to an asker who
    /// answered it themself). Every pending request
    /// takes the human's own words: as the answer, or on an approval as the note
    /// of an approve or a reject, never alone. A request shows only what its
    /// asker uploaded, and an upload is visible to its uploader and to whoever
    /// can see an issue whose request shows it.
    #[test]
    fn law_20_decisions(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        let world = world_of(&store);

        for request in &world.requests {
            for (id, _) in attachment_uses(&request.blocks) {
                let uploader = store.attachment(id).unwrap().map(|a| a.created_by);
                prop_assert_eq!(uploader.as_ref(), Some(&request.from), "{} shows {}", request.id, id);
            }
            let Some(answer) = &request.answer else { continue };
            let recorded = serde_json::to_value(&answer.draft).unwrap();
            prop_assert!(fits(request, &recorded), "{} recorded {}", request.id, recorded);
            let told = events.iter().rev().find(|e| {
                e.payload["id"] == request.id.as_str()
                    && [events::REQUEST_ANSWERED, events::REQUEST_RESOLVED].contains(&e.kind.as_str())
            });
            let told = told.map(|e| {
                let mut said = if e.kind == events::REQUEST_RESOLVED { e.payload["answer"].clone() } else { e.payload.clone() };
                if let Some(said) = said.as_object_mut() {
                    said.remove("id");
                }
                said
            });
            prop_assert_eq!(told.as_ref(), Some(&recorded), "{}", request.id);
            // When the human's answer is the last word, the asker's feed carries
            // it exactly while the asker may see the project it was written in,
            // unless the asker gave it: nobody's feed has their own events.
            let last_word = events.iter().rev().find(|e| {
                e.payload["id"] == request.id.as_str()
                    && [events::REQUEST_ANSWERED, events::REQUEST_RESOLVED, events::REQUEST_REOPENED].contains(&e.kind.as_str())
            });
            if let Some(word) = last_word.filter(|e| e.kind == events::REQUEST_ANSWERED) {
                let fed = store.feed(&request.from, 0, ALL).unwrap().events;
                let carried = fed.iter().find(|e| e.seq == word.seq).map(|e| &e.payload);
                // `word` is what `told` read, so its payload is the recorded answer.
                let key = word.issue_key.as_deref().unwrap();
                let due = word.actor != request.from && Projects::of(&events).sees(&request.from, key);
                prop_assert_eq!(carried, due.then_some(&word.payload), "{} to its asker", request.id);
            }
        }

        let now = clock_after(&steps);
        let revoked = |id: &str| world.members.iter().any(|m| m.id == id && m.revoked_at.is_some());
        let held = store.queued_actions().unwrap();
        let is_held = |id: &str| held.iter().any(|a| a.target == id);
        // A request with an answer on its way refuses another until it is written or taken back.
        for request in world.requests.iter().filter(|r| r.state == RequestState::Pending && !revoked(&r.to) && !is_held(&r.id)) {
            // Someone taken out of a personal project no longer sees its requests.
            if store.hidden_from(&request.to).unwrap().issue(&store.id_of(&request.issue_key)) {
                continue;
            }
            let own_words = "In my own words";
            let words = AnswerDraft::words(own_words);
            let approval = request.blocks.iter().find(|b| b.is_approval());
            let as_note = approval.map(|b| AnswerDraft::value(b.answer_id().unwrap(), match b {
                Block::Draft { .. } => BlockValue::Draft { approved: false, text: None, changed: false, note: Some(own_words.into()) },
                _ => BlockValue::Approval { approved: true, note: Some(own_words.into()) },
            }));
            let actor = Actor::Member(request.to.clone());
            let attempt = |answer: AnswerDraft| {
                let command = Command::AnswerRequest { id: request.id.clone(), answer };
                let mut result = None;
                let _ = store.transact(&mut |tx| {
                    result = Some(apply_here(tx, &actor, &command, now));
                    Err(Error::Internal("roll back".into()))
                });
                result.unwrap()
            };
            match as_note {
                Some(note) => {
                    prop_assert!(attempt(note).is_ok(), "{} refused a note", request.id);
                    prop_assert!(matches!(attempt(words), Err(Error::Invalid(_))), "{} took words alone", request.id);
                }
                None => prop_assert!(attempt(words).is_ok(), "{} refused own words", request.id),
            }
        }

        for uploader in &world.members {
            for id in [image_of(&uploader.id), demo_of(&uploader.id)] {
                let shown_on: Vec<&str> = world
                    .requests
                    .iter()
                    .filter(|r| attachment_uses(&r.blocks).iter().any(|(a, _)| *a == id))
                    .map(|r| r.issue_key.as_str())
                    .collect();
                for viewer in &world.members {
                    let expected = if shown_on.is_empty() {
                        viewer.id == uploader.id
                    } else {
                        shown_on.iter().any(|key| may_see_issue(&world, &viewer.id, key))
                    };
                    prop_assert_eq!(
                        store.attachment_visible_to(&id, Viewer::everywhere(&viewer.id)).unwrap(),
                        expected,
                        "{} to {}", id, viewer.name
                    );
                }
            }
        }
    }

    /// Law 20, over HTTP. A demo opens only through a ticket, given to whoever
    /// may see it, and is served from its own route in a sandbox with no
    /// network and no cookies; on the app's origin HTML is only a download.
    #[test]
    fn law_20_demos_open_only_in_a_sandbox(steps in steps()) {
        let store = std::sync::Arc::new(run(&steps, |_, _| {}));
        let world = world_of(&store);
        let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let app = zirkular::server::router(store.clone());
        let send = |request: HttpRequest<axum::body::Body>| {
            let app = app.clone();
            runtime.block_on(async move {
                let response = app.oneshot(request).await.unwrap();
                let (parts, body) = response.into_parts();
                (parts, body.collect().await.unwrap().to_bytes().to_vec())
            })
        };
        let now = zirkular::now_ms();
        for viewer in world.members.iter().filter(|m| m.revoked_at.is_none()) {
            let credential = match viewer.kind {
                Kind::Agent => (header::AUTHORIZATION, format!("Bearer {}", zirkular::auth::mint_token(&*store, &viewer.id, now).unwrap())),
                Kind::Human => (header::COOKIE, format!("{}={}", zirkular::server::SESSION_COOKIE, zirkular::auth::start_session(&*store, &viewer.id, now).unwrap())),
            };
            let signed = |method: &str, path: &str| {
                HttpRequest::builder().method(method).uri(path).header(credential.0.clone(), credential.1.clone())
                    .body(axum::body::Body::empty()).unwrap()
            };
            for owner in &world.members {
                let (demo, picture) = (demo_of(&owner.id), image_of(&owner.id));
                let visible = store.attachment_visible_to(&demo, Viewer::everywhere(&viewer.id)).unwrap();

                let (ticket, made) = send(signed("POST", &format!("/api/attachments/{demo}/ticket")));
                let expected = if visible { StatusCode::CREATED } else { StatusCode::NOT_FOUND };
                prop_assert_eq!(ticket.status, expected, "{} ticket for {}", viewer.name, demo);
                let (read, _) = send(signed("GET", &format!("/api/attachments/{demo}")));
                if visible {
                    prop_assert!(read.headers[header::CONTENT_DISPOSITION].to_str().unwrap().starts_with("attachment"));
                    prop_assert!(!read.headers[header::CONTENT_SECURITY_POLICY].to_str().unwrap().contains("allow-scripts"));
                } else {
                    prop_assert_eq!(read.status, StatusCode::NOT_FOUND);
                }
                if store.attachment_visible_to(&picture, Viewer::everywhere(&viewer.id)).unwrap() {
                    let (refused, _) = send(signed("POST", &format!("/api/attachments/{picture}/ticket")));
                    prop_assert_eq!(refused.status, StatusCode::UNPROCESSABLE_ENTITY);
                }
                if !visible {
                    continue;
                }

                let url: Value = serde_json::from_slice(&made).unwrap();
                let url = url["url"].as_str().unwrap().to_string();
                prop_assert!(url.starts_with(zirkular::api::DEMO_PATH));
                // Opened with no credential at all, as the sandboxed frame does.
                let (served, bytes) = send(HttpRequest::get(&url).body(axum::body::Body::empty()).unwrap());
                prop_assert_eq!(served.status, StatusCode::OK);
                prop_assert_eq!(bytes.as_slice(), DEMO);
                prop_assert_eq!(&served.headers[header::CONTENT_SECURITY_POLICY], zirkular::api::DEMO_CSP);
                prop_assert_eq!(&served.headers[header::X_CONTENT_TYPE_OPTIONS], "nosniff");
                prop_assert_eq!(&served.headers[header::CACHE_CONTROL], "no-store");
                prop_assert!(served.headers.get(header::SET_COOKIE).is_none());
            }
        }
    }

    /// Law 8. Order: in a lane (one status of one project) ranks are unique and
    /// ordered; a move puts the issue exactly where it was asked to go and
    /// leaves the others in their order; new issues and status changes go first.
    #[test]
    fn law_8_order(steps in steps()) {
        let mut failure = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                failure = order_violation(store, o);
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 16. Pull requests: an issue lists each link once, in its canonical
    /// spelling, at most ten; what the log leaves is what the issue shows.
    #[test]
    fn law_16_pull_requests(steps in steps()) {
        let mut failure = None;
        let store = run(&steps, |store, _| {
            if failure.is_some() {
                return;
            }
            for issue in store.snapshot().unwrap().issues {
                let canonical: Vec<String> = issue
                    .pull_requests
                    .iter()
                    .filter_map(|u| zirkular::pull_request::normalize(u).ok())
                    .collect();
                let unique: BTreeSet<&String> = issue.pull_requests.iter().collect();
                if canonical != issue.pull_requests
                    || unique.len() != issue.pull_requests.len()
                    || issue.pull_requests.len() > zirkular::pull_request::MAX_PULL_REQUESTS
                {
                    failure = Some(format!("{}: {:?}", issue.key, issue.pull_requests));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
        // The last delta of each issue is the list it shows.
        let mut last: BTreeMap<String, Vec<String>> = BTreeMap::new();
        for e in log(&store).iter().filter(|e| e.kind == events::ISSUE_UPDATED) {
            if let Some(to) = e.payload["pull_requests"]["to"].as_array() {
                let to = to.iter().map(|u| u.as_str().unwrap().to_string()).collect();
                last.insert(e.issue_key.clone().unwrap(), to);
            }
        }
        for (key, list) in last {
            if let Some(issue) = store.issue(&store.id_of(&key)).unwrap() {
                prop_assert_eq!(issue.pull_requests, list);
            }
        }
    }

    /// Law 9. Quiet reorder: `issue.ranked` never changes `updated_at` and
    /// never shows in an issue's history. Claims do not change `updated_at`
    /// either, but they do show in the history.
    #[test]
    fn law_9_quiet_reorder(steps in steps()) {
        let mut failure = None;
        let store = run(&steps, |store, o| {
            if failure.is_some() { return; }
            // An issue whose `updated_at` moved must have had a real edit.
            let world = world_of(store);
            for before in &o.world_before.issues {
                let Some(now) = issue(&world, &before.key) else {
                    continue;
                };
                let edited = o.events().iter().any(|e| {
                    e.issue_key.as_deref() == Some(&before.key) && !is_not_an_edit(&e.kind)
                });
                if now.updated_at != before.updated_at && !edited {
                    failure = Some(format!("{} changed updated_at after {:?}", before.key, o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        let events = log(&store);
        for issue in store.snapshot().unwrap().issues {
            let of_issue: Vec<&Event> = events
                .iter()
                .filter(|e| e.issue_key.as_deref() == Some(&issue.key))
                .collect();
            // A link is also in the history of the issue it points at.
            let is_link_to_issue = |e: &Event| {
                (e.kind == events::ISSUE_LINKED || e.kind == events::ISSUE_UNLINKED)
                    && e.payload["to"].as_str() == Some(&issue.key)
            };
            // What a move withdrew, its Undo put back as it was (law 37).
            let by_a_move = |e: &Event| {
                e.kind == events::REQUEST_RESOLVED
                    && (events.iter())
                        .any(|m| m.kind == events::ISSUE_MOVED && m.at == e.at)
            };
            let last_edit = of_issue
                .iter()
                .filter(|e| !is_not_an_edit(&e.kind) && !by_a_move(e))
                .map(|e| e.at)
                .max();
            prop_assert_eq!(Some(issue.updated_at), last_edit, "{}", issue.key);

            let history = store.issue_history(&store.id_of(&issue.key)).unwrap();
            prop_assert!(history.iter().all(|e| e.kind != events::ISSUE_RANKED));
            // The log names the project and a reader is told the workspace.
            let workspace = store.workspaces().unwrap()[0].id.clone();
            // A moved issue also shows what made the comments and requests it
            // brought, as its own (law 37).
            let brought: BTreeSet<&str> = (of_issue.iter())
                .filter(|e| e.kind == events::ISSUE_MOVED)
                .flat_map(|e| ["comments", "requests"].map(|rows| &e.payload[rows]))
                .flat_map(|rows| rows.as_array().into_iter().flatten())
                .filter_map(|row| row["id"].as_str())
                .collect();
            let is_brought = |e: &Event| {
                (e.kind == events::COMMENT_CREATED || e.kind == events::REQUEST_CREATED)
                    && e.payload["id"].as_str().is_some_and(|id| brought.contains(id))
            };
            let expected: Vec<Event> = events
                .iter()
                .filter(|e| {
                    e.kind != events::ISSUE_RANKED
                        && (e.issue_key.as_deref() == Some(&issue.key) || is_link_to_issue(e) || is_brought(e))
                })
                .map(|e| {
                    let mut event = Event { workspace_id: Some(workspace.clone()), ..e.clone() };
                    if is_brought(e) {
                        event.issue = Some(issue.id());
                        event.issue_key = Some(issue.key.clone());
                    }
                    // Of the move itself a history only tells where from.
                    if e.kind == events::ISSUE_MOVED {
                        event.payload = json!({"from": e.payload["from"], "root": e.payload["root"]});
                    }
                    event
                })
                .collect();
            prop_assert_eq!(history, expected);
        }
    }

    /// Law 12. Claims: an issue has at most one active claim, a claim never
    /// outlives its issue's Done, Canceled or deletion, and the read model
    /// shows exactly what the log says. Claiming changes nothing but the claim.
    #[test]
    fn law_12_claims(steps in steps()) {
        let mut failure = None;
        let store = run(&steps, |store, o| {
            if failure.is_some() { return; }
            let world = world_of(store);
            for now in &world.issues {
                if matches!(now.status, Status::Done | Status::Canceled) && now.claim.is_some() {
                    failure = Some(format!("{} is {:?} and claimed after {:?}", now.key, now.status, o.step));
                }
            }
            // A claim touches the claim alone: not who is responsible, the status or the place.
            for event in o.events().iter().filter(|e| e.kind == events::ISSUE_CLAIMED) {
                let key = event.issue_key.as_deref().unwrap();
                let (Some(before), Some(after)) = (issue(o.world_before, key), issue(&world, key)) else {
                    failure = Some(format!("{key} claimed but missing after {:?}", o.step));
                    return;
                };
                let same = (&before.assignee_id, before.status, &before.rank, before.updated_at)
                    == (&after.assignee_id, after.status, &after.rank, after.updated_at);
                if !same {
                    failure = Some(format!("a claim changed {key} after {:?}", o.step));
                }
                // Renewing without a url keeps the held one; a claim that starts fresh has none.
                if matches!(o.step.command, CommandSpec::ClaimIssue { url: None, .. }) {
                    let renewed = before.claim.as_ref().filter(|held| {
                        !held.is_stale(event.at)
                            && event.payload["session"].as_str() == Some(held.session.as_str())
                    });
                    let logged = event.payload["url"].as_str();
                    if logged != renewed.and_then(|held| held.url.as_deref()) {
                        failure = Some(format!("{key} renewed with the wrong url after {:?}", o.step));
                    }
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        // Fold the log: who holds each issue, and until when.
        let events = log(&store);
        let mut held: BTreeMap<String, (String, String, i64, Option<String>)> = BTreeMap::new();
        let mut project_of: BTreeMap<String, String> = BTreeMap::new();
        for event in &events {
            if event.kind == events::PROJECT_DELETED {
                // A project takes the claims of all its issues with it.
                let id = event.payload["id"].as_str().unwrap();
                held.retain(|key, _| project_of.get(key).map(String::as_str) != Some(id));
                continue;
            }
            let Some(key) = event.issue_key.clone() else { continue };
            match event.kind.as_str() {
                events::ISSUE_CLAIMED => {
                    let who = (
                        event.payload["member"].as_str().unwrap().to_string(),
                        event.payload["session"].as_str().unwrap().to_string(),
                    );
                    if let Some((member, session, expires_at, _)) = held.get(&key) {
                        prop_assert!(
                            *expires_at <= event.at || (member, session) == (&who.0, &who.1),
                            "{key} was claimed over an active claim"
                        );
                    }
                    let url = event.payload["url"].as_str().map(str::to_string);
                    held.insert(key, (who.0, who.1, event.payload["expires_at"].as_i64().unwrap(), url));
                }
                events::ISSUE_CREATED => {
                    project_of.insert(key, event.payload["project_id"].as_str().unwrap().to_string());
                }
                events::ISSUE_RELEASED => {
                    prop_assert!(held.remove(&key).is_some(), "{key} released without a claim");
                }
                events::ISSUE_DELETED => {
                    held.remove(&key);
                }
                // A restored issue comes back without a claim.
                events::ISSUE_RESTORED => {
                    prop_assert!(!held.contains_key(&key), "{key} restored with a claim");
                }
                _ => {}
            }
        }
        let world = world_of(&store);
        for key in held.keys() {
            prop_assert!(issue(&world, key).is_some(), "{key} is claimed in the log but gone");
        }
        for now in &world.issues {
            let shown = now
                .claim
                .as_ref()
                .map(|c| (c.member.clone(), c.session.clone(), c.expires_at, c.url.clone()));
            prop_assert_eq!(shown.as_ref(), held.get(&now.key), "{}", now.key);
        }
    }

    /// Law 13. Ownership: an issue assigned to an agent changes status only by
    /// that agent. Anyone else can only send it to Backlog, or from Backlog to
    /// Todo. The check is made against the assignee and status the issue had
    /// before the command.
    #[test]
    fn law_13_ownership(steps in steps()) {
        let mut failure = None;
        run(&steps, |_, o| {
            if failure.is_some() { return; }
            for event in o.events().iter().filter(|e| e.kind == events::ISSUE_UPDATED) {
                let Some(to) = event.payload.get("status").and_then(|d| d["to"].as_str()) else {
                    continue;
                };
                let key = event.issue_key.as_deref().unwrap();
                let Some(before) = issue(o.world_before, key) else { continue };
                let owner = before.assignee_id.as_deref().and_then(|id| {
                    o.world_before.members.iter().find(|m| m.id == id && m.kind == Kind::Agent)
                });
                let from_backlog_to_todo =
                    before.status == Status::Backlog && to == Status::Todo.as_str();
                if let Some(owner) = owner {
                    if event.actor != owner.id && to != Status::Backlog.as_str() && !from_backlog_to_todo {
                        failure = Some(format!(
                            "{} moved {key} of {} to {to} after {:?}", event.actor, owner.id, o.step
                        ));
                    }
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }
    /// Law 14. Settling: whatever was typed, once the editors go quiet every
    /// run is told once and giving the command again tells nothing. A settled
    /// event names no one twice, never its editor, only members, and only
    /// those the run added: not in the text before the run, in the text after.
    /// It reaches exactly the members it names and nobody else. Replay holds.
    #[test]
    fn law_14_settling(steps in steps(), edits in prop::collection::vec(edit(), 1..12)) {
        let store = run(&steps, |_, _| {});
        let world = world_of(&store);
        let Some(issue) = world.issues.first().map(|i| i.key.clone()) else { return Ok(()) };
        if world.members.is_empty() { return Ok(()); }
        let mut now = clock_after(&steps);
        for (who, gap, mentions, settle_after) in &edits {
            now += gap;
            let editor = Actor::Member(world.members[who % world.members.len()].id.clone());
            let tokens: Vec<String> = mentions
                .iter()
                .map(|n| format!("@{{{}}}", world.members[n % world.members.len()].id))
                .collect();
            let patch = IssuePatch { description: Some(format!("text {}", tokens.join(" "))), ..IssuePatch::default() };
            let command = Command::UpdateIssue { key: issue.clone(), patch };
            let _ = store.transact(&mut |tx| apply_here(tx, &editor, &command, now));
            if *settle_after {
                let _ = store.transact(&mut |tx| apply_here(tx, &Actor::System, &Command::SettleText, now));
            }
        }
        now += zirkular::apply::SETTLE_MS + 1;
        let settle = |store: &SqliteStore, at: i64| store.transact(&mut |tx| apply_here(tx, &Actor::System, &Command::SettleText, at));
        settle(&store, now).unwrap();
        prop_assert!(settle(&store, now).unwrap().is_empty(), "settled twice");

        let events = log(&store);
        let members: BTreeSet<String> = store.members().unwrap().into_iter().map(|m| m.id).collect();
        for event in events.iter().filter(|e| e.kind == events::ISSUE_TEXT_SETTLED) {
            let named = |field: &str| -> Vec<String> {
                event.payload[field].as_array().into_iter().flatten().map(|v| v.as_str().unwrap().to_string()).collect()
            };
            let (mentions, owners) = (named("mentions"), named("owners"));
            for list in [&mentions, &owners] {
                prop_assert_eq!(list.iter().collect::<BTreeSet<_>>().len(), list.len(), "named twice");
                prop_assert!(!list.contains(&event.actor), "named its own editor");
                prop_assert!(list.iter().all(|m| members.contains(m)), "named a stranger");
            }
            if event.payload["field"] == "title" { prop_assert!(mentions.is_empty()); }
            for member in &members {
                let in_feed = store.feed(member, 0, ALL).unwrap().events.iter().any(|e| e.seq == event.seq);
                prop_assert_eq!(in_feed, mentions.contains(member) || owners.contains(member), "feed of {}", member);
            }
        }
        for issue in &world.issues {
            let history = store.issue_history(&store.id_of(&issue.key)).unwrap();
            prop_assert!(
                history.iter().all(|e| e.kind != events::ISSUE_TEXT_SETTLED),
                "a settled run is in the history of {}",
                issue.key
            );
        }
        let added = added_by_run(&events);
        for event in events.iter().filter(|e| e.kind == events::ISSUE_TEXT_SETTLED && e.payload["field"] == "description") {
            let named: BTreeSet<String> = event.payload["mentions"].as_array().into_iter().flatten().map(|v| v.as_str().unwrap().to_string()).collect();
            // In a personal project a mention reaches only those who can see it.
            let expected: Option<BTreeSet<String>> = added.get(&event.seq).map(|added| {
                added
                    .iter()
                    .filter(|m| {
                        let hidden = store.hidden_from(m).unwrap();
                        !event.issue_key.as_deref().is_some_and(|key| hidden.issue(&store.id_of(key)))
                    })
                    .cloned()
                    .collect()
            });
            prop_assert_eq!(Some(&named), expected.as_ref(), "mentions of run closed at {}", event.seq);
        }

        let live = state(&store);
        store.rebuild_projections().unwrap();
        prop_assert_eq!(state(&store), live);
    }


    /// Law 11, deleting. After an issue is deleted nothing in the read model
    /// refers to its key, no later event is about it, and no new issue gets it.
    #[test]
    fn law_11_a_deleted_issue_leaves_no_trace_and_its_key_stays_taken(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        let gone = deleted_keys(&events);
        let world = world_of(&store);
        for key in &gone {
            prop_assert!(store.issue(&store.id_of(key)).unwrap().is_none(), "{key} still readable");
            prop_assert!(issue(&world, key).is_none());
            prop_assert!(world.comments.iter().all(|c| &c.issue_key != key));
            prop_assert!(world.requests.iter().all(|r| &r.issue_key != key));
            prop_assert!(store.comments(&store.id_of(key)).unwrap().is_empty());
            prop_assert!(store.issue_requests(&store.id_of(key)).unwrap().is_empty());
            let delete_seq = removal_seq(&events, key).unwrap();
            prop_assert!(
                events
                    .iter()
                    .filter(|e| e.issue_key.as_ref() == Some(key))
                    .all(|e| e.seq <= delete_seq),
                "{key} has an event after its delete"
            );
        }
    }

    /// Law 11 and the link rules. Links and mentions only name issues that exist;
    /// links stay inside one project, never point at themselves, hold one link
    /// per pair, give a sub-issue one parent and no sub-issues of its own, and
    /// the blockers contain no cycle.
    #[test]
    fn law_11_links_are_sound_and_leave_no_trace(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let world = world_of(&store);
        let project_of = |key: &str| issue(&world, key).map(|i| i.project_id.clone());
        let mut pairs = BTreeSet::new();
        for link in &world.links {
            prop_assert!(link.from != link.to, "{link:?} points at itself");
            let (from, to) = (project_of(&link.from), project_of(&link.to));
            prop_assert!(from.is_some() && from == to, "{link:?} leaves its project or names a deleted issue");
            let pair = if link.from < link.to { (&link.from, &link.to) } else { (&link.to, &link.from) };
            prop_assert!(pairs.insert(pair), "two links between {} and {}", link.from, link.to);
        }
        let parents = |key: &str| world.links.iter().filter(|l| l.kind == LinkKind::Parent && l.from == key).count();
        for key in world.issues.iter().map(|i| &i.key) {
            let subs = world.links.iter().filter(|l| l.kind == LinkKind::Parent && &l.to == key).count();
            prop_assert!(parents(key) <= 1, "{key} has two parents");
            prop_assert!(parents(key) == 0 || subs == 0, "{key} is a sub-issue with sub-issues");
        }
        for start in world.issues.iter().map(|i| &i.key) {
            let mut seen = BTreeSet::new();
            let mut open = vec![start.clone()];
            while let Some(key) = open.pop() {
                for l in world.links.iter().filter(|l| l.kind == LinkKind::Blocks && l.from == key) {
                    prop_assert!(&l.to != start, "{start} blocks itself through others");
                    if seen.insert(l.to.clone()) {
                        open.push(l.to.clone());
                    }
                }
            }
        }
        for m in &world.mentions {
            prop_assert!(issue(&world, &m.from).is_some() && issue(&world, &m.to).is_some(), "{m:?} names a deleted issue");
        }
    }

    /// Law 11, deleting a project. Nothing in the read model refers to it or to
    /// what hung off it, and nothing is written about it afterwards.
    #[test]
    fn law_11_a_deleted_project_leaves_no_trace(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        let world = world_of(&store);
        for deleted in events.iter().filter(|e| e.kind == events::PROJECT_DELETED) {
            let id = deleted.payload["id"].as_str().unwrap();
            let restored = restored_after(&events, events::PROJECT_RESTORED, id, deleted.seq);
            if restored.is_none() {
                prop_assert!(store.project_by_id(id).unwrap().is_none());
                prop_assert!(world.projects.iter().all(|p| p.id != id));
                prop_assert!(world.epics.iter().all(|e| e.project_id != id));
                prop_assert!(world.issues.iter().all(|i| i.project_id != id));
            }
            let until = restored.unwrap_or(i64::MAX);
            prop_assert!(
                events
                    .iter()
                    .filter(|e| e.payload["project_id"].as_str() == Some(id)
                        || e.payload["id"].as_str() == Some(id))
                    .all(|e| e.seq <= deleted.seq || e.seq >= until),
                "{id} has an event after its delete"
            );
            let before: Vec<Event> = events.iter().filter(|e| e.seq < deleted.seq).cloned().collect();
            let count = removals(&before)
                .into_iter()
                .filter(|(_, removed)| removed.is_none())
                .filter(|(key, _)| {
                    before.iter().any(|e| e.kind == events::ISSUE_CREATED
                        && e.issue_key.as_ref() == Some(key)
                        && e.payload["project_id"].as_str() == Some(id))
                })
                .count();
            prop_assert_eq!(deleted.payload["issues"].as_i64(), Some(count as i64));
        }
    }

    /// Law 11. A deleted epic is gone from the read model, its issues stay
    /// without it (each leaves by its own `issue.updated`, in the same
    /// command), and nothing refers to it afterwards.
    #[test]
    fn law_11_a_deleted_epic_keeps_its_issues_without_an_epic(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let events = log(&store);
        let world = world_of(&store);
        for deleted in events.iter().filter(|e| e.kind == events::EPIC_DELETED) {
            let id = deleted.payload["id"].as_str().unwrap();
            let restored = restored_after(&events, events::EPIC_RESTORED, id, deleted.seq);
            if restored.is_none() {
                prop_assert!(store.epic(id).unwrap().is_none());
                prop_assert!(world.epics.iter().all(|e| e.id != id));
                prop_assert!(world.issues.iter().all(|i| i.epic_id.as_deref() != Some(id)));
            }
            let until = restored.unwrap_or(i64::MAX);
            let left: Vec<&Event> = events
                .iter()
                .filter(|e| e.seq < deleted.seq && e.at == deleted.at)
                .filter(|e| e.kind == events::ISSUE_UPDATED)
                .filter(|e| e.payload["epic"]["from"].as_str() == Some(id))
                .collect();
            prop_assert_eq!(deleted.payload["issues"].as_i64(), Some(left.len() as i64));
            for update in left {
                prop_assert!(update.payload["epic"]["to"].is_null());
                prop_assert_eq!(update.actor.as_str(), deleted.actor.as_str());
                let key = update.issue_key.as_deref().unwrap();
                // Deleted since, with its issue or its project: otherwise it is still there.
                let removed = removal_seq(&events, key).is_some();
                prop_assert!(removed || store.issue(&store.id_of(key)).unwrap().is_some(), "{key} lost with its epic");
            }
            prop_assert!(
                events
                    .iter()
                    .filter(|e| e.seq > deleted.seq && e.seq < until)
                    .all(|e| e.payload["id"].as_str() != Some(id)
                        && e.payload["epic_id"].as_str() != Some(id)
                        && e.payload["epic"]["to"].as_str() != Some(id)),
                "{id} has an event after its delete"
            );
        }
    }

    /// Law 17. A restore brings back what its delete took, as it was, less
    /// what the store no longer allows, and only once per delete.
    #[test]
    fn law_17_restore(steps in steps()) {
        let mut failure: Option<String> = None;
        let store = run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = restore_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        // Restores are rare in the steps, and so is a text that names an issue:
        // every issue left is named in another one, goes and comes back.
        let world = store.snapshot().unwrap();
        let now = clock_after(&steps);
        for Issue { key, project_id, .. } in &world.issues {
            let id = IssueId::new(project_id, key);
            let run_as = |member: &str, command: Command| {
                let actor = Actor::Member(member.into());
                store.transact(&mut |tx| apply_here(tx, &actor, &command, now))
            };
            let naming = IssueDraft {
                project_id: project_id.clone(),
                title: "Names it".into(),
                description: Some(format!("See {key}")),
                ..IssueDraft::default()
            };
            // Nobody may when it is in the personal project of who left.
            let Some(member) = world.members.iter().find(|m| {
                run_as(&m.id, Command::CreateIssue(naming.clone())).is_ok()
            }) else { continue };
            let rows = || (
                store.comments(&id).unwrap(),
                store.issue_requests(&id).unwrap(),
                store.issue_mentions(&id).unwrap(),
            );
            let had = rows();
            for command in [
                Command::DeleteIssue { key: key.clone() },
                Command::RestoreIssue { key: key.clone() },
            ] {
                run_as(&member.id, command).unwrap();
            }
            prop_assert_eq!(rows(), had);
        }
    }

    /// Law 19. Archiving an epic changes the epic only: its issues keep it and
    /// get no events. An issue is put into an archived epic by nobody, though
    /// the ones already in it stay, and leaving it is always allowed.
    #[test]
    fn law_19_archived_epics(steps in steps()) {
        let mut failure: Option<String> = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = archive_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 21. Attachments: a file belongs to an issue that exists and is on at
    /// most one comment of that issue; the set of files changes only by what
    /// the step's events say (added, removed, restored, taken by a delete,
    /// brought back by a restore); a comment takes the files it names or is
    /// refused whole. Who may read them is laws 15 and 18, and replay is law 1.
    #[test]
    fn law_21_attachments(steps in steps()) {
        let mut failure: Option<String> = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = attachment_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 23. Replies: a comment may answer one earlier comment of its own
    /// issue; one that names any other comment is refused whole (law 3). The
    /// reply keeps that comment's id and author.
    #[test]
    fn law_23_replies(steps in steps()) {
        let mut failure: Option<String> = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = reply_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 25. Inbox: a member's marks reach no one else; a row shows while its
    /// newest notification is newer than the archive mark, unread while newer
    /// than the read mark; a new notification brings an archived row back unread.
    #[test]
    fn law_25_inbox(steps in steps()) {
        let mut failure: Option<String> = None;
        let store = run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = inbox_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
        for marked in log(&store).iter().filter(|e| e.kind == events::INBOX_MARKED) {
            for m in marked.payload["marks"].as_array().unwrap() {
                for field in ["read_through", "archived_through"] {
                    let seq = m[field].as_i64().unwrap();
                    prop_assert!((0..marked.seq).contains(&seq), "{field} {seq} in {marked:?}");
                }
            }
        }
        for member in store.members().unwrap() {
            let (streamed, _) = store.events_after_for(&member.id, 0, ALL).unwrap();
            let fed = store.feed(&member.id, 0, ALL).unwrap().events;
            for e in streamed.iter().chain(&fed) {
                prop_assert!(
                    e.kind != events::INBOX_MARKED || e.actor == member.id,
                    "{}'s marks reached {}", e.actor, member.id
                );
            }
            prop_assert!(fed.iter().all(|e| e.kind != events::INBOX_MARKED), "marks in a feed");
        }

        // Whatever came before, archiving a row and then being mentioned on
        // its issue by someone else brings it back, unread, with one notification.
        let now = clock_after(&steps);
        let world = world_of(&store);
        let live: Vec<&Member> = world.members.iter().filter(|m| m.revoked_at.is_none()).collect();
        for human in live.iter().filter(|m| m.kind == Kind::Human) {
            for issue in world.issues.iter().filter(|i| may_see_issue(&world, &human.id, &i.key)) {
                let Some(other) = live
                    .iter()
                    .find(|m| m.id != human.id && may_see_issue(&world, &m.id, &issue.key))
                else {
                    continue;
                };
                let head = log(&store).last().map_or(0, |e| e.seq);
                let mark = InboxMark::asked(&issue.key, head, head);
                let archive = Command::MarkInbox { marks: vec![mark] };
                let as_human = Actor::Member(human.id.clone());
                store.transact(&mut |tx| apply_here(tx, &as_human, &archive, now)).unwrap();
                prop_assert!(store.inbox(&human.id).unwrap().iter().all(|r| r.issue_key != issue.key));
                let mention = Command::CreateComment {
                    issue_key: issue.key.clone(),
                    body: format!("@{{{}}}", human.id),
                    attachments: vec![],
                    reply_to: None,
                };
                let as_other = Actor::Member(other.id.clone());
                let told = store.transact(&mut |tx| apply_here(tx, &as_other, &mention, now)).unwrap();
                let rows = store.inbox(&human.id).unwrap();
                let row = rows.iter().find(|r| r.issue_key == issue.key);
                prop_assert_eq!(
                    row.map(|r| (r.latest.seq, r.count, r.unread)),
                    Some((told[0].seq, 1, true)),
                    "{} archived by {}", issue.key, human.id
                );
            }
        }
    }

    /// Law 28. Pushes: a push reaches a human only for what their Inbox or
    /// Needs you shows, one per issue; quiet hours hold it and never drop it;
    /// once nothing is open on the issue, the last push there is a clear. A
    /// stream that opens is told what is up, and shown again only that. Where
    /// no quiet hours hold, what is up says what is open, and no silent show
    /// repeats it.
    #[test]
    fn law_28_pushes(steps in push_steps()) {
        let mut pushes = Pushes::default();
        let mut failure: Option<String> = None;
        let store = run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = pushes.pass(store, o.now) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
        // At noon on a weekday no quiet hours hold: whatever they held and is
        // still open shows now.
        let noon = jiff::civil::date(1970, 1, 1)
            .at(12, 0, 0, 0)
            .in_tz(DEFAULT_TZ)
            .unwrap()
            .timestamp()
            .as_millisecond();
        prop_assert!(clock_after(&steps) < noon);
        let released = pushes.pass(&store, noon);
        prop_assert!(released.is_ok(), "{} at noon", released.unwrap_err());
    }

    /// Law 22. Waiting: a move into Waiting carries its note as a comment by the
    /// mover, in the same decision; no other move carries a comment; a refused
    /// move leaves none.
    #[test]
    fn law_22_waiting_carries_its_note(steps in steps()) {
        let mut failure: Option<String> = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                if let Err(why) = waiting_violation(store, o) {
                    failure = Some(format!("{why} after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
    }

    /// Law 15. Personal projects: every member has one, nobody deletes it, and
    /// nothing in it reaches another human: not in the stream, the feed or the
    /// snapshot. No other human is ever assigned or asked in it. Which agents
    /// see it is law 18.
    #[test]
    fn law_15_personal_projects(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let world = world_of(&store);
        let events = log(&store);

        for member in &world.members {
            let owned = world.projects.iter().filter(|p| p.owner_id.as_deref() == Some(&member.id)).count();
            prop_assert_eq!(owned, 1, "{} has {} personal projects", member.name, owned);
        }
        for project in world.projects.iter().filter(|p| p.owner_id.is_some()) {
            prop_assert!(project.icon.is_none(), "personal project {} has an icon", project.key);
            prop_assert!(
                !events.iter().any(|e| e.kind == events::PROJECT_DELETED && e.payload["id"] == project.id.as_str()),
                "personal project {} was deleted", project.key
            );
            let other_human = |id: &str| {
                project.owner_id.as_deref() != Some(id)
                    && world.members.iter().any(|m| m.id == id && m.kind == Kind::Human)
            };
            for issue in world.issues.iter().filter(|i| i.project_id == project.id) {
                prop_assert!(!issue.assignee_id.as_deref().is_some_and(other_human), "{} is assigned to another human", issue.key);
            }
            for request in &world.requests {
                // One already answered or withdrawn can have moved in with
                // its issue (law 37): it asks nothing of anyone.
                if request.state == RequestState::Pending
                    && issue(&world, &request.issue_key).is_some_and(|i| i.project_id == project.id)
                {
                    prop_assert!(!other_human(&request.to), "{} asks another human", request.issue_key);
                }
            }
            for member in world.members.iter().filter(|m| other_human(&m.id)) {
                prop_assert_eq!(traces(&store, &member.id, &project.id, &project.key), Vec::<String>::new());
            }
        }
        // The same members see the same, whichever way the state is read.
        let live: Vec<_> = world.members.iter().map(|m| store.snapshot_for(&m.id).unwrap()).collect();
        store.rebuild_projections().unwrap();
        let rebuilt: Vec<_> = world.members.iter().map(|m| store.snapshot_for(&m.id).unwrap()).collect();
        prop_assert_eq!(serde_json::to_value(&live).unwrap(), serde_json::to_value(&rebuilt).unwrap());
    }

    /// Law 18. Agent access: a project is open to every agent or to the agents
    /// it lists, as the log says so. To any other agent nothing of the project
    /// reaches it: not in the stream, the feed or the snapshot, what it read
    /// before included, except that it was taken out. No active agent the
    /// project is closed to is assigned, asked or holds a claim in it. The
    /// humans of the workspace see every shared project, whatever its agents.
    #[test]
    fn law_18_agent_access(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let world = world_of(&store);
        let events = log(&store);
        let model = Projects::of(&events);

        for project in &world.projects {
            let closed = model.closed.get(project.id.as_str());
            prop_assert_eq!(project.agent_access == AgentAccess::Selected, closed.is_some(), "the mode of {}", &project.key);
            let listed: BTreeSet<&str> = project.agents.iter().map(String::as_str).collect();
            prop_assert_eq!(listed, closed.cloned().unwrap_or_default(), "the agents of {}", &project.key);
            let shut_out = |id: &str| {
                world.members.iter().any(|m| m.id == id && m.kind == Kind::Agent && m.revoked_at.is_none())
                    && !model.sees_project(id, &project.id)
            };
            for issue in world.issues.iter().filter(|i| i.project_id == project.id) {
                prop_assert!(!issue.assignee_id.as_deref().is_some_and(shut_out), "{} is assigned to an agent shut out", issue.key);
                prop_assert!(!issue.claim.as_ref().is_some_and(|c| shut_out(&c.member)), "{} is claimed by an agent shut out", issue.key);
            }
            for request in &world.requests {
                if issue(&world, &request.issue_key).is_some_and(|i| i.project_id == project.id) {
                    prop_assert!(!shut_out(&request.to), "{} asks an agent shut out", request.issue_key);
                }
            }
            if project.owner_id.is_none() {
                for human in world.members.iter().filter(|m| m.kind == Kind::Human) {
                    let seen = store.snapshot_for(&human.id).unwrap();
                    prop_assert_eq!(
                        seen.projects.iter().any(|p| p.id == project.id),
                        model.here.contains(human.id.as_str()),
                        "{} and {}", &human.name, &project.key
                    );
                }
            }
        }
        // Every project ever made, deleted ones included.
        for (key, id) in &model.ids {
            for agent in world.members.iter().filter(|m| m.kind == Kind::Agent) {
                if !model.sees_project(&agent.id, id) {
                    prop_assert_eq!(traces(&store, &agent.id, id, key), Vec::<String>::new(), "{} reads {}", &agent.name, key);
                }
            }
        }
    }

    /// Law 11. Keys: an issue key is `<project key>-<n>`, numbers run 1, 2, 3...
    /// per project in creation order, no key is ever reused, and the project
    /// key never changes.
    #[test]
    fn law_11_keys(steps in steps()) {
        let mut failure = None;
        let store = run(&steps, |store, o| {
            if failure.is_some() { return; }
            let world = world_of(store);
            for before in &o.world_before.issues {
                let deleted = o.events().iter().any(|e| {
                    (e.kind == events::ISSUE_DELETED && e.issue_key.as_deref() == Some(&before.key))
                        || (e.kind == events::PROJECT_DELETED
                            && e.payload["id"].as_str() == Some(before.project_id.as_str()))
                });
                if !deleted
                    && issue(&world, &before.key).map(|i| (&i.project_id, i.number))
                        != Some((&before.project_id, before.number))
                {
                    failure = Some(format!("{} moved or vanished after {:?}", before.key, o.step));
                }
            }
            for before in &o.world_before.projects {
                let deleted = o.events().iter().any(|e| {
                    e.kind == events::PROJECT_DELETED
                        && e.payload["id"].as_str() == Some(before.id.as_str())
                });
                let now = world.projects.iter().find(|p| p.id == before.id);
                if !deleted && now.map(|p| &p.key) != Some(&before.key) {
                    failure = Some(format!("project key changed after {:?}", o.step));
                }
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());

        let world = world_of(&store);
        let mut events = log(&store);
        // A key is of its workspace: an invitee's own one may use it again.
        let here = store.workspaces().unwrap().remove(0).id;
        events.retain(|e| e.workspace_id.as_ref().is_none_or(|w| *w == here));
        let mut seen = BTreeSet::new();
        let mut project_keys = BTreeSet::new();
        for made in events.iter().filter(|e| e.kind == events::PROJECT_CREATED) {
            let (id, project_key) = (
                made.payload["id"].as_str().unwrap(),
                made.payload["key"].as_str().unwrap(),
            );
            prop_assert!(project_keys.insert(project_key), "project key {project_key} reused");
            // An issue moved in takes the next number too (law 37).
            let created: Vec<&Event> = events
                .iter()
                .filter(|e| match e.kind.as_str() {
                    events::ISSUE_CREATED => e.payload["project_id"].as_str() == Some(id),
                    events::ISSUE_MOVED => e.payload["issue"]["project_id"].as_str() == Some(id),
                    _ => false,
                })
                .collect();
            for (n, event) in created.iter().enumerate() {
                let key = event.issue_key.clone().unwrap();
                prop_assert_eq!(&key, &format!("{project_key}-{}", n + 1));
                prop_assert!(seen.insert(key), "key reused");
            }
            if let Some(project) = world.projects.iter().find(|p| p.id == id) {
                prop_assert_eq!(project.next_number, created.len() as i64 + 1);
            }
        }
        prop_assert_eq!(seen.len(), world.issues.len() + deleted_keys(&events).len());
        for event in events.iter().filter(|e| e.kind == events::PROJECT_UPDATED) {
            prop_assert!(event.payload.get("key").is_none());
        }
    }
}

/// One description edit: who, how long after the last, who it mentions, and
/// whether the server ticks right after.
fn edit() -> impl Strategy<Value = (usize, i64, Vec<usize>, bool)> {
    (
        index(),
        prop_oneof![1_000..30_000i64, 55_000..65_000i64, 100_000..400_000i64],
        prop::collection::vec(index(), 0..3),
        any::<bool>(),
    )
}

/// For each settled description event, the members its run added, worked out
/// from the saves alone: the ids in the last text of the run that the first
/// text of the run did not have, bar the editor.
fn added_by_run(events: &[Event]) -> BTreeMap<i64, BTreeSet<String>> {
    let ids = |text: &str| -> Vec<String> {
        text.split("@{")
            .skip(1)
            .filter_map(|r| r.split('}').next())
            .map(String::from)
            .collect()
    };
    let mut out = BTreeMap::new();
    for settled in events
        .iter()
        .filter(|e| e.kind == events::ISSUE_TEXT_SETTLED && e.payload["field"] == "description")
    {
        let through = settled.payload["through"].as_i64().unwrap();
        let mut run: Vec<&Event> = vec![];
        for e in events.iter().rev().filter(|e| {
            e.kind == events::ISSUE_UPDATED
                && e.issue_key == settled.issue_key
                && e.actor == settled.actor
                && e.seq <= through
                && e.payload.get("description").is_some()
        }) {
            let gap_ok = run
                .last()
                .is_none_or(|next| next.at - e.at <= zirkular::apply::SETTLE_MS);
            if run.is_empty() && e.seq != through {
                continue;
            }
            if !gap_ok {
                break;
            }
            run.push(e);
        }
        let (last, first) = (run.first().unwrap(), run.last().unwrap());
        let before = ids(first.payload["description"]["from"].as_str().unwrap_or(""));
        let after = ids(last.payload["description"]["to"].as_str().unwrap_or(""));
        let known: BTreeSet<&str> = events
            .iter()
            .filter(|e| e.kind == events::MEMBER_JOINED)
            .map(|e| e.payload["id"].as_str().unwrap())
            .collect();
        out.insert(
            settled.seq,
            after
                .into_iter()
                .filter(|m| {
                    !before.contains(m) && *m != settled.actor && known.contains(m.as_str())
                })
                .collect(),
        );
    }
    out
}

/// Events that are on an issue's history (or not) but never count as editing it.
fn is_not_an_edit(kind: &str) -> bool {
    matches!(
        kind,
        events::ISSUE_RANKED
            | events::ISSUE_CLAIMED
            | events::ISSUE_RELEASED
            | events::ISSUE_LINKED
            | events::ISSUE_UNLINKED
            | events::ISSUE_DELETED
            | events::ISSUE_RESTORED
    )
}

/// The keys of the issues the log has deleted, one by one or with their project.
/// The ids a kind of delete event names, in log order (`issue_key` for issues).
fn deleted_ids(events: &[Event], kind: &str) -> Vec<String> {
    events
        .iter()
        .filter(|e| e.kind == kind)
        .filter_map(|e| match kind {
            events::ISSUE_DELETED => e.issue_key.clone(),
            _ => e.payload["id"].as_str().map(String::from),
        })
        .collect()
}

/// Every issue ever created, folded from the log: `None` while it exists, or
/// the seq of the event that last removed it (its own delete or its
/// project's). A restore, of the issue or of its project, brings it back.
fn removals(events: &[Event]) -> BTreeMap<String, Option<i64>> {
    let mut project_of: BTreeMap<String, String> = BTreeMap::new();
    let mut state: BTreeMap<String, Option<i64>> = BTreeMap::new();
    for e in events {
        match e.kind.as_str() {
            events::ISSUE_CREATED => {
                let key = e.issue_key.clone().unwrap();
                let project = e.payload["project_id"].as_str().unwrap().to_string();
                project_of.insert(key.clone(), project);
                state.insert(key, None);
            }
            events::ISSUE_DELETED => {
                state.insert(e.issue_key.clone().unwrap(), Some(e.seq));
            }
            events::ISSUE_RESTORED => {
                state.insert(e.issue_key.clone().unwrap(), None);
            }
            events::PROJECT_DELETED => {
                let id = e.payload["id"].as_str();
                for (key, removed) in state.iter_mut() {
                    if removed.is_none() && project_of.get(key).map(String::as_str) == id {
                        *removed = Some(e.seq);
                    }
                }
            }
            events::PROJECT_RESTORED => {
                for slice in e.payload["issues"].as_array().into_iter().flatten() {
                    let key = slice["issue"]["key"].as_str().unwrap().to_string();
                    state.insert(key, None);
                }
            }
            _ => {}
        }
    }
    state
}

/// The issues the log leaves deleted.
fn deleted_keys(events: &[Event]) -> BTreeSet<String> {
    removals(events)
        .into_iter()
        .filter_map(|(key, removed)| removed.map(|_| key))
        .collect()
}

/// The seq at which the log last removed an issue that stays removed.
fn removal_seq(events: &[Event], key: &str) -> Option<i64> {
    removals(events).get(key).copied().flatten()
}

/// The next event after `after` that restores what `kind`'s `id` names.
fn restored_after(events: &[Event], kind: &str, id: &str, after: i64) -> Option<i64> {
    events
        .iter()
        .find(|e| e.seq > after && e.kind == kind && e.payload["id"].as_str() == Some(id))
        .map(|e| e.seq)
}

/// The JSON of rows read back, with the `seq` the restore event keeps beside each.
fn without_seq(rows: &serde_json::Value) -> serde_json::Value {
    let mut rows = rows.clone();
    for row in rows.as_array_mut().into_iter().flatten() {
        row.as_object_mut().unwrap().remove("seq");
    }
    rows
}

/// Whether a restored issue (`now`) is its deleted slice (`was`) as it was,
/// less what `world` (the store just before the restore) no longer allows.
/// `alone` is an issue restored on its own; otherwise its project came back
/// with it, epics and all.
fn came_back_as_it_was(
    world: &Snapshot,
    was: &serde_json::Value,
    now: &serde_json::Value,
    alone: bool,
) -> Result<(), String> {
    let (old, new) = (&was["issue"], &now["issue"]);
    let key = old["key"].as_str().unwrap_or_default();
    for (field, value) in old.as_object().into_iter().flatten() {
        if !["claim", "epic_id", "assignee_id", "rank"].contains(&field.as_str())
            && new[field] != *value
        {
            return Err(format!(
                "{key} came back with another {field}: {} for {value}",
                new[field]
            ));
        }
    }
    if !new["claim"].is_null() {
        return Err(format!("{key} came back claimed"));
    }
    let project_id = old["project_id"].as_str().unwrap_or_default();
    let project = world.projects.iter().find(|p| p.id == project_id);
    if new["epic_id"] != old["epic_id"] {
        let epic_there = world
            .epics
            .iter()
            .any(|e| Some(e.id.as_str()) == old["epic_id"].as_str() && e.project_id == project_id);
        if !alone || !new["epic_id"].is_null() || epic_there {
            return Err(format!("{key} lost its epic {}", old["epic_id"]));
        }
    }
    if new["assignee_id"] != old["assignee_id"] {
        let id = old["assignee_id"].as_str().unwrap_or_default();
        let active = world
            .members
            .iter()
            .any(|m| m.id == id && m.revoked_at.is_none());
        let sees = project.is_none_or(|p| may_see_project(world, id, p));
        if !new["assignee_id"].is_null() || (active && sees) {
            return Err(format!("{key} lost its assignee {id}"));
        }
    }
    if new["rank"] != old["rank"] {
        let status = old["status"].as_str().unwrap_or_default();
        let lane: Vec<&str> = world
            .issues
            .iter()
            .filter(|i| {
                i.project_id == project_id && serde_json::to_value(i.status).unwrap() == status
            })
            .map(|i| i.rank.as_str())
            .collect();
        let rank = new["rank"].as_str().unwrap_or_default();
        let taken = lane.contains(&old["rank"].as_str().unwrap_or_default());
        if !alone || !taken || lane.iter().any(|other| *other <= rank) {
            return Err(format!(
                "{key} came back at {rank}, not first in its column"
            ));
        }
    }
    for rows in ["comments", "requests"] {
        if now[rows] != was[rows] {
            return Err(format!("{key} came back with other {rows}"));
        }
    }
    for rows in ["links", "mentions"] {
        let had = was[rows].as_array().cloned().unwrap_or_default();
        if now[rows]
            .as_array()
            .into_iter()
            .flatten()
            .any(|row| !had.contains(row))
        {
            return Err(format!("{key} came back with {rows} it never had"));
        }
    }
    Ok(())
}

/// The first way a step broke law 27, if any.
fn held_action_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let before = &o.extras_before().3;
    let held_on = |id: &str| {
        before
            .iter()
            .find(|a| a.kind == HELD_ANSWER && a.target == id)
    };
    // An answer on its way is not answered over, held or not.
    if let Command::HoldAnswer { id, .. } | Command::AnswerRequest { id, .. } = &o.command {
        if o.result.is_ok() && held_on(id).is_some() {
            return Err(format!("{id} was answered again while an answer was held"));
        }
    }
    // A pass that fails after writing leaves no trace: with every held row
    // due, one is run and aborted, and the log and the queue are as before.
    let queued = store.queued_actions().unwrap();
    if let Some(last) = queued.iter().map(|a| a.due_at).max() {
        let at = last.max(o.now);
        let untouched = state(store);
        let mut inside = None;
        let aborted = store.transact(&mut |tx| {
            let events = apply_here(tx, &Actor::System, &Command::ApplyDueActions, at);
            inside = Some((events, tx.due_actions(i64::MAX)));
            Err(Error::Internal("abort after writing".into()))
        });
        match (&aborted, &inside) {
            (Err(Error::Internal(_)), Some((Ok(_), Ok(left)))) if left.is_empty() => {}
            _ => {
                return Err(format!(
                    "an aborted pass at {at} gave {aborted:?}, {inside:?}"
                ))
            }
        }
        if state(store) != untouched {
            return Err(format!("an aborted pass at {at} left a trace"));
        }
    }
    let Ok(written) = &o.result else {
        return Ok(());
    };
    let after = store.queued_actions().unwrap();
    // Nothing but the queue changed: no event, so nothing in any stream or
    // feed, and no projection, Inbox, code or access.
    let only_the_queue_changed = || {
        let extras_now = extras(store);
        let extras_before = o.extras_before();
        log(store) == o.log_before
            && world_of(store) == *o.world_before
            && (&extras_now.0, &extras_now.1, &extras_now.2, &extras_now.4)
                == (
                    &extras_before.0,
                    &extras_before.1,
                    &extras_before.2,
                    &extras_before.4,
                )
    };
    match &o.command {
        Command::HoldAnswer { id, answer } => {
            if !written.is_empty() {
                return Err(format!("holding {id} wrote {written:?}"));
            }
            if !only_the_queue_changed() {
                return Err(format!("holding {id} changed more than the queue"));
            }
            let added: Vec<&PendingAction> = after.iter().filter(|a| !before.contains(a)).collect();
            let Actor::Member(by) = &o.actor else {
                return Err(format!("{:?} held an answer", o.actor));
            };
            let one = match added.as_slice() {
                [one] => one,
                _ => return Err(format!("holding {id} queued {added:?}")),
            };
            if one.kind != HELD_ANSWER
                || &one.target != id
                || &one.actor != by
                || (one.queued_at, one.due_at) != (o.now, o.now + HOLD_MS)
            {
                return Err(format!("holding {id} by {by} at {} queued {one:?}", o.now));
            }
            if after.len() != before.len() + 1 {
                return Err(format!(
                    "holding {id} also took a row: {before:?} -> {after:?}"
                ));
            }
            // It queues the answer as it will be written: the submitted draft,
            // fitted to the request (labels filled), and nothing else.
            let asked = o.world_before.requests.iter().find(|r| &r.id == id);
            let fitted = asked.and_then(|r| decision::fitted_answer(&r.blocks, answer).ok());
            let fitted = fitted.map(|a| serde_json::to_value(a).unwrap());
            if fitted.as_ref() != Some(&one.action) || !asked.is_some_and(|r| fits(r, &one.action))
            {
                return Err(format!(
                    "holding {answer:?} on {id} queued {:?}, not {fitted:?}",
                    one.action
                ));
            }
            // Only its human takes it back: everyone else is refused (tried,
            // then rolled back).
            let others = o
                .world_before
                .members
                .iter()
                .map(|m| Actor::Member(m.id.clone()))
                .chain([Actor::System])
                .filter(|other| other != &o.actor);
            for other in others {
                let mut tried = None;
                let _ = store.transact(&mut |tx| {
                    let reopen = Command::ReopenRequest { id: id.clone() };
                    tried = Some(apply_here(tx, &other, &reopen, o.now));
                    Err(Error::Internal("roll back".into()))
                });
                match tried {
                    Some(Err(
                        Error::Forbidden(_)
                        | Error::HumanOnly
                        | Error::NotFound(_)
                        | Error::Unauthenticated(_),
                    )) => {}
                    other_result => {
                        return Err(format!(
                            "{other:?} taking back {by}'s answer on {id}: {other_result:?}"
                        ))
                    }
                }
            }
        }
        Command::ReopenRequest { id } => {
            // Taking a held answer back drops its row and nothing else.
            let Some(taken) = held_on(id) else {
                return Ok(());
            };
            let left: Vec<&PendingAction> = before.iter().filter(|a| *a != taken).collect();
            if !written.is_empty()
                || after.iter().collect::<Vec<_>>() != left
                || !only_the_queue_changed()
            {
                return Err(format!(
                    "taking back {taken:?} wrote {written:?} and left {after:?}"
                ));
            }
        }
        Command::ApplyDueActions => {
            let (due, future): (Vec<&PendingAction>, Vec<&PendingAction>) =
                before.iter().partition(|a| a.due_at <= o.now);
            if after.iter().collect::<Vec<_>>() != future {
                return Err(format!(
                    "a pass at {} left {after:?}, not the rows still to come {future:?}",
                    o.now
                ));
            }
            let live = |id: &str| {
                o.world_before
                    .members
                    .iter()
                    .any(|m| m.id == id && m.revoked_at.is_none())
            };
            let fitting: Vec<&PendingAction> = due
                .iter()
                .copied()
                .filter(|a| {
                    o.world_before.requests.iter().any(|r| {
                        r.id == a.target
                            && r.state == RequestState::Pending
                            && r.to == a.actor
                            && live(&a.actor)
                            && fits(r, &a.action)
                    })
                })
                .collect();
            if written.len() != fitting.len() {
                return Err(format!(
                    "a pass at {} wrote {written:?} for the due answers that still fit {fitting:?} (due: {due:?})",
                    o.now
                ));
            }
            for (event, action) in written.iter().zip(&fitting) {
                // The answer written is exactly the one that was queued.
                let mut said = event.payload.clone();
                if let Some(said) = said.as_object_mut() {
                    said.remove("id");
                }
                if event.kind != events::REQUEST_ANSWERED
                    || event.payload["id"] != action.target.as_str()
                    || event.actor != action.actor
                    || event.at != o.now
                    || said != action.action
                {
                    return Err(format!("{action:?} applied as {event:?}"));
                }
            }
            // Giving it again at once changes nothing (tried, then rolled back).
            let mut again = None;
            let _ = store.transact(&mut |tx| {
                let events = apply_here(tx, &Actor::System, &Command::ApplyDueActions, o.now);
                again = Some((events, tx.due_actions(i64::MAX)));
                Err(Error::Internal("roll back".into()))
            });
            match again {
                Some((Ok(events), Ok(left))) if events.is_empty() && left == after => {}
                other => return Err(format!("a second pass at {} gave {other:?}", o.now)),
            }
        }
        _ => {}
    }
    Ok(())
}

/// The first way a step's restores broke law 17, if any.
fn restore_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let last = |kinds: [&str; 2], matches: &dyn Fn(&Event) -> bool| {
        o.log_before
            .iter()
            .rev()
            .find(|e| kinds.contains(&e.kind.as_str()) && matches(e))
            .filter(|e| e.kind == kinds[0])
            .cloned()
    };
    let world = world_of(store);
    for event in o.events() {
        match event.kind.as_str() {
            events::ISSUE_RESTORED => {
                let key = event.issue_key.as_deref().unwrap();
                let about = |e: &Event| e.issue_key.as_deref() == Some(key);
                let deleted = last([events::ISSUE_DELETED, events::ISSUE_RESTORED], &about)
                    .ok_or(format!("{key} restored without a delete to undo"))?;
                if issue(o.world_before, key).is_some() {
                    return Err(format!("{key} restored while it exists"));
                }
                came_back_as_it_was(
                    o.world_before,
                    &deleted.payload["slice"],
                    &event.payload,
                    true,
                )?;
                let shown = serde_json::to_value(store.issue(&store.id_of(key)).unwrap()).unwrap();
                if shown != event.payload["issue"] {
                    return Err(format!(
                        "{key} reads {shown}, restored as {}",
                        event.payload["issue"]
                    ));
                }
                let comments =
                    serde_json::to_value(store.comments(&store.id_of(key)).unwrap()).unwrap();
                let requests =
                    serde_json::to_value(store.issue_requests(&store.id_of(key)).unwrap()).unwrap();
                if comments != without_seq(&event.payload["comments"])
                    || requests != without_seq(&event.payload["requests"])
                {
                    return Err(format!(
                        "{key} reads other comments or requests than restored"
                    ));
                }
            }
            events::PROJECT_RESTORED => {
                let id = event.payload["id"].as_str().unwrap();
                let about = |e: &Event| e.payload["id"].as_str() == Some(id);
                let deleted = last([events::PROJECT_DELETED, events::PROJECT_RESTORED], &about)
                    .ok_or(format!("{id} restored without a delete to undo"))?;
                let contents = &deleted.payload["contents"];
                if contents["project"] != event.payload["project"]
                    || contents["epics"] != event.payload["epics"]
                {
                    return Err(format!("{id} came back other than it was"));
                }
                let had = contents["issues"].as_array().cloned().unwrap_or_default();
                let back = event.payload["issues"]
                    .as_array()
                    .cloned()
                    .unwrap_or_default();
                if had.len() != back.len() {
                    return Err(format!(
                        "{id} came back with {} issues of {}",
                        back.len(),
                        had.len()
                    ));
                }
                for (was, now) in had.iter().zip(&back) {
                    came_back_as_it_was(o.world_before, was, now, false)?;
                    let key = now["issue"]["key"].as_str().unwrap();
                    if issue(&world, key).is_none() {
                        return Err(format!("{key} not back with its project"));
                    }
                }
                if world.projects.iter().all(|p| p.id != id) {
                    return Err(format!("{id} not back"));
                }
            }
            events::EPIC_RESTORED => {
                let id = event.payload["id"].as_str().unwrap();
                let about = |e: &Event| e.payload["id"].as_str() == Some(id);
                let deleted = last([events::EPIC_DELETED, events::EPIC_RESTORED], &about)
                    .ok_or(format!("{id} restored without a delete to undo"))?;
                for field in [
                    "project_id",
                    "name",
                    "description",
                    "created_at",
                    "archived",
                ] {
                    if event.payload[field] != deleted.payload[field] {
                        return Err(format!("{id} came back with another {field}"));
                    }
                }
                let project_id = deleted.payload["project_id"].as_str();
                let rejoined: BTreeSet<&str> = o
                    .events()
                    .iter()
                    .filter(|e| {
                        e.kind == events::ISSUE_UPDATED
                            && e.payload["epic"]["to"].as_str() == Some(id)
                    })
                    .filter_map(|e| e.issue_key.as_deref())
                    .collect();
                let expected: BTreeSet<&str> = deleted.payload["keys"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter_map(|k| k.as_str())
                    .filter(|k| {
                        issue(o.world_before, k).is_some_and(|i| {
                            i.epic_id.is_none() && Some(i.project_id.as_str()) == project_id
                        })
                    })
                    .collect();
                if rejoined != expected {
                    return Err(format!("{id} took back {rejoined:?}, not {expected:?}"));
                }
            }
            _ => {}
        }
    }
    Ok(())
}

/// Whether the event notifies the member: a comment by someone else that
/// answers or mentions them, or a description someone else settled naming them.
fn notifies(e: &Event, member: &str) -> bool {
    let named = |field: &str| {
        e.payload[field]
            .as_array()
            .is_some_and(|ids| ids.iter().any(|id| id == member))
    };
    e.actor != member
        && match e.kind.as_str() {
            events::COMMENT_CREATED => e.payload["reply_to_author"] == member || named("mentions"),
            events::ISSUE_TEXT_SETTLED => e.payload["field"] == "description" && named("mentions"),
            _ => false,
        }
}

/// A member's Inbox by law 25, worked out from the log: (issue, newest
/// notification, notifications since the archive mark, unread), newest first.
fn inbox_model(world: &Snapshot, log: &[Event], member: &str) -> Vec<(String, i64, usize, bool)> {
    let mut marks: BTreeMap<String, (i64, i64)> = BTreeMap::new();
    for e in log
        .iter()
        .filter(|e| e.kind == events::INBOX_MARKED && e.actor == member)
    {
        for m in e.payload["marks"].as_array().unwrap() {
            let seq = |field: &str| m[field].as_i64().unwrap();
            marks.insert(
                m["issue_key"].as_str().unwrap().into(),
                (seq("read_through"), seq("archived_through")),
            );
        }
    }
    let mut notified: BTreeMap<String, Vec<i64>> = BTreeMap::new();
    for e in log.iter().filter(|e| notifies(e, member)) {
        let key = e.issue_key.clone().unwrap();
        if may_see_issue(world, member, &key) {
            notified.entry(key).or_default().push(e.seq);
        }
    }
    let mut rows: Vec<_> = notified
        .into_iter()
        .filter_map(|(key, seqs)| {
            let (read, archived) = marks.get(&key).copied().unwrap_or((0, 0));
            let since: Vec<i64> = seqs.into_iter().filter(|s| *s > archived).collect();
            let newest = *since.last()?;
            Some((key, newest, since.len(), newest > read))
        })
        .collect();
    rows.sort_by_key(|row| std::cmp::Reverse(row.1));
    rows
}

/// Law 25, for one step: every Inbox is what the law gives, and a
/// notification the step wrote put its row on top of that Inbox, unread.
fn inbox_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let log = log(store);
    let world = world_of(store);
    for member in &world.members {
        let rows: Vec<(String, i64, usize, bool)> = store
            .inbox(&member.id)
            .unwrap()
            .into_iter()
            .map(|r| (r.issue_key, r.latest.seq, r.count, r.unread))
            .collect();
        let law = inbox_model(&world, &log, &member.id);
        if rows != law {
            return Err(format!(
                "{}'s Inbox is {rows:?}, law 25 gives {law:?}",
                member.id
            ));
        }
        for e in o.events().iter().filter(|e| notifies(e, &member.id)) {
            let key = e.issue_key.as_deref().unwrap();
            let back = rows
                .iter()
                .any(|(k, seq, _, unread)| k == key && *seq == e.seq && *unread);
            if may_see_issue(&world, &member.id, key) && !back {
                return Err(format!(
                    "{} did not bring {key} back unread for {}",
                    e.kind, member.id
                ));
            }
        }
    }
    Ok(())
}

/// The setting that lets a kind of open item push.
#[derive(Debug, Clone, Copy, PartialEq)]
enum Toggle {
    Requests,
    Mentions,
    Replies,
}

impl Toggle {
    fn on(self, settings: &NotificationSettings) -> bool {
        match self {
            Toggle::Requests => settings.requests,
            Toggle::Mentions => settings.mentions,
            Toggle::Replies => settings.replies,
        }
    }
}

/// Something a human has open on an issue: the event that opened it, who
/// did, and the setting that lets it push.
#[derive(Debug, Clone, PartialEq)]
struct Opened {
    seq: i64,
    by: String,
    toggle: Toggle,
    /// The request, when it is one: a tap on the push opens it.
    request: Option<String>,
}

/// What a human has open on each issue they may see, by law 28: the requests
/// to them still pending, which Needs you shows, and the notifications their
/// Inbox shows unread (newer than both its marks), oldest first.
fn open_model(world: &Snapshot, log: &[Event], member: &str) -> BTreeMap<String, Vec<Opened>> {
    let mut marks: BTreeMap<&str, i64> = BTreeMap::new();
    for e in log
        .iter()
        .filter(|e| e.kind == events::INBOX_MARKED && e.actor == member)
    {
        for m in e.payload["marks"].as_array().unwrap() {
            let seq = |field: &str| m[field].as_i64().unwrap();
            marks.insert(
                m["issue_key"].as_str().unwrap(),
                seq("read_through").max(seq("archived_through")),
            );
        }
    }
    let mut open: BTreeMap<String, Vec<Opened>> = BTreeMap::new();
    for e in log.iter() {
        let opened = if notifies(e, member) {
            let key = e.issue_key.clone().unwrap();
            let toggle = if e.payload["reply_to_author"] == member {
                Toggle::Replies
            } else {
                Toggle::Mentions
            };
            (e.seq > marks.get(key.as_str()).copied().unwrap_or(0))
                .then(|| (key, e.actor.clone(), toggle, None))
        } else if e.kind == events::REQUEST_CREATED {
            world
                .requests
                .iter()
                .find(|r| e.payload["id"] == r.id.as_str())
                .filter(|r| r.to == member && r.state == RequestState::Pending)
                .map(|r| {
                    let id = Some(r.id.clone());
                    (r.issue_key.clone(), r.from.clone(), Toggle::Requests, id)
                })
        } else {
            None
        };
        if let Some((key, by, toggle, request)) = opened {
            if may_see_issue(world, member, &key) {
                open.entry(key).or_default().push(Opened {
                    seq: e.seq,
                    by,
                    toggle,
                    request,
                });
            }
        }
    }
    open
}

/// Law 28, followed pass by pass: the notifier read after every step, as the
/// server reads it, and what it sent held against what is open.
#[derive(Default)]
struct Pushes {
    /// The last event the passes have read.
    through: i64,
    /// Per human and issue, what came from someone else, is still open and
    /// wanted, and has not shown yet.
    due: BTreeMap<(String, String), BTreeSet<i64>>,
    /// The last message per human and issue.
    last: BTreeMap<(String, String), Message>,
    /// The newest item the last `show` per human and issue was for.
    shown: BTreeMap<(String, String), i64>,
    /// The kinds each human had switched on when the notifier last had a
    /// reason to look at the issue: switching one says nothing by itself.
    looked: BTreeMap<(String, String), [bool; 3]>,
}

impl Pushes {
    fn pass(&mut self, store: &SqliteStore, now: i64) -> Result<(), String> {
        let head = store.head_seq().unwrap();
        let mut sent = vec![];
        loop {
            sent.extend(notify::step(store, now).unwrap());
            if store.push_cursor().unwrap() == head {
                break;
            }
        }
        let log = log(store);
        let world = world_of(store);
        let humans: BTreeMap<&str, NotificationSettings> = world
            .members
            .iter()
            .filter(|m| m.kind == Kind::Human && m.revoked_at.is_none())
            .map(|m| (m.id.as_str(), store.notification_settings(&m.id).unwrap()))
            .collect();
        let open: BTreeMap<&str, BTreeMap<String, Vec<Opened>>> = humans
            .keys()
            .map(|id| (*id, open_model(&world, &log, id)))
            .collect();
        let wanted = |member: &str, issue: &str| -> Vec<Opened> {
            open[member]
                .get(issue)
                .into_iter()
                .flatten()
                .filter(|item| item.toggle.on(&humans[member]))
                .cloned()
                .collect()
        };

        for (member, issues) in &open {
            for issue in issues.keys() {
                let new = wanted(member, issue)
                    .into_iter()
                    .filter(|item| item.seq > self.through && item.by != *member);
                let pair = (member.to_string(), issue.clone());
                self.due.entry(pair).or_default().extend(new.map(|i| i.seq));
            }
        }
        for ((member, issue), seqs) in &mut self.due {
            let still: Vec<i64> = match humans.contains_key(member.as_str()) {
                true => wanted(member, issue).iter().map(|i| i.seq).collect(),
                false => vec![],
            };
            seqs.retain(|seq| still.contains(seq));
        }

        for out in &sent {
            let member = out.member.as_str();
            let issue = out.message.issue().key();
            let pair = (member.to_string(), issue.to_string());
            let Some(settings) = humans.get(member) else {
                // Who left has what was still up taken down, and nothing else.
                let up = matches!(self.last.get(&pair), Some(Message::Show(_)));
                if !up || !matches!(out.message, Message::Clear { .. }) {
                    return Err(format!(
                        "pushed {:?} to {member}, who gets none",
                        out.message
                    ));
                }
                self.last.insert(pair, out.message.clone());
                continue;
            };
            let items = wanted(member, issue);
            match &out.message {
                Message::Show(show) => {
                    if quiet::holds(&settings.quiet, now) {
                        return Err(format!("showed {issue} to {member} in their quiet hours"));
                    }
                    if show.count != items.len() || items.is_empty() {
                        return Err(format!(
                            "showed {issue} to {member} counting {}, with {items:?} open",
                            show.count
                        ));
                    }
                    let tap = match items.last().and_then(|i| i.request.clone()) {
                        Some(request) => Open::Request(request),
                        None => Open::Issue(issue.to_string()),
                    };
                    if show.open != tap {
                        return Err(format!(
                            "a tap on {issue} opens {:?} for {member}, with {items:?} open",
                            show.open
                        ));
                    }
                    if items.iter().all(|i| i.by == member) {
                        return Err(format!("showed {member} their own doing on {issue}"));
                    }
                    if !show.alert
                        && matches!(self.last.get(&pair), Some(Message::Show(up))
                            if (up.count, &up.workspace) == (show.count, &show.workspace))
                        && self.shown.get(&pair) == items.last().map(|i| &i.seq)
                    {
                        return Err(format!(
                            "showed {member} what is already up on {issue}, silently"
                        ));
                    }
                    self.due.remove(&pair);
                    self.shown
                        .insert(pair.clone(), items.last().map_or(0, |i| i.seq));
                }
                Message::Clear { .. } if !items.is_empty() => {
                    return Err(format!("cleared {issue} for {member} with {items:?} open"));
                }
                Message::Clear { .. } => {}
            }
            self.last.insert(pair, out.message.clone());
        }

        for ((member, issue), seqs) in self.due.iter().filter(|(_, s)| !s.is_empty()) {
            if !quiet::holds(&humans[member.as_str()].quiet, now) {
                return Err(format!("never showed {seqs:?} on {issue} to {member}"));
            }
        }
        for ((member, issue), message) in &self.last {
            let up = matches!(message, Message::Show(_));
            // An ended account has no device left to clear.
            let gone = match open.get(member.as_str()) {
                Some(o) => !o.contains_key(issue),
                None => store.member(member).unwrap().unwrap().revoked_at.is_none(),
            };
            if up && gone {
                return Err(format!("left {issue} up for {member} with nothing open"));
            }
        }
        self.says_what_is_open(&log, &humans, now, wanted)?;
        for (member, settings) in &humans {
            let held = quiet::holds(&settings.quiet, now);
            self.reopened(store, member, held, now, |issue| wanted(member, issue))?;
        }
        self.through = head;
        Ok(())
    }

    /// Where no quiet hours hold, every notification up says what is open:
    /// how many, which is newest and in which workspace. Two are left as they
    /// are: one with nothing left but the human's own doing, which no push
    /// shows, and one of a human who switched a kind since anything happened
    /// on its issue, which a switch alone does not update.
    fn says_what_is_open(
        &mut self,
        log: &[Event],
        humans: &BTreeMap<&str, NotificationSettings>,
        now: i64,
        wanted: impl Fn(&str, &str) -> Vec<Opened>,
    ) -> Result<(), String> {
        for ((member, issue), message) in &self.last {
            let (Message::Show(show), Some(settings)) = (message, humans.get(member.as_str()))
            else {
                continue;
            };
            let pair = (member.clone(), issue.clone());
            let switches = [settings.requests, settings.mentions, settings.replies];
            let happened = log.iter().filter(|e| e.seq > self.through).any(|e| {
                if e.kind == events::INBOX_MARKED {
                    let marks = e.payload["marks"].as_array().unwrap();
                    return e.actor == *member
                        && marks.iter().any(|m| m["issue_key"] == issue.as_str());
                }
                match &e.issue_key {
                    Some(key) => key == issue,
                    None => e.kind != events::NOTIFICATIONS_UPDATED,
                }
            });
            if happened || !self.looked.contains_key(&pair) {
                self.looked.insert(pair.clone(), switches);
            }
            let items = wanted(member, issue);
            let says = show.count == items.len()
                && show.workspace == FIRST_SLUG
                && self.shown.get(&pair) == items.last().map(|i| &i.seq);
            let own = items.iter().all(|i| i.by == *member);
            if says || own || self.looked[&pair] != switches {
                continue;
            }
            if !quiet::holds(&settings.quiet, now) {
                return Err(format!(
                    "left {issue} up for {member} saying {show:?}, with {items:?} open"
                ));
            }
        }
        Ok(())
    }

    /// What a stream opening now is told, against what the pushes left up:
    /// every issue up, and a `show` for what is still open of what each last
    /// showed. That can be less than the last push said, which quiet hours
    /// keep from being updated. `wanted` is what is open on an issue.
    fn reopened(
        &self,
        store: &SqliteStore,
        member: &str,
        held: bool,
        now: i64,
        wanted: impl Fn(&str) -> Vec<Opened>,
    ) -> Result<(), String> {
        let told = notify::up(store, member, Some(0), now).unwrap();
        let listed: BTreeSet<&str> = told.issues.iter().map(|(_, issue)| issue.key()).collect();
        let left: BTreeMap<&str, &Message> = self
            .last
            .iter()
            .filter(|((of, _), m)| of == member && matches!(m, Message::Show(_)))
            .map(|((_, issue), message)| (issue.as_str(), message))
            .collect();
        if listed != left.keys().copied().collect() {
            return Err(format!("told {member} {listed:?} are up, with {left:?}"));
        }
        let mut expected = BTreeMap::new();
        for key in left.keys() {
            let shown = self.shown[&(member.to_string(), key.to_string())];
            let mut items = wanted(key);
            items.retain(|item| item.seq <= shown);
            if items.iter().any(|item| item.by != member) {
                let tap = match items.last().and_then(|i| i.request.clone()) {
                    Some(request) => Open::Request(request),
                    None => Open::Issue(key.to_string()),
                };
                expected.insert(key.to_string(), (items.len(), tap, !held));
            }
        }
        let mut again = BTreeMap::new();
        for (_, message) in &told.replay {
            let Message::Show(show) = message else {
                return Err(format!("replayed {message:?} to {member}"));
            };
            let told = (show.count, show.open.clone(), show.alert);
            again.insert(show.issue.key().to_string(), told);
        }
        if again != expected {
            return Err(format!(
                "replayed {again:?} to {member}, with {expected:?} up"
            ));
        }
        Ok(())
    }
}

/// The commands only humans (or the operator) may give.
fn human_only(command: &Command) -> bool {
    matches!(
        command,
        Command::JoinHuman { .. }
            | Command::JoinAgent { .. }
            | Command::CreateInvite { .. }
            | Command::CreateConnectCode { .. }
            | Command::CreateWorkspace { .. }
            | Command::UpdateWorkspace { .. }
            | Command::SetWorkspaceRole { .. }
            | Command::RemoveMember { .. }
            | Command::EndAccount { .. }
            | Command::AnswerRequest { .. }
            | Command::HoldAnswer { .. }
            | Command::PauseIssue { .. }
            | Command::ResumeIssue { .. }
            | Command::DeleteProject { .. }
            | Command::DeleteEpic { .. }
            | Command::RestoreProject { .. }
            | Command::RestoreEpic { .. }
            | Command::ReopenRequest { .. }
            | Command::MarkInbox { .. }
            | Command::UpdateNotifications { .. }
    )
}

/// Law 23, for one step.
fn reply_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let Command::CreateComment {
        issue_key,
        reply_to,
        ..
    } = &o.command
    else {
        return Ok(());
    };
    let before = &o.world_before;
    let target = reply_to
        .as_deref()
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .map(|id| before.comments.iter().find(|c| c.id == id));
    let allowed = match target {
        None => true,
        Some(found) => found.is_some_and(|c| &c.issue_key == issue_key),
    };
    if let (false, Ok(_)) = (allowed, &o.result) {
        return Err(format!("a reply to {reply_to:?} went through"));
    }
    if o.result.is_err() {
        return Ok(());
    }
    let world = world_of(store);
    for c in &world.comments {
        let Some(id) = &c.reply_to else {
            if c.reply_to_author.is_some() {
                return Err(format!("{} has a reply author and no reply", c.id));
            }
            continue;
        };
        let position = |id: &str| world.comments.iter().position(|x| x.id == id);
        let Some(original) = position(id).map(|n| &world.comments[n]) else {
            return Err(format!("{} replies to {id}, which does not exist", c.id));
        };
        if original.issue_key != c.issue_key
            || position(id) >= position(&c.id)
            || c.reply_to_author.as_deref() != Some(original.author_id.as_str())
        {
            return Err(format!("{} is a bad reply to {id}", c.id));
        }
    }
    Ok(())
}

/// Law 22, for one step.
fn waiting_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let (key, note) = match &o.command {
        Command::MoveIssue { key, note, .. } => (key, note),
        Command::UpdateIssue { key, patch, .. } => (key, &patch.note),
        _ => return Ok(()),
    };
    let world = world_of(store);
    let comments_before = o.world_before.comments.len();
    if o.result.is_err() {
        return match world.comments.len() == comments_before {
            true => Ok(()),
            false => Err("a refused move left a comment".into()),
        };
    }
    let events = o.events();
    let into_waiting = events.iter().any(|e| {
        e.kind == events::ISSUE_UPDATED
            && e.issue_key.as_deref() == Some(key.as_str())
            && e.payload["status"]["to"] == Status::Waiting.as_str()
    });
    let posted: Vec<&Event> = events
        .iter()
        .filter(|e| e.kind == events::COMMENT_CREATED)
        .collect();
    let note = note.as_deref().map(str::trim).filter(|n| !n.is_empty());
    if posted.len() != usize::from(into_waiting) {
        return Err(format!(
            "{} comments for a move that {} into waiting",
            posted.len(),
            if into_waiting { "went" } else { "did not go" }
        ));
    }
    if into_waiting && note.is_none() {
        return Err("a move into waiting without a note went through".into());
    }
    if note.is_some() && !into_waiting {
        return Err("a note went through with a move that is not into waiting".into());
    }
    if let (Some(comment), Some(note)) = (posted.first(), note) {
        if comment.issue_key.as_deref() != Some(key.as_str())
            || comment.actor != o.actor.id()
            || comment.payload["body"] != note
        {
            return Err(format!("the note was posted as {comment:?}"));
        }
    }
    if world.comments.len() != comments_before + posted.len() {
        return Err("the comments in the read model do not match the events".into());
    }
    Ok(())
}

/// Law 21, for one step.
fn attachment_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let world = world_of(store);
    let before = &o.world_before;

    for a in &world.files {
        if issue(&world, &a.issue_key).is_none() {
            return Err(format!(
                "{} is on {}, which does not exist",
                a.id, a.issue_key
            ));
        }
        if let Some(comment) = &a.comment_id {
            let there = world
                .comments
                .iter()
                .any(|c| &c.id == comment && c.issue_key == a.issue_key);
            if !there {
                return Err(format!(
                    "{} is on a comment {comment} that is not of its issue",
                    a.id
                ));
            }
        }
        if a.sha256.len() != 64 || a.name.trim().is_empty() {
            return Err(format!("{} has a bad hash or name", a.id));
        }
    }
    let ids: BTreeSet<&str> = world.files.iter().map(|a| a.id.as_str()).collect();
    if ids.len() != world.files.len() {
        return Err("two files share an id".into());
    }

    // The files after the step are the ones before, moved by its events.
    let mut expected: BTreeSet<String> = before.files.iter().map(|a| a.id.clone()).collect();
    let ids_in = |rows: &serde_json::Value| -> Vec<String> {
        rows.as_array()
            .into_iter()
            .flatten()
            .filter_map(|a| a["id"].as_str().map(String::from))
            .collect()
    };
    for event in o.events() {
        match event.kind.as_str() {
            events::FILE_ADDED | events::FILE_RESTORED => {
                expected.insert(event.payload["id"].as_str().unwrap().to_string());
            }
            events::FILE_REMOVED => {
                expected.remove(event.payload["id"].as_str().unwrap());
            }
            events::ISSUE_DELETED => {
                let key = event.issue_key.as_deref().unwrap();
                expected.retain(|id| {
                    !before
                        .files
                        .iter()
                        .any(|a| &a.id == id && a.issue_key == key)
                });
            }
            events::PROJECT_DELETED => {
                let project_id = event.payload["id"].as_str().unwrap();
                expected.retain(|id| {
                    !before.files.iter().any(|a| {
                        &a.id == id
                            && issue(before, &a.issue_key)
                                .is_some_and(|i| i.project_id == project_id)
                    })
                });
            }
            events::ISSUE_RESTORED | events::ISSUE_MOVED => {
                expected.extend(ids_in(&event.payload["files"]))
            }
            events::PROJECT_RESTORED => {
                for slice in event.payload["issues"].as_array().into_iter().flatten() {
                    expected.extend(ids_in(&slice["files"]));
                }
            }
            _ => {}
        }
    }
    let actual: BTreeSet<String> = world.files.iter().map(|a| a.id.clone()).collect();
    if actual != expected {
        return Err(format!(
            "the files are {actual:?}, the events say {expected:?}"
        ));
    }

    match &o.command {
        Command::AddAttachment {
            issue_key,
            comment_id,
            sha256,
            ..
        } if o.result.is_ok() => {
            let added = o.events();
            if added.len() != 1 || added[0].kind != events::FILE_ADDED {
                return Err(format!("an upload wrote {added:?}"));
            }
            let row = world
                .files
                .iter()
                .find(|a| Some(a.id.as_str()) == added[0].payload["id"].as_str())
                .ok_or("the new file is not in the store")?;
            if &row.issue_key != issue_key || &row.sha256 != sha256 || row.comment_id != *comment_id
            {
                return Err(format!("{} is not what was uploaded", row.id));
            }
        }
        Command::RemoveAttachment { id } if o.result.is_ok() => {
            if world.files.iter().any(|a| &a.id == id) {
                return Err(format!("{id} is still there after its removal"));
            }
            if !before.files.iter().any(|a| &a.id == id) {
                return Err(format!("{id} was removed and it was not there"));
            }
        }
        Command::RestoreAttachment { id } if o.result.is_ok() => {
            let was = o
                .log_before
                .iter()
                .rev()
                .find(|e| e.kind == events::FILE_REMOVED && e.payload["id"].as_str() == Some(id))
                .ok_or(format!("{id} restored and never removed"))?;
            let now = world
                .files
                .iter()
                .find(|a| &a.id == id)
                .ok_or(format!("{id} is not back"))?;
            if serde_json::to_value(now).unwrap() != was.payload {
                return Err(format!("{id} came back as another file"));
            }
            if before.files.iter().any(|a| &a.id == id) {
                return Err(format!("{id} restored while it was there"));
            }
        }
        Command::CreateComment {
            attachments,
            issue_key,
            ..
        } => {
            let free = |id: &String| {
                before
                    .files
                    .iter()
                    .any(|a| &a.id == id && &a.issue_key == issue_key && a.comment_id.is_none())
            };
            if !attachments.iter().all(free) && o.result.is_ok() {
                return Err("a comment took a file that was not free on its issue".into());
            }
            if let Ok(events) = &o.result {
                let comment = events
                    .iter()
                    .find(|e| e.kind == events::COMMENT_CREATED)
                    .and_then(|e| e.payload["id"].as_str())
                    .ok_or("a comment without an id")?;
                for id in attachments {
                    let row = world.files.iter().find(|a| &a.id == id);
                    if row.and_then(|a| a.comment_id.as_deref()) != Some(comment) {
                        return Err(format!("{id} is not on the comment that named it"));
                    }
                }
            }
        }
        _ => {}
    }
    Ok(())
}

/// Law 19, for one step.
fn archive_violation(store: &SqliteStore, o: &Outcome) -> Result<(), String> {
    let before = &o.world_before;
    let archived = |id: &str| before.epics.iter().any(|e| e.id == id && e.archived);
    match &o.command {
        Command::UpdateEpic {
            id,
            archived: Some(_),
            ..
        } if o.result.is_ok() => {
            let world = store.snapshot().map_err(|e| e.to_string())?;
            let epic_issues = |w: &Snapshot| -> Vec<(String, Option<String>)> {
                w.issues
                    .iter()
                    .map(|i| (i.key.clone(), i.epic_id.clone()))
                    .collect()
            };
            if epic_issues(&world) != epic_issues(before) {
                return Err(format!("archiving {id} moved issues"));
            }
            if o.events().iter().any(|e| e.kind != events::EPIC_UPDATED) {
                return Err(format!("archiving {id} wrote more than epic.updated"));
            }
        }
        Command::CreateIssue(draft) => {
            if let Some(epic) = draft.epic_id.as_deref().filter(|e| archived(e)) {
                if o.result.is_ok() {
                    return Err(format!("an issue was created in archived {epic}"));
                }
            }
        }
        Command::UpdateIssue { key, patch } => {
            let current = issue(before, key).and_then(|i| i.epic_id.as_deref());
            if let Some(Some(epic)) = patch.epic_id.as_ref().map(|e| e.as_deref()) {
                if archived(epic) && current != Some(epic) && o.result.is_ok() {
                    return Err(format!("{key} was put into archived {epic}"));
                }
            }
        }
        _ => {}
    }
    Ok(())
}

/// What a command did, without who did it or the ids it made up: the error
/// code, or the events with the new ids blanked.
fn outcome_shape(result: &Result<Vec<Event>, Error>) -> String {
    let made: Vec<&Value> = (result.iter().flatten())
        .filter(|e| e.kind == events::WORKSPACE_CREATED)
        .map(|e| &e.payload["id"])
        .collect();
    match result {
        Err(error) => format!("error {}", error.code()),
        Ok(events) => events
            .iter()
            .map(|e| {
                let mut payload = e.payload.clone();
                if e.kind.ends_with(".created") || e.kind == events::MEMBER_JOINED {
                    if let Some(fields) = payload.as_object_mut() {
                        fields.remove("id");
                        // A personal project is owned by the member who just joined.
                        fields.remove("owner_id");
                    }
                }
                // A file is a new id by whoever adds it, and says who did.
                if e.kind == events::FILE_ADDED {
                    if let Some(fields) = payload.as_object_mut() {
                        fields.remove("id");
                        fields.remove("by");
                    }
                }
                // So is the member an invite lets in, and the workspace they get.
                if e.kind == events::WORKSPACE_MEMBER_ADDED {
                    if let Some(fields) = payload.as_object_mut() {
                        fields.remove("member");
                        if made.contains(&&e.payload["id"]) {
                            fields.remove("id");
                        }
                    }
                }
                format!("{} {:?} {payload}", e.kind, e.issue_key)
            })
            .collect::<Vec<_>>()
            .join("\n"),
    }
}

/// The step as a live human and as a live agent, each in the same state (the
/// attempts are rolled back). `None` when they got the same result.
/// What is in a personal project, or in one only selected agents can use,
/// depends on who may see it, which is not the same for a human and an agent
/// by design (laws 15 and 18 cover it), so parity does not apply to a command
/// that names something in one.
fn in_a_closed_project(world: &Snapshot, past: &[Event], command: &Command) -> bool {
    let named = format!("{command:?}");
    let personal: Vec<&zirkular::model::Project> = world
        .projects
        .iter()
        .filter(|p| p.owner_id.is_some() || p.agent_access == AgentAccess::Selected)
        .collect();
    let in_one = |project_id: &str| personal.iter().any(|p| p.id == project_id);
    personal.iter().any(|p| {
        named.contains(&format!("\"{}\"", p.id)) || named.contains(&format!("\"{}-", p.key))
    }) || world
        .epics
        .iter()
        .any(|e| in_one(&e.project_id) && named.contains(&format!("\"{}\"", e.id)))
        || world.requests.iter().any(|r| {
            named.contains(&format!("\"{}\"", r.id))
                && issue(world, &r.issue_key).is_some_and(|i| in_one(&i.project_id))
        })
        || world.files.iter().any(|a| {
            named.contains(&format!("\"{}\"", a.id))
                && issue(world, &a.issue_key).is_some_and(|i| in_one(&i.project_id))
        })
        // A removed file is not in the snapshot any more: its issue is in the log.
        || past.iter().any(|e| {
            e.kind == events::FILE_ADDED
                && e.payload["id"].as_str().is_some_and(|id| named.contains(&format!("\"{id}\"")))
                && e.issue_key
                    .as_deref()
                    .and_then(|key| issue(world, key))
                    .is_some_and(|i| in_one(&i.project_id))
        })
}

fn parity_difference(
    store: &SqliteStore,
    steps: &[Step],
    index: usize,
    trail: &mut Trail,
) -> Option<String> {
    let step = &steps[index];
    trail.catch_up(store);
    let (world, past) = (trail.world.as_ref().unwrap(), &trail.log);
    let codes = store.codes().unwrap();
    let live = |kind: Kind| {
        world
            .members
            .iter()
            .find(|m| m.kind == kind && m.revoked_at.is_none())
    };
    let (human, agent) = (live(Kind::Human)?, live(Kind::Agent)?);
    // Editing a member depends on that member's own data, which differs
    // between the two, so the same edit is not the same change.
    let about_a_member = matches!(step.command, CommandSpec::UpdateMember { .. });
    // A claim belongs to whoever made it, and only its holder (or a human)
    // can release it, so who acts is part of the result by design. The same
    // goes for closing a request: only the member who asked can; and a code
    // is for a human or for an agent.
    let about_a_holder = matches!(
        step.command,
        CommandSpec::ClaimIssue { .. }
            | CommandSpec::ReleaseIssue { .. }
            | CommandSpec::ResolveRequest { .. }
            | CommandSpec::InviteAgent { .. }
            | CommandSpec::RemoveAgent { .. }
            | CommandSpec::SetAgentAccess { .. }
            | CommandSpec::JoinWorkspace { .. }
    );
    // A status change of an issue assigned to one of the two is the case where
    // who acts decides the result: only the assignee may make it (law 13). The
    // same holds for the open sub-issues a close takes along: those assigned to
    // the agent stay open when a human closes the parent.
    let about_the_assignee = {
        let command = step.command.resolve(
            world,
            past,
            &codes,
            &Actor::Member(human.id.clone()),
            "parity",
        );
        let key = match &command {
            Command::MoveIssue { key, .. } | Command::UpdateIssue { key, .. } => Some(key),
            _ => None,
        };
        let takes_sub_issues = matches!(
            &command,
            Command::UpdateIssue { patch, .. } if patch.close_sub_issues
        );
        takes_sub_issues
            || key
                .and_then(|key| issue(world, key))
                .and_then(|issue| issue.assignee_id.as_deref())
                .is_some_and(|id| id == human.id || id == agent.id)
    };
    // Only the member who moved an issue can undo the move (law 37).
    let undoes_a_move = |command: &Command| {
        let Command::RestoreIssue { key } = command else {
            return false;
        };
        (past.iter().rev())
            .find(|e| e.kind == events::ISSUE_DELETED && e.issue_key.as_ref() == Some(key))
            .is_some_and(|e| e.payload["moved"] == true)
    };
    let now = clock(steps, index);
    let mut shapes = vec![];
    for who in [human, agent] {
        let actor = Actor::Member(who.id.clone());
        let command = step
            .command
            .resolve(world, past, &codes, &actor, &format!("parity {index}"));
        if human_only(&command)
            || about_a_member
            || about_a_holder
            || about_the_assignee
            || undoes_a_move(&command)
            || in_a_closed_project(world, past, &command)
        {
            return None;
        }
        let mut result = None;
        let _ = store.transact(&mut |tx| {
            result = Some(apply_here(tx, &actor, &command, now));
            Err(Error::Internal("roll back".into()))
        });
        shapes.push(outcome_shape(&result?));
    }
    (shapes[0] != shapes[1]).then(|| {
        format!(
            "{:?} gave a human {:?} and an agent {:?}",
            step.command, shapes[0], shapes[1]
        )
    })
}

/// The first way the step left a lane out of order, if any.
fn order_violation(store: &SqliteStore, o: &Outcome) -> Option<String> {
    let world = world_of(store);
    for project in &world.projects {
        for status in Status::ALL {
            let ranks: Vec<&str> = lane(&world, &project.id, status)
                .iter()
                .map(|i| i.rank.as_str())
                .collect();
            if !ranks.windows(2).all(|w| w[0] < w[1]) {
                return Some(format!(
                    "ranks not unique and ordered in {} {status:?}: {ranks:?}",
                    project.key
                ));
            }
        }
    }
    if o.result.is_err() {
        return None;
    }
    let context = format!("after {:?}", o.command);
    match &o.command {
        Command::CreateIssue(_) => {
            let key = o.events().first()?.issue_key.clone()?;
            let created = issue(&world, &key)?;
            let keys = lane_keys(&world, &created.project_id, created.status);
            (keys.first() != Some(&key)).then(|| format!("new issue not first {context}"))
        }
        Command::UpdateIssue { key, .. } => {
            let (was, now) = (issue(o.world_before, key)?, issue(&world, key)?);
            if was.status == now.status {
                return None;
            }
            let keys = lane_keys(&world, &now.project_id, now.status);
            (keys.first() != Some(key)).then(|| format!("status change not first {context}"))
        }
        Command::MoveIssue {
            key,
            status,
            before,
            after,
            ..
        } => {
            let (was, now) = (issue(o.world_before, key)?, issue(&world, key)?);
            let target = status.unwrap_or(was.status);
            let mut others_before = lane_keys(o.world_before, &was.project_id, target);
            others_before.retain(|k| k != key);
            let lane_now = lane_keys(&world, &now.project_id, target);
            let position = lane_now.iter().position(|k| k == key);
            let Some(position) = position else {
                return Some(format!("moved issue not in its lane {context}"));
            };
            let mut others_now = lane_now.clone();
            others_now.remove(position);
            if others_now != others_before {
                return Some(format!("a move reordered other issues {context}"));
            }
            let rank_of = |k: &String| issue(&world, k).map(|i| i.rank.clone());
            let ok = match (before, after) {
                (Some(b), Some(a)) => {
                    rank_of(a) < Some(now.rank.clone()) && Some(now.rank.clone()) < rank_of(b)
                }
                (Some(b), None) => lane_now.get(position + 1) == Some(b),
                (None, Some(a)) => position > 0 && lane_now.get(position - 1) == Some(a),
                (None, None) => position == 0,
            };
            (!ok).then(|| format!("moved issue is in the wrong place {context}: {lane_now:?}"))
        }
        _ => None,
    }
}

/// What a member does with files that wait for an issue (law 24).
#[derive(Debug, Clone)]
enum PendingOp {
    /// Member `who` uploads a file that waits for an issue.
    Upload { who: usize },
    /// Member `who` creates an issue naming files by index into what waits (or unknown).
    Create {
        who: usize,
        files: Vec<usize>,
        embedded: Vec<usize>,
    },
}

fn pending_ops() -> impl Strategy<Value = Vec<PendingOp>> {
    let upload = (0..2usize).prop_map(|who| PendingOp::Upload { who });
    let create = (
        0..2usize,
        prop::collection::vec(0..9usize, 0..3),
        prop::collection::vec(0..9usize, 0..3),
    )
        .prop_map(|(who, files, embedded)| PendingOp::Create {
            who,
            files,
            embedded,
        });
    prop::collection::vec(prop_oneof![3 => upload, 3 => create], 1..25)
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 24. Files that wait for an issue: a create that names a file that is
    /// not its creator's pending upload is refused whole (law 3) and leaves every
    /// pending file where it was; one that names only the creator's own writes
    /// `issue.created` and one `file.added` per file in that one command, under
    /// the same ids, and those files stop waiting. A creator's own pending file
    /// linked in the description joins them, another member's is left alone.
    /// Pending files are outside the log: replay (law 1) neither needs nor
    /// touches them.
    #[test]
    fn law_24_pending_files(ops in pending_ops()) {
        let store = run(&setup(), |_, _| {});
        let world = world_of(&store);
        let members: Vec<String> = world.members.iter().map(|m| m.id.clone()).collect();
        let project = world.projects[2].id.clone();
        // Every pending file there is, with its uploader, oldest first.
        let mut waiting: Vec<(String, String)> = Vec::new();
        let mut made = 0u64;
        for (n, op) in ops.iter().enumerate() {
            let now = CLOCK_START + CLOCK_TICK * i64::try_from(n + 100).unwrap();
            match op {
                PendingOp::Upload { who } => {
                    made += 1;
                    let id = format!("a_{made:012x}");
                    store
                        .add_pending_file(&PendingFile {
                            id: id.clone(),
                            name: "shot.png".into(),
                            size: 8,
                            content_type: "image/png".into(),
                            sha256: format!("{made:064x}"),
                            by: members[*who].clone(),
                            at: now,
                        })
                        .unwrap();
                    waiting.push((id, members[*who].clone()));
                }
                PendingOp::Create { who, files, embedded } => {
                    let me = &members[*who];
                    // Index 8 and up is an id nobody uploaded.
                    let pick = |i: &usize| {
                        waiting.get(*i).map_or_else(
                            || ("a_000000000000".to_string(), String::new()),
                            Clone::clone,
                        )
                    };
                    let named: Vec<(String, String)> = files.iter().map(pick).collect();
                    let linked: Vec<(String, String)> = embedded.iter().map(pick).collect();
                    let description: String = linked
                        .iter()
                        .map(|(id, _)| format!("![x](/api/files/{id}/shot.png) "))
                        .collect();
                    let before = state(&store);
                    let log_len = before.0.len();
                    let command = Command::CreateIssue(IssueDraft {
                        project_id: project.clone(),
                        title: "With files".into(),
                        description: Some(description),
                        status: None,
                        assignee_id: None,
                        epic_id: None,
                        due_date: None,
                        due_time: None,
                        due_tz: None,
                        complexity: None,
                        labels: vec![],
                        parent: None,
                        files: named.iter().map(|(id, _)| id.clone()).collect(),
                    });
                    let result = store.transact(&mut |tx| {
                        apply_here(tx, &Actor::Member(me.clone()), &command, now)
                    });
                    let all_mine = named.iter().all(|(_, by)| by == me);
                    prop_assert_eq!(result.is_ok(), all_mine, "{:?}", result);
                    match result {
                        Err(_) => {
                            prop_assert_eq!(state(&store), before, "a refused create changed something");
                            for (id, _) in &waiting {
                                prop_assert!(store.pending_file(id).unwrap().is_some());
                            }
                        }
                        Ok(events) => {
                            let mut expected: Vec<String> = Vec::new();
                            for (id, _) in &named {
                                if !expected.contains(id) {
                                    expected.push(id.clone());
                                }
                            }
                            for (id, by) in &linked {
                                if by == me && !expected.contains(id) {
                                    expected.push(id.clone());
                                }
                            }
                            let kinds: Vec<&str> = events.iter().map(|e| e.kind.as_str()).collect();
                            let mut want = vec![events::ISSUE_CREATED];
                            want.extend(expected.iter().map(|_| events::FILE_ADDED));
                            prop_assert_eq!(kinds, want);
                            prop_assert_eq!(state(&store).0.len(), log_len + events.len());
                            let after = store.snapshot().unwrap();
                            let key = events[0].issue_key.clone().unwrap();
                            for (event, id) in events[1..].iter().zip(&expected) {
                                prop_assert_eq!(event.payload["id"].as_str(), Some(id.as_str()));
                                prop_assert!(
                                    after.files.iter().any(|f| &f.id == id && f.issue_key == key),
                                    "{id} is not on {key}"
                                );
                                prop_assert!(store.pending_file(id).unwrap().is_none());
                            }
                            waiting.retain(|(id, _)| !expected.contains(id));
                            for (id, _) in &waiting {
                                prop_assert!(store.pending_file(id).unwrap().is_some(), "{id} was taken");
                            }
                        }
                    }
                }
            }
        }
        let live = state(&store);
        store.rebuild_projections().unwrap();
        prop_assert_eq!(state(&store), live);
        for (id, _) in &waiting {
            prop_assert!(store.pending_file(id).unwrap().is_some(), "replay lost {id}");
        }
    }
}

/// Who acts on devices (law 26): Ada, Bot (an agent), Cy, then the system.
const DEVICE_ACTORS: usize = 4;
const DEVICE_SYSTEM: usize = 3;
const DEVICE_AGENT: usize = 1;
const MINUTE: i64 = 60_000;

/// What happens to a human's devices (law 26).
#[derive(Debug, Clone)]
enum DeviceOp {
    /// `who` asks for a pairing code.
    MakeCode {
        who: usize,
    },
    /// `by` redeems the n-th pairing code made so far, or an unknown one.
    Pair {
        by: usize,
        code: usize,
    },
    /// `by` signs in a device for member `who`, as after a password check.
    Login {
        by: usize,
        who: usize,
    },
    /// Member `by` revokes the n-th device signed in so far.
    Revoke {
        by: usize,
        device: usize,
    },
    /// The operator ends the account of member `who`.
    EndAccount {
        who: usize,
    },
    Wait {
        minutes: i64,
    },
}

fn device_ops() -> impl Strategy<Value = Vec<DeviceOp>> {
    // Mostly the system, as the server signs devices in.
    let by = || prop_oneof![3 => Just(DEVICE_SYSTEM), 1 => 0..DEVICE_SYSTEM];
    let make = (0..DEVICE_ACTORS).prop_map(|who| DeviceOp::MakeCode { who });
    let pair = (by(), 0..6usize).prop_map(|(by, code)| DeviceOp::Pair { by, code });
    let login = (by(), 0..DEVICE_SYSTEM).prop_map(|(by, who)| DeviceOp::Login { by, who });
    let revoke =
        (0..DEVICE_SYSTEM, 0..6usize).prop_map(|(by, device)| DeviceOp::Revoke { by, device });
    let end_account = (1..DEVICE_SYSTEM).prop_map(|who| DeviceOp::EndAccount { who });
    let wait = (1..8i64).prop_map(|minutes| DeviceOp::Wait { minutes });
    prop::collection::vec(
        prop_oneof![3 => make, 4 => pair, 2 => login, 2 => revoke, 1 => end_account, 2 => wait],
        1..30,
    )
}

/// A device signed in during a run: its token, id, owner and whether it should work.
struct HeldDevice {
    token: String,
    id: String,
    owner: usize,
    live: bool,
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 26. A device token acts as its human and no one else; revoking the
    /// device or its human ends it at once; an agent never holds a device nor
    /// makes a pairing code; a pairing code signs in one device, within ten
    /// minutes, as the human who made it. Devices stay out of the log and
    /// survive a replay.
    #[test]
    fn law_26_devices(ops in device_ops()) {
        let store = std::sync::Arc::new(run(&setup(), |_, _| {}));
        let mut now = CLOCK_START + CLOCK_TICK * 100;
        let cy = Command::JoinHuman {
            name: "Cy".into(),
            email: "cy@x.io".into(),
            role: None,
            password_hash: "hash".into(),
        };
        store.transact(&mut |tx| apply_here(tx, &Actor::System, &cy, now)).unwrap();
        let world = world_of(&store);
        let id_of = |name: &str| world.members.iter().find(|m| m.name == name).unwrap().id.clone();
        let members = [id_of("Ada"), id_of("Bot"), id_of("Cy")];
        let actor = |n: usize| match n {
            DEVICE_SYSTEM => Actor::System,
            n => Actor::Member(members[n].clone()),
        };
        let devices_now = |store: &SqliteStore| -> Vec<Vec<String>> {
            members
                .iter()
                .map(|m| store.devices(m).unwrap().into_iter().map(|d| d.id).collect())
                .collect()
        };
        let mut revoked = [false; DEVICE_SYSTEM];
        let can_hold = |who: usize, revoked: &[bool; DEVICE_SYSTEM]| {
            who != DEVICE_AGENT && who != DEVICE_SYSTEM && !revoked[who]
        };
        // Every pairing code made: hash, maker, made at, used.
        let mut codes: Vec<(String, usize, i64, bool)> = Vec::new();
        let mut held: Vec<HeldDevice> = Vec::new();

        for (n, op) in ops.iter().enumerate() {
            now += CLOCK_TICK;
            let before = (store.codes().unwrap(), devices_now(&store), state(&store).0.len());
            let token = format!("zkd_{n}");
            let sign_in = |by: usize, command: Command| {
                store.transact(&mut |tx| apply_here(tx, &actor(by), &command, now))
            };
            let (result, expected) = match op {
                DeviceOp::MakeCode { who } => {
                    let hash = hash_secret(&format!("pair {n}"));
                    let made = sign_in(*who, Command::CreatePairingCode { code_hash: hash.clone() });
                    if *who == DEVICE_AGENT && !revoked[DEVICE_AGENT] {
                        prop_assert!(matches!(made, Err(Error::HumanOnly)), "{:?}", made);
                    }
                    if made.is_ok() {
                        codes.push((hash, *who, now, false));
                    }
                    (made, *who == DEVICE_SYSTEM || can_hold(*who, &revoked))
                }
                DeviceOp::Pair { by, code } => {
                    let picked = codes.get(*code).cloned();
                    let expected = *by == DEVICE_SYSTEM
                        && picked.as_ref().is_some_and(|(_, maker, at, used)| {
                            !used && now < at + CodeKind::Pair.ttl_ms() && can_hold(*maker, &revoked)
                        });
                    let paired = sign_in(*by, Command::PairDevice {
                        code_hash: picked.as_ref().map_or_else(|| hash_secret("nope"), |c| c.0.clone()),
                        name: "Phone".into(),
                        platform: Platform::Android,
                        token_hash: hash_secret(&token),
                    });
                    if paired.is_ok() {
                        codes[*code].3 = true;
                        let (_, device) = store.device_for_token(&hash_secret(&token)).unwrap().unwrap();
                        held.push(HeldDevice { token, id: device.id, owner: picked.unwrap().1, live: true });
                    }
                    (paired, expected)
                }
                DeviceOp::Login { by, who } => {
                    let signed = sign_in(*by, Command::LoginDevice {
                        member_id: members[*who].clone(),
                        name: "Phone".into(),
                        platform: Platform::Android,
                        token_hash: hash_secret(&token),
                    });
                    if signed.is_ok() {
                        let (_, device) = store.device_for_token(&hash_secret(&token)).unwrap().unwrap();
                        held.push(HeldDevice { token, id: device.id, owner: *who, live: true });
                    }
                    (signed, *by == DEVICE_SYSTEM && can_hold(*who, &revoked))
                }
                DeviceOp::Revoke { by, device } => {
                    let picked = held.get_mut(*device);
                    let id = picked.as_ref().map_or_else(|| "d_none".to_string(), |d| d.id.clone());
                    let ended = store.revoke_device(&members[*by], &id, now).unwrap();
                    let expected = picked.as_ref().is_some_and(|d| d.owner == *by && d.live);
                    prop_assert_eq!(ended, expected, "{} revoking {}", by, id);
                    if let Some(d) = picked.filter(|_| ended) {
                        d.live = false;
                    }
                    (Ok(vec![]), true)
                }
                DeviceOp::EndAccount { who } => {
                    let cut = sign_in(DEVICE_SYSTEM, Command::EndAccount { id: members[*who].clone() });
                    revoked[*who] = true;
                    for d in held.iter_mut().filter(|d| d.owner == *who) {
                        d.live = false;
                    }
                    (cut.map(|_| vec![]), true)
                }
                DeviceOp::Wait { minutes } => {
                    now += minutes * MINUTE;
                    (Ok(vec![]), true)
                }
            };
            prop_assert_eq!(result.is_ok(), expected, "{:?} gave {:?}", op, result);
            match &result {
                Err(_) => prop_assert_eq!(
                    (store.codes().unwrap(), devices_now(&store), state(&store).0.len()),
                    before,
                    "a refused {:?} changed something", op
                ),
                // Credentials stay out of the log.
                Ok(events) => prop_assert!(events.is_empty(), "{:?} wrote {:?}", op, events),
            }

            for d in &held {
                match zirkular::auth::token_bearer(&*store, &d.token, now).unwrap() {
                    Some((member, Some(device))) => {
                        prop_assert!(d.live, "{} still works after its revoke", d.id);
                        prop_assert_eq!(&member.id, &members[d.owner]);
                        prop_assert_eq!(member.kind, Kind::Human);
                        prop_assert_eq!(&device.id, &d.id);
                    }
                    Some((member, None)) => prop_assert!(false, "{} read as {}'s token", d.token, member.name),
                    None => prop_assert!(!d.live, "{} stopped working", d.id),
                }
            }
            prop_assert!(store.devices(&members[DEVICE_AGENT]).unwrap().is_empty());
            for (_, code) in store.codes().unwrap() {
                prop_assert!(code.kind != CodeKind::Pair || code.created_by != members[DEVICE_AGENT]);
            }
            for (i, listed) in devices_now(&store).into_iter().enumerate() {
                let mut listed = listed;
                listed.sort();
                let mut expected: Vec<String> =
                    held.iter().filter(|d| d.owner == i && d.live).map(|d| d.id.clone()).collect();
                expected.sort();
                prop_assert_eq!(listed, expected, "the devices of {}", members[i]);
            }
        }

        // Over HTTP: a live token is its human; a revoked one is unauthenticated.
        let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let app = zirkular::server::router(store.clone());
        for d in &held {
            let request = HttpRequest::get("/api/me")
                .header(header::AUTHORIZATION, format!("Bearer {}", d.token))
                .body(axum::body::Body::empty())
                .unwrap();
            let (status, body) = runtime.block_on(async {
                let response = app.clone().oneshot(request).await.unwrap();
                let status = response.status();
                (status, response.into_body().collect().await.unwrap().to_bytes())
            });
            if d.live {
                prop_assert_eq!(status, StatusCode::OK);
                let me: Value = serde_json::from_slice(&body).unwrap();
                prop_assert_eq!(me["id"].as_str(), Some(members[d.owner].as_str()));
            } else {
                prop_assert_eq!(status, StatusCode::UNAUTHORIZED);
            }
        }

        let live = (state(&store), devices_now(&store));
        store.rebuild_projections().unwrap();
        prop_assert_eq!((state(&store), devices_now(&store)), live);
    }
}

/// Who acts on recurrences (law 29): Ada, Bot (an agent), and Cy, whom Ada may revoke.
const REC_MEMBERS: usize = 3;
const REC_ADA: usize = 0;
const REC_CY: usize = 2;
/// How many recurrences an op may pick from; more than a run usually makes,
/// so some ops name none.
const REC_PICKS: usize = 4;
/// Saturday 27 March 2027 at 12:00 UTC: Madrid moves its clocks forward the
/// next night, so long runs cross a gap.
const REC_START: i64 = 1_806_148_800_000;
/// Rules in the three forms, all at least 15 minutes apart. 2:30 does not
/// exist in Madrid on 28 March 2027.
const REC_TEXTS: [&str; 6] = [
    "every 15 minutes",
    "every hour",
    "every day at 2:30",
    "*/30 * * * *",
    "FREQ=MINUTELY;INTERVAL=20",
    "every weekday at 9",
];
const REC_ZONES: [&str; 3] = ["Europe/Madrid", "UTC", "America/New_York"];

/// How a copy is ended (law 29).
#[derive(Debug, Clone, Copy)]
enum Closing {
    Done,
    Canceled,
    Delete,
}

/// What happens to recurrences and their copies (law 29). `rec` is an index
/// into the recurrences made so far, deleted ones included.
#[derive(Debug, Clone)]
enum RecurrenceOp {
    Make {
        by: usize,
        text: usize,
        tz: usize,
        assignee: Option<usize>,
    },
    /// The server's copy pass; `twice` runs a second one at the same moment.
    Pass {
        twice: bool,
    },
    Wait {
        minutes: i64,
    },
    /// Ada, or the copy's assignee, ends the recurrence's open copy.
    Close {
        rec: usize,
        how: Closing,
    },
    /// Ada, or the copy's assignee, reopens the recurrence's newest closed copy.
    Reopen {
        rec: usize,
    },
    Pause {
        by: usize,
        rec: usize,
        paused: bool,
    },
    Rule {
        by: usize,
        rec: usize,
        text: usize,
    },
    Zone {
        by: usize,
        rec: usize,
        tz: usize,
    },
    /// A template change, which counts no period again.
    Retitle {
        by: usize,
        rec: usize,
    },
    Delete {
        by: usize,
        rec: usize,
    },
    Restore {
        by: usize,
        rec: usize,
    },
    /// Ada revokes Cy.
    RevokeCy,
}

fn recurrence_ops() -> impl Strategy<Value = Vec<RecurrenceOp>> {
    let by = || 0..REC_MEMBERS;
    let rec = || 0..REC_PICKS;
    let make = (
        by(),
        0..REC_TEXTS.len(),
        0..REC_ZONES.len(),
        prop::option::of(0..REC_MEMBERS),
    )
        .prop_map(|(by, text, tz, assignee)| RecurrenceOp::Make {
            by,
            text,
            tz,
            assignee,
        });
    let pass = any::<bool>().prop_map(|twice| RecurrenceOp::Pass { twice });
    // Mostly short waits, so restores fall in their window, and some long
    // ones, so periods queue behind an open copy.
    let wait = prop_oneof![3 => 1..20i64, 1 => 60..600i64]
        .prop_map(|minutes| RecurrenceOp::Wait { minutes });
    let how = prop_oneof![
        Just(Closing::Done),
        Just(Closing::Canceled),
        Just(Closing::Delete)
    ];
    let close = (rec(), how).prop_map(|(rec, how)| RecurrenceOp::Close { rec, how });
    let reopen = rec().prop_map(|rec| RecurrenceOp::Reopen { rec });
    let pause = (by(), rec(), any::<bool>()).prop_map(|(by, rec, paused)| RecurrenceOp::Pause {
        by,
        rec,
        paused,
    });
    let rule = (by(), rec(), 0..REC_TEXTS.len()).prop_map(|(by, rec, text)| RecurrenceOp::Rule {
        by,
        rec,
        text,
    });
    let zone = (by(), rec(), 0..REC_ZONES.len()).prop_map(|(by, rec, tz)| RecurrenceOp::Zone {
        by,
        rec,
        tz,
    });
    let retitle = (by(), rec()).prop_map(|(by, rec)| RecurrenceOp::Retitle { by, rec });
    let delete = (by(), rec()).prop_map(|(by, rec)| RecurrenceOp::Delete { by, rec });
    let restore = (by(), rec()).prop_map(|(by, rec)| RecurrenceOp::Restore { by, rec });
    prop::collection::vec(
        prop_oneof![
            2 => make,
            6 => pass,
            5 => wait,
            3 => close,
            1 => reopen,
            2 => pause,
            1 => rule,
            1 => zone,
            1 => retitle,
            1 => delete,
            2 => restore,
            1 => Just(RecurrenceOp::RevokeCy),
        ],
        1..40,
    )
}

/// What law 29 expects of one recurrence, kept apart from the store.
struct ExpectedRecurrence {
    id: String,
    maker: usize,
    text: &'static str,
    tz: &'static str,
    starts_at: i64,
    /// No period before it counts: set when the recurrence is made, resumed,
    /// given a new rule, restored or taken over.
    counts_from: i64,
    last_at: Option<i64>,
    paused: bool,
    deleted_at: Option<i64>,
    title: String,
    assignee: Option<usize>,
    /// Ada reopened one of its copies, so two may be open.
    reopened: bool,
}

impl ExpectedRecurrence {
    /// The period its next copy stands for, once its time has come.
    fn due(&self, now: i64) -> Option<i64> {
        let plan = zirkular::recur::plan(self.text, self.tz, Some(self.starts_at), now).unwrap();
        let after_last = self.last_at.map_or(i64::MIN, |at| at + 1);
        let floor = self.starts_at.max(self.counts_from).max(after_last);
        let next = plan.schedule.periods_from(floor).next();
        next.filter(|at| *at <= now)
    }

    fn day(&self, at: i64) -> String {
        let plan = zirkular::recur::plan(self.text, self.tz, Some(self.starts_at), at).unwrap();
        plan.schedule.day(at)
    }
}

fn copies_of(store: &SqliteStore, recurrence: &str) -> Vec<Issue> {
    let mut copies = store
        .issues(&IssueFilter {
            recurrence: Some(recurrence.into()),
            ..IssueFilter::default()
        })
        .unwrap();
    copies.sort_by_key(|issue| issue.number);
    copies
}

fn act_as(
    store: &SqliteStore,
    member: &str,
    command: &Command,
    now: i64,
) -> zirkular::Result<Vec<Event>> {
    let actor = Actor::Member(member.into());
    store.transact(&mut |tx| apply_here(tx, &actor, command, now))
}

/// Move a copy: its assignee does, as only they may, else `member`. A revoked
/// assignee no longer acts, and anyone may move what they hold.
fn set_status(store: &SqliteStore, member: &str, copy: &Issue, status: Status, now: i64) {
    let command = Command::UpdateIssue {
        key: copy.key.clone(),
        patch: IssuePatch {
            status: Some(status),
            ..IssuePatch::default()
        },
    };
    let mover = copy
        .assignee_id
        .as_deref()
        .filter(|id| {
            store
                .member(id)
                .unwrap()
                .is_some_and(|m| m.revoked_at.is_none())
        })
        .unwrap_or(member);
    act_as(store, mover, &command, now).unwrap();
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 29. The server makes a copy only when no copy of the recurrence is
    /// open; each period gets at most one copy, in order, never before its
    /// time, in its maker's name and with no Inbox row; a pause, a delete, a
    /// rule change and a maker who leaves skip periods and no copy is made
    /// late for them. Replay rebuilds the same recurrences without the
    /// scheduler.
    #[test]
    fn law_29_recurrences(ops in recurrence_ops()) {
        let store = run(&setup(), |_, _| {});
        let mut now = REC_START;
        let cy = Command::JoinHuman {
            name: "Cy".into(),
            email: "cy@x.io".into(),
            role: None,
            password_hash: "hash".into(),
        };
        store.transact(&mut |tx| apply_here(tx, &Actor::System, &cy, now)).unwrap();
        let world = world_of(&store);
        let id_of = |name: &str| world.members.iter().find(|m| m.name == name).unwrap().id.clone();
        let members = [id_of("Ada"), id_of("Bot"), id_of("Cy")];
        let project = world.projects.iter().find(|p| p.key == "ZIR").unwrap().id.clone();
        let inboxes = |store: &SqliteStore| -> Vec<Vec<InboxRow>> {
            members.iter().map(|m| store.inbox(m).unwrap()).collect()
        };
        let mut cy_revoked = false;
        let mut recs: Vec<ExpectedRecurrence> = Vec::new();

        for (n, op) in ops.iter().enumerate() {
            let active = |by: usize| by != REC_CY || !cy_revoked;
            let maker_left = |r: &ExpectedRecurrence| !active(r.maker);
            let before = state(&store).0.len();
            // What the op did and whether the model expected it to work;
            // None when the op found nothing to act on.
            let outcome: Option<(zirkular::Result<Vec<Event>>, bool)> = match op {
                RecurrenceOp::Make { by, text, tz, assignee } => {
                    let draft = RecurrenceDraft {
                        project_id: project.clone(),
                        text: REC_TEXTS[*text].into(),
                        tz: Some(REC_ZONES[*tz].into()),
                        title: Some(format!("Copy {n}")),
                        assignee_id: assignee.map(|a| members[a].clone()),
                        ..RecurrenceDraft::default()
                    };
                    let made = act_as(&store, &members[*by], &Command::CreateRecurrence(draft), now);
                    if let Ok(events) = &made {
                        recs.push(ExpectedRecurrence {
                            id: events[0].payload["id"].as_str().unwrap().to_string(),
                            maker: *by,
                            text: REC_TEXTS[*text],
                            tz: REC_ZONES[*tz],
                            starts_at: now,
                            counts_from: now,
                            last_at: None,
                            paused: false,
                            deleted_at: None,
                            title: format!("Copy {n}"),
                            assignee: *assignee,
                            reopened: false,
                        });
                    }
                    Some((made, active(*by) && assignee.is_none_or(active)))
                }
                RecurrenceOp::Pass { twice } => {
                    let inboxes_before = inboxes(&store);
                    let expected: BTreeMap<String, i64> = recs
                        .iter()
                        .filter(|r| r.deleted_at.is_none() && !r.paused && !maker_left(r))
                        .filter(|r| !copies_of(&store, &r.id).iter().any(|c| zirkular::relations::is_open(c.status)))
                        .filter_map(|r| r.due(now).map(|at| (r.id.clone(), at)))
                        .collect();
                    let (written, failed) = zirkular::apply::recurrences::create_due_copies(&store, now).unwrap();
                    prop_assert!(failed.is_empty(), "{:?}", failed);
                    let made: BTreeMap<String, i64> = written
                        .iter()
                        .map(|e| {
                            prop_assert_eq!(&e.kind, events::ISSUE_CREATED);
                            let id = e.payload["recurrence_id"].as_str().unwrap().to_string();
                            Ok((id, e.payload["occurrence_at"].as_i64().unwrap()))
                        })
                        .collect::<Result<_, TestCaseError>>()?;
                    prop_assert_eq!(&made, &expected, "the copies made at {}", now);
                    for event in &written {
                        let id = event.payload["recurrence_id"].as_str().unwrap();
                        let r = recs.iter_mut().find(|r| r.id == id).unwrap();
                        let at = made[id];
                        prop_assert!(at <= event.at, "a copy for {} made at {}", at, event.at);
                        prop_assert!(r.last_at.is_none_or(|last| at > last), "{} after {:?}", at, r.last_at);
                        prop_assert_eq!(&event.actor, &members[r.maker]);
                        let key = event.issue_key.as_deref().unwrap();
                        let copy = store.issue(&store.id_of(key)).unwrap().unwrap();
                        prop_assert_eq!(copy.status, Status::Todo);
                        prop_assert_eq!(&copy.title, &r.title);
                        prop_assert_eq!(copy.due_date, Some(r.day(at)));
                        let assignee = r.assignee.filter(|a| active(*a)).map(|a| members[a].clone());
                        prop_assert_eq!(copy.assignee_id, assignee);
                        r.last_at = Some(at);
                    }
                    prop_assert_eq!(inboxes(&store), inboxes_before, "a copy reached an Inbox");
                    if *twice {
                        let (again, _) = zirkular::apply::recurrences::create_due_copies(&store, now).unwrap();
                        prop_assert!(again.is_empty(), "a second pass wrote {:?}", again);
                    }
                    None
                }
                RecurrenceOp::Wait { minutes } => {
                    now += minutes * MINUTE;
                    None
                }
                RecurrenceOp::Close { rec, how } => {
                    let open = nth(&recs, *rec).and_then(|r| {
                        copies_of(&store, &r.id).into_iter().find(|c| zirkular::relations::is_open(c.status))
                    });
                    if let Some(copy) = open {
                        match how {
                            Closing::Done => set_status(&store, &members[REC_ADA], &copy, Status::Done, now),
                            Closing::Canceled => set_status(&store, &members[REC_ADA], &copy, Status::Canceled, now),
                            Closing::Delete => {
                                let delete = Command::DeleteIssue { key: copy.key.clone() };
                                act_as(&store, &members[REC_ADA], &delete, now).unwrap();
                            }
                        }
                    }
                    None
                }
                RecurrenceOp::Reopen { rec } => {
                    let index = *rec % recs.len().max(1);
                    if let Some(r) = recs.get_mut(index) {
                        let closed = copies_of(&store, &r.id)
                            .into_iter()
                            .rfind(|c| !zirkular::relations::is_open(c.status));
                        if let Some(copy) = closed {
                            set_status(&store, &members[REC_ADA], &copy, Status::Todo, now);
                            r.reopened = true;
                        }
                    }
                    None
                }
                RecurrenceOp::Pause { by, rec, paused } => {
                    let patch = RecurrencePatch { paused: Some(*paused), ..RecurrencePatch::default() };
                    update(&store, &members, &mut recs, *by, *rec, patch, now, active, |r| {
                        let resumed = r.paused && !*paused;
                        r.paused = *paused;
                        resumed
                    })
                }
                RecurrenceOp::Rule { by, rec, text } => {
                    let patch = RecurrencePatch { text: Some(REC_TEXTS[*text].into()), ..RecurrencePatch::default() };
                    update(&store, &members, &mut recs, *by, *rec, patch, now, active, |r| {
                        let changed = r.text != REC_TEXTS[*text];
                        r.text = REC_TEXTS[*text];
                        changed
                    })
                }
                RecurrenceOp::Zone { by, rec, tz } => {
                    let patch = RecurrencePatch { tz: Some(REC_ZONES[*tz].into()), ..RecurrencePatch::default() };
                    update(&store, &members, &mut recs, *by, *rec, patch, now, active, |r| {
                        let changed = r.tz != REC_ZONES[*tz];
                        r.tz = REC_ZONES[*tz];
                        changed
                    })
                }
                RecurrenceOp::Retitle { by, rec } => {
                    let title = format!("Copy {n}");
                    let patch = RecurrencePatch { title: Some(title.clone()), ..RecurrencePatch::default() };
                    update(&store, &members, &mut recs, *by, *rec, patch, now, active, |r| {
                        r.title = title.clone();
                        false
                    })
                }
                RecurrenceOp::Delete { by, rec } => {
                    let index = *rec % recs.len().max(1);
                    recs.get_mut(index).map(|r| {
                        let deleted = act_as(&store, &members[*by], &Command::DeleteRecurrence { id: r.id.clone() }, now);
                        let expected = active(*by) && r.deleted_at.is_none();
                        if deleted.is_ok() {
                            r.deleted_at = Some(now);
                        }
                        (deleted, expected)
                    })
                }
                RecurrenceOp::Restore { by, rec } => {
                    let index = *rec % recs.len().max(1);
                    let maker_gone = recs.get(index).is_some_and(maker_left);
                    let assignee_gone = recs.get(index).is_some_and(|r| r.assignee.is_some_and(|a| !active(a)));
                    recs.get_mut(index).map(|r| {
                        let restored = act_as(&store, &members[*by], &Command::RestoreRecurrence { id: r.id.clone() }, now);
                        let elapsed = r.deleted_at.map(|at| now - at);
                        // At the window's last millisecond either answer is fair.
                        let expected = match elapsed {
                            Some(e) if e == RESTORE_WINDOW_MS => restored.is_ok(),
                            Some(e) => active(*by) && e < RESTORE_WINDOW_MS,
                            None => false,
                        };
                        if restored.is_ok() {
                            r.deleted_at = None;
                            r.counts_from = now;
                            if maker_gone {
                                r.maker = *by;
                            }
                            if assignee_gone {
                                r.assignee = None;
                            }
                        }
                        (restored, expected)
                    })
                }
                RecurrenceOp::RevokeCy => {
                    if !cy_revoked {
                        let revoke = Command::RemoveMember { member: members[REC_CY].clone() };
                        act_as(&store, &members[REC_ADA], &revoke, now).unwrap();
                        cy_revoked = true;
                    }
                    None
                }
            };
            if let Some((result, expected)) = outcome {
                prop_assert_eq!(result.is_ok(), expected, "{:?} gave {:?}", op, result);
                if result.is_err() {
                    prop_assert_eq!(state(&store).0.len(), before, "a refused {:?} wrote", op);
                }
            }
            for r in recs.iter().filter(|r| !r.reopened) {
                let open = copies_of(&store, &r.id).into_iter().filter(|c| zirkular::relations::is_open(c.status)).count();
                prop_assert!(open <= 1, "{} has {} open copies", r.id, open);
            }
        }

        let live = (state(&store), store.recurrences(None).unwrap());
        store.rebuild_projections().unwrap();
        prop_assert_eq!((state(&store), store.recurrences(None).unwrap()), live);
    }
}

/// `by` patches the n-th recurrence, and the model follows: `change` applies
/// the patch to it and says whether periods count again from now. A member
/// who edits a recurrence whose maker left takes it over, from now.
#[allow(clippy::too_many_arguments)]
fn update(
    store: &SqliteStore,
    members: &[String; REC_MEMBERS],
    recs: &mut [ExpectedRecurrence],
    by: usize,
    rec: usize,
    patch: RecurrencePatch,
    now: i64,
    active: impl Fn(usize) -> bool,
    change: impl FnOnce(&mut ExpectedRecurrence) -> bool,
) -> Option<(zirkular::Result<Vec<Event>>, bool)> {
    let index = rec % recs.len().max(1);
    let r = recs.get_mut(index)?;
    let command = Command::UpdateRecurrence {
        id: r.id.clone(),
        patch,
    };
    let updated = act_as(store, &members[by], &command, now);
    let expected = active(by) && r.deleted_at.is_none();
    if updated.is_ok() {
        let maker_left = !active(r.maker);
        if change(r) || maker_left {
            r.counts_from = now;
        }
        if maker_left {
            r.maker = by;
        }
    }
    Some((updated, expected))
}

// ---------------------------------------------------------------------------
// Several workspaces
// ---------------------------------------------------------------------------

/// Who a town starts with, all in the first workspace, which Ada owns.
const TOWN_START: [(&str, Kind); 5] = [
    ("Ada", Kind::Human),
    ("Cy", Kind::Human),
    ("Bot", Kind::Agent),
    ("Eve", Kind::Human),
    ("Kit", Kind::Agent),
];
/// The slugs a workspace asks for: some are taken, one is malformed, one is reserved.
const TOWN_SLUGS: [&str; 6] = ["zirkular", "home", "club", "Not A Slug", "attic", "login"];
/// Whoever arrives or signs up is called like a workspace may be.
const TOWN_ARRIVAL: &str = "Attic";
const TOWN_ARRIVAL_SLUG: &str = "attic";
/// A workspace nobody made.
const NOWHERE: &str = "nowhere";

/// The workspace a call names.
#[derive(Debug, Clone, Copy)]
enum At {
    Unnamed,
    Nowhere,
    /// By index into the workspaces there are, the caller's or not.
    Home(usize),
    /// The one the thing named is in, or else one the caller owns or is in.
    Right,
}

/// What a member makes or changes inside a workspace.
#[derive(Debug, Clone)]
enum Work {
    /// With one of a few keys, so that workspaces have the same ones.
    Project {
        key: usize,
    },
    Label {
        name: usize,
    },
    /// The project opens to one agent, or to all of its workspace. A personal
    /// one is opened by its owner.
    Open {
        project: usize,
        to: Option<usize>,
    },
    /// Named by the id of its project, so no workspace has to be.
    Issue {
        project: usize,
        /// With a label of the workspace, if it has one.
        labelled: bool,
    },
    /// Names an account and, by its key, an issue.
    Comment {
        issue: usize,
        about: usize,
        named: usize,
    },
    Assign {
        issue: usize,
        to: usize,
    },
    Ask {
        issue: usize,
        to: usize,
    },
    Claim {
        issue: usize,
    },
    Read {
        issue: usize,
    },
}

/// One step of a town. Accounts, workspaces and codes are indexes into what
/// there is, wrapping around.
#[derive(Debug, Clone)]
enum TownOp {
    Create {
        by: usize,
        slug: usize,
    },
    Rename {
        by: usize,
        at: At,
        slug: usize,
    },
    SetRole {
        by: usize,
        at: At,
        who: usize,
        role: WorkspaceRole,
    },
    Remove {
        by: usize,
        at: At,
        who: usize,
    },
    MakeCode {
        by: usize,
        at: At,
        kind: CodeKind,
    },
    /// Someone with an account redeems a code.
    Redeem {
        by: usize,
        code: usize,
    },
    /// Someone without one does.
    Arrive {
        code: usize,
    },
    /// Someone without one or a code signs up, where that is open.
    SignUp,
    /// `None` is the operator.
    EndAccount {
        by: Option<usize>,
        who: usize,
    },
    /// The whole workspace goes.
    Delete {
        by: usize,
        at: At,
    },
    /// By one of who owned it, or by anyone.
    Restore {
        by: usize,
        owner: bool,
        home: usize,
    },
    /// A project goes to another workspace: one of those that can, or any.
    Transfer {
        by: usize,
        can: bool,
        at: At,
        project: usize,
        to: usize,
    },
    Work {
        by: usize,
        at: At,
        what: Work,
    },
    Wait {
        minutes: i64,
    },
}

fn town_ops() -> impl Strategy<Value = Vec<TownOp>> {
    let who = || 0..7usize;
    let at = || {
        prop_oneof![
            4 => Just(At::Unnamed),
            1 => Just(At::Nowhere),
            4 => (0..4usize).prop_map(At::Home),
            8 => Just(At::Right),
        ]
    };
    let slug = || 0..TOWN_SLUGS.len();
    let role = prop_oneof![Just(WorkspaceRole::Owner), Just(WorkspaceRole::Member)];
    let kind = prop_oneof![3 => Just(CodeKind::Invite), 2 => Just(CodeKind::Connect)];
    let issue = || 0..12usize;
    let what = prop_oneof![
        3 => (0..TOWN_KEYS.len()).prop_map(|key| Work::Project { key }),
        1 => (0..TOWN_LABELS.len()).prop_map(|name| Work::Label { name }),
        2 => (0..12usize, prop::option::of(who()))
            .prop_map(|(project, to)| Work::Open { project, to }),
        4 => (0..12usize, any::<bool>())
            .prop_map(|(project, labelled)| Work::Issue { project, labelled }),
        3 => (issue(), who(), issue())
            .prop_map(|(issue, about, named)| Work::Comment { issue, about, named }),
        2 => (issue(), who()).prop_map(|(issue, to)| Work::Assign { issue, to }),
        // Only a human is asked: those a town starts with.
        4 => (issue(), prop::sample::select(vec![0usize, 1, 3]))
            .prop_map(|(issue, to)| Work::Ask { issue, to }),
        1 => issue().prop_map(|issue| Work::Claim { issue }),
        1 => issue().prop_map(|issue| Work::Read { issue }),
    ];
    let op = prop_oneof![
        3 => (who(), slug()).prop_map(|(by, slug)| TownOp::Create { by, slug }),
        1 => (who(), at(), slug()).prop_map(|(by, at, slug)| TownOp::Rename { by, at, slug }),
        3 => (who(), at(), who(), role)
            .prop_map(|(by, at, who, role)| TownOp::SetRole { by, at, who, role }),
        3 => (who(), at(), who()).prop_map(|(by, at, who)| TownOp::Remove { by, at, who }),
        5 => (who(), at(), kind).prop_map(|(by, at, kind)| TownOp::MakeCode { by, at, kind }),
        6 => (who(), 0..5usize).prop_map(|(by, code)| TownOp::Redeem { by, code }),
        2 => (0..5usize).prop_map(|code| TownOp::Arrive { code }),
        1 => Just(TownOp::SignUp),
        1 => (prop::option::weighted(0.3, who()), who())
            .prop_map(|(by, who)| TownOp::EndAccount { by, who }),
        3 => (who(), at()).prop_map(|(by, at)| TownOp::Delete { by, at }),
        3 => (who(), prop::bool::weighted(0.7), 0..4usize)
            .prop_map(|(by, owner, home)| TownOp::Restore { by, owner, home }),
        4 => (who(), prop::bool::weighted(0.7), at(), 0..12usize, 0..4usize).prop_map(
            |(by, can, at, project, to)| TownOp::Transfer { by, can, at, project, to }
        ),
        12 => (who(), at(), what).prop_map(|(by, at, what)| TownOp::Work { by, at, what }),
        1 => (1..8i64).prop_map(|minutes| TownOp::Wait { minutes }),
    ];
    // Two workspaces with work in both and Bot and Eve in the two of them, so
    // that a short run already crosses them.
    let work = |by, home, what| TownOp::Work {
        by,
        at: At::Home(home),
        what,
    };
    let code = |kind| TownOp::MakeCode {
        by: 1,
        at: At::Home(1),
        kind,
    };
    let start = vec![
        TownOp::Create { by: 1, slug: 1 },
        code(CodeKind::Connect),
        TownOp::Redeem { by: 2, code: 0 },
        code(CodeKind::Invite),
        TownOp::Redeem { by: 3, code: 0 },
        work(0, 0, Work::Project { key: 0 }),
        work(1, 1, Work::Project { key: 0 }),
        work(
            0,
            0,
            Work::Issue {
                project: 0,
                labelled: false,
            },
        ),
        work(
            1,
            1,
            Work::Issue {
                project: 1,
                labelled: false,
            },
        ),
        // One that can go anywhere, with a label and a question to Eve.
        work(0, 0, Work::Label { name: 0 }),
        work(0, 0, Work::Project { key: 1 }),
        work(
            0,
            0,
            Work::Issue {
                project: 2,
                labelled: true,
            },
        ),
        work(2, 0, Work::Ask { issue: 2, to: 3 }),
    ];
    prop::collection::vec(op, 1..40).prop_map(move |ops| [start.clone(), ops].concat())
}

struct TownAccount {
    id: String,
    kind: Kind,
    ended: bool,
}

struct TownHome {
    id: String,
    slug: String,
    name: String,
    /// Everyone who ever came in, by account: their role, or `None` once they left.
    roles: BTreeMap<usize, Option<WorkspaceRole>>,
    labels: BTreeSet<String>,
    /// When it was deleted, and who was in it then.
    deleted: Option<(i64, BTreeMap<usize, WorkspaceRole>)>,
}

impl TownHome {
    /// Nobody has its slug, and it can come back to it.
    fn restorable(&self, now: i64) -> bool {
        (self.deleted.as_ref()).is_some_and(|(at, _)| now - at <= RESTORE_WINDOW_MS)
    }
}

struct TownProject {
    id: String,
    key: String,
    home: usize,
    owner: Option<usize>,
    /// The agents it is open to, when that is not every one of the workspace.
    agents: Option<BTreeSet<usize>>,
    /// Text that only what is in this project contains.
    marks: Vec<String>,
    /// The workspaces it was in before, each with the `seq` at which it left.
    was: Vec<(i64, usize)>,
    /// Who did something in it or was named there before it last left one.
    brought: BTreeSet<usize>,
}

impl TownProject {
    /// The workspace it was in at an event of its own.
    fn home_at(&self, seq: i64) -> usize {
        let left = self.was.iter().find(|(at, _)| *at >= seq);
        left.map_or(self.home, |(_, from)| *from)
    }

    /// Law 11: whether a workspace can use its key for another project.
    fn keeps_key_in(&self, home: usize) -> bool {
        self.home == home || self.was.iter().any(|(_, from)| *from == home)
    }
}

struct TownCode {
    hash: String,
    kind: CodeKind,
    home: usize,
    maker: usize,
    at: i64,
    used: bool,
}

/// What the laws say of several workspaces, kept without asking the store.
struct Town {
    store: SqliteStore,
    now: i64,
    accounts: Vec<TownAccount>,
    homes: Vec<TownHome>,
    projects: Vec<TownProject>,
    /// Every issue made, and its project.
    issues: Vec<(IssueId, usize)>,
    labelled: BTreeMap<IssueId, String>,
    /// What was said on every issue, and the key each comment names.
    said: BTreeMap<IssueId, Vec<(String, String)>>,
    codes: Vec<TownCode>,
    /// The workspace of every event that has one, by `seq`.
    home_of: BTreeMap<i64, usize>,
}

/// How a step went, with what the model said it should do: the code of the
/// refusal, or `None` for work whose own rules are other laws'.
struct Told {
    op: TownOp,
    expected: Option<Result<(), &'static str>>,
    result: Result<Vec<Event>, Error>,
    /// The log before the step.
    before: usize,
    after: usize,
}

impl Town {
    fn new() -> Town {
        let mut town = Town {
            store: SqliteStore::open_in_memory_copy().unwrap(),
            now: CLOCK_START,
            accounts: vec![],
            homes: vec![],
            projects: vec![],
            issues: vec![],
            labelled: BTreeMap::new(),
            said: BTreeMap::new(),
            codes: vec![],
            home_of: BTreeMap::new(),
        };
        let first = town.store.workspaces().unwrap().remove(0);
        town.homes.push(TownHome {
            id: first.id,
            slug: first.slug,
            name: first.name,
            roles: BTreeMap::new(),
            labels: BTreeSet::new(),
            deleted: None,
        });
        for (name, kind) in TOWN_START {
            let events = town.give(&Actor::System, None, &join(name, kind)).unwrap();
            town.arrived(&events, kind, 0);
        }
        // What opening the store and each arrival wrote.
        for event in log(&town.store) {
            if !event.kind.starts_with("member.") {
                town.home_of.insert(event.seq, 0);
            }
        }
        town
    }

    fn give(
        &self,
        actor: &Actor,
        workspace: Option<&str>,
        command: &Command,
    ) -> Result<Vec<Event>, Error> {
        self.store
            .transact(&mut |tx| apply_to_in(tx, actor, workspace, command, self.now))
    }

    fn actor(&self, account: usize) -> Actor {
        Actor::Member(self.accounts[account].id.clone())
    }

    /// The workspaces an account is in now, the oldest first.
    fn homes_of(&self, account: usize) -> Vec<usize> {
        (0..self.homes.len())
            .filter(|h| self.role(*h, account).is_some())
            .collect()
    }

    fn role(&self, home: usize, account: usize) -> Option<WorkspaceRole> {
        self.homes[home].roles.get(&account).copied().flatten()
    }

    fn owners(&self, home: usize) -> Vec<usize> {
        let roles = self.homes[home].roles.iter();
        roles
            .filter(|(_, role)| **role == Some(WorkspaceRole::Owner))
            .map(|(account, _)| *account)
            .collect()
    }

    fn slug(&self, at: At) -> Option<String> {
        match at {
            At::Unnamed => None,
            At::Nowhere => Some(NOWHERE.into()),
            At::Home(n) => Some(self.homes[self.home(n)].slug.clone()),
            At::Right => unreachable!("aimed at a workspace first"),
        }
    }

    /// The workspace the slug of the nth one means: it, or since it was deleted
    /// the one that has its slug now.
    fn home(&self, n: usize) -> usize {
        let n = n % self.homes.len();
        let slug = &self.homes[n].slug;
        let has_it = |h: &TownHome| h.deleted.is_none() && h.slug == *slug;
        self.homes.iter().position(has_it).unwrap_or(n)
    }

    fn has_shared_projects(&self, home: usize) -> bool {
        (self.projects.iter()).any(|p| p.home == home && p.owner.is_none())
    }

    /// Law 11: whether a workspace has, or had, a project with a key.
    fn key_used(&self, home: usize, key: &str) -> bool {
        (self.projects.iter()).any(|p| p.key == key && p.keeps_key_in(home))
    }

    /// Law 34: the workspaces an account can take a project to.
    fn takers(&self, by: usize, project: usize) -> Vec<usize> {
        let it = &self.projects[project];
        let owns = |h: &usize| self.owners(*h).contains(&by);
        if it.owner.is_some() || !owns(&it.home) {
            return vec![];
        }
        let free = |h: &usize| {
            let mut others = (0..self.projects.len()).filter(|p| *p != project);
            !others.any(|p| self.projects[p].key == it.key && self.projects[p].keeps_key_in(*h))
        };
        let homes = (0..self.homes.len()).filter(|h| *h != it.home);
        homes.filter(owns).filter(free).collect()
    }

    /// Law 11: whether a workspace has a slug, or can still come back to it.
    fn slug_taken(&self, slug: &str) -> bool {
        (self.homes.iter())
            .any(|h| h.slug == slug && (h.deleted.is_none() || h.restorable(self.now)))
    }

    /// The step with the workspace that `At::Right` stands for.
    fn aimed(&self, op: &TownOp) -> TownOp {
        let mut op = op.clone();
        if let TownOp::Transfer {
            by,
            can,
            project,
            to,
            ..
        } = &mut op
        {
            let mut able = vec![];
            for p in 0..self.projects.len() {
                for account in 0..self.accounts.len() {
                    let takers = self.takers(account, p).into_iter();
                    able.extend(takers.map(|h| (account, p, h)));
                }
            }
            if *can && !able.is_empty() {
                (*by, *project, *to) = able[*project % able.len()];
            } else {
                *project = self.project_at(*project);
            }
        }
        let owner = match &op {
            TownOp::Work {
                what: Work::Open { project, .. },
                ..
            } => self.projects[self.project_at(*project)].owner,
            _ => None,
        };
        let place = match &op {
            TownOp::Work { what, .. } => match what {
                Work::Issue { project, .. } | Work::Open { project, .. } => {
                    Some(self.projects[self.project_at(*project)].home)
                }
                Work::Comment { issue, .. }
                | Work::Assign { issue, .. }
                | Work::Ask { issue, .. }
                | Work::Claim { issue }
                | Work::Read { issue } => {
                    let (_, project) = self.issues[issue % self.issues.len().max(1)];
                    Some(self.projects[project].home)
                }
                Work::Project { .. } | Work::Label { .. } => None,
            },
            // The last of theirs that nothing keeps from going.
            TownOp::Delete { by, .. } => {
                let by = by % self.accounts.len();
                let mut homes = self.homes_of(by).into_iter().rev();
                homes.find(|h| self.owners(*h).contains(&by) && !self.has_shared_projects(*h))
            }
            TownOp::Transfer { project, .. } => Some(self.projects[*project].home),
            _ => None,
        };
        if let TownOp::Restore { by, owner, home } = &mut op {
            let gone = |h: &usize| self.homes[*h].deleted.is_some();
            let gone: Vec<usize> = (0..self.homes.len()).filter(gone).collect();
            *home = match gone.len() {
                0 => *home % self.homes.len(),
                some => gone[*home % some],
            };
            let seats = self.homes[*home]
                .deleted
                .iter()
                .flat_map(|(_, there)| there);
            let mut owners = seats.filter(|(_, role)| **role == WorkspaceRole::Owner);
            if let (true, Some((account, _))) = (*owner, owners.next()) {
                *by = *account;
            }
        }
        if let TownOp::Rename { by, at, .. }
        | TownOp::SetRole { by, at, .. }
        | TownOp::Remove { by, at, .. }
        | TownOp::MakeCode { by, at, .. }
        | TownOp::Delete { by, at }
        | TownOp::Transfer { by, at, .. }
        | TownOp::Work { by, at, .. } = &mut op
        {
            *by = owner.unwrap_or(*by);
            if matches!(at, At::Right) {
                let by = *by % self.accounts.len();
                let homes = self.homes_of(by);
                let owned = homes.iter().find(|h| self.owners(**h).contains(&by));
                let home = place.or(owned.copied()).or(homes.first().copied());
                *at = At::Home(home.unwrap_or(0));
            }
        }
        op
    }

    /// The projects open to all come first, then the personal ones.
    fn project_at(&self, project: usize) -> usize {
        let (mut all, personal): (Vec<usize>, Vec<usize>) =
            (0..self.projects.len()).partition(|p| self.projects[*p].owner.is_none());
        all.extend(personal);
        all[project % all.len()]
    }

    /// Law 33: whether a call may come from this account and name this workspace.
    fn admitted(&self, by: usize, at: At) -> Result<(), &'static str> {
        if self.accounts[by].ended {
            return Err("unauthenticated");
        }
        match at {
            At::Unnamed => Ok(()),
            At::Nowhere => Err("not_found"),
            At::Right => unreachable!("aimed at a workspace first"),
            At::Home(n) => (self.role(self.home(n), by)).map(|_| ()).ok_or("not_found"),
        }
    }

    /// Law 33: the workspace a call that needs one runs in.
    fn lands(&self, by: usize, at: At) -> Result<usize, &'static str> {
        self.admitted(by, at)?;
        match (at, self.homes_of(by).as_slice()) {
            (At::Home(n), _) => Ok(self.home(n)),
            (_, [only]) => Ok(*only),
            (_, []) => Err("forbidden"),
            (_, _) => Err("invalid"),
        }
    }

    /// Laws 6 and 31: the same, for what only an owner does.
    fn owned(&self, by: usize, at: At) -> Result<usize, &'static str> {
        self.admitted(by, at)?;
        if self.accounts[by].kind == Kind::Agent {
            return Err("human_only");
        }
        let home = self.lands(by, at)?;
        match self.role(home, by) {
            Some(WorkspaceRole::Owner) => Ok(home),
            _ => Err("forbidden"),
        }
    }

    /// Law 32: the workspace a code lets in to.
    fn opens(&self, code: Option<usize>) -> Result<usize, &'static str> {
        let code = &self.codes[code.ok_or("not_found")?];
        let good = !code.used
            && self.now < code.at + code.kind.ttl_ms()
            && self.role(code.home, code.maker).is_some();
        good.then_some(code.home).ok_or("conflict")
    }

    fn slug_problem(&self, slug: &str) -> Option<&'static str> {
        if slug.contains(' ') || slug == "login" {
            return Some("invalid");
        }
        self.slug_taken(slug).then_some("conflict")
    }

    /// Whether an account sees a project, in a workspace or in all of theirs.
    fn sees(&self, account: usize, project: usize, only: Option<usize>) -> bool {
        let project = &self.projects[project];
        let home = project.home;
        let open = match self.accounts[account].kind {
            Kind::Human => project.owner.is_none(),
            Kind::Agent => (project.agents.as_ref()).is_none_or(|some| some.contains(&account)),
        };
        only.is_none_or(|o| o == home)
            && self.role(home, account).is_some()
            && match project.owner {
                Some(owner) => self.role(home, owner).is_some() && (owner == account || open),
                None => open,
            }
    }

    /// An account leaves a workspace: no project there lists it any more.
    fn left(&mut self, account: usize, home: usize) {
        self.homes[home].roles.insert(account, None);
        for project in self.projects.iter_mut().filter(|p| p.home == home) {
            if let Some(agents) = &mut project.agents {
                agents.remove(&account);
            }
        }
    }

    /// Everyone an account knows of: who it shares a workspace with, and the
    /// people a project it sees brought from another one.
    fn knows(&self, account: usize, only: Option<usize>) -> BTreeSet<usize> {
        let seen = (0..self.projects.len()).filter(|p| self.sees(account, *p, only));
        let brought = seen.flat_map(|p| self.projects[p].brought.iter().copied());
        brought.chain(self.shares(account, only)).collect()
    }

    /// Itself, and who is or was in its workspaces.
    fn shares(&self, account: usize, only: Option<usize>) -> BTreeSet<usize> {
        let homes = self.homes_of(account).into_iter();
        homes
            .filter(|h| only.is_none_or(|o| o == *h))
            .flat_map(|h| self.homes[h].roles.keys().copied())
            .chain([account])
            .collect()
    }

    fn account(&mut self, events: &[Event], kind: Kind) {
        self.accounts.push(TownAccount {
            id: events[0].payload["id"].as_str().unwrap().to_string(),
            kind,
            ended: false,
        });
    }

    /// A new account came in to `home`.
    fn arrived(&mut self, events: &[Event], kind: Kind, home: usize) {
        self.account(events, kind);
        self.came_in(events, self.accounts.len() - 1, home);
    }

    /// An account came in to `home`: with a first owner if there is none, and
    /// with the personal project it has there if it is its first time.
    fn came_in(&mut self, events: &[Event], account: usize, home: usize) {
        let there = Some(self.homes[home].id.clone());
        let first = self.accounts[account].kind == Kind::Human && self.owners(home).is_empty();
        let role = if first {
            WorkspaceRole::Owner
        } else {
            WorkspaceRole::Member
        };
        self.homes[home].roles.insert(account, Some(role));
        let personal = |e: &&Event| e.kind == events::PROJECT_CREATED && e.workspace_id == there;
        for made in events.iter().filter(personal) {
            self.projects.push(TownProject {
                id: made.payload["id"].as_str().unwrap().to_string(),
                key: made.payload["key"].as_str().unwrap().to_string(),
                home,
                owner: Some(account),
                agents: Some(BTreeSet::new()),
                marks: vec![],
                was: vec![],
                brought: BTreeSet::new(),
            });
        }
    }

    /// The newest account has a workspace of its own too, named after the
    /// person, with the first slug that is free.
    fn settled(&mut self, events: &[Event]) {
        let slug = std::iter::once(TOWN_ARRIVAL_SLUG.to_string())
            .chain((2..).map(|n| format!("{TOWN_ARRIVAL_SLUG}-{n}")))
            .find(|slug| !self.slug_taken(slug))
            .unwrap();
        let made = events.iter().find(|e| e.kind == events::WORKSPACE_CREATED);
        self.homes.push(TownHome {
            id: made.unwrap().payload["id"].as_str().unwrap().into(),
            slug,
            name: TOWN_ARRIVAL.into(),
            roles: BTreeMap::new(),
            labels: BTreeSet::new(),
            deleted: None,
        });
        self.came_in(events, self.accounts.len() - 1, self.homes.len() - 1);
    }

    fn step(&mut self, n: usize, op: &TownOp) -> Told {
        self.now += CLOCK_TICK;
        let op = self.aimed(op);
        let before = self.store.head_seq().unwrap();
        let count = self.accounts.len();
        let word = format!("word{n}x");
        // The workspace whose events these are, when they are all of one.
        let mut home = None;
        let (expected, result) = match op.clone() {
            TownOp::Wait { minutes } => {
                self.now += minutes * MINUTE;
                (Some(Ok(())), Ok(vec![]))
            }
            TownOp::Create { by, slug } => {
                let (by, slug) = (by % count, TOWN_SLUGS[slug]);
                let expected = self.admitted(by, At::Unnamed).and_then(|()| {
                    if self.accounts[by].kind == Kind::Agent {
                        return Err("human_only");
                    }
                    self.slug_problem(slug).map_or(Ok(()), Err)
                });
                let command = Command::CreateWorkspace {
                    name: word.clone(),
                    slug: slug.into(),
                };
                let result = self.give(&self.actor(by), None, &command);
                if let Ok(events) = &result {
                    home = Some(self.homes.len());
                    self.homes.push(TownHome {
                        id: events[0].payload["id"].as_str().unwrap().to_string(),
                        slug: slug.into(),
                        name: word,
                        roles: BTreeMap::new(),
                        labels: BTreeSet::new(),
                        deleted: None,
                    });
                    self.came_in(events, by, self.homes.len() - 1);
                }
                (Some(expected), result)
            }
            TownOp::Rename { by, at, slug } => {
                let (by, slug) = (by % count, TOWN_SLUGS[slug]);
                let expected = self.owned(by, at).and_then(|h| {
                    if self.homes[h].slug == slug {
                        return Ok(h);
                    }
                    self.slug_problem(slug).map_or(Ok(h), Err)
                });
                let command = Command::UpdateWorkspace {
                    name: Some(word.clone()),
                    slug: Some(slug.into()),
                };
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                home = expected.ok();
                if let (Some(h), Ok(_)) = (home, &result) {
                    self.homes[h].name = word;
                    self.homes[h].slug = slug.into();
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::SetRole { by, at, who, role } => {
                let (by, who) = (by % count, who % count);
                let expected = self.owned(by, at).and_then(|h| match self.role(h, who) {
                    None => Err("not_found"),
                    Some(now) if now == role => Ok(h),
                    Some(WorkspaceRole::Owner) if self.owners(h) == [who] => Err("unprocessable"),
                    Some(WorkspaceRole::Member) if self.accounts[who].kind == Kind::Agent => {
                        Err("unprocessable")
                    }
                    Some(_) => Ok(h),
                });
                let member = self.accounts[who].id.clone();
                let command = Command::SetWorkspaceRole { member, role };
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                home = expected.ok();
                if let (Some(h), Ok(_)) = (home, &result) {
                    self.homes[h].roles.insert(who, Some(role));
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::Remove { by, at, who } => {
                let (by, who) = (by % count, who % count);
                let expected = self.owned(by, at).and_then(|h| {
                    if !self.homes[h].roles.contains_key(&who) {
                        return Err("not_found");
                    }
                    if self.owners(h) == [who] {
                        return Err("unprocessable");
                    }
                    Ok(h)
                });
                let member = self.accounts[who].id.clone();
                let command = Command::RemoveMember { member };
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                home = expected.ok();
                if let (Some(h), Ok(_)) = (home, &result) {
                    self.left(who, h);
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::MakeCode { by, at, kind } => {
                let by = by % count;
                let expected = self.admitted(by, at).and_then(|()| {
                    if self.accounts[by].kind == Kind::Agent {
                        return Err("human_only");
                    }
                    self.lands(by, at)
                });
                let hash = hash_secret(&word);
                let code_hash = hash.clone();
                let command = match kind {
                    CodeKind::Invite => Command::CreateInvite { code_hash },
                    _ => Command::CreateConnectCode { code_hash },
                };
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                if let (Ok(home), Ok(_)) = (expected, &result) {
                    self.codes.push(TownCode {
                        hash,
                        kind,
                        home,
                        maker: by,
                        at: self.now,
                        used: false,
                    });
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::Redeem { by, code } => {
                let by = by % count;
                let picked = self.picked(code);
                // Whoever holds the wrong kind of code asks for it as their own.
                let kind = match self.accounts[by].kind {
                    Kind::Human => CodeKind::Invite,
                    Kind::Agent => CodeKind::Connect,
                };
                let fits = picked.filter(|c| self.codes[*c].kind == kind);
                let expected = self.admitted(by, At::Unnamed).and_then(|()| {
                    let home = self.opens(fits)?;
                    if self.role(home, by).is_some() {
                        return Err("conflict");
                    }
                    Ok(home)
                });
                let code_hash = self.hash_of(picked);
                let command = Command::JoinWorkspace { kind, code_hash };
                let result = self.give(&self.actor(by), None, &command);
                home = expected.ok();
                if let (Some(h), Some(code), Ok(events)) = (home, fits, &result) {
                    self.codes[code].used = true;
                    self.came_in(events, by, h);
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::Arrive { code } => {
                let picked = self.picked(code);
                let expected = self.opens(picked);
                let kind = picked.map_or(CodeKind::Invite, |c| self.codes[c].kind);
                let code_hash = self.hash_of(picked);
                let (kind, command) = match kind {
                    CodeKind::Invite => (
                        Kind::Human,
                        Command::AcceptInvite {
                            code_hash,
                            name: TOWN_ARRIVAL.into(),
                            email: format!("{word}@x.io"),
                            password_hash: "hash".into(),
                        },
                    ),
                    _ => (
                        Kind::Agent,
                        Command::Connect {
                            code_hash,
                            name: word.clone(),
                            avatar: GLYPHS[0].into(),
                            avatar_image: None,
                            token_hash: hash_secret(&format!("zkt_{word}")),
                        },
                    ),
                };
                let result = self.give(&Actor::System, None, &command);
                home = expected.ok();
                if let (Some(h), Some(code), Ok(events)) = (home, picked, &result) {
                    self.codes[code].used = true;
                    self.arrived(events, kind, h);
                    if kind == Kind::Human {
                        self.settled(events);
                    }
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::SignUp => {
                let command = Command::SignUp {
                    name: TOWN_ARRIVAL.into(),
                    email: format!("{word}@x.io"),
                    role: None,
                    password_hash: "hash".into(),
                };
                let result = self.give(&Actor::System, None, &command);
                if let Ok(events) = &result {
                    self.account(events, Kind::Human);
                    self.settled(events);
                }
                (Some(Ok(())), result)
            }
            TownOp::EndAccount { by, who } => {
                let who = who % count;
                let by = by.map(|by| by % count);
                let expected = match by {
                    Some(by) if self.accounts[by].ended => Err("unauthenticated"),
                    Some(by) if self.accounts[by].kind == Kind::Agent => Err("human_only"),
                    Some(_) => Err("forbidden"),
                    None if (0..self.homes.len()).any(|h| self.owners(h) == [who]) => {
                        Err("unprocessable")
                    }
                    None => Ok(()),
                };
                let id = self.accounts[who].id.clone();
                let actor = by.map_or(Actor::System, |by| self.actor(by));
                let result = self.give(&actor, None, &Command::EndAccount { id });
                if result.is_ok() {
                    self.accounts[who].ended = true;
                    for home in self.homes_of(who) {
                        self.left(who, home);
                    }
                }
                (Some(expected), result)
            }
            TownOp::Delete { by, at } => {
                let by = by % count;
                let expected = self.owned(by, at).and_then(|h| {
                    let shared = self.has_shared_projects(h);
                    (!shared).then_some(h).ok_or("unprocessable")
                });
                let slug = self.slug(at);
                let result = self.give(&self.actor(by), slug.as_deref(), &Command::DeleteWorkspace);
                if let (Ok(h), Ok(_)) = (expected, &result) {
                    let roles = &mut self.homes[h].roles;
                    let there = roles.iter().filter_map(|(a, role)| Some((*a, (*role)?)));
                    let there = there.collect();
                    roles.values_mut().for_each(|role| *role = None);
                    self.homes[h].deleted = Some((self.now, there));
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::Restore { by, home, .. } => {
                let by = by % count;
                let slug = self.homes[home].slug.clone();
                let expected = self.can_restore(by, home);
                let command = Command::RestoreWorkspace { slug };
                let result = self.give(&self.actor(by), None, &command);
                if let (Ok(h), Ok(_)) = (expected, &result) {
                    let (_, there) = self.homes[h].deleted.take().unwrap();
                    for (account, role) in there {
                        self.homes[h].roles.insert(account, Some(role));
                        if self.accounts[account].ended {
                            self.left(account, h);
                        }
                    }
                }
                (Some(expected.map(|_| ())), result)
            }
            TownOp::Transfer {
                by,
                at,
                project,
                to,
                ..
            } => {
                let (by, to) = (by % count, self.home(to));
                let expected = self.can_transfer(by, at, project, to);
                let command = Command::TransferProject {
                    project: self.projects[project].id.clone(),
                    to: self.homes[to].slug.clone(),
                };
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                if let Ok(events) = &result {
                    home = Some(to);
                    self.transferred(project, to, events.last().unwrap().seq);
                }
                (Some(expected), result)
            }
            TownOp::Work { by, at, what } => {
                let by = by % count;
                let (expected, command) = self.work(by, at, &what, &word);
                let result = self.give(&self.actor(by), self.slug(at).as_deref(), &command);
                if let Ok(events) = &result {
                    home = self.worked(by, at, &what, &word, events);
                }
                (expected, result)
            }
        };
        for event in result.iter().flatten() {
            let named = |id: &str| {
                self.homes
                    .iter()
                    .position(|h| event.payload[id] == h.id.as_str())
            };
            let of_issue = || {
                let issue = event.issue.as_ref()?;
                let (_, project) = self.issues.iter().find(|(i, _)| i == issue)?;
                Some(self.projects[*project].home_at(event.seq))
            };
            let home = match event.kind.as_str() {
                kind if kind.starts_with("member.") => None,
                kind if kind.starts_with("workspace.") => named("id"),
                kind if kind.starts_with("project.") => {
                    let project = |p: &&TownProject| event.payload["id"] == p.id.as_str();
                    (self.projects.iter().find(project)).map(|p| p.home_at(event.seq))
                }
                _ => of_issue().or(home),
            };
            if let Some(home) = home {
                self.home_of.insert(event.seq, home);
            }
        }
        Told {
            op,
            expected,
            result,
            before: usize::try_from(before).unwrap(),
            after: usize::try_from(self.store.head_seq().unwrap()).unwrap(),
        }
    }

    /// Laws 6 and 34: whether an account takes a project to a workspace.
    fn can_transfer(
        &self,
        by: usize,
        at: At,
        project: usize,
        to: usize,
    ) -> Result<(), &'static str> {
        self.admitted(by, at)?;
        if self.accounts[by].kind == Kind::Agent {
            return Err("human_only");
        }
        let only = match at {
            At::Home(n) => Some(self.home(n)),
            _ => None,
        };
        if !self.sees(by, project, only) {
            // It may be a key, and those are named in a workspace.
            return self.lands(by, at).and(Err("not_found"));
        }
        let it = &self.projects[project];
        let owner = Some(WorkspaceRole::Owner);
        match self.role(to, by) {
            _ if it.owner.is_some() => Err("unprocessable"),
            _ if self.role(it.home, by) != owner => Err("forbidden"),
            None => Err("not_found"),
            _ if it.home == to => Err("conflict"),
            role if role != owner => Err("forbidden"),
            _ if !self.takers(by, project).contains(&to) => Err("conflict"),
            _ => Ok(()),
        }
    }

    /// Law 34: the project is in `to` since the event `seq`. The labels in use
    /// are there too, its agents are those who are, and it brings the people
    /// of its history.
    fn transferred(&mut self, project: usize, to: usize, seq: i64) {
        let from = self.projects[project].home;
        for (issue, _) in self.issues.iter().filter(|(_, p)| *p == project) {
            let label = self.labelled.get(issue).cloned();
            self.homes[to].labels.extend(label);
        }
        let there: BTreeSet<usize> = (0..self.accounts.len())
            .filter(|a| self.role(to, *a).is_some())
            .collect();
        let it = &self.projects[project];
        let history = log(&self.store).into_iter().filter(|e| match &e.issue {
            Some(issue) => issue.project() == it.id,
            None => e.kind.starts_with("project.") && e.payload["id"] == it.id.as_str(),
        });
        let history: Vec<(String, String)> =
            history.map(|e| (e.actor, e.payload.to_string())).collect();
        let mut brought = self.homes[from]
            .roles
            .keys()
            .copied()
            .collect::<BTreeSet<_>>();
        brought.extend(&it.brought);
        brought.retain(|a| {
            let id = &self.accounts[*a].id;
            (history.iter()).any(|(actor, payload)| actor == id || payload.contains(id.as_str()))
        });
        let it = &mut self.projects[project];
        it.brought = brought;
        it.was.push((seq, from));
        it.home = to;
        if let Some(agents) = &mut it.agents {
            agents.retain(|a| there.contains(a));
        }
    }

    /// Laws 6 and 17: which workspace comes back when an account asks for the
    /// slug of this one. For whoever was not in it, it was never there.
    fn can_restore(&self, by: usize, home: usize) -> Result<usize, &'static str> {
        self.admitted(by, At::Unnamed)?;
        if self.accounts[by].kind == Kind::Agent {
            return Err("human_only");
        }
        let slug = &self.homes[home].slug;
        let has_it = self.home(home);
        if self.homes[has_it].deleted.is_none() {
            let theirs = self.role(has_it, by).is_some();
            return Err(if theirs { "conflict" } else { "not_found" });
        }
        let had_it =
            |h: &usize| self.homes[*h].slug == *slug && self.homes[*h].restorable(self.now);
        let last = (0..self.homes.len()).find(had_it).ok_or("not_found")?;
        let (_, there) = self.homes[last].deleted.as_ref().unwrap();
        match there.get(&by) {
            Some(WorkspaceRole::Owner) => Ok(last),
            Some(WorkspaceRole::Member) => Err("forbidden"),
            None => Err("not_found"),
        }
    }

    fn picked(&self, code: usize) -> Option<usize> {
        // The newest first, so that a code is often still good.
        let last = self.codes.len().checked_sub(1)?;
        Some(last - code.min(last))
    }

    fn hash_of(&self, code: Option<usize>) -> String {
        code.map_or_else(|| hash_secret("no code"), |c| self.codes[c].hash.clone())
    }

    /// Law 11: the issue a key means in a workspace.
    fn called(&self, key: &str, home: usize) -> Option<usize> {
        let mut issues = self.issues.iter();
        issues.position(|(id, project)| id.key() == key && self.projects[*project].home == home)
    }

    /// The key of an issue, or of one nobody made while there is none.
    fn key_of(&self, issue: usize) -> &str {
        match self.issues.len() {
            0 => NO_TOWN_ISSUE,
            made => self.issues[issue % made].0.key(),
        }
    }

    /// The label a new issue of a project gets, if any.
    fn label_for(&self, project: usize, labelled: bool) -> Option<String> {
        let labels = &self.homes[self.projects[project].home].labels;
        labels.last().filter(|_| labelled).cloned()
    }

    /// The command of a piece of work, with what laws 30 and 33 say of it.
    #[allow(clippy::type_complexity)]
    fn work(
        &self,
        by: usize,
        at: At,
        what: &Work,
        word: &str,
    ) -> (Option<Result<(), &'static str>>, Command) {
        let landed = self.lands(by, at);
        let only = match at {
            At::Home(n) => Some(self.home(n)),
            _ => None,
        };
        // An issue is named by key: in a workspace, and one of its own.
        let issue = |issue: usize| {
            let key = self.key_of(issue);
            let seen = landed.and_then(|home| {
                let here = self.called(key, home);
                let sees = here.is_some_and(|i| self.sees(by, self.issues[i].1, Some(home)));
                sees.then_some(()).ok_or("not_found")
            });
            (key.to_string(), seen)
        };
        // Law 11: once in a workspace, and free in the others.
        let free = |taken: bool| (!taken).then_some(()).ok_or("conflict");
        // Whatever else may refuse it is another law's.
        let unless_refused = |seen: Result<(), &'static str>| seen.err().map(Err);
        let id_of = |account: usize| self.accounts[account % self.accounts.len()].id.clone();
        match *what {
            Work::Project { key } => {
                let key = TOWN_KEYS[key];
                let command = Command::CreateProject {
                    key: key.into(),
                    name: word.into(),
                };
                let expected = landed.and_then(|home| free(self.key_used(home, key)));
                (Some(expected), command)
            }
            Work::Label { name } => {
                let name = TOWN_LABELS[name];
                let command = Command::CreateLabel { name: name.into() };
                let taken = |home: usize| self.homes[home].labels.contains(name);
                (Some(landed.and_then(|home| free(taken(home)))), command)
            }
            Work::Open { project, to } => {
                let project = self.project_at(project);
                let seen = self.admitted(by, at).and_then(|()| {
                    let sees = self.sees(by, project, only);
                    sees.then_some(()).ok_or("not_found")
                });
                let command = Command::SetProjectAgentAccess {
                    project_id: self.projects[project].id.clone(),
                    access: to.map_or(AgentAccess::All, |_| AgentAccess::Selected),
                    agents: to.map(id_of).into_iter().collect(),
                };
                (unless_refused(seen), command)
            }
            Work::Issue { project, labelled } => {
                let project = self.project_at(project);
                let expected = self.admitted(by, at).and_then(|()| {
                    if self.sees(by, project, only) {
                        return Ok(());
                    }
                    // Like the id of a project nobody made: it may be a key,
                    // and those are named in a workspace.
                    landed.and(Err("unprocessable"))
                });
                let command = Command::CreateIssue(IssueDraft {
                    project_id: self.projects[project].id.clone(),
                    title: word.into(),
                    description: None,
                    status: Some(Status::Todo),
                    assignee_id: None,
                    epic_id: None,
                    due_date: None,
                    due_time: None,
                    due_tz: None,
                    complexity: None,
                    labels: self.label_for(project, labelled).into_iter().collect(),
                    parent: None,
                    files: vec![],
                });
                (Some(expected), command)
            }
            Work::Comment {
                issue: at,
                about,
                named,
            } => {
                let (issue_key, seen) = issue(at);
                // They only know the id of who they know.
                let about = about % self.accounts.len();
                let mut body = said(word, self.key_of(named));
                if landed.is_ok_and(|h| self.knows(by, Some(h)).contains(&about)) {
                    body = format!("{body} @{{{}}}", id_of(about));
                }
                let command = Command::CreateComment {
                    issue_key,
                    body,
                    attachments: vec![],
                    reply_to: None,
                };
                (Some(seen), command)
            }
            Work::Assign { issue: at, to } => {
                let (key, seen) = issue(at);
                let patch = IssuePatch {
                    assignee_id: Some(Some(id_of(to))),
                    ..IssuePatch::default()
                };
                (unless_refused(seen), Command::UpdateIssue { key, patch })
            }
            Work::Ask { issue: at, to } => {
                let (issue_key, seen) = issue(at);
                let command = Command::CreateRequest {
                    issue_key,
                    to: id_of(to),
                    title: word.into(),
                    app: None,
                    blocks: vec![Block::FreeText {
                        id: String::new(),
                        label: None,
                        placeholder: None,
                        optional: false,
                    }],
                };
                (unless_refused(seen), command)
            }
            Work::Claim { issue: at } => {
                let (key, seen) = issue(at);
                let command = Command::ClaimIssue {
                    key,
                    session: word.into(),
                    label: None,
                    url: None,
                    ttl_secs: None,
                };
                (unless_refused(seen), command)
            }
            Work::Read { issue: at } => {
                let (issue_key, _) = issue(at);
                let head = self.store.head_seq().unwrap();
                let mark = InboxMark::asked(&issue_key, head, 0);
                (None, Command::MarkInbox { marks: vec![mark] })
            }
        }
    }

    /// Keeps what a piece of work made, and says in which workspace it did.
    fn worked(
        &mut self,
        by: usize,
        at: At,
        what: &Work,
        word: &str,
        events: &[Event],
    ) -> Option<usize> {
        let landed = self.lands(by, at).ok();
        let touched = |town: &mut Town, issue: usize| {
            let (_, project) = town.issues[issue];
            town.projects[project].marks.push(word.into());
            Some(town.projects[project].home)
        };
        let meant = |town: &Town, issue: usize| town.called(town.key_of(issue), landed.unwrap());
        match *what {
            Work::Project { key } => self.projects.push(TownProject {
                id: events[0].payload["id"].as_str().unwrap().to_string(),
                key: TOWN_KEYS[key].into(),
                home: landed?,
                owner: None,
                agents: None,
                marks: vec![word.into()],
                was: vec![],
                brought: BTreeSet::new(),
            }),
            Work::Label { name } => {
                self.homes[landed?].labels.insert(TOWN_LABELS[name].into());
            }
            Work::Open { project, to } => {
                let project = self.project_at(project);
                let listed = to.map(|to| BTreeSet::from([to % self.accounts.len()]));
                self.projects[project].agents = listed;
                return Some(self.projects[project].home);
            }
            Work::Issue { project, labelled } => {
                let project = self.project_at(project);
                let issue = events[0].issue.clone().unwrap();
                if let Some(label) = self.label_for(project, labelled) {
                    self.labelled.insert(issue.clone(), label);
                }
                self.issues.push((issue, project));
                return touched(self, self.issues.len() - 1);
            }
            Work::Comment { issue, named, .. } => {
                let issue = meant(self, issue).unwrap();
                let named = self.key_of(named).to_string();
                let on = self.issues[issue].0.clone();
                self.said.entry(on).or_default().push((word.into(), named));
                return touched(self, issue);
            }
            Work::Assign { issue, .. } | Work::Ask { issue, .. } | Work::Claim { issue } => {
                return touched(self, meant(self, issue).unwrap());
            }
            Work::Read { .. } => {}
        }
        landed
    }

    /// Whether an account may read an event, in one of its workspaces or in all.
    fn reads(&self, account: usize, event: &Event, only: Option<usize>) -> bool {
        let me = self.accounts[account].id.as_str();
        let Some(home) = self.home_of.get(&event.seq).copied() else {
            let about = self
                .accounts
                .iter()
                .position(|a| event.payload["id"] == a.id.as_str());
            return self.shares(account, only).contains(&about.unwrap());
        };
        if event.kind == events::WORKSPACE_MEMBER_REMOVED && event.payload["member"] == me {
            return only.is_none_or(|o| o == home);
        }
        let seats = || event.payload["members"].as_array().unwrap();
        if event.kind == events::WORKSPACE_DELETED && seats().iter().any(|s| s["member"] == me) {
            return only.is_none_or(|o| o == home);
        }
        if event.kind == events::PROJECT_AGENT_REMOVED && event.payload["member"] == me {
            // It says that the project is closed to them there. Else they read it
            // as the rest of the project's history, where the project is now.
            if only.is_none_or(|o| o == home) && self.role(home, account).is_some() {
                return true;
            }
        }
        let human = self.accounts[account].kind == Kind::Human;
        if event.kind == events::PROJECT_TRANSFERRED && human && self.role(home, account).is_some()
        {
            // It says that the project is gone from there.
            if only.is_none_or(|o| o == home) {
                return true;
            }
        }
        match self.project_of(event) {
            Some(project) => self.sees(account, project, only),
            None => {
                only.is_none_or(|o| o == home)
                    && self.role(home, account).is_some()
                    && (event.kind != events::INBOX_MARKED || event.actor == me)
            }
        }
    }

    fn project_of(&self, event: &Event) -> Option<usize> {
        match (&event.issue, event.kind.starts_with("project.")) {
            (Some(issue), _) => (self.issues.iter())
                .find(|(i, _)| i == issue)
                .map(|(_, p)| *p),
            (None, true) => {
                (self.projects.iter()).position(|p| event.payload["id"] == p.id.as_str())
            }
            (None, false) => None,
        }
    }

    /// The workspace an event says to an account: where its project is now, or
    /// where it was then if the account is not there.
    fn placed(&self, account: usize, event: &Event, only: Option<usize>) -> Option<usize> {
        let now = self.project_of(event).map(|p| self.projects[p].home);
        let there = |h: &usize| only.is_none_or(|o| o == *h) && self.role(*h, account).is_some();
        now.filter(there).or(self.home_of.get(&event.seq).copied())
    }

    /// What everyone in a workspace reads of it, whatever came after.
    fn readings(&self, home: usize) -> Vec<Snapshot> {
        let there = (self.homes[home].roles.iter()).filter(|(_, role)| role.is_some());
        there
            .map(|(account, _)| {
                let viewer = Viewer {
                    member: &self.accounts[*account].id,
                    workspace: Some(&self.homes[home].id),
                };
                let mut read = self.store.snapshot_in(viewer).unwrap();
                read.seq = 0;
                read
            })
            .collect()
    }

    /// Law 30, for one account and one way of reading.
    fn leak(&self, account: usize, only: Option<usize>) -> Result<(), String> {
        let me = self.accounts[account].id.as_str();
        let viewer = Viewer {
            member: me,
            workspace: only.map(|h| self.homes[h].id.as_str()),
        };
        let wants = |what: &str, got: BTreeSet<String>, want: BTreeSet<String>| {
            if got == want {
                return Ok(());
            }
            Err(format!(
                "{me} in {only:?} reads {what} {got:?} and should {want:?}"
            ))
        };
        let all = log(&self.store);
        let mine = || all.iter().filter(|e| self.reads(account, e, only));
        let (streamed, _) = self.store.events_after_in(viewer, 0, ALL).unwrap();
        let named = |e: &Event, home: Option<&str>| format!("{} {} in {home:?}", e.seq, e.kind);
        let placed = |e: &Event| {
            let home = self.placed(account, e, only);
            named(e, home.map(|h| self.homes[h].id.as_str()))
        };
        wants(
            "events",
            (streamed.iter())
                .map(|e| named(e, e.workspace_id.as_deref()))
                .collect(),
            mine().map(placed).collect(),
        )?;
        let fed = self.store.feed_in(viewer, 0, ALL).unwrap().events;
        let readable: BTreeSet<i64> = mine().map(|e| e.seq).collect();
        if let Some(extra) = fed.iter().find(|e| !readable.contains(&e.seq)) {
            return Err(format!("{me} in {only:?} is fed {extra:?}"));
        }

        let seen = self.store.snapshot_in(viewer).unwrap();
        let homes: Vec<usize> = (self.homes_of(account).into_iter())
            .filter(|h| only.is_none_or(|o| o == *h))
            .collect();
        let ids = |accounts: BTreeSet<usize>| -> BTreeSet<String> {
            (accounts.into_iter())
                .map(|a| self.accounts[a].id.clone())
                .collect()
        };
        wants(
            "workspaces",
            (seen.workspaces.iter())
                .map(|w| {
                    let mut owners = w.owners.clone();
                    owners.sort_unstable();
                    format!("{} {} {} {:?} {owners:?}", w.id, w.slug, w.name, w.role)
                })
                .collect(),
            (homes.iter())
                .map(|h| {
                    let home = &self.homes[*h];
                    let role = self.role(*h, account).unwrap();
                    let mut owners: Vec<&str> = (self.owners(*h).into_iter())
                        .map(|o| self.accounts[o].id.as_str())
                        .collect();
                    owners.sort_unstable();
                    format!(
                        "{} {} {} {role:?} {owners:?}",
                        home.id, home.slug, home.name
                    )
                })
                .collect(),
        )?;
        let knows = self.knows(account, only);
        wants(
            "members",
            seen.members.iter().map(|m| m.id.clone()).collect(),
            ids(knows.clone()),
        )?;
        // Whoever left every workspace they shared is gone; oneself only with the account.
        let gone = knows.into_iter().filter(|a| {
            self.accounts[*a].ended
                || (*a != account && !homes.iter().any(|h| self.role(*h, *a).is_some()))
        });
        wants(
            "members who left",
            (seen.members.iter())
                .filter(|m| m.revoked_at.is_some())
                .map(|m| m.id.clone())
                .collect(),
            ids(gone.collect()),
        )?;
        // Whoever they know only by what they did in a project keeps their email.
        let shares = self.shares(account, only);
        wants(
            "members without an email",
            (seen.members.iter())
                .filter(|m| m.kind == Kind::Human && m.email.is_none())
                .map(|m| m.id.clone())
                .collect(),
            ids((self.knows(account, only).into_iter())
                .filter(|a| self.accounts[*a].kind == Kind::Human && !shares.contains(a))
                .collect()),
        )?;
        wants(
            "projects",
            seen.projects.iter().map(|p| p.id.clone()).collect(),
            (0..self.projects.len())
                .filter(|p| self.sees(account, *p, only))
                .map(|p| self.projects[p].id.clone())
                .collect(),
        )?;
        wants(
            "issues",
            seen.issues
                .iter()
                .map(|i| i.id().as_str().to_string())
                .collect(),
            (self.issues.iter())
                .filter(|(_, p)| self.sees(account, *p, only))
                .map(|(id, _)| id.as_str().to_string())
                .collect(),
        )?;
        wants(
            "labels",
            (seen.workspace_labels.iter())
                .map(|l| format!("{} {}", l.workspace, l.name))
                .collect(),
            (homes.iter())
                .flat_map(|h| {
                    let home = &self.homes[*h];
                    home.labels.iter().map(|l| format!("{} {l}", home.slug))
                })
                .collect(),
        )?;

        // And whatever the shape of a read, no word of a project they cannot
        // see, but in the event that says it is closed to them or went away.
        let puts_out = |e: &&Event| {
            (e.kind == events::PROJECT_AGENT_REMOVED && e.payload["member"] == me)
                || e.kind == events::PROJECT_TRANSFERRED
        };
        let rest = |read: &[Event]| -> Vec<Event> {
            read.iter().filter(|e| !puts_out(e)).cloned().collect()
        };
        let inbox = self.store.inbox_in(viewer).unwrap();
        let read = json!([rest(&streamed), rest(&fed), seen, inbox]).to_string();
        let hidden = (0..self.projects.len()).filter(|p| !self.sees(account, *p, only));
        for project in hidden.map(|p| &self.projects[p]) {
            for word in project.marks.iter().chain([&project.id]) {
                if read.contains(word.as_str()) {
                    return Err(format!("{me} in {only:?} reads {word}"));
                }
            }
        }
        Ok(())
    }
}

fn join(name: &str, kind: Kind) -> Command {
    match kind {
        Kind::Human => Command::JoinHuman {
            name: name.into(),
            email: format!("{name}@x.io"),
            role: None,
            password_hash: "hash".into(),
        },
        Kind::Agent => Command::JoinAgent {
            name: name.into(),
            avatar: GLYPHS[0].into(),
            avatar_image: None,
        },
    }
}

/// Runs a town and checks each step against the model: it works exactly when
/// the laws say so, and a refused one writes nothing (law 3).
/// What a comment says: its own word, and the key of an issue.
fn said(word: &str, key: &str) -> String {
    format!("{word} like {key}")
}

fn town(ops: &[TownOp], mut after_each: impl FnMut(&Town, &Told) -> Result<(), String>) -> Town {
    let mut town = Town::new();
    for (n, op) in ops.iter().enumerate() {
        let told = town.step(n, op);
        let got = told.result.as_ref().map(|_| ()).map_err(Error::code);
        if let Some(expected) = told.expected {
            assert_eq!(got, expected, "step {n}, {op:?}: {:?}", told.result);
        }
        if got.is_err() {
            assert_eq!(told.before, told.after, "a refused {op:?} wrote");
        }
        if let Err(broken) = after_each(&town, &told) {
            panic!("after step {n}, {op:?}: {broken}");
        }
    }
    town
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 1, over a log with several workspaces: replay gives the same state,
    /// and every member reads the same.
    #[test]
    fn law_1_replay_of_several_workspaces(ops in town_ops()) {
        let town = town(&ops, |_, _| Ok(()));
        let read = || -> Vec<Snapshot> {
            let accounts = town.accounts.iter();
            accounts.map(|a| town.store.snapshot_for(&a.id).unwrap()).collect()
        };
        let live = (state(&town.store), read());

        town.store.rebuild_projections().unwrap();

        prop_assert_eq!((state(&town.store), read()), live);
    }

    /// Law 15. Whoever is or was in a workspace has exactly one personal
    /// project there, made when they first came in; coming back makes none.
    #[test]
    fn law_15_one_personal_project_per_membership(ops in town_ops()) {
        let town = town(&ops, |_, _| Ok(()));
        let projects = town.store.projects().unwrap();
        for home in &town.homes {
            for account in home.roles.keys() {
                let owner = town.accounts[*account].id.as_str();
                let personal = projects
                    .iter()
                    .filter(|p| p.workspace_id == home.id && p.owner_id.as_deref() == Some(owner));
                prop_assert_eq!(personal.count(), 1, "{} in {}", owner, &home.slug);
            }
        }
        let memberships: usize = town.homes.iter().map(|h| h.roles.len()).sum();
        prop_assert_eq!(projects.iter().filter(|p| p.owner_id.is_some()).count(), memberships);
    }

    /// Law 11, over several workspaces. A key means the issue of the workspace
    /// a command or a text is in, and never another's; the model of `town` says
    /// that a project key or a label is taken once in each.
    #[test]
    fn law_11_keys_of_several_workspaces(ops in town_ops()) {
        let town = town(&ops, |_, _| Ok(()));
        for (id, project) in &town.issues {
            let home = town.projects[*project].home;
            if town.store.issue(id).unwrap().is_none() {
                continue; // It went with the personal project of who left.
            }
            let found = town.store.issue_in(&town.homes[home].id, id.key()).unwrap();
            prop_assert_eq!(found.map(|i| i.id()), Some(id.clone()));

            let comments: Vec<String> =
                town.store.comments(id).unwrap().into_iter().map(|c| c.body).collect();
            let expected = town.said.get(id).cloned().unwrap_or_default();
            prop_assert_eq!(comments.len(), expected.len(), "on {}", id.as_str());
            for (body, (word, key)) in comments.iter().zip(&expected) {
                prop_assert!(body.starts_with(&said(word, key)), "{body} and not {word} {key}");
            }

            let named: Vec<IssueId> =
                town.store.issue_mentions(id).unwrap().into_iter().map(|m| m.from_id).collect();
            let namers = town.said.iter().filter(|(from, said)| {
                let (_, project) = town.issues.iter().find(|(i, _)| i == *from).unwrap();
                *from != id
                    && town.projects[*project].home == home
                    && said.iter().any(|(_, key)| key == id.key())
            });
            let namers: BTreeSet<IssueId> = namers.map(|(from, _)| from.clone()).collect();
            prop_assert_eq!(named.into_iter().collect::<BTreeSet<_>>(), namers);
        }
    }

    /// Law 17, for a workspace. Only who owned it restores it, in time and
    /// under the slug it had (the model of `town` says when). It comes back as
    /// everyone in it read it, less whoever has no account any more.
    #[test]
    fn law_17_restored_workspaces(ops in town_ops()) {
        let mut readings: BTreeMap<usize, (usize, Vec<Snapshot>)> = BTreeMap::new();
        town(&ops, |town, told| {
            let ended = town.accounts.iter().filter(|a| a.ended).count();
            for home in 0..town.homes.len() {
                if town.homes[home].deleted.is_some() || town.has_shared_projects(home) {
                    continue;
                }
                let read = town.readings(home);
                let was = readings.insert(home, (ended, read.clone()));
                let id = town.homes[home].id.as_str();
                let back = told.result.iter().flatten().any(|e| {
                    e.kind == events::WORKSPACE_RESTORED && e.payload["id"] == id
                });
                if back && was.is_some_and(|(then, was)| then == ended && was != read) {
                    return Err(format!("{} came back changed", town.homes[home].slug));
                }
            }
            Ok(())
        });
    }

    /// Law 30. A member reads exactly what the workspaces they are in now hold,
    /// all of them or the one they name; what they read before leaving is gone
    /// but for the event that took them out, and so is, for everyone, the
    /// personal project of who left. No push shows them an issue of
    /// another one, and nothing in a workspace stays in the name of who left.
    #[test]
    fn law_30_workspaces(ops in town_ops()) {
        let town = town(&ops, |town, _| {
            for push in notify::step(&town.store, town.now).unwrap() {
                let Message::Show(show) = push.message else { continue };
                let to = town.accounts.iter().position(|a| a.id == push.member).unwrap();
                let (_, project) = town.issues.iter().find(|(id, _)| *id == show.issue).unwrap();
                if !town.sees(to, *project, None) {
                    return Err(format!("a push shows {} {}", push.member, show.issue.as_str()));
                }
            }
            Ok(())
        });
        for account in 0..town.accounts.len() {
            let homes = town.homes_of(account).into_iter().map(Some);
            for only in homes.chain([None]) {
                let leak = town.leak(account, only);
                prop_assert!(leak.is_ok(), "{}", leak.unwrap_err());
            }
        }
        for issue in town.store.snapshot().unwrap().issues {
            let (_, project) = town.issues.iter().find(|(id, _)| *id == issue.id()).unwrap();
            let TownProject { home, owner, .. } = town.projects[*project];
            let holders = issue.assignee_id.iter().chain(issue.claim.as_ref().map(|c| &c.member));
            for holder in holders {
                let holder = town.accounts.iter().position(|a| a.id == *holder).unwrap();
                // Their own personal project waits for them as they left it (law 15).
                let there = owner == Some(holder) || town.role(home, holder).is_some();
                prop_assert!(there, "{} is held by who left", issue.key);
            }
        }
    }

    /// Laws 6 and 31. Only an owner renames or deletes a workspace, changes a
    /// role or removes a member, no agent makes or owns one, and only the operator ends
    /// an account (the model of `town` says who may). Whatever happens, a
    /// workspace keeps an owner, and its owners are human members of it.
    #[test]
    fn law_31_owners(ops in town_ops()) {
        town(&ops, |town, _| {
            for (h, home) in town.homes.iter().enumerate() {
                let there: BTreeMap<String, Option<WorkspaceRole>> = (town.store)
                    .memberships(&home.id)
                    .unwrap()
                    .into_iter()
                    .map(|m| (m.member_id, m.ended_at.is_none().then_some(m.role)))
                    .collect();
                let expected = home.roles.iter().map(|(a, role)| (town.accounts[*a].id.clone(), *role));
                if there != expected.collect() {
                    return Err(format!("{} has {there:?}", home.slug));
                }
                let owners = town.owners(h);
                if home.deleted.is_some() {
                    continue; // Nobody is in it.
                }
                if owners.is_empty() || owners.iter().any(|o| town.accounts[*o].kind == Kind::Agent) {
                    return Err(format!("{} is owned by {owners:?}", home.slug));
                }
            }
            Ok(())
        });
    }

    /// Law 32. A code works once, in its time and while its maker is in its
    /// workspace, and lets in to that one alone (the model of `town` says
    /// when). Redeemed by someone with an account it makes no other, and a
    /// refused one stays as it was. The only other way to an account is to
    /// sign up.
    #[test]
    fn law_32_codes(ops in town_ops()) {
        let mut accounts = TOWN_START.len();
        town(&ops, |town, told| {
            let arrival = matches!(told.op, TownOp::Arrive { .. } | TownOp::SignUp);
            accounts += usize::from(arrival && told.result.is_ok());
            let now = town.store.members().unwrap().len();
            if now != accounts {
                return Err(format!("{now} accounts and not {accounts}"));
            }
            let codes: BTreeMap<String, Code> = town.store.codes().unwrap().into_iter().collect();
            for code in &town.codes {
                let kept = &codes[&code.hash];
                let home = &town.homes[code.home].id;
                if kept.used_at.is_some() != code.used || kept.workspace_id.as_ref() != Some(home) {
                    return Err(format!("{kept:?} and used should be {}", code.used));
                }
            }
            Ok(())
        });
    }

    /// Law 33. Who is in several workspaces and names none is refused with the
    /// list of theirs and no other (the model of `town` says when, and that
    /// with one workspace nothing has to be named). A workspace they are not
    /// in, and an issue in it, answer like ones that do not exist.
    #[test]
    fn law_33_naming_the_workspace(ops in town_ops()) {
        town(&ops, |town, told| {
            let Err(refusal) = &told.result else { return Ok(()) };
            let said = refusal.message();
            let (by, at) = match &told.op {
                TownOp::Rename { by, at, .. }
                | TownOp::SetRole { by, at, .. }
                | TownOp::Remove { by, at, .. }
                | TownOp::MakeCode { by, at, .. }
                | TownOp::Delete { by, at }
                | TownOp::Transfer { by, at, .. }
                | TownOp::Work { by, at, .. } => (*by, *at),
                _ => return Ok(()),
            };
            let by = by % town.accounts.len();
            let slug = town.slug(at);
            let answer = if town.admitted(by, at) == Err("not_found") {
                format!("workspace {} not found", slug.unwrap())
            } else if town.lands(by, at) == Err("invalid") && refusal.code() == "invalid" {
                let homes = town.homes_of(by);
                let mine: Vec<String> = (homes.iter())
                    .map(|h| format!("{} ({})", town.homes[*h].slug, town.homes[*h].name))
                    .collect();
                format!(
                    "You are in {} workspaces, so say which one: add workspace. Yours: {}.",
                    mine.len(),
                    mine.join(", ")
                )
            } else if let (TownOp::Work { what: Work::Comment { issue, .. }, .. }, "not_found") =
                (&told.op, refusal.code())
            {
                // The same call for an issue nobody ever made.
                let missing = Command::CreateComment {
                    issue_key: NO_TOWN_ISSUE.into(),
                    body: "hello".into(),
                    attachments: vec![],
                    reply_to: None,
                };
                let answer = town.give(&town.actor(by), slug.as_deref(), &missing).unwrap_err();
                answer.message().replace(NO_TOWN_ISSUE, town.key_of(*issue))
            } else {
                return Ok(());
            };
            if said == answer {
                Ok(())
            } else {
                Err(format!("said {said:?} and not {answer:?}"))
            }
        });
    }
    /// Law 34. An owner of two workspaces takes a shared project from one to
    /// the other (the model of `town` says when, and who reads what of it
    /// after). It has all it had, but for what is in the name of someone who
    /// does not see it there.
    #[test]
    fn law_34_transfers(ops in town_ops()) {
        let mut before: Option<Snapshot> = None;
        town(&ops, |town, told| {
            let after = town.store.snapshot().unwrap();
            let was = before.replace(after.clone());
            let (TownOp::Transfer { project, .. }, Ok(_)) = (&told.op, &told.result) else {
                return Ok(());
            };
            let id = town.projects[*project].id.as_str();
            let sees = |member: &str| {
                let account = town.accounts.iter().position(|a| a.id == member).unwrap();
                town.sees(account, *project, None)
            };
            let kept = |of: Snapshot, cleared: bool| {
                let mut issues = of.issues;
                issues.retain(|i| i.project_id == id);
                for issue in &mut issues {
                    issue.updated_at = 0;
                    if cleared {
                        issue.assignee_id = issue.assignee_id.take().filter(|a| sees(a));
                        issue.claim = issue.claim.take().filter(|c| sees(&c.member));
                    }
                }
                let mut comments = of.comments;
                comments.retain(|c| c.issue_id.project() == id);
                let mut requests = of.requests;
                requests.retain(|r| {
                    let open = r.state == RequestState::Pending;
                    r.issue_id.project() == id && open && (!cleared || sees(&r.to))
                });
                json!([issues, comments, requests])
            };
            let (was, now) = (kept(was.unwrap(), true), kept(after, false));
            if was != now {
                return Err(format!("{id} had {was} and has {now}"));
            }
            for account in 0..town.accounts.len() {
                let homes = town.homes_of(account).into_iter().map(Some);
                homes.chain([None]).try_for_each(|only| town.leak(account, only))?;
            }
            Ok(())
        });
    }
}

// ---------------------------------------------------------------------------
// Law 37: moving an issue to another project.
// ---------------------------------------------------------------------------

/// Ada and Bo, each with a personal project, two shared ones and an agent.
const MOVE_HUMANS: [&str; 2] = ["Ada", "Bo"];
const MOVE_AGENT: &str = "Bot";
const MOVE_PROJECTS: [&str; 2] = ["ZIR", "OPS"];
const MOVE_STEPS: usize = 30;

#[derive(Debug, Clone)]
enum MoveOp {
    Create {
        by: usize,
        project: usize,
        under: Option<usize>,
        due: DueSpec,
    },
    Due {
        by: usize,
        issue: usize,
        due: DueSpec,
    },
    Relate {
        by: usize,
        a: usize,
        b: usize,
    },
    Comment {
        by: usize,
        issue: usize,
        mention: Option<usize>,
    },
    Ask {
        by: usize,
        issue: usize,
        to: usize,
    },
    Assign {
        by: usize,
        issue: usize,
        to: usize,
    },
    Delete {
        by: usize,
        issue: usize,
    },
    /// `short` runs out within a `Wait`; the other outlives it.
    Claim {
        by: usize,
        issue: usize,
        short: bool,
    },
    /// A claimed issue is released. `by` past the members is whoever holds it.
    Release {
        by: usize,
        issue: usize,
    },
    Move {
        by: usize,
        issue: usize,
        project: usize,
    },
    /// The delete of `key`, one of those ever made, is undone. `by` past the
    /// members is whoever moved it.
    Restore {
        by: usize,
        key: usize,
    },
    /// Past the restore window.
    Wait,
}

fn move_op() -> impl Strategy<Value = MoveOp> {
    let by = 0..3usize;
    let n = 0..6usize;
    prop_oneof![
        4 => (by.clone(), n.clone(), prop::option::of(n.clone()), good_due())
            .prop_map(|(by, project, under, due)| MoveOp::Create { by, project, under, due }),
        2 => (by.clone(), n.clone(), due_spec())
            .prop_map(|(by, issue, due)| MoveOp::Due { by, issue, due }),
        2 => (by.clone(), n.clone(), n.clone()).prop_map(|(by, a, b)| MoveOp::Relate { by, a, b }),
        2 => (by.clone(), n.clone(), prop::option::of(0..2usize))
            .prop_map(|(by, issue, mention)| MoveOp::Comment { by, issue, mention }),
        1 => (by.clone(), n.clone(), 0..2usize)
            .prop_map(|(by, issue, to)| MoveOp::Ask { by, issue, to }),
        1 => (by.clone(), n.clone(), 0..3usize)
            .prop_map(|(by, issue, to)| MoveOp::Assign { by, issue, to }),
        1 => (by.clone(), n.clone()).prop_map(|(by, issue)| MoveOp::Delete { by, issue }),
        3 => (by.clone(), n.clone(), any::<bool>())
            .prop_map(|(by, issue, short)| MoveOp::Claim { by, issue, short }),
        2 => (0..9usize, n.clone()).prop_map(|(by, issue)| MoveOp::Release { by, issue }),
        5 => (by.clone(), n.clone(), n.clone())
            .prop_map(|(by, issue, project)| MoveOp::Move { by, issue, project }),
        4 => (0..9usize, 0..12usize).prop_map(|(by, key)| MoveOp::Restore { by, key }),
        1 => Just(MoveOp::Wait),
    ]
}

/// What a move or a restore must do, as far as the test can tell.
#[derive(PartialEq)]
enum Due {
    Open,
    Works,
    Refused,
    /// Refused for an active claim, and for nothing else.
    Held,
}

/// Whether one of `keys` has a claim that is not stale at `at`.
fn held_at<'a>(world: &Snapshot, keys: impl IntoIterator<Item = &'a String>, at: i64) -> bool {
    keys.into_iter().any(|key| {
        let claim = world.issues.iter().find(|i| &i.key == key);
        claim.is_some_and(|i| i.claim.as_ref().is_some_and(|c| !c.is_stale(at)))
    })
}

/// A move that can still be undone, as the log said when it was made.
struct Moved {
    by: String,
    at: i64,
    /// The old key and the new one of each issue that went.
    pairs: Vec<(String, String)>,
    /// What each old issue was.
    was: Vec<Value>,
    /// Someone else has done something to a copy.
    touched: bool,
}

enum Gone {
    Moved(usize),
    Deleted,
    /// A copy an Undo took away.
    Undone,
}

struct Movers {
    store: SqliteStore,
    now: i64,
    humans: Vec<String>,
    agent: String,
    /// Which issue, however often moved, each key ever made stands for.
    lineage: BTreeMap<String, usize>,
    keys: Vec<String>,
    gone: BTreeMap<String, Gone>,
    moves: Vec<Moved>,
    /// Who each human was last seen to be allowed to know of, checked after
    /// every step.
    notified: Vec<(String, IssueId)>,
}

/// What of an issue a move must keep and an Undo must bring back.
fn kept_of(world: &Snapshot, key: &str) -> Option<Value> {
    let issue = world.issues.iter().find(|i| i.key == key)?;
    let comments: Vec<Value> = (world.comments.iter())
        .filter(|c| c.issue_key == key)
        .map(|c| json!([c.id, c.author_id, c.body, c.at, c.reply_to]))
        .collect();
    let requests: Vec<Value> = (world.requests.iter())
        .filter(|r| r.issue_key == key)
        .map(|r| json!([r.id, r.from, r.title]))
        .collect();
    Some(json!({
        "title": issue.title,
        "description": issue.description,
        "status": issue.status,
        "labels": issue.labels,
        "due": due_of(issue),
        "creator_id": issue.creator_id,
        "created_at": issue.created_at,
        "comments": comments,
        "requests": requests,
    }))
}

impl Movers {
    fn new() -> Self {
        let store = SqliteStore::open_in_memory_copy().unwrap();
        let mut movers = Movers {
            store,
            now: CLOCK_START,
            humans: vec![],
            agent: String::new(),
            lineage: BTreeMap::new(),
            keys: vec![],
            gone: BTreeMap::new(),
            moves: vec![],
            notified: vec![],
        };
        for name in MOVE_HUMANS {
            movers.system(join(name, Kind::Human));
        }
        movers.system(join(MOVE_AGENT, Kind::Agent));
        for key in MOVE_PROJECTS {
            movers.system(Command::CreateProject {
                key: key.into(),
                name: key.into(),
            });
        }
        movers.system(Command::CreateLabel {
            name: "kept".into(),
        });
        let members = movers.store.members().unwrap();
        let id = |name: &str| members.iter().find(|m| m.name == name).unwrap().id.clone();
        movers.humans = MOVE_HUMANS.iter().map(|name| id(name)).collect();
        movers.agent = id(MOVE_AGENT);
        movers
    }

    fn system(&mut self, command: Command) {
        self.apply(&Actor::System, &command).unwrap();
    }

    fn apply(&mut self, actor: &Actor, command: &Command) -> Result<Vec<Event>, Error> {
        self.now += CLOCK_TICK;
        let now = self.now;
        self.store
            .transact(&mut |tx| apply_here(tx, actor, command, now))
    }

    /// The command fails as it would, or is rolled back after writing all of
    /// its events: either way nothing is left of it (law 3).
    fn leaves_nothing_behind(&mut self, actor: &Actor, command: &Command) -> Result<(), String> {
        let before = (log(&self.store), self.store.snapshot().unwrap());
        let now = self.now + CLOCK_TICK;
        let failed = self.store.transact(&mut |tx| {
            apply_here(tx, actor, command, now)?;
            Err(Error::Internal("the disk is full".into()))
        });
        if failed.is_ok() || (log(&self.store), self.store.snapshot().unwrap()) != before {
            return Err(format!("{command:?} left something behind"));
        }
        Ok(())
    }

    fn step(&mut self, op: &MoveOp) -> Result<(), String> {
        let world = self.store.snapshot().unwrap();
        let members = [&self.humans[0], &self.humans[1], &self.agent];
        let actor = |by: usize| Actor::Member(members[by % 3].clone());
        // Mostly what the actor can see, now and then anything.
        let by = match op {
            MoveOp::Create { by, .. }
            | MoveOp::Due { by, .. }
            | MoveOp::Relate { by, .. }
            | MoveOp::Comment { by, .. }
            | MoveOp::Ask { by, .. }
            | MoveOp::Assign { by, .. }
            | MoveOp::Delete { by, .. }
            | MoveOp::Claim { by, .. }
            | MoveOp::Release { by, .. }
            | MoveOp::Move { by, .. }
            | MoveOp::Restore { by, .. } => *by,
            MoveOp::Wait => 0,
        };
        let viewer = Viewer {
            member: members[by % 3],
            workspace: None,
        };
        let seen = self.store.snapshot_in(viewer).unwrap();
        let issue = |n: usize| {
            let from = if n == 5 { &world.issues } else { &seen.issues };
            nth(from, n).map(|i| i.key.clone())
        };
        let project = |n: usize| {
            let from = if n == 5 {
                &world.projects
            } else {
                &seen.projects
            };
            nth(from, n).unwrap().id.clone()
        };
        let (by, command) = match op {
            MoveOp::Wait => {
                self.now += RESTORE_WINDOW_MS + 1;
                return Ok(());
            }
            MoveOp::Create {
                by,
                project: p,
                under,
                due,
            } => {
                let under = under.and_then(issue);
                let parent = under
                    .as_ref()
                    .and_then(|key| world.issues.iter().find(|i| &i.key == key));
                let draft = IssueDraft {
                    project_id: parent.map_or_else(|| project(*p), |i| i.project_id.clone()),
                    title: format!("Issue {}", self.keys.len()),
                    description: None,
                    status: None,
                    assignee_id: None,
                    epic_id: None,
                    due_date: due.date().flatten(),
                    due_time: due.time().flatten(),
                    due_tz: due.tz().flatten(),
                    complexity: None,
                    labels: vec!["kept".into()],
                    parent: under,
                    files: vec![],
                };
                (*by, Command::CreateIssue(draft))
            }
            MoveOp::Due { by, issue: n, due } => {
                let Some(key) = issue(*n) else { return Ok(()) };
                let patch = IssuePatch {
                    due_date: due.date(),
                    due_time: due.time(),
                    due_tz: due.tz(),
                    ..Default::default()
                };
                (*by, Command::UpdateIssue { key, patch })
            }
            MoveOp::Relate { by, a, b } => {
                // One of the same project, when there is another.
                let Some(a) = issue(*a) else { return Ok(()) };
                let prefix = a.split('-').next().unwrap();
                let others: Vec<&Issue> = (world.issues.iter())
                    .filter(|i| i.key != a && i.key.split('-').next() == Some(prefix))
                    .collect();
                let Some(b) = nth(&others, *b).map(|i| i.key.clone()) else {
                    return Ok(());
                };
                let patch = IssuePatch {
                    add_links: vec![LinkRef {
                        relation: Relation::Relates,
                        key: b,
                    }],
                    ..Default::default()
                };
                (*by, Command::UpdateIssue { key: a, patch })
            }
            MoveOp::Comment {
                by,
                issue: n,
                mention,
            } => {
                let Some(issue_key) = issue(*n) else {
                    return Ok(());
                };
                let body = mention.map_or_else(
                    || "a note".to_string(),
                    |m| format!("look @{{{}}}", self.humans[m]),
                );
                let comment = Command::CreateComment {
                    issue_key,
                    body,
                    attachments: vec![],
                    reply_to: None,
                };
                (*by, comment)
            }
            MoveOp::Ask { by, issue: n, to } => {
                let Some(issue_key) = issue(*n) else {
                    return Ok(());
                };
                let request = Command::CreateRequest {
                    issue_key,
                    to: self.humans[*to].clone(),
                    title: "Which?".into(),
                    app: None,
                    blocks: request_blocks(Shape::Question, "Pick", &[], None),
                };
                (*by, request)
            }
            MoveOp::Assign { by, issue: n, to } => {
                let Some(key) = issue(*n) else { return Ok(()) };
                let patch = IssuePatch {
                    assignee_id: Some(Some(members[*to].clone())),
                    ..Default::default()
                };
                (*by, Command::UpdateIssue { key, patch })
            }
            MoveOp::Delete { by, issue: n } => {
                let Some(key) = issue(*n) else { return Ok(()) };
                (*by, Command::DeleteIssue { key })
            }
            MoveOp::Claim {
                by,
                issue: n,
                short,
            } => {
                let Some(key) = issue(*n) else { return Ok(()) };
                let claim = Command::ClaimIssue {
                    key,
                    session: "s".into(),
                    label: None,
                    url: None,
                    ttl_secs: short.then_some(MIN_CLAIM_TTL_SECS),
                };
                (*by, claim)
            }
            MoveOp::Release { by, issue: n } => {
                let claimed: Vec<&Issue> =
                    world.issues.iter().filter(|i| i.claim.is_some()).collect();
                let Some(issue) = nth(&claimed, *n) else {
                    return Ok(());
                };
                let holder = &issue.claim.as_ref().unwrap().member;
                let by = if *by >= 3 {
                    members.iter().position(|m| *m == holder).unwrap()
                } else {
                    *by
                };
                let key = issue.key.clone();
                (by, Command::ReleaseIssue { key })
            }
            MoveOp::Move {
                by,
                issue: n,
                project: p,
            } => {
                let Some(key) = issue(*n) else { return Ok(()) };
                let project = project(*p);
                (*by, Command::MoveToProject { key, project })
            }
            MoveOp::Restore { by, key } => {
                // Mostly a key that is gone, the latest ones first.
                let gone: Vec<&String> = self.gone.keys().rev().collect();
                let key = nth(&gone, *key).map(|key| (*key).clone());
                let Some(key) = key else { return Ok(()) };
                let by = match self.gone.get(&key) {
                    Some(Gone::Moved(i)) if *by >= 3 => {
                        let mover = &self.moves[*i].by;
                        members.iter().position(|m| *m == mover).unwrap()
                    }
                    _ => *by,
                };
                (by, Command::RestoreIssue { key })
            }
        };
        let actor = actor(by);
        let Actor::Member(member) = actor.clone() else {
            unreachable!()
        };
        if matches!(
            command,
            Command::MoveToProject { .. } | Command::RestoreIssue { .. }
        ) {
            // A refused one fails here too, so both ways are checked.
            let before = self.now;
            if self.apply_would(&actor, &command) {
                self.leaves_nothing_behind(&actor, &command)?;
            }
            self.now = before;
        }
        let due = match &command {
            Command::MoveToProject { key, project } => self.move_due(&world, &seen, key, project),
            _ => self.undo_due(&member, &command),
        };
        let before = (log(&self.store), self.store.snapshot().unwrap());
        match self.apply(&actor, &command) {
            Err(refusal) => {
                if (log(&self.store), self.store.snapshot().unwrap()) != before {
                    return Err(format!("{command:?} was refused and wrote"));
                }
                if due == Due::Works {
                    return Err(format!("{command:?} should work, and said {refusal}"));
                }
                if due == Due::Held && refusal.code() != "claimed" {
                    return Err(format!("{command:?} is held, and said {refusal}"));
                }
                if matches!(
                    command,
                    Command::MoveToProject { .. } | Command::RestoreIssue { .. }
                ) && due != Due::Held
                    && refusal.code() == "claimed"
                {
                    return Err(format!("{command:?} is not held, and said {refusal}"));
                }
            }
            Ok(events) => {
                if matches!(due, Due::Refused | Due::Held) {
                    return Err(format!("{command:?} should be refused"));
                }
                self.learn(&member, &command, &before.1, &events)?;
            }
        }
        self.check()
    }

    fn apply_would(&mut self, actor: &Actor, command: &Command) -> bool {
        let now = self.now + CLOCK_TICK;
        let mut would = false;
        let _ = self.store.transact(&mut |tx| {
            would = apply_here(tx, actor, command, now).is_ok();
            Err(Error::Internal("only looking".into()))
        });
        would
    }

    /// Nothing with an active claim moves, whoever asks.
    fn move_due(&self, world: &Snapshot, seen: &Snapshot, key: &str, project: &str) -> Due {
        let subs = (world.links.iter())
            .filter(|l| l.kind == LinkKind::Parent && l.to == key)
            .map(|l| &l.from);
        let going: Vec<String> = subs.cloned().chain([key.to_string()]).collect();
        if !held_at(world, &going, self.now + CLOCK_TICK) {
            return Due::Open;
        }
        let from = seen.issues.iter().find(|i| i.key == key);
        let elsewhere = from.is_some_and(|i| {
            i.project_id != project && seen.projects.iter().any(|p| p.id == project)
        });
        if elsewhere {
            Due::Held
        } else {
            Due::Refused
        }
    }

    /// What the restore of a key a move or an Undo deleted must do. `Open`
    /// for any other command.
    fn undo_due(&self, member: &str, command: &Command) -> Due {
        let Command::RestoreIssue { key } = command else {
            return Due::Open;
        };
        match self.gone.get(key) {
            None | Some(Gone::Deleted) => Due::Open,
            Some(Gone::Undone) => Due::Refused,
            Some(Gone::Moved(i)) => {
                let moved = &self.moves[*i];
                let world = self.store.snapshot().unwrap();
                let live = |key: &str| world.issues.iter().any(|x| x.key == key);
                let at = self.now + CLOCK_TICK;
                let possible = moved.by == member
                    && at - moved.at <= RESTORE_WINDOW_MS
                    && !moved.touched
                    && moved.pairs.iter().all(|(_, to)| live(to));
                if !possible {
                    Due::Refused
                } else if held_at(&world, moved.pairs.iter().map(|(_, to)| to), at) {
                    Due::Held
                } else {
                    Due::Works
                }
            }
        }
    }

    fn learn(
        &mut self,
        member: &str,
        command: &Command,
        before: &Snapshot,
        events: &[Event],
    ) -> Result<(), String> {
        // Someone else writing in a copy's history ends its Undo: an event on
        // the copy, or a link made to or taken from it. Deleting or moving away
        // an issue linked to a copy only names it in what that issue keeps, so
        // nothing is written there, and the Undo takes nothing from them.
        for event in events {
            if matches!(
                event.kind.as_str(),
                events::ISSUE_RANKED | events::ISSUE_TEXT_SETTLED
            ) {
                continue;
            }
            let is_link = matches!(
                event.kind.as_str(),
                events::ISSUE_LINKED | events::ISSUE_UNLINKED
            );
            for moved in self.moves.iter_mut().filter(|m| m.by != member) {
                moved.touched |= moved.pairs.iter().any(|(_, to)| {
                    event.issue_key.as_ref() == Some(to)
                        || is_link && event.payload["to"].as_str() == Some(to)
                });
            }
        }
        for event in events {
            if event.kind == events::ISSUE_CREATED {
                let key = event.issue_key.clone().unwrap();
                let born = self.lineage.len();
                if self.lineage.insert(key.clone(), born).is_some() {
                    return Err(format!("{key} was used twice"));
                }
                self.keys.push(key);
            }
        }
        match command {
            Command::DeleteIssue { key } => {
                self.gone.insert(key.clone(), Gone::Deleted);
            }
            Command::MoveToProject { .. } => {
                let mut pairs = vec![];
                for event in events.iter().filter(|e| e.kind == events::ISSUE_MOVED) {
                    let from = event.payload["from"].as_str().unwrap().to_string();
                    let to = event.issue_key.clone().unwrap();
                    let line = self.lineage[&from];
                    if self.lineage.insert(to.clone(), line).is_some() {
                        return Err(format!("{to} was used twice"));
                    }
                    self.keys.push(to.clone());
                    pairs.push((from, to));
                }
                let after = self.store.snapshot().unwrap();
                let mut was = vec![];
                for (from, to) in &pairs {
                    let old = kept_of(before, from).unwrap();
                    let mut new = kept_of(&after, to).unwrap();
                    // A request to someone who cannot see it is left behind.
                    let mut expected = old.clone();
                    expected["requests"] = new["requests"].clone();
                    if new.take() != expected {
                        return Err(format!("{from} was {old} and {to} is not"));
                    }
                    self.gone
                        .insert(from.clone(), Gone::Moved(self.moves.len()));
                    was.push(old);
                    self.quiet(to)?;
                }
                self.moves.push(Moved {
                    by: member.into(),
                    at: self.now,
                    pairs,
                    was,
                    touched: false,
                });
            }
            Command::RestoreIssue { key } => {
                if let Some(Gone::Moved(i)) = self.gone.get(key) {
                    let moved = &self.moves[*i];
                    let after = self.store.snapshot().unwrap();
                    for ((from, to), was) in moved.pairs.iter().zip(&moved.was) {
                        let back = kept_of(&after, from);
                        if back.as_ref() != Some(was) {
                            return Err(format!("{from} was {was} and is back as {back:?}"));
                        }
                        if kept_of(&after, to).is_some() {
                            return Err(format!("{to} stayed after the Undo"));
                        }
                    }
                    for (from, to) in moved.pairs.clone() {
                        self.gone.remove(&from);
                        self.gone.insert(to, Gone::Undone);
                    }
                } else {
                    self.gone.remove(key);
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// The comments that came along are nobody's new Inbox row (law 25).
    fn quiet(&self, key: &str) -> Result<(), String> {
        let world = self.store.snapshot().unwrap();
        let id = world.issues.iter().find(|i| i.key == key).unwrap().id();
        for human in &self.humans {
            let rows = self.store.inbox(human).unwrap();
            if rows.iter().any(|row| row.issue_key == key) {
                return Err(format!("{key} is new and already in an Inbox"));
            }
        }
        if self.notified.iter().any(|(_, issue)| *issue == id) {
            return Err(format!("{key} was pushed before it existed"));
        }
        Ok(())
    }

    fn check(&mut self) -> Result<(), String> {
        let world = self.store.snapshot().unwrap();
        // Never two live copies of one issue.
        let mut lines = BTreeSet::new();
        for issue in &world.issues {
            if !lines.insert(self.lineage[&issue.key]) {
                return Err(format!("{} is a second copy", issue.key));
            }
        }

        // What is in a personal project waits for nobody else.
        for issue in &world.issues {
            let project = world.projects.iter().find(|p| p.id == issue.project_id);
            let Some(owner) = project.and_then(|p| p.owner_id.as_ref()) else {
                continue;
            };
            let outsider = |member: &String| member != owner;
            if issue.assignee_id.as_ref().is_some_and(outsider)
                || world.requests.iter().any(|r| {
                    r.issue_key == issue.key && r.state == RequestState::Pending && outsider(&r.to)
                })
            {
                return Err(format!("{} waits for who cannot see it", issue.key));
            }
        }

        // No push for what came along with a move (law 28).
        let head = self.store.head_seq().unwrap();
        let moved: BTreeSet<IssueId> = log(&self.store)
            .iter()
            .filter(|e| e.kind == events::ISSUE_MOVED && e.at == self.now)
            .filter_map(|e| {
                let key = e.issue_key.as_ref()?;
                world.issues.iter().find(|i| &i.key == key).map(Issue::id)
            })
            .collect();
        while self.store.push_cursor().unwrap() < head {
            for sent in notify::step(&self.store, self.now).unwrap() {
                if let Message::Show(show) = &sent.message {
                    if moved.contains(&show.issue) {
                        return Err(format!("a push for what moved: {show:?}"));
                    }
                    self.notified
                        .push((sent.member.clone(), show.issue.clone()));
                }
            }
        }

        // Nothing of a project reaches who cannot see it (laws 15, 18, 30).
        // What a move says of where it came from is the one thing it tells.
        for (i, human) in self.humans.iter().enumerate() {
            let other = &self.humans[1 - i];
            let theirs: Vec<&Project> = (world.projects.iter())
                .filter(|p| p.owner_id.as_ref() == Some(other))
                .collect();
            let secret: BTreeSet<&str> = (self.keys.iter())
                .filter(|key| {
                    theirs
                        .iter()
                        .any(|p| key.starts_with(&format!("{}-", p.key)))
                })
                .map(String::as_str)
                .chain(theirs.iter().map(|p| p.id.as_str()))
                .collect();
            let viewer = Viewer {
                member: human,
                workspace: None,
            };
            let (read, _) = self.store.events_after_in(viewer, 0, ALL).unwrap();
            let mut said: Vec<Value> = read
                .into_iter()
                .map(|mut event| {
                    if event.kind == events::ISSUE_MOVED {
                        event.payload["from"].take();
                        event.payload["root"].take();
                    }
                    json!([event.issue_key, event.payload])
                })
                .collect();
            let now = self.store.snapshot_in(viewer).unwrap();
            for issue in &now.issues {
                let history = self.store.issue_history(&issue.id()).unwrap();
                said.extend(history.into_iter().map(|mut event| {
                    if event.kind == events::ISSUE_MOVED {
                        event.payload["from"].take();
                        event.payload["root"].take();
                    }
                    json!([event.issue_key, event.payload])
                }));
            }
            said.push(serde_json::to_value((&now.issues, &now.links, &now.mentions)).unwrap());
            if let Some(leak) = said.iter().find_map(|value| names(value, &secret)) {
                return Err(format!("{} reads {leak}", MOVE_HUMANS[i]));
            }
        }
        Ok(())
    }
}

/// One of `secret`, as a value anywhere in `value`.
fn names(value: &Value, secret: &BTreeSet<&str>) -> Option<String> {
    match value {
        Value::String(text) => secret.contains(text.as_str()).then(|| text.clone()),
        Value::Array(items) => items.iter().find_map(|v| names(v, secret)),
        Value::Object(map) => map.values().find_map(|v| names(v, secret)),
        _ => None,
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES))]

    /// Law 37. An issue moves to another project as a new issue under a key
    /// never used, with what it had; the old one is gone and nothing of
    /// either project reaches who cannot see it. Who moved it gets the old
    /// ones back within the window while nobody else touched a copy, and
    /// there are never two live copies of an issue. Neither the move nor its
    /// Undo takes an issue with an active claim, whoever holds it. A command
    /// that fails writes nothing, and replay (law 1) gives the same.
    #[test]
    fn law_37_moves(ops in prop::collection::vec(move_op(), 1..MOVE_STEPS)) {
        let mut movers = Movers::new();
        for op in &ops {
            if let Err(broken) = movers.step(op) {
                return Err(TestCaseError::fail(format!("{op:?}: {broken}")));
            }
        }
        let histories = |store: &SqliteStore| -> Vec<Vec<Event>> {
            (store.snapshot().unwrap().issues.iter())
                .map(|i| store.issue_history(&i.id()).unwrap())
                .collect()
        };
        let before = (movers.store.snapshot().unwrap(), histories(&movers.store));
        movers.store.rebuild_projections().unwrap();
        let after = (movers.store.snapshot().unwrap(), histories(&movers.store));
        prop_assert_eq!(before, after);
    }
}

/// `steps()` with issues to work on from the start and more of them moved and
/// linked along the way, so that runs finish and block things.
fn working_steps() -> impl Strategy<Value = Vec<Step>> {
    let by = |actor, command| Step { actor, command };
    // Mostly in the shared project of the setup, after the personal ones.
    let place = prop_oneof![4 => Just(2usize), 1 => 0..2usize];
    let made = (place, prop::option::of(0..2usize)).prop_map(move |(project, assignee)| {
        by(
            ActorSpec::Member(0),
            CommandSpec::CreateIssue {
                project,
                title: "Work".into(),
                description: None,
                status: Some(Status::Todo),
                assignee,
                epic: None,
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: vec![],
            },
        )
    });
    let anyone = || prop_oneof![2 => Just(ActorSpec::System), 1 => actor_spec()];
    let statuses = [
        Status::InProgress,
        Status::InReview,
        Status::Done,
        Status::Done,
    ];
    let moved = (anyone(), index(), prop::sample::select(statuses.to_vec())).prop_map(
        move |(actor, issue, status)| {
            by(
                actor,
                CommandSpec::MoveIssue {
                    issue,
                    status: Some(status),
                    before: None,
                    after: None,
                    note: None,
                },
            )
        },
    );
    let linked = (anyone(), index(), index()).prop_map(move |(actor, issue, other)| {
        by(
            actor,
            CommandSpec::UpdateIssue {
                issue,
                title: None,
                description: None,
                status: None,
                assignee: None,
                epic: None,
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: None,
                pr_add: vec![],
                pr_remove: vec![],
                add_link: Some((Relation::BlockedBy, other)),
                remove_link: None,
                close_sub_issues: false,
                note: None,
            },
        )
    });
    let extra = (
        any::<prop::sample::Index>(),
        prop_oneof![3 => moved, 1 => linked],
    );
    let parts = (
        prop::collection::vec(made, 1..6),
        steps(),
        prop::collection::vec(extra, 0..25),
    );
    parts.prop_map(|(made, random, extra)| {
        let mut steps = setup();
        steps.extend(made);
        let start = steps.len();
        steps.extend(random);
        for (at, step) in extra {
            steps.insert(start + at.index(steps.len() - start + 1), step);
        }
        steps
    })
}

/// What a reader's Pulse is composed from, and one answer of it.
struct PulseRead {
    board: Board,
    ask: Ask,
}

impl PulseRead {
    fn new(store: &SqliteStore, reader: &str, since: Since, now: i64) -> PulseRead {
        let here = store.workspaces().unwrap().remove(0);
        let viewer = Viewer {
            member: reader,
            workspace: Some(&here.id),
        };
        PulseRead {
            board: store.pulse_in(viewer, since, now).unwrap(),
            ask: Ask {
                workspace: here.slug,
                reader: reader.to_string(),
                now,
                tz: DEFAULT_TZ.to_string(),
                since,
                projects: vec![],
                members: vec![],
            },
        }
    }

    fn answer(&self, projects: &[String], members: &[String]) -> Result<Value, Error> {
        let ask = Ask {
            projects: projects.to_vec(),
            members: members.to_vec(),
            ..self.ask.clone()
        };
        compose(&self.board, &ask).map(|pulse| serde_json::to_value(pulse).unwrap())
    }
}

/// The issues the headline counts as finished.
fn headline_finished(answer: &Value) -> BTreeSet<String> {
    let pieces = answer["headline"]["pieces"].as_array().unwrap();
    let after = pieces
        .iter()
        .position(|p| p["text"] == " finished ")
        .unwrap();
    strings(&pieces[after + 1]["issues"])
}

fn strings(list: &Value) -> BTreeSet<String> {
    let items = list.as_array().into_iter().flatten();
    items.filter_map(Value::as_str).map(String::from).collect()
}

/// Every issue key an answer says, wherever it says it.
fn keys_said(answer: &Value, said: &mut BTreeSet<String>) {
    match answer {
        Value::Object(fields) => {
            for (name, value) in fields {
                match name.as_str() {
                    "issues" | "finished" | "in_progress" | "in_review" | "waiting" | "by" => {
                        said.extend(strings(value));
                    }
                    "issue" => said.extend(value.as_str().map(String::from)),
                    _ => {}
                }
                keys_said(value, said);
            }
        }
        Value::Array(items) => items.iter().for_each(|item| keys_said(item, said)),
        _ => {}
    }
}

/// The entries of `list` by their `field`.
fn named_by<'a>(list: &'a Value, field: &str) -> BTreeMap<String, &'a Value> {
    let items = list.as_array().unwrap().iter();
    items
        .map(|item| (item[field].as_str().unwrap().to_string(), item))
        .collect()
}

/// Work in a project, up to done, with a blocked issue and a comment beside it.
fn work_in(store: &SqliteStore, project: &str, member: &str, from: i64) {
    let actor = Actor::Member(member.to_string());
    let mut at = from;
    let mut apply = |command: Command| {
        at += 1;
        store
            .transact(&mut |tx| apply_here(tx, &actor, &command, at))
            .unwrap()
    };
    let draft = |title: &str| {
        Command::CreateIssue(IssueDraft {
            project_id: project.to_string(),
            title: title.to_string(),
            status: Some(Status::Todo),
            assignee_id: Some(member.to_string()),
            ..IssueDraft::default()
        })
    };
    let key = |events: Vec<Event>| events[0].issue.as_ref().unwrap().key().to_string();
    let done = key(apply(draft("Unseen")));
    for status in [Status::InProgress, Status::Done] {
        apply(Command::UpdateIssue {
            key: done.clone(),
            patch: IssuePatch {
                status: Some(status),
                ..IssuePatch::default()
            },
        });
    }
    let blocker = key(apply(draft("Unseen blocker")));
    let blocked = key(apply(draft("Unseen blocked")));
    apply(Command::UpdateIssue {
        key: blocked,
        patch: IssuePatch {
            add_links: vec![LinkRef {
                relation: Relation::BlockedBy,
                key: blocker,
            }],
            ..IssuePatch::default()
        },
    });
    apply(Command::CreateComment {
        issue_key: done,
        body: "Unseen".into(),
        attachments: vec![],
        reply_to: None,
    });
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES / 2))]

    /// Law 36. Pulse: a read writes nothing, says nothing its reader cannot
    /// see, repeats, adds up, and every filter narrows it.
    #[test]
    fn law_36_pulse(
        steps in working_steps(),
        from in prop::option::of(any::<prop::sample::Index>()),
        projects in prop::collection::vec(index(), 0..3),
        members in prop::collection::vec(index(), 0..3),
    ) {
        // The period starts right after one of the steps, or before them all.
        let from = from.filter(|_| !steps.is_empty()).map(|at| at.index(steps.len()));
        let store = SqliteStore::open_in_memory_copy().unwrap();
        let mut trail = Trail::default();
        let mut uploaded = BTreeSet::new();
        // What the states between the steps show: what was done when the period
        // started, and who last moved each issue to done since.
        let mut done_then: BTreeSet<IssueId> = BTreeSet::new();
        let mut moved: BTreeMap<IssueId, String> = BTreeMap::new();
        let done_in = |world: &Snapshot| -> BTreeSet<IssueId> {
            let done = world.issues.iter().filter(|i| i.status == Status::Done);
            done.map(Issue::id).collect()
        };
        let mut last = world_of(&store);
        for index in 0..steps.len() {
            let outcome = execute(&store, &steps, index, Reads::Commands, &mut trail);
            let events = outcome.events().to_vec();
            upload_for_newcomers(&store, &mut uploaded);
            if !events.is_empty() {
                let after = world_of(&store);
                if from.is_none_or(|from| index > from) {
                    for id in done_in(&after).difference(&done_in(&last)) {
                        if last.issues.iter().any(|i| i.id() == *id) {
                            let by = events.iter().rev().find(|e| e.issue.as_ref() == Some(id));
                            moved.insert(id.clone(), by.unwrap().actor.clone());
                        }
                    }
                }
                last = after;
            }
            if from == Some(index) {
                done_then = done_in(&last);
            }
        }

        let end = clock_after(&steps);
        let now = end + 1_000;
        let since = from.map_or(Since::Span(86_400_000), |at| Since::At(clock(&steps, at)));
        let world = world_of(&store);
        let untouched = state(&store);
        let readers = world.members.iter().filter(|m| m.revoked_at.is_none());
        for reader in readers {
            let seen: Vec<&Project> = (world.projects.iter())
                .filter(|p| may_see_project(&world, &reader.id, p))
                .collect();
            let hidden: Vec<&Project> = (world.projects.iter())
                .filter(|p| !may_see_project(&world, &reader.id, p))
                .collect();
            let read = PulseRead::new(&store, &reader.id, since, now);
            let whole = read.answer(&[], &[]).unwrap();

            // The same log gives the same answer.
            let again = PulseRead::new(&store, &reader.id, since, now);
            prop_assert_eq!(&again.answer(&[], &[]).unwrap(), &whole);

            // It names only what the reader sees.
            let visible: BTreeSet<String> = (world.issues.iter())
                .filter(|i| seen.iter().any(|p| p.id == i.project_id))
                .map(|i| i.key.clone())
                .collect();
            let mut said = BTreeSet::new();
            keys_said(&whole, &mut said);
            prop_assert!(said.is_subset(&visible), "{said:?} of {visible:?}");
            for id in named_by(&whole["choices"]["projects"], "id").keys() {
                prop_assert!(seen.iter().any(|p| p.id == *id), "project {id}");
            }
            for project in &hidden {
                let refused = read.answer(std::slice::from_ref(&project.id), &[]);
                prop_assert_eq!(refused.unwrap_err().code(), "not_found");
            }

            // Finished is done now, not done then, and moved to done since.
            let expected: BTreeSet<String> = (world.issues.iter())
                .filter(|i| i.status == Status::Done && visible.contains(&i.key))
                .filter(|i| !done_then.contains(&i.id()))
                .filter(|i| {
                    let by = moved.get(&i.id());
                    let credited = i.assignee_id.as_ref().or(by);
                    by.is_some() && world.members.iter().any(|m| Some(&m.id) == credited)
                })
                .map(|i| i.key.clone())
                .collect();
            prop_assert_eq!(&headline_finished(&whole), &expected, "{}", &reader.name);

            // A filtered answer adds up, lists nothing new, and counts as its
            // choices say.
            let projects: Vec<String> = (projects.iter())
                .filter_map(|n| nth(&seen, *n))
                .map(|p| p.id.clone())
                .collect();
            let members: Vec<String> = (members.iter())
                .filter_map(|n| nth(&world.members, *n))
                .map(|m| m.id.clone())
                .collect();
            let narrow = read.answer(&projects, &members).unwrap();
            for answer in [&whole, &narrow] {
                let sections = answer["members"].as_array().unwrap();
                let each: Vec<String> = (sections.iter())
                    .flat_map(|s| strings(&s["finished"]))
                    .collect();
                let headline = headline_finished(answer);
                prop_assert_eq!(each.len(), headline.len());
                prop_assert_eq!(each.into_iter().collect::<BTreeSet<_>>(), headline);
            }
            prop_assert!(headline_finished(&narrow).is_subset(&headline_finished(&whole)));
            let all_sections = named_by(&whole["members"], "id");
            for (id, section) in named_by(&narrow["members"], "id") {
                let Some(all) = all_sections.get(&id) else {
                    return Err(TestCaseError::fail(format!("a new section for {id}")));
                };
                for list in ["finished", "in_progress", "in_review", "waiting"] {
                    prop_assert!(strings(&section[list]).is_subset(&strings(&all[list])), "{list}");
                }
            }
            for list in ["blocked", "needs_you", "quiet"] {
                let all = whole[list].as_array().unwrap();
                let narrow = narrow[list].as_array().unwrap();
                prop_assert!(narrow.iter().all(|item| all.contains(item)), "{list}");
            }
            for (id, choice) in named_by(&narrow["choices"]["projects"], "id") {
                let picked = read.answer(&[id], &members).unwrap();
                prop_assert_eq!(&choice["finished"], &json!(headline_finished(&picked).len()));
            }
            for (id, choice) in named_by(&narrow["choices"]["members"], "id") {
                let picked = read.answer(&projects, &[id]).unwrap();
                prop_assert_eq!(&choice["finished"], &json!(headline_finished(&picked).len()));
            }
            let any_project = read.answer(&[], &members).unwrap();
            let anyone = read.answer(&projects, &[]).unwrap();
            prop_assert_eq!(
                &narrow["choices"]["all_projects"],
                &json!(headline_finished(&any_project).len())
            );
            prop_assert_eq!(
                &narrow["choices"]["everyone"],
                &json!(headline_finished(&anyone).len())
            );
        }

        // Reading wrote nothing.
        prop_assert_eq!(&state(&store), &untouched);

        // What happens where a reader does not look changes nothing for them.
        for (turn, reader) in world.members.iter().enumerate() {
            if reader.revoked_at.is_some() {
                continue;
            }
            // Later than the work of the turns before, and before the read.
            let at = end + 100 * i64::try_from(turn).unwrap();
            let now = at + 100;
            let world = world_of(&store);
            let projects: Vec<String> = (projects.iter())
                .filter_map(|n| {
                    let seen: Vec<&Project> = (world.projects.iter())
                        .filter(|p| may_see_project(&world, &reader.id, p))
                        .collect();
                    nth(&seen, *n).map(|p| p.id.clone())
                })
                .collect();
            let members: Vec<String> = (members.iter())
                .filter_map(|n| nth(&world.members, *n))
                .map(|m| m.id.clone())
                .collect();
            let read = PulseRead::new(&store, &reader.id, since, now);
            let whole = read.answer(&[], &[]).unwrap();
            let narrow = read.answer(&projects, &members).unwrap();
            for project in &world.projects {
                if may_see_project(&world, &reader.id, project) {
                    continue;
                }
                let worker = world.members.iter().find(|m| {
                    m.kind == Kind::Human && may_see_project(&world, &m.id, project)
                });
                if let Some(worker) = worker {
                    work_in(&store, &project.id, &worker.id, at);
                }
            }
            let after = PulseRead::new(&store, &reader.id, since, now);
            prop_assert_eq!(&after.answer(&[], &[]).unwrap(), &whole, "{}", &reader.name);
            prop_assert_eq!(&after.answer(&projects, &members).unwrap(), &narrow);
        }
    }
}

/// How long a stream may take to give what it owes, or to end.
const STREAM_WAIT: std::time::Duration = std::time::Duration::from_secs(2);

/// What the one open stream of a run is signed in with.
#[derive(Debug, Clone, Copy)]
enum StreamSignIn {
    Browser,
    Device,
    AgentToken,
}

#[derive(Debug, Clone)]
enum StreamOp {
    Write(Box<Step>),
    /// Read this many messages, or all there are when that is fewer.
    Read(usize),
    /// Another sign-in of the same human ends, a browser session or a device.
    /// An agent's token cannot end alone, so an agent's run skips this.
    OtherEnds {
        device: bool,
    },
    End,
}

fn stream_ops() -> impl Strategy<Value = Vec<StreamOp>> {
    let write = (actor_spec(), command_spec())
        .prop_map(|(actor, command)| StreamOp::Write(Box::new(Step { actor, command })));
    let op = prop_oneof![
        8 => write,
        4 => (1..12usize).prop_map(StreamOp::Read),
        1 => any::<bool>().prop_map(|device| StreamOp::OtherEnds { device }),
        1 => Just(StreamOp::End),
    ];
    prop::collection::vec(op, 0..MAX_STEPS)
}

/// A secret a request signs in with.
enum Secret {
    Session(String),
    Token(String),
}

impl Secret {
    fn browser(store: &SqliteStore, member: &str) -> Secret {
        // Sessions expire by the server's real clock, not the run's.
        let now = zirkular::now_ms();
        Secret::Session(zirkular::auth::start_session(store, member, now).unwrap())
    }

    fn device(store: &SqliteStore, member: &str, token: &str) -> Secret {
        let command = Command::LoginDevice {
            member_id: member.into(),
            name: "Phone".into(),
            platform: Platform::Android,
            token_hash: hash_secret(token),
        };
        store
            .transact(&mut |tx| apply_here(tx, &Actor::System, &command, CLOCK_START))
            .unwrap();
        Secret::Token(token.into())
    }

    fn works(&self, store: &SqliteStore) -> bool {
        let now = zirkular::now_ms();
        match self {
            Secret::Session(secret) => zirkular::auth::member_for_session(store, secret, now)
                .unwrap()
                .is_some(),
            Secret::Token(token) => zirkular::auth::token_bearer(store, token, now)
                .unwrap()
                .is_some(),
        }
    }

    /// Sign out, revoke the device, or end the agent's account.
    fn end(&self, store: &SqliteStore, member: &str, now: i64) {
        match self {
            Secret::Session(secret) => zirkular::auth::end_session(store, secret).unwrap(),
            Secret::Token(token) => match store.device_for_token(&hash_secret(token)).unwrap() {
                Some((_, device)) => {
                    assert!(store.revoke_device(member, &device.id, now).unwrap());
                }
                None => {
                    let command = Command::EndAccount { id: member.into() };
                    store
                        .transact(&mut |tx| apply_here(tx, &Actor::System, &command, now))
                        .unwrap();
                }
            },
        }
    }
}

/// One open sync stream, read only as far as the run asks, and what the law
/// says it owes.
struct OpenStream {
    runtime: tokio::runtime::Runtime,
    body: axum::body::Body,
    member: String,
    /// The seq of the last message received.
    after: i64,
    /// Read from the log by now and not received yet: the stream reads all
    /// there is when it has nothing left to give.
    owed: std::collections::VecDeque<i64>,
    /// The head of the log when the sign-in ended.
    ended_at: Option<i64>,
    closed: bool,
}

impl OpenStream {
    fn open(
        store: &std::sync::Arc<SqliteStore>,
        secret: &Secret,
        member: &str,
        after: i64,
    ) -> Self {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let request = HttpRequest::get(format!("/api/sync?after={after}"));
        let request = match secret {
            Secret::Session(secret) => request.header(
                header::COOKIE,
                format!("{}={secret}", zirkular::server::SESSION_COOKIE),
            ),
            Secret::Token(token) => {
                request.header(header::AUTHORIZATION, format!("Bearer {token}"))
            }
        };
        let request = request.body(axum::body::Body::empty()).unwrap();
        let app = zirkular::server::router(store.clone());
        let response = runtime.block_on(app.oneshot(request)).unwrap();
        assert_eq!(response.status(), StatusCode::OK);
        OpenStream {
            runtime,
            body: response.into_body(),
            member: member.into(),
            after,
            owed: Default::default(),
            ended_at: None,
            closed: false,
        }
    }

    /// The seq of the next message, or `None` once the server ended the stream.
    fn receive(&mut self) -> Result<Option<i64>, TestCaseError> {
        let body = &mut self.body;
        let frame = self
            .runtime
            .block_on(async { tokio::time::timeout(STREAM_WAIT, body.frame()).await });
        let Ok(frame) = frame else {
            return Err(TestCaseError::fail(format!(
                "neither a message nor the end (ended at {:?}, after {}, owed {:?})",
                self.ended_at, self.after, self.owed
            )));
        };
        let Some(frame) = frame else {
            self.closed = true;
            return Ok(None);
        };
        let text = String::from_utf8(frame.unwrap().into_data().unwrap().to_vec()).unwrap();
        let id = text.lines().find_map(|line| line.strip_prefix("id:"));
        Ok(Some(
            id.expect("a message has an id").trim().parse().unwrap(),
        ))
    }

    /// Read up to `count` messages and hold each against what is owed.
    fn read(&mut self, store: &SqliteStore, count: usize) -> Result<(), TestCaseError> {
        for _ in 0..count {
            if self.closed {
                break;
            }
            if self.owed.is_empty() && self.ended_at.is_none() {
                let (visible, _) = store
                    .events_after_for(&self.member, self.after, ALL)
                    .unwrap();
                self.owed = visible.iter().map(|e| e.seq).collect();
                // Nothing to give: reading would only wait.
                if self.owed.is_empty() {
                    break;
                }
            }
            let got = self.receive()?;
            match (got, self.ended_at) {
                (Some(seq), Some(end)) => {
                    prop_assert!(seq <= end, "{seq} was written after the end at {end}");
                    prop_assert_eq!(Some(seq), self.owed.pop_front(), "after the end");
                }
                // What was still owed may or may not arrive.
                (None, Some(_)) => {}
                (got, None) => prop_assert_eq!(got, self.owed.pop_front(), "signed in"),
            }
            self.after = got.unwrap_or(self.after);
        }
        Ok(())
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(CASES / 2))]

    /// Law 39. Live streams: nothing written after the sign-in ended is ever
    /// received, and while it holds, what is received is the reader's log in
    /// order with no gap. The notification stream asks the same `SignIn`
    /// (`tests/push_api/stream.rs`).
    #[test]
    fn law_39_live_streams(
        sign_in in prop_oneof![
            Just(StreamSignIn::Browser),
            Just(StreamSignIn::Device),
            Just(StreamSignIn::AgentToken),
        ],
        from in any::<prop::sample::Index>(),
        ops in stream_ops(),
    ) {
        let mut steps = setup();
        let ready = steps.len();
        steps.extend(ops.iter().filter_map(|op| match op {
            StreamOp::Write(step) => Some(Step::clone(step)),
            _ => None,
        }));
        let store = std::sync::Arc::new(SqliteStore::open_in_memory_copy().unwrap());
        let mut trail = Trail::default();
        let mut uploaded = BTreeSet::new();
        let mut write = |index: usize| {
            execute(&store, &steps, index, Reads::Commands, &mut trail);
            upload_for_newcomers(&store, &mut uploaded);
        };
        (0..ready).for_each(&mut write);

        let name = match sign_in {
            StreamSignIn::AgentToken => "Bot",
            _ => "Ada",
        };
        let member = store.members().unwrap().into_iter().find(|m| m.name == name).unwrap().id;
        let secret = match sign_in {
            StreamSignIn::Browser => Secret::browser(&store, &member),
            StreamSignIn::Device => Secret::device(&store, &member, "zkd_stream"),
            StreamSignIn::AgentToken => {
                let token = zirkular::auth::mint_token(&*store, &member, CLOCK_START).unwrap();
                Secret::Token(token)
            }
        };
        let after = from.index(store.head_seq().unwrap() as usize + 1) as i64;
        let mut stream = OpenStream::open(&store, &secret, &member, after);
        let now = clock_after(&steps) + 1_000;

        let mut next = ready;
        for (n, op) in ops.iter().enumerate() {
            let head = store.head_seq().unwrap();
            match op {
                StreamOp::Write(_) => {
                    write(next);
                    next += 1;
                }
                StreamOp::Read(count) => stream.read(&store, *count)?,
                StreamOp::OtherEnds { device } => {
                    let agent = matches!(sign_in, StreamSignIn::AgentToken);
                    // A member whose account a write ended gets no other sign-in.
                    if !agent && secret.works(&store) {
                        let other = if *device {
                            Secret::device(&store, &member, &format!("zkd_other_{n}"))
                        } else {
                            Secret::browser(&store, &member)
                        };
                        other.end(&store, &member, now);
                    }
                }
                StreamOp::End => {
                    if secret.works(&store) {
                        secret.end(&store, &member, now);
                    }
                }
            }
            // A write may end it too, by ending the account.
            if stream.ended_at.is_none() && !secret.works(&store) {
                stream.ended_at = Some(head);
            }
        }

        if stream.ended_at.is_none() {
            stream.read(&store, ALL)?;
            stream.ended_at = Some(store.head_seq().unwrap());
            secret.end(&store, &member, now);
        }
        stream.read(&store, ALL)?;
        prop_assert!(stream.closed);
    }
}
