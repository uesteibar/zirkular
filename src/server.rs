//! HTTP API and web shell.

use std::convert::Infallible;
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{
    FromRequest, FromRequestParts, MatchedPath, OptionalFromRequest, Request as AnyRequest, State,
};
use axum::http::header::{AUTHORIZATION, COOKIE, HOST, SET_COOKIE};
use axum::http::request::Parts;
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::json;
use tokio::sync::mpsc;

use crate::activity::Activities;
use crate::auth;
use crate::error::{Error, Result};
use crate::hub::Hub;
use crate::issue_files::{self, IssueFiles};
use crate::model::{Actor, Command, Event, Member, MemberId, MyWorkspace};
use crate::placed::Places;
use crate::push::notify::Outgoing;
use crate::reader::{Named, Reader};
use crate::store::Store;
use crate::update_notice::Updates;

pub const SESSION_COOKIE: &str = "zk_session";

#[derive(Clone)]
pub struct AppState {
    pub store: Arc<dyn Store>,
    pub hub: Arc<Hub>,
    /// What URL fetches (attachments, app icons) may reach.
    pub fetch: crate::fetch::Policy,
    /// Where the bytes of the files attached to issues live. `None` for a store
    /// with no data directory (the in-memory ones of most tests): uploads then
    /// answer an error.
    pub issue_files: Option<Arc<IssueFiles>>,
    /// What signs and sends Web Push.
    pub push: crate::push::Push,
    /// Whether anyone may make themselves an account.
    pub open_signup: bool,
    /// The look for a newer release. `None` for a server that never asks.
    pub updates: Option<Arc<Updates>>,
    /// What the agents do right now. In memory only (law 42).
    pub activities: Arc<Activities>,
}

impl AppState {
    /// A state with a VAPID key of its own, made now: `with_push` gives the
    /// one kept in the server home.
    pub fn new(store: Arc<dyn Store>) -> AppState {
        AppState {
            store,
            hub: Arc::new(Hub::default()),
            fetch: crate::fetch::Policy::default(),
            issue_files: None,
            push: crate::push::Push::new(crate::push::crypto::Vapid::generate()),
            open_signup: false,
            updates: None,
            activities: Arc::default(),
        }
    }

    pub fn with_open_signup(self, open_signup: bool) -> AppState {
        AppState {
            open_signup,
            ..self
        }
    }

    pub fn with_updates(self, updates: Option<Updates>) -> AppState {
        AppState {
            updates: updates.map(Arc::new),
            ..self
        }
    }

    /// Ask once for the newest release.
    pub async fn check_for_updates(&self) {
        if let Some(updates) = &self.updates {
            updates.check().await;
        }
    }

    pub fn with_push(self, push: crate::push::Push) -> AppState {
        AppState { push, ..self }
    }

    pub fn with_fetch(self, fetch: crate::fetch::Policy) -> AppState {
        AppState { fetch, ..self }
    }

    pub fn with_issue_files(store: Arc<dyn Store>, files: Arc<IssueFiles>) -> AppState {
        AppState {
            issue_files: Some(files),
            ..AppState::new(store)
        }
    }

    /// What the upload route accepts: the biggest file there can be.
    pub(crate) fn upload_limit(&self) -> usize {
        let max = self
            .issue_files
            .as_ref()
            .map_or(issue_files::DEFAULT_MAX_BYTES, |f| f.max_bytes());
        usize::try_from(max).unwrap_or(usize::MAX)
    }

    pub(crate) fn issue_files(&self) -> Result<&Arc<IssueFiles>> {
        self.issue_files
            .as_ref()
            .ok_or_else(|| Error::Internal("attachments are not set up on this server".into()))
    }

    /// Remove files that no live attachment and no delete or removal of the last
    /// ten minutes can bring back. Never runs beside an upload being placed.
    pub async fn sweep_attachments(&self) -> Result<usize> {
        let Some(files) = self.issue_files.clone() else {
            return Ok(0);
        };
        let _placing = files.lock.lock().await;
        let keep_ms = crate::apply::restore::RESTORE_WINDOW_MS + issue_files::SWEEP_MARGIN_MS;
        let store = self.store.clone();
        let since = crate::now_ms() - keep_ms;
        let expired = crate::now_ms() - issue_files::PENDING_TTL_MS;
        // Rows first: a pending file nobody linked in a day stops keeping its bytes.
        let kept = blocking(move || {
            store.expire_pending_files(expired)?;
            store.kept_hashes(since)
        })
        .await?;
        let unused_since =
            std::time::SystemTime::now() - std::time::Duration::from_millis(keep_ms.unsigned_abs());
        let sweeping = files.clone();
        blocking(move || {
            sweeping
                .sweep(&kept, unused_since)
                .map_err(|e| Error::Internal(format!("sweeping attachments: {e}")))
        })
        .await
    }

    /// Close the runs of title and description saves that have gone quiet.
    pub(crate) async fn settle_text(&self) -> Result<()> {
        let store = self.store.clone();
        let events =
            blocking(move || crate::apply::apply(&*store, &Actor::System, Command::SettleText))
                .await?;
        if !events.is_empty() {
            self.hub.wrote();
        }
        Ok(())
    }

    /// Write the held actions whose time has come (`apply::queue`).
    pub(crate) async fn apply_due_actions(&self) -> Result<()> {
        let store = self.store.clone();
        let events = blocking(move || {
            crate::apply::apply(&*store, &Actor::System, Command::ApplyDueActions)
        })
        .await?;
        if !events.is_empty() {
            self.hub.wrote();
        }
        Ok(())
    }

    /// Create the copy of every recurrence whose period has come and that has
    /// no open copy (`apply::recurrences`), each in its own transaction.
    pub(crate) async fn create_due_copies(&self) -> Result<()> {
        let store = self.store.clone();
        let (events, failed) = blocking(move || {
            crate::apply::recurrences::create_due_copies(&*store, crate::now_ms())
        })
        .await?;
        for e in failed {
            tracing::warn!("creating a recurrence's copy failed: {e}");
        }
        if !events.is_empty() {
            self.hub.wrote();
        }
        Ok(())
    }

    /// Send the pushes the log calls for since the last time (`push::notify`):
    /// whether more of the log waits to be read.
    pub async fn send_pushes(&self) -> Result<bool> {
        let (outgoing, behind) = self.notify().await?;
        self.deliver_pushes(outgoing).await?;
        Ok(behind)
    }

    /// One turn of the notifier, for the open notification streams and for
    /// the push services: what it sends, and whether it is behind the log.
    async fn notify(&self) -> Result<(Vec<Outgoing>, bool)> {
        let (store, hub) = (self.store.clone(), self.hub.clone());
        blocking(move || {
            let outgoing = hub.turn(crate::now_ms(), |now, looked| {
                crate::push::notify::step(&*store, now, looked)
            })?;
            Ok((outgoing, store.push_cursor()? < store.head_seq()?))
        })
        .await
    }

    async fn deliver_pushes(&self, outgoing: Vec<Outgoing>) -> Result<()> {
        let store = self.store.clone();
        let now = crate::now_ms();
        let jobs = blocking(move || crate::push::send::jobs(&*store, outgoing, now)).await?;
        let gone = crate::push::send::deliver(&self.push, &self.fetch, jobs, now).await;
        if !gone.is_empty() {
            let store = self.store.clone();
            blocking(move || {
                gone.iter()
                    .try_for_each(|id| store.delete_push_subscription(id))
            })
            .await?;
        }
        Ok(())
    }

    /// Run a command as `me`, in the workspace the request names.
    pub(crate) async fn apply(&self, me: &Reader, command: Command) -> Result<Vec<Event>> {
        self.apply_to(me, me.slug(), command).await
    }

    /// To say the workspace of what an answer holds.
    pub(crate) async fn places(&self) -> Result<Places> {
        let store = self.store.clone();
        blocking(move || store.places()).await
    }

    /// Run a command as `actor` off the async threads, then wake the streams.
    pub(crate) async fn apply_to(
        &self,
        actor: &Member,
        workspace: Option<&str>,
        command: Command,
    ) -> Result<Vec<Event>> {
        let store = self.store.clone();
        let actor = Actor::Member(actor.id.clone());
        let workspace = workspace.map(str::to_string);
        let events = blocking(move || {
            let events = crate::apply::apply_to(&*store, &actor, workspace.as_deref(), command)?;
            store.events_as_read(events)
        })
        .await?;
        if !events.is_empty() {
            self.hub.wrote();
        }
        Ok(events)
    }
}

/// The summary for agents that cannot use MCP, served as plain text.
const LLMS_PATH: &str = "/llms.txt";
const LLMS_TXT: &str = include_str!("../docs/llms.txt");

async fn llms_txt() -> impl IntoResponse {
    (
        [(header::CONTENT_TYPE, "text/plain; charset=utf-8")],
        LLMS_TXT,
    )
}

/// The skill for agents that cannot read MCP resources: the file MCP serves.
const SKILL_PATH: &str = "/skill.md";

async fn skill_md() -> impl IntoResponse {
    (
        [(header::CONTENT_TYPE, "text/markdown; charset=utf-8")],
        crate::mcp::skill::FILE,
    )
}

pub fn router(store: Arc<dyn Store>) -> Router {
    router_with(AppState::new(store))
}

pub fn router_with(state: AppState) -> Router {
    let api = rest_router(state);
    // The MCP tools call the REST routes in-process, so they share every rule.
    let app = api
        .clone()
        .nest_service(crate::mcp::MCP_PATH, crate::mcp::service(api))
        .route(LLMS_PATH, get(llms_txt))
        .route(SKILL_PATH, get(skill_md))
        .merge(crate::start::routes())
        .fallback(crate::web::serve_asset);
    // Around the whole router: a route adds `Allow` after its own layers ran.
    Router::new()
        .fallback_service(app)
        .layer(axum::middleware::from_fn(one_envelope))
}

fn rest_router(state: AppState) -> Router {
    Router::new()
        .route("/api/login", post(login))
        .route("/api/logout", post(logout))
        .route("/api/me", get(me))
        .route("/api/version", get(version))
        .route("/api/health", get(health))
        .route("/api/sync", get(crate::sync::sync))
        .merge(crate::api::routes())
        .merge(crate::api::attachment_routes(state.upload_limit()))
        .route("/api/{*rest}", axum::routing::any(api_not_found))
        .layer(axum::middleware::from_fn(crate::api::refuse_misplaced_hold))
        .layer(axum::middleware::from_fn(crate::reader::take_workspace))
        .with_state(state)
}

pub async fn serve(state: AppState, listener: tokio::net::TcpListener) -> std::io::Result<()> {
    let hub = state.hub.clone();
    if let Some(files) = &state.issue_files {
        if let Err(e) = files.clear_temp() {
            tracing::warn!("clearing temp uploads failed: {e}");
        }
    }
    // What came due while the server was down applies before anyone can ask.
    if let Err(e) = state.apply_due_actions().await {
        tracing::warn!("applying held actions failed: {e}");
    }
    tokio::spawn(apply_due_actions_forever(state.clone()));
    // The periods that came while it was down, one copy per recurrence.
    if let Err(e) = state.create_due_copies().await {
        tracing::warn!("creating recurrences' copies failed: {e}");
    }
    tokio::spawn(create_due_copies_forever(state.clone()));
    tokio::spawn(settle_text_forever(state.clone()));
    tokio::spawn(sweep_attachments_forever(state.clone()));
    tokio::spawn(send_pushes_forever(state.clone()));
    tokio::spawn(check_for_updates_forever(state.clone()));
    axum::serve(listener, router_with(state))
        .with_graceful_shutdown(async move {
            shutdown_signal().await;
            // Open event streams never finish on their own.
            hub.close();
        })
        .await
}

/// How often recurrences are looked at. A copy comes at most this much after
/// its period, or after the copy before it closed.
const COPY_TICK: std::time::Duration = std::time::Duration::from_secs(1);

async fn create_due_copies_forever(state: AppState) {
    let mut tick = tokio::time::interval(COPY_TICK);
    loop {
        tick.tick().await;
        if let Err(e) = state.create_due_copies().await {
            tracing::warn!("creating recurrences' copies failed: {e}");
        }
    }
}

/// How often quiet runs of saves are looked for. A run closes at most this
/// much after the minute it needs to go quiet.
const SETTLE_TICK: std::time::Duration = std::time::Duration::from_secs(5);

/// Sweeps once as the server starts, then on a timer.
async fn sweep_attachments_forever(state: AppState) {
    let mut tick = tokio::time::interval(issue_files::SWEEP_EVERY);
    loop {
        tick.tick().await;
        match state.sweep_attachments().await {
            Ok(0) => {}
            Ok(n) => tracing::info!("swept {n} unused attachment files"),
            Err(e) => tracing::warn!("sweeping attachments failed: {e}"),
        }
    }
}

/// How often the queue of held actions is looked at. A held action is written
/// at most this much after its `due_at`.
const QUEUE_TICK: std::time::Duration = std::time::Duration::from_millis(500);

async fn apply_due_actions_forever(state: AppState) {
    let mut tick = tokio::time::interval(QUEUE_TICK);
    loop {
        tick.tick().await;
        if let Err(e) = state.apply_due_actions().await {
            tracing::warn!("applying held actions failed: {e}");
        }
    }
}

/// How often the log is read for pushes. A push leaves at most this much
/// after its event, or after the quiet hours that held it.
const PUSH_TICK: std::time::Duration = std::time::Duration::from_secs(1);

/// Sends on the notifier's own cursor, so a slow push service never holds up
/// a write, and apart from the notifier, so it never holds up a stream.
async fn send_pushes_forever(state: AppState) {
    let (send, mut queued) = mpsc::unbounded_channel::<Vec<Outgoing>>();
    let notify = async {
        let mut tick = tokio::time::interval(PUSH_TICK);
        loop {
            tick.tick().await;
            loop {
                match state.notify().await {
                    Ok((outgoing, behind)) => {
                        // The receiver lives as long as this loop.
                        let _ = send.send(outgoing);
                        if !behind {
                            break;
                        }
                    }
                    Err(e) => {
                        tracing::warn!("working out pushes failed: {e}");
                        break;
                    }
                }
            }
        }
    };
    let deliver = async {
        while let Some(mut outgoing) = queued.recv().await {
            while let Ok(more) = queued.try_recv() {
                outgoing.extend(more);
            }
            let outgoing = crate::push::send::coalesce(outgoing);
            if let Err(e) = state.deliver_pushes(outgoing).await {
                tracing::warn!("sending pushes failed: {e}");
            }
        }
    };
    tokio::join!(notify, deliver);
}

async fn settle_text_forever(state: AppState) {
    let mut tick = tokio::time::interval(SETTLE_TICK);
    loop {
        tick.tick().await;
        if let Err(e) = state.settle_text().await {
            tracing::warn!("settling text edits failed: {e}");
        }
    }
}

/// How long after the start the newest release is first asked for, and how
/// often after that.
const FIRST_UPDATE_CHECK: std::time::Duration = std::time::Duration::from_secs(10);
const UPDATE_CHECK_EVERY: std::time::Duration = std::time::Duration::from_secs(24 * 60 * 60);

async fn check_for_updates_forever(state: AppState) {
    tokio::time::sleep(FIRST_UPDATE_CHECK).await;
    let mut tick = tokio::time::interval(UPDATE_CHECK_EVERY);
    loop {
        tick.tick().await;
        state.check_for_updates().await;
    }
}

async fn shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };
    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut term) =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            term.recv().await;
        }
    };
    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();
    tokio::select! { () = ctrl_c => {}, () = terminate => {} }
}

impl IntoResponse for Error {
    fn into_response(self) -> Response {
        if let Error::Internal(detail) = &self {
            tracing::error!("{detail}");
        }
        let status =
            StatusCode::from_u16(self.status()).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR);
        // Internal details stay in the log.
        let message = match &self {
            Error::Internal(_) => "internal error".to_string(),
            other => other.message(),
        };
        let mut error = json!({ "code": self.code(), "message": message });
        if let Error::Claimed(holder, _) = &self {
            error["holder"] = json!(holder);
        }
        (status, Json(json!({ "error": error }))).into_response()
    }
}

/// Run blocking storage and hashing work off the async threads.
pub(crate) async fn blocking<T, F>(f: F) -> Result<T>
where
    F: FnOnce() -> Result<T> + Send + 'static,
    T: Send + 'static,
{
    tokio::task::spawn_blocking(f)
        .await
        .map_err(|e| Error::Internal(format!("task failed: {e}")))?
}

/// The signed-in member: an agent by bearer token, or a human by session
/// cookie or device token. `Reader::viewer` is what they may read.
pub struct Auth(pub Reader);

/// A route that names an issue by its key, which means the issue of one workspace.
const BY_ISSUE_KEY: &str = "/{key}";

impl FromRequestParts<AppState> for Auth {
    type Rejection = Error;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self> {
        let member = Caller::from_request_parts(parts, state).await?.member;
        let named = parts.extensions.get::<Named>().map(|n| n.0.clone());
        let store = state.store.clone();
        let me = blocking(move || Reader::load(&*store, member, named.as_deref())).await?;
        let by_key = (parts.extensions.get::<MatchedPath>())
            .is_some_and(|path| path.as_str().contains(BY_ISSUE_KEY));
        if by_key {
            me.here()?;
        }
        Ok(Auth(me))
    }
}

/// Whoever is signed in, if anyone, where a visitor may come too. A session
/// that ended is nobody's; a token that does not work is refused.
pub struct Anyone(pub Option<Member>);

impl FromRequestParts<AppState> for Anyone {
    type Rejection = Error;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self> {
        match Caller::from_request_parts(parts, state).await {
            Ok(caller) => Ok(Anyone(Some(caller.member))),
            Err(Error::Unauthenticated(_)) if !parts.headers.contains_key(AUTHORIZATION) => {
                Ok(Anyone(None))
            }
            Err(e) => Err(e),
        }
    }
}

/// `Auth`, and the device whose token made the request, if one did.
pub struct Caller {
    pub member: Member,
    pub device: Option<String>,
    /// The hash of the browser session the request came with, when it did.
    pub session: Option<String>,
}

impl FromRequestParts<AppState> for Caller {
    type Rejection = Error;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self> {
        let store = state.store.clone();
        let bearer = bearer_token(&parts.headers)?;
        let session = session_secret(&parts.headers);
        let caller = blocking(move || {
            let now = crate::now_ms();
            Ok(match (bearer, session) {
                (Some(token), _) => {
                    auth::token_bearer(&*store, &token, now)?.map(|(member, device)| Caller {
                        member,
                        device: device.map(|d| d.id),
                        session: None,
                    })
                }
                (None, Some(secret)) => {
                    auth::member_for_session(&*store, &secret, now)?.map(|member| Caller {
                        member,
                        device: None,
                        session: Some(auth::hash_secret(&secret)),
                    })
                }
                (None, None) => None,
            })
        })
        .await?;
        caller.ok_or_else(|| Error::Unauthenticated("not signed in".into()))
    }
}

/// The request that opened a long-lived stream, to ask again whether whoever
/// sent it is still signed in (law 39).
pub(crate) struct SignIn {
    state: AppState,
    parts: Parts,
    pub(crate) member: MemberId,
}

impl SignIn {
    pub(crate) fn new(state: AppState, parts: Parts, member: MemberId) -> Self {
        SignIn {
            state,
            parts,
            member,
        }
    }

    /// Whether the session or token the request came with still signs that
    /// member in. No when it cannot be told: the client then reconnects.
    pub(crate) async fn holds(&mut self) -> bool {
        Caller::from_request_parts(&mut self.parts, &self.state)
            .await
            .is_ok_and(|caller| caller.member.id == self.member)
    }
}

fn bearer_token(headers: &HeaderMap) -> Result<Option<String>> {
    let Some(value) = headers.get(AUTHORIZATION) else {
        return Ok(None);
    };
    value
        .to_str()
        .ok()
        .and_then(|v| v.strip_prefix("Bearer "))
        .map(|t| Some(t.trim().to_string()))
        .ok_or_else(|| Error::Unauthenticated("malformed Authorization header".into()))
}

fn session_secret(headers: &HeaderMap) -> Option<String> {
    headers
        .get_all(COOKIE)
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|v| v.split(';'))
        .filter_map(|pair| pair.trim().split_once('='))
        .find(|(name, _)| *name == SESSION_COOKIE)
        .map(|(_, value)| value.to_string())
}

/// Where people and agents reach this server, like `https://host`: from the
/// environment, or else from the request.
pub(crate) fn public_base(headers: &HeaderMap) -> String {
    if let Ok(url) = std::env::var(crate::api::PUBLIC_URL_ENV) {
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

/// Whether the browser reached us over HTTPS: the proxy says so, or the
/// public URL does. Plain `http://localhost` dev stays without `Secure`.
pub(crate) fn is_https(headers: &HeaderMap) -> bool {
    let forwarded = headers
        .get("x-forwarded-proto")
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| {
            v.split(',')
                .next()
                .unwrap_or("")
                .trim()
                .eq_ignore_ascii_case("https")
        });
    forwarded
        || std::env::var(crate::api::PUBLIC_URL_ENV)
            .is_ok_and(|url| url.trim().to_ascii_lowercase().starts_with("https://"))
}

pub(crate) fn session_cookie(value: &str, max_age_secs: i64, secure: bool) -> HeaderValue {
    let secure = if secure { "; Secure" } else { "" };
    let cookie = format!(
        "{SESSION_COOKIE}={value}; HttpOnly; SameSite=Lax; Path=/; Max-Age={max_age_secs}{secure}"
    );
    HeaderValue::from_str(&cookie).unwrap_or_else(|_| HeaderValue::from_static(""))
}

/// A JSON body, read or refused in our own words. The handler decides when to
/// look, so that who may not ask hears that first.
pub(crate) struct Body<T>(Result<T>);

pub(crate) fn json_body<T>(body: Body<T>) -> Result<T> {
    body.0
}

impl<T: DeserializeOwned, S: Send + Sync> FromRequest<S> for Body<T> {
    type Rejection = Infallible;

    async fn from_request(request: AnyRequest, state: &S) -> std::result::Result<Self, Infallible> {
        Ok(Body(read_body(request, state).await))
    }
}

/// `None` for a request that says nothing about a body.
impl<T: DeserializeOwned, S: Send + Sync> OptionalFromRequest<S> for Body<T> {
    type Rejection = Infallible;

    async fn from_request(
        request: AnyRequest,
        state: &S,
    ) -> std::result::Result<Option<Self>, Infallible> {
        if !request.headers().contains_key(header::CONTENT_TYPE) {
            return Ok(None);
        }
        Ok(Some(Body(read_body(request, state).await)))
    }
}

async fn read_body<T: DeserializeOwned, S: Send + Sync>(
    request: AnyRequest,
    state: &S,
) -> Result<T> {
    if !says_json(request.headers()) {
        return Err(Error::Invalid(
            "send the body as JSON, with `Content-Type: application/json`".into(),
        ));
    }
    let bytes = Bytes::from_request(request, state)
        .await
        .map_err(|_| Error::Invalid("the body is too large".into()))?;
    crate::refusal::body(&bytes).map_err(Error::Invalid)
}

/// `application/json`, or a type that ends in `+json`.
fn says_json(headers: &HeaderMap) -> bool {
    let kind = headers
        .get(header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or_default();
    let kind = kind.split(';').next().unwrap_or_default().trim();
    let kind = kind.to_ascii_lowercase();
    kind.strip_prefix("application/")
        .is_some_and(|sub| sub == "json" || sub.ends_with("+json"))
}

/// The query as a `T`, read or refused in our own words.
pub(crate) struct Params<T>(Result<T>);

pub(crate) fn query<T>(params: Params<T>) -> Result<T> {
    params.0
}

impl<T: DeserializeOwned, S: Send + Sync> FromRequestParts<S> for Params<T> {
    type Rejection = Infallible;

    async fn from_request_parts(parts: &mut Parts, _: &S) -> std::result::Result<Self, Infallible> {
        let read = crate::refusal::query(parts.uri.query().unwrap_or_default());
        Ok(Params(read.map_err(Error::Invalid)))
    }
}

#[derive(Deserialize)]
struct LoginBody {
    email: String,
    password: String,
}

async fn login(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body<LoginBody>,
) -> Result<Response> {
    let LoginBody { email, password } = json_body(body)?;
    let store = state.store.clone();
    let (member, secret) =
        blocking(move || auth::login(&*store, &email, &password, crate::now_ms())).await?;
    let cookie = session_cookie(&secret, auth::SESSION_TTL_MS / 1000, is_https(&headers));
    let me = Me::load(&state, member).await?;
    Ok(([(SET_COOKIE, cookie)], Json(me)).into_response())
}

async fn logout(State(state): State<AppState>, headers: HeaderMap) -> Result<Response> {
    if let Some(secret) = session_secret(&headers) {
        let store = state.store.clone();
        blocking(move || auth::end_session(&*store, &secret)).await?;
    }
    Ok((
        StatusCode::NO_CONTENT,
        [(SET_COOKIE, session_cookie("", 0, is_https(&headers)))],
    )
        .into_response())
}

async fn me(caller: Caller, State(state): State<AppState>) -> Result<Json<Me>> {
    Ok(Json(Me::load(&state, caller.member).await?))
}

/// The signed-in member and the workspaces they are in.
#[derive(Serialize)]
pub(crate) struct Me {
    #[serde(flatten)]
    member: Member,
    pub(crate) workspaces: Vec<MyWorkspace>,
}

impl Me {
    pub(crate) async fn load(state: &AppState, member: Member) -> Result<Me> {
        let store = state.store.clone();
        blocking(move || {
            let workspaces = store.workspaces_of(&member.id)?;
            Ok(Me { member, workspaces })
        })
        .await
    }
}

/// Short git SHA of the build (`-dirty` when built from a modified tree).
pub const BUILD_SHA: &str = env!("ZIRKULAR_SHA");
/// `1.2.3` for a release, `main-<sha>` for a build of main, `source-<sha>` for a local one.
pub const VERSION: &str = env!("ZIRKULAR_VERSION");
/// `release`, `main` or `source`.
pub(crate) const CHANNEL: &str = env!("ZIRKULAR_CHANNEL");
/// The commit count of the build; empty when the build could not know it.
pub(crate) const NUMBER: &str = env!("ZIRKULAR_NUMBER");
const BUILT_AT: &str = env!("ZIRKULAR_BUILT_AT");

async fn version() -> Json<serde_json::Value> {
    Json(json!({
        "version": VERSION,
        "sha": BUILD_SHA,
        "built_at": BUILT_AT,
        "channel": CHANNEL,
        "build": NUMBER.parse::<u64>().ok(),
    }))
}

/// 200 only when the database answers a real read; 503 otherwise.
async fn health(State(state): State<AppState>) -> Response {
    let store = state.store.clone();
    match blocking(move || store.health()).await {
        Ok(h) if h.integrity == "ok" => Json(json!({
            "ok": true,
            "sha": BUILD_SHA,
            "schema": h.schema_version,
            "events": h.events,
        }))
        .into_response(),
        _ => (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({ "ok": false, "sha": BUILD_SHA })),
        )
            .into_response(),
    }
}

/// The refusals the router makes on its own, like a method a path does not
/// take, in the envelope every other one comes in. Their headers stay.
async fn one_envelope(request: AnyRequest, next: Next) -> Response {
    let of_the_api = request.uri().path().starts_with("/api/");
    let method = request.method().clone();
    let response = next.run(request).await;
    let status = response.status();
    let is_json = (response.headers().get(header::CONTENT_TYPE))
        .is_some_and(|v| v.as_bytes().starts_with(b"application/json"));
    if !of_the_api || is_json || !(status.is_client_error() || status.is_server_error()) {
        return response;
    }
    let mut headers = response.headers().clone();
    headers.remove(header::CONTENT_TYPE);
    headers.remove(header::CONTENT_LENGTH);
    let (code, message) = match status {
        StatusCode::METHOD_NOT_ALLOWED => {
            let takes = (headers.get(header::ALLOW))
                .and_then(|v| v.to_str().ok())
                .map(|allow| allow.replace(',', ", "))
                .unwrap_or_default();
            (
                "method_not_allowed",
                format!("this path does not take {method}; it takes {takes}"),
            )
        }
        status if status.is_server_error() => ("internal", "the request failed".into()),
        // Of axum's extractors only `Path` answers in words of its own.
        StatusCode::BAD_REQUEST => ("invalid", "the path of the request cannot be read".into()),
        status => ("invalid", format!("the request was refused: {status}")),
    };
    let body = Json(json!({ "error": { "code": code, "message": message } }));
    (status, headers, body).into_response()
}

async fn api_not_found() -> Error {
    Error::NotFound("no such endpoint".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_session_cookie_is_secure_behind_an_https_proxy_only() {
        let mut headers = HeaderMap::new();
        assert!(!is_https(&headers));
        assert!(!session_cookie("v", 60, false)
            .to_str()
            .unwrap()
            .contains("Secure"));
        headers.insert("x-forwarded-proto", HeaderValue::from_static("https"));
        assert!(is_https(&headers));
        assert!(session_cookie("v", 60, true)
            .to_str()
            .unwrap()
            .ends_with("; Secure"));
    }

    #[tokio::test]
    async fn an_unforeseen_refusal_is_not_blamed_on_the_path() {
        use tower::ServiceExt;

        let too_large = || async { (StatusCode::PAYLOAD_TOO_LARGE, "length limit exceeded") };
        let app = Router::new()
            .route("/api/x", axum::routing::get(too_large))
            .layer(axum::middleware::from_fn(one_envelope));
        let request = AnyRequest::get("/api/x")
            .body(axum::body::Body::empty())
            .unwrap();
        let response = app.oneshot(request).await.unwrap();
        assert_eq!(response.status(), StatusCode::PAYLOAD_TOO_LARGE);
        let bytes = axum::body::to_bytes(response.into_body(), 1024)
            .await
            .unwrap();
        let said: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
        assert_eq!(
            said["error"]["message"],
            "the request was refused: 413 Payload Too Large"
        );
    }
}
