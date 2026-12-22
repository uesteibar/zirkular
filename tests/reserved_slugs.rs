//! The slugs the app keeps for its own addresses live twice: on the server,
//! which refuses them, and in the web app, which says so while one is typed.
//! They must be the same list.

use zirkular::workspace::RESERVED_SLUGS;

const WEB_SOURCE: &str = include_str!("../web/src/shell/workspaceSlug.ts");
const WEB_LIST_START: &str = "RESERVED: readonly string[] = [";

fn web_slugs() -> Vec<&'static str> {
    let start = WEB_SOURCE.find(WEB_LIST_START).unwrap() + WEB_LIST_START.len();
    let list = &WEB_SOURCE[start..];
    list[..list.find(']').unwrap()]
        .split(',')
        .map(|item| item.trim().trim_matches('\''))
        .filter(|slug| !slug.is_empty())
        .collect()
}

#[test]
fn the_server_and_the_web_app_reserve_the_same_slugs() {
    assert_eq!(RESERVED_SLUGS.to_vec(), web_slugs());
}
