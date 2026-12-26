//! `ZIRKULAR_PUBLIC_URL` is where people reach the server, whatever address a
//! request came to. It is read from the process environment, so this test has
//! a binary of its own.

use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::api::PUBLIC_URL_ENV;
use zirkular::server::router;
use zirkular::store::SqliteStore;

#[tokio::test]
async fn a_visitor_is_sent_to_connect_at_the_public_url() {
    std::env::set_var(PUBLIC_URL_ENV, "https://tracker.example.com/");
    let initialize = json!({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
        "protocolVersion": "2025-06-18",
        "capabilities": {},
        "clientInfo": {"name": "test", "version": "0"},
    }});
    let request = Request::post("/mcp")
        .header(header::HOST, "10.0.0.2:7790")
        .header(header::CONTENT_TYPE, "application/json")
        .header(header::ACCEPT, "application/json, text/event-stream")
        .body(Body::from(initialize.to_string()))
        .unwrap();
    let store = Arc::new(SqliteStore::open_in_memory().unwrap());

    let response = router(store).oneshot(request).await.unwrap();

    let bytes = response.into_body().collect().await.unwrap().to_bytes();
    let answer: Value = serde_json::from_slice(&bytes).unwrap();
    let instructions = answer["result"]["instructions"].as_str().unwrap();
    assert!(
        instructions.contains(" https://tracker.example.com/connect "),
        "{instructions}"
    );
}
