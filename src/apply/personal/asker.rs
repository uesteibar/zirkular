//! Who asked cannot see the project any more: the request does not stay pending.

use super::ASKER_GONE;
use crate::apply::fixtures::{payload_id, Team, T0};
use crate::events;
use crate::model::{
    Actor, AgentAccess, AnswerDraft, BlockValue, CodeKind, Command, Event, RequestState,
};
use crate::store::{RequestFilter, Store};

pub(super) fn member(id: &str) -> Actor {
    Actor::Member(id.into())
}

pub(super) fn ask_on(team: &Team, by: &str, to: &str, issue_key: &str) -> String {
    let command = Command::CreateRequest {
        issue_key: issue_key.into(),
        to: to.into(),
        title: "Ship it?".into(),
        app: None,
        blocks: serde_json::from_value(serde_json::json!([{ "type": "approval", "id": "ok" }]))
            .unwrap(),
    };
    payload_id(&team.run(&member(by), command, T0).unwrap()[0])
}

pub(super) fn ask(team: &Team, by: &str, to: &str) -> String {
    ask_on(team, by, to, &team.issue)
}

pub(super) fn run(team: &Team, actor: &Actor, command: Command) -> Vec<Event> {
    team.run(actor, command, T0 + 1).unwrap()
}

pub(super) fn state(team: &Team, id: &str) -> RequestState {
    let all = team.store.requests(&RequestFilter::default()).unwrap();
    all.into_iter().find(|r| r.id == id).unwrap().state
}

/// The requests `written` closes, each with the reason it gives.
pub(super) fn closed(written: &[Event]) -> Vec<(String, String)> {
    (written.iter())
        .filter(|e| e.kind == events::REQUEST_RESOLVED)
        .map(|e| {
            assert_eq!(e.payload["outcome"], "withdrawn");
            let reason = e.payload["reason"].as_str().unwrap();
            (payload_id(e), reason.to_string())
        })
        .collect()
}

fn gone(id: &str) -> Vec<(String, String)> {
    vec![(id.to_string(), ASKER_GONE.to_string())]
}

fn access(team: &Team, access: AgentAccess, agents: &[&str]) -> Command {
    Command::SetProjectAgentAccess {
        project_id: team.project().id,
        access,
        agents: agents.iter().map(|a| a.to_string()).collect(),
    }
}

pub(super) fn remove_agent(team: &Team) -> Command {
    Command::RemoveProjectAgent {
        project_id: team.project().id,
        member: team.bot.clone(),
    }
}

pub(super) fn remove_member(id: &str) -> Command {
    Command::RemoveMember { member: id.into() }
}

/// Bot and Scout each ask Ana; `lose` takes Bot's access and nobody else's.
fn only_bot_loses(before: impl Fn(&Team), actor: fn(&Team) -> Actor, lose: fn(&Team) -> Command) {
    let team = Team::new();
    before(&team);
    let mine = ask(&team, &team.bot, &team.ana);
    let other = ask(&team, &team.scout, &team.ana);

    let written = run(&team, &actor(&team), lose(&team));

    assert_eq!(closed(&written), gone(&mine));
    assert_eq!(state(&team, &mine), RequestState::Withdrawn);
    assert_eq!(state(&team, &other), RequestState::Pending);
}

#[test]
fn an_agent_removed_from_an_open_project_takes_its_questions() {
    only_bot_loses(|_| {}, Team::human, remove_agent);
}

#[test]
fn an_agent_removed_from_a_selected_project_takes_its_questions() {
    let chosen = |team: &Team| {
        let both = access(team, AgentAccess::Selected, &[&team.bot, &team.scout]);
        run(team, &team.human(), both);
    };
    only_bot_loses(chosen, Team::human, remove_agent);
}

#[test]
fn narrowing_access_withdraws_the_questions_of_who_is_left_out() {
    let narrow = |team: &Team| access(team, AgentAccess::Selected, &[&team.scout]);
    only_bot_loses(|_| {}, Team::human, narrow);
}

#[test]
fn a_member_removed_from_the_workspace_takes_their_questions() {
    only_bot_loses(|_| {}, Team::human, |team| remove_member(&team.bot));
    // A human who asked, too.
    let team = Team::new();
    let asked = ask(&team, &team.bo, &team.ana);
    let written = run(&team, &team.human(), remove_member(&team.bo));
    assert_eq!(closed(&written), gone(&asked));
}

#[test]
fn an_ended_account_takes_its_questions() {
    let end = |team: &Team| Command::EndAccount {
        id: team.bot.clone(),
    };
    only_bot_loses(|_| {}, |_| Actor::System, end);
}

/// Bot asks Bo in Bo's own project in a second workspace (a deleted one has
/// no shared project), which is deleted; the accounts of `ended` end
/// meanwhile, and it is restored.
fn restored_workspace_withdraws_once(ended: fn(&Team) -> Vec<&str>) {
    let team = Team::new();
    let home = |command| team.run_in(&team.human(), "home", command, T0).unwrap();
    let create = Command::CreateWorkspace {
        name: "Home".into(),
        slug: "home".into(),
    };
    run(&team, &team.human(), create);
    // Bot and Bo come in to Home, and Bot works in Bo's own project there.
    for (who, kind) in [(&team.bo, CodeKind::Invite), (&team.bot, CodeKind::Connect)] {
        let code_hash = crate::apply::fixtures::hashed(who);
        home(match kind {
            CodeKind::Invite => Command::CreateInvite {
                code_hash: code_hash.clone(),
            },
            _ => Command::CreateConnectCode {
                code_hash: code_hash.clone(),
            },
        });
        run(
            &team,
            &member(who),
            Command::JoinWorkspace { kind, code_hash },
        );
    }
    let there = team.store.workspaces().unwrap();
    let there = &there.iter().find(|w| w.slug == "home").unwrap().id;
    let project = (team.store.projects().unwrap().into_iter())
        .find(|p| &p.workspace_id == there && p.owner_id.as_ref() == Some(&team.bo))
        .unwrap();
    let in_home = |actor: &Actor, command| team.run_in(actor, "home", command, T0).unwrap();
    let invite = Command::InviteProjectAgent {
        project_id: project.id.clone(),
        member: team.bot.clone(),
    };
    in_home(&member(&team.bo), invite);
    let draft = super::tests::draft(&project.id, "Mine");
    let issue = in_home(&member(&team.bo), Command::CreateIssue(draft));
    let command = Command::CreateRequest {
        issue_key: issue[0].issue_key.clone().unwrap(),
        to: team.bo.clone(),
        title: "Ship it?".into(),
        app: None,
        blocks: serde_json::from_value(serde_json::json!([{ "type": "approval", "id": "ok" }]))
            .unwrap(),
    };
    let asked = payload_id(&in_home(&member(&team.bot), command)[0]);
    home(Command::DeleteWorkspace);
    for id in ended(&team) {
        let end = Command::EndAccount { id: id.into() };
        run(&team, &Actor::System, end);
    }
    // Law 17: it waits for the restore.
    assert_eq!(state(&team, &asked), RequestState::Pending);

    let restore = Command::RestoreWorkspace {
        slug: "home".into(),
    };
    let written = run(&team, &team.human(), restore);

    // The asker cannot see Bo's project either, once Bo is out of it.
    assert_eq!(closed(&written), gone(&asked));
}

#[test]
fn a_workspace_that_comes_back_without_an_ended_account_withdraws_its_questions_once() {
    restored_workspace_withdraws_once(|team| vec![&team.bo, &team.bot]);
}

#[test]
fn a_workspace_that_comes_back_without_who_was_asked_withdraws_the_question() {
    restored_workspace_withdraws_once(|team| vec![&team.bo]);
}

#[test]
fn an_owner_who_leaves_shuts_their_own_project_to_whoever_asked_in_it() {
    let team = Team::new();
    let project = super::tests::personal_of(&team, &team.bo);
    super::tests::invite(&team, &team.bo, &project.id, &team.bot);
    let draft = super::tests::draft(&project.id, "Mine");
    let issue = run(&team, &member(&team.bo), Command::CreateIssue(draft));
    let key = issue[0].issue_key.clone().unwrap();
    let asked = ask_on(&team, &team.bot, &team.bo, &key);

    let written = run(&team, &team.human(), remove_member(&team.bo));

    assert_eq!(closed(&written), gone(&asked));
}

#[test]
fn access_given_again_does_not_bring_a_withdrawn_question_back() {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.ana);
    run(&team, &team.human(), remove_agent(&team));

    let invite = Command::InviteProjectAgent {
        project_id: team.project().id,
        member: team.bot.clone(),
    };
    let written = run(&team, &team.human(), invite);

    assert_eq!(closed(&written), []);
    assert_eq!(state(&team, &asked), RequestState::Withdrawn);
}

/// `back` brings back what was deleted while the request was pending, after
/// `lose` took Bot's access. It comes back, and is withdrawn.
fn comes_back_withdrawn(
    delete: fn(&Team) -> Command,
    lose: fn(&Team) -> Command,
    back: fn(&Team) -> Command,
    restored: &str,
) {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.ana);
    let (delete, back) = (delete(&team), back(&team));
    run(&team, &team.human(), delete);
    run(&team, &team.human(), lose(&team));

    let written = run(&team, &team.human(), back);

    let kinds: Vec<_> = written.iter().map(|e| e.kind.as_str()).collect();
    assert_eq!(kinds, [restored, events::REQUEST_RESOLVED]);
    assert_eq!(closed(&written), gone(&asked));
    assert_eq!(state(&team, &asked), RequestState::Withdrawn);
}

#[test]
fn an_issue_restored_after_who_asked_left_does_not_wait_for_an_answer() {
    comes_back_withdrawn(
        |team| Command::DeleteIssue {
            key: team.issue.clone(),
        },
        |team| remove_member(&team.bot),
        |team| Command::RestoreIssue {
            key: team.issue.clone(),
        },
        events::ISSUE_RESTORED,
    );
}

#[test]
fn a_project_restored_after_who_asked_left_does_not_wait_for_an_answer() {
    comes_back_withdrawn(
        |team| Command::DeleteProject {
            id: team.project().id,
        },
        |team| remove_member(&team.bot),
        |team| Command::RestoreProject {
            id: team.project().id,
        },
        events::PROJECT_RESTORED,
    );
}

#[test]
fn a_move_undone_after_who_asked_left_does_not_wait_for_an_answer() {
    let team = Team::new();
    let other = Command::CreateProject {
        key: "OTH".into(),
        name: "Other".into(),
    };
    run(&team, &team.human(), other);
    let asked = ask(&team, &team.bot, &team.ana);
    let moved = Command::MoveToProject {
        key: team.issue.clone(),
        project: "OTH".into(),
    };
    run(&team, &team.human(), moved);
    // The project it goes back to is shut to Bot in the meantime.
    run(&team, &team.human(), remove_agent(&team));

    let undo = Command::RestoreIssue {
        key: team.issue.clone(),
    };
    let written = run(&team, &team.human(), undo);

    assert_eq!(closed(&written), gone(&asked));
    assert_eq!(state(&team, &asked), RequestState::Withdrawn);
}

#[test]
fn an_answer_is_not_taken_back_once_who_asked_cannot_see_the_project() {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.ana);
    let answer = Command::AnswerRequest {
        id: asked.clone(),
        answer: AnswerDraft::value(
            "ok",
            BlockValue::Approval {
                approved: true,
                note: None,
            },
        ),
    };
    run(&team, &team.human(), answer);
    run(&team, &team.human(), remove_agent(&team));

    let reopen = Command::ReopenRequest { id: asked.clone() };

    assert_eq!(team.refused(&team.human(), reopen, T0 + 2), "conflict");
    assert_eq!(state(&team, &asked), RequestState::Answered);
}
