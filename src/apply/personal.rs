//! Personal projects: every member has one, and only its owner and the agents
//! the owner invited can see it or anything in it.
//!
//! `decide` wraps every command:
//!   1. The command runs against a view of the store in which the projects the
//!      actor may not see do not exist. A hidden issue, epic, request or
//!      project is then refused exactly like a missing one (404).
//!   2. What the command decided is checked: nobody is assigned an issue or
//!      asked a question in a project they cannot see, and a mention of
//!      someone who cannot see the issue is dropped, so it notifies nobody.
//!   3. A member who joined gets their personal project in the same command.

use serde_json::Value;

use super::{decide_command, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, Delta, IssueReleased, IssueSlice, IssueUpdated, MemberJoined, ProjectAgent,
};
use crate::model::{
    Code, CodeKind, Command, Effect, Epic, Event, Issue, IssueLink, Kind, LaneEntry, Member,
    NewEvent, Project, ReleaseReason, Request, Status, SYSTEM_ACTOR,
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

/// Who can see a personal project: its owner and the agents invited to it.
pub(super) fn can_see(project: &Project, member: &str) -> bool {
    project.owner_id.as_deref() == Some(member) || project.agents.iter().any(|a| a == member)
}

/// The project an event of this decision is in, when it is a personal one.
fn personal_project(tx: &mut dyn Tx, event: &NewEvent) -> Result<Option<Project>> {
    match tx.event_scope(event)? {
        Some(id) => tx.project_by_id(&id),
        None => Ok(None),
    }
}

fn check(tx: &mut dyn Tx, decision: &mut Decision) -> Result<()> {
    for event in &mut decision.events {
        let Some(project) = personal_project(tx, event)? else {
            continue;
        };
        let refuse = |what: &str, id: &str| {
            Err(Error::Unprocessable(format!(
                "{what} {id} cannot see the personal project {}",
                project.key
            )))
        };
        match event.kind.as_str() {
            events::ISSUE_CREATED => {
                if let Some(id) = event.payload["assignee_id"].as_str() {
                    if !can_see(&project, id) {
                        return refuse("assignee", id);
                    }
                }
            }
            events::ISSUE_UPDATED => {
                if let Some(id) = event.payload["assignee"]["to"].as_str() {
                    if !can_see(&project, id) {
                        return refuse("assignee", id);
                    }
                }
            }
            events::REQUEST_CREATED => {
                if let Some(id) = event.payload["to"].as_str() {
                    if !can_see(&project, id) {
                        return refuse("the member asked,", id);
                    }
                }
            }
            _ => {}
        }
        if let Some(Value::Array(mentions)) = event.payload.get_mut("mentions") {
            mentions.retain(|m| m.as_str().is_some_and(|id| can_see(&project, id)));
        }
    }
    Ok(())
}

/// The personal project of each member who joined in this decision.
fn welcome(tx: &mut dyn Tx, now: i64, decision: &mut Decision) -> Result<()> {
    let joined: Vec<MemberJoined> = decision
        .events
        .iter()
        .filter(|e| e.kind == events::MEMBER_JOINED)
        .map(|e| serde_json::from_value(e.payload.clone()))
        .collect::<std::result::Result<_, _>>()?;
    for member in joined {
        let mut failure = None;
        let payload = crate::personal::project_created(&member.id, &member.short, |key| {
            tx.project_key_used(key).unwrap_or_else(|e| {
                failure = Some(e);
                false
            })
        });
        if let Some(e) = failure {
            return Err(e);
        }
        decision.events.push(NewEvent {
            at: now,
            actor: member.id,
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
    let project = owned_project(tx, who, project_id, "invite an agent")?;
    match tx.member(member)? {
        Some(m) if m.revoked_at.is_none() && m.kind == Kind::Agent => {}
        Some(m) if m.revoked_at.is_none() => {
            return Err(Error::Unprocessable(format!(
                "{member} is not an agent: only agents are invited"
            )))
        }
        _ => return Err(Error::NotFound(format!("agent {member} not found"))),
    }
    if project.agents.iter().any(|a| a == member) {
        return Ok(Decision::default());
    }
    let payload = ProjectAgent {
        id: project.id,
        member: member.into(),
    };
    Ok(Decision {
        events: vec![who.event(now, events::PROJECT_AGENT_INVITED, &payload)?],
        ..Decision::default()
    })
}

/// The agent leaves: what it was assigned in the project is unassigned and
/// what it claimed is released, so nothing is left in its name.
pub(super) fn remove_agent(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project_id: &str,
    member: &str,
) -> Result<Decision> {
    let project = owned_project(tx, who, project_id, "remove an agent")?;
    if !project.agents.iter().any(|a| a == member) {
        return Ok(Decision::default());
    }
    let payload = ProjectAgent {
        id: project.id.clone(),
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
    Ok(Decision {
        events,
        ..Decision::default()
    })
}

/// A personal project the actor owns, or why not: one they cannot see is
/// missing, one they see but do not own is forbidden.
fn owned_project(tx: &mut dyn Tx, who: &Who, id: &str, what: &str) -> Result<Project> {
    let project = tx
        .project_by_id(id)?
        .ok_or_else(|| Error::NotFound(format!("project {id} not found")))?;
    if project.owner_id.is_none() {
        return Err(Error::Unprocessable(format!(
            "{} is a shared project: only a personal project has invited agents",
            project.key
        )));
    }
    require_owner(who, &project, what)?;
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
    fn label(&mut self, name: &str) -> Result<Option<String>> {
        self.tx.label(name)
    }
    fn issue(&mut self, key: &str) -> Result<Option<Issue>> {
        Ok(self.tx.issue(key)?.filter(|i| !self.hidden.issue(&i.key)))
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
    fn request(&mut self, id: &str) -> Result<Option<Request>> {
        Ok(self
            .tx
            .request(id)?
            .filter(|r| !self.hidden.issue(&r.issue_key)))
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
}
