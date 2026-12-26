// What a build calls itself. `build.rs` runs this and `tests/build_identity.rs` checks it.

/// Every short SHA has this length, whatever git or CI would abbreviate to.
pub const SHA_LEN: usize = 8;

#[derive(Debug, PartialEq, Eq)]
pub struct Identity {
    pub sha: String,
    pub version: String,
    pub channel: String,
    pub number: Option<u64>,
}

/// `env` reads an environment variable and `git` runs git and gives its output.
/// The `ZIRKULAR_BUILD_*` variables win; an empty one counts as unset. Git is
/// asked only for what they do not say.
pub fn identity(
    env: impl Fn(&str) -> Option<String>,
    git: impl Fn(&[&str]) -> Option<String>,
) -> Result<Identity, String> {
    let var = |name: &str| env(name).filter(|v| !v.is_empty());

    let sha = match var("ZIRKULAR_BUILD_SHA") {
        Some(sha) if sha.len() >= SHA_LEN && sha.bytes().all(|b| b.is_ascii_hexdigit()) => {
            sha[..SHA_LEN].to_string()
        }
        Some(sha) => {
            return Err(format!(
            "ZIRKULAR_BUILD_SHA must be a commit SHA of at least {SHA_LEN} hex digits, got {sha:?}"
        ))
        }
        None => checkout_sha(&git),
    };

    let channel = var("ZIRKULAR_BUILD_CHANNEL").unwrap_or_else(|| "source".into());
    let version = match channel.as_str() {
        "release" => var("ZIRKULAR_BUILD_VERSION")
            .ok_or("a release build needs ZIRKULAR_BUILD_VERSION, like 1.2.3")?,
        "main" | "source" => format!("{channel}-{sha}"),
        _ => {
            return Err(format!(
                "ZIRKULAR_BUILD_CHANNEL must be release or main, got {channel:?}"
            ))
        }
    };

    let number = match var("ZIRKULAR_BUILD_NUMBER") {
        Some(n) => Some(
            n.parse()
                .map_err(|_| format!("ZIRKULAR_BUILD_NUMBER must be a number, got {n:?}"))?,
        ),
        // A shallow clone counts only the commits it has.
        None if git(&["rev-parse", "--is-shallow-repository"]).as_deref() == Some("false") => {
            git(&["rev-list", "--count", "HEAD"]).and_then(|n| n.parse().ok())
        }
        None => None,
    };

    Ok(Identity {
        sha,
        version,
        channel,
        number,
    })
}

/// The SHA of the checkout, plus `-dirty` when the tree has changes; `unknown` without git.
fn checkout_sha(git: &impl Fn(&[&str]) -> Option<String>) -> String {
    let Some(sha) = git(&["rev-parse", "HEAD"]).filter(|s| s.len() >= SHA_LEN) else {
        return "unknown".into();
    };
    let dirty =
        git(&["status", "--porcelain", "--untracked-files=no"]).is_some_and(|s| !s.is_empty());
    let dirty = if dirty { "-dirty" } else { "" };
    format!("{}{dirty}", &sha[..SHA_LEN])
}
