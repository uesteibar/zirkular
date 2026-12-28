//! Saved views over REST (ZIR-366): making, reading, ordering, changing,
//! deleting and restoring them, and listing the issues one holds.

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

use zirkular::now_ms;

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
        Client::join(&store, "Acme Bot")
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
                email: format!("{name}@example.com"),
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

    async fn project(&self, key: &str) -> String {
        let (status, body) = self
            .post("/api/projects", json!({"key": key, "name": "Acme"}))
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        body["project"]["id"].as_str().unwrap().to_string()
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

    async fn delete(&self, path: &str) -> (StatusCode, Value) {
        self.call("DELETE", path, None).await
    }
}

fn kinds(body: &Value) -> Vec<&str> {
    each(&body["events"], "kind")
}

/// The fields of `value` a test compares: one of each item.
fn each<'a>(value: &'a Value, field: &str) -> Vec<&'a str> {
    (value.as_array().unwrap().iter())
        .map(|item| item[field].as_str().unwrap())
        .collect()
}

fn id_of(view: &Value) -> String {
    view["view"]["id"].as_str().unwrap().to_string()
}

fn message(body: &Value) -> &str {
    body["error"]["message"].as_str().unwrap_or_default()
}

fn status_is(status: &str) -> Value {
    json!([{"field": "status", "op": "is", "values": [status]}])
}

impl Client {
    async fn view(&self, project: &str, name: &str, filters: Value) -> String {
        let (status, body) = self
            .post(
                &format!("/api/projects/{project}/views"),
                json!({"name": name, "filters": filters}),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        id_of(&body)
    }

    async fn names(&self, project: &str) -> Vec<String> {
        let (status, body) = self.get(&format!("/api/projects/{project}/views")).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        each(&body, "name").into_iter().map(String::from).collect()
    }

    /// The titles `GET /api/issues?{query}` lists, sorted.
    async fn titles(&self, query: &str) -> Vec<String> {
        let (status, body) = self.get(&format!("/api/issues?{query}")).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        let mut titles: Vec<String> = each(&body, "title").into_iter().map(String::from).collect();
        titles.sort_unstable();
        titles
    }

    /// An issue with more than a title and a status.
    async fn create(&self, issue: Value) -> String {
        let (status, body) = self.post("/api/issues", issue).await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        body["issue"]["key"].as_str().unwrap().to_string()
    }
}

#[tokio::test]
async fn a_view_is_kept_with_its_defaults_and_listed_in_the_order_made() {
    let c = Client::app();
    let project = c.project("acm").await;
    let (status, made) = c
        .post(
            "/api/projects/ACM/views",
            json!({"name": "  With agents ", "filters": status_is("todo")}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    assert_eq!(kinds(&made), ["view.created"]);
    let view = &made["view"];
    assert!(view["id"].as_str().unwrap().starts_with("v_"));
    assert_eq!(view["project_id"], project.as_str());
    assert_eq!(view["name"], "With agents");
    assert_eq!(view["filters"], status_is("todo"));
    assert_eq!(
        view["display"],
        json!({"layout": "list", "group": "none", "daily_group": "status",
               "done": false, "canceled": false, "sub_issues": true})
    );
    assert_eq!(view["maker_id"], c.id.as_str());
    assert_eq!(made["events"][0]["actor"], c.id.as_str());
    assert_eq!(made["events"][0]["payload"]["name"], "With agents");

    let (status, read) = c.get(&format!("/api/views/{}", id_of(&made))).await;
    assert_eq!(status, StatusCode::OK, "{read}");
    assert_eq!(&read["view"], view);
    c.view(&project, "Bugs", json!([])).await;
    c.view(&project, "Bugs", json!([])).await;
    assert_eq!(c.names(&project).await, ["With agents", "Bugs", "Bugs"]);
}

#[tokio::test]
async fn a_change_writes_what_changed_and_no_change_writes_nothing() {
    let c = Client::app();
    let project = c.project("acm").await;
    let first = c.view(&project, "One", status_is("todo")).await;
    c.view(&project, "Two", json!([])).await;
    let third = c.view(&project, "Three", json!([])).await;
    let path = format!("/api/views/{third}");

    let (status, body) = c
        .patch(
            &path,
            json!({"name": "Third", "filters": status_is("done"),
                   "display": {"layout": "board", "canceled": true}, "before": first}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(kinds(&body), ["view.updated"]);
    let payload = &body["events"][0]["payload"];
    assert_eq!(payload["name"], json!({"from": "Three", "to": "Third"}));
    assert_eq!(
        payload["filters"],
        json!({"from": [], "to": status_is("done")})
    );
    assert_eq!(payload["display"]["from"]["layout"], "list");
    assert_eq!(payload["display"]["to"], body["view"]["display"]);
    assert_eq!(payload["rank"]["to"], body["view"]["rank"]);
    assert_eq!(body["view"]["display"]["layout"], "board");
    assert_eq!(body["view"]["display"]["canceled"], true);
    assert_eq!(body["view"]["display"]["sub_issues"], true);
    assert_eq!(c.names(&project).await, ["Third", "One", "Two"]);

    // The same again, and a place it already has: nothing is written.
    let (status, again) = c
        .patch(
            &path,
            json!({"name": "Third", "filters": status_is("done"),
                   "display": {"layout": "board"}, "before": first}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{again}");
    assert_eq!(kinds(&again), Vec::<&str>::new());

    let (status, moved) = c.patch(&path, json!({"after": first})).await;
    assert_eq!(status, StatusCode::OK, "{moved}");
    assert_eq!(c.names(&project).await, ["One", "Third", "Two"]);
}

#[tokio::test]
async fn an_agent_deletes_a_view_and_restores_it_once() {
    let c = Client::app();
    let project = c.project("acm").await;
    let first = c.view(&project, "One", json!([])).await;
    c.view(&project, "Two", json!([])).await;
    let path = format!("/api/views/{first}");
    let (_, before) = c.get(&path).await;
    let restore = format!("{path}/restore");

    let (status, body) = c.post(&restore, json!({})).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");

    let (status, body) = c.delete(&path).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    assert_eq!(c.get(&path).await.0, StatusCode::NOT_FOUND);
    assert_eq!(c.names(&project).await, ["Two"]);

    let (status, body) = c.post(&restore, json!({})).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(kinds(&body), ["view.restored"]);
    assert_eq!(body["view"], before["view"]);
    assert_eq!(c.names(&project).await, ["One", "Two"]);
    assert_eq!(c.post(&restore, json!({})).await.0, StatusCode::CONFLICT);
}

#[tokio::test]
async fn a_restored_view_whose_place_was_taken_goes_last() {
    let c = Client::app();
    let project = c.project("acm").await;
    c.view(&project, "One", json!([])).await;
    let second = c.view(&project, "Two", json!([])).await;
    let path = format!("/api/views/{second}");
    assert_eq!(c.delete(&path).await.0, StatusCode::NO_CONTENT);
    // A new last view gets the rank the deleted one had.
    c.view(&project, "Three", json!([])).await;
    c.view(&project, "Four", json!([])).await;
    let (status, body) = c.post(&format!("{path}/restore"), json!({})).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(c.names(&project).await, ["One", "Three", "Four", "Two"]);
}

#[tokio::test]
async fn a_view_that_cannot_be_read_is_refused_with_what_is_taken() {
    let c = Client::app();
    let project = c.project("acm").await;
    let other = c.project("oth").await;
    let path = format!("/api/projects/{project}/views");
    let long = "a".repeat(81);
    let many: Vec<String> = (0..101).map(|n| format!("l{n}")).collect();
    let cases = [
        (json!({"name": " "}), "name"),
        (json!({"name": long}), "80"),
        (
            json!({"name": "V", "filters": {"status": "todo"}}),
            "\"op\":\"is_not\"",
        ),
        (
            json!({"name": "V", "filters": [
                {"field": "status", "op": "is", "values": ["todo"]},
                {"field": "status", "op": "is_not", "values": ["done"]}]}),
            "one filter",
        ),
        (
            json!({"name": "V", "filters": status_is("open")}),
            "in_review",
        ),
        (
            json!({"name": "V", "filters": [{"field": "status", "op": "is", "values": []}]}),
            "100",
        ),
        (
            json!({"name": "V", "filters": [{"field": "label", "op": "is", "values": many}]}),
            "100",
        ),
        (
            json!({"name": "V", "filters": [{"field": "status", "op": "is", "values": ["todo", "todo"]}]}),
            "twice",
        ),
        (
            json!({"name": "V", "filters": [{"field": "due", "op": "is", "values": ["tomorrow"]}]}),
            "next_7_days",
        ),
        (
            json!({"name": "V", "filters": [{"field": "complexity", "op": "is", "values": ["hard"]}]}),
            "trivial",
        ),
        (
            json!({"name": "V", "filters": [{"field": "assignee", "op": "is", "values": ["m_nobody"]}]}),
            "get_workspace",
        ),
        (
            json!({"name": "V", "filters": [{"field": "epic", "op": "is", "values": ["e_nothing"]}]}),
            "get_workspace",
        ),
        (
            json!({"name": "V", "filters": [{"field": "label", "op": "is", "values": ["nope"]}]}),
            "get_workspace",
        ),
        (json!({"name": "V", "display": {"layout": "grid"}}), "board"),
    ];
    for (sent, says) in cases {
        let (status, body) = c.post(&path, sent.clone()).await;
        assert!(status.is_client_error(), "{sent}: {status} {body}");
        assert!(message(&body).contains(says), "{sent}: {body}");
    }
    assert_eq!(c.names(&project).await, Vec::<String>::new());

    let view = c.view(&project, "Here", json!([])).await;
    let there = c.view(&other, "There", json!([])).await;
    for sent in [
        json!({"before": view}),
        json!({"before": there}),
        json!({"after": "v_nothing"}),
        json!({"before": view, "after": view}),
    ] {
        let (status, body) = c.patch(&format!("/api/views/{view}"), sent.clone()).await;
        assert!(status.is_client_error(), "{sent}: {status} {body}");
    }
}

#[tokio::test]
async fn a_value_that_is_gone_stays_in_the_view_and_matches_nothing() {
    let c = Client::app();
    let human = c.human("Ada");
    let project = c.project("acm").await;
    let (_, body) = c
        .post(
            &format!("/api/projects/{project}/epics"),
            json!({"name": "Launch"}),
        )
        .await;
    let epic = body["epic"]["id"].as_str().unwrap().to_string();
    c.create(json!({"project_id": project, "title": "In the epic", "epic_id": epic}))
        .await;
    c.issue(&project, "Outside it", "todo").await;
    let filters = json!([{"field": "epic", "op": "is", "values": [epic]}]);
    let view = c.view(&project, "Launch", filters.clone()).await;
    assert_eq!(c.titles(&format!("view={view}")).await, ["In the epic"]);

    let (status, body) = human.delete(&format!("/api/epics/{epic}")).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    assert_eq!(
        c.titles(&format!("view={view}")).await,
        Vec::<String>::new()
    );
    // The gone value is not asked about again, so the view can still be changed.
    let (status, body) = c
        .patch(
            &format!("/api/views/{view}"),
            json!({"name": "Old launch", "filters": filters}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["view"]["filters"], filters);
}

#[tokio::test]
async fn the_issues_of_a_view_are_those_it_holds_for_the_caller() {
    let c = Client::app();
    let other = c.another("Forge");
    let project = c.project("acm").await;
    let parent = c
        .create(json!({"project_id": project, "title": "Mine", "assignee_id": c.id}))
        .await;
    c.create(json!({"project_id": project, "title": "Theirs", "assignee_id": other.id}))
        .await;
    c.create(json!({"project_id": project, "title": "My sub-issue",
                    "assignee_id": c.id, "parent": parent}))
        .await;
    c.issue(&project, "Nobody's", "canceled").await;

    let mine = c
        .view(
            &project,
            "Mine",
            json!([{"field": "assignee", "op": "is", "values": ["me"]}]),
        )
        .await;
    let query = format!("view={mine}");
    assert_eq!(c.titles(&query).await, ["Mine", "My sub-issue"]);
    assert_eq!(other.titles(&query).await, ["Theirs"]);
    assert_eq!(c.titles(&format!("{query}&parent=none")).await, ["Mine"]);

    let all = c.view(&project, "All", json!([])).await;
    let query = format!("view={all}");
    assert_eq!(c.titles(&query).await, ["Mine", "My sub-issue", "Theirs"]);
    let (status, body) = c
        .patch(
            &format!("/api/views/{all}"),
            json!({"display": {"sub_issues": false, "canceled": true}}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(c.titles(&query).await, ["Mine", "Nobody's", "Theirs"]);
    assert_eq!(c.titles(&format!("{query}&assignee=me")).await, ["Mine"]);
    // Another project's issues are never in it.
    let elsewhere = c.project("oth").await;
    c.issue(&elsewhere, "Elsewhere", "todo").await;
    assert_eq!(c.titles(&query).await, ["Mine", "Nobody's", "Theirs"]);
    assert_eq!(
        c.titles(&format!("{query}&project=oth")).await,
        Vec::<String>::new()
    );
}

#[tokio::test]
async fn a_view_of_due_days_needs_the_readers_zone() {
    let c = Client::app();
    let project = c.project("acm").await;
    c.create(
        json!({"project_id": project, "title": "Late", "status": "todo",
                    "due_date": "2000-01-01"}),
    )
    .await;
    c.issue(&project, "Whenever", "todo").await;
    let due = |value: &str| json!([{"field": "due", "op": "is", "values": [value]}]);
    let late = c.view(&project, "Late", due("overdue")).await;

    let (status, body) = c.get(&format!("/api/issues?view={late}")).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert!(message(&body).contains("tz=Europe/Madrid"), "{body}");
    let (status, body) = c.get(&format!("/api/issues?view={late}&tz=Here")).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(
        c.titles(&format!("view={late}&tz=Europe/Madrid")).await,
        ["Late"]
    );

    let none = c.view(&project, "Undated", due("none")).await;
    assert_eq!(c.titles(&format!("view={none}")).await, ["Whenever"]);
    assert_eq!(
        c.titles(&format!("view={none}&tz=Europe/Madrid")).await,
        ["Whenever"]
    );
}

#[tokio::test]
async fn a_view_of_a_project_the_caller_does_not_see_is_not_there() {
    let c = Client::app();
    let ada = c.human("Ada");
    let (status, body) = ada.get("/api/projects").await;
    assert_eq!(status, StatusCode::OK);
    let own = (body.as_array().unwrap().iter())
        .find(|p| p["owner_id"] == ada.id.as_str())
        .expect("a personal project")["id"]
        .as_str()
        .unwrap()
        .to_string();
    let view = ada.view(&own, "Private", json!([])).await;
    // Every kind of write, so every kind of event is one the other could leak.
    let path = format!("/api/views/{view}");
    ada.patch(&path, json!({"name": "Mine alone"})).await;
    ada.delete(&path).await;
    ada.post(&format!("{path}/restore"), json!({})).await;
    let (_, feed) = ada.get(&format!("/api/projects/{own}/events")).await;
    let kinds_seen = each(&feed["events"], "kind");
    for kind in [
        "view.created",
        "view.updated",
        "view.deleted",
        "view.restored",
    ] {
        assert!(kinds_seen.contains(&kind), "{kind}: {feed}");
    }

    let (_, missing) = c.get("/api/views/v_nothing").await;
    let (_, never_deleted) = c.post("/api/views/v_nothing/restore", json!({})).await;
    for (status, body) in [
        c.get(&format!("/api/views/{view}")).await,
        c.get(&format!("/api/issues?view={view}")).await,
        c.patch(&format!("/api/views/{view}"), json!({"name": "Seen"}))
            .await,
        c.delete(&format!("/api/views/{view}")).await,
    ] {
        assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
        assert_eq!(
            message(&body).replace(&view, "v_nothing"),
            message(&missing)
        );
    }
    let (status, body) = c
        .post(&format!("/api/views/{view}/restore"), json!({}))
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND, "{body}");
    assert_eq!(
        message(&body).replace(&view, "v_nothing"),
        message(&never_deleted)
    );
    assert_eq!(
        c.get(&format!("/api/projects/{own}/views")).await.0,
        StatusCode::NOT_FOUND
    );
    let (_, snapshot) = c.get("/api/snapshot").await;
    assert_eq!(snapshot["views"], json!([]));
    let (_, snapshot) = ada.get("/api/snapshot").await;
    assert_eq!(each(&snapshot["views"], "name"), ["Mine alone"]);
    let (_, feed) = c.get("/api/me/events").await;
    assert!(
        each(&feed["events"], "kind")
            .iter()
            .all(|k| !k.starts_with("view.")),
        "{feed}"
    );
}

#[tokio::test]
async fn a_deleted_project_comes_back_with_its_views() {
    let c = Client::app();
    let ada = c.human("Ada");
    let project = c.project("acm").await;
    c.view(&project, "One", status_is("todo")).await;
    c.view(&project, "Two", json!([])).await;
    let (_, before) = c.get(&format!("/api/projects/{project}/views")).await;
    let (status, body) = ada.delete(&format!("/api/projects/{project}")).await;
    assert_eq!(status, StatusCode::NO_CONTENT, "{body}");
    let (_, snapshot) = c.get("/api/snapshot").await;
    assert_eq!(snapshot["views"], json!([]));
    let (status, body) = ada
        .post(&format!("/api/projects/{project}/restore"), json!({}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let (_, after) = c.get(&format!("/api/projects/{project}/views")).await;
    assert_eq!(after, before);
    let (_, feed) = c.get(&format!("/api/projects/{project}/events")).await;
    assert!(
        each(&feed["events"], "kind").contains(&"view.created"),
        "{feed}"
    );
}

#[tokio::test]
async fn a_create_sent_again_with_its_key_makes_one_view() {
    let c = Client::app();
    let project = c.project("acm").await;
    let send = |name: &str| {
        let req = Request::post(format!("/api/projects/{project}/views"))
            .header(header::AUTHORIZATION, format!("Bearer {}", c.token))
            .header(header::CONTENT_TYPE, "application/json")
            .header("idempotency-key", "k1")
            .body(Body::from(json!({"name": name}).to_string()))
            .unwrap();
        router(c.store.clone()).oneshot(req)
    };
    assert_eq!(send("One").await.unwrap().status(), StatusCode::CREATED);
    // A repeat is answered as the first send was, as for an epic.
    assert_eq!(send("One").await.unwrap().status(), StatusCode::CREATED);
    assert_eq!(
        send("Two").await.unwrap().status(),
        StatusCode::UNPROCESSABLE_ENTITY
    );
    assert_eq!(c.names(&project).await, ["One"]);
}
