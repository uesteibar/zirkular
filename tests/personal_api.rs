//! Personal projects over HTTP: who sees what, and who may change who is in.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::router;
use zirkular::store::SqliteStore;

struct Client {
    store: Arc<SqliteStore>,
    token: String,
    id: String,
    /// A human signs in with a session cookie; an agent sends its token.
    human: bool,
}

impl Client {
    fn app() -> Client {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        Client::join(&store, "Tenex")
    }

    /// Another agent on the same server.
    fn another(&self, name: &str) -> Client {
        Client::join(&self.store, name)
    }

    fn join(store: &Arc<SqliteStore>, name: &str) -> Client {
        let events = apply(
            &**store,
            &Actor::System,
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::mint_token(&**store, &id, 1).unwrap();
        Client {
            store: store.clone(),
            token,
            id,
            human: false,
        }
    }

    /// A human on the same server.
    fn human(&self, name: &str) -> Client {
        let events = apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: format!("{}@example.com", name.replace(' ', ".")),
                role: None,
                password_hash: "x".into(),
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::start_session(&*self.store, &id, now_ms()).unwrap();
        Client {
            store: self.store.clone(),
            token,
            id,
            human: true,
        }
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let req = Request::builder().method(method).uri(path);
        let mut req = if self.human {
            req.header(header::COOKIE, format!("zk_session={}", self.token))
        } else {
            req.header(header::AUTHORIZATION, format!("Bearer {}", self.token))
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
        let status = res.status();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        (
            status,
            serde_json::from_slice(&bytes).unwrap_or(Value::Null),
        )
    }

    async fn get(&self, path: &str) -> (StatusCode, Value) {
        self.call("GET", path, None).await
    }

    async fn post(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("POST", path, Some(body)).await
    }

    async fn patch(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("PATCH", path, Some(body)).await
    }

    async fn issue(&self, project_id: &str, title: &str, status: &str) -> String {
        let (code, body) = self
            .post(
                "/api/issues",
                json!({"project_id": project_id, "title": title, "status": status}),
            )
            .await;
        assert_eq!(code, StatusCode::CREATED, "{body}");
        body["issue"]["key"].as_str().unwrap().to_string()
    }
}

fn error_code(body: &Value) -> &str {
    body["error"]["code"].as_str().unwrap_or_default()
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

/// The personal project of a member, as they see it.
async fn personal(of: &Client) -> Value {
    let (_, projects) = of.get("/api/projects").await;
    projects
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == of.id.as_str())
        .cloned()
        .expect("every member has a personal project")
}

/// Ana (a human) with a private issue in her personal project; Bot and Cy are agents.
struct World {
    ana: Client,
    bot: Client,
    cy: Client,
    project: String,
    key: String,
}

async fn world() -> World {
    let bot = Client::app();
    let ana = bot.human("Ana Maria");
    let cy = bot.another("Cy");
    let project = personal(&ana).await["id"].as_str().unwrap().to_string();
    let key = ana.issue(&project, "Secret plan", "todo").await;
    World {
        ana,
        bot,
        cy,
        project,
        key,
    }
}

#[tokio::test]
async fn everyone_gets_a_personal_project_named_after_them_that_nobody_can_delete() {
    let w = world().await;
    let ana = personal(&w.ana).await;
    assert_eq!(
        (ana["name"].as_str(), ana["key"].as_str()),
        (Some("Ana"), Some("ANA"))
    );
    let bot = personal(&w.bot).await;
    assert_eq!(bot["name"], "Tenex");
    // The owner is a human, so the refusal is about the project, not about who asks.
    let (status, body) = w
        .ana
        .call("DELETE", &format!("/api/projects/{}", w.project), None)
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable"),
        "{body}"
    );
    let (status, body) = w
        .ana
        .patch(
            &format!("/api/projects/{}", w.project),
            json!({"name": "Mine"}),
        )
        .await;
    assert_eq!(
        (status, body["project"]["name"].as_str()),
        (StatusCode::OK, Some("Mine"))
    );
}

#[tokio::test]
async fn someone_outside_gets_not_found_never_forbidden_for_all_of_it() {
    let w = world().await;
    let id = &w.project;
    let key = &w.key;
    for (method, path, body) in [
        ("GET", format!("/api/projects/{id}/epics"), None),
        ("GET", "/api/projects/ANA/epics".to_string(), None),
        (
            "POST",
            format!("/api/projects/{id}/epics"),
            Some(json!({"name": "E"})),
        ),
        (
            "PATCH",
            format!("/api/projects/{id}"),
            Some(json!({"name": "Mine"})),
        ),
        ("GET", format!("/api/issues?project={id}"), None),
        ("GET", "/api/issues?project=ANA".to_string(), None),
        ("GET", format!("/api/issues/{key}"), None),
        (
            "PATCH",
            format!("/api/issues/{key}"),
            Some(json!({"title": "x"})),
        ),
        (
            "POST",
            format!("/api/issues/{key}/comments"),
            Some(json!({"body": "hi"})),
        ),
        (
            "POST",
            format!("/api/issues/{key}/move"),
            Some(json!({"status": "done"})),
        ),
        (
            "POST",
            format!("/api/issues/{key}/claim"),
            Some(json!({"session": "pi:1"})),
        ),
        ("DELETE", format!("/api/issues/{key}"), None),
    ] {
        let (status, body) = w.cy.call(method, &path, body).await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::NOT_FOUND, "not_found"),
            "{method} {path}: {body}"
        );
    }
    // A new issue in it is refused like one in a project that does not exist.
    let ask = |project: &str| json!({"project_id": project, "title": "t"});
    let (hidden_status, hidden) = w.cy.post("/api/issues", ask(id)).await;
    let (missing_status, missing) = w.cy.post("/api/issues", ask("p_nope")).await;
    assert_eq!(hidden_status, missing_status);
    assert_eq!(error_code(&hidden), error_code(&missing));
    // Deleting a project is for humans: one outside gets the same answer.
    let dan = w.ana.human("Dan");
    let (status, body) = dan
        .call("DELETE", &format!("/api/projects/{id}"), None)
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found"),
        "{body}"
    );
    // What is not there is the same as what is hidden.
    let (_, gone) = w.cy.get("/api/issues/ANA-99").await;
    let (_, hidden) = w.cy.get(&format!("/api/issues/{key}")).await;
    assert_eq!(
        gone["error"]["message"]
            .as_str()
            .map(|m| m.replace("ANA-99", "")),
        hidden["error"]["message"]
            .as_str()
            .map(|m| m.replace(key.as_str(), ""))
    );

    let (_, projects) = w.cy.get("/api/projects").await;
    assert!(projects
        .as_array()
        .unwrap()
        .iter()
        .all(|p| p["id"] != id.as_str()));
    let (_, issues) = w.cy.get("/api/issues").await;
    assert!(issues
        .as_array()
        .unwrap()
        .iter()
        .all(|i| i["key"] != key.as_str()));
    let (_, snapshot) = w.cy.get("/api/snapshot").await;
    assert!(!snapshot.to_string().contains("Secret plan"));
    assert!(!snapshot.to_string().contains(id.as_str()));
    let (_, feed) = w.cy.get("/api/me/events").await;
    assert!(!feed.to_string().contains("Secret plan"));
}

#[tokio::test]
async fn the_owner_invites_an_agent_who_then_works_in_it_and_loses_it_when_removed() {
    let w = world().await;
    let path = format!("/api/projects/{}", w.project);

    // Only the owner invites.
    let (status, body) = w.cy.patch(&path, json!({"invite": [w.cy.id]})).await;
    assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
    let (status, body) = w.ana.patch(&path, json!({"invite": [w.ana.id]})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable"),
        "{body}"
    );

    let (status, body) = w.ana.patch(&path, json!({"invite": [w.bot.id]})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["project"]["agents"], json!([w.bot.id]));
    // An invited agent sees the project and what is in it, but cannot change who is in.
    let (_, issue) = w.bot.get(&format!("/api/issues/{}", w.key)).await;
    assert_eq!(issue["issue"]["title"], "Secret plan");
    let (status, body) = w.bot.patch(&path, json!({"invite": [w.cy.id]})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "forbidden"),
        "{body}"
    );
    let (status, body) = w
        .bot
        .post(
            &format!("/api/issues/{}/comments", w.key),
            json!({"body": "on it"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");

    // Who can be assigned in it: the owner and the invited, nobody else.
    let (status, body) = w
        .ana
        .patch(
            &format!("/api/issues/{}", w.key),
            json!({"assignee_id": w.cy.id}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable"),
        "{body}"
    );
    let (status, body) = w
        .ana
        .patch(
            &format!("/api/issues/{}", w.key),
            json!({"assignee_id": w.bot.id}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    // Removed: the issue is unassigned, and the project is gone for the agent.
    let (status, body) = w.ana.patch(&path, json!({"remove": [w.bot.id]})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["project"].get("agents").is_none());
    let (_, issue) = w.ana.get(&format!("/api/issues/{}", w.key)).await;
    assert!(issue["issue"]["assignee_id"].is_null(), "{issue}");
    assert_eq!(
        w.bot.get(&format!("/api/issues/{}", w.key)).await.0,
        StatusCode::NOT_FOUND
    );
    let (_, snapshot) = w.bot.get("/api/snapshot").await;
    assert!(!snapshot.to_string().contains("Secret plan"));
}

#[tokio::test]
async fn a_request_in_a_personal_project_reaches_only_the_owner() {
    let w = world().await;
    let dan = w.ana.human("Dan");
    let path = format!("/api/projects/{}", w.project);
    w.ana.patch(&path, json!({"invite": [w.bot.id]})).await;
    let ask =
        |to: &str| json!({"to": to, "title": "Which one?", "blocks": [{"type": "free_text"}]});
    let requests = format!("/api/issues/{}/requests", w.key);

    // An agent in the project asks the owner; nobody else can be asked.
    let (status, body) = w.bot.post(&requests, ask(&dan.id)).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable"),
        "{body}"
    );
    let (status, body) = w.bot.post(&requests, ask(&w.ana.id)).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let id = body["request"]["id"].as_str().unwrap().to_string();

    let (_, inbox) = w.ana.get("/api/requests?to=me").await;
    assert_eq!(inbox.as_array().unwrap().len(), 1);
    for outside in [&dan, &w.cy] {
        let (_, any) = outside.get("/api/requests").await;
        assert_eq!(any, json!([]));
    }
    // Answering is for humans, and one outside cannot tell the request exists.
    let (status, body) = dan
        .post(&format!("/api/requests/{id}/answer"), json!({"words": "x"}))
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found"),
        "{body}"
    );
}

/// Ana's personal issue and a shared issue, both naming each other in their text.
struct Mixed {
    w: World,
    shared: String,
    /// A second shared issue, for a link inside the shared project.
    other: String,
}

async fn mixed() -> Mixed {
    let w = world().await;
    let (status, body) = w
        .ana
        .post("/api/projects", json!({"key": "SHR", "name": "Shared"}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let project = body["project"]["id"].as_str().unwrap().to_string();
    let shared = w.ana.issue(&project, "Open to all", "todo").await;
    let other = w.ana.issue(&project, "Also open", "todo").await;
    Mixed { w, shared, other }
}

fn links(relation: &str, key: &str) -> Value {
    json!({"add_links": [{"relation": relation, "key": key}]})
}

#[tokio::test]
async fn links_stay_inside_one_project_so_a_personal_issue_is_never_joined_to_a_shared_one() {
    let m = mixed().await;
    let w = &m.w;
    for relation in [
        "blocks",
        "blocked_by",
        "relates",
        "duplicate_of",
        "parent",
        "sub_issue",
    ] {
        // Even its owner cannot link across, in either direction.
        for (from, to) in [(&w.key, &m.shared), (&m.shared, &w.key)] {
            let (status, body) = w
                .ana
                .patch(&format!("/api/issues/{from}"), links(relation, to))
                .await;
            assert_eq!(
                (status, error_code(&body)),
                (StatusCode::BAD_REQUEST, "invalid"),
                "{relation} {from} -> {to}: {body}"
            );
        }
    }
    // Nothing was written: no link on either page.
    for key in [&w.key, &m.shared] {
        let (_, page) = w.ana.get(&format!("/api/issues/{key}")).await;
        for field in [
            "parent",
            "sub_issues",
            "blocks",
            "blocked_by",
            "related",
            "duplicate_of",
        ] {
            assert!(
                page[field].is_null() || page[field] == json!([]),
                "{key} {field}: {page}"
            );
        }
    }
}

#[tokio::test]
async fn someone_outside_cannot_link_to_a_personal_issue_and_learns_nothing_from_trying() {
    let m = mixed().await;
    let w = &m.w;
    let missing = "ANA-99";
    for relation in [
        "blocks",
        "blocked_by",
        "relates",
        "duplicate_of",
        "parent",
        "sub_issue",
    ] {
        let path = format!("/api/issues/{}", m.shared);
        let (hidden_status, hidden) = w.cy.patch(&path, links(relation, &w.key)).await;
        let (missing_status, gone) = w.cy.patch(&path, links(relation, missing)).await;
        assert_eq!(
            (hidden_status, error_code(&hidden)),
            (missing_status, error_code(&gone)),
            "{relation}: {hidden} against {gone}"
        );
        assert_eq!(hidden_status, StatusCode::NOT_FOUND, "{relation}: {hidden}");
        // The other way: the personal issue is not there to be edited either.
        let (status, body) =
            w.cy.patch(
                &format!("/api/issues/{}", w.key),
                links(relation, &m.shared),
            )
            .await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::NOT_FOUND, "not_found"),
            "{body}"
        );
    }
    // `parent` as a list filter does not confirm a hidden issue exists either.
    let (status, body) = w.cy.get(&format!("/api/issues?parent={}", w.key)).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found"),
        "{body}"
    );
}

#[tokio::test]
async fn links_inside_a_personal_project_work_for_its_owner_and_its_invited_agents_only() {
    let w = world().await;
    let second = w.ana.issue(&w.project, "Second", "todo").await;
    w.ana
        .patch(
            &format!("/api/projects/{}", w.project),
            json!({"invite": [w.bot.id]}),
        )
        .await;
    let (status, body) = w
        .bot
        .patch(&format!("/api/issues/{}", w.key), links("blocks", &second))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["blocks"][0]["key"], second.as_str(), "{body}");
    // Outside, neither the page nor the snapshot has the link.
    let (_, snapshot) = w.cy.get("/api/snapshot").await;
    assert_eq!(snapshot["links"], json!([]), "{snapshot}");
    // Removed from the project, the agent can no longer touch it.
    w.ana
        .patch(
            &format!("/api/projects/{}", w.project),
            json!({"remove": [w.bot.id]}),
        )
        .await;
    let (status, body) = w
        .bot
        .patch(
            &format!("/api/issues/{}", w.key),
            json!({"remove_links": [{"relation": "blocks", "key": second}]}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found"),
        "{body}"
    );
}

#[tokio::test]
async fn a_personal_link_shows_in_the_history_of_both_issues_to_the_owner_and_to_nobody_else() {
    let w = world().await;
    let second = w.ana.issue(&w.project, "Second", "todo").await;
    let (status, body) = w
        .ana
        .patch(&format!("/api/issues/{}", w.key), links("blocks", &second))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    // The other side of the link has the event, from the owner.
    let (status, page) = w.ana.get(&format!("/api/issues/{second}")).await;
    assert_eq!(status, StatusCode::OK, "{page}");
    let kinds: Vec<_> = page["history"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, ["issue.created", "issue.linked"], "{page}");
    // Anyone outside gets no page for either issue, so the link reveals nothing.
    for key in [&w.key, &second] {
        let (status, body) = w.cy.get(&format!("/api/issues/{key}")).await;
        assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
    }
}

#[tokio::test]
async fn the_mention_index_never_shows_a_personal_issue_to_someone_outside_it() {
    let m = mixed().await;
    let w = &m.w;
    // The personal issue names the shared one in its description and in a comment.
    let (status, body) = w
        .ana
        .patch(
            &format!("/api/issues/{}", w.key),
            json!({"description": format!("Waiting for {}", m.shared)}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let (status, body) = w
        .ana
        .post(
            &format!("/api/issues/{}/comments", w.key),
            json!({"body": format!("also {}", m.shared)}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    // A shared issue names the personal one.
    let (status, body) = w
        .ana
        .patch(
            &format!("/api/issues/{}", m.other),
            json!({"description": format!("Needs {}", w.key)}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    // The owner sees both ways round.
    let (_, page) = w.ana.get(&format!("/api/issues/{}", m.shared)).await;
    let from: Vec<&str> = page["mentioned_in"]
        .as_array()
        .unwrap()
        .iter()
        .filter_map(|x| x["key"].as_str())
        .collect();
    assert_eq!(from, [w.key.as_str(), w.key.as_str()], "{page}");
    let (_, page) = w.ana.get(&format!("/api/issues/{}", w.key)).await;
    assert_eq!(page["mentioned_in"][0]["key"], m.other.as_str(), "{page}");

    // An outsider sees the shared issue, without any trace of the personal one.
    for reader in [&w.cy, &w.ana.human("Dan")] {
        let (_, page) = reader.get(&format!("/api/issues/{}", m.shared)).await;
        assert_eq!(page["issue"]["title"], "Open to all");
        assert!(
            page["mentioned_in"].as_array().is_none_or(|a| a.is_empty()),
            "{page}"
        );
        assert!(!page.to_string().contains("Secret plan"), "{page}");
        // What an update answers is the same page, with the same filter.
        let (status, body) = reader
            .patch(
                &format!("/api/issues/{}", m.shared),
                json!({"title": "Open to all"}),
            )
            .await;
        assert_eq!(status, StatusCode::OK, "{body}");
        assert!(
            body["mentioned_in"].as_array().is_none_or(|a| a.is_empty()),
            "{body}"
        );
        let (_, snapshot) = reader.get("/api/snapshot").await;
        let mentions = snapshot["mentions"].as_array().unwrap();
        assert!(
            mentions.iter().all(|x| !x.to_string().contains(&w.key)),
            "the snapshot of an outsider has {mentions:?}"
        );
        assert!(!snapshot.to_string().contains("Secret plan"));
    }
    // An agent invited into the personal project sees the mentions, then loses them.
    let path = format!("/api/projects/{}", w.project);
    w.ana.patch(&path, json!({"invite": [w.bot.id]})).await;
    let (_, page) = w.bot.get(&format!("/api/issues/{}", m.shared)).await;
    assert_eq!(page["mentioned_in"].as_array().unwrap().len(), 2, "{page}");
    let (_, snapshot) = w.bot.get("/api/snapshot").await;
    assert_eq!(
        snapshot["mentions"].as_array().unwrap().len(),
        3,
        "{snapshot}"
    );
    w.ana.patch(&path, json!({"remove": [w.bot.id]})).await;
    let (_, page) = w.bot.get(&format!("/api/issues/{}", m.shared)).await;
    assert!(
        page["mentioned_in"].as_array().is_none_or(|a| a.is_empty()),
        "{page}"
    );
}

#[tokio::test]
async fn an_update_answers_with_its_links_and_its_pull_requests() {
    let m = mixed().await;
    let (status, body) =
        m.w.ana
            .patch(
                &format!("/api/issues/{}", m.shared),
                json!({
                    "add_links": [{"relation": "blocks", "key": m.other}],
                    "pull_requests": {"add": ["https://github.com/o/r/pull/12/files"]},
                }),
            )
            .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["blocks"][0]["key"], m.other.as_str(), "{body}");
    assert_eq!(
        body["issue"]["pull_requests"],
        json!(["https://github.com/o/r/pull/12"]),
        "{body}"
    );
    // A later change that touches neither still answers with both.
    let (_, body) =
        m.w.ana
            .patch(
                &format!("/api/issues/{}", m.shared),
                json!({"title": "Renamed"}),
            )
            .await;
    assert_eq!(body["blocks"][0]["key"], m.other.as_str(), "{body}");
    assert_eq!(
        body["issue"]["pull_requests"].as_array().unwrap().len(),
        1,
        "{body}"
    );
    // The other end of the link answers with it too, flagged as blocked.
    let (_, body) =
        m.w.ana
            .patch(
                &format!("/api/issues/{}", m.other),
                json!({"title": "Other"}),
            )
            .await;
    assert_eq!(body["blocked"], true, "{body}");
    assert_eq!(body["blocked_by"][0]["key"], m.shared.as_str(), "{body}");
}

/// A shared project with one issue assigned to Cy; Ana and Bo are humans.
struct Shared {
    ana: Client,
    bo: Client,
    bot: Client,
    cy: Client,
    path: String,
    key: String,
}

async fn shared() -> Shared {
    let bot = Client::app();
    let ana = bot.human("Ana Maria");
    let bo = bot.human("Bo");
    let cy = bot.another("Cy");
    let (status, body) = ana
        .post("/api/projects", json!({"key": "OPS", "name": "Ops"}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let id = body["project"]["id"].as_str().unwrap().to_string();
    let key = ana.issue(&id, "Rotate the keys", "todo").await;
    let (status, body) = ana
        .patch(&format!("/api/issues/{key}"), json!({"assignee_id": cy.id}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    Shared {
        ana,
        bo,
        bot,
        cy,
        path: format!("/api/projects/{id}"),
        key,
    }
}

/// The project at `path` in the list `of` sees, if it sees it.
async fn listed(of: &Client, path: &str) -> Option<Value> {
    let (_, projects) = of.get("/api/projects").await;
    let id = path.rsplit('/').next().unwrap();
    projects
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["id"] == id)
        .cloned()
}

#[tokio::test]
async fn a_human_closes_a_shared_project_to_an_agent_who_then_finds_nothing_and_is_told() {
    let s = shared().await;
    assert_eq!(listed(&s.cy, &s.path).await.unwrap()["agent_access"], "all");

    // Agents never choose; any human does.
    let (status, body) = s
        .bot
        .patch(
            &s.path,
            json!({"agent_access": "selected", "agents": [s.bot.id]}),
        )
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "forbidden"),
        "{body}"
    );
    let (status, body) =
        s.bo.patch(
            &s.path,
            json!({"agent_access": "selected", "agents": [s.bot.id]}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["project"]["agent_access"], "selected");
    assert_eq!(body["project"]["agents"], json!([s.bot.id]));

    assert!(listed(&s.cy, &s.path).await.is_none());
    assert!(listed(&s.bot, &s.path).await.is_some());
    for path in [
        format!("{}/epics", s.path),
        format!("/api/issues/{}", s.key),
    ] {
        let (status, body) = s.cy.get(&path).await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::NOT_FOUND, "not_found"),
            "{path}"
        );
        assert_eq!(s.bot.get(&path).await.0, StatusCode::OK, "{path}");
    }
    let (_, issue) = s.ana.get(&format!("/api/issues/{}", s.key)).await;
    assert!(issue["issue"]["assignee_id"].is_null(), "{issue}");
    let (_, feed) = s.cy.get("/api/me/events").await;
    let removed: Vec<&Value> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|e| e["kind"] == "project.agent_removed")
        .collect();
    assert_eq!(removed.len(), 1, "{feed}");
    assert_eq!(removed[0]["payload"]["member"], s.cy.id.as_str());
    let (_, snapshot) = s.cy.get("/api/snapshot").await;
    assert!(!snapshot.to_string().contains("Rotate the keys"));

    // A list goes only with `selected`.
    let (status, body) = s
        .ana
        .patch(&s.path, json!({"agent_access": "all", "agents": [s.cy.id]}))
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::BAD_REQUEST, "invalid"),
        "{body}"
    );

    let (status, body) = s.ana.patch(&s.path, json!({"agent_access": "all"})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["project"].get("agents").is_none(), "{body}");
    assert_eq!(
        s.cy.get(&format!("/api/issues/{}", s.key)).await.0,
        StatusCode::OK
    );
}

#[tokio::test]
async fn taking_one_agent_out_of_an_open_project_leaves_it_to_all_the_others_at_once() {
    let s = shared().await;
    let (status, body) = s.ana.patch(&s.path, json!({"remove": [s.cy.id]})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["project"]["agent_access"], "selected");
    assert_eq!(body["project"]["agents"], json!([s.bot.id]));
    assert!(listed(&s.cy, &s.path).await.is_none());
    // The agent left out cannot be given work there; a human still can.
    let issue = format!("/api/issues/{}", s.key);
    let (status, body) = s.ana.patch(&issue, json!({"assignee_id": s.cy.id})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::UNPROCESSABLE_ENTITY, "unprocessable"),
        "{body}"
    );
    let (status, body) = s.ana.patch(&issue, json!({"assignee_id": s.bo.id})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
}

#[tokio::test]
async fn a_shared_project_icon_is_set_over_rest_listed_and_survives_a_delete_and_restore() {
    let s = shared().await;
    let (status, body) = s.ana.patch(&s.path, json!({"icon": "house"})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["project"]["icon"], "house");
    // Everyone sees it, an agent too.
    assert_eq!(listed(&s.bo, &s.path).await.unwrap()["icon"], "house");
    assert_eq!(listed(&s.cy, &s.path).await.unwrap()["icon"], "house");

    let (status, body) = s.ana.patch(&s.path, json!({"icon": "unicorn"})).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(error_code(&body), "invalid");
    assert!(body["error"]["message"].as_str().unwrap().contains("house"));
    assert_eq!(listed(&s.ana, &s.path).await.unwrap()["icon"], "house");

    let (status, _) = s.ana.call("DELETE", &s.path, None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    let (status, body) = s
        .ana
        .call("POST", &format!("{}/restore", s.path), None)
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(listed(&s.ana, &s.path).await.unwrap()["icon"], "house");

    let (status, body) = s.ana.patch(&s.path, json!({"icon": ""})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(listed(&s.ana, &s.path).await.unwrap().get("icon").is_none());
}

#[tokio::test]
async fn a_personal_project_icon_is_refused_over_rest_and_the_lock_stays() {
    let w = world().await;
    let path = format!("/api/projects/{}", w.project);
    let (status, body) = w.ana.patch(&path, json!({"icon": "rocket"})).await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");
    assert_eq!(error_code(&body), "unprocessable");
    assert!(personal(&w.ana).await.get("icon").is_none());
}
