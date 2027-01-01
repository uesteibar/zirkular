//! The bytes of files on issues (law 21). A file is stored once under the sha256 of
//! its content, in `<home>/issue-files/<first two hex digits>/<sha256>`. The
//! database holds only metadata, and a row is written only after its bytes are
//! in place, so a crash leaves at worst a file no row points to, which the sweep
//! removes once nothing can bring it back.

use std::collections::HashSet;
use std::io::SeekFrom;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, SystemTime};

use axum::body::Bytes;
use futures_util::{Stream, StreamExt};
use sha2::{Digest, Sha256};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::sync::Semaphore;

use crate::apply::{file_name, MAX_NAME_CHARS};
use crate::error::{Error, Result};
use crate::heif;

/// Where the files live inside the data directory.
pub const DIR: &str = "issue-files";
/// The last segment the routes under `/api/files/{id}/` already use.
const RESERVED_SEGMENTS: [&str; 1] = ["restore"];
/// What a file named like one of them gets after its name in a URL.
const RESERVED_SUFFIX: &str = "-file";
/// Environment variable that sets the largest file, in bytes.
pub const MAX_BYTES_ENV: &str = "ZIRKULAR_MAX_ATTACHMENT_BYTES";
pub const DEFAULT_MAX_BYTES: u64 = 50 * 1024 * 1024;
/// What `upload_file` takes, as the file's own bytes before base64.
pub const MCP_MAX_BYTES: usize = 5 * 1024 * 1024;
/// The type of everything that is not shown inline.
pub const OCTET_STREAM: &str = "application/octet-stream";
/// How long a browser may keep a file. The bytes behind an id never change.
pub const CACHE_SECS: u64 = 31_536_000;
/// Slack on top of the restore window before an unreferenced file is swept.
pub const SWEEP_MARGIN_MS: i64 = 60 * 1000;
/// How long a file uploaded before its issue exists waits for it.
pub const PENDING_TTL_MS: i64 = 24 * 60 * 60 * 1000;
/// How often the sweep runs while the server is up.
pub const SWEEP_EVERY: Duration = Duration::from_secs(60 * 60);
/// A temp file older than this was left by a crash or a dropped connection.
const TEMP_STALE: Duration = Duration::from_secs(60 * 60);

const TEMP_PREFIX: &str = ".tmp-";
const FAN_OUT_CHARS: usize = 2;
const HASH_CHARS: usize = 64;
const SNIFF_BYTES: usize = 512;
const READ_CHUNK: usize = 64 * 1024;
/// What a URL and a header keep of a file name.
const MAX_SLUG_CHARS: usize = 100;
const FALLBACK_NAME: &str = "file";
const JPEG_SUFFIX: &str = ".jpg";
/// Extensions of a converted photo's name that `JPEG_SUFFIX` takes the place of.
const REPLACED_EXTENSIONS: [&str; 5] = ["heic", "heif", "hif", "jpg", "jpeg"];

/// Types a browser may show inline, by what the first bytes say. Nothing else is,
/// SVG and HTML included: they can run script.
const INLINE_TYPES: [&str; 8] = [
    "image/png",
    "image/jpeg",
    "image/gif",
    "image/webp",
    "image/avif",
    "video/mp4",
    "video/webm",
    "video/quicktime",
];

const MP4_BRANDS: [&[u8]; 9] = [
    b"isom", b"iso2", b"iso4", b"iso5", b"iso6", b"mp41", b"mp42", b"avc1", b"M4V ",
];
pub(crate) const AVIF_BRANDS: [&[u8]; 2] = [b"avif", b"avis"];
const QUICKTIME_BRAND: &[u8] = b"qt  ";
const WEBM_DOCTYPE: &[u8] = b"webm";

/// The type of a file from its first bytes, never from a name or a header a
/// client sent. `OCTET_STREAM` when it is not one of the inline types.
pub fn detect_type(head: &[u8]) -> &'static str {
    if head.starts_with(b"\x89PNG\r\n\x1a\n") {
        "image/png"
    } else if head.starts_with(&[0xFF, 0xD8, 0xFF]) {
        "image/jpeg"
    } else if head.starts_with(b"GIF87a") || head.starts_with(b"GIF89a") {
        "image/gif"
    } else if head.len() >= 12 && &head[..4] == b"RIFF" && &head[8..12] == b"WEBP" {
        "image/webp"
    } else if head.starts_with(&[0x1A, 0x45, 0xDF, 0xA3]) {
        // EBML: WebM and Matroska share it, the doctype tells them apart.
        let doctype = head[..head.len().min(64)]
            .windows(WEBM_DOCTYPE.len())
            .any(|w| w == WEBM_DOCTYPE);
        if doctype {
            "video/webm"
        } else {
            OCTET_STREAM
        }
    } else {
        let mut kind = OCTET_STREAM;
        for brand in ftyp_brands(head) {
            if AVIF_BRANDS.contains(&brand) {
                return "image/avif";
            }
            if brand == QUICKTIME_BRAND {
                kind = "video/quicktime";
            } else if MP4_BRANDS.contains(&brand) && kind == OCTET_STREAM {
                kind = "video/mp4";
            }
        }
        kind
    }
}

/// The brands an ISO media file (MP4, AVIF, HEIF) says it is, the major one
/// first. None for any other file.
pub(crate) fn ftyp_brands(head: &[u8]) -> impl Iterator<Item = &[u8]> {
    let boxed = match head {
        [a, b, c, d, b'f', b't', b'y', b'p', ..] if head.len() >= 12 => {
            let size = u32::from_be_bytes([*a, *b, *c, *d]) as usize;
            &head[8..size.clamp(12, head.len())]
        }
        _ => &[],
    };
    let (words, _) = boxed.as_chunks::<4>();
    words
        .iter()
        .enumerate()
        // The second word is a version number, not a brand.
        .filter(|(i, _)| *i != 1)
        .map(|(_, brand)| brand.as_slice())
}

pub fn is_inline(content_type: &str) -> bool {
    INLINE_TYPES.contains(&content_type)
}

pub fn is_image(content_type: &str) -> bool {
    content_type.starts_with("image/") && is_inline(content_type)
}

/// The name as a URL segment: the last path part, ASCII letters, digits, `.`,
/// `_` and `-`, no leading dot. The file is found by its id, so this is only
/// for the eye.
pub fn url_name(name: &str) -> String {
    let base = base_name(name);
    let mut slug = String::new();
    for c in base.chars() {
        let kept = c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-';
        let c = if kept { c } else { '-' };
        if c == '-' && slug.ends_with('-') {
            continue;
        }
        slug.push(c);
    }
    let slug: String = slug
        .trim_matches(|c| c == '.' || c == '-')
        .chars()
        .take(MAX_SLUG_CHARS)
        .collect();
    if slug.is_empty() {
        FALLBACK_NAME.to_string()
    } else if RESERVED_SEGMENTS.contains(&slug.to_ascii_lowercase().as_str()) {
        format!("{slug}{RESERVED_SUFFIX}")
    } else {
        slug
    }
}

/// What follows the last `/` or `\`, without control characters or a leading dot.
fn base_name(name: &str) -> String {
    let last = name.rsplit(['/', '\\']).next().unwrap_or(name);
    last.chars()
        .filter(|c| !c.is_control())
        .collect::<String>()
        .trim()
        .trim_start_matches('.')
        .to_string()
}

/// `Content-Disposition` for a file: `inline` or `attachment`, an ASCII
/// `filename` for old clients and the real name in `filename*` (RFC 6266).
pub fn content_disposition(inline: bool, name: &str) -> String {
    let base = base_name(name);
    let base = if base.is_empty() {
        FALLBACK_NAME.to_string()
    } else {
        base
    };
    let ascii: String = base
        .chars()
        .map(|c| {
            if c.is_ascii_graphic() && !matches!(c, '"' | '\\' | '%' | ';') || c == ' ' {
                c
            } else {
                '_'
            }
        })
        .take(MAX_SLUG_CHARS)
        .collect();
    let mut encoded = String::new();
    for byte in base.bytes() {
        let attr_char = byte.is_ascii_alphanumeric()
            || matches!(
                byte,
                b'!' | b'#' | b'$' | b'&' | b'+' | b'-' | b'.' | b'^' | b'_' | b'`' | b'|' | b'~'
            );
        if attr_char {
            encoded.push(byte as char);
        } else {
            encoded.push_str(&format!("%{byte:02X}"));
        }
    }
    let kind = if inline { "inline" } else { "attachment" };
    format!("{kind}; filename=\"{ascii}\"; filename*=UTF-8''{encoded}")
}

/// Where the files are served: `/api/files/<id>/<name>`.
pub const ROUTE: &str = "/api/files/";

/// The route that serves an attachment.
pub fn url(id: &str, name: &str) -> String {
    format!("{ROUTE}{id}/{}", url_name(name))
}

/// The ids of the files a Markdown text links to, in order of appearance, each
/// once. Any id: whether it names a file is for the caller to find out.
pub fn linked_ids(text: &str) -> Vec<String> {
    let mut ids: Vec<String> = vec![];
    for (at, _) in text.match_indices(ROUTE) {
        let rest = &text[at + ROUTE.len()..];
        let id: String = rest
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric() || *c == '_')
            .collect();
        let closed = rest[id.len()..].starts_with('/');
        if closed && !id.is_empty() && !ids.contains(&id) {
            ids.push(id);
        }
    }
    ids
}

/// Markdown that shows the file: an image inline, anything else as a link.
pub fn markdown(id: &str, name: &str, content_type: &str) -> String {
    let label: String = base_name(name)
        .chars()
        .filter(|c| !matches!(c, '[' | ']' | '(' | ')' | '\\' | '<' | '>'))
        .collect();
    let label = if label.is_empty() {
        FALLBACK_NAME.to_string()
    } else {
        label
    };
    let bang = if is_image(content_type) { "!" } else { "" };
    format!("{bang}[{label}]({})", url(id, name))
}

/// What a client of the API sees of an attachment.
pub fn view(a: &crate::model::IssueFile) -> serde_json::Value {
    with_links(serde_json::to_value(a), &a.id, &a.name, &a.content_type)
}

/// What a client sees of a file that waits for its issue: the same shape.
pub fn pending_view(a: &crate::model::PendingFile) -> serde_json::Value {
    with_links(serde_json::to_value(a), &a.id, &a.name, &a.content_type)
}

fn with_links(
    value: serde_json::Result<serde_json::Value>,
    id: &str,
    name: &str,
    content_type: &str,
) -> serde_json::Value {
    let mut value = value.unwrap_or_default();
    if let Some(map) = value.as_object_mut() {
        map.insert("url".into(), url(id, name).into());
        map.insert("markdown".into(), markdown(id, name, content_type).into());
    }
    value
}

/// The largest file, from `ZIRKULAR_MAX_ATTACHMENT_BYTES` or the default.
pub fn max_bytes_from(value: Option<&str>) -> Result<u64> {
    match value.map(str::trim).filter(|v| !v.is_empty()) {
        None => Ok(DEFAULT_MAX_BYTES),
        Some(v) => v
            .parse::<u64>()
            .ok()
            .filter(|n| *n > 0)
            .ok_or_else(|| Error::Invalid(format!("{MAX_BYTES_ENV} must be a number of bytes"))),
    }
}

/// `photo.heic` → `photo.jpg`, no longer than a name may be.
fn jpeg_name(name: &str) -> String {
    let stem = match name.rsplit_once('.') {
        Some((stem, extension))
            if !stem.is_empty()
                && REPLACED_EXTENSIONS
                    .iter()
                    .any(|e| extension.eq_ignore_ascii_case(e)) =>
        {
            stem
        }
        _ => name,
    };
    let room = MAX_NAME_CHARS - JPEG_SUFFIX.len();
    let stem: String = stem.chars().take(room).collect();
    format!("{stem}{JPEG_SUFFIX}")
}

/// A file that was written and hashed but is not in place yet. Dropping it
/// removes the temp file, so every early return and every dropped connection
/// cleans up.
pub struct Staged {
    path: PathBuf,
    pub sha256: String,
    pub size: u64,
    pub content_type: &'static str,
    heif: bool,
    placed: bool,
}

impl Drop for Staged {
    fn drop(&mut self) {
        if !self.placed {
            let _ = std::fs::remove_file(&self.path);
        }
    }
}

pub struct IssueFiles {
    root: PathBuf,
    max_bytes: u64,
    /// Held while a file is put in place and its row is written, and while the
    /// sweep runs: the sweep never sees a file whose row is about to be written.
    pub lock: tokio::sync::Mutex<()>,
    /// Held by the one HEIC conversion that decodes at a time: a 12 MP photo
    /// takes about 80 MB.
    converting: Arc<Semaphore>,
}

/// An open file with the length to serve and where it starts.
pub struct Opened {
    pub size: u64,
    pub content_type: &'static str,
    file: tokio::fs::File,
}

impl IssueFiles {
    /// The files directory under a data directory.
    pub fn open(home: &Path, max_bytes: u64) -> std::io::Result<IssueFiles> {
        let root = home.join(DIR);
        std::fs::create_dir_all(&root)?;
        Ok(IssueFiles {
            root,
            max_bytes,
            lock: tokio::sync::Mutex::new(()),
            converting: Arc::new(Semaphore::new(1)),
        })
    }

    pub fn max_bytes(&self) -> u64 {
        self.max_bytes
    }

    pub fn path_of(&self, sha256: &str) -> PathBuf {
        self.root.join(&sha256[..FAN_OUT_CHARS]).join(sha256)
    }

    /// Write a body to a temp file in the files directory while hashing it. Never
    /// more than one chunk is in memory. Over the limit is `TooLarge`.
    pub async fn stage<S, E>(&self, mut body: S) -> Result<Staged>
    where
        S: Stream<Item = std::result::Result<Bytes, E>> + Unpin,
        E: std::fmt::Display,
    {
        let path = self
            .root
            .join(format!("{TEMP_PREFIX}{}", crate::auth::random_hex(8)));
        let io = |e: std::io::Error| Error::Internal(format!("cannot store the file: {e}"));
        let file = tokio::fs::File::create(&path).await.map_err(io)?;
        let mut staged = Staged {
            path,
            sha256: String::new(),
            size: 0,
            content_type: OCTET_STREAM,
            heif: false,
            placed: false,
        };
        let mut file = tokio::io::BufWriter::new(file);
        let mut hasher = Sha256::new();
        let mut head: Vec<u8> = Vec::with_capacity(SNIFF_BYTES);
        while let Some(chunk) = body.next().await {
            let chunk = chunk.map_err(|e| Error::Invalid(format!("the upload broke off: {e}")))?;
            staged.size += chunk.len() as u64;
            if staged.size > self.max_bytes {
                return Err(too_large(self.max_bytes));
            }
            if head.len() < SNIFF_BYTES {
                let take = (SNIFF_BYTES - head.len()).min(chunk.len());
                head.extend_from_slice(&chunk[..take]);
            }
            hasher.update(&chunk);
            file.write_all(&chunk).await.map_err(io)?;
        }
        file.flush().await.map_err(io)?;
        staged.sha256 = crate::auth::hex(&hasher.finalize());
        staged.content_type = detect_type(&head);
        staged.heif = heif::is_still(&head);
        Ok(staged)
    }

    /// What an upload is stored as, and under which name: a HEIC photo as a
    /// JPEG, anything else as it came. A HEIC that cannot be converted stays as
    /// it came too: an upload never fails because of this.
    pub async fn as_picture(&self, staged: Staged, name: String) -> (Staged, String) {
        // A name that is refused stays refused.
        let Ok(called) = file_name(&name) else {
            return (staged, name);
        };
        if !staged.heif {
            return (staged, name);
        }
        match self.jpeg_of(&staged.path).await {
            Ok(jpeg) => (jpeg, jpeg_name(&called)),
            Err(why) => {
                tracing::warn!("a HEIC is stored as it came: {why}");
                (staged, name)
            }
        }
    }

    async fn jpeg_of(&self, heic: &Path) -> std::result::Result<Staged, heif::Failure> {
        let turn = self.converting.clone().acquire_owned().await?;
        let heic = heic.to_path_buf();
        // Off the async runtime. The turn goes with the work, which runs on when
        // the request is dropped, and a panic in the decoder comes back as an error.
        let jpeg = tokio::task::spawn_blocking(move || {
            let _turn = turn;
            heif::to_jpeg(&std::fs::read(heic)?)
        })
        .await??;
        Ok(self.stage_bytes(jpeg.into()).await?)
    }

    /// Put a staged file under its hash. When the same bytes are already there
    /// the temp file goes and the older one gets a fresh time, so a sweep that
    /// is about to run keeps it. Call with `lock` held.
    pub fn place(&self, mut staged: Staged) -> Result<()> {
        let io = |e: std::io::Error| Error::Internal(format!("cannot store the file: {e}"));
        let target = self.path_of(&staged.sha256);
        if let Some(dir) = target.parent() {
            std::fs::create_dir_all(dir).map_err(io)?;
        }
        if target.exists() {
            let file = std::fs::OpenOptions::new()
                .write(true)
                .open(&target)
                .map_err(io)?;
            file.set_modified(SystemTime::now()).map_err(io)?;
            // `staged` drops and takes its temp file with it.
            return Ok(());
        }
        std::fs::rename(&staged.path, &target).map_err(io)?;
        staged.placed = true;
        Ok(())
    }

    /// Stage a body that is already in memory (what `upload_file` sends).
    pub async fn stage_bytes(&self, data: Bytes) -> Result<Staged> {
        self.stage(futures_util::stream::iter([Ok::<
            _,
            std::convert::Infallible,
        >(data)]))
            .await
    }

    /// Open a stored file for reading. The type comes from its first bytes.
    pub async fn open_file(&self, sha256: &str) -> Result<Opened> {
        let valid = sha256.len() == HASH_CHARS && sha256.bytes().all(|b| b.is_ascii_hexdigit());
        if !valid {
            return Err(Error::NotFound("file not found".into()));
        }
        let gone = |e: std::io::Error| match e.kind() {
            std::io::ErrorKind::NotFound => Error::NotFound("the file is gone".into()),
            _ => Error::Internal(format!("cannot read the file: {e}")),
        };
        let mut file = tokio::fs::File::open(self.path_of(sha256))
            .await
            .map_err(gone)?;
        let size = file.metadata().await.map_err(gone)?.len();
        let mut head = vec![0u8; SNIFF_BYTES.min(size as usize)];
        file.read_exact(&mut head).await.map_err(gone)?;
        Ok(Opened {
            size,
            content_type: detect_type(&head),
            file,
        })
    }

    /// Remove files nothing keeps: not in `kept` and not touched since
    /// `unused_since`, plus temp files older than an hour. Call with `lock` held.
    pub fn sweep(
        &self,
        kept: &HashSet<String>,
        unused_since: SystemTime,
    ) -> std::io::Result<usize> {
        let mut removed = 0;
        let stale_temp = SystemTime::now()
            .checked_sub(TEMP_STALE)
            .unwrap_or(SystemTime::UNIX_EPOCH);
        for entry in std::fs::read_dir(&self.root)? {
            let entry = entry?;
            let name = entry.file_name().to_string_lossy().into_owned();
            let path = entry.path();
            if name.starts_with(TEMP_PREFIX) {
                if modified(&path) < stale_temp && std::fs::remove_file(&path).is_ok() {
                    removed += 1;
                }
            } else if path.is_dir() && name.len() == FAN_OUT_CHARS {
                for file in std::fs::read_dir(&path)? {
                    let file = file?;
                    let hash = file.file_name().to_string_lossy().into_owned();
                    let unused = !kept.contains(&hash) && modified(&file.path()) < unused_since;
                    if unused && std::fs::remove_file(file.path()).is_ok() {
                        removed += 1;
                    }
                }
            }
        }
        Ok(removed)
    }

    /// Remove every temp file, for the start of a server: none is in use then.
    pub fn clear_temp(&self) -> std::io::Result<()> {
        for entry in std::fs::read_dir(&self.root)? {
            let entry = entry?;
            if entry.file_name().to_string_lossy().starts_with(TEMP_PREFIX) {
                let _ = std::fs::remove_file(entry.path());
            }
        }
        Ok(())
    }
}

fn modified(path: &Path) -> SystemTime {
    std::fs::metadata(path)
        .and_then(|m| m.modified())
        .unwrap_or_else(|_| SystemTime::now())
}

pub fn too_large(max: u64) -> Error {
    Error::TooLarge(format!(
        "the file is over the limit of {} MB",
        max.div_ceil(1024 * 1024)
    ))
}

/// A byte range of the file: `start..=end`.
#[derive(Debug, PartialEq, Eq)]
pub enum Range {
    /// No `Range` header, or one that asks for something this does not serve
    /// (several ranges, another unit): the whole file.
    Whole,
    Part(u64, u64),
    /// Starts past the end.
    Unsatisfiable,
}

/// One range of `bytes=a-b`, `bytes=a-` or `bytes=-n`.
pub fn parse_range(header: Option<&str>, size: u64) -> Range {
    let Some(spec) = header.and_then(|h| h.trim().strip_prefix("bytes=")) else {
        return Range::Whole;
    };
    if spec.contains(',') {
        return Range::Whole;
    }
    let Some((from, to)) = spec.split_once('-') else {
        return Range::Whole;
    };
    let (from, to) = (from.trim(), to.trim());
    let last = size.saturating_sub(1);
    let range = match (from.parse::<u64>(), to.parse::<u64>()) {
        (Ok(a), Ok(b)) if a <= b => (a, b.min(last)),
        (Ok(a), Err(_)) if to.is_empty() => (a, last),
        (Err(_), Ok(n)) if from.is_empty() && n > 0 => (size.saturating_sub(n), last),
        _ => return Range::Whole,
    };
    if size == 0 || range.0 >= size {
        Range::Unsatisfiable
    } else {
        Range::Part(range.0, range.1)
    }
}

impl Opened {
    /// The bytes `start..=end` as a stream of chunks.
    pub async fn stream(
        mut self,
        start: u64,
        end: u64,
    ) -> std::io::Result<impl Stream<Item = std::io::Result<Bytes>>> {
        self.file.seek(SeekFrom::Start(start)).await?;
        let left = end - start + 1;
        Ok(futures_util::stream::unfold(
            (self.file, left),
            |(mut file, left)| async move {
                if left == 0 {
                    return None;
                }
                let mut buf = vec![0u8; READ_CHUNK.min(left as usize)];
                match file.read(&mut buf).await {
                    Ok(0) => None,
                    Ok(n) => {
                        buf.truncate(n);
                        Some((Ok(Bytes::from(buf)), (file, left - n as u64)))
                    }
                    Err(e) => Some((Err(e), (file, 0))),
                }
            },
        ))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_type_comes_from_the_first_bytes() {
        let cases: [(&[u8], &str); 9] = [
            (b"\x89PNG\r\n\x1a\n....", "image/png"),
            (b"\xFF\xD8\xFF\xE0....", "image/jpeg"),
            (b"GIF89a....", "image/gif"),
            (b"RIFF\0\0\0\0WEBPVP8 ", "image/webp"),
            (b"\0\0\0\x18ftypavif\0\0\0\0mif1avif", "image/avif"),
            (b"\0\0\0\x18ftypisom\0\0\x02\0isomiso2", "video/mp4"),
            (b"\0\0\0\x14ftypqt  \0\0\0\0qt  ", "video/quicktime"),
            (
                b"\x1A\x45\xDF\xA3\x01\0\0\0\0\0\0\x1fB\x82\x84webm",
                "video/webm",
            ),
            (
                b"<svg xmlns='http://www.w3.org/2000/svg'><script>1</script></svg>",
                OCTET_STREAM,
            ),
        ];
        for (head, expected) in cases {
            assert_eq!(detect_type(head), expected, "{head:?}");
        }
        assert_eq!(
            detect_type(b"<!doctype html><script>1</script>"),
            OCTET_STREAM
        );
        assert_eq!(detect_type(b""), OCTET_STREAM);
    }

    #[test]
    fn the_files_a_text_links_to_are_listed_once_in_order() {
        let text = "![a](/api/files/a_1/x.png) and [b](/api/files/a_2/b.pdf) again ![a](/api/files/a_1/x.png) \
                    and /api/files/a_3 with no name, /api/files// and https://x.test/api/files/a_4/y.png";
        assert_eq!(linked_ids(text), ["a_1", "a_2", "a_4"]);
        assert!(linked_ids("no files here").is_empty());
    }

    #[test]
    fn only_images_and_videos_are_inline() {
        assert!(is_inline("video/mp4") && is_inline("image/png"));
        assert!(!is_inline("image/svg+xml") && !is_inline("text/html") && !is_inline(OCTET_STREAM));
    }

    #[test]
    fn a_hostile_name_becomes_a_safe_url_and_header() {
        assert_eq!(url_name("../../etc/passwd"), "passwd");
        assert_eq!(url_name(".htaccess"), "htaccess");
        assert_eq!(url_name("my shot (1).png"), "my-shot-1-.png");
        assert_eq!(url_name("日本語.png"), "png");
        assert_eq!(url_name("///"), FALLBACK_NAME);
    }

    /// `/api/files/{id}/restore` is a route of its own.
    #[test]
    fn a_file_is_never_served_under_the_name_of_a_sibling_route() {
        for name in ["restore", "Restore"] {
            let served = url_name(name);
            assert!(
                !RESERVED_SEGMENTS.contains(&served.to_ascii_lowercase().as_str()),
                "{name} -> {served}"
            );
        }
        assert_eq!(url_name("restore.png"), "restore.png");
        let header = content_disposition(false, "a \"b\"; c\r\nX: y/ñ.svg");
        assert!(header.starts_with("attachment; filename=\""));
        assert!(!header.contains('\r') && !header.contains('\n'));
        assert!(header.contains("filename*=UTF-8''"));
        let unicode = content_disposition(true, "ñandú 1.png");
        assert_eq!(
            unicode,
            "inline; filename=\"_and_ 1.png\"; filename*=UTF-8''%C3%B1and%C3%BA%201.png"
        );
    }

    #[test]
    fn ranges_follow_the_standard_forms() {
        assert_eq!(parse_range(None, 10), Range::Whole);
        assert_eq!(parse_range(Some("bytes=0-3"), 10), Range::Part(0, 3));
        assert_eq!(parse_range(Some("bytes=4-"), 10), Range::Part(4, 9));
        assert_eq!(parse_range(Some("bytes=-3"), 10), Range::Part(7, 9));
        assert_eq!(parse_range(Some("bytes=5-99"), 10), Range::Part(5, 9));
        assert_eq!(parse_range(Some("bytes=10-"), 10), Range::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=0-1,4-5"), 10), Range::Whole);
        assert_eq!(parse_range(Some("items=0-1"), 10), Range::Whole);
        assert_eq!(parse_range(Some("bytes=5-2"), 10), Range::Whole);
    }

    #[test]
    fn the_limit_comes_from_the_environment_or_the_default() {
        assert_eq!(max_bytes_from(None).unwrap(), DEFAULT_MAX_BYTES);
        assert_eq!(max_bytes_from(Some("1024")).unwrap(), 1024);
        assert!(max_bytes_from(Some("lots")).is_err());
        assert!(max_bytes_from(Some("0")).is_err());
    }
}
