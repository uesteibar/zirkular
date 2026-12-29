//! Property tests for the laws in `LAWS.md`.
//!
//! Each case runs a random sequence of commands from random actors against a
//! fresh in-memory store, then checks the laws on the result.
//!
//! Not every law has a test here: `LAWS.md` says which do. A test runs
//! `DEFAULT_CASES` cases, or `PROPTEST_CASES` of them (CI: 256). Locally, run
//! the laws your change touches: `cargo test --test laws law_12`.
//!
//! Saved seeds: every test replays every one of them, so only a run with
//! `PROPTEST_CASES` set (CI) reads `laws.proptest-regressions`. A run without
//! it saves what fails to `laws.local-regressions` (ignored by git) and replays
//! that next time. Copy the line into the first file to keep it.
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

use proptest::prelude::*;
use proptest::test_runner::FileFailurePersistence;
use serde_json::{json, Value};
use zirkular::apply::apply_to_in;
use zirkular::apply::queue::{ANSWERED as HELD_ANSWER, HOLD_MS};
use zirkular::apply::restore::RESTORE_WINDOW_MS;
use zirkular::attachments::{self, Attachment};
use zirkular::auth::hash_secret;
use zirkular::events;
use zirkular::model::{
    Actor, AgentAccess, AnswerDraft, Block, BlockValue, Code, CodeKind, Command, Event, InboxMark,
    InboxRow, Issue, IssueDraft, IssueId, IssuePatch, Kind, LinkRef, Member, Membership,
    NotificationsPatch, PendingAction, Project, QuietPatch, RecurrenceDraft, Relation, Request,
    RequestState, Resolution, Status, Workspace, WorkspaceRole, DEFAULT_CLAIM_TTL_SECS, GLYPHS,
    MAX_CLAIM_TTL_SECS, MAX_SESSION_CHARS, MIN_CLAIM_TTL_SECS, PROJECT_ICONS,
};
use zirkular::push::notify;
use zirkular::push::payload::Message;
use zirkular::store::{Snapshot, SqliteStore, Store, Tx, Viewer};
use zirkular::views::{DisplayPatch, Due, Field, Filter, Layout, Op};
use zirkular::Error;

/// Cases per test when `PROPTEST_CASES` is not set. CI sets it to 256.
const DEFAULT_CASES: u32 = 16;
const MAX_STEPS: usize = 40;
const ALL: usize = usize::MAX;
const CLOCK_START: i64 = 1_000;
const CLOCK_TICK: i64 = 10;
const NOBODY: &str = "ghost";
const NO_ISSUE: &str = "ZIR-0";
/// The keys and labels a town picks from: few, so that workspaces share them.
/// The last two are also the keys of personal projects in a town.
const TOWN_KEYS: [&str; 6] = ["ZIR", "OPS", "WEB", "APP", "CY", "EVE"];
const TOWN_LABELS: [&str; 2] = ["bug", "chore"];
/// An issue no town ever makes.
const NO_TOWN_ISSUE: &str = "NONE-1";
/// The index that stands for something unknown, where one is meaningful.
const UNKNOWN: usize = 7;

/// proptest reads `PROPTEST_CASES` into its default config, so what is ours is
/// the run without it: fewer cases, and the local seed file (see the top).
fn config() -> ProptestConfig {
    let mut config = ProptestConfig::default();
    if std::env::var_os("PROPTEST_CASES").is_none() {
        config.cases = DEFAULT_CASES;
        config.failure_persistence = Some(Box::new(FileFailurePersistence::WithSource(
            "local-regressions",
        )));
    }
    config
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

/// A filter of a view: its field, `is` or `is_not`, and which values.
type FilterSpec = (usize, bool, Vec<usize>);
/// Some of a display: the layout, and whether to show canceled and sub-issues.
type DisplaySpec = (usize, bool, bool);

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
    CreateView {
        project: usize,
        name: String,
        filters: Vec<FilterSpec>,
        display: Option<DisplaySpec>,
    },
    UpdateView {
        view: usize,
        name: Option<String>,
        filters: Option<Vec<FilterSpec>>,
        display: Option<DisplaySpec>,
        /// Move before (`true`) or after the n-th view of its project.
        place: Option<(usize, bool)>,
    },
    DeleteView {
        view: usize,
    },
    /// The n-th view deleted on its own, as the log has them.
    RestoreView {
        deleted: usize,
    },
    CreateLabel {
        name: String,
    },
    CreateIssue {
        project: usize,
        title: String,
        description: Option<String>,
        status: Option<Status>,
        note: Option<String>,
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
        add_labels: Vec<usize>,
        remove_labels: Vec<usize>,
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

/// A workspace's picture: left alone, removed, or one the server takes.
fn picture() -> impl Strategy<Value = Option<String>> {
    prop_oneof![
        Just(None),
        Just(Some(String::new())),
        image().prop_filter("one the server takes", |i| {
            i.as_ref().is_some_and(|uri| !uri.contains("svg"))
        }),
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

fn view_command() -> impl Strategy<Value = CommandSpec> {
    let place = prop::option::of((index(), any::<bool>()));
    let changes = (
        prop::option::of(view_name()),
        prop::option::of(view_filters()),
        prop::option::of(view_display()),
        place,
    );
    prop_oneof![
        3 => (index(), view_name(), view_filters(), prop::option::of(view_display())).prop_map(
            |(project, name, filters, display)| CommandSpec::CreateView { project, name, filters, display }
        ),
        3 => (index(), changes).prop_map(|(view, (name, filters, display, place))| {
            CommandSpec::UpdateView { view, name, filters, display, place }
        }),
        1 => index().prop_map(|view| CommandSpec::DeleteView { view }),
        1 => index().prop_map(|deleted| CommandSpec::RestoreView { deleted }),
    ]
}

/// The setup, then views as often as everything else.
fn view_steps() -> impl Strategy<Value = Vec<Step>> {
    let command = prop_oneof![view_command(), command_spec()];
    let step = (actor_spec(), command).prop_map(|(actor, command)| Step { actor, command });
    prop::collection::vec(step, 0..MAX_STEPS).prop_map(|steps| [setup(), steps].concat())
}

/// Now and then blank, which is refused.
fn view_name() -> impl Strategy<Value = String> {
    prop_oneof![9 => title(), 1 => Just("  ".to_string())]
}

fn view_filters() -> impl Strategy<Value = Vec<FilterSpec>> {
    let values = prop::collection::vec(index(), 1..3);
    prop::collection::vec((index(), any::<bool>(), values), 0..3)
}

fn view_display() -> impl Strategy<Value = DisplaySpec> {
    (index(), any::<bool>(), any::<bool>())
}

fn view_display_patch((layout, canceled, sub_issues): DisplaySpec) -> DisplayPatch {
    DisplayPatch {
        layout: Some([Layout::List, Layout::Board, Layout::Daily][layout % 3]),
        canceled: Some(canceled),
        sub_issues: Some(sub_issues),
        ..DisplayPatch::default()
    }
}

/// Values that exist mostly, so most views are written; two filters of one
/// field, or an unknown member, must be refused.
fn view_filter(world: &Snapshot, project_id: &str, (field, is, values): &FilterSpec) -> Filter {
    let field = Field::ALL[field % Field::ALL.len()];
    let value = |n: usize| -> String {
        let pick = |words: &[&str]| words[n % words.len()].to_string();
        match field {
            Field::Status => Status::ALL[n % Status::ALL.len()].as_str().into(),
            Field::Assignee if n == UNKNOWN => NOBODY.into(),
            Field::Assignee => nth(&world.members, n)
                .filter(|_| n.is_multiple_of(2))
                .map_or_else(|| pick(&["me", "none"]), |m| m.id.clone()),
            Field::Epic => (world.epics.iter())
                .filter(|e| e.project_id == project_id)
                .nth(n)
                .map_or("none".into(), |e| e.id.clone()),
            Field::Label => {
                nth(&world.workspace_labels, n).map_or("none".into(), |l| l.name.clone())
            }
            Field::Due => Due::ALL[n % Due::ALL.len()].as_str().into(),
            Field::Complexity => pick(&["trivial", "mid", "deep", "none"]),
        }
    };
    let mut values: Vec<String> = values.iter().map(|n| value(*n)).collect();
    values.sort();
    values.dedup();
    let op = if *is { Op::Is } else { Op::IsNot };
    Filter { field, op, values }
}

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
        8 => view_command(),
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
            prop::bool::weighted(0.1),
        )
            .prop_map(
                |(project, title, description, status, assignee, epic, (due_date, (due_time, due_tz), complexity), labels, misfit)| {
                    // Usually the note the status asks for; now and then the wrong one, which is refused.
                    let note = ((status == Some(Status::Waiting)) != misfit)
                        .then(|| "the deploy, from ops".to_string());
                    CommandSpec::CreateIssue {
                        note,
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
            // The whole set, or (refused together with it) what to add and remove.
            (prop::option::of(prop::collection::vec(index(), 0..3)), prop::collection::vec(index(), 0..3), prop::collection::vec(index(), 0..3)),
            prop::collection::vec(pr_index(), 0..4),
            prop::collection::vec(pr_index(), 0..3),
            prop::option::of((relation(), index())),
            prop::option::of((relation(), index())),
            (any::<bool>(), prop::option::of(prop::option::of(due_date_index())), changed_due_time(), prop::option::of(prop::option::of(complexity_index())), note()),
        )
            .prop_map(
                |(issue, title, description, status, assignee, epic, (labels, add_labels, remove_labels), pr_add, pr_remove, add_link, remove_link, (close_sub_issues, due_date, (due_time, due_tz), complexity, note))| {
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
                        add_labels,
                        remove_labels,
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
                add_labels: vec![],
                remove_labels: vec![],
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
    (toggle(), toggle(), toggle(), toggle(), toggle(), time).prop_map(
        |(requests, mentions, replies, due, enabled, from)| NotificationsPatch {
            requests,
            mentions,
            replies,
            due,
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
                // After Ada's personal project.
                project: 1,
                title: "First".into(),
                description: None,
                status: None,
                note: None,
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
            CommandSpec::CreateView {
                project: p,
                name,
                filters,
                display,
            } => Command::CreateView {
                project_id: project(*p),
                name: name.clone(),
                filters: (filters.iter())
                    .map(|f| view_filter(world, &project(*p), f))
                    .collect(),
                display: display.map(view_display_patch).unwrap_or_default(),
            },
            CommandSpec::UpdateView {
                view: v,
                name,
                filters,
                display,
                place,
            } => {
                let view = nth(&world.views, *v);
                let of = view.map_or(NOBODY, |v| v.project_id.as_str());
                let own: Vec<_> = world.views.iter().filter(|o| o.project_id == of).collect();
                let other = |before: bool| {
                    place
                        .filter(|(_, b)| *b == before)
                        .and_then(|(n, _)| nth(&own, n).map(|o| o.id.clone()))
                };
                Command::UpdateView {
                    id: view.map_or(NOBODY.into(), |v| v.id.clone()),
                    name: name.clone(),
                    filters: (filters.as_ref())
                        .map(|some| some.iter().map(|f| view_filter(world, of, f)).collect()),
                    display: display.map(view_display_patch),
                    before: other(true),
                    after: other(false),
                }
            }
            CommandSpec::DeleteView { view: v } => Command::DeleteView {
                id: nth(&world.views, *v).map_or(NOBODY.into(), |v| v.id.clone()),
            },
            CommandSpec::RestoreView { deleted: n } => Command::RestoreView {
                id: nth(&deleted_ids(log, events::VIEW_DELETED), *n)
                    .map_or(NOBODY.into(), Clone::clone),
            },
            CommandSpec::CreateLabel { name } => Command::CreateLabel { name: name.clone() },
            CommandSpec::CreateIssue {
                project: p,
                title,
                description,
                status,
                note,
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
                note: note.clone(),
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
                add_labels,
                remove_labels,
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
                    add_labels: add_labels.iter().filter_map(|n| label(*n)).collect(),
                    remove_labels: remove_labels.iter().filter_map(|n| label(*n)).collect(),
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
                    idempotency_key: None,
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

/// The first issue with this key. Two workspaces may each have one, so where a
/// law has the issue's id it uses `issue_of`.
fn issue<'a>(world: &'a Snapshot, key: &str) -> Option<&'a Issue> {
    world.issues.iter().find(|i| i.key == key)
}

fn issue_of<'a>(world: &'a Snapshot, id: &IssueId) -> Option<&'a Issue> {
    (world.issues.iter()).find(|i| i.project_id == id.project() && i.key == id.key())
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
    /// The key of every project ever made, deleted ones included, by its id:
    /// projects of two workspaces may share a key.
    made: BTreeMap<&'a str, &'a str>,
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
                self.made.insert(id, key);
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
    let mut permanent: BTreeMap<IssueId, BTreeSet<String>> = BTreeMap::new();
    let mut assignee: BTreeMap<IssueId, Option<String>> = BTreeMap::new();
    // What each move deleted, by the key it had: the `issue.moved` that follows
    // names only that key.
    let mut left: BTreeMap<&str, &IssueId> = BTreeMap::new();
    let involved = |permanent: &BTreeMap<IssueId, BTreeSet<String>>,
                    assignee: &BTreeMap<IssueId, Option<String>>,
                    key: &IssueId| {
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
                let issue = &slice["issue"];
                let id = IssueId::new(
                    issue["project_id"].as_str().unwrap(),
                    issue["key"].as_str().unwrap(),
                );
                assignee.insert(id, slice["issue"]["assignee_id"].as_str().map(String::from));
            }
        }
        let Some(key) = event.issue.as_ref() else {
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
                    .entry(key.clone())
                    .or_default()
                    .insert(event.actor.clone());
                assignee.insert(
                    key.clone(),
                    event.payload["assignee_id"].as_str().map(String::from),
                );
            }
            events::ISSUE_UPDATED => {
                if let Some(change) = event.payload.get("assignee") {
                    assignee.insert(key.clone(), change["to"].as_str().map(String::from));
                }
            }
            // A moved issue keeps who was involved in it (law 37).
            events::ISSUE_MOVED => {
                let from = left[event.payload["from"].as_str().unwrap()];
                let came = permanent.get(from).cloned().unwrap_or_default();
                permanent.insert(key.clone(), came);
                let to = event.payload["issue"]["assignee_id"].as_str();
                assignee.insert(key.clone(), to.map(String::from));
            }
            events::ISSUE_RESTORED => {
                assignee.insert(
                    key.clone(),
                    event.payload["issue"]["assignee_id"]
                        .as_str()
                        .map(String::from),
                );
            }
            events::COMMENT_CREATED => {
                let set = permanent.entry(key.clone()).or_default();
                set.insert(event.actor.clone());
                for m in event.payload["mentions"].as_array().into_iter().flatten() {
                    set.insert(m.as_str().unwrap().to_string());
                }
            }
            events::FILE_ADDED | events::FILE_RESTORED => {
                permanent
                    .entry(key.clone())
                    .or_default()
                    .insert(event.actor.clone());
            }
            events::ISSUE_CLAIMED => {
                permanent
                    .entry(key.clone())
                    .or_default()
                    .insert(event.payload["member"].as_str().unwrap().to_string());
            }
            events::REQUEST_CREATED => {
                permanent
                    .entry(key.clone())
                    .or_default()
                    .insert(event.actor.clone());
                askers.insert(event.payload["id"].as_str().unwrap(), &event.actor);
                addressees.insert(
                    event.payload["id"].as_str().unwrap(),
                    event.payload["to"].as_str().unwrap(),
                );
            }
            events::ISSUE_DELETED if event.payload["moved"] == true => {
                left.insert(key.key(), key);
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
        let reader_sees = reaches(index, &|p| p.sees_project(member, key.project()));
        if event.actor != member && event.kind != events::ISSUE_RANKED && relevant && reader_sees {
            feed.push(event.seq);
        }
    }
    feed
}

/// What `member` reads of a project, by where it read it: anything of its
/// issues, the project itself or its epics, except being told it was taken
/// out of it.
fn traces(store: &SqliteStore, member: &str, project_id: &str) -> Vec<String> {
    let views: Vec<Value> = (log(store).iter())
        .filter(|e| e.kind == events::VIEW_CREATED && e.payload["project_id"] == project_id)
        .map(|e| e.payload["id"].clone())
        .collect();
    let of_project = |e: &Event| {
        let told_out = e.kind == events::PROJECT_AGENT_REMOVED && e.payload["member"] == member;
        !told_out
            && (e.issue.as_ref().is_some_and(|i| i.project() == project_id)
                || e.payload["id"] == project_id
                || e.payload["project_id"] == project_id
                || e.payload["epic"]["project_id"] == project_id
                || (e.kind.starts_with("view.") && views.contains(&e.payload["id"])))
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
        || seen.views.iter().any(|v| v.project_id == project_id)
        || seen
            .comments
            .iter()
            .any(|c| c.issue_id.project() == project_id)
        || seen
            .files
            .iter()
            .any(|a| a.issue_id.project() == project_id)
        || seen
            .requests
            .iter()
            .any(|r| r.issue_id.project() == project_id)
    {
        found.push("snapshot content".into());
    }
    found
}

/// Law 18, checked at the end of a run of `steps`.
fn agent_access_kept(steps: &[Step]) -> Result<(), TestCaseError> {
    let store = run(steps, |_, _| {});
    let world = world_of(&store);
    let events = log(&store);
    let model = Projects::of(&events);

    for project in &world.projects {
        let closed = model.closed.get(project.id.as_str());
        prop_assert_eq!(
            project.agent_access == AgentAccess::Selected,
            closed.is_some(),
            "the mode of {}",
            &project.key
        );
        let listed: BTreeSet<&str> = project.agents.iter().map(String::as_str).collect();
        prop_assert_eq!(
            listed,
            closed.cloned().unwrap_or_default(),
            "the agents of {}",
            &project.key
        );
        let shut_out = |id: &str| {
            world
                .members
                .iter()
                .any(|m| m.id == id && m.kind == Kind::Agent && m.revoked_at.is_none())
                && !model.sees_project(id, &project.id)
        };
        for issue in world.issues.iter().filter(|i| i.project_id == project.id) {
            prop_assert!(
                !issue.assignee_id.as_deref().is_some_and(shut_out),
                "{} is assigned to an agent shut out",
                issue.key
            );
            prop_assert!(
                !issue.claim.as_ref().is_some_and(|c| shut_out(&c.member)),
                "{} is claimed by an agent shut out",
                issue.key
            );
        }
        for request in &world.requests {
            if request.issue_id.project() == project.id {
                // The generator also lets the operator ask, who is no member and reads no project.
                let asked_by_member = world.members.iter().any(|m| m.id == request.from);
                prop_assert!(
                    !shut_out(&request.to),
                    "{} asks an agent shut out",
                    request.issue_key
                );
                prop_assert!(
                    request.state != RequestState::Pending
                        || !asked_by_member
                        || model.sees_project(&request.from, &project.id),
                    "{} waits for an answer whoever asked cannot read",
                    request.issue_key
                );
                prop_assert!(
                    request.state != RequestState::Pending
                        || model.sees_project(&request.to, &project.id),
                    "{} waits for someone who cannot read the question",
                    request.issue_key
                );
            }
        }
        if project.owner_id.is_none() {
            for human in world.members.iter().filter(|m| m.kind == Kind::Human) {
                let seen = store.snapshot_for(&human.id).unwrap();
                prop_assert_eq!(
                    seen.projects.iter().any(|p| p.id == project.id),
                    model.here.contains(human.id.as_str()),
                    "{} and {}",
                    &human.name,
                    &project.key
                );
            }
        }
    }
    // Every project ever made, deleted ones included.
    for (id, key) in &model.made {
        for agent in world.members.iter().filter(|m| m.kind == Kind::Agent) {
            if !model.sees_project(&agent.id, id) {
                prop_assert_eq!(
                    traces(&store, &agent.id, id),
                    Vec::<String>::new(),
                    "{} reads {}",
                    &agent.name,
                    key
                );
            }
        }
    }
    Ok(())
}

/// Law 18 for the questions of whoever is shut out and for those waiting for
/// them, which the random runs seldom reach: by losing the project, and by
/// getting it back deleted. The only human the runs start with is its owner,
/// whom nobody removes.
#[test]
fn law_18_questions_of_whoever_is_shut_out() {
    let by = |command| Step {
        actor: ActorSpec::Member(0),
        command,
    };
    let mut removed = setup();
    removed.push(by(CommandSpec::RemoveAgent {
        project: 1,
        member: 1,
    }));
    let mut restored = setup();
    restored.extend([
        by(CommandSpec::DeleteIssue { issue: 0 }),
        by(CommandSpec::RemoveMember { target: 1 }),
        by(CommandSpec::RestoreIssue { deleted: 0 }),
    ]);
    // Bot also asks Bo, who is then removed.
    let mut asked = setup();
    asked.extend([
        Step {
            actor: ActorSpec::System,
            command: CommandSpec::JoinHuman {
                name: "Bo".into(),
                email: "bo@x.io".into(),
                role: None,
            },
        },
        Step {
            actor: ActorSpec::Member(1),
            command: CommandSpec::CreateRequest {
                issue: 0,
                to: 1,
                private: false,
                shape: Shape::Question,
                title: "Ship it?".into(),
                body: "Say".into(),
                options: vec![],
                picture: None,
            },
        },
    ]);
    let mut without = asked.clone();
    without.push(by(CommandSpec::RemoveMember { target: 2 }));
    let mut back = asked;
    back.extend([
        by(CommandSpec::DeleteIssue { issue: 0 }),
        by(CommandSpec::RemoveMember { target: 2 }),
        by(CommandSpec::RestoreIssue { deleted: 0 }),
    ]);
    for (steps, requests) in [(removed, 2), (restored, 2), (without, 3), (back, 3)] {
        let last = run(&steps, |_, _| {});
        // All were asked and are still in the record.
        assert_eq!(world_of(&last).requests.len(), requests);
        agent_access_kept(&steps).unwrap();
    }
}

/// Law 18 when two projects share a key (ZIR-231). Someone who comes in with an
/// invite has a personal project here and one in a workspace of their own, both
/// under the key of their name. The agent invited to the one here reads it, and
/// that is nothing of the other.
#[test]
fn law_18_two_projects_with_one_key() {
    let by = |actor, command| Step { actor, command };
    let mut steps = setup();
    steps.extend([
        by(ActorSpec::Member(0), CommandSpec::CreateInvite),
        by(
            ActorSpec::System,
            CommandSpec::AcceptInvite {
                code: 0,
                name: "Ax".into(),
                email: "ax@x.io".into(),
            },
        ),
        // Ax lets Bot into the personal project here, after Ada's and the
        // shared one, and writes an issue in it.
        by(
            ActorSpec::Member(2),
            CommandSpec::InviteAgent {
                project: 2,
                member: 1,
            },
        ),
        by(
            ActorSpec::Member(2),
            CommandSpec::CreateIssue {
                project: 2,
                title: "Mine".into(),
                description: None,
                status: None,
                note: None,
                assignee: None,
                epic: None,
                due_date: None,
                due_time: None,
                due_tz: None,
                complexity: None,
                labels: vec![],
            },
        ),
    ]);

    // The steps made the case: two projects with one key, Bot in one of them.
    let store = run(&steps, |_, _| {});
    let bot = store.members().unwrap()[1].id.clone();
    let projects = store.projects().unwrap();
    let shared: Vec<&Project> = projects.iter().filter(|p| p.key == "AX").collect();
    assert_eq!(shared.len(), 2, "{projects:?}");
    let seen = store.snapshot_for(&bot).unwrap();
    assert!(
        seen.issues.iter().any(|i| i.key == "AX-1"),
        "{:?}",
        seen.issues
    );
    let read: Vec<&&Project> = shared
        .iter()
        .filter(|p| seen.projects.iter().any(|s| s.id == p.id))
        .collect();
    assert_eq!(read.len(), 1, "Bot reads {read:?}");

    agent_access_kept(&steps).unwrap();
}

proptest! {
    #![proptest_config(config())]

    /// Law 1. Replay: rebuilding the projections from the log gives the live state.
    #[test]
    fn law_1_replay(steps in steps()) {
        let store = run(&steps, |_, _| {});
        let live = state(&store);

        store.rebuild_projections().unwrap();

        prop_assert_eq!(state(&store), live);
    }

    /// Law 41. Views: a view command writes about views alone and leaves every
    /// issue as it was; nothing else rewrites a view, and one goes or comes
    /// with another command only when its project does.
    #[test]
    fn law_41_views(steps in view_steps()) {
        let mut failure = None;
        run(&steps, |store, o| {
            if failure.is_none() {
                failure = views_broken(o, &world_of(store));
            }
        });
        prop_assert!(failure.is_none(), "{}", failure.unwrap_or_default());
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
        for moved in events.iter().filter(|e| e.kind == events::ISSUE_MOVED) {
            for came in moved.payload["requests"].as_array().into_iter().flatten() {
                prop_assert!(came["state"] != "pending", "a pending request moved: {came}");
            }
        }
        let mut moved_away: BTreeSet<&IssueId> = BTreeSet::new();
        // Who can see what, up to the event at hand.
        let mut projects = Projects::default();
        for event in &events {
            projects.apply(event);
            let closing = [
                events::REQUEST_ANSWERED,
                events::REQUEST_RESOLVED,
                events::REQUEST_REOPENED,
                events::ISSUE_DELETED,
                events::ISSUE_RESTORED,
            ];
            if !closing.contains(&event.kind.as_str()) {
                continue;
            }
            if event.kind == events::ISSUE_DELETED {
                if event.payload["moved"] == true {
                    moved_away.insert(event.issue.as_ref().unwrap());
                }
                continue;
            }
            if event.kind == events::ISSUE_RESTORED {
                if moved_away.remove(event.issue.as_ref().unwrap()) {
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
                prop_assert!(deleted_issues(&events).contains(event.issue.as_ref().unwrap()));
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
                    // Whoever else withdraws it did so by moving its issue,
                    // or by shutting one of its two ends out of its project.
                    let project = event.issue.as_ref().unwrap().project();
                    let both_see = [&asked.from, &asked.to]
                        .iter()
                        .all(|end| projects.sees_project(end, project));
                    if !moves.contains(&event.at) && both_see {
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
                let id = event.issue.as_ref().unwrap();
                let (Some(before), Some(after)) = (issue_of(o.world_before, id), issue_of(&world, id)) else {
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
        let mut held: BTreeMap<IssueId, (String, String, i64, Option<String>)> = BTreeMap::new();
        for event in &events {
            if event.kind == events::PROJECT_DELETED {
                // A project takes the claims of all its issues with it.
                let id = event.payload["id"].as_str().unwrap();
                held.retain(|issue, _| issue.project() != id);
                continue;
            }
            let Some(issue) = event.issue.clone() else { continue };
            let key = issue.key().to_string();
            match event.kind.as_str() {
                events::ISSUE_CLAIMED => {
                    let who = (
                        event.payload["member"].as_str().unwrap().to_string(),
                        event.payload["session"].as_str().unwrap().to_string(),
                    );
                    if let Some((member, session, expires_at, _)) = held.get(&issue) {
                        prop_assert!(
                            *expires_at <= event.at || (member, session) == (&who.0, &who.1),
                            "{key} was claimed over an active claim"
                        );
                    }
                    let url = event.payload["url"].as_str().map(str::to_string);
                    held.insert(issue, (who.0, who.1, event.payload["expires_at"].as_i64().unwrap(), url));
                }
                events::ISSUE_RELEASED => {
                    prop_assert!(held.remove(&issue).is_some(), "{key} released without a claim");
                }
                events::ISSUE_DELETED => {
                    held.remove(&issue);
                }
                // A restored issue comes back without a claim.
                events::ISSUE_RESTORED => {
                    prop_assert!(!held.contains_key(&issue), "{key} restored with a claim");
                }
                _ => {}
            }
        }
        let world = world_of(&store);
        for id in held.keys() {
            prop_assert!(issue_of(&world, id).is_some(), "{} is claimed in the log but gone", id.key());
        }
        for now in &world.issues {
            let shown = now
                .claim
                .as_ref()
                .map(|c| (c.member.clone(), c.session.clone(), c.expires_at, c.url.clone()));
            prop_assert_eq!(shown.as_ref(), held.get(&now.id()), "{}", now.key);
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
                let id = event.issue.as_ref().unwrap();
                let Some(before) = issue_of(o.world_before, id) else { continue };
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

    /// Law 18. Agent access: a project is open to every agent or to the agents
    /// it lists, as the log says so. To any other agent nothing of the project
    /// reaches it: not in the stream, the feed or the snapshot, what it read
    /// before included, except that it was taken out. No active agent the
    /// project is closed to is assigned, asked or holds a claim in it. The
    /// humans of the workspace see every shared project, whatever its agents.
    #[test]
    fn law_18_agent_access(steps in steps()) {
        agent_access_kept(&steps)?;
    }
}

/// How one step broke law 41, if it did.
fn views_broken(o: &Outcome, after: &Snapshot) -> Option<String> {
    let before = o.world_before;
    let about_views = matches!(
        o.command,
        Command::CreateView { .. }
            | Command::UpdateView { .. }
            | Command::DeleteView { .. }
            | Command::RestoreView { .. }
    );
    let broken = if about_views {
        let others = o.events().iter().any(|e| !e.kind.starts_with("view."));
        others || after.issues != before.issues || after.epics != before.epics
    } else {
        let there = |world: &Snapshot, id: &str| world.projects.iter().any(|p| p.id == id);
        let kept = before
            .views
            .iter()
            .all(|v| !there(after, &v.project_id) || after.views.iter().any(|other| other == v));
        let came = (after.views.iter())
            .filter(|v| !before.views.contains(v))
            .all(|v| !there(before, &v.project_id));
        !(kept && came)
    };
    broken.then(|| format!("after {:?}: {:?}", o.command, o.events()))
}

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
fn removals(events: &[Event]) -> BTreeMap<IssueId, Option<i64>> {
    let mut state: BTreeMap<IssueId, Option<i64>> = BTreeMap::new();
    for e in events {
        match e.kind.as_str() {
            events::ISSUE_CREATED => {
                state.insert(e.issue.clone().unwrap(), None);
            }
            events::ISSUE_DELETED => {
                state.insert(e.issue.clone().unwrap(), Some(e.seq));
            }
            events::ISSUE_RESTORED => {
                state.insert(e.issue.clone().unwrap(), None);
            }
            events::PROJECT_DELETED => {
                let id = e.payload["id"].as_str();
                for (issue, removed) in state.iter_mut() {
                    if removed.is_none() && Some(issue.project()) == id {
                        *removed = Some(e.seq);
                    }
                }
            }
            events::PROJECT_RESTORED => {
                for slice in e.payload["issues"].as_array().into_iter().flatten() {
                    let issue = &slice["issue"];
                    let id = IssueId::new(
                        issue["project_id"].as_str().unwrap(),
                        issue["key"].as_str().unwrap(),
                    );
                    state.insert(id, None);
                }
            }
            _ => {}
        }
    }
    state
}

/// The issues the log leaves deleted, one by one or with their project.
fn deleted_issues(events: &[Event]) -> BTreeSet<IssueId> {
    removals(events)
        .into_iter()
        .filter_map(|(issue, removed)| removed.map(|_| issue))
        .collect()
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
                // A view says who made it.
                if e.kind == events::VIEW_CREATED {
                    if let Some(fields) = payload.as_object_mut() {
                        fields.remove("maker_id");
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

/// Law 22 lets whoever just took an issue out of Waiting put it back without a
/// note, so the same note-less move is not the same for a human and an agent.
#[test]
fn law_7_parity_leaves_out_the_undo_out_of_waiting() {
    let update = |status, note: Option<&str>| CommandSpec::UpdateIssue {
        issue: 0,
        title: None,
        description: None,
        status: Some(status),
        assignee: None,
        epic: None,
        due_date: None,
        due_time: None,
        due_tz: None,
        complexity: None,
        labels: None,
        add_labels: vec![],
        remove_labels: vec![],
        pr_add: vec![],
        pr_remove: vec![],
        add_link: None,
        remove_link: None,
        close_sub_issues: false,
        note: note.map(str::to_string),
    };
    let moved = |status| CommandSpec::MoveIssue {
        issue: 0,
        status: Some(status),
        before: None,
        after: None,
        note: None,
    };
    // Ada, then the agent: each takes it out and can put it back.
    for mover in [0, 1] {
        for back in [update(Status::Waiting, None), moved(Status::Waiting)] {
            let mut steps = setup()[..3].to_vec();
            steps.push(Step {
                actor: ActorSpec::Member(0),
                command: CommandSpec::CreateIssue {
                    project: 1,
                    title: "A".into(),
                    description: None,
                    status: Some(Status::Waiting),
                    note: Some("the deploy, from ops".into()),
                    assignee: None,
                    epic: None,
                    due_date: None,
                    due_time: None,
                    due_tz: None,
                    complexity: None,
                    labels: vec![],
                },
            });
            steps.push(Step {
                actor: ActorSpec::Member(mover),
                command: update(Status::Todo, None),
            });
            steps.push(Step {
                actor: ActorSpec::Member(mover),
                command: back,
            });
            let store = SqliteStore::open_in_memory_copy().unwrap();
            let mut trail = Trail::default();
            let last = steps.len() - 1;
            for index in 0..last {
                execute(&store, &steps, index, Reads::Commands, &mut trail);
            }
            assert_eq!(parity_difference(&store, &steps, last, &mut trail), None);
        }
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
        || (world.views.iter())
            .any(|v| in_one(&v.project_id) && named.contains(&format!("\"{}\"", v.id)))
        || world.requests.iter().any(|r| {
            named.contains(&format!("\"{}\"", r.id))
                && issue_of(world, &r.issue_id).is_some_and(|i| in_one(&i.project_id))
        })
        || world.files.iter().any(|a| {
            named.contains(&format!("\"{}\"", a.id))
                && issue_of(world, &a.issue_id).is_some_and(|i| in_one(&i.project_id))
        })
        // A deleted view is not in the snapshot any more: its project is in the log.
        || past.iter().any(|e| {
            e.kind == events::VIEW_DELETED
                && e.payload["id"].as_str().is_some_and(|id| named.contains(&format!("\"{id}\"")))
                && e.payload["project_id"].as_str().is_some_and(in_one)
        })
        // Nor is a removed file: its issue is in the log.
        || past.iter().any(|e| {
            e.kind == events::FILE_ADDED
                && e.payload["id"].as_str().is_some_and(|id| named.contains(&format!("\"{id}\"")))
                && e.issue
                    .as_ref()
                    .and_then(|id| issue_of(world, id))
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
    // Whoever last took an issue out of Waiting can put it back without a note
    // for ten minutes (law 22). When that is one of the two, the same note-less
    // move goes for them and not for the other.
    let undoes_leaving_waiting = |command: &Command| {
        let (key, status, note) = match command {
            Command::MoveIssue {
                key, status, note, ..
            } => (key, *status, note),
            Command::UpdateIssue { key, patch } => (key, patch.status, &patch.note),
            _ => return false,
        };
        let without_note = note.as_deref().is_none_or(|note| note.trim().is_empty());
        if status != Some(Status::Waiting) || !without_note {
            return false;
        }
        let Some(issue) = issue(world, key).filter(|i| i.status != Status::Waiting) else {
            return false;
        };
        (past.iter().rev())
            .filter(|e| e.kind == events::ISSUE_UPDATED && e.issue == Some(issue.id()))
            .find(|e| !e.payload["status"].is_null())
            .is_some_and(|e| {
                e.payload["status"]["from"] == json!(Status::Waiting)
                    && now - e.at <= RESTORE_WINDOW_MS
                    && (e.actor == human.id || e.actor == agent.id)
            })
    };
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
            || undoes_leaving_waiting(&command)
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

const MINUTE: i64 = 60_000;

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
    /// A view of a project, named by its id.
    View {
        project: usize,
    },
    /// A new name for a view.
    Rename {
        view: usize,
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
        /// Sets, removes or leaves the picture along with the rename.
        picture: Option<String>,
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
        2 => (0..12usize).prop_map(|project| Work::View { project }),
        2 => (0..6usize).prop_map(|view| Work::Rename { view }),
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
        1 => (who(), at(), slug(), picture()).prop_map(|(by, at, slug, picture)| {
            TownOp::Rename { by, at, slug, picture }
        }),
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
    /// Every view made, and its project.
    views: Vec<(String, usize)>,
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
            views: vec![],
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

    /// Laws 11 and 34: whether a project gives up its key to one that comes to
    /// `home`: a personal one there that never had an issue.
    fn gives_way(&self, project: usize, home: usize) -> bool {
        let it = &self.projects[project];
        let had_issue = self.issues.iter().any(|(_, p)| *p == project);
        it.owner.is_some() && it.home == home && !had_issue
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
            !others.any(|p| {
                let other = &self.projects[p];
                other.key == it.key && other.keeps_key_in(*h) && !self.gives_way(p, *h)
            })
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
                Work::Issue { project, .. }
                | Work::Open { project, .. }
                | Work::View { project } => Some(self.projects[self.project_at(*project)].home),
                Work::Rename { view } => self
                    .view(*view)
                    .map(|(_, project)| self.projects[*project].home),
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
            let key = made.payload["key"].as_str().unwrap();
            // Law 11: one that is free, and that no shared project that an
            // owner there could bring has.
            assert!(!self.key_used(home, key), "{key} is used there");
            let could_come = |p: &TownProject| {
                let owners = self.owners(p.home);
                p.owner.is_none() && self.owners(home).iter().any(|o| owners.contains(o))
            };
            let wanted = |p: &TownProject| p.key == key && could_come(p);
            assert!(!self.projects.iter().any(wanted), "{key} could come");
            self.projects.push(TownProject {
                id: made.payload["id"].as_str().unwrap().to_string(),
                key: key.to_string(),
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
            TownOp::Rename {
                by,
                at,
                slug,
                picture,
            } => {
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
                    avatar_image: picture,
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
                    self.made_way(project, to, events);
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

    /// Laws 11 and 34: before `project` comes to `to`, whoever holds its key
    /// there and gives way takes one the workspace has not used.
    fn made_way(&mut self, project: usize, to: usize, events: &[Event]) {
        let key = self.projects[project].key.clone();
        let holders: Vec<usize> = (0..self.projects.len())
            .filter(|p| self.projects[*p].key == key && self.gives_way(*p, to))
            .collect();
        let updated: Vec<&Event> = (events.iter())
            .filter(|e| e.kind == events::PROJECT_UPDATED)
            .collect();
        assert_eq!(updated.len(), holders.len(), "{key}: {events:?}");
        for (holder, event) in holders.into_iter().zip(updated) {
            assert_eq!(event.payload["id"], self.projects[holder].id.as_str());
            let new = event.payload["key"]["to"].as_str().unwrap();
            assert!(!self.key_used(to, new), "{new} is used there");
            self.projects[holder].key = new.to_string();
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
            None if e.kind.starts_with("view.") => self.project_of(e) == Some(project),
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
                    note: None,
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
            // What a view takes is other laws'; here, only who reads of it.
            Work::View { project } => {
                let project = self.project_at(project);
                let command = Command::CreateView {
                    project_id: self.projects[project].id.clone(),
                    name: word.into(),
                    filters: vec![],
                    display: DisplayPatch::default(),
                };
                (None, command)
            }
            Work::Rename { view } => {
                let command = Command::UpdateView {
                    id: self.view(view).map_or(NOBODY.into(), |(id, _)| id.clone()),
                    name: Some(word.into()),
                    filters: None,
                    display: None,
                    before: None,
                    after: None,
                };
                (None, command)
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
                    idempotency_key: None,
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

    /// The n-th view made, wrapping around.
    fn view(&self, n: usize) -> Option<&(String, usize)> {
        self.views.get(n % self.views.len().max(1))
    }

    /// Notes a word only this project holds, and says where it is.
    fn marked(&mut self, project: usize, word: &str) -> Option<usize> {
        self.projects[project].marks.push(word.into());
        Some(self.projects[project].home)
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
            Work::View { project } => {
                let project = self.project_at(project);
                let id = events[0].payload["id"].as_str().unwrap();
                self.views.push((id.to_string(), project));
                return self.marked(project, word);
            }
            Work::Rename { view } => {
                let project = self.view(view).unwrap().1;
                return self.marked(project, word);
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
        if event.kind.starts_with("view.") {
            let view = (self.views.iter()).find(|(id, _)| event.payload["id"] == id.as_str());
            return view.map(|(_, project)| *project);
        }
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
            "views",
            seen.views.iter().map(|v| v.id.clone()).collect(),
            (self.views.iter())
                .filter(|(_, p)| self.sees(account, *p, only))
                .map(|(id, _)| id.clone())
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
    #![proptest_config(config())]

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

    /// Law 15. Whoever is or was a human in a workspace has exactly one
    /// personal project there, and none is ever made for an agent.
    #[test]
    fn law_15_personal_projects(ops in town_ops()) {
        let town = town(&ops, |_, _| Ok(()));
        let mut made: BTreeMap<(String, String), usize> = BTreeMap::new();
        let mut gone = vec![];
        for event in log(&town.store) {
            match (event.kind.as_str(), event.payload["owner_id"].as_str()) {
                (events::PROJECT_CREATED, Some(owner)) => {
                    let there = event.workspace_id.clone().unwrap();
                    *made.entry((there, owner.to_string())).or_default() += 1;
                }
                (events::PROJECT_DELETED, _) => gone.push(event.payload["id"].clone()),
                _ => {}
            }
        }
        let mut due = BTreeMap::new();
        for home in &town.homes {
            let humans = home.roles.keys().map(|account| &town.accounts[*account]);
            for human in humans.filter(|a| a.kind == Kind::Human) {
                due.insert((home.id.clone(), human.id.clone()), 1);
            }
        }
        prop_assert_eq!(made, due);
        for project in &town.projects {
            let personal = project.owner.is_some();
            prop_assert!(!personal || !gone.contains(&serde_json::json!(project.id)));
        }
    }

    /// Law 30. A member reads exactly what the workspaces they are in now hold,
    /// all of them or the one they name; what they read before leaving is gone
    /// but for the event that took them out, and so is, for everyone, the
    /// personal project of who left. No push shows them an issue of
    /// another one, and nothing in a workspace stays in the name of who left.
    #[test]
    fn law_30_workspaces(ops in town_ops()) {
        let town = town(&ops, |town, _| {
            for push in notify::step(&town.store, town.now, 0).unwrap() {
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
}

// The town below: what starts it is five accounts in `zirkular`, the three
// humans with a personal project each. Ada then makes `club`, where Eve comes,
// and `attic`.

/// Eve's personal project in `club`, which took the key EVE.
const EVES: usize = 4;
/// The shared project with that key, made in `attic` after Eve was in `club`.
const WANTED: usize = 6;
/// A step names the shared projects first, so these are what it calls them.
const AIM_WANTED: usize = 0;
const AIM_EVES: usize = EVES + 1;
const CLUB: usize = 1;
const ATTIC_HOME: usize = 2;

fn in_the_way() -> Vec<TownOp> {
    vec![
        TownOp::Create { by: 0, slug: 2 },
        TownOp::MakeCode {
            by: 0,
            at: At::Home(CLUB),
            kind: CodeKind::Invite,
        },
        TownOp::Redeem { by: 3, code: 0 },
        TownOp::Create { by: 0, slug: 4 },
        TownOp::Work {
            by: 0,
            at: At::Home(ATTIC_HOME),
            what: Work::Project { key: 5 },
        },
    ]
}

/// Ada takes the shared project to a workspace.
fn bring(to: usize) -> TownOp {
    TownOp::Transfer {
        by: 0,
        can: false,
        at: At::Right,
        project: AIM_WANTED,
        to,
    }
}

/// The keys the store has are the ones the laws say.
fn keys_hold(town: &Town) {
    let stored = town.store.snapshot().unwrap().projects;
    for project in &town.projects {
        let found = stored.iter().find(|p| p.id == project.id).unwrap();
        assert_eq!(found.key, project.key);
    }
}

fn replays(town: &Town) {
    let live = state(&town.store);
    town.store.rebuild_projections().unwrap();
    assert_eq!(state(&town.store), live);
    keys_hold(town);
}

/// Law 11: an empty personal project gives its key to one transferred in, a
/// new one leaves it alone, and no human reads of the hidden one.
#[test]
fn law_11_only_an_empty_personal_project_changes_its_key() {
    let mut ops = in_the_way();
    ops.push(bring(CLUB));
    // Kit, an agent, comes to `club` too.
    ops.push(TownOp::MakeCode {
        by: 0,
        at: At::Home(CLUB),
        kind: CodeKind::Connect,
    });
    ops.push(TownOp::Redeem { by: 4, code: 0 });
    let town = town(&ops, |_, _| Ok(()));

    assert_eq!(town.projects[EVES].key, "EVE2");
    assert_eq!(town.projects[WANTED].key, "EVE");
    assert_eq!(town.projects[WANTED].home, CLUB);
    keys_hold(&town);
    for account in 0..town.accounts.len() {
        town.leak(account, None).unwrap();
    }
    replays(&town);
}

/// Law 34: the project goes there, back, and there again, each time with its
/// key; the one that gave way keeps the new one.
#[test]
fn law_34_a_transfer_past_an_empty_personal_project_goes_both_ways() {
    let mut ops = in_the_way();
    ops.extend([bring(CLUB), bring(ATTIC_HOME), bring(CLUB)]);
    let town = town(&ops, |_, told| match &told.result {
        Err(refused) => Err(format!("refused: {refused}")),
        Ok(_) => Ok(()),
    });

    assert_eq!(town.projects[EVES].key, "EVE2");
    assert_eq!(town.projects[WANTED].home, CLUB);
    replays(&town);
}

/// Law 34: one that had an issue keeps its key, and the transfer writes
/// nothing (the town checks that of every refusal).
#[test]
fn law_34_a_transfer_past_a_personal_project_with_an_issue_is_refused() {
    let mut ops = in_the_way();
    ops.push(TownOp::Work {
        by: 3,
        at: At::Right,
        what: Work::Issue {
            project: AIM_EVES,
            labelled: false,
        },
    });
    ops.push(bring(CLUB));
    let mut last = None;
    let town = town(&ops, |_, told| {
        last = Some(told.result.as_ref().map(|_| ()).map_err(Error::code));
        Ok(())
    });

    assert_eq!(last, Some(Err("conflict")));
    assert_eq!(town.projects[EVES].key, "EVE");
    assert_eq!(town.projects[WANTED].home, ATTIC_HOME);
    replays(&town);
}

// ---- Law 40: a send with a key writes once ----

#[derive(Debug, Clone, Copy)]
struct Send {
    writer: usize,
    issue: usize,
    /// `None` and the blank one are a send without a key.
    key: Option<&'static str>,
    text: &'static str,
    /// Whether it answers the first comment of its issue.
    reply: bool,
}

#[derive(Debug, Clone)]
enum SendOp {
    Send(Send),
    Replay,
}

fn send_op() -> impl Strategy<Value = SendOp> {
    let send = (
        0..3usize,
        0..2usize,
        prop::sample::select(vec![None, Some(" "), Some("k-1"), Some("k-2")]),
        prop::sample::select(vec!["Acme", "Acme ", "Acme two"]),
        any::<bool>(),
    )
        .prop_map(|(writer, issue, key, text, reply)| {
            SendOp::Send(Send {
                writer,
                issue,
                key,
                text,
                reply,
            })
        });
    prop_oneof![8 => send, 1 => Just(SendOp::Replay)]
}

proptest! {
    #![proptest_config(config())]

    /// Law 40. A writer's send with a key they used on that issue writes
    /// nothing: the same content gets the first comment's event again, other
    /// content is refused.
    #[test]
    fn law_40_a_comment_sent_with_a_key_is_posted_once(
        ops in prop::collection::vec(send_op(), 1..30),
    ) {
        let store = SqliteStore::open_in_memory().unwrap();
        let apply = |actor: &Actor, command: Command| {
            store.transact(&mut |tx| apply_to_in(tx, actor, None, &command, CLOCK_START))
        };
        for (name, kind) in [("Ada", Kind::Human), ("Bea", Kind::Human), ("Bot", Kind::Agent)] {
            apply(&Actor::System, join(name, kind)).unwrap();
        }
        apply(&Actor::System, Command::CreateProject {
            key: "ZIR".into(),
            name: "Zirkular".into(),
        }).unwrap();
        let world = store.snapshot().unwrap();
        let writers: Vec<Actor> =
            world.members.iter().map(|m| Actor::Member(m.id.clone())).collect();
        let project = &world.projects.iter().find(|p| p.key == "ZIR").unwrap().id;
        let comment = |issue: &str, key: Option<&str>, body: &str, reply_to: Option<String>| {
            Command::CreateComment {
                issue_key: issue.into(),
                body: body.into(),
                attachments: vec![],
                reply_to,
                idempotency_key: key.map(String::from),
            }
        };
        let issues: Vec<(String, String)> = ["One", "Two"]
            .into_iter()
            .map(|title| {
                let draft = IssueDraft { project_id: project.clone(), title: title.into(), ..IssueDraft::default() };
                let made = apply(&writers[0], Command::CreateIssue(draft)).unwrap();
                let key = made[0].issue_key.clone().unwrap();
                let first = apply(&writers[0], comment(&key, None, "first", None)).unwrap();
                (key, first[0].payload["id"].as_str().unwrap().to_string())
            })
            .collect();

        // What each writer's key on an issue stands for.
        let mut taken: BTreeMap<(usize, usize, &str), (String, bool, Event)> = BTreeMap::new();
        for op in ops {
            let SendOp::Send(send) = op else {
                let live = state(&store);
                store.rebuild_projections().unwrap();
                prop_assert_eq!(state(&store), live);
                continue;
            };
            let (issue, first) = &issues[send.issue];
            let reply_to = send.reply.then(|| first.clone());
            let key = send.key.filter(|k| !k.trim().is_empty());
            let before = state(&store);
            let result = apply(&writers[send.writer], comment(issue, send.key, send.text, reply_to));
            let used = key.and_then(|k| taken.get(&(send.writer, send.issue, k)));
            match used {
                Some((text, reply, event)) if (text.as_str(), *reply) == (send.text.trim(), send.reply) => {
                    let again = result.unwrap();
                    prop_assert_eq!((again.len(), again[0].seq, &again[0].payload), (1, event.seq, &event.payload));
                    prop_assert_eq!(state(&store), before);
                }
                Some((_, _, event)) => {
                    let refused = result.unwrap_err();
                    prop_assert_eq!(refused.status(), 422);
                    prop_assert!(refused.message().contains(event.payload["id"].as_str().unwrap()));
                    prop_assert_eq!(state(&store), before);
                }
                None => {
                    let written = result.unwrap();
                    prop_assert_eq!(written.len(), 1);
                    prop_assert_eq!(log(&store).len(), before.0.len() + 1);
                    if let Some(k) = key {
                        let content = (send.text.trim().to_string(), send.reply, written[0].clone());
                        taken.insert((send.writer, send.issue, k), content);
                    }
                }
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Thing {
    Issue,
    Recurrence,
    Epic,
    View,
    Request,
    File,
}

#[derive(Debug, Clone, Copy)]
struct Make {
    thing: Thing,
    writer: usize,
    /// One of two projects, or the issue each has for requests and files.
    place: usize,
    /// `None` and the blank one are a send without a key.
    key: Option<&'static str>,
    name: &'static str,
}

#[derive(Debug, Clone)]
enum MakeOp {
    Make(Make),
    /// Delete the n-th thing made, wrapping around. A request stays.
    Delete(usize),
    Replay,
}

fn make_op() -> impl Strategy<Value = MakeOp> {
    use Thing::*;
    let make = (
        prop::sample::select(vec![Issue, Recurrence, Epic, View, Request, File]),
        0..3usize,
        0..2usize,
        prop::sample::select(vec![None, Some(" "), Some("k-1"), Some("k-2")]),
        prop::sample::select(vec!["Acme", "Acme two"]),
    )
        .prop_map(|(thing, writer, place, key, name)| {
            MakeOp::Make(Make {
                thing,
                writer,
                place,
                key,
                name,
            })
        });
    prop_oneof![8 => make, 2 => (0..6usize).prop_map(MakeOp::Delete), 1 => Just(MakeOp::Replay)]
}

/// What a first send left behind.
struct Made {
    name: &'static str,
    event: Event,
    /// What deletes it, when something can.
    delete: Option<Command>,
    gone: bool,
}

proptest! {
    #![proptest_config(config())]

    /// Law 40. A writer's send with a key they used in that place writes
    /// nothing: the same content gets the first event again, other content is
    /// refused, and so is a repeat of what has been deleted.
    #[test]
    fn law_40_a_thing_sent_with_a_key_is_made_once(
        ops in prop::collection::vec(make_op(), 1..30),
    ) {
        let store = SqliteStore::open_in_memory().unwrap();
        let apply = |actor: &Actor, command: Command| {
            store.transact(&mut |tx| apply_to_in(tx, actor, None, &command, CLOCK_START))
        };
        for (name, kind) in [("Ada", Kind::Human), ("Bot", Kind::Agent), ("Bix", Kind::Agent)] {
            apply(&Actor::System, join(name, kind)).unwrap();
        }
        for key in ["ZIR", "OTH"] {
            apply(&Actor::System, Command::CreateProject {
                key: key.into(),
                name: key.into(),
            }).unwrap();
        }
        let world = store.snapshot().unwrap();
        let ids: Vec<String> = ["Ada", "Bot", "Bix"]
            .into_iter()
            .map(|name| world.members.iter().find(|m| m.name == name).unwrap().id.clone())
            .collect();
        let writers: Vec<Actor> = ids.iter().cloned().map(Actor::Member).collect();
        let places: Vec<(String, String)> = ["ZIR", "OTH"]
            .into_iter()
            .map(|key| {
                let project = world.projects.iter().find(|p| p.key == key).unwrap().id.clone();
                let draft = IssueDraft { project_id: project.clone(), title: "Host".into(), ..IssueDraft::default() };
                let made = apply(&writers[0], Command::CreateIssue(draft)).unwrap();
                (project, made[0].issue_key.clone().unwrap())
            })
            .collect();
        let command = |thing: Thing, place: usize, name: &str| {
            let (project, host) = places[place].clone();
            match thing {
                Thing::Issue => Command::CreateIssue(IssueDraft {
                    project_id: project,
                    title: name.into(),
                    ..IssueDraft::default()
                }),
                Thing::Recurrence => Command::CreateRecurrence(RecurrenceDraft {
                    project_id: project,
                    text: "every monday".into(),
                    title: Some(name.into()),
                    ..RecurrenceDraft::default()
                }),
                Thing::Epic => Command::CreateEpic { project_id: project, name: name.into(), description: None },
                Thing::View => Command::CreateView {
                    project_id: project,
                    name: name.into(),
                    filters: vec![],
                    display: DisplayPatch::default(),
                },
                Thing::Request => Command::CreateRequest {
                    issue_key: host,
                    to: ids[0].clone(),
                    title: name.into(),
                    app: None,
                    blocks: serde_json::from_value(json!([{
                        "type": "choice",
                        "id": "ok",
                        "label": "Ship Acme?",
                        "options": [{"id": "yes", "label": "Yes"}, {"id": "no", "label": "No"}],
                    }])).unwrap(),
                },
                Thing::File => Command::AddAttachment {
                    issue_key: host,
                    comment_id: None,
                    name: name.into(),
                    size: 1,
                    content_type: "text/plain".into(),
                    sha256: "0".repeat(64),
                },
            }
        };

        // What each writer's key stands for, per kind of thing and place.
        let mut taken: BTreeMap<(Thing, usize, usize, &str), usize> = BTreeMap::new();
        let mut made: Vec<Made> = vec![];
        for op in ops {
            match op {
                MakeOp::Replay => {
                    let live = state(&store);
                    store.rebuild_projections().unwrap();
                    prop_assert_eq!(state(&store), live);
                }
                MakeOp::Delete(n) => {
                    if made.is_empty() {
                        continue;
                    }
                    let n = n % made.len();
                    let thing = &mut made[n];
                    if let (false, Some(delete)) = (thing.gone, thing.delete.clone()) {
                        apply(&writers[0], delete).unwrap();
                        thing.gone = true;
                    }
                }
                MakeOp::Make(mut send) => {
                    // Only agents ask.
                    if send.thing == Thing::Request {
                        send.writer = send.writer.max(1);
                    }
                    let inner = command(send.thing, send.place, send.name);
                    let command = match send.key {
                        Some(key) => Command::Keyed { key: key.into(), command: Box::new(inner) },
                        None => inner,
                    };
                    let key = send.key.filter(|k| !k.trim().is_empty());
                    let before = state(&store);
                    let result = apply(&writers[send.writer], command);
                    let place = (send.thing, send.writer, send.place);
                    let used = key.and_then(|k| taken.get(&(place.0, place.1, place.2, k)));
                    match used.map(|n| &made[*n]) {
                        Some(first) if first.name == send.name && !first.gone => {
                            let again = result.unwrap();
                            prop_assert_eq!(
                                (again.len(), again[0].seq, &again[0].payload),
                                (1, first.event.seq, &first.event.payload)
                            );
                            prop_assert_eq!(state(&store), before);
                        }
                        Some(first) => {
                            let refused = result.unwrap_err();
                            prop_assert_eq!(refused.status(), 422);
                            prop_assert!(refused.message().contains("new key"), "{}", refused.message());
                            prop_assert_eq!(refused.message().contains("deleted"), first.name == send.name);
                            prop_assert_eq!(state(&store), before);
                        }
                        None => {
                            let written = result.unwrap();
                            let event = written[0].clone();
                            let id = event.payload["id"].as_str().unwrap_or_default().to_string();
                            let delete = match send.thing {
                                Thing::Issue => event.issue_key.clone().map(|key| Command::DeleteIssue { key }),
                                Thing::Recurrence => Some(Command::DeleteRecurrence { id }),
                                Thing::Epic => Some(Command::DeleteEpic { id }),
                                Thing::View => Some(Command::DeleteView { id }),
                                Thing::Request => None,
                                Thing::File => Some(Command::RemoveAttachment { id }),
                            };
                            if let Some(k) = key {
                                taken.insert((place.0, place.1, place.2, k), made.len());
                            }
                            made.push(Made { name: send.name, event, delete, gone: false });
                        }
                    }
                }
            }
        }
    }
}
