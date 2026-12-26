use crate::apply::fixtures::ByKey;
use crate::apply::fixtures::{hashed, payload_id, Team, T0};
use crate::events;
use crate::model::{Actor, AgentAccess, Block, CodeKind, Command, IssueDraft, IssuePatch, Status};
use crate::store::{Store, Viewer};

pub(super) fn personal_of(team: &Team, member: &str) -> crate::model::Project {
    team.store
        .projects()
        .unwrap()
        .into_iter()
        .find(|p| p.owner_id.as_deref() == Some(member))
        .expect("every human has a personal project")
}

pub(super) fn draft(project_id: &str, title: &str) -> IssueDraft {
    IssueDraft {
        project_id: project_id.into(),
        title: title.into(),
        description: None,
        status: None,
        note: None,
        assignee_id: None,
        epic_id: None,
        due_date: None,
        due_time: None,
        due_tz: None,
        complexity: None,
        labels: vec![],
        parent: None,
        files: vec![],
    }
}

pub(super) fn invite(team: &Team, owner: &str, project: &str, agent: &str) {
    team.run(
        &Actor::Member(owner.into()),
        Command::InviteProjectAgent {
            project_id: project.into(),
            member: agent.into(),
        },
        T0,
    )
    .unwrap();
}

/// Ana's personal issue `ANA-1`, with the project it lives in.
fn ana_secret(team: &Team) -> (crate::model::Project, String) {
    let project = personal_of(team, &team.ana);
    let events = team
        .run(
            &team.human(),
            Command::CreateIssue(draft(&project.id, "Secret plan")),
            T0,
        )
        .unwrap();
    (project, events[0].issue_key.clone().unwrap())
}

#[test]
fn every_human_gets_a_personal_project_named_after_their_first_name() {
    let team = Team::new();
    let names: Vec<_> = [&team.ana, &team.bo]
        .into_iter()
        .map(|m| personal_of(&team, m).name)
        .collect();
    assert_eq!(names, ["Ana", "Bo"]);
}

#[test]
fn an_agent_gets_no_personal_project_on_connect_or_in_one_more_workspace() {
    let team = Team::new();
    let owned = |member: &str| {
        let projects = team.store.projects().unwrap();
        let owned = projects.iter();
        owned
            .filter(|p| p.owner_id.as_deref() == Some(member))
            .count()
    };
    assert_eq!(owned(&team.bot), 0);
    let new = team
        .run(
            &team.human(),
            Command::JoinAgent {
                name: "Late".into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
            T0,
        )
        .unwrap();
    let kinds: Vec<&str> = new.iter().map(|e| e.kind.as_str()).collect();
    assert_eq!(
        kinds,
        [events::MEMBER_JOINED, events::WORKSPACE_MEMBER_ADDED]
    );
    // One more workspace, for an agent that is here already.
    team.run(
        &team.human(),
        Command::CreateWorkspace {
            name: "Club".into(),
            slug: "club".into(),
        },
        T0,
    )
    .unwrap();
    let code_hash = hashed("connect");
    let invite = Command::CreateConnectCode {
        code_hash: code_hash.clone(),
    };
    team.run_in(&team.human(), "club", invite, T0).unwrap();
    let join = Command::JoinWorkspace {
        kind: CodeKind::Connect,
        code_hash,
    };
    let joined = team.run(&team.agent(), join, T0).unwrap();
    assert!(joined.iter().all(|e| e.kind != events::PROJECT_CREATED));
    assert_eq!(owned(&team.bot), 0);
    assert_eq!(owned(&team.ana), 2);
}

#[test]
fn joining_writes_the_personal_project_by_the_new_member_in_the_same_command() {
    let team = Team::new();
    let events = team
        .run(
            &Actor::System,
            Command::JoinHuman {
                name: "Cy Moon".into(),
                email: "cy@example.com".into(),
                role: None,
                password_hash: "hash".into(),
            },
            T0,
        )
        .unwrap();
    let kinds: Vec<_> = events.iter().map(|e| e.kind.as_str()).collect();
    assert_eq!(
        kinds,
        [
            events::MEMBER_JOINED,
            events::WORKSPACE_MEMBER_ADDED,
            events::PROJECT_CREATED
        ]
    );
    let cy = payload_id(&events[0]);
    assert_eq!(events[2].actor, cy);
    assert_eq!(personal_of(&team, &cy).key, "CY");
}

#[test]
fn a_taken_key_gets_a_number() {
    let team = Team::new();
    let second = team
        .run(
            &Actor::System,
            Command::JoinHuman {
                name: "Ana Other".into(),
                email: "ana2@example.com".into(),
                role: None,
                password_hash: "hash".into(),
            },
            T0,
        )
        .unwrap();
    assert_eq!(personal_of(&team, &payload_id(&second[0])).key, "ANA2");
}

#[test]
fn a_personal_project_is_renamed_by_its_owner_and_never_deleted() {
    let team = Team::new();
    let ana = personal_of(&team, &team.ana);
    team.run(
        &team.human(),
        Command::UpdateProject {
            id: ana.id.clone(),
            name: Some("Notes".into()),
            icon: None,
        },
        T0,
    )
    .unwrap();
    assert_eq!(
        team.refused(&team.human(), Command::DeleteProject { id: ana.id }, T0),
        "unprocessable"
    );
}

#[test]
fn someone_outside_gets_not_found_for_everything_in_a_personal_project() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    let bo = Actor::Member(team.bo.clone());
    let missing_project =
        team.refused(&bo, Command::CreateIssue(draft("no-such-project", "x")), T0);
    let hidden_project = team.refused(&bo, Command::CreateIssue(draft(&project.id, "x")), T0);
    assert_eq!(hidden_project, missing_project);
    let hidden = [
        Command::UpdateIssue {
            key: key.clone(),
            patch: IssuePatch {
                title: Some("mine".into()),
                ..IssuePatch::default()
            },
        },
        Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: key.clone(),
            body: "hi".into(),
        },
        Command::MoveIssue {
            key: key.clone(),
            status: Some(Status::Todo),
            before: None,
            after: None,
            note: None,
        },
        Command::DeleteIssue { key: key.clone() },
        Command::CreateEpic {
            project_id: project.id.clone(),
            name: "E".into(),
            description: None,
        },
        Command::UpdateProject {
            id: project.id.clone(),
            name: Some("mine".into()),
            icon: None,
        },
    ];
    for command in hidden {
        let shown = format!("{command:?}");
        assert_eq!(team.refused(&bo, command, T0), "not_found", "{shown}");
    }
}

#[test]
fn an_outsider_gets_the_same_error_for_a_hidden_issue_as_for_a_missing_one() {
    let team = Team::new();
    let (_, key) = ana_secret(&team);
    let bo = Actor::Member(team.bo.clone());
    let comment = |key: &str| Command::CreateComment {
        idempotency_key: None,
        attachments: vec![],
        reply_to: None,
        issue_key: key.into(),
        body: "hi".into(),
    };
    let hidden = team.run(&bo, comment(&key), T0).unwrap_err();
    let missing = team.run(&bo, comment("ANA-99"), T0).unwrap_err();
    assert_eq!(hidden.code(), missing.code());
    assert!(hidden.message().contains(&key) && !missing.message().contains(&key));
    assert_eq!(hidden.message().replace(&key, "ANA-99"), missing.message());
}

#[test]
fn only_the_owner_invites_and_only_agents() {
    let team = Team::new();
    let project = personal_of(&team, &team.ana);
    let invite_of = |member: &str| Command::InviteProjectAgent {
        project_id: project.id.clone(),
        member: member.into(),
    };
    let bo = Actor::Member(team.bo.clone());
    assert_eq!(team.refused(&bo, invite_of(&team.bot), T0), "not_found");
    assert_eq!(
        team.refused(&team.human(), invite_of(&team.bo), T0),
        "unprocessable"
    );
    assert_eq!(
        team.refused(&team.human(), invite_of("ghost"), T0),
        "not_found"
    );
    team.run(&team.human(), invite_of(&team.bot), T0).unwrap();
    // The invited agent sees the project, but cannot invite or rename.
    assert_eq!(
        team.refused(&team.agent(), invite_of(&team.scout), T0),
        "forbidden"
    );
    assert_eq!(
        team.refused(
            &team.agent(),
            Command::UpdateProject {
                id: project.id.clone(),
                name: Some("Mine".into()),
                icon: None
            },
            T0
        ),
        "forbidden"
    );
    // Inviting twice changes nothing and is not an error.
    assert!(team
        .run(&team.human(), invite_of(&team.bot), T0)
        .unwrap()
        .is_empty());
    assert_eq!(
        personal_of(&team, &team.ana).agents,
        std::slice::from_ref(&team.bot)
    );
}

#[test]
fn an_invited_agent_works_in_the_project_and_others_stay_out() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    team.run(
        &team.agent(),
        Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: key.clone(),
            body: "on it".into(),
        },
        T0,
    )
    .unwrap();
    let scout = Actor::Member(team.scout.clone());
    assert_eq!(
        team.refused(
            &scout,
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: key,
                body: "me too".into()
            },
            T0
        ),
        "not_found"
    );
}

#[test]
fn only_the_owner_and_invited_agents_can_be_assigned() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    let assign = |to: &str| Command::UpdateIssue {
        key: key.clone(),
        patch: IssuePatch {
            assignee_id: Some(Some(to.into())),
            ..IssuePatch::default()
        },
    };
    team.run(&team.human(), assign(&team.bot), T0).unwrap();
    team.run(&team.human(), assign(&team.ana), T0).unwrap();
    assert_eq!(
        team.refused(&team.human(), assign(&team.bo), T0),
        "unprocessable"
    );
    assert_eq!(
        team.refused(&team.human(), assign(&team.scout), T0),
        "unprocessable"
    );
    let mut assigned = draft(&project.id, "Assigned at birth");
    assigned.assignee_id = Some(team.scout.clone());
    assert_eq!(
        team.refused(&team.human(), Command::CreateIssue(assigned), T0),
        "unprocessable"
    );
}

#[test]
fn removing_an_agent_unassigns_and_releases_what_it_held_and_hides_the_project() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    team.run(
        &team.human(),
        Command::UpdateIssue {
            key: key.clone(),
            patch: IssuePatch {
                assignee_id: Some(Some(team.bot.clone())),
                ..IssuePatch::default()
            },
        },
        T0,
    )
    .unwrap();
    team.run(
        &team.agent(),
        Command::ClaimIssue {
            key: key.clone(),
            session: "pi:1".into(),
            label: None,
            url: None,
            ttl_secs: None,
        },
        T0,
    )
    .unwrap();
    team.run(
        &team.human(),
        Command::RemoveProjectAgent {
            project_id: project.id.clone(),
            member: team.bot.clone(),
        },
        T0,
    )
    .unwrap();
    let issue = team.store.issue(&team.store.id_of(&key)).unwrap().unwrap();
    assert_eq!(issue.assignee_id, None);
    assert!(issue.claim.is_none());
    assert!(personal_of(&team, &team.ana).agents.is_empty());
    assert_eq!(
        team.refused(
            &team.agent(),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: key,
                body: "still here?".into()
            },
            T0
        ),
        "not_found"
    );
}

#[test]
fn a_mention_of_someone_who_cannot_see_the_issue_notifies_nobody() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    let events = team
        .run(
            &team.human(),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: key,
                body: format!(
                    "@{{{}}} and @{{{}}} and @{{{}}}",
                    team.bo, team.bot, team.scout
                ),
            },
            T0,
        )
        .unwrap();
    assert_eq!(events[0].payload["mentions"], serde_json::json!([team.bot]));
}

#[test]
fn a_request_goes_only_to_a_human_who_can_see_the_issue() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    let ask = |to: &str| Command::CreateRequest {
        issue_key: key.clone(),
        to: to.into(),
        title: "Which?".into(),
        app: None,
        blocks: vec![Block::FreeText {
            id: String::new(),
            label: None,
            placeholder: None,
            optional: false,
        }],
    };
    assert_eq!(
        team.refused(&team.agent(), ask(&team.bo), T0),
        "unprocessable"
    );
    team.run(&team.agent(), ask(&team.ana), T0).unwrap();
}

fn upload(team: &Team, id: &str, by: &str) {
    team.store
        .add_attachment(&crate::attachments::Attachment {
            id: id.into(),
            sha256: "0".repeat(64),
            media_type: crate::attachments::PNG.into(),
            size: 1,
            name: None,
            source_url: None,
            created_by: by.into(),
            created_at: T0,
        })
        .unwrap();
}

#[test]
fn an_attachment_is_seen_by_its_uploader_and_by_whoever_sees_an_issue_showing_it() {
    let team = Team::new();
    let (project, secret) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    upload(&team, "att_secret", &team.bot);
    upload(&team, "att_open", &team.bot);
    upload(&team, "att_unused", &team.bot);
    let ask = |issue_key: &str, to: &str, attachment: &str| Command::CreateRequest {
        issue_key: issue_key.into(),
        to: to.into(),
        title: "Which?".into(),
        app: None,
        blocks: serde_json::from_value(serde_json::json!([
            {"type": "image", "attachment": attachment},
            {"type": "approval"}
        ]))
        .unwrap(),
    };
    team.run(&team.agent(), ask(&secret, &team.ana, "att_secret"), T0)
        .unwrap();
    team.run(&team.agent(), ask(&team.issue, &team.bo, "att_open"), T0)
        .unwrap();

    let sees = |id: &str, who: &str| {
        let viewer = Viewer::everywhere(who);
        team.store.attachment_visible_to(id, viewer).unwrap()
    };
    assert!(sees("att_secret", &team.ana) && sees("att_secret", &team.bot));
    assert!(!sees("att_secret", &team.bo) && !sees("att_secret", &team.scout));
    assert!([&team.ana, &team.bo, &team.scout]
        .iter()
        .all(|m| sees("att_open", m)));
    assert!(sees("att_unused", &team.bot) && !sees("att_unused", &team.ana));
    assert!(!sees("att_missing", &team.bot));

    // Once a request shows it, it belongs to that issue: an uploader who can
    // no longer see the issue loses it too.
    let out = Command::RemoveProjectAgent {
        project_id: project.id.clone(),
        member: team.bot.clone(),
    };
    team.run(&team.human(), out, T0).unwrap();
    assert!(!sees("att_secret", &team.bot));
    assert!(sees("att_open", &team.bot) && sees("att_unused", &team.bot));
}

fn access(project_id: &str, access: AgentAccess, agents: &[&str]) -> Command {
    Command::SetProjectAgentAccess {
        project_id: project_id.into(),
        access,
        agents: agents.iter().map(|a| a.to_string()).collect(),
    }
}

fn comment(key: &str) -> Command {
    Command::CreateComment {
        idempotency_key: None,
        attachments: vec![],
        reply_to: None,
        issue_key: key.into(),
        body: "here".into(),
    }
}

fn join_agent(team: &Team, name: &str) -> String {
    let events = team
        .run(
            &team.human(),
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
            T0,
        )
        .unwrap();
    payload_id(&events[0])
}

fn assign(key: &str, to: &str) -> Command {
    Command::UpdateIssue {
        key: key.into(),
        patch: IssuePatch {
            assignee_id: Some(Some(to.into())),
            ..IssuePatch::default()
        },
    }
}

#[test]
fn a_shared_project_is_open_to_every_agent_and_a_personal_one_to_none() {
    let team = Team::new();
    assert_eq!(team.project().agent_access, AgentAccess::All);
    let personal = personal_of(&team, &team.ana);
    assert_eq!(personal.agent_access, AgentAccess::Selected);
    assert!(personal.agents.is_empty());
    // An agent that joins later can use the shared project at once.
    let late = join_agent(&team, "Late");
    team.run(&Actor::Member(late), comment(&team.issue), T0)
        .unwrap();
}

#[test]
fn a_project_closed_to_some_agents_does_not_exist_for_them() {
    let team = Team::new();
    let project = team.project();
    team.run(
        &Actor::Member(team.bo.clone()),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    let scout = Actor::Member(team.scout.clone());
    assert_eq!(team.refused(&scout, comment(&team.issue), T0), "not_found");
    // Refused exactly as in a project that does not exist.
    assert_eq!(
        team.refused(
            &scout,
            Command::CreateIssue(draft(&project.id, "Sneak in")),
            T0
        ),
        team.refused(
            &scout,
            Command::CreateIssue(draft("no-such-project", "Sneak in")),
            T0
        )
    );
    // An agent that joins later is not let in either.
    let late = Actor::Member(join_agent(&team, "Late"));
    assert_eq!(team.refused(&late, comment(&team.issue), T0), "not_found");
    // The allowed agent and every human go on as before.
    team.run(&team.agent(), comment(&team.issue), T0).unwrap();
    team.run(&Actor::Member(team.bo.clone()), comment(&team.issue), T0)
        .unwrap();
}

#[test]
fn only_humans_choose_the_agents_of_a_shared_project() {
    let team = Team::new();
    let project = team.project();
    for command in [
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        Command::RemoveProjectAgent {
            project_id: project.id.clone(),
            member: team.scout.clone(),
        },
        Command::InviteProjectAgent {
            project_id: project.id.clone(),
            member: team.scout.clone(),
        },
    ] {
        assert_eq!(team.refused(&team.agent(), command, T0), "forbidden");
    }
    // Any human member may, not only the one who made the project.
    team.run(
        &Actor::Member(team.bo.clone()),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    assert_eq!(team.project().agents, std::slice::from_ref(&team.bot));
}

#[test]
fn the_owner_opens_a_personal_project_to_every_agent_but_not_to_other_humans() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::All, &[]),
        T0,
    )
    .unwrap();
    team.run(&Actor::Member(team.scout.clone()), comment(&key), T0)
        .unwrap();
    assert_eq!(
        team.refused(&Actor::Member(team.bo.clone()), comment(&key), T0),
        "not_found"
    );
}

#[test]
fn leaving_an_agent_out_of_an_open_project_keeps_every_other_agent_and_takes_what_it_held() {
    let team = Team::new();
    let project = team.project();
    let scout = Actor::Member(team.scout.clone());
    team.run(&team.human(), assign(&team.issue, &team.scout), T0)
        .unwrap();
    team.run(
        &scout,
        Command::ClaimIssue {
            key: team.issue.clone(),
            session: "pi:1".into(),
            label: None,
            url: None,
            ttl_secs: None,
        },
        T0,
    )
    .unwrap();
    let events = team
        .run(
            &team.human(),
            Command::RemoveProjectAgent {
                project_id: project.id.clone(),
                member: team.scout.clone(),
            },
            T0,
        )
        .unwrap();
    let kinds: Vec<_> = events.iter().map(|e| e.kind.as_str()).collect();
    assert_eq!(
        kinds,
        [
            events::PROJECT_AGENT_ACCESS,
            events::PROJECT_AGENT_REMOVED,
            events::ISSUE_UPDATED,
            events::ISSUE_RELEASED,
        ]
    );
    let now = team.project();
    assert_eq!(now.agent_access, AgentAccess::Selected);
    assert_eq!(now.agents, std::slice::from_ref(&team.bot));
    let issue = team
        .store
        .issue(&team.store.id_of(&team.issue))
        .unwrap()
        .unwrap();
    assert_eq!(issue.assignee_id, None);
    assert!(issue.claim.is_none());
    assert_eq!(team.refused(&scout, comment(&team.issue), T0), "not_found");

    let live = team.store.snapshot().unwrap();
    team.store.rebuild_projections().unwrap();
    assert_eq!(team.store.snapshot().unwrap(), live);
}

#[test]
fn opening_a_project_to_all_agents_drops_its_list_and_lets_every_agent_back() {
    let team = Team::new();
    let project = team.project();
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::All, &[]),
        T0,
    )
    .unwrap();
    assert!(team.project().agents.is_empty());
    let snapshot = team.store.snapshot_for(&team.scout).unwrap();
    assert!(snapshot.issues.iter().any(|i| i.key == team.issue));
    // Inviting to an open project, or opening it again, changes nothing.
    for command in [
        access(&project.id, AgentAccess::All, &[]),
        Command::InviteProjectAgent {
            project_id: project.id.clone(),
            member: team.scout.clone(),
        },
    ] {
        assert!(team.run(&team.human(), command, T0).unwrap().is_empty());
    }
}

#[test]
fn only_agents_that_can_use_a_project_are_assigned_asked_or_mentioned_in_it() {
    let team = Team::new();
    let project = team.project();
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    assert_eq!(
        team.refused(&team.human(), assign(&team.issue, &team.scout), T0),
        "unprocessable"
    );
    team.run(&team.human(), assign(&team.issue, &team.bot), T0)
        .unwrap();
    team.run(&team.human(), assign(&team.issue, &team.bo), T0)
        .unwrap();
    let events = team
        .run(
            &team.human(),
            Command::CreateComment {
                idempotency_key: None,
                attachments: vec![],
                reply_to: None,
                issue_key: team.issue.clone(),
                body: format!("@{{{}}} @{{{}}} @{{{}}}", team.scout, team.bot, team.bo),
            },
            T0,
        )
        .unwrap();
    assert_eq!(
        events[0].payload["mentions"],
        serde_json::json!([team.bot, team.bo])
    );
}

#[test]
fn only_active_agents_are_let_in_or_out_and_an_open_project_takes_no_list() {
    let team = Team::new();
    let project = team.project();
    assert_eq!(
        team.refused(
            &team.human(),
            access(&project.id, AgentAccess::Selected, &[&team.bo]),
            T0
        ),
        "unprocessable"
    );
    assert_eq!(
        team.refused(
            &team.human(),
            Command::RemoveProjectAgent {
                project_id: project.id.clone(),
                member: "m_nobody".into(),
            },
            T0
        ),
        "not_found"
    );
    assert_eq!(
        team.refused(
            &team.human(),
            access(&project.id, AgentAccess::All, &[&team.bot]),
            T0
        ),
        "invalid"
    );
}

#[test]
fn a_deleted_project_comes_back_closed_to_the_same_agents_and_its_events_stay_hidden() {
    let team = Team::new();
    let project = team.project();
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    team.run(
        &team.human(),
        Command::DeleteProject {
            id: project.id.clone(),
        },
        T0,
    )
    .unwrap();
    // The delete carries the project's issues: an agent left out reads none of it.
    assert_eq!(leaks(&team, &team.scout, "First"), Vec::<String>::new());
    assert!(!leaks(&team, &team.bot, "First").is_empty());
    team.run(
        &team.human(),
        Command::RestoreProject {
            id: project.id.clone(),
        },
        T0,
    )
    .unwrap();
    let back = team.project();
    assert_eq!(back.agent_access, AgentAccess::Selected);
    assert_eq!(back.agents, std::slice::from_ref(&team.bot));

    let live = team.store.snapshot().unwrap();
    team.store.rebuild_projections().unwrap();
    assert_eq!(team.store.snapshot().unwrap(), live);
}

/// Everything an outsider could read of Ana's personal project, as text.
fn leaks(team: &Team, viewer: &str, marker: &str) -> Vec<String> {
    let mut found = vec![];
    let mut seen = |what: &str, value: serde_json::Value| {
        if value.to_string().contains(marker) {
            found.push(what.to_string());
        }
    };
    let (events, _) = team.store.events_after_for(viewer, 0, usize::MAX).unwrap();
    seen("sync", serde_json::json!(events));
    seen(
        "feed",
        serde_json::json!(team.store.feed(viewer, 0, usize::MAX).unwrap().events),
    );
    seen(
        "snapshot",
        serde_json::json!(team.store.snapshot_for(viewer).unwrap()),
    );
    found
}

#[test]
fn no_event_of_a_personal_project_reaches_anyone_outside_it() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    team.run(
        &team.human(),
        Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: key.clone(),
            body: format!("Secret plan details @{{{}}}", team.bot),
        },
        T0,
    )
    .unwrap();
    let marker = "ANA-1";
    // Bo and Scout, outside the project, see none of it, nor that it has issues.
    for outsider in [&team.bo, &team.scout] {
        assert_eq!(leaks(&team, outsider, marker), Vec::<String>::new());
        assert_eq!(leaks(&team, outsider, "Secret plan"), Vec::<String>::new());
        let snapshot = team.store.snapshot_for(outsider).unwrap();
        assert!(snapshot.projects.iter().all(|p| p.id != project.id));
        assert!(snapshot.issues.iter().all(|i| i.key != key));
    }
    // The owner and the invited agent see it all.
    for inside in [&team.ana, &team.bot] {
        let snapshot = team.store.snapshot_for(inside).unwrap();
        assert!(snapshot.issues.iter().any(|i| i.key == key));
        let (events, _) = team.store.events_after_for(inside, 0, usize::MAX).unwrap();
        assert!(events.iter().any(|e| e.issue_key.as_deref() == Some(&key)));
    }
    // The invited agent hears of the mention; nobody else does.
    let feed = team.store.feed(&team.bot, 0, 100).unwrap().events;
    assert!(feed.iter().any(|e| e.kind == events::COMMENT_CREATED));
}

#[test]
fn the_cursor_of_a_stream_passes_events_the_reader_may_not_see() {
    let team = Team::new();
    ana_secret(&team);
    let head = team.store.head_seq().unwrap();
    let (events, next) = team.store.events_after_for(&team.bo, head - 1, 10).unwrap();
    assert!(events.is_empty());
    assert_eq!(next, head);
}

#[test]
fn a_removed_agent_is_told_so_and_then_sees_nothing_more_of_the_project() {
    let team = Team::new();
    let (project, key) = ana_secret(&team);
    invite(&team, &team.ana, &project.id, &team.bot);
    team.run(
        &team.human(),
        Command::RemoveProjectAgent {
            project_id: project.id.clone(),
            member: team.bot.clone(),
        },
        T0,
    )
    .unwrap();
    let (events, _) = team
        .store
        .events_after_for(&team.bot, 0, usize::MAX)
        .unwrap();
    let in_project: Vec<_> = events
        .iter()
        .filter(|e| e.issue_key.as_deref() == Some(&key) || e.payload["id"] == project.id.as_str())
        .map(|e| e.kind.as_str())
        .collect();
    assert_eq!(in_project, [events::PROJECT_AGENT_REMOVED]);
}

#[test]
fn closing_a_project_after_the_fact_hides_its_past_from_the_agents_left_out_and_tells_them() {
    let team = Team::new();
    let project = team.project();
    let scout = Actor::Member(team.scout.clone());
    team.run(&team.human(), assign(&team.issue, &team.scout), T0)
        .unwrap();
    team.run(
        &Actor::Member(team.bo.clone()),
        Command::CreateComment {
            idempotency_key: None,
            attachments: vec![],
            reply_to: None,
            issue_key: team.issue.clone(),
            body: format!("Rollout notes @{{{}}}", team.scout),
        },
        T0,
    )
    .unwrap();
    let (before, cursor) = team
        .store
        .events_after_for(&team.scout, 0, usize::MAX)
        .unwrap();
    assert!(before
        .iter()
        .any(|e| e.issue_key.as_deref() == Some(&team.issue)));

    team.run(
        &team.human(),
        access(&project.id, AgentAccess::Selected, &[&team.bot]),
        T0,
    )
    .unwrap();
    let late = join_agent(&team, "Late");

    // Every trace of the project, its id or one of its issues.
    let traces = |viewer: &str| -> Vec<String> {
        let (events, _) = team.store.events_after_for(viewer, 0, usize::MAX).unwrap();
        let feed = team.store.feed(viewer, 0, usize::MAX).unwrap().events;
        let mut found: Vec<String> = events
            .iter()
            .chain(&feed)
            .filter(|e| {
                e.issue_key.as_deref() == Some(&team.issue)
                    || e.payload["id"] == project.id.as_str()
                    || e.payload["project_id"] == project.id.as_str()
            })
            .map(|e| e.kind.clone())
            .collect();
        found.extend(leaks(&team, viewer, "Rollout"));
        found.extend(leaks(&team, viewer, "First"));
        found
    };
    // Scout is told it was taken out, in the stream and in the feed, and
    // nothing else of the project reaches it.
    assert_eq!(
        traces(&team.scout),
        [events::PROJECT_AGENT_REMOVED, events::PROJECT_AGENT_REMOVED]
    );
    // An agent that joined after reads nothing of it from the start.
    assert_eq!(traces(&late), Vec::<String>::new());
    // Humans and the allowed agent keep everything.
    for viewer in [&team.ana, &team.bo, &team.bot] {
        assert!(!leaks(&team, viewer, "Rollout").is_empty());
    }
    let (ana_sees, _) = team
        .store
        .events_after_for(&team.ana, 0, usize::MAX)
        .unwrap();
    assert!(ana_sees
        .iter()
        .any(|e| e.kind == events::PROJECT_AGENT_ACCESS));

    // Opened again: Scout learns it from where its stream stood, and from its feed.
    team.run(
        &team.human(),
        access(&project.id, AgentAccess::All, &[]),
        T0,
    )
    .unwrap();
    let (after, _) = team
        .store
        .events_after_for(&team.scout, cursor, usize::MAX)
        .unwrap();
    let told = |e: &&crate::model::Event| {
        e.kind == events::PROJECT_AGENT_INVITED && e.payload["member"] == team.scout.as_str()
    };
    assert!(after.iter().any(|e| told(&e)));
    let feed = team.store.feed(&team.scout, 0, usize::MAX).unwrap().events;
    assert_eq!(feed.iter().filter(told).count(), 1);
    team.run(&scout, comment(&team.issue), T0).unwrap();
    // The one that joined while it was closed is let in too, and told so.
    let late_feed = team.store.feed(&late, 0, usize::MAX).unwrap().events;
    assert!(late_feed
        .iter()
        .any(|e| e.kind == events::PROJECT_AGENT_INVITED && e.payload["member"] == late.as_str()));
}
