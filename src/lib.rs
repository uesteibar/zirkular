pub mod access;
pub mod activity;
pub mod api;
pub mod app_icon;
pub mod apply;
pub mod attachments;
pub mod auth;
pub mod avatar_image;
pub mod changelog;
pub mod cli;
pub mod coalesce;
pub mod decision;
pub mod error;
pub mod events;
pub mod fetch;
mod heif;
pub mod hub;
pub mod issue_files;
pub mod mcp;
pub mod mentions;
pub mod model;
pub mod personal;
pub mod placed;
pub mod pull_request;
pub mod pulse;
pub mod push;
pub mod rank;
pub mod reader;
pub mod recur;
mod refusal;
pub mod relations;
pub mod releases;
pub mod seed;
mod start;
pub mod store;
pub mod sync;

pub use error::{Error, Result};

/// Current time in unix milliseconds.
pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
}
pub mod server;
pub mod update;
pub mod update_notice;
pub mod views;
pub mod web;
pub mod workspace;
