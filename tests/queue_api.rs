//! The pending-actions queue through the API: an answer sent with `?hold=1`
//! waits beside the log, a reopen in that time leaves no trace, and what came
//! due while the server was down is written once when it starts again.

use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use axum::response::Response;
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::issue_files::IssueFiles;
use zirkular::model::{Actor, Block, Command, Event, IssueDraft, RequestState};
use zirkular::server::router;
use zirkular::store::{SqliteStore, Store};

const EMAIL: &str = "ane@example.com";
const PASSWORD: &str = "correct horse";

/// A human, an agent and one request from the agent to the human.
struct App {
    store: Arc<SqliteStore>,
    request: String,
    ane: String,
    forge: String,
}

fn id_of(event: &Event) -> String {
    event.payload["id"].as_str().unwrap().to_string()
}

fn join_human(store: &dyn Store, name: &str, email: &str) -> String {
    id_of(
        &apply(
            store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: None,
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap()[0],
    )
}

/// An issue in `project` with a free-text question from `agent` to `human`.
fn ask(store: &dyn Store, agent: &str, human: &str, project: &str) -> String {
    let issue = apply(
        store,
        &Actor::Member(human.to_string()),
        Command::CreateIssue(IssueDraft {
            project_id: project.to_string(),
            title: "Pick a database".into(),
            description: None,
            status: None,
            note: None,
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
    )
    .unwrap()[0]
        .issue_key
        .clone()
        .unwrap();
    id_of(
        &apply(
            store,
            &Actor::Member(agent.to_string()),
            Command::CreateRequest {
                issue_key: issue,
                to: human.to_string(),
                title: "Which one?".into(),
                app: None,
                blocks: vec![Block::FreeText {
                    id: String::new(),
                    label: None,
                    placeholder: None,
                    optional: false,
                }],
            },
        )
        .unwrap()[0],
    )
}

impl App {
    fn new(store: SqliteStore) -> App {
        let store = Arc::new(store);
        let ane = join_human(&*store, "Ane Goñi", EMAIL);
        let human = Actor::Member(ane.clone());
        let forge = id_of(
            &apply(
                &*store,
                &human,
                Command::JoinAgent {
                    name: "Forge".into(),
                    avatar: "orbit".into(),
                    avatar_image: None,
                },
            )
            .unwrap()[0],
        );
        let project = id_of(
            &apply(
                &*store,
                &human,
                Command::CreateProject {
                    key: "TST".into(),
                    name: "Test".into(),
                },
            )
            .unwrap()[0],
        );
        let request = ask(&*store, &forge, &ane, &project);
        App {
            store,
            request,
            ane,
            forge,
        }
    }

    async fn send(&self, req: Request<Body>) -> Response {
        router(self.store.clone()).oneshot(req).await.unwrap()
    }

    async fn cookie(&self) -> String {
        self.cookie_of(EMAIL).await
    }

    async fn cookie_of(&self, email: &str) -> String {
        let res = self
            .post(
                "/api/login",
                None,
                json!({"email": email, "password": PASSWORD}),
            )
            .await;
        let cookie = res.headers()[header::SET_COOKIE].to_str().unwrap();
        cookie.split(';').next().unwrap().to_string()
    }

    async fn post(&self, path: &str, cookie: Option<&str>, body: Value) -> Response {
        let mut req = Request::post(path).header(header::CONTENT_TYPE, "application/json");
        if let Some(cookie) = cookie {
            req = req.header(header::COOKIE, cookie);
        }
        self.send(req.body(Body::from(body.to_string())).unwrap())
            .await
    }

    async fn answer(&self, cookie: &str, text: &str, hold: Option<bool>) -> Response {
        let body = json!({"values": {"free_text": {"type": "free_text", "text": text}}});
        let mut path = format!("/api/requests/{}/answer", self.request);
        if let Some(hold) = hold {
            path.push_str(if hold { "?hold=1" } else { "?hold=0" });
        }
        self.post(&path, Some(cookie), body).await
    }

    async fn reopen(&self, cookie: &str) -> Response {
        let path = format!("/api/requests/{}/reopen", self.request);
        self.post(&path, Some(cookie), json!({})).await
    }

    /// The request events in the log, by kind.
    fn request_log(&self) -> Vec<String> {
        request_log(&*self.store)
    }
}

fn request_log(store: &dyn Store) -> Vec<String> {
    store
        .events_after(0, 1000)
        .unwrap()
        .into_iter()
        .map(|e| e.kind)
        .filter(|k| k.starts_with("request."))
        .collect()
}

async fn json_of(res: Response) -> Value {
    serde_json::from_slice(&res.into_body().collect().await.unwrap().to_bytes()).unwrap()
}

#[tokio::test]
async fn without_the_flag_an_answer_is_written_at_once_as_before() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    let res = app.answer(&cookie, "Postgres", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    let body = json_of(res).await;
    assert_eq!(body["request"]["state"], "answered");
    assert_eq!(body["events"][0]["kind"], "request.answered");
    assert!(body.get("held_until").is_none());
    assert_eq!(app.request_log(), ["request.created", "request.answered"]);
    assert!(app.store.queued_actions().unwrap().is_empty());
}

#[tokio::test]
async fn a_held_answer_answers_at_once_and_writes_nothing_yet() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    let res = app.answer(&cookie, "Postgres", Some(true)).await;
    assert_eq!(res.status(), StatusCode::OK);
    let body = json_of(res).await;
    assert_eq!(body["request"]["state"], "pending");
    assert_eq!(body["events"], json!([]));
    let queued = app.store.queued_actions().unwrap();
    assert_eq!(queued.len(), 1);
    assert_eq!(body["held_until"], json!(queued[0].due_at));
    assert_eq!(app.request_log(), ["request.created"]);

    // A second tab of the same human is refused while the first is on its way.
    let res = app.answer(&cookie, "SQLite", Some(true)).await;
    assert_eq!(res.status(), StatusCode::CONFLICT);
    let res = app.answer(&cookie, "SQLite", None).await;
    assert_eq!(res.status(), StatusCode::CONFLICT);
}

#[tokio::test]
async fn a_held_answer_is_refused_like_any_other() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    let path = format!("/api/requests/{}/answer", app.request);
    // An answer that does not fit the request: the same refusal, held or not.
    let held = app
        .post(
            &format!("{path}?hold=1"),
            Some(&cookie),
            json!({"values": {}}),
        )
        .await;
    let now = app.post(&path, Some(&cookie), json!({"values": {}})).await;
    assert!(held.status().is_client_error());
    assert_eq!(held.status(), now.status());
    assert_eq!(json_of(held).await, json_of(now).await);
    assert!(app.store.queued_actions().unwrap().is_empty());
}

#[tokio::test]
async fn hold_is_a_query_flag_of_the_answer_route_and_nothing_else() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    let path = format!("/api/requests/{}/answer", app.request);
    let answer = json!({"values": {"free_text": {"type": "free_text", "text": "Postgres"}}});

    // A value it does not know is refused, saying what it takes.
    let res = app
        .post(&format!("{path}?hold=yes"), Some(&cookie), answer.clone())
        .await;
    assert_eq!(res.status(), StatusCode::BAD_REQUEST);
    let message = json_of(res).await["error"]["message"].to_string();
    assert!(message.contains("`hold` is `1`"), "{message}");

    // In the body it is not the flag: the body stays the one of a direct answer.
    let mut in_body = answer.clone();
    in_body["hold"] = json!(true);
    let res = app.post(&path, Some(&cookie), in_body).await;
    assert!(res.status().is_client_error());
    assert!(app.store.queued_actions().unwrap().is_empty());
    assert_eq!(app.request_log(), ["request.created"]);

    // Any other route refuses it with 400, so nobody believes their action is
    // held when it would be written at once; nothing is written.
    let reopen = format!("/api/requests/{}/reopen?hold=1", app.request);
    let resolve = format!("/api/requests/{}/resolve?hold=1", app.request);
    for (route, body) in [
        (reopen.as_str(), json!({})),
        (resolve.as_str(), json!({"outcome": "withdrawn"})),
        (
            "/api/projects?hold=1",
            json!({"key": "HLD", "name": "Held"}),
        ),
    ] {
        let res = app.post(route, Some(&cookie), body).await;
        assert_eq!(res.status(), StatusCode::BAD_REQUEST, "{route}");
        let message = json_of(res).await["error"]["message"].to_string();
        assert!(message.contains("only applies to"), "{route}: {message}");
    }
    let res = app
        .send(
            Request::get("/api/requests?hold=1")
                .header(header::COOKIE, &cookie)
                .body(Body::empty())
                .unwrap(),
        )
        .await;
    assert_eq!(res.status(), StatusCode::BAD_REQUEST);
    assert_eq!(app.request_log(), ["request.created"]);

    // `?hold=0` is the direct answer.
    let res = app
        .post(&format!("{path}?hold=0"), Some(&cookie), answer)
        .await;
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(app.request_log(), ["request.created", "request.answered"]);
}

#[tokio::test]
async fn an_empty_hold_is_refused_not_written_at_once() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    let path = format!("/api/requests/{}/answer", app.request);
    let answer = json!({"values": {"free_text": {"type": "free_text", "text": "Postgres"}}});
    for flag in ["?hold", "?hold="] {
        let res = app
            .post(&format!("{path}{flag}"), Some(&cookie), answer.clone())
            .await;
        assert_eq!(res.status(), StatusCode::BAD_REQUEST, "{flag}");
        let message = json_of(res).await["error"]["message"].to_string();
        assert!(message.contains("`hold` is `1`"), "{flag}: {message}");
        assert!(message.contains("not an empty value"), "{flag}: {message}");
        assert_eq!(app.request_log(), ["request.created"], "{flag}");
        assert!(app.store.queued_actions().unwrap().is_empty(), "{flag}");
    }
}

#[tokio::test]
async fn reopening_a_held_answer_drops_it_and_leaves_no_trace() {
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    app.answer(&cookie, "Postgres", Some(true)).await;

    let res = app.reopen(&cookie).await;
    assert_eq!(res.status(), StatusCode::OK);
    let body = json_of(res).await;
    assert_eq!(body["request"]["state"], "pending");
    assert_eq!(body["events"], json!([]));
    assert!(app.store.queued_actions().unwrap().is_empty());
    assert_eq!(app.request_log(), ["request.created"]);

    // Nothing is left to apply later, and the request can be answered again.
    apply(&*app.store, &Actor::System, Command::ApplyDueActions).unwrap();
    assert_eq!(app.request_log(), ["request.created"]);
    let res = app.answer(&cookie, "SQLite", None).await;
    assert_eq!(res.status(), StatusCode::OK);
    assert_eq!(app.request_log(), ["request.created", "request.answered"]);
}

/// A question from Forge to Ane in her personal project, which no other human
/// can see (law 15).
fn ask_in_personal_project(app: &App) -> String {
    let personal = app
        .store
        .projects()
        .unwrap()
        .into_iter()
        .find(|p| p.owner_id.as_deref() == Some(app.ane.as_str()))
        .unwrap()
        .id;
    apply(
        &*app.store,
        &Actor::Member(app.ane.clone()),
        Command::InviteProjectAgent {
            project_id: personal.clone(),
            member: app.forge.clone(),
        },
    )
    .unwrap();
    ask(&*app.store, &app.forge, &app.ane, &personal)
}

#[tokio::test]
async fn reopen_tells_a_human_who_cannot_see_the_request_nothing_about_a_held_answer() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("zirkular.db");
    let app = App::new(SqliteStore::open(&db).unwrap());
    let request = ask_in_personal_project(&app);
    join_human(&*app.store, "Bo Lind", "bo@example.com");
    let ane = app.cookie().await;
    let bo = app.cookie_of("bo@example.com").await;
    let outsider_reopens = || async {
        let res = app
            .post(
                &format!("/api/requests/{request}/reopen"),
                Some(&bo),
                json!({}),
            )
            .await;
        (res.status(), json_of(res).await)
    };

    let before = outsider_reopens().await;
    assert_eq!(before.0, StatusCode::NOT_FOUND, "{}", before.1);

    // While Ane's answer is held, Bo gets the very same answer, and the held
    // answer stays where it is.
    let res = app
        .post(
            &format!("/api/requests/{request}/answer?hold=1"),
            Some(&ane),
            json!({"values": {"free_text": {"type": "free_text", "text": "Postgres"}}}),
        )
        .await;
    assert_eq!(res.status(), StatusCode::OK);
    let held = app.store.queued_actions().unwrap();
    assert_eq!(held.len(), 1);
    assert_eq!(outsider_reopens().await, before);
    assert_eq!(app.store.queued_actions().unwrap(), held);

    // And once it is written.
    rusqlite::Connection::open(&db)
        .unwrap()
        .execute("UPDATE pending_actions SET due_at = due_at - 60000", [])
        .unwrap();
    apply(&*app.store, &Actor::System, Command::ApplyDueActions).unwrap();
    assert!(app.store.queued_actions().unwrap().is_empty());
    assert_eq!(
        app.store.request(&request).unwrap().unwrap().state,
        RequestState::Answered
    );
    assert_eq!(outsider_reopens().await, before);
}

#[tokio::test]
async fn reopening_a_held_answer_whose_issue_was_deleted_meanwhile_is_not_found_and_drops_nothing()
{
    let app = App::new(SqliteStore::open_in_memory().unwrap());
    let cookie = app.cookie().await;
    app.answer(&cookie, "Postgres", Some(true)).await;
    let key = app.store.request(&app.request).unwrap().unwrap().issue_key;
    apply(
        &*app.store,
        &Actor::Member(app.ane.clone()),
        Command::DeleteIssue { key },
    )
    .unwrap();
    let held = app.store.queued_actions().unwrap();

    // The request is gone, so the reopen is refused, and a refused command
    // changes nothing (law 3): the row is not dropped behind a 404.
    let res = app.reopen(&cookie).await;
    assert_eq!(res.status(), StatusCode::NOT_FOUND);
    assert_eq!(app.store.queued_actions().unwrap(), held);
}

/// Start the real server on `home`, wait until it answers `/api/health`, then
/// stop it. It applies what came due before it serves, so once it answers,
/// that is done.
async fn serve_briefly(home: &Path) {
    let store: Arc<dyn Store> = Arc::new(SqliteStore::open(&home.join("zirkular.db")).unwrap());
    let files = Arc::new(IssueFiles::open(home, 1 << 20).unwrap());
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let state = zirkular::server::AppState::with_issue_files(store, files);
    let server = tokio::spawn(zirkular::server::serve(state, listener));

    // The socket is bound already, so the request waits in its backlog until
    // the server starts serving.
    let health = async {
        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream
            .write_all(b"GET /api/health HTTP/1.1\r\nHost: test\r\nConnection: close\r\n\r\n")
            .await
            .unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).await.unwrap();
        response
    };
    let response = tokio::time::timeout(Duration::from_secs(10), health)
        .await
        .expect("the server did not answer /api/health within 10 s");
    assert!(response.starts_with("HTTP/1.1 200"), "{response}");
    server.abort();
    let _ = server.await;
}

#[tokio::test]
async fn an_answer_that_came_due_while_the_server_was_down_is_written_once_on_start() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("zirkular.db");
    let request = {
        let app = App::new(SqliteStore::open(&db).unwrap());
        let cookie = app.cookie().await;
        app.answer(&cookie, "Postgres", Some(true)).await;
        assert_eq!(app.request_log(), ["request.created"]);
        app.request.clone()
    };
    // The tab closed and the server went down before it was due; it is
    // overdue by the time the server is back.
    rusqlite::Connection::open(&db)
        .unwrap()
        .execute("UPDATE pending_actions SET due_at = due_at - 60000", [])
        .unwrap();

    serve_briefly(dir.path()).await;
    let store = SqliteStore::open(&db).unwrap();
    assert_eq!(request_log(&store), ["request.created", "request.answered"]);
    assert!(store.queued_actions().unwrap().is_empty());
    let answered = store.request(&request).unwrap().unwrap();
    let draft = serde_json::to_value(answered.answer.unwrap().draft).unwrap();
    assert_eq!(draft["values"]["free_text"]["text"], "Postgres");
    drop(store);

    // Starting again writes nothing more.
    serve_briefly(dir.path()).await;
    let store = SqliteStore::open(&db).unwrap();
    assert_eq!(request_log(&store), ["request.created", "request.answered"]);
}

/// The Undo window as one of the apps writes it: `const <name> = <ms>` in `source`.
fn client_window(source: &str, name: &str) -> i64 {
    let line = source
        .lines()
        .find(|l| l.contains(&format!("{name} = ")) && l.contains("const"))
        .unwrap_or_else(|| panic!("{name} not found"));
    let digits: String = line
        .split('=')
        .nth(1)
        .unwrap()
        .chars()
        .filter(char::is_ascii_digit)
        .collect();
    digits.parse().unwrap()
}

#[test]
fn the_server_holds_a_little_longer_than_either_app_offers_undo() {
    use zirkular::apply::queue::{CLIENT_UNDO_WINDOW_MS, HOLD_MARGIN_MS, HOLD_MS};
    let web = client_window(
        include_str!("../web/src/replica/actions.ts"),
        "UNDO_WINDOW_MS",
    );
    let android = client_window(
        include_str!(
            "../android/app/src/main/java/com/uesteibar/zirkular/replica/ReplicaWrites.kt"
        ),
        "UNDO_WINDOW_MS",
    );
    assert_eq!(web, CLIENT_UNDO_WINDOW_MS);
    assert_eq!(android, CLIENT_UNDO_WINDOW_MS);
    assert_eq!(HOLD_MS, CLIENT_UNDO_WINDOW_MS + HOLD_MARGIN_MS);
}
