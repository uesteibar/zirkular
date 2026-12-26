//! HTTP behaviour of workspaces: who gets in, what each member reads, and
//! which workspace a call means.

use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply_to;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

const PASSWORD: &str = "correct horse";
/// How long a stream with nothing more to say is listened to.
const QUIET: Duration = Duration::from_millis(200);

#[derive(Clone)]
enum Credential {
    None,
    Bearer(String),
    Cookie(String),
}

#[derive(Clone)]
struct Client {
    store: Arc<SqliteStore>,
    credential: Credential,
    /// Whether the operator lets anyone sign up.
    open_signup: bool,
}

impl Client {
    fn with(&self, credential: Credential) -> Client {
        Client {
            store: self.store.clone(),
            credential,
            open_signup: self.open_signup,
        }
    }

    fn visitor(&self) -> Client {
        self.with(Credential::None)
    }

    async fn send(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> axum::response::Response {
        let mut req = Request::builder().method(method).uri(path);
        req = match &self.credential {
            Credential::None => req,
            Credential::Bearer(t) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Credential::Cookie(s) => req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}")),
        };
        let body = match body {
            Some(b) => {
                req = req.header(header::CONTENT_TYPE, "application/json");
                Body::from(b.to_string())
            }
            None => Body::empty(),
        };
        let state = AppState::new(self.store.clone()).with_open_signup(self.open_signup);
        router_with(state)
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap()
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let res = self.send(method, path, body).await;
        let status = res.status();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        (
            status,
            serde_json::from_slice(&bytes).unwrap_or(Value::Null),
        )
    }

    /// The body of a read that works.
    async fn read(&self, path: &str) -> Value {
        let (status, body) = self.call("GET", path, None).await;
        assert_eq!(status, StatusCode::OK, "GET {path}: {body}");
        body
    }

    /// The body of a write that makes something.
    async fn make(&self, path: &str, body: Value) -> Value {
        let (status, answer) = self.call("POST", path, Some(body)).await;
        assert_eq!(status, StatusCode::CREATED, "POST {path}: {answer}");
        answer
    }

    async fn id(&self) -> String {
        text(&self.read("/api/me").await["id"])
    }

    /// What the stream carries until it goes quiet.
    async fn stream(&self, path: &str) -> Vec<Value> {
        let res = self.send("GET", path, None).await;
        assert_eq!(res.status(), StatusCode::OK, "{path}");
        let mut body = res.into_body();
        let mut events = vec![];
        while let Ok(Some(Ok(frame))) = tokio::time::timeout(QUIET, body.frame()).await {
            let bytes = frame.into_data().unwrap();
            events.extend(
                std::str::from_utf8(&bytes)
                    .unwrap()
                    .lines()
                    .filter_map(|line| line.strip_prefix("data: "))
                    .map(|data| serde_json::from_str::<Value>(data).unwrap()),
            );
        }
        events
    }

    /// A new human the operator puts in `workspace` and in no other.
    async fn member(&self, workspace: &str, name: &str) -> Client {
        let email = format!("{}@example.com", name.to_lowercase());
        let join = Command::JoinHuman {
            name: name.into(),
            email: email.clone(),
            role: None,
            password_hash: auth::hash_password(PASSWORD).unwrap(),
        };
        apply_to(&*self.store, &Actor::System, Some(workspace), join).unwrap();
        self.login(&email).await
    }

    async fn login(&self, email: &str) -> Client {
        let body = json!({"email": email, "password": PASSWORD});
        let res = self.visitor().send("POST", "/api/login", Some(body)).await;
        self.with(session(&res))
    }

    /// A new human, through an invite to `workspace`: it is not their only one.
    async fn invite(&self, workspace: &str, name: &str) -> Client {
        let made = self
            .make(&format!("/api/invites?workspace={workspace}"), json!({}))
            .await;
        let res = self
            .visitor()
            .send(
                "POST",
                &format!("/api/invites/{}/accept", text(&made["code"])),
                Some(json!({
                    "name": name,
                    "email": format!("{}@example.com", name.to_lowercase()),
                    "password": PASSWORD,
                })),
            )
            .await;
        assert_eq!(res.status(), StatusCode::CREATED);
        self.with(session(&res))
    }

    async fn connect_code(&self, workspace: &str) -> Value {
        self.make(
            &format!("/api/connect-codes?workspace={workspace}"),
            json!({}),
        )
        .await["code"]
            .clone()
    }

    /// A new agent, through a connect code of `workspace`.
    async fn connect(&self, workspace: &str, name: &str) -> Client {
        let code = self.connect_code(workspace).await;
        let made = self
            .visitor()
            .make(
                "/api/connect",
                json!({"code": code, "name": name, "avatar": "orbit"}),
            )
            .await;
        self.with(Credential::Bearer(text(&made["token"])))
    }
}

/// The session an answer starts.
fn session(res: &axum::response::Response) -> Credential {
    let cookie = res.headers()[header::SET_COOKIE].to_str().unwrap();
    let (_, secret) = cookie.split(';').next().unwrap().split_once('=').unwrap();
    Credential::Cookie(secret.into())
}

fn text(value: &Value) -> String {
    value
        .as_str()
        .unwrap_or_else(|| panic!("no text: {value}"))
        .to_string()
}

/// One field of every element, sorted.
fn all(list: &Value, field: &str) -> Vec<String> {
    let mut found: Vec<String> = (list.as_array().unwrap().iter())
        .map(|item| text(&item[field]))
        .collect();
    found.sort();
    found
}

/// The first human of an instance, who owns its first workspace.
async fn ada() -> Client {
    let nobody = Client {
        store: Arc::new(SqliteStore::open_in_memory().unwrap()),
        credential: Credential::None,
        open_signup: false,
    };
    nobody.member("zirkular", "Ada").await
}

/// Two workspaces of Ada's, each with a project, a label and an issue. Bob is
/// only in `home`, Zed only in `zirkular`, and Kit the agent in both.
struct World {
    ada: Client,
    bob: Client,
    zed: Client,
    kit: Client,
}

const WHICH: &str = "You are in 2 workspaces, so say which one: add workspace. \
                     Yours: zirkular (Zirkular), home (Home).";

async fn world() -> World {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    let bob = ada.member("home", "Bob").await;
    let zed = ada.connect("zirkular", "Zed").await;
    let kit = ada.connect("zirkular", "Kit").await;
    let code = ada.connect_code("home").await;
    kit.make("/api/connect", json!({"code": code})).await;
    for (workspace, key, label) in [("zirkular", "ZIR", "infra"), ("home", "HOM", "chores")] {
        ada.make(
            &format!("/api/projects?workspace={workspace}"),
            json!({"key": key, "name": format!("Project {key}")}),
        )
        .await;
        ada.make(
            &format!("/api/labels?workspace={workspace}"),
            json!({"name": label}),
        )
        .await;
        ada.make(
            &format!("/api/issues?workspace={workspace}"),
            json!({"project": key, "title": format!("In {workspace}"), "labels": [label]}),
        )
        .await;
    }
    World { ada, bob, zed, kit }
}

/// What an owner of both does to take a project from `zirkular` to `to`.
async fn transfer(client: &Client, project: &str, to: &str) -> (StatusCode, Value) {
    let path = format!("/api/projects/{project}/transfer?workspace=zirkular");
    client.call("POST", &path, Some(json!({"to": to}))).await
}

// ---- workspaces and who runs them ----

#[tokio::test]
async fn whoever_makes_a_workspace_owns_it_and_has_a_personal_project_in_it() {
    let ada = ada().await;
    let made = ada
        .make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    assert_eq!(made["workspace"]["role"], "owner");
    let mine = ada.read("/api/workspaces").await;
    assert_eq!(all(&mine, "slug"), ["home", "zirkular"]);
    assert_eq!(all(&mine, "role"), ["owner", "owner"]);
    assert_eq!(ada.read("/api/me").await["workspaces"], mine);
    let projects = ada.read("/api/projects").await;
    assert_eq!(all(&projects, "workspace"), ["home", "zirkular"]);
    assert_eq!(all(&projects, "owner_id"), [ada.id().await, ada.id().await]);
}

#[tokio::test]
async fn signing_in_answers_with_the_workspaces_as_me_does() {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    let body = json!({"email": "ada@example.com", "password": PASSWORD});
    let (status, answer) = ada.visitor().call("POST", "/api/login", Some(body)).await;
    assert_eq!(status, StatusCode::OK, "{answer}");
    assert_eq!(all(&answer["workspaces"], "slug"), ["home", "zirkular"]);
    assert_eq!(answer, ada.read("/api/me").await);
}

#[tokio::test]
async fn an_accepted_invite_says_where_to_land_and_lists_the_persons_own_workspace_too() {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    let accept = |code: &Value| format!("/api/invites/{}/accept", text(code));
    let invite = ada.make("/api/invites?workspace=home", json!({})).await;
    let new = json!({"name": "Bob Ray", "email": "bob@example.com", "password": PASSWORD});
    let bob = ada.visitor().make(&accept(&invite["code"]), new).await;

    assert_eq!(bob["name"], "Bob Ray");
    assert_eq!(bob["workspace"], "home");
    let mine = (bob["workspaces"].as_array().unwrap().iter())
        .map(|w| (text(&w["slug"]), text(&w["name"]), text(&w["role"])))
        .collect::<Vec<_>>();
    let row = |slug: &str, name: &str, role: &str| (slug.into(), name.into(), role.into());
    assert_eq!(
        mine,
        [
            row("home", "Home", "member"),
            row("bob-ray", "Bob Ray", "owner")
        ]
    );

    // Someone with an account lands there too, and gets no other.
    let eve = ada.invite("zirkular", "Eve").await;
    let invite = ada.make("/api/invites?workspace=home", json!({})).await;
    let (status, joined) = eve.call("POST", &accept(&invite["code"]), None).await;
    assert_eq!(status, StatusCode::CREATED, "{joined}");
    assert_eq!(joined["workspace"], "home");
    assert_eq!(
        all(&joined["workspaces"], "slug"),
        ["eve", "home", "zirkular"]
    );
}

#[tokio::test]
async fn a_slug_the_app_uses_for_its_own_addresses_is_refused_and_skipped() {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    for slug in ["login", "connect"] {
        let calls = [
            (
                "POST",
                "/api/workspaces",
                json!({"name": "In", "slug": slug}),
            ),
            ("PATCH", "/api/workspaces/home", json!({"slug": slug})),
        ];
        for (method, path, body) in calls {
            let (status, refused) = ada.call(method, path, Some(body)).await;
            assert_eq!(status, StatusCode::BAD_REQUEST, "{method}: {refused}");
            assert_eq!(
                refused["error"]["message"],
                format!("the slug {slug} is reserved by the app: choose another")
            );
        }
    }
    assert_eq!(
        all(&ada.read("/api/workspaces").await, "slug"),
        ["home", "zirkular"]
    );

    // A person called like one gets the next free slug.
    let login = ada.invite("zirkular", "Login").await;
    assert_eq!(
        all(&login.read("/api/workspaces").await, "slug"),
        ["login-2", "zirkular"]
    );
}

#[tokio::test]
async fn an_invite_names_its_workspace_while_it_is_valid() {
    let ada = ada().await;
    ada.make(
        "/api/workspaces",
        json!({"name": "Ada's Home", "slug": "home"}),
    )
    .await;
    let invite = ada.make("/api/invites?workspace=home", json!({})).await;
    let path = format!("/api/invites/{}", text(&invite["code"]));

    let seen = ada.visitor().read(&path).await;
    assert_eq!(seen["valid"], true);
    assert_eq!(
        seen["workspace"],
        json!({"slug": "home", "name": "Ada's Home"})
    );

    let new = json!({"name": "Bob Ray", "email": "bob@example.com", "password": PASSWORD});
    ada.visitor().make(&format!("{path}/accept"), new).await;
    for spent in [path, "/api/invites/nonsense".into()] {
        let seen = ada.visitor().read(&spent).await;
        assert_eq!(seen["valid"], false);
        assert_eq!(seen.get("workspace"), None, "{seen}");
    }
}

// ---- what waits in each workspace ----

/// The kinds of events that can change the counts of `GET /api/me/workspaces`:
/// what the apps read it again on.
const CUES: [&str; 18] = [
    "comment.created",
    "issue.text_settled",
    "issue.deleted",
    "issue.restored",
    "inbox.marked",
    "request.created",
    "request.answered",
    "request.resolved",
    "request.reopened",
    "project.deleted",
    "project.restored",
    "project.transferred",
    "workspace.updated",
    "workspace.member_added",
    "workspace.role_changed",
    "workspace.member_removed",
    "workspace.deleted",
    "workspace.restored",
];

/// `(slug, unread, pending)` of each workspace of the reader.
async fn waiting(client: &Client, path: &str) -> Vec<(String, i64, i64)> {
    let count = |w: &Value, field: &str| w[field].as_i64().unwrap();
    let mine = client.read(path).await;
    (mine.as_array().unwrap().iter())
        .map(|w| (text(&w["slug"]), count(w, "unread"), count(w, "pending")))
        .collect()
}

#[tokio::test]
async fn each_workspace_says_what_waits_there_and_the_stream_says_when_to_ask_again() {
    let World { ada, bob, zed, kit } = world().await;
    assert_eq!(
        ada.read("/api/me/workspaces").await,
        json!([
            {"slug": "zirkular", "name": "Zirkular", "role": "owner", "unread": 0, "pending": 0},
            {"slug": "home", "name": "Home", "role": "owner", "unread": 0, "pending": 0},
        ])
    );

    let me = ada.id().await;
    let hi = || Some(json!({"body": format!("Hi @{{{me}}}")}));
    let ask = || json!({"to": me, "title": "Ship?", "blocks": [{"type": "approval", "id": "ok"}]});
    let comments = "/api/issues/HOM-1/comments";
    zed.make("/api/issues/ZIR-1/comments", hi().unwrap()).await;
    zed.make("/api/issues/ZIR-1/requests", ask()).await;
    let start = ada.stream("/api/sync").await;
    let mut home = Home {
        reader: &ada,
        elsewhere: ("zirkular".into(), 1, 1),
        seen: start.last().unwrap()["seq"].as_i64().unwrap(),
    };

    let requests = "/api/issues/HOM-1/requests?workspace=home";
    let asked = home.after(&kit, "POST", requests, Some(ask()), 0, 1).await;
    home.after(&bob, "POST", comments, hi(), 1, 1).await;
    // Two comments on one issue are one row.
    home.after(&bob, "POST", comments, hi(), 1, 1).await;
    home.after(&bob, "DELETE", "/api/issues/HOM-1", None, 0, 0)
        .await;
    home.after(&bob, "POST", "/api/issues/HOM-1/restore", None, 1, 1)
        .await;
    let marks = "/api/me/inbox/marks?workspace=home";
    let mark = json!({"issue_key": "HOM-1", "read_through": home.seen, "archived_through": 0});
    let read = Some(json!({"marks": [mark]}));
    home.after(&ada, "POST", marks, read, 0, 1).await;
    let answer = format!("/api/requests/{}/answer", text(&asked["request"]["id"]));
    let yes = Some(json!({"values": {"ok": {"type": "approval", "approved": true}}}));
    home.after(&ada, "POST", &answer, yes, 0, 0).await;
}

/// The workspace `home` as someone with another one open follows it.
struct Home<'a> {
    reader: &'a Client,
    /// What waits in the other one, which nothing here changes.
    elsewhere: (String, i64, i64),
    /// The seq of the last event read from the stream.
    seen: i64,
}

impl Home<'_> {
    /// `by` writes something in `home`: what waits there after it, and an event
    /// of the stream that says to look, which the other workspace's has not.
    async fn after(
        &mut self,
        by: &Client,
        method: &str,
        path: &str,
        body: Option<Value>,
        unread: i64,
        pending: i64,
    ) -> Value {
        let (status, answer) = by.call(method, path, body).await;
        assert!(status.is_success(), "{method} {path}: {answer}");
        assert_eq!(
            waiting(self.reader, "/api/me/workspaces").await,
            [self.elsewhere.clone(), ("home".into(), unread, pending)],
            "after {method} {path}"
        );
        let stream = format!("/api/sync?after={}", self.seen);
        let since = self.reader.stream(&stream).await;
        let cue = |e: &Value| e["workspace"] == "home" && CUES.contains(&&*text(&e["kind"]));
        assert!(since.iter().any(cue), "after {method} {path}: {since:?}");
        let narrowed = format!("{stream}&workspace=zirkular");
        assert!(self.reader.stream(&narrowed).await.is_empty(), "{narrowed}");
        self.seen = since.last().unwrap()["seq"].as_i64().unwrap();
        answer
    }
}

#[tokio::test]
async fn the_counts_are_of_every_workspace_and_for_humans() {
    let World { ada, bob, kit, .. } = world().await;
    let all_of_it = waiting(&ada, "/api/me/workspaces").await;
    assert_eq!(
        waiting(&ada, "/api/me/workspaces?workspace=home").await,
        all_of_it
    );
    assert_eq!(
        waiting(&bob, "/api/me/workspaces").await,
        [("home".to_string(), 0, 0)]
    );
    let (status, body) = kit.call("GET", "/api/me/workspaces", None).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(body["error"]["code"], "human_only");
}

// ---- open signup ----

fn newcomer(name: &str, email: &str, password: &str) -> Option<Value> {
    Some(json!({"name": name, "email": email, "password": password}))
}

#[tokio::test]
async fn nobody_signs_up_until_the_operator_opens_it() {
    let visitor = ada().await.visitor();
    assert_eq!(
        visitor.read("/api/signup").await,
        json!({"open": false}),
        "asked without an account"
    );
    let cy = newcomer("Cy Park", "cy@example.com", PASSWORD);
    let (status, body) = visitor.call("POST", "/api/signup", cy).await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    assert_eq!(
        body["error"]["message"],
        "sign-up is closed on this server: ask a person who is in for an invite link, or ask \
         whoever runs it to set ZIRKULAR_OPEN_SIGNUP=1"
    );
    assert_eq!(visitor.store.members().unwrap().len(), 1);
}

#[tokio::test]
async fn whoever_signs_up_is_signed_in_to_a_workspace_of_their_own_and_sees_no_other() {
    let visitor = Client {
        open_signup: true,
        ..world().await.ada.visitor()
    };
    assert_eq!(visitor.read("/api/signup").await, json!({"open": true}));

    let cy = newcomer("Cy Park", " Cy@Example.com ", PASSWORD);
    let res = visitor.send("POST", "/api/signup", cy).await;
    assert_eq!(res.status(), StatusCode::CREATED);
    let cy = visitor.with(session(&res));
    let landed = res.into_body().collect().await.unwrap().to_bytes();
    let landed: Value = serde_json::from_slice(&landed).unwrap();

    assert_eq!(landed["email"], "cy@example.com");
    assert_eq!(landed["workspace"], "cy-park");
    let me = cy.read("/api/me").await;
    assert_eq!(landed["workspaces"], me["workspaces"]);
    assert_eq!(all(&me["workspaces"], "slug"), ["cy-park"]);
    assert_eq!(all(&me["workspaces"], "role"), ["owner"]);
    let projects = cy.read("/api/projects").await;
    assert_eq!(all(&projects, "owner_id"), [text(&me["id"])]);
    assert_eq!(all(&cy.read("/api/members").await, "name"), ["Cy Park"]);
    visitor.login("cy@example.com").await;
}

#[tokio::test]
async fn a_sign_up_that_is_not_right_makes_no_account() {
    let visitor = Client {
        open_signup: true,
        ..ada().await.visitor()
    };
    for (body, status, message) in [
        (
            newcomer("Cy", "cy@example.com", "short"),
            StatusCode::BAD_REQUEST,
            "password must have at least 8 characters",
        ),
        (
            newcomer("Cy", "cy at example", PASSWORD),
            StatusCode::BAD_REQUEST,
            "email is not valid",
        ),
        (
            newcomer("Ada Two", "ADA@example.com", PASSWORD),
            StatusCode::CONFLICT,
            "a member with this email already exists",
        ),
    ] {
        let (was, answer) = visitor.call("POST", "/api/signup", body).await;
        assert_eq!(
            (was, &answer["error"]["message"]),
            (status, &json!(message))
        );
    }
    assert_eq!(visitor.store.members().unwrap().len(), 1);
    assert_eq!(visitor.store.workspaces().unwrap().len(), 1);
}

#[tokio::test]
async fn an_owner_renames_a_workspace_changes_a_role_and_removes_a_member() {
    let World { ada, bob, kit, .. } = world().await;
    let (status, body) = ada
        .call(
            "PATCH",
            "/api/workspaces/home",
            Some(json!({"name": "House", "slug": "house"})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["workspace"]["slug"], "house");
    assert_eq!(body["workspace"]["name"], "House");

    let role = format!("/api/workspaces/house/members/{}", bob.id().await);
    let (status, body) = ada
        .call("PATCH", &role, Some(json!({"role": "owner"})))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(bob.read("/api/workspaces").await[0]["role"], "owner");

    let agent = format!("/api/workspaces/house/members/{}", kit.id().await);
    let (status, body) = bob.call("DELETE", &agent, None).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        all(&kit.read("/api/workspaces").await, "slug"),
        ["zirkular"]
    );
}

#[tokio::test]
async fn only_an_owner_runs_a_workspace_and_only_a_human_makes_one() {
    let World { ada, bob, kit, .. } = world().await;
    let ada_there = format!("/api/workspaces/home/members/{}", ada.id().await);
    let calls = [
        ("PATCH", "/api/workspaces/home", Some(json!({"name": "X"}))),
        ("PATCH", ada_there.as_str(), Some(json!({"role": "member"}))),
        ("DELETE", ada_there.as_str(), None),
    ];
    for (method, path, body) in calls {
        for client in [&bob, &kit] {
            let (status, answer) = client.call(method, path, body.clone()).await;
            assert_eq!(status, StatusCode::FORBIDDEN, "{method} {path}: {answer}");
        }
    }
    let (status, _) = kit
        .call(
            "POST",
            "/api/workspaces",
            Some(json!({"name": "Mine", "slug": "mine"})),
        )
        .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

const PNG_URI: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
const WEBP_URI: &str = "data:image/webp;base64,UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==";

async fn picture(client: &Client, slug: &str, to: Value) -> (StatusCode, Value) {
    let path = format!("/api/workspaces/{slug}");
    client
        .call("PATCH", &path, Some(json!({"avatar_image": to})))
        .await
}

/// The picture `GET /api/workspaces` says a workspace has.
async fn pictured(client: &Client, slug: &str) -> Value {
    let all = client.read("/api/workspaces").await;
    let found = all.as_array().unwrap().iter().find(|w| w["slug"] == slug);
    found.unwrap()["avatar_image"].clone()
}

#[tokio::test]
async fn an_owner_sets_replaces_and_removes_the_workspace_picture() {
    let World { ada, bob, .. } = world().await;
    assert_eq!(pictured(&ada, "home").await, Value::Null);

    for to in [PNG_URI, WEBP_URI] {
        let (status, body) = picture(&ada, "home", json!(to)).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert_eq!(body["workspace"]["avatar_image"], to);
        assert_eq!(
            kinds(body["events"].as_array().unwrap()),
            ["workspace.updated"]
        );
        assert_eq!(
            body["events"][0]["payload"]["avatar_image"],
            json!({"to": to})
        );
    }
    // Every member reads it, in the list and in the replica's snapshot.
    assert_eq!(pictured(&bob, "home").await, WEBP_URI);
    let snapshot = bob.read("/api/snapshot").await;
    assert_eq!(snapshot["workspaces"][0]["avatar_image"], WEBP_URI);
    assert_eq!(
        bob.read("/api/me").await["workspaces"][0]["avatar_image"],
        WEBP_URI
    );
    assert_eq!(pictured(&ada, "zirkular").await, Value::Null);

    // A patch that leaves the picture out keeps it.
    let rename = Some(json!({"name": "House"}));
    let (_, body) = ada.call("PATCH", "/api/workspaces/home", rename).await;
    assert_eq!(body["workspace"]["avatar_image"], WEBP_URI);
    assert!(
        body["events"][0]["payload"].get("avatar_image").is_none(),
        "{body}"
    );

    let (status, body) = picture(&ada, "home", Value::Null).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["workspace"].get("avatar_image").is_none(), "{body}");
    assert_eq!(
        body["events"][0]["payload"]["avatar_image"],
        json!({"to": ""})
    );
    assert_eq!(pictured(&bob, "home").await, Value::Null);
}

#[tokio::test]
async fn setting_the_picture_a_workspace_has_writes_nothing() {
    let World { ada, .. } = world().await;
    for to in [Value::Null, json!(PNG_URI)] {
        picture(&ada, "home", to.clone()).await;
        let (status, body) = picture(&ada, "home", to).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert_eq!(body["events"], json!([]));
    }
}

#[tokio::test]
async fn only_a_human_owner_changes_the_workspace_picture() {
    let World { ada, bob, kit, .. } = world().await;
    picture(&ada, "home", json!(PNG_URI)).await;
    for client in [&bob, &kit] {
        for to in [json!(WEBP_URI), Value::Null] {
            let (status, body) = picture(client, "home", to).await;
            assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
        }
    }
    assert_eq!(pictured(&ada, "home").await, PNG_URI);
}

#[tokio::test]
async fn a_workspace_picture_must_be_a_small_raster_image() {
    let World { ada, .. } = world().await;
    let over = format!("data:image/png;base64,{}", "A".repeat(60 * 1024));
    for (to, says) in [
        ("data:image/svg+xml;base64,PHN2Zy8+", "not SVG"),
        (over.as_str(), "too large"),
    ] {
        let (status, body) = picture(&ada, "home", json!(to)).await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");
        assert!(text(&body["error"]["message"]).contains(says), "{body}");
    }
    assert_eq!(pictured(&ada, "home").await, Value::Null);
}

#[tokio::test]
async fn a_restored_workspace_keeps_its_picture() {
    let world = world().await;
    cabin(&world).await;
    let World { ada, .. } = &world;
    picture(ada, "cabin", json!(PNG_URI)).await;
    let (status, body) = ada.call("DELETE", "/api/workspaces/cabin", None).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    let restored = ada.make("/api/workspaces/cabin/restore", Value::Null).await;
    assert_eq!(restored["workspace"]["avatar_image"], PNG_URI);
}

#[tokio::test]
async fn an_agent_feed_and_the_waiting_counts_carry_no_picture() {
    let World { ada, kit, .. } = world().await;
    picture(&ada, "home", json!(PNG_URI)).await;
    let told = kit.read("/api/me/events").await;
    assert!(!told.to_string().contains("avatar_image"), "{told}");
    assert!(!told.to_string().contains(PNG_URI), "{told}");
    // The waiting counts are not the place for it.
    let counts = ada.read("/api/me/workspaces").await;
    assert!(!counts.to_string().contains("avatar_image"), "{counts}");
}

/// A third workspace of Ada's, with Bob and Kit in it and nothing shared.
async fn cabin(World { ada, bob, kit, .. }: &World) {
    ada.make("/api/workspaces", json!({"name": "Cabin", "slug": "cabin"}))
        .await;
    let invite = ada.make("/api/invites?workspace=cabin", json!({})).await;
    let accept = format!("/api/invites/{}/accept", text(&invite["code"]));
    let (status, joined) = bob.call("POST", &accept, None).await;
    assert_eq!(status, StatusCode::CREATED, "{joined}");
    let code = ada.connect_code("cabin").await;
    kit.make("/api/connect", json!({"code": code})).await;
}

/// The kinds of what a stream or a feed carries.
fn kinds(events: &[Value]) -> Vec<String> {
    events.iter().map(|e| text(&e["kind"])).collect()
}

#[tokio::test]
async fn a_deleted_workspace_is_gone_for_everyone_until_an_owner_restores_it() {
    let world = world().await;
    cabin(&world).await;
    let World { ada, bob, zed, kit } = &world;
    let (cabin, undo) = ("/api/workspaces/cabin", "/api/workspaces/cabin/restore");
    let own = bob.read("/api/projects?workspace=cabin").await[0]["key"].clone();
    bob.make(
        "/api/issues?workspace=cabin",
        json!({"project": own, "title": "Chop wood"}),
    )
    .await;
    let mut before = bob.read("/api/snapshot").await;
    let seen = before["seq"].as_i64().unwrap();

    for (client, status) in [
        (bob, StatusCode::FORBIDDEN),
        (kit, StatusCode::FORBIDDEN),
        (zed, StatusCode::NOT_FOUND),
    ] {
        assert_eq!(client.call("DELETE", cabin, None).await.0, status);
    }
    let (status, body) = ada.call("DELETE", cabin, None).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");

    for client in [ada, bob, kit] {
        let named = client
            .call("GET", "/api/issues?workspace=cabin", None)
            .await;
        assert_eq!(named.0, StatusCode::NOT_FOUND, "{}", named.1);
        let events = client.stream(&format!("/api/sync?after={seen}")).await;
        assert_eq!(kinds(&events), ["workspace.deleted"]);
        assert_eq!(events[0]["workspace"], "cabin");
        assert!(CUES.contains(&&*text(&events[0]["kind"])));
    }
    let slugs = |waiting: Vec<(String, i64, i64)>| -> Vec<String> {
        waiting.into_iter().map(|(slug, ..)| slug).collect()
    };
    assert_eq!(slugs(waiting(bob, "/api/me/workspaces").await), ["home"]);
    let told = kit.read(&format!("/api/me/events?after={seen}")).await;
    assert_eq!(
        kinds(told["events"].as_array().unwrap()),
        ["workspace.deleted"]
    );
    let elsewhere = format!("/api/sync?after={seen}&workspace=zirkular");
    assert!(zed.stream(&elsewhere).await.is_empty());
    assert!(ada.stream(&elsewhere).await.is_empty());
    let again = json!({"name": "Cabin", "slug": "cabin"});
    let (status, body) = ada.call("POST", "/api/workspaces", Some(again)).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");

    for (client, status) in [
        (bob, StatusCode::FORBIDDEN),
        (kit, StatusCode::FORBIDDEN),
        (zed, StatusCode::FORBIDDEN),
    ] {
        assert_eq!(client.call("POST", undo, None).await.0, status);
    }
    let restored = ada.make(undo, Value::Null).await;
    assert_eq!(restored["workspace"]["slug"], "cabin");
    assert_eq!(restored["workspace"]["role"], "owner");
    assert_eq!(
        kinds(restored["events"].as_array().unwrap()),
        ["workspace.restored"]
    );

    let mut after = bob.read("/api/snapshot").await;
    before["seq"] = Value::Null;
    let back = after["seq"].take().as_i64().unwrap();
    assert_eq!(after, before);
    let events = bob.stream(&format!("/api/sync?after={}", back - 1)).await;
    assert_eq!(kinds(&events), ["workspace.restored"]);
    let told = kit
        .read(&format!("/api/me/events?after={}", back - 1))
        .await;
    assert_eq!(
        kinds(told["events"].as_array().unwrap()),
        ["workspace.restored"]
    );
}

#[tokio::test]
async fn todays_revoke_route_removes_from_the_workspace_it_names() {
    let World { ada, kit, .. } = world().await;
    let revoke = format!("/api/members/{}/revoke", kit.id().await);
    let (status, body) = ada.call("POST", &revoke, None).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["error"]["message"], WHICH);
    let (status, _) = ada
        .call("POST", &format!("{revoke}?workspace=home"), None)
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        all(&kit.read("/api/workspaces").await, "slug"),
        ["zirkular"]
    );
}

// ---- getting in ----

#[tokio::test]
async fn an_agent_comes_in_to_a_second_workspace_with_the_token_it_has() {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    let kit = ada.connect("zirkular", "Kit").await;
    let id = kit.id().await;
    let code = ada.connect_code("home").await;
    let joined = kit.make("/api/connect", json!({"code": code})).await;
    assert_eq!(joined["member"]["id"], json!(id));
    assert_eq!(joined["workspace"]["slug"], "home");
    assert_eq!(joined["token"], Value::Null);
    assert_eq!(
        all(&kit.read("/api/workspaces").await, "slug"),
        ["home", "zirkular"]
    );
    assert_eq!(
        kit.read("/api/projects").await,
        json!([]),
        "no personal project in either"
    );

    let spare = ada.connect_code("home").await;
    let (status, body) = kit
        .call("POST", "/api/connect", Some(json!({"code": spare})))
        .await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    ada.visitor()
        .make(
            "/api/connect",
            json!({"code": spare, "name": "New", "avatar": "grid"}),
        )
        .await;
}

#[tokio::test]
async fn a_signed_in_human_accepts_an_invite_without_a_body() {
    let World { ada, bob, .. } = world().await;
    let id = bob.id().await;
    let made = ada.make("/api/invites?workspace=zirkular", json!({})).await;
    let accept = format!("/api/invites/{}/accept", text(&made["code"]));
    let (status, _) = ada.visitor().call("POST", &accept, None).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "nobody to let in");
    let (status, body) = bob.call("POST", &accept, None).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["id"], json!(id));
    assert_eq!(
        all(&bob.read("/api/workspaces").await, "slug"),
        ["home", "zirkular"]
    );
}

// ---- what each member reads ----

#[tokio::test]
async fn a_member_reads_only_what_their_workspaces_hold() {
    let World { bob, zed, .. } = world().await;
    // Bob, a human, sees their personal project too; Zed, an agent, has none.
    for (client, workspace, key, label, people, projects) in [
        (&bob, "home", "HOM", "chores", ["Ada", "Bob", "Kit"], 2),
        (&zed, "zirkular", "ZIR", "infra", ["Ada", "Kit", "Zed"], 1),
    ] {
        assert_eq!(all(&client.read("/api/members").await, "name"), people);
        assert_eq!(
            client.read("/api/labels").await,
            json!([{"name": label, "workspace": workspace}])
        );
        let issue = format!("{key}-1");
        assert_eq!(
            all(&client.read("/api/issues").await, "key"),
            std::slice::from_ref(&issue)
        );
        let snapshot = client.read("/api/snapshot").await;
        assert_eq!(all(&snapshot["members"], "name"), people);
        assert_eq!(snapshot["labels"], json!([label]));
        assert_eq!(all(&snapshot["issues"], "key"), [issue]);
        for project in [&client.read("/api/projects").await, &snapshot["projects"]] {
            assert_eq!(all(project, "workspace"), vec![workspace; projects]);
        }
    }
}

#[tokio::test]
async fn neither_the_feed_nor_the_stream_carries_another_workspace() {
    let World { bob, zed, .. } = world().await;
    for (client, theirs, other) in [(&bob, "HOM-1", "ZIR"), (&zed, "ZIR-1", "HOM")] {
        let streamed = client.stream("/api/sync?after=0").await;
        let fed = client.read("/api/me/events?limit=500").await["events"].clone();
        for events in [&json!(streamed), &fed] {
            let text = events.to_string();
            assert!(!text.contains(other), "{text}");
        }
        assert!(json!(streamed).to_string().contains(theirs));
    }
}

#[tokio::test]
async fn naming_a_workspace_narrows_a_read_to_it() {
    let World { ada, bob, kit, .. } = world().await;
    let here = |path: &str| format!("{path}?workspace=home");
    assert_eq!(
        all(&kit.read("/api/issues").await, "key"),
        ["HOM-1", "ZIR-1"]
    );
    assert_eq!(all(&kit.read(&here("/api/issues")).await, "key"), ["HOM-1"]);
    assert_eq!(
        all(&kit.read(&here("/api/members")).await, "name"),
        ["Ada", "Bob", "Kit"]
    );
    assert_eq!(
        all(&kit.read(&here("/api/labels")).await, "name"),
        ["chores"]
    );
    assert_eq!(
        all(&kit.read(&here("/api/projects")).await, "workspace"),
        ["home"]
    );
    let snapshot = kit.read(&here("/api/snapshot")).await;
    assert_eq!(all(&snapshot["issues"], "key"), ["HOM-1"]);
    assert_eq!(all(&snapshot["workspaces"], "slug"), ["home"]);

    let hi = format!("Hi @{{{}}}", ada.id().await);
    bob.make("/api/issues/HOM-1/comments", json!({"body": hi}))
        .await;
    for (path, narrowed) in [
        ("/api/me/inbox", false),
        ("/api/me/inbox?workspace=home", false),
        ("/api/me/inbox?workspace=zirkular", true),
    ] {
        let rows = ada.read(path).await["rows"].clone();
        assert_eq!(rows == json!([]), narrowed, "{path}: {rows}");
    }
    for path in [
        "/api/sync?after=0&workspace=home",
        "/api/sync?workspace=home",
    ] {
        let events = json!(kit.stream(path).await).to_string();
        assert!(
            events.contains("HOM-1") && !events.contains("ZIR"),
            "{path}"
        );
    }
}

#[tokio::test]
async fn someone_removed_reads_nothing_of_the_workspace_but_that_they_left() {
    let World { ada, bob, kit, .. } = world().await;
    let id = kit.id().await;
    let seen = kit.read("/api/snapshot").await["seq"].as_i64().unwrap();
    let (status, _) = ada
        .call(
            "DELETE",
            &format!("/api/workspaces/home/members/{id}"),
            None,
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    bob.make("/api/issues", json!({"project": "HOM", "title": "After"}))
        .await;
    let events = kit.stream(&format!("/api/sync?after={seen}")).await;
    let kinds: Vec<_> = events.iter().map(|e| text(&e["kind"])).collect();
    assert_eq!(kinds, ["workspace.member_removed"]);
    assert_eq!(all(&kit.read("/api/issues").await, "key"), ["ZIR-1"]);
    let (status, _) = kit.call("GET", "/api/issues/HOM-1", None).await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    // Those who stay still know who wrote what they read.
    let members = bob.read("/api/members").await;
    let left = members.as_array().unwrap().iter().find(|m| m["id"] == *id);
    assert!(left.unwrap()["revoked_at"].is_i64());
}

// ---- which workspace a call means ----

#[tokio::test]
async fn in_two_workspaces_a_call_by_key_says_which_and_writes_nothing_without_it() {
    let World { ada, kit, .. } = world().await;
    let before = ada.read("/api/snapshot").await["seq"].clone();
    let marks =
        json!({"marks": [{"issue_key": "HOM-1", "read_through": 1, "archived_through": 0}]});
    let calls = [
        (&kit, "GET", "/api/issues/HOM-1", None),
        (&kit, "GET", "/api/projects/HOM/epics", None),
        (&kit, "GET", "/api/issues?project=HOM", None),
        (&kit, "GET", "/api/issues?label=chores", None),
        (&kit, "GET", "/api/issues?parent=HOM-1", None),
        (
            &kit,
            "PATCH",
            "/api/issues/HOM-1",
            Some(json!({"title": "New"})),
        ),
        (
            &kit,
            "POST",
            "/api/issues/HOM-1/comments",
            Some(json!({"body": "Hi"})),
        ),
        (
            &kit,
            "POST",
            "/api/issues",
            Some(json!({"project": "HOM", "title": "T"})),
        ),
        (&kit, "POST", "/api/labels", Some(json!({"name": "new"}))),
        (
            &kit,
            "POST",
            "/api/projects",
            Some(json!({"key": "NEW", "name": "New"})),
        ),
        (&ada, "POST", "/api/me/inbox/marks", Some(marks)),
    ];
    for (client, method, path, body) in &calls {
        let (status, answer) = client.call(method, path, body.clone()).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{method} {path}: {answer}");
        assert_eq!(answer["error"]["message"], WHICH, "{method} {path}");
    }
    for path in ["/api/invites", "/api/connect-codes"] {
        let (status, answer) = ada.call("POST", path, Some(json!({}))).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{path}");
        assert_eq!(answer["error"]["message"], WHICH, "{path}");
    }
    assert_eq!(ada.read("/api/snapshot").await["seq"], before);
    for (client, method, path, body) in calls {
        let and = if path.contains('?') { '&' } else { '?' };
        let named = format!("{path}{and}workspace=home");
        let (status, answer) = client.call(method, &named, body).await;
        assert!(status.is_success(), "{method} {named}: {status} {answer}");
    }
}

#[tokio::test]
async fn with_one_workspace_naming_it_changes_nothing() {
    let World { bob, .. } = world().await;
    for path in [
        "/api/issues/HOM-1",
        "/api/issues?project=HOM",
        "/api/members",
    ] {
        let and = if path.contains('?') { '&' } else { '?' };
        assert_eq!(
            bob.read(path).await,
            bob.read(&format!("{path}{and}workspace=home")).await
        );
    }
}

#[tokio::test]
async fn a_workspace_the_caller_is_not_in_answers_like_one_that_does_not_exist() {
    let World { bob, .. } = world().await;
    let calls = [
        ("GET", "/api/snapshot?workspace=", None),
        ("GET", "/api/sync?workspace=", None),
        ("GET", "/api/issues/ZIR-1?workspace=", None),
        ("POST", "/api/labels?workspace=", Some(json!({"name": "x"}))),
        ("PATCH", "/api/workspaces/", Some(json!({"name": "x"}))),
    ];
    for (method, path, body) in calls {
        let mut answers = vec![];
        for slug in ["zirkular", "nowhere"] {
            let (status, answer) = bob
                .call(method, &format!("{path}{slug}"), body.clone())
                .await;
            assert_eq!(status, StatusCode::NOT_FOUND, "{method} {path}{slug}");
            answers.push(answer.to_string().replace(slug, "_"));
        }
        assert_eq!(answers[0], answers[1], "{method} {path}");
    }
}

#[tokio::test]
async fn an_id_says_its_workspace_and_one_that_disagrees_does_not_find_it() {
    let World { ada, kit, .. } = world().await;
    let projects = ada.read("/api/projects?workspace=home").await;
    let project = (projects.as_array().unwrap().iter())
        .find(|p| p["key"] == "HOM")
        .unwrap();
    let project = text(&project["id"]);
    let epics = format!("/api/projects/{project}/epics");
    let epic = kit.make(&epics, json!({"name": "Garden"})).await;
    let epic = format!("/api/epics/{}", text(&epic["epic"]["id"]));
    for (method, path, body) in [
        ("GET", &epics, None),
        ("PATCH", &epic, Some(json!({"name": "Yard"}))),
    ] {
        for (workspace, found) in [
            ("", true),
            ("?workspace=home", true),
            ("?workspace=zirkular", false),
        ] {
            let (status, answer) = kit
                .call(method, &format!("{path}{workspace}"), body.clone())
                .await;
            let expected = if found {
                StatusCode::OK
            } else {
                StatusCode::NOT_FOUND
            };
            assert_eq!(status, expected, "{method} {path}{workspace}: {answer}");
        }
    }
}

#[tokio::test]
async fn an_accounts_own_routes_take_no_notice_of_a_workspace() {
    let World { ada, .. } = world().await;
    let id = ada.id().await;
    for (method, path, body) in [
        ("GET", "/api/me".to_string(), None),
        ("GET", "/api/me/notifications".to_string(), None),
        ("GET", "/api/devices".to_string(), None),
        (
            "PATCH",
            format!("/api/members/{id}"),
            Some(json!({"name": "Ada L."})),
        ),
    ] {
        for workspace in ["", "?workspace=home", "?workspace=nowhere"] {
            let (status, answer) = ada
                .call(method, &format!("{path}{workspace}"), body.clone())
                .await;
            assert_eq!(
                status,
                StatusCode::OK,
                "{method} {path}{workspace}: {answer}"
            );
        }
    }
}

// ---- the same keys and labels in two workspaces ----

/// A project `APP`, a label `bug` and an issue `APP-1`, in both workspaces.
async fn twins() -> World {
    let world = world().await;
    for workspace in ["zirkular", "home"] {
        let there = |path: &str| format!("{path}?workspace={workspace}");
        let name = format!("App in {workspace}");
        let app = json!({"key": "APP", "name": name});
        world.ada.make(&there("/api/projects"), app).await;
        world
            .ada
            .make(&there("/api/labels"), json!({"name": "bug"}))
            .await;
        let issue = json!({"project": "APP", "title": name, "labels": ["bug"]});
        world.ada.make(&there("/api/issues"), issue).await;
    }
    world
}

#[tokio::test]
async fn a_key_or_a_label_means_the_one_of_the_workspace_that_is_named() {
    let World { ada, kit, .. } = twins().await;
    for workspace in ["zirkular", "home"] {
        let name = format!("App in {workspace}");
        let hello = format!("Hello {workspace}");
        for path in ["/api/issues?project=APP", "/api/issues?label=BUG"] {
            let issues = kit.read(&format!("{path}&workspace={workspace}")).await;
            assert_eq!(all(&issues, "title"), [name.as_str()], "{path}");
        }
        let issue = format!("/api/issues/APP-1?workspace={workspace}");
        assert_eq!(kit.read(&issue).await["issue"]["title"], name);
        kit.make(
            &format!("/api/issues/APP-1/comments?workspace={workspace}"),
            json!({"body": hello}),
        )
        .await;
        let comments = kit.read(&issue).await["comments"].clone();
        assert_eq!(all(&comments, "body"), [hello]);
        for (path, body) in [
            ("/api/projects", json!({"key": "APP", "name": "Again"})),
            ("/api/labels", json!({"name": "Bug"})),
        ] {
            let path = format!("{path}?workspace={workspace}");
            let (status, answer) = ada.call("POST", &path, Some(body)).await;
            assert_eq!(status, StatusCode::CONFLICT, "{path}: {answer}");
        }
    }
    let closed = json!({"status": "done"});
    let (status, _) = kit
        .call("PATCH", "/api/issues/APP-1?workspace=home", Some(closed))
        .await;
    assert_eq!(status, StatusCode::OK);
    let other = kit.read("/api/issues/APP-1?workspace=zirkular").await;
    assert_eq!(other["issue"]["status"], "backlog");
}

/// The issues, projects, events and requests in a result, at any depth.
fn placed_rows<'a>(value: &'a Value, found: &mut Vec<&'a Value>) {
    const SHAPES: [&[&str]; 4] = [
        &["project_id", "title", "status"],
        &["key", "next_number"],
        &["seq", "actor", "payload"],
        &["issue_key", "blocks"],
    ];
    if let Some(row) = value.as_object() {
        if (SHAPES.iter()).any(|shape| shape.iter().all(|field| row.contains_key(*field))) {
            found.push(value);
        }
        // What an event carries is as it was written.
        (row.iter().filter(|(field, _)| *field != "payload"))
            .for_each(|(_, child)| placed_rows(child, found));
    }
    (value.as_array().into_iter().flatten()).for_each(|child| placed_rows(child, found));
}

/// What happened to an account is in no workspace.
fn of_an_account(row: &Value) -> bool {
    let kind = row["kind"].as_str();
    kind.is_some_and(|kind| kind.starts_with("member."))
}

#[tokio::test]
async fn whatever_a_result_holds_says_its_workspace() {
    let World { ada, kit, .. } = twins().await;
    let human = ada.id().await;
    let home = |path: &str| format!("{path}?workspace=home");
    let ask = json!({
        "to": human,
        "title": "Which?",
        "blocks": [{"type": "free_text", "label": "Say"}],
    });
    let writes = [
        ("POST", "/api/projects", json!({"key": "NEW", "name": "N"})),
        ("PATCH", "/api/projects/NEW", json!({"name": "M"})),
        ("POST", "/api/projects/APP/epics", json!({"name": "E"})),
        (
            "POST",
            "/api/issues",
            json!({"project": "APP", "title": "T"}),
        ),
        ("PATCH", "/api/issues/APP-2", json!({"title": "U"})),
        ("POST", "/api/issues/APP-2/move", json!({"status": "todo"})),
        ("POST", "/api/issues/APP-2/claim", json!({"session": "s"})),
        ("DELETE", "/api/issues/APP-2/claim", json!({"session": "s"})),
        (
            "POST",
            "/api/issues/APP-1/comments",
            json!({"body": "APP-2"}),
        ),
        ("POST", "/api/issues/APP-1/requests", ask),
        ("POST", "/api/labels", json!({"name": "new"})),
        ("DELETE", "/api/issues/APP-2", json!({})),
        ("POST", "/api/issues/APP-2/restore", json!({})),
    ];
    for (method, path, body) in writes {
        let (status, answer) = kit.call(method, &home(path), Some(body)).await;
        assert!(status.is_success(), "{method} {path}: {status} {answer}");
        let mut rows = vec![];
        placed_rows(&answer, &mut rows);
        let empty = rows.is_empty();
        assert_eq!(
            empty,
            method == "DELETE" && answer.is_null(),
            "{path}: {answer}"
        );
        for row in rows {
            assert_eq!(row["workspace"], "home", "{method} {path}: {row}");
        }
    }

    let hi = format!("Hi @{{{human}}}");
    for workspace in ["zirkular", "home"] {
        let path = format!("/api/issues/APP-1/comments?workspace={workspace}");
        kit.make(&path, json!({"body": hi})).await;
    }
    for path in [
        "/api/issues/APP-1",
        "/api/issues",
        "/api/projects",
        "/api/requests",
        "/api/snapshot",
        "/api/me/events",
    ] {
        let answer = kit.read(&home(path)).await;
        let mut found = vec![];
        placed_rows(&answer, &mut found);
        assert!(!found.is_empty(), "{path}: {answer}");
        for row in found {
            let account = of_an_account(row);
            let expected = if account { Value::Null } else { json!("home") };
            assert_eq!(row["workspace"], expected, "{path}: {row}");
        }
    }

    // Without a workspace, the rows of both say which one each is of.
    let titles = kit.read("/api/issues?status=backlog").await;
    for issue in titles.as_array().unwrap() {
        let workspace = text(&issue["workspace"]);
        assert!(text(&issue["title"]).contains(&workspace), "{issue}");
    }
    let snapshot = kit.read("/api/snapshot").await;
    for kind in ["comments", "mentions", "issues", "labels"] {
        let kind = if kind == "labels" {
            "workspace_labels"
        } else {
            kind
        };
        let said = all(&snapshot[kind], "workspace");
        assert!(said.iter().any(|w| w == "home"), "{kind}: {said:?}");
    }
    let inbox = ada.read("/api/me/inbox").await;
    let mut said = all(&inbox["rows"], "workspace");
    said.sort();
    assert_eq!(said, ["home", "zirkular"], "{inbox}");
    for event in kit.stream("/api/sync?after=0").await {
        let account = of_an_account(&event);
        assert_eq!(event["workspace"].is_null(), account, "{event}");
    }
}

// ---- a project that goes to another workspace ----

#[tokio::test]
async fn a_transferred_project_is_the_other_workspaces_with_its_issues_and_history() {
    let World { ada, bob, zed, kit } = world().await;
    let created = kit
        .make(
            "/api/issues?workspace=zirkular",
            json!({"project": "ZIR", "title": "Lay pipes", "labels": ["infra"]}),
        )
        .await;
    let issue = text(&created["issue"]["key"]);
    let claim = format!("/api/issues/{issue}/claim?workspace=zirkular");
    let (status, claimed) = zed
        .call("POST", &claim, Some(json!({"session": "s1"})))
        .await;
    assert_eq!(status, StatusCode::OK, "{claimed}");
    let seen = ada.read("/api/snapshot").await["seq"].as_i64().unwrap();

    let (status, moved) = transfer(&ada, "ZIR", "home").await;

    assert_eq!(status, StatusCode::CREATED, "{moved}");
    assert_eq!(moved["project"]["workspace"], "home");
    assert_eq!(moved["project"]["key"], "ZIR");
    assert_eq!(
        kinds(moved["events"].as_array().unwrap()),
        [
            "project.agent_removed",
            "issue.released",
            "label.created",
            "project.transferred"
        ]
    );
    let there = bob.read(&format!("/api/issues/{issue}")).await;
    assert_eq!(there["issue"]["workspace"], "home");
    assert_eq!(there["issue"]["labels"], json!(["infra"]));
    assert_eq!(there["issue"]["claim"], Value::Null);
    let history: Vec<Value> = bob.stream("/api/sync?after=0").await;
    let made = history.iter().find(|e| e["issue_key"] == issue.as_str());
    assert_eq!(made.unwrap()["kind"], "issue.created");
    assert_eq!(made.unwrap()["workspace"], "home");

    let gone = format!("/api/issues/{issue}?workspace=zirkular");
    for client in [&ada, &zed, &kit] {
        let (status, body) = client.call("GET", &gone, None).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
    }
    let left = zed.stream(&format!("/api/sync?after={seen}")).await;
    assert_eq!(kinds(&left), ["project.agent_removed"]);
    assert_eq!(left[0]["workspace"], "zirkular");
    let narrowed = format!("/api/sync?after={seen}&workspace=zirkular");
    let left = ada.stream(&narrowed).await;
    assert_eq!(kinds(&left), ["project.transferred"]);
    assert_eq!(left[0]["workspace"], "zirkular");
    assert!(CUES.contains(&&*text(&left[0]["kind"])));
}

#[tokio::test]
async fn a_transfer_that_cannot_be_says_why_and_writes_nothing() {
    let World { ada, bob, kit, .. } = world().await;
    ada.make(
        "/api/projects?workspace=home",
        json!({"key": "ZIR", "name": "Another"}),
    )
    .await;
    let seq = |snapshot: Value| snapshot["seq"].clone();
    let before = seq(ada.read("/api/snapshot").await);

    let (status, taken) = transfer(&ada, "ZIR", "home").await;
    assert_eq!(status, StatusCode::CONFLICT, "{taken}");
    let why = text(&taken["error"]["message"]);
    assert!(why.contains("Home") && why.contains("ZIR"), "{why}");
    let (status, _) = transfer(&bob, "ZIR", "home").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = transfer(&kit, "ZIR", "home").await;
    assert_eq!(status, StatusCode::FORBIDDEN);
    let path = "/api/projects/ZIR/transfer?workspace=zirkular";
    for body in [json!({}), json!({"to": "home", "key": "NEW"})] {
        let (status, body) = ada.call("POST", path, Some(body)).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    }

    assert_eq!(seq(ada.read("/api/snapshot").await), before);
}

#[tokio::test]
async fn a_key_an_empty_personal_project_gives_up_is_told_to_those_who_see_it_alone() {
    let ada = ada().await;
    ada.make("/api/workspaces", json!({"name": "Acme", "slug": "acme"}))
        .await;
    let acme = ada.member("acme", "Acme").await;
    // Made after this human came in, so their personal project has the key.
    ada.make(
        "/api/projects?workspace=zirkular",
        json!({"key": "ACME", "name": "Acme"}),
    )
    .await;
    let seen = ada.read("/api/snapshot").await["seq"].clone();

    let (status, answer) = transfer(&ada, "ACME", "acme").await;

    assert_eq!(status, StatusCode::CREATED, "{answer}");
    assert_eq!(answer["project"]["key"], "ACME");
    assert_eq!(answer["project"]["workspace"], "acme");
    assert_eq!(
        kinds(answer["events"].as_array().unwrap()),
        ["project.transferred"]
    );
    let told = ada.stream(&format!("/api/sync?after={seen}")).await;
    assert_eq!(kinds(&told), ["project.transferred"]);
    let theirs = acme.stream(&format!("/api/sync?after={seen}")).await;
    let renamed = theirs.iter().find(|e| e["kind"] == "project.updated");
    assert_eq!(
        renamed.unwrap()["payload"]["key"],
        json!({"from": "ACME", "to": "ACME2"})
    );
}

// ---- reads narrowed to projects ----

/// An issue in `project` of `zirkular` where Zed mentions Ada and asks them something.
async fn needs_ada(World { ada, zed, .. }: &World, project: &str) -> String {
    let made = ada
        .make(
            "/api/issues?workspace=zirkular",
            json!({"project": project, "title": format!("Work in {project}")}),
        )
        .await;
    let key = text(&made["issue"]["key"]);
    let me = ada.id().await;
    zed.make(
        &format!("/api/issues/{key}/comments"),
        json!({"body": format!("Look, @{{{me}}}")}),
    )
    .await;
    zed.make(
        &format!("/api/issues/{key}/requests"),
        json!({"to": me, "title": format!("Why {project}?"), "blocks": [{"type": "free_text"}]}),
    )
    .await;
    key
}

/// The issue keys of what a narrowed read of requests or of the Inbox holds.
async fn keys_in(client: &Client, path: &str) -> Vec<String> {
    let body = client.read(path).await;
    let list = if body["rows"].is_array() {
        &body["rows"]
    } else {
        &body
    };
    all(list, "issue_key")
}

const NARROWED: [&str; 2] = ["/api/requests?to=me&state=pending&", "/api/me/inbox?"];

#[tokio::test]
async fn requests_and_the_inbox_narrow_to_the_projects_named() {
    let w = world().await;
    for key in ["ORB", "ATL"] {
        w.ada
            .make(
                "/api/projects?workspace=zirkular",
                json!({"key": key, "name": key}),
            )
            .await;
    }
    let zir = needs_ada(&w, "ZIR").await;
    let orb = needs_ada(&w, "ORB").await;
    let atl = needs_ada(&w, "ATL").await;
    let orb_id = (w.ada.read("/api/projects?workspace=zirkular").await)
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["key"] == "ORB")
        .map(|p| text(&p["id"]))
        .unwrap();

    for read in NARROWED {
        let narrowed = |projects: &str| format!("{read}workspace=zirkular&project={projects}");
        assert_eq!(keys_in(&w.ada, &narrowed("orb")).await, [orb.as_str()]);
        assert_eq!(keys_in(&w.ada, &narrowed(&orb_id)).await, [orb.as_str()]);
        assert_eq!(
            keys_in(&w.ada, &narrowed("ZIR,%20atl")).await,
            [atl.as_str(), zir.as_str()]
        );
        assert_eq!(
            keys_in(&w.ada, &format!("{read}workspace=zirkular")).await,
            [atl.as_str(), orb.as_str(), zir.as_str()]
        );
    }
}

#[tokio::test]
async fn narrowing_to_a_project_that_is_not_there_for_the_reader_is_refused_like_an_unknown_one() {
    let w = world().await;
    needs_ada(&w, "ZIR").await;
    let personal = (w.ada.read("/api/projects?workspace=zirkular").await)
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"].is_string())
        .map(|p| text(&p["key"]))
        .unwrap();
    let ada_in_home = &w.ada;

    for read in NARROWED {
        // Unknown, and one of several unknown.
        for (projects, missing) in [("NOPE", "NOPE"), ("ZIR,NOPE", "NOPE")] {
            let path = format!("{read}workspace=zirkular&project={projects}");
            let (status, body) = w.ada.call("GET", &path, None).await;
            assert_eq!(status, StatusCode::NOT_FOUND, "{path}: {body}");
            assert_eq!(
                body["error"]["message"],
                format!("project {missing} not found")
            );
        }
        // A key of the other workspace.
        let path = format!("{read}workspace=home&project=ZIR");
        let (status, body) = ada_in_home.call("GET", &path, None).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{path}: {body}");
        assert_eq!(body["error"]["message"], "project ZIR not found");
        // Two workspaces, and none named: law 33.
        let path = format!("{read}project=ZIR");
        let (status, body) = w.ada.call("GET", &path, None).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{path}: {body}");
        assert_eq!(body["error"]["message"], WHICH);
    }
    // Someone in one workspace only needs not name it, and gets nothing of the other.
    for read in NARROWED {
        let (status, body) = w.bob.call("GET", &format!("{read}project=ZIR"), None).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
        let path = format!("{read}project={personal}");
        let (status, body) = w.bob.call("GET", &path, None).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{path}: {body}");
    }
}

#[tokio::test]
async fn an_agent_cannot_narrow_to_a_project_closed_to_it() {
    let w = world().await;
    needs_ada(&w, "ZIR").await;
    let path = "/api/requests?workspace=zirkular&project=ZIR";
    assert_eq!(w.kit.read(path).await.as_array().unwrap().len(), 1);
    let (status, body) = w
        .ada
        .call(
            "PATCH",
            "/api/projects/ZIR?workspace=zirkular",
            Some(json!({"agent_access": "selected", "agents": [w.zed.id().await]})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let (status, body) = w.kit.call("GET", path, None).await;

    assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
    assert_eq!(body["error"]["message"], "project ZIR not found");
}
