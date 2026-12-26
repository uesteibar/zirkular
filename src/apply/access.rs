//! Who gets in: invites, connect codes and signup, and ending an account.
//!
//! A code is the credential of whoever redeems it, so redeeming is open to any
//! actor. Making one is for humans, and ending an account for the operator.

use super::workspaces::{self, member_added, own_workspace, owners};
use super::{glyph, human_account, join_agent, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, MemberRevoked};
use crate::model::{Code, CodeKind, CodeProblem, Effect, Kind, WorkspaceId, SYSTEM_ACTOR};
use crate::refusal;
use crate::store::Tx;

pub(super) fn create_code(
    who: &Who,
    now: i64,
    kind: CodeKind,
    code_hash: &str,
) -> Result<Decision> {
    who.require_human()?;
    if code_hash.is_empty() {
        return Err(Error::Invalid("code hash is required".into()));
    }
    let workspace_id = match kind {
        CodeKind::Invite | CodeKind::Connect => Some(who.place()?.id.clone()),
        CodeKind::Pair => None,
    };
    let code = Code {
        workspace_id,
        kind,
        created_by: who.id.clone(),
        created_at: now,
        expires_at: now + kind.ttl_ms(),
        used_at: None,
    };
    Ok(Decision {
        effects: vec![Effect::IssueCode {
            code_hash: code_hash.to_string(),
            code,
        }],
        ..Decision::default()
    })
}

/// What an agent's human does about a connect code that was refused.
const NEW_CONNECT_CODE: &str = "your human gets a new one at `/connect` on this server";

/// What a good code gives: the workspace it lets in to, and who made it.
struct Redeemed {
    workspace: WorkspaceId,
    made_by: String,
}

/// A code is good when it exists, was not used, has not expired, and whoever
/// made it is still in its workspace.
fn redeemable(tx: &mut dyn Tx, kind: CodeKind, code_hash: &str, now: i64) -> Result<Redeemed> {
    let name = kind.as_str();
    // An agent is told where its human gets another; a human already knows whom to ask.
    let (also, ask) = match kind {
        CodeKind::Connect => (format!(": {NEW_CONNECT_CODE}"), NEW_CONNECT_CODE),
        _ => (String::new(), "ask for a new one"),
    };
    let code = tx
        .code(kind, code_hash)?
        .ok_or_else(|| Error::NotFound(format!("{name} code not found{also}")))?;
    let there = match &code.workspace_id {
        Some(id) if tx.workspaces()?.iter().any(|w| w.id == *id) => Some(tx.memberships(id)?),
        _ => None,
    };
    let why = match (code.entry_problem(there.as_deref(), now), code.workspace_id) {
        (None, Some(workspace)) => {
            return Ok(Redeemed {
                workspace,
                made_by: code.created_by,
            })
        }
        (Some(CodeProblem::Used), _) => format!("this {name} code was already used{also}"),
        (Some(CodeProblem::Expired), _) => format!("this {name} code has expired{also}"),
        _ if there.is_none() => {
            format!("the workspace of this {name} code was deleted: {ask}")
        }
        _ => format!("whoever made this {name} code left the workspace: {ask}"),
    };
    Err(Error::Conflict(why))
}

pub(super) fn accept_invite(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    code_hash: &str,
    name: &str,
    email: &str,
    password_hash: &str,
) -> Result<Decision> {
    let workspace = redeemable(tx, CodeKind::Invite, code_hash, now)?.workspace;
    let (mut decision, member) = human_account(tx, who, now, name, email, None, password_hash)?;
    // Whoever finds no owner in there becomes it, and that one is theirs.
    let has_owner = !owners(tx, &workspace)?.is_empty();
    let came_in = member_added(tx, who, now, &workspace, &member.id, Kind::Human)?;
    decision.events.push(came_in);
    if has_owner {
        let own = own_workspace(tx, who, now, &member)?;
        decision.events.extend(own);
    }
    decision.effects.push(Effect::UseCode {
        code_hash: code_hash.to_string(),
        at: now,
    });
    Ok(decision)
}

/// A new account in a workspace of its own and in no other. Whether anyone may
/// have one is the server's to decide (`ZIRKULAR_OPEN_SIGNUP`), so nobody
/// signed in gives this command.
pub(super) fn sign_up(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    name: &str,
    email: &str,
    role: Option<&str>,
    password_hash: &str,
) -> Result<Decision> {
    who.require_human()?;
    if who.kind.is_some() {
        return Err(Error::Forbidden(
            "you already have an account: make a workspace, or invite the person to one".into(),
        ));
    }
    let (mut decision, member) = human_account(tx, who, now, name, email, role, password_hash)?;
    let own = own_workspace(tx, who, now, &member)?;
    decision.events.extend(own);
    Ok(decision)
}

#[allow(clippy::too_many_arguments)]
pub(super) fn connect(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    code_hash: &str,
    name: &str,
    avatar: &str,
    avatar_image: Option<&str>,
    token_hash: &str,
) -> Result<Decision> {
    let Redeemed { workspace, made_by } = redeemable(tx, CodeKind::Connect, code_hash, now)?;
    if token_hash.is_empty() {
        return Err(Error::Invalid("token hash is required".into()));
    }
    // Everything about the agent is checked before the code is spent.
    glyph(avatar)?;
    // A code of the operator's was made by no member.
    let connected_by = (made_by != SYSTEM_ACTOR).then_some(made_by);
    let (mut decision, id) = join_agent(
        tx,
        who,
        now,
        &workspace,
        name,
        avatar,
        avatar_image,
        connected_by,
    )?;
    decision.effects.push(Effect::Token {
        member_id: id,
        secret_hash: token_hash.to_string(),
        at: now,
    });
    decision.effects.push(Effect::UseCode {
        code_hash: code_hash.to_string(),
        at: now,
    });
    Ok(decision)
}

/// Whoever is signed in comes in to a code's workspace, as the account they
/// have. The code stays unused when they are already in it.
pub(super) fn join_workspace(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    kind: CodeKind,
    code_hash: &str,
) -> Result<Decision> {
    let member = match (kind, who.kind) {
        (CodeKind::Invite, Some(Kind::Human)) => Kind::Human,
        (CodeKind::Connect, Some(Kind::Agent)) => Kind::Agent,
        _ => {
            return Err(Error::Forbidden(
                "a human comes in with an invite and an agent with a connect code".into(),
            ))
        }
    };
    let workspace = redeemable(tx, kind, code_hash, now)?.workspace;
    if who.places.iter().any(|p| p.id == workspace) {
        return Err(Error::Conflict(
            "you are already in this workspace: the code was not used".into(),
        ));
    }
    Ok(Decision {
        repeat: None,
        events: vec![member_added(tx, who, now, &workspace, &who.id, member)?],
        effects: vec![Effect::UseCode {
            code_hash: code_hash.to_string(),
            at: now,
        }],
    })
}

/// The operator ends an account. It leaves its workspaces first, so nothing is
/// left in its name in any.
pub(super) fn end_account(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    if who.kind.is_some() {
        return Err(Error::Forbidden(
            "only the operator of the instance ends an account: an owner removes a member from \
             the workspace instead"
                .into(),
        ));
    }
    let target = tx
        .member(id)?
        .ok_or_else(|| Error::NotFound(refusal::no_member(id)))?;
    if target.revoked_at.is_some() {
        return Ok(Decision::default());
    }
    let mut events = vec![];
    for place in tx.workspaces_of(id)? {
        let named = format!("{} ({})", place.name, place.slug);
        workspaces::require_another_owner(&place.owners, id, &named)?;
        events.push(workspaces::member_removed(who, now, &place.id, id)?);
    }
    let ended = MemberRevoked { id: id.into() };
    events.push(who.event(now, events::MEMBER_REVOKED, &ended)?);
    Ok(Decision {
        repeat: None,
        events,
        effects: vec![Effect::EndAccess {
            member_id: target.id,
        }],
    })
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{hashed, payload_id, Team, T0};
    use crate::apply::{apply, apply_to};
    use crate::avatar_image::fixtures::PNG_URI;
    use crate::events;
    use crate::model::{Actor, CodeKind, Command, Event, Kind, Member, MyWorkspace, WorkspaceRole};
    use crate::store::{SqliteStore, Store};

    const MINUTE: i64 = 60_000;
    const DAY: i64 = 24 * 60 * MINUTE;

    fn accept(code: &str) -> Command {
        Command::AcceptInvite {
            code_hash: hashed(code),
            name: "Cy Park".into(),
            email: "cy@example.com".into(),
            password_hash: "hash".into(),
        }
    }

    fn connect(code: &str, avatar: &str) -> Command {
        Command::Connect {
            code_hash: hashed(code),
            name: "Scout".into(),
            avatar: avatar.into(),
            avatar_image: None,
            token_hash: hashed("zkt_token"),
        }
    }

    #[test]
    fn an_invite_is_good_once_for_seven_days() {
        let team = Team::new();
        let ana = team.human();
        for code in ["fresh", "late"] {
            team.run(
                &ana,
                Command::CreateInvite {
                    code_hash: hashed(code),
                },
                T0,
            )
            .unwrap();
        }

        let joined = team.run(&Actor::System, accept("fresh"), T0 + DAY).unwrap();
        assert_eq!(joined[0].kind, "member.joined");
        let member = team.store.member(&payload_id(&joined[0])).unwrap().unwrap();
        assert_eq!(member.kind, Kind::Human);
        assert_eq!(
            team.refused(&Actor::System, accept("fresh"), T0 + DAY),
            "conflict",
            "a used invite"
        );
        assert_eq!(
            team.refused(&Actor::System, accept("late"), T0 + 7 * DAY),
            "conflict",
            "an expired invite"
        );
        assert_eq!(
            team.refused(&Actor::System, accept("never made"), T0),
            "not_found"
        );
    }

    /// The slug and role of each workspace a member is in, the oldest first.
    fn places(store: &SqliteStore, member: &str) -> Vec<(String, WorkspaceRole)> {
        let place = |w: MyWorkspace| (w.slug, w.role);
        let mine = store.workspaces_of(member).unwrap().into_iter();
        mine.map(place).collect()
    }

    fn sign_up(name: &str, email: &str) -> Command {
        Command::SignUp {
            name: name.into(),
            email: email.into(),
            role: None,
            password_hash: "hash".into(),
        }
    }

    #[test]
    fn whoever_accepts_an_invite_also_gets_a_workspace_of_their_own() {
        let team = Team::new();
        let code_hash = hashed("c");
        team.run(&team.human(), Command::CreateInvite { code_hash }, T0)
            .unwrap();

        let written = team.run(&Actor::System, accept("c"), T0).unwrap();

        let cy = payload_id(&written[0]);
        assert_eq!(
            places(&team.store, &cy),
            [
                ("zirkular".to_string(), WorkspaceRole::Member),
                ("cy-park".to_string(), WorkspaceRole::Owner)
            ]
        );
        let own = team.store.workspaces_of(&cy).unwrap().remove(1);
        assert_eq!(own.name, "Cy Park");
        let personal = |e: &&Event| e.kind == events::PROJECT_CREATED;
        let homes: Vec<_> = (written.iter().filter(personal))
            .map(|e| e.workspace_id.clone().unwrap())
            .collect();
        let zirkular = team.store.workspaces().unwrap().remove(0).id;
        assert_eq!(homes, [zirkular, own.id], "a personal project in each");
    }

    /// Only on a new instance: the operator's invite to its first workspace.
    #[test]
    fn whoever_becomes_the_owner_of_the_workspace_that_invites_gets_no_other() {
        let store = SqliteStore::open_in_memory().unwrap();
        let code_hash = hashed("c");
        apply(&store, &Actor::System, Command::CreateInvite { code_hash }).unwrap();

        let written = apply(&store, &Actor::System, accept("c")).unwrap();

        let cy = payload_id(&written[0]);
        assert_eq!(
            places(&store, &cy),
            [("zirkular".to_string(), WorkspaceRole::Owner)]
        );
    }

    #[test]
    fn who_signs_up_gets_a_workspace_of_their_own_and_sees_no_other() {
        let team = Team::new();
        for (name, email, slug) in [
            ("José Núñez", "jose@example.com", "jose-nunez"),
            ("Jose Nunez", "nunez@example.com", "jose-nunez-2"),
        ] {
            let written = team.run(&Actor::System, sign_up(name, email), T0).unwrap();
            let id = payload_id(&written[0]);
            assert_eq!(
                places(&team.store, &id),
                [(slug.to_string(), WorkspaceRole::Owner)]
            );
            assert_eq!(team.store.workspaces_of(&id).unwrap()[0].name, name);
            let seen = team.store.snapshot_for(&id).unwrap();
            assert_eq!(seen.projects.len(), 1);
            assert_eq!(seen.projects[0].owner_id.as_ref(), Some(&id));
            assert_eq!(seen.members.len(), 1);
        }
    }

    #[test]
    fn an_account_is_signed_up_by_the_server_and_never_twice_for_an_email() {
        let team = Team::new();
        let cy = || sign_up("Cy Park", "cy@example.com");
        assert_eq!(team.refused(&team.human(), cy(), T0), "forbidden");
        assert_eq!(team.refused(&team.agent(), cy(), T0), "human_only");
        let twice = sign_up("Ana Again", "ANA@example.com");
        assert_eq!(team.refused(&Actor::System, twice, T0), "conflict");
        assert_eq!(team.store.workspaces().unwrap().len(), 1);
    }

    #[test]
    fn a_failed_accept_leaves_the_invite_unused() {
        let team = Team::new();
        team.run(
            &team.human(),
            Command::CreateInvite {
                code_hash: hashed("c"),
            },
            T0,
        )
        .unwrap();
        let taken = Command::AcceptInvite {
            code_hash: hashed("c"),
            name: "Ana Again".into(),
            email: "ana@example.com".into(),
            password_hash: "hash".into(),
        };
        assert_eq!(team.refused(&Actor::System, taken, T0), "conflict");
        team.run(&Actor::System, accept("c"), T0).unwrap();
    }

    #[test]
    fn a_connect_code_is_good_once_for_ten_minutes() {
        let team = Team::new();
        for code in ["a", "b"] {
            team.run(
                &team.human(),
                Command::CreateConnectCode {
                    code_hash: hashed(code),
                },
                T0,
            )
            .unwrap();
        }

        let events = team
            .run(&Actor::System, connect("a", "star"), T0 + 9 * MINUTE)
            .unwrap();
        let agent = team.store.member(&payload_id(&events[0])).unwrap().unwrap();
        assert_eq!(agent.kind, Kind::Agent);
        assert_eq!(
            team.store
                .token_member(&hashed("zkt_token"))
                .unwrap()
                .unwrap()
                .id,
            agent.id
        );
        assert_eq!(
            team.refused(&Actor::System, connect("a", "star"), T0 + 9 * MINUTE),
            "conflict"
        );
        assert_eq!(
            team.refused(&Actor::System, connect("b", "star"), T0 + 10 * MINUTE),
            "conflict"
        );
    }

    #[test]
    fn an_invite_does_not_open_the_connect_flow() {
        let team = Team::new();
        team.run(
            &team.human(),
            Command::CreateInvite {
                code_hash: hashed("i"),
            },
            T0,
        )
        .unwrap();
        assert_eq!(
            team.refused(&Actor::System, connect("i", "star"), T0),
            "not_found"
        );
    }

    #[test]
    fn agents_must_pick_a_known_glyph() {
        let team = Team::new();
        team.run(
            &team.human(),
            Command::CreateConnectCode {
                code_hash: hashed("a"),
            },
            T0,
        )
        .unwrap();
        assert_eq!(
            team.refused(&Actor::System, connect("a", "banana"), T0),
            "unprocessable"
        );
        team.run(&Actor::System, connect("a", "grid"), T0).unwrap();
    }

    fn connect_with_image(code: &str, image: &str) -> Command {
        match connect(code, "orbit") {
            Command::Connect {
                code_hash,
                name,
                avatar,
                token_hash,
                ..
            } => Command::Connect {
                code_hash,
                name,
                avatar,
                avatar_image: Some(image.into()),
                token_hash,
            },
            _ => unreachable!(),
        }
    }

    fn connect_code(team: &Team, code: &str) {
        team.run(
            &team.human(),
            Command::CreateConnectCode {
                code_hash: hashed(code),
            },
            T0,
        )
        .unwrap();
    }

    /// The member an agent's `member.joined` made, as it is now.
    fn joined_member(team: &Team, written: &[Event]) -> Member {
        let id = payload_id(&written[0]);
        team.store.member(&id).unwrap().unwrap()
    }

    #[test]
    fn an_agent_keeps_who_made_the_code_it_connected_with() {
        let team = Team::new();
        connect_code(&team, "a");
        let joined = team.run(&Actor::System, connect("a", "star"), T0).unwrap();

        let agent = joined_member(&team, &joined);
        assert_eq!(agent.connected_by.as_ref(), Some(&team.ana));
        assert_eq!(joined[0].payload["connected_by"], team.ana.as_str());

        team.store.rebuild_projections().unwrap();
        assert_eq!(team.store.member(&agent.id).unwrap().unwrap(), agent);
    }

    /// The operator is nobody to name: the field is left out.
    #[test]
    fn a_code_from_the_command_line_leaves_who_connected_unknown() {
        let team = Team::new();
        let code_hash = hashed("cli");
        let command = Command::CreateConnectCode { code_hash };
        apply(&team.store, &Actor::System, command).unwrap();

        let joined = apply(&team.store, &Actor::System, connect("cli", "star")).unwrap();

        assert!(joined[0].payload.get("connected_by").is_none());
        let agent = joined_member(&team, &joined);
        assert_eq!(agent.connected_by, None);
        let served = serde_json::to_value(&agent).unwrap();
        assert!(served.get("connected_by").is_none(), "{served}");
    }

    /// It is about the account, so a second workspace's code changes nothing.
    #[test]
    fn a_second_workspace_keeps_who_first_connected_the_agent() {
        let team = Team::new();
        connect_code(&team, "a");
        let joined = team.run(&Actor::System, connect("a", "star"), T0).unwrap();
        let agent = joined_member(&team, &joined);
        let bo = Actor::Member(team.bo.clone());
        let home = Command::CreateWorkspace {
            name: "Home".into(),
            slug: "home".into(),
        };
        apply(&team.store, &bo, home).unwrap();
        let code_hash = hashed("home");
        let command = Command::CreateConnectCode { code_hash };
        apply_to(&team.store, &bo, Some("home"), command).unwrap();

        let command = Command::JoinWorkspace {
            kind: CodeKind::Connect,
            code_hash: hashed("home"),
        };
        apply(&team.store, &Actor::Member(agent.id.clone()), command).unwrap();

        team.store.rebuild_projections().unwrap();
        let after = team.store.member(&agent.id).unwrap().unwrap();
        assert_eq!(after.connected_by.as_ref(), Some(&team.ana));
        assert_eq!(places(&team.store, &agent.id).len(), 2);
    }

    #[test]
    fn an_agent_connects_with_its_own_image_and_keeps_the_glyph() {
        let team = Team::new();
        connect_code(&team, "a");
        let joined = team
            .run(&Actor::System, connect_with_image("a", PNG_URI), T0)
            .unwrap();
        assert_eq!(joined[0].payload["avatar_image"], PNG_URI);
        let member = team.store.member(&payload_id(&joined[0])).unwrap().unwrap();
        assert_eq!(member.avatar_image.as_deref(), Some(PNG_URI));
        assert_eq!(member.avatar, "orbit");

        team.store.rebuild_projections().unwrap();
        let replayed = team.store.member(&member.id).unwrap().unwrap();
        assert_eq!(replayed, member);
    }

    #[test]
    fn an_agent_connects_without_an_image() {
        let team = Team::new();
        connect_code(&team, "a");
        let joined = team.run(&Actor::System, connect("a", "star"), T0).unwrap();
        assert!(joined[0].payload.get("avatar_image").is_none());
        let member = team.store.member(&payload_id(&joined[0])).unwrap().unwrap();
        assert_eq!(member.avatar_image, None);
    }

    #[test]
    fn a_bad_image_is_refused_and_the_code_stays_good() {
        let team = Team::new();
        connect_code(&team, "a");
        let svg = "data:image/svg+xml;base64,PHN2Zy8+";
        assert_eq!(
            team.refused(&Actor::System, connect_with_image("a", svg), T0),
            "unprocessable"
        );
        assert!(team
            .store
            .codes()
            .unwrap()
            .iter()
            .all(|(_, c)| c.used_at.is_none()));
        let members = team.store.members().unwrap().len();

        team.run(&Actor::System, connect_with_image("a", PNG_URI), T0)
            .unwrap();
        assert_eq!(team.store.members().unwrap().len(), members + 1);
    }

    #[test]
    fn only_humans_make_codes() {
        let team = Team::new();
        for command in [
            Command::CreateInvite {
                code_hash: hashed("i"),
            },
            Command::CreateConnectCode {
                code_hash: hashed("c"),
            },
        ] {
            assert_eq!(
                team.refused(&team.agent(), command.clone(), T0),
                "human_only"
            );
            team.run(&team.human(), command, T0).unwrap();
        }
        let issued = team.store.codes().unwrap();
        assert_eq!(
            issued.iter().map(|(_, c)| c.kind).collect::<Vec<_>>(),
            [CodeKind::Invite, CodeKind::Connect]
        );
    }

    #[test]
    fn ending_an_account_cuts_off_access_but_keeps_history_and_twice_changes_nothing() {
        let team = Team::new();
        let token = hashed("zkt_bot");
        team.store.create_token(&team.bot, &token, T0).unwrap();
        let end = Command::EndAccount {
            id: team.bot.clone(),
        };

        team.run(&Actor::System, end.clone(), T0).unwrap();
        assert!(team.store.token_member(&token).unwrap().is_none());
        assert_eq!(
            team.store.member(&team.bot).unwrap().unwrap().revoked_at,
            Some(T0)
        );
        assert_eq!(
            team.refused(
                &team.agent(),
                Command::CreateComment {
                    idempotency_key: None,
                    attachments: vec![],
                    reply_to: None,
                    issue_key: team.issue.clone(),
                    body: "hi".into()
                },
                T0
            ),
            "unauthenticated"
        );
        assert!(team.run(&Actor::System, end, T0).unwrap().is_empty());
    }
}
