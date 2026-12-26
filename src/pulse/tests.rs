//! The rules of Pulse on an invented board: two humans, two agents, two
//! projects.

use serde_json::{json, Value};

use super::text::{DAY, HOUR, MINUTE};
use super::*;
use crate::events;
use crate::model::{
    AgentAccess, Event, Issue, IssueId, IssueLink, Kind, LinkKind, Member, Project, Request,
    RequestState, Status,
};

// Tuesday 2026-12-22 12:00 in Madrid.
const NOW: i64 = 1_797_937_200_000;
const MADRID: &str = "Europe/Madrid";

/// The members, by name. Their ids are their names in lower case.
const ROBIN: &str = "robin";
const LARK: &str = "lark";
const WREN: &str = "wren";
const ANA: &str = "ana";

struct World {
    board: Board,
    seq: i64,
}

impl World {
    fn new() -> World {
        let member = |id: &str, name: &str, kind: Kind| Member {
            id: id.to_string(),
            kind,
            name: name.to_string(),
            short: name[..1].to_string(),
            avatar: String::new(),
            avatar_image: None,
            email: None,
            role: None,
            created_at: 0,
            revoked_at: None,
            connected_by: None,
        };
        let project = |id: &str, key: &str, name: &str| Project {
            id: id.to_string(),
            key: key.to_string(),
            name: name.to_string(),
            next_number: 1,
            created_at: 0,
            owner_id: None,
            agent_access: AgentAccess::All,
            agents: Vec::new(),
            icon: None,
            workspace_id: "w".to_string(),
        };
        let board = Board {
            members: vec![
                member(ROBIN, "Robin", Kind::Human),
                member(LARK, "Lark", Kind::Agent),
                member(WREN, "Wren", Kind::Agent),
                member(ANA, "Ana", Kind::Human),
            ],
            projects: vec![
                project("p_web", "WEB", "Website"),
                project("p_app", "APP", "Mobile"),
            ],
            ..Board::default()
        };
        World { board, seq: 0 }
    }

    /// An issue made long ago.
    fn issue(&mut self, key: &str, title: &str, status: Status, assignee: Option<&str>) {
        let project = self
            .board
            .projects
            .iter()
            .find(|p| key.starts_with(&format!("{}-", p.key)))
            .unwrap()
            .id
            .clone();
        self.board.issues.push(Issue {
            key: key.to_string(),
            number: key.rsplit_once('-').unwrap().1.parse().unwrap(),
            project_id: project,
            epic_id: None,
            title: title.to_string(),
            description: String::new(),
            status,
            assignee_id: assignee.map(str::to_string),
            due_date: None,
            due_time: None,
            due_tz: None,
            due_at: None,
            complexity: None,
            labels: Vec::new(),
            pull_requests: Vec::new(),
            rank: "a".to_string(),
            creator_id: ROBIN.to_string(),
            created_at: NOW - 60 * DAY,
            updated_at: NOW - 60 * DAY,
            paused_by: None,
            paused_at: None,
            claim: None,
            recurrence_id: None,
            occurrence_at: None,
        });
    }

    fn id_of(&self, key: &str) -> IssueId {
        self.board
            .issues
            .iter()
            .find(|i| i.key == key)
            .unwrap()
            .id()
    }

    fn event(&mut self, at: i64, actor: &str, kind: &str, key: &str, payload: Value) {
        self.seq += 1;
        let event = Event {
            seq: self.seq,
            at,
            actor: actor.to_string(),
            kind: kind.to_string(),
            issue_key: Some(key.to_string()),
            issue: Some(self.id_of(key)),
            payload,
            workspace_id: None,
        };
        self.board.events.push(event);
    }

    /// `actor` creates the issue.
    fn made(&mut self, at: i64, actor: &str, key: &str) {
        let issue = self.board.issues.iter_mut().find(|i| i.key == key).unwrap();
        issue.creator_id = actor.to_string();
        issue.created_at = at;
        self.event(at, actor, events::ISSUE_CREATED, key, json!({}));
    }

    fn comment(&mut self, at: i64, actor: &str, key: &str) {
        self.event(at, actor, events::COMMENT_CREATED, key, json!({}));
    }

    /// A status change, in the window and in the history.
    fn moved(&mut self, at: i64, actor: &str, key: &str, from: Status, to: Status) {
        let payload = json!({"status": {"from": from, "to": to}});
        self.event(at, actor, events::ISSUE_UPDATED, key, payload);
        let moved = self.board.events.last().unwrap().clone();
        self.board.moves.push(moved);
    }

    /// An issue that is done: started and finished at those times.
    fn done(&mut self, key: &str, title: &str, who: &str, started: i64, finished: i64) {
        self.issue(key, title, Status::Done, Some(who));
        self.moved(started, who, key, Status::Todo, Status::InProgress);
        self.moved(finished, who, key, Status::InProgress, Status::Done);
    }

    fn link(&mut self, kind: LinkKind, from: &str, to: &str) {
        let project_id = self.id_of(from).project().to_string();
        self.board.links.push(IssueLink {
            kind,
            from: from.to_string(),
            to: to.to_string(),
            project_id,
        });
    }

    fn decision(&mut self, id: &str, key: &str, from: &str, to: &str, title: &str) {
        self.board.requests.push(Request {
            id: id.to_string(),
            issue_key: key.to_string(),
            issue_id: self.id_of(key),
            from: from.to_string(),
            to: to.to_string(),
            title: title.to_string(),
            app: None,
            blocks: Vec::new(),
            state: RequestState::Pending,
            answer: None,
            withdrawal: None,
            created_at: NOW - HOUR,
        });
    }

    fn ask(&self) -> Question<'_> {
        Question {
            world: self,
            ask: Ask {
                workspace: "acme".to_string(),
                reader: ROBIN.to_string(),
                now: NOW,
                tz: MADRID.to_string(),
                since: Since::Span(DAY),
                projects: Vec::new(),
                members: Vec::new(),
            },
        }
    }
}

struct Question<'a> {
    world: &'a World,
    ask: Ask,
}

impl Question<'_> {
    fn by(mut self, reader: &str) -> Self {
        self.ask.reader = reader.to_string();
        self
    }

    fn since(mut self, since: Since) -> Self {
        self.ask.since = since;
        self
    }

    fn projects(mut self, projects: &[&str]) -> Self {
        self.ask.projects = projects.iter().map(|p| p.to_string()).collect();
        self
    }

    fn members(mut self, members: &[&str]) -> Self {
        self.ask.members = members.iter().map(|m| m.to_string()).collect();
        self
    }

    fn zone(mut self, tz: &str) -> Self {
        self.ask.tz = tz.to_string();
        self
    }

    fn at(mut self, now: i64) -> Self {
        self.ask.now = now;
        self
    }

    fn get(&self) -> Pulse {
        let mut board = self.world.board.clone();
        board.events.sort_by_key(|e| e.at);
        compose(&board, &self.ask).unwrap()
    }

    fn headline(&self) -> String {
        self.get().headline.text
    }

    fn refusal(&self) -> String {
        compose(&self.world.board, &self.ask)
            .unwrap_err()
            .to_string()
    }
}

fn section<'a>(pulse: &'a Pulse, id: &str) -> &'a Section {
    pulse
        .members
        .iter()
        .find(|m| m.id == id)
        .unwrap_or_else(|| panic!("no section for {id}: {:?}", ids(pulse)))
}

fn ids(pulse: &Pulse) -> Vec<&str> {
    pulse.members.iter().map(|m| m.id.as_str()).collect()
}

fn facts(section: &Section) -> Vec<(FactKind, &str)> {
    section
        .facts
        .iter()
        .map(|f| (f.kind, f.line.text.as_str()))
        .collect()
}

/// Lark finished two issues of Website, Wren one of Mobile, today.
fn a_day() -> World {
    let mut w = World::new();
    w.done(
        "WEB-1",
        "Ship the login page",
        LARK,
        NOW - 5 * HOUR,
        NOW - 4 * HOUR,
    );
    w.done(
        "WEB-2",
        "Fix the footer",
        LARK,
        NOW - 3 * HOUR,
        NOW - 2 * HOUR,
    );
    w.done("APP-1", "Dark mode", WREN, NOW - 2 * HOUR, NOW - HOUR);
    w
}

#[test]
fn the_headline_counts_what_was_finished_and_what_is_waiting_and_blocked() {
    let mut w = a_day();
    w.issue("WEB-3", "Choose a font", Status::Todo, None);
    w.issue("WEB-4", "Restyle", Status::Todo, Some(LARK));
    w.link(LinkKind::Blocks, "WEB-3", "WEB-4");
    w.decision("r1", "WEB-3", LARK, ROBIN, "Which font?");

    let pulse = w.ask().get();
    assert_eq!(
        pulse.headline.text,
        "In the last 24 hours, Lark and Wren finished 3 issues across all projects. \
         1 decision is waiting for you and 1 issue is blocked."
    );
    let finished = &pulse.headline.pieces[5];
    assert_eq!(finished.text, "3 issues");
    assert_eq!(
        finished.issues.as_deref().unwrap(),
        ["APP-1", "WEB-1", "WEB-2"]
    );
    let slots: Vec<Slot> = pulse
        .headline
        .pieces
        .iter()
        .filter_map(|p| p.slot)
        .collect();
    assert_eq!(slots, [Slot::Period, Slot::Members, Slot::Projects]);
    assert_eq!(pulse.needs_you.len(), 1);
    assert_eq!(pulse.needs_you[0].title, "Which font?");
    assert_eq!(pulse.needs_you[0].from, LARK);
    assert_eq!(pulse.blocked[0].issue, "WEB-4");
    assert_eq!(pulse.blocked[0].by, ["WEB-3"]);
    assert_eq!(pulse.period.id, "24h");
    assert_eq!((pulse.since, pulse.until), (NOW - DAY, NOW));
}

#[test]
fn an_empty_workspace_is_a_normal_answer() {
    let pulse = World::new().ask().get();
    assert_eq!(
        pulse.headline.text,
        "In the last 24 hours, humans and agents finished no issues across all projects."
    );
    assert!(pulse.members.is_empty());
    assert!(pulse.needs_you.is_empty());
    assert!(pulse.blocked.is_empty());
    // Nobody did anything, and anyone can be picked.
    let nothing = |finished: &[usize]| finished.iter().all(|n| *n == 0);
    let projects: Vec<usize> = pulse.choices.projects.iter().map(|p| p.finished).collect();
    let members: Vec<usize> = pulse.choices.members.iter().map(|m| m.finished).collect();
    assert_eq!((projects.len(), members.len()), (2, 4));
    assert!(nothing(&projects) && nothing(&members));
}

#[test]
fn one_of_a_thing_is_said_in_the_singular() {
    let mut w = World::new();
    w.done("WEB-1", "Ship it", LARK, NOW - 5 * HOUR, NOW - 4 * HOUR);
    w.issue("WEB-2", "Font", Status::Todo, None);
    w.issue("WEB-3", "Style", Status::Todo, None);
    w.issue("WEB-4", "More", Status::Todo, None);
    w.link(LinkKind::Blocks, "WEB-2", "WEB-3");
    w.link(LinkKind::Blocks, "WEB-2", "WEB-4");
    w.decision("r1", "WEB-2", LARK, ROBIN, "Which?");
    w.decision("r2", "WEB-3", LARK, ROBIN, "And?");
    assert_eq!(
        w.ask().headline(),
        "In the last 24 hours, Lark finished 1 issue in Website. \
         2 decisions are waiting for you and 2 issues are blocked."
    );
}

#[test]
fn finished_means_done_now_and_not_done_when_the_period_started() {
    let mut w = World::new();
    let before = NOW - 30 * HOUR;
    // Reopened: done during the period, not done now.
    w.issue("WEB-1", "Reopened", Status::InProgress, Some(LARK));
    w.moved(
        NOW - 3 * HOUR,
        LARK,
        "WEB-1",
        Status::InProgress,
        Status::Done,
    );
    w.moved(
        NOW - 2 * HOUR,
        LARK,
        "WEB-1",
        Status::Done,
        Status::InProgress,
    );
    // Done before the period, reopened and done again: it was done at `since`.
    w.issue("WEB-2", "Done already", Status::Done, Some(LARK));
    w.moved(
        NOW - 3 * HOUR,
        LARK,
        "WEB-2",
        Status::Done,
        Status::InReview,
    );
    w.moved(
        NOW - 2 * HOUR,
        LARK,
        "WEB-2",
        Status::InReview,
        Status::Done,
    );
    // Canceled is not finished.
    w.issue("WEB-3", "Dropped", Status::Canceled, Some(LARK));
    w.moved(NOW - HOUR, LARK, "WEB-3", Status::Todo, Status::Canceled);
    // Done long ago, only commented on now.
    w.issue("WEB-4", "Old", Status::Done, Some(LARK));
    w.moved(before, LARK, "WEB-4", Status::InProgress, Status::Done);
    w.comment(NOW - HOUR, LARK, "WEB-4");
    let pulse = w.ask().get();
    assert!(section(&pulse, LARK).finished.is_empty());
    assert!(pulse.headline.text.contains("finished no issues"));
}

#[test]
fn an_issue_made_done_in_the_period_was_not_done_when_it_started() {
    let mut w = World::new();
    w.issue("WEB-1", "Filed as done", Status::Done, Some(LARK));
    w.board.issues[0].created_at = NOW - 3 * HOUR;
    w.moved(
        NOW - 2 * HOUR,
        LARK,
        "WEB-1",
        Status::Done,
        Status::InReview,
    );
    w.moved(NOW - HOUR, LARK, "WEB-1", Status::InReview, Status::Done);
    assert_eq!(section(&w.ask().get(), LARK).finished, ["WEB-1"]);
}

#[test]
fn the_credit_goes_to_the_assignee_and_else_to_who_moved_it() {
    let mut w = World::new();
    // Ana closed Wren's issue, and one nobody had.
    w.issue("WEB-1", "Wren's", Status::Done, Some(WREN));
    w.moved(NOW - HOUR, ANA, "WEB-1", Status::InReview, Status::Done);
    w.issue("WEB-2", "Nobody's", Status::Done, None);
    w.moved(NOW - HOUR, ANA, "WEB-2", Status::Todo, Status::Done);

    let pulse = w.ask().get();
    // Wren did nothing and still has a section, so the counts add up.
    let wren = section(&pulse, WREN);
    assert_eq!(wren.finished, ["WEB-1"]);
    assert_eq!(wren.last_at, None);
    assert_eq!(wren.result.text, "finished WEB-1 \"Wren's\"");
    assert_eq!(section(&pulse, ANA).finished, ["WEB-2"]);
    assert!(pulse.headline.text.contains("finished 2 issues"));
}

#[test]
fn the_reader_comes_first_then_agents_then_other_humans() {
    let mut w = a_day();
    w.comment(NOW - HOUR, ANA, "WEB-1");
    w.comment(NOW - HOUR, ROBIN, "WEB-1");
    assert_eq!(ids(&w.ask().get()), [ROBIN, LARK, WREN, ANA]);
    assert_eq!(ids(&w.ask().by(ANA).get()), [ANA, LARK, WREN, ROBIN]);
    let pulse = w.ask().get();
    assert!(section(&pulse, ROBIN).you);
    assert!(!section(&pulse, ANA).you);
}

#[test]
fn what_does_not_prove_work_is_not_activity() {
    let mut w = World::new();
    w.issue("WEB-1", "Held", Status::Todo, None);
    for kind in [
        events::ISSUE_RANKED,
        events::ISSUE_CLAIMED,
        events::ISSUE_RELEASED,
        events::ISSUE_TEXT_SETTLED,
    ] {
        w.event(NOW - HOUR, LARK, kind, "WEB-1", json!({}));
    }
    assert!(w.ask().get().members.is_empty());
}

/// A member of a workspace made for one case: the id and the kind.
type Who = (&'static str, Kind);

#[test]
fn with_no_member_picked_the_words_say_who_there_is() {
    const BEA: (&str, Kind) = ("bea", Kind::Human);
    const TERN: (&str, Kind) = ("tern", Kind::Agent);
    const R: (&str, Kind) = (ROBIN, Kind::Human);
    const A: (&str, Kind) = (ANA, Kind::Human);
    const L: (&str, Kind) = (LARK, Kind::Agent);
    const W: (&str, Kind) = (WREN, Kind::Agent);
    let cases: &[(&str, &[Who], &str)] = &[
        (ROBIN, &[R], "you"),
        (ROBIN, &[R, A], "you and Ana"),
        (ROBIN, &[R, L], "you and Lark"),
        (ROBIN, &[R, L, W], "you and your agents"),
        (ROBIN, &[R, A, L], "humans and agents"),
        (ROBIN, &[R, A, L, W], "humans and agents"),
        (ROBIN, &[R, A, BEA], "everyone"),
        (LARK, &[L], "you"),
        (LARK, &[R, L], "you and Robin"),
        (LARK, &[R, L, W], "Robin and the agents"),
        (LARK, &[R, A, L], "humans and agents"),
        (LARK, &[L, W, TERN], "everyone"),
    ];
    for (reader, there, words) in cases {
        let mut w = World::new();
        let like = w.board.members[0].clone();
        w.board.members = there
            .iter()
            .map(|(id, kind)| Member {
                id: id.to_string(),
                name: capital(id),
                kind: *kind,
                ..like.clone()
            })
            .collect();
        let pulse = w.ask().by(reader).get();
        let case = format!("{reader} of {there:?}");
        assert_eq!(
            pulse.headline.text,
            format!("In the last 24 hours, {words} finished no issues across all projects."),
            "{case}"
        );
        assert_eq!(pulse.choices.everyone_label, capital(words), "{case}");
    }
}

/// A world of the members `there`, with a comment in Website by each of `active`.
fn members_world(there: &[Who], active: &[&str]) -> World {
    let mut w = World::new();
    let like = w.board.members[0].clone();
    w.board.members = there
        .iter()
        .map(|(id, kind)| Member {
            id: id.to_string(),
            name: capital(id),
            kind: *kind,
            ..like.clone()
        })
        .collect();
    w.issue("WEB-1", "Plan", Status::Todo, None);
    for id in active {
        w.comment(NOW - HOUR, id, "WEB-1");
    }
    w
}

/// The words of a filter's selector in the headline, and the ids they stand for.
fn slot_of(pulse: &Pulse, slot: Slot) -> (&str, Vec<&str>) {
    let piece = pulse
        .headline
        .pieces
        .iter()
        .find(|p| p.slot == Some(slot))
        .unwrap();
    (&piece.text, piece.ids.iter().map(String::as_str).collect())
}

#[test]
fn with_no_member_picked_the_headline_names_only_who_did_something() {
    const R: Who = (ROBIN, Kind::Human);
    const A: Who = (ANA, Kind::Human);
    const BEA: Who = ("bea", Kind::Human);
    const CID: Who = ("cid", Kind::Human);
    const L: Who = (LARK, Kind::Agent);
    const W: Who = (WREN, Kind::Agent);
    const TERN: Who = ("tern", Kind::Agent);
    type Case = (
        &'static str,
        &'static [Who],
        &'static [&'static str],
        &'static str,
        &'static [&'static str],
    );
    let cases: &[Case] = &[
        // Nobody: the words for everyone there is, and nobody to picture.
        (ROBIN, &[R, A, L], &[], "humans and agents", &[]),
        (ROBIN, &[R, A, L], &[ROBIN], "you", &[ROBIN]),
        (ROBIN, &[R, A, L], &[LARK], "Lark", &[LARK]),
        (
            ROBIN,
            &[R, A, L],
            &[ROBIN, ANA],
            "you and Ana",
            &[ROBIN, ANA],
        ),
        (
            ROBIN,
            &[R, A, L],
            &[ROBIN, LARK],
            "you and Lark",
            &[ROBIN, LARK],
        ),
        (
            ROBIN,
            &[R, A, L, W],
            &[LARK, WREN],
            "Lark and Wren",
            &[LARK, WREN],
        ),
        (
            ROBIN,
            &[R, A, L, W],
            &[ANA, LARK],
            "Lark and Ana",
            &[LARK, ANA],
        ),
        (
            ROBIN,
            &[R, A, L, W],
            &[ROBIN, LARK, WREN],
            "you and your agents",
            &[ROBIN, LARK, WREN],
        ),
        (
            ROBIN,
            &[R, A, L, W, TERN],
            &[LARK, WREN, "tern"],
            "your agents",
            &[LARK, "tern", WREN],
        ),
        (
            ROBIN,
            &[R, A, L, W],
            &[ROBIN, ANA, LARK],
            "humans and agents",
            &[ROBIN, LARK, ANA],
        ),
        (
            ROBIN,
            &[R, A, BEA, L],
            &[ANA, "bea", LARK],
            "humans and agents",
            &[LARK, ANA, "bea"],
        ),
        (
            ROBIN,
            &[R, A, L, W, TERN],
            &[ANA, LARK, WREN],
            "Ana and the agents",
            &[ANA, LARK, WREN],
        ),
        (
            ROBIN,
            &[R, A, BEA, CID, L],
            &[ROBIN, ANA, "bea"],
            "3 members",
            &[ROBIN, ANA, "bea"],
        ),
        (
            ROBIN,
            &[R, A, BEA],
            &[ROBIN, ANA, "bea"],
            "everyone",
            &[ROBIN, ANA, "bea"],
        ),
        (LARK, &[R, L, W], &[LARK], "you", &[LARK]),
        (
            LARK,
            &[R, L, W],
            &[ROBIN, LARK, WREN],
            "Robin and the agents",
            &[ROBIN, LARK, WREN],
        ),
        (
            LARK,
            &[R, L, W, TERN],
            &[LARK, WREN, "tern"],
            "3 members",
            &[LARK, "tern", WREN],
        ),
        (
            LARK,
            &[R, L, W, TERN],
            &[ROBIN, LARK, WREN],
            "Robin and the agents",
            &[ROBIN, LARK, WREN],
        ),
    ];
    for (reader, there, active, words, ids) in cases {
        let w = members_world(there, active);
        let pulse = w.ask().by(reader).get();
        assert_eq!(
            slot_of(&pulse, Slot::Members),
            (*words, ids.to_vec()),
            "{reader} of {there:?}, active {active:?}"
        );
        // What the filter offers does not change.
        assert_eq!(pulse.choices.members.len(), there.len());
    }

    let mut w = members_world(&[R, A, L, W], &[ANA, LARK]);
    w.board.members[1].name = "Ana of the very long name".to_string();
    assert_eq!(
        slot_of(&w.ask().get(), Slot::Members),
        ("2 members", vec![LARK, ANA])
    );
}

#[test]
fn with_no_project_picked_the_headline_names_only_where_something_happened() {
    let mut w = World::new();
    for (id, key, name) in [("p_ops", "OPS", "Operations"), ("p_old", "OLD", "Archive")] {
        w.board.projects.push(Project {
            id: id.to_string(),
            key: key.to_string(),
            name: name.to_string(),
            ..w.board.projects[0].clone()
        });
    }
    for key in ["WEB-1", "APP-1", "OPS-1", "OLD-1"] {
        w.issue(key, "Plan", Status::Todo, None);
    }
    let said = |w: &World| {
        let pulse = w.ask().get();
        assert_eq!(pulse.choices.projects.len(), 4);
        let (words, ids) = slot_of(&pulse, Slot::Projects);
        let across = format!(" across {words}.");
        let before = if pulse.headline.text.ends_with(&across) {
            "across"
        } else {
            "in"
        };
        assert!(pulse
            .headline
            .text
            .ends_with(&format!(" {before} {words}.")));
        (
            format!("{before} {words}"),
            ids.into_iter().map(str::to_string).collect::<Vec<_>>(),
        )
    };
    let expect = |words: &str, ids: &[&str]| {
        let ids: Vec<String> = ids.iter().map(|id| id.to_string()).collect();
        (words.to_string(), ids)
    };
    assert_eq!(said(&w), expect("across all projects", &[]));
    w.comment(NOW - HOUR, LARK, "WEB-1");
    assert_eq!(said(&w), expect("in Website", &["p_web"]));
    w.comment(NOW - HOUR, LARK, "APP-1");
    assert_eq!(
        said(&w),
        expect("in Mobile and Website", &["p_app", "p_web"])
    );
    w.comment(NOW - HOUR, LARK, "OPS-1");
    assert_eq!(
        said(&w),
        expect("in 3 projects", &["p_app", "p_ops", "p_web"])
    );
    w.comment(NOW - HOUR, LARK, "OLD-1");
    assert_eq!(
        said(&w),
        expect("across all projects", &["p_old", "p_app", "p_ops", "p_web"])
    );
}

#[test]
fn picked_members_and_projects_are_named_when_they_did_something() {
    let mut w = a_day();
    let said = |w: &World, members: &[&str], projects: &[&str]| {
        let pulse = w.ask().members(members).projects(projects).get();
        let (who, member_ids) = slot_of(&pulse, Slot::Members);
        let (which, project_ids) = slot_of(&pulse, Slot::Projects);
        format!("{who} {member_ids:?} / {which} {project_ids:?}")
    };
    assert_eq!(
        said(&w, &[LARK, ANA], &[]),
        r#"Lark ["lark"] / Website ["p_web"]"#
    );
    // None of the picked did anything: all of them are named, none pictured.
    assert_eq!(said(&w, &[ANA], &[]), r#"Ana [] / all projects []"#);
    // Whose projects are active is a matter of the members picked.
    assert_eq!(
        said(&w, &[WREN], &["WEB", "APP"]),
        r#"Wren ["wren"] / Mobile ["p_app"]"#
    );
    assert_eq!(
        said(&w, &[ANA], &["WEB", "APP"]),
        r#"Ana [] / Mobile and Website []"#
    );
    // A finished issue credited to them counts, without an event of their own.
    w.issue("APP-2", "Wren's", Status::Done, Some(ANA));
    w.moved(NOW - HOUR, ROBIN, "APP-2", Status::InReview, Status::Done);
    assert_eq!(said(&w, &[ANA], &[]), r#"Ana ["ana"] / Mobile ["p_app"]"#);
}

#[test]
fn two_names_are_said_whole_when_they_are_all_there_is() {
    let mut w = World::new();
    w.board.members.truncate(2);
    w.board.members[1].name = "Lark the longest name there is".to_string();
    assert_eq!(
        w.ask().get().choices.everyone_label,
        "You and Lark the longest name there is"
    );
}

#[test]
fn whoever_left_counts_in_the_words_only_with_something_in_the_period() {
    let mut w = World::new();
    w.board.members[3].revoked_at = Some(NOW - HOUR);
    let label = |w: &World| w.ask().members(&[ANA]).get().choices.everyone_label;
    // Picked in the filter and no more: the words do not depend on the picks.
    assert_eq!(label(&w), "You and your agents");

    w.done("APP-1", "Icons", ANA, NOW - 3 * HOUR, NOW - 2 * HOUR);
    assert_eq!(label(&w), "Humans and agents");
    // Nothing of theirs under the projects filter.
    let elsewhere = w.ask().projects(&["WEB"]).get();
    assert_eq!(elsewhere.choices.everyone_label, "You and your agents");
}

#[test]
fn a_member_filter_reads_as_one_name_two_names_or_a_count() {
    let mut w = a_day();
    // Everyone did something.
    for id in [ROBIN, ANA] {
        w.comment(NOW - HOUR, id, "WEB-1");
    }
    let said = |w: &World, members: &[&str]| {
        let text = w.ask().members(members).headline();
        let who = text.split(", ").nth(1).unwrap();
        who.split(" finished").next().unwrap().to_string()
    };
    assert_eq!(said(&w, &[]), "humans and agents");
    assert_eq!(said(&w, &[LARK]), "Lark");
    assert_eq!(said(&w, &["me"]), "you");
    assert_eq!(said(&w, &[ROBIN]), "you");
    assert_eq!(said(&w, &[LARK, WREN]), "Lark and Wren");
    assert_eq!(said(&w, &["me", LARK]), "you and Lark");
    assert_eq!(said(&w, &[LARK, WREN, ANA]), "3 members");
    // Two names are said while they fit in 24 characters.
    w.board.members[1].name = "Lark the longest".to_string();
    assert_eq!(said(&w, &[LARK, ANA]), "Lark the longest and Ana");
    assert_eq!(said(&w, &[LARK, WREN]), "2 members");
}

#[test]
fn a_project_filter_reads_as_one_name_two_names_or_a_count() {
    let mut w = a_day();
    w.board.projects.push(Project {
        id: "p_ops".to_string(),
        key: "OPS".to_string(),
        name: "Operations".to_string(),
        ..w.board.projects[0].clone()
    });
    // Something happened in all of them.
    w.issue("OPS-1", "Renew", Status::Todo, None);
    w.comment(NOW - HOUR, LARK, "OPS-1");
    let said = |w: &World, projects: &[&str]| {
        let text = w.ask().projects(projects).headline();
        let across = text.split(" across ").nth(1);
        let which = across.unwrap_or_else(|| text.split(" in ").last().unwrap());
        which.trim_end_matches('.').to_string()
    };
    assert_eq!(said(&w, &[]), "all projects");
    assert_eq!(said(&w, &["WEB"]), "Website");
    assert_eq!(said(&w, &["p_app"]), "Mobile");
    assert_eq!(said(&w, &["web", "APP"]), "Mobile and Website");
    assert_eq!(said(&w, &["WEB", "APP", "OPS"]), "3 projects");
    w.board.projects[0].name = "Website and storefront".to_string();
    assert_eq!(said(&w, &["WEB", "APP"]), "2 projects");
}

#[test]
fn the_two_filters_cut_together_and_each_choice_counts_under_the_other() {
    let mut w = a_day();
    w.done("APP-2", "Icons", LARK, NOW - 2 * HOUR, NOW - HOUR);
    w.issue("APP-3", "Blocker", Status::Todo, None);
    w.issue("APP-4", "Stuck", Status::Todo, Some(LARK));
    w.issue("WEB-9", "Stuck too", Status::Todo, Some(WREN));
    w.issue("WEB-8", "Blocker too", Status::Todo, None);
    w.link(LinkKind::Blocks, "APP-3", "APP-4");
    w.link(LinkKind::Blocks, "WEB-8", "WEB-9");
    w.decision("r1", "APP-3", LARK, ROBIN, "One?");
    w.decision("r2", "WEB-8", WREN, ROBIN, "Two?");

    let pulse = w.ask().projects(&["APP"]).members(&[LARK]).get();
    assert_eq!(ids(&pulse), [LARK]);
    assert_eq!(section(&pulse, LARK).finished, ["APP-2"]);
    assert_eq!(pulse.blocked.len(), 1);
    assert_eq!(pulse.blocked[0].issue, "APP-4");
    assert_eq!(pulse.needs_you.len(), 1);
    assert_eq!(pulse.needs_you[0].request, "r1");
    assert_eq!(pulse.selected.projects, ["p_app"]);
    assert_eq!(pulse.selected.members, [LARK]);

    // Projects count under the members filter, members under the projects one.
    let projects: Vec<(&str, usize)> = (pulse.choices.projects.iter())
        .map(|p| (p.key.as_str(), p.finished))
        .collect();
    assert_eq!(projects, [("APP", 1), ("WEB", 2)]);
    let members: Vec<(&str, usize)> = (pulse.choices.members.iter())
        .map(|m| (m.id.as_str(), m.finished))
        .collect();
    assert_eq!(members, [(ROBIN, 0), (LARK, 1), (WREN, 1), (ANA, 0)]);
    assert_eq!(pulse.choices.all_projects, 3);
    assert_eq!(pulse.choices.everyone, 2);

    // What is selected does not move a row.
    let order = |p: &Pulse| {
        let projects: Vec<String> = p.choices.projects.iter().map(|c| c.id.clone()).collect();
        let members: Vec<String> = p.choices.members.iter().map(|c| c.id.clone()).collect();
        (projects, members)
    };
    let other = w.ask().projects(&["APP"]).members(&[WREN]).get();
    assert_eq!(order(&other).1, order(&pulse).1);
}

#[test]
fn a_project_where_nothing_happened_is_a_choice_after_the_others() {
    let mut w = a_day();
    w.board.projects.push(Project {
        id: "p_old".to_string(),
        key: "OLD".to_string(),
        name: "Archive".to_string(),
        ..w.board.projects[0].clone()
    });
    let pulse = w.ask().get();
    let last = pulse.choices.projects.last().unwrap();
    assert_eq!((last.key.as_str(), last.finished), ("OLD", 0));
    let pulse = w.ask().projects(&["OLD"]).get();
    assert!(pulse
        .headline
        .text
        .ends_with("finished no issues in Archive."));
}

#[test]
fn whoever_left_is_a_choice_only_when_they_did_something_or_are_selected() {
    let mut w = a_day();
    for id in [LARK, ANA] {
        let gone = w.board.members.iter_mut().find(|m| m.id == id).unwrap();
        gone.revoked_at = Some(NOW - HOUR);
    }
    let offered = |p: &Pulse, id: &str| p.choices.members.iter().any(|m| m.id == id);
    let pulse = w.ask().get();
    assert!(offered(&pulse, LARK) && !offered(&pulse, ANA));
    assert!(offered(&w.ask().members(&[ANA]).get(), ANA));
}

#[test]
fn a_selected_member_with_nothing_to_say_is_still_a_choice() {
    let w = a_day();
    let pulse = w.ask().members(&[ANA]).get();
    assert!(pulse.members.is_empty());
    assert!(pulse.headline.text.contains("Ana finished no issues"));
    assert!(pulse.choices.members.iter().any(|m| m.id == ANA));
}

#[test]
fn an_unknown_project_or_member_is_not_found() {
    let w = a_day();
    assert_eq!(
        w.ask().projects(&["NOPE"]).refusal(),
        "not_found: project NOPE not found"
    );
    assert_eq!(
        w.ask().members(&["m_gone"]).refusal(),
        format!("not_found: {}", crate::refusal::no_member("m_gone"))
    );
}

#[test]
fn an_unknown_zone_is_refused() {
    let w = a_day();
    assert!(w.ask().zone("Europe/Nowhere").refusal().contains("IANA"));
}

#[test]
fn since_you_left_starts_at_that_time_and_is_offered_only_then() {
    let mut w = a_day();
    let pulse = w.ask().since(Since::Left).get();
    assert_eq!(pulse.period.id, "24h");
    let offered: Vec<&str> = pulse.periods.iter().map(|p| p.id.as_str()).collect();
    assert_eq!(offered, ["24h", "7d"]);

    // 08:30 in Madrid: WEB-1 was finished before, the others after.
    w.board.left = Some(NOW - 3 * HOUR - 30 * MINUTE);
    let pulse = w.ask().since(Since::Left).get();
    assert_eq!(pulse.period.id, "left");
    assert_eq!(pulse.period.text, "you left at 08:30");
    assert_eq!(
        pulse.headline.text,
        "Since you left at 08:30, Lark and Wren finished 2 issues across all projects."
    );
    assert_eq!(pulse.periods[0].text, "Since you left at 08:30");
    let offered: Vec<&str> = pulse.periods.iter().map(|p| p.id.as_str()).collect();
    assert_eq!(offered, ["left", "24h", "7d"]);
}

#[test]
fn the_periods_are_named_after_how_far_back_they_go() {
    let w = a_day();
    let said = |since: Since| {
        let pulse = w.ask().since(since).get();
        (
            pulse.period.id,
            pulse.headline.text.split(',').next().unwrap().to_string(),
        )
    };
    assert_eq!(
        said(Since::Span(7 * DAY)),
        ("7d".into(), "In the last 7 days".into())
    );
    assert_eq!(
        said(Since::Span(36 * HOUR)),
        ("36h".into(), "In the last 36 hours".into())
    );
    assert_eq!(
        said(Since::Span(HOUR)),
        ("1h".into(), "In the last hour".into())
    );
    assert_eq!(
        said(Since::Span(3 * DAY)),
        ("3d".into(), "In the last 3 days".into())
    );
    assert_eq!(
        said(Since::At(NOW - 2 * HOUR)),
        ("since".into(), "Since 10:00".into())
    );
    assert_eq!(
        said(Since::At(NOW - DAY)),
        ("since".into(), "Since Monday at 12:00".into())
    );
}

#[test]
fn a_result_names_one_issue_and_counts_several() {
    let mut w = World::new();
    w.done("WEB-1", "Login: form", LARK, NOW - 5 * HOUR, NOW - 4 * HOUR);
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(lark.result.text, "finished WEB-1 \"Login: form\"");
    assert_eq!(lark.result.pieces[1].text, "Login: form");

    // Two of the three share a topic: the result says where most of it was.
    w.done(
        "WEB-2",
        "Login: errors",
        LARK,
        NOW - 3 * HOUR,
        NOW - 2 * HOUR,
    );
    w.done("APP-1", "Dark mode", LARK, NOW - 2 * HOUR, NOW - HOUR);
    let pulse = w.ask().get();
    assert_eq!(
        section(&pulse, LARK).result.text,
        "finished 3 issues, mostly on Login"
    );
}

#[test]
fn what_was_created_is_set_apart_from_where_the_work_was() {
    let mut w = World::new();
    let logins = [("WEB-1", "Login: form"), ("WEB-2", "Login: errors")];
    w.done(
        logins[0].0,
        logins[0].1,
        LARK,
        NOW - 5 * HOUR,
        NOW - 4 * HOUR,
    );
    w.done(
        logins[1].0,
        logins[1].1,
        LARK,
        NOW - 3 * HOUR,
        NOW - 2 * HOUR,
    );
    w.issue("APP-1", "Dark mode", Status::Todo, None);
    w.made(NOW - HOUR, LARK, "APP-1");
    // Finished work that ends on its topic.
    assert_eq!(
        section(&w.ask().get(), LARK).result.text,
        "finished 2 issues, all on Login, and created APP-1 \"Dark mode\""
    );

    // So does work that was not finished.
    let mut w = World::new();
    for (key, title) in [
        ("WEB-1", "Login: form"),
        ("WEB-2", "Login: errors"),
        ("WEB-3", "Login: copy"),
    ] {
        w.issue(key, title, Status::InProgress, Some(LARK));
        w.comment(NOW - 2 * HOUR, LARK, key);
    }
    w.issue("APP-1", "Dark mode", Status::Todo, None);
    w.made(NOW - HOUR, LARK, "APP-1");
    assert_eq!(
        section(&w.ask().get(), LARK).result.text,
        "worked on 3 issues, all on Login, and created APP-1 \"Dark mode\""
    );
}

#[test]
fn a_topic_is_the_parent_issue_named_as_its_children_start() {
    let mut w = World::new();
    w.done(
        "WEB-1",
        "Make the test suite faster",
        LARK,
        NOW - 9 * HOUR,
        NOW - 8 * HOUR,
    );
    w.done(
        "WEB-2",
        "Tests: share the server",
        LARK,
        NOW - 7 * HOUR,
        NOW - 6 * HOUR,
    );
    w.done(
        "WEB-3",
        "Tests: drop the sleeps",
        LARK,
        NOW - 5 * HOUR,
        NOW - 4 * HOUR,
    );
    w.link(LinkKind::Parent, "WEB-2", "WEB-1");
    w.link(LinkKind::Parent, "WEB-3", "WEB-1");
    let pulse = w.ask().get();
    assert_eq!(
        section(&pulse, LARK).result.text,
        "finished 3 issues, all on Tests"
    );
}

#[test]
fn who_finished_nothing_says_what_they_touched() {
    let mut w = World::new();
    w.issue(
        "WEB-1",
        "Website: Copy the header",
        Status::InReview,
        Some(LARK),
    );
    w.issue("WEB-2", "Footer", Status::Todo, None);
    w.issue("WEB-3", "Sidebar", Status::Todo, None);
    w.comment(NOW - HOUR, LARK, "WEB-1");
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    // The project's own name in front of a title says nothing: it goes.
    assert_eq!(lark.result.pieces[1].text, "Copy the header");
    assert_eq!(
        lark.result.text,
        "updated WEB-1 \"Website: Copy the header\", now in review"
    );
    // One issue in review, the one touched: the result already said it.
    assert!(lark.facts.is_empty(), "{:?}", lark.facts);

    w.comment(NOW - HOUR, LARK, "WEB-2");
    w.comment(NOW - HOUR, LARK, "WEB-3");
    let pulse = w.ask().get();
    assert_eq!(section(&pulse, LARK).result.text, "worked on 3 issues");
}

#[test]
fn the_reader_and_a_creator_say_what_they_answered_and_created() {
    let mut w = World::new();
    for (i, key) in ["WEB-1", "WEB-2", "WEB-3"].into_iter().enumerate() {
        w.issue(key, key, Status::Todo, None);
        w.made(NOW - HOUR + i as i64 * MINUTE, LARK, key);
    }
    w.event(
        NOW - HOUR,
        ROBIN,
        events::REQUEST_ANSWERED,
        "WEB-1",
        json!({}),
    );
    let pulse = w.ask().get();
    assert_eq!(
        section(&pulse, LARK).result.text,
        "created 3 issues in Website, all in one go at 11:00"
    );
    assert_eq!(section(&pulse, ROBIN).result.text, "answered 1 question");
    // Under one project its name goes without saying.
    let pulse = w.ask().projects(&["WEB"]).get();
    assert_eq!(
        section(&pulse, LARK).result.text,
        "created 3 issues, all in one go at 11:00"
    );
}

#[test]
fn one_or_two_created_issues_are_said_without_tails() {
    let mut w = World::new();
    w.issue("WEB-1", "Login", Status::Todo, None);
    w.made(NOW - HOUR, LARK, "WEB-1");
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(lark.result.text, "created WEB-1 \"Login\"");
    assert_eq!(lark.last_at, Some(NOW - HOUR));

    w.issue("WEB-2", "Search", Status::Todo, None);
    w.made(NOW - HOUR, LARK, "WEB-2");
    let pulse = w.ask().get();
    assert_eq!(section(&pulse, LARK).result.text, "created 2 issues");
}

#[test]
fn what_was_created_is_said_after_the_rest_for_everyone() {
    let mut w = a_day();
    for key in ["WEB-7", "WEB-8", "WEB-9"] {
        w.issue(key, key, Status::Todo, None);
    }
    w.made(NOW - 6 * HOUR, LARK, "WEB-7");
    w.made(NOW - 4 * HOUR, LARK, "WEB-8");
    w.made(NOW - 2 * HOUR, LARK, "WEB-9");
    w.made(NOW - 2 * HOUR, WREN, "WEB-7");
    // Ana only worked and created; the reader answered, finished and created.
    w.comment(NOW - HOUR, ANA, "WEB-1");
    for key in ["APP-7", "APP-8"] {
        w.issue(key, key, Status::Todo, None);
        w.made(NOW - 2 * HOUR, ANA, key);
    }
    w.event(
        NOW - HOUR,
        ROBIN,
        events::REQUEST_ANSWERED,
        "WEB-1",
        json!({}),
    );
    w.done("APP-2", "Icons", ROBIN, NOW - 3 * HOUR, NOW - HOUR);
    w.done("APP-3", "Splash", ROBIN, NOW - 3 * HOUR, NOW - HOUR);
    w.issue("APP-4", "Dark mode", Status::Todo, None);
    w.made(NOW - HOUR, ROBIN, "APP-4");

    let pulse = w.ask().get();
    let said = |id: &str| section(&pulse, id).result.text.clone();
    assert_eq!(
        said(LARK),
        "finished 2 issues and created 3 issues in Website"
    );
    assert_eq!(
        said(WREN),
        "finished APP-1 \"Dark mode\" and created WEB-7 \"WEB-7\""
    );
    assert_eq!(
        said(ANA),
        "updated WEB-1 \"Ship the login page\" and created 2 issues"
    );
    assert_eq!(
        said(ROBIN),
        "answered 1 question, finished 2 issues and created APP-4 \"Dark mode\""
    );
}

#[test]
fn setting_up_a_new_issue_is_part_of_creating_it() {
    let mut w = World::new();
    w.issue("WEB-1", "Login", Status::Todo, None);
    w.issue("WEB-2", "Older", Status::Todo, None);
    let made = NOW - HOUR;
    w.made(made, LARK, "WEB-1");
    let at = made + 10 * MINUTE;
    let edit = json!({"assignee": {"from": null, "to": WREN}});
    w.event(at, LARK, events::ISSUE_UPDATED, "WEB-1", edit);
    w.event(at, LARK, events::FILE_ADDED, "WEB-1", json!({}));
    // A link is on its `from` end: here the older issue.
    let link = json!({"kind": "blocks", "from": "WEB-2", "to": "WEB-1"});
    w.event(at, LARK, events::ISSUE_LINKED, "WEB-2", link.clone());
    w.event(at, LARK, events::ISSUE_UNLINKED, "WEB-2", link);
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(lark.result.text, "created WEB-1 \"Login\"");
    assert_eq!(lark.last_at, Some(made));
}

#[test]
fn what_comes_later_or_from_someone_else_or_moves_it_is_work() {
    let made = NOW - HOUR;
    let soon = made + MINUTE;
    let edit = || json!({"title": {"from": "a", "to": "b"}});
    let said = |actor: &str, at: i64, kind: &str, payload: Value| {
        let mut w = World::new();
        w.issue("WEB-1", "Login", Status::Todo, None);
        w.made(made, LARK, "WEB-1");
        w.event(at, actor, kind, "WEB-1", payload);
        section(&w.ask().get(), actor).result.text.clone()
    };
    let worked = "updated WEB-1 \"Login\" and created WEB-1 \"Login\"";
    let later = made + 10 * MINUTE + 1;
    assert_eq!(said(LARK, later, events::ISSUE_UPDATED, edit()), worked);
    assert_eq!(said(LARK, soon, events::COMMENT_CREATED, json!({})), worked);
    let status = json!({"status": {"from": "todo", "to": "in_progress"}});
    assert_eq!(said(LARK, soon, events::ISSUE_UPDATED, status), worked);
    assert_eq!(
        said(WREN, soon, events::ISSUE_UPDATED, edit()),
        "updated WEB-1 \"Login\""
    );
}

#[test]
fn what_is_done_on_a_recurring_copy_is_never_its_setup() {
    let mut w = World::new();
    w.issue("WEB-1", "Water the plants", Status::Todo, None);
    w.board.issues[0].creator_id = LARK.to_string();
    w.board.issues[0].created_at = NOW - HOUR;
    w.board.issues[0].occurrence_at = Some(NOW - HOUR);
    let edit = json!({"labels": {"from": [], "to": ["home"]}});
    w.event(NOW - HOUR, LARK, events::ISSUE_UPDATED, "WEB-1", edit);
    assert_eq!(
        section(&w.ask().get(), LARK).result.text,
        "updated WEB-1 \"Water the plants\""
    );
}

#[test]
fn a_path_cuts_where_the_finished_work_was_but_not_what_was_created() {
    let mut w = World::new();
    w.done("WEB-1", "Login: form", LARK, NOW - 5 * HOUR, NOW - 4 * HOUR);
    w.done(
        "WEB-2",
        "Login: errors",
        LARK,
        NOW - 5 * HOUR,
        NOW - 4 * HOUR,
    );
    w.issue("APP-1", "Dark mode", Status::Todo, None);
    w.made(NOW - 2 * HOUR, LARK, "APP-1");
    for i in 0..6 {
        w.comment(NOW - 5 * HOUR + i * MINUTE, LARK, "WEB-1");
        w.comment(NOW - HOUR + i * MINUTE, LARK, "WEB-2");
        w.comment(NOW - 9 * HOUR + i * MINUTE, LARK, "APP-1");
    }
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(lark.facts[0].kind, FactKind::Activity);
    assert_eq!(
        lark.result.text,
        "finished 2 issues and created APP-1 \"Dark mode\""
    );
}

#[test]
fn a_part_of_the_day_that_comes_twice_says_its_day() {
    let mut w = World::new();
    for (key, title) in [
        ("WEB-1", "Login"),
        ("WEB-2", "Search"),
        ("APP-1", "Dark mode"),
    ] {
        w.issue(key, title, Status::Todo, None);
    }
    // Madrid time, read at 16:00: 17:00 yesterday, 02:00 and 13:00.
    let now = NOW + 4 * HOUR;
    for i in 0..6 {
        w.comment(now - 23 * HOUR + i * MINUTE, LARK, "WEB-1");
        w.comment(now - 14 * HOUR + i * MINUTE, LARK, "APP-1");
        w.comment(now - 3 * HOUR + i * MINUTE, LARK, "WEB-2");
    }
    let pulse = w.ask().at(now).get();
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(
            FactKind::Activity,
            "Mostly WEB-1 \"Login\" yesterday afternoon, APP-1 \"Dark mode\" overnight \
             and WEB-2 \"Search\" this afternoon"
        )]
    );
    // Two nights, read at 23:30.
    let now = NOW + 11 * HOUR + 30 * MINUTE;
    let mut w = World::new();
    w.issue("WEB-1", "Login", Status::Todo, None);
    w.issue("WEB-2", "Search", Status::Todo, None);
    for i in 0..6 {
        w.comment(now - 23 * HOUR + i * MINUTE, LARK, "WEB-1");
        w.comment(now - 20 * MINUTE + i * MINUTE, LARK, "WEB-2");
    }
    assert_eq!(
        facts(section(&w.ask().at(now).get(), LARK)),
        [(
            FactKind::Activity,
            "Mostly WEB-1 \"Login\" last night and WEB-2 \"Search\" tonight"
        )]
    );
}

#[test]
fn the_parts_of_a_day_each_say_their_main_topic() {
    let mut w = World::new();
    w.issue("WEB-1", "Login", Status::Todo, None);
    w.issue("APP-1", "Dark mode", Status::Todo, None);
    // Six updates this morning and six last night at eleven, Madrid time.
    for i in 0..6 {
        w.comment(NOW - 3 * HOUR + i * MINUTE, LARK, "WEB-1");
        w.comment(NOW - 13 * HOUR + i * MINUTE, LARK, "APP-1");
    }
    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(
        facts(lark),
        [(
            FactKind::Activity,
            "Mostly APP-1 \"Dark mode\" overnight and WEB-1 \"Login\" in the morning"
        )]
    );
    // The same events, nine hours further east.
    let pulse = w.ask().zone("Asia/Tokyo").get();
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(
            FactKind::Activity,
            "Mostly APP-1 \"Dark mode\" in the morning and WEB-1 \"Login\" in the afternoon"
        )]
    );
    // Over a week the parts are days.
    let pulse = w.ask().since(Since::Span(7 * DAY)).get();
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(
            FactKind::Activity,
            "Mostly APP-1 \"Dark mode\" on Monday and WEB-1 \"Login\" on Tuesday"
        )]
    );
}

#[test]
fn what_is_open_and_stuck_comes_in_facts() {
    let mut w = World::new();
    w.done("WEB-1", "Ship it", LARK, NOW - 5 * HOUR, NOW - 4 * HOUR);
    w.issue("WEB-2", "Build", Status::InProgress, Some(LARK));
    w.issue("WEB-3", "Review me", Status::InReview, Some(LARK));
    w.issue("WEB-4", "Wait", Status::Waiting, Some(LARK));
    w.issue("WEB-5", "The blocker", Status::Todo, None);
    w.link(LinkKind::Blocks, "WEB-5", "WEB-3");
    for _ in 0..2 {
        w.moved(
            NOW - 3 * HOUR,
            ANA,
            "WEB-2",
            Status::InReview,
            Status::InProgress,
        );
    }
    w.decision("r1", "WEB-4", LARK, ROBIN, "Now?");
    w.decision("r2", "WEB-4", LARK, ANA, "Sure?");

    let pulse = w.ask().get();
    let lark = section(&pulse, LARK);
    assert_eq!(
        facts(lark),
        [
            (
                FactKind::Review,
                "WEB-2 \"Build\" came back from review twice"
            ),
            (FactKind::Now, "1 issue in progress and 1 in review"),
            (
                FactKind::Blocked,
                "1 issue blocked by WEB-5 \"The blocker\""
            ),
            (FactKind::Waiting, "1 issue is waiting for something"),
            (FactKind::Waiting, "1 decision waiting for Ana"),
            (FactKind::NeedsYou, "1 decision waiting for you"),
        ]
    );
    assert_eq!(lark.in_progress, ["WEB-2"]);
    assert_eq!(lark.in_review, ["WEB-3"]);
    assert_eq!(lark.waiting, ["WEB-4"]);
    assert_eq!(pulse.needs_you.len(), 1);
}

#[test]
fn an_agent_is_told_who_a_decision_waits_for_and_never_that_it_needs_them() {
    let mut w = a_day();
    w.decision("r1", "WEB-1", LARK, ROBIN, "Which?");
    let pulse = w.ask().by(WREN).get();
    assert!(pulse.needs_you.is_empty());
    assert!(pulse
        .headline
        .text
        .ends_with("1 decision is waiting for Robin."));
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(FactKind::Waiting, "1 decision waiting for Robin")]
    );
    // Two humans are asked.
    w.decision("r2", "WEB-2", LARK, ANA, "And?");
    let pulse = w.ask().by(WREN).get();
    assert!(pulse
        .headline
        .text
        .ends_with("2 decisions are waiting for a human."));
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(FactKind::Waiting, "2 decisions waiting for a human")]
    );
    // Ana sees hers as hers and Robin's as Robin's.
    let pulse = w.ask().by(ANA).get();
    assert_eq!(pulse.needs_you.len(), 1);
    assert_eq!(pulse.needs_you[0].request, "r2");
    assert!(pulse
        .headline
        .text
        .ends_with("1 decision is waiting for you."));
}

#[test]
fn something_far_slower_than_the_rest_is_said() {
    let mut w = World::new();
    for (i, key) in ["WEB-1", "WEB-2", "WEB-3"].into_iter().enumerate() {
        let started = NOW - (10 + i as i64) * HOUR;
        w.done(key, key, LARK, started, started + 30 * MINUTE);
    }
    w.done("WEB-4", "Slow one", LARK, NOW - 3 * DAY, NOW - HOUR);
    let pulse = w.ask().get();
    assert_eq!(
        facts(section(&pulse, LARK)),
        [(
            FactKind::Slow,
            "WEB-4 \"Slow one\" took 3 days; most took about 30 min"
        )]
    );
}

#[test]
fn the_readers_own_section_says_what_is_still_theirs() {
    let mut w = World::new();
    w.issue("WEB-1", "Plan", Status::InProgress, Some(ROBIN));
    w.issue("WEB-2", "Budget", Status::InProgress, Some(ROBIN));
    w.issue("WEB-3", "Sign", Status::Waiting, Some(ROBIN));
    w.comment(NOW - HOUR, ROBIN, "WEB-1");
    let pulse = w.ask().get();
    assert_eq!(
        facts(section(&pulse, ROBIN)),
        [
            (
                FactKind::Now,
                "You still have WEB-1 \"Plan\" and WEB-2 \"Budget\" in progress"
            ),
            (
                FactKind::Waiting,
                "1 issue of yours is waiting for something"
            ),
        ]
    );
}

#[test]
fn every_line_is_its_pieces_and_every_headline_has_the_three_slots_once() {
    let mut w = a_day();
    w.issue("WEB-3", "Font", Status::Todo, None);
    w.issue("WEB-4", "Style", Status::InProgress, Some(LARK));
    w.link(LinkKind::Blocks, "WEB-3", "WEB-4");
    w.decision("r1", "WEB-3", LARK, ROBIN, "Which?");
    for since in [Since::Span(DAY), Since::Span(7 * DAY), Since::At(NOW)] {
        let pulse = w.ask().since(since).get();
        let slots: Vec<Slot> = pulse
            .headline
            .pieces
            .iter()
            .filter_map(|p| p.slot)
            .collect();
        assert_eq!(slots, [Slot::Period, Slot::Members, Slot::Projects]);
        let lines = std::iter::once(&pulse.headline).chain(
            (pulse.members.iter())
                .flat_map(|m| std::iter::once(&m.result).chain(m.facts.iter().map(|f| &f.line))),
        );
        for line in lines {
            let shown: String = line.pieces.iter().map(|p| p.text.as_str()).collect();
            let named = line.text.contains('"');
            assert!(named || shown == line.text, "{shown} / {}", line.text);
            assert!(line.pieces.iter().all(|p| !p.text.is_empty()));
        }
    }
}
