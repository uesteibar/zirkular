//! `/api/issues/{key}/activity`: whatever runs an agent says whether it works
//! on the issue now, or waits for a slot (law 42). No MCP tool: the harness
//! reports, because an agent that ends its turn cannot say that it did.

use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::routing::put;
use axum::{Json, Router};
use serde_json::{json, Value};

use super::{normalized_key, read_issue};
use crate::activity::Report;
use crate::error::Result;
use crate::server::{json_body, AppState, Auth, Body};

pub(super) fn routes() -> Router<AppState> {
    Router::new().route("/api/issues/{key}/activity", put(report).delete(clear))
}

// Neither wakes the sync streams: they look twice a second, so the many
// reports of one harness reach a client together.

async fn report(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
    body: Body<Report>,
) -> Result<Json<Value>> {
    let issue = read_issue(&state, &me, &normalized_key(&key)).await?;
    let report = json_body(body)?;
    let activity = (state.activities).report(&issue, &me, report, crate::now_ms())?;
    Ok(Json(json!({ "activity": activity })))
}

async fn clear(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(key): Path<String>,
) -> Result<StatusCode> {
    let issue = read_issue(&state, &me, &normalized_key(&key)).await?;
    state.activities.clear(&issue, &me)?;
    Ok(StatusCode::NO_CONTENT)
}
