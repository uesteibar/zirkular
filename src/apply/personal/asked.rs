//! Who is asked cannot see the project any more: the request does not stay
//! pending, so whoever asked can ask someone else.

use super::asker::{ask, ask_on, closed, member, remove_agent, remove_member, run, state};
use super::{ASKED_GONE, ASKER_GONE};
use crate::apply::fixtures::{hashed, payload_id, Team, T0};
use crate::events;
use crate::model::{
    Actor, AnswerDraft, BlockValue, CodeKind, Command, RequestState, WorkspaceRole,
};
use crate::store::Store;

fn once(id: &str, reason: &str) -> Vec<(String, String)> {
    vec![(id.to_string(), reason.to_string())]
}

/// Bot asks Bo and Ana; `lose` takes Bo out. Only what Bo was asked closes.
fn only_bo_is_gone(actor: fn(&Team) -> Actor, lose: fn(&Team) -> Command) {
    let team = Team::new();
    let theirs = ask(&team, &team.bot, &team.bo);
    let other = ask(&team, &team.bot, &team.ana);

    let written = run(&team, &actor(&team), lose(&team));

    assert_eq!(closed(&written), once(&theirs, ASKED_GONE));
    assert_eq!(state(&team, &theirs), RequestState::Withdrawn);
    assert_eq!(state(&team, &other), RequestState::Pending);
}

#[test]
fn a_human_removed_from_the_workspace_is_not_waited_for() {
    only_bo_is_gone(Team::human, |team| remove_member(&team.bo));
}

#[test]
fn a_human_who_leaves_is_not_waited_for() {
    // Only an owner removes a member, themself included.
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.bo);
    let promote = Command::SetWorkspaceRole {
        member: team.bo.clone(),
        role: WorkspaceRole::Owner,
    };
    run(&team, &team.human(), promote);

    let written = run(&team, &member(&team.bo), remove_member(&team.bo));

    assert_eq!(closed(&written), once(&asked, ASKED_GONE));
}

#[test]
fn an_ended_account_is_not_waited_for() {
    let end = |team: &Team| Command::EndAccount {
        id: team.bo.clone(),
    };
    only_bo_is_gone(|_| Actor::System, end);
}

#[test]
fn an_agent_that_asked_hears_of_it_once() {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.bo);

    run(&team, &team.human(), remove_member(&team.bo));

    let feed = team.store.feed(&team.bot, 0, 100).unwrap().events;
    let heard: Vec<_> = (feed.iter())
        .filter(|e| e.kind == events::REQUEST_RESOLVED)
        .map(payload_id)
        .collect();
    assert_eq!(heard, [asked]);
}

#[test]
fn a_question_to_oneself_is_closed_once() {
    let team = Team::new();
    let asked = ask(&team, &team.bo, &team.bo);

    let written = run(&team, &team.human(), remove_member(&team.bo));

    assert_eq!(closed(&written), once(&asked, ASKER_GONE));
}

#[test]
fn a_human_invited_again_does_not_get_the_question_back() {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.bo);
    run(&team, &team.human(), remove_member(&team.bo));

    let code_hash = hashed(&team.bo);
    let invite = Command::CreateInvite {
        code_hash: code_hash.clone(),
    };
    run(&team, &team.human(), invite);
    let join = Command::JoinWorkspace {
        kind: CodeKind::Invite,
        code_hash,
    };
    let written = run(&team, &member(&team.bo), join);

    assert_eq!(closed(&written), []);
    assert_eq!(state(&team, &asked), RequestState::Withdrawn);
}

/// Bot asks Bo, `delete` takes the request away, `gone` leave the workspace
/// and `back` brings it back. It comes back, and is withdrawn once.
fn comes_back_withdrawn(
    delete: fn(&Team) -> Command,
    gone: fn(&Team) -> Vec<&str>,
    back: fn(&Team) -> Command,
    reason: &str,
) {
    let team = Team::new();
    let other = Command::CreateProject {
        key: "OTH".into(),
        name: "Other".into(),
    };
    run(&team, &team.human(), other);
    let asked = ask(&team, &team.bot, &team.bo);
    let (delete, back) = (delete(&team), back(&team));
    run(&team, &team.human(), delete);
    for id in gone(&team) {
        run(&team, &team.human(), remove_member(id));
    }

    let written = run(&team, &team.human(), back);

    assert_eq!(closed(&written), once(&asked, reason));
    assert_eq!(state(&team, &asked), RequestState::Withdrawn);
}

fn delete_issue(team: &Team) -> Command {
    Command::DeleteIssue {
        key: team.issue.clone(),
    }
}

fn restore_issue(team: &Team) -> Command {
    Command::RestoreIssue {
        key: team.issue.clone(),
    }
}

#[test]
fn an_issue_restored_after_who_was_asked_left_does_not_wait_for_them() {
    comes_back_withdrawn(delete_issue, |t| vec![&t.bo], restore_issue, ASKED_GONE);
}

#[test]
fn an_issue_restored_after_both_ends_left_withdraws_once() {
    let both: fn(&Team) -> Vec<&str> = |t| vec![&t.bo, &t.bot];
    comes_back_withdrawn(delete_issue, both, restore_issue, ASKER_GONE);
}

#[test]
fn a_project_restored_after_who_was_asked_left_does_not_wait_for_them() {
    comes_back_withdrawn(
        |team| Command::DeleteProject {
            id: team.project().id,
        },
        |t| vec![&t.bo],
        |team| Command::RestoreProject {
            id: team.project().id,
        },
        ASKED_GONE,
    );
}

#[test]
fn a_move_undone_after_who_was_asked_left_does_not_wait_for_them() {
    let moved = |team: &Team| Command::MoveToProject {
        key: team.issue.clone(),
        project: "OTH".into(),
    };
    comes_back_withdrawn(moved, |t| vec![&t.bo], restore_issue, ASKED_GONE);
}

#[test]
fn an_answer_is_not_taken_back_once_who_gave_it_is_removed() {
    let team = Team::new();
    let asked = ask(&team, &team.bot, &team.bo);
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
    run(&team, &member(&team.bo), answer);
    run(&team, &team.human(), remove_member(&team.bo));

    let reopen = || Command::ReopenRequest { id: asked.clone() };

    assert_eq!(
        team.refused(&member(&team.bo), reopen(), T0 + 2),
        "not_found"
    );
    assert_eq!(team.refused(&team.human(), reopen(), T0 + 2), "forbidden");
    assert_eq!(state(&team, &asked), RequestState::Answered);
}

#[test]
fn an_agent_taken_out_of_a_project_leaves_what_it_did_not_ask_alone() {
    let team = Team::new();
    let asked = ask(&team, &team.scout, &team.bo);
    let written = run(&team, &team.human(), remove_agent(&team));
    assert_eq!(closed(&written), []);
    assert_eq!(state(&team, &asked), RequestState::Pending);
    // And an issue in another project keeps its question when the asked stays.
    let project = super::tests::personal_of(&team, &team.ana);
    let draft = super::tests::draft(&project.id, "Mine");
    let issue = run(&team, &team.human(), Command::CreateIssue(draft));
    let key = issue[0].issue_key.clone().unwrap();
    let mine = ask_on(&team, &team.ana, &team.ana, &key);
    run(&team, &team.human(), remove_member(&team.bo));
    assert_eq!(state(&team, &mine), RequestState::Pending);
}
