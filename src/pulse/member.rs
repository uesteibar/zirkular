//! One member's part of Pulse: what they did in a sentence, then facts.

use std::collections::{HashMap, HashSet};

use serde::Serialize;

use super::text::{capital, capitalized, count, cut, duration, join, Line, Piece, HOUR, MINUTE};
use super::{status_move, unique, Finished, View};
use crate::events;
use crate::model::{Event, Issue, IssueId, Kind, Member, Request, Status};

/// What a fact is about, so a page can pick its picture.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum FactKind {
    /// What the period went on.
    Activity,
    /// Work that came back from review.
    Review,
    /// An issue that took far longer than the rest.
    Slow,
    /// What is in progress and in review.
    Now,
    Blocked,
    /// For something outside, or for a decision of another human.
    Waiting,
    /// Decisions the reader is asked for.
    NeedsYou,
}

#[derive(Debug, Clone, Serialize)]
pub struct Fact {
    pub kind: FactKind,
    #[serde(flatten)]
    pub line: Line,
}

#[derive(Debug, Clone, Serialize)]
pub struct Section {
    pub id: String,
    pub name: String,
    /// The member is the reader.
    pub you: bool,
    /// Their own last doing in the period.
    pub last_at: Option<i64>,
    pub result: Line,
    pub facts: Vec<Fact>,
    pub finished: Vec<String>,
    pub in_progress: Vec<String>,
    pub in_review: Vec<String>,
    pub waiting: Vec<String>,
}

/// A title cut to fit a sentence.
const TITLE: usize = 64;
/// Shorter cuts for a topic named among other words.
const TOPIC: usize = 40;
const ONE_OF_SEVERAL: usize = 32;

/// Events this close together are one sitting of work on a topic.
const SLOT: i64 = 30 * MINUTE;
/// A part of a day, or a day, is told of when it has this many events.
const ENOUGH: usize = 6;
/// Over a period longer than this the path goes day by day.
const DAY_BY_DAY: i64 = 36 * HOUR;
/// How many stops of the path are said.
const STOPS: usize = 5;
/// Nothing under this is slow.
const SLOW: i64 = 3 * HOUR;

/// The member's section. `events` and `finished` are those of the period, under
/// the projects filter.
pub(super) fn section(
    view: &View,
    member: &Member,
    events: &[&Event],
    finished: &[&Finished],
    decisions: &[&Request],
) -> Section {
    let you = member.id == view.reader.id;
    let mine: Vec<&Event> = events
        .iter()
        .copied()
        .filter(|e| e.actor == member.id)
        .collect();
    // Creating an issue is its own thing: it is not work on it.
    let (made, work): (Vec<&Event>, Vec<&Event>) = mine
        .iter()
        .copied()
        .partition(|e| e.kind == events::ISSUE_CREATED);
    let touched = issues_of(view, work.iter().copied());
    let fin: Vec<&Finished> = finished
        .iter()
        .copied()
        .filter(|f| f.by.id == member.id)
        .collect();
    let own = |status: Status| -> Vec<&Issue> {
        view.issues
            .iter()
            .copied()
            .filter(|i| view.in_filter(&i.project_id))
            .filter(|i| i.assignee_id.as_deref() == Some(&member.id) && i.status == status)
            .collect()
    };
    let in_progress = own(Status::InProgress);
    let in_review = own(Status::InReview);
    let waiting = own(Status::Waiting);

    let path = if you { None } else { path(view, &work) };
    // The path says where the time went: the result need not.
    let result = result(view, member, &work, &made, &touched, &fin, path.is_none());

    let mut facts = Vec::new();
    let mut fact = |kind, pieces: Vec<Piece>| {
        facts.push(Fact {
            kind,
            line: Line::of(capitalized(pieces)),
        })
    };
    if let Some(pieces) = path {
        fact(FactKind::Activity, pieces);
    }
    if !you {
        match returns(view, member, events) {
            Some(pieces) => fact(FactKind::Review, pieces),
            None => {
                if let Some(pieces) = slow(view, &fin, finished) {
                    fact(FactKind::Slow, pieces);
                }
            }
        }
    }
    // What the result already said of the one issue they touched.
    let said = made.is_empty()
        && touched.len() == 1
        && in_progress.is_empty()
        && in_review.len() == 1
        && in_review[0].id() == touched[0].id();
    if you {
        if !in_progress.is_empty() {
            let mut pieces = vec![Piece::text("you still have ")];
            pieces.extend(join(
                in_progress
                    .iter()
                    .take(2)
                    .map(|i| vec![title(view, i)])
                    .collect(),
            ));
            pieces.push(Piece::text(" in progress"));
            fact(FactKind::Now, pieces);
        }
    } else if (!in_progress.is_empty() || !in_review.is_empty()) && !said {
        let mut pieces = Vec::new();
        if !in_progress.is_empty() {
            pieces.push(numbered(&in_progress));
            pieces.push(Piece::text(" in progress"));
        }
        if !in_review.is_empty() {
            if pieces.is_empty() {
                pieces.push(numbered(&in_review));
            } else {
                pieces.push(Piece::text(" and "));
                pieces.push(Piece::issues(in_review.len().to_string(), keys(&in_review)));
            }
            pieces.push(Piece::text(" in review"));
        }
        fact(FactKind::Now, pieces);

        let stuck: Vec<&Issue> = in_progress
            .iter()
            .chain(&in_review)
            .copied()
            .filter(|i| view.blockers.contains_key(&i.id()))
            .collect();
        if let Some(first) = stuck.first() {
            let blocker = view.by_id[&view.blockers[&first.id()][0]];
            fact(
                FactKind::Blocked,
                vec![
                    numbered(&stuck),
                    Piece::text(" blocked by "),
                    title(view, blocker),
                ],
            );
        }
    }
    if !waiting.is_empty() {
        let is = if waiting.len() == 1 { "is" } else { "are" };
        let whose = if you { " of yours" } else { "" };
        fact(
            FactKind::Waiting,
            vec![
                numbered(&waiting),
                Piece::text(format!("{whose} {is} waiting for something")),
            ],
        );
    }
    let human = view.reader.kind == Kind::Human;
    let (for_you, for_others): (Vec<&Request>, Vec<&Request>) = decisions
        .iter()
        .copied()
        .filter(|r| r.from == member.id)
        .partition(|r| human && r.to == view.reader.id);
    if !for_others.is_empty() {
        let others: Vec<&&Request> = for_others.iter().collect();
        let whom = super::addressee(view, &others);
        fact(
            FactKind::Waiting,
            vec![
                asked(&for_others),
                Piece::text(format!(" waiting for {whom}")),
            ],
        );
    }
    if !you && !for_you.is_empty() {
        fact(
            FactKind::NeedsYou,
            vec![asked(&for_you), Piece::text(" waiting for you")],
        );
    }

    Section {
        id: member.id.clone(),
        name: member.name.clone(),
        you,
        last_at: mine.last().map(|e| e.at),
        result: Line::of(result),
        facts,
        finished: fin.iter().map(|f| f.issue.key.clone()).collect(),
        in_progress: keys(&in_progress),
        in_review: keys(&in_review),
        waiting: keys(&waiting),
    }
}

fn keys(issues: &[&Issue]) -> Vec<String> {
    issues.iter().map(|i| i.key.clone()).collect()
}

/// `N issues`, opening them.
fn numbered(issues: &[&Issue]) -> Piece {
    Piece::issues(count(issues.len(), "issue"), keys(issues))
}

/// `N decisions`, opening their issues.
fn asked(decisions: &[&Request]) -> Piece {
    let keys = unique(decisions.iter().map(|r| r.issue_key.clone()));
    Piece::issues(count(decisions.len(), "decision"), keys)
}

/// One issue by name.
fn title(view: &View, issue: &Issue) -> Piece {
    named_as(view, issue, TITLE)
}

fn named_as(view: &View, issue: &Issue, max: usize) -> Piece {
    let short = cut(view.topics.title(&issue.id()), max);
    Piece::title(short, &issue.title, &issue.key)
}

/// The issues of some events, once each, in the order they first come.
fn issues_of<'a, 'e>(view: &View<'a>, events: impl Iterator<Item = &'e Event>) -> Vec<&'a Issue> {
    let mut seen = HashSet::new();
    events
        .filter_map(|e| view.issue_of(e))
        .filter(|i| seen.insert(i.id()))
        .collect()
}

/// The sentence: answers and finished work, else what was touched; then what
/// was created. `spread` says where the finished issues were.
fn result(
    view: &View,
    member: &Member,
    work: &[&Event],
    made: &[&Event],
    touched: &[&Issue],
    fin: &[&Finished],
    with_spread: bool,
) -> Vec<Piece> {
    let you = member.id == view.reader.id;
    let mut pieces = Vec::new();
    // Whether the last clause ends on where its work was, after a comma of its own.
    let mut placed = false;

    let answers: Vec<&Event> = work
        .iter()
        .copied()
        .filter(|e| e.kind == events::REQUEST_ANSWERED)
        .collect();
    if you && !answers.is_empty() {
        let on = issues_of(view, answers.iter().copied());
        pieces.push(Piece::text("answered "));
        pieces.push(Piece::issues(count(answers.len(), "question"), keys(&on)));
    }

    if !fin.is_empty() {
        let lead = if pieces.is_empty() {
            "finished "
        } else {
            ", finished "
        };
        pieces.push(Piece::text(lead));
        let done: Vec<&Issue> = fin.iter().map(|f| f.issue).collect();
        if let [one] = done[..] {
            pieces.push(title(view, one));
        } else {
            pieces.push(numbered(&done));
            if !you && with_spread {
                let topics = spread(view, &done);
                placed = !topics.is_empty();
                pieces.extend(topics);
            }
        }
    }

    if pieces.is_empty() && !touched.is_empty() {
        let one = touched.len() == 1;
        pieces.push(Piece::text(if one { "updated " } else { "worked on " }));
        if touched.len() <= 2 {
            pieces.extend(join(touched.iter().map(|i| vec![title(view, i)]).collect()));
        } else {
            pieces.push(numbered(touched));
            let topics = spread(view, touched);
            placed = !topics.is_empty();
            pieces.extend(topics);
        }
        if one
            && made.is_empty()
            && touched[0].assignee_id.as_deref() == Some(&member.id)
            && touched[0].status == Status::InReview
        {
            pieces.push(Piece::text(", now in review"));
        }
    }

    if !made.is_empty() {
        let lead = if pieces.is_empty() {
            "created "
        } else if placed {
            ", and created "
        } else {
            " and created "
        };
        pieces.push(Piece::text(lead));
        pieces.extend(created(view, made));
    }
    pieces
}

/// The issues these events created: one by name, several counted, and more than
/// two with where and when.
fn created(view: &View, made: &[&Event]) -> Vec<Piece> {
    let issues = issues_of(view, made.iter().copied());
    if let [one] = issues[..] {
        return vec![title(view, one)];
    }
    let mut pieces = vec![numbered(&issues)];
    if issues.len() > 2 {
        let project = &issues[0].project_id;
        if issues.iter().all(|i| &i.project_id == project) && view.in_projects.len() != 1 {
            let name = &view.projects[&**project].name;
            pieces.push(Piece::text(format!(" in {name}")));
        }
        let (first, last) = (made[0].at, made[made.len() - 1].at);
        if last - first < SLOT {
            let when = view.clock.when(first);
            pieces.push(Piece::text(format!(", all in one go {when}")));
        }
    }
    pieces
}

/// The issues grouped by topic, the biggest group first.
fn by_topic<'a>(view: &View, issues: &[&'a Issue]) -> Vec<(String, Vec<&'a Issue>)> {
    let mut groups: Vec<(&str, String, Vec<&Issue>)> = Vec::new();
    for issue in issues {
        let topic = view.topics.of(&issue.id());
        match groups.iter_mut().find(|g| g.0 == topic.id) {
            Some(group) => group.2.push(issue),
            None => groups.push((&topic.id, topic.name.clone(), vec![issue])),
        }
    }
    groups.sort_by_key(|g| std::cmp::Reverse(g.2.len()));
    groups.into_iter().map(|g| (g.1, g.2)).collect()
}

/// Where most of these issues are: `all on X`, `mostly on X`, or the topics
/// with two or more of them.
fn spread(view: &View, issues: &[&Issue]) -> Vec<Piece> {
    let groups = by_topic(view, issues);
    let Some((name, first)) = groups.first() else {
        return Vec::new();
    };
    let topic = || Piece::issues(cut(name, TOPIC), keys(first));
    if groups.len() == 1 {
        return match first.len() {
            0 | 1 => Vec::new(),
            _ => vec![Piece::text(", all on "), topic()],
        };
    }
    if first.len() * 2 > issues.len() {
        return vec![Piece::text(", mostly on "), topic()];
    }
    let big: Vec<Vec<Piece>> = groups
        .iter()
        .filter(|(_, of)| of.len() > 1)
        .take(3)
        .map(|(name, of)| {
            let said = format!("{} on {}", of.len(), cut(name, ONE_OF_SEVERAL));
            vec![Piece::issues(said, keys(of))]
        })
        .collect();
    if big.is_empty() {
        return Vec::new();
    }
    let mut pieces = vec![Piece::text(", including ")];
    pieces.extend(join(big));
    pieces
}

/// The events of one topic within one part of the path.
struct Work<'a> {
    topic: &'a str,
    slots: HashSet<i64>,
    events: usize,
    issues: Vec<&'a Issue>,
}

/// A part of a day, or a day of a long period.
struct Part<'a> {
    key: String,
    label: String,
    /// When its first event was.
    first: i64,
    works: Vec<Work<'a>>,
    events: usize,
}

/// One part of the path as it is said, with its main topic.
struct Stop<'a> {
    topic: &'a str,
    label: String,
    first: i64,
    issues: Vec<&'a Issue>,
}

/// The main topic of each part of each day, or of each day over a long period.
/// Only when there are two or more to tell.
fn path(view: &View, mine: &[&Event]) -> Option<Vec<Piece>> {
    let long = view.now - view.start > DAY_BY_DAY;
    let mut parts: Vec<Part> = Vec::new();
    for event in mine {
        let Some(issue) = view.issue_of(event) else {
            continue;
        };
        let (key, label) = if long {
            let day = view
                .clock
                .day(event.at)
                .unwrap_or_else(|| view.clock.weekday(event.at));
            (view.clock.date(event.at).to_string(), format!("on {day}"))
        } else {
            // A night belongs to the day it started in.
            let day = view.clock.date(event.at - 6 * HOUR);
            let part = part_of(view.clock.hour(event.at));
            (format!("{day} {part}"), part.to_string())
        };
        let at = match parts.iter().position(|p| p.key == key) {
            Some(at) => at,
            None => {
                parts.push(Part {
                    key,
                    label,
                    first: event.at,
                    works: Vec::new(),
                    events: 0,
                });
                parts.len() - 1
            }
        };
        parts[at].events += 1;
        let works = &mut parts[at].works;
        let topic = view.topics.of(&issue.id()).id.as_str();
        let work = match works.iter().position(|w| w.topic == topic) {
            Some(found) => &mut works[found],
            None => {
                works.push(Work {
                    topic,
                    slots: HashSet::new(),
                    events: 0,
                    issues: Vec::new(),
                });
                works.last_mut().expect("just pushed")
            }
        };
        work.slots.insert(event.at.div_euclid(SLOT));
        work.events += 1;
        if !work.issues.iter().any(|i| i.id() == issue.id()) {
            work.issues.push(issue);
        }
    }

    let mut stops: Vec<Stop> = Vec::new();
    for part in parts {
        if part.events < ENOUGH {
            continue;
        }
        // The first of those that rank highest.
        let weight = |w: &Work| (w.issues.len() > 1, w.slots.len(), w.events);
        let Some(top) = part.works.into_iter().rev().max_by_key(weight) else {
            continue;
        };
        match stops.last_mut().filter(|s| s.topic == top.topic) {
            Some(stop) => {
                let have: HashSet<IssueId> = stop.issues.iter().map(|i| i.id()).collect();
                stop.issues
                    .extend(top.issues.into_iter().filter(|i| !have.contains(&i.id())));
            }
            None => stops.push(Stop {
                topic: top.topic,
                label: part.label,
                first: part.first,
                issues: top.issues,
            }),
        }
    }
    if stops.len() < 2 {
        return None;
    }

    let stops = &stops[stops.len().saturating_sub(STOPS)..];
    let said: Vec<Vec<Piece>> = stops
        .iter()
        .map(|stop| {
            let issues = &stop.issues;
            // A day back there is another afternoon: then each says its day.
            let twice = stops.iter().filter(|s| s.label == stop.label).count() > 1;
            let label = if twice {
                part_of_its_day(view, stop.first)
            } else {
                stop.label.clone()
            };
            let topic = view.topics.of(&issues[0].id());
            let what = if topic.solo {
                named_as(view, issues[0], TOPIC)
            } else {
                Piece::issues(cut(&capital(&topic.name), TOPIC), keys(issues))
            };
            vec![what, Piece::text(format!(" {label}"))]
        })
        .collect();
    let mut pieces = vec![Piece::text("mostly ")];
    pieces.extend(join(said));
    Some(pieces)
}

fn part_of(hour: i8) -> &'static str {
    match hour {
        6..=11 => "in the morning",
        12..=17 => "in the afternoon",
        18..=22 => "in the evening",
        _ => "overnight",
    }
}

/// The part of the day of `at` with its day: `yesterday afternoon`.
fn part_of_its_day(view: &View, at: i64) -> String {
    let part = match view.clock.hour(at) {
        6..=11 => "morning",
        12..=17 => "afternoon",
        18..=22 => "evening",
        _ => "night",
    };
    // A night belongs to the day it started in.
    let at = if part == "night" { at - 6 * HOUR } else { at };
    match (view.clock.days_ago(at), part) {
        (0, "night") => "tonight".to_string(),
        (0, part) => format!("this {part}"),
        (1, "night") => "last night".to_string(),
        (1, part) => format!("yesterday {part}"),
        (_, part) => format!("on {} {part}", view.clock.weekday(at)),
    }
}

/// Their issues sent back from review during the period, by anyone.
fn returns(view: &View, member: &Member, events: &[&Event]) -> Option<Vec<Piece>> {
    let mut back: Vec<(&Issue, usize)> = Vec::new();
    let mut at: HashMap<IssueId, usize> = HashMap::new();
    for event in events {
        if status_move(event) != Some((Status::InReview, Status::InProgress)) {
            continue;
        }
        let Some(issue) = view.issue_of(event) else {
            continue;
        };
        if issue.assignee_id.as_deref() != Some(&member.id) {
            continue;
        }
        let found = *at.entry(issue.id()).or_insert_with(|| {
            back.push((issue, 0));
            back.len() - 1
        });
        back[found].1 += 1;
    }
    back.sort_by_key(|(_, times)| std::cmp::Reverse(*times));
    let &(most, times) = back.first()?;
    if times > 1 {
        let times = match times {
            2 => "twice".to_string(),
            times => format!("{times} times"),
        };
        return Some(vec![
            title(view, most),
            Piece::text(format!(" came back from review {times}")),
        ]);
    }
    if back.len() > 2 {
        let issues: Vec<&Issue> = back.iter().map(|(issue, _)| *issue).collect();
        return Some(vec![
            numbered(&issues),
            Piece::text(" came back from review"),
        ]);
    }
    None
}

/// The one of several finished issues that took far longer than usual.
fn slow(view: &View, fin: &[&Finished], all: &[&Finished]) -> Option<Vec<Piece>> {
    if fin.len() <= 3 {
        return None;
    }
    let mut took: Vec<i64> = all.iter().filter_map(|f| f.took).collect();
    took.sort_unstable();
    let median = took.get(took.len() / 2).copied().unwrap_or(0);
    let (issue, longest) = fin
        .iter()
        .filter_map(|f| Some((f.issue, f.took.filter(|t| *t > SLOW.max(4 * median))?)))
        .rev()
        .max_by_key(|(_, took)| *took)?;
    if view.topics.has_sub_issues(&issue.id()) {
        return None;
    }
    let said = format!(
        " took {}; most took {}",
        duration(longest),
        duration(median)
    );
    Some(vec![title(view, issue), Piece::text(said)])
}
