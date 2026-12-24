//! The Zirkular skill, served over MCP as a skill of the Skills extension
//! (`io.modelcontextprotocol/skills`, SEP-2640).
//!
//! The file is embedded in the binary, so a deployed server always serves the
//! skill that was written for its own version. It carries no workspace data.

use std::sync::LazyLock;

use rmcp::model::{
    Resource, ResourceContents, Skill, SkillFrontmatter, SkillResource, SkillResources,
};

/// The skill's `SKILL.md`, as the Agent Skills format wants it.
pub const FILE: &str = include_str!("../../skills/zirkular/SKILL.md");
const MIME_TYPE: &str = "text/markdown";
const FRONTMATTER_FENCE: &str = "---";

pub const URI: &str = "skill://zirkular/SKILL.md";

/// The frontmatter fields the file must have, read once from the file itself.
struct Parsed {
    name: String,
    description: String,
}

static PARSED: LazyLock<Parsed> = LazyLock::new(|| parse(FILE).expect("SKILL.md frontmatter"));

/// `name` and `description` from the single-line `key: value` frontmatter.
fn parse(file: &str) -> Option<Parsed> {
    let rest = file.strip_prefix(FRONTMATTER_FENCE)?.strip_prefix('\n')?;
    let (front, _) = rest.split_once(&format!("\n{FRONTMATTER_FENCE}\n"))?;
    let field = |key: &str| {
        front
            .lines()
            .find_map(|line| line.strip_prefix(key)?.strip_prefix(": "))
            .map(str::to_string)
    };
    Some(Parsed {
        name: field("name")?,
        description: field("description")?,
    })
}

/// The skill's entry for `skills/list` and `skills/get`.
pub fn skill() -> Skill {
    let parsed = &*PARSED;
    Skill::new(
        URI,
        SkillFrontmatter::new(&parsed.name, &parsed.description),
        SkillResources::Files(vec![SkillResource::from_bytes(URI, FILE.as_bytes())]),
    )
}

/// The skill's `SKILL.md` as an ordinary resource, for clients that only read resources.
pub fn resource() -> Resource {
    let parsed = &*PARSED;
    Resource::new(URI, &parsed.name)
        .with_description(&parsed.description)
        .with_mime_type(MIME_TYPE)
        .with_size(FILE.len() as u64)
}

/// The file's text, when `uri` names it.
pub fn contents(uri: &str) -> Option<ResourceContents> {
    (uri == URI).then(|| ResourceContents::text(FILE, URI).with_mime_type(MIME_TYPE))
}

#[cfg(test)]
mod tests {
    use rmcp::model::sha256_digest;

    use super::*;

    #[test]
    fn the_entry_validates_and_its_digest_matches_the_file() {
        let entry = skill();
        entry.validate().unwrap();
        let SkillResources::Files(files) = &entry.resources else {
            panic!("a static file has a manifest");
        };
        assert_eq!(files[0].digest, sha256_digest(FILE.as_bytes()));
        files[0].verify(FILE.as_bytes()).unwrap();
        assert_eq!(entry.name(), "zirkular");
    }
}
