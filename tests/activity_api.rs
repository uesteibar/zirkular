//! What the agents do now (law 42): who reports it, who reads it, and the
//! message on the sync stream.

use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tokio::time::timeout;
use tower::ServiceExt;
use zirkular::activity::{ActivityState, Report};
use zirkular::apply::apply_to;
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::SqliteStore;

/// Longer than the stream takes to look again.
const QUIET: Duration = Duration::from_millis(900);
const WAIT: Duration = Duration::from_secs(10);

/// Someone signed in to one running server.
#[derive(Clone)]
struct Client {
    state: AppState,
    header: (header::HeaderName, String),
    id: String,
}

impl Client {
    async fn send(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> axum::response::Response {
        let (name, value) = &self.header;
        let req = Request::builder()
            .method(method)
            .uri(path)
            .header(name, value)
            .header(header::CONTENT_TYPE, "application/json")
            .body(body.map_or_else(Body::empty, |b| Body::from(b.to_string())))
            .unwrap();
        router_with(self.state.clone()).oneshot(req).await.unwrap()
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let res = self.send(method, path, body).await;
        let status = res.status();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap_or_default())
    }

    async fn ok(&self, method: &str, path: &str, body: Option<Value>) -> Value {
        let (status, answer) = self.call(method, path, body).await;
        assert!(status.is_success(), "{method} {path}: {status} {answer}");
        answer
    }

    async fn report(&self, key: &str, body: Value) -> (StatusCode, Value) {
        let path = format!("/api/issues/{key}/activity");
        self.call("PUT", &path, Some(body)).await
    }

    async fn working(&self, key: &str) -> Value {
        let (status, answer) = self.report(key, json!({"state": "working"})).await;
        assert_eq!(status, StatusCode::OK, "{answer}");
        answer["activity"].clone()
    }

    /// The activity of an issue, as its page and the list both say it.
    async fn activity(&self, key: &str) -> Value {
        let page = self.ok("GET", &format!("/api/issues/{key}"), None).await;
        let list = self.ok("GET", "/api/issues", None).await;
        let listed = (list.as_array().unwrap().iter())
            .find(|issue| issue["key"] == key)
            .unwrap();
        assert_eq!(page["issue"].get("activity"), listed.get("activity"));
        page["issue"]["activity"].clone()
    }

    async fn stream(&self, query: &str) -> Stream {
        let head = self.state.store.head_seq().unwrap();
        self.stream_after(head, query).await
    }

    async fn stream_after(&self, seq: i64, query: &str) -> Stream {
        let path = format!("/api/sync?after={seq}{query}");
        let res = self.send("GET", &path, None).await;
        assert_eq!(res.status(), StatusCode::OK);
        Stream {
            body: res.into_body(),
            text: String::new(),
        }
    }
}

struct Stream {
    body: Body,
    text: String,
}

impl Stream {
    /// The keys in the next set of activities, which is the next message.
    /// Sorted: the server's order goes by project ids, which are random.
    async fn next_set(&mut self) -> Vec<String> {
        let set = self.next_activities().await;
        let mut keys: Vec<String> = (set.as_array().unwrap().iter())
            .map(|shown| shown["issue_key"].as_str().unwrap().to_string())
            .collect();
        keys.sort();
        keys
    }

    async fn next_activities(&mut self) -> Value {
        let message = self.next_message().await;
        let data = message
            .strip_prefix("event: activity\ndata: ")
            .unwrap_or_else(|| panic!("not a set of activities, or it has an id: {message}"));
        let mut set: Value = serde_json::from_str(data).unwrap();
        set["activities"].take()
    }

    async fn next_message(&mut self) -> String {
        let read = timeout(WAIT, async {
            while !self.text.contains("\n\n") {
                let frame = self.body.frame().await.unwrap().unwrap();
                self.text
                    .push_str(std::str::from_utf8(&frame.into_data().unwrap()).unwrap());
            }
        });
        read.await.expect("the stream went quiet");
        let (message, rest) = self.text.split_once("\n\n").unwrap();
        let (message, rest) = (message.to_string(), rest.to_string());
        self.text = rest;
        message
    }

    /// Everything the stream sends until it goes quiet.
    async fn rest(mut self) -> String {
        while let Ok(Some(Ok(frame))) = timeout(QUIET, self.body.frame()).await {
            self.text
                .push_str(std::str::from_utf8(&frame.into_data().unwrap()).unwrap());
        }
        self.text
    }
}

/// Workspace `zirkular` has Ada and Cleo, and the agents Forge and Scout; `home` has Bob
/// alone. Forge is assigned ZIR-1 (open to all), SEC-1 (closed to Scout) and the first
/// issue of Ada's personal project.
struct World {
    ada: Client,
    cleo: Client,
    bob: Client,
    forge: Client,
    scout: Client,
    /// The key of the issue in Ada's personal project.
    personal: String,
}

fn join(state: &AppState, workspace: &str, name: &str, human: bool) -> Client {
    let command = match human {
        true => Command::JoinHuman {
            name: name.into(),
            email: format!("{name}@example.com"),
            role: None,
            password_hash: "x".into(),
        },
        false => Command::JoinAgent {
            name: name.into(),
            avatar: "orbit".into(),
            avatar_image: None,
        },
    };
    let events = apply_to(&*state.store, &Actor::System, Some(workspace), command).unwrap();
    let id = events[0].payload["id"].as_str().unwrap().to_string();
    let header = match human {
        true => {
            let session = auth::start_session(&*state.store, &id, zirkular::now_ms()).unwrap();
            (header::COOKIE, format!("{SESSION_COOKIE}={session}"))
        }
        false => {
            let token = auth::mint_token(&*state.store, &id, 1).unwrap();
            (header::AUTHORIZATION, format!("Bearer {token}"))
        }
    };
    Client {
        state: state.clone(),
        header,
        id,
    }
}

async fn world() -> World {
    let state = AppState::new(Arc::new(SqliteStore::open_in_memory().unwrap()));
    let ada = join(&state, "zirkular", "Ada", true);
    let cleo = join(&state, "zirkular", "Cleo", true);
    let forge = join(&state, "zirkular", "Forge", false);
    let scout = join(&state, "zirkular", "Scout", false);
    let home = json!({"name": "Home", "slug": "home"});
    ada.ok("POST", "/api/workspaces", Some(home)).await;
    let bob = join(&state, "home", "Bob", true);
    let here = |path: &str| format!("{path}?workspace=zirkular");
    for key in ["ZIR", "SEC"] {
        let project = json!({"key": key, "name": key});
        ada.ok("POST", &here("/api/projects"), Some(project)).await;
    }
    let only_forge = json!({"agent_access": "selected", "agents": [forge.id]});
    ada.ok("PATCH", &here("/api/projects/SEC"), Some(only_forge))
        .await;
    let own = (state.store.projects().unwrap().into_iter())
        .find(|p| p.owner_id.as_deref() == Some(&ada.id) && p.key.starts_with("ADA"))
        .unwrap();
    let let_in = json!({"invite": [forge.id]});
    let path = here(&format!("/api/projects/{}", own.id));
    ada.ok("PATCH", &path, Some(let_in)).await;
    for project in ["ZIR", "SEC", &own.key] {
        let issue = json!({"project": project, "title": "T", "assignee_id": forge.id,
                           "status": "in_progress"});
        ada.ok("POST", &here("/api/issues"), Some(issue)).await;
    }
    World {
        personal: format!("{}-1", own.key),
        ada,
        cleo,
        bob,
        forge,
        scout,
    }
}

#[tokio::test]
async fn the_agent_of_an_issue_reports_and_every_reader_sees_it() {
    let World { forge, cleo, .. } = world().await;
    assert!(cleo.activity("ZIR-1").await.is_null());

    let before = zirkular::now_ms();
    let first = forge.working("zir-1").await;
    let since = first["since"].as_i64().unwrap();
    assert!(since >= before);
    assert_eq!(first["expires_at"], since + 300_000);
    assert_eq!(cleo.activity("ZIR-1").await, first);

    // The same state again keeps `since`; another state starts over.
    tokio::time::sleep(Duration::from_millis(5)).await;
    let renewed = forge.working("ZIR-1").await;
    assert_eq!(renewed["since"], since);
    assert!(renewed["expires_at"].as_i64().unwrap() > since + 300_000);
    let why = "Project limit: 2 sessions at once";
    let queued = json!({"state": "queued", "reason": why, "ttl_secs": 60});
    let (_, answer) = forge.report("ZIR-1", queued).await;
    let queued = cleo.activity("ZIR-1").await;
    assert_eq!(answer["activity"], queued);
    assert_eq!(
        (&queued["state"], &queued["reason"]),
        (&json!("queued"), &json!(why))
    );
    assert!(queued["since"].as_i64().unwrap() > since);

    for _ in 0..2 {
        // Clearing nothing is fine too.
        let path = "/api/issues/ZIR-1/activity";
        assert_eq!(
            forge.call("DELETE", path, None).await.0,
            StatusCode::NO_CONTENT
        );
        assert!(cleo.activity("ZIR-1").await.is_null());
    }
}

#[tokio::test]
async fn nobody_else_reports_and_what_they_cannot_see_is_not_found() {
    let world = world().await;
    let World {
        ada,
        forge,
        scout,
        bob,
        ..
    } = &world;
    forge.working("ZIR-1").await;
    for (who, key, status, code) in [
        (scout, "ZIR-1", 403, "forbidden"),
        (ada, "ZIR-1?workspace=zirkular", 403, "forbidden"),
        (scout, "SEC-1", 404, "not_found"),
        (scout, world.personal.as_str(), 404, "not_found"),
        (bob, "ZIR-1", 404, "not_found"),
    ] {
        let (key, workspace) = key.split_once('?').unwrap_or((key, ""));
        let path = format!("/api/issues/{key}/activity?{workspace}");
        for (method, body) in [("PUT", Some(json!({"state": "queued"}))), ("DELETE", None)] {
            let (got, answer) = who.call(method, &path, body).await;
            assert_eq!(
                (got.as_u16(), &answer["error"]["code"]),
                (status, &json!(code)),
                "{path}"
            );
        }
    }
    assert_eq!(forge.activity("ZIR-1").await["state"], "working");
    // A person an issue is assigned to is no agent.
    let mine = json!({"assignee_id": world.cleo.id});
    forge.ok("PATCH", "/api/issues/ZIR-1", Some(mine)).await;
    let (status, _) = world
        .cleo
        .report("ZIR-1", json!({"state": "working"}))
        .await;
    assert_eq!(status, StatusCode::FORBIDDEN);
}

#[tokio::test]
async fn a_bad_report_is_refused_and_says_what_is_right() {
    let World { forge, .. } = world().await;
    let long = "x".repeat(121);
    for (body, said) in [
        (json!({"state": "busy"}), "working"),
        (json!({}), "state"),
        (json!({"state": "queued", "reason": "a\nb"}), "one line"),
        (json!({"state": "queued", "reason": long}), "120"),
        (json!({"state": "working", "ttl_secs": 29}), "30 to 21600"),
        (
            json!({"state": "working", "ttl_secs": 21_601}),
            "30 to 21600",
        ),
    ] {
        let (status, answer) = forge.report("ZIR-1", body.clone()).await;
        let message = answer["error"]["message"].as_str().unwrap();
        assert_eq!(status, StatusCode::BAD_REQUEST, "{body}: {message}");
        assert!(message.contains(said), "{body}: {message}");
    }
    assert!(forge.activity("ZIR-1").await.is_null());
}

#[tokio::test]
async fn it_ends_with_the_assignment_with_the_issue_and_with_its_time() {
    let World { forge, scout, .. } = world().await;
    let set = |fields: Value| forge.ok("PATCH", "/api/issues/ZIR-1", Some(fields));

    forge.working("ZIR-1").await;
    set(json!({"assignee_id": scout.id})).await;
    assert!(forge.activity("ZIR-1").await.is_null());
    // Its turn may end after the issue went to someone else: taking the report back is no error,
    // and does not take the new agent's.
    let path = "/api/issues/ZIR-1/activity";
    forge.ok("DELETE", path, None).await;
    scout.working("ZIR-1").await;
    assert_eq!(
        forge.call("DELETE", path, None).await.0,
        StatusCode::FORBIDDEN
    );
    assert_eq!(forge.activity("ZIR-1").await["state"], "working");

    // The turn that closes the issue ends later, and clears what is no longer shown.
    scout
        .ok(
            "PATCH",
            "/api/issues/ZIR-1",
            Some(json!({"status": "done"})),
        )
        .await;
    assert!(forge.activity("ZIR-1").await.is_null());
    let (status, answer) = scout.report("ZIR-1", json!({"state": "working"})).await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    assert!(answer["error"]["message"]
        .as_str()
        .unwrap()
        .contains("closed"));
    scout.ok("DELETE", path, None).await;

    let sent = ends_in(&forge, "SEC-1", Duration::from_secs(60));
    assert_eq!(forge.activity("SEC-1").await["state"], "working");
    ends_in(&forge, "SEC-1", Duration::ZERO);
    assert!(forge.activity("SEC-1").await.is_null());
    // The same state after a gap is a new one.
    assert!(forge.working("SEC-1").await["since"].as_i64() > Some(sent));
}

/// `who` reported long enough ago for it to run out after `left`. Returns when.
fn ends_in(who: &Client, key: &str, left: Duration) -> i64 {
    let store = &who.state.store;
    let everywhere = store.workspaces().unwrap();
    let issue = (everywhere.iter())
        .find_map(|w| store.issue_in(&w.id, key).unwrap())
        .unwrap();
    let sent = zirkular::now_ms() + left.as_millis() as i64 - 300_000;
    let report = Report {
        state: ActivityState::Working,
        reason: None,
        ttl_secs: None,
    };
    let member = store.member(&who.id).unwrap().unwrap();
    (who.state.activities)
        .report(&issue, &member, report, sent)
        .unwrap();
    sent
}

#[tokio::test]
async fn a_report_leaves_the_log_and_the_read_model_as_they_were_and_a_restart_forgets_it() {
    let World { forge, .. } = world().await;
    let store = forge.state.store.clone();
    let whole = || (store.head_seq().unwrap(), store.snapshot().unwrap());
    let before = whole();
    forge.working("ZIR-1").await;
    forge.report("ZIR-1", json!({"state": "queued"})).await;
    assert_eq!(whole(), before);
    let snapshot = forge.ok("GET", "/api/snapshot", None).await;
    assert!(!snapshot.to_string().contains("activity"));

    let restarted = Client {
        state: AppState::new(store),
        ..forge
    };
    assert!(restarted.activity("ZIR-1").await.is_null());
}

// ---- the sync stream ----

#[tokio::test]
async fn a_stream_that_asks_gets_the_whole_set_first_and_at_each_change() {
    let World {
        ada, forge, scout, ..
    } = world().await;
    let mut stream = ada.stream("&activity=1").await;
    assert_eq!(stream.next_set().await, [""; 0]);

    let sent = forge.working("ZIR-1").await;
    let shown = stream.next_activities().await;
    let mut expected = sent.clone();
    let project = &ada
        .ok("GET", "/api/issues/ZIR-1?workspace=zirkular", None)
        .await["issue"]["project_id"];
    for (field, value) in [
        ("project_id", project),
        ("issue_key", &json!("ZIR-1")),
        ("member", &json!(forge.id)),
    ] {
        expected[field] = value.clone();
    }
    assert_eq!(shown, json!([expected]));

    ends_in(&forge, "SEC-1", Duration::from_secs(2));
    assert_eq!(stream.next_set().await, ["SEC-1", "ZIR-1"]);
    // It runs out with nobody writing anything.
    assert_eq!(stream.next_set().await, ["ZIR-1"]);
    forge.ok("DELETE", "/api/issues/ZIR-1/activity", None).await;
    assert_eq!(stream.next_set().await, [""; 0]);

    // One opened later starts with what there is.
    forge.working("ZIR-1").await;
    let mut late = scout.stream("&activity=1").await;
    assert_eq!(late.next_set().await, ["ZIR-1"]);
    assert_eq!(late.rest().await, "");
}

#[tokio::test]
async fn activities_between_events_never_move_the_cursor() {
    let World { forge, scout, .. } = world().await;
    let head = || forge.state.store.head_seq().unwrap();
    forge.working("ZIR-1").await;
    let mut stream = scout.stream("&activity=1").await;
    assert_eq!(stream.next_set().await, ["ZIR-1"]);

    // An event this reader may not see, and a set that says it was passed.
    let title = Some(json!({"title": "Changed"}));
    forge.ok("PATCH", "/api/issues/SEC-1", title.clone()).await;
    let hidden = head();
    forge.report("ZIR-1", json!({"state": "queued"})).await;
    assert_eq!(stream.next_activities().await[0]["state"], "queued");
    forge.ok("PATCH", "/api/issues/ZIR-1", title.clone()).await;
    let seen = head();
    assert_eq!(seen, hidden + 1);
    let event = stream.next_message().await;
    assert!(event.contains(&format!("id: {seen}\n")), "{event}");
    assert_eq!(stream.rest().await, "");

    // Back from the last event id: the set as it is now, then only what is new.
    forge.working("ZIR-1").await;
    let mut again = scout.stream_after(seen, "&activity=1").await;
    assert_eq!(again.next_activities().await[0]["state"], "working");
    let more = Some(json!({"title": "Changed again"}));
    forge.ok("PATCH", "/api/issues/ZIR-1", more).await;
    let event = again.next_message().await;
    assert!(event.contains(&format!("id: {}\n", head())), "{event}");
    assert_eq!(again.rest().await, "");
}

#[tokio::test]
async fn a_stream_that_did_not_ask_gets_the_events_and_nothing_else() {
    let World { ada, forge, .. } = world().await;
    let plain = ada.stream("").await;
    let asks = ada.stream("&activity=1").await;
    forge.working("ZIR-1").await;
    let title = json!({"title": "Changed"});
    forge.ok("PATCH", "/api/issues/ZIR-1", Some(title)).await;

    let (plain, asked) = (plain.rest().await, asks.rest().await);
    assert!(plain.contains("\"kind\":\"issue.updated\""), "{plain}");
    assert_eq!(plain.matches("data:").count(), 1, "{plain}");
    assert!(!plain.contains("event:"), "{plain}");
    // The other one has the same events, under the same ids.
    let of_the_log: String = (asked.split_inclusive("\n\n"))
        .filter(|message| !message.starts_with("event: activity\n"))
        .collect();
    assert_eq!(of_the_log, plain);
    assert!(asked.len() > plain.len());
}

#[tokio::test]
async fn the_set_holds_only_issues_its_reader_may_see_also_after_access_ends() {
    let world = world().await;
    let World {
        ada,
        cleo,
        bob,
        forge,
        scout,
        personal,
    } = &world;
    let personal = personal.as_str();
    for key in ["ZIR-1", "SEC-1", personal] {
        forge.working(key).await;
    }
    for (who, sees) in [
        (ada, vec![personal, "SEC-1", "ZIR-1"]),
        (cleo, vec!["SEC-1", "ZIR-1"]),
        (forge, vec![personal, "SEC-1", "ZIR-1"]),
        (scout, vec!["ZIR-1"]),
        (bob, vec![]),
    ] {
        assert_eq!(who.stream("&activity=1").await.next_set().await, sees);
    }
    // One workspace asked for, that one alone.
    let mut home = ada.stream("&activity=1&workspace=home").await;
    assert_eq!(home.next_set().await, [""; 0]);

    let close = Some(json!({"agent_access": "selected", "agents": [forge.id]}));
    let mut open = scout.stream("&activity=1").await;
    assert_eq!(open.next_set().await, ["ZIR-1"]);
    ada.ok("PATCH", "/api/projects/ZIR?workspace=zirkular", close)
        .await;
    let after = open.rest().await;
    let last = after.trim_end().rsplit("\n\n").next().unwrap();
    assert_eq!(last, "event: activity\ndata: {\"activities\":[]}");
}

#[tokio::test]
async fn nothing_reported_after_the_sign_in_ended_is_sent() {
    let World { cleo, forge, .. } = world().await;
    let mut stream = cleo.stream("&activity=1").await;
    assert_eq!(stream.next_set().await, [""; 0]);
    cleo.ok("POST", "/api/logout", None).await;
    forge.working("ZIR-1").await;
    assert_eq!(timeout(WAIT, stream.rest()).await.unwrap(), "");
}
