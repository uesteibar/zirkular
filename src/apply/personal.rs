//! Who can use a project, among the members of its workspace: every human has
//! a personal project there, which only its owner of the humans can see (an
//! agent gets none); every human sees every shared project; an agent sees a project open to all agents
//! or one that lists it. Nobody outside the workspace sees any.
//!
//! `decide` wraps every command:
//!   1. The command runs against a view of the store in which the projects the
//!      actor may not see and the people they share no workspace with do not
//!      exist: only those of the workspace the command names, when it names
//!      one. A hidden issue, epic, request, project or member is then refused
//!      exactly like a missing one (404).
//!   2. What the command decided is checked: nobody is assigned an issue or
//!      asked a question in a project they cannot see, and a mention of
//!      someone who cannot see the issue is dropped, so it notifies nobody.
//!   3. A human who came in to a workspace gets their personal project there
//!      in the same command, and one who left it leaves nothing in their name.
//!      Neither does whoever loses a project that goes to another workspace.

use std::collections::BTreeSet;

use serde_json::Value;

use super::{decide_command, transfer, workspaces, Decision, Who};
use crate::attachments::Attachment;
use crate::error::{Error, Result};
use crate::events::{
    self, Delta, IssueReleased, IssueSlice, IssueUpdated, MemberJoined, ProjectAgent,
    ProjectAgentAccess, RequestResolved, ResolveOutcome, WorkspaceMemberAdded,
    WorkspaceMemberRemoved, WorkspaceSeat, WorkspaceStanding, PROJECT_KINDS,
};
use crate::model::{
    AgentAccess, Code, CodeKind, Command, Comment, Effect, Epic, Event, Issue, IssueFile, IssueId,
    IssueLink, Kind, Label, LaneEntry, Member, MemberId, Membership, MyWorkspace, NewEvent,
    NotificationSettings, PendingAction, PendingFile, Project, ProjectId, Recurrence,
    ReleaseReason, Request, Status, Workspace, WorkspaceId, WorkspaceRole, SYSTEM_ACTOR,
};
use crate::refusal;
use crate::store::{Hidden, IssueFilter, Tx, Viewer};
use crate::views::View;

#[cfg(test)]
mod asked;
#[cfg(test)]
mod asker;
#[cfg(test)]
mod tests;

/// Why a request is withdrawn when who asked can no longer see its project.
pub(super) const ASKER_GONE: &str = "who asked can no longer see the project";
/// The same, for who is asked: nobody is left to answer.
pub(super) const ASKED_GONE: &str = "who was asked can no longer see the project";

pub(super) fn decide(tx: &mut dyn Tx, who: &Who, command: &Command, now: i64) -> Result<Decision> {
    let hidden = tx.hidden_in(Viewer {
        member: &who.id,
        workspace: who.named.as_ref().map(|place| place.id.as_str()),
    })?;
    let mut decision = {
        let mut masked = Masked { tx, hidden };
        guard(&mut masked, who, command)?;
        decide_command(&mut masked, who, command, now)?
    };
    check(tx, &mut decision)?;
    welcome(tx, now, &mut decision)?;
    absent(tx, who, now, &mut decision)?;
    farewell(tx, who, now, &mut decision)?;
    transfer::clear(tx, who, now, &mut decision)?;
    Ok(decision)
}

/// The rules of a personal project that depend on the command alone.
fn guard(tx: &mut dyn Tx, who: &Who, command: &Command) -> Result<()> {
    match command {
        Command::DeleteProject { id } => {
            if tx.project_by_id(id)?.is_some_and(|p| p.owner_id.is_some()) {
                who.require_human()?;
                return Err(Error::Unprocessable(
                    "a personal project cannot be deleted".into(),
                ));
            }
        }
        Command::UpdateProject { id, .. } => {
            if let Some(project) = tx.project_by_id(id)? {
                require_owner(who, &project, "rename it")?;
            }
        }
        _ => {}
    }
    Ok(())
}

fn require_owner(who: &Who, project: &Project, what: &str) -> Result<()> {
    match &project.owner_id {
        Some(owner) if *owner != who.id && who.id != SYSTEM_ACTOR => Err(Error::Forbidden(
            format!("only the owner of a personal project can {what}"),
        )),
        _ => Ok(()),
    }
}

/// Who can see a project, given `there`, the memberships of its workspace. Of
/// those in the workspace now: its owner; a human every shared project; an
/// agent every project open to all agents and every one that lists it. When
/// its owner has left, nobody.
pub(super) fn can_see(project: &Project, member: &str, kind: Kind, there: &[Membership]) -> bool {
    let stays = |id: &str| (there.iter()).any(|m| m.member_id == id && m.ended_at.is_none());
    if !stays(member) || project.owner_id.as_deref().is_some_and(|o| !stays(o)) {
        return false;
    }
    if project.owner_id.as_deref() == Some(member) {
        return true;
    }
    match kind {
        Kind::Human => project.owner_id.is_none(),
        Kind::Agent => {
            project.agent_access == AgentAccess::All || project.agents.iter().any(|a| a == member)
        }
    }
}

/// `can_see` for a member known by id. One that is not a member sees nothing.
pub(super) fn member_sees(tx: &mut dyn Tx, project: &Project, member: &str) -> Result<bool> {
    let there = tx.memberships(&project.workspace_id)?;
    Ok(tx
        .member(member)?
        .is_some_and(|m| can_see(project, member, m.kind, &there)))
}

/// The members an event points at that must be able to see its project.
fn addressed(event: &NewEvent) -> Option<(&'static str, &str)> {
    let payload = &event.payload;
    match event.kind.as_str() {
        events::ISSUE_CREATED => payload["assignee_id"].as_str().map(|id| ("assignee", id)),
        events::ISSUE_UPDATED => payload["assignee"]["to"]
            .as_str()
            .map(|id| ("assignee", id)),
        events::REQUEST_CREATED => payload["to"].as_str().map(|id| ("the member asked,", id)),
        events::RECURRENCE_CREATED => payload["template"]["assignee_id"]
            .as_str()
            .map(|id| ("assignee", id)),
        events::RECURRENCE_UPDATED => payload["assignee_id"]["to"]
            .as_str()
            .map(|id| ("assignee", id)),
        _ => None,
    }
}

/// Payload lists of members an event tells. Only those who can see the project are kept.
const TOLD_FIELDS: [&str; 2] = ["mentions", "owners"];

fn check(tx: &mut dyn Tx, decision: &mut Decision) -> Result<()> {
    for event in &mut decision.events {
        let told = TOLD_FIELDS
            .iter()
            .any(|field| event.payload.get(*field).is_some());
        let addressed = addressed(event).map(|(what, id)| (what, id.to_string()));
        if addressed.is_none() && !told {
            continue;
        }
        let Some(project) = (match tx.event_scope(event)? {
            Some(id) => tx.project_by_id(&id)?,
            None => None,
        }) else {
            continue;
        };
        if let Some((what, id)) = addressed {
            if !member_sees(tx, &project, &id)? {
                return Err(Error::Unprocessable(format!(
                    "{what} {id} cannot see the project {}",
                    project.key
                )));
            }
        }
        for field in TOLD_FIELDS {
            if let Some(Value::Array(told)) = event.payload.get_mut(field) {
                let mut kept = vec![];
                for entry in std::mem::take(told) {
                    // What a restored issue lists as `mentions` are issues.
                    let stays = match entry.as_str() {
                        Some(member) => member_sees(tx, &project, member)?,
                        None => true,
                    };
                    if stays {
                        kept.push(entry);
                    }
                }
                *told = kept;
            }
        }
    }
    Ok(())
}

/// The personal project of each human who came in to a workspace in this
/// decision. Someone who comes back finds the one they had. An agent gets
/// none: no human could see it (law 15).
fn welcome(tx: &mut dyn Tx, now: i64, decision: &mut Decision) -> Result<()> {
    let of_kind = |kind: &str| -> Vec<Value> {
        let found = decision.events.iter().filter(|e| e.kind == kind);
        found.map(|e| e.payload.clone()).collect()
    };
    let new: Vec<MemberJoined> = of_kind(events::MEMBER_JOINED)
        .into_iter()
        .map(serde_json::from_value)
        .collect::<std::result::Result<_, _>>()?;
    let added: Vec<WorkspaceMemberAdded> = of_kind(events::WORKSPACE_MEMBER_ADDED)
        .into_iter()
        .map(serde_json::from_value)
        .collect::<std::result::Result<_, _>>()?;
    for WorkspaceMemberAdded { id, member, .. } in &added {
        let has_one = tx
            .workspace_projects(id)?
            .iter()
            .any(|p| p.owner_id.as_ref() == Some(member));
        if has_one {
            continue;
        }
        let (kind, short) = match new.iter().find(|m| m.id == *member) {
            Some(joined) => (joined.kind, joined.short.clone()),
            None => match tx.member(member)? {
                Some(known) => (known.kind, known.short),
                None => continue,
            },
        };
        if kind == Kind::Agent {
            continue;
        }
        // The owners it will have: a new workspace has none yet.
        let mut owners = workspaces::owners(tx, id)?;
        let new_owners = added.iter();
        let new_owners = new_owners.filter(|a| a.id == *id && a.role == WorkspaceRole::Owner);
        owners.extend(new_owners.map(|a| a.member.clone()));
        let payload = with_keys_taken(tx, id, &owners, |taken| {
            crate::personal::project_created(member, &short, taken)
        })?;
        decision.events.push(NewEvent {
            workspace_id: Some(id.clone()),
            at: now,
            actor: member.clone(),
            kind: events::PROJECT_CREATED.into(),
            issue: None,
            payload: serde_json::to_value(payload)?,
        });
    }
    Ok(())
}

/// Run `pick` with what says whether a key is taken for a personal project in
/// `workspace`: one used there (law 11), and one a shared project could bring,
/// from a workspace that one of `owners` owns too. No other workspace is looked
/// at, so a key tells nothing about it.
pub(super) fn with_keys_taken<T>(
    tx: &mut dyn Tx,
    workspace: &str,
    owners: &[MemberId],
    pick: impl FnOnce(&mut dyn FnMut(&str) -> bool) -> T,
) -> Result<T> {
    let mut coming = BTreeSet::new();
    for owner in owners {
        for theirs in tx.workspaces_of(owner)? {
            if theirs.role == WorkspaceRole::Owner {
                let projects = tx.workspace_projects(&theirs.id)?.into_iter();
                coming.extend(projects.filter(|p| p.owner_id.is_none()).map(|p| p.key));
            }
        }
    }
    let mut failure = None;
    let picked = pick(&mut |key| {
        coming.contains(key)
            || tx.project_key_used(workspace, key).unwrap_or_else(|e| {
                failure = Some(e);
                false
            })
    });
    failure.map_or(Ok(picked), Err)
}

/// Whoever was in a restored workspace and whose account ended while it was
/// deleted leaves it now, as they would have then.
fn absent(tx: &mut dyn Tx, who: &Who, now: i64, decision: &mut Decision) -> Result<()> {
    let restored: Vec<WorkspaceStanding> = (decision.events.iter())
        .filter(|e| e.kind == events::WORKSPACE_RESTORED)
        .map(|e| serde_json::from_value(e.payload.clone()))
        .collect::<std::result::Result<_, _>>()?;
    for WorkspaceStanding { id, members, .. } in restored {
        for WorkspaceSeat { member, .. } in members {
            if tx.member(&member)?.is_some_and(|m| m.revoked_at.is_some()) {
                let removed = workspaces::member_removed(who, now, &id, &member)?;
                decision.events.push(removed);
            }
        }
    }
    Ok(())
}

/// What is left behind by each member who leaves a workspace in this decision:
/// they come off the projects that list them, what they were assigned or had
/// claimed there is free, and what they asked or were asked there is
/// withdrawn. Their own
/// personal project keeps what is in it, out of everyone's sight, for when they
/// come back: but nothing asked in it goes on waiting.
fn farewell(tx: &mut dyn Tx, who: &Who, now: i64, decision: &mut Decision) -> Result<()> {
    let left: Vec<WorkspaceMemberRemoved> = (decision.events.iter())
        .filter(|e| e.kind == events::WORKSPACE_MEMBER_REMOVED)
        .map(|e| serde_json::from_value(e.payload.clone()))
        .collect::<std::result::Result<_, _>>()?;
    for WorkspaceMemberRemoved { id, member } in &left {
        for project in tx.workspace_projects(id)? {
            let events = if project.owner_id.as_ref() == Some(member) {
                let mut events = vec![];
                for request in tx.pending_requests(&project.id)? {
                    // Whoever else leaves too is seen to in their own turn.
                    let theirs = request.from != *member
                        && left.iter().any(|l| l.id == *id && l.member == request.from);
                    if !theirs {
                        let issue = &request.issue_id;
                        events.push(withdrawal(who, now, issue, request.id, ASKER_GONE)?);
                    }
                }
                events
            } else {
                let mut events = if project.agents.contains(member) {
                    leave(tx, who, now, &project, member, ASKER_GONE)?
                } else {
                    let_go(tx, who, now, &project, member, ASKER_GONE)?
                };
                for request in tx.pending_requests(&project.id)? {
                    // Who asked and leaves too closes it, in `let_go`; so
                    // does a question to oneself.
                    let theirs = left.iter().any(|l| l.id == *id && l.member == request.from);
                    if request.to == *member && !theirs {
                        let issue = &request.issue_id;
                        events.push(withdrawal(who, now, issue, request.id, ASKED_GONE)?);
                    }
                }
                events
            };
            decision.events.extend(events);
        }
    }
    Ok(())
}

pub(super) fn invite_agent(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    member: &str,
) -> Result<Decision> {
    let project = chosen_by(tx, who, project_id, "invite an agent")?;
    require_agent(tx, &project, member)?;
    if project.agent_access == AgentAccess::All || project.agents.iter().any(|a| a == member) {
        return Ok(Decision::default());
    }
    let payload = ProjectAgent {
        id: project.id,
        key: Some(project.key.clone()),
        member: member.into(),
    };
    Ok(Decision {
        events: vec![who.event(now, events::PROJECT_AGENT_INVITED, &payload)?],
        ..Decision::default()
    })
}

/// The agent leaves. From a project open to all agents, that leaves it to
/// every other agent.
pub(super) fn remove_agent(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    member: &str,
) -> Result<Decision> {
    let project = chosen_by(tx, who, project_id, "remove an agent")?;
    if project.agent_access == AgentAccess::All {
        require_agent(tx, &project, member)?;
        let others = agents_with_access(tx, &project)?
            .into_iter()
            .filter(|a| a != member)
            .collect();
        return restrict(tx, who, now, &project, others);
    }
    if !project.agents.iter().any(|a| a == member) {
        return Ok(Decision::default());
    }
    Ok(Decision {
        events: leave(tx, who, now, &project, member, ASKER_GONE)?,
        ..Decision::default()
    })
}

/// Open the project to every agent, or close it to all but `agents`.
pub(super) fn set_access(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    access: AgentAccess,
    agents: &[MemberId],
) -> Result<Decision> {
    let project = chosen_by(tx, who, project_id, "choose its agents")?;
    match access {
        AgentAccess::All => {
            if !agents.is_empty() {
                return Err(Error::Invalid(
                    "agents are listed only when access is selected".into(),
                ));
            }
            if project.agent_access == AgentAccess::All {
                return Ok(Decision::default());
            }
            let had = agents_with_access(tx, &project)?;
            let open = Project {
                agent_access: AgentAccess::All,
                ..project.clone()
            };
            let gaining = agents_with_access(tx, &open)?;
            let mut events = let_in(who, now, &project, &had, &gaining)?;
            let payload = ProjectAgentAccess {
                id: project.id,
                key: project.key,
                access,
                agents: vec![],
            };
            events.push(who.event(now, events::PROJECT_AGENT_ACCESS, &payload)?);
            Ok(Decision {
                events,
                ..Decision::default()
            })
        }
        AgentAccess::Selected => {
            let mut chosen: Vec<MemberId> = vec![];
            for agent in agents {
                require_agent(tx, &project, agent)?;
                if !chosen.contains(agent) {
                    chosen.push(agent.clone());
                }
            }
            restrict(tx, who, now, &project, chosen)
        }
    }
}

/// Close the project to all agents but `agents`. Each agent that comes in is
/// told so, and each that could use it and is not one of them leaves it, in
/// the same command.
fn restrict(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    agents: Vec<MemberId>,
) -> Result<Decision> {
    let had = agents_with_access(tx, project)?;
    let same = |a: &[MemberId], b: &[MemberId]| {
        a.iter().collect::<BTreeSet<_>>() == b.iter().collect::<BTreeSet<_>>()
    };
    if project.agent_access == AgentAccess::Selected && same(&project.agents, &agents) {
        return Ok(Decision::default());
    }
    let mut events = let_in(who, now, project, &had, &agents)?;
    let payload = ProjectAgentAccess {
        id: project.id.clone(),
        key: project.key.clone(),
        access: AgentAccess::Selected,
        agents: agents.clone(),
    };
    events.push(who.event(now, events::PROJECT_AGENT_ACCESS, &payload)?);
    for agent in had.iter().filter(|a| !agents.contains(a)) {
        events.extend(leave(tx, who, now, project, agent, ASKER_GONE)?);
    }
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// Each agent of `after` that is not in `had` is let in by its own event,
/// written while the project still lists its agents, so that it learns of the
/// project as an invited agent does.
fn let_in(
    who: &Who,
    now: i64,
    project: &Project,
    had: &[MemberId],
    after: &[MemberId],
) -> Result<Vec<NewEvent>> {
    after
        .iter()
        .filter(|a| !had.contains(a))
        .map(|member| {
            let payload = ProjectAgent {
                id: project.id.clone(),
                key: Some(project.key.clone()),
                member: member.clone(),
            };
            who.event(now, events::PROJECT_AGENT_INVITED, &payload)
        })
        .collect()
}

/// The agents that can use the project now, besides its owner: every agent of
/// its workspace when it is open to all, else the ones it lists.
pub(super) fn agents_with_access(tx: &mut dyn Tx, project: &Project) -> Result<Vec<MemberId>> {
    if project.agent_access == AgentAccess::Selected {
        return Ok(project.agents.clone());
    }
    let there = tx.memberships(&project.workspace_id)?;
    Ok(tx
        .members()?
        .into_iter()
        .filter(|m| m.kind == Kind::Agent && can_see(project, &m.id, m.kind, &there))
        .map(|m| m.id)
        .filter(|id| project.owner_id.as_ref() != Some(id))
        .collect())
}

/// An agent loses the project: it is told so, and nothing is left in its name.
pub(super) fn leave(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    member: &str,
    why: &str,
) -> Result<Vec<NewEvent>> {
    let payload = ProjectAgent {
        id: project.id.clone(),
        key: Some(project.key.clone()),
        member: member.into(),
    };
    let mut events = vec![who.event(now, events::PROJECT_AGENT_REMOVED, &payload)?];
    events.extend(let_go(tx, who, now, project, member, why)?);
    Ok(events)
}

/// What a member was assigned in a project is unassigned, what they claimed is
/// released and what they asked is withdrawn, for `why`: they could not read
/// the answer.
pub(super) fn let_go(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    member: &str,
    why: &str,
) -> Result<Vec<NewEvent>> {
    let mut events = vec![];
    let in_project = |filter: IssueFilter| IssueFilter {
        project_id: Some(project.id.clone()),
        ..filter
    };
    let assigned = tx.issues_where(&in_project(IssueFilter {
        assignee: Some(crate::store::AssigneeFilter::Member(member.into())),
        ..IssueFilter::default()
    }))?;
    for issue in &assigned {
        let update = IssueUpdated {
            assignee: Some(Delta {
                from: Some(member.to_string()),
                to: None,
            }),
            ..IssueUpdated::default()
        };
        events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue.id()), &update)?);
    }
    // A stale claim still names its holder in the projection, so it is released too.
    let everything = tx.issues_where(&in_project(IssueFilter::default()))?;
    for issue in everything
        .iter()
        .filter(|i| i.claim.as_ref().is_some_and(|c| c.member == member))
    {
        let released = IssueReleased {
            member: member.to_string(),
            reason: ReleaseReason::Released,
        };
        events.push(who.event_on(now, events::ISSUE_RELEASED, Some(&issue.id()), &released)?);
    }
    for request in tx.pending_requests(&project.id)? {
        if request.from == member {
            events.push(withdrawal(who, now, &request.issue_id, request.id, why)?);
        }
    }
    Ok(events)
}

/// The event that closes a pending request nobody is waiting on any more.
pub(super) fn withdrawal(
    who: &Who,
    now: i64,
    issue: &IssueId,
    request: String,
    why: &str,
) -> Result<NewEvent> {
    let payload = RequestResolved {
        id: request,
        outcome: ResolveOutcome::Withdrawn,
        answer: None,
        where_: None,
        reason: Some(why.into()),
    };
    who.event_on(now, events::REQUEST_RESOLVED, Some(issue), &payload)
}

/// An agent that is in the project's workspace.
fn require_agent(tx: &mut dyn Tx, project: &Project, member: &str) -> Result<()> {
    let there = (tx.memberships(&project.workspace_id)?.iter())
        .any(|m| m.member_id == member && m.ended_at.is_none());
    match tx.member(member)?.filter(|_| there) {
        Some(m) if m.kind == Kind::Agent => Ok(()),
        Some(_) => Err(Error::Unprocessable(format!(
            "{member} is not an agent: only agents are let in or out"
        ))),
        _ => Err(Error::NotFound(format!(
            "agent {} not found; {}",
            refusal::shown(member),
            refusal::FIND_MEMBERS
        ))),
    }
}

/// A project whose agents the actor may choose, or why not: one they cannot
/// see is missing; a personal one is its owner's to choose; a shared one any
/// human's, never an agent's.
fn chosen_by(tx: &mut dyn Tx, who: &Who, id: &str, what: &str) -> Result<Project> {
    let project = tx
        .project_by_id(id)?
        .ok_or_else(|| Error::NotFound(format!("project {id} not found")))?;
    if project.owner_id.is_some() {
        require_owner(who, &project, what)?;
    } else if who.is_agent() {
        return Err(Error::Forbidden(
            "only a human chooses the agents of a shared project".into(),
        ));
    }
    Ok(project)
}

/// The store as an actor sees it: the projects they may not see, everything in
/// them, and the people they share no workspace with, are not there.
struct Masked<'a> {
    tx: &'a mut dyn Tx,
    hidden: Hidden,
}

impl Masked<'_> {
    /// Whether an event is about something in a hidden project: its issue, or
    /// what its payload names, which outlives a delete.
    fn hides_event(&self, event: &Event) -> bool {
        if let Some(id) = &event.issue {
            return self.hidden.issue(id);
        }
        let project = if event.kind.starts_with(PROJECT_KINDS) {
            &event.payload["id"]
        } else {
            &event.payload["project_id"]
        };
        project.as_str().is_some_and(|id| self.hidden.project(id))
    }
}

impl Tx for Masked<'_> {
    fn member(&mut self, id: &str) -> Result<Option<Member>> {
        Ok(self.tx.member(id)?.filter(|m| !self.hidden.member(&m.id)))
    }
    fn member_by_email(&mut self, email: &str) -> Result<Option<Member>> {
        self.tx.member_by_email(email)
    }
    fn members(&mut self) -> Result<Vec<Member>> {
        let all = self.tx.members()?;
        Ok(all
            .into_iter()
            .filter(|m| !self.hidden.member(&m.id))
            .collect())
    }
    fn workspaces(&mut self) -> Result<Vec<Workspace>> {
        self.tx.workspaces()
    }
    fn workspace_by_slug(&mut self, slug: &str) -> Result<Option<Workspace>> {
        self.tx.workspace_by_slug(slug)
    }
    fn workspaces_of(&mut self, member: &str) -> Result<Vec<MyWorkspace>> {
        self.tx.workspaces_of(member)
    }
    fn memberships(&mut self, workspace_id: &str) -> Result<Vec<Membership>> {
        self.tx.memberships(workspace_id)
    }
    fn workspace_projects(&mut self, workspace_id: &str) -> Result<Vec<Project>> {
        let found = self.tx.workspace_projects(workspace_id)?;
        Ok(found
            .into_iter()
            .filter(|p| !self.hidden.project(&p.id))
            .collect())
    }
    fn project_by_id(&mut self, id: &str) -> Result<Option<Project>> {
        Ok(self
            .tx
            .project_by_id(id)?
            .filter(|p| !self.hidden.project(&p.id)))
    }
    fn project_by_key(&mut self, workspace_id: &str, key: &str) -> Result<Option<Project>> {
        Ok(self
            .tx
            .project_by_key(workspace_id, key)?
            .filter(|p| !self.hidden.project(&p.id)))
    }
    fn projects_ever_keyed(&mut self, workspace_id: &str, key: &str) -> Result<Vec<ProjectId>> {
        self.tx.projects_ever_keyed(workspace_id, key)
    }
    fn project_issue_count(&mut self, project_id: &str) -> Result<i64> {
        self.tx.project_issue_count(project_id)
    }
    fn epic(&mut self, id: &str) -> Result<Option<Epic>> {
        Ok(self
            .tx
            .epic(id)?
            .filter(|e| !self.hidden.project(&e.project_id)))
    }
    fn view(&mut self, id: &str) -> Result<Option<View>> {
        Ok(self
            .tx
            .view(id)?
            .filter(|v| !self.hidden.project(&v.project_id)))
    }
    fn project_views(&mut self, project_id: &str) -> Result<Vec<View>> {
        if self.hidden.project(project_id) {
            return Ok(vec![]);
        }
        self.tx.project_views(project_id)
    }
    fn epic_issue_keys(&mut self, epic_id: &str) -> Result<Vec<String>> {
        self.tx.epic_issue_keys(epic_id)
    }
    fn label(&mut self, workspace_id: &str, name: &str) -> Result<Option<Label>> {
        self.tx.label(workspace_id, name)
    }
    fn issue(&mut self, id: &IssueId) -> Result<Option<Issue>> {
        Ok(self.tx.issue(id)?.filter(|i| !self.hidden.issue(&i.id())))
    }
    fn issue_in(&mut self, workspace_id: &str, key: &str) -> Result<Option<Issue>> {
        let found = self.tx.issue_in(workspace_id, key)?;
        Ok(found.filter(|i| !self.hidden.issue(&i.id())))
    }
    fn comment(&mut self, id: &str) -> Result<Option<Comment>> {
        Ok(self
            .tx
            .comment(id)?
            .filter(|c| !self.hidden.issue(&c.issue_id)))
    }
    fn issue_file(&mut self, id: &str) -> Result<Option<IssueFile>> {
        Ok(self
            .tx
            .issue_file(id)?
            .filter(|a| !self.hidden.issue(&a.issue_id)))
    }
    fn pending_file(&mut self, id: &str) -> Result<Option<PendingFile>> {
        self.tx.pending_file(id)
    }
    fn issue_attachments(&mut self, id: &IssueId) -> Result<Vec<IssueFile>> {
        if self.hidden.issue(id) {
            return Ok(vec![]);
        }
        self.tx.issue_attachments(id)
    }
    fn issue_slice(&mut self, id: &IssueId) -> Result<Option<IssueSlice>> {
        if self.hidden.issue(id) {
            return Ok(None);
        }
        self.tx.issue_slice(id)
    }
    fn events_keyed(&mut self, kind: &str, actor: &str, key: &str) -> Result<Vec<Event>> {
        self.tx.events_keyed(kind, actor, key)
    }
    fn events_of_issue(&mut self, id: &IssueId) -> Result<Vec<Event>> {
        if self.hidden.issue(id) {
            return Ok(vec![]);
        }
        self.tx.events_of_issue(id)
    }
    fn pending_requests(&mut self, project_id: &str) -> Result<Vec<Request>> {
        if self.hidden.project(project_id) {
            return Ok(vec![]);
        }
        self.tx.pending_requests(project_id)
    }
    fn recurrences_of(&mut self, project_id: &str) -> Result<Vec<Recurrence>> {
        if self.hidden.project(project_id) {
            return Ok(vec![]);
        }
        self.tx.recurrences_of(project_id)
    }
    fn project_epics(&mut self, project_id: &str) -> Result<Vec<Epic>> {
        if self.hidden.project(project_id) {
            return Ok(vec![]);
        }
        self.tx.project_epics(project_id)
    }
    fn recurrence(&mut self, id: &str) -> Result<Option<Recurrence>> {
        Ok(self
            .tx
            .recurrence(id)?
            .filter(|r| !self.hidden.project(&r.project_id)))
    }
    fn request(&mut self, id: &str) -> Result<Option<Request>> {
        Ok(self
            .tx
            .request(id)?
            .filter(|r| !self.hidden.issue(&r.issue_id)))
    }
    fn attachment(&mut self, id: &str) -> Result<Option<Attachment>> {
        self.tx.attachment(id)
    }
    fn code(&mut self, kind: CodeKind, code_hash: &str) -> Result<Option<Code>> {
        self.tx.code(kind, code_hash)
    }
    fn lane(&mut self, project_id: &str, status: Status) -> Result<Vec<LaneEntry>> {
        if self.hidden.project(project_id) {
            return Ok(vec![]);
        }
        self.tx.lane(project_id, status)
    }
    fn issues_where(&mut self, filter: &IssueFilter) -> Result<Vec<Issue>> {
        let found = self.tx.issues_where(filter)?;
        Ok(found
            .into_iter()
            .filter(|i| !self.hidden.issue(&i.id()))
            .collect())
    }
    fn issue_links(&mut self, id: &IssueId) -> Result<Vec<IssueLink>> {
        if self.hidden.issue(id) {
            return Ok(vec![]);
        }
        self.tx.issue_links(id)
    }
    fn head_seq(&mut self) -> Result<i64> {
        self.tx.head_seq()
    }
    fn notification_settings(&mut self, member_id: &str) -> Result<NotificationSettings> {
        self.tx.notification_settings(member_id)
    }
    fn events_of_kinds_since(&mut self, kinds: &[&str], since: i64) -> Result<Vec<Event>> {
        let found = self.tx.events_of_kinds_since(kinds, since)?;
        Ok(found.into_iter().filter(|e| !self.hides_event(e)).collect())
    }
    fn hidden_in(&mut self, viewer: Viewer) -> Result<Hidden> {
        self.tx.hidden_in(viewer)
    }
    fn workspace_of_project(&mut self, id: &str) -> Result<Option<WorkspaceId>> {
        if self.hidden.project(id) {
            return Ok(None);
        }
        self.tx.workspace_of_project(id)
    }
    fn event_scope(&mut self, event: &NewEvent) -> Result<Option<String>> {
        self.tx.event_scope(event)
    }
    fn append(&mut self, event: NewEvent) -> Result<Event> {
        self.tx.append(event)
    }
    fn project(&mut self, event: &Event) -> Result<()> {
        self.tx.project(event)
    }
    fn effect(&mut self, effect: &Effect) -> Result<()> {
        self.tx.effect(effect)
    }
    fn queued_action(&mut self, kind: &str, target: &str) -> Result<Option<PendingAction>> {
        self.tx.queued_action(kind, target)
    }
    fn due_actions(&mut self, now: i64) -> Result<Vec<PendingAction>> {
        self.tx.due_actions(now)
    }
}
