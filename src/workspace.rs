//! What a workspace is called, and the rules for it.

use crate::error::{Error, Result};

/// The workspace every instance starts with.
pub const FIRST_NAME: &str = "Zirkular";
pub const FIRST_SLUG: &str = "zirkular";

pub fn new_id() -> String {
    format!("w_{}", crate::auth::random_hex(6))
}

const SLUG_LENGTH: std::ops::RangeInclusive<usize> = 2..=32;

/// The slug names the workspace in addresses and calls, so it is plain enough
/// to type and to stand in a URL.
pub fn valid_slug(slug: &str) -> Result<()> {
    let plain = |c: char| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-';
    if SLUG_LENGTH.contains(&slug.len())
        && slug.chars().all(plain)
        && !slug.starts_with('-')
        && !slug.ends_with('-')
    {
        return Ok(());
    }
    Err(Error::Invalid(format!(
        "slug must be {} to {} characters, lowercase letters, digits and inner hyphens, like my-home",
        SLUG_LENGTH.start(),
        SLUG_LENGTH.end()
    )))
}

/// A workspace that is not there, or that the caller is not in: they cannot
/// tell which.
pub fn unknown(slug: &str) -> Error {
    Error::NotFound(format!("workspace {slug} not found"))
}

/// Why a call that needs one workspace has none, for a caller whose
/// workspaces are `mine` (slug and name).
pub fn which<'a>(mine: impl Iterator<Item = (&'a str, &'a str)>) -> Error {
    let mine: Vec<String> = mine
        .map(|(slug, name)| format!("{slug} ({name})"))
        .collect();
    if mine.is_empty() {
        return Error::Forbidden(
            "You are in no workspace: ask an owner of one for an invite or a connect code.".into(),
        );
    }
    Error::Invalid(format!(
        "You are in {} workspaces, so say which one: add workspace. Yours: {}.",
        mine.len(),
        mine.join(", ")
    ))
}
