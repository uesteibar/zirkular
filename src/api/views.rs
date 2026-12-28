//! Saved views over REST (ZIR-366): a project's views in their order, and each
//! one's writes. A view follows its project's visibility; agents and humans
//! have the same powers (law 7).

use std::collections::HashSet;

use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{get, post};
use axum::{Json, Router};
use serde::Deserialize;
use serde_json::{json, Value};

use super::{keyed, payload_id, read_project};
use crate::error::{Error, Result};
use crate::model::{Command, Event, Issue, IssueId};
use crate::reader::Reader;
use crate::server::{blocking, json_body, AppState, Auth, Body};
use crate::store::{IssueFilter, ParentFilter, Store};
use crate::views::{self, DisplayPatch, Filter, Reading, View};

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/projects/{id}/views", get(list).post(create))
        .route("/api/views/{id}", get(read).patch(update).delete(remove))
        .route("/api/views/{id}/restore", post(restore))
}

/// The view `id`, when the caller sees it.
pub(super) fn visible(store: &dyn Store, me: &Reader, id: &str) -> Result<View> {
    let hidden = store.hidden_in(me.viewer())?;
    store
        .view(id)?
        .filter(|view| !hidden.project(&view.project_id))
        .ok_or_else(|| Error::NotFound(views::no_view(id)))
}

/// Keeps of `issues` what `view` holds for `me`, in the zone they gave.
pub(super) fn keep_held(
    store: &dyn Store,
    view: &View,
    me: &str,
    tz: Option<&str>,
    issues: &mut Vec<Issue>,
) -> Result<()> {
    let reading = Reading::new(&view.filters, view.display, me, crate::now_ms(), tz)?;
    // Which of them are sub-issues only matters when the view leaves those out.
    let top: Option<HashSet<IssueId>> = match view.display.sub_issues {
        true => None,
        false => {
            let filter = IssueFilter {
                project_id: Some(view.project_id.clone()),
                parent: Some(ParentFilter::TopLevel),
                ..IssueFilter::default()
            };
            Some(store.issues(&filter)?.iter().map(Issue::id).collect())
        }
    };
    issues.retain(|issue| {
        let sub_issue = top.as_ref().is_some_and(|top| !top.contains(&issue.id()));
        issue.project_id == view.project_id && reading.holds(issue, sub_issue)
    });
    Ok(())
}

async fn stored(state: &AppState, me: &Reader, id: String) -> Result<View> {
    let store = state.store.clone();
    let me = me.clone();
    blocking(move || visible(&*store, &me, &id)).await
}

/// `{ "view": ..., "events": [...] }`, the answer of every write.
async fn answer(
    state: &AppState,
    me: &Reader,
    id: String,
    events: &[Event],
) -> Result<Json<Value>> {
    let view = stored(state, me, id).await?;
    let places = state.places().await?;
    Ok(Json(json!({ "view": view, "events": places.all(events) })))
}

/// A write that made or brought back a view answers 201.
fn created(events: &[Event], body: Json<Value>) -> (StatusCode, Json<Value>) {
    let status = match events.is_empty() {
        true => StatusCode::OK,
        false => StatusCode::CREATED,
    };
    (status, body)
}

async fn list(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project_id): Path<String>,
) -> Result<Json<Vec<View>>> {
    let project = read_project(&state, &me, &project_id).await?;
    let store = state.store.clone();
    Ok(Json(
        blocking(move || store.views(Some(&project.id))).await?,
    ))
}

async fn read(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<Json<Value>> {
    let view = stored(&state, &me, id).await?;
    Ok(Json(json!({ "view": view })))
}

/// `filters` and `display` are read by `crate::views`, so a refusal can show
/// what is taken.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewView {
    name: String,
    filters: Option<Value>,
    display: Option<Value>,
}

fn sent_filters(sent: Option<&Value>) -> Result<Option<Vec<Filter>>> {
    sent.map(views::read_filters).transpose()
}

fn sent_display(sent: Option<&Value>) -> Result<Option<DisplayPatch>> {
    sent.map(views::read_display).transpose()
}

async fn create(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(project_id): Path<String>,
    headers: HeaderMap,
    body: Body<NewView>,
) -> Result<(StatusCode, Json<Value>)> {
    let sent = json_body(body)?;
    let command = Command::CreateView {
        project_id,
        name: sent.name,
        filters: sent_filters(sent.filters.as_ref())?.unwrap_or_default(),
        display: sent_display(sent.display.as_ref())?.unwrap_or_default(),
    };
    let events = state.apply(&me, keyed(&headers, command)).await?;
    let body = answer(&state, &me, payload_id(&events)?, &events).await?;
    Ok(created(&events, body))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ViewPatch {
    name: Option<String>,
    filters: Option<Value>,
    display: Option<Value>,
    before: Option<String>,
    after: Option<String>,
}

async fn update(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
    body: Body<ViewPatch>,
) -> Result<Json<Value>> {
    let sent = json_body(body)?;
    let command = Command::UpdateView {
        id: id.clone(),
        name: sent.name,
        filters: sent_filters(sent.filters.as_ref())?,
        display: sent_display(sent.display.as_ref())?,
        before: sent.before,
        after: sent.after,
    };
    let events = state.apply(&me, command).await?;
    answer(&state, &me, id, &events).await
}

async fn remove(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<StatusCode> {
    state.apply(&me, Command::DeleteView { id }).await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Undo a delete, within ten minutes.
async fn restore(
    Auth(me): Auth,
    State(state): State<AppState>,
    Path(id): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let command = Command::RestoreView { id: id.clone() };
    let events = state.apply(&me, command).await?;
    let body = answer(&state, &me, id, &events).await?;
    Ok(created(&events, body))
}
