//! Getting people, agents and phones in: invite links, connect and pairing
//! codes, and the secrets they hand out. The commands live in `apply`; this makes the plaintext
//! secrets, which only the caller ever sees, and passes their hashes on.

use serde::Serialize;

use crate::apply::{apply, apply_to};
use crate::auth::{
    check_password, hash_password, hash_secret, random_hex, start_session, DEVICE_TOKEN_PREFIX,
    TOKEN_PREFIX,
};
use crate::error::{Error, Result};
use crate::model::{
    Actor, Code, CodeKind, CodeProblem, Command, Device, Member, MemberId, Platform,
};
use crate::store::Store;

pub const MIN_PASSWORD_LEN: usize = 8;

const INVITE_CODE_BYTES: usize = 16;
/// No `0 O 1 I L`: a code is read aloud and typed by hand.
const CONNECT_ALPHABET: &[u8] = b"ABCDEFGHJKMNPQRSTUVWXYZ23456789";
const CONNECT_GROUPS: usize = 2;
const CONNECT_GROUP_LEN: usize = 3;
const CONNECT_SEPARATOR: char = '-';

pub fn validate_password(password: &str) -> Result<()> {
    if password.chars().count() < MIN_PASSWORD_LEN {
        return Err(Error::Invalid(format!(
            "password must have at least {MIN_PASSWORD_LEN} characters"
        )));
    }
    Ok(())
}

fn new_invite_code() -> String {
    random_hex(INVITE_CODE_BYTES)
}

/// `XXX-XXX`.
fn new_connect_code() -> String {
    use rand::RngExt;
    let mut rng = rand::rng();
    (0..CONNECT_GROUPS)
        .map(|_| {
            (0..CONNECT_GROUP_LEN)
                .map(|_| char::from(CONNECT_ALPHABET[rng.random_range(0..CONNECT_ALPHABET.len())]))
                .collect::<String>()
        })
        .collect::<Vec<_>>()
        .join(&CONNECT_SEPARATOR.to_string())
}

/// Whether `code` is written like a connect code, in either case. It says
/// nothing about whether anyone made it.
pub(crate) fn is_connect_code(code: &str) -> bool {
    let mut groups = code.split(CONNECT_SEPARATOR);
    let whole = groups.by_ref().take(CONNECT_GROUPS).filter(|group| {
        group.len() == CONNECT_GROUP_LEN
            && group
                .bytes()
                .all(|b| CONNECT_ALPHABET.contains(&b.to_ascii_uppercase()))
    });
    whole.count() == CONNECT_GROUPS && groups.next().is_none()
}

/// People type connect and pairing codes: case and spaces do not matter.
fn normalized(kind: CodeKind, code: &str) -> String {
    match kind {
        CodeKind::Invite => code.trim().to_string(),
        CodeKind::Connect | CodeKind::Pair => code.trim().to_ascii_uppercase(),
    }
}

fn code_hash(kind: CodeKind, code: &str) -> String {
    hash_secret(&normalized(kind, code))
}

/// A code as handed out, once.
#[derive(Debug, Clone, Serialize)]
pub struct IssuedCode {
    pub code: String,
    pub expires_at: i64,
}

fn issue(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
    kind: CodeKind,
) -> Result<IssuedCode> {
    let code = match kind {
        CodeKind::Invite => new_invite_code(),
        CodeKind::Connect | CodeKind::Pair => new_connect_code(),
    };
    let hash = code_hash(kind, &code);
    let command = match kind {
        CodeKind::Invite => Command::CreateInvite {
            code_hash: hash.clone(),
        },
        CodeKind::Connect => Command::CreateConnectCode {
            code_hash: hash.clone(),
        },
        CodeKind::Pair => Command::CreatePairingCode {
            code_hash: hash.clone(),
        },
    };
    apply_to(store, actor, workspace, command)?;
    let stored = store
        .code(kind, &hash)?
        .ok_or_else(|| Error::Internal("issued code is missing".into()))?;
    Ok(IssuedCode {
        code,
        expires_at: stored.expires_at,
    })
}

/// Lets a human in to the workspace named by slug, or to the actor's only one.
pub fn create_invite(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
) -> Result<IssuedCode> {
    issue(store, actor, workspace, CodeKind::Invite)
}

/// `create_invite`, for an agent.
pub fn create_connect_code(
    store: &dyn Store,
    actor: &Actor,
    workspace: Option<&str>,
) -> Result<IssuedCode> {
    issue(store, actor, workspace, CodeKind::Connect)
}

pub fn create_pairing_code(store: &dyn Store, actor: &Actor) -> Result<IssuedCode> {
    issue(store, actor, None, CodeKind::Pair)
}

/// What anyone holding an invite link may learn about it.
#[derive(Debug, Serialize)]
pub struct InviteStatus {
    pub valid: bool,
    /// Why it is not valid.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub reason: Option<CodeProblem>,
    /// `None` when the operator CLI made the invite.
    pub invited_by: Option<Member>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub expires_at: Option<i64>,
    /// Where it lets in to, told only while it is valid.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub workspace: Option<InviteWorkspace>,
}

#[derive(Debug, Serialize)]
pub struct InviteWorkspace {
    pub slug: String,
    pub name: String,
}

pub fn invite_status(store: &dyn Store, code: &str, now: i64) -> Result<InviteStatus> {
    let found: Option<Code> = store.code(CodeKind::Invite, &code_hash(CodeKind::Invite, code))?;
    let Some(found) = found else {
        return Ok(InviteStatus {
            valid: false,
            reason: Some(CodeProblem::Unknown),
            invited_by: None,
            expires_at: None,
            workspace: None,
        });
    };
    let workspace =
        (store.workspaces()?.into_iter()).find(|w| Some(&w.id) == found.workspace_id.as_ref());
    let there = match &workspace {
        Some(w) => Some(store.memberships(&w.id)?),
        None => None,
    };
    let reason = found.entry_problem(there.as_deref(), now);
    Ok(InviteStatus {
        valid: reason.is_none(),
        reason,
        invited_by: store.member(&found.created_by)?,
        expires_at: Some(found.expires_at),
        workspace: workspace
            .filter(|_| reason.is_none())
            .map(|w| InviteWorkspace {
                slug: w.slug,
                name: w.name,
            }),
    })
}

/// What brings whoever is signed in to the workspace of a code.
pub fn join(kind: CodeKind, code: &str) -> Command {
    Command::JoinWorkspace {
        kind,
        code_hash: code_hash(kind, code),
    }
}

/// A new human, signed in: the member and the session secret for the cookie.
pub fn accept_invite(
    store: &dyn Store,
    code: &str,
    name: &str,
    email: &str,
    password: &str,
) -> Result<(Member, String)> {
    validate_password(password)?;
    let accept = Command::AcceptInvite {
        code_hash: code_hash(CodeKind::Invite, code),
        name: name.to_string(),
        email: email.to_string(),
        password_hash: hash_password(password)?,
    };
    signed_in(store, accept)
}

/// A new human who came with no invite, signed in like one who did. The caller
/// has checked that sign-up is open. The password is hashed before the email is
/// looked up, so a taken one costs the same.
pub fn sign_up(
    store: &dyn Store,
    name: &str,
    email: &str,
    password: &str,
) -> Result<(Member, String)> {
    validate_password(password)?;
    let sign_up = Command::SignUp {
        name: name.to_string(),
        email: email.to_string(),
        role: None,
        password_hash: hash_password(password)?,
    };
    signed_in(store, sign_up)
}

/// The account `command` makes, and a session of it.
fn signed_in(store: &dyn Store, command: Command) -> Result<(Member, String)> {
    let events = apply(store, &Actor::System, command)?;
    let member = joined(store, &events)?;
    let secret = start_session(store, &member.id, crate::now_ms())?;
    Ok((member, secret))
}

/// A new agent, as `connect` made it.
pub struct Connected {
    /// Its bearer token, shown once.
    pub token: String,
    pub member: Member,
    /// The workspace of the code.
    pub workspace_id: String,
}

const MEMBER_ADDED: &str = "workspace.member_added";

/// A new agent in the workspace of the code.
pub fn connect(
    store: &dyn Store,
    code: &str,
    name: &str,
    avatar: &str,
    avatar_image: Option<&str>,
) -> Result<Connected> {
    let token = format!("{TOKEN_PREFIX}{}", random_hex(32));
    let events = apply(
        store,
        &Actor::System,
        Command::Connect {
            code_hash: code_hash(CodeKind::Connect, code),
            name: name.to_string(),
            avatar: avatar.to_string(),
            avatar_image: avatar_image.map(str::to_string),
            token_hash: hash_secret(&token),
        },
    )?;
    let workspace_id = (events.iter())
        .find(|e| e.kind == MEMBER_ADDED)
        .and_then(|e| e.payload["id"].as_str())
        .ok_or_else(|| Error::Internal("no workspace.member_added event".into()))?
        .to_string();
    Ok(Connected {
        token,
        member: joined(store, &events)?,
        workspace_id,
    })
}

/// A device just signed in: its token, shown once, the device and its human.
#[derive(Debug, Clone)]
pub struct SignedInDevice {
    pub token: String,
    pub device: Device,
    pub member: Member,
}

/// A phone signs in as the human who made the pairing code.
pub fn pair_device(
    store: &dyn Store,
    code: &str,
    name: &str,
    platform: Platform,
) -> Result<SignedInDevice> {
    sign_in_device(store, |token_hash| Command::PairDevice {
        code_hash: code_hash(CodeKind::Pair, code),
        name: name.to_string(),
        platform,
        token_hash,
    })
}

/// A phone signs in with its human's email and password. No session opens.
pub fn login_device(
    store: &dyn Store,
    email: &str,
    password: &str,
    name: &str,
    platform: Platform,
) -> Result<SignedInDevice> {
    let member = check_password(store, email, password)?;
    sign_in_device(store, |token_hash| Command::LoginDevice {
        member_id: member.id,
        name: name.to_string(),
        platform,
        token_hash,
    })
}

fn sign_in_device(
    store: &dyn Store,
    command: impl FnOnce(String) -> Command,
) -> Result<SignedInDevice> {
    let token = format!("{DEVICE_TOKEN_PREFIX}{}", random_hex(32));
    apply(store, &Actor::System, command(hash_secret(&token)))?;
    let (member, device) = store
        .device_for_token(&hash_secret(&token))?
        .ok_or_else(|| Error::Internal("signed-in device is missing".into()))?;
    Ok(SignedInDevice {
        token,
        device,
        member,
    })
}

fn joined(store: &dyn Store, events: &[crate::model::Event]) -> Result<Member> {
    let id: MemberId = events
        .first()
        .and_then(|e| e.payload["id"].as_str())
        .ok_or_else(|| Error::Internal("no member.joined event".into()))?
        .to_string();
    store
        .member(&id)?
        .ok_or_else(|| Error::Internal("joined member is missing".into()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{Kind, GLYPHS};
    use crate::store::SqliteStore;

    fn store_with_human() -> (SqliteStore, Actor) {
        let store = SqliteStore::open_in_memory().unwrap();
        let events = apply(
            &store,
            &Actor::System,
            Command::JoinHuman {
                name: "Ana Ruiz".into(),
                email: "ana@example.com".into(),
                role: None,
                password_hash: "hash".into(),
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        (store, Actor::Member(id))
    }

    #[test]
    fn connect_codes_are_two_groups_of_unambiguous_characters() {
        for _ in 0..200 {
            let code = new_connect_code();
            let (a, b) = code.split_once('-').unwrap();
            assert_eq!((a.len(), b.len()), (3, 3));
            assert!(code
                .chars()
                .filter(|c| *c != '-')
                .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit()));
            assert!(!code.contains(['0', 'O', '1', 'I', 'L']), "{code}");
        }
    }

    #[test]
    fn a_connected_agent_gets_a_working_token_once_and_the_code_is_spent() {
        let (store, ana) = store_with_human();
        let issued = create_connect_code(&store, &ana, None).unwrap();
        // People type codes in lower case.
        let Connected {
            token,
            member: agent,
            ..
        } = connect(
            &store,
            &issued.code.to_lowercase(),
            "Forge",
            GLYPHS[0],
            None,
        )
        .unwrap();
        assert_eq!(agent.kind, Kind::Agent);
        assert!(token.starts_with(TOKEN_PREFIX));
        assert_eq!(
            crate::auth::member_for_token(&store, &token)
                .unwrap()
                .unwrap()
                .id,
            agent.id
        );
        let again = connect(&store, &issued.code, "Spark", GLYPHS[1], None)
            .err()
            .unwrap();
        assert_eq!(again.code(), "conflict");
    }

    #[test]
    fn a_connect_code_is_known_by_its_shape() {
        for code in ["K7M-4QX", "k7m-4qx", &new_connect_code()] {
            assert!(is_connect_code(code), "{code}");
        }
        for text in [
            "",
            "K7M4QX",
            "K7M-4Q",
            "K7M-4QX-",
            "K7M-4QX-ABC",
            "K0M-4QX",
            " K7M-4QX",
            "K7M 4QX",
            "K7M-4Q\u{e9}",
        ] {
            assert!(!is_connect_code(text), "{text}");
        }
    }

    #[test]
    fn an_invite_reports_who_invited_and_why_it_stopped_working() {
        let (store, ana) = store_with_human();
        let issued = create_invite(&store, &ana, None).unwrap();
        let now = crate::now_ms();

        let status = invite_status(&store, &issued.code, now).unwrap();
        assert!(status.valid);
        assert_eq!(status.invited_by.unwrap().name, "Ana Ruiz");

        let (member, secret) = accept_invite(
            &store,
            &issued.code,
            "Bo Lee",
            "bo@example.com",
            "long enough",
        )
        .unwrap();
        assert_eq!(member.kind, Kind::Human);
        assert_eq!(
            crate::auth::member_for_session(&store, &secret, now)
                .unwrap()
                .unwrap()
                .id,
            member.id
        );
        assert_eq!(
            invite_status(&store, &issued.code, now).unwrap().reason,
            Some(CodeProblem::Used)
        );
        let past_expiry = issued.expires_at;
        let expired = create_invite(&store, &ana, None).unwrap();
        assert_eq!(
            invite_status(&store, &expired.code, past_expiry + 1_000_000_000)
                .unwrap()
                .reason,
            Some(CodeProblem::Expired)
        );
        assert_eq!(
            invite_status(&store, "nonsense", now).unwrap().reason,
            Some(CodeProblem::Unknown)
        );
    }

    #[test]
    fn an_invite_is_no_longer_valid_once_whoever_made_it_left_the_workspace() {
        let (store, ana) = store_with_human();
        let from_ana = create_invite(&store, &ana, None).unwrap();
        let (bo, _) = accept_invite(
            &store,
            &from_ana.code,
            "Bo Lee",
            "bo@example.com",
            "long enough",
        )
        .unwrap();
        let from_bo =
            create_invite(&store, &Actor::Member(bo.id.clone()), Some("zirkular")).unwrap();
        let from_operator = create_invite(&store, &Actor::System, None).unwrap();
        apply(&store, &ana, Command::RemoveMember { member: bo.id }).unwrap();

        let now = crate::now_ms();
        let status = invite_status(&store, &from_bo.code, now).unwrap();
        assert_eq!(
            (status.valid, status.reason),
            (false, Some(CodeProblem::Revoked))
        );
        assert!(
            invite_status(&store, &from_operator.code, now)
                .unwrap()
                .valid
        );
    }

    #[test]
    fn short_passwords_do_not_spend_the_invite() {
        let (store, ana) = store_with_human();
        let issued = create_invite(&store, &ana, None).unwrap();
        let err = accept_invite(&store, &issued.code, "Bo", "bo@example.com", "short").unwrap_err();
        assert_eq!(err.code(), "invalid");
        accept_invite(&store, &issued.code, "Bo", "bo@example.com", "long enough").unwrap();
    }
}
