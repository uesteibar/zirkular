//! Who gets in: invites and connect codes, and cutting a member off.
//!
//! A code is the credential of whoever redeems it, so redeeming is open to any
//! actor. Making one, and revoking a member, is for humans.

use super::{glyph, join_agent, join_human, Decision, Who};
use crate::error::{Error, Result};
use crate::events::{self, MemberRevoked};
use crate::model::{Code, CodeKind, CodeProblem, Effect, WorkspaceId};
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

/// The workspace a code lets in to: the code exists, was not used and has not
/// expired.
fn redeemable(tx: &mut dyn Tx, kind: CodeKind, code_hash: &str, now: i64) -> Result<WorkspaceId> {
    let code = tx
        .code(kind, code_hash)?
        .ok_or_else(|| Error::NotFound(format!("{} code not found", kind.as_str())))?;
    match code.problem(now) {
        None => code
            .workspace_id
            .ok_or_else(|| Error::Internal(format!("{} code without a workspace", kind.as_str()))),
        Some(CodeProblem::Used) => Err(Error::Conflict(format!(
            "this {} code was already used",
            kind.as_str()
        ))),
        Some(_) => Err(Error::Conflict(format!(
            "this {} code has expired",
            kind.as_str()
        ))),
    }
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
    let workspace = redeemable(tx, CodeKind::Invite, code_hash, now)?;
    let mut decision = join_human(tx, who, now, &workspace, name, email, None, password_hash)?;
    decision.effects.push(Effect::UseCode {
        code_hash: code_hash.to_string(),
        at: now,
    });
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
    let workspace = redeemable(tx, CodeKind::Connect, code_hash, now)?;
    if token_hash.is_empty() {
        return Err(Error::Invalid("token hash is required".into()));
    }
    // Everything about the agent is checked before the code is spent.
    glyph(avatar)?;
    let (mut decision, id) = join_agent(tx, who, now, &workspace, name, avatar, avatar_image)?;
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

pub(super) fn revoke_member(tx: &mut dyn Tx, who: &Who, now: i64, id: &str) -> Result<Decision> {
    who.require_human()?;
    let target = tx
        .member(id)?
        .ok_or_else(|| Error::NotFound(format!("member {id} not found")))?;
    if target.id == who.id {
        return Err(Error::Unprocessable(
            "members cannot revoke themselves".into(),
        ));
    }
    if target.revoked_at.is_some() {
        return Ok(Decision::default());
    }
    Ok(Decision {
        events: vec![who.event(
            now,
            events::MEMBER_REVOKED,
            &MemberRevoked {
                id: target.id.clone(),
            },
        )?],
        effects: vec![Effect::EndAccess {
            member_id: target.id,
        }],
    })
}

#[cfg(test)]
mod tests {
    use super::super::fixtures::{hashed, payload_id, Team, T0};
    use crate::avatar_image::fixtures::PNG_URI;
    use crate::model::{Actor, CodeKind, Command, Kind};
    use crate::store::Store;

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
    fn revoking_a_member_cuts_off_access_but_keeps_history() {
        let team = Team::new();
        let token = hashed("zkt_bot");
        team.store.create_token(&team.bot, &token, T0).unwrap();
        assert_eq!(
            team.refused(
                &team.agent(),
                Command::RevokeMember {
                    id: team.bo.clone()
                },
                T0
            ),
            "human_only"
        );

        let events = team
            .run(
                &team.human(),
                Command::RevokeMember {
                    id: team.bot.clone(),
                },
                T0,
            )
            .unwrap();
        assert_eq!(events[0].kind, "member.revoked");
        assert!(team.store.token_member(&token).unwrap().is_none());
        assert_eq!(
            team.store.member(&team.bot).unwrap().unwrap().revoked_at,
            Some(T0)
        );
        assert_eq!(
            team.refused(
                &team.agent(),
                Command::CreateComment {
                    attachments: vec![],
                    reply_to: None,
                    issue_key: team.issue.clone(),
                    body: "hi".into()
                },
                T0
            ),
            "unauthenticated"
        );
    }

    #[test]
    fn revoking_twice_changes_nothing_and_nobody_revokes_themselves() {
        let team = Team::new();
        let revoke = Command::RevokeMember {
            id: team.bo.clone(),
        };
        assert_eq!(
            team.run(&team.human(), revoke.clone(), T0).unwrap().len(),
            1
        );
        assert!(team.run(&team.human(), revoke, T0).unwrap().is_empty());
        assert_eq!(
            team.refused(
                &team.human(),
                Command::RevokeMember {
                    id: team.ana.clone()
                },
                T0
            ),
            "unprocessable"
        );
    }
}
