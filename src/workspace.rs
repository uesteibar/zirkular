//! What a workspace is called, and the rules for it.

/// The workspace every instance starts with.
pub const FIRST_NAME: &str = "Zirkular";
pub const FIRST_SLUG: &str = "zirkular";

pub fn new_id() -> String {
    format!("w_{}", crate::auth::random_hex(6))
}
