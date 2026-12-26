//! `GET /api/update`: the newer release, for who runs the server.

use axum::extract::State;
use axum::routing::get;
use axum::{Json, Router};

use crate::error::Result;
use crate::model::{Kind, WorkspaceRole};
use crate::server::{blocking, AppState, Auth};
use crate::update_notice::Notice;

pub(super) fn routes() -> Router<AppState> {
    Router::new().route("/api/update", get(update))
}

/// `null` when there is nothing to show to this member. Only the owners of the
/// first workspace hear of it: everybody who signs up owns one of their own.
async fn update(Auth(me): Auth, State(state): State<AppState>) -> Result<Json<Option<Notice>>> {
    let Some(notice) = state.updates.as_ref().and_then(|u| u.notice()) else {
        return Ok(Json(None));
    };
    if me.kind != Kind::Human {
        return Ok(Json(None));
    }
    let store = state.store.clone();
    let runs_it = blocking(move || {
        let Some(first) = store.workspaces()?.into_iter().next() else {
            return Ok(false);
        };
        let mine = store.workspaces_of(&me.id)?;
        Ok(mine
            .iter()
            .any(|w| w.id == first.id && w.role == WorkspaceRole::Owner))
    })
    .await?;
    Ok(Json(runs_it.then_some(notice)))
}
