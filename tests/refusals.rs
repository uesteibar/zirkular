//! What a refused request, and an answer that needs a second look, say to whoever
//! sent it: through the real router, over REST and over MCP.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use axum::Router;
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::router;
use zirkular::store::SqliteStore;

/// Words of the parser underneath. No message a caller reads holds one.
const INTERNAL_WORDS: [&str; 9] = [
    "deserialize",
    "variant`",
    "struct",
    "sequence",
    "i64",
    "usize",
    "u64",
    " at line ",
    "Failed to",
];

struct World {
    app: Router,
    store: Arc<SqliteStore>,
}

struct Agent {
    token: String,
}

impl World {
    fn new() -> World {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        World {
            app: router(store.clone()),
            store,
        }
    }

    fn agent(&self, name: &str) -> Agent {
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
        let id = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::mint_token(&*self.store, &id, 1).unwrap();
        Agent { token }
    }

    async fn raw(
        &self,
        who: &Agent,
        method: &str,
        path: &str,
        body: Option<String>,
    ) -> (StatusCode, header::HeaderMap, Value) {
        let mut request = Request::builder()
            .method(method)
            .uri(path)
            .header(header::HOST, "localhost")
            .header(header::AUTHORIZATION, format!("Bearer {}", who.token))
            .header(header::ACCEPT, "application/json, text/event-stream");
        if body.is_some() {
            request = request.header(header::CONTENT_TYPE, "application/json");
        }
        let response = self
            .app
            .clone()
            .oneshot(
                request
                    .body(body.map_or_else(Body::empty, Body::from))
                    .unwrap(),
            )
            .await
            .unwrap();
        let (status, headers) = (response.status(), response.headers().clone());
        let bytes = response.into_body().collect().await.unwrap().to_bytes();
        let value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        (status, headers, value)
    }

    async fn call(
        &self,
        who: &Agent,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> (StatusCode, Value) {
        let (status, _, value) = self
            .raw(who, method, path, body.map(|b| b.to_string()))
            .await;
        (status, value)
    }

    /// The tool's answer, and whether it is an error.
    async fn tool(&self, who: &Agent, name: &str, arguments: Value) -> (bool, Value) {
        let request = json!({"jsonrpc": "2.0", "id": 1, "method": "tools/call",
            "params": {"name": name, "arguments": arguments}});
        let (status, value) = self.call(who, "POST", "/mcp", Some(request)).await;
        assert_eq!(status, StatusCode::OK, "{value}");
        let result = &value["result"];
        let text = result["content"][0]["text"]
            .as_str()
            .expect("a tool answer");
        (
            result["isError"].as_bool().unwrap_or(false),
            serde_json::from_str(text).unwrap(),
        )
    }

    /// A project with one issue: the project's id and the issue's key.
    async fn issue(&self, who: &Agent) -> (String, String) {
        let (status, body) = self
            .call(
                who,
                "POST",
                "/api/projects",
                Some(json!({"key": "ACME", "name": "Acme"})),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        let project = body["project"]["id"].as_str().unwrap().to_string();
        let (status, body) = self
            .call(
                who,
                "POST",
                "/api/issues",
                Some(json!({"project_id": project, "title": "Acme signup page"})),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        (project, body["issue"]["key"].as_str().unwrap().to_string())
    }
}

fn message(body: &Value) -> &str {
    body["error"]["message"].as_str().unwrap_or_default()
}

/// Collects what is wrong with a refusal, so one run shows every miss.
fn check(misses: &mut Vec<String>, what: &str, body: &Value, expected: &[&str]) {
    let said = message(body);
    for part in expected {
        if !said.contains(part) {
            misses.push(format!("{what}: `{part}` is not in {body}"));
        }
    }
    for word in INTERNAL_WORDS {
        if said.contains(word) {
            misses.push(format!("{what}: says `{word}`: {said}"));
        }
    }
}

const STATUSES: &str = "backlog, todo, in_progress, waiting, in_review, done, canceled";

#[tokio::test]
async fn a_refused_request_says_which_field_what_was_sent_and_what_is_valid() {
    let w = World::new();
    let forge = w.agent("Forge");
    let (_, key) = w.issue(&forge).await;
    let issue = format!("/api/issues/{key}");
    let requests = format!("{issue}/requests");
    let ask = |blocks: Value| json!({"to": "m_x", "title": "Pick", "blocks": blocks}).to_string();

    // (method, path, body, what the message holds)
    let cases: Vec<(&str, String, Option<String>, Vec<&str>)> = vec![
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"status": "Todo"}"#.into()),
            vec![r#"status: "Todo" is not one of "#, STATUSES],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"labels": "bug"}"#.into()),
            vec![r#"labels: "bug" is not a list"#],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"title": 7}"#.into()),
            vec!["title: 7 is not text"],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"state": "todo"}"#.into()),
            vec!["state is not a field here", "`status`"],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"title": "#.into()),
            vec!["the body is not valid JSON", "line 1"],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"["a"]"#.into()),
            vec!["the body", "is not an object"],
        ),
        (
            "PATCH",
            issue.clone(),
            Some(r#"{"add_links": [{"url": 3}]}"#.into()),
            vec!["add_links[0]"],
        ),
        (
            "POST",
            format!("{issue}/comments"),
            Some("{}".into()),
            vec!["`body` is missing"],
        ),
        (
            "POST",
            format!("{issue}/claim"),
            Some(r#"{"session": "s", "ttl_secs": "an hour"}"#.into()),
            vec![r#"ttl_secs: "an hour" is not a whole number"#],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(json!([{"type": "choice", "options": ["a", "b"]}]))),
            vec![r#"blocks[0].options[0]: "a" is not an object"#, "`label`"],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(
                json!([{"type": "choice", "label": "a", "options": [{"label": "x"}, "a"]}]),
            )),
            vec![r#"blocks[0].options[1]: "a" is not an object"#],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(
                json!([{"type": "text", "text": "hi"}, {"type": "choice", "options": [{"label": "x"}, {"detail": "d"}]}]),
            )),
            vec!["`blocks[1].options[1].label` is missing"],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(
                json!([{"type": "choice", "options": [{"label": "x", "note": "n"}]}]),
            )),
            vec!["blocks[0].options[0].note is not a field here", "`label`"],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(json!([{"type": "number", "min": "low", "max": 3}]))),
            vec![r#"blocks[0].min: "low" is not a number"#],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(json!([{"type": "chooser"}]))),
            vec![r#"blocks[0].type: "chooser" is not one of text, image"#],
        ),
        (
            "POST",
            requests.clone(),
            Some(ask(json!(["choose"]))),
            vec![r#"blocks[0]: "choose" is not an object"#],
        ),
        (
            "GET",
            "/api/issues?claimed=yes".into(),
            None,
            vec![r#"claimed: "yes" is not true or false"#],
        ),
        (
            "GET",
            "/api/me/events?limit=ten".into(),
            None,
            vec![r#"limit: "ten" is not a whole number"#],
        ),
        (
            "GET",
            "/api/me/events?after=-x".into(),
            None,
            vec![r#"after: "-x" is not a whole number"#],
        ),
        (
            "GET",
            "/api/issues?stauts=todo".into(),
            None,
            vec!["stauts is not a field here", "`status`"],
        ),
        (
            "GET",
            "/api/sync?after=ten".into(),
            None,
            vec![r#"after: "ten" is not a whole number"#],
        ),
        (
            "GET",
            "/api/issues?status=todo&status=done".into(),
            None,
            vec!["status is there more than once"],
        ),
    ];

    let mut misses = vec![];
    for (method, path, body, expected) in cases {
        let what = format!("{method} {path} {}", body.clone().unwrap_or_default());
        let (status, _, answer) = w.raw(&forge, method, &path, body).await;
        if status != StatusCode::BAD_REQUEST || answer["error"]["code"] != "invalid" {
            misses.push(format!("{what}: {status} {answer}"));
        }
        check(&mut misses, &what, &answer, &expected);
    }

    // (tool, arguments, what the message holds)
    let tools: Vec<(&str, Value, Vec<&str>)> = vec![
        (
            "move_issue",
            json!({"key": key, "status": "Todo"}),
            vec![r#"status: "Todo" is not one of "#, STATUSES],
        ),
        (
            "move_issue",
            json!({"status": "todo"}),
            vec!["`key` is missing"],
        ),
        (
            "move_issue",
            json!({"key": key, "state": "todo"}),
            vec!["state is not a field here", "`status`"],
        ),
        ("move_issue", json!({"key": 7}), vec!["key: 7 is not text"]),
        (
            "get_feed",
            json!({"limit": "ten"}),
            vec![r#"limit: "ten" is not a whole number"#],
        ),
        (
            "get_feed",
            json!({"limit": -1}),
            vec!["limit: -1 is not a whole number of 0 or more"],
        ),
        (
            "list_issues",
            json!({"claimed": "yes"}),
            vec![r#"claimed: "yes" is not true or false"#],
        ),
        (
            "ask_human",
            json!({"key": key, "to": "m_x", "title": "Pick", "blocks": [{"type": "choice", "options": ["a", "b"]}]}),
            vec![r#"blocks[0].options[0]: "a" is not an object"#],
        ),
        (
            "ask_human",
            json!({"key": key, "to": "m_x", "title": "Pick", "blocks": "one"}),
            vec![r#"blocks: "one" is not a list"#],
        ),
        (
            "update_issue",
            json!({"key": key, "add_links": [{"relation": "blocked", "key": "ACME-2"}]}),
            vec![r#"add_links[0].relation: "blocked" is not one of "#],
        ),
    ];
    for (name, arguments, expected) in tools {
        let what = format!("{name} {arguments}");
        let (is_error, answer) = w.tool(&forge, name, arguments).await;
        if !is_error || answer["error"]["code"] != "invalid" {
            misses.push(format!("{what}: {answer}"));
        }
        check(&mut misses, &what, &answer, &expected);
    }
    assert!(misses.is_empty(), "\n{}", misses.join("\n"));
}

#[tokio::test]
async fn an_unknown_status_gets_the_same_words_everywhere() {
    let w = World::new();
    let forge = w.agent("Forge");
    let (project, key) = w.issue(&forge).await;
    let expected = format!(r#"status: "Todo" is not one of {STATUSES}"#);

    let rest = [
        ("GET", "/api/issues?status=Todo".to_string(), None),
        (
            "PATCH",
            format!("/api/issues/{key}"),
            Some(json!({"status": "Todo"})),
        ),
        (
            "POST",
            format!("/api/issues/{key}/move"),
            Some(json!({"status": "Todo"})),
        ),
        (
            "POST",
            "/api/issues".to_string(),
            Some(json!({"project_id": project, "title": "Acme", "status": "Todo"})),
        ),
    ];
    for (method, path, body) in rest {
        let (_, answer) = w.call(&forge, method, &path, body).await;
        assert_eq!(message(&answer), expected, "{method} {path}");
    }
    let tools = [
        ("list_issues", json!({"status": "Todo"})),
        ("update_issue", json!({"key": key, "status": "Todo"})),
        ("move_issue", json!({"key": key, "status": "Todo"})),
        (
            "create_issue",
            json!({"project": "ACME", "title": "Acme", "status": "Todo"}),
        ),
    ];
    for (name, arguments) in tools {
        let (_, answer) = w.tool(&forge, name, arguments).await;
        assert_eq!(message(&answer), expected, "{name}");
    }
}
