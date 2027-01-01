//! The MCP endpoint, driven with raw JSON-RPC over HTTP through the real router.

use base64::Engine;
use std::sync::Arc;

use axum::body::Body;
use axum::http::{header, Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;
use zirkular::apply::apply;
use zirkular::auth;
use zirkular::issue_files::IssueFiles;
use zirkular::model::{Actor, Command};
use zirkular::server::{router_with, AppState, SESSION_COOKIE};
use zirkular::store::{SqliteStore, Store};

const PASSWORD: &str = "correct horse";
const PROTOCOL_VERSION: &str = "2025-06-18";
/// Every tool a signed-in caller sees, with its toolset.
const MEMBER_TOOLS: [(&str, &str); 33] = [
    ("get_workspace", "workspace"),
    ("create_project", "workspace"),
    ("update_project", "workspace"),
    ("create_epic", "workspace"),
    ("create_label", "workspace"),
    ("update_epic", "workspace"),
    ("create_recurrence", "workspace"),
    ("update_recurrence", "workspace"),
    ("list_recurrences", "workspace"),
    ("delete_recurrence", "workspace"),
    ("restore_recurrence", "workspace"),
    ("create_view", "workspace"),
    ("update_view", "workspace"),
    ("delete_view", "workspace"),
    ("restore_view", "workspace"),
    ("get_changelog", "workspace"),
    ("list_issues", "issues"),
    ("get_issue", "issues"),
    ("create_issue", "issues"),
    ("update_issue", "issues"),
    ("move_issue", "issues"),
    ("delete_issue", "issues"),
    ("restore_issue", "issues"),
    ("add_comment", "issues"),
    ("upload_file", "issues"),
    ("get_feed", "feed"),
    ("get_project_feed", "feed"),
    ("get_pulse", "feed"),
    ("claim_issue", "claims"),
    ("release_issue", "claims"),
    ("ask_human", "requests"),
    ("resolve_request", "requests"),
    ("attach_file", "requests"),
];
/// The one tool for a caller with no credentials.
const CONNECT_TOOL: &str = "connect_agent";
const READ_TOOLS: [&str; 8] = [
    "get_changelog",
    "get_workspace",
    "list_issues",
    "get_issue",
    "get_feed",
    "get_project_feed",
    "get_pulse",
    "list_recurrences",
];
const IDEMPOTENT_TOOLS: [&str; 5] = [
    "update_issue",
    "update_project",
    "update_epic",
    "update_recurrence",
    "update_view",
];
const DESTRUCTIVE_TOOLS: [&str; 3] = ["delete_issue", "delete_recurrence", "delete_view"];
/// Input properties where `null` clears the field.
const NULLABLE: [(&str, &str); 8] = [
    ("update_issue", "assignee_id"),
    ("update_issue", "epic_id"),
    ("update_issue", "due_date"),
    ("update_issue", "due_time"),
    ("update_issue", "complexity"),
    ("update_recurrence", "assignee_id"),
    ("update_recurrence", "epic_id"),
    ("update_recurrence", "complexity"),
];
/// Tools that reach outside Zirkular (a URL fetch).
const OPEN_WORLD_TOOLS: [&str; 1] = ["attach_file"];
const MAX_DESCRIPTION: usize = 250;
/// The one name of three words: a project's `get_feed`.
const THREE_WORD_TOOL: &str = "get_project_feed";

#[derive(Clone)]
enum Credential {
    None,
    Bearer(String),
    Cookie(String),
}

#[derive(Clone)]
struct Server {
    store: Arc<SqliteStore>,
    state: AppState,
    /// Keeps the attachment files alive as long as the server.
    _home: Arc<tempfile::TempDir>,
}

/// What a tool call returned: the error flag and the JSON in its text.
struct Reply {
    is_error: bool,
    json: Value,
}

impl Reply {
    fn code(&self) -> &str {
        self.json["error"]["code"].as_str().unwrap_or_default()
    }
}

impl Server {
    fn new() -> Server {
        let home = Arc::new(tempfile::tempdir().unwrap());
        let store = Arc::new(SqliteStore::open_in_memory().unwrap());
        let files = Arc::new(IssueFiles::open(home.path(), 1_000_000).unwrap());
        Server {
            state: AppState::with_issue_files(store.clone(), files),
            store,
            _home: home,
        }
    }

    async fn http(
        &self,
        method: &str,
        path: &str,
        credential: &Credential,
        body: Option<Value>,
    ) -> (StatusCode, axum::http::HeaderMap, Value) {
        let mut req = Request::builder()
            .method(method)
            .uri(path)
            .header(header::HOST, "zirkular.test");
        req = match credential {
            Credential::None => req,
            Credential::Bearer(t) => req.header(header::AUTHORIZATION, format!("Bearer {t}")),
            Credential::Cookie(s) => req.header(header::COOKIE, format!("{SESSION_COOKIE}={s}")),
        };
        let body = match body {
            Some(b) => {
                req = req
                    .header(header::CONTENT_TYPE, "application/json")
                    .header(header::ACCEPT, "application/json, text/event-stream");
                Body::from(b.to_string())
            }
            None => Body::empty(),
        };
        let res = router_with(self.state.clone())
            .oneshot(req.body(body).unwrap())
            .await
            .unwrap();
        let (parts, body) = res.into_parts();
        let bytes = body.collect().await.unwrap().to_bytes();
        let json = serde_json::from_slice(&bytes)
            .unwrap_or_else(|_| Value::String(String::from_utf8_lossy(&bytes).into_owned()));
        (parts.status, parts.headers, json)
    }

    async fn rest(
        &self,
        credential: &Credential,
        method: &str,
        path: &str,
        body: Option<Value>,
    ) -> (StatusCode, Value) {
        let (status, _, json) = self.http(method, path, credential, body).await;
        (status, json)
    }

    /// A REST POST with an `Idempotency-Key`.
    async fn send_with_key(
        &self,
        credential: &Credential,
        path: &str,
        key: &str,
        body: Value,
    ) -> (StatusCode, Value) {
        let body = Body::from(body.to_string());
        self.post_with_key(credential, path, key, body).await
    }

    /// The same, with the body as it goes on the wire: an upload's bytes.
    async fn post_with_key(
        &self,
        credential: &Credential,
        path: &str,
        key: &str,
        body: Body,
    ) -> (StatusCode, Value) {
        let Credential::Bearer(token) = credential else {
            panic!("an agent's token")
        };
        let request = Request::builder()
            .method("POST")
            .uri(path)
            .header(header::HOST, "zirkular.test")
            .header(header::AUTHORIZATION, format!("Bearer {token}"))
            .header(header::CONTENT_TYPE, "application/json")
            .header("Idempotency-Key", key.as_bytes())
            .body(body)
            .unwrap();
        let res = router_with(self.state.clone())
            .oneshot(request)
            .await
            .unwrap();
        let status = res.status();
        let bytes = res.into_body().collect().await.unwrap().to_bytes();
        (status, serde_json::from_slice(&bytes).unwrap_or_default())
    }

    /// One JSON-RPC request to `/mcp`; the `result` (or the whole error).
    async fn rpc(&self, credential: &Credential, method: &str, params: Value) -> Value {
        self.rpc_at("/mcp", credential, method, params).await
    }

    /// The same, at a path with a query string (`/mcp?read_only=true`).
    async fn rpc_at(
        &self,
        path: &str,
        credential: &Credential,
        method: &str,
        params: Value,
    ) -> Value {
        let (status, _, json) = self
            .http(
                "POST",
                path,
                credential,
                Some(json!({"jsonrpc": "2.0", "id": 1, "method": method, "params": params})),
            )
            .await;
        assert_eq!(status, StatusCode::OK, "{json}");
        assert!(json.get("error").is_none(), "{json}");
        json["result"].clone()
    }

    async fn tool(&self, credential: &Credential, name: &str, arguments: Value) -> Reply {
        let result = self
            .rpc(
                credential,
                "tools/call",
                json!({"name": name, "arguments": arguments}),
            )
            .await;
        let text = result["content"][0]["text"].as_str().unwrap();
        Reply {
            is_error: result["isError"].as_bool().unwrap_or(false),
            json: serde_json::from_str(text).unwrap(),
        }
    }

    /// A tool call that must succeed.
    async fn ok(&self, credential: &Credential, name: &str, arguments: Value) -> Value {
        let reply = self.tool(credential, name, arguments).await;
        assert!(!reply.is_error, "{name}: {}", reply.json);
        reply.json
    }

    async fn human(&self, name: &str, email: &str) -> Credential {
        apply(
            &*self.store,
            &Actor::System,
            Command::JoinHuman {
                name: name.into(),
                email: email.into(),
                role: None,
                password_hash: auth::hash_password(PASSWORD).unwrap(),
            },
        )
        .unwrap();
        let (_, headers, _) = self
            .http(
                "POST",
                "/api/login",
                &Credential::None,
                Some(json!({"email": email, "password": PASSWORD})),
            )
            .await;
        let cookie = headers.get(header::SET_COOKIE).unwrap().to_str().unwrap();
        let secret = cookie
            .split(';')
            .next()
            .unwrap()
            .split_once('=')
            .unwrap()
            .1
            .to_string();
        Credential::Cookie(secret)
    }

    /// An agent made by the operator, with a token.
    fn agent(&self, name: &str) -> Credential {
        let events = apply(
            &*self.store,
            &Actor::System,
            Command::JoinAgent {
                name: name.into(),
                avatar: "orbit".into(),
                avatar_image: None,
            },
        )
        .unwrap();
        let id = events[0].payload["id"].as_str().unwrap();
        Credential::Bearer(auth::mint_token(&*self.store, id, 1).unwrap())
    }

    async fn project(&self, who: &Credential, key: &str) -> String {
        let (status, body) = self
            .rest(
                who,
                "POST",
                "/api/projects",
                Some(json!({"key": key, "name": "Zirkular"})),
            )
            .await;
        assert_eq!(status, StatusCode::CREATED, "{body}");
        body["project"]["id"].as_str().unwrap().to_string()
    }
}

async fn my_id(server: &Server, who: &Credential) -> String {
    let workspace = server.ok(who, "get_workspace", json!({})).await;
    workspace["me"].as_str().unwrap().to_string()
}

const INIT_PARAMS: fn() -> Value = || {
    json!({
        "protocolVersion": PROTOCOL_VERSION,
        "capabilities": {},
        "clientInfo": {"name": "test", "version": "0"},
    })
};

/// The tools and the instructions a caller gets at `path`.
async fn catalogue(server: &Server, path: &str, who: &Credential) -> (Vec<Value>, String) {
    let init = server.rpc_at(path, who, "initialize", INIT_PARAMS()).await;
    assert_eq!(init["serverInfo"]["name"], "zirkular");
    let version = format!("source-{}", zirkular::server::BUILD_SHA);
    assert_eq!(init["serverInfo"]["version"], version);
    assert!(init["capabilities"]["tools"].is_object());
    let instructions = init["instructions"].as_str().unwrap().to_string();
    let listed = server.rpc_at(path, who, "tools/list", json!({})).await;
    (listed["tools"].as_array().unwrap().clone(), instructions)
}

/// The instructions `server/discover` gives at `path`: how Claude Code opens a connection.
async fn discovered(server: &Server, path: &str, who: &Credential) -> Value {
    const VERSION: &str = "2026-07-28";
    let mut req = Request::builder()
        .method("POST")
        .uri(path)
        .header(header::HOST, "zirkular.test")
        .header(header::CONTENT_TYPE, "application/json")
        .header(header::ACCEPT, "application/json, text/event-stream")
        .header("mcp-protocol-version", VERSION)
        .header("mcp-method", "server/discover");
    if let Credential::Bearer(token) = who {
        req = req.header(header::AUTHORIZATION, format!("Bearer {token}"));
    }
    let meta = json!({
        "io.modelcontextprotocol/protocolVersion": VERSION,
        "io.modelcontextprotocol/clientCapabilities": {},
    });
    let body =
        json!({"jsonrpc": "2.0", "id": 1, "method": "server/discover", "params": {"_meta": meta}});
    let res = router_with(server.state.clone())
        .oneshot(req.body(Body::from(body.to_string())).unwrap())
        .await
        .unwrap();
    assert_eq!(res.status(), StatusCode::OK);
    let bytes = res.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&bytes).unwrap();
    assert!(json.get("error").is_none(), "{json}");
    json["result"]["instructions"].clone()
}

#[tokio::test]
async fn discover_carries_the_same_instructions_as_initialize() {
    let server = Server::new();
    let forge = server.agent("Forge");
    for (path, who) in [
        ("/mcp", &forge),
        ("/mcp", &Credential::None),
        ("/mcp?toolsets=issues&read_only=true", &forge),
    ] {
        let (_, instructions) = catalogue(&server, path, who).await;
        assert_eq!(
            discovered(&server, path, who).await,
            json!(instructions),
            "{path}"
        );
    }
}

fn names(tools: &[Value]) -> Vec<&str> {
    let mut names: Vec<&str> = tools.iter().map(|t| t["name"].as_str().unwrap()).collect();
    names.sort_unstable();
    names
}

fn sorted(mut names: Vec<&str>) -> Vec<&str> {
    names.sort_unstable();
    names
}

/// Claude Code (2.1.358) shows the model the first 4096 characters of a server's
/// instructions and cuts the rest, so a byte past this is a fact nobody reads.
const MAX_INSTRUCTIONS: usize = 4_096;
const TOOLSETS: [&str; 5] = ["workspace", "issues", "feed", "claims", "requests"];

/// `/mcp` with every `toolsets` choice, each with and without `read_only`.
fn filtered_paths() -> Vec<String> {
    (0..1u32 << TOOLSETS.len())
        .flat_map(|picked| {
            let toolsets: Vec<&str> = TOOLSETS
                .iter()
                .enumerate()
                .filter(|(i, _)| picked & (1 << i) != 0)
                .map(|(_, name)| *name)
                .collect();
            // Nothing picked is the whole catalogue: no `toolsets` at all.
            let query = match toolsets.is_empty() {
                true => String::new(),
                false => format!("&toolsets={}", toolsets.join(",")),
            };
            [false, true].map(|read_only| format!("/mcp?read_only={read_only}{query}"))
        })
        .collect()
}

#[tokio::test]
async fn the_whole_instructions_reach_the_model_for_every_caller_and_filter() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let ana = server.human("Ana", "ana@example.test").await;
    for who in [&forge, &ana, &Credential::None] {
        for path in filtered_paths() {
            let (_, instructions) = catalogue(&server, &path, who).await;
            assert!(
                instructions.len() <= MAX_INSTRUCTIONS,
                "the instructions for {path} are {} bytes, over {MAX_INSTRUCTIONS}. Claude Code \
                 cuts there, so never raise the cap: put the fact in the field doc or tool \
                 description where it is used, in the error that refuses the mistake, or, if it \
                 is a working rule, in skills/zirkular/SKILL.md",
                instructions.len()
            );
        }
    }
}

/// A tool's description, or with `field` the description of that argument.
fn doc_of<'a>(tools: &'a [Value], tool: &str, field: Option<&str>) -> &'a str {
    let found = tools.iter().find(|t| t["name"] == tool).unwrap();
    match field {
        Some(field) => &found["inputSchema"]["properties"][field]["description"],
        None => &found["description"],
    }
    .as_str()
    .unwrap()
}

/// What the instructions no longer say is read where it is used.
#[tokio::test]
async fn facts_the_instructions_leave_out_are_on_the_tool_that_needs_them() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let (tools, _) = catalogue(&server, "/mcp", &forge).await;
    for (tool, field, fact) in [
        ("connect_agent", None, "only `code`"),
        ("update_project", None, "`invite` / `remove`"),
        ("update_issue", Some("add_links"), "Links to add"),
        ("update_issue", Some("remove_links"), "Links to remove"),
        ("update_issue", Some("pull_requests"), "Link the PR"),
        ("move_issue", Some("status"), "`in_progress`"),
        ("get_feed", Some("after"), "never an older one"),
        ("get_pulse", Some("since"), "`7d`"),
        ("get_issue", None, "with your token"),
        ("add_comment", Some("attachments"), "paste its `markdown`"),
        ("add_comment", Some("body"), "An image shows only"),
        ("attach_file", None, "with your token"),
        ("attach_file", Some("html"), "360 px"),
        ("create_recurrence", Some("text"), "due that day"),
    ] {
        let doc = doc_of(&tools, tool, field);
        assert!(doc.contains(fact), "{tool} {field:?} lacks {fact}: {doc}");
    }
}

/// Every tool name that shows up in the instructions, as `name`.
fn mentioned<'a>(instructions: &str, tools: &[&'a str]) -> Vec<&'a str> {
    tools
        .iter()
        .copied()
        .filter(|name| instructions.contains(&format!("`{name}`")))
        .collect()
}

#[tokio::test]
async fn a_caller_without_credentials_sees_only_how_to_connect() {
    let server = Server::new();
    let (tools, instructions) = catalogue(&server, "/mcp", &Credential::None).await;
    assert_eq!(names(&tools), [CONNECT_TOOL]);
    assert!(instructions.contains("`connect_agent`"), "{instructions}");
    // Where the human gets the code, at the address this request came to.
    assert!(
        instructions.contains(" http://zirkular.test/connect "),
        "{instructions}"
    );
    let all: Vec<&str> = MEMBER_TOOLS.iter().map(|(name, _)| *name).collect();
    assert!(mentioned(&instructions, &all).is_empty(), "{instructions}");

    // A bad token is no credential either.
    let (bad, _) = catalogue(&server, "/mcp", &Credential::Bearer("zkt_nope".into())).await;
    assert_eq!(names(&bad), [CONNECT_TOOL]);
}

#[tokio::test]
async fn a_signed_in_caller_sees_every_tool_and_only_an_agent_the_one_to_connect() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let ana = server.human("Ana", "ana@example.test").await;
    for (who, connects) in [(&forge, true), (&ana, false)] {
        let (tools, instructions) = catalogue(&server, "/mcp", who).await;
        let mut expected: Vec<&str> = MEMBER_TOOLS.iter().map(|(name, _)| *name).collect();
        expected.extend(connects.then_some(CONNECT_TOOL));
        assert_eq!(names(&tools), sorted(expected.clone()));
        // The instructions teach the tools that are there, and only those.
        assert!(connects || !instructions.contains(CONNECT_TOOL));
        for name in ["get_workspace", "get_feed", "move_issue", "ask_human"] {
            assert!(instructions.contains(&format!("`{name}`")), "{name}");
        }
        // The one working rule kept here: without it a small model leaves results nobody is told about.
        assert!(instructions.contains("reaches nobody"), "{instructions}");
        // A client may cut long instructions short, so where the skill is comes first.
        let first = instructions.lines().next().unwrap();
        assert!(
            first.contains(SKILL_URI) && first.contains("`/skill.md`"),
            "{first}"
        );
    }
}

#[tokio::test]
async fn every_tool_is_annotated_described_briefly_and_strict() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let (tools, _) = catalogue(&server, "/mcp", &forge).await;
    assert_eq!(tools.len(), MEMBER_TOOLS.len() + 1);
    for tool in &tools {
        let name = tool["name"].as_str().unwrap();
        let description = tool["description"].as_str().unwrap();
        assert!(!description.is_empty(), "{name}");
        assert!(description.len() < MAX_DESCRIPTION, "{name}: {description}");

        // verb_noun
        let words = if name == THREE_WORD_TOOL { 3 } else { 2 };
        assert!(
            name.split('_').count() == words
                && name.chars().all(|c| c.is_ascii_lowercase() || c == '_'),
            "{name}"
        );

        let hints = &tool["annotations"];
        let is_read = READ_TOOLS.contains(&name);
        assert_eq!(hints["readOnlyHint"], is_read, "{name}");
        assert_eq!(
            hints["openWorldHint"],
            OPEN_WORLD_TOOLS.contains(&name),
            "{name}"
        );
        if !is_read {
            assert_eq!(
                hints["destructiveHint"],
                DESTRUCTIVE_TOOLS.contains(&name),
                "{name}"
            );
            assert_eq!(
                hints["idempotentHint"],
                IDEMPOTENT_TOOLS.contains(&name),
                "{name}"
            );
        }

        // A flat, strict object: no `$schema`, no references, nothing extra allowed.
        let schema = &tool["inputSchema"];
        assert_eq!(schema["type"], "object", "{name}");
        assert_eq!(schema["additionalProperties"], false, "{name}");
        let text = schema.to_string();
        assert!(
            !text.contains("$schema") && !text.contains("$ref") && !text.contains("$defs"),
            "{name}: {text}"
        );
        for (field, property) in schema["properties"].as_object().unwrap() {
            // Single-`type` dialects (Gemini's) reject `type: [.., "null"]`.
            assert!(!property["type"].is_array(), "{name}.{field}: {property}");
            let nullable = property.to_string().contains("null");
            let clears = NULLABLE.contains(&(name, field.as_str()));
            assert_eq!(nullable, clears, "{name}.{field}: {property}");
            assert!(property["description"].is_string(), "{name}.{field}");
        }
    }
}

#[tokio::test]
async fn read_only_and_toolsets_narrow_what_a_connection_sees_and_can_call() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;

    let (tools, instructions) = catalogue(&server, "/mcp?read_only=true", &forge).await;
    assert_eq!(names(&tools), sorted(READ_TOOLS.to_vec()));
    let hidden: Vec<&str> = MEMBER_TOOLS
        .iter()
        .map(|(name, _)| *name)
        .filter(|name| !READ_TOOLS.contains(name))
        .collect();
    assert!(
        mentioned(&instructions, &hidden).is_empty(),
        "{instructions}"
    );
    assert!(instructions.contains("`get_feed`"));

    let (tools, instructions) = catalogue(&server, "/mcp?toolsets=feed,claims", &forge).await;
    assert_eq!(
        names(&tools),
        [
            "claim_issue",
            "get_feed",
            "get_project_feed",
            "get_pulse",
            "release_issue"
        ]
    );
    assert!(!instructions.contains("`move_issue`"), "{instructions}");

    // Without the requests toolset, nothing names `ask_human`.
    let (_, instructions) = catalogue(&server, "/mcp?toolsets=issues", &forge).await;
    assert!(!instructions.contains("`ask_human`"), "{instructions}");

    let (tools, _) = catalogue(&server, "/mcp?toolsets=issues&read_only=true", &forge).await;
    assert_eq!(names(&tools), ["get_issue", "list_issues"]);

    // A hidden tool cannot be called either, and nothing is written.
    let blocked = server
        .rpc_at(
            "/mcp?read_only=true",
            &forge,
            "tools/call",
            json!({"name": "create_issue", "arguments": {"project": project, "title": "No"}}),
        )
        .await;
    assert_eq!(blocked["isError"], true);
    assert_eq!(
        blocked["structuredContent"]["error"]["code"], "forbidden",
        "{blocked}"
    );
    let (_, issues) = server.rest(&forge, "GET", "/api/issues", None).await;
    assert!(issues.as_array().unwrap().is_empty());
    let allowed = server
        .rpc_at(
            "/mcp?read_only=true",
            &forge,
            "tools/call",
            json!({"name": "list_issues", "arguments": {}}),
        )
        .await;
    assert_ne!(allowed["isError"], true, "{allowed}");

    // A caller with no credentials can still get one on a narrowed connection.
    let (tools, _) = catalogue(&server, "/mcp?read_only=true", &Credential::None).await;
    assert_eq!(names(&tools), [CONNECT_TOOL]);
}

#[tokio::test]
async fn an_unknown_toolset_or_flag_is_refused_with_the_valid_names() {
    let server = Server::new();
    let forge = server.agent("Forge");
    for path in ["/mcp?toolsets=issues,bogus", "/mcp?read_only=maybe"] {
        let (status, _, body) = server
            .http(
                "POST",
                path,
                &forge,
                Some(json!({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})),
            )
            .await;
        assert_eq!(status, StatusCode::BAD_REQUEST, "{path}: {body}");
    }
    let (_, _, body) = server
        .http(
            "POST",
            "/mcp?toolsets=bogus",
            &forge,
            Some(json!({"jsonrpc": "2.0", "id": 1, "method": "tools/list"})),
        )
        .await;
    let text = body.to_string();
    for (_, set) in MEMBER_TOOLS {
        assert!(text.contains(set), "{text}");
    }
}

#[tokio::test]
async fn a_signed_in_human_cannot_connect_as_an_agent() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let reply = server
        .tool(
            &ana,
            CONNECT_TOOL,
            json!({"code": "AAA-AAA", "name": "Again", "avatar": "orbit"}),
        )
        .await;
    assert!(reply.is_error);
    assert_eq!(reply.code(), "forbidden");
}

/// Ana's second workspace, `home`, and a connect code for it.
async fn home_code(server: &Server, ana: &Credential) -> Value {
    let made = server
        .rest(
            ana,
            "POST",
            "/api/workspaces",
            Some(json!({"name": "Home", "slug": "home"})),
        )
        .await;
    assert_eq!(made.0, StatusCode::CREATED, "{}", made.1);
    let (status, code) = server
        .rest(ana, "POST", "/api/connect-codes?workspace=home", None)
        .await;
    assert_eq!(status, StatusCode::CREATED, "{code}");
    code["code"].clone()
}

#[tokio::test]
async fn an_agent_reads_who_its_human_is_and_cannot_say_it() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let (status, made) = server.rest(&ana, "POST", "/api/connect-codes", None).await;
    assert_eq!(status, StatusCode::CREATED, "{made}");
    let call = json!({"code": made["code"], "name": "Forge", "avatar": "orbit"});

    let mut claimed = call.clone();
    claimed["connected_by"] = json!("m_someone");
    let reply = server.tool(&Credential::None, CONNECT_TOOL, claimed).await;
    assert!(reply.is_error, "{}", reply.json);

    let connected = server.ok(&Credential::None, CONNECT_TOOL, call).await;
    let forge = Credential::Bearer(connected["token"].as_str().unwrap().into());
    let workspace = server.ok(&forge, "get_workspace", json!({})).await;
    let members = workspace["members"].as_array().unwrap();
    let me = (members.iter())
        .find(|m| m["id"] == workspace["me"])
        .unwrap();
    let human = members.iter().find(|m| m["name"] == "Ana").unwrap();
    assert_eq!(me["connected_by"], human["id"], "{workspace}");
}

#[tokio::test]
async fn a_signed_in_agent_joins_another_workspace_with_only_the_code() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let code = home_code(&server, &ana).await;

    let joined = server.ok(&forge, CONNECT_TOOL, json!({"code": code})).await;
    assert_eq!(joined["workspace"]["slug"], "home");
    assert_eq!(joined["member"]["id"], my_id(&server, &forge).await);
    assert!(joined.get("token").is_none(), "{joined}");

    // A caller with no token is a new agent, and says who it is.
    let nameless = server
        .tool(&Credential::None, CONNECT_TOOL, json!({"code": "AAA-AAA"}))
        .await;
    assert_eq!(nameless.code(), "invalid");
}

#[tokio::test]
async fn get_workspace_lists_the_callers_workspaces_and_shows_the_one_it_names() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let first = json!({"slug": "zirkular", "name": "Zirkular", "role": "member"});
    let home = json!({"slug": "home", "name": "Home", "role": "member"});

    let project = |workspace: &str, key: &str| {
        let path = format!("/api/projects?workspace={workspace}");
        (path, json!({"key": key, "name": key}))
    };
    let (path, body) = project("zirkular", "ZIR");
    server.rest(&ana, "POST", &path, Some(body)).await;

    // An agent has no personal project: what it sees are the shared ones.
    let only = server.ok(&forge, "get_workspace", json!({})).await;
    assert_eq!(only["workspaces"], json!([first]));
    assert_eq!(only["projects"].as_array().unwrap().len(), 1);

    let code = home_code(&server, &ana).await;
    server.ok(&forge, CONNECT_TOOL, json!({"code": code})).await;
    let (path, body) = project("home", "HOM");
    server.rest(&ana, "POST", &path, Some(body)).await;

    // In two, it says which there are and shows none until one is named.
    let both = server.ok(&forge, "get_workspace", json!({})).await;
    assert_eq!(both, json!({"me": only["me"], "workspaces": [first, home]}));
    let shown = server
        .ok(&forge, "get_workspace", json!({"workspace": "home"}))
        .await;
    assert_eq!(shown["workspaces"], json!([first, home]));
    let projects = shown["projects"].as_array().unwrap();
    assert!(projects.len() == 1 && projects[0]["workspace"] == "home");
    let members = shown["members"].as_array().unwrap();
    assert_eq!(members.len(), 2);

    let unknown = server
        .tool(&forge, "get_workspace", json!({"workspace": "nope"}))
        .await;
    assert_eq!(unknown.code(), "not_found");
    let unsaid = server
        .tool(&forge, "get_workspace", json!({"project": "FORGE"}))
        .await;
    assert_eq!(unsaid.code(), "invalid");
}

/// Tools that take `workspace`: a key, a label or a list means nothing without one.
const WORKSPACE_TOOLS: [&str; 23] = [
    "get_workspace",
    "create_project",
    "update_project",
    "create_epic",
    "create_label",
    "create_recurrence",
    "create_view",
    "list_recurrences",
    "list_issues",
    "get_issue",
    "create_issue",
    "update_issue",
    "move_issue",
    "delete_issue",
    "restore_issue",
    "add_comment",
    "upload_file",
    "get_feed",
    "get_project_feed",
    "get_pulse",
    "claim_issue",
    "release_issue",
    "ask_human",
];

/// Ana and Forge in two workspaces that look the same: each has the project
/// `APP`, the label `bug` and the issue `APP-1`.
async fn twins(server: &Server) -> (Credential, Credential) {
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let code = home_code(server, &ana).await;
    server.ok(&forge, CONNECT_TOOL, json!({"code": code})).await;
    for workspace in ["zirkular", "home"] {
        for (path, body) in [
            ("projects", json!({"key": "APP", "name": "App"})),
            ("labels", json!({"name": "bug"})),
            ("issues", json!({"project": "APP", "title": workspace})),
        ] {
            let path = format!("/api/{path}?workspace={workspace}");
            let (status, answer) = server.rest(&ana, "POST", &path, Some(body)).await;
            assert_eq!(status, StatusCode::CREATED, "{path}: {answer}");
        }
    }
    (ana, forge)
}

/// Everything Ana sees of one workspace.
async fn all_of(server: &Server, ana: &Credential, workspace: &str) -> Value {
    let path = format!("/api/snapshot?workspace={workspace}");
    let (status, mut all) = server.rest(ana, "GET", &path, None).await;
    assert_eq!(status, StatusCode::OK, "{all}");
    all.as_object_mut().unwrap().remove("seq");
    all
}

#[tokio::test]
async fn a_tool_acts_on_the_workspace_it_names_and_an_unnamed_one_is_taught() {
    let server = Server::new();
    let (ana, forge) = twins(&server).await;
    let ana_id = my_id(&server, &ana).await;
    let decision = json!([{"type": "approval"}]);
    let writes = [
        ("create_project", json!({"key": "SIDE", "name": "Side"})),
        ("update_project", json!({"project": "APP", "name": "Ours"})),
        ("create_epic", json!({"project": "APP", "name": "Ship"})),
        ("create_label", json!({"name": "docs"})),
        (
            "create_recurrence",
            json!({"project": "APP", "text": "every day at 9:00", "title": "Water"}),
        ),
        (
            "create_issue",
            json!({"project": "APP", "title": "Part", "labels": ["bug"], "parent": "APP-1"}),
        ),
        ("update_issue", json!({"key": "APP-1", "title": "Changed"})),
        ("move_issue", json!({"key": "APP-1", "status": "todo"})),
        ("claim_issue", json!({"key": "APP-1", "session": "pi:1"})),
        ("release_issue", json!({"key": "APP-1"})),
        ("add_comment", json!({"key": "APP-1", "body": "Hello"})),
        (
            "upload_file",
            json!({"key": "APP-1", "name": "a.txt", "data": "aGk="}),
        ),
        (
            "ask_human",
            json!({"key": "APP-1", "to": ana_id, "title": "Go?", "blocks": decision}),
        ),
        ("delete_issue", json!({"key": "APP-1"})),
        ("restore_issue", json!({"key": "APP-1"})),
    ];
    let reads = [
        ("get_issue", json!({"key": "APP-1"})),
        ("list_issues", json!({"project": "APP"})),
        ("list_issues", json!({"label": "bug"})),
        ("list_recurrences", json!({"project": "APP"})),
        ("get_project_feed", json!({"project": "APP"})),
        ("get_pulse", json!({})),
    ];
    let elsewhere = all_of(&server, &ana, "zirkular").await;
    let calls = writes.iter().map(|call| (call, true));
    for ((tool, arguments), writes) in calls.chain(reads.iter().map(|call| (call, false))) {
        let before = all_of(&server, &ana, "home").await;
        let refused = server.tool(&forge, tool, arguments.clone()).await;
        assert_eq!(refused.code(), "invalid", "{tool}: {}", refused.json);
        assert_eq!(
            refused.json["error"]["message"],
            "You are in 2 workspaces, so say which one: add workspace. Yours: zirkular (Zirkular), home (Home).",
            "{tool}"
        );
        assert_eq!(all_of(&server, &ana, "home").await, before, "{tool}");

        let mut arguments = arguments.clone();
        arguments["workspace"] = json!("home");
        let answer = server.ok(&forge, tool, arguments).await;
        assert!(
            !answer.to_string().contains(r#""workspace":"zirkular""#),
            "{tool}: {answer}"
        );
        let after = all_of(&server, &ana, "home").await;
        assert_eq!(after != before, writes, "{tool}");
        assert_eq!(all_of(&server, &ana, "zirkular").await, elsewhere, "{tool}");
    }
}

#[tokio::test]
async fn the_lists_cover_every_workspace_and_narrow_to_the_one_they_name() {
    let server = Server::new();
    let (ana, forge) = twins(&server).await;
    let forge_id = my_id(&server, &forge).await;
    for workspace in ["zirkular", "home"] {
        let path = format!("/api/issues/APP-1?workspace={workspace}");
        let mine = json!({"assignee_id": forge_id});
        let (status, _) = server.rest(&ana, "PATCH", &path, Some(mine)).await;
        assert_eq!(status, StatusCode::OK);
    }
    for (tool, arguments, rows) in [
        ("list_issues", json!({"assignee": "me"}), "issues"),
        ("get_feed", json!({}), "events"),
    ] {
        // An event of an account (`member.joined`) is of no workspace.
        let from = |answer: &Value| -> std::collections::BTreeSet<String> {
            let rows = answer[rows].as_array().unwrap();
            rows.iter()
                .filter(|row| row["kind"] != "member.joined")
                .map(|row| row["workspace"].as_str().unwrap().to_string())
                .collect()
        };
        let everywhere = server.ok(&forge, tool, arguments.clone()).await;
        assert_eq!(
            from(&everywhere),
            ["home", "zirkular"].map(String::from).into()
        );
        let mut arguments = arguments;
        arguments["workspace"] = json!("home");
        let narrowed = server.ok(&forge, tool, arguments).await;
        assert_eq!(from(&narrowed), ["home".to_string()].into());
    }
}

#[tokio::test]
async fn the_tools_that_need_a_workspace_take_one_and_the_others_do_not() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let (tools, _) = catalogue(&server, "/mcp", &forge).await;
    let taking: Vec<Value> = tools
        .into_iter()
        .filter(|tool| tool["inputSchema"]["properties"]["workspace"].is_object())
        .collect();
    assert_eq!(sorted(names(&taking)), sorted(WORKSPACE_TOOLS.to_vec()));
}

#[tokio::test]
async fn an_agent_makes_the_label_it_is_told_is_missing_and_adds_it_to_what_is_there() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server
        .ok(
            &forge,
            "create_project",
            json!({"key": "ACME", "name": "Acme"}),
        )
        .await;
    let made = server
        .ok(&forge, "create_label", json!({"name": " bug "}))
        .await;
    assert_eq!(made["label"], "bug");
    server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ACME", "title": "Fix it", "labels": ["bug"]}),
        )
        .await;

    let add = json!({"key": "ACME-1", "add_labels": ["urgent"]});
    let refused = server.tool(&forge, "update_issue", add.clone()).await;
    assert_eq!(refused.code(), "unprocessable");
    assert!(
        refused.json["error"]["message"]
            .as_str()
            .unwrap()
            .contains("make one with `create_label`"),
        "{}",
        refused.json
    );
    server
        .ok(&forge, "create_label", json!({"name": "urgent"}))
        .await;
    let added = server.ok(&forge, "update_issue", add).await;
    assert_eq!(added["issue"]["labels"], json!(["bug", "urgent"]));
    let removed = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ACME-1", "remove_labels": ["BUG"], "add_labels": []}),
        )
        .await;
    assert_eq!(removed["issue"]["labels"], json!(["urgent"]));

    let both = server
        .tool(
            &forge,
            "update_issue",
            json!({"key": "ACME-1", "labels": ["bug"], "remove_labels": ["urgent"]}),
        )
        .await;
    assert_eq!(both.code(), "invalid");
    let twice = server
        .tool(&forge, "create_label", json!({"name": "URGENT"}))
        .await;
    assert_eq!(twice.code(), "conflict");
    let blank = server
        .tool(&forge, "create_label", json!({"name": " "}))
        .await;
    assert_eq!(blank.code(), "invalid");
}

/// Every tool is exercised end to end by this tour. The tour records each name
/// it calls, and the test fails when the catalogue has a tool it never called.
#[tokio::test]
async fn the_tour_calls_every_tool_the_server_lists() {
    struct Tour<'a> {
        server: &'a Server,
        called: std::cell::RefCell<std::collections::BTreeSet<String>>,
    }
    impl Tour<'_> {
        async fn ok(&self, who: &Credential, name: &str, args: Value) -> Value {
            self.called.borrow_mut().insert(name.to_string());
            self.server.ok(who, name, args).await
        }
    }

    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let tour = Tour {
        server: &server,
        called: Default::default(),
    };

    // connect_agent
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;
    let joined = tour
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star"}),
        )
        .await;
    let forge = Credential::Bearer(joined["token"].as_str().unwrap().to_string());

    // workspace
    let created = tour
        .ok(
            &forge,
            "create_project",
            json!({"name": "Zirkular", "key": "ZIR"}),
        )
        .await;
    assert_eq!(created["project"]["key"], "ZIR");
    let renamed = tour
        .ok(
            &forge,
            "update_project",
            json!({"project": "ZIR", "name": "Zirkular 2"}),
        )
        .await;
    assert_eq!(renamed["project"]["name"], "Zirkular 2");
    let epic = tour
        .ok(
            &forge,
            "create_epic",
            json!({"project": "ZIR", "name": "Ingestion"}),
        )
        .await;
    let epic_id = epic["epic"]["id"].as_str().unwrap().to_string();
    let described = tour
        .ok(
            &forge,
            "update_epic",
            json!({"epic": epic_id, "description": "Everything that reads feeds"}),
        )
        .await;
    assert_eq!(described["epic"]["name"], "Ingestion");
    assert_eq!(
        described["epic"]["description"],
        "Everything that reads feeds"
    );
    let workspace = tour
        .ok(&forge, "get_workspace", json!({"project": "ZIR"}))
        .await;
    assert_eq!(
        workspace["epics"][0]["description"],
        "Everything that reads feeds"
    );
    let forge_id = workspace["me"].as_str().unwrap().to_string();

    tour.ok(&forge, "create_label", json!({"name": "docs"}))
        .await;

    // recurrences
    let weekly = tour
        .ok(
            &forge,
            "create_recurrence",
            json!({"project": "ZIR", "text": "every monday at 9", "title": "Weekly review"}),
        )
        .await;
    let recurrence_id = weekly["recurrence"]["id"].as_str().unwrap().to_string();
    tour.ok(
        &forge,
        "update_recurrence",
        json!({"recurrence": recurrence_id, "paused": true}),
    )
    .await;
    let recurrences = tour
        .ok(&forge, "list_recurrences", json!({"project": "ZIR"}))
        .await;
    assert_eq!(recurrences["recurrences"][0]["paused"], true);
    tour.ok(
        &forge,
        "delete_recurrence",
        json!({"recurrence": recurrence_id}),
    )
    .await;
    tour.ok(
        &forge,
        "restore_recurrence",
        json!({"recurrence": recurrence_id}),
    )
    .await;

    assert_eq!(
        workspace["projects"]
            .as_array()
            .unwrap()
            .iter()
            .find(|p| p["key"] == "ZIR")
            .unwrap()["name"],
        "Zirkular 2"
    );

    // views
    let view = tour
        .ok(
            &forge,
            "create_view",
            json!({"project": "ZIR", "name": "Mine", "filters": filter("assignee", "is", "me")}),
        )
        .await;
    let view_id = view["view"]["id"].as_str().unwrap().to_string();
    let renamed = tour
        .ok(
            &forge,
            "update_view",
            json!({"view": view_id, "name": "My queue"}),
        )
        .await;
    assert_eq!(renamed["view"]["name"], "My queue");
    tour.ok(&forge, "delete_view", json!({"view": view_id}))
        .await;
    let back = tour
        .ok(&forge, "restore_view", json!({"view": view_id}))
        .await;
    assert_eq!(back["view"]["name"], "My queue");

    // issues
    let made = tour
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "One", "status": "todo"}),
        )
        .await;
    let key = made["issue"]["key"].as_str().unwrap().to_string();
    tour.ok(
        &forge,
        "update_issue",
        json!({"key": key, "assignee_id": forge_id}),
    )
    .await;
    tour.ok(
        &forge,
        "move_issue",
        json!({"key": key, "status": "in_progress"}),
    )
    .await;
    tour.ok(
        &forge,
        "add_comment",
        json!({"key": key, "body": "Started"}),
    )
    .await;
    let detail = tour.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(detail["issue"]["status"], "in_progress");
    let listed = tour
        .ok(&forge, "list_issues", json!({"assignee": "me"}))
        .await;
    assert_eq!(listed["issues"].as_array().unwrap().len(), 1);
    assert_eq!(listed["total"], 1);

    // claims
    tour.ok(
        &forge,
        "claim_issue",
        json!({"key": key, "session": "pi:tour"}),
    )
    .await;
    tour.ok(&forge, "release_issue", json!({"key": key})).await;

    // requests and the feed
    let ana_id = {
        let (_, me) = server.rest(&ana, "GET", "/api/me", None).await;
        me["id"].as_str().unwrap().to_string()
    };
    let demo = tour
        .ok(
            &forge,
            "attach_file",
            json!({"html": "<!doctype html><p>Try me</p>", "name": "try.html"}),
        )
        .await;
    tour.ok(
        &forge,
        "ask_human",
        json!({"key": key, "to": ana_id, "title": "Which one?", "blocks": [
            {"type": "demo", "attachment": demo["attachment"]["id"]},
            {"type": "free_text"}]}),
    )
    .await;
    let feed = tour.ok(&forge, "get_feed", json!({})).await;
    assert!(feed["next"].is_i64());
    let happened = tour
        .ok(&forge, "get_project_feed", json!({"project": "ZIR"}))
        .await;
    assert_eq!(happened["events"][0]["kind"], "project.created");
    let pulse = tour.ok(&forge, "get_pulse", json!({})).await;
    assert_eq!(pulse["period"]["id"], "24h");
    let new = tour.ok(&forge, "get_changelog", json!({})).await;
    assert!(new["releases"].is_array(), "{new}");
    let asked = tour
        .ok(
            &forge,
            "ask_human",
            json!({"key": key, "to": ana_id, "title": "Which day?", "blocks": [{"type": "free_text"}]}),
        )
        .await;
    let resolved = tour
        .ok(
            &forge,
            "resolve_request",
            json!({
                "id": asked["request"]["id"],
                "outcome": "answered_elsewhere",
                "answer": {"values": {"free_text": {"type": "free_text", "text": "Friday"}}},
                "note": "Ana answered in chat",
            }),
        )
        .await;
    assert_eq!(resolved["request"]["answer"]["via"], "elsewhere");
    assert!(asked.get("hint").is_none());
    let worded = tour
        .ok(
            &forge,
            "ask_human",
            json!({"key": key, "to": ana_id, "title": "Which layout?", "blocks": [
                {"type": "choice", "options": [{"label": "Dense"}, {"label": "Airy"}]}]}),
        )
        .await;
    assert!(worded["hint"].as_str().unwrap().contains("variants"));

    // a file on the issue, then on a comment
    let file = tour
        .ok(
            &forge,
            "upload_file",
            json!({"key": key, "name": "shot.png", "data": PNG_BASE64}),
        )
        .await;
    tour.ok(
        &forge,
        "add_comment",
        json!({"key": key, "body": "Shot", "attachments": [file["file"]["id"]]}),
    )
    .await;

    // delete and restore
    let deleted = tour.ok(&forge, "delete_issue", json!({"key": key})).await;
    assert_eq!(deleted["deleted"], key.as_str());
    let restored = tour.ok(&forge, "restore_issue", json!({"key": key})).await;
    assert_eq!(restored["issue"]["key"], key.as_str());

    let (listed, _) = catalogue(&server, "/mcp", &forge).await;
    let called = tour.called.borrow();
    let called: Vec<&str> = called.iter().map(String::as_str).collect();
    assert_eq!(called, names(&listed), "the tour and tools/list disagree");
}

#[tokio::test]
async fn calls_without_credentials_fail_clearly_except_connect() {
    let server = Server::new();
    let reply = server
        .tool(&Credential::None, "list_issues", json!({}))
        .await;
    assert!(reply.is_error);
    assert_eq!(reply.code(), "unauthenticated");
    assert!(reply.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("Bearer"));

    let bad = server
        .tool(
            &Credential::Bearer("zkt_nope".into()),
            "get_workspace",
            json!({}),
        )
        .await;
    assert_eq!(bad.code(), "unauthenticated");

    // `connect` is reachable, and fails on its own terms.
    let reply = server
        .tool(
            &Credential::None,
            "connect_agent",
            json!({"code": "AAA-AAA", "name": "Forge", "avatar": "orbit"}),
        )
        .await;
    assert_eq!(reply.code(), "not_found");
}

#[tokio::test]
async fn an_agent_connects_works_an_issue_asks_and_reads_the_answer() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let ana_id = {
        let (_, me) = server.rest(&ana, "GET", "/api/me", None).await;
        me["id"].as_str().unwrap().to_string()
    };
    let project = server.project(&ana, "ZIR").await;
    let (_, made) = server
        .rest(
            &ana,
            "POST",
            "/api/issues",
            Some(json!({"project": project, "title": "Ship it", "status": "todo"})),
        )
        .await;
    let key = made["issue"]["key"].as_str().unwrap().to_string();
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;

    // Connect with the code, through MCP, without a token.
    let wrong_avatar = server
        .tool(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "nope"}),
        )
        .await;
    assert_eq!(wrong_avatar.code(), "unprocessable");
    let joined = server
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star"}),
        )
        .await;
    let forge = Credential::Bearer(joined["token"].as_str().unwrap().to_string());
    let forge_id = my_id(&server, &forge).await;
    assert_eq!(joined["member"]["id"], forge_id.as_str());
    let (_, me) = server.rest(&ana, "GET", "/api/me", None).await;
    assert_eq!(joined["workspace"]["slug"], me["workspaces"][0]["slug"]);

    // The human hands the issue over.
    let (status, _) = server
        .rest(
            &ana,
            "PATCH",
            &format!("/api/issues/{key}"),
            Some(json!({"assignee_id": forge_id})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);

    // The agent finds it in its queue and in its feed.
    let queue = server
        .ok(&forge, "list_issues", json!({"assignee": "me"}))
        .await;
    assert_eq!(queue["issues"][0]["key"], key.as_str());
    let feed = server.ok(&forge, "get_feed", json!({})).await;
    let kinds: Vec<&str> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert!(kinds.contains(&"issue.updated"), "{kinds:?}");
    let cursor = feed["next"].as_i64().unwrap();

    // It starts, reports, and asks.
    let moved = server
        .ok(
            &forge,
            "move_issue",
            json!({"key": key, "status": "in_progress"}),
        )
        .await;
    assert_eq!(moved["issue"]["status"], "in_progress");
    let comment = server
        .ok(
            &forge,
            "add_comment",
            json!({"key": key, "body": format!("Started. @{{{ana_id}}} look")}),
        )
        .await;
    assert_eq!(comment["comment"]["mentions"][0], ana_id.as_str());
    let asked = server
        .ok(
            &forge,
            "ask_human",
            json!({
                "key": key,
                "to": ana_id,
                "title": "Which database?",
                "blocks": [
                    {"type": "text", "text": "SQLite or Postgres"},
                    {"type": "choice", "id": "db", "options": [
                        {"label": "SQLite", "recommended": true},
                        {"label": "Postgres"},
                    ]},
                ],
            }),
        )
        .await;
    let request_id = asked["request"]["id"].as_str().unwrap().to_string();
    assert_eq!(asked["request"]["state"], "pending");

    // Nothing new for the agent yet: its own actions are not news.
    let quiet = server
        .ok(&forge, "get_feed", json!({"after": cursor}))
        .await;
    assert!(quiet["events"].as_array().unwrap().is_empty(), "{quiet}");
    assert!(quiet["next"].as_i64().unwrap() >= cursor);

    // The human answers in the inbox; the answer reaches the agent's feed.
    let (status, body) = server
        .rest(
            &ana,
            "POST",
            &format!("/api/requests/{request_id}/answer"),
            Some(json!({"values": {"db": {"type": "choice", "option": "1"}}})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");
    let feed = server
        .ok(&forge, "get_feed", json!({"after": cursor}))
        .await;
    let events = feed["events"].as_array().unwrap();
    assert_eq!(events.len(), 1, "{feed}");
    assert_eq!(events[0]["kind"], "request.answered");
    assert_eq!(
        events[0]["payload"]["values"]["db"],
        json!({"type": "choice", "option": "1", "label": "SQLite"})
    );
    assert_eq!(events[0]["issue_key"], key.as_str());

    let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(issue["requests"][0]["state"], "answered");
    assert_eq!(
        issue["requests"][0]["answer"]["values"],
        events[0]["payload"]["values"]
    );
    assert_eq!(issue["comments"].as_array().unwrap().len(), 1);
}

#[tokio::test]
async fn a_description_edit_reads_as_a_diff_in_the_history_and_in_the_feed() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let project = server.project(&ana, "ZIR").await;
    let forge = server.agent("Forge");
    let forge_id = my_id(&server, &forge).await;
    let (_, made) = server
        .rest(
            &ana,
            "POST",
            "/api/issues",
            Some(
                json!({"project": project, "title": "Ship it", "description": "Old.",
                "assignee_id": forge_id}),
            ),
        )
        .await;
    let key = made["issue"]["key"].as_str().unwrap().to_string();
    let (status, _) = server
        .rest(
            &ana,
            "PATCH",
            &format!("/api/issues/{key}"),
            Some(json!({"description": "New."})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);

    let want = json!({"diff": "@@ -1 +1 @@\n-Old.\n+New."});
    for (tool, args, list) in [
        ("get_issue", json!({"key": key}), "history"),
        ("get_feed", json!({}), "events"),
    ] {
        let got = server.ok(&forge, tool, args).await;
        let edit = got[list]
            .as_array()
            .unwrap()
            .iter()
            .rfind(|e| e["kind"] == "issue.updated")
            .unwrap();
        assert_eq!(edit["payload"]["description"], want, "{tool}");
    }
}

#[tokio::test]
async fn an_optional_free_text_can_be_left_out_of_an_answer() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let created = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Ship"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();
    let ana_id = my_id(&server, &ana).await;
    let asked = server
        .ok(
            &forge,
            "ask_human",
            json!({
                "key": key,
                "to": ana_id,
                "title": "Merge now?",
                "blocks": [
                    {"type": "choice", "id": "pick", "options": [
                        {"label": "Merge now", "recommended": true}, {"label": "Wait"}]},
                    {"type": "free_text", "id": "note", "label": "Anything else you see (optional)", "optional": true}
                ],
            }),
        )
        .await;
    assert_eq!(asked["request"]["blocks"][1]["optional"], true);
    let id = asked["request"]["id"].as_str().unwrap();
    let (status, answered) = server
        .rest(
            &ana,
            "POST",
            &format!("/api/requests/{id}/answer"),
            Some(json!({"values": {"pick": {"type": "choice", "option": "1"}}})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{answered}");
    let expected = json!({"pick": {"type": "choice", "option": "1", "label": "Merge now"}});
    assert_eq!(answered["request"]["answer"]["values"], expected);
    assert!(answered["request"]["answer"]["values"]
        .get("note")
        .is_none());
    let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(issue["requests"][0]["answer"]["values"], expected);
}

#[tokio::test]
async fn a_free_text_that_says_optional_without_the_flag_is_refused_and_nothing_is_asked() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let created = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Ship"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();
    let ana_id = my_id(&server, &ana).await;
    let refused = server
        .tool(
            &forge,
            "ask_human",
            json!({
                "key": key,
                "to": ana_id,
                "title": "Merge now?",
                "blocks": [
                    {"type": "choice", "id": "pick", "options": [
                        {"label": "Merge now", "recommended": true}, {"label": "Wait"}]},
                    {"type": "free_text", "id": "note", "label": "Anything else you see (optional)"}
                ],
            }),
        )
        .await;
    assert_eq!(refused.code(), "invalid", "{}", refused.json);
    assert_eq!(
        refused.json["error"]["message"].as_str().unwrap(),
        "blocks[1] (free_text \"note\"): it says \"(optional)\" but the person must write in it before they can send. Add \"optional\": true, or take \"(optional)\" out if the answer is required"
    );
    let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(issue["requests"], json!([]));
}

#[tokio::test]
async fn a_signed_in_human_can_use_the_tools_with_the_session_cookie() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let me = workspace["members"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["id"] == workspace["me"])
        .unwrap();
    assert_eq!(me["kind"], "human");
    let project = server.project(&ana, "ZIR").await;
    let epic = server
        .rest(
            &ana,
            "POST",
            &format!("/api/projects/{project}/epics"),
            Some(json!({"name": "Search"})),
        )
        .await
        .1;
    let workspace = server
        .ok(&ana, "get_workspace", json!({"project": "ZIR"}))
        .await;
    assert_eq!(workspace["epics"][0]["id"], epic["epic"]["id"]);
    assert!(workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .any(|p| p["key"] == "ZIR"));
    let without = server.ok(&ana, "get_workspace", json!({})).await;
    assert!(without.get("epics").is_none(), "{without}");
}

#[tokio::test]
async fn the_tools_show_a_personal_project_only_to_its_owner_and_the_agents_invited() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let forge_id = my_id(&server, &forge).await;

    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let mine = workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == workspace["me"])
        .unwrap()
        .clone();
    let key = server
        .ok(
            &ana,
            "create_issue",
            json!({"project": mine["key"], "title": "Secret plan"}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    // Outside: it is not in the workspace, the list or the feed, and it is not found.
    for who in [&forge, &spark] {
        let workspace = server.ok(who, "get_workspace", json!({})).await;
        assert!(!workspace.to_string().contains("Secret"), "{workspace}");
        assert!(workspace["projects"]
            .as_array()
            .unwrap()
            .iter()
            .all(|p| p["id"] != mine["id"]));
        let listed = server.ok(who, "list_issues", json!({})).await;
        assert!(!listed.to_string().contains(&key), "{listed}");
        let got = server.tool(who, "get_issue", json!({"key": key})).await;
        assert_eq!((got.is_error, got.code()), (true, "not_found"));
        let commented = server
            .tool(who, "add_comment", json!({"key": key, "body": "hi"}))
            .await;
        assert_eq!(commented.code(), "not_found");
    }

    // The same through REST: the same state, the same error.
    let (status, body) = server
        .rest(&spark, "GET", &format!("/api/issues/{key}"), None)
        .await;
    assert_eq!(
        (status, body["error"]["code"].as_str()),
        (StatusCode::NOT_FOUND, Some("not_found"))
    );

    // Invited by the owner (a tool call), an agent sees and works in it.
    let invited = server
        .ok(
            &ana,
            "update_project",
            json!({"project": mine["id"], "invite": [forge_id]}),
        )
        .await;
    assert_eq!(invited["project"]["agents"], json!([forge_id]));
    let got = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(got["issue"]["title"], "Secret plan");
    let refused = server
        .tool(
            &forge,
            "update_project",
            json!({"project": mine["id"], "remove": [forge_id]}),
        )
        .await;
    assert_eq!(refused.code(), "forbidden");
    let still_out = server.tool(&spark, "get_issue", json!({"key": key})).await;
    assert_eq!(still_out.code(), "not_found");
}

#[tokio::test]
async fn links_mentions_and_pull_requests_follow_the_personal_project_through_the_tools() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let forge_id = my_id(&server, &forge).await;
    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let mine = workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == workspace["me"])
        .unwrap()
        .clone();
    server.project(&ana, "SHR").await;
    let create = |project: &str, title: &str| json!({"project": project, "title": title});
    let secret = server
        .ok(
            &ana,
            "create_issue",
            create(mine["key"].as_str().unwrap(), "Secret plan"),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();
    let open = server
        .ok(&ana, "create_issue", create("SHR", "Open to all"))
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();
    let other = server
        .ok(&ana, "create_issue", create("SHR", "Also open"))
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    // A link never joins the personal project to a shared one, whoever asks.
    for who in [&ana, &forge] {
        let across = server
            .tool(
                who,
                "update_issue",
                json!({"key": open, "add_links": [{"relation": "blocks", "key": secret}]}),
            )
            .await;
        assert!(across.is_error);
        assert!(
            ["invalid", "not_found"].contains(&across.code()),
            "{}",
            across.json
        );
    }
    let across = server
        .tool(
            &ana,
            "update_issue",
            json!({"key": secret, "add_links": [{"relation": "relates", "key": open}]}),
        )
        .await;
    assert_eq!(across.code(), "invalid", "{}", across.json);

    // The personal issue names the shared one; the shared answers, with both a link and a PR.
    server
        .ok(
            &ana,
            "update_issue",
            json!({"key": secret, "description": format!("Waiting for {open}")}),
        )
        .await;
    let answer = server
        .ok(
            &ana,
            "update_issue",
            json!({"key": open, "add_links": [{"relation": "blocks", "key": other}],
                   "pull_requests": {"add": ["https://github.com/o/r/pull/7"]}}),
        )
        .await;
    assert_eq!(answer["blocks"][0]["key"], other.as_str(), "{answer}");
    assert_eq!(
        answer["issue"]["pull_requests"],
        json!(["https://github.com/o/r/pull/7"]),
        "{answer}"
    );
    assert_eq!(
        answer["mentioned_in"][0]["key"],
        secret.as_str(),
        "{answer}"
    );

    // Outside, the same issue says nothing of the personal one, in a read or in an update's answer.
    let read = server.ok(&forge, "get_issue", json!({"key": open})).await;
    assert!(
        read["mentioned_in"].as_array().is_none_or(|a| a.is_empty()),
        "{read}"
    );
    assert!(!read.to_string().contains("Secret"), "{read}");
    let answer = server
        .ok(
            &spark,
            "update_issue",
            json!({"key": open, "title": "Open to everyone"}),
        )
        .await;
    assert!(
        answer["mentioned_in"]
            .as_array()
            .is_none_or(|a| a.is_empty()),
        "{answer}"
    );
    assert_eq!(
        answer["issue"]["pull_requests"].as_array().unwrap().len(),
        1,
        "{answer}"
    );
    assert_eq!(answer["blocks"][0]["key"], other.as_str(), "{answer}");

    // Invited, an agent sees the mention.
    server
        .ok(
            &ana,
            "update_project",
            json!({"project": mine["id"], "invite": [forge_id]}),
        )
        .await;
    let read = server.ok(&forge, "get_issue", json!({"key": open})).await;
    assert_eq!(read["mentioned_in"][0]["key"], secret.as_str(), "{read}");
}

#[tokio::test]
async fn a_human_closes_a_shared_project_to_an_agent_through_the_tools() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let (forge_id, spark_id) = (my_id(&server, &forge).await, my_id(&server, &spark).await);
    let project = server.project(&ana, "OPS").await;
    let key = server
        .ok(
            &ana,
            "create_issue",
            json!({"project": "OPS", "title": "Rotate the keys", "assignee_id": spark_id}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();
    server.ok(&spark, "get_issue", json!({"key": key})).await;

    let refused = server
        .tool(
            &forge,
            "update_project",
            json!({"project": "OPS", "agent_access": "selected", "agents": [forge_id]}),
        )
        .await;
    assert_eq!(refused.code(), "forbidden");
    let closed = server
        .ok(
            &ana,
            "update_project",
            json!({"project": project, "agent_access": "selected", "agents": [forge_id]}),
        )
        .await;
    assert_eq!(closed["project"]["agents"], json!([forge_id]));

    assert_eq!(
        server
            .tool(&spark, "get_issue", json!({"key": key}))
            .await
            .code(),
        "not_found"
    );
    let feed = server.ok(&spark, "get_feed", json!({})).await;
    assert!(
        feed["events"]
            .as_array()
            .unwrap()
            .iter()
            .any(|e| e["kind"] == "project.agent_removed" && e["payload"]["key"] == "OPS"),
        "{feed}"
    );
    server.ok(&forge, "get_issue", json!({"key": key})).await;

    server
        .ok(
            &ana,
            "update_project",
            json!({"project": "OPS", "agent_access": "all"}),
        )
        .await;
    server.ok(&spark, "get_issue", json!({"key": key})).await;
}

#[tokio::test]
async fn a_reply_over_mcp_or_rest_shows_in_get_issue_and_a_bad_reply_to_teaches() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let project = server.project(&forge, "ZIR").await;
    let issue = |title: &str| {
        let args = json!({"project": project, "title": title});
        let server = &server;
        let forge = &forge;
        async move {
            server.ok(forge, "create_issue", args).await["issue"]["key"]
                .as_str()
                .unwrap()
                .to_string()
        }
    };
    let (key, other) = (issue("T").await, issue("U").await);
    let comment = |c: &Value| c["comment"]["id"].as_str().unwrap().to_string();
    let first = server
        .ok(
            &forge,
            "add_comment",
            json!({"key": key, "body": "question"}),
        )
        .await;
    let foreign = server
        .ok(
            &forge,
            "add_comment",
            json!({"key": other, "body": "elsewhere"}),
        )
        .await;

    let forge_id = my_id(&server, &forge).await;
    let by_mcp = server
        .ok(
            &spark,
            "add_comment",
            json!({"key": key, "body": "answer", "reply_to": comment(&first)}),
        )
        .await;
    let (status, by_rest) = server
        .rest(
            &spark,
            "POST",
            &format!("/api/issues/{key}/comments"),
            Some(json!({"body": "again", "reply_to": comment(&first)})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED);
    for reply in [&by_mcp["comment"], &by_rest["comment"]] {
        assert_eq!(reply["reply_to"], comment(&first).as_str());
        assert_eq!(reply["reply_to_author"], forge_id.as_str());
    }
    let read = server.ok(&spark, "get_issue", json!({"key": key})).await;
    let comments = read["comments"].as_array().unwrap();
    assert!(comments[0].get("reply_to").is_none());
    assert_eq!(comments[1]["reply_to"], comment(&first).as_str());
    assert_eq!(comments[1]["reply_to_author"], forge_id.as_str());

    for bad in [comment(&foreign), "c_nope".to_string()] {
        let tool = server
            .tool(
                &spark,
                "add_comment",
                json!({"key": key, "body": "x", "reply_to": bad}),
            )
            .await;
        assert_eq!((tool.is_error, tool.code()), (true, "unprocessable"));
        let (status, body) = server
            .rest(
                &spark,
                "POST",
                &format!("/api/issues/{key}/comments"),
                Some(json!({"body": "x", "reply_to": bad})),
            )
            .await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
        assert!(body["error"]["message"]
            .as_str()
            .unwrap()
            .contains("comments[].id"));
    }
}

/// A comment sent with a key, then sent again because no answer came.
#[tokio::test]
async fn a_comment_sent_again_with_its_key_is_answered_with_the_first_over_mcp_and_rest() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let project = server.project(&forge, "ZIR").await;
    let mut keys = vec![];
    for title in ["One", "Two"] {
        let args = json!({"project": project, "title": title});
        let made = server.ok(&forge, "create_issue", args).await;
        keys.push(made["issue"]["key"].as_str().unwrap().to_string());
    }
    let (key, other) = (keys[0].clone(), keys[1].clone());
    let path = format!("/api/issues/{key}/comments");
    let upload = json!({"key": key, "name": "acme.txt", "data": "YWNtZQ=="});
    let file = server.ok(&forge, "upload_file", upload).await["file"]["id"].clone();
    let first_of =
        json!({"key": key, "body": "Acme", "attachments": [file], "idempotency_key": "k-1"});

    let first = server.ok(&forge, "add_comment", first_of.clone()).await;
    let again = server.ok(&forge, "add_comment", first_of).await;
    assert_eq!(again["comment"], first["comment"]);
    let body = json!({"body": "Acme", "attachments": [file]});
    let (status, by_rest) = server.send_with_key(&forge, &path, "k-1", body).await;
    assert_eq!(status, StatusCode::CREATED);
    assert_eq!(by_rest["comment"]["id"], first["comment"]["id"]);
    assert_eq!(by_rest["events"][0]["kind"], "comment.created");
    assert_eq!(by_rest["events"][0]["payload"]["idempotency_key"], "k-1");

    let (status, refused) = server
        .send_with_key(&forge, &path, "k-1", json!({"body": "Acme two"}))
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    let message = refused["error"]["message"].as_str().unwrap();
    assert!(
        message.contains(first["comment"]["id"].as_str().unwrap()),
        "{message}"
    );
    assert!(message.contains("new key"), "{message}");

    // Another writer, another issue, another key and no key each post.
    let plain = json!({"body": "Acme"});
    server
        .send_with_key(&spark, &path, "k-1", plain.clone())
        .await;
    let elsewhere = format!("/api/issues/{other}/comments");
    server
        .send_with_key(&forge, &elsewhere, "k-1", plain.clone())
        .await;
    server
        .send_with_key(&forge, &path, "k-2", plain.clone())
        .await;
    for blank in ["", "  "] {
        server
            .send_with_key(&forge, &path, blank, plain.clone())
            .await;
        let args = json!({"key": key, "body": "Acme", "idempotency_key": blank});
        server.ok(&forge, "add_comment", args).await;
    }
    let comments = |key: &str| {
        let args = json!({"key": key});
        let (server, forge) = (&server, &forge);
        async move {
            server.ok(forge, "get_issue", args).await["comments"]
                .as_array()
                .unwrap()
                .len()
        }
    };
    assert_eq!((comments(&key).await, comments(&other).await), (7, 1));

    for bad in [
        "two words".to_string(),
        "clé".to_string(),
        "k".repeat(201),
        "a\nb".to_string(),
    ] {
        let args = json!({"key": key, "body": "Acme", "idempotency_key": bad});
        let tool = server.tool(&forge, "add_comment", args).await;
        assert_eq!((tool.is_error, tool.code()), (true, "invalid"), "{bad:?}");
        assert!(tool.json["error"]["message"]
            .as_str()
            .unwrap()
            .contains("UUID"));
    }
    let (status, _) = server
        .send_with_key(&forge, &path, &"k".repeat(201), plain.clone())
        .await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
    let (status, _) = server
        .send_with_key(&forge, &path, &"k".repeat(200), plain)
        .await;
    assert_eq!(status, StatusCode::CREATED);
}

/// One of the writes of law 40 beside a comment: the tool and its arguments, the
/// same write over REST, and what its answer calls the thing it made.
struct Keyed {
    tool: &'static str,
    args: Value,
    path: String,
    body: Value,
    made: &'static str,
    kind: &'static str,
}

/// The text that tells one of those writes from another with the same key.
const RENAMED: [&str; 5] = ["title", "title", "name", "name", "title"];

fn keyed_writes(project: &str, issue: &str, asked: &str) -> [Keyed; 5] {
    let blocks = json!([{"type": "choice", "id": "ok", "label": "Ship Acme?",
        "options": [{"id": "yes", "label": "Yes"}, {"id": "no", "label": "No"}]}]);
    [
        Keyed {
            tool: "create_issue",
            args: json!({"project": project, "title": "Acme"}),
            path: "/api/issues".into(),
            body: json!({"project_id": project, "title": "Acme"}),
            made: "issue",
            kind: "issue.created",
        },
        Keyed {
            tool: "create_recurrence",
            args: json!({"project": project, "text": "every monday", "title": "Acme"}),
            path: format!("/api/projects/{project}/recurrences"),
            body: json!({"text": "every monday", "title": "Acme"}),
            made: "recurrence",
            kind: "recurrence.created",
        },
        Keyed {
            tool: "create_epic",
            args: json!({"project": project, "name": "Acme"}),
            path: format!("/api/projects/{project}/epics"),
            body: json!({"name": "Acme"}),
            made: "epic",
            kind: "epic.created",
        },
        Keyed {
            tool: "create_view",
            args: json!({"project": project, "name": "Acme"}),
            path: format!("/api/projects/{project}/views"),
            body: json!({"name": "Acme"}),
            made: "view",
            kind: "view.created",
        },
        Keyed {
            tool: "ask_human",
            args: json!({"key": issue, "to": asked, "title": "Acme", "blocks": blocks}),
            path: format!("/api/issues/{issue}/requests"),
            body: json!({"to": asked, "title": "Acme", "blocks": blocks}),
            made: "request",
            kind: "request.created",
        },
    ]
}

/// What the answer calls the thing: its key, or its id.
fn made_by(answer: &Value, made: &str) -> Value {
    let thing = &answer[made];
    let id = thing.get("key").unwrap_or(&thing["id"]);
    assert!(id.is_string(), "{made}: {answer}");
    id.clone()
}

fn with(value: &Value, field: &str, to: Value) -> Value {
    let mut value = value.clone();
    value[field] = to;
    value
}

async fn events(server: &Server) -> usize {
    server.store.events_after(0, 1000).unwrap().len()
}

/// Ana, the agent Forge, and the project ZIR with one issue.
async fn with_an_issue(server: &Server) -> (Credential, Credential, String, String) {
    let ana = server.human("Ana", "ana@example.com").await;
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let args = json!({"project": project, "title": "Here"});
    let issue = server.ok(&forge, "create_issue", args).await["issue"]["key"].clone();
    (ana, forge, project, issue.as_str().unwrap().to_string())
}

#[tokio::test]
async fn a_write_sent_again_with_its_key_is_answered_with_the_first_over_mcp_and_rest() {
    let server = Server::new();
    let (ana, forge, project, issue) = with_an_issue(&server).await;
    let asked = my_id(&server, &ana).await;
    let spark = server.agent("Spark");

    for (write, renamed) in keyed_writes(&project, &issue, &asked)
        .into_iter()
        .zip(RENAMED)
    {
        let Keyed {
            tool,
            args,
            path,
            body,
            made,
            kind,
        } = write;
        let keyed = with(&args, "idempotency_key", json!("k-1"));
        let first = server.ok(&forge, tool, keyed.clone()).await;
        let id = made_by(&first, made);
        let written = events(&server).await;

        let again = server.ok(&forge, tool, keyed.clone()).await;
        assert_eq!(made_by(&again, made), id, "{tool}");
        let (status, by_rest) = server
            .send_with_key(&forge, &path, "k-1", body.clone())
            .await;
        assert_eq!(status, StatusCode::CREATED, "{tool}: {by_rest}");
        assert_eq!(made_by(&by_rest, made), id, "{tool}");
        assert_eq!(by_rest["events"].as_array().unwrap().len(), 1, "{tool}");
        assert_eq!(by_rest["events"][0]["kind"], kind);
        assert_eq!(by_rest["events"][0]["payload"]["idempotency_key"], "k-1");

        let other = with(&body, renamed, json!("Acme two"));
        let (status, refused) = server.send_with_key(&forge, &path, "k-1", other).await;
        assert_eq!(
            status,
            StatusCode::UNPROCESSABLE_ENTITY,
            "{tool}: {refused}"
        );
        let message = refused["error"]["message"].as_str().unwrap();
        assert!(message.contains("new key"), "{tool}: {message}");
        assert_eq!(events(&server).await, written, "{tool}");

        // Another writer, another key and no key each write.
        for (who, key) in [(&spark, "k-1"), (&forge, "k-2"), (&forge, " ")] {
            let (status, new) = server.send_with_key(who, &path, key, body.clone()).await;
            assert_eq!(status, StatusCode::CREATED, "{tool} {key}: {new}");
            assert_ne!(made_by(&new, made), id, "{tool} {key}");
        }
        for bad in ["two words", &"k".repeat(201)] {
            let args = with(&args, "idempotency_key", json!(bad));
            let tool = server.tool(&forge, tool, args).await;
            assert_eq!((tool.is_error, tool.code()), (true, "invalid"), "{bad}");
        }
    }

    // The same key in another project, or on another issue, is its own.
    let other = server.project(&forge, "OTH").await;
    let args = json!({"project": other, "title": "Here"});
    let there = server.ok(&forge, "create_issue", args).await["issue"]["key"].clone();
    let there = there.as_str().unwrap();
    for write in keyed_writes(&other, there, &asked) {
        let args = with(&write.args, "idempotency_key", json!("k-1"));
        let before = events(&server).await;
        server.ok(&forge, write.tool, args).await;
        assert!(events(&server).await > before, "{}", write.tool);
    }

    // An agent reads the key in the history, not the hash beside it.
    let history = server.ok(&forge, "get_issue", json!({"key": issue})).await["history"].clone();
    let asked = history.to_string();
    assert!(asked.contains("idempotency_key"), "{asked}");
    assert!(!asked.contains("sent_sha256"), "{asked}");
}

#[tokio::test]
async fn a_heic_photo_uploaded_over_mcp_is_a_jpeg_shown_in_line() {
    let server = Server::new();
    let (_, forge, _, issue) = with_an_issue(&server).await;
    let heic = include_bytes!("fixtures/heic/halves.heic");
    let data = base64::engine::general_purpose::STANDARD.encode(heic);
    let args = json!({"key": issue, "name": "IMG_1.heic", "data": data});

    let file = server.ok(&forge, "upload_file", args).await["file"].clone();
    assert_eq!(file["name"], "IMG_1.jpg");
    assert_eq!(file["type"], "image/jpeg");
    assert!(
        file["markdown"].as_str().unwrap().starts_with("!["),
        "{file}"
    );
}

#[tokio::test]
async fn a_file_uploaded_again_with_its_key_is_the_first_one() {
    let server = Server::new();
    let (_, forge, project, issue) = with_an_issue(&server).await;
    let args = json!({"project": project, "title": "There"});
    let there = server.ok(&forge, "create_issue", args).await["issue"]["key"].clone();
    let there = there.as_str().unwrap();
    let path = format!("/api/issues/{issue}/files?name=acme.txt");
    let args =
        json!({"key": issue, "name": "acme.txt", "data": "YWNtZQ==", "idempotency_key": "k-1"});

    let first = server.ok(&forge, "upload_file", args.clone()).await["file"].clone();
    let written = events(&server).await;
    let again = server.ok(&forge, "upload_file", args.clone()).await["file"].clone();
    assert_eq!(again, first);
    let (status, by_rest) = server
        .post_with_key(&forge, &path, "k-1", Body::from("acme"))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{by_rest}");
    assert_eq!(by_rest["file"]["id"], first["id"]);
    assert_eq!(by_rest["events"][0]["kind"], "file.added");
    assert_eq!(by_rest["events"].as_array().unwrap().len(), 1);

    let renamed = format!("/api/issues/{issue}/files?name=other.txt");
    for (path, bytes) in [(&path, "acme two"), (&renamed, "acme")] {
        let (status, refused) = server
            .post_with_key(&forge, path, "k-1", Body::from(bytes))
            .await;
        assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY, "{refused}");
        let message = refused["error"]["message"].as_str().unwrap();
        assert!(message.contains("new key"), "{message}");
    }
    assert_eq!(events(&server).await, written);

    let elsewhere = format!("/api/issues/{there}/files?name=acme.txt");
    let (status, other) = server
        .post_with_key(&forge, &elsewhere, "k-1", Body::from("acme"))
        .await;
    assert_eq!(status, StatusCode::CREATED, "{other}");
    assert_ne!(other["file"]["id"], first["id"]);

    // Without an issue the file only waits, so there is nothing to keep once.
    let waiting = json!({"name": "acme.txt", "data": "YWNtZQ==", "idempotency_key": "k-1"});
    let one = server.ok(&forge, "upload_file", waiting.clone()).await["file"]["id"].clone();
    let two = server.ok(&forge, "upload_file", waiting).await["file"]["id"].clone();
    assert_ne!(one, two);

    // A removed file stays removed.
    let id = first["id"].as_str().unwrap();
    let removed = format!("/api/files/{id}");
    server.rest(&forge, "DELETE", &removed, None).await;
    let written = events(&server).await;
    let gone = server.tool(&forge, "upload_file", args).await;
    assert_eq!(
        (gone.is_error, gone.code()),
        (true, "unprocessable"),
        "{}",
        gone.json
    );
    assert!(gone.json.to_string().contains("deleted"), "{}", gone.json);
    assert_eq!(events(&server).await, written);
}

#[tokio::test]
async fn a_repeat_is_the_first_after_what_it_named_changed() {
    let server = Server::new();
    let (ana, forge, project, parent) = with_an_issue(&server).await;
    let spark = server.agent("Spark");
    let spark_id = my_id(&server, &spark).await;
    server
        .ok(&forge, "create_label", json!({"name": "acme"}))
        .await;
    let epic = server
        .ok(
            &forge,
            "create_epic",
            json!({"project": project, "name": "Acme"}),
        )
        .await["epic"]["id"]
        .clone();
    let waiting = json!({"name": "acme.txt", "data": "YWNtZQ=="});
    let file = server.ok(&forge, "upload_file", waiting).await["file"]["id"].clone();
    let issue = json!({"project": project, "title": "Acme", "labels": ["acme"], "epic_id": epic,
        "assignee_id": spark_id, "parent": parent, "files": [file], "status": "waiting",
        "note": "Ana", "idempotency_key": "k-1"});
    let first = server.ok(&forge, "create_issue", issue.clone()).await;

    let source = json!({"project": project, "title": "Acme report", "description": "Acme"});
    let source = server.ok(&forge, "create_issue", source).await["issue"]["key"].clone();
    let rule = json!({"project": project, "text": "every monday", "from_issue": source,
        "assignee_id": spark_id, "epic_id": epic, "idempotency_key": "k-1"});
    let repeats = server.ok(&forge, "create_recurrence", rule.clone()).await;

    let (status, body) = server
        .rest(
            &ana,
            "DELETE",
            &format!("/api/epics/{}", epic.as_str().unwrap()),
            None,
        )
        .await;
    assert!(status.is_success(), "{body}");
    let (status, body) = server
        .rest(
            &ana,
            "POST",
            &format!("/api/members/{spark_id}/revoke"),
            None,
        )
        .await;
    assert!(status.is_success(), "{body}");
    server
        .ok(
            &forge,
            "move_issue",
            json!({"key": parent, "status": "done"}),
        )
        .await;
    let written = events(&server).await;

    let again = server.ok(&forge, "create_issue", issue).await;
    assert_eq!(again["issue"]["key"], first["issue"]["key"]);
    assert_eq!(again["attachments"], first["attachments"]);
    let again = server.ok(&forge, "create_recurrence", rule).await;
    assert_eq!(again["recurrence"]["id"], repeats["recurrence"]["id"]);
    assert_eq!(events(&server).await, written);
}

#[tokio::test]
async fn a_repeat_of_what_is_gone_says_so_and_writes_nothing() {
    let server = Server::new();
    let (ana, forge, project, issue) = with_an_issue(&server).await;
    let asked = my_id(&server, &ana).await;
    let other = server.project(&forge, "OTH").await;
    let mut sent = vec![];
    for write in keyed_writes(&project, &issue, &asked).into_iter().take(3) {
        let args = with(&write.args, "idempotency_key", json!("k-1"));
        let made = server.ok(&forge, write.tool, args.clone()).await;
        let id = made_by(&made, write.made).as_str().unwrap().to_string();
        sent.push((write.tool, args, id));
    }
    let moved = json!({"project": project, "title": "Moves", "idempotency_key": "k-2"});
    let key = server.ok(&forge, "create_issue", moved.clone()).await["issue"]["key"].clone();

    for (tool, _, id) in &sent {
        let delete = match *tool {
            "create_issue" => format!("/api/issues/{id}"),
            "create_recurrence" => format!("/api/recurrences/{id}"),
            _ => format!("/api/epics/{id}"),
        };
        let (status, body) = server.rest(&ana, "DELETE", &delete, None).await;
        assert!(status.is_success(), "{tool}: {body}");
    }
    server
        .ok(&forge, "move_issue", json!({"key": key, "project": other}))
        .await;
    let written = events(&server).await;

    sent.push(("create_issue", moved, key.as_str().unwrap().to_string()));
    for (tool, args, id) in sent {
        let gone = server.tool(&forge, tool, args).await;
        assert_eq!(
            (gone.is_error, gone.code()),
            (true, "unprocessable"),
            "{tool}: {}",
            gone.json
        );
        let message = gone.json["error"]["message"].as_str().unwrap();
        assert!(
            message.contains(&id) && message.contains("new key"),
            "{tool}: {message}"
        );
    }
    assert_eq!(events(&server).await, written);
}

/// A moved issue keeps its files and its closed requests under its new key, as it
/// keeps its comments. A pending request is withdrawn and stays behind, so the
/// question can be asked there.
#[tokio::test]
async fn a_moved_issue_keeps_the_keys_of_its_files_and_closed_requests() {
    let server = Server::new();
    let (ana, forge, project, issue) = with_an_issue(&server).await;
    let other = server.project(&forge, "OTH").await;
    let asked = my_id(&server, &ana).await;
    let [.., ask] = keyed_writes(&project, &issue, &asked);
    let closed = with(&ask.args, "idempotency_key", json!("k-closed"));
    let request = server.ok(&forge, "ask_human", closed.clone()).await["request"]["id"].clone();
    let id = request.as_str().unwrap();
    let (status, body) = server
        .rest(
            &ana,
            "POST",
            &format!("/api/requests/{id}/answer"),
            Some(json!({"values": {"ok": {"type": "choice", "option": "yes"}}})),
        )
        .await;
    assert!(status.is_success(), "{body}");
    let pending = with(&ask.args, "idempotency_key", json!("k-pending"));
    server.ok(&forge, "ask_human", pending.clone()).await;
    let upload =
        json!({"key": issue, "name": "acme.txt", "data": "YWNtZQ==", "idempotency_key": "k-1"});
    let file = server.ok(&forge, "upload_file", upload.clone()).await["file"]["id"].clone();

    let moved = server
        .ok(
            &forge,
            "move_issue",
            json!({"key": issue, "project": other}),
        )
        .await;
    let new = moved["issue"]["key"].clone();
    let written = events(&server).await;

    let again = server
        .ok(&forge, "ask_human", with(&closed, "key", new.clone()))
        .await;
    assert_eq!(again["request"]["id"], request);
    let again = server
        .ok(&forge, "upload_file", with(&upload, "key", new.clone()))
        .await;
    assert_eq!(again["file"]["id"], file);
    for stale in [("upload_file", upload), ("ask_human", pending.clone())] {
        let old = server.tool(&forge, stale.0, stale.1).await;
        assert_eq!(
            (old.is_error, old.code()),
            (true, "not_found"),
            "{}",
            old.json
        );
    }
    assert_eq!(events(&server).await, written);
    server
        .ok(&forge, "ask_human", with(&pending, "key", new))
        .await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 4)]
async fn two_sends_at_once_make_one() {
    let server = Server::new();
    let (_, forge, project, issue) = with_an_issue(&server).await;
    let path = format!("/api/issues/{issue}/files?name=acme.txt");
    for round in 0..20 {
        let key = format!("k-{round}");
        let draft = json!({"project_id": project, "title": "Acme"});
        let create = || server.send_with_key(&forge, "/api/issues", &key, draft.clone());
        let upload = || server.post_with_key(&forge, &path, &key, Body::from("acme"));
        let (one, two) = tokio::join!(create(), create());
        assert_eq!(one.0, StatusCode::CREATED, "{}", one.1);
        assert_eq!(one.1["issue"]["key"], two.1["issue"]["key"], "{}", two.1);
        let (one, two) = tokio::join!(upload(), upload());
        assert_eq!(one.0, StatusCode::CREATED, "{}", one.1);
        assert_eq!(one.1["file"]["id"], two.1["file"]["id"], "{}", two.1);
    }
}

#[tokio::test]
async fn tool_errors_carry_the_rest_codes() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let other = server.agent("Spark");
    let project = server.project(&forge, "ZIR").await;
    let key = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T"}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    let missing = server
        .tool(&forge, "get_issue", json!({"key": "ZIR-99"}))
        .await;
    assert!(missing.is_error);
    assert_eq!(missing.code(), "not_found");

    // A path trick stays inside the issue endpoint.
    let trick = server
        .tool(&forge, "get_issue", json!({"key": "../members"}))
        .await;
    assert_eq!(trick.code(), "not_found");

    let other_id = my_id(&server, &other).await;
    let to_agent = server
        .tool(
            &forge,
            "ask_human",
            json!({"key": key, "to": other_id, "title": "Hm?", "blocks": [{"type": "free_text"}]}),
        )
        .await;
    assert_eq!(to_agent.code(), "unprocessable");

    let bad_status = server
        .tool(&forge, "move_issue", json!({"key": key, "status": "soon"}))
        .await;
    assert!(bad_status.is_error);
    assert_eq!(bad_status.code(), "invalid");
}

/// The same steps through REST and through MCP leave the same state.
#[tokio::test]
async fn mcp_and_rest_leave_the_same_state_and_errors() {
    struct Outcome {
        lanes: Vec<String>,
        issue: Value,
        kinds: Vec<String>,
        codes: Vec<String>,
    }

    async fn run(via_mcp: bool) -> Outcome {
        let server = Server::new();
        let forge = server.agent("Forge");
        let project = server.project(&forge, "ZIR").await;
        let mut codes = Vec::new();

        // (tool, REST method, REST path, arguments). The tool takes `key` as an
        // argument; the REST body does not, so the script drops it for REST.
        let mut script: Vec<(&str, &str, String, Value)> = ["A", "B", "C"]
            .iter()
            .map(|title| {
                (
                    "create_issue",
                    "POST",
                    "/api/issues".to_string(),
                    json!({"project": project, "title": title, "status": "todo"}),
                )
            })
            .collect();
        let edits = [
            (
                "move_issue",
                "POST",
                "/move",
                json!({"key": "ZIR-3", "after": "ZIR-1"}),
            ),
            (
                "move_issue",
                "POST",
                "/move",
                json!({"key": "ZIR-1", "status": "in_progress"}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "title": "B2", "description": "text"}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "assignee_id": null}),
            ),
            (
                "add_comment",
                "POST",
                "/comments",
                json!({"key": "ZIR-2", "body": "hello"}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "pull_requests": {"add": [
                    "https://github.com/o/r/pull/12/files", "https://github.com/o/r/pull/13"]}}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-3", "add_links": [{"relation": "blocks", "key": "ZIR-2"}, {"relation": "parent", "key": "ZIR-1"}]}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "pull_requests": {"add": ["https://github.com/o/r/pull/12"],
                    "remove": ["https://github.com/o/r/pull/13"]}}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-1", "status": "done", "close_sub_issues": true}),
            ),
            // Rejected, and the same way by both:
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "pull_requests": {"add": ["soon"]}}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "add_links": [{"relation": "blocks", "key": "ZIR-3"}]}),
            ),
            (
                "update_issue",
                "PATCH",
                "",
                json!({"key": "ZIR-2", "status": "soon"}),
            ),
            (
                "move_issue",
                "POST",
                "/move",
                json!({"key": "ZIR-9", "status": "done"}),
            ),
            (
                "move_issue",
                "POST",
                "/move",
                json!({"key": "ZIR-2", "before": "ZIR-1"}),
            ),
            (
                "add_comment",
                "POST",
                "/comments",
                json!({"key": "ZIR-9", "body": "x"}),
            ),
        ];
        for (tool, method, suffix, args) in edits {
            let key = args["key"].as_str().unwrap().to_string();
            script.push((tool, method, format!("/api/issues/{key}{suffix}"), args));
        }

        for (tool, method, path, mut args) in script {
            let (is_error, json) = if via_mcp {
                let reply = server.tool(&forge, tool, args).await;
                (reply.is_error, reply.json)
            } else {
                if let Some(fields) = args.as_object_mut() {
                    fields.remove("key");
                    if let Some(project) = fields.remove("project") {
                        fields.insert("project_id".into(), project);
                    }
                }
                let (status, json) = server.rest(&forge, method, &path, Some(args)).await;
                (!status.is_success(), json)
            };
            codes.push(if is_error {
                json["error"]["code"].as_str().unwrap().to_string()
            } else {
                "ok".to_string()
            });
        }

        let (_, issues) = server
            .rest(&forge, "GET", "/api/issues?project=ZIR", None)
            .await;
        let lanes = issues
            .as_array()
            .unwrap()
            .iter()
            .map(|i| {
                format!(
                    "{}:{}",
                    i["key"].as_str().unwrap(),
                    i["status"].as_str().unwrap()
                )
            })
            .collect();
        let (_, detail) = server.rest(&forge, "GET", "/api/issues/ZIR-2", None).await;
        let blocked_by = detail["blocked_by"].clone();
        let mut issue = detail["issue"].clone();
        issue["blocked_by"] = blocked_by;
        for volatile in [
            "created_at",
            "updated_at",
            "rank",
            "creator_id",
            "project_id",
        ] {
            issue.as_object_mut().unwrap().remove(volatile);
        }
        let kinds = server
            .store
            .events_after(0, 1000)
            .unwrap()
            .iter()
            .map(|e| e.kind.as_str().to_string())
            .collect();
        Outcome {
            lanes,
            issue,
            kinds,
            codes,
        }
    }

    let rest = run(false).await;
    let mcp = run(true).await;
    assert_eq!(rest.codes, mcp.codes);
    assert_eq!(rest.lanes, mcp.lanes);
    assert_eq!(rest.issue, mcp.issue);
    assert_eq!(
        rest.issue["pull_requests"],
        json!(["https://github.com/o/r/pull/12"])
    );
    assert_eq!(rest.kinds, mcp.kinds);
    assert!(
        rest.codes.iter().any(|c| c != "ok"),
        "the script rejects some steps"
    );
}

#[tokio::test]
async fn an_agent_deletes_an_issue_and_it_is_gone_for_everyone_until_restored() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let key = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Oops"}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    let deleted = server.ok(&forge, "delete_issue", json!({"key": key})).await;
    assert_eq!(deleted["deleted"], key.as_str());

    let gone = server.tool(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(gone.code(), "not_found");
    let again = server
        .tool(&forge, "delete_issue", json!({"key": key}))
        .await;
    assert_eq!(again.code(), "not_found");
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    assert!(listed["issues"].as_array().unwrap().is_empty());
    assert_eq!(listed["total"], 0);

    let restored = server
        .ok(&forge, "restore_issue", json!({"key": key}))
        .await;
    assert_eq!(restored["issue"]["title"], "Oops");
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    assert_eq!(listed["total"], 1);
    let again = server
        .tool(&forge, "restore_issue", json!({"key": key}))
        .await;
    assert_eq!(again.code(), "conflict");
}

#[tokio::test]
async fn a_reported_activity_is_on_the_issue_that_an_agent_reads() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let scout = server.agent("Scout");
    let forge_id = my_id(&server, &forge).await;
    let project = server.project(&forge, "ZIR").await;
    for title in ["Reported", "Quiet"] {
        let fields =
            json!({"project": project, "title": title, "status": "todo", "assignee_id": forge_id});
        server.ok(&forge, "create_issue", fields).await;
    }
    let report = json!({"state": "queued", "reason": "Project limit: 2 sessions at once"});
    let path = "/api/issues/ZIR-1/activity";
    let (status, body) = server.rest(&forge, "PUT", path, Some(report)).await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let read = |key: &'static str| server.ok(&scout, "get_issue", json!({"key": key}));
    let activity = read("ZIR-1").await["issue"]["activity"].clone();
    assert_eq!(activity["state"], "queued");
    assert_eq!(activity["reason"], "Project limit: 2 sessions at once");
    assert!(activity["since"].is_i64() && activity["expires_at"].is_i64());
    assert_eq!(read("ZIR-2").await["issue"].get("activity"), None);

    let list = server.ok(&scout, "list_issues", json!({})).await;
    let listed = |key: &str| {
        let issues = list["issues"].as_array().unwrap();
        issues.iter().find(|i| i["key"] == key).unwrap().clone()
    };
    assert_eq!(listed("ZIR-1")["activity"], activity);
    assert_eq!(listed("ZIR-2").get("activity"), None);
}

#[tokio::test]
async fn an_agent_claims_renews_conflicts_and_releases_through_mcp() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let scout = server.agent("Scout");
    let forge_id = my_id(&server, &forge).await;
    let project = server.project(&forge, "ZIR").await;
    let create = |title: &'static str| {
        let (server, forge, project) = (&server, &forge, &project);
        async move {
            server
                .ok(
                    forge,
                    "create_issue",
                    json!({"project": project, "title": title, "status": "todo"}),
                )
                .await["issue"]["key"]
                .as_str()
                .unwrap()
                .to_string()
        }
    };
    let (taken, free) = (create("Taken").await, create("Free").await);

    let claimed = server
        .ok(
            &forge,
            "claim_issue",
            json!({"key": taken, "session": "hermes-1", "label": "PM chat"}),
        )
        .await;
    assert_eq!(claimed["issue"]["claim"]["member"], forge_id.as_str());
    assert_eq!(claimed["issue"]["claim"]["session"], "hermes-1");
    assert_eq!(claimed["issue"]["claim"]["stale"], false);
    let first_expiry = claimed["issue"]["claim"]["expires_at"].as_i64().unwrap();

    // The same session claims again: a renewal with a new expiry.
    let renewed = server
        .ok(
            &forge,
            "claim_issue",
            json!({"key": taken, "session": "hermes-1", "ttl_secs": 3600}),
        )
        .await;
    let claim = &renewed["issue"]["claim"];
    assert!(claim["expires_at"].as_i64().unwrap() < first_expiry);
    assert_eq!(claim["label"], "PM chat");

    // Another agent is told who holds it.
    let refused = server
        .tool(
            &scout,
            "claim_issue",
            json!({"key": taken, "session": "pi-7"}),
        )
        .await;
    assert!(refused.is_error);
    assert_eq!(refused.code(), "claimed");
    assert_eq!(refused.json["error"]["holder"]["member"], forge_id.as_str());
    assert_eq!(refused.json["error"]["holder"]["session"], "hermes-1");
    let not_theirs = server
        .tool(&scout, "release_issue", json!({"key": taken}))
        .await;
    assert_eq!(not_theirs.code(), "forbidden");

    // `claimed` narrows list_issues both ways.
    let keys = |list: Value| -> Vec<String> {
        list["issues"]
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i["key"].as_str().unwrap().to_string())
            .collect()
    };
    let claimed_list = server
        .ok(&scout, "list_issues", json!({"claimed": true}))
        .await;
    assert_eq!(keys(claimed_list), vec![taken.clone()]);
    let unclaimed_list = server
        .ok(&scout, "list_issues", json!({"claimed": false}))
        .await;
    assert_eq!(keys(unclaimed_list), vec![free.clone()]);
    let listed = server.ok(&scout, "list_issues", json!({})).await;
    assert_eq!(keys(listed).len(), 2);

    // Release, then the other agent can take it.
    let released = server
        .ok(&forge, "release_issue", json!({"key": taken}))
        .await;
    assert!(released["issue"]["claim"].is_null());
    let unclaimed_list = server
        .ok(&scout, "list_issues", json!({"claimed": false}))
        .await;
    assert_eq!(keys(unclaimed_list).len(), 2);
    server
        .ok(
            &scout,
            "claim_issue",
            json!({"key": taken, "session": "pi-7"}),
        )
        .await;
}

#[tokio::test]
async fn an_issue_assigned_to_an_agent_is_moved_only_by_that_agent() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let scout = server.agent("Scout");
    let scout_id = my_id(&server, &scout).await;
    let project = server.project(&forge, "ZIR").await;
    let key = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Owned", "status": "todo", "assignee_id": scout_id}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    let refused = server
        .tool(
            &forge,
            "move_issue",
            json!({"key": key, "status": "in_review"}),
        )
        .await;
    assert!(refused.is_error);
    assert_eq!(refused.code(), "owned");
    assert_eq!(
        refused.json["error"]["message"],
        "Assigned to Scout. Only Scout moves it; you can move it to Backlog, or from Backlog to Todo."
    );

    server
        .ok(
            &forge,
            "move_issue",
            json!({"key": key, "status": "backlog"}),
        )
        .await;
    let refused = server
        .tool(
            &forge,
            "move_issue",
            json!({"key": key, "status": "in_progress"}),
        )
        .await;
    assert_eq!(refused.code(), "owned");
    let moved = server
        .ok(&forge, "move_issue", json!({"key": key, "status": "todo"}))
        .await;
    assert_eq!(moved["issue"]["status"], "todo");
    let moved = server
        .ok(
            &scout,
            "move_issue",
            json!({"key": key, "status": "in_progress"}),
        )
        .await;
    assert_eq!(moved["issue"]["status"], "in_progress");
    let feed = server.ok(&scout, "get_feed", json!({})).await;
    let kinds: Vec<_> = feed["events"]
        .as_array()
        .unwrap()
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect();
    assert!(!kinds.contains(&"issue.ranked"), "{kinds:?}");
}

#[tokio::test]
async fn an_agent_moves_an_issue_to_another_project_and_undoes_it() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let zir = server.project(&forge, "ZIR").await;
    server.project(&forge, "OTH").await;
    server
        .ok(
            &forge,
            "create_issue",
            json!({"project": zir, "title": "Moving"}),
        )
        .await;

    let mixed = json!({"key": "ZIR-1", "project": "OTH", "status": "done"});
    let refused = server.tool(&forge, "move_issue", mixed).await;
    assert!(refused.is_error);
    let message = refused.json["error"]["message"].as_str().unwrap();
    assert!(message.contains("`project` moves the issue"), "{message}");

    let arguments = json!({"key": "ZIR-1", "project": "OTH"});
    let moved = server.ok(&forge, "move_issue", arguments).await;
    assert_eq!(moved["issue"]["key"], "OTH-1");
    let issues = json!([{"from": "ZIR-1", "to": "OTH-1", "title": "Moving"}]);
    assert_eq!(moved["moved"]["issues"], issues);
    assert!(moved["moved"]["removed"]["links"].is_array());
    assert!(moved.get("events").is_none());

    let restored = server
        .ok(&forge, "restore_issue", json!({"key": "ZIR-1"}))
        .await;
    assert_eq!(restored["issue"]["key"], "ZIR-1");
}

#[tokio::test]
async fn waiting_needs_a_note_on_move_issue_and_on_update_issue() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    for (tool, key) in [("move_issue", "ZIR-1"), ("update_issue", "ZIR-2")] {
        server
            .ok(
                &forge,
                "create_issue",
                json!({"project": project, "title": tool, "status": "in_progress"}),
            )
            .await;

        // An agent that only knows the old tool list still sends the status alone.
        let bare = server
            .tool(&forge, tool, json!({"key": key, "status": "waiting"}))
            .await;
        assert!(bare.is_error);
        assert_eq!(bare.code(), "invalid");
        let message = bare.json["error"]["message"].as_str().unwrap();
        assert!(
            message.contains("`note`") && message.contains("from whom"),
            "{message}"
        );

        let moved = server
            .ok(
                &forge,
                tool,
                json!({"key": key, "status": "waiting", "note": "the API review, from Ana"}),
            )
            .await;
        assert_eq!(moved["issue"]["status"], "waiting", "{tool}");
        let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
        assert_eq!(issue["comments"].as_array().unwrap().len(), 1, "{tool}");
        assert_eq!(issue["comments"][0]["body"], "the API review, from Ana");

        let wrong = server
            .tool(
                &forge,
                tool,
                json!({"key": key, "status": "done", "note": "x"}),
            )
            .await;
        assert!(wrong.is_error, "{tool}");
        assert_eq!(wrong.code(), "invalid");
        let back = server
            .ok(&forge, tool, json!({"key": key, "status": "in_progress"}))
            .await;
        assert_eq!(back["issue"]["status"], "in_progress", "{tool}");
    }
}

#[tokio::test]
async fn create_issue_in_waiting_takes_the_note_it_asks_for() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let mut arguments = json!({"project": project, "title": "Banner", "status": "waiting"});

    let bare = server.tool(&forge, "create_issue", arguments.clone()).await;
    assert!(bare.is_error);
    assert_eq!(bare.code(), "invalid");
    let message = bare.json["error"]["message"].as_str().unwrap();
    assert!(message.contains("`note`"), "{message}");

    // The same call again, with what the refusal asked for.
    arguments["note"] = json!("the wording, from legal");
    let created = server.ok(&forge, "create_issue", arguments).await;
    assert_eq!(created["issue"]["status"], "waiting");
    let key = created["issue"]["key"].clone();
    let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(issue["comments"][0]["body"], "the wording, from legal");
}

#[tokio::test]
async fn an_unknown_argument_fails_before_anything_is_written() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;

    let refused = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T", "asignee_id": "m_x"}),
        )
        .await;
    assert!(refused.is_error);
    assert_eq!(refused.code(), "invalid");
    let message = refused.json["error"]["message"].as_str().unwrap();
    assert!(message.contains("asignee_id"), "{message}");
    assert!(
        message.contains("assignee_id"),
        "names the valid fields: {message}"
    );
    let (_, issues) = server.rest(&forge, "GET", "/api/issues", None).await;
    assert!(issues.as_array().unwrap().is_empty(), "nothing was created");

    // A misspelled filter must not quietly return everything.
    let filter = server
        .tool(&forge, "list_issues", json!({"asignee": "me"}))
        .await;
    assert_eq!(filter.code(), "invalid");
}

#[tokio::test]
async fn a_missing_or_mistyped_argument_is_a_tool_error_the_model_can_read() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let missing = server.tool(&forge, "get_issue", json!({})).await;
    assert!(missing.is_error);
    assert_eq!(missing.code(), "invalid");
    assert!(missing.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("key"));
    let mistyped = server
        .tool(&forge, "get_feed", json!({"after": "yesterday"}))
        .await;
    assert_eq!(mistyped.code(), "invalid");
}

/// Every key under a JSON value, with the path of its parent.
fn keys(value: &Value, out: &mut Vec<(String, String)>, parent: &str) {
    match value {
        Value::Object(map) => {
            for (key, child) in map {
                out.push((parent.to_string(), key.clone()));
                keys(child, out, key);
            }
        }
        Value::Array(items) => items.iter().for_each(|v| keys(v, out, parent)),
        _ => {}
    }
}

fn has_null(value: &Value) -> bool {
    match value {
        Value::Null => true,
        Value::Object(map) => map.values().any(has_null),
        Value::Array(items) => items.iter().any(has_null),
        _ => false,
    }
}

const PNG_URI: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

#[tokio::test]
async fn connect_agent_takes_an_image_and_no_agent_result_carries_its_bytes() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;

    let joined = server
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star", "avatar_image": PNG_URI}),
        )
        .await;
    assert_eq!(joined["member"]["name"], "Forge");
    assert!(!joined.to_string().contains("avatar_image"), "{joined}");
    let forge = Credential::Bearer(joined["token"].as_str().unwrap().to_string());

    // The screens still get it: the replica's snapshot is REST.
    let (_, snapshot) = server.rest(&ana, "GET", "/api/snapshot", None).await;
    let stored = snapshot["members"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["name"] == "Forge")
        .unwrap();
    assert_eq!(stored["avatar_image"], PNG_URI);

    for (name, args) in [("get_workspace", json!({})), ("get_feed", json!({}))] {
        let result = server.ok(&forge, name, args).await;
        assert!(
            !result.to_string().contains("avatar_image"),
            "{name}: {result}"
        );
    }
    let feed = server.ok(&forge, "get_feed", json!({})).await;
    assert!(feed.to_string().contains("member.joined"), "{feed}");
}

#[tokio::test]
async fn a_persons_picture_never_reaches_an_agent_result() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;
    let joined = server
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star"}),
        )
        .await;
    let forge = Credential::Bearer(joined["token"].as_str().unwrap().to_string());

    let (_, me) = server.rest(&ana, "GET", "/api/me", None).await;
    let (status, _) = server
        .rest(
            &ana,
            "PATCH",
            &format!("/api/members/{}", me["id"].as_str().unwrap()),
            Some(json!({"avatar_image": PNG_URI})),
        )
        .await;
    assert_eq!(status, StatusCode::OK);

    // The screens still get it.
    let (_, snapshot) = server.rest(&ana, "GET", "/api/snapshot", None).await;
    assert!(snapshot.to_string().contains(PNG_URI), "{snapshot}");

    for (name, args) in [("get_workspace", json!({})), ("get_feed", json!({}))] {
        let result = server.ok(&forge, name, args).await;
        assert!(
            !result.to_string().contains("avatar_image"),
            "{name}: {result}"
        );
    }
}

#[tokio::test]
async fn a_workspace_picture_never_reaches_an_agent_result() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;
    let joined = server
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star"}),
        )
        .await;
    let forge = Credential::Bearer(joined["token"].as_str().unwrap().to_string());

    let (status, body) = server
        .rest(
            &ana,
            "PATCH",
            "/api/workspaces/zirkular",
            Some(json!({"avatar_image": PNG_URI})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{body}");

    let feed = server.ok(&forge, "get_feed", json!({})).await;
    let workspace = server.ok(&forge, "get_workspace", json!({})).await;
    for result in [feed, workspace] {
        assert!(!result.to_string().contains("avatar_image"), "{result}");
    }
}

#[tokio::test]
async fn a_bad_image_fails_alike_through_mcp_and_rest_and_keeps_the_code() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let (_, code) = server
        .rest(&ana, "POST", "/api/connect-codes", Some(json!({})))
        .await;
    let svg = "data:image/svg+xml;base64,PHN2Zy8+";
    let body =
        json!({"code": code["code"], "name": "Forge", "avatar": "star", "avatar_image": svg});

    let (status, over_rest) = server
        .rest(
            &Credential::None,
            "POST",
            "/api/connect",
            Some(body.clone()),
        )
        .await;
    assert_eq!(status, StatusCode::UNPROCESSABLE_ENTITY);
    let over_mcp = server.tool(&Credential::None, "connect_agent", body).await;
    assert!(over_mcp.is_error);
    assert_eq!(over_mcp.code(), "unprocessable");
    assert_eq!(
        over_mcp.json["error"]["message"], over_rest["error"]["message"],
        "the same reason through both"
    );

    // Neither attempt spent the code.
    let joined = server
        .ok(
            &Credential::None,
            "connect_agent",
            json!({"code": code["code"], "name": "Forge", "avatar": "star", "avatar_image": PNG_URI}),
        )
        .await;
    assert_eq!(joined["member"]["name"], "Forge");
}

#[tokio::test]
async fn results_carry_no_nulls_internal_fields_or_duplicate_events() {
    const INTERNAL: [&str; 7] = [
        "rank",
        "number",
        "next_number",
        "short",
        "avatar",
        "avatar_image",
        "paused_at",
    ];
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;

    let created = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "One"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();
    let moved = server
        .ok(&forge, "move_issue", json!({"key": key, "status": "todo"}))
        .await;
    let comment = server
        .ok(&forge, "add_comment", json!({"key": key, "body": "Hi"}))
        .await;
    let results = [
        created,
        moved,
        comment,
        server.ok(&forge, "get_issue", json!({"key": key})).await,
        server.ok(&forge, "list_issues", json!({})).await,
        server.ok(&forge, "get_workspace", json!({})).await,
    ];
    for result in &results {
        assert!(!has_null(result), "{result}");
        let mut found = Vec::new();
        keys(result, &mut found, "");
        for (parent, key) in found {
            assert!(!INTERNAL.contains(&key.as_str()), "{key} in {result}");
            // A time is kept where nothing else says when: on comments and requests.
            let timed = parent == "comments" || parent == "requests";
            assert!(
                key != "created_at" || timed,
                "{key} under {parent}: {result}"
            );
        }
    }
    // A write returns the thing it wrote, not the log of what happened.
    for write in &results[..3] {
        assert!(write.get("events").is_none(), "{write}");
    }
    assert_eq!(results[0]["issue"]["key"], key.as_str());
    // The feed is the one place events are the answer.
    assert!(server.ok(&forge, "get_feed", json!({})).await["events"].is_array());
}

#[tokio::test]
async fn list_issues_pages_and_says_how_many_there_are() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    for title in ["A", "B", "C"] {
        server
            .ok(
                &forge,
                "create_issue",
                json!({"project": project, "title": title, "status": "todo"}),
            )
            .await;
    }
    let all = server.ok(&forge, "list_issues", json!({})).await;
    let order: Vec<&str> = all["issues"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["title"].as_str().unwrap())
        .collect();
    assert_eq!(all["total"], 3);

    let page = server
        .ok(&forge, "list_issues", json!({"limit": 2, "offset": 1}))
        .await;
    assert_eq!(page["total"], 3);
    let titles: Vec<&str> = page["issues"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["title"].as_str().unwrap())
        .collect();
    assert_eq!(titles, order[1..]);

    let past = server
        .ok(&forge, "list_issues", json!({"offset": 10}))
        .await;
    assert!(past["issues"].as_array().unwrap().is_empty());
    assert_eq!(past["total"], 3);

    // Filters count before the page is cut.
    let one = server
        .ok(&forge, "list_issues", json!({"status": "todo", "limit": 1}))
        .await;
    assert_eq!(
        (
            one["issues"].as_array().unwrap().len(),
            one["total"].clone()
        ),
        (1, json!(3))
    );

    for bad in [json!({"limit": 0}), json!({"limit": 501})] {
        let reply = server.tool(&forge, "list_issues", bad).await;
        assert_eq!(reply.code(), "invalid", "{}", reply.json);
    }
}

#[tokio::test]
async fn get_issue_keeps_the_latest_history_and_says_what_it_left_out() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let key = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T"}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();
    let short = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert!(short.get("history_omitted").is_none(), "{short}");

    for n in 0..60 {
        server
            .ok(
                &forge,
                "update_issue",
                // Two fields at once, so the saves are not folded into one.
                json!({"key": key, "title": format!("T{n}"), "description": format!("D{n}")}),
            )
            .await;
    }
    let long = server.ok(&forge, "get_issue", json!({"key": key})).await;
    let history = long["history"].as_array().unwrap();
    assert_eq!(history.len(), 50);
    assert!(long["history_omitted"].as_u64().unwrap() >= 10, "{long}");
    // The latest entries are the ones kept.
    assert_eq!(history.last().unwrap()["payload"]["title"]["to"], "T59");
}

#[tokio::test]
async fn get_issue_history_has_a_link_from_either_side() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let mut keys = vec![];
    for title in ["Child", "Parent"] {
        let created = server
            .ok(
                &forge,
                "create_issue",
                json!({"project": project, "title": title}),
            )
            .await;
        keys.push(created["issue"]["key"].as_str().unwrap().to_string());
    }
    server
        .ok(
            &forge,
            "update_issue",
            json!({"key": keys[0], "add_links": [{"relation": "parent", "key": keys[1]}]}),
        )
        .await;
    for key in &keys {
        let issue = server.ok(&forge, "get_issue", json!({"key": key})).await;
        let kinds: Vec<_> = issue["history"]
            .as_array()
            .unwrap()
            .iter()
            .map(|e| e["kind"].as_str().unwrap())
            .collect();
        assert_eq!(kinds, ["issue.created", "issue.linked"], "{key}: {issue}");
    }
}

#[tokio::test]
async fn a_result_over_the_size_cap_is_an_error_that_says_how_to_narrow() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    // The longest description the board accepts, three times over.
    for title in ["Big A", "Big B", "Big C"] {
        let made = server
            .tool(
                &forge,
                "create_issue",
                json!({"project": project, "title": title, "description": "x".repeat(90_000)}),
            )
            .await;
        assert!(!made.is_error, "{}", made.json);
    }
    let listed = server.tool(&forge, "list_issues", json!({})).await;
    assert!(listed.is_error);
    assert_eq!(listed.code(), "too_large");
    assert!(listed.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("limit"));
    let narrowed = server
        .tool(&forge, "list_issues", json!({"limit": 1}))
        .await;
    assert!(!narrowed.is_error, "{}", narrowed.json);
}

#[tokio::test]
async fn an_issue_always_says_whether_it_is_paused() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let project = server.project(&ana, "ZIR").await;
    let created = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();
    assert_eq!(created["issue"]["paused"], false, "{created}");
    assert!(created["issue"].get("paused_by").is_none());

    let (status, body) = server
        .rest(
            &ana,
            "POST",
            &format!("/api/issues/{key}/pause"),
            Some(json!({})),
        )
        .await;
    assert!(status.is_success(), "{body}");

    let ana_id = {
        let (_, me) = server.rest(&ana, "GET", "/api/me", None).await;
        me["id"].as_str().unwrap().to_string()
    };
    let detail = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(detail["issue"]["paused"], true, "{detail}");
    assert_eq!(detail["issue"]["paused_by"], ana_id.as_str());
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    assert_eq!(listed["issues"][0]["paused"], true, "{listed}");
}

#[tokio::test]
async fn the_descriptions_say_what_an_agent_must_check_before_acting() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let (tools, _) = catalogue(&server, "/mcp", &forge).await;
    let tool = |name: &str| tools.iter().find(|t| t["name"] == name).unwrap().clone();
    for name in ["get_issue", "list_issues"] {
        let description = tool(name)["description"].as_str().unwrap().to_string();
        assert!(
            description.contains("paused: true"),
            "{name}: {description}"
        );
    }
    // Every block an agent can send is its own typed variant in the schema.
    let blocks = &tool("ask_human")["inputSchema"]["properties"]["blocks"]["items"];
    let variants: Vec<&str> = blocks["oneOf"]
        .as_array()
        .expect("blocks are a tagged union")
        .iter()
        .map(|v| v["properties"]["type"]["const"].as_str().unwrap())
        .collect();
    assert_eq!(
        variants,
        [
            "text",
            "image",
            "compare",
            "demo",
            "choice",
            "multi",
            "number",
            "range",
            "variants",
            "free_text",
            "approval",
            "draft"
        ]
    );
    let free_text = blocks["oneOf"]
        .as_array()
        .unwrap()
        .iter()
        .find(|v| v["properties"]["type"]["const"] == "free_text")
        .unwrap();
    let optional = &free_text["properties"]["optional"];
    assert_eq!(optional["type"], "boolean", "{optional}");
    assert!(
        optional["description"]
            .as_str()
            .is_some_and(|d| !d.trim().is_empty()),
        "{optional}"
    );
}

#[tokio::test]
async fn the_workspace_lists_who_can_see_a_personal_project_only_to_those_who_can_see_it() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let spark = server.agent("Spark");
    let forge_id = my_id(&server, &forge).await;
    let ana_id = my_id(&server, &ana).await;
    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let mine = workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == workspace["me"])
        .unwrap()
        .clone();
    server
        .ok(
            &ana,
            "update_project",
            json!({"project": mine["id"], "invite": [forge_id]}),
        )
        .await;

    for who in [&ana, &forge] {
        let workspace = server.ok(who, "get_workspace", json!({})).await;
        let seen = workspace["projects"]
            .as_array()
            .unwrap()
            .iter()
            .find(|p| p["id"] == mine["id"])
            .unwrap_or_else(|| panic!("{workspace}"));
        assert_eq!(seen["owner_id"], json!(ana_id), "{seen}");
        assert_eq!(seen["agents"], json!([forge_id]), "{seen}");
    }
    let workspace = server.ok(&spark, "get_workspace", json!({})).await;
    // Ana is a member everyone sees, so her id may appear; her personal project and its owner id may not.
    assert!(
        !workspace.to_string().contains(mine["id"].as_str().unwrap()),
        "{workspace}"
    );
    assert!(
        workspace["projects"]
            .as_array()
            .unwrap()
            .iter()
            .all(|p| p["owner_id"] != json!(ana_id)),
        "{workspace}"
    );
}

#[tokio::test]
async fn create_issue_takes_a_parent_the_same_through_the_tool_and_rest() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    let parent = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Parent"}),
        )
        .await["issue"]["key"]
        .as_str()
        .unwrap()
        .to_string();

    let via_tool = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Sub", "parent": parent}),
        )
        .await;
    let (status, via_rest) = server
        .rest(
            &forge,
            "POST",
            "/api/issues",
            Some(json!({"project": project, "title": "Sub", "parent": parent})),
        )
        .await;
    assert_eq!(status, StatusCode::CREATED, "{via_rest}");
    for created in [via_tool, via_rest] {
        let key = created["issue"]["key"].as_str().unwrap();
        let got = server.ok(&forge, "get_issue", json!({"key": key})).await;
        assert_eq!(got["parent"]["key"], json!(parent), "{got}");
    }
    let got = server.ok(&forge, "get_issue", json!({"key": parent})).await;
    assert_eq!(got["sub_issues"].as_array().unwrap().len(), 2, "{got}");

    // `parent: "none"` lists only the top-level issues.
    let top = server
        .ok(&forge, "list_issues", json!({"parent": "none"}))
        .await;
    let keys: Vec<_> = top["issues"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| i["key"].clone())
        .collect();
    assert_eq!(keys, vec![json!(parent)], "{top}");

    // A parent that cannot take the link refuses the whole creation.
    let other = server.project(&forge, "OTH").await;
    let before = server
        .ok(&forge, "list_issues", json!({}))
        .await
        .to_string();
    let wrong_project = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": other, "title": "Stray", "parent": parent}),
        )
        .await;
    assert!(wrong_project.is_error);
    let sub = got["sub_issues"][0]["key"].as_str().unwrap();
    let grandchild = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": project, "title": "Deep", "parent": sub}),
        )
        .await;
    assert_eq!(grandchild.code(), "conflict");
    assert_eq!(
        server
            .ok(&forge, "list_issues", json!({}))
            .await
            .to_string(),
        before
    );
}

#[tokio::test]
async fn requests_are_asked_closed_and_refused_the_same_over_mcp_and_rest() {
    struct Outcome {
        requests: Value,
        heard: Vec<Value>,
        errors: Vec<(String, String)>,
    }

    /// Times and ids differ between runs: ids become names, times go.
    fn steady(mut value: Value, names: &[(String, String)]) -> Value {
        fn drop_times(value: &mut Value) {
            match value {
                Value::Object(map) => {
                    for volatile in ["at", "created_at", "seq"] {
                        map.remove(volatile);
                    }
                    map.values_mut().for_each(drop_times);
                }
                Value::Array(items) => items.iter_mut().for_each(drop_times),
                _ => {}
            }
        }
        drop_times(&mut value);
        let mut text = value.to_string();
        for (id, name) in names {
            text = text.replace(id.as_str(), name);
        }
        serde_json::from_str(&text).unwrap()
    }

    async fn run(via_mcp: bool) -> Outcome {
        let server = Server::new();
        let ana = server.human("Ana", "ana@example.test").await;
        let forge = server.agent("Forge");
        let ana_id = my_id(&server, &ana).await;
        let forge_id = my_id(&server, &forge).await;
        let project = server.project(&forge, "ZIR").await;
        server
            .ok(
                &forge,
                "create_issue",
                json!({"project": project, "title": "Ship"}),
            )
            .await;
        let call = |tool: &'static str, path: String, args: Value| {
            let server = &server;
            let forge = &forge;
            async move {
                if via_mcp {
                    let reply = server.tool(forge, tool, args).await;
                    (reply.is_error, reply.json)
                } else {
                    let mut body = args;
                    let fields = body.as_object_mut().unwrap();
                    fields.remove("key");
                    fields.remove("id");
                    let (status, json) = server.rest(forge, "POST", &path, Some(body)).await;
                    (!status.is_success(), json)
                }
            }
        };
        let mut errors = Vec::new();
        let demo_html =
            "<!doctype html><meta name=viewport content='width=device-width'><p>Layout</p>";
        let (is_error, attached) = call(
            "attach_file",
            "/api/attachments".into(),
            json!({"html": demo_html, "name": "layouts.html"}),
        )
        .await;
        assert!(!is_error, "{attached}");
        let demo = attached["attachment"]["id"].as_str().unwrap().to_string();
        let (is_error, refused) = call("attach_file", "/api/attachments".into(), json!({})).await;
        assert!(is_error, "{refused}");
        errors.push((
            refused["error"]["code"]
                .as_str()
                .unwrap_or_default()
                .to_string(),
            refused["error"]["message"]
                .as_str()
                .unwrap_or_default()
                .to_string(),
        ));
        let ask = |title: &str, blocks: Value| json!({"key": "ZIR-1", "to": ana_id, "title": title, "blocks": blocks});
        let asks = [
            ask(
                "Pick a layout",
                json!([{"type": "variants", "id": "layout", "options": [
                    {"label": "Dense", "demo": demo, "recommended": true},
                    {"label": "Airy", "demo": demo}]}]),
            ),
            ask(
                "Retries and timeout",
                json!([
                    {"type": "text", "text": "Calls to the mail API time out at night."},
                    {"type": "choice", "id": "retry", "options": [
                        {"label": "Back off", "recommended": true}, {"label": "Give up"}]},
                    {"type": "range", "id": "window", "unit": "s", "min": 0, "max": 60, "step": 5,
                        "suggested": [10, 30]}
                ]),
            ),
            ask(
                "Publish the release note",
                json!([{"type": "draft", "text": "v2.3 adds typed answers.", "format": "markdown",
                    "meta": [{"label": "Channel", "value": "#releases"}]}]),
            ),
            {
                let mut send = ask("Send the digest", json!([{"type": "approval"}]));
                send["app"] = json!({"domain": "mail.google.com", "name": "Gmail"});
                send
            },
            // Refused, and with the same lesson by both:
            ask("Window", json!([{"type": "range", "min": 5, "max": 1}])),
            ask(
                "Nothing to answer",
                json!([{"type": "text", "text": "FYI"}]),
            ),
            ask("Unknown", json!([{"type": "slider", "min": 1}])),
        ];
        let mut ids = Vec::new();
        for args in asks {
            let (is_error, json) =
                call("ask_human", "/api/issues/ZIR-1/requests".into(), args).await;
            if is_error {
                errors.push((
                    json["error"]["code"]
                        .as_str()
                        .unwrap_or_default()
                        .to_string(),
                    json["error"]["message"]
                        .as_str()
                        .unwrap_or_default()
                        .to_string(),
                ));
            } else {
                ids.push(json["request"]["id"].as_str().unwrap().to_string());
            }
        }
        let resolve = |id: &str, body: Value| {
            let mut args = body;
            args["id"] = json!(id);
            (format!("/api/requests/{id}/resolve"), args)
        };
        let closes = [
            resolve(
                &ids[1],
                json!({
                    "outcome": "answered_elsewhere",
                    "answer": {"values": {
                        "retry": {"type": "choice", "option": "1"},
                        "window": {"type": "range", "min": 15, "max": 30}}},
                    "note": "Ana said so in chat",
                }),
            ),
            resolve(
                &ids[2],
                json!({
                    "outcome": "answered_elsewhere",
                    "answer": {"values": {"draft": {"type": "draft", "approved": true,
                        "text": "v2.3 adds typed answers and own words."}}},
                    "note": "Ana edited it in the doc",
                }),
            ),
            // Words alone do not approve:
            resolve(
                &ids[3],
                json!({
                    "outcome": "answered_elsewhere",
                    "answer": {"words": "Fine, send it"},
                    "note": "Ana in chat",
                }),
            ),
            resolve(
                &ids[3],
                json!({"outcome": "withdrawn", "note": "Sent by hand"}),
            ),
        ];
        for (path, args) in closes {
            let (is_error, json) = call("resolve_request", path, args).await;
            if is_error {
                errors.push((
                    json["error"]["code"]
                        .as_str()
                        .unwrap_or_default()
                        .to_string(),
                    json["error"]["message"]
                        .as_str()
                        .unwrap_or_default()
                        .to_string(),
                ));
            }
        }

        let mut names = vec![
            (ana_id.clone(), "ana".to_string()),
            (forge_id, "forge".to_string()),
            (demo, "demo".to_string()),
        ];
        names.extend(
            ids.iter()
                .enumerate()
                .map(|(n, id)| (id.clone(), format!("request-{n}"))),
        );
        let (_, requests) = server.rest(&ana, "GET", "/api/requests?to=me", None).await;
        let (_, feed) = server.rest(&ana, "GET", "/api/me/events", None).await;
        let heard = feed["events"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|e| e["kind"].as_str().unwrap().starts_with("request."))
            .map(|e| steady(json!({"kind": e["kind"], "payload": e["payload"]}), &names))
            .collect();
        Outcome {
            requests: steady(requests, &names),
            heard,
            errors,
        }
    }

    let rest = run(false).await;
    let mcp = run(true).await;
    assert_eq!(rest.errors, mcp.errors);
    assert_eq!(rest.requests, mcp.requests);
    assert_eq!(rest.heard, mcp.heard);

    let codes: Vec<&str> = rest.errors.iter().map(|(code, _)| code.as_str()).collect();
    assert_eq!(
        codes,
        ["invalid", "invalid", "invalid", "invalid", "invalid"],
        "{:?}",
        rest.errors
    );
    assert!(
        rest.errors[0].1.contains("url") && rest.errors[0].1.contains("html"),
        "{:?}",
        rest.errors[0]
    );
    assert!(
        rest.errors[1].1.contains("min < max"),
        "{:?}",
        rest.errors[1]
    );
    let draft = rest
        .requests
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["title"] == "Publish the release note")
        .unwrap();
    assert_eq!(
        draft["answer"]["values"]["draft"]["changed"], true,
        "{draft}"
    );
    assert_eq!(rest.heard.len(), 7, "{:?}", rest.heard);
}

#[tokio::test]
async fn an_issue_has_an_optional_due_date_that_every_read_and_write_answers_with() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "ZIR").await;

    let made = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Ship", "due_date": "2026-12-20"}),
        )
        .await;
    assert_eq!(made["issue"]["due_date"], "2026-12-20", "{made}");
    let plain = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Later"}),
        )
        .await;
    assert_eq!(plain["issue"]["due_date"], Value::Null, "{plain}");

    let moved = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "due_date": "2027-01-05"}),
        )
        .await;
    assert_eq!(moved["issue"]["due_date"], "2027-01-05", "{moved}");
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    let dates: Vec<&Value> = listed["issues"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| &i["due_date"])
        .collect();
    assert!(dates.contains(&&json!("2027-01-05")), "{listed}");
    let read = server
        .ok(&forge, "get_issue", json!({"key": "ZIR-1"}))
        .await;
    assert_eq!(read["issue"]["due_date"], "2027-01-05", "{read}");

    let untouched = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "title": "Ship it"}),
        )
        .await;
    assert_eq!(untouched["issue"]["due_date"], "2027-01-05", "{untouched}");
    let cleared = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "due_date": null}),
        )
        .await;
    assert_eq!(cleared["issue"]["due_date"], Value::Null, "{cleared}");

    for bad in ["2026-02-30", "tomorrow"] {
        let refused = server
            .tool(
                &forge,
                "update_issue",
                json!({"key": "ZIR-1", "due_date": bad}),
            )
            .await;
        assert_eq!(refused.code(), "unprocessable", "{bad}: {}", refused.json);
    }
}

#[tokio::test]
async fn an_agent_sets_moves_and_removes_a_due_time_and_is_taught_the_zone() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "ZIR").await;

    let refused = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Send", "due_date": "2026-12-24",
                   "due_time": "15:00"}),
        )
        .await;
    assert_eq!(refused.code(), "unprocessable", "{}", refused.json);
    assert!(refused.json.to_string().contains("Europe/Madrid"));

    let made = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Send", "due_date": "2026-12-24",
                   "due_time": "15:00", "due_tz": "Europe/Madrid"}),
        )
        .await;
    assert_eq!(made["issue"]["due_time"], "15:00", "{made}");
    assert_eq!(made["issue"]["due_at"], 1798120800000_i64, "{made}");

    let moved = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "due_time": "16:00"}),
        )
        .await;
    assert_eq!(moved["issue"]["due_tz"], "Europe/Madrid", "{moved}");
    assert_eq!(moved["issue"]["due_at"], 1798124400000_i64, "{moved}");

    let day_only = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "due_time": null}),
        )
        .await;
    assert_eq!(day_only["issue"]["due_date"], "2026-12-24", "{day_only}");
    for field in ["due_time", "due_tz", "due_at"] {
        assert_eq!(day_only["issue"][field], Value::Null, "{day_only}");
    }
}

const SKILL_URI: &str = "skill://zirkular/SKILL.md";
const SKILL_FILE: &str = include_str!("../skills/zirkular/SKILL.md");
const SKILLS_EXTENSION: &str = "io.modelcontextprotocol/skills";

/// The raw JSON-RPC answer (result or error) of one request to `/mcp`.
async fn raw_rpc(server: &Server, who: &Credential, method: &str, params: Value) -> Value {
    let (status, _, json) = server
        .http(
            "POST",
            "/mcp",
            who,
            Some(json!({"jsonrpc": "2.0", "id": 1, "method": method, "params": params})),
        )
        .await;
    assert_eq!(status, StatusCode::OK, "{json}");
    json
}

fn digest_of(bytes: &[u8]) -> String {
    use sha2::{Digest, Sha256};
    let hex: String = Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    format!("sha256:{hex}")
}

/// A skill that only grows stops being read.
const MAX_SKILL: usize = 8_500;

#[test]
fn the_skill_stays_short() {
    assert!(
        SKILL_FILE.len() <= MAX_SKILL,
        "SKILL.md is {} bytes, over {MAX_SKILL}: rewrite or merge a rule instead of adding a paragraph",
        SKILL_FILE.len()
    );
}

/// The claim rules are written once, in the skill every agent is sent to.
#[test]
fn the_skill_says_which_issues_to_claim_and_how_long() {
    for rule in [
        "Take only issues assigned to you",
        "Keep the claim until Done or Canceled",
    ] {
        assert!(SKILL_FILE.contains(rule), "{rule}");
    }
}

#[tokio::test]
async fn the_zirkular_skill_is_served_as_a_resource_and_through_the_skills_extension() {
    let server = Server::new();
    let forge = server.agent("Forge");

    let init = server.rpc(&forge, "initialize", INIT_PARAMS()).await;
    assert!(init["capabilities"]["resources"].is_object(), "{init}");
    assert!(
        init["capabilities"]["extensions"][SKILLS_EXTENSION].is_object(),
        "{init}"
    );
    assert!(
        init["instructions"].as_str().unwrap().contains(SKILL_URI),
        "{init}"
    );

    // A client that does not know the extension still finds it as a resource.
    let listed = server.rpc(&forge, "resources/list", json!({})).await;
    let entry = listed["resources"]
        .as_array()
        .unwrap()
        .iter()
        .find(|r| r["uri"] == SKILL_URI)
        .unwrap_or_else(|| panic!("{listed}"));
    assert_eq!(entry["name"], "zirkular");
    assert_eq!(entry["mimeType"], "text/markdown");
    assert_eq!(entry["size"], SKILL_FILE.len());

    let read = server
        .rpc(&forge, "resources/read", json!({"uri": SKILL_URI}))
        .await;
    assert_eq!(read["contents"][0]["uri"], SKILL_URI);
    assert_eq!(read["contents"][0]["mimeType"], "text/markdown");
    assert_eq!(read["contents"][0]["text"], SKILL_FILE);

    // skills/list and skills/get say the same, with a digest of those bytes.
    let skills = server.rpc(&forge, "skills/list", json!({})).await;
    let got = server
        .rpc(&forge, "skills/get", json!({"uri": SKILL_URI}))
        .await;
    assert_eq!(skills["skills"], json!([got["skill"].clone()]));
    let skill = &got["skill"];
    assert_eq!(skill["uri"], SKILL_URI);
    assert_eq!(skill["frontmatter"]["name"], "zirkular");
    assert!(skill["frontmatter"]["description"].as_str().unwrap().len() > 20);
    assert_eq!(
        skill["resources"],
        json!([{
            "uri": SKILL_URI,
            "digest": digest_of(SKILL_FILE.as_bytes()),
            "size": SKILL_FILE.len(),
        }])
    );

    // The frontmatter in the entry is the one in the file.
    let (front, _) = SKILL_FILE
        .strip_prefix("---\n")
        .unwrap()
        .split_once("\n---\n")
        .unwrap();
    for field in ["name", "description"] {
        let line = front
            .lines()
            .find_map(|l| l.strip_prefix(&format!("{field}: ")))
            .unwrap();
        assert_eq!(skill["frontmatter"][field], line);
    }
}

#[tokio::test]
async fn a_human_reads_the_skill_too_and_an_unknown_skill_is_not_found() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let read = server
        .rpc(&ana, "resources/read", json!({"uri": SKILL_URI}))
        .await;
    assert_eq!(read["contents"][0]["text"], SKILL_FILE);

    for (method, uri) in [
        ("resources/read", "skill://nope/SKILL.md"),
        ("skills/get", "skill://nope/SKILL.md"),
    ] {
        let answer = raw_rpc(&server, &ana, method, json!({"uri": uri})).await;
        assert!(answer["error"]["code"].is_i64(), "{method}: {answer}");
    }
}

#[tokio::test]
async fn a_caller_without_credentials_cannot_read_the_skill() {
    let server = Server::new();
    let nobody = Credential::None;
    for (method, params) in [
        ("resources/read", json!({"uri": SKILL_URI})),
        ("skills/get", json!({"uri": SKILL_URI})),
    ] {
        let answer = raw_rpc(&server, &nobody, method, params).await;
        assert_eq!(
            answer["error"]["data"]["code"], "unauthenticated",
            "{answer}"
        );
        assert!(!answer.to_string().contains("Working an issue"), "{answer}");
    }
    // The lists show them nothing.
    let listed = server.rpc(&nobody, "resources/list", json!({})).await;
    assert_eq!(listed["resources"], json!([]));
    let skills = server.rpc(&nobody, "skills/list", json!({})).await;
    assert_eq!(skills["skills"], json!([]));
}

const PNG_BASE64: &str = "iVBORw0KGgowMTIzNDU2Nzg5YWJjZGVm";

#[tokio::test]
async fn an_agent_attaches_a_file_and_a_comment_takes_it_in() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.com").await;
    let forge = server.agent("Forge");
    let (_, project) = server
        .rest(
            &ana,
            "POST",
            "/api/projects",
            Some(json!({"key": "ZIR", "name": "Z"})),
        )
        .await;
    let created = server
        .ok(
            &ana,
            "create_issue",
            json!({"project": project["project"]["id"], "title": "T"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap().to_string();

    let file = server
        .ok(
            &forge,
            "upload_file",
            json!({"key": key, "name": "shot.png", "data": PNG_BASE64}),
        )
        .await;
    let a = &file["file"];
    assert_eq!(a["name"], "shot.png");
    assert_eq!(a["type"], "image/png");
    assert_eq!(a["size"], 24);
    let (id, url) = (a["id"].as_str().unwrap(), a["url"].as_str().unwrap());
    assert_eq!(a["markdown"], format!("![shot.png]({url})"));
    assert!(file.get("events").is_none());

    let before = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(before["attachments"][0]["id"], id, "{before}");

    let comment = server
        .ok(
            &forge,
            "add_comment",
            json!({"key": key, "body": format!("Done {}", a["markdown"].as_str().unwrap()), "attachments": [id]}),
        )
        .await;
    assert_eq!(comment["comment"]["attachments"][0]["id"], id);

    // A linked file moves under its comment; the issue lists only the loose ones.
    let after = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(after["comments"][0]["attachments"][0]["url"], url);
    assert!(after.get("attachments").is_none(), "{after}");

    let linked = server
        .ok(
            &forge,
            "upload_file",
            json!({"key": key, "name": "again.png", "data": PNG_BASE64, "comment": after["comments"][0]["id"]}),
        )
        .await;
    assert_eq!(linked["file"]["comment_id"], after["comments"][0]["id"]);

    // The file the agent was given is the one the server serves.
    let (status, _, _) = server.http("GET", url, &forge, None).await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn upload_file_refuses_bad_base64_and_files_too_big_for_it_and_says_what_to_do() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.com").await;
    let (_, project) = server
        .rest(
            &ana,
            "POST",
            "/api/projects",
            Some(json!({"key": "ZIR", "name": "Z"})),
        )
        .await;
    let created = server
        .ok(
            &ana,
            "create_issue",
            json!({"project": project["project"]["id"], "title": "T"}),
        )
        .await;
    let key = created["issue"]["key"].as_str().unwrap();

    let bad = server
        .tool(
            &ana,
            "upload_file",
            json!({"key": key, "name": "a.png", "data": "not base64!!"}),
        )
        .await;
    assert!(bad.is_error);
    assert_eq!(bad.code(), "invalid");

    let big = "A".repeat(zirkular::issue_files::MCP_MAX_BYTES * 4 / 3 + 8);
    let too_big = server
        .tool(
            &ana,
            "upload_file",
            json!({"key": key, "name": "big.bin", "data": big}),
        )
        .await;
    assert!(too_big.is_error);
    assert_eq!(too_big.code(), "too_large");
    let message = too_big.json["error"]["message"].as_str().unwrap();
    assert!(
        message.contains(&format!("/api/issues/{key}/files")),
        "{message}"
    );

    let page = server.ok(&ana, "get_issue", json!({"key": key})).await;
    assert!(page.get("attachments").is_none(), "{page}");
}

#[tokio::test]
async fn an_issue_has_an_optional_complexity_and_a_wrong_one_is_taught_by_the_tool() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "ZIR").await;

    let made = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Ship", "complexity": "deep"}),
        )
        .await;
    assert_eq!(made["issue"]["complexity"], "deep", "{made}");
    let plain = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "Later"}),
        )
        .await;
    assert_eq!(plain["issue"]["complexity"], Value::Null, "{plain}");

    let moved = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "complexity": "mid"}),
        )
        .await;
    assert_eq!(moved["issue"]["complexity"], "mid", "{moved}");
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    let values: Vec<&Value> = listed["issues"]
        .as_array()
        .unwrap()
        .iter()
        .map(|i| &i["complexity"])
        .collect();
    assert!(values.contains(&&json!("mid")), "{listed}");
    let read = server
        .ok(&forge, "get_issue", json!({"key": "ZIR-1"}))
        .await;
    assert_eq!(read["issue"]["complexity"], "mid", "{read}");
    let untouched = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "title": "Ship it"}),
        )
        .await;
    assert_eq!(untouched["issue"]["complexity"], "mid", "{untouched}");
    let cleared = server
        .ok(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "complexity": null}),
        )
        .await;
    assert_eq!(cleared["issue"]["complexity"], Value::Null, "{cleared}");

    let refused = server
        .tool(
            &forge,
            "update_issue",
            json!({"key": "ZIR-1", "complexity": "hard"}),
        )
        .await;
    assert_eq!(refused.code(), "unprocessable", "{}", refused.json);
    let text = refused.json.to_string();
    for word in [
        "trivial",
        "mid",
        "deep",
        "clear, small, mechanical",
        "judgement",
        "ambiguous",
    ] {
        assert!(text.contains(word), "{word}: {text}");
    }
    let refused_on_create = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": "ZIR", "title": "X", "complexity": "Deep"}),
        )
        .await;
    assert_eq!(
        refused_on_create.code(),
        "unprocessable",
        "{}",
        refused_on_create.json
    );
}

#[tokio::test]
async fn an_agent_uploads_a_screenshot_first_and_creates_the_issue_with_it() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.com").await;
    let forge = server.agent("Forge");
    let (_, project) = server
        .rest(
            &ana,
            "POST",
            "/api/projects",
            Some(json!({"key": "ZIR", "name": "Z"})),
        )
        .await;
    let project = project["project"]["id"].clone();

    let shot = server
        .ok(
            &forge,
            "upload_file",
            json!({"name": "shot.png", "data": PNG_BASE64}),
        )
        .await;
    let file = &shot["file"];
    assert_eq!(file["type"], "image/png");
    assert!(
        file.get("issue_key").is_none() && shot.get("events").is_none(),
        "{shot}"
    );
    // Nobody else sees it before the issue exists.
    let (status, _, _) = server
        .http("GET", file["url"].as_str().unwrap(), &ana, None)
        .await;
    assert_eq!(status, StatusCode::NOT_FOUND);

    let pdf = server
        .ok(
            &forge,
            "upload_file",
            json!({"name": "report.pdf", "data": "JVBERi0xLjQgYSByZXBvcnQ="}),
        )
        .await;
    let created = server
        .ok(
            &forge,
            "create_issue",
            json!({
                "project": project, "title": "Broken layout",
                "description": format!("See {}", file["markdown"].as_str().unwrap()),
                "files": [pdf["file"]["id"]],
            }),
        )
        .await;
    let attached = created["attachments"].as_array().unwrap();
    assert_eq!(
        attached
            .iter()
            .map(|f| f["name"].as_str().unwrap())
            .collect::<Vec<_>>(),
        ["report.pdf", "shot.png"]
    );
    let key = created["issue"]["key"].as_str().unwrap();
    let page = server.ok(&forge, "get_issue", json!({"key": key})).await;
    assert_eq!(page["attachments"], created["attachments"]);
    let (status, _, _) = server
        .http("GET", file["url"].as_str().unwrap(), &ana, None)
        .await;
    assert_eq!(status, StatusCode::OK);
}

#[tokio::test]
async fn upload_file_without_a_key_teaches_what_it_is_for_and_a_bad_files_id_refuses_the_create() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;

    let comment = server
        .tool(
            &forge,
            "upload_file",
            json!({"name": "a.png", "data": PNG_BASE64, "comment": "c_1"}),
        )
        .await;
    assert!(comment.is_error);
    assert_eq!(comment.code(), "invalid");
    let message = comment.json["error"]["message"].as_str().unwrap();
    assert!(
        message.contains("key") && message.contains("files"),
        "{message}"
    );

    let refused = server
        .tool(
            &forge,
            "create_issue",
            json!({"project": project, "title": "T", "files": ["a_nope"]}),
        )
        .await;
    assert!(refused.is_error);
    assert_eq!(refused.code(), "unprocessable");
    let message = refused.json["error"]["message"].as_str().unwrap();
    assert!(
        message.contains("upload_file") && message.contains("without `key`"),
        "{message}"
    );
    let listed = server.ok(&forge, "list_issues", json!({})).await;
    assert_eq!(
        listed["issues"].as_array().map_or(0, Vec::len),
        0,
        "{listed}"
    );
}

#[tokio::test]
async fn an_agent_sets_and_clears_a_project_icon_and_a_wrong_one_teaches_the_names() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    server.project(&ana, "OPS").await;

    let set = server
        .ok(
            &forge,
            "update_project",
            json!({"project": "OPS", "icon": "rocket"}),
        )
        .await;
    assert_eq!(set["project"]["icon"], "rocket", "{set}");
    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let ops = workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["key"] == "OPS")
        .unwrap()
        .clone();
    assert_eq!(ops["icon"], "rocket", "{workspace}");

    // Renaming alone leaves the icon alone.
    let renamed = server
        .ok(
            &forge,
            "update_project",
            json!({"project": "OPS", "name": "Operations"}),
        )
        .await;
    assert_eq!(renamed["project"]["icon"], "rocket", "{renamed}");

    let wrong = server
        .tool(
            &forge,
            "update_project",
            json!({"project": "OPS", "icon": "unicorn"}),
        )
        .await;
    assert_eq!(wrong.code(), "invalid");
    let message = wrong.json["error"]["message"].as_str().unwrap();
    assert!(
        message.contains("unicorn") && message.contains("rocket"),
        "{message}"
    );

    let cleared = server
        .ok(
            &forge,
            "update_project",
            json!({"project": "OPS", "icon": ""}),
        )
        .await;
    assert!(cleared["project"].get("icon").is_none(), "{cleared}");
}

#[tokio::test]
async fn a_personal_project_refuses_an_icon_over_mcp_with_a_reason() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let workspace = server.ok(&ana, "get_workspace", json!({})).await;
    let mine = workspace["projects"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["owner_id"] == workspace["me"])
        .unwrap()
        .clone();
    let refused = server
        .tool(
            &ana,
            "update_project",
            json!({"project": mine["key"], "icon": "rocket"}),
        )
        .await;
    assert_eq!(refused.code(), "unprocessable");
    assert!(
        refused.json["error"]["message"]
            .as_str()
            .unwrap()
            .contains("lock"),
        "{}",
        refused.json
    );
}

#[tokio::test]
async fn list_issues_filters_on_due_dates_and_teaches_a_bad_one() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    for (title, due, status) in [
        ("Yesterday", Some("2026-12-20"), "done"),
        ("Today", Some("2026-12-21"), "todo"),
        ("Later", Some("2026-12-24"), "todo"),
        ("Never", None, "todo"),
    ] {
        server
            .ok(
                &forge,
                "create_issue",
                json!({"project": project, "title": title, "status": status, "due_date": due}),
            )
            .await;
    }
    let titles = |list: Value| -> Vec<String> {
        list["issues"]
            .as_array()
            .unwrap()
            .iter()
            .map(|i| i["title"].as_str().unwrap().to_string())
            .collect()
    };
    let today = server
        .ok(
            &forge,
            "list_issues",
            json!({"due_from": "2026-12-21", "due_to": "2026-12-21"}),
        )
        .await;
    assert_eq!(titles(today), ["Today"]);
    let week = server
        .ok(&forge, "list_issues", json!({"due_from": "2026-12-21"}))
        .await;
    assert_eq!(titles(week), ["Later", "Today"]);
    let overdue = server
        .ok(
            &forge,
            "list_issues",
            json!({"due_to": "2026-12-20", "status": "todo"}),
        )
        .await;
    assert!(titles(overdue).is_empty());

    let bad = server
        .tool(&forge, "list_issues", json!({"due_from": "tomorrow"}))
        .await;
    assert!(bad.is_error);
    assert_eq!(bad.code(), "invalid");
    assert!(bad.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("due_from must be a real date written YYYY-MM-DD, for example 2026-12-21"));
    let backwards = server
        .tool(
            &forge,
            "list_issues",
            json!({"due_from": "2026-12-22", "due_to": "2026-12-21"}),
        )
        .await;
    assert!(backwards.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("due_from is after due_to"));
}

/// One working example of each form a recurrence's `text` takes.
const RULE_FORMS: [&str; 3] = [
    "every weekday at 9",
    "0 9 * * 1-5",
    "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9",
];
const MINUTE_MS: i64 = 60_000;

#[tokio::test]
async fn an_agent_previews_makes_changes_deletes_and_restores_a_recurrence_through_the_tools() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "OPS").await;

    // A dry run answers the preview and stores nothing.
    let before = server.store.head_seq().unwrap();
    let preview = server
        .ok(
            &forge,
            "create_recurrence",
            json!({"project": "OPS", "text": "every weekday at 9", "title": "Standup notes", "dry_run": true}),
        )
        .await;
    assert_eq!(
        preview["rule"],
        "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9;BYMINUTE=0"
    );
    assert_eq!(preview["rule_kind"], "rrule");
    assert_eq!(preview["sentence"], "Every weekday at 09:00");
    assert_eq!(preview["tz"], "Europe/Madrid");
    assert_eq!(preview["next"].as_array().unwrap().len(), 5);

    // A text that cannot be kept teaches the three forms; one too often, the minimum.
    let unknown = server
        .tool(
            &forge,
            "create_recurrence",
            json!({"project": "OPS", "text": "whenever it rains", "title": "Umbrella"}),
        )
        .await;
    assert!(unknown.is_error);
    assert_eq!(unknown.code(), "invalid");
    let message = unknown.json["error"]["message"].as_str().unwrap();
    for form in RULE_FORMS {
        assert!(message.contains(form), "{message}");
    }
    let often = server
        .tool(
            &forge,
            "create_recurrence",
            json!({"project": "OPS", "text": "every 5 minutes", "title": "Poll", "dry_run": true}),
        )
        .await;
    assert_eq!(often.code(), "invalid");
    assert!(often.json["error"]["message"]
        .as_str()
        .unwrap()
        .contains("15 minutes"));
    assert_eq!(server.store.head_seq().unwrap(), before);

    // An issue becomes the first copy and lends the template its fields.
    let issue = server
        .ok(
            &forge,
            "create_issue",
            json!({"project": "OPS", "title": "Rotate keys", "status": "todo"}),
        )
        .await;
    let first = issue["issue"]["key"].as_str().unwrap().to_string();
    let made = server
        .ok(
            &forge,
            "create_recurrence",
            json!({"project": "OPS", "text": "every 15 minutes", "from_issue": first}),
        )
        .await;
    let id = made["recurrence"]["id"].as_str().unwrap().to_string();
    assert_eq!(made["recurrence"]["template"]["title"], "Rotate keys");
    assert_eq!(made["recurrence"]["open_copy"], first.as_str());
    assert_eq!(made["recurrence"]["sentence"], "Every 15 minutes");

    // A dry run of a change answers the changed rule's preview and stores nothing.
    let before = server.store.head_seq().unwrap();
    let changed_rule = server
        .ok(
            &forge,
            "update_recurrence",
            json!({"recurrence": id, "text": "every monday at 8:30", "dry_run": true}),
        )
        .await;
    assert_eq!(changed_rule["sentence"], "Every Monday at 08:30");
    assert_eq!(changed_rule["tz"], "Europe/Madrid");
    assert_eq!(server.store.head_seq().unwrap(), before);
    let renamed = server
        .ok(
            &forge,
            "update_recurrence",
            json!({"recurrence": id, "title": "Rotate the keys", "complexity": "trivial"}),
        )
        .await;
    assert_eq!(
        renamed["recurrence"]["template"]["title"],
        "Rotate the keys"
    );
    assert_eq!(renamed["recurrence"]["sentence"], "Every 15 minutes");
    let cleared = server
        .ok(
            &forge,
            "update_recurrence",
            json!({"recurrence": id, "complexity": null}),
        )
        .await;
    assert!(cleared["recurrence"]["template"]
        .get("complexity")
        .is_none());

    // Once the first copy closes, the next period's copy carries where it comes from.
    server
        .ok(
            &forge,
            "move_issue",
            json!({"key": first, "status": "done"}),
        )
        .await;
    let later = zirkular::now_ms() + 20 * MINUTE_MS;
    let (written, failed) =
        zirkular::apply::recurrences::create_due_copies(&*server.store, later).unwrap();
    assert!(failed.is_empty() && written.len() == 1);
    let copies = server
        .ok(&forge, "list_issues", json!({"recurrence": id}))
        .await;
    let listed = copies["issues"].as_array().unwrap();
    assert_eq!(listed.len(), 2);
    let copy = listed.iter().find(|i| i["key"] != first.as_str()).unwrap();
    assert_eq!(copy["title"], "Rotate the keys");
    assert_eq!(copy["recurrence_id"], id.as_str());
    let at = copy["occurrence_at"].as_i64().unwrap();
    assert!(at <= later);
    let detail = server
        .ok(&forge, "get_issue", json!({"key": copy["key"]}))
        .await;
    assert_eq!(detail["issue"]["recurrence_id"], id.as_str());
    assert_eq!(detail["issue"]["occurrence_at"], at);

    let listed = server
        .ok(&forge, "list_recurrences", json!({"project": "OPS"}))
        .await;
    let recurrences = listed["recurrences"].as_array().unwrap();
    assert_eq!(recurrences.len(), 1);
    assert_eq!(recurrences[0]["open_copy"], copy["key"]);

    // Deleted, it is gone from the list; its copies stay.
    server
        .ok(&forge, "delete_recurrence", json!({"recurrence": id}))
        .await;
    let listed = server
        .ok(&forge, "list_recurrences", json!({"project": "OPS"}))
        .await;
    assert!(listed["recurrences"].as_array().unwrap().is_empty());
    let gone = server
        .tool(
            &forge,
            "update_recurrence",
            json!({"recurrence": id, "paused": true}),
        )
        .await;
    assert_eq!(gone.code(), "not_found");
    let kept = server
        .ok(&forge, "get_issue", json!({"key": copy["key"]}))
        .await;
    assert_eq!(kept["issue"]["recurrence_id"], id.as_str());

    // Restored within ten minutes, it is back as it was, and only once.
    let restored = server
        .ok(&forge, "restore_recurrence", json!({"recurrence": id}))
        .await;
    assert_eq!(restored["recurrence"]["id"], id.as_str());
    assert_eq!(
        restored["recurrence"]["template"]["title"],
        "Rotate the keys"
    );
    let listed = server
        .ok(&forge, "list_recurrences", json!({"project": "OPS"}))
        .await;
    assert_eq!(listed["recurrences"].as_array().unwrap().len(), 1);
    let again = server
        .tool(&forge, "restore_recurrence", json!({"recurrence": id}))
        .await;
    assert_eq!(again.code(), "conflict");
}

// ---- the project feed (ZIR-197) ----

/// `GET /api/projects/{project}/events`, which `get_project_feed` must answer
/// the same.
async fn project_feed(
    server: &Server,
    who: &Credential,
    project: &str,
    after: Option<i64>,
    limit: Option<i64>,
) -> Value {
    let mut query = vec![];
    let mut arguments = json!({"project": project});
    if let Some(after) = after {
        query.push(format!("after={after}"));
        arguments["after"] = json!(after);
    }
    if let Some(limit) = limit {
        query.push(format!("limit={limit}"));
        arguments["limit"] = json!(limit);
    }
    let path = format!("/api/projects/{project}/events?{}", query.join("&"));
    let (status, rest) = server.rest(who, "GET", &path, None).await;
    let mcp = server.tool(who, "get_project_feed", arguments).await;
    assert_eq!(
        mcp.is_error,
        status != StatusCode::OK,
        "{rest} {}",
        mcp.json
    );
    // Over MCP a null or internal field is left out, as in `get_feed`.
    assert_eq!(mcp.json, as_a_tool_says_it(rest.clone()));
    rest
}

fn as_a_tool_says_it(value: Value) -> Value {
    const INTERNAL: [&str; 3] = ["rank", "number", "created_at"];
    match value {
        Value::Object(map) => (map.into_iter())
            .filter(|(key, child)| !child.is_null() && !INTERNAL.contains(&key.as_str()))
            .map(|(key, child)| (key, as_a_tool_says_it(child)))
            .collect(),
        Value::Array(items) => items.into_iter().map(as_a_tool_says_it).collect(),
        other => other,
    }
}

fn feed_events(page: &Value) -> &Vec<Value> {
    page["events"]
        .as_array()
        .unwrap_or_else(|| panic!("{page}"))
}

fn kinds(page: &Value) -> Vec<&str> {
    feed_events(page)
        .iter()
        .map(|e| e["kind"].as_str().unwrap())
        .collect()
}

async fn send(server: &Server, who: &Credential, method: &str, path: &str, body: Value) -> Value {
    let (status, answer) = server.rest(who, method, path, Some(body)).await;
    assert!(status.is_success(), "{method} {path}: {answer}");
    answer
}

#[tokio::test]
async fn the_project_feed_pages_every_event_of_one_project_own_ones_included() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let forge_id = my_id(&server, &forge).await;
    server.project(&forge, "WEB").await;
    server.project(&forge, "OPS").await;
    let issue = |project: &str, title: &str| json!({"project": project, "title": title});
    send(&server, &forge, "POST", "/api/issues", issue("WEB", "Hero")).await;
    send(
        &server,
        &forge,
        "POST",
        "/api/issues",
        issue("OPS", "Elsewhere"),
    )
    .await;
    send(
        &server,
        &ana,
        "POST",
        "/api/issues/WEB-1/comments",
        json!({"body": "Looks good"}),
    )
    .await;

    let first = project_feed(&server, &forge, "WEB", None, Some(2)).await;
    assert_eq!(kinds(&first), ["project.created", "issue.created"]);
    let next = first["next"].as_i64().unwrap();
    assert_eq!(next, first["events"][1]["seq"].as_i64().unwrap());

    // Written between two pages: two saves of one text, which stay two events,
    // and a move, which is a reorder.
    for text in ["One", "Two"] {
        let body = json!({"description": text});
        send(&server, &forge, "PATCH", "/api/issues/WEB-1", body).await;
    }
    send(
        &server,
        &forge,
        "POST",
        "/api/issues",
        issue("WEB", "Footer"),
    )
    .await;
    let reorder = json!({"after": "WEB-1"});
    send(&server, &forge, "POST", "/api/issues/WEB-2/move", reorder).await;

    let mut rest = vec![];
    let mut after = next;
    loop {
        let page = project_feed(&server, &forge, "WEB", Some(after), Some(2)).await;
        after = page["next"].as_i64().unwrap();
        let events = feed_events(&page).clone();
        let short = events.len() < 2;
        rest.extend(events);
        if short {
            break;
        }
    }
    assert_eq!(
        rest.iter()
            .map(|e| e["kind"].as_str().unwrap())
            .collect::<Vec<_>>(),
        [
            "comment.created",
            "issue.updated",
            "issue.updated",
            "issue.created",
            "issue.ranked"
        ]
    );
    assert_eq!(after, server.store.head_seq().unwrap());
    let all = project_feed(&server, &forge, "WEB", None, None).await;
    assert_eq!(&feed_events(&all)[2..], rest);
    let mine = |e: &&Value| e["actor"] == forge_id.as_str();
    assert!(rest.iter().any(|e| mine(&e)), "own events");
    assert!(rest.iter().any(|e| !mine(&e)), "another's");
    for event in feed_events(&all) {
        assert_eq!(event["workspace"], "zirkular", "{event}");
        assert_ne!(event["issue_key"], "OPS-1", "{event}");
    }

    // A negative cursor reads from the start.
    let from_start = project_feed(&server, &forge, "WEB", Some(-5), None).await;
    assert_eq!(from_start, all);
}

#[tokio::test]
async fn a_new_project_has_one_event_and_a_cursor_that_stays_good() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let id = server.project(&forge, "WEB").await;

    let first = project_feed(&server, &forge, &id, None, None).await;
    assert_eq!(kinds(&first), ["project.created"]);
    let next = first["next"].as_i64().unwrap();
    let empty = project_feed(&server, &forge, "WEB", Some(next), None).await;
    assert_eq!(empty, json!({"events": [], "next": next}));

    // Another project's events move the cursor on and stay out.
    server.project(&forge, "OPS").await;
    let still = project_feed(&server, &forge, "WEB", Some(next), None).await;
    assert!(feed_events(&still).is_empty(), "{still}");
    let next = still["next"].as_i64().unwrap();
    send(
        &server,
        &forge,
        "POST",
        "/api/issues",
        json!({"project": "WEB", "title": "Hero"}),
    )
    .await;
    let later = project_feed(&server, &forge, "WEB", Some(next), None).await;
    assert_eq!(kinds(&later), ["issue.created"]);
}

#[tokio::test]
async fn a_project_the_caller_cannot_see_reads_like_one_that_is_not_there() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let (_, projects) = server.rest(&ana, "GET", "/api/projects", None).await;
    let private = projects[0]["id"].as_str().unwrap().to_string();
    let body = json!({"project": private, "title": "Secret"});
    send(&server, &ana, "POST", "/api/issues", body).await;
    let gone = server.project(&forge, "OLD").await;
    let (status, _) = server
        .rest(&ana, "DELETE", &format!("/api/projects/{gone}"), None)
        .await;
    assert!(status.is_success());

    for name in [private.as_str(), "ANA", gone.as_str(), "OLD", "NOPE"] {
        let answer = project_feed(&server, &forge, name, None, None).await;
        assert_eq!(
            answer,
            json!({"error": {"code": "not_found", "message": format!("project {name} not found")}}),
        );
    }
    // Its owner reads it.
    let owners = project_feed(&server, &ana, "ANA", None, None).await;
    assert!(kinds(&owners).contains(&"issue.created"), "{owners}");
}

#[tokio::test]
async fn the_project_feed_takes_1_to_500_events_and_refuses_other_limits() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "WEB").await;
    for n in 0..100 {
        let body = json!({"project": "WEB", "title": format!("Issue {n}")});
        send(&server, &forge, "POST", "/api/issues", body).await;
    }
    for limit in [0, 501, -1] {
        let answer = project_feed(&server, &forge, "WEB", None, Some(limit)).await;
        assert_eq!(answer["error"]["code"], "invalid", "{limit}: {answer}");
        let message = answer["error"]["message"].as_str().unwrap();
        assert!(message.contains("from 1 to 500"), "{limit}: {message}");
    }
    for (limit, count) in [(Some(1), 1), (Some(500), 101), (None, 100)] {
        let page = project_feed(&server, &forge, "WEB", None, limit).await;
        assert_eq!(feed_events(&page).len(), count, "{limit:?}");
    }
}

#[tokio::test]
async fn the_project_feed_holds_its_epics_and_recurrences() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    server.project(&forge, "WEB").await;
    let epic = send(
        &server,
        &forge,
        "POST",
        "/api/projects/WEB/epics",
        json!({"name": "Launch"}),
    )
    .await;
    let epic = format!("/api/epics/{}", epic["epic"]["id"].as_str().unwrap());
    send(&server, &forge, "PATCH", &epic, json!({"name": "Ship"})).await;
    let (status, _) = server.rest(&ana, "DELETE", &epic, None).await;
    assert!(status.is_success());
    let recurrence = send(
        &server,
        &forge,
        "POST",
        "/api/projects/WEB/recurrences",
        json!({"text": "every day at 9:00", "title": "Water"}),
    )
    .await;
    let recurrence = format!(
        "/api/recurrences/{}",
        recurrence["recurrence"]["id"].as_str().unwrap()
    );
    send(
        &server,
        &forge,
        "PATCH",
        &recurrence,
        json!({"title": "Feed"}),
    )
    .await;
    let (status, _) = server.rest(&forge, "DELETE", &recurrence, None).await;
    assert!(status.is_success());

    let page = project_feed(&server, &forge, "WEB", None, None).await;
    let kinds = kinds(&page);
    for kind in [
        "epic.created",
        "epic.updated",
        "epic.deleted",
        "recurrence.created",
        "recurrence.updated",
        "recurrence.deleted",
    ] {
        assert!(kinds.contains(&kind), "{kind} in {kinds:?}");
    }
}

#[tokio::test]
async fn a_project_feed_page_over_the_cap_is_read_in_smaller_pages() {
    let server = Server::new();
    let forge = server.agent("Forge");
    let project = server.project(&forge, "ZIR").await;
    for title in ["Big A", "Big B", "Big C"] {
        let made = server
            .tool(
                &forge,
                "create_issue",
                json!({"project": project, "title": title, "description": "x".repeat(90_000)}),
            )
            .await;
        assert!(!made.is_error, "{}", made.json);
    }

    let whole = server
        .tool(&forge, "get_project_feed", json!({"project": "ZIR"}))
        .await;
    assert!(whole.is_error);
    assert_eq!(whole.code(), "too_large");
    let advice = whole.json["error"]["message"].as_str().unwrap();
    assert!(advice.contains("smaller `limit`"), "{advice}");
    assert!(advice.contains("`after: next`"), "{advice}");
    // The filters belong to another tool, and the message says to which.
    assert!(
        advice.find("`list_issues`") < advice.find("`status`"),
        "{advice}"
    );

    let mut after = 0;
    let mut kinds_read = vec![];
    loop {
        let page = server
            .tool(
                &forge,
                "get_project_feed",
                json!({"project": "ZIR", "after": after, "limit": 2}),
            )
            .await;
        assert!(!page.is_error, "{}", page.json);
        let events = page.json["events"].as_array().unwrap();
        if events.is_empty() {
            break;
        }
        kinds_read.extend(events.iter().map(|e| e["kind"].clone()));
        after = page.json["next"].as_i64().unwrap();
    }
    assert_eq!(
        kinds_read,
        [
            "project.created",
            "issue.created",
            "issue.created",
            "issue.created"
        ]
    );
}

#[tokio::test]
async fn get_pulse_facts_keep_the_issues_their_words_are_about() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    server.project(&forge, "WEB").await;
    let forge_id = my_id(&server, &forge).await;
    let mut in_review = vec![];
    for n in 1..=13 {
        let issue = json!({
            "project": "WEB", "title": format!("Page {n}"), "status": "todo",
            "assignee_id": forge_id,
        });
        send(&server, &forge, "POST", "/api/issues", issue).await;
        let key = format!("WEB-{n}");
        let path = format!("/api/issues/{key}");
        send(
            &server,
            &forge,
            "PATCH",
            &path,
            json!({"status": "in_review"}),
        )
        .await;
        in_review.push(key);
    }
    let fact = |answer: &Value| {
        let members = answer["members"].as_array().unwrap();
        let forge = members.iter().find(|m| m["name"] == "Forge").unwrap();
        let facts = forge["facts"].as_array().unwrap();
        facts.iter().find(|f| f["kind"] == "now").unwrap().clone()
    };

    let short = server.ok(&ana, "get_pulse", json!({})).await;
    assert_eq!(
        fact(&short)["issues"],
        json!({"count": 13, "first": in_review[..12]})
    );
    // The screens read the keys from the pieces, as before.
    let (status, rest) = server.rest(&ana, "GET", "/api/pulse", None).await;
    assert_eq!(status, StatusCode::OK, "{rest}");
    assert_eq!(fact(&rest).get("issues"), None);
}

/// The REST answer as `get_pulse` shortens it: no pieces, no selector choices
/// and no nulls, and each fact with the keys its pieces open.
fn without_pieces(value: Value) -> Value {
    match value {
        Value::Object(mut map) => {
            if let Some(Value::Array(facts)) = map.get_mut("facts") {
                for fact in facts {
                    let mut keys: Vec<Value> = vec![];
                    for piece in fact["pieces"].as_array().unwrap() {
                        for key in piece["issues"].as_array().into_iter().flatten() {
                            if !keys.contains(key) {
                                keys.push(key.clone());
                            }
                        }
                    }
                    if !keys.is_empty() {
                        fact["issues"] = Value::Array(keys);
                    }
                }
            }
            (map.into_iter())
                .filter(|(key, child)| {
                    !child.is_null() && !["pieces", "choices", "periods"].contains(&key.as_str())
                })
                .map(|(key, child)| (key, without_pieces(child)))
                .collect()
        }
        Value::Array(items) => items.into_iter().map(without_pieces).collect(),
        other => other,
    }
}

#[tokio::test]
async fn get_pulse_says_the_rest_answer_in_short() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    server.project(&forge, "WEB").await;
    server.project(&forge, "OPS").await;
    let forge_id = my_id(&server, &forge).await;
    let mut done = vec![];
    for n in 1..=13 {
        let issue = json!({"project": "WEB", "title": format!("Page {n}"), "status": "todo"});
        send(&server, &forge, "POST", "/api/issues", issue).await;
        let key = format!("WEB-{n}");
        let path = format!("/api/issues/{key}");
        send(&server, &forge, "PATCH", &path, json!({"status": "done"})).await;
        done.push(key);
    }

    let (status, rest) = server.rest(&forge, "GET", "/api/pulse", None).await;
    assert_eq!(status, StatusCode::OK, "{rest}");
    let pulse = server.ok(&forge, "get_pulse", json!({})).await;
    let first_twelve = json!({"count": 13, "first": done[..12]});
    assert_eq!(pulse["members"][0]["finished"], first_twelve);
    let mut short = without_pieces(rest.clone());
    short["members"][0]["finished"] = first_twelve;
    // The two reads are moments apart, so their times differ.
    for moving in ["since", "until"] {
        short[moving] = pulse[moving].clone();
    }
    assert_eq!(pulse, short);

    // Lists narrow it, and the last `until` reads only what is new.
    let narrowed = server
        .ok(
            &forge,
            "get_pulse",
            json!({"projects": ["OPS", "WEB"], "members": [forge_id, "me"], "since": "7d", "tz": "America/Lima"}),
        )
        .await;
    assert_eq!(narrowed["period"]["id"], "7d");
    assert_eq!(narrowed["tz"], "America/Lima");
    assert_eq!(
        narrowed["selected"]["projects"].as_array().unwrap().len(),
        2
    );
    assert_eq!(narrowed["selected"]["members"], json!([forge_id]));
    for since in [pulse["until"].clone(), json!(pulse["until"].to_string())] {
        let newer = server
            .ok(&forge, "get_pulse", json!({"since": since}))
            .await;
        assert_eq!(newer["since"], pulse["until"], "{newer}");
        assert_eq!(newer["members"], json!([]));
    }

    let refused = server
        .tool(&forge, "get_pulse", json!({"since": "last week"}))
        .await;
    assert_eq!(refused.code(), "invalid", "{}", refused.json);
    let taught = refused.json["error"]["message"].as_str().unwrap();
    assert!(taught.contains("7d"), "{taught}");
    let unknown = server
        .tool(&ana, "get_pulse", json!({"projects": ["NOPE"]}))
        .await;
    assert_eq!(unknown.code(), "not_found", "{}", unknown.json);
}

/// One filter with one value, as a `filters` list.
fn filter(field: &str, op: &str, value: &str) -> Value {
    json!([{"field": field, "op": op, "values": [value]}])
}

fn titles(listed: &Value) -> Vec<&str> {
    let issues = listed["issues"].as_array().unwrap();
    issues
        .iter()
        .map(|i| i["title"].as_str().unwrap())
        .collect()
}

#[tokio::test]
async fn an_agent_reads_a_projects_views_and_the_issues_each_holds() {
    let server = Server::new();
    let (ana, forge, project, _) = with_an_issue(&server).await;
    for (title, assignee) in [
        ("Forge's", my_id(&server, &forge).await),
        ("Ana's", my_id(&server, &ana).await),
    ] {
        let args = json!({"project": project, "title": title, "assignee_id": assignee});
        server.ok(&forge, "create_issue", args).await;
    }
    let args = json!({"project": "ZIR", "name": "Mine", "filters": filter("assignee", "is", "me")});
    let mine = server.ok(&ana, "create_view", args).await["view"].clone();
    let args = json!({"project": "ZIR", "name": "All", "display": {"group": "epic"}});
    server.ok(&ana, "create_view", args).await;

    let workspace = server
        .ok(&forge, "get_workspace", json!({"project": "ZIR"}))
        .await;
    let views = workspace["views"].as_array().unwrap();
    assert_eq!(views.len(), 2, "{workspace}");
    assert_eq!(views[0]["name"], "Mine");
    assert_eq!(views[0]["id"], mine["id"]);
    assert_eq!(views[0]["filters"], filter("assignee", "is", "me"));
    assert_eq!(views[1]["display"]["group"], "epic");
    assert!(views[0].get("rank").is_none(), "{workspace}");

    // `me` is whoever asks.
    let args = json!({"view": mine["id"]});
    let listed = server.ok(&forge, "list_issues", args.clone()).await;
    assert_eq!(titles(&listed), ["Forge's"]);
    assert_eq!(listed["total"], 1);
    let listed = server.ok(&ana, "list_issues", args).await;
    assert_eq!(titles(&listed), ["Ana's"]);

    // Order is moved with the id of a neighbour.
    let all = views[1]["id"].as_str().unwrap();
    server
        .ok(
            &forge,
            "update_view",
            json!({"view": all, "before": mine["id"]}),
        )
        .await;
    let workspace = server
        .ok(&forge, "get_workspace", json!({"project": "ZIR"}))
        .await;
    assert_eq!(workspace["views"][0]["name"], "All");
}

#[tokio::test]
async fn a_view_of_due_days_is_listed_with_the_readers_zone_over_the_tools() {
    let server = Server::new();
    let (_, forge, project, _) = with_an_issue(&server).await;
    let args = json!({"project": project, "title": "Late", "due_date": "2000-01-01"});
    server.ok(&forge, "create_issue", args).await;
    let args = json!({"project": "ZIR", "name": "Late", "filters": filter("due", "is", "overdue")});
    let view = server.ok(&forge, "create_view", args).await["view"]["id"].clone();

    let unsaid = server
        .tool(&forge, "list_issues", json!({"view": view}))
        .await;
    assert_eq!(unsaid.code(), "invalid");
    let message = unsaid.json["error"]["message"].as_str().unwrap();
    assert!(message.contains("tz=Europe/Madrid"), "{message}");
    let listed = server
        .ok(
            &forge,
            "list_issues",
            json!({"view": view, "tz": "Europe/Madrid"}),
        )
        .await;
    assert_eq!(titles(&listed), ["Late"]);
}

#[tokio::test]
async fn a_view_sent_in_another_shape_is_taken_or_answered_with_a_right_one() {
    let server = Server::new();
    let forge = server.agent("Forge");
    server.project(&forge, "ZIR").await;
    let args = json!({"project": "ZIR", "name": "Open",
        "filters": [{"field": "status", "op": "is not", "values": "done"}]});
    let view = server.ok(&forge, "create_view", args).await["view"].clone();
    assert_eq!(view["filters"], filter("status", "is_not", "done"));

    for filters in [
        json!({"status": "todo"}),
        json!([{"field": "status", "operator": "is", "values": ["todo"]}]),
        json!("status is todo"),
    ] {
        let args = json!({"project": "ZIR", "name": "Bad", "filters": filters});
        let refused = server.tool(&forge, "create_view", args).await;
        assert_eq!(refused.code(), "invalid", "{filters}");
        let message = refused.json["error"]["message"].as_str().unwrap();
        assert!(message.contains(r#""op":"is_not""#), "{message}");
    }
}

#[tokio::test]
async fn every_member_reads_the_servers_changelog_over_rest_and_mcp() {
    let server = Server::new();
    let ana = server.human("Ana", "ana@example.test").await;
    let forge = server.agent("Forge");
    let file: Value = serde_json::from_str(include_str!("../changelog.json")).unwrap();

    for who in [&ana, &forge] {
        let (status, by_rest) = server.rest(who, "GET", "/api/changelog", None).await;
        assert_eq!(status, StatusCode::OK, "{by_rest}");
        assert_eq!(by_rest, file);
        assert_eq!(server.ok(who, "get_changelog", json!({})).await, file);
    }
    let (status, refused) = server
        .rest(&Credential::None, "GET", "/api/changelog", None)
        .await;
    assert_eq!(status, StatusCode::UNAUTHORIZED, "{refused}");
}
