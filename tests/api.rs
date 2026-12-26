//! HTTP behaviour of auth and the web shell, through the real router.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Method, Request, StatusCode};
use axum::response::Response;
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::router;
use zirkular::store::{SqliteStore, Store};

const EMAIL: &str = "unai@example.com";
const PASSWORD: &str = "correct horse";

struct App {
    store: Arc<SqliteStore>,
}

impl App {
    fn new() -> App {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        apply(
            &*store,
            &Actor::System,
            Command::JoinHuman {
                name: "Unai Esteibar".into(),
                email: EMAIL.into(),
                role: Some("Admin".into()),
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap();
        App { store }
    }

    async fn send(&self, req: Request<Body>) -> Response {
        router(self.store.clone()).oneshot(req).await.unwrap()
    }

    async fn login(&self, email: &str, password: &str) -> Response {
        self.send(
            Request::post("/api/login")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from(
                    json!({"email": email, "password": password}).to_string(),
                ))
                .unwrap(),
        )
        .await
    }

    async fn get(&self, path: &str, header: Option<(&str, &str)>) -> Response {
        let mut req = Request::builder().method(Method::GET).uri(path);
        if let Some((name, value)) = header {
            req = req.header(name, value);
        }
        self.send(req.body(Body::empty()).unwrap()).await
    }
}

async fn json_of(res: Response) -> Value {
    serde_json::from_slice(&res.into_body().collect().await.unwrap().to_bytes()).unwrap()
}

async fn text_of(res: Response) -> String {
    String::from_utf8(res.into_body().collect().await.unwrap().to_bytes().to_vec()).unwrap()
}

fn set_cookie(res: &Response) -> String {
    res.headers()
        .get(header::SET_COOKIE)
        .unwrap()
        .to_str()
        .unwrap()
        .to_string()
}

fn cookie_pair(set_cookie: &str) -> String {
    set_cookie.split(';').next().unwrap().to_string()
}

#[tokio::test]
async fn login_sets_a_hardened_session_cookie_that_opens_me() {
    let app = App::new();
    let res = app.login("Unai@Example.com", PASSWORD).await;
    assert_eq!(res.status(), StatusCode::OK);
    let cookie = set_cookie(&res);
    assert!(cookie.starts_with("zk_session="), "{cookie}");
    assert!(
        cookie.contains("HttpOnly") && cookie.contains("SameSite=Lax"),
        "{cookie}"
    );

    let me = app
        .get("/api/me", Some(("cookie", &cookie_pair(&cookie))))
        .await;
    assert_eq!(me.status(), StatusCode::OK);
    let me = json_of(me).await;
    assert_eq!(
        (me["name"].as_str(), me["kind"].as_str()),
        (Some("Unai Esteibar"), Some("human"))
    );
    assert!(me.get("password_hash").is_none());
}

#[tokio::test]
async fn the_session_secret_is_stored_only_as_a_hash() {
    let app = App::new();
    let cookie = set_cookie(&app.login(EMAIL, PASSWORD).await);
    let secret = cookie_pair(&cookie)
        .trim_start_matches("zk_session=")
        .to_string();
    assert!(app.store.session_member(&secret, 0).unwrap().is_none());
    assert!(app
        .store
        .session_member(&auth::hash_secret(&secret), 0)
        .unwrap()
        .is_some());
}

#[tokio::test]
async fn wrong_password_and_unknown_email_get_the_same_401_error_shape() {
    let app = App::new();
    for (email, password) in [(EMAIL, "wrong"), ("nobody@example.com", PASSWORD)] {
        let res = app.login(email, password).await;
        assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
        assert!(res.headers().get(header::SET_COOKIE).is_none());
        let body = json_of(res).await;
        assert_eq!(body["error"]["code"], "unauthenticated");
        assert!(body["error"]["message"].is_string());
    }
}

#[tokio::test]
async fn me_without_credentials_is_401() {
    let res = App::new().get("/api/me", None).await;
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(json_of(res).await["error"]["code"], "unauthenticated");
}

#[tokio::test]
async fn logout_ends_the_session_and_clears_the_cookie() {
    let app = App::new();
    let cookie = cookie_pair(&set_cookie(&app.login(EMAIL, PASSWORD).await));
    let res = app
        .send(
            Request::post("/api/logout")
                .header("cookie", &cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await;
    assert_eq!(res.status(), StatusCode::NO_CONTENT);
    assert!(set_cookie(&res).contains("Max-Age=0"));
    assert_eq!(
        app.get("/api/me", Some(("cookie", &cookie))).await.status(),
        StatusCode::UNAUTHORIZED
    );
}

#[tokio::test]
async fn a_malformed_login_body_is_a_400_with_the_error_shape() {
    let app = App::new();
    let res = app
        .send(
            Request::post("/api/login")
                .header(header::CONTENT_TYPE, "application/json")
                .body(Body::from("{\"email\": 1}"))
                .unwrap(),
        )
        .await;
    assert_eq!(res.status(), StatusCode::BAD_REQUEST);
    assert_eq!(json_of(res).await["error"]["code"], "invalid");
}

#[tokio::test]
async fn an_agent_authenticates_with_its_bearer_token() {
    let app = App::new();
    let events = apply(
        &*app.store,
        &Actor::System,
        Command::JoinAgent {
            name: "Tenex".into(),
            avatar: "orbit".into(),
            avatar_image: None,
        },
    )
    .unwrap();
    let agent_id = events[0].payload["id"].as_str().unwrap();
    let token = auth::mint_token(&*app.store, agent_id, 1).unwrap();

    let res = app
        .get(
            "/api/me",
            Some(("authorization", &format!("Bearer {token}"))),
        )
        .await;
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(json_of(res).await["kind"], "agent");

    let bad = app
        .get("/api/me", Some(("authorization", "Bearer zkt_nope")))
        .await;
    assert_eq!(bad.status(), StatusCode::UNAUTHORIZED);
    assert!(
        app.store.token_member(&token).unwrap().is_none(),
        "token stored in plaintext"
    );
}

#[tokio::test]
async fn the_root_and_app_routes_serve_the_web_shell_but_unknown_api_paths_404_as_json() {
    let app = App::new();
    for path in ["/", "/projects/zir"] {
        let res = app.get(path, None).await;
        assert_eq!(res.status(), StatusCode::OK, "{path}");
        assert!(res.headers()[header::CONTENT_TYPE]
            .to_str()
            .unwrap()
            .starts_with("text/html"));
        assert!(text_of(res).await.contains("<"));
    }
    let res = app.get("/api/nope", None).await;
    assert_eq!(res.status(), StatusCode::NOT_FOUND);
    assert_eq!(json_of(res).await["error"]["code"], "not_found");
}

#[tokio::test]
async fn llms_txt_is_public_plain_text_that_a_fresh_agent_can_fetch() {
    let app = App::new();
    let res = app.get("/llms.txt", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    assert!(res.headers()[header::CONTENT_TYPE]
        .to_str()
        .unwrap()
        .starts_with("text/plain"));
    let text = text_of(res).await;
    assert!(text.starts_with("# Zirkular"));
    // Each feature is taught once: who uses a project, pull request links, issue links.
    for section in [
        "## Which agents can use a project",
        "## Pull requests",
        "## Links",
    ] {
        assert_eq!(text.matches(section).count(), 1, "{section}");
    }
}

#[tokio::test]
async fn skill_md_is_public_markdown_with_the_bytes_the_mcp_server_serves() {
    let app = App::new();
    let res = app.get("/skill.md", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(
        res.headers()[header::CONTENT_TYPE],
        "text/markdown; charset=utf-8"
    );
    assert_eq!(
        text_of(res).await,
        include_str!("../skills/zirkular/SKILL.md")
    );
}

#[tokio::test]
async fn version_and_health_are_public_and_report_the_build_and_the_database() {
    let app = App::new();

    let res = app.get("/api/version", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    let v = json_of(res).await;
    // A test build is a local one: its SHA is 8 hex digits, plus `-dirty`.
    let sha = v["sha"].as_str().unwrap();
    let commit = sha.strip_suffix("-dirty").unwrap_or(sha);
    assert_eq!(commit.len(), 8, "{sha}");
    assert_eq!(v["version"], format!("source-{sha}"));
    assert_eq!(v["channel"], "source");
    // Null only where history is missing: no git, or a shallow clone like CI's.
    let build = &v["build"];
    assert!(build.is_null() || build.as_u64() > Some(0), "{v}");
    assert!(!v["built_at"].as_str().unwrap().is_empty());

    let res = app.get("/api/health", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    let h = json_of(res).await;
    assert_eq!(h["ok"], true);
    assert_eq!(h["sha"], v["sha"]);
    assert!(h["schema"].as_i64().unwrap() > 0);
    assert!(h["events"].as_i64().unwrap() >= 1);
}
