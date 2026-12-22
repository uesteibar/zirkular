//! Workspaces: who is in one, and with which role.

use super::{required, Decision, Place, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, Change, MemberJoined, WorkspaceCreated, WorkspaceMemberAdded, WorkspaceMemberRemoved,
    WorkspaceRoleChanged, WorkspaceUpdated,
};
use crate::model::{Kind, MemberId, Membership, NewEvent, WorkspaceRole};
use crate::store::Tx;
use crate::workspace;

/// The owners a workspace has now.
pub(super) fn owners(tx: &mut dyn Tx, workspace: &str) -> Result<Vec<MemberId>> {
    Ok(tx
        .memberships(workspace)?
        .into_iter()
        .filter(|m| m.ended_at.is_none() && m.role == WorkspaceRole::Owner)
        .map(|m| m.member_id)
        .collect())
}

/// An account comes in to a workspace. A human who finds no owner there
/// becomes it, so that a workspace with humans always has one.
pub(super) fn member_added(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    workspace: &str,
    member: &str,
    kind: Kind,
) -> Result<NewEvent> {
    let role = if kind == Kind::Human && owners(tx, workspace)?.is_empty() {
        WorkspaceRole::Owner
    } else {
        WorkspaceRole::Member
    };
    let payload = WorkspaceMemberAdded {
        id: workspace.into(),
        member: member.into(),
        role,
    };
    Ok(who
        .event(now, events::WORKSPACE_MEMBER_ADDED, &payload)?
        .in_workspace(workspace))
}

pub(super) fn member_removed(
    who: &Who,
    now: i64,
    workspace: &str,
    member: &str,
) -> Result<NewEvent> {
    let payload = WorkspaceMemberRemoved {
        id: workspace.into(),
        member: member.into(),
    };
    Ok(who
        .event(now, events::WORKSPACE_MEMBER_REMOVED, &payload)?
        .in_workspace(workspace))
}

/// Refused when `member` is the only one of `owners`.
pub(super) fn require_another_owner(
    owners: &[MemberId],
    member: &str,
    workspace: &str,
) -> Result<()> {
    if owners == [member] {
        return Err(Error::Unprocessable(format!(
            "{member} is the last owner of {workspace}, and a workspace keeps at least one: \
             make another human an owner first"
        )));
    }
    Ok(())
}

pub(super) fn create_workspace(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: &str,
    slug: &str,
) -> Result<Decision> {
    who.require_human()?;
    if who.kind.is_none() {
        return Err(Error::Forbidden(
            "a workspace is made by the human who will own it".into(),
        ));
    }
    let payload = WorkspaceCreated {
        id: workspace::new_id(),
        name: required(name, "name")?,
        slug: free_slug(tx, slug)?,
    };
    let created = who
        .event(now, events::WORKSPACE_CREATED, &payload)?
        .in_workspace(&payload.id);
    let owner = member_added(tx, who, now, &payload.id, &who.id, Kind::Human)?;
    Ok(Decision {
        events: vec![created, owner],
        ..Decision::default()
    })
}

/// The workspace of their own a new human account gets, named after the person.
pub(super) fn own_workspace(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    member: &MemberJoined,
) -> Result<Vec<NewEvent>> {
    let taken = tx.workspaces()?;
    let payload = WorkspaceCreated {
        id: workspace::new_id(),
        name: member.name.clone(),
        slug: workspace::own_slug(&member.name, |slug| taken.iter().any(|w| w.slug == slug)),
    };
    let created = who
        .event(now, events::WORKSPACE_CREATED, &payload)?
        .in_workspace(&payload.id);
    let owner = member_added(tx, who, now, &payload.id, &member.id, Kind::Human)?;
    Ok(vec![created, owner])
}

pub(super) fn update_workspace(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: Option<&str>,
    slug: Option<&str>,
) -> Result<Decision> {
    let place = owned(who, "changes its name or slug")?;
    let change = |from: &str, to: String| {
        (from != to).then(|| Change {
            from: from.into(),
            to,
        })
    };
    let name = name.map(|n| required(n, "name")).transpose()?;
    let slug = match slug {
        Some(slug) if slug != place.slug => Some(free_slug(tx, slug)?),
        _ => None,
    };
    let payload = WorkspaceUpdated {
        id: place.id.clone(),
        name: name.and_then(|n| change(&place.name, n)),
        slug: slug.and_then(|s| change(&place.slug, s)),
    };
    if payload.name.is_none() && payload.slug.is_none() {
        return Ok(Decision::default());
    }
    one(who
        .event(now, events::WORKSPACE_UPDATED, &payload)?
        .in_workspace(&place.id))
}

pub(super) fn set_role(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    member: &str,
    role: WorkspaceRole,
) -> Result<Decision> {
    let place = owned(who, "changes a role")?;
    let membership = membership(tx, &place.id, member)?
        .filter(|m| m.ended_at.is_none())
        .ok_or_else(|| not_in(member))?;
    if membership.role == role {
        return Ok(Decision::default());
    }
    if role == WorkspaceRole::Owner {
        if tx.member(member)?.is_some_and(|m| m.kind == Kind::Agent) {
            return Err(Error::Unprocessable(format!(
                "{member} is an agent: an owner is a human"
            )));
        }
    } else {
        require_another_owner(&owners(tx, &place.id)?, member, &place.name)?;
    }
    let payload = WorkspaceRoleChanged {
        id: place.id.clone(),
        member: member.into(),
        from: membership.role,
        to: role,
    };
    one(who
        .event(now, events::WORKSPACE_ROLE_CHANGED, &payload)?
        .in_workspace(&place.id))
}

pub(super) fn remove_member(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    member: &str,
) -> Result<Decision> {
    let place = owned(who, "removes a member")?;
    let membership = membership(tx, &place.id, member)?.ok_or_else(|| not_in(member))?;
    if membership.ended_at.is_some() {
        return Ok(Decision::default());
    }
    require_another_owner(&owners(tx, &place.id)?, member, &place.name)?;
    one(member_removed(who, now, &place.id, member)?)
}

fn one(event: NewEvent) -> Result<Decision> {
    Ok(Decision {
        events: vec![event],
        ..Decision::default()
    })
}

/// The workspace the command runs in, when the actor owns it.
fn owned<'a>(who: &'a Who, what: &str) -> Result<&'a Place> {
    who.require_human()?;
    let place = who.place()?;
    if place.owner {
        return Ok(place);
    }
    Err(Error::Forbidden(format!(
        "only an owner of {} {what}",
        place.name
    )))
}

fn membership(tx: &mut dyn Tx, workspace: &str, member: &str) -> Result<Option<Membership>> {
    let all = tx.memberships(workspace)?;
    Ok(all.into_iter().find(|m| m.member_id == member))
}

fn not_in(member: &str) -> Error {
    Error::NotFound(format!("member {member} not found"))
}

/// A slug as it is given, when no workspace has it.
fn free_slug(tx: &mut dyn Tx, slug: &str) -> Result<String> {
    workspace::valid_slug(slug)?;
    if tx.workspaces()?.iter().any(|w| w.slug == slug) {
        return Err(Error::Conflict(format!(
            "the slug {slug} is taken: choose another"
        )));
    }
    Ok(slug.into())
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{hashed, payload_id, Team, T0};
    use crate::apply::fixtures::ByKey;
    use crate::events;
    use crate::model::{Actor, CodeKind, Command, Event, InboxMark, IssuePatch, WorkspaceRole};
    use crate::store::Store;
    use crate::workspace;

    fn kinds(written: &[Event]) -> Vec<&str> {
        written.iter().map(|e| e.kind.as_str()).collect()
    }

    #[test]
    fn whoever_joins_becomes_a_member_with_a_personal_project_there_and_the_first_human_owns_it() {
        let team = Team::new();
        let log = team.store.events_after(0, 100).unwrap();
        let workspace = payload_id(&log[0]);

        for (member, role) in [
            (&team.ana, "owner"),
            (&team.bo, "member"),
            (&team.bot, "member"),
        ] {
            let joined = log
                .iter()
                .position(|e| e.kind == events::MEMBER_JOINED && payload_id(e) == *member)
                .unwrap();
            let written = &log[joined..joined + 3];
            assert_eq!(
                kinds(written),
                [
                    events::MEMBER_JOINED,
                    events::WORKSPACE_MEMBER_ADDED,
                    events::PROJECT_CREATED
                ]
            );
            assert_eq!(
                written[1].payload,
                serde_json::json!({ "id": workspace, "member": member, "role": role })
            );
            assert_eq!(written[2].payload["owner_id"], member.as_str());
            let places: Vec<_> = written.iter().map(|e| e.workspace_id.as_deref()).collect();
            assert_eq!(places, [None, Some(&*workspace), Some(&*workspace)]);
        }
    }

    #[test]
    fn what_a_member_makes_belongs_to_their_workspace() {
        let team = Team::new();
        let workspace = team.store.workspaces_of(&team.ana).unwrap()[0].id.clone();
        let mark = InboxMark::asked(&team.issue, 1, 0);
        for command in [
            Command::CreateProject {
                key: "NEW".into(),
                name: "New".into(),
            },
            Command::CreateLabel { name: "bug".into() },
            Command::MarkInbox { marks: vec![mark] },
        ] {
            let written = team.run(&team.human(), command, T0).unwrap();
            assert_eq!(written[0].workspace_id.as_ref(), Some(&workspace));
        }

        let codes = [
            (CodeKind::Invite, Some(workspace.clone())),
            (CodeKind::Connect, Some(workspace)),
            (CodeKind::Pair, None),
        ];
        for (kind, expected) in codes {
            let code_hash = hashed(kind.as_str());
            let command = match kind {
                CodeKind::Invite => Command::CreateInvite { code_hash },
                CodeKind::Connect => Command::CreateConnectCode { code_hash },
                CodeKind::Pair => Command::CreatePairingCode { code_hash },
            };
            team.run(&team.human(), command, T0).unwrap();
            let code = team.store.code(kind, &hashed(kind.as_str())).unwrap();
            assert_eq!(code.unwrap().workspace_id, expected);
        }
    }

    /// Ana's second workspace, "Home".
    fn home(team: &Team) -> String {
        let created = team.run(&team.human(), create("Home", "home"), T0).unwrap();
        payload_id(&created[0])
    }

    fn create(name: &str, slug: &str) -> Command {
        Command::CreateWorkspace {
            name: name.into(),
            slug: slug.into(),
        }
    }

    fn member(id: &str) -> Actor {
        Actor::Member(id.into())
    }

    /// Who is in a workspace now, with their role.
    fn present(team: &Team, workspace: &str) -> Vec<(String, WorkspaceRole)> {
        let all = team.store.memberships(workspace).unwrap();
        let now = all.into_iter().filter(|m| m.ended_at.is_none());
        now.map(|m| (m.member_id, m.role)).collect()
    }

    /// `who` comes in to a workspace of Ana's with a new code.
    fn bring(team: &Team, slug: &str, who: &str, kind: CodeKind, code: &str) {
        let code_hash = hashed(&format!("{who} {code}"));
        let command = match kind {
            CodeKind::Invite => Command::CreateInvite {
                code_hash: code_hash.clone(),
            },
            _ => Command::CreateConnectCode {
                code_hash: code_hash.clone(),
            },
        };
        team.run_in(&team.human(), slug, command, T0).unwrap();
        team.run(&member(who), Command::JoinWorkspace { kind, code_hash }, T0)
            .unwrap();
    }

    #[test]
    fn a_human_creates_a_workspace_owns_it_and_has_a_personal_project_there() {
        let team = Team::new();
        let written = team
            .run(&team.human(), create(" Home ", "home"), T0)
            .unwrap();
        assert_eq!(
            kinds(&written),
            [
                events::WORKSPACE_CREATED,
                events::WORKSPACE_MEMBER_ADDED,
                events::PROJECT_CREATED
            ]
        );
        let id = payload_id(&written[0]);
        assert_eq!(written[0].payload["name"], "Home");
        assert!(written.iter().all(|e| e.workspace_id.as_ref() == Some(&id)));
        assert_eq!(
            present(&team, &id),
            [(team.ana.clone(), WorkspaceRole::Owner)]
        );
        let mine = team.store.workspaces_of(&team.ana).unwrap();
        let slugs: Vec<_> = mine.iter().map(|w| w.slug.as_str()).collect();
        assert_eq!(slugs, [workspace::FIRST_SLUG, "home"]);
    }

    #[test]
    fn a_workspace_needs_a_free_well_formed_slug_a_name_and_a_human() {
        let team = Team::new();
        home(&team);
        for (slug, code) in [
            ("home", "conflict"),
            ("a", "invalid"),
            ("Work", "invalid"),
            ("my_work", "invalid"),
            ("-work", "invalid"),
            (&"a".repeat(33), "invalid"),
        ] {
            let refused = team.refused(&team.human(), create("Work", slug), T0);
            assert_eq!(refused, code, "{slug}");
        }
        assert_eq!(
            team.refused(&team.human(), create(" ", "work"), T0),
            "invalid"
        );
        let by_agent = team.refused(&team.agent(), create("Work", "work"), T0);
        assert_eq!(by_agent, "human_only");
        assert_eq!(
            team.refused(&Actor::System, create("Work", "work"), T0),
            "forbidden"
        );
    }

    #[test]
    fn only_owners_rename_a_workspace_change_roles_and_remove_members() {
        let team = Team::new();
        let commands = || {
            [
                Command::UpdateWorkspace {
                    name: Some("Studio".into()),
                    slug: Some("studio".into()),
                },
                Command::SetWorkspaceRole {
                    member: team.bo.clone(),
                    role: WorkspaceRole::Owner,
                },
                Command::RemoveMember {
                    member: team.scout.clone(),
                },
            ]
        };
        let head = team.store.head_seq().unwrap();
        for (by, refusal) in [(&team.bo, "forbidden"), (&team.bot, "human_only")] {
            for command in commands() {
                assert_eq!(team.refused(&member(by), command, T0), refusal);
            }
        }
        assert_eq!(team.store.head_seq().unwrap(), head);

        for command in commands() {
            team.run(&team.human(), command, T0).unwrap();
        }
        let studio = team.store.workspaces_of(&team.bo).unwrap().remove(0);
        assert_eq!(
            (&*studio.name, &*studio.slug, studio.role),
            ("Studio", "studio", WorkspaceRole::Owner)
        );
        assert!(team.store.workspaces_of(&team.scout).unwrap().is_empty());
    }

    #[test]
    fn a_change_that_says_what_is_already_so_writes_nothing() {
        let team = Team::new();
        for command in [
            Command::UpdateWorkspace {
                name: Some(workspace::FIRST_NAME.into()),
                slug: Some(workspace::FIRST_SLUG.into()),
            },
            Command::SetWorkspaceRole {
                member: team.bo.clone(),
                role: WorkspaceRole::Member,
            },
        ] {
            assert_eq!(team.run(&team.human(), command, T0).unwrap(), []);
        }
    }

    #[test]
    fn the_last_owner_stays_one_until_someone_else_is_and_an_agent_never_is() {
        let team = Team::new();
        let set = |member: &str, role| Command::SetWorkspaceRole {
            member: member.into(),
            role,
        };
        let remove = |member: &str| Command::RemoveMember {
            member: member.into(),
        };
        let (ana, bo) = (member(&team.ana), member(&team.bo));

        for command in [set(&team.ana, WorkspaceRole::Member), remove(&team.ana)] {
            assert_eq!(team.refused(&ana, command, T0), "unprocessable");
        }
        let end = Command::EndAccount {
            id: team.ana.clone(),
        };
        assert_eq!(team.refused(&Actor::System, end, T0), "unprocessable");
        let agent = set(&team.bot, WorkspaceRole::Owner);
        assert_eq!(team.refused(&ana, agent, T0), "unprocessable");

        team.run(&ana, set(&team.bo, WorkspaceRole::Owner), T0)
            .unwrap();
        team.run(&ana, remove(&team.ana), T0).unwrap();
        let workspace = team.store.workspaces().unwrap().remove(0).id;
        let owners: Vec<_> = present(&team, &workspace)
            .into_iter()
            .filter(|(_, role)| *role == WorkspaceRole::Owner)
            .collect();
        assert_eq!(owners, [(team.bo.clone(), WorkspaceRole::Owner)]);
        assert_eq!(team.refused(&bo, remove(&team.bo), T0), "unprocessable");
    }

    #[test]
    fn a_removed_member_leaves_nothing_in_their_name_and_keeps_the_account() {
        let team = Team::new();
        let scout = member(&team.scout);
        let assign = Command::UpdateIssue {
            key: team.issue.clone(),
            patch: IssuePatch {
                assignee_id: Some(Some(team.scout.clone())),
                ..IssuePatch::default()
            },
        };
        team.run(&team.human(), assign, T0).unwrap();
        let claim = Command::ClaimIssue {
            key: team.issue.clone(),
            session: "s1".into(),
            label: None,
            url: None,
            ttl_secs: None,
        };
        team.run(&scout, claim, T0).unwrap();

        let written = team
            .run(
                &team.human(),
                Command::RemoveMember {
                    member: team.scout.clone(),
                },
                T0 + 1,
            )
            .unwrap();

        assert_eq!(written[0].kind, events::WORKSPACE_MEMBER_REMOVED);
        let issue = team
            .store
            .issue(&team.store.id_of(&team.issue))
            .unwrap()
            .unwrap();
        assert_eq!((issue.assignee_id, issue.claim), (None, None));
        let account = team.store.member(&team.scout).unwrap().unwrap();
        assert_eq!(account.revoked_at, None);
        // In no workspace now, they are told that and not whether the key exists.
        let comment = Command::CreateComment {
            issue_key: team.issue.clone(),
            body: "hi".into(),
            attachments: vec![],
            reply_to: None,
        };
        assert_eq!(team.refused(&scout, comment, T0 + 2), "forbidden");
    }

    #[test]
    fn a_member_joins_another_workspace_with_a_code_and_comes_back_to_the_same_personal_project() {
        let team = Team::new();
        let home = home(&team);
        for (who, kind) in [(&team.bo, CodeKind::Invite), (&team.bot, CodeKind::Connect)] {
            let personal = || -> Vec<String> {
                let all = team.store.projects().unwrap();
                all.into_iter()
                    .filter(|p| p.owner_id.as_ref() == Some(who) && p.workspace_id == home)
                    .map(|p| p.id)
                    .collect()
            };
            bring(&team, "home", who, kind, "first");
            let first = personal();
            assert_eq!(first.len(), 1);
            let remove = Command::RemoveMember {
                member: who.clone(),
            };
            team.run_in(&team.human(), "home", remove, T0).unwrap();
            assert_eq!(team.store.workspaces_of(who).unwrap().len(), 1);

            bring(&team, "home", who, kind, "again");
            assert_eq!(team.store.workspaces_of(who).unwrap().len(), 2);
            assert_eq!(personal(), first);
        }
    }

    #[test]
    fn a_code_for_a_workspace_one_is_already_in_is_refused_and_stays_unused() {
        let team = Team::new();
        let code_hash = hashed("connect");
        let make = Command::CreateConnectCode {
            code_hash: code_hash.clone(),
        };
        team.run(&team.human(), make, T0).unwrap();
        let join = |kind| Command::JoinWorkspace {
            kind,
            code_hash: code_hash.clone(),
        };
        let connect = join(CodeKind::Connect);
        assert_eq!(team.refused(&team.agent(), connect, T0), "conflict");
        let code = team.store.code(CodeKind::Connect, &code_hash).unwrap();
        assert_eq!(code.unwrap().used_at, None);
        // Each kind of code is for its own kind of member.
        for (who, kind) in [
            (team.human(), CodeKind::Connect),
            (team.agent(), CodeKind::Invite),
        ] {
            assert_eq!(team.refused(&who, join(kind), T0), "forbidden");
        }
    }

    #[test]
    fn a_code_stops_working_when_its_maker_leaves_the_workspace() {
        let team = Team::new();
        let code_hash = hashed("kept for later");
        let make = Command::CreateInvite {
            code_hash: code_hash.clone(),
        };
        team.run(&member(&team.bo), make, T0).unwrap();
        let remove = Command::RemoveMember {
            member: team.bo.clone(),
        };
        team.run(&team.human(), remove, T0).unwrap();

        let back = Command::JoinWorkspace {
            kind: CodeKind::Invite,
            code_hash: code_hash.clone(),
        };
        assert_eq!(team.refused(&member(&team.bo), back, T0), "conflict");
        let someone_new = Command::AcceptInvite {
            code_hash,
            name: "Cy Park".into(),
            email: "cy@example.com".into(),
            password_hash: "hash".into(),
        };
        assert_eq!(team.refused(&Actor::System, someone_new, T0), "conflict");
    }

    #[test]
    fn a_member_of_two_workspaces_must_say_which_and_one_they_are_not_in_is_not_found() {
        let team = Team::new();
        home(&team);
        let label = || Command::CreateLabel { name: "bug".into() };

        let refused = team.run(&team.human(), label(), T0).unwrap_err();
        assert_eq!(refused.code(), "invalid");
        assert_eq!(
            refused.message(),
            "You are in 2 workspaces, so say which one: add workspace. \
             Yours: zirkular (Zirkular), home (Home)."
        );
        let not_mine = team.run_in(&member(&team.bo), "home", label(), T0);
        let not_there = team.run_in(&member(&team.bo), "nowhere", label(), T0);
        assert_eq!(not_mine.unwrap_err().code(), "not_found");
        assert_eq!(not_there.unwrap_err().code(), "not_found");
        team.run_in(&team.human(), "home", label(), T0).unwrap();
        assert_eq!(team.store.labels().unwrap()[0].workspace, "home");
    }

    #[test]
    fn only_the_operator_ends_an_account_and_it_leaves_every_workspace() {
        let team = Team::new();
        home(&team);
        bring(&team, "home", &team.bot, CodeKind::Connect, "code");
        let end = || Command::EndAccount {
            id: team.bot.clone(),
        };
        assert_eq!(team.refused(&team.human(), end(), T0), "forbidden");

        let written = team.run(&Actor::System, end(), T0).unwrap();
        assert_eq!(
            kinds(&written),
            [
                events::WORKSPACE_MEMBER_REMOVED,
                events::WORKSPACE_MEMBER_REMOVED,
                events::MEMBER_REVOKED
            ]
        );
        assert!(team.store.workspaces_of(&team.bot).unwrap().is_empty());
        let account = team.store.member(&team.bot).unwrap().unwrap();
        assert!(account.revoked_at.is_some());
    }
}
