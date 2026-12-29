//! What a workspace is called, and the rules for it.

use unicode_normalization::char::is_combining_mark;
use unicode_normalization::UnicodeNormalization;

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

/// The first segments of the web app's addresses that are not a workspace: the
/// server's own paths, and the pages outside every workspace. The web router
/// must match this list: each is held to
/// `android/parity/reserved-slugs.json`. Paths with a dot,
/// like `llms.txt`, or of one character are not slugs to begin with.
pub const RESERVED_SLUGS: [&str; 10] = [
    "api", "assets", "connect", "demo", "icons", "invite", "login", "mcp", "signup", "start",
];

/// A slug that is well formed may still be one the app needs for itself.
pub fn unreserved_slug(slug: &str) -> Result<()> {
    if RESERVED_SLUGS.contains(&slug) {
        return Err(Error::Invalid(format!(
            "the slug {slug} is reserved by the app: choose another"
        )));
    }
    Ok(())
}

/// Used when a name has nothing a slug can be made of.
const FALLBACK_SLUG: &str = "workspace";

/// The base of a slug: the letters and digits of the name in lowercase and
/// without accents, a hyphen between words. A letter of another alphabet is left out.
fn slug_base(name: &str) -> String {
    let mut base = String::new();
    for c in name.nfd() {
        if c.is_ascii_alphanumeric() {
            base.push(c.to_ascii_lowercase());
        } else if !c.is_alphanumeric() && !is_combining_mark(c) && !base.ends_with('-') {
            base.push('-');
        }
    }
    let base = cut(&base, *SLUG_LENGTH.end());
    if base.len() < *SLUG_LENGTH.start() {
        return FALLBACK_SLUG.into();
    }
    base.into()
}

/// The first `length` characters of a slug, which are ASCII, with no hyphen at either end.
fn cut(slug: &str, length: usize) -> &str {
    let slug = slug.trim_start_matches('-');
    slug[..slug.len().min(length)].trim_end_matches('-')
}

/// The slug of the workspace a new account gets, from the person's name: the
/// base, else the base with the first number that is free (`ana`, `ana-2`).
/// A reserved slug is never free.
pub fn own_slug(name: &str, mut taken: impl FnMut(&str) -> bool) -> String {
    let mut taken = |slug: &str| unreserved_slug(slug).is_err() || taken(slug);
    let base = slug_base(name);
    if !taken(&base) {
        return base;
    }
    (2u32..)
        .map(|n| {
            let number = format!("-{n}");
            format!("{}{number}", cut(&base, SLUG_LENGTH.end() - number.len()))
        })
        .find(|slug| !taken(slug))
        .unwrap_or(base)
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_persons_slug_is_their_name_in_plain_letters() {
        for (name, slug) in [
            ("Ana", "ana"),
            ("Ana Ruiz", "ana-ruiz"),
            ("  María-José  O'Neil ", "maria-jose-o-neil"),
            ("Agent 007", "agent-007"),
            // Nothing in it that a slug can be made of, or too little.
            ("李", "workspace"),
            ("J", "workspace"),
            ("", "workspace"),
        ] {
            assert_eq!(own_slug(name, |_| false), slug, "{name}");
            valid_slug(slug).unwrap();
        }
    }

    #[test]
    fn a_taken_slug_gets_the_first_free_number_and_stays_valid() {
        let taken = ["ana", "ana-2"];
        assert_eq!(own_slug("Ana", |s| taken.contains(&s)), "ana-3");

        let long = "a".repeat(29) + " bcdefgh";
        let first = own_slug(&long, |_| false);
        assert_eq!(first, "a".repeat(29) + "-bc");
        let second = own_slug(&long, |s| s == first);
        assert_eq!(second, "a".repeat(29) + "-2");
        for slug in [first, second] {
            valid_slug(&slug).unwrap();
        }
    }
}
