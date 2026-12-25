//! Naming of personal projects. Pure, so the migration and the join command
//! derive the same key from the same name.

use crate::events::ProjectCreated;

/// Longest project key.
const MAX_KEY: usize = 8;
/// Used when a name has nothing a key can be made of.
const FALLBACK_KEY: &str = "ME";

/// The base of a key: the letters and digits of the name, uppercased, starting
/// with a letter, 2 to 8 characters.
fn key_base(name: &str) -> String {
    let mut base: String = name
        .chars()
        .filter(char::is_ascii_alphanumeric)
        .map(|c| c.to_ascii_uppercase())
        .skip_while(char::is_ascii_digit)
        .take(MAX_KEY)
        .collect();
    if base.is_empty() {
        return FALLBACK_KEY.into();
    }
    if base.len() < 2 {
        base.push('X');
    }
    base
}

/// A key for `name` that `taken` does not refuse: the base, else the base
/// with the first number that is free (`ANA`, `ANA2`, `ANA3`).
pub fn project_key(name: &str, mut taken: impl FnMut(&str) -> bool) -> String {
    let base = key_base(name);
    if !taken(&base) {
        return base;
    }
    (2u32..)
        .map(|n| {
            let digits = n.to_string();
            let room = MAX_KEY - digits.len();
            format!("{}{digits}", &base[..base.len().min(room)])
        })
        .find(|key| !taken(key))
        .unwrap_or(base)
}

/// The `project.created` payload of a personal project: named after the
/// member, owned by them.
pub fn project_created(
    member_id: &str,
    short: &str,
    taken: impl FnMut(&str) -> bool,
) -> ProjectCreated {
    ProjectCreated {
        id: format!("p_{}", crate::auth::random_hex(6)),
        key: project_key(short, taken),
        name: short.to_string(),
        owner_id: Some(member_id.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_key_is_the_name_in_capitals() {
        assert_eq!(project_key("Ana", |_| false), "ANA");
        assert_eq!(project_key("Maria-José", |_| false), "MARIAJOS");
    }

    #[test]
    fn a_taken_key_gets_the_first_free_number_and_stays_short() {
        let taken = ["ANA", "ANA2"];
        assert_eq!(project_key("Ana", |k| taken.contains(&k)), "ANA3");
        let long = ["ABCDEFGH"];
        assert_eq!(project_key("Abcdefghij", |k| long.contains(&k)), "ABCDEFG2");
    }

    #[test]
    fn a_name_with_nothing_to_make_a_key_of_still_gets_one() {
        assert_eq!(project_key("李", |_| false), "ME");
        assert_eq!(project_key("7", |_| false), "ME");
        assert_eq!(project_key("J", |_| false), "JX");
        assert_eq!(project_key("42nd", |_| false), "ND");
    }
}
