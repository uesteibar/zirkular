//! Who can use a project: every member has a personal project, which only
//! its owner of the humans can see; every human sees every shared project;
//! an agent sees a project open to all agents or one that lists it.
//!
//! `decide` wraps every command:
//!   1. The command runs against a view of the store in which the projects the
//!      actor may not see do not exist. A hidden issue, epic, request or
//!      project is then refused exactly like a missing one (404).
//!   2. What the command decided is checked: nobody is assigned an issue or
//!      asked a question in a project they cannot see, and a mention of
//!      someone who cannot see the issue is dropped, so it notifies nobody.
//!   3. A member who joined gets their personal project in the same command.

use std::collections::BTreeSet;

use serde_json::Value;

use super::{decide_command, Decision, Who};
use crate::attachments::Attachment;
use crate::error::{Error, Result};
use crate::events::{
    self, Delta, IssueReleased, IssueSlice, IssueUpdated, MemberJoined, ProjectAgent,
    ProjectAgentAccess, WorkspaceMemberAdded,
};
use crate::model::{
    AgentAccess, Code, CodeKind, Command, Comment, Effect, Epic, Event, Issue, IssueFile,
    IssueLink, Kind, Label, LaneEntry, Member, MemberId, Membership, MyWorkspace, NewEvent,
    NotificationSettings, PendingAction, PendingFile, Project, Recurrence, ReleaseReason, Request,
    Status, Workspace, SYSTEM_ACTOR,
};
use crate::store::{Hidden, IssueFilter, Tx};

#[cfg(test)]
mod tests;

pub(super) fn decide(tx: &mut dyn Tx, who: &Who, command: &Command, now: i64) -> Result<Decision> {
    let hidden = tx.hidden_from(&who.id)?;
    let mut decision = {
        let mut masked = Masked { tx, hidden };
        guard(&mut masked, who, command)?;
        decide_command(&mut masked, who, command, now)?
    };
    check(tx, &mut decision)?;
    welcome(tx, now, &mut decision)?;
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

/// Who can see a project: its owner; a human every shared project; an agent
/// every project open to all agents and every one that lists it.
pub(super) fn can_see(project: &Project, member: &str, kind: Kind) -> bool {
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
    Ok(tx
        .member(member)?
        .is_some_and(|m| can_see(project, member, m.kind)))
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
                for member in std::mem::take(told) {
                    if let Some(id) = member.as_str() {
                        if member_sees(tx, &project, id)? {
                            kept.push(member);
                        }
                    }
                }
                *told = kept;
            }
        }
    }
    Ok(())
}

/// The personal project of each member who came in to a workspace in this
/// decision. Someone who comes back finds the one they had.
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
    for WorkspaceMemberAdded { id, member, .. } in added {
        let has_one = tx
            .workspace_projects(&id)?
            .iter()
            .any(|p| p.owner_id.as_ref() == Some(&member));
        if has_one {
            continue;
        }
        let short = match new.iter().find(|m| m.id == member) {
            Some(joined) => joined.short.clone(),
            None => tx.member(&member)?.map(|m| m.short).unwrap_or_default(),
        };
        let mut failure = None;
        let payload = crate::personal::project_created(&member, &short, |key| {
            tx.project_key_used(key).unwrap_or_else(|e| {
                failure = Some(e);
                false
            })
        });
        if let Some(e) = failure {
            return Err(e);
        }
        decision.events.push(NewEvent {
            workspace_id: Some(id),
            at: now,
            actor: member,
            kind: events::PROJECT_CREATED.into(),
            issue_key: None,
            payload: serde_json::to_value(payload)?,
        });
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
    require_agent(tx, member)?;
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
        require_agent(tx, member)?;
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
        events: leave(tx, who, now, &project, member)?,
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
                require_agent(tx, agent)?;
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
        events.extend(leave(tx, who, now, project, agent)?);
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

/// The agents that can use the project now, besides its owner: every active
/// agent when it is open to all, else the ones it lists.
fn agents_with_access(tx: &mut dyn Tx, project: &Project) -> Result<Vec<MemberId>> {
    Ok(match project.agent_access {
        AgentAccess::Selected => project.agents.clone(),
        AgentAccess::All => tx
            .members()?
            .into_iter()
            .filter(|m| m.kind == Kind::Agent && m.revoked_at.is_none())
            .map(|m| m.id)
            .filter(|id| project.owner_id.as_ref() != Some(id))
            .collect(),
    })
}

/// An agent loses the project: it is told so, what it was assigned there is
/// unassigned and what it claimed is released, so nothing is left in its name.
fn leave(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    member: &str,
) -> Result<Vec<NewEvent>> {
    let payload = ProjectAgent {
        id: project.id.clone(),
        key: Some(project.key.clone()),
        member: member.into(),
    };
    let mut events = vec![who.event(now, events::PROJECT_AGENT_REMOVED, &payload)?];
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
        events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue.key), &update)?);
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
        events.push(who.event_on(now, events::ISSUE_RELEASED, Some(&issue.key), &released)?);
    }
    Ok(events)
}

fn require_agent(tx: &mut dyn Tx, member: &str) -> Result<()> {
    match tx.member(member)? {
        Some(m) if m.revoked_at.is_none() && m.kind == Kind::Agent => Ok(()),
        Some(m) if m.revoked_at.is_none() => Err(Error::Unprocessable(format!(
            "{member} is not an agent: only agents are let in or out"
        ))),
        _ => Err(Error::NotFound(format!("agent {member} not found"))),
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

/// The store as an actor sees it: the personal projects they may not see, and
/// everything in them, are not there.
struct Masked<'a> {
    tx: &'a mut dyn Tx,
    hidden: Hidden,
}

impl Tx for Masked<'_> {
    fn member(&mut self, id: &str) -> Result<Option<Member>> {
        self.tx.member(id)
    }
    fn member_by_email(&mut self, email: &str) -> Result<Option<Member>> {
        self.tx.member_by_email(email)
    }
    fn members(&mut self) -> Result<Vec<Member>> {
        self.tx.members()
    }
    fn workspaces(&mut self) -> Result<Vec<Workspace>> {
        self.tx.workspaces()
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
    fn project_by_key(&mut self, key: &str) -> Result<Option<Project>> {
        Ok(self
            .tx
            .project_by_key(key)?
            .filter(|p| !self.hidden.project(&p.id)))
    }
    fn project_key_used(&mut self, key: &str) -> Result<bool> {
        self.tx.project_key_used(key)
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
    fn epic_issue_keys(&mut self, epic_id: &str) -> Result<Vec<String>> {
        self.tx.epic_issue_keys(epic_id)
    }
    fn label(&mut self, name: &str) -> Result<Option<Label>> {
        self.tx.label(name)
    }
    fn issue(&mut self, key: &str) -> Result<Option<Issue>> {
        Ok(self.tx.issue(key)?.filter(|i| !self.hidden.issue(&i.key)))
    }
    fn comment(&mut self, id: &str) -> Result<Option<Comment>> {
        Ok(self
            .tx
            .comment(id)?
            .filter(|c| !self.hidden.issue(&c.issue_key)))
    }
    fn issue_file(&mut self, id: &str) -> Result<Option<IssueFile>> {
        Ok(self
            .tx
            .issue_file(id)?
            .filter(|a| !self.hidden.issue(&a.issue_key)))
    }
    fn pending_file(&mut self, id: &str) -> Result<Option<PendingFile>> {
        self.tx.pending_file(id)
    }
    fn issue_attachments(&mut self, key: &str) -> Result<Vec<IssueFile>> {
        if self.hidden.issue(key) {
            return Ok(vec![]);
        }
        self.tx.issue_attachments(key)
    }
    fn issue_slice(&mut self, key: &str) -> Result<Option<IssueSlice>> {
        if self.hidden.issue(key) {
            return Ok(None);
        }
        self.tx.issue_slice(key)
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
            .filter(|r| !self.hidden.issue(&r.issue_key)))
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
            .filter(|i| !self.hidden.issue(&i.key))
            .collect())
    }
    fn issue_links(&mut self, key: &str) -> Result<Vec<IssueLink>> {
        if self.hidden.issue(key) {
            return Ok(vec![]);
        }
        self.tx.issue_links(key)
    }
    fn head_seq(&mut self) -> Result<i64> {
        self.tx.head_seq()
    }
    fn notification_settings(&mut self, member_id: &str) -> Result<NotificationSettings> {
        self.tx.notification_settings(member_id)
    }
    fn events_of_kinds_since(&mut self, kinds: &[&str], since: i64) -> Result<Vec<Event>> {
        self.tx.events_of_kinds_since(kinds, since)
    }
    fn hidden_from(&mut self, viewer: &str) -> Result<Hidden> {
        self.tx.hidden_from(viewer)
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
