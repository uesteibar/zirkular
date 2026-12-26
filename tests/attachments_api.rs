//! Attachments over HTTP: upload, fetch once, read under the issue's
//! visibility, and HTML demos served hostile by default.

use std::sync::{Arc, Mutex};

use axum::body::Body;
use axum::http::{header, HeaderMap, Request, StatusCode};
use axum::response::IntoResponse;
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::fetch::Policy;
use zirkular::model::{Actor, Command};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

const PASSWORD: &str = "correct horse";
const PNG: &[u8] = &[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13];
const DEMO: &str = "<!doctype html><button onclick=\"fetch('/api/me')\">Try</button>";
const MULTIPART_BOUNDARY: &str = "zkboundary";

#[derive(Clone)]
enum Credential {
    None,
    Bearer(String),
    Cookie(String),
}

struct Reply {
    status: StatusCode,
    headers: HeaderMap,
    bytes: Vec<u8>,
}

impl Reply {
    fn json(&self) -> Value {
        serde_json::from_slice(&self.bytes).unwrap_or(Value::Null)
    }

    fn header(&self, name: &str) -> &str {
        self.headers
            .get(name)
            .map_or("", |v| v.to_str().unwrap_or(""))
    }
}

#[derive(Clone)]
struct Client {
    store: Arc<SqliteStore>,
    policy: Policy,
    credential: Credential,
}

impl Client {
    fn new() -> Client {
        Client {
            store: Arc::new(SqliteStore::open_in_memory().unwrap()),
            policy: Policy::default(),
            credential: Credential::None,
        }
    }

    /// Fetches may reach this machine, where the tests serve.
    fn local_fetches(mut self) -> Client {
        self.policy = Policy {
            allow_loopback: true,
            ..Policy::default()
        };
        self
    }

    fn with(&self, credential: Credential) -> Client {
        Client {
            credential,
            ..self.clone()
        }
    }

    async fn human(&self, name: &str, email: &str) -> Client {
        apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: None,
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap();
        let reply = self
            .send(
                "POST",
                "/api/login",
                Some("application/json"),
                json!({"email": email, "password": PASSWORD})
                    .to_string()
                    .into_bytes(),
            )
            .await;
        let cookie = reply.header("set-cookie");
        let secret = cookie.split(';').next().unwrap().split_once('=').unwrap().1;
        self.with(Credential::Cookie(secret.to_string()))
    }

    fn agent(&self, name: &str) -> Client {
        let events = apply(
            &*self.store,
            &Actor::System,
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap();
        self.with(Credential::Bearer(
            auth::mint_token(&*self.store, id, 1).unwrap(),
        ))
    }

    async fn send(
        &self,
        method: &str,
        path: &str,
        content_type: Option<&str>,
        body: Vec<u8>,
    ) -> Reply {
        let mut req = Request::builder().method(method).uri(path);
        req = match &self.credential {
            Credential::None => req,
            Credential::Bearer(t) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Credential::Cookie(s) => req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}")),
        };
        if let Some(content_type) = content_type {
            req = req.header(header::CONTENT_TYPE, content_type);
        }
        let state = AppState::new(self.store.clone()).with_fetch(self.policy.clone());
        let res = router_with(state)
            .oneshot(req.body(Body::from(body)).unwrap())
            .await
            .unwrap();
        let (parts, body) = res.into_parts();
        Reply {
            status: parts.status,
            headers: parts.headers,
            bytes: body.collect().await.unwrap().to_bytes().to_vec(),
        }
    }

    async fn get(&self, path: &str) -> Reply {
        self.send("GET", path, None, vec![]).await
    }

    async fn post_json(&self, path: &str, body: Value) -> Reply {
        self.send(
            "POST",
            path,
            Some("application/json"),
            body.to_string().into_bytes(),
        )
        .await
    }

    async fn id(&self) -> String {
        self.get("/api/me").await.json()["id"]
            .as_str()
            .unwrap()
            .to_string()
    }

    /// Uploads the bytes as a raw body and returns the attachment id.
    async fn upload(&self, content_type: &str, bytes: &[u8]) -> String {
        let reply = self
            .send(
                "POST",
                "/api/attachments",
                Some(content_type),
                bytes.to_vec(),
            )
            .await;
        assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
        reply.json()["attachment"]["id"]
            .as_str()
            .unwrap()
            .to_string()
    }

    async fn project(&self, key: &str) -> String {
        let reply = self
            .post_json("/api/projects", json!({"key": key, "name": key}))
            .await;
        reply.json()["project"]["id"].as_str().unwrap().to_string()
    }

    async fn issue(&self, project_id: &str) -> String {
        let reply = self
            .post_json(
                "/api/issues",
                json!({"project_id": project_id, "title": "T"}),
            )
            .await;
        assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
        reply.json()["issue"]["key"].as_str().unwrap().to_string()
    }

    async fn ask(&self, key: &str, to: &str, blocks: Value) -> Reply {
        self.post_json(
            &format!("/api/issues/{key}/requests"),
            json!({"to": to, "title": "Which?", "blocks": blocks}),
        )
        .await
    }

    async fn ticket(&self, id: &str) -> Reply {
        self.send(
            "POST",
            &format!("/api/attachments/{id}/ticket"),
            None,
            vec![],
        )
        .await
    }
}

fn multipart(name: &str, content_type: &str, bytes: &[u8]) -> Vec<u8> {
    let mut body = format!(
        "--{MULTIPART_BOUNDARY}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\nContent-Type: {content_type}\r\n\r\n"
    )
    .into_bytes();
    body.extend_from_slice(bytes);
    body.extend_from_slice(format!("\r\n--{MULTIPART_BOUNDARY}--\r\n").as_bytes());
    body
}

#[tokio::test]
async fn an_upload_returns_an_id_and_reads_back_as_the_same_bytes() {
    let app = Client::new();
    let forge = app.agent("Forge");
    let reply = forge
        .send(
            "POST",
            "/api/attachments?name=shot.png",
            Some("application/octet-stream"),
            PNG.to_vec(),
        )
        .await;
    assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
    let made = &reply.json()["attachment"];
    assert_eq!(made["media_type"], "image/png");
    assert_eq!(made["size"], PNG.len());
    assert_eq!(made["name"], "shot.png");
    let id = made["id"].as_str().unwrap();
    assert!(id.starts_with("att_"), "{id}");

    let read = forge.get(&format!("/api/attachments/{id}")).await;
    assert_eq!(read.status, StatusCode::OK);
    assert_eq!(read.bytes, PNG);
    assert_eq!(read.header("content-type"), "image/png");
    assert_eq!(read.header("x-content-type-options"), "nosniff");
    assert!(read
        .header("content-security-policy")
        .starts_with("sandbox"));

    // The same bytes again are a new attachment.
    let again = forge.upload("image/png", PNG).await;
    assert_ne!(again, id);
}

#[tokio::test]
async fn a_multipart_html_file_is_a_demo_and_never_renders_on_the_app_origin() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.test").await;
    let reply = ana
        .send(
            "POST",
            "/api/attachments",
            Some(&format!(
                "multipart/form-data; boundary={MULTIPART_BOUNDARY}"
            )),
            multipart("demo.html", "text/html", DEMO.as_bytes()),
        )
        .await;
    assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
    assert_eq!(reply.json()["attachment"]["media_type"], "text/html");
    assert_eq!(reply.json()["attachment"]["name"], "demo.html");
    let id = reply.json()["attachment"]["id"]
        .as_str()
        .unwrap()
        .to_string();

    let read = ana.get(&format!("/api/attachments/{id}")).await;
    assert_eq!(read.status, StatusCode::OK);
    assert!(read.header("content-disposition").starts_with("attachment"));
    assert!(!read
        .header("content-security-policy")
        .contains("allow-scripts"));
}

#[tokio::test]
async fn a_demo_written_as_text_is_uploaded_as_json() {
    let app = Client::new();
    let forge = app.agent("Forge");
    let reply = forge
        .post_json(
            "/api/attachments",
            json!({"html": DEMO, "name": "two.html"}),
        )
        .await;
    assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
    assert_eq!(reply.json()["attachment"]["media_type"], "text/html");
    assert_eq!(reply.json()["attachment"]["name"], "two.html");

    for wrong in [
        json!({}),
        json!({"html": DEMO, "url": "https://example.com/a.png"}),
    ] {
        let reply = forge.post_json("/api/attachments", wrong).await;
        assert_eq!(reply.status, StatusCode::BAD_REQUEST, "{}", reply.json());
    }
}

#[tokio::test]
async fn svg_oversized_and_anonymous_uploads_are_refused() {
    let app = Client::new();
    let forge = app.agent("Forge");
    let svg = br#"<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>"#;
    let reply = forge
        .send(
            "POST",
            "/api/attachments",
            Some("image/svg+xml"),
            svg.to_vec(),
        )
        .await;
    assert_eq!(reply.status, StatusCode::UNPROCESSABLE_ENTITY);
    assert!(reply.json()["error"]["message"]
        .as_str()
        .unwrap()
        .contains("SVG"));

    let big = vec![b'a'; zirkular::attachments::MAX_BYTES + 1];
    let reply = forge
        .send("POST", "/api/attachments", Some("text/html"), big)
        .await;
    assert!(
        matches!(
            reply.status,
            StatusCode::UNPROCESSABLE_ENTITY | StatusCode::PAYLOAD_TOO_LARGE
        ),
        "{}",
        reply.status
    );

    let reply = app
        .send("POST", "/api/attachments", Some("image/png"), PNG.to_vec())
        .await;
    assert_eq!(reply.status, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn an_attachment_is_read_by_whoever_sees_an_issue_showing_it_and_hidden_from_the_rest() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.test").await;
    let bo = app.human("Bo", "bo@example.test").await;
    let forge = app.agent("Forge");
    let ana_id = ana.id().await;
    let bo_id = bo.id().await;
    let forge_id = forge.id().await;
    let shared = forge.project("ZIR").await;
    let open_key = forge.issue(&shared).await;
    // Ana's personal project, with Forge invited.
    let workspace = ana.get("/api/projects").await.json();
    let personal = workspace
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == ana_id.as_str())
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_string();
    let invite = ana
        .send(
            "PATCH",
            &format!("/api/projects/{personal}"),
            Some("application/json"),
            json!({"invite": [forge_id]}).to_string().into_bytes(),
        )
        .await;
    assert_eq!(invite.status, StatusCode::OK, "{}", invite.json());
    let secret_key = forge.issue(&personal).await;

    let secret = forge.upload("image/png", PNG).await;
    let open = forge.upload("image/png", PNG).await;
    let unused = forge.upload("image/png", PNG).await;
    let asked = forge
        .ask(
            &secret_key,
            &ana_id,
            json!([{"type": "image", "attachment": secret}, {"type": "approval"}]),
        )
        .await;
    assert_eq!(asked.status, StatusCode::CREATED, "{}", asked.json());
    let asked = forge
        .ask(
            &open_key,
            &bo_id,
            json!([{"type": "image", "attachment": open}, {"type": "approval"}]),
        )
        .await;
    assert_eq!(asked.status, StatusCode::CREATED, "{}", asked.json());

    let status = |who: &Client, id: &str| {
        let who = who.clone();
        let path = format!("/api/attachments/{id}");
        async move { who.get(&path).await.status }
    };
    assert_eq!(status(&ana, &secret).await, StatusCode::OK);
    assert_eq!(status(&bo, &secret).await, StatusCode::NOT_FOUND);
    assert_eq!(status(&bo, &open).await, StatusCode::OK);
    assert_eq!(status(&ana, &unused).await, StatusCode::NOT_FOUND);
    assert_eq!(status(&forge, &unused).await, StatusCode::OK);
    assert_eq!(
        app.get(&format!("/api/attachments/{open}")).await.status,
        StatusCode::UNAUTHORIZED
    );
    // Someone else's upload cannot be shown in your request.
    let borrowed = bo
        .ask(
            &open_key,
            &bo_id,
            json!([{"type": "image", "attachment": unused}, {"type": "approval"}]),
        )
        .await;
    assert_eq!(borrowed.status, StatusCode::UNPROCESSABLE_ENTITY);
}

#[tokio::test]
async fn an_agent_a_project_is_closed_to_sees_none_of_its_requests_or_attachments() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.test").await;
    let forge = app.agent("Forge");
    let scout = app.agent("Scout");
    let ana_id = ana.id().await;
    let forge_id = forge.id().await;
    let shared = forge.project("ZIR").await;
    let key = forge.issue(&shared).await;
    let picture = forge.upload("image/png", PNG).await;
    let demo = forge
        .post_json("/api/attachments", json!({"html": "<p>Layout</p>"}))
        .await
        .json()["attachment"]["id"]
        .as_str()
        .unwrap()
        .to_string();
    let asked = forge
        .ask(
            &key,
            &ana_id,
            json!([
                {"type": "image", "attachment": picture},
                {"type": "variants", "id": "v", "options": [
                    {"label": "A", "demo": demo}, {"label": "B", "image": picture}]}
            ]),
        )
        .await;
    assert_eq!(asked.status, StatusCode::CREATED, "{}", asked.json());

    let sees = |who: &Client| {
        let who = who.clone();
        let (picture, demo) = (picture.clone(), demo.clone());
        async move {
            let requests = who.get("/api/requests").await.json();
            (
                requests.as_array().unwrap().len(),
                who.get(&format!("/api/attachments/{picture}")).await.status,
                who.ticket(&demo).await.status,
            )
        }
    };
    let open = (1, StatusCode::OK, StatusCode::CREATED);
    assert_eq!(sees(&scout).await, open);

    let closed = ana
        .send(
            "PATCH",
            &format!("/api/projects/{shared}"),
            Some("application/json"),
            json!({"agent_access": "selected", "agents": [forge_id]})
                .to_string()
                .into_bytes(),
        )
        .await;
    assert_eq!(closed.status, StatusCode::OK, "{}", closed.json());

    assert_eq!(
        sees(&scout).await,
        (0, StatusCode::NOT_FOUND, StatusCode::NOT_FOUND)
    );
    assert_eq!(sees(&forge).await, open);
    assert_eq!(sees(&ana).await, open);
}

#[tokio::test]
async fn a_demo_is_served_only_through_a_ticket_with_a_sandbox_and_no_network_or_cookies() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.test").await;
    let bo = app.human("Bo", "bo@example.test").await;
    let demo = ana.upload("text/html", DEMO.as_bytes()).await;
    let picture = ana.upload("image/png", PNG).await;

    let made = ana.ticket(&demo).await;
    assert_eq!(made.status, StatusCode::CREATED, "{}", made.json());
    let url = made.json()["url"].as_str().unwrap().to_string();
    assert!(url.starts_with("/demo/"), "{url}");

    // No cookie needed, and none read or set.
    let served = app.get(&url).await;
    assert_eq!(served.status, StatusCode::OK);
    assert_eq!(served.bytes, DEMO.as_bytes());
    assert!(served.header("content-type").starts_with("text/html"));
    assert_eq!(served.header("x-content-type-options"), "nosniff");
    assert_eq!(served.header("cache-control"), "no-store");
    assert_eq!(served.header("referrer-policy"), "no-referrer");
    assert!(served.headers.get(header::SET_COOKIE).is_none());
    let csp: Vec<&str> = served
        .header("content-security-policy")
        .split(';')
        .map(str::trim)
        .collect();
    // An opaque origin: the demo cannot read the app's cookies or storage.
    assert!(csp.contains(&"sandbox allow-scripts"), "{csp:?}");
    assert!(
        !csp.iter().any(|d| d.contains("allow-same-origin")),
        "{csp:?}"
    );
    // No network: nothing to connect, fetch, frame or submit to.
    assert!(csp.contains(&"default-src 'none'"), "{csp:?}");
    assert!(!csp.iter().any(|d| d.starts_with("connect-src")), "{csp:?}");
    assert!(csp.contains(&"form-action 'none'"), "{csp:?}");
    assert!(csp.contains(&"img-src data: blob:"), "{csp:?}");

    // A session cookie opens nothing on that route.
    let with_cookie = bo.get("/demo/not-a-ticket").await;
    assert_eq!(with_cookie.status, StatusCode::NOT_FOUND);
    assert!(with_cookie.headers.get(header::SET_COOKIE).is_none());

    // Only HTML is a demo, and only one you may see gets a ticket.
    assert_eq!(
        ana.ticket(&picture).await.status,
        StatusCode::UNPROCESSABLE_ENTITY
    );
    assert_eq!(bo.ticket(&demo).await.status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn a_ticket_stops_working_when_it_expires() {
    let app = Client::new();
    let ana = app.human("Ana", "ana@example.test").await;
    let demo = ana.upload("text/html", DEMO.as_bytes()).await;
    let ana_id = ana.id().await;
    app.store
        .add_demo_ticket(&auth::hash_secret("old"), &demo, &ana_id, 1)
        .unwrap();
    assert_eq!(app.get("/demo/old").await.status, StatusCode::NOT_FOUND);
}

/// A tiny server on this machine: it records the headers it was sent.
async fn serve(routes: axum::Router) -> (String, Arc<Mutex<Vec<HeaderMap>>>) {
    let seen = Arc::new(Mutex::new(Vec::new()));
    let record = seen.clone();
    let app = routes.layer(axum::middleware::from_fn(
        move |req: axum::extract::Request, next: axum::middleware::Next| {
            let record = record.clone();
            async move {
                record.lock().unwrap().push(req.headers().clone());
                next.run(req).await
            }
        },
    ));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    (base, seen)
}

fn redirect(to: &'static str) -> impl IntoResponse {
    (StatusCode::FOUND, [(header::LOCATION, to)])
}

#[tokio::test]
async fn a_url_is_fetched_without_credentials_and_within_limits() {
    use axum::routing::get;
    let routes = axum::Router::new()
        .route(
            "/shot.png",
            get(|| async { ([(header::CONTENT_TYPE, "image/png")], PNG) }),
        )
        .route("/hop1", get(|| async { redirect("/hop2") }))
        .route("/hop2", get(|| async { redirect("/hop3") }))
        .route("/hop3", get(|| async { redirect("/shot.png") }))
        .route("/loop", get(|| async { redirect("/loop") }))
        .route(
            "/huge",
            get(|| async { vec![0u8; zirkular::attachments::MAX_BYTES + 10] }),
        )
        .route("/missing", get(|| async { StatusCode::NOT_FOUND }));
    let (base, seen) = serve(routes).await;
    let app = Client::new().local_fetches();
    let ana = app.human("Ana", "ana@example.test").await;

    let reply = ana
        .post_json("/api/attachments", json!({"url": format!("{base}/hop1")}))
        .await;
    assert_eq!(reply.status, StatusCode::CREATED, "{}", reply.json());
    let made = &reply.json()["attachment"];
    assert_eq!(made["media_type"], "image/png");
    assert_eq!(made["source_url"], format!("{base}/hop1"));
    let id = made["id"].as_str().unwrap();
    assert_eq!(ana.get(&format!("/api/attachments/{id}")).await.bytes, PNG);
    for headers in seen.lock().unwrap().iter() {
        assert!(headers.get(header::COOKIE).is_none());
        assert!(headers.get(header::AUTHORIZATION).is_none());
        let version = format!("Zirkular/source-{}", zirkular::server::BUILD_SHA);
        assert_eq!(headers[header::USER_AGENT], version);
    }

    for (path, lesson) in [
        ("/loop", "redirect"),
        ("/huge", "too large"),
        ("/missing", "404"),
    ] {
        let reply = ana
            .post_json("/api/attachments", json!({"url": format!("{base}{path}")}))
            .await;
        assert_eq!(reply.status, StatusCode::UNPROCESSABLE_ENTITY, "{path}");
        let message = reply.json()["error"]["message"]
            .as_str()
            .unwrap()
            .to_string();
        assert!(message.contains(lesson), "{path}: {message}");
    }

    // By default this machine is out of reach, and so are credentials in a URL.
    let strict = Client {
        policy: Policy::default(),
        ..ana.clone()
    };
    for url in [
        format!("{base}/shot.png"),
        "http://user:pw@example.com/a.png".to_string(),
        "file:///etc/passwd".to_string(),
    ] {
        let reply = strict
            .post_json("/api/attachments", json!({"url": url}))
            .await;
        assert_eq!(reply.status, StatusCode::UNPROCESSABLE_ENTITY, "{url}");
    }
}

#[tokio::test]
async fn an_app_icon_is_fetched_once_for_a_domain_a_visible_request_names() {
    use axum::routing::get;
    let page = r#"<html><head><link rel="icon" href="/x.svg" type="image/svg+xml"><link rel="apple-touch-icon" href="/touch.png"></head></html>"#;
    let routes = axum::Router::new()
        .route(
            "/",
            get(move || async move { ([(header::CONTENT_TYPE, "text/html")], page) }),
        )
        .route(
            "/touch.png",
            get(|| async { ([(header::CONTENT_TYPE, "image/png")], PNG) }),
        );
    let (base, seen) = serve(routes).await;
    let mut app = Client::new();
    app.policy = Policy {
        allow_loopback: true,
        icon_origin: Some(base),
    };
    let ana = app.human("Ana", "ana@example.test").await;
    let bo = app.human("Bo", "bo@example.test").await;
    let forge = app.agent("Forge");
    let ana_id = ana.id().await;
    let project = forge.project("ZIR").await;
    let key = forge.issue(&project).await;
    let asked = forge
        .post_json(
            &format!("/api/issues/{key}/requests"),
            json!({"to": ana_id, "title": "Send?", "app": {"domain": "mail.example.com", "name": "Mail"},
                "blocks": [{"type": "approval"}]}),
        )
        .await;
    assert_eq!(asked.status, StatusCode::CREATED, "{}", asked.json());

    let icon = ana.get("/api/apps/mail.example.com/icon").await;
    assert_eq!(icon.status, StatusCode::OK);
    assert_eq!(icon.bytes, PNG);
    assert_eq!(icon.header("content-type"), "image/png");
    assert_eq!(icon.header("x-content-type-options"), "nosniff");
    let fetched = seen.lock().unwrap().len();
    assert_eq!(bo.get("/api/apps/mail.example.com/icon").await.bytes, PNG);
    assert_eq!(seen.lock().unwrap().len(), fetched, "fetched once");

    // A domain no request names is not fetched for anyone.
    let other = ana.get("/api/apps/other.example.com/icon").await;
    assert_eq!(other.status, StatusCode::NOT_FOUND);
    assert_eq!(seen.lock().unwrap().len(), fetched);
}
