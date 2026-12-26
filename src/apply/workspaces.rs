//! Workspaces: who is in one, and with which role.

use std::collections::BTreeMap;

use super::restore::{not_deleted_lately, restorable, undoable, RESTORE_WINDOW_MS};
use super::{image, required, Decision, Place, Who};
use crate::error::{Error, Result};
use crate::events::{
    self, Change, ImageChange, MemberJoined, ProjectDeleted, WorkspaceCreated,
    WorkspaceMemberAdded, WorkspaceMemberRemoved, WorkspaceRoleChanged, WorkspaceSeat,
    WorkspaceStanding, WorkspaceUpdated,
};
use crate::model::{Kind, MemberId, Membership, NewEvent, WorkspaceRole};
use crate::refusal;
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
             make another human an owner, or delete it, first"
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
        slug: free_slug(tx, now, slug)?,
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
    let mut failure = None;
    let slug = workspace::own_slug(&member.name, |slug| {
        slug_taken(tx, now, slug).unwrap_or_else(|e| {
            failure = Some(e);
            false
        })
    });
    if let Some(e) = failure {
        return Err(e);
    }
    let payload = WorkspaceCreated {
        id: workspace::new_id(),
        name: member.name.clone(),
        slug,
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
    avatar_image: Option<&str>,
) -> Result<Decision> {
    let place = owned(who, "changes its name, slug or picture")?;
    let change = |from: &str, to: String| {
        (from != to).then(|| Change {
            from: from.into(),
            to,
        })
    };
    let name = name.map(|n| required(n, "name")).transpose()?;
    let slug = match slug {
        Some(slug) if slug != place.slug => Some(free_slug(tx, now, slug)?),
        _ => None,
    };
    let avatar_image = match avatar_image {
        Some(uri) => {
            // An empty value removes the picture.
            let to = image(Some(uri))?.unwrap_or_default();
            let has = (tx.workspaces_of(&who.id)?.into_iter())
                .find(|w| w.id == place.id)
                .and_then(|w| w.avatar_image);
            (has.unwrap_or_default() != to).then_some(ImageChange { to })
        }
        None => None,
    };
    let payload = WorkspaceUpdated {
        id: place.id.clone(),
        name: name.and_then(|n| change(&place.name, n)),
        slug: slug.and_then(|s| change(&place.slug, s)),
        avatar_image,
    };
    if payload.name.is_none() && payload.slug.is_none() && payload.avatar_image.is_none() {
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

/// Everyone in it is out of it at once, and their personal projects there are
/// in nobody's sight. A shared project is work of the whole workspace: it goes
/// first, by its own delete or transfer.
pub(super) fn delete_workspace(tx: &mut dyn Tx, who: &Who, now: i64) -> Result<Decision> {
    let place = owned(who, "deletes it")?;
    require_no_shared_project(tx, now, place)?;
    let members = (tx.memberships(&place.id)?.into_iter())
        .filter(|m| m.ended_at.is_none())
        .map(|m| WorkspaceSeat {
            member: m.member_id,
            role: m.role,
        })
        .collect();
    let payload = WorkspaceStanding {
        id: place.id.clone(),
        name: place.name.clone(),
        slug: place.slug.clone(),
        members,
    };
    one(who
        .event(now, events::WORKSPACE_DELETED, &payload)?
        .in_workspace(&place.id))
}

/// Refused while the workspace has a shared project, or had one that can
/// still be restored to it.
fn require_no_shared_project(tx: &mut dyn Tx, now: i64, place: &Place) -> Result<()> {
    let name = &place.name;
    let listed = |projects: Vec<(String, String)>| {
        let projects: Vec<String> = (projects.into_iter())
            .map(|(key, name)| format!("{key} ({name})"))
            .collect();
        projects.join(", ")
    };
    let live: Vec<_> = (tx.workspace_projects(&place.id)?.into_iter())
        .filter(|p| p.owner_id.is_none())
        .map(|p| (p.key, p.name))
        .collect();
    if !live.is_empty() {
        return Err(Error::Unprocessable(format!(
            "{name} still has shared projects: {}. Transfer each of them to another workspace or \
             delete it first.",
            listed(live)
        )));
    }
    let mut lately = BTreeMap::new();
    let deletes = tx.events_of_kinds_since(&[events::PROJECT_DELETED], now - RESTORE_WINDOW_MS)?;
    for event in deletes {
        let project: ProjectDeleted = serde_json::from_value(event.payload)?;
        let here = tx.workspace_of_project(&project.id)?.as_ref() == Some(&place.id);
        if here {
            lately.insert(project.id, (project.key, project.name));
        }
    }
    if !lately.is_empty() {
        return Err(Error::Unprocessable(format!(
            "{} was deleted from {name} in the last ten minutes and can still be restored: delete \
             {name} once that time is over",
            listed(lately.into_values().collect())
        )));
    }
    Ok(())
}

/// The workspace comes back with everyone who was in it. For whoever was not,
/// one that was deleted is like one that never was.
pub(super) fn restore_workspace(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    slug: &str,
) -> Result<Decision> {
    who.require_human()?;
    let what = format!("workspace {slug}");
    if who.places.iter().any(|p| p.slug == slug) {
        return Err(Error::Conflict(format!("{what} is not deleted")));
    }
    let id = tx.workspace_by_slug(slug)?.map(|w| w.id);
    let deleted = undoable(
        tx,
        now,
        [events::WORKSPACE_DELETED, events::WORKSPACE_RESTORED],
        |e| id.is_some() && e.payload["id"].as_str() == id.as_deref(),
        &what,
    )?;
    let deleted: WorkspaceStanding = serde_json::from_value(deleted.payload)?;
    let seat = deleted.members.iter().find(|s| s.member == who.id);
    let seat = seat.ok_or_else(|| not_deleted_lately(&what))?;
    if seat.role != WorkspaceRole::Owner {
        return Err(only_an_owner(&deleted.name, "restores it"));
    }
    one(who
        .event(now, events::WORKSPACE_RESTORED, &deleted)?
        .in_workspace(&deleted.id))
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
    Err(only_an_owner(&place.name, what))
}

pub(super) fn only_an_owner(workspace: &str, what: &str) -> Error {
    Error::Forbidden(format!("only an owner of {workspace} {what}"))
}

fn membership(tx: &mut dyn Tx, workspace: &str, member: &str) -> Result<Option<Membership>> {
    let all = tx.memberships(workspace)?;
    Ok(all.into_iter().find(|m| m.member_id == member))
}

fn not_in(member: &str) -> Error {
    Error::NotFound(refusal::no_member(member))
}

/// Whether a workspace has this slug, or had it and can still come back.
fn slug_taken(tx: &mut dyn Tx, now: i64, slug: &str) -> Result<bool> {
    let has_it = tx.workspace_by_slug(slug)?;
    Ok(has_it.is_some_and(|w| w.deleted_at.is_none_or(|at| restorable(at, now))))
}

/// A slug as it is given, when it is neither reserved nor taken.
fn free_slug(tx: &mut dyn Tx, now: i64, slug: &str) -> Result<String> {
    workspace::valid_slug(slug)?;
    workspace::unreserved_slug(slug)?;
    if slug_taken(tx, now, slug)? {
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
    use crate::error::Result;
    use crate::events;
    use crate::model::{
        Actor, CodeKind, Command, Event, InboxMark, IssuePatch, Workspace, WorkspaceRole,
    };
    use crate::store::{Store, Viewer};
    use crate::workspace;

    fn kinds(written: &[Event]) -> Vec<&str> {
        written.iter().map(|e| e.kind.as_str()).collect()
    }

    #[test]
    fn whoever_joins_becomes_a_member_a_human_with_a_personal_project_and_the_first_owns_it() {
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
            let written = &log[joined..joined + 2];
            assert_eq!(
                kinds(written),
                [events::MEMBER_JOINED, events::WORKSPACE_MEMBER_ADDED]
            );
            assert_eq!(
                written[1].payload,
                serde_json::json!({ "id": workspace, "member": member, "role": role })
            );
            let places: Vec<_> = written.iter().map(|e| e.workspace_id.as_deref()).collect();
            assert_eq!(places, [None, Some(&*workspace)]);
            if *member != team.bot {
                let personal = &log[joined + 2];
                assert_eq!(personal.kind, events::PROJECT_CREATED);
                assert_eq!(personal.payload["owner_id"], member.as_str());
                assert_eq!(personal.workspace_id.as_deref(), Some(&*workspace));
            }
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
                    avatar_image: None,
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
                avatar_image: None,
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
            idempotency_key: None,
            issue_key: team.issue.clone(),
            body: "hi".into(),
            attachments: vec![],
            reply_to: None,
        };
        assert_eq!(team.refused(&scout, comment, T0 + 2), "forbidden");
    }

    #[test]
    fn whoever_comes_back_to_a_workspace_with_a_code_finds_the_personal_project_they_had() {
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
            assert_eq!(first.len(), usize::from(kind == CodeKind::Invite));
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

    const MINUTE: i64 = 60 * 1000;

    fn delete(team: &Team, slug: &str, now: i64) -> Result<Vec<Event>> {
        team.run_in(&team.human(), slug, Command::DeleteWorkspace, now)
    }

    fn restore(slug: &str) -> Command {
        Command::RestoreWorkspace { slug: slug.into() }
    }

    /// The projection of who is where and what is in it, as replay must give it.
    fn standing(team: &Team) -> String {
        let places = team.store.workspaces().unwrap();
        let of = |w: &Workspace| team.store.memberships(&w.id).unwrap();
        let there: Vec<_> = places.iter().map(of).collect();
        let mut snapshot = team.store.snapshot().unwrap();
        snapshot.seq = 0;
        format!("{places:?} {there:?} {snapshot:?}")
    }

    #[test]
    fn a_workspace_with_shared_projects_is_deleted_only_once_they_are_gone_for_good() {
        let team = Team::new();
        home(&team);
        let made = team.run_in(
            &team.human(),
            "home",
            Command::CreateProject {
                key: "HOU".into(),
                name: "House".into(),
            },
            T0,
        );
        let project = payload_id(&made.unwrap()[0]);

        let refused = delete(&team, "home", T0).unwrap_err();
        assert_eq!(refused.code(), "unprocessable");
        assert_eq!(
            refused.message(),
            "Home still has shared projects: HOU (House). Transfer each of them to another \
             workspace or delete it first."
        );

        let drop = Command::DeleteProject { id: project };
        team.run(&team.human(), drop, T0 + MINUTE).unwrap();
        let refused = delete(&team, "home", T0 + 2 * MINUTE).unwrap_err();
        assert_eq!(
            refused.message(),
            "HOU (House) was deleted from Home in the last ten minutes and can still be restored: \
             delete Home once that time is over"
        );
        assert_eq!(refused.code(), "unprocessable");

        delete(&team, "home", T0 + 12 * MINUTE).unwrap();
    }

    #[test]
    fn only_an_owner_deletes_a_workspace_and_then_it_is_there_for_nobody() {
        let team = Team::new();
        let id = home(&team);
        bring(&team, "home", &team.bo, CodeKind::Invite, "code");
        let bo = member(&team.bo);
        let refused = team.run_in(&bo, "home", Command::DeleteWorkspace, T0);
        assert_eq!(refused.unwrap_err().code(), "forbidden");
        let before = team.store.snapshot().unwrap().projects.len();

        let written = delete(&team, "home", T0 + 1).unwrap();

        assert_eq!(kinds(&written), [events::WORKSPACE_DELETED]);
        assert_eq!(written[0].workspace_id, Some(id.clone()));
        assert_eq!(present(&team, &id), []);
        let slugs = |member: &str| -> Vec<String> {
            let mine = team.store.workspaces_of(member).unwrap();
            mine.into_iter().map(|w| w.slug).collect()
        };
        assert_eq!(slugs(&team.ana), ["zirkular"]);
        assert_eq!(slugs(&team.bo), ["zirkular"]);
        assert_eq!(
            delete(&team, "home", T0 + 2).unwrap_err().code(),
            "not_found"
        );
        for viewer in [&team.ana, &team.bo] {
            let seen = team.store.snapshot_in(Viewer::everywhere(viewer)).unwrap();
            assert!(seen.projects.iter().all(|p| p.workspace_id != id));
        }
        // What was in it is kept, for the restore.
        assert_eq!(team.store.snapshot().unwrap().projects.len(), before);
        let live = standing(&team);
        team.store.rebuild_projections().unwrap();
        assert_eq!(standing(&team), live);
    }

    #[test]
    fn a_restore_brings_a_workspace_back_as_it_was_within_ten_minutes() {
        let team = Team::new();
        let id = home(&team);
        bring(&team, "home", &team.bo, CodeKind::Invite, "bo");
        bring(&team, "home", &team.bot, CodeKind::Connect, "bot");
        bring(&team, "home", &team.scout, CodeKind::Connect, "scout");
        let gone = Command::RemoveMember {
            member: team.scout.clone(),
        };
        team.run_in(&team.human(), "home", gone, T0).unwrap();
        let before = standing(&team);
        delete(&team, "home", T0 + 1).unwrap();
        let back = T0 + 1 + 10 * MINUTE;

        // Someone who was not in it learns nothing: the same as for no workspace.
        let refused = |actor: &Actor, slug: &str, now: i64| {
            let e = team.run(actor, restore(slug), now).unwrap_err();
            (e.code(), e.message())
        };
        let missing = |slug: &str| {
            let why = format!("workspace {slug} was not deleted in the last ten minutes");
            ("not_found", why)
        };
        assert_eq!(refused(&team.human(), "nope", back), missing("nope"));
        assert_eq!(refused(&team.human(), "home", back + 1), missing("home"));
        assert_eq!(refused(&member(&team.bo), "home", back).0, "forbidden");
        assert_eq!(refused(&member(&team.bot), "home", back).0, "human_only");
        assert_eq!(
            refused(&team.human(), "zirkular", back),
            ("conflict", "workspace zirkular is not deleted".into())
        );

        let written = team.run(&team.human(), restore("home"), back).unwrap();

        assert_eq!(kinds(&written), [events::WORKSPACE_RESTORED]);
        assert_eq!(written[0].workspace_id, Some(id));
        assert_eq!(standing(&team), before);
        team.store.rebuild_projections().unwrap();
        assert_eq!(standing(&team), before);
        // One delete is undone once.
        let again = refused(&team.human(), "home", back);
        assert_eq!(again.1, "workspace home is not deleted");
    }

    #[test]
    fn a_stranger_cannot_tell_a_deleted_workspace_from_one_that_never_was() {
        let team = Team::new();
        home(&team);
        for slug in ["home", "nope"] {
            let why = team.run(&member(&team.bo), restore(slug), T0 + 1);
            assert_eq!(
                why.unwrap_err().message(),
                format!("workspace {slug} was not deleted in the last ten minutes")
            );
        }
        delete(&team, "home", T0).unwrap();
        let why = team.run(&member(&team.bo), restore("home"), T0 + 1);
        assert_eq!(
            why.unwrap_err().message(),
            "workspace home was not deleted in the last ten minutes"
        );
    }

    #[test]
    fn a_deleted_workspace_keeps_its_slug_while_it_can_come_back() {
        let team = Team::new();
        let id = home(&team);
        delete(&team, "home", T0).unwrap();
        let last = T0 + 10 * MINUTE;
        let bo = member(&team.bo);
        let taken = team.run(&bo, create("Bo", "home"), last).unwrap_err();
        assert_eq!(taken.code(), "conflict");
        let rename = Command::UpdateWorkspace {
            name: None,
            slug: Some("home".into()),
            avatar_image: None,
        };
        assert_eq!(team.refused(&team.human(), rename, last), "conflict");

        let made = team.run(&bo, create("Bo", "home"), last + 1).unwrap();

        let new = payload_id(&made[0]);
        assert_ne!(new, id);
        assert_eq!(
            present(&team, &new),
            [(team.bo.clone(), WorkspaceRole::Owner)]
        );
        let live = standing(&team);
        team.store.rebuild_projections().unwrap();
        assert_eq!(standing(&team), live);
    }

    #[test]
    fn an_account_ended_while_its_workspace_was_deleted_does_not_come_back_with_it() {
        let team = Team::new();
        let id = home(&team);
        bring(&team, "home", &team.bo, CodeKind::Invite, "bo");
        delete(&team, "home", T0).unwrap();
        let end = Command::EndAccount {
            id: team.bo.clone(),
        };
        team.run(&Actor::System, end, T0 + 1).unwrap();

        let written = team.run(&team.human(), restore("home"), T0 + 2).unwrap();

        assert_eq!(
            kinds(&written),
            [events::WORKSPACE_RESTORED, events::WORKSPACE_MEMBER_REMOVED]
        );
        assert_eq!(
            present(&team, &id),
            [(team.ana.clone(), WorkspaceRole::Owner)]
        );
    }

    #[test]
    fn a_code_of_a_deleted_workspace_lets_nobody_in_whoever_made_it() {
        let team = Team::new();
        home(&team);
        let code = |by: &Actor, plain: &str| {
            let code_hash = hashed(plain);
            let make = Command::CreateInvite {
                code_hash: code_hash.clone(),
            };
            team.run_in(by, "home", make, T0).unwrap();
            Command::JoinWorkspace {
                kind: CodeKind::Invite,
                code_hash,
            }
        };
        let joins = [
            code(&team.human(), "hers"),
            code(&Actor::System, "operator"),
        ];
        delete(&team, "home", T0).unwrap();
        let bo = member(&team.bo);
        for join in &joins {
            let why = team.run(&bo, join.clone(), T0 + 1).unwrap_err();
            assert_eq!(why.code(), "conflict");
            assert_eq!(
                why.message(),
                "the workspace of this invite code was deleted: ask for a new one"
            );
        }
        team.run(&team.human(), restore("home"), T0 + 2).unwrap();
        team.run(&bo, joins[1].clone(), T0 + 3).unwrap();
    }

    #[test]
    fn the_operator_ends_the_account_of_the_last_owner_of_a_deleted_workspace() {
        let team = Team::new();
        let made = team.run(&member(&team.bo), create("Bo", "bo"), T0);
        made.unwrap();
        let end = || Command::EndAccount {
            id: team.bo.clone(),
        };
        let why = team.run(&Actor::System, end(), T0).unwrap_err();
        assert_eq!(why.code(), "unprocessable");

        let delete = team.run_in(&Actor::System, "bo", Command::DeleteWorkspace, T0);
        assert_eq!(kinds(&delete.unwrap()), [events::WORKSPACE_DELETED]);
        team.run(&Actor::System, end(), T0 + 1).unwrap();

        let account = team.store.member(&team.bo).unwrap().unwrap();
        assert!(account.revoked_at.is_some());
    }
}
