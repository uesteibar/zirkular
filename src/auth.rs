//! Secrets, password hashing, and the login/session/token flows.

use argon2::password_hash::phc::PasswordHash;
use argon2::password_hash::{PasswordHasher, PasswordVerifier};
use argon2::Argon2;
use rand::RngExt;
use sha2::{Digest, Sha256};

use crate::error::{Error, Result};
use crate::model::Member;
use crate::store::Store;

pub const SESSION_TTL_MS: i64 = 30 * 24 * 60 * 60 * 1000;
pub const TOKEN_PREFIX: &str = "zkt_";

pub fn random_hex(bytes: usize) -> String {
    let mut buf = vec![0u8; bytes];
    rand::rng().fill(buf.as_mut_slice());
    hex(&buf)
}

pub(crate) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// Sessions and tokens are stored only as this hash of the secret.
pub fn hash_secret(secret: &str) -> String {
    hex(&Sha256::digest(secret.as_bytes()))
}

pub fn hash_password(password: &str) -> Result<String> {
    Argon2::default()
        .hash_password(password.as_bytes())
        .map(|h: PasswordHash| h.to_string())
        .map_err(|e| Error::Internal(format!("password hashing failed: {e}")))
}

fn verify_password(password: &str, hash: &str) -> bool {
    PasswordHash::new(hash)
        .map(|parsed| {
            Argon2::default()
                .verify_password(password.as_bytes(), &parsed)
                .is_ok()
        })
        .unwrap_or(false)
}

/// Verified when the email is unknown, so timing does not reveal which emails exist.
fn decoy_hash() -> &'static str {
    static HASH: std::sync::OnceLock<String> = std::sync::OnceLock::new();
    HASH.get_or_init(|| hash_password("decoy").unwrap_or_default())
}

/// Check email and password, open a session, return the member and the cookie secret.
pub fn login(store: &dyn Store, email: &str, password: &str, now: i64) -> Result<(Member, String)> {
    let candidate = store.login_candidate(email.trim().to_lowercase().as_str())?;
    let (member, hash) = match &candidate {
        Some((member, hash)) => (Some(member), hash.as_str()),
        None => (None, decoy_hash()),
    };
    let password_ok = verify_password(password, hash);
    match member {
        Some(member) if password_ok => {
            let secret = start_session(store, &member.id, now)?;
            Ok((member.clone(), secret))
        }
        _ => Err(Error::Unauthenticated("wrong email or password".into())),
    }
}

/// Open a session for a member who just proved who they are some other way
/// (an invite). Returns the cookie secret.
pub fn start_session(store: &dyn Store, member_id: &str, now: i64) -> Result<String> {
    let secret = random_hex(32);
    store.create_session(member_id, &hash_secret(&secret), now, now + SESSION_TTL_MS)?;
    Ok(secret)
}

/// Mint a bearer token for an agent. The plaintext is returned once.
pub fn mint_token(store: &dyn Store, member_id: &str, now: i64) -> Result<String> {
    let member = store
        .member(member_id)?
        .ok_or_else(|| Error::NotFound(format!("member {member_id} not found")))?;
    if member.kind != crate::model::Kind::Agent {
        return Err(Error::Invalid("tokens are for agents".into()));
    }
    let token = format!("{TOKEN_PREFIX}{}", random_hex(32));
    store.create_token(&member.id, &hash_secret(&token), now)?;
    Ok(token)
}

pub fn member_for_session(store: &dyn Store, secret: &str, now: i64) -> Result<Option<Member>> {
    store.session_member(&hash_secret(secret), now)
}

pub fn member_for_token(store: &dyn Store, token: &str) -> Result<Option<Member>> {
    store.token_member(&hash_secret(token))
}

pub fn end_session(store: &dyn Store, secret: &str) -> Result<()> {
    store.delete_session(&hash_secret(secret))
}
