//! IssueFiles on issues: upload, serve, remove and restore (law 21).

use axum::body::Body as RawBody;
use axum::extract::{DefaultBodyLimit, Path, State};
use axum::http::header::{
    ACCEPT_RANGES, CACHE_CONTROL, CONTENT_DISPOSITION, CONTENT_LENGTH, CONTENT_RANGE,
    CONTENT_SECURITY_POLICY, CONTENT_TYPE, ETAG, IF_NONE_MATCH, RANGE, X_CONTENT_TYPE_OPTIONS,
};
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::middleware::map_response;
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post};
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::{json, Value};

use super::{keyed, normalized_key, not_found, payload_id, query, visible_issue, written, Params};
use crate::error::{Error, Result};
use crate::issue_files::{self, Range};
use crate::model::{Command, IssueFile, PendingFile};
use crate::reader::Reader;
use crate::server::{blocking, AppState, Auth};

const NOSNIFF: &str = "nosniff";
const SANDBOX: &str = "sandbox";

pub fn routes(upload_limit: usize) -> Router<AppState> {
    let upload = Router::new()
        .route("/api/issues/{key}/files", post(upload))
        .route("/api/files", post(upload_pending))
        .layer(DefaultBodyLimit::max(upload_limit));
    let serve = Router::new()
        .route("/api/files/{id}/{name}", get(serve_file))
        .layer(map_response(locked_down));
    Router::new()
        .merge(upload)
        .merge(serve)
        .route("/api/files/{id}", delete(remove))
        .route("/api/files/{id}/restore", post(restore))
}

/// The handler has decided this answer is not sandboxed (an inline video).
#[derive(Clone, Copy)]
struct NoSandbox;

/// Every answer of the file route, errors included, forbids sniffing and
/// sandboxes whatever it is opened as. An inline video is the one exception
/// the handler asks for: a video document runs no script, and a sandboxed
/// opaque origin would keep its own media requests from sending the session
/// cookie.
async fn locked_down(mut response: Response) -> Response {
    let sandbox = response.extensions().get::<NoSandbox>().is_none();
    let headers = response.headers_mut();
    headers.insert(X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static(NOSNIFF));
    if sandbox {
        headers
            .entry(CONTENT_SECURITY_POLICY)
            .or_insert(HeaderValue::from_static(SANDBOX));
    }
    response
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct UploadQuery {
    name: Option<String>,
    /// A comment of the issue to link the file to.
    comment: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PendingQuery {
    name: Option<String>,
}

/// A file for an issue that does not exist yet (law 24). Only the uploader can
/// read or delete it, until `POST /api/issues` with `files` links it.
async fn upload_pending(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<PendingQuery>,
    headers: HeaderMap,
    body: RawBody,
) -> Result<(StatusCode, Json<Value>)> {
    let name = query(params)?
        .name
        .filter(|n| !n.trim().is_empty())
        .ok_or_else(|| Error::Invalid("name is required: add ?name=<file name>".into()))?;
    let files = state.issue_files()?.clone();
    check_declared_size(&files, &headers)?;
    let name = crate::apply::file_name(&name)?;
    let staged = files.stage(body.into_data_stream()).await?;
    let (staged, name) = files.as_picture(staged, name).await;
    let pending = PendingFile {
        id: format!("a_{}", crate::auth::random_hex(6)),
        name,
        size: i64::try_from(staged.size).unwrap_or(i64::MAX),
        content_type: staged.content_type.to_string(),
        sha256: staged.sha256.clone(),
        by: me.id.clone(),
        at: crate::now_ms(),
    };
    // The bytes are in place before the row exists, and the sweep waits.
    let _placing = files.lock.lock().await;
    let placing = files.clone();
    let store = state.store.clone();
    let row = pending.clone();
    blocking(move || {
        placing.place(staged)?;
        store.add_pending_file(&row)
    })
    .await?;
    Ok((
        StatusCode::CREATED,
        Json(json!({ "file": issue_files::pending_view(&pending), "events": [] })),
    ))
}

fn check_declared_size(files: &issue_files::IssueFiles, headers: &HeaderMap) -> Result<()> {
    let declared = headers
        .get(CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse::<u64>().ok());
    if declared.is_some_and(|n| n > files.max_bytes()) {
        return Err(issue_files::too_large(files.max_bytes()));
    }
    Ok(())
}

/// The raw body is the file. It is streamed to disk and hashed, never held.
async fn upload(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    params: Params<UploadQuery>,
    headers: HeaderMap,
    body: RawBody,
) -> Result<(StatusCode, Json<Value>)> {
    let UploadQuery { name, comment } = query(params)?;
    let name = name
        .filter(|n| !n.trim().is_empty())
        .ok_or_else(|| Error::Invalid("name is required: add ?name=<file name>".into()))?;
    let files = state.issue_files()?.clone();
    check_declared_size(&files, &headers)?;
    let key = normalized_key(&key);
    // Before any byte is written: somebody who cannot see the issue cannot
    // make the server store anything for it.
    let store = state.store.clone();
    let (viewer, checked) = (me.clone(), key.clone());
    blocking(move || visible_issue(&*store, &viewer, &checked)).await?;

    let staged = files.stage(body.into_data_stream()).await?;
    let (staged, name) = files.as_picture(staged, name).await;
    let command = Command::AddAttachment {
        issue_key: key,
        comment_id: comment,
        name,
        size: i64::try_from(staged.size).unwrap_or(i64::MAX),
        content_type: staged.content_type.to_string(),
        sha256: staged.sha256.clone(),
    };
    // The bytes are in place before the row exists, and the sweep waits.
    let _placing = files.lock.lock().await;
    let placing = files.clone();
    blocking(move || placing.place(staged)).await?;
    let events = state.apply(&me, keyed(&headers, command)).await?;
    let id = payload_id(&events)?;
    let record = read_file(&state, &id).await?;
    Ok(written(
        &state.places().await?,
        "file",
        issue_files::view(&record),
        &events,
    ))
}

async fn read_file(state: &AppState, id: &str) -> Result<IssueFile> {
    let store = state.store.clone();
    let id = id.to_string();
    blocking(move || store.issue_file(&id)?.ok_or_else(|| not_found("file", &id))).await
}

/// What it takes to serve a file.
struct Readable {
    name: String,
    sha256: String,
}

/// Who can read the issue can read its files; a file that waits for its issue
/// is its uploader's alone. For anybody else the file is not there, like a
/// project they cannot see.
async fn readable(state: &AppState, me: &Reader, id: &str) -> Result<Readable> {
    let store = state.store.clone();
    let (viewer, id) = (me.clone(), id.to_string());
    blocking(move || {
        let hidden = store.hidden_in(viewer.viewer())?;
        if let Some(file) = store.issue_file(&id)? {
            return Some(file)
                .filter(|a| !hidden.issue(&a.issue_id))
                .map(|a| Readable {
                    name: a.name,
                    sha256: a.sha256,
                })
                .ok_or_else(|| not_found("file", &id));
        }
        store
            .pending_file(&id)?
            .filter(|p| p.by == viewer.id)
            .map(|p| Readable {
                name: p.name,
                sha256: p.sha256,
            })
            .ok_or_else(|| not_found("file", &id))
    })
    .await
}

/// The name in the URL is for the eye; the id finds the file.
async fn serve_file(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path((id, _name)): Path<(String, String)>,
    headers: HeaderMap,
) -> Result<Response> {
    let record = readable(&state, &me, &id).await?;
    let file = state.issue_files()?.open_file(&record.sha256).await?;
    let etag = format!("\"{}\"", record.sha256);
    let cache = format!("private, max-age={}, immutable", issue_files::CACHE_SECS);
    let validators = [(ETAG, etag.clone()), (CACHE_CONTROL, cache)];
    let not_modified = headers
        .get(IF_NONE_MATCH)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.split(',').any(|t| t.trim() == etag));
    if not_modified {
        return Ok((StatusCode::NOT_MODIFIED, validators).into_response());
    }

    let inline = issue_files::is_inline(file.content_type);
    let content_type = if inline {
        file.content_type
    } else {
        issue_files::OCTET_STREAM
    };
    let disposition = issue_files::content_disposition(inline, &record.name);
    let size = file.size;
    let range = headers.get(RANGE).and_then(|v| v.to_str().ok());
    let (status, start, end, content_range) = match issue_files::parse_range(range, size) {
        Range::Whole => (StatusCode::OK, 0, size.saturating_sub(1), None),
        Range::Part(a, b) => (
            StatusCode::PARTIAL_CONTENT,
            a,
            b,
            Some(format!("bytes {a}-{b}/{size}")),
        ),
        Range::Unsatisfiable => {
            return Ok((
                StatusCode::RANGE_NOT_SATISFIABLE,
                [(CONTENT_RANGE, format!("bytes */{size}"))],
                Json(json!({ "error": {
                    "code": "invalid",
                    "message": format!(
                        "the range asked for is outside the file, which is {size} bytes"
                    ),
                } })),
            )
                .into_response())
        }
    };
    let length = if size == 0 { 0 } else { end - start + 1 };
    let body = if length == 0 {
        RawBody::empty()
    } else {
        let stream = file
            .stream(start, end)
            .await
            .map_err(|e| Error::Internal(format!("cannot read the file: {e}")))?;
        RawBody::from_stream(stream)
    };
    let mut response = (status, validators, body).into_response();
    if content_type.starts_with("video/") {
        response.extensions_mut().insert(NoSandbox);
    }
    let out = response.headers_mut();
    out.insert(CONTENT_TYPE, HeaderValue::from_static(content_type));
    out.insert(ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    out.insert(CONTENT_LENGTH, HeaderValue::from(length));
    if let Ok(value) = HeaderValue::from_str(&disposition) {
        out.insert(CONTENT_DISPOSITION, value);
    }
    if let Some(Ok(value)) = content_range.map(|v| HeaderValue::from_str(&v)) {
        out.insert(CONTENT_RANGE, value);
    }
    Ok(response)
}

async fn remove(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    // A file that waits for its issue is deleted at once, by its uploader only.
    let store = state.store.clone();
    let (member, pending_id) = (me.id.clone(), id.clone());
    let was_pending = blocking(move || match store.pending_file(&pending_id)? {
        None => Ok(false),
        Some(file) if file.by == member => store.delete_pending_file(&pending_id, &member),
        Some(_) => Err(not_found("file", &pending_id)),
    })
    .await?;
    if was_pending {
        return Ok(StatusCode::NO_CONTENT);
    }
    state.apply(&me, Command::RemoveAttachment { id }).await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Undo a removal, within ten minutes: the same file under the same id.
async fn restore(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let events = state
        .apply(&me, Command::RestoreAttachment { id: id.clone() })
        .await?;
    let record = read_file(&state, &id).await?;
    Ok(written(
        &state.places().await?,
        "file",
        issue_files::view(&record),
        &events,
    ))
}
