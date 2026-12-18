//! The image an agent can add to its avatar: a `data:` URI, small, and one of
//! three raster types. SVG is refused because it can carry script.

use base64::engine::general_purpose::STANDARD;
use base64::Engine;

use crate::error::{Error, Result};

/// The most bytes an image may have once decoded.
pub const MAX_IMAGE_BYTES: usize = 32 * 1024;

const DATA_PREFIX: &str = "data:";
const BASE64_MARK: &str = ";base64,";

struct ImageType {
    media_type: &'static str,
    /// Whether the decoded bytes start like this type's files do.
    has_magic: fn(&[u8]) -> bool,
}

const PNG_MAGIC: [u8; 8] = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
const JPEG_MAGIC: [u8; 3] = [0xFF, 0xD8, 0xFF];

fn is_webp(bytes: &[u8]) -> bool {
    bytes.len() >= 12 && &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP"
}

const TYPES: [ImageType; 3] = [
    ImageType {
        media_type: "image/png",
        has_magic: |b| b.starts_with(&PNG_MAGIC),
    },
    ImageType {
        media_type: "image/jpeg",
        has_magic: |b| b.starts_with(&JPEG_MAGIC),
    },
    ImageType {
        media_type: "image/webp",
        has_magic: is_webp,
    },
];

fn accepted_types() -> String {
    TYPES
        .iter()
        .map(|t| t.media_type)
        .collect::<Vec<_>>()
        .join(", ")
}

/// The longest URI that can hold `MAX_IMAGE_BYTES`: the longest media type and
/// the padded base64 of the cap. Checked before anything is decoded.
fn max_uri_len() -> usize {
    let longest_head = TYPES
        .iter()
        .map(|t| DATA_PREFIX.len() + t.media_type.len() + BASE64_MARK.len())
        .max()
        .unwrap_or(0);
    longest_head + MAX_IMAGE_BYTES.div_ceil(3) * 4
}

fn refuse(reason: String) -> Error {
    Error::Unprocessable(format!("avatar_image {reason}"))
}

/// The image as given, when it is a `data:image/png|jpeg|webp;base64,` URI of
/// at most `MAX_IMAGE_BYTES` whose bytes are that type. Anything else is a 422
/// that says which rule it broke.
pub fn validate(uri: &str) -> Result<String> {
    let uri = uri.trim();
    if uri.len() > max_uri_len() {
        return Err(refuse(format!(
            "is too large: at most {} KB",
            MAX_IMAGE_BYTES / 1024
        )));
    }
    let Some(rest) = uri.strip_prefix(DATA_PREFIX) else {
        return Err(refuse(format!(
            "must be a data URI: data:<type>;base64,<data> with type one of {}",
            accepted_types()
        )));
    };
    let Some((media_type, data)) = rest.split_once(BASE64_MARK) else {
        return Err(refuse("must be base64 encoded (;base64,)".into()));
    };
    let Some(image_type) = TYPES.iter().find(|t| t.media_type == media_type) else {
        return Err(refuse(format!(
            "type {media_type:?} is not accepted: use one of {} (not SVG)",
            accepted_types()
        )));
    };
    let bytes = STANDARD
        .decode(data)
        .map_err(|_| refuse("is not valid base64".into()))?;
    if bytes.len() > MAX_IMAGE_BYTES {
        return Err(refuse(format!(
            "is too large: {} bytes, at most {} KB",
            bytes.len(),
            MAX_IMAGE_BYTES / 1024
        )));
    }
    if !(image_type.has_magic)(&bytes) {
        return Err(refuse(format!(
            "is not a {} image: its bytes do not start like one",
            image_type.media_type
        )));
    }
    Ok(uri.to_string())
}

#[cfg(test)]
pub(crate) mod fixtures {
    use super::*;

    /// A real 1x1 PNG.
    pub const PNG_URI: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
    /// A real 1x1 WebP.
    pub const WEBP_URI: &str =
        "data:image/webp;base64,UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==";

    /// A data URI of `bytes` with the given type.
    pub fn uri(media_type: &str, bytes: &[u8]) -> String {
        format!("data:{media_type};base64,{}", STANDARD.encode(bytes))
    }

    /// `len` bytes that start like a PNG.
    pub fn png_bytes(len: usize) -> Vec<u8> {
        let mut bytes = PNG_MAGIC.to_vec();
        bytes.resize(len, 0);
        bytes
    }
}

#[cfg(test)]
mod tests {
    use super::fixtures::*;
    use super::*;

    fn reason(uri: &str) -> String {
        let error = validate(uri).unwrap_err();
        assert_eq!(error.status(), 422, "{error}");
        error.message()
    }

    #[test]
    fn png_jpeg_and_webp_pass_unchanged() {
        let jpeg = uri("image/jpeg", &[0xFF, 0xD8, 0xFF, 0xE0, 1, 2]);
        for good in [PNG_URI, WEBP_URI, jpeg.as_str()] {
            assert_eq!(validate(good).unwrap(), good);
        }
    }

    #[test]
    fn an_image_of_exactly_the_cap_passes_and_one_byte_more_does_not() {
        assert!(validate(&uri("image/png", &png_bytes(MAX_IMAGE_BYTES))).is_ok());
        let message = reason(&uri("image/png", &png_bytes(MAX_IMAGE_BYTES + 1)));
        assert!(message.contains("too large"), "{message}");
    }

    #[test]
    fn a_uri_too_long_for_the_cap_is_refused_before_it_is_decoded() {
        // Not base64 at all: it can only be refused for its length.
        let long = format!("data:image/png;base64,{}", "!".repeat(max_uri_len()));
        assert!(reason(&long).contains("too large"));
    }

    #[test]
    fn svg_and_other_types_are_refused() {
        let svg = uri(
            "image/svg+xml",
            b"<svg xmlns='http://www.w3.org/2000/svg'/>",
        );
        assert!(reason(&svg).contains("not accepted"));
        assert!(reason(&uri("image/gif", b"GIF89a")).contains("not accepted"));
        assert!(reason("data:text/html;base64,PGI+").contains("not accepted"));
    }

    #[test]
    fn what_is_not_a_base64_data_uri_is_refused() {
        assert!(reason("https://example.com/a.png").contains("data URI"));
        assert!(reason("data:image/png,rawbytes").contains("base64"));
        assert!(reason("data:image/png;base64,@@@@").contains("not valid base64"));
    }

    #[test]
    fn bytes_that_are_not_the_claimed_type_are_refused() {
        let jpeg_as_png = uri("image/png", &[0xFF, 0xD8, 0xFF, 0xE0]);
        assert!(reason(&jpeg_as_png).contains("not a image/png"));
        let riff_but_not_webp = uri("image/webp", b"RIFF\0\0\0\0WAVE");
        assert!(reason(&riff_but_not_webp).contains("not a image/webp"));
        assert!(reason(&uri("image/jpeg", b"hello")).contains("not a image/jpeg"));
        assert!(reason(&uri("image/png", b"")).contains("not a image/png"));
    }
}
