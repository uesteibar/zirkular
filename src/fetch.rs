//! Fetching a URL once on someone's behalf: an attachment, or an app's icon.
//! The fetch carries no credentials, follows few redirects, stops at a size
//! and a time, and never reaches this machine or link-local addresses (cloud
//! metadata lives there). Private and tailnet addresses are reachable on
//! purpose: agents show pages served on the owner's network.

use std::net::{IpAddr, SocketAddr};
use std::sync::Once;
use std::time::Duration;

use reqwest::header::{CONTENT_TYPE, LOCATION};
use reqwest::Url;

use crate::error::{Error, Result};

pub const MAX_REDIRECTS: usize = 3;
pub const TIMEOUT: Duration = Duration::from_secs(10);
pub(crate) const USER_AGENT: &str = concat!("Zirkular/", env!("ZIRKULAR_VERSION"));
const SCHEMES: [&str; 2] = ["http", "https"];
const FETCH_REFUSAL: &str = "this machine, link-local or multicast";
const PUSH_REFUSAL: &str = "a push goes only to a public host";

/// What fetches may reach. The default is what the server runs with.
#[derive(Debug, Clone, Default)]
pub struct Policy {
    /// Lets fetches reach this machine. Only tests set it.
    pub allow_loopback: bool,
    /// Where app icons are looked for instead of `https://<domain>`. Only
    /// tests set it.
    pub icon_origin: Option<String>,
}

pub struct Fetched {
    pub bytes: Vec<u8>,
    pub content_type: Option<String>,
    /// Where the bytes came from, after redirects.
    pub url: Url,
}

fn refused(message: impl Into<String>) -> Error {
    Error::Unprocessable(message.into())
}

/// A URL a fetch may start from: http or https, with a host and no
/// credentials in it.
pub fn parse(url: &str) -> Result<Url> {
    let parsed = Url::parse(url.trim()).map_err(|e| refused(format!("bad URL {url:?}: {e}")))?;
    if !SCHEMES.contains(&parsed.scheme()) {
        return Err(refused(format!(
            "only http and https URLs can be fetched, not {}:",
            parsed.scheme()
        )));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(refused(
            "a URL to fetch must not carry credentials: the fetch sends none",
        ));
    }
    if parsed.host().is_none() {
        return Err(refused(format!("the URL {url:?} has no host")));
    }
    Ok(parsed)
}

/// Whether a fetch may connect to this address.
pub fn reachable(ip: IpAddr, policy: &Policy) -> bool {
    let ip = unmapped(ip);
    if ip.is_loopback() {
        return policy.allow_loopback;
    }
    match ip {
        IpAddr::V4(v4) => {
            let this_network = v4.octets()[0] == 0;
            !(v4.is_unspecified()
                || this_network
                || v4.is_link_local()
                || v4.is_multicast()
                || v4.is_broadcast())
        }
        IpAddr::V6(v6) => {
            let link_local = (v6.segments()[0] & 0xffc0) == 0xfe80;
            !(v6.is_unspecified() || link_local || v6.is_multicast())
        }
    }
}

/// Whether a push may connect to this address: only public hosts, where push
/// services live. Unlike fetches, a subscription never reaches the owner's
/// network.
pub fn public(ip: IpAddr, policy: &Policy) -> bool {
    let private = match unmapped(ip) {
        IpAddr::V4(v4) => {
            let [a, b, ..] = v4.octets();
            let shared = a == 100 && (b & 0xc0) == 64;
            v4.is_private() || shared
        }
        IpAddr::V6(v6) => (v6.segments()[0] & 0xfe00) == 0xfc00,
    };
    !private && reachable(ip, policy)
}

fn unmapped(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V6(v6) => v6.to_ipv4_mapped().map_or(ip, IpAddr::V4),
        v4 => v4,
    }
}

/// The addresses `url` resolves to, each one allowed by `allowed`, which
/// `refusal` names (such as "this machine, link-local or multicast").
async fn addresses(
    url: &Url,
    policy: &Policy,
    allowed: fn(IpAddr, &Policy) -> bool,
    refusal: &str,
) -> Result<Vec<SocketAddr>> {
    let host = url.host_str().unwrap_or_default();
    let port = url.port_or_known_default().unwrap_or(80);
    let bare = host.trim_start_matches('[').trim_end_matches(']');
    let found: Vec<SocketAddr> = match bare.parse::<IpAddr>() {
        Ok(ip) => vec![SocketAddr::new(ip, port)],
        Err(_) => tokio::net::lookup_host((bare, port))
            .await
            .map_err(|e| refused(format!("could not resolve {host}: {e}")))?
            .collect(),
    };
    if found.is_empty() {
        return Err(refused(format!("could not resolve {host}")));
    }
    // Every address must be fine: a name that also points here is refused.
    if let Some(bad) = found.iter().find(|a| !allowed(a.ip(), policy)) {
        return Err(refused(format!(
            "{host} resolves to {}, which may not be reached ({refusal})",
            bad.ip()
        )));
    }
    Ok(found)
}

/// ring, not aws-lc: it builds without a C toolchain. Its missing
/// post-quantum key exchange does not matter for fetching a public picture.
#[allow(deprecated)]
pub(crate) fn install_crypto() {
    static ONCE: Once = Once::new();
    ONCE.call_once(|| {
        // Fails only when a provider is already installed, which is fine.
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}

/// A client that connects only to the addresses already checked, so the name
/// cannot resolve elsewhere between the check and the connection.
fn client(url: &Url, addrs: &[SocketAddr]) -> Result<reqwest::Client> {
    install_crypto();
    let mut builder = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .no_proxy()
        .user_agent(USER_AGENT)
        .timeout(TIMEOUT);
    if let Some(host) = url.host_str() {
        builder = builder.resolve_to_addrs(host, addrs);
    }
    builder
        .build()
        .map_err(|e| Error::Internal(format!("fetch client: {e}")))
}

/// Gets the URL, following at most [`MAX_REDIRECTS`] redirects, each checked
/// like the first, and reads at most `max_bytes`.
pub async fn get(policy: &Policy, url: &str, max_bytes: usize) -> Result<Fetched> {
    let start = parse(url)?;
    match tokio::time::timeout(TIMEOUT, follow(policy, start, max_bytes)).await {
        Ok(result) => result,
        Err(_) => Err(refused(format!(
            "fetching {url} took longer than {} s",
            TIMEOUT.as_secs()
        ))),
    }
}

async fn follow(policy: &Policy, mut url: Url, max_bytes: usize) -> Result<Fetched> {
    for _ in 0..=MAX_REDIRECTS {
        let addrs = addresses(&url, policy, reachable, FETCH_REFUSAL).await?;
        let response = client(&url, &addrs)?
            .get(url.clone())
            .send()
            .await
            .map_err(|e| refused(format!("fetching {url} failed: {e}")))?;
        let status = response.status();
        if status.is_redirection() {
            let location = response
                .headers()
                .get(LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| refused(format!("{url} redirected without a Location")))?;
            let next = url
                .join(location)
                .map_err(|e| refused(format!("{url} redirected to a bad URL: {e}")))?;
            url = parse(next.as_str())?;
            continue;
        }
        if !status.is_success() {
            return Err(refused(format!("{url} answered {status}")));
        }
        let content_type = response
            .headers()
            .get(CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);
        let bytes = read_capped(response, max_bytes).await?;
        return Ok(Fetched {
            bytes,
            content_type,
            url,
        });
    }
    Err(refused(format!(
        "too many redirects: a fetch follows at most {MAX_REDIRECTS}"
    )))
}

/// What a push service answered: the status and, when it was not a success,
/// the start of its body made safe for a log line (see [`PUSH_ANSWER_BYTES`]).
#[derive(Debug)]
pub struct Answer {
    pub status: reqwest::StatusCode,
    pub body: String,
}

/// How much of a refusal's body a push keeps. The rest is never read.
pub const PUSH_ANSWER_BYTES: usize = 300;

/// Posts `body` once to a public host, without following a redirect: the
/// status it answered and, for a refusal, the start of its body. Pushes go
/// this way.
pub async fn post(
    policy: &Policy,
    url: &str,
    headers: reqwest::header::HeaderMap,
    body: Vec<u8>,
) -> Result<Answer> {
    let url = parse(url)?;
    let addrs = addresses(&url, policy, public, PUSH_REFUSAL).await?;
    let response = client(&url, &addrs)?
        .post(url.clone())
        .headers(headers)
        .body(body)
        .send()
        .await
        .map_err(|e| {
            refused(format!(
                "posting to {} failed: {e}",
                url.origin().ascii_serialization()
            ))
        })?;
    let status = response.status();
    let body = if status.is_success() {
        String::new()
    } else {
        read_loggable(response, PUSH_ANSWER_BYTES).await
    };
    Ok(Answer { status, body })
}

/// The first `max_bytes` of the body as one line of text: lossy UTF-8, control
/// characters (newlines included) as spaces, cut at a character boundary and
/// marked with `…` when there was more. Stops reading once it has enough; a
/// body that cannot be read gives what came before.
async fn read_loggable(mut response: reqwest::Response, max_bytes: usize) -> String {
    let mut bytes = Vec::new();
    while bytes.len() <= max_bytes {
        match response.chunk().await {
            Ok(Some(chunk)) => bytes.extend_from_slice(&chunk),
            _ => break,
        }
    }
    loggable(&bytes, max_bytes)
}

pub(crate) fn loggable(bytes: &[u8], max_bytes: usize) -> String {
    let truncated = bytes.len() > max_bytes;
    let bytes = &bytes[..bytes.len().min(max_bytes)];
    let text = match std::str::from_utf8(bytes) {
        Ok(text) => text.to_owned(),
        // The cut fell inside a character: drop the half.
        Err(e) if truncated && e.error_len().is_none() => {
            String::from_utf8_lossy(&bytes[..e.valid_up_to()]).into_owned()
        }
        Err(_) => String::from_utf8_lossy(bytes).into_owned(),
    };
    let line: String = text
        .chars()
        .map(|c| if c.is_control() { ' ' } else { c })
        .collect();
    let line = line.trim();
    if truncated {
        format!("{line}…")
    } else {
        line.to_owned()
    }
}

async fn read_capped(mut response: reqwest::Response, max_bytes: usize) -> Result<Vec<u8>> {
    let too_large = || {
        refused(format!(
            "the file is too large: more than {max_bytes} bytes"
        ))
    };
    if response
        .content_length()
        .is_some_and(|n| n > max_bytes as u64)
    {
        return Err(too_large());
    }
    let mut bytes = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|e| refused(format!("reading the response failed: {e}")))?
    {
        if bytes.len() + chunk.len() > max_bytes {
            return Err(too_large());
        }
        bytes.extend_from_slice(&chunk);
    }
    Ok(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fetches_reach_private_and_tailnet_hosts_but_not_this_machine_or_link_local() {
        let strict = Policy::default();
        for open in [
            "10.0.0.5",
            "192.168.1.2",
            "100.101.102.103",
            "93.184.216.34",
            "fd7a:115c:a1e0::1",
        ] {
            assert!(reachable(open.parse().unwrap(), &strict), "{open}");
        }
        for closed in [
            "127.0.0.1",
            "0.0.0.0",
            "0.1.2.3",
            "169.254.169.254",
            "224.0.0.1",
            "255.255.255.255",
            "::1",
            "::",
            "fe80::1",
            "::ffff:127.0.0.1",
            "::ffff:169.254.169.254",
        ] {
            assert!(!reachable(closed.parse().unwrap(), &strict), "{closed}");
        }
        let local = Policy {
            allow_loopback: true,
            ..Policy::default()
        };
        assert!(reachable("127.0.0.1".parse().unwrap(), &local));
        assert!(!reachable("169.254.169.254".parse().unwrap(), &local));
    }

    #[test]
    fn pushes_reach_only_public_hosts() {
        let strict = Policy::default();
        for open in [
            "93.184.216.34",
            "142.250.184.234",
            "2a00:1450:4003:80f::200a",
        ] {
            assert!(public(open.parse().unwrap(), &strict), "{open}");
        }
        for closed in [
            "10.0.0.5",
            "172.16.0.1",
            "192.168.1.2",
            "100.101.102.103",
            "fd7a:115c:a1e0::1",
            "::ffff:192.168.1.2",
            "127.0.0.1",
            "169.254.169.254",
            "fe80::1",
        ] {
            assert!(!public(closed.parse().unwrap(), &strict), "{closed}");
        }
        let local = Policy {
            allow_loopback: true,
            ..Policy::default()
        };
        assert!(public("127.0.0.1".parse().unwrap(), &local));
        assert!(!public("10.0.0.5".parse().unwrap(), &local));
    }

    #[test]
    fn only_plain_http_and_https_urls_start_a_fetch() {
        assert!(parse("https://example.com/a.png").is_ok());
        for bad in [
            "file:///etc/passwd",
            "ftp://example.com/a",
            "https://u:p@example.com/",
            "nonsense",
        ] {
            assert!(parse(bad).is_err(), "{bad}");
        }
    }
}
