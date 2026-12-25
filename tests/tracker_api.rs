//! HTTP behaviour of the tracker endpoints, through the real router.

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
            .post("/api/projects", json!({"key": key, "name": "Zirkular"}))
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

    /// Issue keys of a project in board order.
    async fn board(&self, project: &str) -> Vec<String> {
        let (status, body) = self.get(&format!("/api/issues?project={project}")).await;
        assert_eq!(status, StatusCode::OK, "{body}");
        body.as_array()
            .unwrap()
            .iter()
            .map(|i| i["key"].as_str().unwrap().to_string())
            .collect()
    }
}

fn kinds(body: &Value) -> Vec<&str> {
    let events = body["events"].as_array().unwrap();
    events.iter().map(|e| e["kind"].as_str().unwrap()).collect()
}

fn error_code(body: &Value) -> &str {
    body["error"]["code"].as_str().unwrap_or_default()
}

#[tokio::test]
async fn tracker_endpoints_need_a_signed_in_member() {
    let c = Client::app();
    let res = router(c.store.clone())
        .oneshot(Request::get("/api/issues").body(Body::empty()).unwrap())
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
}

#[tokio::test]
async fn members_lists_everyone_and_never_their_password_hash() {
    let c = Client::app();
    c.another("Forge");
    let (status, body) = c.get("/api/members").await;
    assert_eq!(status, StatusCode::OK);
    let mut names: Vec<_> = body
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["name"].as_str().unwrap())
        .collect();
    names.sort_unstable();
    assert_eq!(names, vec!["Forge", "Tenex"]);
    assert!(body[0].get("password_hash").is_none());
}

#[tokio::test]
async fn projects_epics_and_labels_can_be_created_and_listed() {
    let c = Client::app();
    let project_id = c.project("zir").await;

    let (status, body) = c
        .patch(
            &format!("/api/projects/{project_id}"),
            json!({"name": "Renamed"}),
        )
        .await;
    assert_eq!(
        (status, body["project"]["name"].as_str()),
        (StatusCode::OK, Some("Renamed"))
    );
    assert_eq!(body["project"]["key"], "ZIR");

    let (status, body) = c
        .post(
            &format!("/api/projects/{project_id}/epics"),
            json!({"name": "Web"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let epic_id = body["epic"]["id"].as_str().unwrap().to_string();
    let (_, body) = c
        .patch(&format!("/api/epics/{epic_id}"), json!({"name": "Web app"}))
        .await;
    assert_eq!(body["epic"]["name"], "Web app");
    let (_, epics) = c.get(&format!("/api/projects/{project_id}/epics")).await;
    assert_eq!(epics.as_array().unwrap().len(), 1);

    let (status, body) = c.post("/api/labels", json!({"name": "Bug"})).await;
    assert_eq!(
        (status, &body["label"]),
        (StatusCode::CREATED, &json!("Bug"))
    );
    let (status, body) = c.post("/api/labels", json!({"name": "bug"})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::CONFLICT, "conflict")
    );
    let (_, labels) = c.get("/api/labels").await;
    assert_eq!(labels, json!([{"name": "Bug", "workspace": "zirkular"}]));

    let (_, projects) = c.get("/api/projects").await;
    // The new project alone: an agent has no personal one.
    assert_eq!(projects.as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn unknown_things_in_the_path_are_404_and_in_the_body_are_422() {
    let c = Client::app();
    let project_id = c.project("ZIR").await;

    let (status, body) = c.get("/api/projects/nope/epics").await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::NOT_FOUND, "not_found")
    );
    let (status, _) = c.get("/api/issues/ZIR-9").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
    let (status, _) = c.get("/api/issues?project=NOPE").await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    for body in [
        json!({"project_id": "nope", "title": "T"}),
        json!({"project_id": project_id, "title": "T", "assignee_id": "nope"}),
        json!({"project_id": project_id, "title": "T", "epic_id": "nope"}),
        json!({"project_id": project_id, "title": "T", "labels": ["nope"]}),
    ] {
        let (status, response) = c.post("/api/issues", body).await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{response}");
        assert_eq!(error_code(&response), "unprocessable");
    }
    let (status, _) = c
        .post(
            "/api/issues",
            json!({"project_id": project_id, "title": "T", "oops": 1}),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn epics_can_be_listed_by_project_key() {
    let c = Client::app();
    let project_id = c.project("ZIR").await;
    c.post(
        &format!("/api/projects/{project_id}/epics"),
        json!({"name": "Search"}),
    )
    .await;
    let (status, epics) = c.get("/api/projects/zir/epics").await;
    assert_eq!(status, StatusCode::OK, "{epics}");
    assert_eq!(epics.as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn an_epic_of_another_project_is_rejected() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let reference = c.project("REF").await;
    let (_, body) = c
        .post(
            &format!("/api/projects/{reference}/epics"),
            json!({"name": "Search"}),
        )
        .await;
    let epic = body["epic"]["id"].as_str().unwrap();

    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": zir, "title": "T", "epic_id": epic}),
        )
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");
}

#[tokio::test]
async fn an_issue_takes_a_member_as_assignee_and_refuses_an_unknown_one() {
    let c = Client::app();
    let other = c.another("Forge");
    let project = c.project("ZIR").await;
    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "T", "assignee_id": other.id}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["assignee_id"], json!(other.id));

    // Clearing and setting through PATCH; an unknown assignee is rejected.
    let (_, body) = c
        .patch("/api/issues/ZIR-1", json!({"assignee_id": null}))
        .await;
    assert_eq!(body["issue"]["assignee_id"], Value::Null);
    let (status, _) = c
        .patch("/api/issues/ZIR-1", json!({"assignee_id": "nope"}))
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
}

#[tokio::test]
async fn creating_and_updating_an_issue_reports_the_events_it_wrote() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    c.post("/api/labels", json!({"name": "bug"})).await;

    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "Fix it", "labels": ["BUG"]}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED);
    assert_eq!(body["issue"]["key"], "ZIR-1");
    assert_eq!(body["issue"]["status"], "backlog");
    assert_eq!(body["issue"]["labels"], json!(["bug"]));
    assert_eq!(body["events"][0]["kind"], "issue.created");

    let (status, body) = c
        .patch(
            "/api/issues/zir-1",
            json!({"title": "Fixed", "status": "in_progress"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(body["issue"]["title"], "Fixed");
    assert_eq!(kinds(&body), ["issue.updated", "issue.ranked"]);
    assert_eq!(
        body["events"][0]["payload"]["title"],
        json!({"from": "Fix it", "to": "Fixed"})
    );

    let (status, body) = c
        .patch("/api/issues/ZIR-1", json!({"title": "Fixed"}))
        .await;
    assert_eq!((status, &body["events"]), (StatusCode::OK, &json!([])));

    let (status, body) = c
        .patch("/api/issues/ZIR-1", json!({"status": "bogus"}))
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
}

#[tokio::test]
async fn a_patch_changes_single_labels_and_leaves_the_others() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    for name in ["bug", "blue", "red"] {
        c.post("/api/labels", json!({"name": name})).await;
    }
    let key = c.issue(&project, "Fix it", "todo").await;
    let path = format!("/api/issues/{key}");

    // Two clients add from the same empty view; neither undoes the other.
    for name in ["blue", "red"] {
        let (status, body) = c.patch(&path, json!({"add_labels": [name]})).await;
        assert_eq!(status, StatusCode::OK, "{body}");
    }
    let (status, body) = c
        .patch(
            &path,
            json!({"add_labels": ["BUG"], "remove_labels": ["red", "nope"]}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["labels"], json!(["blue", "bug"]));
    assert_eq!(
        body["events"][0]["payload"]["labels"],
        json!({"from": ["blue", "red"], "to": ["blue", "bug"]})
    );

    // A client that sends every field sends these empty or null.
    for body in [
        json!({"add_labels": [], "remove_labels": null}),
        json!({"labels": ["blue", "bug"], "add_labels": null, "remove_labels": []}),
    ] {
        let (status, answer) = c.patch(&path, body).await;
        assert_eq!((status, &answer["events"]), (StatusCode::OK, &json!([])));
    }

    let (status, body) = c
        .patch(&path, json!({"labels": ["red"], "add_labels": ["bug"]}))
        .await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
    assert_eq!(
        body["error"]["message"],
        "`labels` replaces the whole set, so send it or `add_labels` and `remove_labels`, not both"
    );
    let (status, body) = c.patch(&path, json!({"add_labels": [" nope "]})).await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    assert_eq!(
        body["error"]["message"],
        "label nope does not exist; list the labels with `get_workspace` or `GET /api/labels`, \
         and make one with `create_label` or `POST /api/labels`"
    );
    let (status, _) = c.patch(&path, json!({"add_label": ["red"]})).await;
    assert!(status.is_client_error());
    let (_, body) = c.get(&path).await;
    assert_eq!(body["issue"]["labels"], json!(["blue", "bug"]));
}

#[tokio::test]
async fn an_issue_moves_to_another_project_after_a_preview_and_back_with_a_restore() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    c.project("OTH").await;
    let key = c.issue(&zir, "Moving", "todo").await;
    let path = format!("/api/issues/{key}/move");

    let (status, preview) = c.get(&format!("{path}?project=oth")).await;
    assert_eq!(status, StatusCode::OK, "{preview}");
    let issues = json!([{"from": key, "to": "OTH-1", "title": "Moving"}]);
    assert_eq!(preview["issues"], issues);
    assert_eq!(
        preview["removed"],
        json!({"epics": [], "links": [], "assignees": [], "requests": []})
    );

    let mixed = json!({"project": "OTH", "status": "done"});
    let (status, body) = c.post(&path, mixed).await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");

    let claim = json!({"session": "work"});
    let (status, body) = c.post(&format!("/api/issues/{key}/claim"), claim).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    for (status, body) in [
        c.get(&format!("{path}?project=oth")).await,
        c.post(&path, json!({"project": "OTH"})).await,
    ] {
        assert_eq!(status, StatusCode::CONFLICT, "{body}");
        assert_eq!(body["error"]["code"], "claimed");
        assert_eq!(body["error"]["holder"]["session"], "work");
    }
    let (status, body) = c
        .call("DELETE", &format!("/api/issues/{key}/claim"), None)
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let (status, body) = c.post(&path, json!({"project": "OTH"})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["key"], "OTH-1");
    assert_eq!(body["moved"], preview);
    assert_eq!(body["events"][0]["kind"], "issue.deleted");
    assert_eq!(body["events"][1]["kind"], "issue.moved");
    assert_eq!(body["events"][1]["payload"]["from"], json!(key));
    let (status, _) = c.get(&format!("/api/issues/{key}")).await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let restore = format!("/api/issues/{key}/restore");
    let (status, body) = c.post(&restore, json!({})).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["key"], json!(key));
    let (status, _) = c.get("/api/issues/OTH-1").await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn moving_an_issue_between_two_others_shows_in_the_issue_list() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let a = c.issue(&project, "A", "todo").await;
    let b = c.issue(&project, "B", "todo").await;
    let d = c.issue(&project, "D", "todo").await;
    let moving = c.issue(&project, "Moving", "backlog").await;
    assert_eq!(
        c.board(&project).await,
        vec![moving.clone(), d.clone(), b.clone(), a.clone()]
    );

    let (status, body) = c
        .post(
            &format!("/api/issues/{moving}/move"),
            json!({"status": "todo", "after": d, "before": b}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        c.board(&project).await,
        vec![d.clone(), moving.clone(), b.clone(), a.clone()]
    );

    let (_, body) = c
        .post(&format!("/api/issues/{a}/move"), json!({"before": d}))
        .await;
    assert_eq!(body["issue"]["status"], "todo");
    assert_eq!(
        c.board(&project).await,
        vec![a.clone(), d, moving.clone(), b]
    );

    let (status, body) = c.post(&format!("/api/issues/{a}/move"), json!({})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
    let (status, _) = c
        .post(
            &format!("/api/issues/{a}/move"),
            json!({"before": "ZIR-99"}),
        )
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
}

/// A client waits for the last event of an answer before it lets go of its own copy: the answer
/// of a move names the event that gives the place.
#[tokio::test]
async fn the_answer_of_a_move_has_the_event_that_gives_the_place() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let last = c.issue(&project, "Last", "todo").await;
    let first = c.issue(&project, "First", "todo").await;

    let (_, reordered) = c
        .post(
            &format!("/api/issues/{last}/move"),
            json!({"before": first}),
        )
        .await;
    assert_eq!(kinds(&reordered), ["issue.ranked"]);
    assert_eq!(
        reordered["events"][0]["payload"]["rank"],
        reordered["issue"]["rank"]
    );

    let (_, started) = c
        .post(
            &format!("/api/issues/{last}/move"),
            json!({"status": "in_progress"}),
        )
        .await;
    assert_eq!(kinds(&started), ["issue.updated", "issue.ranked"]);
}

#[tokio::test]
async fn an_issue_created_in_waiting_says_what_it_waits_for() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let create = |status: &str, note: Option<&str>| {
        let c = &c;
        let mut body = json!({"project_id": project, "title": "Banner", "status": status});
        if let Some(note) = note {
            body["note"] = json!(note);
        }
        async move { c.post("/api/issues", body).await }
    };

    // Refused with the words of a move, and nothing is left behind.
    let banner = c.issue(&project, "Other", "todo").await;
    let (_, moved) = c
        .post(
            &format!("/api/issues/{banner}/move"),
            json!({"status": "waiting"}),
        )
        .await;
    for note in [None, Some(" \n")] {
        let (status, body) = create("waiting", note).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
        assert_eq!(body["error"], moved["error"]);
    }
    let (_, moved) = c
        .post(
            &format!("/api/issues/{banner}/move"),
            json!({"status": "done", "note": "x"}),
        )
        .await;
    let (status, body) = create("todo", Some("x")).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    assert_eq!(body["error"], moved["error"]);
    assert_eq!(c.board(&project).await, [banner]);

    let (status, body) = create("waiting", Some("  the wording, from legal ")).await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["key"], "ZIR-2", "a refusal uses no number");
    let kinds: Vec<&str> = body["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, ["issue.created", "comment.created"]);
    let (_, body) = c.get("/api/issues/ZIR-2").await;
    assert_eq!(body["comments"][0]["body"], "the wording, from legal");
    assert_eq!(body["comments"][0]["author_id"], c.id);
}

#[tokio::test]
async fn waiting_takes_a_note_that_becomes_a_comment_and_is_never_ready_to_start() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let blocked = c.issue(&project, "Blocked", "in_progress").await;
    let ready = c.issue(&project, "Ready", "todo").await;
    let move_to = |key: String, body: Value| {
        let c = &c;
        async move { c.post(&format!("/api/issues/{key}/move"), body).await }
    };

    // No note, or a blank one: a teaching error, and nothing changed.
    for body in [
        json!({"status": "waiting"}),
        json!({"status": "waiting", "note": " \n"}),
    ] {
        let (status, body) = move_to(blocked.clone(), body).await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::BAD_REQUEST, "invalid")
        );
        assert!(body["error"]["message"]
            .as_str()
            .unwrap()
            .contains("`note`"));
    }
    let (_, body) = c.get(&format!("/api/issues/{blocked}")).await;
    assert_eq!(body["issue"]["status"], "in_progress");
    assert_eq!(body["comments"].as_array().unwrap().len(), 0);

    // With one: the status, and one comment by the mover.
    let (status, body) = move_to(
        blocked.clone(),
        json!({"status": "waiting", "note": "the staging deploy, from ops"}),
    )
    .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["status"], "waiting");
    assert_eq!(
        kinds(&body),
        ["issue.updated", "issue.ranked", "comment.created"]
    );
    let (_, body) = c.get(&format!("/api/issues/{blocked}")).await;
    assert_eq!(body["comments"].as_array().unwrap().len(), 1);
    assert_eq!(body["comments"][0]["body"], "the staging deploy, from ops");
    assert_eq!(body["comments"][0]["author_id"], c.id);

    // It is not ready to start.
    let (_, body) = c.get("/api/issues?status=todo&blocked=false").await;
    let keys: Vec<&str> = body
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["key"].as_str().unwrap())
        .collect();
    assert_eq!(keys, [ready.as_str()]);
    let (_, body) = c.get("/api/issues?status=waiting").await;
    assert_eq!(body.as_array().unwrap().len(), 1);

    // A note with another status, or with no change of status, is refused.
    for (key, body) in [
        (ready.clone(), json!({"status": "in_progress", "note": "x"})),
        (
            blocked.clone(),
            json!({"status": "waiting", "note": "again"}),
        ),
        (blocked.clone(), json!({"note": "x"})),
    ] {
        let (status, body) = move_to(key, body).await;
        assert_eq!(
            (status, error_code(&body)),
            (StatusCode::BAD_REQUEST, "invalid")
        );
        assert!(body["error"]["message"]
            .as_str()
            .unwrap()
            .contains("comment"));
    }

    // Leaving needs none.
    let (status, body) = move_to(blocked.clone(), json!({"status": "in_progress"})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["status"], "in_progress");
    let (_, body) = c.get(&format!("/api/issues/{blocked}")).await;
    assert_eq!(body["comments"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn a_human_moves_an_agents_backlog_issue_to_todo_and_no_further() {
    let agent = Client::app();
    let forge = agent.another("Forge");
    let ana = agent.human("ana");
    let project = agent.project("ZIR").await;
    let (_, body) = agent
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "Owned", "status": "backlog", "assignee_id": forge.id}),
        )
        .await;
    let key = body["issue"]["key"].as_str().unwrap().to_string();
    let path = format!("/api/issues/{key}/move");

    let (status, body) = ana.post(&path, json!({"status": "in_progress"})).await;
    assert_eq!((status, error_code(&body)), (StatusCode::CONFLICT, "owned"));
    assert_eq!(
        body["error"]["message"],
        "Assigned to Forge. Only Forge moves it; you can move it to Backlog, or from Backlog to Todo."
    );

    let (status, body) = ana.post(&path, json!({"status": "todo"})).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["status"], "todo");
}

#[tokio::test]
async fn patching_into_waiting_takes_the_same_note_and_an_agents_issue_stays_its_own() {
    let c = Client::app();
    let forge = c.another("Forge");
    let project = c.project("ZIR").await;
    let (_, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "Owned", "status": "in_progress", "assignee_id": forge.id}),
        )
        .await;
    let key = body["issue"]["key"].as_str().unwrap().to_string();
    let path = format!("/api/issues/{key}");

    let (status, body) = c
        .patch(&path, json!({"status": "waiting", "note": "x"}))
        .await;
    assert_eq!((status, error_code(&body)), (StatusCode::CONFLICT, "owned"));

    let (status, body) = forge.patch(&path, json!({"status": "waiting"})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
    let (status, body) = forge
        .patch(
            &path,
            json!({"status": "waiting", "note": "a review, from Ana"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["status"], "waiting");
    let (_, body) = c.get(&path).await;
    assert_eq!(body["comments"].as_array().unwrap().len(), 1);
    assert_eq!(body["comments"][0]["author_id"], forge.id);
}

#[tokio::test]
async fn issues_can_be_filtered() {
    let c = Client::app();
    let forge = c.another("Forge");
    let zir = c.project("ZIR").await;
    let reference = c.project("REF").await;
    c.post("/api/labels", json!({"name": "bug"})).await;
    let (_, body) = c
        .post(
            &format!("/api/projects/{zir}/epics"),
            json!({"name": "Web"}),
        )
        .await;
    let epic = body["epic"]["id"].as_str().unwrap().to_string();

    let (_, mine) = c
        .post("/api/issues", json!({"project_id": zir, "title": "Mine", "assignee_id": c.id, "status": "todo", "labels": ["bug"], "epic_id": epic}))
        .await;
    let mine = mine["issue"]["key"].as_str().unwrap().to_string();
    let (_, theirs) = c
        .post("/api/issues", json!({"project_id": zir, "title": "Theirs", "assignee_id": forge.id, "status": "done"}))
        .await;
    let theirs = theirs["issue"]["key"].as_str().unwrap().to_string();
    let loose = c.issue(&zir, "Loose", "todo").await;
    let elsewhere = c.issue(&reference, "Elsewhere", "todo").await;

    let keys = |body: Value| -> Vec<String> {
        body.as_array()
            .unwrap()
            .iter()
            .map(|i| i["key"].as_str().unwrap().to_string())
            .collect()
    };
    let list = |query: String| {
        let c = &c;
        async move {
            let (status, body) = c.get(&format!("/api/issues{query}")).await;
            assert_eq!(status, StatusCode::OK, "{query}: {body}");
            keys(body)
        }
    };
    assert_eq!(list("?project=ZIR".into()).await.len(), 3);
    assert_eq!(list(format!("?project={reference}")).await, vec![elsewhere]);
    assert_eq!(list("?assignee=me".into()).await, vec![mine.clone()]);
    assert_eq!(
        list(format!("?assignee={}", forge.id)).await,
        vec![theirs.clone()]
    );
    assert_eq!(list("?assignee=none&project=ZIR".into()).await, vec![loose]);
    assert_eq!(list("?status=done".into()).await, vec![theirs]);
    assert_eq!(list("?label=BUG".into()).await, vec![mine.clone()]);
    assert_eq!(list(format!("?epic={epic}")).await, vec![mine]);
    let (status, _) = c.get("/api/issues?status=bogus").await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn an_issue_comes_with_comments_and_history_but_without_reordering() {
    let c = Client::app();
    let mentioned = c.another("Forge");
    let project = c.project("ZIR").await;
    let key = c.issue(&project, "T", "todo").await;
    c.issue(&project, "Other", "todo").await;
    c.post(
        &format!("/api/issues/{key}/move"),
        json!({"after": "ZIR-1"}),
    )
    .await;
    c.post(
        &format!("/api/issues/{key}/move"),
        json!({"before": "ZIR-2"}),
    )
    .await;

    let body = format!("Please look, @{{{}}} and @{{ghost}}", mentioned.id);
    let (status, response) = c
        .post(
            &format!("/api/issues/{key}/comments"),
            json!({"body": body}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{response}");
    assert_eq!(response["comment"]["mentions"], json!([mentioned.id]));
    assert_eq!(response["comment"]["author_id"], json!(c.id));

    let (status, issue) = c.get(&format!("/api/issues/{key}")).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(issue["requests"], json!([]));
    assert_eq!(issue["comments"].as_array().unwrap().len(), 1);
    assert_eq!(issue["comments"][0]["body"], json!(body));
    let kinds: Vec<_> = issue["history"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert_eq!(kinds, vec!["issue.created", "comment.created"]);

    let (status, response) = c
        .post(
            &format!("/api/issues/{key}/comments"),
            json!({"body": "  "}),
        )
        .await;
    assert_eq!(
        (status, error_code(&response)),
        (StatusCode::BAD_REQUEST, "invalid")
    );
    let (status, _) = c
        .post("/api/issues/ZIR-99/comments", json!({"body": "x"}))
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);
}

#[tokio::test]
async fn the_feed_of_a_mentioned_agent_can_be_read_page_by_page() {
    let c = Client::app();
    let reader = c.another("Forge");
    let project = c.project("ZIR").await;
    let key = c.issue(&project, "T", "todo").await;
    c.post(
        &format!("/api/issues/{key}/comments"),
        json!({"body": format!("hi @{{{}}}", reader.id)}),
    )
    .await;
    for i in 0..3 {
        c.post(
            &format!("/api/issues/{key}/comments"),
            json!({"body": format!("more {i}")}),
        )
        .await;
    }

    let mut bodies = vec![];
    let mut issue_kinds = vec![];
    let mut after = 0;
    loop {
        let (status, page) = reader
            .get(&format!("/api/me/events?after={after}&limit=2"))
            .await;
        assert_eq!(status, StatusCode::OK, "{page}");
        let events = page["events"].as_array().unwrap();
        issue_kinds.extend(
            events
                .iter()
                .filter(|e| !e["issue_key"].is_null())
                .map(|e| e["kind"].as_str().unwrap().to_string()),
        );
        bodies.extend(
            events
                .iter()
                .filter_map(|e| e["payload"]["body"].as_str().map(str::to_string)),
        );
        let next = page["next"].as_i64().unwrap();
        if events.is_empty() {
            break;
        }
        assert!(next > after);
        after = next;
    }
    // Nothing of the issue before the mention: its events are the four comments, not its creation.
    assert_eq!(issue_kinds, vec!["comment.created"; 4]);
    assert_eq!(bodies.len(), 4);
    assert!(bodies[0].starts_with("hi "));
    // The author's own feed holds none of the author's own events.
    let (_, own) = c.get("/api/me/events?limit=500").await;
    assert!(own["events"]
        .as_array()
        .unwrap()
        .iter()
        .all(|e| e["actor"] != json!(c.id)));
}

#[tokio::test]
async fn the_snapshot_holds_the_whole_replica_and_the_seq_it_is_at() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let key = c.issue(&project, "T", "todo").await;
    c.post(&format!("/api/issues/{key}/comments"), json!({"body": "x"}))
        .await;

    let (status, snapshot) = c.get("/api/snapshot").await;
    assert_eq!(status, StatusCode::OK);
    let (_, feed) = c.another("Reader").get("/api/me/events?limit=500").await;
    assert!(feed["next"].as_i64().unwrap() >= snapshot["seq"].as_i64().unwrap());
    for (field, len) in [
        ("members", 1),
        ("projects", 1),
        ("issues", 1),
        ("comments", 1),
        ("epics", 0),
        ("labels", 0),
    ] {
        assert_eq!(snapshot[field].as_array().unwrap().len(), len, "{field}");
    }
    assert!(snapshot["seq"].as_i64().unwrap() > 0);
}

#[tokio::test]
async fn deleting_an_issue_removes_it_with_its_comments_and_never_reuses_the_key() {
    let app = Client::app();
    let project = app.project("ZIR").await;
    let key = app.issue(&project, "Doomed", "todo").await;
    let keeper = app.issue(&project, "Keeper", "todo").await;
    app.post(
        &format!("/api/issues/{key}/comments"),
        json!({"body": "hi"}),
    )
    .await;

    let (status, _) = app
        .call("DELETE", &format!("/api/issues/{key}"), None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    assert_eq!(
        app.get(&format!("/api/issues/{key}")).await.0,
        StatusCode::NOT_FOUND
    );
    assert_eq!(
        app.call("DELETE", &format!("/api/issues/{key}"), None)
            .await
            .0,
        StatusCode::NOT_FOUND
    );
    assert_eq!(app.board(&project).await, vec![keeper]);
    let (_, snapshot) = app.get("/api/snapshot").await;
    assert!(snapshot["comments"].as_array().unwrap().is_empty());

    let next = app.issue(&project, "After", "todo").await;
    assert_eq!(next, "ZIR-3");
}

#[tokio::test]
async fn a_project_is_reached_by_id_or_key_and_issues_can_be_created_with_the_key() {
    let app = Client::app();
    app.project("ZIR").await;

    let (status, body) = app
        .post("/api/issues", json!({"project": "zir", "title": "By key"}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["key"], "ZIR-1");

    let (status, body) = app
        .post("/api/issues", json!({"title": "No project"}))
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");

    let (status, body) = app
        .patch("/api/projects/ZIR", json!({"name": "Renamed"}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["project"]["name"], "Renamed");
    assert_eq!(body["project"]["key"], "ZIR");

    let (status, body) = app
        .post("/api/projects/zir/epics", json!({"name": "Epic"}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
}

#[tokio::test]
async fn a_human_deletes_a_project_with_everything_in_it_and_its_key_is_never_reused() {
    let agent = Client::app();
    let ana = agent.human("ana");
    let project = ana.project("ZIR").await;
    let other = ana.project("OPS").await;
    let key = ana.issue(&project, "Doomed", "todo").await;
    let keeper = ana.issue(&other, "Keeper", "todo").await;
    ana.post(
        &format!("/api/issues/{key}/comments"),
        json!({"body": "hi"}),
    )
    .await;
    ana.post(
        &format!("/api/projects/{project}/epics"),
        json!({"name": "E"}),
    )
    .await;

    let (status, _) = ana.call("DELETE", "/api/projects/ZIR", None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    assert_eq!(
        ana.get(&format!("/api/issues/{key}")).await.0,
        StatusCode::NOT_FOUND
    );
    assert_eq!(
        ana.call("DELETE", &format!("/api/projects/{project}"), None)
            .await
            .0,
        StatusCode::NOT_FOUND
    );
    let (_, snapshot) = ana.get("/api/snapshot").await;
    // The project that is left, and Ana's personal one.
    assert_eq!(snapshot["projects"].as_array().unwrap().len(), 2);
    assert_eq!(snapshot["issues"].as_array().unwrap().len(), 1);
    assert_eq!(snapshot["issues"][0]["key"], keeper);
    assert!(snapshot["comments"].as_array().unwrap().is_empty());
    assert!(snapshot["epics"].as_array().unwrap().is_empty());

    let (status, body) = ana
        .post("/api/projects", json!({"key": "ZIR", "name": "Again"}))
        .await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
}

#[tokio::test]
async fn a_deleted_project_epic_or_issue_comes_back_with_a_restore() {
    let agent = Client::app();
    let ana = agent.human("ana");
    let project = ana.project("ZIR").await;
    let key = ana.issue(&project, "Doomed", "todo").await;
    ana.post(
        &format!("/api/issues/{key}/comments"),
        json!({"body": "hi"}),
    )
    .await;
    let (_, body) = ana
        .post(
            &format!("/api/projects/{project}/epics"),
            json!({"name": "E"}),
        )
        .await;
    let epic = body["epic"]["id"].as_str().unwrap().to_string();

    ana.call("DELETE", &format!("/api/issues/{key}"), None)
        .await;
    let (status, body) = agent
        .post(&format!("/api/issues/{key}/restore"), json!({}))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["events"][0]["kind"], "issue.restored");

    ana.call("DELETE", &format!("/api/epics/{epic}"), None)
        .await;
    let restore_epic = format!("/api/epics/{epic}/restore");
    let (status, body) = agent.post(&restore_epic, json!({})).await;
    assert_eq!(
        (status, error_code(&body)),
        (StatusCode::FORBIDDEN, "human_only")
    );
    assert_eq!(
        ana.post(&restore_epic, json!({})).await.0,
        StatusCode::CREATED
    );

    ana.call("DELETE", &format!("/api/projects/{project}"), None)
        .await;
    let restore_project = format!("/api/projects/{project}/restore");
    assert_eq!(
        ana.post(&restore_project, json!({})).await.0,
        StatusCode::CREATED
    );
    let (status, again) = ana.post(&restore_project, json!({})).await;
    assert_eq!(
        (status, error_code(&again)),
        (StatusCode::CONFLICT, "conflict")
    );

    let (_, snapshot) = ana.get("/api/snapshot").await;
    assert_eq!(snapshot["issues"].as_array().unwrap().len(), 1);
    assert_eq!(snapshot["comments"].as_array().unwrap().len(), 1);
    assert_eq!(snapshot["epics"][0]["id"], epic.as_str());
}

#[tokio::test]
async fn an_agent_creates_and_describes_an_epic_but_only_a_human_deletes_it() {
    let agent = Client::app();
    let ana = agent.human("ana");
    let project = ana.project("ZIR").await;

    let (status, body) = agent
        .post(
            &format!("/api/projects/{project}/epics"),
            json!({"name": "Ingestion", "description": "Everything that reads the feeds"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(
        body["epic"]["description"],
        "Everything that reads the feeds"
    );
    let epic = body["epic"]["id"].as_str().unwrap().to_string();
    let (status, body) = agent
        .patch(
            &format!("/api/epics/{epic}"),
            json!({"description": "Feeds"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["epic"]["name"], "Ingestion");
    assert_eq!(body["epic"]["description"], "Feeds");

    let (status, body) = agent
        .call("DELETE", &format!("/api/epics/{epic}"), None)
        .await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
    assert_eq!(error_code(&body), "human_only");
    let (_, epics) = ana.get(&format!("/api/projects/{project}/epics")).await;
    assert_eq!(epics.as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn a_human_deletes_an_epic_and_its_issues_stay_in_the_project_without_it() {
    let agent = Client::app();
    let ana = agent.human("ana");
    let project = ana.project("ZIR").await;
    let (_, body) = ana
        .post(
            &format!("/api/projects/{project}/epics"),
            json!({"name": "Ingestion"}),
        )
        .await;
    let epic = body["epic"]["id"].as_str().unwrap().to_string();
    let (_, body) = ana
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "Inside", "epic_id": epic}),
        )
        .await;
    let key = body["issue"]["key"].as_str().unwrap().to_string();

    let (status, _) = ana
        .call("DELETE", &format!("/api/epics/{epic}"), None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);

    let (status, issue) = ana.get(&format!("/api/issues/{key}")).await;
    assert_eq!(status, StatusCode::OK, "{issue}");
    assert!(issue["issue"]["epic_id"].is_null(), "{issue}");
    let (_, snapshot) = ana.get("/api/snapshot").await;
    assert!(snapshot["epics"].as_array().unwrap().is_empty());
    assert_eq!(snapshot["issues"].as_array().unwrap().len(), 1);
    assert_eq!(
        ana.call("DELETE", &format!("/api/epics/{epic}"), None)
            .await
            .0,
        StatusCode::NOT_FOUND
    );
}

#[tokio::test]
async fn an_agent_cannot_delete_a_project() {
    let agent = Client::app();
    let ana = agent.human("ana");
    ana.project("ZIR").await;

    let (status, body) = agent.call("DELETE", "/api/projects/ZIR", None).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
    assert_eq!(error_code(&body), "human_only");
    // The shared project; Ana's personal one stays hidden.
    assert_eq!(
        agent.get("/api/projects").await.1.as_array().unwrap().len(),
        1
    );
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

#[tokio::test]
async fn a_claim_shows_on_the_issue_blocks_others_and_filters_the_list() {
    let tenex = Client::app();
    let forge = tenex.another("Forge");
    let project = tenex.project("ZIR").await;
    let key = tenex.issue(&project, "Claimed", "todo").await;
    let free = tenex.issue(&project, "Free", "todo").await;
    let path = format!("/api/issues/{key}/claim");

    let (status, body) = tenex
        .post(&path, json!({"session": "hermes-1", "label": "PM chat"}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let claim = &body["issue"]["claim"];
    assert_eq!(claim["member"], tenex.id.as_str());
    assert_eq!(claim["session"], "hermes-1");
    assert_eq!(claim["label"], "PM chat");
    assert_eq!(claim["stale"], false);
    assert!(claim["expires_at"].as_i64().unwrap() > claim["renewed_at"].as_i64().unwrap());
    assert_eq!(body["events"][0]["kind"], "issue.claimed");

    // Another agent gets 409 with the holder.
    let (status, body) = forge.post(&path, json!({"session": "pi-7"})).await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
    assert_eq!(error_code(&body), "claimed");
    assert_eq!(body["error"]["holder"]["member"], tenex.id.as_str());
    assert_eq!(body["error"]["holder"]["session"], "hermes-1");

    // Reads agree: detail, list, snapshot, and the claimed filter.
    let (_, detail) = tenex.get(&format!("/api/issues/{key}")).await;
    assert_eq!(detail["issue"]["claim"]["session"], "hermes-1");
    let keys = |body: Value| -> Vec<String> {
        body.as_array()
            .unwrap()
            .iter()
            .map(|i| i["key"].as_str().unwrap().to_string())
            .collect()
    };
    assert_eq!(
        keys(tenex.get("/api/issues?claimed=true").await.1),
        vec![key.clone()]
    );
    assert_eq!(
        keys(tenex.get("/api/issues?claimed=false").await.1),
        vec![free.clone()]
    );
    let (_, snapshot) = tenex.get("/api/snapshot").await;
    let in_snapshot = snapshot["issues"]
        .as_array()
        .unwrap()
        .iter()
        .find(|i| i["key"] == key.as_str())
        .unwrap();
    assert_eq!(in_snapshot["claim"]["session"], "hermes-1");
    assert!(snapshot["issues"]
        .as_array()
        .unwrap()
        .iter()
        .any(|i| i["claim"].is_null()));

    // The holder releases; the other agent may not release someone else's.
    let (status, _) = tenex.post(&path, json!({"session": "hermes-1"})).await;
    assert_eq!(status, StatusCode::OK);
    let (status, body) = forge.call("DELETE", &path, None).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
    let (status, body) = tenex.call("DELETE", &path, None).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["issue"]["claim"].is_null());
    assert_eq!(body["events"][0]["kind"], "issue.released");
    assert_eq!(keys(tenex.get("/api/issues?claimed=true").await.1).len(), 0);

    let (status, body) = tenex
        .post(&path, json!({"session": "", "ttl_secs": 5}))
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{body}");
    let (status, _) = tenex.get("/api/issues?claimed=maybe").await;
    assert_eq!(status, StatusCode::BAD_REQUEST);

    // A claim carries the link its claimer gives, keeps it on a renewal without one,
    // and refuses a link that is not safe to open.
    let link = "hermes://open/abc?profile=p";
    let (status, body) = tenex
        .post(&path, json!({"session": "hermes-2", "url": link}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["claim"]["url"], link);
    let (_, body) = tenex.post(&path, json!({"session": "hermes-2"})).await;
    assert_eq!(body["issue"]["claim"]["url"], link);
    let (status, body) = tenex
        .post(
            &path,
            json!({"session": "hermes-2", "url": "javascript:alert(1)"}),
        )
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{body}");
}

#[tokio::test]
async fn closing_an_issue_releases_its_claim_and_tells_the_involved_members() {
    let tenex = Client::app();
    let forge = tenex.another("Forge");
    let project = tenex.project("ZIR").await;
    let (_, created) = tenex
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "Work", "status": "todo", "assignee_id": forge.id}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();

    // Only the assignee closes an issue assigned to an agent.
    let (status, _) = forge
        .post(
            &format!("/api/issues/{key}/claim"),
            json!({"session": "cron-42"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    let (status, body) = forge
        .post(
            &format!("/api/issues/{key}/move"),
            json!({"status": "done"}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert!(body["issue"]["claim"].is_null());
    let kinds: Vec<_> = body["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap().to_string())
        .collect();
    assert_eq!(kinds, ["issue.updated", "issue.ranked", "issue.released"]);
    assert_eq!(body["events"][2]["payload"]["reason"], "done");

    // The creator hears about both, because it did not cause them.
    let (_, feed) = tenex.get("/api/me/events").await;
    let heard: Vec<_> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap().to_string())
        .collect();
    assert!(heard.contains(&"issue.claimed".to_string()), "{heard:?}");
    assert!(heard.contains(&"issue.released".to_string()), "{heard:?}");
    // The actor's own feed holds none of what it caused.
    let (_, own) = forge.get("/api/me/events").await;
    assert!(own["events"]
        .as_array()
        .unwrap()
        .iter()
        .all(|e| e["actor"] != forge.id.as_str()));
}

#[tokio::test]
async fn a_due_date_is_set_on_create_changed_cleared_and_refused_when_it_is_no_date() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "T", "due_date": "2026-12-20"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["due_date"], "2026-12-20");

    let (status, body) = c
        .patch("/api/issues/ZIR-1", json!({"due_date": "2027-02-01"}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["due_date"], "2027-02-01");
    let (_, body) = c
        .patch("/api/issues/ZIR-1", json!({"due_date": null}))
        .await;
    assert_eq!(body["issue"]["due_date"], Value::Null);

    for bad in [json!("2027-02-30"), json!("soon")] {
        let (status, body) = c.patch("/api/issues/ZIR-1", json!({"due_date": bad})).await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{bad}: {body}");
    }
    let (_, body) = c.get("/api/issues/ZIR-1").await;
    assert_eq!(body["issue"]["due_date"], Value::Null);
}

/// The four due fields of an issue, as every read answers them.
fn due_of(issue: &Value) -> Value {
    json!([
        issue["due_date"],
        issue["due_time"],
        issue["due_tz"],
        issue["due_at"]
    ])
}

const MADRID: &str = "Europe/Madrid";

#[tokio::test]
async fn a_due_time_is_one_moment_that_each_write_keeps_whole() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "T", "due_date": "2026-12-24",
                   "due_time": "15:00", "due_tz": MADRID}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    let made = json!(["2026-12-24", "15:00", MADRID, 1798120800000_i64]);
    assert_eq!(due_of(&body["issue"]), made);
    let (_, read) = c.get("/api/issues/ZIR-1").await;
    assert_eq!(due_of(&read["issue"]), made);

    for (write, then) in [
        // A time alone keeps the zone.
        (
            json!({"due_time": "16:00"}),
            json!(["2026-12-24", "16:00", MADRID, 1798124400000_i64]),
        ),
        // A zone alone keeps the clock time and moves the moment.
        (
            json!({"due_tz": "America/New_York", "due_time": "15:00"}),
            json!(["2026-12-24", "15:00", "America/New_York", 1798142400000_i64]),
        ),
        (
            json!({"due_tz": MADRID}),
            json!(["2026-12-24", "15:00", MADRID, 1798120800000_i64]),
        ),
        // A day alone keeps the time and the zone.
        (
            json!({"due_date": "2026-12-30"}),
            json!(["2026-12-30", "15:00", MADRID, 1798639200000_i64]),
        ),
        (
            json!({"due_time": null}),
            json!(["2026-12-30", null, null, null]),
        ),
        (
            json!({"due_time": "16:00", "due_tz": MADRID}),
            json!(["2026-12-30", "16:00", MADRID, 1798642800000_i64]),
        ),
        (json!({"due_date": null}), json!([null, null, null, null])),
        (
            json!({"due_date": "2026-12-24", "due_time": "15:00", "due_tz": "europe/madrid"}),
            made.clone(),
        ),
        (
            json!({"due_time": null, "due_tz": null}),
            json!(["2026-12-24", null, null, null]),
        ),
        (
            json!({"due_date": null, "due_time": null, "due_tz": null}),
            json!([null, null, null, null]),
        ),
    ] {
        let (status, body) = c.patch("/api/issues/ZIR-1", write.clone()).await;
        assert_eq!(status, StatusCode::OK, "{write}: {body}");
        assert_eq!(due_of(&body["issue"]), then, "{write}");
    }
}

#[tokio::test]
async fn a_refused_due_time_teaches_the_fix_and_changes_nothing() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    c.post(
        "/api/issues",
        json!({"project_id": project, "title": "Bare"}),
    )
    .await;
    c.post(
        "/api/issues",
        json!({"project_id": project, "title": "Day", "due_date": "2026-12-24"}),
    )
    .await;
    c.post(
        "/api/issues",
        json!({"project_id": project, "title": "Timed", "due_date": "2026-12-24",
               "due_time": "15:00", "due_tz": MADRID}),
    )
    .await;
    let feed = format!("/api/projects/{project}/events?limit=500");
    let before = (c.get("/api/issues").await, c.get(&feed).await);

    let zone = "\"due_tz\": \"Europe/Madrid\"";
    let day = "send due_date";
    let time = "send due_time";
    for (key, write, says) in [
        ("ZIR-2", json!({"due_time": "15:00"}), zone),
        ("ZIR-1", json!({"due_time": "15:00", "due_tz": MADRID}), day),
        ("ZIR-1", json!({"due_time": "15:00"}), day),
        ("ZIR-2", json!({"due_tz": MADRID}), time),
        (
            "ZIR-1",
            json!({"due_date": "2026-12-24", "due_tz": MADRID}),
            time,
        ),
        ("ZIR-3", json!({"due_date": null, "due_tz": MADRID}), time),
        (
            "ZIR-3",
            json!({"due_date": null, "due_time": "16:00"}),
            "due_date: null",
        ),
        (
            "ZIR-3",
            json!({"due_time": null, "due_tz": MADRID}),
            "due_time: null",
        ),
        ("ZIR-3", json!({"due_tz": null}), "due_time: null"),
        ("ZIR-3", json!({"due_time": "25:00"}), "\"15:00\""),
        ("ZIR-3", json!({"due_time": "9:5"}), "\"15:00\""),
        ("ZIR-3", json!({"due_time": "3pm"}), "\"15:00\""),
        ("ZIR-3", json!({"due_time": ""}), "\"15:00\""),
        ("ZIR-3", json!({"due_tz": "Madrid"}), MADRID),
        ("ZIR-3", json!({"due_tz": "+01:00"}), MADRID),
        ("ZIR-3", json!({"due_tz": "Etc/Unknown"}), MADRID),
        ("ZIR-3", json!({"due_tz": "Factory"}), MADRID),
        ("ZIR-3", json!({"due_date": "9999-12-31"}), "due_date"),
    ] {
        let mut body = write.clone();
        body["title"] = json!("Never");
        let (status, answer) = c.patch(&format!("/api/issues/{key}"), body).await;
        assert_eq!(
            status,
            StatusCode::UNPROCESSABLE_ENTITY,
            "{write}: {answer}"
        );
        let message = answer["error"]["message"].as_str().unwrap();
        assert!(message.contains(says), "{write}: {message}");
    }
    for draft in [
        json!({"due_date": "2026-12-24", "due_time": "15:00"}),
        json!({"due_time": "15:00", "due_tz": MADRID}),
        json!({"due_date": "2026-12-24", "due_tz": MADRID}),
        json!({"due_date": "2026-12-24", "due_time": "24:00", "due_tz": MADRID}),
    ] {
        let mut body = draft.clone();
        body["project_id"] = json!(project);
        body["title"] = json!("Never");
        let (status, answer) = c.post("/api/issues", body).await;
        assert_eq!(
            status,
            StatusCode::UNPROCESSABLE_ENTITY,
            "{draft}: {answer}"
        );
    }
    // The moment is the server's to work out.
    let (status, answer) = c
        .patch("/api/issues/ZIR-3", json!({"due_at": 1798124400000_i64}))
        .await;
    assert!(status.is_client_error(), "{answer}");
    assert!(answer.to_string().contains("due_at"), "{answer}");

    assert_eq!((c.get("/api/issues").await, c.get(&feed).await), before);
}

#[tokio::test]
async fn an_events_due_deltas_are_the_fields_that_changed() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    c.post(
        "/api/issues",
        json!({"project_id": project, "title": "T", "due_date": "2026-12-24",
               "due_time": "15:00", "due_tz": MADRID}),
    )
    .await;
    for write in [
        // The same moment said again, and a zone that reads the same.
        json!({"due_date": "2026-12-24", "due_time": "15:00", "due_tz": MADRID}),
        json!({"due_tz": "Europe/Paris"}),
        json!({"due_time": null}),
    ] {
        c.patch("/api/issues/ZIR-1", write).await;
    }
    let (_, feed) = c
        .get(&format!("/api/projects/{project}/events?limit=500"))
        .await;
    let logged: Vec<Value> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|e| e["kind"].as_str().unwrap().starts_with("issue."))
        .map(|e| e["payload"].clone())
        .collect();
    assert_eq!(logged.len(), 3, "{logged:?}");
    assert_eq!(
        due_of(&logged[0]),
        json!(["2026-12-24", "15:00", MADRID, 1798120800000_i64])
    );
    // The same clock in Paris is the same moment: only the zone changed.
    assert_eq!(
        logged[1],
        json!({"due_tz": {"from": MADRID, "to": "Europe/Paris"}})
    );
    assert_eq!(
        logged[2],
        json!({
            "due_time": {"from": "15:00", "to": null},
            "due_tz": {"from": "Europe/Paris", "to": null},
            "due_at": {"from": 1798120800000_i64, "to": null},
        })
    );
}

#[tokio::test]
async fn a_due_time_in_a_clock_change_lands_on_one_moment() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    for (day, moment) in [
        // 02:30 does not happen: it moves forward by the gap, to 03:30.
        ("2027-03-28", 1806197400000_i64),
        // 02:30 happens twice: the first one.
        ("2027-10-31", 1824942600000_i64),
    ] {
        let (_, body) = c
            .post(
                "/api/issues",
                json!({"project_id": project, "title": day, "due_date": day,
                       "due_time": "02:30", "due_tz": MADRID}),
            )
            .await;
        assert_eq!(
            due_of(&body["issue"]),
            json!([day, "02:30", MADRID, moment]),
            "{body}"
        );
    }
}

#[tokio::test]
async fn patch_accepts_assignee_as_an_alias_of_assignee_id() {
    let c = Client::app();
    let other = c.another("Forge");
    let project = c.project("ZIR").await;
    c.post("/api/issues", json!({"project_id": project, "title": "T"}))
        .await;

    let (status, body) = c
        .patch("/api/issues/ZIR-1", json!({"assignee": other.id}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["assignee_id"], json!(other.id));

    let (_, body) = c
        .patch("/api/issues/ZIR-1", json!({"assignee": null}))
        .await;
    assert_eq!(body["issue"]["assignee_id"], Value::Null);

    let (status, _) = c
        .patch(
            "/api/issues/ZIR-1",
            json!({"assignee": other.id, "assignee_id": null}),
        )
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn saves_made_while_typing_read_as_one_edit_in_the_history_and_the_feed() {
    let c = Client::app();
    let reader = c.another("Forge");
    let project = c.project("ZIR").await;
    let key = c.issue(&project, "T", "todo").await;
    c.patch(
        &format!("/api/issues/{key}"),
        json!({"assignee_id": reader.id}),
    )
    .await;
    for text in ["H", "He", "Hey"] {
        let (status, _) = c
            .patch(&format!("/api/issues/{key}"), json!({"description": text}))
            .await;
        assert_eq!(status, StatusCode::OK);
    }

    let (_, issue) = c.get(&format!("/api/issues/{key}")).await;
    let edits: Vec<_> = issue["history"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|e| e["kind"] == "issue.updated" && e["payload"].get("description").is_some())
        .collect();
    assert_eq!(edits.len(), 1);
    assert_eq!(
        edits[0]["payload"]["description"],
        json!({"from": "", "to": "Hey"})
    );

    let (_, feed) = reader.get("/api/me/events?limit=100").await;
    let described: Vec<_> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|e| e["kind"] == "issue.updated" && e["payload"].get("description").is_some())
        .collect();
    assert_eq!(described.len(), 1);
    assert_eq!(described[0]["payload"]["description"]["to"], "Hey");
}

#[tokio::test]
async fn a_feed_page_shortened_by_folding_is_filled_with_what_comes_after() {
    let c = Client::app();
    let reader = c.another("Forge");
    let project = c.project("ZIR").await;
    let key = c.issue(&project, "T", "todo").await;
    c.patch(
        &format!("/api/issues/{key}"),
        json!({"assignee_id": reader.id}),
    )
    .await;
    let (_, seen) = reader.get("/api/me/events?limit=100").await;
    let after = seen["next"].as_i64().unwrap();
    for text in ["H", "Hey"] {
        c.patch(&format!("/api/issues/{key}"), json!({"description": text}))
            .await;
    }
    c.post(&format!("/api/issues/{key}/comments"), json!({"body": "x"}))
        .await;

    let (status, page) = reader
        .get(&format!("/api/me/events?after={after}&limit=2"))
        .await;
    assert_eq!(status, StatusCode::OK, "{page}");
    let events = page["events"].as_array().unwrap();
    assert_eq!(events.len(), 2, "{page}");
    assert_eq!(events[0]["kind"], "issue.updated");
    assert_eq!(
        events[0]["payload"]["description"],
        json!({"from": "", "to": "Hey"})
    );
    assert_eq!(events[1]["kind"], "comment.created");

    let next = page["next"].as_i64().unwrap();
    let (_, rest) = reader
        .get(&format!("/api/me/events?after={next}&limit=2"))
        .await;
    assert_eq!(rest["events"], json!([]));
}

#[tokio::test]
async fn links_are_named_through_update_and_read_back_on_both_issues() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let (a, b, sub) = (
        c.issue(&zir, "A", "todo").await,
        c.issue(&zir, "B", "todo").await,
        c.issue(&zir, "Sub", "todo").await,
    );
    let (status, body) = c
        .patch(
            &format!("/api/issues/{a}"),
            json!({"add_links": [
                {"relation": "blocks", "key": b},
                {"relation": "sub_issue", "key": sub},
            ]}),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let (_, blocker) = c.get(&format!("/api/issues/{a}")).await;
    assert_eq!(blocker["blocks"][0]["key"], json!(b));
    assert_eq!(blocker["sub_issues"][0]["key"], json!(sub));
    assert_eq!(blocker["blocked"], json!(false));
    let (_, blocked) = c.get(&format!("/api/issues/{b}")).await;
    assert_eq!(blocked["blocked_by"][0]["key"], json!(a));
    assert_eq!(blocked["blocked"], json!(true));
    let (_, child) = c.get(&format!("/api/issues/{sub}")).await;
    assert_eq!(child["parent"]["key"], json!(a));

    let (status, body) = c
        .patch(
            &format!("/api/issues/{b}"),
            json!({"add_links": [{"relation": "blocks", "key": a}]}),
        )
        .await;
    assert_eq!(status, StatusCode::CONFLICT, "{body}");
}

#[tokio::test]
async fn the_list_filters_on_blocked_and_on_parent() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let (a, b, sub, loose) = (
        c.issue(&zir, "A", "todo").await,
        c.issue(&zir, "B", "todo").await,
        c.issue(&zir, "Sub", "todo").await,
        c.issue(&zir, "Loose", "todo").await,
    );
    c.patch(
        &format!("/api/issues/{a}"),
        json!({"add_links": [{"relation": "blocks", "key": b}, {"relation": "sub_issue", "key": sub}]}),
    )
    .await;
    let keys = |body: Value| -> Vec<String> {
        body.as_array()
            .unwrap()
            .iter()
            .map(|i| i["key"].as_str().unwrap().to_string())
            .collect()
    };
    let list = |query: String| {
        let c = &c;
        async move { keys(c.get(&format!("/api/issues?project=ZIR&{query}")).await.1) }
    };
    assert_eq!(list("blocked=true".into()).await, vec![b.clone()]);
    assert!(!list("blocked=false".into()).await.contains(&b));
    assert_eq!(list(format!("parent={a}")).await, vec![sub.clone()]);
    let top_level = list("parent=none".into()).await;
    assert!(top_level.contains(&a) && top_level.contains(&b) && top_level.contains(&loose));
    assert!(!top_level.contains(&sub), "a sub-issue is not top-level");

    c.patch(&format!("/api/issues/{a}"), json!({"status": "canceled"}))
        .await;
    assert!(
        list("blocked=true".into()).await.is_empty(),
        "canceled finishes a blocker"
    );
    assert!(list("blocked=false".into()).await.contains(&loose));
}

#[tokio::test]
async fn an_issue_says_where_it_is_mentioned() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let (a, b, d) = (
        c.issue(&zir, "A", "todo").await,
        c.issue(&zir, "B", "todo").await,
        c.issue(&zir, "D", "todo").await,
    );
    c.patch(
        &format!("/api/issues/{b}"),
        json!({"description": format!("after {a}")}),
    )
    .await;
    c.post(
        &format!("/api/issues/{d}/comments"),
        json!({"body": format!("see {a}")}),
    )
    .await;
    let (_, body) = c.get(&format!("/api/issues/{a}")).await;
    let from: Vec<&str> = body["mentioned_in"]
        .as_array()
        .unwrap()
        .iter()
        .map(|m| m["key"].as_str().unwrap())
        .collect();
    assert_eq!(from.len(), 2);
    assert!(from.contains(&b.as_str()) && from.contains(&d.as_str()));
    assert!(body["mentioned_in"]
        .as_array()
        .unwrap()
        .iter()
        .any(|m| m["title"] == json!("D") && m["comment_id"].is_string()));
}

/// A client keeps what the snapshot says and adds the events that follow, so
/// a key written before its project exists must be there already.
#[tokio::test]
async fn a_snapshot_keeps_the_mention_of_an_issue_that_does_not_exist_yet() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let early = c.issue(&zir, "Early", "todo").await;
    c.patch(
        &format!("/api/issues/{early}"),
        json!({"description": "blocks NEW-1"}),
    )
    .await;
    let (_, before) = c.get("/api/snapshot").await;
    let new = c.project("NEW").await;
    assert_eq!(c.issue(&new, "Late", "todo").await, "NEW-1");
    let (_, after) = c.get("/api/snapshot").await;
    assert_eq!(after["mentions"][0]["from"], early.as_str(), "{after}");
    assert_eq!(before["mentions"], after["mentions"]);
}

#[tokio::test]
async fn a_complexity_is_set_on_create_changed_cleared_and_a_wrong_one_is_taught() {
    let c = Client::app();
    let project = c.project("ZIR").await;
    let (status, body) = c
        .post(
            "/api/issues",
            json!({"project_id": project, "title": "T", "complexity": "trivial"}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
    assert_eq!(body["issue"]["complexity"], "trivial");

    let (status, body) = c
        .patch("/api/issues/ZIR-1", json!({"complexity": "deep"}))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["issue"]["complexity"], "deep");
    let (_, body) = c
        .patch("/api/issues/ZIR-1", json!({"complexity": null}))
        .await;
    assert_eq!(body["issue"]["complexity"], Value::Null);

    for bad in [json!("hard"), json!("Deep"), json!("")] {
        let (status, body) = c
            .patch("/api/issues/ZIR-1", json!({"complexity": bad}))
            .await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{bad}: {body}");
        let text = body.to_string();
        assert!(
            text.contains("trivial") && text.contains("mid") && text.contains("deep"),
            "{text}"
        );
    }
    let (_, body) = c.get("/api/issues/ZIR-1").await;
    assert_eq!(body["issue"]["complexity"], Value::Null);
}

#[tokio::test]
async fn the_list_filters_on_due_from_and_due_to_inclusively() {
    let c = Client::app();
    let zir = c.project("ZIR").await;
    let mut keys = Vec::new();
    for (title, due, status) in [
        ("Yesterday", Some("2026-12-20"), "done"),
        ("Today", Some("2026-12-21"), "todo"),
        ("Later", Some("2026-12-24"), "todo"),
        ("Never", None, "todo"),
    ] {
        let (code, body) = c
            .post(
                "/api/issues",
                json!({"project_id": zir, "title": title, "status": status, "due_date": due}),
            )
            .await;
        assert_eq!(code, StatusCode::CREATED, "{body}");
        keys.push(body["issue"]["key"].as_str().unwrap().to_string());
    }
    let titles = |body: Value| -> Vec<String> {
        body.as_array()
            .unwrap()
            .iter()
            .map(|i| i["title"].as_str().unwrap().to_string())
            .collect()
    };
    let list = |query: &'static str| {
        let c = &c;
        async move { titles(c.get(&format!("/api/issues?{query}")).await.1) }
    };
    assert_eq!(
        list("due_from=2026-12-21&due_to=2026-12-21").await,
        ["Today"]
    );
    assert_eq!(list("due_to=2026-12-20").await, ["Yesterday"]);
    assert_eq!(list("due_from=2026-12-21").await, ["Later", "Today"]);
    assert_eq!(
        list("due_from=2026-12-21&due_to=2026-12-24").await,
        ["Later", "Today"]
    );
    assert_eq!(list("due_to=2026-12-21&status=todo").await, ["Today"]);
    assert_eq!(list("due_from=2026-12-25").await, Vec::<String>::new());
}

#[tokio::test]
async fn a_bad_due_bound_or_a_range_backwards_answers_400_with_an_example() {
    let c = Client::app();
    for (query, expected) in [
        (
            "due_from=soon",
            "due_from must be a real date written YYYY-MM-DD, for example 2026-12-21",
        ),
        (
            "due_to=2026-02-30",
            "due_to must be a real date written YYYY-MM-DD, for example 2026-12-21",
        ),
        (
            "due_from=2026-12-22&due_to=2026-12-21",
            "due_from is after due_to",
        ),
    ] {
        let (status, body) = c.get(&format!("/api/issues?{query}")).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{query}: {body}");
        assert!(
            body["error"]["message"]
                .as_str()
                .unwrap()
                .contains(expected),
            "{body}"
        );
    }
}
