//! Workspaces: who is in one, and with which role.

use super::Who;
use crate::error::Result;
use crate::events::{self, WorkspaceMemberAdded};
use crate::model::{Kind, MemberId, NewEvent, WorkspaceRole};
use crate::store::Tx;

/// The owners a workspace has now.
fn owners(tx: &mut dyn Tx, workspace: &str) -> Result<Vec<MemberId>> {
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

#[cfg(test)]
mod tests {
    use super::super::fixtures::{hashed, payload_id, Team, T0};
    use crate::events;
    use crate::model::{CodeKind, Command, Event, InboxMark};
    use crate::store::Store;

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
        let mark = InboxMark {
            issue_key: team.issue.clone(),
            read_through: 1,
            archived_through: 0,
        };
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
}
