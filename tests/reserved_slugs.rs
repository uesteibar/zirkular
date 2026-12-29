//! The slugs the app keeps for its own addresses live three times: on the
//! server, which refuses them, and in the web and Android apps, which say so
//! while one is typed. All three are held to one list.

use zirkular::workspace::RESERVED_SLUGS;

const SHARED: &str = include_str!("../android/parity/reserved-slugs.json");

#[test]
fn the_server_reserves_the_shared_list() {
    let shared: Vec<String> = serde_json::from_str(SHARED).unwrap();
    assert_eq!(RESERVED_SLUGS.to_vec(), shared);
}
