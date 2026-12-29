//! `GET /api/changelog`: what each release of this server brought.

use axum::routing::get;
use axum::{Json, Router};

use crate::changelog::{self, Changelog};
use crate::server::{AppState, Auth};

pub(super) fn routes() -> Router<AppState> {
    Router::new().route("/api/changelog", get(list))
}

async fn list(_member: Auth) -> Json<&'static Changelog> {
    Json(changelog::server())
}
