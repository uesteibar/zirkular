//! The live sync stream, over a real socket.

use std::future::IntoFuture;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request};
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::model::{Actor, Command, IssuePatch, LinkRef, Relation};
use zirkular::server::{router_with, AppState};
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
        let mut stream = TcpStream::connect(self.addr).await.unwrap();
        let request = format!(
            "GET {path} HTTP/1.1\r\nHost: test\r\nAuthorization: Bearer {}\r\n{extra_headers}\r\n",
            self.token
        );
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
            Command::CreateIssue(zirkular::model::IssueDraft {
                project_id: project.id.clone(),
                title: title.into(),
                description: None,
                status: None,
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
