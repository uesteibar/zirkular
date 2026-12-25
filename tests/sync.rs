//! The live sync stream, over a real socket.

use std::future::IntoFuture;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Method, Request};
use futures_util::StreamExt;
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command, IssueDraft, IssuePatch, LinkRef, Platform, Relation};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

const WAIT: Duration = Duration::from_secs(5);

struct Server {
    store: Arc<SqliteStore>,
    state: AppState,
    token: String,
    addr: std::net::SocketAddr,
}

impl Server {
    async fn start() -> Server {
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        let events = apply(
            &*store,
            &Actor::System,
            Command::JoinAgent {
                name: "Tenex".into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let member = events[0].payload["id"].as_str().unwrap().to_string();
        let token = auth::mint_token(&*store, &member, 1).unwrap();
        let state = AppState::new(store.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(axum::serve(listener, router_with(state.clone())).into_future());
        Server {
            store,
            state,
            token,
            addr,
        }
    }

    /// A write through the same app the socket serves, so the hub is shared.
    async fn write(&self, body: Value) {
        let req = Request::post("/api/projects")
            .header(header::AUTHORIZATION, format!("Bearer {}", self.token))
            .header(header::CONTENT_TYPE, "application/json")
            .body(Body::from(body.to_string()))
            .unwrap();
        let res = router_with(self.state.clone()).oneshot(req).await.unwrap();
        assert!(res.status().is_success(), "{}", res.status());
    }

    async fn open(&self, path: &str, extra_headers: &str) -> Sse {
        let auth = Credential::Bearer(self.token.clone());
        self.open_as(&auth, path, extra_headers).await
    }

    async fn open_as(&self, who: &Credential, path: &str, extra_headers: &str) -> Sse {
        let mut stream = TcpStream::connect(self.addr).await.unwrap();
        let (name, value) = who.header();
        let request =
            format!("GET {path} HTTP/1.1\r\nHost: test\r\n{name}: {value}\r\n{extra_headers}\r\n");
        stream.write_all(request.as_bytes()).await.unwrap();
        Sse {
            stream,
            text: String::new(),
            closed: false,
        }
    }
}

struct Sse {
    stream: TcpStream,
    text: String,
    closed: bool,
}

impl Sse {
    async fn fill(&mut self) {
        let mut chunk = [0u8; 4096];
        let n = timeout(WAIT, self.stream.read(&mut chunk))
            .await
            .expect("the stream went quiet")
            .unwrap();
        if n == 0 {
            self.closed = true;
        }
        self.text.push_str(&String::from_utf8_lossy(&chunk[..n]));
    }

    /// (id, data) of every complete message read so far.
    fn messages(&self) -> Vec<(i64, Value)> {
        let mut out = vec![];
        let mut id = None;
        for line in self.text.lines() {
            if let Some(v) = line.strip_prefix("id:") {
                id = v.trim().parse().ok();
            } else if let Some(v) = line.strip_prefix("data:") {
                if let (Some(id), Ok(data)) = (id.take(), serde_json::from_str(v.trim())) {
                    out.push((id, data));
                }
            }
        }
        out
    }

    async fn messages_until(&mut self, count: usize) -> Vec<(i64, Value)> {
        while self.messages().len() < count {
            self.fill().await;
            assert!(!self.closed, "closed early: {}", self.text);
        }
        self.messages()
    }

    async fn until_closed(&mut self) {
        while !self.closed {
            self.fill().await;
        }
    }
}

fn project_json(key: &str) -> Value {
    json!({"key": key, "name": key})
}

#[tokio::test]
async fn it_replays_the_log_after_a_seq_then_streams_live_events() {
    let server = Server::start().await;
    server.write(project_json("AA")).await;
    server.write(project_json("BB")).await;
    let head = server.store.head_seq().unwrap();

    let mut sse = server
        .open(&format!("/api/sync?after={}", head - 1), "")
        .await;
    let replayed = sse.messages_until(1).await;
    assert_eq!(replayed[0].0, head);
    assert_eq!(replayed[0].1["kind"], "project.created");
    assert_eq!(replayed[0].1["seq"], json!(head));

    server.write(project_json("CC")).await;
    let all = sse.messages_until(2).await;
    assert_eq!(all[1].0, head + 1);
    assert_eq!(all[1].1["payload"]["key"], "CC");
    assert!(sse.text.contains("text/event-stream"));
}

#[tokio::test]
async fn it_starts_after_the_last_event_id_when_there_is_no_after() {
    let server = Server::start().await;
    server.write(project_json("AA")).await;
    server.write(project_json("BB")).await;
    let head = server.store.head_seq().unwrap();

    let mut sse = server
        .open("/api/sync", &format!("Last-Event-ID: {}\r\n", head - 1))
        .await;
    assert_eq!(sse.messages_until(1).await[0].0, head);
}

#[tokio::test]
async fn every_event_is_one_message_in_order_even_for_one_command() {
    let server = Server::start().await;
    let mut sse = server.open("/api/sync?after=0", "").await;
    server.write(project_json("AA")).await;
    server.write(project_json("BB")).await;
    let messages = sse.messages_until(4).await;
    let seqs: Vec<_> = messages.iter().map(|m| m.0).take(4).collect();
    // the agent joining, its personal project, the first project, the second project
    assert_eq!(seqs, vec![1, 2, 3, 4]);
    assert_eq!(sse.messages()[0].1["actor"], json!("system"));
}

#[tokio::test]
async fn a_stream_carries_nothing_of_a_personal_project_of_someone_else_and_goes_on_past_it() {
    let server = Server::start().await;
    let ana = apply(
        &*server.store,
        &Actor::System,
        Command::JoinHuman {
            name: "Ana".into(),
            email: "ana@example.com".into(),
            role: None,
            password_hash: "x".into(),
        },
    )
    .unwrap()[0]
        .payload["id"]
        .as_str()
        .unwrap()
        .to_string();
    let project = server
        .store
        .projects()
        .unwrap()
        .into_iter()
        .find(|p| p.owner_id.as_deref() == Some(&ana))
        .unwrap();
    let create = |title: &str| {
        let events = apply(
            &*server.store,
            &Actor::Member(ana.clone()),
            Command::CreateIssue(IssueDraft {
                project_id: project.id.clone(),
                title: title.into(),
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
        .unwrap();
        events[0].issue_key.clone().unwrap()
    };
    let first = create("Secret plan");
    let second = create("Second step");
    // A link and a mention inside the personal project are as hidden as the issues.
    let patch = IssuePatch {
        description: Some(format!("After {first}")),
        add_links: vec![LinkRef {
            relation: Relation::Blocks,
            key: second.clone(),
        }],
        ..IssuePatch::default()
    };
    apply(
        &*server.store,
        &Actor::Member(ana),
        Command::UpdateIssue { key: first, patch },
    )
    .unwrap();

    let mut sse = server.open("/api/sync?after=0", "").await;
    server.write(project_json("SH")).await;
    let head = server.store.head_seq().unwrap();
    let mut seen = sse.messages_until(1).await;
    while seen.last().map(|m| m.0) != Some(head) {
        sse.fill().await;
        seen = sse.messages();
    }
    assert!(
        seen.iter().all(|(_, e)| e["issue_key"].is_null()),
        "{:?}",
        sse.text
    );
    assert!(!sse.text.contains("Secret plan"));
    assert!(!sse.text.contains("ANA"));
    assert!(seen.iter().any(|(_, e)| e["payload"]["key"] == "SH"));
}

#[tokio::test]
async fn the_stream_needs_authentication() {
    let server = Server::start().await;
    let mut stream = TcpStream::connect(server.addr).await.unwrap();
    stream
        .write_all(b"GET /api/sync HTTP/1.1\r\nHost: test\r\n\r\n")
        .await
        .unwrap();
    let mut buf = vec![0u8; 256];
    let n = timeout(WAIT, stream.read(&mut buf)).await.unwrap().unwrap();
    assert!(String::from_utf8_lossy(&buf[..n]).starts_with("HTTP/1.1 401"));
}

#[tokio::test]
async fn closing_the_hub_ends_open_streams_so_shutdown_cannot_hang() {
    let server = Server::start().await;
    let mut sse = server
        .open("/api/sync?after=0", "Connection: close\r\n")
        .await;
    sse.messages_until(1).await;
    server.state.hub.close();
    sse.until_closed().await;
}

/// How long a stream may take to end once its sign-in did: "about a second",
/// with room for a loaded machine.
const ENDS_WITHIN: Duration = Duration::from_secs(3);
/// Longer than the stream takes to look again at who is asking.
const SEVERAL_CHECKS: Duration = Duration::from_millis(1500);

/// What a client signs in with.
#[derive(Clone)]
enum Credential {
    Bearer(String),
    Cookie(String),
}

impl Credential {
    fn header(&self) -> (header::HeaderName, String) {
        match self {
            Credential::Bearer(token) => (header::AUTHORIZATION, format!("Bearer {token}")),
            Credential::Cookie(secret) => (header::COOKIE, format!("{SESSION_COOKIE}={secret}")),
        }
    }
}

/// Each way a sign-in ends.
#[derive(Clone, Copy, Debug)]
enum Ending {
    SignOut,
    SessionExpiry,
    DeviceRevoked,
    /// An agent's token is only revoked by ending its account.
    AgentTokenRevoked,
    HumanAccountEnded,
}

const ENDINGS: [Ending; 5] = [
    Ending::SignOut,
    Ending::SessionExpiry,
    Ending::DeviceRevoked,
    Ending::AgentTokenRevoked,
    Ending::HumanAccountEnded,
];

/// Long enough to open a stream in, on a loaded machine.
const SHORT_SESSION: Duration = Duration::from_secs(2);

fn now_ms() -> i64 {
    zirkular::now_ms()
}

impl Server {
    fn join_human(&self, name: &str) -> String {
        let command = Command::JoinHuman {
            name: name.into(),
            email: format!("{name}@example.com"),
            role: None,
            password_hash: "x".into(),
        };
        let events = apply(&*self.store, &Actor::System, command).unwrap();
        events[0].payload["id"].as_str().unwrap().to_string()
    }

    fn browser(&self, member: &str) -> Credential {
        Credential::Cookie(auth::start_session(&*self.store, member, now_ms()).unwrap())
    }

    /// A request as `who` through the app the socket serves.
    async fn call(&self, who: &Credential, method: Method, path: &str) {
        let (name, value) = who.header();
        let req = Request::builder()
            .method(method)
            .uri(path)
            .header(name, value)
            .body(Body::empty())
            .unwrap();
        let res = router_with(self.state.clone()).oneshot(req).await.unwrap();
        assert!(res.status().is_success(), "{path}: {}", res.status());
    }

    /// A sign-in that `ending` can end, and the member it belongs to.
    fn sign_in(&self, ending: Ending) -> (Credential, String) {
        // The first human owns the workspace, so their account cannot end.
        self.join_human("Owner");
        let ana = self.join_human("Ana");
        match ending {
            Ending::SignOut | Ending::HumanAccountEnded => (self.browser(&ana), ana),
            Ending::SessionExpiry => {
                let now = now_ms();
                let expires = now + SHORT_SESSION.as_millis() as i64;
                self.store
                    .create_session(&ana, &auth::hash_secret("short"), now, expires)
                    .unwrap();
                (Credential::Cookie("short".into()), ana)
            }
            Ending::DeviceRevoked => {
                let token = "zkd_phone".to_string();
                let command = Command::LoginDevice {
                    member_id: ana.clone(),
                    name: "Phone".into(),
                    platform: Platform::Android,
                    token_hash: auth::hash_secret(&token),
                };
                apply(&*self.store, &Actor::System, command).unwrap();
                (Credential::Bearer(token), ana)
            }
            Ending::AgentTokenRevoked => {
                let command = Command::JoinAgent {
                    name: "Other".into(),
                    avatar: "orbit".into(),
                    avatar_image: None,
                };
                let events = apply(&*self.store, &Actor::System, command).unwrap();
                let bot = events[0].payload["id"].as_str().unwrap().to_string();
                let token = auth::mint_token(&*self.store, &bot, 1).unwrap();
                (Credential::Bearer(token), bot)
            }
        }
    }

    async fn end(&self, ending: Ending, who: &Credential, member: &str) {
        match ending {
            Ending::SignOut => self.call(who, Method::POST, "/api/logout").await,
            Ending::SessionExpiry => tokio::time::sleep(SHORT_SESSION).await,
            Ending::DeviceRevoked => self.call(who, Method::DELETE, "/api/devices/current").await,
            Ending::AgentTokenRevoked | Ending::HumanAccountEnded => {
                let command = Command::EndAccount { id: member.into() };
                apply(&*self.store, &Actor::System, command).unwrap();
            }
        }
    }

    /// An open stream of `who` that has replayed the log as it stands.
    async fn caught_up(&self, who: &Credential) -> Sse {
        let head = self.store.head_seq().unwrap();
        let path = format!("/api/sync?after={}", head - 1);
        let mut sse = self.open_as(who, &path, "Connection: close\r\n").await;
        sse.messages_until(1).await;
        sse
    }
}

#[tokio::test]
async fn an_idle_stream_ends_with_its_sign_in() {
    let mut open = vec![];
    for ending in ENDINGS {
        let server = Server::start().await;
        let (who, member) = server.sign_in(ending);
        let mut sse = server.caught_up(&who).await;
        server.end(ending, &who, &member).await;
        if timeout(ENDS_WITHIN, sse.until_closed()).await.is_err() {
            open.push(ending);
        }
    }
    assert!(open.is_empty(), "still open after {open:?}");
}

#[tokio::test]
async fn nothing_written_after_the_sign_in_ended_is_sent() {
    let mut wrong = vec![];
    for ending in ENDINGS {
        let server = Server::start().await;
        let (who, member) = server.sign_in(ending);
        let mut sse = server.caught_up(&who).await;
        // What ends an account writes events too: those come after the end.
        let before = server.store.head_seq().unwrap();
        server.end(ending, &who, &member).await;
        // At once: no timer has had a chance to run.
        server.write(project_json("LATE")).await;
        let closed = timeout(ENDS_WITHIN, sse.until_closed()).await.is_ok();
        let late: Vec<i64> = (sse.messages().iter())
            .map(|(seq, _)| *seq)
            .filter(|seq| *seq > before)
            .collect();
        if !closed || !late.is_empty() {
            wrong.push((ending, closed, late));
        }
    }
    assert!(wrong.is_empty(), "(ending, closed, sent late): {wrong:?}");
}

#[tokio::test]
async fn a_long_replay_stops_when_the_sign_in_ends() {
    // Several times what the stream reads from the log at once.
    const LOG: usize = 1_200;
    let server = Server::start().await;
    let (who, member) = server.sign_in(Ending::SignOut);
    let system = |command| apply(&*server.store, &Actor::System, command).unwrap();
    let project = system(Command::CreateProject {
        key: "LOG".into(),
        name: "Log".into(),
    });
    let project = project[0].payload["id"].as_str().unwrap().to_string();
    for n in 0..LOG {
        system(Command::CreateIssue(IssueDraft {
            project_id: project.clone(),
            title: format!("Issue {n}"),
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
        }));
    }
    let signed_out_at = server.store.head_seq().unwrap();

    // In process, so the stream goes exactly as far as it is read.
    let (name, value) = who.header();
    let req = Request::get("/api/sync?after=0")
        .header(name, value)
        .body(Body::empty())
        .unwrap();
    let res = router_with(server.state.clone())
        .oneshot(req)
        .await
        .unwrap();
    let mut body = res.into_body().into_data_stream();
    let mut text = String::from_utf8(body.next().await.unwrap().unwrap().to_vec()).unwrap();

    server.end(Ending::SignOut, &who, &member).await;
    server.write(project_json("LATE")).await;
    timeout(WAIT, async {
        while let Some(chunk) = body.next().await {
            text.push_str(&String::from_utf8_lossy(&chunk.unwrap()));
        }
    })
    .await
    .expect("the stream did not end");

    assert!(!text.contains("LATE"));
    let sent = text.lines().filter(|l| l.starts_with("id:")).count();
    assert!(
        (sent as i64) < signed_out_at,
        "replayed to the end after the sign-out: {sent}"
    );
}

#[tokio::test]
async fn a_stream_that_stays_signed_in_misses_nothing_and_resumes() {
    let server = Server::start().await;
    let (who, member) = server.sign_in(Ending::SignOut);
    let elsewhere = server.browser(&member);
    let mut sse = server.caught_up(&who).await;
    let first = sse.messages()[0].0;

    // Another sign-in of the same member ending is none of this stream's business.
    server.call(&elsewhere, Method::POST, "/api/logout").await;
    server.write(project_json("AA")).await;
    assert!(timeout(SEVERAL_CHECKS, sse.until_closed()).await.is_err());
    server.write(project_json("BB")).await;
    let head = server.store.head_seq().unwrap();
    while sse.messages().last().map(|m| m.0) != Some(head) {
        sse.fill().await;
        assert!(!sse.closed, "closed early: {}", sse.text);
    }
    let seqs: Vec<i64> = sse.messages().iter().map(|m| m.0).collect();
    assert_eq!(seqs, (first..=head).collect::<Vec<_>>());

    for (path, extra) in [
        (format!("/api/sync?after={}", head - 1), String::new()),
        (
            "/api/sync".into(),
            format!("Last-Event-ID: {}\r\n", head - 1),
        ),
    ] {
        let mut again = server.open_as(&who, &path, &extra).await;
        assert_eq!(again.messages_until(1).await[0].0, head);
    }
}

#[tokio::test]
async fn leaving_a_workspace_does_not_end_the_stream() {
    let server = Server::start().await;
    let owner = server.join_human("Owner");
    let ana = server.join_human("Ana");
    let who = server.browser(&ana);
    let mut sse = server.caught_up(&who).await;

    let path = format!("/api/workspaces/zirkular/members/{ana}");
    server
        .call(&server.browser(&owner), Method::DELETE, &path)
        .await;
    while !sse.text.contains("workspace.member_removed") {
        sse.fill().await;
        assert!(!sse.closed, "closed early: {}", sse.text);
    }
    assert!(timeout(SEVERAL_CHECKS, sse.until_closed()).await.is_err());
}
