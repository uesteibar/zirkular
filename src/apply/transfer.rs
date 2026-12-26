//! A project moves to another workspace (law 34): it keeps its id, its key and
//! everything in it, and what cannot follow it is cleared in the same command.

use super::personal::{
    agents_with_access, leave, let_go, member_sees, with_keys_taken, withdrawal,
};
use super::tracker::{delta, named_project};
use super::workspaces::{only_an_owner, owners};
use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, Change, IssueUpdated, LabelCreated, ProjectDeleted, ProjectTransferred, ProjectUpdated,
};
use crate::model::{sorted_labels, Membership, NewEvent, Project};
use crate::store::{IssueFilter, Tx};
use crate::workspace;

/// Why a request to someone who loses the project is closed.
const MOVED: &str = "the project moved to another workspace";

/// The project goes to the workspace `to`, for an owner of both. `clear` adds
/// what cannot come along, and refuses a key that is in the way.
pub(super) fn transfer_project(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &str,
    to: &str,
) -> Result<Decision> {
    who.require_human()?;
    let project = named_project(tx, who, project)?;
    if project.owner_id.is_some() {
        return Err(Error::Unprocessable(
            "a personal project stays in its workspace: only a shared project is transferred"
                .into(),
        ));
    }
    let place = |of: &dyn Fn(&super::Place) -> bool| who.places.iter().find(|p| of(p));
    let from = place(&|p| p.id == project.workspace_id)
        .ok_or_else(|| Error::Internal(format!("{} is in no workspace of theirs", project.id)))?;
    if !from.owner {
        return Err(only_an_owner(&from.name, "transfers its projects"));
    }
    let to = place(&|p| p.slug == to).ok_or_else(|| workspace::unknown(to))?;
    let what = format!("{} ({})", project.key, project.name);
    if to.id == from.id {
        return Err(Error::Conflict(format!("{what} is already in {}", to.name)));
    }
    if !to.owner {
        return Err(only_an_owner(&to.name, "brings a project into it"));
    }
    let payload = ProjectTransferred {
        id: project.id,
        from: from.id.clone(),
        to: to.id.clone(),
    };
    Ok(Decision {
        events: vec![who.event(now, events::PROJECT_TRANSFERRED, &payload)?],
        ..Decision::default()
    })
}

/// Clear, before a project moves in this decision, what cannot come along:
/// whatever is in the name of someone who does not see it where it goes, and
/// labels that are not there; and what is in its way, its key. It reads the
/// store as it is: the actor may share no workspace with some of the people it
/// clears, and sees no personal project of an agent.
pub(super) fn clear(tx: &mut dyn Tx, who: &Who, now: i64, decision: &mut Decision) -> Result<()> {
    let Some(at) = (decision.events.iter()).position(|e| e.kind == events::PROJECT_TRANSFERRED)
    else {
        return Ok(());
    };
    let moved: ProjectTransferred = serde_json::from_value(decision.events[at].payload.clone())?;
    let project = super::tracker::find_project(tx, &moved.id)?;
    let there = Project {
        workspace_id: moved.to,
        ..project.clone()
    };
    let mut cleared = make_way(tx, who, now, &there)?;
    cleared.extend(without_outsiders(tx, who, now, &project, &there)?);
    cleared.extend(withdrawn(tx, who, now, &there)?);
    cleared.extend(relabelled(tx, who, now, &there)?);
    decision.events.splice(at..at, cleared);
    Ok(())
}

/// A key that is, or was, another project's where this one goes keeps it out
/// (law 11), unless that is a personal project that never had an issue: it
/// takes another key, or has none to give up when the server deleted it.
fn make_way(tx: &mut dyn Tx, who: &Who, now: i64, there: &Project) -> Result<Vec<NewEvent>> {
    let (to, key) = (&there.workspace_id, &there.key);
    let mut empty = vec![];
    let (mut filled, mut other) = (false, false);
    for id in tx.projects_ever_keyed(to, key)? {
        if id == there.id {
            continue;
        }
        match tx.project_by_id(&id)? {
            Some(Project {
                owner_id: Some(owner),
                workspace_id,
                next_number,
                ..
            }) if workspace_id == *to => match next_number {
                1 => empty.push((id, owner)),
                _ => filled = true,
            },
            None if deleted_unused(tx, &id)? => {}
            _ => other = true,
        }
    }
    if filled || other {
        let place = who.places.iter().find(|p| p.id == *to);
        let to = place.map_or(to.as_str(), |p| p.name.as_str());
        let what = format!("{key} ({})", there.name);
        return Err(Error::Conflict(if filled {
            format!(
                "{what} cannot go to {to}: a member's personal project there already has issues \
                 with the key {key}, and a project keeps its key"
            )
        } else {
            format!(
                "{to} has, or had, another project with the key {key}, and a workspace never \
                 uses a key twice: {what} cannot go there, because a project keeps its key"
            )
        }));
    }
    let mut events = vec![];
    for (id, owner) in empty {
        let short = tx.member(&owner)?.map(|m| m.short).unwrap_or_default();
        let owners = owners(tx, to)?;
        let free = with_keys_taken(tx, to, &owners, |taken| {
            crate::personal::project_key(&short, taken)
        })?;
        let update = ProjectUpdated {
            id,
            name: None,
            icon: None,
            key: Some(Change {
                from: key.clone(),
                to: free,
            }),
        };
        let updated = who.event(now, events::PROJECT_UPDATED, &update)?;
        events.push(updated.in_workspace(to));
    }
    Ok(events)
}

/// Whether `id` is an agent's personal project that the server deleted before
/// it ever had an issue, so its key named none (law 15).
fn deleted_unused(tx: &mut dyn Tx, id: &str) -> Result<bool> {
    for event in tx.events_of_kinds_since(&[events::PROJECT_DELETED], 0)? {
        let deleted: ProjectDeleted = serde_json::from_value(event.payload)?;
        if deleted.id == id {
            return Ok(deleted.never_used);
        }
    }
    Ok(false)
}

/// Agents that lose the project are told so; what they or anyone else who
/// loses it was assigned or had claimed is free.
fn without_outsiders(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    there: &Project,
) -> Result<Vec<NewEvent>> {
    let agents = agents_with_access(tx, project)?;
    let mut events = vec![];
    for Membership { member_id: id, .. } in tx.memberships(&project.workspace_id)? {
        if member_sees(tx, there, &id)? {
            continue;
        }
        events.extend(if agents.contains(&id) {
            leave(tx, who, now, project, &id, MOVED)?
        } else {
            let_go(tx, who, now, project, &id, MOVED)?
        });
    }
    Ok(events)
}

/// The open requests to people who lose the project are closed. Those whose
/// asker loses it too are closed already, by `let_go`.
fn withdrawn(tx: &mut dyn Tx, who: &Who, now: i64, there: &Project) -> Result<Vec<NewEvent>> {
    let mut events = vec![];
    for request in tx.pending_requests(&there.id)? {
        if member_sees(tx, there, &request.to)? || !member_sees(tx, there, &request.from)? {
            continue;
        }
        events.push(withdrawal(who, now, &request.issue_id, request.id, MOVED)?);
    }
    Ok(events)
}

/// The labels in use are found by name where the project goes: a missing one
/// is made there, and an issue takes the spelling the label has there.
fn relabelled(tx: &mut dyn Tx, who: &Who, now: i64, there: &Project) -> Result<Vec<NewEvent>> {
    let issues = tx.issues_where(&IssueFilter {
        project_id: Some(there.id.clone()),
        ..IssueFilter::default()
    })?;
    let recurrences = tx.recurrences_of(&there.id)?;
    let used = issues.iter().flat_map(|i| i.labels.clone());
    let used = used.chain(recurrences.into_iter().flat_map(|r| r.template.labels));
    let mut events = missing_labels(tx, who, now, there, used.collect())?;
    for issue in issues {
        let update = IssueUpdated {
            labels: delta(&issue.labels, spelled(tx, there, &issue.labels)?),
            ..IssueUpdated::default()
        };
        if !update.is_empty() {
            events.push(who.event_on(now, events::ISSUE_UPDATED, Some(&issue.id()), &update)?);
        }
    }
    Ok(events)
}

/// The labels of `names` that the workspace of `project` does not have, made there.
pub(super) fn missing_labels(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    project: &Project,
    names: Vec<String>,
) -> Result<Vec<NewEvent>> {
    let mut events = vec![];
    for name in sorted_labels(names) {
        if tx.label(&project.workspace_id, &name)?.is_none() {
            let created = who.event(now, events::LABEL_CREATED, &LabelCreated { name })?;
            events.push(created.in_workspace(&project.workspace_id));
        }
    }
    Ok(events)
}

/// Labels as the workspace of `project` spells them.
pub(super) fn spelled(
    tx: &mut dyn Tx,
    project: &Project,
    labels: &[String],
) -> Result<Vec<String>> {
    let mut there = vec![];
    for name in labels {
        let stored = tx.label(&project.workspace_id, name)?;
        there.push(stored.map_or_else(|| name.clone(), |label| label.name));
    }
    Ok(there)
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use crate::apply::fixtures::{hashed, payload_id, ByKey, Team, T0};
    use crate::error::Result;
    use crate::events;
    use crate::model::{
        Actor, AgentAccess, CodeKind, Command, Event, IssueDraft, Project, RecurrenceDraft,
        Request, RequestState, WorkspaceRole,
    };
    use crate::store::{RequestFilter, Store, Viewer};

    const HOME: &str = "home";

    fn member(id: &str) -> Actor {
        Actor::Member(id.into())
    }

    /// Ana's second workspace, "Home".
    fn home(team: &Team) -> String {
        let command = Command::CreateWorkspace {
            name: "Home".into(),
            slug: HOME.into(),
        };
        payload_id(&team.run(&team.human(), command, T0).unwrap()[0])
    }

    /// `who` comes in to "Home" too, with a code of Ana's.
    fn bring(team: &Team, who: &str, kind: CodeKind) {
        let code_hash = hashed(who);
        let command = match kind {
            CodeKind::Invite => Command::CreateInvite {
                code_hash: code_hash.clone(),
            },
            _ => Command::CreateConnectCode {
                code_hash: code_hash.clone(),
            },
        };
        team.run_in(&team.human(), HOME, command, T0).unwrap();
        let join = Command::JoinWorkspace { kind, code_hash };
        team.run(&member(who), join, T0).unwrap();
    }

    fn in_first(team: &Team, actor: &Actor, command: Command) -> Vec<Event> {
        team.run_in(actor, "zirkular", command, T0).unwrap()
    }

    fn issue(team: &Team, title: &str, assignee: Option<&str>, labels: &[&str]) -> String {
        let draft = IssueDraft {
            project_id: team.project().id,
            title: title.into(),
            assignee_id: assignee.map(str::to_string),
            labels: labels.iter().map(|l| l.to_string()).collect(),
            ..IssueDraft::default()
        };
        let written = in_first(team, &team.human(), Command::CreateIssue(draft));
        written[0].issue_key.clone().unwrap()
    }

    fn claim(team: &Team, by: &str, key: &str) {
        let command = Command::ClaimIssue {
            key: key.into(),
            session: "s1".into(),
            label: None,
            url: None,
            ttl_secs: None,
        };
        in_first(team, &member(by), command);
    }

    fn ask(team: &Team, by: &str, to: &str) -> String {
        let command = Command::CreateRequest {
            issue_key: team.issue.clone(),
            to: to.into(),
            title: "Which one?".into(),
            app: None,
            blocks: serde_json::from_value(json!([
                { "type": "approval", "id": "ok" }
            ]))
            .unwrap(),
        };
        payload_id(&in_first(team, &member(by), command)[0])
    }

    fn label(team: &Team, workspace: &str, name: &str) {
        let command = Command::CreateLabel { name: name.into() };
        team.run_in(&team.human(), workspace, command, T0).unwrap();
    }

    fn transfer(team: &Team, project: &str, to: &str) -> Result<Vec<Event>> {
        let command = Command::TransferProject {
            project: project.into(),
            to: to.into(),
        };
        team.run_in(&team.human(), "zirkular", command, T0 + 1)
    }

    fn kinds(written: &[Event]) -> Vec<&str> {
        written.iter().map(|e| e.kind.as_str()).collect()
    }

    fn request(team: &Team, id: &str) -> Request {
        let all = team.store.requests(&RequestFilter::default()).unwrap();
        all.into_iter().find(|r| r.id == id).unwrap()
    }

    fn found(team: &Team, project: &Project) -> Project {
        team.store.project_by_id(&project.id).unwrap().unwrap()
    }

    #[test]
    fn a_project_goes_to_another_workspace_with_everything_in_it() {
        let team = Team::new();
        let (project, home) = (team.project(), home(&team));
        let before = team.store.id_of(&team.issue);

        let written = transfer(&team, "TST", HOME).unwrap();

        let last = written.last().unwrap();
        assert_eq!(last.kind, events::PROJECT_TRANSFERRED);
        assert_eq!(
            last.payload,
            json!({ "id": project.id, "from": project.workspace_id, "to": home })
        );
        let moved = Project {
            workspace_id: home.clone(),
            ..project.clone()
        };
        assert_eq!(found(&team, &project), moved);
        assert_eq!(
            team.store.project_by_key(&home, "TST").unwrap(),
            Some(moved)
        );
        let kept = team.store.issue(&before).unwrap().unwrap();
        assert_eq!(
            (kept.title.as_str(), kept.key),
            ("First", team.issue.clone())
        );
    }

    #[test]
    fn whoever_is_not_in_the_other_workspace_leaves_nothing_in_their_name() {
        let team = Team::new();
        home(&team);
        bring(&team, &team.scout, CodeKind::Connect);
        let to_bo = issue(&team, "Bo's", Some(&team.bo), &[]);
        let to_ana = issue(&team, "Ana's", Some(&team.ana), &[]);
        let to_scout = issue(&team, "Scout's", Some(&team.scout), &[]);
        claim(&team, &team.bot, &team.issue);
        claim(&team, &team.scout, &to_scout);
        let asked_bo = ask(&team, &team.bot, &team.bo);
        let asked_ana = ask(&team, &team.bot, &team.ana);
        let project = team.project();
        let id_of = |key: &str| crate::model::IssueId::new(&project.id, key);

        let written = transfer(&team, &project.id, HOME).unwrap();

        assert_eq!(
            kinds(&written),
            [
                events::ISSUE_UPDATED,
                events::PROJECT_AGENT_REMOVED,
                events::ISSUE_RELEASED,
                events::REQUEST_RESOLVED,
                events::REQUEST_RESOLVED,
                events::PROJECT_TRANSFERRED
            ]
        );
        assert!(written.iter().all(|e| e.actor == team.ana));
        assert_eq!(written[1].payload["member"], team.bot.as_str());
        let now = |key: &str| team.store.issue(&id_of(key)).unwrap().unwrap();
        assert_eq!(now(&to_bo).assignee_id, None);
        assert_eq!(now(&to_ana).assignee_id, Some(team.ana.clone()));
        assert_eq!(now(&to_scout).assignee_id, Some(team.scout.clone()));
        assert!(now(&team.issue).claim.is_none());
        assert_eq!(now(&to_scout).claim.unwrap().member, team.scout);
        let withdrawn = request(&team, &asked_bo);
        assert_eq!(withdrawn.state, RequestState::Withdrawn);
        let withdrawal = withdrawn.withdrawal.unwrap();
        assert_eq!(withdrawal.by, team.ana);
        assert_eq!(
            withdrawal.reason.as_deref(),
            Some("the project moved to another workspace")
        );
        // Ana could still answer, but Bot would never read it.
        assert_eq!(request(&team, &asked_ana).state, RequestState::Withdrawn);
    }

    #[test]
    fn a_project_of_chosen_agents_keeps_those_who_are_in_the_other_workspace() {
        let team = Team::new();
        home(&team);
        bring(&team, &team.scout, CodeKind::Connect);
        let project = team.project();
        let choose = Command::SetProjectAgentAccess {
            project_id: project.id.clone(),
            access: AgentAccess::Selected,
            agents: vec![team.bot.clone(), team.scout.clone()],
        };
        in_first(&team, &team.human(), choose);

        transfer(&team, "TST", HOME).unwrap();

        let moved = found(&team, &project);
        assert_eq!(moved.agent_access, AgentAccess::Selected);
        assert_eq!(moved.agents, std::slice::from_ref(&team.scout));
    }

    #[test]
    fn labels_are_those_of_the_same_name_in_the_other_workspace() {
        let team = Team::new();
        let home = home(&team);
        for name in ["Bug", "docs", "later", "unused"] {
            label(&team, "zirkular", name);
        }
        label(&team, HOME, "bug");
        let key = issue(&team, "Broken", None, &["Bug", "docs"]);
        let project = team.project();
        let recurrence = Command::CreateRecurrence(RecurrenceDraft {
            project_id: project.id.clone(),
            text: "every day at 9".into(),
            title: Some("Tidy".into()),
            labels: Some(vec!["later".into()]),
            ..RecurrenceDraft::default()
        });
        in_first(&team, &team.human(), recurrence);

        let written = transfer(&team, "TST", HOME).unwrap();

        let created = written.iter().filter(|e| e.kind == events::LABEL_CREATED);
        let created: Vec<_> = created
            .map(|e| (e.payload["name"].as_str().unwrap(), e.workspace_id.as_ref()))
            .collect();
        assert_eq!(created, [("docs", Some(&home)), ("later", Some(&home))]);
        let id = crate::model::IssueId::new(&project.id, &key);
        assert_eq!(
            team.store.issue(&id).unwrap().unwrap().labels,
            ["bug", "docs"]
        );
        let there = team.store.labels().unwrap();
        let there = there.iter().filter(|l| l.workspace_id == home);
        let mut there: Vec<_> = there.map(|l| l.name.as_str()).collect();
        there.sort_unstable();
        assert_eq!(there, ["bug", "docs", "later"]);
    }

    #[test]
    fn only_an_owner_of_both_workspaces_transfers_a_shared_project() {
        let team = Team::new();
        let home = home(&team);
        bring(&team, &team.bo, CodeKind::Invite);
        bring(&team, &team.bot, CodeKind::Connect);
        let personal = team.store.projects().unwrap().into_iter();
        let personal = personal.filter(|p| p.owner_id.as_ref() == Some(&team.ana));
        let personal = personal.min_by_key(|p| p.workspace_id == home).unwrap();
        let ana = team.human();
        let role = |slug: &str, role| {
            let command = Command::SetWorkspaceRole {
                member: team.bo.clone(),
                role,
            };
            team.run_in(&ana, slug, command, T0).unwrap();
        };
        let refused = |by: &Actor, project: &str, to: &str| {
            let command = Command::TransferProject {
                project: project.into(),
                to: to.into(),
            };
            let error = team.run_in(by, "zirkular", command, T0).unwrap_err();
            (error.code(), error.message())
        };

        let bo = member(&team.bo);
        let says = |code: &'static str, text: &str| (code, text.to_string());
        assert_eq!(refused(&team.agent(), "TST", HOME).0, "human_only");
        assert_eq!(
            refused(&bo, "TST", HOME),
            says(
                "forbidden",
                "only an owner of Zirkular transfers its projects"
            )
        );
        role("zirkular", WorkspaceRole::Owner);
        assert_eq!(
            refused(&bo, "TST", HOME),
            says(
                "forbidden",
                "only an owner of Home brings a project into it"
            )
        );
        assert_eq!(
            refused(&ana, "NOPE", HOME),
            says("not_found", "project NOPE not found")
        );
        assert_eq!(
            refused(&ana, "TST", "elsewhere"),
            says("not_found", "workspace elsewhere not found")
        );
        assert_eq!(
            refused(&ana, "TST", "zirkular"),
            says("conflict", "TST (Test) is already in Zirkular")
        );
        assert_eq!(
            refused(&ana, &personal.key, HOME),
            says(
                "unprocessable",
                "a personal project stays in its workspace: only a shared project is transferred"
            )
        );
    }

    #[test]
    fn a_key_the_other_workspace_ever_used_keeps_the_project_out() {
        let team = Team::new();
        home(&team);
        let project = |key: &str| Command::CreateProject {
            key: key.into(),
            name: "Other".into(),
        };
        let theirs = team
            .run_in(&team.human(), HOME, project("TST"), T0)
            .unwrap();
        let says = "Home has, or had, another project with the key TST, and a workspace never \
                    uses a key twice: TST (Test) cannot go there, because a project keeps its key";
        let refused = transfer(&team, "TST", HOME).unwrap_err();
        assert_eq!(
            (refused.code(), refused.message().as_str()),
            ("conflict", says)
        );
        let delete = Command::DeleteProject {
            id: payload_id(&theirs[0]),
        };
        team.run_in(&team.human(), HOME, delete, T0).unwrap();
        assert_eq!(transfer(&team, "TST", HOME).unwrap_err().code(), "conflict");
    }

    #[test]
    fn a_key_stays_used_where_the_project_was_and_only_that_project_takes_it_back() {
        let team = Team::new();
        home(&team);
        let project = team.project();
        transfer(&team, "TST", HOME).unwrap();
        let create = |slug: &str| {
            let command = Command::CreateProject {
                key: "TST".into(),
                name: "Other".into(),
            };
            team.run_in(&team.human(), slug, command, T0).unwrap_err()
        };
        assert_eq!(create("zirkular").message(), "project key TST is taken");
        assert_eq!(create(HOME).message(), "project key TST is taken");

        let back = Command::TransferProject {
            project: "TST".into(),
            to: "zirkular".into(),
        };
        team.run_in(&team.human(), HOME, back, T0 + 2).unwrap();
        assert_eq!(found(&team, &project), project);
    }

    /// Cy, a human who is in "Home" alone.
    fn only_there(team: &Team) -> String {
        let code_hash = hashed("cy");
        let command = Command::CreateInvite {
            code_hash: code_hash.clone(),
        };
        team.run_in(&team.human(), HOME, command, T0).unwrap();
        let command = Command::AcceptInvite {
            code_hash,
            name: "Cy Park".into(),
            email: "cy@example.com".into(),
            password_hash: "hash".into(),
        };
        payload_id(&team.run(&Actor::System, command, T0).unwrap()[0])
    }

    fn comment(team: &Team, by: &str) {
        let command = Command::CreateComment {
            idempotency_key: None,
            issue_key: team.issue.clone(),
            body: "Seen".into(),
            reply_to: None,
            attachments: vec![],
        };
        in_first(team, &member(by), command);
    }

    /// The kind and workspace of what a member's stream has about a project.
    fn stream(team: &Team, viewer: Viewer, project: &Project) -> Vec<(String, String)> {
        let (events, _) = team.store.events_after_in(viewer, 0, 500).unwrap();
        let about = events.into_iter().filter(|e| {
            let of_issue = e.issue.as_ref().map(|i| i.project() == project.id);
            of_issue.unwrap_or(e.payload["id"] == project.id.as_str())
        });
        about
            .map(|e| (e.kind, e.workspace_id.unwrap_or_default()))
            .collect()
    }

    #[test]
    fn where_a_project_is_now_decides_who_reads_it_and_its_history() {
        let team = Team::new();
        let home = home(&team);
        let cy = only_there(&team);
        comment(&team, &team.bo);
        let project = team.project();
        let before = stream(&team, Viewer::everywhere(&team.bo), &project);
        assert_eq!(stream(&team, Viewer::everywhere(&cy), &project), []);

        transfer(&team, "TST", HOME).unwrap();

        let theirs = stream(&team, Viewer::everywhere(&cy), &project);
        let mut all: Vec<_> = before
            .into_iter()
            .map(|(kind, _)| (kind, home.clone()))
            .collect();
        for _agent in [&team.bot, &team.scout] {
            all.push((events::PROJECT_AGENT_REMOVED.into(), home.clone()));
        }
        all.push((events::PROJECT_TRANSFERRED.into(), home.clone()));
        assert_eq!(theirs, all);
        let sees = |member: &str| {
            let there = team.store.snapshot_for(member).unwrap();
            let project = there.projects.iter().any(|p| p.id == project.id);
            (project, there.issues.len(), there.comments.len())
        };
        assert_eq!(sees(&cy), (true, 1, 1));
        assert_eq!(sees(&team.ana), (true, 1, 1));
        assert_eq!(sees(&team.bo), (false, 0, 0));
        assert_eq!(sees(&team.bot), (false, 0, 0));
    }

    #[test]
    fn who_loses_a_project_is_told_so_and_not_where_it_went() {
        let team = Team::new();
        home(&team);
        let project = team.project();
        let from = project.workspace_id.clone();

        transfer(&team, "TST", HOME).unwrap();

        let told = |member: &str| stream(&team, Viewer::everywhere(member), &project);
        let gone = (events::PROJECT_TRANSFERRED.to_string(), from.clone());
        let out = (events::PROJECT_AGENT_REMOVED.to_string(), from.clone());
        assert_eq!(told(&team.bo), std::slice::from_ref(&gone));
        assert_eq!(told(&team.bot), std::slice::from_ref(&out));
        let narrowed = Viewer {
            member: &team.ana,
            workspace: Some(&from),
        };
        assert_eq!(stream(&team, narrowed, &project), [gone]);
        let feed = team.store.feed(&team.bot, 0, 100).unwrap().events;
        let last = feed.last().unwrap();
        assert_eq!(
            (last.kind.clone(), last.workspace_id.clone()),
            (out.0, Some(from))
        );
    }

    #[test]
    fn the_people_of_its_history_come_along_as_gone_and_without_their_email() {
        let team = Team::new();
        home(&team);
        let cy = only_there(&team);
        comment(&team, &team.bo);
        let known = |id: &str| {
            let all = team.store.members_in(Viewer::everywhere(&cy)).unwrap();
            all.into_iter().find(|m| m.id == id)
        };
        assert_eq!(known(&team.bo), None);

        transfer(&team, "TST", HOME).unwrap();

        let bo = known(&team.bo).unwrap();
        assert_eq!(bo.name, "Bo Lee");
        assert_eq!((bo.email, bo.revoked_at), (None, Some(T0 + 1)));
        assert!(!team.store.hidden_from(&cy).unwrap().member(&team.bo));
        // How Bo joined is not part of the project.
        let joined = team.store.events_after_for(&cy, 0, 500).unwrap().0;
        assert!(joined.iter().all(|e| e.payload["id"] != team.bo.as_str()));
        // To those who still share a workspace with Bo, nothing changed.
        let ana = team
            .store
            .members_in(Viewer::everywhere(&team.ana))
            .unwrap();
        let bo = ana.into_iter().find(|m| m.id == team.bo).unwrap();
        assert_eq!(
            (bo.email.as_deref(), bo.revoked_at),
            (Some("bo@example.com"), None)
        );
    }

    #[test]
    fn a_request_is_closed_once_when_who_asked_and_who_is_asked_both_lose_the_project() {
        let team = Team::new();
        home(&team);
        let asked = ask(&team, &team.bot, &team.bo);

        let written = transfer(&team, "TST", HOME).unwrap();

        let closed: Vec<_> = (written.iter())
            .filter(|e| e.kind == events::REQUEST_RESOLVED)
            .map(|e| (payload_id(e), e.payload["reason"].clone()))
            .collect();
        assert_eq!(closed, [(asked, json!(super::MOVED))]);
    }

    #[test]
    fn a_question_to_oneself_is_closed_once_by_the_transfer() {
        let team = Team::new();
        home(&team);
        let asked = ask(&team, &team.bo, &team.bo);

        let written = transfer(&team, "TST", HOME).unwrap();

        let closed: Vec<_> = (written.iter())
            .filter(|e| e.kind == events::REQUEST_RESOLVED)
            .map(|e| (payload_id(e), e.payload["reason"].clone()))
            .collect();
        assert_eq!(closed, [(asked, json!(super::MOVED))]);
    }

    #[test]
    fn whoever_asked_hears_that_the_transfer_closed_the_request() {
        let team = Team::new();
        home(&team);
        bring(&team, &team.bot, CodeKind::Connect);
        let asked = ask(&team, &team.bot, &team.bo);

        transfer(&team, "TST", HOME).unwrap();

        let feed = team.store.feed(&team.bot, 0, 100).unwrap().events;
        let heard: Vec<_> = feed
            .iter()
            .filter(|e| e.kind == events::REQUEST_RESOLVED)
            .map(payload_id)
            .collect();
        assert_eq!(heard, [asked]);
    }

    #[test]
    fn an_issue_deleted_before_the_transfer_is_restored_with_its_labels() {
        let team = Team::new();
        let home = home(&team);
        for name in ["Bug", "docs"] {
            label(&team, "zirkular", name);
        }
        label(&team, HOME, "bug");
        let key = issue(&team, "Broken", None, &["Bug", "docs"]);
        let id = crate::model::IssueId::new(&team.project().id, &key);
        in_first(
            &team,
            &team.human(),
            Command::DeleteIssue { key: key.clone() },
        );
        transfer(&team, "TST", HOME).unwrap();

        let restore = Command::RestoreIssue { key };
        let written = team.run_in(&team.human(), HOME, restore, T0 + 2).unwrap();

        assert_eq!(
            kinds(&written),
            [events::LABEL_CREATED, events::ISSUE_RESTORED]
        );
        assert_eq!(written[0].payload["name"], "docs");
        assert_eq!(written[0].workspace_id, Some(home));
        let back = team.store.issue(&id).unwrap().unwrap();
        assert_eq!(back.labels, ["bug", "docs"]);
    }

    const ACME: &str = "acme";
    const KEY: &str = "ACME";

    /// Ana's shared project ACME, in "Zirkular".
    fn shared_acme(team: &Team) -> String {
        let command = Command::CreateProject {
            key: KEY.into(),
            name: "Acme".into(),
        };
        payload_id(&in_first(team, &team.human(), command)[0])
    }

    /// Ana's second workspace, "Acme".
    fn acme_workspace(team: &Team) -> String {
        let command = Command::CreateWorkspace {
            name: "Acme".into(),
            slug: ACME.into(),
        };
        payload_id(&team.run(&team.human(), command, T0).unwrap()[0])
    }

    /// The human "Acme Ode" signs up into "Acme".
    fn acme_person(team: &Team) -> String {
        let command = Command::JoinHuman {
            name: "Acme Ode".into(),
            email: "acme@example.com".into(),
            role: None,
            password_hash: "hash".into(),
        };
        let written = team.run_in(&Actor::System, ACME, command, T0);
        payload_id(&written.unwrap()[0])
    }

    fn personal(team: &Team, workspace: &str, member: &str) -> Project {
        let all = team.store.projects().unwrap().into_iter();
        let mut theirs =
            all.filter(|p| p.workspace_id == workspace && p.owner_id.as_deref() == Some(member));
        theirs.next().unwrap()
    }

    fn keyed(team: &Team, workspace: &str, key: &str) -> Option<String> {
        let found = team.store.project_by_key(workspace, key).unwrap();
        found.map(|p| p.id)
    }

    /// As in a log written before a new personal project stepped aside: the
    /// person's has the key the shared project has in "Zirkular".
    fn in_the_way(team: &Team) -> (String, String, String) {
        let workspace = acme_workspace(team);
        let person = acme_person(team);
        (shared_acme(team), workspace, person)
    }

    #[test]
    fn an_empty_personal_project_gives_its_key_to_the_project_transferred_in() {
        let team = Team::new();
        let (shared, acme, person) = in_the_way(&team);
        let holder = personal(&team, &acme, &person);
        assert_eq!(holder.key, KEY);

        let written = transfer(&team, KEY, ACME).unwrap();

        // Forge and Scout are not in "Acme": they are taken out, as ever.
        assert_eq!(
            kinds(&written),
            [
                events::PROJECT_UPDATED,
                events::PROJECT_AGENT_REMOVED,
                events::PROJECT_AGENT_REMOVED,
                events::PROJECT_TRANSFERRED
            ]
        );
        assert_eq!(
            written[0].payload,
            json!({ "id": holder.id, "key": { "from": "ACME", "to": "ACME2" } })
        );
        assert_eq!(keyed(&team, &acme, "ACME"), Some(shared.clone()));
        assert_eq!(keyed(&team, &acme, "ACME2"), Some(holder.id.clone()));
        let projects = team.store.projects().unwrap();
        team.store.rebuild_projections().unwrap();
        assert_eq!(team.store.projects().unwrap(), projects);
    }

    #[test]
    fn a_project_that_gave_its_key_up_and_the_one_that_took_it_keep_their_new_keys() {
        let team = Team::new();
        let (shared, acme, _) = in_the_way(&team);
        transfer(&team, KEY, ACME).unwrap();

        let back = Command::TransferProject {
            project: shared.clone(),
            to: "zirkular".into(),
        };
        team.run_in(&team.human(), ACME, back, T0 + 2).unwrap();
        let again = transfer(&team, &shared, ACME).unwrap();

        assert!(!kinds(&again).contains(&events::PROJECT_UPDATED));
        assert_eq!(keyed(&team, &acme, KEY), Some(shared));
        for key in [KEY, "ACME2"] {
            let command = Command::CreateProject {
                key: key.into(),
                name: "Other".into(),
            };
            let taken = team.run_in(&team.human(), ACME, command, T0).unwrap_err();
            assert_eq!(taken.message(), format!("project key {key} is taken"));
        }
    }

    #[test]
    fn a_personal_project_that_had_an_issue_keeps_its_key_and_the_refusal_says_so() {
        let team = Team::new();
        let (_, acme, person) = in_the_way(&team);
        let holder = personal(&team, &acme, &person);
        let draft = IssueDraft {
            project_id: holder.id.clone(),
            title: "Mine".into(),
            ..IssueDraft::default()
        };
        let filed = team.run_in(&member(&person), ACME, Command::CreateIssue(draft), T0);
        let delete = Command::DeleteIssue {
            key: filed.unwrap()[0].issue_key.clone().unwrap(),
        };
        team.run_in(&member(&person), ACME, delete, T0).unwrap();
        let head = team.store.head_seq().unwrap();

        let refused = transfer(&team, KEY, ACME).unwrap_err();

        assert_eq!(
            (refused.code(), refused.message().as_str()),
            (
                "conflict",
                "ACME (Acme) cannot go to Acme: a member's personal project there already \
                 has issues with the key ACME, and a project keeps its key"
            )
        );
        assert_eq!(team.store.head_seq().unwrap(), head);
    }

    /// Ana's shared project ACME, and "Acme", where an agent once had a
    /// personal project with that key, which the next start deletes. With
    /// `filed`, the agent had an issue in it and moved it out first.
    fn where_an_agent_project_was(filed: bool) -> (Team, String, String) {
        let team = Team::new();
        let acme = acme_workspace(&team);
        let command = Command::JoinAgent {
            name: "Acme PDE".into(),
            avatar: "orbit".into(),
            avatar_image: None,
        };
        let agent = payload_id(&team.run_in(&team.human(), ACME, command, T0).unwrap()[0]);
        let theirs = team.personal_from_before(&agent, &acme);
        if filed {
            let command = Command::CreateProject {
                key: "OUT".into(),
                name: "Out".into(),
            };
            let out = payload_id(&team.run_in(&team.human(), ACME, command, T0).unwrap()[0]);
            let draft = IssueDraft {
                project_id: theirs,
                title: "Mine".into(),
                ..IssueDraft::default()
            };
            let filed = team.run_in(&member(&agent), ACME, Command::CreateIssue(draft), T0);
            let command = Command::MoveToProject {
                key: filed.unwrap()[0].issue_key.clone().unwrap(),
                project: out,
            };
            team.run_in(&member(&agent), ACME, command, T0).unwrap();
        }
        let shared = shared_acme(&team);
        (team.restart(), acme, shared)
    }

    #[test]
    fn an_agent_project_the_server_deleted_unused_keeps_no_project_out() {
        let (team, acme, shared) = where_an_agent_project_was(false);

        let written = transfer(&team, KEY, ACME).unwrap();

        assert!(!kinds(&written).contains(&events::PROJECT_UPDATED));
        assert_eq!(keyed(&team, &acme, KEY), Some(shared));
    }

    #[test]
    fn one_that_had_an_issue_keeps_its_key_after_it_is_deleted() {
        let (team, _, _) = where_an_agent_project_was(true);

        let refused = transfer(&team, KEY, ACME).unwrap_err();

        assert_eq!(refused.code(), "conflict");
        assert!(refused.message().contains("never uses a key twice"));
    }

    #[test]
    fn a_new_personal_project_leaves_the_key_of_a_project_that_could_come() {
        let team = Team::new();
        shared_acme(&team);
        let acme = acme_workspace(&team);

        let person = acme_person(&team);

        assert_eq!(personal(&team, &acme, &person).key, "ACME2");
        let written = transfer(&team, KEY, ACME).unwrap();
        assert!(!kinds(&written).contains(&events::PROJECT_UPDATED));
    }

    #[test]
    fn so_does_the_owners_own_in_a_workspace_they_just_made() {
        let team = Team::new();
        // Bo's workspace has a shared ANA from before Ana came to own it too.
        let bo = member(&team.bo);
        let command = Command::CreateWorkspace {
            name: "Home".into(),
            slug: HOME.into(),
        };
        team.run(&bo, command, T0).unwrap();
        let command = Command::CreateProject {
            key: "ANA".into(),
            name: "Shared".into(),
        };
        team.run_in(&bo, HOME, command, T0).unwrap();
        let code_hash = hashed("ana");
        let command = Command::CreateInvite {
            code_hash: code_hash.clone(),
        };
        team.run_in(&bo, HOME, command, T0).unwrap();
        let kind = CodeKind::Invite;
        let join = Command::JoinWorkspace { kind, code_hash };
        team.run(&team.human(), join, T0).unwrap();
        let promote = Command::SetWorkspaceRole {
            member: team.ana.clone(),
            role: WorkspaceRole::Owner,
        };
        team.run_in(&bo, HOME, promote, T0).unwrap();

        let acme = acme_workspace(&team);

        assert_eq!(personal(&team, &acme, &team.ana).key, "ANA2");
    }

    #[test]
    fn a_workspace_whose_projects_could_never_come_takes_no_key() {
        let team = Team::new();
        shared_acme(&team);
        let command = Command::CreateWorkspace {
            name: "Acme".into(),
            slug: ACME.into(),
        };
        let written = team.run(&member(&team.bo), command, T0).unwrap();
        let acme = payload_id(&written[0]);
        let person = acme_person(&team);

        assert_eq!(personal(&team, &acme, &person).key, KEY);
    }
}
