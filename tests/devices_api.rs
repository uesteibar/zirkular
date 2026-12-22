//! HTTP behaviour of a human's devices: pairing codes, device sign-in, the
//! `zkd_` token and revoking it.

use std::future::IntoFuture;
use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tower::ServiceExt;
use zirkular::apply::{apply, apply_in};
use zirkular::auth;
use zirkular::model::{Actor, Command};
use zirkular::server::{router, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

const WAIT: Duration = Duration::from_secs(5);

const PASSWORD: &str = "correct horse";
const ADA: &str = "ada@example.com";
const PHONE: &str = "Pixel 10 Pro";
const ANDROID: &str = "android";

#[derive(Clone)]
enum Credential {
    None,
    Bearer(String),
    Cookie(String),
}

#[derive(Clone)]
struct Client {
    store: Arc<SqliteStore>,
    credential: Credential,
}

/// The account in an answer of `/api/me`, without its workspaces.
fn account(me: &Value) -> Value {
    let mut account = me.clone();
    account.as_object_mut().unwrap().remove("workspaces");
    account
}

fn session_secret(res: &axum::response::Response) -> Option<String> {
    let cookie = res.headers().get(header::SET_COOKIE)?.to_str().ok()?;
    let pair = cookie.split(';').next()?;
    let (name, value) = pair.split_once('=')?;
    (name == SESSION_COOKIE && !value.is_empty()).then(|| value.to_string())
}

impl Client {
    fn new() -> Client {
        Client {
            store: Arc::new(SqliteStore::open_in_memory().unwrap()),
            credential: Credential::None,
        }
    }

    fn with(&self, credential: Credential) -> Client {
        Client {
            store: self.store.clone(),
            credential,
        }
    }

    fn anonymous(&self) -> Client {
        self.with(Credential::None)
    }

    /// A human made by the operator, logged in with a cookie.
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
        let (res, _) = self
            .send(
                "POST",
                "/api/login",
                Some(json!({"email": email, "password": PASSWORD})),
            )
            .await;
        self.with(Credential::Cookie(session_secret(&res).unwrap()))
    }

    async fn send(
        &self,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> (axum::response::Response, Value) {
        let mut req = Request::builder().method(method).uri(path);
        req = match &self.credential {
            Credential::None => req,
            Credential::Bearer(t) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Credential::Cookie(s) => req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}")),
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
        let (parts, body) = res.into_parts();
        let bytes = body.collect().await.unwrap().to_bytes();
        let json = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        (
            axum::response::Response::from_parts(parts, Body::empty()),
            json,
        )
    }

    async fn call(&self, method: &str, path: &str, body: Option<Value>) -> (StatusCode, Value) {
        let (res, json) = self.send(method, path, body).await;
        (res.status(), json)
    }

    async fn get(&self, path: &str) -> (StatusCode, Value) {
        self.call("GET", path, None).await
    }

    async fn post(&self, path: &str, body: Value) -> (StatusCode, Value) {
        self.call("POST", path, Some(body)).await
    }

    async fn delete(&self, path: &str) -> StatusCode {
        self.call("DELETE", path, None).await.0
    }

    async fn pairing_code(&self) -> Value {
        let (status, made) = self.post("/api/devices/pairing-codes", json!({})).await;
        assert_eq!(status, StatusCode::CREATED, "{made}");
        made
    }

    /// The answer to pairing a phone with a fresh code from this human.
    async fn pair(&self, name: &str) -> Value {
        let code = self.pairing_code().await;
        let (status, paired) = self
            .anonymous()
            .post(
                "/api/devices/pair",
                json!({"code": code["code"], "name": name, "platform": ANDROID}),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{paired}");
        paired
    }

    /// The same human, through a newly paired phone's token.
    async fn phone(&self, name: &str) -> Client {
        let paired = self.pair(name).await;
        self.with(Credential::Bearer(paired["token"].as_str().unwrap().into()))
    }
}

#[tokio::test]
async fn a_paired_phone_gets_a_token_that_acts_as_its_human() {
    let ada = Client::new().human("Ada", ADA).await;
    let (_, me) = ada.get("/api/me").await;

    let code = ada.pairing_code().await;
    let code_text = code["code"].as_str().unwrap();
    assert!(code["expires_at"].as_i64().unwrap() > zirkular::now_ms());
    assert_eq!(
        code["url"],
        format!("zirkular://pair?server=http%3A%2F%2Flocalhost&code={code_text}")
    );

    // People type codes in lower case.
    let (status, paired) = ada
        .anonymous()
        .post(
            "/api/devices/pair",
            json!({"code": code_text.to_lowercase(), "name": format!("  {PHONE} "), "platform": ANDROID}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{paired}");
    let token = paired["token"].as_str().unwrap();
    assert!(token.starts_with("zkd_"), "{token}");
    assert_eq!(paired["member"], account(&me));
    let device = &paired["device"];
    assert!(device["id"].as_str().unwrap().starts_with("d_"));
    assert_eq!(device["name"], PHONE);
    assert_eq!(device["platform"], ANDROID);
    assert_eq!(device["current"], true);
    assert_eq!(device["last_used_at"], device["created_at"]);

    let phone = ada.with(Credential::Bearer(token.into()));
    assert_eq!(phone.get("/api/me").await, (StatusCode::OK, me));
}

#[tokio::test]
async fn a_pairing_code_works_once_and_not_after_ten_minutes() {
    let ada = Client::new().human("Ada", ADA).await;
    let pair_with = |code: String| {
        let anyone = ada.anonymous();
        async move {
            anyone
                .post(
                    "/api/devices/pair",
                    json!({"code": code, "name": PHONE, "platform": ANDROID}),
                )
                .await
        }
    };

    let code = ada.pairing_code().await["code"]
        .as_str()
        .unwrap()
        .to_string();
    assert_eq!(pair_with(code.clone()).await.0, StatusCode::CREATED);
    let (status, reused) = pair_with(code).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert!(
        reused["error"]["message"]
            .as_str()
            .unwrap()
            .contains("already used"),
        "{reused}"
    );

    // A code Ada made eleven minutes ago.
    let old = "OLD-C0D";
    let ada_id = ada.get("/api/me").await.1["id"]
        .as_str()
        .unwrap()
        .to_string();
    ada.store
        .transact(&mut |tx| {
            apply_in(
                tx,
                &Actor::Member(ada_id.clone()),
                &Command::CreatePairingCode {
                    code_hash: auth::hash_secret(old),
                },
                zirkular::now_ms() - 11 * 60 * 1000,
            )
        })
        .unwrap();
    let (status, expired) = pair_with(old.into()).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert!(
        expired["error"]["message"]
            .as_str()
            .unwrap()
            .contains("expired"),
        "{expired}"
    );

    let (status, _) = pair_with("NOT-ONE".into()).await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);
    assert_eq!(
        ada.get("/api/devices").await.1["devices"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
}

#[tokio::test]
async fn a_device_needs_a_name_and_a_known_platform_and_the_code_survives_a_bad_one() {
    let ada = Client::new().human("Ada", ADA).await;
    let code = ada.pairing_code().await["code"].clone();
    for (name, platform) in [
        ("   ", ANDROID),
        (&"x".repeat(81)[..], ANDROID),
        (PHONE, "ios"),
    ] {
        let (status, body) = ada
            .anonymous()
            .post(
                "/api/devices/pair",
                json!({"code": code, "name": name, "platform": platform}),
            )
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{name} {platform}: {body}");
    }
    let (status, body) = ada
        .anonymous()
        .post(
            "/api/devices/pair",
            json!({"code": code, "name": "x".repeat(80), "platform": ANDROID}),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{body}");
}

#[tokio::test]
async fn a_device_signs_in_with_a_password_without_opening_a_session() {
    let ada = Client::new().human("Ada", ADA).await;
    let (_, me) = ada.get("/api/me").await;
    let login = |email: &str, password: &str| json!({"email": email, "password": password, "name": PHONE, "platform": ANDROID});

    let (res, wrong) = ada
        .anonymous()
        .send(
            "POST",
            "/api/devices/login",
            Some(login(ADA, "wrong horse")),
        )
        .await;
    assert_eq!(res.status(), StatusCode::UNAUTHORIZED);
    assert_eq!(wrong["error"]["message"], "wrong email or password");
    let (status, _) = ada
        .anonymous()
        .post("/api/devices/login", login("nobody@example.com", PASSWORD))
        .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED);

    let (res, signed) = ada
        .anonymous()
        .send(
            "POST",
            "/api/devices/login",
            Some(login(" ADA@example.com ", PASSWORD)),
        )
        .await;
    assert_eq!(res.status(), StatusCode::CREATED, "{signed}");
    assert!(res.headers().get(header::SET_COOKIE).is_none());
    assert_eq!(signed["member"], account(&me));
    assert_eq!(signed["device"]["current"], true);
    let phone = ada.with(Credential::Bearer(signed["token"].as_str().unwrap().into()));
    assert_eq!(phone.get("/api/me").await, (StatusCode::OK, me));
}

#[tokio::test]
async fn agents_have_no_devices() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone_id = ada.pair(PHONE).await["device"]["id"]
        .as_str()
        .unwrap()
        .to_string();
    let events = apply(
        &*ada.store,
        &Actor::System,
        Command::JoinAgent {
            name: "Forge".into(),
            avatar: "orbit".into(),
            avatar_image: None,
        },
    )
    .unwrap();
    let agent_id = events[0].payload["id"].as_str().unwrap();
    let token = auth::mint_token(&*ada.store, agent_id, 1).unwrap();
    let agent = ada.with(Credential::Bearer(token));

    for (status, body) in [
        agent.post("/api/devices/pairing-codes", json!({})).await,
        agent.get("/api/devices").await,
        agent
            .call("DELETE", &format!("/api/devices/{phone_id}"), None)
            .await,
        agent.call("DELETE", "/api/devices/current", None).await,
    ] {
        assert_eq!(status, StatusCode::FORBIDDEN, "{body}");
        assert!(
            body["error"]["message"].as_str().unwrap().contains("zkt_"),
            "{body}"
        );
    }
    assert_eq!(
        ada.get("/api/devices").await.1["devices"]
            .as_array()
            .unwrap()
            .len(),
        1
    );
}

#[tokio::test]
async fn the_list_shows_my_live_devices_most_recently_used_first() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", "bo@example.com").await;
    assert_eq!(
        ada.get("/api/devices").await,
        (StatusCode::OK, json!({"devices": []}))
    );

    let paired_tablet = ada.pair("Tablet").await;
    let tablet_token = paired_tablet["token"].as_str().unwrap();
    let tablet = ada.with(Credential::Bearer(tablet_token.into()));
    let phone = ada.phone(PHONE).await;
    bo.pair("Bo's phone").await;

    let names = |devices: &Value| -> Vec<(String, bool)> {
        devices["devices"]
            .as_array()
            .unwrap()
            .iter()
            .map(|d| (d["name"].as_str().unwrap().into(), d["current"] == true))
            .collect()
    };
    // The tablet, paired first, is used last. No browser is ever current.
    let later = paired_tablet["device"]["created_at"].as_i64().unwrap() + auth::DEVICE_TOUCH_MS * 2;
    auth::token_bearer(&*ada.store, tablet_token, later).unwrap();
    let (_, from_browser) = ada.get("/api/devices").await;
    assert_eq!(
        names(&from_browser),
        [("Tablet".into(), false), (PHONE.into(), false)]
    );
    let device = &from_browser["devices"][0];
    let mut keys: Vec<_> = device.as_object().unwrap().keys().cloned().collect();
    keys.sort();
    assert_eq!(
        keys,
        [
            "created_at",
            "current",
            "id",
            "last_used_at",
            "name",
            "platform",
            "push"
        ]
    );
    assert_eq!(
        names(&tablet.get("/api/devices").await.1),
        [("Tablet".into(), true), (PHONE.into(), false)]
    );
    assert_eq!(
        names(&phone.get("/api/devices").await.1),
        [("Tablet".into(), false), (PHONE.into(), true)]
    );
}

#[tokio::test]
async fn a_revoked_device_is_signed_out_at_once() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", "bo@example.com").await;
    let tablet = ada.phone("Tablet").await;
    let paired = ada.pair(PHONE).await;
    let phone_id = paired["device"]["id"].as_str().unwrap();
    let phone = ada.with(Credential::Bearer(paired["token"].as_str().unwrap().into()));

    // Only its human can revoke it.
    assert_eq!(
        bo.delete(&format!("/api/devices/{phone_id}")).await,
        StatusCode::NOT_FOUND
    );
    assert_eq!(phone.get("/api/me").await.0, StatusCode::OK);

    assert_eq!(
        ada.delete(&format!("/api/devices/{phone_id}")).await,
        StatusCode::NO_CONTENT
    );
    assert_eq!(phone.get("/api/me").await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(phone.get("/api/snapshot").await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(
        ada.delete(&format!("/api/devices/{phone_id}")).await,
        StatusCode::NOT_FOUND
    );
    assert_eq!(
        ada.get("/api/devices").await.1["devices"][0]["name"],
        "Tablet"
    );

    // The app's Sign out: the tablet ends its own token. A browser has none.
    assert_eq!(
        ada.delete("/api/devices/current").await,
        StatusCode::BAD_REQUEST
    );
    assert_eq!(
        tablet.delete("/api/devices/current").await,
        StatusCode::NO_CONTENT
    );
    assert_eq!(tablet.get("/api/me").await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(ada.get("/api/devices").await.1, json!({"devices": []}));
    assert_eq!(ada.get("/api/me").await.0, StatusCode::OK);
}

#[tokio::test]
async fn ending_an_account_ends_its_devices() {
    let ada = Client::new().human("Ada", ADA).await;
    let bo = ada.human("Bo", "bo@example.com").await;
    let bo_phone = bo.phone(PHONE).await;
    let bo_id = bo.get("/api/me").await.1["id"]
        .as_str()
        .unwrap()
        .to_string();
    let end = Command::EndAccount { id: bo_id.clone() };
    apply(&*ada.store, &Actor::System, end).unwrap();
    assert_eq!(bo_phone.get("/api/me").await.0, StatusCode::UNAUTHORIZED);
    assert!(!ada.store.has_access(&bo_id).unwrap());
}

#[tokio::test]
async fn a_device_token_reads_the_snapshot_like_its_human() {
    let ada = Client::new().human("Ada", ADA).await;
    let phone = ada.phone(PHONE).await;
    let (status, from_phone) = phone.get("/api/snapshot").await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(from_phone, ada.get("/api/snapshot").await.1);
}

#[tokio::test]
async fn last_used_moves_at_most_once_every_five_minutes() {
    let ada = Client::new().human("Ada", ADA).await;
    let paired = ada.pair(PHONE).await;
    let token = paired["token"].as_str().unwrap();
    let paired_at = paired["device"]["last_used_at"].as_i64().unwrap();
    let store = &*ada.store;
    let last_used = |now: i64| {
        let (_, device) = auth::token_bearer(store, token, now).unwrap().unwrap();
        device.unwrap().last_used_at
    };

    assert_eq!(last_used(paired_at + auth::DEVICE_TOUCH_MS - 1), paired_at);
    let later = paired_at + auth::DEVICE_TOUCH_MS;
    assert_eq!(last_used(later), paired_at, "read before the touch");
    assert_eq!(last_used(later + 1), later);
    assert_eq!(last_used(later + auth::DEVICE_TOUCH_MS - 1), later);
    assert_eq!(
        ada.get("/api/devices").await.1["devices"][0]["last_used_at"],
        later
    );
}

/// The live stream over a real socket, signed in with a device token.
#[tokio::test]
async fn a_device_token_opens_the_sync_stream() {
    let ada = Client::new().human("Ada", ADA).await;
    let paired = ada.pair(PHONE).await;
    let token = paired["token"].as_str().unwrap();
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(axum::serve(listener, router(ada.store.clone())).into_future());

    let first_bytes = |token: String| async move {
        let mut stream = TcpStream::connect(addr).await.unwrap();
        let request = format!(
            "GET /api/sync?after=0 HTTP/1.1\r\nHost: test\r\nAuthorization: Bearer {token}\r\n\r\n"
        );
        stream.write_all(request.as_bytes()).await.unwrap();
        let mut text = String::new();
        let mut chunk = [0u8; 4096];
        while !text.contains("\ndata:") && !text.starts_with("HTTP/1.1 401") {
            let n = timeout(WAIT, stream.read(&mut chunk))
                .await
                .unwrap()
                .unwrap();
            assert!(n > 0, "closed early: {text}");
            text.push_str(&String::from_utf8_lossy(&chunk[..n]));
        }
        text
    };

    let text = first_bytes(token.into()).await;
    assert!(text.starts_with("HTTP/1.1 200"), "{text}");
    assert!(text.contains("text/event-stream"), "{text}");
    assert!(text.contains("member.joined"), "{text}");

    let id = paired["device"]["id"].as_str().unwrap();
    assert_eq!(
        ada.delete(&format!("/api/devices/{id}")).await,
        StatusCode::NO_CONTENT
    );
    let text = first_bytes(token.into()).await;
    assert!(text.starts_with("HTTP/1.1 401"), "{text}");
}
