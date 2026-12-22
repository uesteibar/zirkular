//! `GET /api/pulse`: what happened in the reader's workspace over a period.

use axum::extract::State;
use axum::routing::get;
use axum::{Json, Router};
use serde::Deserialize;

use crate::apply::recurrences::zone_given_or_default;
use crate::error::Result;
use crate::model::Kind;
use crate::pulse::{compose, Ask, Pulse, Since};
use crate::server::{blocking, AppState, Auth};
use crate::store::Viewer;

use super::{query, Params};

pub(super) fn routes() -> Router<AppState> {
    Router::new().route("/api/pulse", get(pulse))
}

/// Every parameter is optional. The lists are comma-separated.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PulseQuery {
    since: Option<String>,
    projects: Option<String>,
    members: Option<String>,
    tz: Option<String>,
}

fn named(list: Option<String>) -> Vec<String> {
    list.iter()
        .flat_map(|list| list.split(','))
        .map(str::trim)
        .filter(|name| !name.is_empty())
        .map(str::to_string)
        .collect()
}

async fn pulse(
    Auth(me): Auth,
    State(state): State<AppState>,
    params: Params<PulseQuery>,
) -> Result<Json<Pulse>> {
    let asked = query(params)?;
    let now = crate::now_ms();
    let since = Since::parse(asked.since.as_deref(), now)?;
    let workspace = me.here()?.clone();
    let store = state.store.clone();
    let pulse = blocking(move || {
        let settings = store.notification_settings(&me.id)?;
        let tz = zone_given_or_default(asked.tz.as_deref(), me.kind == Kind::Agent, &settings);
        let viewer = Viewer {
            member: &me.id,
            workspace: Some(&workspace.id),
        };
        let board = store.pulse_in(viewer, since, now)?;
        let ask = Ask {
            workspace: workspace.slug.clone(),
            reader: me.id.clone(),
            now,
            tz,
            since,
            projects: named(asked.projects),
            members: named(asked.members),
        };
        compose(&board, &ask)
    })
    .await?;
    Ok(Json(pulse))
}
