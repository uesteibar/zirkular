//! HTTP behaviour of issue files (law 21): upload, serve, access, limits, undo
//! and the sweep, with real files in a temp data directory.

use std::path::{Path, PathBuf};
use std::sync::Arc;

use axum::body::{Body, Bytes};
use axum::http::{header, HeaderMap, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use tempfile::TempDir;
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::issue_files::IssueFiles;
use zirkular::model::{Actor, Command};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::SqliteStore;

const PASSWORD: &str = "correct horse";
const LIMIT: u64 = 2_000;
const PNG: &[u8] = b"\x89PNG\r\n\x1a\n0123456789abcdef";
const MP4: &[u8] = b"\0\0\0\x18ftypisom\0\0\x02\0isomiso2mp41-----";
const SVG: &[u8] = b"<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>";
const HTML: &[u8] = b"<!doctype html><script>alert(1)</script>";

#[derive(Clone)]
enum Credential {
    None,
    Bearer(String),
    Cookie(String),
}

struct Reply {
    status: StatusCode,
    headers: HeaderMap,
    bytes: Bytes,
}

impl Reply {
    fn json(&self) -> Value {
        serde_json::from_slice(&self.bytes).unwrap_or(Value::Null)
    }

    fn header(&self, name: &str) -> &str {
        self.headers
            .get(name)
            .map(|v| v.to_str().unwrap())
            .unwrap_or_default()
    }
}

#[derive(Clone)]
struct Client {
    state: AppState,
    home: Arc<TempDir>,
    credential: Credential,
}

impl Client {
    fn new() -> Client {
        Client::with_limit(LIMIT)
    }

    fn with_limit(limit: u64) -> Client {
        let home = Arc::new(tempfile::tempdir().unwrap());
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        let files = Arc::new(IssueFiles::open(home.path(), limit).unwrap());
        Client {
            state: AppState::with_issue_files(store, files),
            home,
            credential: Credential::None,
        }
    }

    fn with(&self, credential: Credential) -> Client {
        Client {
            credential,
            ..self.clone()
        }
    }

    fn dir(&self) -> PathBuf {
        self.home.path().join(zirkular::issue_files::DIR)
    }

    async fn human(&self, name: &str, email: &str) -> Client {
        apply(
            &*self.state.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: None,
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap();
        let res = self
            .request(
                "POST",
                "/api/login",
                Some(json!({"email": email, "password": PASSWORD})),
            )
            .await;
        let cookie = res.header("set-cookie");
        let pair = cookie.split(';').next().unwrap();
        let secret = pair.strip_prefix(&format!("{SESSION_COOKIE}=")).unwrap();
        self.with(Credential::Cookie(secret.to_string()))
    }

    async fn agent(&self, name: &str) -> Client {
        let made = self
            .call("POST", "/api/connect-codes", Some(json!({})))
            .await
            .1;
        let res = self
            .with(Credential::None)
            .request(
                "POST",
                "/api/connect",
                Some(json!({"code": made["code"], "name": name, "avatar": "orbit"})),
            )
            .await;
        let token = res.json()["token"].as_str().unwrap().to_string();
        self.with(Credential::Bearer(token))
    }

    async fn raw(
        &self,
        method: &str,
        path: &str,
        body: Body,
        extra: &[(&str, &str)],
        json: bool,
    ) -> Reply {
        let mut req = Request::builder().method(method).uri(path);
        req = match &self.credential {
            Credential::None => req,
            Credential::Bearer(t) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Credential::Cookie(s) => req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}")),
        };
        if json {
            req = req.header(header::CONTENT_TYPE, "application/json");
        }
        for (k, v) in extra {
            req = req.header(*k, *v);
        }
        let res = router_with(self.state.clone())
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap();
        let (parts, body) = res.into_parts();
        Reply {
            status: parts.status,
            headers: parts.headers,
            bytes: body.collect().await.unwrap().to_bytes(),
        }
    }

    async fn request(&self, method: &str, path: &str, body: Option<Value>) -> Reply {
        let json = body.is_some();
        let body = body.map_or_else(Body::empty, |b| Body::from(b.to_string()));
        self.raw(method, path, body, &[], json).await
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let reply = self.request(method, path, body).await;
        (reply.status, reply.json())
    }

    async fn get(&self, path: &str) -> Reply {
        self.request("GET", path, None).await
    }

    async fn upload(&self, key: &str, name: &str, bytes: &[u8]) -> Reply {
        let path = format!("/api/issues/{key}/files?name={}", urlencode(name));
        self.raw("POST", &path, Body::from(bytes.to_vec()), &[], false)
            .await
    }

    /// `ZIR-1`, in a new shared project.
    async fn issue(&self) -> String {
        let (_, project) = self
            .call(
                "POST",
                "/api/projects",
                Some(json!({"key": "ZIR", "name": "Z"})),
            )
            .await;
        self.issue_in(project["project"]["id"].as_str().unwrap())
            .await
    }

    async fn issue_in(&self, project_id: &str) -> String {
        let (status, issue) = self
            .call(
                "POST",
                "/api/issues",
                Some(json!({"project_id": project_id, "title": "T"})),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{issue}");
        issue["issue"]["key"].as_str().unwrap().to_string()
    }

    async fn personal_issue(&self) -> String {
        let (_, projects) = self.call("GET", "/api/projects", None).await;
        let me = self.call("GET", "/api/me", None).await.1["id"].clone();
        let mine = projects
            .as_array()
            .unwrap()
            .iter()
            .find(|p| p["owner_id"] == me)
            .unwrap();
        self.issue_in(mine["id"].as_str().unwrap()).await
    }
}

fn urlencode(s: &str) -> String {
    s.bytes()
        .map(|b| {
            if b.is_ascii_alphanumeric() || b == b'.' {
                (b as char).to_string()
            } else {
                format!("%{b:02X}")
            }
        })
        .collect()
}

/// Every file in the attachments folder, hashed files and temp files alike.
fn on_disk(dir: &Path) -> Vec<PathBuf> {
    let mut found = vec![];
    for entry in std::fs::read_dir(dir).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            found.extend(on_disk(&path));
        } else {
            found.push(path);
        }
    }
    found
}

fn ago(path: &Path, secs: u64) {
    let file = std::fs::OpenOptions::new().write(true).open(path).unwrap();
    let old = std::time::SystemTime::now() - std::time::Duration::from_secs(secs);
    file.set_modified(old).unwrap();
}

#[tokio::test]
async fn an_upload_answers_what_an_agent_needs_to_use_the_file_and_serves_it_back() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;

    let reply = ana.upload(&key, "my shot.png", PNG).await;
    assert_eq!(reply.status, StatusCode::CREATED, "{:?}", reply.json());
    let a = reply.json()["file"].clone();
    assert_eq!(a["name"], "my shot.png");
    assert_eq!(a["size"], PNG.len());
    assert_eq!(a["type"], "image/png");
    let url = a["url"].as_str().unwrap();
    assert_eq!(
        url,
        format!("/api/files/{}/my-shot.png", a["id"].as_str().unwrap())
    );
    assert_eq!(a["markdown"], format!("![my shot.png]({url})"));
    assert_eq!(reply.json()["events"][0]["kind"], "file.added");

    let file = ana.get(url).await;
    assert_eq!(file.status, StatusCode::OK);
    assert_eq!(file.bytes.as_ref(), PNG);
    assert_eq!(file.header("content-type"), "image/png");
    assert!(file.header("content-disposition").starts_with("inline;"));
    assert_eq!(file.header("x-content-type-options"), "nosniff");
    assert_eq!(file.header("content-security-policy"), "sandbox");
    assert_eq!(file.header("accept-ranges"), "bytes");
    let cache = file.header("cache-control");
    assert!(cache.starts_with("private, max-age=") && cache.ends_with("immutable"));

    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"][0]["id"], a["id"]);
    assert_eq!(page["attachments"][0]["url"], url);
}

#[tokio::test]
async fn a_video_is_served_inline_without_the_sandbox() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let a = ana.upload(&key, "clip.mp4", MP4).await.json()["file"].clone();
    assert_eq!(a["type"], "video/mp4");
    let url = a["url"].as_str().unwrap();

    let file = ana.get(url).await;
    assert_eq!(file.status, StatusCode::OK);
    assert_eq!(file.bytes.as_ref(), MP4);
    assert_eq!(file.header("content-type"), "video/mp4");
    assert!(file.header("content-disposition").starts_with("inline;"));
    assert_eq!(file.header("accept-ranges"), "bytes");
    assert_eq!(file.header("x-content-type-options"), "nosniff");
    assert!(!file.headers.contains_key("content-security-policy"));
}

#[tokio::test]
async fn a_range_gets_a_partial_answer_and_a_bad_one_is_refused() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let a = ana.upload(&key, "clip.mp4", MP4).await.json()["file"].clone();
    assert_eq!(a["type"], "video/mp4");
    let url = a["url"].as_str().unwrap();

    let part = ana
        .raw("GET", url, Body::empty(), &[("range", "bytes=4-7")], false)
        .await;
    assert_eq!(part.status, StatusCode::PARTIAL_CONTENT);
    assert_eq!(part.bytes.as_ref(), &MP4[4..8]);
    assert_eq!(
        part.header("content-range"),
        format!("bytes 4-7/{}", MP4.len())
    );
    assert_eq!(part.header("content-type"), "video/mp4");
    assert_eq!(part.header("x-content-type-options"), "nosniff");
    assert!(!part.headers.contains_key("content-security-policy"));

    let tail = ana
        .raw("GET", url, Body::empty(), &[("range", "bytes=-4")], false)
        .await;
    assert_eq!(tail.bytes.as_ref(), &MP4[MP4.len() - 4..]);

    let past = ana
        .raw(
            "GET",
            url,
            Body::empty(),
            &[("range", "bytes=9999-")],
            false,
        )
        .await;
    assert_eq!(past.status, StatusCode::RANGE_NOT_SATISFIABLE);
    assert_eq!(past.header("content-security-policy"), "sandbox");
    let size = MP4.len();
    assert_eq!(past.header("content-range"), format!("bytes */{size}"));
    let refused: serde_json::Value = serde_json::from_slice(&past.bytes).unwrap();
    assert_eq!(refused["error"]["code"], "invalid");
    assert_eq!(
        refused["error"]["message"],
        format!("the range asked for is outside the file, which is {size} bytes")
    );

    let again = ana
        .raw(
            "GET",
            url,
            Body::empty(),
            &[(
                "if-none-match",
                &format!("\"{}\"", {
                    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
                    page["attachments"][0]["sha256"]
                        .as_str()
                        .unwrap()
                        .to_string()
                }),
            )],
            false,
        )
        .await;
    assert_eq!(again.status, StatusCode::NOT_MODIFIED);
}

#[tokio::test]
async fn svg_html_and_anything_unknown_download_and_never_run() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;

    for (name, bytes) in [
        ("logo.svg", SVG),
        ("page.html", HTML),
        ("notes.pdf", b"%PDF-1.7"),
    ] {
        let a = ana.upload(&key, name, bytes).await.json()["file"].clone();
        assert_eq!(a["type"], "application/octet-stream", "{name}");
        assert!(!a["markdown"].as_str().unwrap().starts_with('!'), "{name}");
        let file = ana.get(a["url"].as_str().unwrap()).await;
        assert_eq!(file.header("content-type"), "application/octet-stream");
        assert!(
            file.header("content-disposition")
                .starts_with("attachment;"),
            "{name}"
        );
        assert_eq!(file.header("x-content-type-options"), "nosniff");
        assert_eq!(file.header("content-security-policy"), "sandbox");
        assert_eq!(file.bytes.as_ref(), bytes);
    }
}

#[tokio::test]
async fn the_client_cannot_pick_the_type_by_a_header_or_an_extension() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let reply = ana
        .raw(
            "POST",
            &format!("/api/issues/{key}/files?name=cat.png"),
            Body::from(HTML.to_vec()),
            &[("content-type", "image/png")],
            false,
        )
        .await;
    let a = reply.json()["file"].clone();
    assert_eq!(a["type"], "application/octet-stream");
    let file = ana.get(a["url"].as_str().unwrap()).await;
    assert!(file
        .header("content-disposition")
        .starts_with("attachment;"));
}

#[tokio::test]
async fn a_hostile_name_is_kept_as_metadata_and_made_safe_in_the_url_and_header() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let name = "../../.etc/ña ndú \"x\".svg";
    let a = ana.upload(&key, name, SVG).await.json()["file"].clone();
    assert_eq!(a["name"], name);
    let url = a["url"].as_str().unwrap();
    assert!(
        !url.contains("..") && !url.contains(' ') && url.is_ascii(),
        "{url}"
    );
    let file = ana.get(url).await;
    let disposition = file.header("content-disposition");
    assert!(disposition.contains("filename*=UTF-8''"), "{disposition}");
    assert!(!disposition.contains("../"), "{disposition}");
    assert_eq!(file.status, StatusCode::OK);
}

#[tokio::test]
async fn a_file_over_the_limit_is_refused_with_413_and_leaves_nothing_behind() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let big = vec![7u8; LIMIT as usize + 1];

    let streamed = ana.upload(&key, "big.bin", &big).await;
    assert_eq!(streamed.status, StatusCode::PAYLOAD_TOO_LARGE);
    assert_eq!(streamed.json()["error"]["code"], "too_large");

    let declared = ana
        .raw(
            "POST",
            &format!("/api/issues/{key}/files?name=big.bin"),
            Body::from(big),
            &[("content-length", &(LIMIT + 1).to_string())],
            false,
        )
        .await;
    assert_eq!(declared.status, StatusCode::PAYLOAD_TOO_LARGE);

    assert!(on_disk(&app.dir()).is_empty());
    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"], json!([]));

    let exactly = ana.upload(&key, "ok.bin", &vec![7u8; LIMIT as usize]).await;
    assert_eq!(exactly.status, StatusCode::CREATED);
}

#[tokio::test]
async fn a_broken_upload_leaves_no_row_and_no_bytes() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let chunks: Vec<Result<Bytes, std::io::Error>> = vec![
        Ok(Bytes::from_static(PNG)),
        Err(std::io::Error::other("connection reset")),
    ];
    let reply = ana
        .raw(
            "POST",
            &format!("/api/issues/{key}/files?name=half.png"),
            Body::from_stream(futures_util::stream::iter(chunks)),
            &[],
            false,
        )
        .await;
    assert_eq!(reply.status, StatusCode::BAD_REQUEST);
    assert!(on_disk(&app.dir()).is_empty());
    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"], json!([]));
}

#[tokio::test]
async fn an_upload_needs_a_name_and_a_signed_in_member_and_an_issue_that_exists() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let nameless = ana
        .raw(
            "POST",
            &format!("/api/issues/{key}/files"),
            Body::from(PNG.to_vec()),
            &[],
            false,
        )
        .await;
    assert_eq!(nameless.status, StatusCode::BAD_REQUEST);
    let anonymous = app.with(Credential::None).upload(&key, "a.png", PNG).await;
    assert_eq!(anonymous.status, StatusCode::UNAUTHORIZED);
    let missing = ana.upload("ZIR-99", "a.png", PNG).await;
    assert_eq!(missing.status, StatusCode::NOT_FOUND);
    assert!(on_disk(&app.dir()).is_empty());
}

#[tokio::test]
async fn an_agent_uploads_with_its_token_and_a_comment_takes_the_file_in() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let forge = ana.agent("Forge").await;
    let key = ana.issue().await;

    let a = forge.upload(&key, "result.png", PNG).await.json()["file"].clone();
    assert_eq!(a["by"], forge.call("GET", "/api/me", None).await.1["id"]);
    let id = a["id"].as_str().unwrap();

    let (status, made) = forge
        .call(
            "POST",
            &format!("/api/issues/{key}/comments"),
            Some(json!({"body": format!("Done: {}", a["markdown"].as_str().unwrap()), "attachments": [id]})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    let comment = &made["comment"];
    assert_eq!(comment["attachments"][0]["id"], id);
    assert_eq!(comment["attachments"][0]["comment_id"], comment["id"]);

    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"][0]["comment_id"], comment["id"]);

    let reused = forge
        .call(
            "POST",
            &format!("/api/issues/{key}/comments"),
            Some(json!({"body": "again", "attachments": [id]})),
        )
        .await;
    assert_eq!(reused.0, StatusCode::UNPROCESSABLE_ENTITY);
    let unknown = forge
        .call(
            "POST",
            &format!("/api/issues/{key}/comments"),
            Some(json!({"body": "x", "attachments": ["a_nope"]})),
        )
        .await;
    assert_eq!(unknown.0, StatusCode::UNPROCESSABLE_ENTITY);
    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["comments"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn an_upload_can_name_the_comment_it_belongs_to() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let (_, made) = ana
        .call(
            "POST",
            &format!("/api/issues/{key}/comments"),
            Some(json!({"body": "see"})),
        )
        .await;
    let comment = made["comment"]["id"].as_str().unwrap();
    let path = format!("/api/issues/{key}/files?name=a.png&comment={comment}");
    let ok = ana
        .raw("POST", &path, Body::from(PNG.to_vec()), &[], false)
        .await;
    assert_eq!(ok.json()["file"]["comment_id"], comment);
    let path = format!("/api/issues/{key}/files?name=a.png&comment=c_nope");
    let bad = ana
        .raw("POST", &path, Body::from(PNG.to_vec()), &[], false)
        .await;
    assert_eq!(bad.status, StatusCode::UNPROCESSABLE_ENTITY);
}

#[tokio::test]
async fn nobody_reads_a_file_of_an_issue_they_cannot_read() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let bo = app.human("Bo", "bo@example.com").await;
    let forge = ana.agent("Forge").await;

    // A personal project: only its owner (and agents it invites) reads it.
    let private = ana.personal_issue().await;
    let a = ana.upload(&private, "plan.png", PNG).await.json()["file"].clone();
    let url = a["url"].as_str().unwrap();
    assert_eq!(ana.get(url).await.status, StatusCode::OK);
    assert_eq!(bo.get(url).await.status, StatusCode::NOT_FOUND);
    assert_eq!(forge.get(url).await.status, StatusCode::NOT_FOUND);
    assert_eq!(
        bo.upload(&private, "x.png", PNG).await.status,
        StatusCode::NOT_FOUND
    );
    let removed = bo
        .call(
            "DELETE",
            &format!("/api/files/{}", a["id"].as_str().unwrap()),
            None,
        )
        .await;
    assert_eq!(removed.0, StatusCode::NOT_FOUND);
    assert_eq!(
        app.with(Credential::None).get(url).await.status,
        StatusCode::UNAUTHORIZED
    );

    // A shared project closed to one agent.
    let (_, project) = ana
        .call(
            "POST",
            "/api/projects",
            Some(json!({"key": "ZIR", "name": "Z"})),
        )
        .await;
    let project_id = project["project"]["id"].as_str().unwrap().to_string();
    let key = ana.issue_in(&project_id).await;
    let scout = ana.agent("Scout").await;
    let b = ana.upload(&key, "shot.png", PNG).await.json()["file"].clone();
    let url = b["url"].as_str().unwrap();
    assert_eq!(scout.get(url).await.status, StatusCode::OK);
    let (status, closed) = ana
        .call(
            "PATCH",
            &format!("/api/projects/{project_id}"),
            Some(json!({"agent_access": "selected", "agents": [forge.call("GET", "/api/me", None).await.1["id"]]})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{closed}");
    assert_eq!(scout.get(url).await.status, StatusCode::NOT_FOUND);
    assert_eq!(
        scout.upload(&key, "y.png", PNG).await.status,
        StatusCode::NOT_FOUND
    );
    assert_eq!(forge.get(url).await.status, StatusCode::OK);
}

#[tokio::test]
async fn a_removed_file_is_gone_until_undo_brings_it_back_under_the_same_id() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let forge = ana.agent("Forge").await;
    let key = ana.issue().await;
    let a = forge.upload(&key, "a.png", PNG).await.json()["file"].clone();
    let (id, url) = (a["id"].as_str().unwrap(), a["url"].as_str().unwrap());

    let (status, _) = ana.call("DELETE", &format!("/api/files/{id}"), None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ana.get(url).await.status, StatusCode::NOT_FOUND);
    let (_, page) = ana.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"], json!([]));
    let kinds: Vec<_> = page["history"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap().to_string())
        .collect();
    assert!(kinds.contains(&"file.added".to_string()));
    assert!(kinds.contains(&"file.removed".to_string()));

    let (status, back) = forge
        .call("POST", &format!("/api/files/{id}/restore"), None)
        .await;
    assert_eq!(status, StatusCode::CREATED, "{back}");
    assert_eq!(back["file"]["url"], url);
    assert_eq!(ana.get(url).await.bytes.as_ref(), PNG);
}

#[tokio::test]
async fn a_deleted_issue_hides_its_files_and_a_restore_brings_them_back() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let a = ana.upload(&key, "a.png", PNG).await.json()["file"].clone();
    let url = a["url"].as_str().unwrap();

    ana.call("DELETE", &format!("/api/issues/{key}"), None)
        .await;
    assert_eq!(ana.get(url).await.status, StatusCode::NOT_FOUND);
    let (status, _) = ana
        .call("POST", &format!("/api/issues/{key}/restore"), None)
        .await;
    assert_eq!(status, StatusCode::CREATED);
    assert_eq!(ana.get(url).await.bytes.as_ref(), PNG);
}

#[tokio::test]
async fn the_same_bytes_are_stored_once_and_removing_one_attachment_keeps_the_other() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let (_, project) = ana
        .call(
            "POST",
            "/api/projects",
            Some(json!({"key": "ZIR", "name": "Z"})),
        )
        .await;
    let project_id = project["project"]["id"].as_str().unwrap();
    let (one, two) = (
        ana.issue_in(project_id).await,
        ana.issue_in(project_id).await,
    );

    let a = ana.upload(&one, "a.png", PNG).await.json()["file"].clone();
    let b = ana.upload(&two, "copy.png", PNG).await.json()["file"].clone();
    assert_ne!(a["id"], b["id"]);
    let files = on_disk(&app.dir());
    assert_eq!(files.len(), 1);
    let sha = a["sha256"].as_str().unwrap();
    assert_eq!(files[0], app.dir().join(&sha[..2]).join(sha));

    ana.call(
        "DELETE",
        &format!("/api/files/{}", a["id"].as_str().unwrap()),
        None,
    )
    .await;
    assert_eq!(app.state.sweep_attachments().await.unwrap(), 0);
    assert_eq!(
        ana.get(b["url"].as_str().unwrap()).await.bytes.as_ref(),
        PNG
    );
}

#[tokio::test]
async fn the_sweep_removes_only_files_nothing_can_bring_back() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let live = ana.upload(&key, "live.png", PNG).await.json()["file"].clone();
    let gone = ana.upload(&key, "gone.mp4", MP4).await.json()["file"].clone();
    ana.call(
        "DELETE",
        &format!("/api/files/{}", gone["id"].as_str().unwrap()),
        None,
    )
    .await;
    let path_of = |a: &Value| {
        let sha = a["sha256"].as_str().unwrap();
        app.dir().join(&sha[..2]).join(sha)
    };
    // Everything is old; the live one and the one a restore could return stay.
    let stray = app.dir().join("ab").join("f".repeat(64));
    std::fs::create_dir_all(stray.parent().unwrap()).unwrap();
    std::fs::write(&stray, b"nobody points here").unwrap();
    let fresh = app.dir().join("cd").join("e".repeat(64));
    std::fs::create_dir_all(fresh.parent().unwrap()).unwrap();
    std::fs::write(&fresh, b"just arrived").unwrap();
    let temp = app.dir().join(".tmp-abandoned");
    std::fs::write(&temp, b"half").unwrap();
    for old in [path_of(&live), path_of(&gone), stray.clone(), temp.clone()] {
        ago(&old, 24 * 3600);
    }

    assert_eq!(app.state.sweep_attachments().await.unwrap(), 2);
    assert!(path_of(&live).exists());
    assert!(
        path_of(&gone).exists(),
        "a removal can be undone for ten minutes"
    );
    assert!(
        fresh.exists(),
        "a file this young may be about to get its row"
    );
    assert!(!stray.exists());
    assert!(!temp.exists());
}

// ---- files uploaded before their issue exists (law 24) ----

impl Client {
    async fn upload_pending(&self, name: &str, bytes: &[u8]) -> Reply {
        let path = format!("/api/files?name={}", urlencode(name));
        self.raw("POST", &path, Body::from(bytes.to_vec()), &[], false)
            .await
    }

    async fn pending(&self, name: &str, bytes: &[u8]) -> Value {
        let reply = self.upload_pending(name, bytes).await;
        assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
        reply.json()["file"].clone()
    }

    async fn project_id(&self) -> String {
        let (_, project) = self
            .call(
                "POST",
                "/api/projects",
                Some(json!({"key": "ZIR", "name": "Z"})),
            )
            .await;
        project["project"]["id"].as_str().unwrap().to_string()
    }

    fn pending_path(&self, file: &Value) -> PathBuf {
        let sha = file["sha256"].as_str().unwrap();
        self.dir().join(&sha[..2]).join(sha)
    }
}

const PDF: &[u8] = b"%PDF-1.4 a report";

#[tokio::test]
async fn a_file_uploaded_before_its_issue_answers_the_file_shape_and_only_its_uploader_reads_it() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let bo = app.human("Bo", "bo@example.com").await;

    let reply = ana.upload_pending("my shot.png", PNG).await;
    assert_eq!(reply.status, StatusCode::CREATED);
    let body = reply.json();
    assert_eq!(body["events"], json!([]));
    let file = &body["file"];
    let id = file["id"].as_str().unwrap();
    assert!(id.starts_with("a_"));
    assert_eq!(file["name"], "my shot.png");
    assert_eq!(file["size"], PNG.len());
    assert_eq!(file["type"], "image/png");
    assert_eq!(file["url"], format!("/api/files/{id}/my-shot.png"));
    assert_eq!(
        file["markdown"],
        format!("![my shot.png](/api/files/{id}/my-shot.png)")
    );

    let url = file["url"].as_str().unwrap();
    let mine = ana.get(url).await;
    assert_eq!((mine.status, mine.bytes.as_ref()), (StatusCode::OK, PNG));
    assert_eq!(mine.header("content-type"), "image/png");
    // Not forbidden: for anyone else the file is not there.
    assert_eq!(bo.get(url).await.status, StatusCode::NOT_FOUND);
    assert_eq!(app.get(url).await.status, StatusCode::UNAUTHORIZED);
    let (status, _) = bo.call("DELETE", &format!("/api/files/{id}"), None).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    assert_eq!(ana.get(url).await.status, StatusCode::OK);

    let (status, _) = ana.call("DELETE", &format!("/api/files/{id}"), None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ana.get(url).await.status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn a_pending_upload_has_the_limits_of_an_issue_upload() {
    let app = Client::with_limit(40);
    let ana = app.human("Ana", "ana@example.com").await;
    let nameless = ana
        .raw("POST", "/api/files", Body::from(PNG.to_vec()), &[], false)
        .await;
    assert_eq!(nameless.status, StatusCode::BAD_REQUEST);
    assert!(nameless.json()["error"]["message"]
        .as_str()
        .unwrap()
        .contains("?name="));
    let anonymous = app.upload_pending("a.png", PNG).await;
    assert_eq!(anonymous.status, StatusCode::UNAUTHORIZED);
    let big = ana.upload_pending("big.bin", &[7u8; 100]).await;
    assert_eq!(big.status, StatusCode::PAYLOAD_TOO_LARGE);
    assert!(on_disk(&app.dir()).is_empty());
    // A comment belongs to an issue, which a pending file does not have yet.
    let with_comment = ana
        .raw(
            "POST",
            "/api/files?name=a.png&comment=c_1",
            Body::from(PNG.to_vec()),
            &[],
            false,
        )
        .await;
    assert_eq!(with_comment.status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn an_issue_takes_the_pending_files_it_is_created_with_and_keeps_their_urls() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let bo = app.human("Bo", "bo@example.com").await;
    let project = ana.project_id().await;
    let shot = ana.pending("shot.png", PNG).await;
    let report = ana.pending("report.pdf", PDF).await;
    let description = format!("Looks wrong:\n\n{}", shot["markdown"].as_str().unwrap());

    let (status, made) = ana
        .call(
            "POST",
            "/api/issues",
            Some(json!({
                "project_id": project, "title": "Bad layout",
                "description": description, "files": [report["id"]],
            })),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    let key = made["issue"]["key"].as_str().unwrap();
    let kinds: Vec<&str> = made["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, ["issue.created", "file.added", "file.added"]);
    // The answer confirms the write: the same list `get_issue` gives.
    let attached = made["attachments"].as_array().unwrap();
    assert_eq!(
        attached.iter().map(|f| f["id"].clone()).collect::<Vec<_>>(),
        [report["id"].clone(), shot["id"].clone()]
    );
    let (_, page) = bo.call("GET", &format!("/api/issues/{key}"), None).await;
    assert_eq!(page["attachments"], made["attachments"]);
    assert_eq!(page["issue"]["description"], description.as_str());

    // The URL written before the issue existed now serves everybody who can see it.
    for url in [
        shot["url"].as_str().unwrap(),
        report["url"].as_str().unwrap(),
    ] {
        assert_eq!(ana.get(url).await.status, StatusCode::OK);
        assert_eq!(bo.get(url).await.status, StatusCode::OK);
    }
    assert_eq!(
        bo.get(shot["url"].as_str().unwrap()).await.bytes.as_ref(),
        PNG
    );
    assert_eq!(
        bo.get(report["url"].as_str().unwrap()).await.bytes.as_ref(),
        PDF
    );
    // It is an issue file now: the pending routes no longer know it.
    assert!(app
        .state
        .store
        .pending_file(shot["id"].as_str().unwrap())
        .unwrap()
        .is_none());
}

#[tokio::test]
async fn a_create_with_a_file_that_is_not_yours_is_refused_with_nothing_written() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let bo = app.human("Bo", "bo@example.com").await;
    let project = ana.project_id().await;
    let mine = ana.pending("mine.png", PNG).await;
    let theirs = bo.pending("theirs.pdf", PDF).await;
    let before = app.state.store.head_seq().unwrap();

    for bad in [json!(theirs["id"]), json!("a_nope")] {
        let (status, error) = ana
            .call(
                "POST",
                "/api/issues",
                Some(json!({"project_id": project, "title": "T", "files": [mine["id"], bad]})),
            )
            .await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{error}");
        let message = error["error"]["message"].as_str().unwrap();
        assert!(
            message.contains("upload_file") && message.contains("files"),
            "{message}"
        );
    }
    assert_eq!(app.state.store.head_seq().unwrap(), before);
    let (_, issues) = ana.call("GET", "/api/issues", None).await;
    assert_eq!(issues.as_array().unwrap().len(), 0);
    assert_eq!(
        ana.get(mine["url"].as_str().unwrap()).await.status,
        StatusCode::OK
    );
    assert_eq!(
        bo.get(theirs["url"].as_str().unwrap()).await.status,
        StatusCode::OK
    );
}

#[tokio::test]
async fn an_agent_uploads_and_creates_the_same_way() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let bot = ana.agent("Forge").await;
    let project = ana.project_id().await;
    let shot = bot.pending("shot.png", PNG).await;

    assert_eq!(
        ana.get(shot["url"].as_str().unwrap()).await.status,
        StatusCode::NOT_FOUND
    );
    let (status, made) = bot
        .call(
            "POST",
            "/api/issues",
            Some(json!({"project_id": project, "title": "From a bot", "files": [shot["id"]]})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    let (_, me) = bot.call("GET", "/api/me", None).await;
    assert_eq!(made["attachments"][0]["by"], me["id"]);
    assert_eq!(
        ana.get(shot["url"].as_str().unwrap()).await.bytes.as_ref(),
        PNG
    );
}

#[tokio::test]
async fn the_sweep_drops_pending_files_after_a_day_and_keeps_bytes_another_file_keeps() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let project = ana.project_id().await;
    let young = ana.pending("young.png", PNG).await;
    let old = ana.pending("old.pdf", PDF).await;
    let shared = ana
        .pending("shared.png", b"\x89PNG\r\n\x1a\nshared bytes")
        .await;
    let twin = ana
        .pending("twin.png", b"\x89PNG\r\n\x1a\nshared bytes")
        .await;
    let (status, _) = ana
        .call(
            "POST",
            "/api/issues",
            Some(json!({"project_id": project, "title": "T", "files": [twin["id"]]})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED);

    // The row of `old` and of `shared` were made 25 hours ago, `young` 23.
    let hours = |h: i64| zirkular::now_ms() - h * 3_600_000;
    for (file, age) in [(&young, 23), (&old, 25), (&shared, 25)] {
        let store = &app.state.store;
        let mut row = store
            .pending_file(file["id"].as_str().unwrap())
            .unwrap()
            .unwrap();
        store.delete_pending_file(&row.id, &row.by).unwrap();
        row.at = hours(age);
        store.add_pending_file(&row).unwrap();
    }
    for file in [&young, &old, &shared] {
        ago(&app.pending_path(file), 25 * 3600);
    }

    app.state.sweep_attachments().await.unwrap();
    let store = &app.state.store;
    assert!(store
        .pending_file(young["id"].as_str().unwrap())
        .unwrap()
        .is_some());
    assert!(store
        .pending_file(old["id"].as_str().unwrap())
        .unwrap()
        .is_none());
    assert!(store
        .pending_file(shared["id"].as_str().unwrap())
        .unwrap()
        .is_none());
    assert!(
        app.pending_path(&young).exists(),
        "a young pending file keeps its bytes"
    );
    assert!(
        !app.pending_path(&old).exists(),
        "an expired one loses them"
    );
    assert!(
        app.pending_path(&shared).exists(),
        "bytes a linked file also points to stay"
    );
    assert_eq!(
        ana.get(twin["url"].as_str().unwrap()).await.bytes.as_ref(),
        b"\x89PNG\r\n\x1a\nshared bytes"
    );
    assert_eq!(
        ana.get(young["url"].as_str().unwrap()).await.bytes.as_ref(),
        PNG
    );
}

// HEIC photos are stored as JPEG. The fixtures are made up: `tests/fixtures/heic/make.py`.

/// 64×48, the left half `RUST` and the right half `BLUE`.
const HEIC: &[u8] = include_bytes!("fixtures/heic/halves.heic");
const RUST: [u8; 3] = [200, 100, 50];
const BLUE: [u8; 3] = [50, 100, 200];
const WHITE: [u8; 3] = [255, 255, 255];
const ROOMY: u64 = 1 << 20;

struct Jpeg {
    width: usize,
    height: usize,
    rgb: Vec<u8>,
    icc: Option<Vec<u8>>,
}

impl Jpeg {
    fn read(bytes: &[u8]) -> Jpeg {
        use zune_jpeg::zune_core::bytestream::ZCursor;
        let mut decoder = zune_jpeg::JpegDecoder::new(ZCursor::new(bytes));
        let rgb = decoder.decode().expect("a JPEG");
        let (width, height) = decoder.dimensions().unwrap();
        Jpeg {
            width,
            height,
            rgb,
            icc: decoder.icc_profile(),
        }
    }

    /// Both encoders lose a little, so colours are close rather than equal.
    fn assert_colour(&self, x: usize, y: usize, want: [u8; 3]) {
        let at = (y * self.width + x) * 3;
        let got = &self.rgb[at..at + 3];
        let close = got.iter().zip(want).all(|(g, w)| g.abs_diff(w) <= 4);
        assert!(close, "({x}, {y}) is {got:?}, not {want:?}");
    }
}

/// Upload a HEIC and read back what the server keeps and serves.
async fn stored(ana: &Client, key: &str, name: &str, bytes: &[u8]) -> (Value, Bytes) {
    let reply = ana.upload(key, name, bytes).await;
    assert_eq!(reply.status, StatusCode::CREATED, "{:?}", reply.json());
    let file = reply.json()["file"].clone();
    let served = ana.get(file["url"].as_str().unwrap()).await;
    assert_eq!(served.status, StatusCode::OK);
    (file, served.bytes)
}

async fn converted(bytes: &[u8]) -> Jpeg {
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let (file, served) = stored(&ana, &key, "photo.heic", bytes).await;
    assert_eq!(file["type"], "image/jpeg", "{file}");
    Jpeg::read(&served)
}

#[tokio::test]
async fn a_heic_photo_is_stored_as_a_jpeg_that_shows_in_line() {
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;

    let (file, served) = stored(&ana, &key, "IMG 1.HEIC", HEIC).await;
    assert_eq!(file["name"], "IMG 1.jpg");
    assert_eq!(file["type"], "image/jpeg");
    assert_eq!(file["size"], served.len());
    let sha256: String = Sha256::digest(&served)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    assert_eq!(file["sha256"], sha256);
    let url = file["url"].as_str().unwrap();
    assert!(url.ends_with("/IMG-1.jpg"), "{url}");
    assert_eq!(file["markdown"], format!("![IMG 1.jpg]({url})"));
    let jpeg = Jpeg::read(&served);
    assert_eq!((jpeg.width, jpeg.height), (64, 48));
    jpeg.assert_colour(8, 24, RUST);
    jpeg.assert_colour(56, 24, BLUE);
    assert_eq!(on_disk(&app.dir()).len(), 1, "the HEIC is not kept");
}

#[tokio::test]
async fn a_heic_waiting_for_its_issue_is_converted_too() {
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;

    let reply = ana
        .raw(
            "POST",
            "/api/files?name=shot.heif",
            Body::from(HEIC),
            &[],
            false,
        )
        .await;
    assert_eq!(reply.status, StatusCode::CREATED, "{:?}", reply.json());
    let file = reply.json()["file"].clone();
    assert_eq!(file["name"], "shot.jpg");
    assert_eq!(file["type"], "image/jpeg");
    let served = ana.get(file["url"].as_str().unwrap()).await;
    assert_eq!(served.header("content-type"), "image/jpeg");
    assert_eq!(Jpeg::read(&served.bytes).width, 64);
}

#[tokio::test]
async fn a_jpeg_name_fits_whatever_the_heic_was_called() {
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    // The longest name a file may have.
    let long = "a".repeat(255);

    for (sent, kept) in [
        ("photo.JPG", "photo.jpg".to_string()),
        ("v1.2 draft", "v1.2 draft.jpg".to_string()),
        (".heic", ".heic.jpg".to_string()),
        (long.as_str(), format!("{}.jpg", &long[4..])),
    ] {
        let (file, _) = stored(&ana, &key, sent, HEIC).await;
        assert_eq!(file["name"], kept, "{sent}");
    }
    let too_long = format!("{long}a");
    let refused = ana.upload(&key, &too_long, HEIC).await;
    assert_eq!(refused.status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn a_rotated_photo_is_stored_upright() {
    let jpeg = converted(include_bytes!("fixtures/heic/rotated.heic")).await;
    assert_eq!((jpeg.width, jpeg.height), (48, 64));
    jpeg.assert_colour(24, 8, RUST);
    jpeg.assert_colour(24, 56, BLUE);
}

#[tokio::test]
async fn the_colour_profile_travels_with_the_picture() {
    let heic: &[u8] = include_bytes!("fixtures/heic/p3-icc.heic");
    // The `colr` box holding it: length, `colr`, `prof`, the profile.
    let at = heic.windows(8).position(|w| w == b"colrprof").unwrap();
    let length = u32::from_be_bytes(heic[at - 4..at].try_into().unwrap()) as usize;
    let profile = &heic[at + 8..at - 4 + length];

    assert_eq!(converted(heic).await.icc.as_deref(), Some(profile));
}

#[tokio::test]
async fn display_p3_without_a_profile_is_converted_to_srgb() {
    let jpeg = converted(include_bytes!("fixtures/heic/p3-nclx.heic")).await;
    assert_eq!(jpeg.icc, None);
    // `RUST` read as Display P3, written in sRGB.
    jpeg.assert_colour(8, 24, [215, 93, 31]);
}

#[tokio::test]
async fn transparency_becomes_white() {
    let jpeg = converted(include_bytes!("fixtures/heic/alpha.heic")).await;
    jpeg.assert_colour(8, 32, RUST);
    jpeg.assert_colour(56, 32, WHITE);
}

#[tokio::test]
async fn a_tiled_photo_is_put_together() {
    let jpeg = converted(include_bytes!("fixtures/heic/grid.heic")).await;
    assert_eq!((jpeg.width, jpeg.height), (192, 128));
    jpeg.assert_colour(40, 100, RUST);
    jpeg.assert_colour(150, 20, BLUE);
}

#[tokio::test]
async fn where_and_with_what_a_photo_was_taken_is_not_kept() {
    let heic: &[u8] = include_bytes!("fixtures/heic/exif.heic");
    let has = |bytes: &[u8], word: &[u8]| bytes.windows(word.len()).any(|w| w == word);
    assert!(has(heic, b"FIXTURE-CAMERA"));
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;

    let (_, served) = stored(&ana, &key, "photo.heic", heic).await;
    assert!(!has(&served, b"FIXTURE-CAMERA") && !has(&served, b"Exif"));
}

#[tokio::test]
async fn a_heic_that_cannot_be_converted_is_stored_as_it_came() {
    let huge: &[u8] = include_bytes!("fixtures/heic/huge.heic");
    // The same picture, claiming to be small: its stream still codes 100 MP.
    let mut modest = huge.to_vec();
    let ispe = modest.windows(4).position(|w| w == b"ispe").unwrap();
    // `ispe`, four bytes of version and flags, then the width and the height.
    modest[ispe + 8..ispe + 16].copy_from_slice(&[0, 0, 0, 64, 0, 0, 0, 64]);
    let mut damaged = HEIC.to_vec();
    let mdat = damaged.windows(4).position(|w| w == b"mdat").unwrap();
    damaged[mdat + 4..].fill(0xA5);

    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    for (what, bytes) in [
        ("truncated", &HEIC[..HEIC.len() / 2]),
        ("damaged", damaged.as_slice()),
        ("over 100 megapixels", huge),
        ("over 100 megapixels, claiming less", modest.as_slice()),
        ("HDR", include_bytes!("fixtures/heic/hdr.heic").as_slice()),
    ] {
        let (file, served) = stored(&ana, &key, "x.heic", bytes).await;
        assert_eq!(file["name"], "x.heic", "{what}");
        assert_eq!(file["type"], "application/octet-stream", "{what}");
        assert_eq!(served.as_ref(), bytes, "{what}");
        let markdown = file["markdown"].as_str().unwrap();
        assert!(markdown.starts_with("[x.heic]("), "{what}: {markdown}");
    }
}

#[tokio::test]
async fn a_video_sequence_or_an_avif_is_not_taken_for_a_photo() {
    // Pictures the server could convert, under brands that say something else.
    let mut sequence = HEIC.to_vec();
    sequence[8..12].copy_from_slice(b"msf1");
    let mut avif = HEIC.to_vec();
    let miaf = avif.windows(4).position(|w| w == b"miaf").unwrap();
    avif[miaf..miaf + 4].copy_from_slice(b"avif");

    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    for (bytes, kind) in [
        (&sequence, "application/octet-stream"),
        (&avif, "image/avif"),
    ] {
        let (file, served) = stored(&ana, &key, "x.heic", bytes).await;
        assert_eq!(file["type"], kind);
        assert_eq!(served.as_ref(), bytes.as_slice());
    }
}

#[tokio::test]
async fn a_heic_whose_jpeg_would_be_over_the_limit_is_stored_as_it_came() {
    let app = Client::with_limit(HEIC.len() as u64);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;

    let (file, served) = stored(&ana, &key, "x.heic", HEIC).await;
    assert_eq!(file["type"], "application/octet-stream");
    assert_eq!(served.as_ref(), HEIC);
    assert_eq!(on_disk(&app.dir()).len(), 1, "no temp file stays");
}

#[tokio::test]
async fn a_heic_sent_again_with_its_key_is_the_first_one() {
    let app = Client::with_limit(ROOMY);
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let path = format!("/api/issues/{key}/files?name=a.heic");
    let send = || {
        ana.raw(
            "POST",
            &path,
            Body::from(HEIC),
            &[("idempotency-key", "k-1")],
            false,
        )
    };

    let (first, again) = (send().await, send().await);
    assert_eq!(again.status, StatusCode::CREATED, "{:?}", again.json());
    assert_eq!(again.json()["file"]["id"], first.json()["file"]["id"]);
}
