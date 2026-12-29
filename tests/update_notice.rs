//! `GET /api/update`: who hears of a newer release, against a fake of the
//! channel address.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply_to;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::releases::{Channel, Source};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::SqliteStore;
use zirkular::update_notice::{Build, Updates};

const PASSWORD: &str = "correct horse";
const NOTES: &str = "https://github.com/acme/notes/0.3.0";
const COMPOSE: &str = "docker compose pull && docker compose up -d";

/// The channel address: it answers what it was last told, and counts.
#[derive(Clone)]
struct Fake {
    answer: Arc<Mutex<(u16, String)>>,
    asked: Arc<AtomicUsize>,
    base: String,
}

impl Fake {
    async fn start() -> Fake {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let fake = Fake {
            answer: Arc::new(Mutex::new((404, String::new()))),
            asked: Arc::default(),
            base: format!("http://{}", listener.local_addr().unwrap()),
        };
        let served = fake.clone();
        let app = axum::Router::new().fallback(move || {
            served.asked.fetch_add(1, Ordering::SeqCst);
            let (status, body) = served.answer.lock().unwrap().clone();
            async move { (StatusCode::from_u16(status).unwrap(), body) }
        });
        tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
        fake
    }

    fn says(&self, status: u16, body: impl ToString) {
        *self.answer.lock().unwrap() = (status, body.to_string());
    }

    /// A channel file as one from before it listed the releases.
    fn publish(&self, version: &str, build: u64) {
        self.says(200, channel_file(version, build));
    }

    fn publish_listing(&self, version: &str, build: u64, releases: Value) {
        let mut file = channel_file(version, build);
        file["releases"] = releases;
        self.says(200, file);
    }

    fn asked(&self) -> usize {
        self.asked.load(Ordering::SeqCst)
    }
}

fn channel_file(version: &str, build: u64) -> Value {
    json!({
        "channel": "release", "version": version, "build": build,
        "sha": "a".repeat(40), "notes": NOTES, "binaries": {},
    })
}

fn entry(version: &str) -> Value {
    json!({
        "version": version, "date": "2026-05-01", "fixes": true,
        "changes": [{"title": format!("New in {version}"), "text": "It does more."}],
    })
}

fn release_build() -> Build {
    Build {
        channel: Some(Channel::Release),
        version: "0.2.0".into(),
        number: Some(7),
        container: false,
    }
}

struct Server {
    store: Arc<SqliteStore>,
    state: AppState,
}

impl Server {
    fn new(fake: &Fake, build: Build, setting: Option<&str>) -> Server {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        let updates = Updates::new(build, Source::at(&fake.base).unwrap(), setting);
        let state = AppState::new(store.clone()).with_updates(updates);
        Server { store, state }
    }

    async fn call(&self, method: &str, path: &str, auth: (&str, &str), body: Value) -> Answer {
        let mut req = Request::builder().method(method).uri(path);
        if !auth.0.is_empty() {
            req = req.header(auth.0, auth.1);
        }
        let body = match body {
            Value::Null => Body::empty(),
            body => {
                req = req.header(header::CONTENT_TYPE, "application/json");
                Body::from(body.to_string())
            }
        };
        let res = router_with(self.state.clone())
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap();
        let status = res.status();
        let cookie = res.headers().get(header::SET_COOKIE).cloned();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        Answer {
            status,
            cookie: cookie.map(|c| c.to_str().unwrap().split(';').next().unwrap().to_string()),
            body: serde_json::from_slice(&bytes).unwrap_or(Value::Null),
        }
    }

    /// A new human of `workspace`, signed in: their cookie.
    async fn human(&self, workspace: &str, name: &str) -> String {
        let email = format!("{}@acme.test", name.to_lowercase());
        let join = Command::JoinHuman {
            name: name.into(),
            email: email.clone(),
            role: None,
            password_hash: auth::hash_password(PASSWORD).unwrap(),
        };
        apply_to(&*self.store, &Actor::System, Some(workspace), join).unwrap();
        let body = json!({"email": email, "password": PASSWORD});
        let answer = self.call("POST", "/api/login", ("", ""), body).await;
        let cookie = answer.cookie.expect("a session");
        assert!(cookie.starts_with(SESSION_COOKIE));
        cookie
    }

    async fn update(&self, cookie: &str) -> Value {
        let answer = self
            .call("GET", "/api/update", ("cookie", cookie), Value::Null)
            .await;
        assert_eq!(answer.status, StatusCode::OK, "{}", answer.body);
        answer.body
    }
}

struct Answer {
    status: StatusCode,
    cookie: Option<String>,
    body: Value,
}

fn the_news(command: &str) -> Value {
    json!({"current": "0.2.0", "newest": "0.3.0", "notes": NOTES, "command": command,
        "releases": []})
}

#[tokio::test]
async fn only_an_owner_of_the_first_workspace_hears_of_it() {
    let fake = Fake::start().await;
    fake.publish("0.3.0", 8);
    let server = Server::new(&fake, release_build(), None);
    let ada = server.human("zirkular", "Ada").await;
    server.state.check_for_updates().await;

    assert_eq!(server.update(&ada).await, the_news("zirkular update"));

    // A member of the first workspace, invited by its owner.
    let invite = server
        .call("POST", "/api/invites", ("cookie", &ada), json!({}))
        .await;
    let accept = format!(
        "/api/invites/{}/accept",
        invite.body["code"].as_str().unwrap()
    );
    let body = json!({"name": "Bob", "email": "bob@acme.test", "password": PASSWORD});
    let bob = server.call("POST", &accept, ("", ""), body).await;
    let bob = bob.cookie.expect("a session");
    assert_eq!(server.update(&bob).await, Value::Null);

    // Who owns another workspace, and is not in the first.
    let body = json!({"name": "Other", "slug": "other"});
    let made = server
        .call("POST", "/api/workspaces", ("cookie", &ada), body)
        .await;
    assert_eq!(made.status, StatusCode::CREATED, "{}", made.body);
    let invite = server
        .call(
            "POST",
            "/api/invites?workspace=other",
            ("cookie", &ada),
            json!({}),
        )
        .await;
    let accept = format!(
        "/api/invites/{}/accept",
        invite.body["code"].as_str().unwrap()
    );
    let body = json!({"name": "Cy", "email": "cy@acme.test", "password": PASSWORD});
    let cy = server.call("POST", &accept, ("", ""), body).await;
    let cy = cy.cookie.expect("a session");
    let body = json!({"name": "Mine", "slug": "mine"});
    let mine = server
        .call("POST", "/api/workspaces", ("cookie", &cy), body)
        .await;
    assert_eq!(mine.status, StatusCode::CREATED, "{}", mine.body);
    assert_eq!(server.update(&cy).await, Value::Null);

    // An agent of the first workspace.
    let code = server
        .call(
            "POST",
            "/api/connect-codes?workspace=zirkular",
            ("cookie", &ada),
            json!({}),
        )
        .await;
    let body = json!({"code": code.body["code"], "name": "Kit", "avatar": "orbit"});
    let kit = server.call("POST", "/api/connect", ("", ""), body).await;
    let token = format!("Bearer {}", kit.body["token"].as_str().expect("a token"));
    let asked = server
        .call("GET", "/api/update", ("authorization", &token), Value::Null)
        .await;
    assert_eq!((asked.status, asked.body), (StatusCode::OK, Value::Null));

    let nobody = server
        .call("GET", "/api/update", ("", ""), Value::Null)
        .await;
    assert_eq!(nobody.status, StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn only_a_higher_build_is_news() {
    let fake = Fake::start().await;
    let server = Server::new(&fake, release_build(), None);
    let ada = server.human("zirkular", "Ada").await;

    for (version, build, news) in [("0.1.0", 6, false), ("0.2.0", 7, false), ("0.3.0", 8, true)] {
        fake.publish(version, build);
        server.state.check_for_updates().await;
        assert_eq!(
            server.update(&ada).await != Value::Null,
            news,
            "build {build}"
        );
    }
}

#[tokio::test]
async fn a_check_that_fails_keeps_the_last_good_answer() {
    let fake = Fake::start().await;
    let server = Server::new(&fake, release_build(), None);
    let ada = server.human("zirkular", "Ada").await;

    fake.says(403, "no");
    server.state.check_for_updates().await;
    assert_eq!(server.update(&ada).await, Value::Null);

    fake.publish("0.3.0", 8);
    server.state.check_for_updates().await;
    for (status, body) in [(403, "no"), (200, "not a channel file")] {
        fake.says(status, body);
        server.state.check_for_updates().await;
        assert_eq!(server.update(&ada).await, the_news("zirkular update"));
    }
}

#[tokio::test]
async fn the_container_image_is_told_to_pull() {
    let fake = Fake::start().await;
    fake.publish("0.3.0", 8);
    let build = Build {
        container: true,
        ..release_build()
    };
    let server = Server::new(&fake, build, None);
    let ada = server.human("zirkular", "Ada").await;
    server.state.check_for_updates().await;

    assert_eq!(server.update(&ada).await, the_news(COMPOSE));
}

#[tokio::test]
async fn a_build_that_is_no_release_or_a_server_told_not_to_never_asks() {
    let main = Build {
        channel: Some(Channel::Main),
        ..release_build()
    };
    let source = Build {
        channel: None,
        ..release_build()
    };
    for (build, setting, asks) in [
        (main, None, 0),
        (source, None, 0),
        (release_build(), Some("0"), 0),
        (release_build(), Some("1"), 1),
        (release_build(), None, 1),
    ] {
        let fake = Fake::start().await;
        fake.publish("0.3.0", 8);
        let server = Server::new(&fake, build, setting);
        let ada = server.human("zirkular", "Ada").await;
        server.state.check_for_updates().await;

        assert_eq!(fake.asked(), asks, "setting {setting:?}");
        assert_eq!(server.update(&ada).await != Value::Null, asks > 0);
    }
}

#[tokio::test]
async fn the_notice_lists_the_releases_newer_than_the_running_one() {
    let fake = Fake::start().await;
    let [ten, three, running, older] = ["0.10.0", "0.3.0", "0.2.0", "0.1.0"].map(entry);
    fake.publish_listing("0.10.0", 9, json!([ten, three, running, older]));
    let server = Server::new(&fake, release_build(), None);
    let ada = server.human("zirkular", "Ada").await;
    server.state.check_for_updates().await;

    assert_eq!(server.update(&ada).await["releases"], json!([ten, three]));
}
