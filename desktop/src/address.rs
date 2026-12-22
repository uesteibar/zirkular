//! What the person types as the server's address, turned into an origin.

use std::fmt;

use url::{Host, Url};

#[derive(Debug, PartialEq, Eq)]
pub enum AddressError {
    Empty,
    Invalid,
    Scheme,
    Insecure,
    Credentials,
}

impl fmt::Display for AddressError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(match self {
            Self::Empty => "Enter your server's address.",
            Self::Invalid => "That is not an address. It looks like https://zirkular.example.com.",
            Self::Scheme => "Start the address with https://.",
            Self::Insecure => {
                "Use https://. Plain http:// works only for a server on this computer (localhost)."
            }
            Self::Credentials => "Leave the name and password out of the address.",
        })
    }
}

/// The origin the app stores and opens. `https` is required, except `http` on
/// this machine; a path, query or fragment is dropped.
pub fn server_origin(input: &str) -> Result<Url, AddressError> {
    let input = input.trim();
    if input.is_empty() {
        return Err(AddressError::Empty);
    }
    let parsed = if input.contains("://") {
        Url::parse(input)
    } else {
        // No scheme typed: the one that can work for that host.
        Url::parse(&format!("https://{input}")).map(|mut url| {
            if is_loopback(&url) {
                // Both schemes are special, so this cannot fail.
                let _ = url.set_scheme("http");
            }
            url
        })
    };
    let url = parsed.map_err(|_| AddressError::Invalid)?;
    match url.scheme() {
        "https" => {}
        "http" if is_loopback(&url) => {}
        "http" => return Err(AddressError::Insecure),
        _ => return Err(AddressError::Scheme),
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err(AddressError::Credentials);
    }
    Url::parse(&url.origin().ascii_serialization()).map_err(|_| AddressError::Invalid)
}

fn is_loopback(url: &Url) -> bool {
    match url.host() {
        Some(Host::Domain(name)) => name == "localhost",
        Some(Host::Ipv4(ip)) => ip.is_loopback(),
        Some(Host::Ipv6(ip)) => ip.is_loopback(),
        None => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_only_the_origin() {
        for (input, origin) in [
            ("zirkular.example.com", "https://zirkular.example.com"),
            (
                "  https://zirkular.example.com/ZIR-1?x=1#y \n",
                "https://zirkular.example.com",
            ),
            (
                "HTTPS://Zirkular.Example.com:443/",
                "https://zirkular.example.com",
            ),
            (
                "https://zirkular.example.com:8443",
                "https://zirkular.example.com:8443",
            ),
            ("localhost:7777", "http://localhost:7777"),
            ("127.0.0.1:7777/board", "http://127.0.0.1:7777"),
            ("[::1]:7777", "http://[::1]:7777"),
            ("http://localhost:7777/", "http://localhost:7777"),
            ("https://localhost:7777", "https://localhost:7777"),
        ] {
            let url = server_origin(input).unwrap_or_else(|e| panic!("{input}: {e:?}"));
            assert_eq!(url.origin().ascii_serialization(), origin, "{input}");
            assert_eq!(url.as_str(), format!("{origin}/"), "{input}");
        }
    }

    #[test]
    fn refuses_with_the_reason() {
        for (input, error) in [
            ("", AddressError::Empty),
            ("   ", AddressError::Empty),
            ("http://zirkular.example.com", AddressError::Insecure),
            ("http://192.168.1.10:7777", AddressError::Insecure),
            ("http://localhost.example.com", AddressError::Insecure),
            ("ftp://zirkular.example.com", AddressError::Scheme),
            ("file:///etc/passwd", AddressError::Scheme),
            (
                "https://me:secret@zirkular.example.com",
                AddressError::Credentials,
            ),
            ("zirkular example", AddressError::Invalid),
            ("https://", AddressError::Invalid),
        ] {
            assert_eq!(server_origin(input), Err(error), "{input:?}");
        }
    }
}
