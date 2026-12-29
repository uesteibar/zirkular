//! Where the server's published builds are, and the newest one of a channel
//! (`docs/deploy.md`, "Builds and releases").

use std::collections::BTreeMap;
use std::io::Read;
use std::time::Duration;

use flate2::read::GzDecoder;
use reqwest::header::LOCATION;
use reqwest::{StatusCode, Url};
use serde::{Deserialize, Serialize};

use crate::attachments::sha256_hex;
use crate::changelog::Entry;
use crate::error::{Error, Result};

const GITHUB: &str = "https://github.com/uesteibar/zirkular/releases/download/server-builds/";
const GITHUB_HOST: &str = "github.com";
/// Where GitHub redirects a release asset to.
const GITHUB_ASSETS: &str = ".githubusercontent.com";

const MAX_REDIRECTS: usize = 5;
/// The waits between tries: a channel file is absent for a moment while CI
/// replaces it.
const RETRY_AFTER: [Duration; 3] = [
    Duration::from_millis(500),
    Duration::from_secs(1),
    Duration::from_secs(2),
];
const CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
/// How long a download may stand still.
const STALL_TIMEOUT: Duration = Duration::from_secs(30);
const CHANNEL_TIMEOUT: Duration = Duration::from_secs(30);
/// A binary is some 11 MB: this takes a line of 20 kB/s.
const BINARY_TIMEOUT: Duration = Duration::from_secs(600);
const MAX_CHANNEL_FILE: u64 = 64 * 1024;
const MAX_COMPRESSED: u64 = 200 << 20;
const MAX_UNPACKED: u64 = 500 << 20;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, clap::ValueEnum)]
#[serde(rename_all = "lowercase")]
pub enum Channel {
    Main,
    Release,
}

impl std::fmt::Display for Channel {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Channel::Main => "main",
            Channel::Release => "release",
        })
    }
}

/// The channel file: what a channel's newest build is and where to get it.
#[derive(Debug, Clone, Deserialize)]
pub struct Release {
    pub channel: Channel,
    pub version: String,
    pub build: u64,
    pub sha: String,
    pub notes: Option<String>,
    /// What the newest releases bring. A file from before it listed them has none.
    #[serde(default)]
    pub releases: Vec<Entry>,
    pub binaries: BTreeMap<String, Binary>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Binary {
    pub url: String,
    pub sha256: String,
    pub size: u64,
    pub unpacked_sha256: String,
}

/// The address the channel files are at, and so where downloads may go.
#[derive(Debug, Clone)]
pub struct Source {
    base: Url,
    /// GitHub's hosts over https. Otherwise only the base's own origin.
    github: bool,
}

enum Failed {
    Missing,
    /// What a moment may heal.
    Passing(String),
    Lasting(String),
}

fn refused(message: impl Into<String>) -> Error {
    Error::Unprocessable(message.into())
}

impl Source {
    pub fn github() -> Source {
        Source {
            base: Url::parse(GITHUB).expect("the address of the builds is a URL"),
            github: true,
        }
    }

    /// Another address for the channel files. Only debug builds take one from
    /// outside.
    pub fn at(base: &str) -> Result<Source> {
        let base = crate::fetch::parse(&format!("{}/", base.trim_end_matches('/')))?;
        Ok(Source {
            base,
            github: false,
        })
    }

    /// Whether a download may go to `url`. Its first address is on the
    /// channel files' host; a redirect may also lead to GitHub's asset hosts.
    fn allows(&self, url: &Url, redirected: bool) -> bool {
        if !self.github {
            return url.origin() == self.base.origin();
        }
        let host = url.host_str().unwrap_or_default();
        url.scheme() == "https"
            && (host == GITHUB_HOST || (redirected && host.ends_with(GITHUB_ASSETS)))
    }

    fn client(&self) -> Result<reqwest::Client> {
        crate::fetch::install_crypto();
        let source = self.clone();
        let redirects = reqwest::redirect::Policy::custom(move |attempt| {
            if attempt.previous().len() <= MAX_REDIRECTS && source.allows(attempt.url(), true) {
                attempt.follow()
            } else {
                attempt.stop()
            }
        });
        reqwest::Client::builder()
            .redirect(redirects)
            .user_agent(crate::fetch::USER_AGENT)
            .connect_timeout(CONNECT_TIMEOUT)
            .read_timeout(STALL_TIMEOUT)
            .build()
            .map_err(|e| Error::Internal(format!("download client: {e}")))
    }

    /// Gets `url`, at most `max` bytes of it, trying again on what a moment
    /// can heal. `exact` says the body is `max` bytes long. None when it
    /// stayed a 404.
    async fn get(
        &self,
        url: &Url,
        max: u64,
        exact: bool,
        timeout: Duration,
    ) -> Result<Option<Vec<u8>>> {
        if !self.allows(url, false) {
            return Err(refused(format!("will not download from {url}")));
        }
        let client = self.client()?;
        let mut waits = RETRY_AFTER.iter();
        loop {
            let failed = match once(&client, url, max, timeout).await {
                Ok(body) if exact && (body.len() as u64) < max => Failed::Passing(format!(
                    "the download of {url} was short: {} of {max} bytes",
                    body.len()
                )),
                Ok(body) => return Ok(Some(body)),
                Err(failed) => failed,
            };
            match (failed, waits.next()) {
                (Failed::Lasting(why), _) => return Err(refused(why)),
                (_, Some(wait)) => tokio::time::sleep(*wait).await,
                (Failed::Missing, None) => return Ok(None),
                (Failed::Passing(why), None) => return Err(refused(why)),
            }
        }
    }
}

async fn once(
    client: &reqwest::Client,
    url: &Url,
    max: u64,
    timeout: Duration,
) -> std::result::Result<Vec<u8>, Failed> {
    let passing = |e: reqwest::Error| {
        // The causes say what happened; the error itself only that it did.
        let mut why = format!("could not download {url}: {e}");
        let mut cause = std::error::Error::source(&e);
        while let Some(e) = cause {
            why.push_str(&format!(": {e}"));
            cause = e.source();
        }
        Failed::Passing(why)
    };
    let mut response = client
        .get(url.clone())
        .timeout(timeout)
        .send()
        .await
        .map_err(passing)?;
    let status = response.status();
    if status == StatusCode::NOT_FOUND {
        return Err(Failed::Missing);
    }
    if status.is_server_error() || status == StatusCode::TOO_MANY_REQUESTS {
        return Err(Failed::Passing(format!("{url} answered {status}")));
    }
    if status.is_redirection() {
        let to = response.headers().get(LOCATION);
        let to = to.and_then(|v| v.to_str().ok()).unwrap_or("nowhere");
        return Err(Failed::Lasting(format!(
            "will not download from {to}, where {url} redirects"
        )));
    }
    if !status.is_success() {
        return Err(Failed::Lasting(format!("{url} answered {status}")));
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(passing)? {
        if (body.len() + chunk.len()) as u64 > max {
            return Err(Failed::Lasting(format!(
                "{url} is too large: more than {max} bytes"
            )));
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

/// The newest build of a channel; None when the channel has none yet.
pub async fn newest(source: &Source, channel: Channel) -> Result<Option<Release>> {
    let url = source
        .base
        .join(&format!("{channel}.json"))
        .map_err(|e| Error::Internal(format!("channel file address: {e}")))?;
    let Some(body) = source
        .get(&url, MAX_CHANNEL_FILE, false, CHANNEL_TIMEOUT)
        .await?
    else {
        return Ok(None);
    };
    let release: Release = serde_json::from_slice(&body)
        .map_err(|e| refused(format!("{url} is not a channel file: {e}")))?;
    if release.channel != channel {
        return Err(refused(format!(
            "{url} is the file of the {} channel",
            release.channel
        )));
    }
    Ok(Some(release))
}

/// Downloads a build and unpacks it, checking both checksums.
pub async fn download(source: &Source, binary: &Binary) -> Result<Vec<u8>> {
    let url = crate::fetch::parse(&binary.url)?;
    if binary.size > MAX_COMPRESSED {
        return Err(refused(format!(
            "{url} is too large: the channel file says {} bytes",
            binary.size
        )));
    }
    let Some(packed) = source.get(&url, binary.size, true, BINARY_TIMEOUT).await? else {
        return Err(refused(format!("{url} is not there (404)")));
    };
    if sha256_hex(&packed) != binary.sha256 {
        return Err(refused(
            "the sha256 of the download is not the one in the channel file",
        ));
    }
    let mut unpacked = Vec::new();
    GzDecoder::new(packed.as_slice())
        .take(MAX_UNPACKED + 1)
        .read_to_end(&mut unpacked)
        .map_err(|e| refused(format!("could not unpack {url}: {e}")))?;
    if unpacked.len() as u64 > MAX_UNPACKED {
        return Err(refused(format!("{url} unpacks to more than a binary")));
    }
    if sha256_hex(&unpacked) != binary.unpacked_sha256 {
        return Err(refused(
            "the unpacked_sha256 of the binary is not the one in the channel file",
        ));
    }
    Ok(unpacked)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn github_downloads_stay_on_githubs_hosts_over_https() {
        let github = Source::github();
        let allows = |url, redirected| github.allows(&Url::parse(url).unwrap(), redirected);

        assert!(allows("https://github.com/acme/x.gz", false));
        assert!(allows("https://github.com/acme/x.gz", true));
        assert!(allows(
            "https://release-assets.githubusercontent.com/x",
            true
        ));
        // Only a redirect from GitHub leads there.
        assert!(!allows(
            "https://release-assets.githubusercontent.com/x",
            false
        ));
        for url in [
            "http://github.com/acme/x.gz",
            "http://release-assets.githubusercontent.com/x",
            "https://github.com.acme.test/x",
            "https://acme.test/x",
            "https://evilgithubusercontent.com/x",
        ] {
            assert!(!allows(url, false), "{url}");
            assert!(!allows(url, true), "{url}");
        }
    }
}
