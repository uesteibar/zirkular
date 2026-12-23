//! Endpoints for getting people and agents in, and for requests and pausing.

use std::collections::BTreeMap;

use axum::extract::rejection::JsonRejection;
use axum::extract::{Path, State};
use axum::http::header::{AUTHORIZATION, HOST, SET_COOKIE};
use axum::http::{HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use super::workspaces::{mine, remove};
use super::{
    changed, named_projects, normalized_key, not_found, payload_id, query, read_issue, written,
    Body, Params,
};
use crate::access;
use crate::decision::visual_hint;
use crate::error::{Error, Result};
use crate::events::ResolveOutcome;
use crate::model::{
    Actor, AnswerDraft, App, Block, BlockValue, CodeKind, Command, Event, Member, MyWorkspace,
    Request, RequestState, Resolution,
};
use crate::reader::Reader;
use crate::server::{
    blocking, is_https, json_body, session_cookie, Anyone, AppState, Auth, Caller, Me,
};
use crate::store::RequestFilter;

/// Where invite links point, when the server cannot tell from the request.
pub const PUBLIC_URL_ENV: &str = "ZIRKULAR_PUBLIC_URL";
/// Set to 1, anyone may make themselves an account. Read as the server starts.
pub const OPEN_SIGNUP_ENV: &str = "ZIRKULAR_OPEN_SIGNUP";
const INVITE_PATH: &str = "invite";
const FILTER_ME: &str = "me";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/invites", post(create_invite))
        .route("/api/invites/{code}", get(invite_status))
        .route("/api/invites/{code}/accept", post(accept_invite))
        .route("/api/signup", get(signup_state).post(sign_up))
        .route("/api/connect-codes", post(create_connect_code))
        .route("/api/connect", post(connect))
        .route("/api/members/{id}", patch(update_member))
        .route("/api/members/{id}/revoke", post(revoke_member))
        .route("/api/issues/{key}/requests", post(create_request))
        .route("/api/issues/{key}/pause", post(pause))
        .route("/api/issues/{key}/resume", post(resume))
        .route("/api/requests", get(requests))
        .route("/api/requests/{id}/answer", post(answer_request))
        .route("/api/requests/{id}/reopen", post(reopen_request))
        .route("/api/requests/{id}/resolve", post(resolve_request))
}

/// A write the server did for an actor that is not a member: the code in the
/// request is its credential. Streams wake up like for any other write.
pub(super) async fn as_system<T, F>(state: &AppState, f: F) -> Result<T>
where
    F: FnOnce(&dyn crate::store::Store) -> Result<T> + Send + 'static,
    T: Send + 'static,
{
    let store = state.store.clone();
    let out = blocking(move || f(&*store)).await?;
    state.hub.wrote();
    Ok(out)
}

// ---- invites ----

/// `https://host`, from the environment or else from the request.
pub(super) fn public_base(headers: &HeaderMap) -> String {
    if let Ok(url) = std::env::var(PUBLIC_URL_ENV) {
        return url.trim_end_matches('/').to_string();
    }
    let host = headers
        .get(HOST)
        .and_then(|h| h.to_str().ok())
        .unwrap_or("localhost");
    let scheme = headers
        .get("x-forwarded-proto")
        .and_then(|h| h.to_str().ok())
        .unwrap_or("http");
    format!("{scheme}://{host}")
}

pub fn invite_url(base: &str, code: &str) -> String {
    format!("{}/{INVITE_PATH}/{code}", base.trim_end_matches('/'))
}

async fn create_invite(
    Auth(me): Auth,
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<(StatusCode, Json<Value>)> {
    let store = state.store.clone();
    let issued =
        blocking(move || access::create_invite(&*store, &Actor::Member(me.id.clone()), me.slug()))
            .await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({
            "url": invite_url(&public_base(&headers), &issued.code),
            "code": issued.code,
            "expires_at": issued.expires_at,
        })),
    ))
}

async fn invite_status(
    State(state): State<AppState>,
    Path(code): Path<String>,
) -> Result<Json<access::InviteStatus>> {
    let store = state.store.clone();
    Ok(Json(
        blocking(move || access::invite_status(&*store, &code, crate::now_ms())).await?,
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewAccount {
    name: String,
    email: String,
    password: String,
}

/// With a body, a new human signs in. Without one, whoever is signed in comes
/// in to the invite's workspace with the account they have.
async fn accept_invite(
    Anyone(me): Anyone,
    State(state): State<AppState>,
    Path(code): Path<String>,
    headers: HeaderMap,
    body: std::result::Result<Option<Json<NewAccount>>, JsonRejection>,
) -> Result<Response> {
    let body =
        match (body, me) {
            (Ok(None), Some(me)) => {
                let workspace = join(&state, &me, CodeKind::Invite, code).await?.slug;
                let me = Me::load(&state, me).await?;
                return Ok((StatusCode::CREATED, Json(Landed { me, workspace })).into_response());
            }
            (Ok(None), None) => return Err(Error::Invalid(
                "a new account needs a JSON body with name, email and password; someone who has \
                 one signs in first and then accepts without a body"
                    .into(),
            )),
            (Ok(Some(body)), _) => Ok(body),
            (Err(e), _) => Err(e),
        };
    let NewAccount {
        name,
        email,
        password,
    } = json_body(body)?;
    let new = as_system(&state, move |store| {
        access::accept_invite(store, &code, &name, &email, &password)
    })
    .await?;
    signed_in(&state, &headers, new).await
}

/// Who came in to a workspace, and the slug of the one to open first.
#[derive(Serialize)]
struct Landed {
    #[serde(flatten)]
    me: Me,
    workspace: String,
}

/// The answer to whoever just got an account: who they are, and their session.
async fn signed_in(
    state: &AppState,
    headers: &HeaderMap,
    (member, secret): (Member, String),
) -> Result<Response> {
    let me = Me::load(state, member).await?;
    // The oldest: an invitee's own workspace is made after the one that invites.
    let workspace = (me.workspaces.first()).map_or_else(String::new, |w| w.slug.clone());
    let cookie = session_cookie(
        &secret,
        crate::auth::SESSION_TTL_MS / 1000,
        is_https(headers),
    );
    let landed = Json(Landed { me, workspace });
    Ok((StatusCode::CREATED, [(SET_COOKIE, cookie)], landed).into_response())
}

// ---- open signup ----

/// What a visitor's page needs to know to offer an account.
#[derive(Serialize)]
struct SignupState {
    open: bool,
}

async fn signup_state(State(state): State<AppState>) -> Json<SignupState> {
    Json(SignupState {
        open: state.open_signup,
    })
}

/// A new human makes their own account, where the operator lets anyone in.
/// `forbidden` and not `not_found` when closed: `signup_state` already says so.
async fn sign_up(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body<NewAccount>,
) -> Result<Response> {
    if !state.open_signup {
        return Err(Error::Forbidden(format!(
            "sign-up is closed on this server: ask a person who is in for an invite link, or ask \
             whoever runs it to set {OPEN_SIGNUP_ENV}=1"
        )));
    }
    let NewAccount {
        name,
        email,
        password,
    } = json_body(body)?;
    let new = as_system(&state, move |store| {
        access::sign_up(store, &name, &email, &password)
    })
    .await?;
    signed_in(&state, &headers, new).await
}

// ---- connect codes ----

async fn create_connect_code(
    Auth(me): Auth,
    State(state): State<AppState>,
) -> Result<(StatusCode, Json<access::IssuedCode>)> {
    let store = state.store.clone();
    let issued = blocking(move || {
        access::create_connect_code(&*store, &Actor::Member(me.id.clone()), me.slug())
    })
    .await?;
    Ok((StatusCode::CREATED, Json(issued)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Connection {
    code: String,
    /// What a new agent is called and looks like. An agent that comes in with
    /// its token already has both.
    name: Option<String>,
    avatar: Option<String>,
    /// Optional; null or empty is no image.
    #[serde(default)]
    avatar_image: Option<String>,
}

/// Takes the member in to the code's workspace.
async fn join(state: &AppState, me: &Member, kind: CodeKind, code: String) -> Result<MyWorkspace> {
    let command = access::join(kind, &code);
    let events = state.apply_to(me, None, command).await?;
    mine(state, me, &payload_id(&events)?).await
}

/// With a token, the agent that has it comes in to one more workspace. Without
/// one, a new agent gets its token.
async fn connect(
    Anyone(me): Anyone,
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body<Connection>,
) -> Result<(StatusCode, Json<Value>)> {
    let Connection {
        code,
        name,
        avatar,
        avatar_image,
    } = json_body(body)?;
    // A browser's session is not an agent's: only a token says who connects.
    if let Some(me) = me.filter(|_| headers.contains_key(AUTHORIZATION)) {
        let workspace = join(&state, &me, CodeKind::Connect, code).await?;
        return Ok((
            StatusCode::CREATED,
            Json(json!({ "member": me, "workspace": workspace })),
        ));
    }
    let needed = |field: Option<String>, name: &str| {
        field.ok_or_else(|| Error::Invalid(format!("a new agent needs `{name}`")))
    };
    let (name, avatar) = (needed(name, "name")?, needed(avatar, "avatar")?);
    let (token, member) = as_system(&state, move |store| {
        access::connect(store, &code, &name, &avatar, avatar_image.as_deref())
    })
    .await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({ "token": token, "member": member })),
    ))
}

// ---- members ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ProfileChanges {
    name: Option<String>,
    short: Option<String>,
    avatar: Option<String>,
    /// Absent leaves the image; null or empty clears it.
    #[serde(default, deserialize_with = "present")]
    avatar_image: Option<Option<String>>,
}

/// A field that was given, even as `null`, apart from one that was left out.
pub(super) fn present<'de, D: serde::Deserializer<'de>>(
    deserializer: D,
) -> std::result::Result<Option<Option<String>>, D::Error> {
    Option::<String>::deserialize(deserializer).map(Some)
}

async fn read_member(state: &AppState, id: &str) -> Result<crate::model::Member> {
    let store = state.store.clone();
    let id = id.to_string();
    blocking(move || store.member(&id)?.ok_or_else(|| not_found("member", &id))).await
}

/// An account's own: no workspace has a say in it.
async fn update_member(
    caller: Caller,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<ProfileChanges>,
) -> Result<Json<Value>> {
    let ProfileChanges {
        name,
        short,
        avatar,
        avatar_image,
    } = json_body(body)?;
    let events = state
        .apply_to(
            &caller.member,
            None,
            Command::UpdateMember {
                id: id.clone(),
                name,
                short,
                avatar,
                // Command: an empty string clears.
                avatar_image: avatar_image.map(Option::unwrap_or_default),
            },
        )
        .await?;
    let member = read_member(&state, &id).await?;
    Ok(changed(&state.places().await?, "member", member, &events))
}

/// Today's apps call this one: it takes a member out of the workspace.
async fn revoke_member(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    remove(&state, &me, id).await
}

// ---- requests ----

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewRequest {
    to: String,
    title: String,
    #[serde(default)]
    app: Option<App>,
    blocks: Vec<Block>,
}

async fn read_request(state: &AppState, id: &str) -> Result<Request> {
    let store = state.store.clone();
    let id = id.to_string();
    blocking(move || store.request(&id)?.ok_or_else(|| not_found("request", &id))).await
}

async fn request_changed(state: &AppState, id: &str, events: &[Event]) -> Result<Json<Value>> {
    let request = read_request(state, id).await?;
    let places = state.places().await?;
    Ok(changed(&places, "request", places.of(&request), events))
}

async fn create_request(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<NewRequest>,
) -> Result<(StatusCode, Json<Value>)> {
    let NewRequest {
        to,
        title,
        app,
        blocks,
    } = json_body(body)?;
    let hint = visual_hint(&title, &blocks);
    let events = state
        .apply(
            &me,
            Command::CreateRequest {
                issue_key: normalized_key(&key),
                to,
                title,
                app,
                blocks,
            },
        )
        .await?;
    let request = read_request(&state, &payload_id(&events)?).await?;
    let places = state.places().await?;
    let (status, Json(mut body)) = written(&places, "request", places.of(&request), &events);
    if let Some(hint) = hint {
        body["hint"] = json!(hint);
    }
    Ok((status, Json(body)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RequestQuery {
    /// A member id, or `me`.
    to: Option<String>,
    from: Option<String>,
    state: Option<String>,
    /// Keys or ids, comma-separated: only the requests on issues of these projects.
    project: Option<String>,
}

async fn requests(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<RequestQuery>,
) -> Result<Json<Value>> {
    let q = query(params)?;
    let member = |value: String| {
        if value == FILTER_ME {
            me.id.clone()
        } else {
            value
        }
    };
    let filter = RequestFilter {
        to: q.to.map(member),
        from: q.from.map(member),
        state: q
            .state
            .map(|s| {
                RequestState::parse(&s).ok_or_else(|| {
                    Error::Invalid("state must be pending, answered or withdrawn".into())
                })
            })
            .transpose()?,
    };
    let store = state.store.clone();
    Ok(Json(
        blocking(move || {
            let projects = named_projects(&*store, &me, q.project.as_deref())?;
            let hidden = store.hidden_in(me.viewer())?;
            let mut found = store.requests(&filter)?;
            found.retain(|r| !hidden.issue(&r.issue_id));
            if let Some(projects) = projects {
                found.retain(|r| projects.contains(r.issue_id.project()));
            }
            Ok(json!(store.places()?.all(&found)))
        })
        .await?,
    ))
}

/// A value per answer block id, or the human's own words.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Answering {
    #[serde(default)]
    values: BTreeMap<String, BlockValue>,
    words: Option<String>,
}

/// The query parameter that asks the server to hold an answer for a moment
/// before writing it (`apply::queue`). Only `POST /api/requests/{id}/answer`
/// takes it; every other route refuses it (`refuse_misplaced_hold`), so no
/// caller believes an action of theirs was held when it was written at once.
pub const HOLD_PARAM: &str = "hold";

/// The query of an answer: `?hold=1` to hold it. The app sends it; agents
/// never need it.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct AnswerQuery {
    hold: Option<String>,
}

/// Whether `?hold=` asks to hold: `1` or `true` holds; `0`, `false` or no
/// `hold` at all writes at once. An empty `?hold` is refused like any other
/// value, so a caller who meant to hold is not written at once.
fn hold_value(value: Option<&str>) -> Result<bool> {
    match value {
        None | Some("0" | "false") => Ok(false),
        Some("1" | "true") => Ok(true),
        Some(other) => {
            let given = if other.is_empty() {
                "an empty value".to_string()
            } else {
                format!("`{other}`")
            };
            Err(Error::Invalid(format!(
                "`{HOLD_PARAM}` is `1` to hold the answer for a moment before it is written, \
                 or `0`; not {given}"
            )))
        }
    }
}

/// Refuse `?hold=` anywhere but the answer route, with `400`: only answers can
/// be held, and a caller who sends it elsewhere must not believe their action
/// waits for an Undo when it was written at once.
pub async fn refuse_misplaced_hold(
    req: axum::extract::Request,
    next: axum::middleware::Next,
) -> Response {
    let asks_to_hold = req.uri().query().is_some_and(|q| {
        serde_urlencoded::from_str::<Vec<(String, String)>>(q)
            .is_ok_and(|pairs| pairs.iter().any(|(k, _)| k == HOLD_PARAM))
    });
    if asks_to_hold && !is_answer_route(req.method(), req.uri().path()) {
        return Error::Invalid(format!(
            "`{HOLD_PARAM}` only applies to `POST /api/requests/{{id}}/answer`: \
             no other action is held, so this one would be written at once. \
             Send it without `{HOLD_PARAM}`."
        ))
        .into_response();
    }
    next.run(req).await
}

fn is_answer_route(method: &axum::http::Method, path: &str) -> bool {
    let parts: Vec<&str> = path.trim_end_matches('/').split('/').collect();
    method == axum::http::Method::POST
        && matches!(parts.as_slice(), ["", "api", "requests", id, "answer"] if !id.is_empty())
}

impl From<Answering> for AnswerDraft {
    fn from(a: Answering) -> AnswerDraft {
        AnswerDraft {
            values: a.values,
            words: a.words,
        }
    }
}

async fn answer_request(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    params: Params<AnswerQuery>,
    body: Body<Answering>,
) -> Result<Json<Value>> {
    let hold = hold_value(query(params)?.hold.as_deref())?;
    let answer: AnswerDraft = json_body(body)?.into();
    if !hold {
        let events = state
            .apply(
                &me,
                Command::AnswerRequest {
                    id: id.clone(),
                    answer,
                },
            )
            .await?;
        return request_changed(&state, &id, &events).await;
    }
    // Nothing is written yet: the answer goes into the log at `held_until`,
    // unless the request is reopened first.
    let store = state.store.clone();
    let target = id.clone();
    let due_at = blocking(move || {
        let actor = Actor::Member(me.id.clone());
        crate::apply::queue::hold(&*store, &actor, me.slug(), &target, answer)
    })
    .await?;
    let mut written = request_changed(&state, &id, &[]).await?;
    if let Some(fields) = written.0.as_object_mut() {
        fields.insert("held_until".into(), json!(due_at));
    }
    Ok(written)
}

/// The human who answered takes the answer back, within ten minutes: the
/// request is pending again and the asker hears of it.
async fn reopen_request(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    let events = state
        .apply(&me, Command::ReopenRequest { id: id.clone() })
        .await?;
    request_changed(&state, &id, &events).await
}

/// `note` says where the human answered (`answered_elsewhere`, required) or why
/// the request is not needed (`withdrawn`, optional).
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Resolving {
    outcome: ResolveOutcome,
    answer: Option<Answering>,
    note: Option<String>,
}

async fn resolve_request(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<Resolving>,
) -> Result<Json<Value>> {
    let Resolving {
        outcome,
        answer,
        note,
    } = json_body(body)?;
    let resolution = match (outcome, answer) {
        (ResolveOutcome::AnsweredElsewhere, Some(a)) => Resolution::AnsweredElsewhere {
            answer: a.into(),
            note: note.unwrap_or_default(),
        },
        (ResolveOutcome::AnsweredElsewhere, None) => {
            return Err(Error::Invalid(
                "answered_elsewhere needs the human's answer".into(),
            ))
        }
        (ResolveOutcome::Withdrawn, None) => Resolution::Withdrawn { reason: note },
        (ResolveOutcome::Withdrawn, Some(_)) => {
            return Err(Error::Invalid("a withdrawn request has no answer".into()))
        }
    };
    let events = state
        .apply(
            &me,
            Command::ResolveRequest {
                id: id.clone(),
                resolution,
            },
        )
        .await?;
    request_changed(&state, &id, &events).await
}

// ---- pausing ----

async fn set_paused(me: Reader, state: AppState, key: String, paused: bool) -> Result<Json<Value>> {
    let key = normalized_key(&key);
    let command = if paused {
        Command::PauseIssue { key: key.clone() }
    } else {
        Command::ResumeIssue { key: key.clone() }
    };
    let events = state.apply(&me, command).await?;
    let issue = read_issue(&state, &me, &key).await?;
    let places = state.places().await?;
    Ok(changed(&places, "issue", places.of(&issue), &events))
}

async fn pause(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<Json<Value>> {
    set_paused(me, state, key, true).await
}

async fn resume(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<Json<Value>> {
    set_paused(me, state, key, false).await
}
