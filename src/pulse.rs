//! Pulse: what happened in a period, who worked on what, what is blocked and
//! what needs the reader, in sentences. Computed from the event log and the
//! current state, and it writes nothing (law 36).

mod member;
pub mod since;
mod text;
mod topic;

#[cfg(test)]
mod tests;

use std::collections::{HashMap, HashSet};

use serde::Serialize;

pub use member::{Fact, FactKind, Section};
pub use since::{left_at, PeriodId, Since, MAX_AGE};
pub use text::{Line, Piece, Slot};

use text::{capital, count, Clock, DAY, MINUTE};
use topic::Topics;

use crate::error::{Error, Result};
use crate::events;
use crate::model::{
    Event, Issue, IssueId, IssueLink, Kind, LinkKind, Member, MemberId, Project, ProjectId,
    Request, RequestState, Status,
};
use crate::refusal;

/// Kinds of event that do not prove work.
pub const IGNORED_KINDS: [&str; 6] = [
    events::ISSUE_RANKED,
    events::ISSUE_CLAIMED,
    events::ISSUE_RELEASED,
    events::ISSUE_TEXT_SETTLED,
    events::INBOX_MARKED,
    events::NOTIFICATIONS_UPDATED,
];

/// What the creator of an issue does to its fields, links and files this long
/// after creating it is still creating it.
const SETUP: i64 = 10 * MINUTE;

/// A member filter value that means the reader.
const ME: &str = "me";

/// Two names are said in the headline while they are this long at most.
const TWO_NAMES: usize = 24;

/// The projects where something happened this lately are the first choices.
pub const CHOICE_AGE: i64 = 7 * DAY;

/// Everything Pulse is made of, already cut down to what the reader may see.
#[derive(Debug, Clone, Default)]
pub struct Board {
    /// Members of the workspace, the ones who left marked as revoked.
    pub members: Vec<Member>,
    pub projects: Vec<Project>,
    pub issues: Vec<Issue>,
    pub links: Vec<IssueLink>,
    /// Decisions still open.
    pub requests: Vec<Request>,
    /// Events on those issues, in order, from the start of the period and at
    /// least [`CHOICE_AGE`] back.
    pub events: Vec<Event>,
    /// Every `issue.updated` of the issues finished lately, in order: how long
    /// each took.
    pub moves: Vec<Event>,
    /// When the reader left, if they did.
    pub left: Option<i64>,
}

/// One read.
#[derive(Debug, Clone)]
pub struct Ask {
    /// The workspace's slug.
    pub workspace: String,
    pub reader: MemberId,
    pub now: i64,
    /// An IANA zone.
    pub tz: String,
    pub since: Since,
    /// Project ids or keys. None means all.
    pub projects: Vec<String>,
    /// Member ids, or `me`. None means all.
    pub members: Vec<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Pulse {
    pub workspace: String,
    pub since: i64,
    pub until: i64,
    pub tz: String,
    pub period: Period,
    pub periods: Vec<Offer>,
    pub selected: Selected,
    pub choices: Choices,
    pub headline: Line,
    pub members: Vec<Section>,
    pub needs_you: Vec<Need>,
    pub blocked: Vec<Blocked>,
}

/// The period a read covers.
#[derive(Debug, Clone, Serialize)]
pub struct Period {
    pub id: String,
    pub text: String,
}

/// A period a selector offers.
#[derive(Debug, Clone, Serialize)]
pub struct Offer {
    pub id: String,
    pub since: i64,
    pub text: String,
}

/// The filters of a read, as ids.
#[derive(Debug, Clone, Serialize)]
pub struct Selected {
    pub projects: Vec<ProjectId>,
    pub members: Vec<MemberId>,
}

#[derive(Debug, Clone, Serialize)]
pub struct Choices {
    pub projects: Vec<ProjectChoice>,
    pub members: Vec<MemberChoice>,
    /// What picking no project and no member counts, under the other filter.
    pub all_projects: usize,
    pub everyone: usize,
    /// The words for every member, as the headline says them, to label that row.
    pub everyone_label: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct ProjectChoice {
    pub id: ProjectId,
    pub key: String,
    pub name: String,
    pub finished: usize,
}

#[derive(Debug, Clone, Serialize)]
pub struct MemberChoice {
    pub id: MemberId,
    pub name: String,
    pub finished: usize,
}

/// A decision that waits for the reader.
#[derive(Debug, Clone, Serialize)]
pub struct Need {
    pub request: String,
    pub issue: String,
    pub title: String,
    pub from: MemberId,
}

#[derive(Debug, Clone, Serialize)]
pub struct Blocked {
    pub issue: String,
    pub by: Vec<String>,
}

/// An issue finished in the period.
struct Finished<'a> {
    issue: &'a Issue,
    /// Whose it is: its assignee, else who moved it.
    by: &'a Member,
    /// From the first time in progress to done, when it was ever in progress.
    took: Option<i64>,
}

/// What one read sees, worked out once.
struct View<'a> {
    reader: &'a Member,
    now: i64,
    start: i64,
    clock: Clock,
    /// In one fixed order: by project key, then number.
    issues: Vec<&'a Issue>,
    by_id: HashMap<IssueId, &'a Issue>,
    topics: Topics,
    members: HashMap<&'a str, &'a Member>,
    projects: HashMap<&'a str, &'a Project>,
    /// The blockers still open of each open issue that has some.
    blockers: HashMap<IssueId, Vec<IssueId>>,
    /// The projects asked for, in the order they are offered. None means all.
    in_projects: Vec<ProjectId>,
}

impl<'a> View<'a> {
    fn in_filter(&self, project: &str) -> bool {
        self.in_projects.is_empty() || self.in_projects.iter().any(|p| p == project)
    }

    fn issue_of(&self, event: &Event) -> Option<&'a Issue> {
        self.by_id.get(event.issue.as_ref()?).copied()
    }

    /// Whether the event is part of creating an issue rather than work on one:
    /// its creator setting it up. A status move and a comment are work.
    fn sets_up(&self, event: &Event) -> bool {
        let Some(issue) = self.issue_of(event) else {
            return false;
        };
        // A copy of a recurrence was not created by anyone.
        let new = |i: &Issue| {
            i.occurrence_at.is_none()
                && i.creator_id == event.actor
                && event.at - i.created_at <= SETUP
        };
        match event.kind.as_str() {
            events::ISSUE_UPDATED => status_move(event).is_none() && new(issue),
            events::FILE_ADDED | events::FILE_REMOVED | events::FILE_RESTORED => new(issue),
            // The event is on one end of the link: either may be the new one.
            events::ISSUE_LINKED | events::ISSUE_UNLINKED => ["from", "to"].iter().any(|end| {
                let key = event.payload.get(end).and_then(|k| k.as_str());
                key.and_then(|k| self.by_id.get(&IssueId::new(&issue.project_id, k)))
                    .is_some_and(|i| new(i))
            }),
            _ => false,
        }
    }
}

/// The status an `issue.updated` moved between.
fn status_move(event: &Event) -> Option<(Status, Status)> {
    if event.kind != events::ISSUE_UPDATED {
        return None;
    }
    let status = event.payload.get("status")?;
    let side = |name: &str| status.get(name)?.as_str().and_then(Status::parse);
    Some((side("from")?, side("to")?))
}

fn closed(status: Status) -> bool {
    matches!(status, Status::Done | Status::Canceled)
}

fn not_found(what: &str, id: &str) -> Error {
    Error::NotFound(format!("{what} {id} not found"))
}

/// The answer to one read. The same board and ask give the same answer.
pub fn compose(board: &Board, ask: &Ask) -> Result<Pulse> {
    let now = ask.now;
    let (period, start) = ask.since.start(board.left, now);
    let clock = Clock::new(crate::recur::zone(&ask.tz)?, now);

    let members: HashMap<&str, &Member> =
        board.members.iter().map(|m| (m.id.as_str(), m)).collect();
    let reader = *members
        .get(ask.reader.as_str())
        .ok_or_else(|| Error::NotFound(refusal::no_member(&ask.reader)))?;

    let mut projects: Vec<&Project> = board.projects.iter().collect();
    projects.sort_by_cached_key(|p| (p.name.to_lowercase(), p.key.clone()));
    let asked_projects: HashSet<&str> = ask
        .projects
        .iter()
        .map(|given| {
            let key = given.trim().to_ascii_uppercase();
            projects
                .iter()
                .find(|p| p.id == *given || p.key == key)
                .map(|p| p.id.as_str())
                .ok_or_else(|| not_found("project", given))
        })
        .collect::<Result<_>>()?;
    let asked_members: HashSet<&str> = ask
        .members
        .iter()
        .map(|given| match given.trim() {
            ME => Ok(reader.id.as_str()),
            id => members
                .get(id)
                .map(|m| m.id.as_str())
                .ok_or_else(|| Error::NotFound(refusal::no_member(given))),
        })
        .collect::<Result<_>>()?;

    let keys: HashMap<&str, &str> = projects.iter().map(|p| (&*p.id, &*p.key)).collect();
    let mut issues: Vec<&Issue> = board
        .issues
        .iter()
        .filter(|i| keys.contains_key(i.project_id.as_str()))
        .collect();
    issues.sort_by_key(|i| (keys[i.project_id.as_str()], i.number));
    let by_id: HashMap<IssueId, &Issue> = issues.iter().map(|i| (i.id(), *i)).collect();

    let mut blockers: HashMap<IssueId, Vec<IssueId>> = HashMap::new();
    for link in board.links.iter().filter(|l| l.kind == LinkKind::Blocks) {
        let blocker = IssueId::new(&link.project_id, &link.from);
        let blocked = IssueId::new(&link.project_id, &link.to);
        let open = |id: &IssueId| by_id.get(id).is_some_and(|i| !closed(i.status));
        if open(&blocker) && open(&blocked) {
            blockers.entry(blocked).or_default().push(blocker);
        }
    }
    for by in blockers.values_mut() {
        by.sort_by_key(|id| by_id[id].number);
    }

    let view = View {
        reader,
        now,
        start,
        clock,
        topics: Topics::new(&board.projects, &issues, &board.links),
        issues,
        by_id,
        members,
        projects: projects.iter().map(|p| (p.id.as_str(), *p)).collect(),
        blockers,
        in_projects: projects
            .iter()
            .filter(|p| asked_projects.contains(p.id.as_str()))
            .map(|p| p.id.clone())
            .collect(),
    };

    // What counts as activity: a member's own doing on an issue one can see.
    let active: Vec<&Event> = {
        let mut active: Vec<&Event> = board
            .events
            .iter()
            .filter(|e| e.at <= now && !IGNORED_KINDS.contains(&e.kind.as_str()))
            .filter(|e| view.issue_of(e).is_some() && !view.sets_up(e))
            .collect();
        active.sort_by_key(|e| (e.at, e.seq));
        active
    };
    let in_period: Vec<&Event> = active.iter().copied().filter(|e| e.at > start).collect();

    let all_finished = finished(&view, board, &in_period);
    let finished: Vec<&Finished> = all_finished
        .iter()
        .filter(|f| view.in_filter(&f.issue.project_id))
        .collect();
    let events: Vec<&Event> = in_period
        .iter()
        .copied()
        .filter(|e| view.in_filter(&view.by_id[e.issue.as_ref().expect("an issue")].project_id))
        .collect();

    // Who has something to say under the projects filter, in reading order.
    let mut done_by: HashMap<&str, usize> = HashMap::new();
    for f in &finished {
        *done_by.entry(f.by.id.as_str()).or_default() += 1;
    }
    let mut acted: HashMap<&str, usize> = HashMap::new();
    for e in &events {
        if view.members.contains_key(e.actor.as_str()) {
            *acted.entry(e.actor.as_str()).or_default() += 1;
        }
    }
    let rank = |m: &Member| {
        let group = match m.kind {
            _ if m.id == reader.id => 0,
            Kind::Agent => 1,
            Kind::Human => 2,
        };
        let done = done_by.get(m.id.as_str()).copied().unwrap_or(0);
        let did = acted.get(m.id.as_str()).copied().unwrap_or(0);
        (
            group,
            std::cmp::Reverse(done),
            std::cmp::Reverse(did),
            m.name.to_lowercase(),
            m.id.clone(),
        )
    };
    let mut offered: Vec<&Member> = board
        .members
        .iter()
        .filter(|m| {
            let id = m.id.as_str();
            m.revoked_at.is_none()
                || done_by.contains_key(id)
                || acted.contains_key(id)
                || asked_members.contains(id)
        })
        .collect();
    // Everyone can be picked: the reader, then whoever has something to say.
    let has_said =
        |m: &Member| done_by.contains_key(m.id.as_str()) || acted.contains_key(m.id.as_str());
    offered.sort_by_cached_key(|m| (m.id != reader.id && !has_said(m), rank(m)));
    let in_members: Vec<&Member> = offered
        .iter()
        .copied()
        .filter(|m| asked_members.contains(m.id.as_str()))
        .collect();
    let wanted = |id: &str| asked_members.is_empty() || asked_members.contains(id);

    let decisions: Vec<&Request> = {
        let mut decisions: Vec<&Request> = board
            .requests
            .iter()
            .filter(|r| r.state == RequestState::Pending)
            .filter(|r| {
                (view.by_id.get(&r.issue_id)).is_some_and(|i| view.in_filter(&i.project_id))
            })
            .filter(|r| (view.members.get(r.to.as_str())).is_some_and(|m| m.kind == Kind::Human))
            .collect();
        decisions.sort_by_key(|r| (r.created_at, r.id.clone()));
        decisions
    };

    let sections: Vec<Section> = offered
        .iter()
        .filter(|m| wanted(&m.id))
        .filter(|m| has_said(m))
        .map(|m| member::section(&view, m, &events, &finished, &decisions))
        .collect();

    let needs_you: Vec<Need> = decisions
        .iter()
        .filter(|r| reader.kind == Kind::Human && r.to == reader.id && wanted(&r.from))
        .map(|r| Need {
            request: r.id.clone(),
            issue: r.issue_key.clone(),
            title: r.title.clone(),
            from: r.from.clone(),
        })
        .collect();
    let blocked: Vec<Blocked> = view
        .issues
        .iter()
        .filter(|i| view.in_filter(&i.project_id))
        .filter(|i| {
            asked_members.is_empty()
                || (i.assignee_id.as_deref()).is_some_and(|a| asked_members.contains(a))
        })
        .filter_map(|i| {
            let by = view.blockers.get(&i.id())?;
            Some(Blocked {
                issue: i.key.clone(),
                by: by.iter().map(|id| id.key().to_string()).collect(),
            })
        })
        .collect();

    // The words for every member. What is picked does not change them.
    let others: Vec<&Member> = board
        .members
        .iter()
        .filter(|m| m.id != reader.id && (m.revoked_at.is_none() || has_said(m)))
        .collect();
    let everyone = everyone_words(reader, &others);

    let choices = Choices {
        projects: {
            let lately: HashSet<&str> = active
                .iter()
                .filter(|e| e.at > now - CHOICE_AGE)
                .filter_map(|e| view.issue_of(e))
                .map(|i| i.project_id.as_str())
                .collect();
            let (busy, idle): (Vec<&Project>, Vec<&Project>) =
                (projects.iter().copied()).partition(|p| lately.contains(p.id.as_str()));
            busy.into_iter()
                .chain(idle)
                .map(|p| ProjectChoice {
                    id: p.id.clone(),
                    key: p.key.clone(),
                    name: p.name.clone(),
                    finished: all_finished
                        .iter()
                        .filter(|f| f.issue.project_id == p.id && wanted(&f.by.id))
                        .count(),
                })
                .collect()
        },
        members: offered
            .iter()
            .map(|m| MemberChoice {
                id: m.id.clone(),
                name: m.name.clone(),
                finished: done_by.get(m.id.as_str()).copied().unwrap_or(0),
            })
            .collect(),
        all_projects: all_finished.iter().filter(|f| wanted(&f.by.id)).count(),
        everyone: finished.len(),
        everyone_label: capital(&everyone),
    };

    // The headline names only who and what had activity, while the filters
    // offer everything: of the picked ones, or else of all.
    let (who, who_ids) = if in_members.is_empty() {
        let active: Vec<&Member> = offered.iter().copied().filter(|m| has_said(m)).collect();
        active_words(reader, &active, others.len() + 1, &everyone)
    } else {
        let active: Vec<&Member> = in_members.iter().copied().filter(|m| has_said(m)).collect();
        let spoken = if active.is_empty() {
            &in_members
        } else {
            &active
        };
        let names = spoken
            .iter()
            .map(|m| if m.id == reader.id { "you" } else { &m.name })
            .collect();
        (
            named(names, &everyone, "member"),
            active.iter().map(|m| m.id.clone()).collect(),
        )
    };
    // Where the wanted members did something, whatever the projects filter.
    let happened: HashSet<&str> = in_period
        .iter()
        .filter(|e| view.members.contains_key(e.actor.as_str()) && wanted(&e.actor))
        .filter_map(|e| view.issue_of(e))
        .chain(
            all_finished
                .iter()
                .filter(|f| wanted(&f.by.id))
                .map(|f| f.issue),
        )
        .map(|i| i.project_id.as_str())
        .collect();
    let (preposition, which, which_ids) = {
        let active = |id: &&str| happened.contains(*id);
        let name = |id: &str| view.projects[id].name.as_str();
        let picked: Vec<&str> = view.in_projects.iter().map(String::as_str).collect();
        let pool: Vec<&str> = if picked.is_empty() {
            projects.iter().map(|p| p.id.as_str()).collect()
        } else {
            picked.clone()
        };
        let doing: Vec<&str> = pool.iter().copied().filter(active).collect();
        if picked.is_empty() && (doing.is_empty() || doing.len() == pool.len()) {
            // All of them: pictured in the order the filter offers them.
            let ids = if doing.is_empty() {
                Vec::new()
            } else {
                choices.projects.iter().map(|p| p.id.clone()).collect()
            };
            (" across ", "all projects".to_string(), ids)
        } else {
            let spoken = if doing.is_empty() { &picked } else { &doing };
            let words = named(
                spoken.iter().map(|id| name(id)).collect(),
                "all projects",
                "project",
            );
            let ids = doing.iter().map(|id| id.to_string()).collect();
            (" in ", words, ids)
        }
    };

    let headline = {
        let said: Vec<String> = finished
            .iter()
            .filter(|f| wanted(&f.by.id))
            .map(|f| f.issue.key.clone())
            .collect();
        let mut pieces = vec![
            Piece::text(period.lead()),
            Piece::slot(Slot::Period, period.words(start, &view.clock)),
            Piece::text(", "),
            Piece::slot(Slot::Members, who).standing_for(who_ids),
            Piece::text(" finished "),
            if said.is_empty() {
                Piece::text("no issues")
            } else {
                Piece::issues(count(said.len(), "issue"), said)
            },
            Piece::text(preposition),
            Piece::slot(Slot::Projects, which).standing_for(which_ids),
        ];
        pieces.extend(headline_rest(&view, &decisions, &wanted, &blocked));
        Line::of(pieces)
    };

    let mut periods = Vec::new();
    let offers = [
        board.left.map(|left| (PeriodId::Left, left)),
        Some((PeriodId::Day, now - DAY)),
        Some((PeriodId::Week, now - 7 * DAY)),
    ];
    for (offer, since) in offers.into_iter().flatten() {
        let words = offer.words(since, &view.clock);
        let text = match offer {
            PeriodId::Left => format!("{}{words}", offer.lead()),
            _ => capital(&words),
        };
        periods.push(Offer {
            id: offer.id(),
            since,
            text,
        });
    }

    Ok(Pulse {
        workspace: ask.workspace.clone(),
        since: start,
        until: now,
        tz: ask.tz.clone(),
        period: Period {
            id: period.id(),
            text: period.words(start, &view.clock),
        },
        periods,
        selected: Selected {
            projects: view.in_projects.clone(),
            members: in_members.iter().map(|m| m.id.clone()).collect(),
        },
        choices,
        headline,
        members: sections,
        needs_you,
        blocked,
    })
}

/// Done now, not done when the period started, and moved to done in it.
fn finished<'a>(view: &View<'a>, board: &Board, in_period: &[&Event]) -> Vec<Finished<'a>> {
    let mut moved: HashMap<&IssueId, Vec<(&Event, Status, Status)>> = HashMap::new();
    // The copies a move brought under their key in the period.
    let mut arrived: HashSet<&IssueId> = HashSet::new();
    for event in in_period {
        if event.kind == events::ISSUE_MOVED {
            arrived.extend(event.issue.as_ref());
        }
        if let (Some(id), Some((from, to))) = (event.issue.as_ref(), status_move(event)) {
            moved.entry(id).or_default().push((event, from, to));
        }
    }
    let mut history: Vec<&Event> = board.moves.iter().filter(|e| e.at <= view.now).collect();
    history.sort_by_key(|e| (e.at, e.seq));
    let mut started: HashMap<&IssueId, i64> = HashMap::new();
    for event in history {
        if let (Some(id), Some((_, Status::InProgress))) =
            (event.issue.as_ref(), status_move(event))
        {
            started.entry(id).or_insert(event.at);
        }
    }

    view.issues
        .iter()
        .filter(|issue| issue.status == Status::Done)
        .filter_map(|issue| {
            let id = issue.id();
            let moves = moved.get(&id)?;
            // Its status when the period started is what its first move left,
            // unless it did not exist yet. A copy that arrived later did not:
            // it keeps its creation time but no history (law 37), and what was
            // done under the old key is not this reader's to know (law 36).
            let existed = issue.created_at <= view.start && !arrived.contains(&id);
            if existed && moves.first()?.1 == Status::Done {
                return None;
            }
            let (done, ..) = moves.iter().rev().find(|(.., to)| *to == Status::Done)?;
            let by = issue.assignee_id.as_deref().unwrap_or(&done.actor);
            Some(Finished {
                issue,
                by: view.members.get(by).copied()?,
                took: started.get(&id).map(|at| done.at - at),
            })
        })
        .collect()
}

/// Every member in words, from who there is besides the reader.
fn everyone_words(reader: &Member, others: &[&Member]) -> String {
    if let [other] = others {
        return format!("you and {}", other.name);
    }
    let humans: Vec<&&Member> = others.iter().filter(|m| m.kind == Kind::Human).collect();
    let reader_is_human = reader.kind == Kind::Human;
    let agents = others.len() - humans.len() + usize::from(!reader_is_human);
    match (reader_is_human, humans.as_slice(), agents) {
        _ if others.is_empty() => "you".to_string(),
        (true, [], 2..) => "you and your agents".to_string(),
        (true, [_, ..], 1..) | (false, [_, _, ..], _) => "humans and agents".to_string(),
        (false, [one], 2..) => format!("{} and the agents", one.name),
        _ => "everyone".to_string(),
    }
}

/// The words for the members who did something, when none is picked, and whose
/// pictures go with them, in the order of the words. No word takes in somebody
/// who did nothing, except as `the agents`, `your agents` and `agents`.
/// `active` is in the order they are offered, so the reader is first, and
/// `population` is how many members `everyone` stands for.
fn active_words(
    reader: &Member,
    active: &[&Member],
    population: usize,
    everyone: &str,
) -> (String, Vec<MemberId>) {
    let (humans, agents): (Vec<&Member>, Vec<&Member>) =
        active.iter().partition(|m| m.kind == Kind::Human);
    let reader_is_human = reader.kind == Kind::Human;
    let reads = active.iter().any(|m| m.id == reader.id);
    let words = match (active, humans.as_slice(), agents.len()) {
        _ if active.is_empty() || active.len() == population => everyone.to_string(),
        ([_], ..) if reads => "you".to_string(),
        ([one], ..) => one.name.clone(),
        ([_, other], ..) if reads => format!("you and {}", other.name),
        ([a, b], ..) if both(&a.name, &b.name).is_some() => {
            both(&a.name, &b.name).unwrap_or_default()
        }
        (_, [_], 2..) if reader_is_human && reads => "you and your agents".to_string(),
        (_, [], 2..) if reader_is_human => "your agents".to_string(),
        (_, [_, _, ..], 1..) => "humans and agents".to_string(),
        (_, [one], 2..) => format!("{} and the agents", one.name),
        _ => count(active.len(), "member"),
    };
    let mut said = active.to_vec();
    if let [human] = humans.as_slice() {
        // The one the words name first.
        if words == format!("{} and the agents", human.name) {
            said.sort_by_key(|m| m.id != human.id);
        }
    }
    (words, said.iter().map(|m| m.id.clone()).collect())
}

/// Two names, while they are short enough to be said.
fn both(first: &str, second: &str) -> Option<String> {
    let both = format!("{first} and {second}");
    (both.chars().count() <= TWO_NAMES).then_some(both)
}

/// A filter in words: all of them, one or two by name, else how many.
fn named(names: Vec<&str>, all: &str, one: &str) -> String {
    match names.as_slice() {
        [] => all.to_string(),
        [name] => name.to_string(),
        [first, second] => both(first, second).unwrap_or_else(|| count(2, one)),
        more => count(more.len(), one),
    }
}

/// What the headline says after the finished count: decisions and blocked work.
fn headline_rest(
    view: &View,
    decisions: &[&Request],
    wanted: &dyn Fn(&str) -> bool,
    blocked: &[Blocked],
) -> Vec<Piece> {
    let human = view.reader.kind == Kind::Human;
    let waiting: Vec<&&Request> = decisions
        .iter()
        .filter(|r| wanted(&r.from) && (!human || r.to == view.reader.id))
        .collect();
    let mut pieces = Vec::new();
    if !waiting.is_empty() {
        let whom = if human {
            "you".to_string()
        } else {
            addressee(view, &waiting)
        };
        let keys = unique(waiting.iter().map(|r| r.issue_key.clone()));
        let are = if waiting.len() == 1 { "is" } else { "are" };
        pieces.push(Piece::issues(count(waiting.len(), "decision"), keys));
        pieces.push(Piece::text(format!(" {are} waiting for {whom}")));
    }
    if !blocked.is_empty() {
        let are = if blocked.len() == 1 { "is" } else { "are" };
        let keys = blocked.iter().map(|b| b.issue.clone()).collect();
        if let Some(said) = pieces.last_mut() {
            said.text.push_str(" and ");
        }
        pieces.push(Piece::issues(count(blocked.len(), "issue"), keys));
        pieces.push(Piece::text(format!(" {are} blocked")));
    }
    match pieces.last_mut() {
        Some(last) => {
            last.text.push('.');
            pieces.insert(0, Piece::text(". "));
        }
        None => pieces.push(Piece::text(".")),
    }
    pieces
}

/// Who decisions wait for, when it is not the reader: a name, or `a human`.
fn addressee(view: &View, decisions: &[&&Request]) -> String {
    match unique(decisions.iter().map(|r| r.to.clone())).as_slice() {
        [to] => (view.members.get(to.as_str()))
            .map_or_else(|| "a human".to_string(), |m| m.name.clone()),
        _ => "a human".to_string(),
    }
}

/// The values once each, in the order they first come.
fn unique(values: impl Iterator<Item = String>) -> Vec<String> {
    let mut seen = HashSet::new();
    values.filter(|v| seen.insert(v.clone())).collect()
}
