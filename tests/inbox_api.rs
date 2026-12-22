//! HTTP behaviour of a member's Inbox: reading its rows and setting marks.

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

const INBOX: &str = "/api/me/inbox";
const MARKS: &str = "/api/me/inbox/marks";

struct Client {
    store: Arc<SqliteStore>,
    token: String,
    id: String,
    /// A human signs in with a session cookie; an agent sends its token.
    human: bool,
}

impl Client {
    fn human(store: &Arc<SqliteStore>, name: &str) -> Client {
        let events = apply(
            &**store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: format!("{name}@example.com"),
                role: None,
                password_hash: "x".into(),
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::start_session(&**store, &id, now_ms()).unwrap();
        Client {
            store: store.clone(),
            token,
            id,
            human: true,
        }
    }

    fn agent(store: &Arc<SqliteStore>, name: &str) -> Client {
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
}

/// Ana and Bo, an agent, and an issue where Bo mentions Ana.
struct World {
    ana: Client,
    bo: Client,
    bot: Client,
    issue: String,
    comment: String,
}

impl World {
    async fn new() -> World {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        let (ana, bo) = (Client::human(&store, "ana"), Client::human(&store, "bo"));
        let bot = Client::agent(&store, "Forge");
        let (status, body) = ana
            .post("/api/projects", json!({"key": "ZIR", "name": "Zirkular"}))
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        let (status, body) = ana
            .post("/api/issues", json!({"project": "ZIR", "title": "First"}))
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        let issue = body["issue"]["key"].as_str().unwrap().to_string();
        let text = format!("Look, @{{{}}}", ana.id);
        let (status, body) = bo
            .post(
                &format!("/api/issues/{issue}/comments"),
                json!({"body": text}),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        let comment = body["comment"]["id"].as_str().unwrap().to_string();
        World {
            ana,
            bo,
            bot,
            issue,
            comment,
        }
    }
}

fn error_code(body: &Value) -> &str {
    body["error"]["code"].as_str().unwrap_or_default()
}

#[tokio::test]
async fn a_human_reads_their_inbox_rows() {
    let w = World::new().await;

    let (status, body) = w.ana.get(INBOX).await;

    assert_eq!(status, StatusCode::OK, "{body}");
    let row = &body["rows"][0];
    let seq = row["latest"]["seq"].as_i64().unwrap();
    let at = row["latest"]["at"].as_i64().unwrap();
    let notification = json!({
        "seq": seq, "at": at, "actor": w.bo.id, "kind": "mention", "comment_id": w.comment,
    });
    assert_eq!(
        row,
        &json!({
            "issue_key": w.issue,
            "workspace": "zirkular",
            "latest": notification,
            "text": format!("Look, @{{{}}}", w.ana.id),
            "count": 1,
            "unread": true,
            "read_through": 0,
            "archived_through": 0,
            "notifications": [notification],
        })
    );
    let (_, theirs) = w.bo.get(INBOX).await;
    assert_eq!(theirs, json!({"rows": []}));
}

#[tokio::test]
async fn setting_marks_answers_the_rows_and_the_actors_event() {
    let w = World::new().await;
    let (_, body) = w.ana.get(INBOX).await;
    let seq = body["rows"][0]["latest"]["seq"].as_i64().unwrap();
    let key = w.issue.to_lowercase();

    let (status, body) = w
        .ana
        .post(
            MARKS,
            json!({"marks": [{"issue_key": key, "read_through": seq, "archived_through": 0}]}),
        )
        .await;

    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["rows"][0]["unread"], json!(false));
    assert_eq!(body["rows"][0]["read_through"], json!(seq));
    let event = &body["events"][0];
    assert_eq!(event["kind"], json!("inbox.marked"));
    assert_eq!(event["actor"], json!(w.ana.id));
    assert_eq!(event["issue_key"], Value::Null);
    assert_eq!(
        event["payload"],
        json!({"marks": [{"issue_key": w.issue, "read_through": seq, "archived_through": 0}]})
    );

    let (_, body) = w
        .ana
        .post(
            MARKS,
            json!({"marks": [{"issue_key": w.issue, "read_through": seq, "archived_through": seq}]}),
        )
        .await;
    assert_eq!(body["rows"], json!([]));
    let (_, body) = w.ana.get(INBOX).await;
    assert_eq!(body["rows"], json!([]));
}

#[tokio::test]
async fn bad_marks_are_refused_with_a_teaching_error() {
    let w = World::new().await;
    let mark = |key: &str, read: i64| json!({"marks": [{"issue_key": key, "read_through": read, "archived_through": 0}]});
    let cases = [
        (json!({"marks": []}), StatusCode::BAD_REQUEST, "invalid"),
        (mark(&w.issue, -1), StatusCode::BAD_REQUEST, "invalid"),
        (mark("ZIR-99", 0), StatusCode::NOT_FOUND, "not_found"),
        (
            json!({"marks": [{"issue_key": w.issue, "read_through": 0, "archived_through": 0, "x": 1}]}),
            StatusCode::BAD_REQUEST,
            "invalid",
        ),
        (
            json!({"marks": [], "extra": true}),
            StatusCode::BAD_REQUEST,
            "invalid",
        ),
    ];
    for (body, status, code) in cases {
        let (got, answer) = w.ana.post(MARKS, body.clone()).await;
        assert_eq!(
            (got, error_code(&answer)),
            (status, code),
            "{body} → {answer}"
        );
        let message = answer["error"]["message"].as_str().unwrap_or_default();
        assert!(!message.is_empty(), "{body} → {answer}");
    }
}

#[tokio::test]
async fn an_agent_has_no_inbox() {
    let w = World::new().await;

    let (status, body) = w.bot.get(INBOX).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "human_only")
    );

    let marks =
        json!({"marks": [{"issue_key": w.issue, "read_through": 0, "archived_through": 0}]});
    let (status, body) = w.bot.post(MARKS, marks).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "human_only")
    );
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}
