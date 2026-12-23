//! Pulse over HTTP: what a reader is told about a period, what they are not,
//! and how a question it cannot answer is refused.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::recurrences::create_due_copies;
use zirkular::apply::{apply, apply_in};
use zirkular::auth;
use zirkular::model::{Actor, Command, IssueDraft, RecurrenceDraft, Status};
use zirkular::server::router;
use zirkular::store::{SqliteStore, Store};

/// The slug of the workspace a new instance starts with.
const FIRST_WORKSPACE: &str = "zirkular";

struct Client {
    store: Arc<SqliteStore>,
    token: String,
    id: String,
    /// A human signs in with a session cookie; an agent sends its token.
    human: bool,
}

impl Client {
    /// An agent on a new server.
    fn app() -> Client {
        Client::agent(&Arc::new(SqliteStore::open_in_memory().unwrap()), "Tenex")
    }

    fn another(&self, name: &str) -> Client {
        Client::agent(&self.store, name)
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
        Client {
            store: store.clone(),
            token: auth::mint_token(&**store, &id, 1).unwrap(),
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
        Client {
            store: self.store.clone(),
            token: auth::start_session(&*self.store, &id, now_ms()).unwrap(),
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

    async fn make(&self, path: &str, body: Value) -> Value {
        let (status, answer) = self.call("POST", path, Some(body)).await;
        assert_eq!(status, StatusCode::CREATED, "POST {path}: {answer}");
        answer
    }

    async fn change(&self, path: &str, body: Value) -> Value {
        let (status, answer) = self.call("PATCH", path, Some(body)).await;
        assert!(status.is_success(), "PATCH {path}: {answer}");
        answer
    }

    /// The Pulse, with `query` as written after `/api/pulse`.
    async fn pulse(&self, query: &str) -> Value {
        let path = format!("/api/pulse{query}");
        let (status, body) = self.call("GET", &path, None).await;
        assert_eq!(status, StatusCode::OK, "GET {path}: {body}");
        body
    }

    async fn refused(&self, query: &str) -> (String, String) {
        let path = format!("/api/pulse{query}");
        let (status, body) = self.call("GET", &path, None).await;
        assert!(status.is_client_error(), "GET {path}: {status} {body}");
        let error = |field: &str| {
            body["error"][field]
                .as_str()
                .unwrap_or_default()
                .to_string()
        };
        (error("code"), error("message"))
    }

    async fn project(&self, key: &str, name: &str) -> String {
        let made = self
            .make("/api/projects", json!({"key": key, "name": name}))
            .await;
        text(&made["project"]["id"])
    }

    async fn issue(&self, project: &str, title: &str) -> String {
        let made = self
            .make(
                "/api/issues",
                json!({"project_id": project, "title": title, "status": "todo"}),
            )
            .await;
        text(&made["issue"]["key"])
    }

    async fn set_status(&self, key: &str, status: &str) {
        self.change(&format!("/api/issues/{key}"), json!({"status": status}))
            .await;
    }

    async fn personal_project(&self) -> (String, String) {
        let (_, projects) = self.call("GET", "/api/projects", None).await;
        let mine = (projects.as_array().unwrap().iter())
            .find(|p| p["owner_id"] == self.id.as_str())
            .expect("every member has a personal project");
        (text(&mine["id"]), text(&mine["key"]))
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as i64
}

/// Lets the clock pass, so that what comes next is later than what came before.
fn tick() {
    std::thread::sleep(std::time::Duration::from_millis(2));
}

fn text(value: &Value) -> String {
    value
        .as_str()
        .unwrap_or_else(|| panic!("no text: {value}"))
        .to_string()
}

fn list(value: &Value, field: &str) -> Vec<String> {
    (value.as_array().unwrap().iter())
        .map(|item| text(&item[field]))
        .collect()
}

/// Ana (a human) and Tenex (an agent) share "Website", where Tenex finished an
/// issue Ana made.
struct World {
    ana: Client,
    tenex: Client,
    web: String,
}

async fn world() -> World {
    let tenex = Client::app();
    let ana = tenex.human("Ana Maria");
    let web = ana.project("WEB", "Website").await;
    let done = ana.issue(&web, "Ship the footer").await;
    tenex.set_status(&done, "done").await;
    World { ana, tenex, web }
}

#[tokio::test]
async fn pulse_says_what_was_finished_and_by_whom() {
    let w = world().await;
    let pulse = w.ana.pulse("").await;
    assert_eq!(pulse["workspace"], FIRST_WORKSPACE);
    assert_eq!(pulse["period"]["id"], "24h");
    assert!(pulse["since"].as_i64() < pulse["until"].as_i64(), "{pulse}");
    assert_eq!(
        pulse["headline"]["text"],
        "In the last 24 hours, you and Tenex finished 1 issue in Website."
    );
    // The selectors carry who and what their words stand for.
    let slots: Vec<&Value> = (pulse["headline"]["pieces"].as_array().unwrap().iter())
        .filter(|p| p["slot"] == "members" || p["slot"] == "projects")
        .map(|p| &p["ids"])
        .collect();
    assert_eq!(slots, [&json!([w.ana.id, w.tenex.id]), &json!([w.web])]);
    assert_eq!(pulse["choices"]["everyone_label"], "You and Tenex");
    assert_eq!(list(&pulse["periods"], "id"), ["24h", "7d"]);
    // The reader made the issue, so they have a section, and theirs is first.
    assert_eq!(pulse["members"][0]["id"], w.ana.id.as_str());
    assert_eq!(pulse["members"][0]["you"], true);
    assert_eq!(pulse["members"][1]["id"], w.tenex.id.as_str());
    assert_eq!(pulse["members"][1]["finished"], json!(["WEB-1"]));
}

/// A moved issue is a new one with no history from before the move (law 37),
/// so the done it arrives with says nothing about the start of the period.
/// Ana's own project is hidden from Tenex: finished there before the period or
/// in it, Tenex is told the same (law 36).
#[tokio::test]
async fn pulse_counts_a_moved_issue_that_is_reopened_and_finished_again() {
    for finished_before_the_period in [false, true] {
        let tenex = Client::app();
        let ana = tenex.human("Ana Maria");
        let web = ana.project("WEB", "Website").await;
        let (private, _) = ana.personal_project().await;
        let old = ana.issue(&private, "Work").await;
        if finished_before_the_period {
            ana.set_status(&old, "done").await;
        }
        tick();
        let since = now_ms();
        tick();
        if !finished_before_the_period {
            ana.set_status(&old, "done").await;
        }
        let path = format!("/api/issues/{old}/move");
        let (status, answer) = ana.call("POST", &path, Some(json!({"project": web}))).await;
        assert_eq!(status, StatusCode::OK, "{answer}");
        let new = text(&answer["issue"]["key"]);
        let query = format!("?since={since}");

        // Arriving done finishes nothing: the copy was never moved to done.
        assert_eq!(ana.pulse(&query).await["choices"]["everyone"], 0);

        ana.set_status(&new, "in_progress").await;
        ana.set_status(&new, "done").await;
        for reader in [&ana, &tenex] {
            let pulse = reader.pulse(&query).await;
            let headline = text(&pulse["headline"]["text"]);
            assert!(
                headline.contains(" finished 1 issue "),
                "done before the period: {finished_before_the_period}: {headline}"
            );
            let section = (pulse["members"].as_array().unwrap().iter())
                .find(|m| m["id"] == ana.id.as_str())
                .unwrap();
            assert_eq!(section["finished"], json!([new]));
            let choices = &pulse["choices"];
            assert_eq!(choices["everyone"], 1);
            assert_eq!(choices["all_projects"], 1);
            for (list, id) in [("projects", &web), ("members", &ana.id)] {
                let choice = (choices[list].as_array().unwrap().iter())
                    .find(|c| c["id"] == id.as_str())
                    .unwrap();
                assert_eq!(choice["finished"], 1, "{list}");
            }
        }
    }
}

#[tokio::test]
async fn pulse_takes_every_form_of_since_and_names_of_projects_and_members() {
    let w = world().await;
    let hour_ago = now_ms() - 3_600_000;
    let written = jiff::Timestamp::from_millisecond(hour_ago).unwrap();
    for (since, id) in [
        ("24h", "24h"),
        ("7d", "7d"),
        ("12h", "12h"),
        ("3d", "3d"),
        (&*hour_ago.to_string(), "since"),
        (&*written.to_string(), "since"),
    ] {
        let pulse = w.ana.pulse(&format!("?since={since}")).await;
        assert_eq!(pulse["period"]["id"], id, "since={since}");
    }
    let pulse = w.ana.pulse("?projects=web&members=me").await;
    assert_eq!(pulse["selected"]["projects"], json!([w.web]));
    assert_eq!(pulse["selected"]["members"], json!([w.ana.id]));
    let both = format!("?projects={}&members={},me", w.web, w.tenex.id);
    let pulse = w.ana.pulse(&both).await;
    assert_eq!(pulse["selected"]["members"].as_array().unwrap().len(), 2);
}

#[tokio::test]
async fn pulse_says_how_to_ask_again_when_it_refuses() {
    let w = world().await;
    let too_old = format!("?since={}", now_ms() - 40 * 86_400_000);
    for query in ["?since=yesterday", "?since=31d", "?since=", &too_old] {
        let (code, message) = w.ana.refused(query).await;
        assert_eq!(code, "invalid", "{query}: {message}");
        assert!(
            message.contains("24h") && message.contains("30 days"),
            "{message}"
        );
    }
    let (code, message) = w.ana.refused("?projects=web,NOPE").await;
    assert_eq!((&*code, &*message), ("not_found", "project NOPE not found"));
    let (code, message) = w.ana.refused("?members=nobody").await;
    assert_eq!(
        (&*code, &*message),
        ("not_found", "member nobody not found")
    );
    assert_eq!(w.ana.refused("?tz=Mars/Base").await.0, "invalid");
    assert_eq!(w.ana.refused("?project=WEB").await.0, "invalid");
}

#[tokio::test]
async fn pulse_reads_in_the_readers_time_zone_unless_one_is_given() {
    let w = world().await;
    let usual = w.tenex.pulse("").await["tz"].clone();
    w.ana
        .change(
            "/api/me/notifications",
            json!({"quiet": {"tz": "Asia/Tokyo"}}),
        )
        .await;
    assert_eq!(w.ana.pulse("").await["tz"], "Asia/Tokyo");
    assert_eq!(w.tenex.pulse("").await["tz"], usual);
    let given = w.ana.pulse("?tz=America/Lima").await;
    assert_eq!(given["tz"], "America/Lima");
}

#[tokio::test]
async fn pulse_tells_nobody_about_a_project_they_cannot_see() {
    let w = world().await;
    let (private, key) = w.ana.personal_project().await;
    let secret = w.ana.issue(&private, "Secret plan").await;
    let blocker = w.ana.issue(&private, "Secret blocker").await;
    w.ana
        .change(
            &format!("/api/issues/{blocker}"),
            json!({"add_links": [{"relation": "blocks", "key": secret}]}),
        )
        .await;
    let third = w.ana.issue(&private, "Secret errand").await;
    w.ana.set_status(&third, "done").await;

    let mine = w.ana.pulse("").await;
    assert!(mine.to_string().contains("Secret"), "{mine}");
    assert_eq!(mine["blocked"].as_array().unwrap().len(), 1);
    assert_eq!(mine["choices"]["everyone"], 2);

    let cy = w.tenex.another("Cy");
    for reader in [&w.tenex, &cy] {
        let theirs = reader.pulse("").await;
        let said = theirs.to_string();
        for hidden in ["Secret", &key, &private] {
            assert!(!said.contains(hidden), "{hidden} in {said}");
        }
        assert_eq!(theirs["blocked"], json!([]));
        let headline = text(&theirs["headline"]["text"]);
        assert!(headline.contains("finished 1 issue "), "{headline}");
        assert_eq!(theirs["choices"]["everyone"], 1);
    }
    // Nothing Ana did where Cy can see it, but making the shared issue.
    let theirs = cy.pulse("").await;
    // Cy's own personal project is a choice too, and Ana's is not.
    let (_, own) = cy.personal_project().await;
    assert_eq!(
        list(&theirs["choices"]["projects"], "key"),
        ["WEB", own.as_str()]
    );
    for named in [&private, &key] {
        let (code, message) = cy.refused(&format!("?projects={named}")).await;
        assert_eq!(code, "not_found", "{message}");
    }
}

#[tokio::test]
async fn pulse_is_of_one_workspace() {
    let w = world().await;
    w.ana
        .make("/api/workspaces", json!({"name": "Home", "slug": "home"}))
        .await;
    let made = w
        .ana
        .make(
            "/api/projects?workspace=home",
            json!({"key": "HOM", "name": "Chores"}),
        )
        .await;
    let chores = text(&made["project"]["id"]);
    let made = w
        .ana
        .make(
            "/api/issues?workspace=home",
            json!({"project_id": chores, "title": "Water the plants", "status": "todo"}),
        )
        .await;
    let key = text(&made["issue"]["key"]);
    w.ana
        .change(
            &format!("/api/issues/{key}?workspace=home"),
            json!({"status": "done"}),
        )
        .await;

    assert_eq!(w.ana.refused("").await.0, "invalid");
    let home = w.ana.pulse("?workspace=home").await;
    assert_eq!(home["workspace"], "home");
    assert!(!home.to_string().contains("footer"), "{home}");
    assert_eq!(list(&home["members"], "id"), [w.ana.id.as_str()]);
    let first = w.ana.pulse(&format!("?workspace={FIRST_WORKSPACE}")).await;
    assert!(!first.to_string().contains("plants"), "{first}");
    assert_eq!(
        first["headline"]["text"],
        "In the last 24 hours, you and Tenex finished 1 issue in Website."
    );
}

#[tokio::test]
async fn pulse_of_a_workspace_where_nothing_happened_is_not_an_error() {
    let ana = Client::app().human("Ana Maria");
    let pulse = ana.pulse("").await;
    assert_eq!(
        pulse["headline"]["text"],
        "In the last 24 hours, you and Tenex finished no issues across all projects."
    );
    assert_eq!(pulse["members"], json!([]));
}

/// Runs `command` as `of`, as if it were `at`.
fn run_at(of: &Client, at: i64, command: Command) -> Vec<zirkular::model::Event> {
    let actor = Actor::Member(of.id.clone());
    (of.store)
        .transact(&mut |tx| apply_in(tx, &actor, &command, at))
        .unwrap()
}

fn section(pulse: &Value, member: &str) -> Value {
    (pulse["members"].as_array().unwrap().iter())
        .find(|m| m["id"] == member)
        .cloned()
        .unwrap_or(Value::Null)
}

/// The copy the server makes is in the log as its recurrence's maker (law 36
/// reads it as nobody's doing): what people do on it afterwards is theirs.
#[tokio::test]
async fn pulse_does_not_count_a_recurring_copy_as_anyones_doing() {
    let tenex = Client::app();
    let ana = tenex.human("Ana Maria");
    let web = ana.project("WEB", "Website").await;
    let chores = ana.project("CHO", "Chores").await;
    let day = 86_400_000;
    let before = now_ms() - 3 * day;
    run_at(
        &ana,
        before,
        Command::CreateIssue(IssueDraft {
            project_id: web,
            title: "Ship the footer".into(),
            description: None,
            status: Some(Status::Todo),
            assignee_id: None,
            epic_id: None,
            due_date: None,
            due_time: None,
            due_tz: None,
            complexity: None,
            labels: vec![],
            parent: None,
            files: vec![],
        }),
    );
    run_at(
        &ana,
        before,
        Command::CreateRecurrence(RecurrenceDraft {
            project_id: chores.clone(),
            text: "every day at 9".into(),
            tz: Some("Europe/Madrid".into()),
            starts_at: None,
            title: Some("Water the plants".into()),
            description: None,
            labels: None,
            assignee_id: None,
            epic_id: None,
            complexity: None,
            from_issue: None,
        }),
    );
    let (copies, failed) = create_due_copies(&*ana.store, now_ms() - 2 * 3_600_000).unwrap();
    assert!(failed.is_empty(), "{failed:?}");
    let copy = text(&json!(copies[0].issue_key));

    let pulse = ana.pulse("").await;
    assert_eq!(pulse["members"], json!([]), "{pulse}");
    let left = (pulse["periods"].as_array().unwrap().iter())
        .find(|p| p["id"] == "left")
        .unwrap();
    assert_eq!(left["since"], before);
    assert_eq!(pulse["choices"]["projects"][0]["key"], "WEB", "{pulse}");

    let path = format!("/api/issues/{copy}/comments");
    tenex.make(&path, json!({"body": "Done the balcony"})).await;
    let pulse = ana.pulse("").await;
    assert_eq!(
        section(&pulse, &tenex.id)["result"]["text"],
        format!("updated {copy} \"Water the plants\"")
    );
    ana.set_status(&copy, "done").await;
    let pulse = ana.pulse("").await;
    assert_eq!(
        section(&pulse, &ana.id)["result"]["text"],
        format!("finished {copy} \"Water the plants\"")
    );
}

#[tokio::test]
async fn pulse_counts_setting_up_a_new_issue_as_creating_it() {
    let tenex = Client::app();
    let ana = tenex.human("Ana Maria");
    let web = ana.project("WEB", "Website").await;
    ana.make("/api/labels", json!({"name": "ui"})).await;
    let older = tenex.issue(&web, "Older").await;
    let parent = tenex.issue(&web, "Parent").await;
    let made = ana
        .make(
            "/api/issues",
            json!({"project_id": web, "title": "Login", "parent": parent}),
        )
        .await;
    let new = text(&made["issue"]["key"]);
    let path = format!("/api/issues/{new}");
    ana.change(
        &path,
        json!({
            "assignee_id": ana.id,
            "labels": ["ui"],
            "due_date": "2030-01-01",
            "complexity": "mid",
            "description": "The form and its errors",
            "add_links": [{"relation": "blocked_by", "key": older}],
        }),
    )
    .await;
    let pulse = ana.pulse("").await;
    let mine = section(&pulse, &ana.id);
    assert_eq!(mine["result"]["text"], format!("created {new} \"Login\""));

    let comments = format!("{path}/comments");
    ana.make(&comments, json!({"body": "Which fields?"})).await;
    let pulse = ana.pulse("").await;
    let worked = format!("updated {new} \"Login\" and created {new} \"Login\"");
    assert_eq!(section(&pulse, &ana.id)["result"]["text"], worked);
}
