//! A human's devices: a phone signs in with a pairing code or a password and
//! gets its own token. Nothing here goes in the log; the device is an effect.
//!
//! Only humans hold devices. A pairing code signs in the human who made it.

use super::{Decision, Who};
use crate::error::{Error, Result};
use crate::model::{Code, CodeKind, CodeProblem, Device, Effect, Kind, Platform, SYSTEM_ACTOR};
use crate::store::Tx;

/// The longest device name, in characters.
const DEVICE_NAME_MAX: usize = 80;
const DEVICE_ID_PREFIX: &str = "d_";

pub(super) fn pair(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    code_hash: &str,
    name: &str,
    platform: Platform,
    token_hash: &str,
) -> Result<Decision> {
    let code = pairing_code(tx, code_hash, now)?;
    let mut decision = add(tx, who, now, &code.created_by, name, platform, token_hash)?;
    decision.effects.push(Effect::UseCode {
        code_hash: code_hash.to_string(),
        at: now,
    });
    Ok(decision)
}

pub(super) fn login(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    member_id: &str,
    name: &str,
    platform: Platform,
    token_hash: &str,
) -> Result<Decision> {
    add(tx, who, now, member_id, name, platform, token_hash)
}

/// The pairing code is the phone's credential: a bad one is a failed sign-in.
fn pairing_code(tx: &mut dyn Tx, code_hash: &str, now: i64) -> Result<Code> {
    let found = tx.code(CodeKind::Pair, code_hash)?;
    let problem = match &found {
        None => Some(CodeProblem::Unknown),
        Some(code) => code.problem(now),
    };
    let why = match (found, problem) {
        (Some(code), None) => return Ok(code),
        (_, Some(CodeProblem::Used)) => "was already used",
        (_, Some(CodeProblem::Expired)) => "has expired",
        _ => "is not valid",
    };
    Err(Error::Unauthenticated(format!(
        "this pairing code {why}; make a new one with Connect a phone on your profile"
    )))
}

/// Only the system signs in a device, once it checked a code or a password,
/// and only for a human.
fn add(
    tx: &mut dyn Tx,
    who: &Who,
    now: i64,
    member_id: &str,
    name: &str,
    platform: Platform,
    token_hash: &str,
) -> Result<Decision> {
    if who.id != SYSTEM_ACTOR {
        return Err(Error::Forbidden(
            "a device signs in on its own, with a pairing code or a password".into(),
        ));
    }
    if token_hash.is_empty() {
        return Err(Error::Invalid("token hash is required".into()));
    }
    let name = device_name(name)?;
    match tx.member(member_id)? {
        Some(m) if m.kind == Kind::Agent => {
            return Err(Error::Forbidden(
                "devices are for humans; an agent signs in with its own zkt_ token".into(),
            ))
        }
        Some(m) if m.revoked_at.is_none() => {}
        _ => {
            return Err(Error::Unauthenticated(
                "the human this device would sign in as is no longer a member".into(),
            ))
        }
    }
    Ok(Decision {
        effects: vec![Effect::AddDevice {
            device: Device {
                id: format!("{DEVICE_ID_PREFIX}{}", crate::auth::random_hex(6)),
                member_id: member_id.to_string(),
                name,
                platform,
                created_at: now,
                last_used_at: now,
                revoked_at: None,
                push: false,
            },
            secret_hash: token_hash.to_string(),
        }],
        ..Decision::default()
    })
}

/// A device's name, trimmed: what tells it apart in the list.
fn device_name(name: &str) -> Result<String> {
    let name = name.trim();
    let length = name.chars().count();
    if length == 0 || length > DEVICE_NAME_MAX {
        return Err(Error::Invalid(format!(
            "a device name is 1 to {DEVICE_NAME_MAX} characters, such as \"Pixel 10 Pro\""
        )));
    }
    Ok(name.to_string())
}
