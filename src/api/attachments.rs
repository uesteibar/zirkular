//! Attachments over HTTP: uploaded or fetched once, read by whoever sees an
//! issue showing them, and HTML demos served hostile on a route of their own.

use axum::body::Bytes;
use axum::extract::{FromRequest, Multipart, Path, Request, State};
use axum::http::header::{
    CACHE_CONTROL, CONTENT_DISPOSITION, CONTENT_SECURITY_POLICY, CONTENT_TYPE, REFERRER_POLICY,
    X_CONTENT_TYPE_OPTIONS,
};
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::json;

use super::{not_found, query, Params};
use crate::app_icon::{self, AppIcon};
use crate::attachments::{self, Attachment};
use crate::auth;
use crate::error::{Error, Result};
use crate::fetch;
use crate::model::{MemberId, WorkspaceId};
use crate::server::{blocking, AppState, Auth, Caller};
use crate::store::Viewer;

/// Where demos are served, outside `/api` and away from the session.
pub const DEMO_PATH: &str = "/demo";
const TICKET_TTL_MS: i64 = 10 * 60 * 1000;
const TICKET_BYTES: usize = 24;
/// Room for multipart framing around the largest attachment.
const BODY_LIMIT: usize = attachments::MAX_BYTES + 64 * 1024;
const MAX_NAME_CHARS: usize = 200;
const MULTIPART: &str = "multipart/form-data";
const JSON: &str = "application/json";
const NOSNIFF: &str = "nosniff";
const HTML_UTF8: &str = "text/html; charset=utf-8";

/// An attachment read on the app's origin: nothing in it runs.
pub const FILE_CSP: &str = "sandbox; default-src 'none'; img-src 'self'";
/// A demo runs its own scripts in an opaque origin (no cookies, no storage of
/// the app's) and reaches no network: `connect-src` falls back to `'none'`.
pub const DEMO_CSP: &str = "sandbox allow-scripts; default-src 'none'; \
    script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; \
    font-src data:; media-src data: blob:; form-action 'none'; base-uri 'none'; \
    frame-ancestors 'self'";
const FILE_CACHE: &str = "private, max-age=3600";
const ICON_CACHE: &str = "private, max-age=86400";
const NO_STORE: &str = "no-store";
const NO_REFERRER: &str = "no-referrer";

pub fn routes() -> Router<AppState> {
    Router::new()
        .route(
            "/api/attachments",
            post(upload).layer(axum::extract::DefaultBodyLimit::max(BODY_LIMIT)),
        )
        .route("/api/attachments/{id}", get(read))
        .route("/api/attachments/{id}/ticket", post(ticket))
        .route("/api/apps/{domain}/icon", get(icon))
        .route(&format!("{DEMO_PATH}/{{ticket}}"), get(demo))
}

#[derive(Deserialize)]
struct UploadParams {
    name: Option<String>,
}

/// The JSON body: a URL to fetch once, or a demo written as text.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct JsonBody {
    url: Option<String>,
    html: Option<String>,
    name: Option<String>,
}

/// A file name to show, never a path: the last segment, trimmed and short.
fn clean_name(name: Option<&str>) -> Option<String> {
    let last = name?.rsplit(['/', '\\']).next()?;
    let clean: String = last
        .chars()
        .filter(|c| !c.is_control())
        .take(MAX_NAME_CHARS)
        .collect();
    let clean = clean.trim();
    (!clean.is_empty()).then(|| clean.to_string())
}

fn media_type(headers: &HeaderMap) -> Option<String> {
    headers
        .get(CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string)
}

fn is(content_type: Option<&str>, wanted: &str) -> bool {
    content_type
        .and_then(|c| c.split(';').next())
        .is_some_and(|c| c.trim().eq_ignore_ascii_case(wanted))
}

fn body_too_large() -> Error {
    Error::Unprocessable(format!(
        "the attachment is too large: at most {} MB",
        attachments::MAX_BYTES / (1024 * 1024)
    ))
}

struct Upload {
    bytes: Vec<u8>,
    declared: Option<String>,
    name: Option<String>,
    source_url: Option<String>,
}

/// `POST /api/attachments`: a multipart file, a raw body (its type in
/// Content-Type, its name in `?name=`), or JSON `{url}` to fetch once.
async fn upload(
    State(state): State<AppState>,
    Auth(me): Auth,
    params: Params<UploadParams>,
    request: Request,
) -> Result<(StatusCode, Json<serde_json::Value>)> {
    let params = query(params)?;
    let declared = media_type(request.headers());
    let upload = if is(declared.as_deref(), MULTIPART) {
        from_multipart(
            Multipart::from_request(request, &state)
                .await
                .map_err(|e| Error::Invalid(format!("bad multipart body: {}", e.body_text())))?,
        )
        .await?
    } else {
        let bytes = Bytes::from_request(request, &state)
            .await
            .map_err(|_| body_too_large())?;
        if is(declared.as_deref(), JSON) {
            from_json(&state.fetch, &bytes).await?
        } else {
            Upload {
                bytes: bytes.to_vec(),
                declared,
                name: clean_name(params.name.as_deref()),
                source_url: None,
            }
        }
    };
    let attachment = keep(&state, me.id.clone(), upload).await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({ "attachment": attachment })),
    ))
}

async fn from_multipart(mut form: Multipart) -> Result<Upload> {
    while let Some(field) = form
        .next_field()
        .await
        .map_err(|e| Error::Invalid(format!("bad multipart body: {}", e.body_text())))?
    {
        if field.file_name().is_none() {
            continue;
        }
        let name = clean_name(field.file_name());
        let declared = field.content_type().map(str::to_string);
        let bytes = field.bytes().await.map_err(|_| body_too_large())?;
        return Ok(Upload {
            bytes: bytes.to_vec(),
            declared,
            name,
            source_url: None,
        });
    }
    Err(Error::Invalid(
        "the multipart body has no file: send one part with a filename, like curl -F file=@shot.png"
            .into(),
    ))
}

const JSON_SHAPES: &str =
    "send {\"url\": \"https://...\"} to fetch a file once, or {\"html\": \"<!doctype html>...\"} to upload a demo";

async fn from_json(policy: &fetch::Policy, body: &[u8]) -> Result<Upload> {
    let JsonBody { url, html, name } = crate::refusal::body(body)
        .map_err(|why| Error::Invalid(format!("{why}; {JSON_SHAPES}")))?;
    match (url, html) {
        (Some(url), None) => from_url(policy, url, name).await,
        (None, Some(html)) => Ok(Upload {
            bytes: html.into_bytes(),
            declared: Some(attachments::HTML.into()),
            name: clean_name(name.as_deref()),
            source_url: None,
        }),
        _ => Err(Error::Invalid(format!(
            "give one of url and html: {JSON_SHAPES}"
        ))),
    }
}

async fn from_url(policy: &fetch::Policy, url: String, name: Option<String>) -> Result<Upload> {
    let found = fetch::get(policy, &url, attachments::MAX_BYTES).await?;
    let from_url = found
        .url
        .path_segments()
        .and_then(|mut s| s.next_back())
        .map(str::to_string);
    Ok(Upload {
        bytes: found.bytes,
        declared: found.content_type,
        name: clean_name(name.as_deref()).or_else(|| clean_name(from_url.as_deref())),
        source_url: Some(url),
    })
}

async fn keep(state: &AppState, by: MemberId, upload: Upload) -> Result<Attachment> {
    let store = state.store.clone();
    blocking(move || {
        let media_type = attachments::sniff(
            &upload.bytes,
            upload.declared.as_deref(),
            upload.name.as_deref(),
        )?;
        let attachment = Attachment {
            id: attachments::new_id(),
            sha256: store.files().put(&upload.bytes)?,
            media_type: media_type.to_string(),
            size: i64::try_from(upload.bytes.len()).unwrap_or(i64::MAX),
            name: upload.name,
            source_url: upload.source_url,
            created_by: by,
            created_at: crate::now_ms(),
        };
        store.add_attachment(&attachment)?;
        Ok(attachment)
    })
    .await
}

/// The attachment and its bytes, when the viewer may see it.
async fn visible(
    state: &AppState,
    id: String,
    member: MemberId,
    workspace: Option<WorkspaceId>,
) -> Result<(Attachment, Vec<u8>)> {
    let store = state.store.clone();
    blocking(move || {
        let missing = || not_found("attachment", &id);
        let viewer = Viewer {
            member: &member,
            workspace: workspace.as_deref(),
        };
        if !store.attachment_visible_to(&id, viewer)? {
            return Err(missing());
        }
        let attachment = store.attachment(&id)?.ok_or_else(missing)?;
        let bytes = store
            .files()
            .get(&attachment.sha256)?
            .ok_or_else(|| Error::Internal(format!("attachment {id} has no stored bytes")))?;
        Ok((attachment, bytes))
    })
    .await
}

fn header(value: &str) -> HeaderValue {
    HeaderValue::from_str(value).unwrap_or_else(|_| HeaderValue::from_static(""))
}

fn content_type(media_type: &str) -> HeaderValue {
    if media_type == attachments::HTML {
        HeaderValue::from_static(HTML_UTF8)
    } else {
        header(media_type)
    }
}

/// A file name safe inside a quoted header value.
fn header_name(name: Option<&str>) -> String {
    name.unwrap_or("demo.html")
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || ".-_".contains(c) {
                c
            } else {
                '_'
            }
        })
        .collect()
}

/// `GET /api/attachments/{id}`: pictures to show; HTML only as a download.
async fn read(
    State(state): State<AppState>,
    Auth(me): Auth,
    Path(id): Path<String>,
) -> Result<Response> {
    let (attachment, bytes) =
        visible(&state, id, me.id.clone(), me.named().map(|w| w.id.clone())).await?;
    let mut headers = HeaderMap::new();
    headers.insert(CONTENT_TYPE, content_type(&attachment.media_type));
    headers.insert(X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static(NOSNIFF));
    headers.insert(CONTENT_SECURITY_POLICY, HeaderValue::from_static(FILE_CSP));
    headers.insert(CACHE_CONTROL, HeaderValue::from_static(FILE_CACHE));
    if attachment.media_type == attachments::HTML {
        let disposition = format!(
            "attachment; filename=\"{}\"",
            header_name(attachment.name.as_deref())
        );
        headers.insert(CONTENT_DISPOSITION, header(&disposition));
    }
    Ok((headers, bytes).into_response())
}

/// `POST /api/attachments/{id}/ticket`: a short-lived URL that shows one demo
/// in a sandboxed frame. The demo route reads no cookies; the URL is the key.
async fn ticket(
    State(state): State<AppState>,
    Auth(me): Auth,
    Path(id): Path<String>,
) -> Result<(StatusCode, Json<serde_json::Value>)> {
    let store = state.store.clone();
    let (url, expires_at) = blocking(move || {
        if !store.attachment_visible_to(&id, me.viewer())? {
            return Err(not_found("attachment", &id));
        }
        let attachment = store
            .attachment(&id)?
            .ok_or_else(|| not_found("attachment", &id))?;
        if attachment.media_type != attachments::HTML {
            return Err(Error::Unprocessable(format!(
                "attachment {id} is {}; only an HTML demo opens in the demo viewer",
                attachment.media_type
            )));
        }
        let secret = auth::random_hex(TICKET_BYTES);
        let expires_at = crate::now_ms() + TICKET_TTL_MS;
        store.add_demo_ticket(&auth::hash_secret(&secret), &id, &me.id, expires_at)?;
        Ok((format!("{DEMO_PATH}/{secret}"), expires_at))
    })
    .await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({ "url": url, "expires_at": expires_at })),
    ))
}

/// `GET /demo/{ticket}`: the demo, hostile by default. No cookie is read or
/// set here; the ticket names who opened it, and their sight is checked again.
async fn demo(State(state): State<AppState>, Path(ticket): Path<String>) -> Result<Response> {
    let store = state.store.clone();
    let hash = auth::hash_secret(&ticket);
    let opened = blocking(move || store.demo_ticket(&hash, crate::now_ms())).await?;
    let Some((id, member)) = opened else {
        return Err(Error::NotFound(
            "this demo link has expired: open the demo again".into(),
        ));
    };
    let (attachment, bytes) = visible(&state, id, member, None).await?;
    let mut headers = HeaderMap::new();
    headers.insert(CONTENT_TYPE, content_type(&attachment.media_type));
    headers.insert(X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static(NOSNIFF));
    headers.insert(CONTENT_SECURITY_POLICY, HeaderValue::from_static(DEMO_CSP));
    headers.insert(CACHE_CONTROL, HeaderValue::from_static(NO_STORE));
    headers.insert(REFERRER_POLICY, HeaderValue::from_static(NO_REFERRER));
    Ok((headers, bytes).into_response())
}

/// `GET /api/apps/{domain}/icon`: the icon of an app a request you can see
/// names, fetched once. 404 means none: show the app's letter.
async fn icon(
    State(state): State<AppState>,
    caller: Caller,
    Path(domain): Path<String>,
) -> Result<Response> {
    let domain = domain.trim().to_ascii_lowercase();
    let store = state.store.clone();
    let lookup = domain.clone();
    let cached = blocking(move || {
        if !store.app_visible_to(&lookup, &caller.member.id)? {
            return Err(Error::NotFound(format!(
                "no request you can see names the app {lookup}"
            )));
        }
        store.app_icon(&lookup)
    })
    .await?;
    let fresh = |icon: &AppIcon| crate::now_ms() - icon.fetched_at < app_icon::RETRY_AFTER_MS;
    let icon = match cached {
        Some(icon) if icon.sha256.is_some() || fresh(&icon) => icon,
        _ => {
            let found = app_icon::find(&state.fetch, &domain).await;
            let store = state.store.clone();
            blocking(move || {
                let (sha256, media_type) = match found {
                    Some((bytes, kind)) => {
                        (Some(store.files().put(&bytes)?), Some(kind.to_string()))
                    }
                    None => (None, None),
                };
                let icon = AppIcon {
                    domain,
                    sha256,
                    media_type,
                    fetched_at: crate::now_ms(),
                };
                store.put_app_icon(&icon)?;
                Ok(icon)
            })
            .await?
        }
    };
    let (Some(sha), Some(media_type)) = (icon.sha256, icon.media_type) else {
        return Err(Error::NotFound(format!(
            "no icon found for {}: show its letter",
            icon.domain
        )));
    };
    let store = state.store.clone();
    let bytes = blocking(move || store.files().get(&sha))
        .await?
        .ok_or_else(|| {
            Error::Internal(format!("the icon of {} has no stored bytes", icon.domain))
        })?;
    let mut headers = HeaderMap::new();
    headers.insert(CONTENT_TYPE, header(&media_type));
    headers.insert(X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static(NOSNIFF));
    headers.insert(CONTENT_SECURITY_POLICY, HeaderValue::from_static(FILE_CSP));
    headers.insert(CACHE_CONTROL, HeaderValue::from_static(ICON_CACHE));
    Ok((headers, bytes).into_response())
}
