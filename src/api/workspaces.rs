//! The workspaces the caller is in, and what their owners do to them.

use axum::extract::{Path, State};
use axum::http::StatusCode;
use axum::routing::{get, patch, post};
use axum::{Json, Router};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::{agents::present, changed, not_found, payload_id, require_human, written, Body};
use crate::error::Result;
use crate::events::WORKSPACE_MEMBER_REMOVED;
use crate::model::{Command, Event, Member, MyWorkspace, RequestState, WorkspaceRole};
use crate::reader::Reader;
use crate::server::{blocking, json_body, AppState, Caller};
use crate::store::{RequestFilter, Viewer};
use crate::workspace;

pub fn routes() -> Router<AppState> {
    Router::new()
        .route("/api/workspaces", get(workspaces).post(create_workspace))
        .route("/api/me/workspaces", get(waiting))
        .route(
            "/api/workspaces/{slug}",
            patch(update_workspace).delete(delete_workspace),
        )
        .route("/api/workspaces/{slug}/restore", post(restore_workspace))
        .route(
            "/api/workspaces/{slug}/members/{id}",
            patch(set_role).delete(remove_member),
        )
}

/// The path names the workspace here, so these routes take `Caller`: a
/// `?workspace=` has no say.
async fn workspaces(
    caller: Caller,
    State(state): State<AppState>,
) -> Result<Json<Vec<MyWorkspace>>> {
    let store = state.store.clone();
    Ok(Json(
        blocking(move || store.workspaces_of(&caller.member.id)).await?,
    ))
}

/// One of the caller's workspaces and how much waits for them there.
#[derive(Serialize)]
struct Waiting {
    slug: String,
    name: String,
    role: WorkspaceRole,
    /// The rows of their Inbox there that are unread.
    unread: usize,
    /// The requests to them there that are pending.
    pending: usize,
}

/// Every workspace of the caller, whichever one the app has open. For humans:
/// an agent has no Inbox and reads its feed.
async fn waiting(caller: Caller, State(state): State<AppState>) -> Result<Json<Vec<Waiting>>> {
    let me = caller.member;
    require_human(&me)?;
    let store = state.store.clone();
    blocking(move || {
        let everywhere = Viewer::everywhere(&me.id);
        let mut unread = store.inbox_in(everywhere)?;
        unread.retain(|row| row.unread);
        let hidden = store.hidden_in(everywhere)?;
        let mut pending = store.requests(&RequestFilter {
            to: Some(me.id.clone()),
            state: Some(RequestState::Pending),
            ..RequestFilter::default()
        })?;
        pending.retain(|request| !hidden.issue(&request.issue_id));
        let places = store.places()?;
        let count = |w: MyWorkspace| Waiting {
            unread: places.count(&unread, &w.slug),
            pending: places.count(&pending, &w.slug),
            slug: w.slug,
            name: w.name,
            role: w.role,
        };
        let mine = store.workspaces_of(&me.id)?;
        Ok(Json(mine.into_iter().map(count).collect()))
    })
    .await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewWorkspace {
    name: String,
    slug: String,
}

async fn create_workspace(
    caller: Caller,
    State(state): State<AppState>,
    body: Body<NewWorkspace>,
) -> Result<(StatusCode, Json<Value>)> {
    let me = caller.member;
    let NewWorkspace { name, slug } = json_body(body)?;
    let events = state
        .apply_to(&me, None, Command::CreateWorkspace { name, slug })
        .await?;
    let made = mine(&state, &me, &payload_id(&events)?).await?;
    Ok(written(&state.places().await?, "workspace", made, &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct WorkspaceChanges {
    name: Option<String>,
    slug: Option<String>,
    /// Absent leaves the picture; null or empty removes it.
    #[serde(default, deserialize_with = "present")]
    avatar_image: Option<Option<String>>,
}

async fn update_workspace(
    caller: Caller,
    State(state): State<AppState>,
    Path(slug): Path<String>,
    body: Body<WorkspaceChanges>,
) -> Result<Json<Value>> {
    let me = in_workspace(&state, caller, slug).await?;
    let WorkspaceChanges {
        name,
        slug,
        avatar_image,
    } = json_body(body)?;
    let command = Command::UpdateWorkspace {
        name,
        slug,
        // Command: an empty string removes.
        avatar_image: avatar_image.map(Option::unwrap_or_default),
    };
    let events = state.apply(&me, command).await?;
    let id = &me.here()?.id;
    Ok(changed(
        &state.places().await?,
        "workspace",
        mine(&state, &me, id).await?,
        &events,
    ))
}

async fn delete_workspace(
    caller: Caller,
    State(state): State<AppState>,
    Path(slug): Path<String>,
) -> Result<StatusCode> {
    let me = in_workspace(&state, caller, slug).await?;
    state.apply(&me, Command::DeleteWorkspace).await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Undo a delete, within ten minutes (law 17). The caller is not in the
/// workspace now, so the command finds it by the slug it had.
async fn restore_workspace(
    caller: Caller,
    State(state): State<AppState>,
    Path(slug): Path<String>,
) -> Result<(StatusCode, Json<Value>)> {
    let me = caller.member;
    let events = state
        .apply_to(&me, None, Command::RestoreWorkspace { slug })
        .await?;
    let back = mine(&state, &me, &payload_id(&events)?).await?;
    Ok(written(&state.places().await?, "workspace", back, &events))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RoleChange {
    role: WorkspaceRole,
}

async fn set_role(
    caller: Caller,
    State(state): State<AppState>,
    Path((slug, member)): Path<(String, String)>,
    body: Body<RoleChange>,
) -> Result<Json<Value>> {
    let me = in_workspace(&state, caller, slug).await?;
    let RoleChange { role } = json_body(body)?;
    let events = state
        .apply(&me, Command::SetWorkspaceRole { member, role })
        .await?;
    let id = &me.here()?.id;
    Ok(changed(
        &state.places().await?,
        "workspace",
        mine(&state, &me, id).await?,
        &events,
    ))
}

async fn remove_member(
    caller: Caller,
    State(state): State<AppState>,
    Path((slug, member)): Path<(String, String)>,
) -> Result<Json<Value>> {
    let me = in_workspace(&state, caller, slug).await?;
    remove(&state, &me, member).await
}

/// An owner takes a member out of the workspace the request names. The answer
/// is only that they left: what they had there changed too, some of it out of
/// sight of whoever removed them.
pub(super) async fn remove(state: &AppState, me: &Reader, id: String) -> Result<Json<Value>> {
    let events = state
        .apply(me, Command::RemoveMember { member: id.clone() })
        .await?;
    let (store, reader) = (state.store.clone(), me.id.clone());
    let member: Member = blocking(move || {
        let known = store.members_in(Viewer::everywhere(&reader))?;
        let member = known.into_iter().find(|m| m.id == id);
        member.ok_or_else(|| not_found("member", &id))
    })
    .await?;
    let left: Vec<Event> = events
        .into_iter()
        .filter(|e| e.kind == WORKSPACE_MEMBER_REMOVED)
        .collect();
    Ok(changed(&state.places().await?, "member", member, &left))
}

/// The caller in the workspace the path names.
async fn in_workspace(state: &AppState, caller: Caller, slug: String) -> Result<Reader> {
    let store = state.store.clone();
    blocking(move || Reader::load(&*store, caller.member, Some(&slug))).await
}

/// One of the member's workspaces by id, as it is now.
pub(super) async fn mine(state: &AppState, me: &Member, id: &str) -> Result<MyWorkspace> {
    let (store, me, id) = (state.store.clone(), me.id.clone(), id.to_string());
    blocking(move || {
        (store.workspaces_of(&me)?.into_iter())
            .find(|w| w.id == id)
            .ok_or_else(|| workspace::unknown(&id))
    })
    .await
}
