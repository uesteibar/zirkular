//! Web Push registration (law 28): the server's VAPID key, a phone's
//! subscription on its device and a browser's on its session. Agents get no
//! pushes; they read their feed.

use axum::extract::State;
use axum::http::request::Parts;
use axum::http::StatusCode;
use axum::response::IntoResponse;
use axum::routing::{get, put};
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::{json, Value};

use super::Body;
use crate::error::{Error, Result};
use crate::model::{Command, Kind, NotificationSettings, NotificationsPatch};
use crate::push::{stream, subscription, BROWSER_PUSH_ID_PREFIX};
use crate::server::{blocking, json_body, AppState, Caller};

pub const DEVICE_PUSH_PATH: &str = "/api/devices/current/push";
pub const BROWSER_PUSH_PATH: &str = "/api/me/push/browsers";
pub const AGENTS_GET_NO_PUSHES: &str = "pushes are for humans, to their phones and browsers; \
     an agent reads what is addressed to it from its feed: GET /api/me/events, or get_feed over MCP";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/push/config", get(config))
        .route(DEVICE_PUSH_PATH, put(put_device).delete(delete_device))
        .route(BROWSER_PUSH_PATH, put(put_browser).delete(delete_browser))
        .route(
            "/api/me/notifications",
            get(notifications).patch(update_notifications),
        )
        .route(stream::PATH, get(notification_stream))
}

/// The caller, refused unless a human.
pub(crate) fn human(caller: Caller) -> Result<Caller> {
    if caller.member.kind == Kind::Agent {
        return Err(Error::Forbidden(AGENTS_GET_NO_PUSHES.into()));
    }
    Ok(caller)
}

async fn notification_stream(
    caller: Caller,
    State(state): State<AppState>,
    parts: Parts,
) -> Result<impl IntoResponse> {
    let member = human(caller)?.member.id;
    stream::open(state, member, parts).await
}

#[derive(Deserialize)]
struct Subscription {
    endpoint: String,
    p256dh: String,
    auth: String,
}

#[derive(Deserialize)]
struct Browser {
    endpoint: String,
    p256dh: String,
    auth: String,
    name: String,
}

#[derive(Deserialize)]
struct Endpoint {
    endpoint: String,
}

async fn config(caller: Caller, State(state): State<AppState>) -> Result<Json<Value>> {
    human(caller)?;
    Ok(Json(
        json!({ "vapid_public_key": state.push.vapid().public_key_b64() }),
    ))
}

fn device_of(caller: &Caller) -> Result<String> {
    caller.device.clone().ok_or_else(|| {
        Error::Invalid(format!(
            "{DEVICE_PUSH_PATH} is for a paired phone and takes its zkd_ token; \
             a browser registers with PUT {BROWSER_PUSH_PATH}"
        ))
    })
}

async fn put_device(
    caller: Caller,
    State(state): State<AppState>,
    body: Body<Subscription>,
) -> Result<Json<Value>> {
    let caller = human(caller)?;
    let device = device_of(&caller)?;
    let Subscription {
        endpoint,
        p256dh,
        auth,
    } = json_body(body)?;
    let sub = subscription::check(&endpoint, &p256dh, &auth)?;
    let store = state.store.clone();
    let row =
        blocking(move || store.put_device_push(&caller.member.id, &device, &sub, crate::now_ms()))
            .await?;
    Ok(Json(
        json!({ "push": { "enabled": true, "created_at": row.created_at } }),
    ))
}

async fn delete_device(caller: Caller, State(state): State<AppState>) -> Result<StatusCode> {
    let caller = human(caller)?;
    let device = device_of(&caller)?;
    let store = state.store.clone();
    blocking(move || store.delete_device_push(&device)).await?;
    Ok(StatusCode::NO_CONTENT)
}

fn session_of(caller: &Caller) -> Result<String> {
    caller.session.clone().ok_or_else(|| {
        Error::Invalid(format!(
            "{BROWSER_PUSH_PATH} is for a browser and takes its signed-in session; \
             a phone registers with PUT {DEVICE_PUSH_PATH}"
        ))
    })
}

async fn put_browser(
    caller: Caller,
    State(state): State<AppState>,
    body: Body<Browser>,
) -> Result<Json<Value>> {
    let caller = human(caller)?;
    let session = session_of(&caller)?;
    let Browser {
        endpoint,
        p256dh,
        auth,
        name,
    } = json_body(body)?;
    let sub = subscription::check(&endpoint, &p256dh, &auth)?;
    let name = subscription::browser_name(&name)?;
    let id = format!("{BROWSER_PUSH_ID_PREFIX}{}", crate::auth::random_hex(6));
    let store = state.store.clone();
    let row = blocking(move || {
        store.put_browser_push(
            &id,
            &caller.member.id,
            &session,
            &sub,
            &name,
            crate::now_ms(),
        )
    })
    .await?;
    Ok(Json(json!({
        "browser": { "id": row.id, "name": row.name, "created_at": row.created_at }
    })))
}

async fn delete_browser(
    caller: Caller,
    State(state): State<AppState>,
    body: Body<Endpoint>,
) -> Result<StatusCode> {
    let caller = human(caller)?;
    session_of(&caller)?;
    let Endpoint { endpoint } = json_body(body)?;
    let store = state.store.clone();
    blocking(move || store.delete_browser_push(&caller.member.id, endpoint.trim())).await?;
    Ok(StatusCode::NO_CONTENT)
}

async fn notifications(
    caller: Caller,
    State(state): State<AppState>,
) -> Result<Json<NotificationSettings>> {
    let me = human(caller)?.member;
    let store = state.store.clone();
    Ok(Json(
        blocking(move || store.notification_settings(&me.id)).await?,
    ))
}

async fn update_notifications(
    caller: Caller,
    State(state): State<AppState>,
    body: Body<NotificationsPatch>,
) -> Result<Json<NotificationSettings>> {
    let me = human(caller)?.member;
    let patch = json_body(body)?;
    state
        .apply_to(&me, None, Command::UpdateNotifications { patch })
        .await?;
    let store = state.store.clone();
    Ok(Json(
        blocking(move || store.notification_settings(&me.id)).await?,
    ))
}
