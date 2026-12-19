//! HTTP behaviour of attachments (law 21): upload, serve, access, limits, undo
//! and the sweep, with real files in a temp data directory.

use std::path::{Path, PathBuf};
use std::sync::Arc;

use axum::body::{Body, Bytes};
use axum::http::{header, HeaderMap, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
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
        let path = format!("/api/issues/{key}/attachments?name={}", urlencode(name));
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
    let a = reply.json()["attachment"].clone();
    assert_eq!(a["name"], "my shot.png");
    assert_eq!(a["size"], PNG.len());
    assert_eq!(a["type"], "image/png");
    let url = a["url"].as_str().unwrap();
    assert_eq!(
        url,
        format!("/api/attachments/{}/my-shot.png", a["id"].as_str().unwrap())
    );
    assert_eq!(a["markdown"], format!("![my shot.png]({url})"));
    assert_eq!(reply.json()["events"][0]["kind"], "attachment.added");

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
async fn a_range_gets_a_partial_answer_and_a_bad_one_is_refused() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let a = ana.upload(&key, "clip.mp4", MP4).await.json()["attachment"].clone();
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
    assert_eq!(part.header("x-content-type-options"), "nosniff");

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
        let a = ana.upload(&key, name, bytes).await.json()["attachment"].clone();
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
            &format!("/api/issues/{key}/attachments?name=cat.png"),
            Body::from(HTML.to_vec()),
            &[("content-type", "image/png")],
            false,
        )
        .await;
    let a = reply.json()["attachment"].clone();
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
    let a = ana.upload(&key, name, SVG).await.json()["attachment"].clone();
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
            &format!("/api/issues/{key}/attachments?name=big.bin"),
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
            &format!("/api/issues/{key}/attachments?name=half.png"),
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
            &format!("/api/issues/{key}/attachments"),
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

    let a = forge.upload(&key, "result.png", PNG).await.json()["attachment"].clone();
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
    let path = format!("/api/issues/{key}/attachments?name=a.png&comment={comment}");
    let ok = ana
        .raw("POST", &path, Body::from(PNG.to_vec()), &[], false)
        .await;
    assert_eq!(ok.json()["attachment"]["comment_id"], comment);
    let path = format!("/api/issues/{key}/attachments?name=a.png&comment=c_nope");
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
    let a = ana.upload(&private, "plan.png", PNG).await.json()["attachment"].clone();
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
            &format!("/api/attachments/{}", a["id"].as_str().unwrap()),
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
    let b = ana.upload(&key, "shot.png", PNG).await.json()["attachment"].clone();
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
    let a = forge.upload(&key, "a.png", PNG).await.json()["attachment"].clone();
    let (id, url) = (a["id"].as_str().unwrap(), a["url"].as_str().unwrap());

    let (status, _) = ana
        .call("DELETE", &format!("/api/attachments/{id}"), None)
        .await;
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
    assert!(kinds.contains(&"attachment.added".to_string()));
    assert!(kinds.contains(&"attachment.removed".to_string()));

    let (status, back) = forge
        .call("POST", &format!("/api/attachments/{id}/restore"), None)
        .await;
    assert_eq!(status, StatusCode::CREATED, "{back}");
    assert_eq!(back["attachment"]["url"], url);
    assert_eq!(ana.get(url).await.bytes.as_ref(), PNG);
}

#[tokio::test]
async fn a_deleted_issue_hides_its_files_and_a_restore_brings_them_back() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.com").await;
    let key = ana.issue().await;
    let a = ana.upload(&key, "a.png", PNG).await.json()["attachment"].clone();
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

    let a = ana.upload(&one, "a.png", PNG).await.json()["attachment"].clone();
    let b = ana.upload(&two, "copy.png", PNG).await.json()["attachment"].clone();
    assert_ne!(a["id"], b["id"]);
    let files = on_disk(&app.dir());
    assert_eq!(files.len(), 1);
    let sha = a["sha256"].as_str().unwrap();
    assert_eq!(files[0], app.dir().join(&sha[..2]).join(sha));

    ana.call(
        "DELETE",
        &format!("/api/attachments/{}", a["id"].as_str().unwrap()),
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
    let live = ana.upload(&key, "live.png", PNG).await.json()["attachment"].clone();
    let gone = ana.upload(&key, "gone.mp4", MP4).await.json()["attachment"].clone();
    ana.call(
        "DELETE",
        &format!("/api/attachments/{}", gone["id"].as_str().unwrap()),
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
