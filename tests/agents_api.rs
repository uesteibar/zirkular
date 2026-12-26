//! HTTP behaviour of invites, connect codes, requests and pausing.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::{router, SESSION_COOKIE};
use zirkular::store::SqliteStore;

const PASSWORD: &str = "correct horse";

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
}

fn session_secret(res: &axum::response::Response) -> Option<String> {
    let cookie = res.headers().get(header::SET_COOKIE)?.to_str().ok()?;
    let pair = cookie.split(';').next()?;
    let (name, value) = pair.split_once('=')?;
    (name == SESSION_COOKIE && !value.is_empty()).then(|| value.to_string())
}

impl Client {
    fn new() -> Client {
        Client {
            store: Arc::new(SqliteStore::open_in_memory().unwrap()),
            credential: Credential::None,
        }
    }

    fn with(&self, credential: Credential) -> Client {
        Client {
            store: self.store.clone(),
            credential,
        }
    }

    /// A human made by the operator, logged in with a cookie.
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
        self.login(email, PASSWORD).await.unwrap()
    }

    async fn login(&self, email: &str, password: &str) -> Option<Client> {
        let (res, _) = self
            .send(
                "POST",
                "/api/login",
                Some(json!({"email": email, "password": password})),
            )
            .await;
        session_secret(&res).map(|s| self.with(Credential::Cookie(s)))
    }

    async fn send(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> (axum::response::Response, Value) {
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
        let res = router(self.store.clone())
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap();
        let (parts, body) = res.into_parts();
        let bytes = body.collect().await.unwrap().to_bytes();
        let json = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        (
            axum::response::Response::from_parts(parts, Body::empty()),
            json,
        )
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let (res, json) = self.send(method, path, body).await;
        (res.status(), json)
    }

    async fn get(&self, path: &str) -> (StatusCode, Value) {
        self.call("GET", path, None).await
    }

    async fn post(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("POST", path, Some(body)).await
    }

    async fn id(&self) -> String {
        self.get("/api/me").await.1["id"]
            .as_str()
            .unwrap()
            .to_string()
    }

    /// A new agent through the connect flow, led by this human.
    async fn connect_agent(&self, name: &str) -> Client {
        let (status, made) = self.post("/api/connect-codes", json!({})).await;
        assert_eq!(status, StatusCode::CREATED, "{made}");
        let (status, body) = self
            .with(Credential::None)
            .post(
                "/api/connect",
                json!({"code": made["code"], "name": name, "avatar": "orbit"}),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        self.with(Credential::Bearer(body["token"].as_str().unwrap().into()))
    }

    /// `ZIR-1`, made by this member.
    async fn issue(&self) -> String {
        let (_, project) = self
            .post("/api/projects", json!({"key": "ZIR", "name": "Zirkular"}))
            .await;
        let (status, issue) = self
            .post(
                "/api/issues",
                json!({"project_id": project["project"]["id"], "title": "T"}),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{issue}");
        issue["issue"]["key"].as_str().unwrap().to_string()
    }
}

fn error_code(body: &Value) -> &str {
    body["error"]["code"].as_str().unwrap_or_default()
}

#[tokio::test]
async fn an_agent_connects_asks_a_choice_and_reads_the_answer_in_its_feed() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;

    let (status, made) = forge
        .post(
            &format!("/api/issues/{key}/requests"),
            json!({
                "to": ana.id().await,
                "title": "Which order?",
                "blocks": [
                    {"type": "text", "text": "Agents wait while you decide."},
                    {"type": "choice", "options": [{"label": "Oldest", "recommended": true}, {"label": "Newest"}]}
                ],
            }),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    assert_eq!(made["request"]["blocks"][1]["id"], "choice");
    assert_eq!(made["request"]["blocks"][1]["options"][1]["id"], "2");
    let id = made["request"]["id"].as_str().unwrap();

    let (_, pending) = ana.get("/api/requests?to=me&state=pending").await;
    assert_eq!(pending.as_array().unwrap().len(), 1);

    let (status, answered) = ana
        .post(
            &format!("/api/requests/{id}/answer"),
            json!({"words": "Group by project"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{answered}");
    assert_eq!(answered["request"]["state"], "answered");

    let (_, feed) = forge.get("/api/me/events").await;
    let reply = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .find(|e| e["kind"] == "request.answered")
        .expect("the agent sees the answer");
    assert_eq!(reply["payload"]["words"], "Group by project");

    let (_, detail) = ana.get(&format!("/api/issues/{key}")).await;
    assert_eq!(detail["requests"][0]["answer"]["words"], "Group by project");
    let (_, snapshot) = ana.get("/api/snapshot").await;
    assert_eq!(snapshot["requests"].as_array().unwrap().len(), 1);
    let (_, none_pending) = ana.get("/api/requests?to=me&state=pending").await;
    assert!(none_pending.as_array().unwrap().is_empty());
}

#[tokio::test]
async fn a_words_only_question_about_a_design_is_answered_with_a_hint_and_stored_untouched() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    let to = ana.id().await;
    let path = format!("/api/issues/{key}/requests");
    let choice =
        json!({"type": "choice", "options": [{"label": "One column"}, {"label": "Two columns"}]});

    let (status, visual) = forge
        .post(
            &path,
            json!({"to": to, "title": "Which layout?", "blocks": [choice]}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{visual}");
    assert!(
        visual["hint"].as_str().unwrap().contains("variants"),
        "{visual}"
    );
    assert_eq!(visual["request"]["blocks"].as_array().unwrap().len(), 1);
    assert!(visual["request"].get("hint").is_none());

    let (_, plain) = forge
        .post(
            &path,
            json!({"to": to, "title": "Merge now?", "blocks": [choice]}),
        )
        .await;
    assert!(plain.get("hint").is_none(), "{plain}");
}

#[tokio::test]
async fn the_human_who_answered_takes_the_answer_back_and_the_asker_hears_of_it() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    let (_, made) = forge
        .post(
            &format!("/api/issues/{key}/requests"),
            json!({"to": ana.id().await, "title": "Why?", "blocks": [{"type": "free_text"}]}),
        )
        .await;
    let id = made["request"]["id"].as_str().unwrap();
    ana.post(
        &format!("/api/requests/{id}/answer"),
        json!({"values": {"free_text": {"type": "free_text", "text": "Because"}}}),
    )
    .await;

    let reopen = format!("/api/requests/{id}/reopen");
    let (status, body) = forge.post(&reopen, json!({})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "human_only")
    );
    let (status, reopened) = ana.post(&reopen, json!({})).await;
    assert_eq!(status, StatusCode::OK, "{reopened}");
    assert_eq!(reopened["request"]["state"], "pending");
    assert!(reopened["request"]["answer"].is_null());
    let (_, pending) = ana.get("/api/requests?to=me&state=pending").await;
    assert_eq!(pending.as_array().unwrap().len(), 1);

    let (_, feed) = forge.get("/api/me/events").await;
    let kinds: Vec<&str> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|e| e["kind"].as_str())
        .collect();
    assert!(
        kinds.ends_with(&["request.answered", "request.reopened"]),
        "{kinds:?}"
    );
    let (status, body) = ana.post(&reopen, json!({})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::CONFLICT, "conflict")
    );
}

#[tokio::test]
async fn agents_cannot_answer_pause_resume_invite_connect_or_revoke() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    let (_, made) = forge
        .post(
            &format!("/api/issues/{key}/requests"),
            json!({"to": ana.id().await, "title": "Why?", "blocks": [{"type": "free_text"}]}),
        )
        .await;
    let id = made["request"]["id"].as_str().unwrap();
    let forge_id = forge.id().await;

    let attempts = [
        (
            "POST",
            format!("/api/requests/{id}/answer"),
            json!({"words": "x"}),
        ),
        ("POST", format!("/api/issues/{key}/pause"), json!({})),
        ("POST", format!("/api/issues/{key}/resume"), json!({})),
        ("POST", "/api/invites".to_string(), json!({})),
        ("POST", "/api/connect-codes".to_string(), json!({})),
        ("POST", format!("/api/members/{forge_id}/revoke"), json!({})),
    ];
    for (method, path, body) in attempts {
        let (status, body) = forge.call(method, &path, Some(body)).await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::FORBIDDEN, "human_only"),
            "{method} {path}"
        );
    }
}

#[tokio::test]
async fn pausing_shows_who_and_when_and_writes_stay_open() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;

    let (status, paused) = ana
        .post(&format!("/api/issues/{key}/pause"), json!({}))
        .await;
    assert_eq!(status, StatusCode::OK, "{paused}");
    assert_eq!(paused["issue"]["paused_by"], ana.id().await);
    assert!(paused["issue"]["paused_at"].is_i64());

    let (status, _) = forge
        .post(
            &format!("/api/issues/{key}/comments"),
            json!({"body": "still here"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED);

    let (_, resumed) = ana
        .post(&format!("/api/issues/{key}/resume"), json!({}))
        .await;
    assert!(resumed["issue"]["paused_by"].is_null());
}

#[tokio::test]
async fn an_invite_makes_a_second_human_who_can_log_in() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let (status, invite) = ana.post("/api/invites", json!({})).await;
    assert_eq!(status, StatusCode::CREATED, "{invite}");
    let code = invite["code"].as_str().unwrap();
    assert!(invite["url"]
        .as_str()
        .unwrap()
        .ends_with(&format!("/invite/{code}")));

    let nobody = app.with(Credential::None);
    let (status, seen) = nobody.get(&format!("/api/invites/{code}")).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(seen["valid"], true);
    assert_eq!(seen["invited_by"]["name"], "Ana Ruiz");

    let join = json!({"name": "Bo Lee", "email": "bo@example.com", "password": "another horse"});
    let (res, body) = nobody
        .send(
            "POST",
            &format!("/api/invites/{code}/accept"),
            Some(join.clone()),
        )
        .await;
    assert_eq!(res.status(), StatusCode::CREATED, "{body}");
    let bo = app.with(Credential::Cookie(session_secret(&res).expect("logged in")));
    assert_eq!(bo.get("/api/me").await.1["name"], "Bo Lee");
    assert!(app.login("bo@example.com", "another horse").await.is_some());

    let (status, again) = nobody
        .post(&format!("/api/invites/{code}/accept"), join)
        .await;
    assert_eq!(
        (status, error_code(&again)),
        (StatusCode::CONFLICT, "conflict")
    );
    let (_, used) = nobody.get(&format!("/api/invites/{code}")).await;
    assert_eq!(
        (used["valid"].clone(), used["reason"].clone()),
        (json!(false), json!("used"))
    );
}

#[tokio::test]
async fn connect_checks_the_code_and_the_glyph() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let code = made["code"].as_str().unwrap();
    let nobody = app.with(Credential::None);

    let (status, body) = nobody
        .post(
            "/api/connect",
            json!({"code": code, "name": "Forge", "avatar": "banana"}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable")
    );
    let (status, body) = nobody
        .post(
            "/api/connect",
            json!({"code": "ZZZ-ZZZ", "name": "Forge", "avatar": "orbit"}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found")
    );
    // The refused attempts did not spend the code.
    let (status, ok) = nobody
        .post(
            "/api/connect",
            json!({"code": code, "name": "Forge", "avatar": "star"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{ok}");
    assert_eq!(ok["member"]["kind"], "agent");
}

#[tokio::test]
async fn removing_an_agent_from_the_workspace_leaves_it_nothing_there_but_keeps_its_history() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    forge
        .post(
            &format!("/api/issues/{key}/comments"),
            json!({"body": "hello"}),
        )
        .await;
    let forge_id = forge.id().await;

    let (status, body) = ana
        .post(&format!("/api/members/{forge_id}/revoke"), json!({}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["member"]["revoked_at"].is_i64());

    // The account and its token go on; what it reads is nothing.
    let (status, _) = forge.get("/api/me").await;
    assert_eq!(status, StatusCode::OK);
    let (_, projects) = forge.get("/api/projects").await;
    assert_eq!(projects, json!([]));
    let (_, detail) = ana.get(&format!("/api/issues/{key}")).await;
    assert_eq!(detail["comments"][0]["author_id"], forge_id);
    let (status, body) = ana
        .call(
            "PATCH",
            &format!("/api/issues/{key}"),
            Some(json!({"assignee_id": forge_id})),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable")
    );
}

/// The member with this id, in a list of members.
fn found(members: &Value, id: &str) -> Value {
    let all = members.as_array().unwrap();
    all.iter().find(|m| m["id"] == id).unwrap().clone()
}

#[tokio::test]
async fn who_connected_an_agent_is_served_wherever_members_are() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let (ana_id, forge_id) = (ana.id().await, forge.id().await);

    for who in [&ana, &forge] {
        let (_, members) = who.get("/api/members").await;
        assert_eq!(found(&members, &forge_id)["connected_by"], ana_id);
        assert!(found(&members, &ana_id).get("connected_by").is_none());
        let (_, snapshot) = who.get("/api/snapshot").await;
        assert_eq!(
            found(&snapshot["members"], &forge_id)["connected_by"],
            ana_id
        );
    }
}

#[tokio::test]
async fn nobody_can_say_who_connected_an_agent() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let (ana_id, forge_id) = (ana.id().await, forge.id().await);
    let path = format!("/api/members/{forge_id}");

    for who in [&ana, &forge] {
        let body = json!({"connected_by": forge_id});
        let (status, _) = who.call("PATCH", &path, Some(body)).await;
        assert!(status.is_client_error(), "{status}");
    }
    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let claim = json!({"code": made["code"], "name": "Scout", "avatar": "star",
                       "connected_by": forge_id});
    let (status, _) = app.post("/api/connect", claim).await;
    assert!(status.is_client_error(), "{status}");

    let (_, members) = ana.get("/api/members").await;
    assert_eq!(found(&members, &forge_id)["connected_by"], ana_id);
    assert_eq!(members.as_array().unwrap().len(), 2, "{members}");
}

#[tokio::test]
async fn a_refused_connect_code_says_where_the_human_gets_a_new_one() {
    const WHERE: &str = "your human gets a new one at `/connect` on this server";
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let agent = json!({"code": made["code"], "name": "Forge", "avatar": "orbit"});
    let nobody = app.with(Credential::None);
    let (status, ok) = nobody.post("/api/connect", agent.clone()).await;
    assert_eq!(status, StatusCode::CREATED, "{ok}");

    let unknown = json!({"code": "ZZZ-ZZZ", "name": "Scout", "avatar": "orbit"});
    for body in [agent, unknown] {
        let (_, refused) = nobody.post("/api/connect", body).await;
        let message = refused["error"]["message"].as_str().unwrap();
        assert!(message.contains(WHERE), "{message}");
    }
    let join = json!({"name": "Cy Park", "email": "cy@example.com", "password": PASSWORD});
    let (_, refused) = nobody.post("/api/invites/nope/accept", join).await;
    assert_eq!(refused["error"]["message"], "invite code not found");
}

#[tokio::test]
async fn members_edit_only_their_own_profile() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let forge_id = forge.id().await;

    let (status, body) = forge
        .call(
            "PATCH",
            &format!("/api/members/{forge_id}"),
            Some(json!({"name": "Forge 2", "avatar": "grid"})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["member"]["avatar"], "grid");

    let (status, body) = ana
        .call(
            "PATCH",
            &format!("/api/members/{forge_id}"),
            Some(json!({"name": "Mine now"})),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "forbidden")
    );
    let (status, body) = forge
        .call(
            "PATCH",
            &format!("/api/members/{forge_id}"),
            Some(json!({"avatar": "banana"})),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable")
    );
}

const PNG_URI: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
const WEBP_URI: &str = "data:image/webp;base64,UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==";

/// The largest image the server takes, as a data URI.
fn biggest_image() -> String {
    use base64::Engine;
    let mut bytes = vec![0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
    bytes.resize(32 * 1024, 7);
    format!(
        "data:image/png;base64,{}",
        base64::engine::general_purpose::STANDARD.encode(bytes)
    )
}

#[tokio::test]
async fn an_agent_connects_with_an_image_and_a_bad_one_does_not_spend_the_code() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let code = made["code"].as_str().unwrap();
    let nobody = app.with(Credential::None);

    let svg = "data:image/svg+xml;base64,PHN2Zy8+";
    let (status, body) = nobody
        .post(
            "/api/connect",
            json!({"code": code, "name": "Forge", "avatar": "star", "avatar_image": svg}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable")
    );
    assert!(body["error"]["message"].as_str().unwrap().contains("SVG"));

    let (status, ok) = nobody
        .post(
            "/api/connect",
            json!({"code": code, "name": "Forge", "avatar": "star", "avatar_image": PNG_URI}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{ok}");
    assert_eq!(ok["member"]["avatar_image"], PNG_URI);
    assert_eq!(ok["member"]["avatar"], "star");

    let (_, snapshot) = ana.get("/api/snapshot").await;
    let forge = snapshot["members"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["name"] == "Forge")
        .unwrap();
    assert_eq!(forge["avatar_image"], PNG_URI);
}

#[tokio::test]
async fn an_agent_without_an_image_has_no_such_field() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let (_, me) = forge.get("/api/me").await;
    assert!(me.get("avatar_image").is_none(), "{me}");
}

#[tokio::test]
async fn the_largest_image_fits_the_body_limit_and_a_huge_body_does_not() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let nobody = app.with(Credential::None);

    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let (status, ok) = nobody
        .post(
            "/api/connect",
            json!({"code": made["code"], "name": "Big", "avatar": "grid", "avatar_image": biggest_image()}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{ok}");

    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let huge = format!("data:image/png;base64,{}", "A".repeat(5 * 1024 * 1024));
    let (status, _) = nobody
        .post(
            "/api/connect",
            json!({"code": made["code"], "name": "Huge", "avatar": "grid", "avatar_image": huge}),
        )
        .await;
    assert!(status.is_client_error(), "{status}");
    // Over the cap but small enough to be read: refused for its size.
    let over = format!("data:image/png;base64,{}", "A".repeat(60 * 1024));
    let (status, body) = nobody
        .post(
            "/api/connect",
            json!({"code": made["code"], "name": "Over", "avatar": "grid", "avatar_image": over}),
        )
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");
    assert!(body["error"]["message"]
        .as_str()
        .unwrap()
        .contains("too large"));
}

#[tokio::test]
async fn an_agent_sets_changes_and_clears_its_image_through_patch() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let path = format!("/api/members/{}", forge.id().await);

    let (status, body) = forge
        .call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["member"]["avatar_image"], PNG_URI);
    assert_eq!(body["member"]["avatar"], "orbit");

    // A patch that leaves the image out leaves it be.
    let (_, body) = forge
        .call("PATCH", &path, Some(json!({"name": "Forge 2"})))
        .await;
    assert_eq!(body["member"]["avatar_image"], PNG_URI);

    let (_, body) = forge
        .call("PATCH", &path, Some(json!({"avatar_image": WEBP_URI})))
        .await;
    assert_eq!(body["member"]["avatar_image"], WEBP_URI);

    for clear in [Value::Null, json!("")] {
        forge
            .call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
            .await;
        let (status, body) = forge
            .call("PATCH", &path, Some(json!({"avatar_image": clear})))
            .await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert!(body["member"].get("avatar_image").is_none(), "{body}");
    }
}

#[tokio::test]
async fn a_human_sets_replaces_and_clears_their_own_picture() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let path = format!("/api/members/{}", ana.id().await);

    let (status, body) = ana
        .call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["member"]["avatar_image"], PNG_URI);
    // The initials stay: they are the fallback.
    assert_eq!(body["member"]["avatar"], "AR");

    let (_, body) = ana
        .call("PATCH", &path, Some(json!({"avatar_image": WEBP_URI})))
        .await;
    assert_eq!(body["member"]["avatar_image"], WEBP_URI);

    // The screens read it from the snapshot and the member list.
    let (_, snapshot) = ana.get("/api/snapshot").await;
    let me = snapshot["members"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["name"] == "Ana Ruiz")
        .unwrap();
    assert_eq!(me["avatar_image"], WEBP_URI);
    let (_, members) = ana.get("/api/members").await;
    assert_eq!(members[0]["avatar_image"], WEBP_URI);

    for clear in [Value::Null, json!("")] {
        ana.call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
            .await;
        let (status, body) = ana
            .call("PATCH", &path, Some(json!({"avatar_image": clear})))
            .await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert!(body["member"].get("avatar_image").is_none(), "{body}");
    }
}

#[tokio::test]
async fn nobody_sets_another_persons_picture() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let ana_path = format!("/api/members/{}", ana.id().await);
    let forge_path = format!("/api/members/{}", forge.id().await);

    // An agent cannot set a person's, and a person cannot set an agent's.
    for (who, path) in [(&forge, &ana_path), (&ana, &forge_path)] {
        let (status, body) = who
            .call("PATCH", path, Some(json!({"avatar_image": PNG_URI})))
            .await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::FORBIDDEN, "forbidden")
        );
    }
    let (_, snapshot) = ana.get("/api/snapshot").await;
    assert!(!snapshot.to_string().contains("avatar_image"), "{snapshot}");
}

#[tokio::test]
async fn a_persons_picture_must_be_a_small_raster_image() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let path = format!("/api/members/{}", ana.id().await);

    let svg = "data:image/svg+xml;base64,PHN2Zy8+";
    let over = format!("data:image/png;base64,{}", "A".repeat(60 * 1024));
    for bad in [svg.to_string(), over, "not a data uri".to_string()] {
        let (status, body) = ana
            .call("PATCH", &path, Some(json!({"avatar_image": bad})))
            .await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable")
        );
    }
    // The largest image still fits, body and all.
    let (status, body) = ana
        .call(
            "PATCH",
            &path,
            Some(json!({"avatar_image": biggest_image()})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{}", body.to_string().len());
}

#[tokio::test]
async fn saving_the_same_picture_again_writes_nothing() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let path = format!("/api/members/{}", ana.id().await);
    let (_, first) = ana
        .call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
        .await;
    let (_, again) = ana
        .call("PATCH", &path, Some(json!({"avatar_image": PNG_URI})))
        .await;
    assert!(!first["events"].as_array().unwrap().is_empty(), "{first}");
    assert!(again["events"].as_array().unwrap().is_empty(), "{again}");
}

#[tokio::test]
async fn the_agent_feed_tells_of_the_join_but_never_carries_image_bytes() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let (_, made) = ana.post("/api/connect-codes", json!({})).await;
    let (_, joined) = app
        .with(Credential::None)
        .post(
            "/api/connect",
            json!({"code": made["code"], "name": "Forge", "avatar": "star", "avatar_image": PNG_URI}),
        )
        .await;
    let forge = app.with(Credential::Bearer(joined["token"].as_str().unwrap().into()));

    let (status, feed) = forge.get("/api/me/events").await;
    assert_eq!(status, StatusCode::OK, "{feed}");
    let kinds: Vec<_> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert!(kinds.contains(&"member.joined"), "{kinds:?}");
    assert!(!feed.to_string().contains("avatar_image"), "{feed}");
}

#[tokio::test]
async fn an_answer_is_typed_per_block_and_a_wrong_one_says_what_fits() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    let (status, made) = forge
        .post(
            &format!("/api/issues/{key}/requests"),
            json!({
                "to": ana.id().await,
                "title": "Retries and timeout",
                "blocks": [
                    {"type": "choice", "id": "order", "options": [{"label": "Oldest"}, {"label": "Newest"}]},
                    {"type": "number", "id": "timeout", "unit": "s", "min": 5, "max": 60, "step": 5, "suggested": 30}
                ],
            }),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    let id = made["request"]["id"].as_str().unwrap();
    let answer = format!("/api/requests/{id}/answer");

    let (status, refused) = ana
        .post(
            &answer,
            json!({"values": {"order": {"type": "choice", "option": "2"}, "timeout": {"type": "number", "value": 61}}}),
        )
        .await;
    assert_eq!(
        (status, error_code(&refused)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
    let message = refused["error"]["message"].as_str().unwrap();
    assert!(
        message.contains("timeout") && message.contains("60"),
        "{message}"
    );

    let (status, answered) = ana
        .post(
            &answer,
            json!({"values": {"order": {"type": "choice", "option": "2"}, "timeout": {"type": "number", "value": 45}}}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{answered}");
    assert_eq!(
        answered["request"]["answer"]["values"],
        json!({
            "order": {"type": "choice", "option": "2", "label": "Newest"},
            "timeout": {"type": "number", "value": 45, "unit": "s"}
        })
    );
}

#[tokio::test]
async fn an_optional_free_text_can_be_left_out_of_an_answer() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let key = ana.issue().await;
    let (status, made) = forge
        .post(
            &format!("/api/issues/{key}/requests"),
            json!({
                "to": ana.id().await,
                "title": "Merge now?",
                "blocks": [
                    {"type": "choice", "id": "pick", "options": [
                        {"label": "Merge now", "recommended": true}, {"label": "Wait"}]},
                    {"type": "free_text", "id": "note", "label": "Anything else you see (optional)", "optional": true}
                ],
            }),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    assert_eq!(made["request"]["blocks"][1]["optional"], true);
    let id = made["request"]["id"].as_str().unwrap();
    let (status, answered) = ana
        .post(
            &format!("/api/requests/{id}/answer"),
            json!({"values": {"pick": {"type": "choice", "option": "1"}}}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{answered}");
    let expected = json!({"pick": {"type": "choice", "option": "1", "label": "Merge now"}});
    assert_eq!(answered["request"]["answer"]["values"], expected);
    assert!(answered["request"]["answer"]["values"]
        .get("note")
        .is_none());
    let (_, detail) = ana.get(&format!("/api/issues/{key}")).await;
    assert_eq!(detail["requests"][0]["answer"]["values"], expected);
}

#[tokio::test]
async fn the_asker_closes_a_request_over_rest_and_nobody_else_can() {
    let app = Client::new();
    let ana = app.human("Ana Ruiz", "ana@example.com").await;
    let forge = ana.connect_agent("Forge").await;
    let scout = ana.connect_agent("Scout").await;
    let key = ana.issue().await;
    let ask = |title: &str| {
        json!({
            "to": "",
            "title": title,
            "blocks": [{"type": "choice", "options": [{"label": "Agenda"}, {"label": "Notes"}]}],
        })
    };
    let mut body = ask("Which first?");
    body["to"] = ana.id().await.into();
    let (_, first) = forge
        .post(&format!("/api/issues/{key}/requests"), body.clone())
        .await;
    let (_, second) = forge
        .post(&format!("/api/issues/{key}/requests"), body)
        .await;
    let first = first["request"]["id"].as_str().unwrap();
    let second = second["request"]["id"].as_str().unwrap();
    let path = |id: &str| format!("/api/requests/{id}/resolve");
    let elsewhere = json!({
        "outcome": "answered_elsewhere",
        "answer": {"values": {"choice": {"type": "choice", "option": "1"}}},
        "note": "Ana answered in chat",
    });

    let (status, refused) = ana.post(&path(first), elsewhere.clone()).await;
    assert_eq!(
        (status, error_code(&refused)),
        (StatusCode::FORBIDDEN, "not_requester")
    );
    let (status, refused) = scout.post(&path(first), elsewhere.clone()).await;
    assert_eq!(
        (status, error_code(&refused)),
        (StatusCode::FORBIDDEN, "not_requester")
    );
    let (status, refused) = forge
        .post(
            &path(first),
            json!({"outcome": "answered_elsewhere", "answer": {"values": {"choice": {"type": "choice", "option": "1"}}}}),
        )
        .await;
    assert_eq!(
        (status, error_code(&refused)),
        (StatusCode::BAD_REQUEST, "invalid")
    );

    let (_, pending) = ana.get("/api/requests?to=me&state=pending").await;
    assert_eq!(pending.as_array().unwrap().len(), 2);

    let (status, done) = forge.post(&path(first), elsewhere.clone()).await;
    assert_eq!(status, StatusCode::OK, "{done}");
    assert_eq!(done["request"]["state"], "answered");
    assert_eq!(
        done["request"]["answer"]["values"]["choice"]["label"],
        "Agenda"
    );
    assert_eq!(done["request"]["answer"]["via"], "elsewhere");
    assert_eq!(done["request"]["answer"]["where"], "Ana answered in chat");
    let (status, again) = forge.post(&path(first), elsewhere).await;
    assert_eq!(
        (status, error_code(&again)),
        (StatusCode::CONFLICT, "conflict")
    );

    let (status, gone) = forge
        .post(
            &path(second),
            json!({"outcome": "withdrawn", "note": "Decided without you"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{gone}");
    assert_eq!(gone["request"]["state"], "withdrawn");
    assert_eq!(
        gone["request"]["withdrawal"]["reason"],
        "Decided without you"
    );

    let (_, pending) = ana.get("/api/requests?to=me&state=pending").await;
    assert!(pending.as_array().unwrap().is_empty());
    // The human hears of both; the agent that closed them hears of neither.
    let (_, feed) = ana.get("/api/me/events").await;
    let resolved = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|e| e["kind"] == "request.resolved")
        .count();
    assert_eq!(resolved, 2);
    let (_, own) = forge.get("/api/me/events").await;
    assert!(own["events"]
        .as_array()
        .unwrap()
        .iter()
        .all(|e| e["kind"] != "request.resolved"));
}
