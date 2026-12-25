//! Agents have no personal project (law 15). Those made before that are
//! deleted here, when the database is opened.

use rusqlite::{params, Connection};

use super::{append_event, project};
use crate::error::Result;
use crate::events::{self, ProjectDeleted};
use crate::model::{Kind, NewEvent, SYSTEM_ACTOR};

/// An agent's personal project, and whether anything is in it.
struct AgentProject {
    id: String,
    key: String,
    name: String,
    owner: String,
    workspace_id: String,
    next_number: i64,
    holds_work: bool,
}

/// Delete each agent's personal project that holds no issue or recurrence,
/// its epics with it (only a human could delete those, and none sees them):
/// with an event, so the log replays to the same, and with nothing to restore
/// it from, so it does not come back. One that holds work is kept and named to
/// the operator. A project in no workspace waits for one.
pub fn delete_empty(conn: &Connection, now: i64) -> Result<()> {
    for found in agent_projects(conn)? {
        let AgentProject {
            id,
            key,
            name,
            owner,
            workspace_id,
            ..
        } = found;
        if found.holds_work {
            tracing::warn!(
                "agent {owner} has a personal project {key} ({id}) with work in it in workspace \
                 {workspace_id}, where no human sees it: it is deleted at a start after the agent \
                 moved the work out"
            );
            continue;
        }
        let payload = ProjectDeleted {
            id,
            key,
            name,
            issues: 0,
            contents: None,
            never_used: found.next_number == 1,
        };
        let event = append_event(
            conn,
            NewEvent {
                at: now,
                actor: SYSTEM_ACTOR.into(),
                kind: events::PROJECT_DELETED.into(),
                issue: None,
                payload: serde_json::to_value(payload)?,
                workspace_id: Some(workspace_id),
            },
        )?;
        project::project(conn, &event)?;
    }
    Ok(())
}

fn agent_projects(conn: &Connection) -> Result<Vec<AgentProject>> {
    let mut stmt = conn.prepare(
        "SELECT p.id, p.key, p.name, p.owner_id, p.workspace_id, p.next_number,
                EXISTS (SELECT 1 FROM issues i WHERE i.project_id = p.id)
                OR EXISTS (SELECT 1 FROM recurrences r WHERE r.project_id = p.id)
         FROM projects p JOIN members m ON m.id = p.owner_id
         WHERE m.kind = ?1 AND p.workspace_id IS NOT NULL
         ORDER BY p.created_at, p.id",
    )?;
    let rows = stmt.query_map(params![Kind::Agent.as_str()], |r| {
        Ok(AgentProject {
            id: r.get(0)?,
            key: r.get(1)?,
            name: r.get(2)?,
            owner: r.get(3)?,
            workspace_id: r.get(4)?,
            next_number: r.get(5)?,
            holds_work: r.get(6)?,
        })
    })?;
    Ok(rows.collect::<rusqlite::Result<_>>()?)
}

#[cfg(test)]
mod tests {
    use crate::apply::fixtures::{hashed, payload_id, Team, T0};
    use crate::events;
    use crate::model::{
        Actor, CodeKind, Command, Event, IssueDraft, Kind, ProjectId, RecurrenceDraft, SYSTEM_ACTOR,
    };
    use crate::store::{Store, Viewer};

    fn first_workspace(team: &Team) -> String {
        team.store.workspaces().unwrap()[0].id.clone()
    }

    fn log(team: &Team) -> Vec<Event> {
        team.store.events_after(0, usize::MAX).unwrap()
    }

    /// The owners of personal projects, by kind.
    fn owned(team: &Team, kind: Kind) -> Vec<String> {
        let members = team.store.members().unwrap();
        let of_kind = |id: &str| members.iter().any(|m| m.id == id && m.kind == kind);
        let projects = team.store.projects().unwrap().into_iter();
        let mut ids: Vec<String> = projects
            .filter(|p| p.owner_id.as_deref().is_some_and(of_kind))
            .map(|p| p.id)
            .collect();
        ids.sort();
        ids
    }

    /// A second workspace, which the first agent is in too.
    fn club(team: &Team) -> String {
        let create = Command::CreateWorkspace {
            name: "Club".into(),
            slug: "club".into(),
        };
        let club = payload_id(&team.run(&team.human(), create, T0).unwrap()[0]);
        let code_hash = hashed("club");
        let invite = Command::CreateConnectCode {
            code_hash: code_hash.clone(),
        };
        team.run_in(&team.human(), "club", invite, T0).unwrap();
        let kind = CodeKind::Connect;
        let join = Command::JoinWorkspace { kind, code_hash };
        team.run(&team.agent(), join, T0).unwrap();
        club
    }

    /// Projects of agents in every state: one that stayed, one whose agent's
    /// account ended, and one in a deleted workspace.
    fn leftovers(team: &Team) -> Vec<(ProjectId, String)> {
        let home = first_workspace(team);
        let club = club(team);
        let left = [
            (team.personal_from_before(&team.bot, &home), home.clone()),
            (team.personal_from_before(&team.scout, &home), home),
            (team.personal_from_before(&team.bot, &club), club),
        ];
        let revoke = Command::EndAccount {
            id: team.scout.clone(),
        };
        team.run(&Actor::System, revoke, T0).unwrap();
        team.run_in(&team.human(), "club", Command::DeleteWorkspace, T0)
            .unwrap();
        left.to_vec()
    }

    #[test]
    fn a_start_deletes_each_empty_personal_project_of_an_agent_and_the_next_writes_nothing() {
        let team = Team::new();
        let mut left = leftovers(&team);
        let (before, humans) = (log(&team), owned(&team, Kind::Human));

        let team = team.restart();

        let after = log(&team);
        assert_eq!(after[..before.len()], before[..]);
        let mut deleted: Vec<(ProjectId, String)> = after[before.len()..]
            .iter()
            .map(|e| {
                assert_eq!(e.kind, events::PROJECT_DELETED);
                assert_eq!(e.actor, SYSTEM_ACTOR);
                (payload_id(e), e.workspace_id.clone().unwrap())
            })
            .collect();
        deleted.sort();
        left.sort();
        assert_eq!(deleted, left);
        assert_eq!(owned(&team, Kind::Agent), Vec::<String>::new());
        assert_eq!(owned(&team, Kind::Human), humans);

        let live = team.store.snapshot().unwrap();
        team.store.rebuild_projections().unwrap();
        assert_eq!(team.store.snapshot().unwrap(), live);
        let team = team.restart();
        assert_eq!(log(&team), after);

        // Neither a restore of the workspace nor one of a project brings one back.
        let restore = Command::RestoreWorkspace {
            slug: "club".into(),
        };
        team.run(&team.human(), restore, T0 + 1).unwrap();
        for (id, _) in &left {
            let restore = Command::RestoreProject { id: id.clone() };
            team.run(&team.human(), restore, T0 + 1).unwrap_err();
        }
        assert_eq!(owned(&team, Kind::Agent), Vec::<String>::new());
    }

    #[test]
    fn no_human_reads_that_an_agent_project_was_deleted() {
        let team = Team::new();
        let left = leftovers(&team);
        let team = team.restart();

        for human in [&team.ana, &team.bo] {
            let viewer = Viewer::everywhere(human);
            let (events, _) = team.store.events_after_in(viewer, 0, usize::MAX).unwrap();
            let feed = team.store.feed(human, 0, usize::MAX).unwrap().events;
            let snapshot = team.store.snapshot_for(human).unwrap();
            let read = serde_json::json!([events, feed, snapshot]).to_string();
            for (id, _) in &left {
                assert!(!read.contains(id.as_str()), "{human} reads of {id}");
            }
        }
    }

    #[test]
    fn a_deleted_agent_project_does_not_keep_its_workspace_from_being_deleted() {
        let team = Team::new();
        let create = Command::CreateWorkspace {
            name: "Club".into(),
            slug: "club".into(),
        };
        let club = payload_id(&team.run(&team.human(), create, T0).unwrap()[0]);
        team.personal_from_before(&team.bot, &club);
        let team = team.restart();

        let now = crate::now_ms();
        team.run_in(&team.human(), "club", Command::DeleteWorkspace, now)
            .unwrap();
    }

    /// Only a human can delete an epic, and none sees this project.
    #[test]
    fn an_epic_with_no_issue_goes_with_the_agent_project_that_holds_it() {
        let team = Team::new();
        let home = first_workspace(&team);
        let project = team.personal_from_before(&team.bot, &home);
        let epic = Command::CreateEpic {
            project_id: project,
            name: "Later".into(),
            description: None,
        };
        let epic = payload_id(&team.run(&team.agent(), epic, T0).unwrap()[0]);

        let team = team.restart();

        assert_eq!(owned(&team, Kind::Agent), Vec::<String>::new());
        assert_eq!(team.store.epics(None).unwrap(), vec![]);
        team.store.rebuild_projections().unwrap();
        assert_eq!(team.store.epics(None).unwrap(), vec![]);
        let viewer = Viewer::everywhere(&team.ana);
        let (events, _) = team.store.events_after_in(viewer, 0, usize::MAX).unwrap();
        assert!(!serde_json::json!(events).to_string().contains(&epic));
    }

    #[test]
    fn an_agent_project_with_content_is_kept_until_it_is_emptied() {
        let team = Team::new();
        let home = first_workspace(&team);
        let with_issue = team.personal_from_before(&team.bot, &home);
        let draft = IssueDraft {
            project_id: with_issue.clone(),
            title: "Mine".into(),
            ..IssueDraft::default()
        };
        let filed = team
            .run(&team.agent(), Command::CreateIssue(draft), T0)
            .unwrap();
        let key = filed[0].issue_key.clone().unwrap();
        let with_recurrence = team.personal_from_before(&team.scout, &home);
        let recurrence = Command::CreateRecurrence(RecurrenceDraft {
            project_id: with_recurrence.clone(),
            text: "every day at 9".into(),
            title: Some("Tidy".into()),
            ..RecurrenceDraft::default()
        });
        let scout = Actor::Member(team.scout.clone());
        team.run(&scout, recurrence, T0).unwrap();
        let mut kept = vec![with_issue.clone(), with_recurrence];
        kept.sort();
        let before = log(&team);

        let team = team.restart();

        assert_eq!(log(&team), before);
        assert_eq!(owned(&team, Kind::Agent), kept);

        let out = Command::MoveToProject {
            key,
            project: team.project().id,
        };
        team.run(&team.agent(), out, T0).unwrap();
        let team = team.restart();

        kept.retain(|id| *id != with_issue);
        assert_eq!(owned(&team, Kind::Agent), kept);
    }
}
