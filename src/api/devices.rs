//! A human's devices: pairing a phone, signing one in with a password, the
//! list on the profile, and revoking. Agents have no devices.

use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{delete, get, post};
use axum::{Json, Router};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use super::agents::public_base;
use super::{not_found, Body};
use crate::access::{self, SignedInDevice};
use crate::error::{Error, Result};
use crate::model::{Actor, Device, Kind, Platform};
use crate::server::{blocking, json_body, AppState, Caller};

/// What the phone app opens when it scans the code.
const PAIR_URL: &str = "zirkular://pair";
const AGENTS_HAVE_NO_DEVICES: &str =
    "devices are for humans; an agent signs in with its own zkt_ token";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/devices", get(devices))
        .route("/api/devices/pairing-codes", post(create_pairing_code))
        .route("/api/devices/pair", post(pair))
        .route("/api/devices/login", post(login))
        .route("/api/devices/current", delete(revoke_current))
        .route("/api/devices/{id}", delete(revoke))
}

/// A device as its human sees it. `current` marks the one making the request.
#[derive(Serialize)]
struct DeviceView {
    id: String,
    name: String,
    platform: Platform,
    created_at: i64,
    last_used_at: i64,
    current: bool,
    push: bool,
}

fn view(device: Device, current: Option<&str>) -> DeviceView {
    DeviceView {
        current: current == Some(device.id.as_str()),
        id: device.id,
        name: device.name,
        platform: device.platform,
        created_at: device.created_at,
        last_used_at: device.last_used_at,
        push: device.push,
    }
}

fn human(caller: Caller) -> Result<Caller> {
    if caller.member.kind == Kind::Agent {
        return Err(Error::Forbidden(AGENTS_HAVE_NO_DEVICES.into()));
    }
    Ok(caller)
}

fn platform(name: &str) -> Result<Platform> {
    Platform::parse(name).ok_or_else(|| {
        let known: Vec<_> = Platform::ALL.iter().map(|p| p.as_str()).collect();
        Error::Invalid(format!(
            "platform {name:?} is not supported; use one of: {}",
            known.join(", ")
        ))
    })
}

/// `zirkular://pair?server=…&code=…`: everything a phone needs to sign in.
fn pair_url(base: &str, code: &str) -> Result<String> {
    let query = serde_urlencoded::to_string([("server", base), ("code", code)])
        .map_err(|e| Error::Internal(format!("pairing link: {e}")))?;
    Ok(format!("{PAIR_URL}?{query}"))
}

async fn create_pairing_code(
    caller: Caller,
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<(StatusCode, Json<Value>)> {
    let me = human(caller)?.member;
    let store = state.store.clone();
    let issued =
        blocking(move || access::create_pairing_code(&*store, &Actor::Member(me.id))).await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({
            "code": issued.code,
            "expires_at": issued.expires_at,
            "url": pair_url(&public_base(&headers), &issued.code)?,
        })),
    ))
}

fn signed_in(signed: SignedInDevice) -> (StatusCode, Json<Value>) {
    let device = view(signed.device.clone(), Some(&signed.device.id));
    (
        StatusCode::CREATED,
        Json(json!({ "token": signed.token, "device": device, "member": signed.member })),
    )
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Pairing {
    code: String,
    name: String,
    platform: String,
}

async fn pair(
    State(state): State<AppState>,
    body: Body<Pairing>,
) -> Result<(StatusCode, Json<Value>)> {
    let Pairing {
        code,
        name,
        platform: platform_name,
    } = json_body(body)?;
    let platform = platform(&platform_name)?;
    let store = state.store.clone();
    let signed = blocking(move || access::pair_device(&*store, &code, &name, platform)).await?;
    Ok(signed_in(signed))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct DeviceLogin {
    email: String,
    password: String,
    name: String,
    platform: String,
}

async fn login(
    State(state): State<AppState>,
    body: Body<DeviceLogin>,
) -> Result<(StatusCode, Json<Value>)> {
    let DeviceLogin {
        email,
        password,
        name,
        platform: platform_name,
    } = json_body(body)?;
    let platform = platform(&platform_name)?;
    let store = state.store.clone();
    let signed =
        blocking(move || access::login_device(&*store, &email, &password, &name, platform)).await?;
    Ok(signed_in(signed))
}

async fn devices(caller: Caller, State(state): State<AppState>) -> Result<Json<Value>> {
    let Caller { member, device, .. } = human(caller)?;
    let store = state.store.clone();
    let devices = blocking(move || store.devices(&member.id)).await?;
    let devices: Vec<_> = devices
        .into_iter()
        .map(|d| view(d, device.as_deref()))
        .collect();
    Ok(Json(json!({ "devices": devices })))
}

async fn revoke(
    caller: Caller,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    let me = human(caller)?.member;
    end_device(&state, me.id, id).await
}

/// The app's "Sign out": the device whose token made the request.
async fn revoke_current(caller: Caller, State(state): State<AppState>) -> Result<StatusCode> {
    let Caller { member, device, .. } = human(caller)?;
    let id = device.ok_or_else(|| {
        Error::Invalid(
            "only a device token can sign its own device out; this request has none".into(),
        )
    })?;
    end_device(&state, member.id, id).await
}

async fn end_device(state: &AppState, member_id: String, id: String) -> Result<StatusCode> {
    let store = state.store.clone();
    let ended = {
        let id = id.clone();
        blocking(move || store.revoke_device(&member_id, &id, crate::now_ms())).await?
    };
    if !ended {
        return Err(not_found("device", &id));
    }
    Ok(StatusCode::NO_CONTENT)
}
