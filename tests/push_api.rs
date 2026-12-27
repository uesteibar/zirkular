//! HTTP behaviour of Web Push registration and settings (law 28): a phone's
//! subscription on its device, a browser's on its session, the VAPID key, and
//! what agents are told.

use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderMap, Request, StatusCode};
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::fetch::Policy;
use zirkular::model::{Actor, Command, NewPushSubscription};
use zirkular::push::crypto::{Receiver, Vapid};
use zirkular::push::Push;
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

#[path = "push_api/stream.rs"]
mod stream;

const PASSWORD: &str = "correct horse";
const ADA: &str = "ada@example.com";
const BO: &str = "bo@example.com";
const PHONE: &str = "Pixel 10 Pro";
const FIREFOX: &str = "Firefox on Linux";
const RELAY: &str = "https://relay.example.test/p/sealed-token";
const MOZILLA: &str = "https://updates.push.example.test/wpush/v2/abc";

#[derive(Clone)]
enum Credential {
    Bearer(String),
    Cookie(String),
}

#[derive(Clone)]
struct Client {
    store: Arc<SqliteStore>,
    state: AppState,
    credential: Option<Credential>,
}

/// What a browser or phone sends to register: its endpoint and fresh keys.
fn subscription(endpoint: &str) -> Value {
    let receiver = Receiver::generate();
    json!({
        "endpoint": endpoint,
        "p256dh": URL_SAFE_NO_PAD.encode(receiver.public_key()),
        "auth": URL_SAFE_NO_PAD.encode(receiver.auth),
    })
}

fn browser(endpoint: &str, name: &str) -> Value {
    let mut body = subscription(endpoint);
    body["name"] = json!(name);
    body
}

fn message(body: &Value) -> &str {
    body["error"]["message"].as_str().unwrap_or_default()
}

impl Client {
    fn new() -> Client {
        let store = Arc::new(SqliteStore::open_in_memory_copy().unwrap());
        Client {
            state: AppState::new(store.clone()),
            store,
            credential: None,
        }
    }

    /// A server that sends pushes to this machine, retrying at once.
    fn sending_here(self) -> Client {
        let policy = Policy {
            allow_loopback: true,
            ..Policy::default()
        };
        let push = Push::new(Vapid::generate()).with_backoff(Duration::from_millis(1));
        Client {
            state: self.state.with_fetch(policy).with_push(push),
            ..self
        }
    }

    fn with(&self, credential: Credential) -> Client {
        Client {
            credential: Some(credential),
            ..self.clone()
        }
    }

    async fn human(&self, name: &str, email: &str) -> Client {
        apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: None,
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap();
        let (member, secret) =
            auth::login(&*self.store, email, PASSWORD, zirkular::now_ms()).unwrap();
        assert_eq!(member.email.as_deref(), Some(email));
        self.with(Credential::Cookie(secret))
    }

    /// The same human with a second session, as from another browser.
    fn signed_in_again(&self, email: &str) -> Client {
        let (_, secret) = auth::login(&*self.store, email, PASSWORD, zirkular::now_ms()).unwrap();
        self.with(Credential::Cookie(secret))
    }

    fn agent(&self) -> Client {
        let events = apply(
            &*self.store,
            &Actor::System,
            Command::JoinAgent {
                name: "Forge".into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap();
        self.with(Credential::Bearer(
            auth::mint_token(&*self.store, id, 1).unwrap(),
        ))
    }

    async fn id(&self) -> String {
        self.get("/api/me").await.1["id"]
            .as_str()
            .unwrap()
            .to_string()
    }

    /// The same human through a newly paired phone's token.
    async fn phone(&self, name: &str) -> Client {
        let (_, code) = self
            .call("POST", "/api/devices/pairing-codes", Some(json!({})))
            .await;
        let (status, paired) = Client {
            credential: None,
            ..self.clone()
        }
        .call(
            "POST",
            "/api/devices/pair",
            Some(json!({"code": code["code"], "name": name, "platform": "android"})),
        )
        .await;
        assert_eq!(status, StatusCode::CREATED, "{paired}");
        self.with(Credential::Bearer(paired["token"].as_str().unwrap().into()))
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let mut req = Request::builder().method(method).uri(path);
        req = match &self.credential {
            None => req,
            Some(Credential::Bearer(t)) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Some(Credential::Cookie(s)) => {
                req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}"))
            }
        };
        let body = match body {
            Some(b) => {
                req = req.header(header::CONTENT_TYPE, "application/json");
                Body::from(b.to_string())
            }
            None => Body::empty(),
        };
        let res = router_with(self.state.clone())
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

    async fn post(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("POST", path, Some(body)).await
    }

    async fn get(&self, path: &str) -> (StatusCode, Value) {
        self.call("GET", path, None).await
    }

    async fn put(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("PUT", path, Some(body)).await
    }

    /// Where this member's pushes go now, by endpoint.
    async fn endpoints(&self) -> Vec<String> {
        let id = self.id().await;
        let mut endpoints: Vec<_> = self
            .store
            .push_subscriptions(&id, zirkular::now_ms())
            .unwrap()
            .into_iter()
            .map(|s| s.endpoint)
            .collect();
        endpoints.sort();
        endpoints
    }

    async fn device_push(&self) -> Vec<(String, bool)> {
        self.get("/api/devices").await.1["devices"]
            .as_array()
            .unwrap()
            .iter()
            .map(|d| (d["name"].as_str().unwrap().into(), d["push"] == true))
            .collect()
    }
}

#[tokio::test]
async fn a_phone_registers_its_subscription_on_its_device() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone = ada.phone(PHONE).await;
    ada.phone("Tablet").await;

    let (status, body) = phone
        .put("/api/devices/current/push", subscription(RELAY))
        .await;

    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(body["push"]["enabled"], true);
    assert!(body["push"]["created_at"].as_i64().unwrap() > 0);
    let mut keys: Vec<_> = body["push"].as_object().unwrap().keys().cloned().collect();
    keys.sort();
    assert_eq!(keys, ["created_at", "enabled"]);
    assert_eq!(
        ada.device_push().await,
        [("Tablet".into(), false), (PHONE.into(), true)]
    );
    // A new token from the relay replaces the old one.
    let renewed = format!("{RELAY}-renewed");
    let (status, _) = phone
        .put("/api/devices/current/push", subscription(&renewed))
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(ada.endpoints().await, [renewed]);

    let (status, _) = phone
        .call("DELETE", "/api/devices/current/push", None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ada.endpoints().await, Vec::<String>::new());
    assert_eq!(
        ada.device_push().await,
        [("Tablet".into(), false), (PHONE.into(), false)]
    );
}

#[tokio::test]
async fn a_subscription_needs_an_https_endpoint_and_real_keys() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone = ada.phone(PHONE).await;
    let good = subscription(RELAY);
    let with = |field: &str, value: &str| {
        let mut body = good.clone();
        body[field] = json!(value);
        body
    };

    for (body, teaches) in [
        (with("endpoint", "http://relay.example.test/p/x"), "https:"),
        (with("endpoint", "not a url"), "https:"),
        (with("p256dh", "AAAA"), "p256dh"),
        (with("p256dh", "not base64!"), "p256dh"),
        (with("auth", "AAAA"), "auth"),
    ] {
        let (status, answer) = phone.put("/api/devices/current/push", body).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{answer}");
        assert!(message(&answer).contains(teaches), "{answer}");
    }
    assert_eq!(ada.endpoints().await, Vec::<String>::new());

    // A browser has no device: it registers on its own route.
    let (status, answer) = ada.put("/api/devices/current/push", good).await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{answer}");
    assert!(
        message(&answer).contains("/api/me/push/browsers"),
        "{answer}"
    );
}

#[tokio::test]
async fn a_browser_registers_on_its_session_and_signing_out_removes_it() {
    let ada = Client::new().human("Ada", ADA).await;
    let laptop = ada.signed_in_again(ADA);
    laptop
        .put("/api/me/push/browsers", browser(MOZILLA, FIREFOX))
        .await;

    let (status, body) = ada
        .put("/api/me/push/browsers", browser(RELAY, FIREFOX))
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let id = body["browser"]["id"].as_str().unwrap().to_string();
    assert!(id.starts_with("pb_"), "{id}");
    assert_eq!(body["browser"]["name"], FIREFOX);
    assert!(body["browser"]["created_at"].as_i64().unwrap() > 0);
    let mut keys: Vec<_> = body["browser"]
        .as_object()
        .unwrap()
        .keys()
        .cloned()
        .collect();
    keys.sort();
    assert_eq!(keys, ["created_at", "id", "name"]);

    // The same browser again (new keys, new name) keeps its row.
    let (_, again) = ada
        .put("/api/me/push/browsers", browser(RELAY, "Firefox"))
        .await;
    assert_eq!(again["browser"]["id"], id);
    assert_eq!(again["browser"]["name"], "Firefox");
    assert_eq!(ada.endpoints().await, [RELAY, MOZILLA]);

    let (status, _) = ada.call("POST", "/api/logout", None).await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(laptop.endpoints().await, [MOZILLA]);
}

#[tokio::test]
async fn a_browser_unsubscribes_by_endpoint_and_names_itself() {
    let ada = Client::new().human("Ada", ADA).await;
    ada.put("/api/me/push/browsers", browser(RELAY, FIREFOX))
        .await;

    for name in ["  ", &"x".repeat(81)] {
        let (status, answer) = ada
            .put("/api/me/push/browsers", browser(MOZILLA, name))
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{answer}");
        assert!(message(&answer).contains("name"), "{answer}");
    }
    let phone = ada.phone(PHONE).await;
    let (status, answer) = phone
        .put("/api/me/push/browsers", browser(MOZILLA, FIREFOX))
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST, "{answer}");
    assert!(
        message(&answer).contains("/api/devices/current/push"),
        "{answer}"
    );

    let (status, _) = ada
        .call(
            "DELETE",
            "/api/me/push/browsers",
            Some(json!({"endpoint": RELAY})),
        )
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ada.endpoints().await, Vec::<String>::new());
}

#[tokio::test]
async fn another_human_cannot_drop_a_subscription_by_its_endpoint() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", BO).await;
    ada.put("/api/me/push/browsers", browser(RELAY, FIREFOX))
        .await;

    let (status, _) = bo
        .call(
            "DELETE",
            "/api/me/push/browsers",
            Some(json!({"endpoint": RELAY})),
        )
        .await;

    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ada.endpoints().await, [RELAY]);
}

#[tokio::test]
async fn revoking_a_device_or_ending_an_account_deletes_its_subscriptions() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", BO).await;
    let phone = ada.phone(PHONE).await;
    phone
        .put("/api/devices/current/push", subscription(RELAY))
        .await;
    let phone_id = ada.get("/api/devices").await.1["devices"][0]["id"]
        .as_str()
        .unwrap()
        .to_string();

    let (status, _) = ada
        .call("DELETE", &format!("/api/devices/{phone_id}"), None)
        .await;
    assert_eq!(status, StatusCode::NO_CONTENT);
    assert_eq!(ada.endpoints().await, Vec::<String>::new());

    let bo_phone = bo.phone(PHONE).await;
    bo_phone
        .put("/api/devices/current/push", subscription(RELAY))
        .await;
    bo.put("/api/me/push/browsers", browser(MOZILLA, FIREFOX))
        .await;
    let bo_id = bo.id().await;
    let end = Command::EndAccount { id: bo_id.clone() };
    apply(&*ada.store, &Actor::System, end).unwrap();
    assert!(ada.store.push_subscriptions(&bo_id, 0).unwrap().is_empty());
}

#[tokio::test]
async fn the_push_config_gives_the_servers_vapid_key() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone = ada.phone(PHONE).await;

    let (status, body) = ada.get("/api/push/config").await;

    assert_eq!(status, StatusCode::OK, "{body}");
    assert_eq!(
        body,
        json!({"vapid_public_key": ada.state.push.vapid().public_key_b64()})
    );
    let key = URL_SAFE_NO_PAD
        .decode(body["vapid_public_key"].as_str().unwrap())
        .unwrap();
    assert_eq!((key.len(), key[0]), (65, 4), "an uncompressed P-256 point");
    assert_eq!(phone.get("/api/push/config").await, (StatusCode::OK, body));
}

#[tokio::test]
async fn agents_are_told_pushes_are_for_humans() {
    let ada = Client::new().human("Ada", ADA).await;
    let agent = ada.agent();

    for (status, body) in [
        agent.get("/api/push/config").await,
        agent
            .put("/api/devices/current/push", subscription(RELAY))
            .await,
        agent
            .call("DELETE", "/api/devices/current/push", None)
            .await,
        agent
            .put("/api/me/push/browsers", browser(RELAY, FIREFOX))
            .await,
        agent
            .call(
                "DELETE",
                "/api/me/push/browsers",
                Some(json!({"endpoint": RELAY})),
            )
            .await,
    ] {
        assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
        assert!(message(&body).contains("humans"), "{body}");
        assert!(message(&body).contains("/api/me/events"), "{body}");
    }
}

const NOTIFICATIONS: &str = "/api/me/notifications";

impl Client {
    async fn patch(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("PATCH", path, Some(body)).await
    }
}

fn defaults() -> Value {
    json!({
        "requests": true,
        "mentions": true,
        "replies": true,
        "due": true,
        "quiet": {
            "enabled": false,
            "from": "22:00",
            "to": "08:00",
            "weekend": false,
            "tz": "Europe/Madrid"
        }
    })
}

#[tokio::test]
async fn notification_settings_start_on_and_take_any_subset() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone = ada.phone(PHONE).await;
    assert_eq!(ada.get(NOTIFICATIONS).await, (StatusCode::OK, defaults()));

    let (status, body) = phone
        .patch(
            NOTIFICATIONS,
            json!({"replies": false, "due": false, "quiet": {"enabled": true, "tz": "America/New_York"}}),
        )
        .await;

    let mut expected = defaults();
    expected["replies"] = json!(false);
    expected["due"] = json!(false);
    expected["quiet"]["enabled"] = json!(true);
    expected["quiet"]["tz"] = json!("America/New_York");
    assert_eq!((status, body), (StatusCode::OK, expected.clone()));
    assert_eq!(
        ada.get(NOTIFICATIONS).await,
        (StatusCode::OK, expected.clone())
    );

    let (_, body) = ada
        .patch(
            NOTIFICATIONS,
            json!({"quiet": {"from": "23:30", "weekend": true}}),
        )
        .await;
    expected["quiet"]["from"] = json!("23:30");
    expected["quiet"]["weekend"] = json!(true);
    assert_eq!(body, expected);
}

#[tokio::test]
async fn notification_settings_teach_what_they_take() {
    let ada = Client::new().human("Ada", ADA).await;

    for (patch, teaches) in [
        (json!({"quiet": {"from": "25:00"}}), "HH:MM"),
        (json!({"quiet": {"to": "8:00"}}), "HH:MM"),
        (json!({"quiet": {"tz": "Mars/Olympus"}}), "IANA"),
        (
            json!({"quiet": {"enabled": true, "from": "08:00", "to": "08:00"}}),
            "enabled",
        ),
        (json!({"mentions": "yes"}), "mentions"),
        (json!({"sounds": true}), "sounds"),
    ] {
        let (status, answer) = ada.patch(NOTIFICATIONS, patch.clone()).await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{patch} → {answer}");
        assert!(message(&answer).contains(teaches), "{patch} → {answer}");
    }
    // The same times are fine while quiet hours are off.
    let (status, _) = ada
        .patch(
            NOTIFICATIONS,
            json!({"quiet": {"from": "08:00", "to": "08:00"}}),
        )
        .await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(ada.get(NOTIFICATIONS).await.1["quiet"]["to"], "08:00");
}

#[tokio::test]
async fn notification_settings_reach_only_their_human() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", BO).await;
    let ada_id = ada.id().await;
    let bo_id = bo.id().await;
    ada.patch(NOTIFICATIONS, json!({"quiet": {"tz": "Pacific/Auckland"}}))
        .await;
    assert_eq!(bo.get(NOTIFICATIONS).await.1, defaults());

    let kinds = |id: &str| -> Vec<String> {
        let (events, _) = ada.store.events_after_for(id, 0, 1000).unwrap();
        events.into_iter().map(|e| e.kind).collect()
    };
    assert!(kinds(&ada_id).contains(&"notifications.updated".to_string()));
    assert!(!kinds(&bo_id).contains(&"notifications.updated".to_string()));
    let (_, snapshot) = bo.get("/api/snapshot").await;
    assert!(!snapshot.to_string().contains("Pacific/Auckland"));
    let fed = ada.store.feed(&ada_id, 0, 1000).unwrap().events;
    assert!(fed.iter().all(|e| e.kind != "notifications.updated"));
}

#[tokio::test]
async fn notification_settings_are_for_humans() {
    let ada = Client::new().human("Ada", ADA).await;
    let agent = ada.agent();

    for (status, body) in [
        agent.get(NOTIFICATIONS).await,
        agent.patch(NOTIFICATIONS, json!({"replies": false})).await,
    ] {
        assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
        assert!(message(&body).contains("/api/me/events"), "{body}");
    }
}

/// A push service on this machine: it keeps what it gets and answers the
/// statuses it is given, then 201. Its endpoint is plain http, which only a
/// subscription written straight to the store can have.
/// A push as the service got it: its headers and encrypted body.
type Received = (HeaderMap, Vec<u8>);

#[derive(Clone, Default)]
struct PushService {
    received: Arc<Mutex<Vec<Received>>>,
    answers: Arc<Mutex<VecDeque<u16>>>,
}

impl PushService {
    async fn start() -> (PushService, String) {
        let service = PushService::default();
        let app = axum::Router::new()
            .route("/wpush/{token}", axum::routing::post(push_service_receive))
            .with_state(service.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format!("http://{}/wpush/ada-phone", listener.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(listener, app).await });
        (service, endpoint)
    }

    fn answer_next(&self, status: u16) {
        self.answers.lock().unwrap().push_back(status);
    }

    /// What it got so far, decrypted for `receiver`, with each push's Urgency.
    fn opened(&self, receiver: &Receiver) -> Vec<(String, Value)> {
        self.received
            .lock()
            .unwrap()
            .iter()
            .map(|(headers, body)| {
                let urgency = headers["urgency"].to_str().unwrap().to_string();
                let plaintext = receiver.decrypt(body).unwrap();
                (urgency, serde_json::from_slice(&plaintext).unwrap())
            })
            .collect()
    }
}

async fn push_service_receive(
    State(service): State<PushService>,
    headers: HeaderMap,
    body: axum::body::Bytes,
) -> StatusCode {
    service
        .received
        .lock()
        .unwrap()
        .push((headers, body.to_vec()));
    let answer = service.answers.lock().unwrap().pop_front().unwrap_or(201);
    StatusCode::from_u16(answer).unwrap()
}

#[tokio::test]
async fn a_mention_reaches_the_phone_and_reading_it_clears_it_there() {
    let (service, endpoint) = PushService::start().await;
    let client = Client::new().sending_here();
    let ada = client.human("Ada", ADA).await;
    let bo = client.human("Bo", BO).await;
    let phone = ada.phone(PHONE).await;
    let (_, devices) = phone.get("/api/devices").await;
    let device = devices["devices"]
        .as_array()
        .unwrap()
        .iter()
        .find(|d| d["current"] == true)
        .unwrap()["id"]
        .as_str()
        .unwrap()
        .to_string();
    let receiver = Receiver::generate();
    let sub = NewPushSubscription {
        endpoint,
        p256dh: receiver.public_key(),
        auth: receiver.auth.to_vec(),
    };
    client
        .store
        .put_device_push(&ada.id().await, &device, &sub, zirkular::now_ms())
        .unwrap();
    bo.post("/api/projects", json!({"key": "ZIR", "name": "Zirkular"}))
        .await;
    let (_, created) = bo
        .post(
            "/api/issues",
            json!({"project": "ZIR", "title": "Ship push"}),
        )
        .await;
    let issue = created["issue"]["key"].as_str().unwrap().to_string();
    let text = format!("Look, @{{{}}}", ada.id().await);
    let (status, body) = bo
        .post(
            &format!("/api/issues/{issue}/comments"),
            json!({"body": text}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");

    client.state.send_pushes().await.unwrap();

    let show = json!({
        "v": 1, "type": "show", "issue": issue, "workspace": "zirkular", "title": "Ship push", "count": 1,
        "alert": true,
        "newest": {"kind": "mention", "actor": "Bo", "actor_id": bo.id().await, "text": "Look, @Ada"},
        "open": {"issue": issue},
    });
    assert_eq!(
        service.opened(&receiver),
        [("high".to_string(), show.clone())]
    );

    // Read on the web: the phone's notification goes, and the service, which
    // has since forgotten the phone, answers 410.
    let (_, inbox) = ada.get("/api/me/inbox").await;
    let seq = inbox["rows"][0]["latest"]["seq"].as_i64().unwrap();
    let mark = json!({"marks": [{"issue_key": issue, "read_through": seq, "archived_through": 0}]});
    let (status, body) = ada.post("/api/me/inbox/marks", mark).await;
    assert_eq!(status, StatusCode::OK, "{body}");
    service.answer_next(410);
    client.state.send_pushes().await.unwrap();

    let clear = json!({"v": 1, "type": "clear", "issue": issue, "workspace": "zirkular"});
    assert_eq!(
        service.opened(&receiver),
        [("high".to_string(), show), ("normal".to_string(), clear)]
    );
    assert_eq!(ada.device_push().await, [(PHONE.to_string(), false)]);
}
