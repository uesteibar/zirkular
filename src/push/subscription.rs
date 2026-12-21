//! What a phone or browser sends to register for pushes, checked once for
//! both routes.

use base64::alphabet::URL_SAFE;
use base64::engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use base64::Engine;

use super::crypto;
use crate::error::{Error, Result};
use crate::model::NewPushSubscription;

/// Push services hand out endpoints of a few hundred characters.
pub const ENDPOINT_MAX: usize = 2048;
/// As long as a device's name.
pub const BROWSER_NAME_MAX: usize = 80;

const HTTPS: &str = "https";

/// Browsers give keys without padding, some libraries with it.
const BASE64URL: GeneralPurpose = GeneralPurpose::new(
    &URL_SAFE,
    GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent),
);

pub fn check(endpoint: &str, p256dh: &str, auth: &str) -> Result<NewPushSubscription> {
    let endpoint = endpoint.trim();
    let url = reqwest::Url::parse(endpoint).ok();
    let https = url
        .as_ref()
        .is_some_and(|u| u.scheme() == HTTPS && u.host_str().is_some_and(|h| !h.is_empty()));
    if !https || endpoint.len() > ENDPOINT_MAX {
        return Err(Error::Invalid(format!(
            "endpoint is the https: URL your push service gave this subscription \
             (PushSubscription.endpoint, or the relay's register answer), at most \
             {ENDPOINT_MAX} characters; got {:?}",
            shortened(endpoint)
        )));
    }
    let p256dh = BASE64URL
        .decode(p256dh.trim())
        .ok()
        .filter(|key| crypto::is_receiver_key(key))
        .ok_or_else(|| {
            Error::Invalid(
                "p256dh is the subscription's public key: base64url of an uncompressed \
                 P-256 point, 65 bytes (PushSubscription.getKey(\"p256dh\"))"
                    .into(),
            )
        })?;
    let auth = BASE64URL
        .decode(auth.trim())
        .ok()
        .filter(|secret| secret.len() == crypto::AUTH_LEN)
        .ok_or_else(|| {
            Error::Invalid(format!(
                "auth is the subscription's auth secret: base64url of {} bytes \
                 (PushSubscription.getKey(\"auth\"))",
                crypto::AUTH_LEN
            ))
        })?;
    Ok(NewPushSubscription {
        endpoint: endpoint.to_string(),
        p256dh,
        auth,
    })
}

/// A browser's name, trimmed: what tells it apart from the human's others.
pub fn browser_name(name: &str) -> Result<String> {
    let name = name.trim();
    if name.is_empty() || name.chars().count() > BROWSER_NAME_MAX {
        return Err(Error::Invalid(format!(
            "name is what this browser is called in your list, 1 to {BROWSER_NAME_MAX} \
             characters, such as \"Firefox on Linux\""
        )));
    }
    Ok(name.to_string())
}

fn shortened(text: &str) -> String {
    const SHOWN: usize = 80;
    match text.char_indices().nth(SHOWN) {
        Some((at, _)) => format!("{}…", &text[..at]),
        None => text.to_string(),
    }
}
