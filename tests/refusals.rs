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
            vec!["limit must be from 1 to 500, not -1"],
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

impl World {
    /// A human who can be named in a mention, as an agent's workspace sees them.
    fn human(&self, name: &str) -> String {
        let events = apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: format!("{}@acme.example", name.to_lowercase()),
                role: None,
                password_hash: "not a hash".into(),
            },
        )
        .unwrap();
        events[0].payload["id"].as_str().unwrap().to_string()
    }
}

#[tokio::test]
async fn a_claim_refusal_names_the_holder_and_the_time() {
    let w = World::new();
    let (forge, scout) = (w.agent("Forge"), w.agent("Scout"));
    let (_, key) = w.issue(&forge).await;
    let claim = format!("/api/issues/{key}/claim");
    let (status, held) = w
        .call(&forge, "POST", &claim, Some(json!({"session": "qa:a"})))
        .await;
    assert_eq!(status, StatusCode::OK, "{held}");

    let (status, refused) = w
        .call(&scout, "POST", &claim, Some(json!({"session": "qa:b"})))
        .await;
    assert_eq!(status, StatusCode::CONFLICT);
    assert_eq!(refused["error"]["code"], "claimed");
    let holder = &refused["error"]["holder"];
    let until = jiff::Timestamp::from_millisecond(holder["expires_at"].as_i64().unwrap())
        .unwrap()
        .strftime("%Y-%m-%d %H:%M UTC");
    assert_eq!(
        message(&refused),
        format!("claimed by Forge (session qa:a) until {until}")
    );

    let (is_error, through_tool) = w
        .tool(
            &scout,
            "claim_issue",
            json!({"key": key, "session": "qa:b"}),
        )
        .await;
    assert!(is_error);
    assert_eq!(message(&through_tool), message(&refused));
}

#[tokio::test]
async fn an_unknown_member_epic_or_label_says_where_to_find_the_right_one() {
    let w = World::new();
    let forge = w.agent("Forge");
    let (project, key) = w.issue(&forge).await;
    let issue = format!("/api/issues/{key}");
    const MEMBERS: &str = "`get_workspace` or `GET /api/members`";
    const EPICS: &str = "`GET /api/projects/{id}/epics`";
    const LABELS: &str = "`get_workspace` or `GET /api/labels`";

    let cases: Vec<(&str, String, Option<Value>, &str, &str)> = vec![
        (
            "PATCH",
            issue.clone(),
            Some(json!({"assignee_id": "Jon"})),
            "assignee Jon is not",
            MEMBERS,
        ),
        (
            "PATCH",
            issue.clone(),
            Some(json!({"assignee_id": " "})),
            r#"assignee " " is not"#,
            MEMBERS,
        ),
        (
            "POST",
            "/api/issues".into(),
            Some(json!({"project_id": project, "title": "T", "assignee_id": "Jon"})),
            "assignee Jon",
            MEMBERS,
        ),
        (
            "GET",
            "/api/issues?assignee=Jon".into(),
            None,
            "member Jon not found",
            MEMBERS,
        ),
        (
            "GET",
            "/api/issues?assignee=".into(),
            None,
            r#"member "" not found"#,
            MEMBERS,
        ),
        (
            "POST",
            format!("{issue}/requests"),
            Some(json!({"to": "Jon", "title": "T", "blocks": [{"type": "text", "text": "A"}]})),
            "Jon is not an active human",
            MEMBERS,
        ),
        (
            "PATCH",
            issue.clone(),
            Some(json!({"epic_id": "Launch"})),
            "epic Launch not found",
            EPICS,
        ),
        (
            "GET",
            "/api/issues?epic=Launch".into(),
            None,
            "epic Launch not found",
            EPICS,
        ),
        (
            "PATCH",
            "/api/epics/Launch".into(),
            Some(json!({"name": "x"})),
            "epic Launch not found",
            EPICS,
        ),
        (
            "GET",
            "/api/issues?label=nope".into(),
            None,
            "label nope not found",
            LABELS,
        ),
        (
            "PATCH",
            issue.clone(),
            Some(json!({"add_labels": ["nope"]})),
            "label nope does not exist",
            LABELS,
        ),
        (
            "GET",
            "/api/pulse?tz=UTC&members=Jon".into(),
            None,
            "member Jon not found",
            MEMBERS,
        ),
    ];
    let mut misses = vec![];
    for (method, path, body, wrong, look) in cases {
        let (status, refusal) = w.call(&forge, method, &path, body.clone()).await;
        assert!(status.is_client_error(), "{method} {path}: {refusal}");
        check(
            &mut misses,
            &format!("{method} {path} {body:?}"),
            &refusal,
            &[wrong, look],
        );
    }

    let tools = [
        (
            "update_issue",
            json!({"key": key, "assignee_id": "Jon"}),
            MEMBERS,
        ),
        ("list_issues", json!({"assignee": "Jon"}), MEMBERS),
        (
            "update_issue",
            json!({"key": key, "epic_id": "Launch"}),
            EPICS,
        ),
        ("update_epic", json!({"epic": "Launch", "name": "x"}), EPICS),
        ("list_issues", json!({"label": "nope"}), LABELS),
    ];
    for (name, arguments, look) in tools {
        let (is_error, refusal) = w.tool(&forge, name, arguments.clone()).await;
        assert!(is_error, "{name}: {refusal}");
        check(
            &mut misses,
            &format!("{name} {arguments}"),
            &refusal,
            &[look],
        );
    }
    assert!(misses.is_empty(), "{}", misses.join("\n"));
}

#[tokio::test]
async fn a_name_written_without_braces_is_saved_and_answered_with_a_hint() {
    let w = World::new();
    let forge = w.agent("Forge");
    w.agent("Scout");
    let ane = w.human("Ane");
    let (project, key) = w.issue(&forge).await;
    let comments = format!("/api/issues/{key}/comments");
    let form = format!("@{{{ane}}}");

    let told = "@Ane please look";
    let (status, answer) = w
        .call(&forge, "POST", &comments, Some(json!({"body": told})))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{answer}");
    assert_eq!(answer["comment"]["body"], told);
    assert_eq!(answer["comment"]["mentions"], json!([]));
    let hint = answer["hint"].as_str().expect("a hint");
    assert!(hint.contains(&form) && hint.contains("@Ane"), "{hint}");

    let (_, through_tool) = w
        .tool(
            &forge,
            "add_comment",
            json!({"key": key, "body": "ask @ane, then ship"}),
        )
        .await;
    assert!(
        through_tool["hint"]
            .as_str()
            .is_some_and(|h| h.contains(&form)),
        "{through_tool}"
    );

    let silent = [
        format!("{form} please look"),
        format!("{form}: @Ane is you"),
        "`@Ane` is the form to avoid".to_string(),
        "```\n@Ane\n```".to_string(),
        "~~~text\nhi @Ane\n~~~".to_string(),
        "text\n\n    @Ane in a block".to_string(),
        "write to team@ane.example or bot@Ane".to_string(),
        "@Anette and @Ane-bot are not Ane".to_string(),
        "@Nobody, please look".to_string(),
    ];
    for body in silent {
        let (_, answer) = w
            .call(&forge, "POST", &comments, Some(json!({"body": body})))
            .await;
        assert!(answer.get("hint").is_none(), "{body:?}: {answer}");
    }

    let described = json!({"project_id": project, "title": "T", "description": "For @Ane."});
    let (_, created) = w.call(&forge, "POST", "/api/issues", Some(described)).await;
    assert!(created["hint"].is_string(), "{created}");
    let issue = format!("/api/issues/{}", created["issue"]["key"].as_str().unwrap());
    let kept = json!({"description": "For @Ane. And more."});
    let (status, answer) = w.call(&forge, "PATCH", &issue, Some(kept)).await;
    assert_eq!(status, StatusCode::OK, "{answer}");
    assert!(answer.get("hint").is_none(), "{answer}");
    let added = json!({"description": "For @Ane. And @Scout."});
    let (_, answer) = w.call(&forge, "PATCH", &issue, Some(added)).await;
    let hint = answer["hint"].as_str().expect("a hint");
    assert!(hint.contains("@Scout") && !hint.contains("@Ane"), "{hint}");

    let (_, through_tool) = w
        .tool(
            &forge,
            "update_issue",
            json!({"key": key, "description": "@Ane, yours"}),
        )
        .await;
    assert!(through_tool["hint"].is_string(), "{through_tool}");
    let (_, through_tool) = w
        .tool(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T2", "description": "@Ane, yours"}),
        )
        .await;
    assert!(through_tool["hint"].is_string(), "{through_tool}");

    // The note of a create is a comment too.
    let waiting = json!({"project_id": project, "title": "W", "status": "waiting", "note": "a yes, from @Ane"});
    let (_, created) = w.call(&forge, "POST", "/api/issues", Some(waiting)).await;
    assert!(created["hint"].is_string(), "{created}");
}

#[tokio::test]
async fn both_feeds_refuse_a_limit_outside_their_range_alike() {
    let w = World::new();
    let forge = w.agent("Forge");
    let (project, _) = w.issue(&forge).await;
    let feeds = [
        "/api/me/events".to_string(),
        format!("/api/projects/{project}/events"),
    ];
    for limit in [0, -1, 501] {
        let said = format!(
            "limit must be from 1 to 500, not {limit}: leave it out for 100, and read on with \
             after set to next"
        );
        for feed in &feeds {
            let (status, body) = w
                .call(&forge, "GET", &format!("{feed}?limit={limit}"), None)
                .await;
            assert_eq!(status, StatusCode::BAD_REQUEST, "{feed} {limit}: {body}");
            assert_eq!(message(&body), said, "{feed}");
        }
    }
    for feed in &feeds {
        let (status, body) = w
            .call(&forge, "GET", &format!("{feed}?limit=500"), None)
            .await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }
    let (is_error, refusal) = w.tool(&forge, "get_feed", json!({"limit": 0})).await;
    assert!(is_error, "{refusal}");
}

#[tokio::test]
async fn every_refusal_of_the_api_is_the_same_envelope() {
    let w = World::new();
    let forge = w.agent("Forge");
    w.issue(&forge).await;
    let (status, headers, body) = w.raw(&forge, "DELETE", "/api/issues", None).await;
    assert_eq!(status, StatusCode::METHOD_NOT_ALLOWED);
    assert_eq!(headers[header::ALLOW], "GET,HEAD,POST");
    assert_eq!(body["error"]["code"], "method_not_allowed", "{body}");
    assert!(message(&body).contains("GET, HEAD, POST"), "{body}");

    // A path that is not UTF-8 once decoded.
    let (status, _, body) = w.raw(&forge, "GET", "/api/issues/%FF", None).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    assert_eq!(body["error"]["code"], "invalid", "{body}");
}

#[tokio::test]
async fn the_writer_is_not_hinted_at_their_own_name() {
    let w = World::new();
    let forge = w.agent("Forge");
    let ane = w.human("Ane");
    let (_, key) = w.issue(&forge).await;
    let comments = format!("/api/issues/{key}/comments");

    let own = json!({"body": "@Forge starts here"});
    let (status, answer) = w.call(&forge, "POST", &comments, Some(own)).await;
    assert_eq!(status, StatusCode::CREATED, "{answer}");
    assert!(answer.get("hint").is_none(), "{answer}");

    let both = json!({"body": "@Forge asks @Ane"});
    let (_, answer) = w.call(&forge, "POST", &comments, Some(both)).await;
    let hint = answer["hint"].as_str().expect("a hint");
    assert!(
        hint.contains(&format!("@{{{ane}}}")) && !hint.contains("@Forge"),
        "{hint}"
    );
}

/// The write is committed before the hint is looked up: a caller told it
/// failed would send it again.
#[tokio::test]
async fn a_hint_that_cannot_be_looked_up_does_not_fail_the_write() {
    let home = tempfile::tempdir().unwrap();
    let database = home.path().join("zirkular.db");
    let store = Arc::new(SqliteStore::open(&database).unwrap());
    let w = World {
        app: router(store.clone()),
        store,
    };
    let forge = w.agent("Forge");
    let ane = w.human("Ane");
    let (project, key) = w.issue(&forge).await;
    // A member row the list of members cannot read. The writes here never
    // load it: only the lookup for the hint does.
    let broken = rusqlite::Connection::open(&database).unwrap();
    let rows = broken
        .execute("UPDATE members SET avatar = x'00' WHERE id = ?1", [&ane])
        .unwrap();
    assert_eq!(rows, 1);

    let issue = format!("/api/issues/{key}");
    let writes = [
        (
            "POST",
            format!("{issue}/comments"),
            json!({"body": "@Ane please look"}),
            StatusCode::CREATED,
        ),
        (
            "POST",
            "/api/issues".to_string(),
            json!({"project_id": project, "title": "T", "description": "For @Ane."}),
            StatusCode::CREATED,
        ),
        (
            "PATCH",
            issue.clone(),
            json!({"description": "For @Ane."}),
            StatusCode::OK,
        ),
    ];
    for (method, path, body, expected) in writes {
        let (status, answer) = w.call(&forge, method, &path, Some(body)).await;
        assert_eq!(status, expected, "{method} {path}: {answer}");
        assert!(answer.get("hint").is_none(), "{answer}");
    }
}
