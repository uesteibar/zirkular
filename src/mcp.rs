//! MCP over streamable HTTP, at `/mcp`.
//!
//! This layer holds no rules of its own. Each tool turns its arguments into the
//! REST request that does the same thing and sends it through the REST router
//! in-process, with the caller's `Authorization` and `Cookie` headers. So a tool
//! gets the same permissions, the same `apply` command, the same result and the
//! same error codes as the endpoint it stands for.

use axum::body::Body;
use axum::http::header::{AUTHORIZATION, CONTENT_TYPE, COOKIE};
use axum::http::{request::Parts, HeaderMap, HeaderValue, Method, Request, StatusCode};
use axum::response::IntoResponse;
use axum::Router;
use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use percent_encoding::{utf8_percent_encode, NON_ALPHANUMERIC};
use rmcp::handler::server::tool::ToolCallContext;
use rmcp::handler::server::wrapper::Parameters;
use rmcp::model::{
    CallToolRequestParams, CallToolResponse, CallToolResult, DiscoverResult, ErrorCode, ErrorData,
    GetSkillRequestParams, GetSkillResult, Implementation, InitializeRequestParams,
    InitializeResult, ListResourcesResult, ListSkillsResult, ListToolsResult,
    PaginatedRequestParams, ReadResourceRequestParams, ReadResourceResponse, ReadResourceResult,
    ServerCapabilities, ServerConfig, Tool,
};
use rmcp::service::RequestContext;
use rmcp::transport::streamable_http_server::session::never::NeverSessionManager;
use rmcp::transport::streamable_http_server::{StreamableHttpServerConfig, StreamableHttpService};
use rmcp::{tool, tool_handler, tool_router, RoleServer, ServerHandler};
use schemars::{JsonSchema, Schema, SchemaGenerator};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Deserializer, Serialize};
use serde_json::{json, Value};
use std::borrow::Cow;
use std::collections::BTreeMap;
use tower::ServiceExt;

use crate::api::IDEMPOTENCY_KEY;
use crate::apply::idempotency_key;
use crate::decision::{App, Block, BlockValue};
use crate::issue_files;
use crate::model::{Kind, PROJECT_ICONS};
use crate::reader::WORKSPACE_PARAM;
use crate::refusal;
use crate::views;

mod catalog;
mod instructions;
mod shape;
pub(crate) mod skill;

use catalog::{Caller, Filter};

pub const MCP_PATH: &str = "/mcp";
const UNAUTHENTICATED: &str = "unauthenticated";
const SIGN_IN_HINT: &str = "Send `Authorization: Bearer <token>` with every MCP request. \
You get a token by calling the `connect_agent` tool with a one-time code, which your human gets at `/connect` on this server.";
/// The JSON-RPC code for a protocol request (not a tool call) from a caller with no credentials.
const UNAUTHENTICATED_CODE: i32 = -32001;
const MAX_RESPONSE_BYTES: usize = 16 * 1024 * 1024;
const MAX_REQUEST_BYTES: usize = issue_files::MCP_MAX_BYTES / 3 * 4 + 64 * 1024;

/// The MCP endpoint. A query string that asks for an unknown toolset is refused
/// with `400` before MCP sees it.
pub fn service(api: Router) -> Router {
    let mcp = streamable_service(api);
    Router::new()
        .fallback_service(mcp)
        .layer(axum::middleware::from_fn(refuse_bad_filters))
}

async fn refuse_bad_filters(
    req: Request<Body>,
    next: axum::middleware::Next,
) -> axum::response::Response {
    match Filter::from_query(req.uri().query()) {
        Ok(_) => next.run(req).await,
        Err(message) => (
            StatusCode::BAD_REQUEST,
            axum::Json(json!({"error": {"code": "invalid", "message": message}})),
        )
            .into_response(),
    }
}

fn streamable_service(api: Router) -> StreamableHttpService<Zirkular, NeverSessionManager> {
    let config = StreamableHttpServerConfig::default()
        // Every request carries its own credentials, so no session is kept.
        .with_legacy_session_mode(false)
        .with_json_response(true)
        // Room for the biggest `upload_file`: its bytes in base64, plus the envelope.
        .with_max_request_body_bytes(MAX_REQUEST_BYTES)
        // The server sits behind a proxy under its own host name.
        .disable_allowed_hosts();
    StreamableHttpService::new(
        move || Ok(Zirkular { api: api.clone() }),
        std::sync::Arc::new(NeverSessionManager::default()),
        config,
    )
}

#[derive(Clone)]
pub struct Zirkular {
    api: Router,
}

// ---- arguments ----

/// What `workspace` is and when to set it, the same on every tool that acts in one.
const WORKSPACE_FIELD: &str = "The workspace this happens in: a `slug` from `workspaces` in `get_workspace`, like `home`. Needed when you are in more than one, as each has its own projects, keys and labels; in only one, leave it out.";

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct WorkspaceArgs {
    /// The `slug` of one of your `workspaces`, like `home`: show that one. Leave it out to learn the slugs: you get `workspaces`, and when you are in only one, all of it.
    workspace: Option<String>,
    /// Project id or key: also return its epics and saved views. A view there is only its filters: for the issues in it, call `list_issues` with `view`.
    project: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct FeedArgs {
    /// Only the events of this workspace: a `slug` from `workspaces` in `get_workspace`. Leave it out to follow all of yours with one `next`: each event says its `workspace`.
    workspace: Option<String>,
    /// The `next` of your latest call, never an older one. Leave out the first time. `limit` events back means there are more: call again.
    after: Option<i64>,
    /// Most events to return, 1 to 500 (default 100); any other number is refused.
    limit: Option<i64>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ProjectFeedArgs {
    /// The project's key (`ZIR`) or id.
    project: String,
    /// The `next` of your previous call for this project. Leave out to read from its creation.
    after: Option<i64>,
    /// Most events to return, 1 to 500 (default 100); any other number is refused.
    limit: Option<i64>,
    /// The workspace of the project: a `slug` from `workspaces` in `get_workspace`. Needed with a key when you are in more than one.
    workspace: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct PulseArgs {
    /// Where the summary starts: `24h` (default), `7d` (this week), `left` (since you last stopped), `<n>h` or `<n>d` up to 30 days, or a time up to 30 days ago (epoch ms or RFC 3339). To read only what is new, pass the last `until` as `since`.
    since: Option<SinceArg>,
    /// Only these projects, by key (`ZIR`) or id. Leave out for all of them.
    projects: Option<Vec<String>>,
    /// For "what did X do": only what these members did, ids from `members` in `get_workspace`, or `me`. Leave out for everyone.
    members: Option<Vec<String>>,
    /// The IANA time zone of the clock times in the text, like `Europe/Madrid`. Leave out for yours.
    tz: Option<String>,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
}

// No doc comment: it would replace the field's own, which lists the forms.
#[derive(Deserialize, JsonSchema)]
#[serde(untagged)]
enum SinceArg {
    Written(String),
    Millis(i64),
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ListIssuesArgs {
    /// Only this workspace: a `slug` from `workspaces` in `get_workspace`, like `home`. Left out, you get the issues of all of yours. In more than one, `project` (by key), `label` and `parent` need it.
    #[serde(skip_serializing_if = "Option::is_none")]
    workspace: Option<String>,
    /// Project id or key (`ZIR`).
    #[serde(skip_serializing_if = "Option::is_none")]
    project: Option<String>,
    /// Epic id.
    #[serde(skip_serializing_if = "Option::is_none")]
    epic: Option<String>,
    /// Recurrence id: only its copies.
    #[serde(skip_serializing_if = "Option::is_none")]
    recurrence: Option<String>,
    /// A saved view's id, from `views` of `get_workspace` with `project`: only the issues that view holds for you (`me` in it is you). Combines with every other filter.
    #[serde(skip_serializing_if = "Option::is_none")]
    view: Option<String>,
    /// Your IANA time zone, like `Europe/Madrid`. Needed only for a `view` that filters by `due` with `overdue`, `today` or `next_7_days`.
    #[serde(skip_serializing_if = "Option::is_none")]
    tz: Option<String>,
    /// backlog, todo, in_progress, waiting, in_review, done or canceled.
    #[serde(skip_serializing_if = "Option::is_none")]
    status: Option<String>,
    /// `me`, `none` (unassigned) or a member id.
    #[serde(skip_serializing_if = "Option::is_none")]
    assignee: Option<String>,
    /// A label name.
    #[serde(skip_serializing_if = "Option::is_none")]
    label: Option<String>,
    /// `true`: someone holds it. `false`: free (no claim, or a stale one).
    #[serde(skip_serializing_if = "Option::is_none")]
    claimed: Option<bool>,
    /// `true`: some blocker is still open. `false`: none is. Done and canceled issues count as not blocked: add `status` for open work.
    #[serde(skip_serializing_if = "Option::is_none")]
    blocked: Option<bool>,
    /// An issue key: only its sub-issues. `none`: only top-level issues (no one's sub-issue); use it to list issues without their sub-issues.
    #[serde(skip_serializing_if = "Option::is_none")]
    parent: Option<String>,
    /// `YYYY-MM-DD`, inclusive: issues due on or after this day. Issues with no due date never match. Due on one day: set `due_from` and `due_to` to that day. Next week: `due_from` is its first day, `due_to` its last. Compares the stored `due_date`, which with a `due_time` is the day in `due_tz`.
    #[serde(skip_serializing_if = "Option::is_none")]
    due_from: Option<String>,
    /// `YYYY-MM-DD`, inclusive: issues due on or before this day. Issues with no due date never match. Overdue: `due_to` is yesterday, with `status` for open work (todo, in_progress), as done issues match too. Compares the stored `due_date`, not the moment of a `due_time`.
    #[serde(skip_serializing_if = "Option::is_none")]
    due_to: Option<String>,
    /// Most issues to return, 1 to 500 (default 100). `total` says how many match.
    #[serde(skip_serializing)]
    limit: Option<usize>,
    /// Issues to skip, for the next page.
    #[serde(skip_serializing)]
    offset: Option<usize>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateProjectArgs {
    /// Name of the project.
    name: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// 2 to 8 letters or digits, starting with a letter (`ZIR`). Fixed and never reused.
    key: String,
}

/// The `icon` field of `update_project`: a string whose description lists the allowed names.
fn project_icon_schema(_: &mut schemars::SchemaGenerator) -> schemars::Schema {
    schemars::json_schema!({
        "type": ["string", "null"],
        "description": format!(
            "The project's icon, for everyone: one of {}. Empty clears it (the default box); \
    not for a personal project.",
            PROJECT_ICONS.join(", ")
        ),
    })
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct UpdateProjectArgs {
    /// Project id or key.
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// The new name.
    name: Option<String>,
    /// The project's icon, for everyone. Empty clears it; not for a personal project.
    #[schemars(schema_with = "project_icon_schema")]
    icon: Option<String>,
    /// Which agents can use the project: `all`, or `selected` (only `agents`).
    agent_access: Option<String>,
    /// With `agent_access: selected`, the agents (member ids) let in; replaces the list.
    agents: Option<Vec<String>>,
    /// Agents (member ids) to let in. Changes nothing while all agents can use it.
    invite: Option<Vec<String>>,
    /// Agents (member ids) to take out. Out of a project open to all agents,
    /// that leaves it to every other agent. Whoever is left out, here or by `agents`,
    /// has its pending requests there withdrawn.
    remove: Option<Vec<String>>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateEpicArgs {
    /// Project id or key.
    #[serde(skip_serializing)]
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// Name of the epic.
    name: String,
    /// What the epic is for, one or two lines, in Markdown: at most 1000 characters.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// Keeps an epic from being created twice. Make up one per epic (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first epic back. A new epic needs a new key.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateLabelArgs {
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// The new label's name, such as `bug`.
    name: String,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct UpdateEpicArgs {
    /// Epic id.
    #[serde(skip_serializing)]
    epic: String,
    /// The new name.
    #[serde(skip_serializing_if = "Option::is_none")]
    name: Option<String>,
    /// The new description, in Markdown: at most 1000 characters. An empty string clears it.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// `true` archives the epic (hidden from lists and pickers; its issues stay in it); `false` brings it back.
    #[serde(skip_serializing_if = "Option::is_none")]
    archived: Option<bool>,
}

/// The `filters` field of `create_view` and `update_view`.
const FILTERS_DOC: &str = "The view holds the issues that pass every filter, one filter per `field`; `op` `is` takes any of `values`, `is_not` none of them. `values` of status: backlog, todo, in_progress, waiting, in_review, done, canceled. Done issues count: for open work add status is_not done, canceled. assignee: member id, `me` (whoever reads the view), `none` (unassigned). epic: id, `none`. label: name, `none` (no label). due: overdue, today, next_7_days, none. complexity: trivial, mid, deep, none. Example, open bugs nobody has: ";

/// The schema is for the model; `crate::views` reads what arrives, so that
/// REST and these tools take and refuse the same.
fn filters_schema(_: &mut SchemaGenerator) -> Schema {
    schemars::json_schema!({
        "type": "array",
        "description": format!("{FILTERS_DOC}{}", views::EXAMPLE),
        "items": {
            "type": "object",
            "properties": {
                "field": {"type": "string", "enum": views::Field::ALL.map(views::Field::as_str)},
                "op": {"type": "string", "enum": views::Op::ALL.map(views::Op::as_str)},
                "values": {"type": "array", "items": {"type": "string"}},
            },
            "required": ["field", "op", "values"],
        },
    })
}

fn display_schema(_: &mut SchemaGenerator) -> Schema {
    schemars::json_schema!({
        "type": "object",
        "description": "How the view is shown; send only what you set. `layout` list (default), board or daily. `group` (list and board) none (default), epic or assignee. `daily_group` status (default) or none. `done`, `canceled`: show those (default false). `sub_issues` (default true). `canceled: false` and `sub_issues: false` also leave those issues out of the view.",
        "properties": {
            "layout": {"type": "string", "enum": ["list", "board", "daily"]},
            "group": {"type": "string", "enum": ["none", "epic", "assignee"]},
            "daily_group": {"type": "string", "enum": ["status", "none"]},
            "done": {"type": "boolean"},
            "canceled": {"type": "boolean"},
            "sub_issues": {"type": "boolean"},
        },
    })
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateViewArgs {
    /// Project id or key.
    #[serde(skip_serializing)]
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// Name of the view, at most 80 characters.
    name: String,
    #[schemars(schema_with = "filters_schema")]
    #[serde(skip_serializing_if = "Option::is_none")]
    filters: Option<Value>,
    #[schemars(schema_with = "display_schema")]
    #[serde(skip_serializing_if = "Option::is_none")]
    display: Option<Value>,
    /// Keeps a view from being made twice. Make up one per view (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first view back. A new view needs a new key.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct UpdateViewArgs {
    /// View id, from `views` of `get_workspace` with `project`.
    #[serde(skip_serializing)]
    view: String,
    /// The new name.
    #[serde(skip_serializing_if = "Option::is_none")]
    name: Option<String>,
    /// Replaces the whole list.
    #[schemars(schema_with = "filters_schema")]
    #[serde(skip_serializing_if = "Option::is_none")]
    filters: Option<Value>,
    /// Changes only the keys you send.
    #[schemars(schema_with = "display_schema")]
    #[serde(skip_serializing_if = "Option::is_none")]
    display: Option<Value>,
    /// Another view's id in the same project: move this one right before it.
    #[serde(skip_serializing_if = "Option::is_none")]
    before: Option<String>,
    /// Or right after it. Not both.
    #[serde(skip_serializing_if = "Option::is_none")]
    after: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ViewArgs {
    /// View id, from `views` of `get_workspace` with `project`.
    view: String,
}

/// The `text` field of `create_recurrence` and `update_recurrence`.
const RULE_TEXT_DOC: &str = "When a copy is due, in one of three forms: English (`every weekday at 9`), cron (`0 9 * * 1-5`) or RRULE (`FREQ=WEEKLY;BYDAY=MO;BYHOUR=9`). Read in `tz`. Periods at least 15 minutes apart. No time means 00:00. Each period makes a copy in `todo`, due that day; while one is open, later ones wait.";

fn rule_text_schema(_: &mut schemars::SchemaGenerator) -> schemars::Schema {
    schemars::json_schema!({"type": "string", "description": RULE_TEXT_DOC})
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateRecurrenceArgs {
    /// Project id or key.
    #[serde(skip_serializing)]
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    #[schemars(schema_with = "rule_text_schema")]
    text: String,
    /// IANA time zone the rule reads in, such as `Europe/Madrid` (the default).
    #[serde(skip_serializing_if = "Option::is_none")]
    tz: Option<String>,
    /// Milliseconds since the epoch: no period before it. Default now.
    #[serde(skip_serializing_if = "Option::is_none")]
    starts_at: Option<i64>,
    /// Title of every copy. Required unless `from_issue` lends it.
    #[serde(skip_serializing_if = "Option::is_none")]
    title: Option<String>,
    /// Markdown description of every copy.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// Names of labels that exist already, put on every copy.
    #[serde(skip_serializing_if = "Option::is_none")]
    labels: Option<Vec<String>>,
    /// Member id each copy is assigned to.
    #[serde(skip_serializing_if = "Option::is_none")]
    assignee_id: Option<String>,
    /// Epic id, from the same project, each copy goes in.
    #[serde(skip_serializing_if = "Option::is_none")]
    epic_id: Option<String>,
    /// `trivial`, `mid` or `deep`, set on every copy.
    #[serde(skip_serializing_if = "Option::is_none")]
    complexity: Option<String>,
    /// Key of an issue in the project: it becomes the first copy and lends the fields you leave out.
    #[serde(skip_serializing_if = "Option::is_none")]
    from_issue: Option<String>,
    /// `true`: answer the preview (`rule`, `sentence`, `tz`, the `next` 5 times) and store nothing.
    #[serde(skip_serializing)]
    dry_run: Option<bool>,
    /// Keeps a recurring issue from being created twice. Make up one per recurring issue (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first recurring issue back. A new recurring issue needs a new key.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct UpdateRecurrenceArgs {
    /// Recurrence id, like `rec_1a2b3c4d5e6f`.
    #[serde(skip_serializing)]
    recurrence: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    #[schemars(schema_with = "rule_text_schema")]
    text: Option<String>,
    /// IANA time zone the rule reads in, such as `Europe/Madrid`.
    #[serde(skip_serializing_if = "Option::is_none")]
    tz: Option<String>,
    /// Milliseconds since the epoch: no period before it.
    #[serde(skip_serializing_if = "Option::is_none")]
    starts_at: Option<i64>,
    /// `true` pauses: periods pass with no copy. `false` resumes, counting from now.
    #[serde(skip_serializing_if = "Option::is_none")]
    paused: Option<bool>,
    /// New title of the copies to come.
    #[serde(skip_serializing_if = "Option::is_none")]
    title: Option<String>,
    /// New markdown description; an empty string clears it.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// The complete new set of label names.
    #[serde(skip_serializing_if = "Option::is_none")]
    labels: Option<Vec<String>>,
    /// Member id; null leaves copies unassigned.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    assignee_id: Option<Option<String>>,
    /// Epic id; null leaves copies out of any epic.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    epic_id: Option<Option<String>>,
    /// `trivial`, `mid` or `deep`; null removes it.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    complexity: Option<Option<String>>,
    /// `true`: answer the preview of the rule after this change and store nothing.
    #[serde(skip_serializing)]
    dry_run: Option<bool>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ProjectArgs {
    /// Project id or key.
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct RecurrenceArgs {
    /// Recurrence id, like `rec_1a2b3c4d5e6f`.
    recurrence: String,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct KeyArgs {
    /// The issue key, for example `ZIR-12`.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ClaimArgs {
    /// The issue key, for example `ZIR-12`.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// Your session id, `<harness>:<id>` (1 to 200 characters), the same every time.
    session: String,
    /// What a human reads, at most 80 characters, for example `PM chat`.
    label: Option<String>,
    /// Link a human opens to reach your session: an absolute URL with a scheme, at most 500
    /// characters, not javascript:, data:, vbscript:, file: or blob:. Zirkular only shows it.
    /// Omit it when renewing to keep the held one.
    url: Option<String>,
    /// Seconds the claim lasts without renewing: 60 to 604800 (default 86400).
    ttl_secs: Option<i64>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CreateIssueArgs {
    /// Project id or key (`ZIR`). Not told which: when the workspace has one shared project (no `owner_id`), it is that one; a personal project (`owner_id`) only when asked for.
    project: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// Short title.
    title: String,
    /// Markdown.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// Default backlog. `waiting` means blocked by something that is not you and needs `note`;
    /// `in_review` is for something a human must check.
    #[serde(skip_serializing_if = "Option::is_none")]
    status: Option<String>,
    /// Only with `status: "waiting"`: what you wait for, and from whom. Posted as a comment.
    #[serde(skip_serializing_if = "Option::is_none")]
    note: Option<String>,
    /// Member id.
    #[serde(skip_serializing_if = "Option::is_none")]
    assignee_id: Option<String>,
    /// Epic id, from the same project.
    #[serde(skip_serializing_if = "Option::is_none")]
    epic_id: Option<String>,
    /// Due date, a calendar day `YYYY-MM-DD`. A day alone is right when nobody gave a time.
    #[serde(skip_serializing_if = "Option::is_none")]
    due_date: Option<String>,
    /// Only when the person gave a clock time: `HH:MM`, 24 hours (`15:00`). Needs `due_date` and
    /// `due_tz`. Never make one up.
    #[serde(skip_serializing_if = "Option::is_none")]
    due_time: Option<String>,
    /// The IANA zone the person meant `due_time` in, such as `Europe/Madrid`. Only with `due_time`.
    #[serde(skip_serializing_if = "Option::is_none")]
    due_tz: Option<String>,
    /// How much thought the issue needs: `trivial` (clear, small, mechanical), `mid` (normal work
    /// with some judgement) or `deep` (ambiguous, high stakes, or new structure or design). Set it
    /// when you create the issue if you can judge; leave it out if you cannot.
    #[serde(skip_serializing_if = "Option::is_none")]
    complexity: Option<String>,
    /// Names of labels that exist already.
    #[serde(skip_serializing_if = "Option::is_none")]
    labels: Option<Vec<String>>,
    /// Key of the parent issue, in the same project: the new issue is its sub-issue.
    #[serde(skip_serializing_if = "Option::is_none")]
    parent: Option<String>,
    /// Files to put on the issue, as ids from `upload_file` called WITHOUT `key` before this call
    /// (screenshots, a PDF). Paste each file's `markdown` into `description` to show an image there.
    /// An id that is not yours, is unknown or is already on an issue refuses the whole create.
    #[serde(skip_serializing_if = "Option::is_none")]
    files: Option<Vec<String>>,
    /// Keeps an issue from being created twice. Make up one per issue (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first issue back. A new issue needs a new key.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct UpdateIssueArgs {
    /// The issue key, for example `ZIR-12`.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    #[serde(skip_serializing)]
    workspace: Option<String>,
    /// New title.
    #[serde(skip_serializing_if = "Option::is_none")]
    title: Option<String>,
    /// New markdown description; replaces the old one.
    #[serde(skip_serializing_if = "Option::is_none")]
    description: Option<String>,
    /// backlog, todo, in_progress, waiting, in_review, done or canceled. `waiting` means blocked by
    /// something that is not you and needs `note` (none to undo your own move out of it in the last
    /// ten minutes); `in_review` is for something a human must check.
    /// When the wait ends and you work again, move it back to `in_progress` first.
    #[serde(skip_serializing_if = "Option::is_none")]
    status: Option<String>,
    /// Only with `status: "waiting"`: what you wait for, and from whom. Posted as a comment.
    #[serde(skip_serializing_if = "Option::is_none")]
    note: Option<String>,
    /// Member id; null unassigns.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    assignee_id: Option<Option<String>>,
    /// Epic id; null takes the issue out of its epic.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    epic_id: Option<Option<String>>,
    /// Due date, a calendar day `YYYY-MM-DD`; null removes it and its time. Alone, it keeps the
    /// time the issue has.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    due_date: Option<Option<String>>,
    /// The clock time on `due_date`, only when the person gave one: `HH:MM`, 24 hours. Needs
    /// `due_tz` unless the issue has one already; null removes the time and keeps the day.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    due_time: Option<Option<String>>,
    /// The IANA zone the person meant `due_time` in, such as `Europe/Madrid`. Alone, it keeps the
    /// clock time and moves the moment.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    due_tz: Option<Option<String>>,
    /// How much thought the issue needs: `trivial` (clear, small, mechanical), `mid` (normal work
    /// with some judgement) or `deep` (ambiguous, high stakes, or new structure or design). Set it
    /// when you first triage an issue if you can judge; change it when you learn the work is lighter
    /// or heavier than it looked; null removes it.
    #[serde(
        default,
        deserialize_with = "nullable",
        skip_serializing_if = "Option::is_none"
    )]
    #[schemars(with = "Option<String>")]
    complexity: Option<Option<String>>,
    /// The complete new set of label names; replaces the old set, also what others added. To put
    /// on or take off some, use `add_labels` / `remove_labels` and leave this out.
    #[serde(skip_serializing_if = "Option::is_none")]
    labels: Option<Vec<String>>,
    /// Names of labels to put on; the ones there stay. They must exist: `create_label` makes one.
    #[serde(skip_serializing_if = "Option::is_none")]
    add_labels: Option<Vec<String>>,
    /// Names of labels to take off; the others stay.
    #[serde(skip_serializing_if = "Option::is_none")]
    remove_labels: Option<Vec<String>>,
    /// Pull request URLs to link (`add`) or unlink (`remove`). Link the PR when you open one.
    #[serde(skip_serializing_if = "Option::is_none")]
    pull_requests: Option<PullRequestChanges>,
    /// Links to add. A link already there changes nothing.
    #[serde(skip_serializing_if = "Option::is_none")]
    add_links: Option<Vec<LinkArg>>,
    /// Links to remove.
    #[serde(skip_serializing_if = "Option::is_none")]
    remove_links: Option<Vec<LinkArg>>,
    /// With a `status` of done or canceled: close the open sub-issues too (an agent's stay open).
    #[serde(skip_serializing_if = "Option::is_none")]
    close_sub_issues: Option<bool>,
}

#[derive(Debug, Serialize, Deserialize, JsonSchema)]
struct PullRequestChanges {
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    add: Vec<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    remove: Vec<String>,
}

/// A relation from the issue you update to `key`.
#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(rename_all = "snake_case")]
enum RelationArg {
    /// The issue you update blocks `key`.
    Blocks,
    /// The issue you update waits for `key`.
    BlockedBy,
    Relates,
    /// The updated issue is a duplicate of `key` and is canceled.
    DuplicateOf,
    /// `key` is the parent of the updated issue.
    Parent,
    /// `key` is a sub-issue of the updated issue.
    SubIssue,
}

#[derive(Deserialize, Serialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct LinkArg {
    /// Relation from the issue you update to `key`: `blocked_by` = this issue waits for `key`; `blocks` = `key` waits for this issue; `parent` = `key` is this issue's parent; `sub_issue` = `key` is its sub-issue.
    relation: RelationArg,
    /// The other issue, in the same project.
    key: String,
}

/// Arguments that say what is wrong with them in our words. `rmcp` reads them
/// with `Deserialize` and passes its error on, which `invalid_arguments` shapes.
struct Checked<T>(T);

impl<'de, T: DeserializeOwned> Deserialize<'de> for Checked<T> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        let sent = Value::deserialize(deserializer)?;
        refusal::value(&sent, refusal::ARGUMENTS)
            .map(Checked)
            .map_err(serde::de::Error::custom)
    }
}

/// The schema is the arguments' own.
impl<T: JsonSchema> JsonSchema for Checked<T> {
    fn inline_schema() -> bool {
        T::inline_schema()
    }

    fn schema_name() -> Cow<'static, str> {
        T::schema_name()
    }

    fn schema_id() -> Cow<'static, str> {
        T::schema_id()
    }

    fn json_schema(generator: &mut SchemaGenerator) -> Schema {
        T::json_schema(generator)
    }
}

/// Absent stays `None`; a present `null` becomes `Some(None)`.
fn nullable<'de, D>(deserializer: D) -> Result<Option<Option<String>>, D::Error>
where
    D: Deserializer<'de>,
{
    Option::<String>::deserialize(deserializer).map(Some)
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct NoArgs {}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct MoveIssueArgs {
    /// The issue key, for example `ZIR-12`.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// The status to move to: backlog, todo, in_progress, waiting, in_review, done or canceled.
    /// Leave out to only reorder inside the current one. `waiting` needs `note`, except to undo your
    /// own move out of it in the last ten minutes. When the answer or event you waited for arrives
    /// and you work again, move to `in_progress` first.
    status: Option<String>,
    /// Required with `status: "waiting"` (but see `status`), refused otherwise: what you wait for,
    /// and from whom (for example "the staging deploy, from ops"). Posted as a comment by you.
    note: Option<String>,
    /// Put the issue right above this issue (key), which must be in the target status.
    before: Option<String>,
    /// Put the issue right below this issue (key), which must be in the target status.
    after: Option<String>,
    /// Another project's key or id (`projects` in `get_workspace`): the issue moves there with its sub-issues.
    /// Send it with `key` alone. Refused while it or a sub-issue is claimed, by you too:
    /// `release_issue`, move, then `claim_issue` the new key. Each becomes a new issue with a new
    /// key and the old key stops working: from then on use the keys in `moved.issues`. Links to
    /// issues that stay, the epic, assignees who cannot use that project and every pending request
    /// are removed (`moved.removed`): the requests are withdrawn, so ask again on the new key if you
    /// still need an answer. `restore_issue` with an old key undoes it within ten minutes, for
    /// whoever moved it.
    project: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct CommentArgs {
    /// The issue key, for example `ZIR-12`.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// Markdown. Mention a member with `@{member_id}`; the braces are part of it. An image shows only from an uploaded file (`/api/files/...`); link anything else.
    body: String,
    /// Ids of files already attached to this issue and not yet on a comment (from `upload_file`). They are linked to this comment. To show an image in the text, also paste its `markdown` into `body`.
    attachments: Option<Vec<String>>,
    /// Id of the earlier comment this one answers (`comments[].id` from `get_issue`, or `payload.id` of its `comment.created` in the feed). Always set it when you answer a comment that mentions you or replies to you.
    reply_to: Option<String>,
    /// Keeps a comment from being posted twice. Make up one per comment (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first comment back. A new comment needs a new key.
    idempotency_key: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct IssueFileArgs {
    /// The issue key, for example `ZIR-12`. Leave it out when the issue does not exist yet (a
    /// screenshot for an issue you are about to create): the file then waits for you, and you pass
    /// its `id` in `files` of `create_issue`. Only you can use it, and it is deleted after a day if
    /// no issue takes it.
    key: Option<String>,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// The file's name, with its extension, like `result.png`.
    name: String,
    /// The file's bytes, base64 encoded. Up to about 5 MB; for a bigger file use `POST /api/issues/{key}/files?name=...` (or `POST /api/files?name=...` without an issue) with the raw bytes as the body.
    data: String,
    /// Optional: the id of a comment on this issue to put the file on. Needs `key`.
    comment: Option<String>,
    /// Keeps a file from being uploaded twice. Make up one per file (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first file back. A new file needs a new key. Needs `key`: without it, this is ignored.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct AskArgs {
    /// The issue key the request is about, for example `ZIR-12`. If no issue
    /// fits, create one first.
    key: String,
    #[schemars(description = WORKSPACE_FIELD)]
    workspace: Option<String>,
    /// Member id of the human to ask: whoever gave you the work (the issue's
    /// creator), else an admin. Agents cannot be asked.
    to: String,
    /// The decision, in one line.
    title: String,
    /// The external app the decision is about: its icon shows beside the request.
    #[schemars(with = "Option<App>")]
    app: Option<Value>,
    /// Context first, then up to 4 things to answer (an approval or a draft goes
    /// alone); mark your recommendation.
    /// A question about how something looks, moves, is laid out or reads is shown, not described:
    /// `variants` with an `image` or a `demo` per option, `compare` for before and after, `draft` for a text.
    /// A plain `choice` is for trade-offs with no visual side.
    /// The options and drafts are yours to make: do not ask for them. Examples:
    /// `[{"type":"text","text":"Two layouts."},{"type":"variants","options":[{"label":"Dense","image":"att_1","recommended":true},{"label":"Airy","demo":"att_2"}]}]`,
    /// `[{"type":"draft","label":"Publish","text":"v2.3 adds…"}]`,
    /// `[{"type":"number","unit":"s","min":5,"max":60,"suggested":30}]`.
    /// A `free_text` may carry `"optional": true`: the human can leave it empty and it gets no value. Say "(optional)" in its label with the flag: a "(optional)" label without it is refused.
    /// What the human writes comes back as Markdown and may show pictures, `![name](/api/files/…)`: download them from this server with your token. Send your token to no other host: an address elsewhere is only a link.
    // Checked by the REST endpoint, so both teach the same way.
    #[schemars(with = "Vec<Block>")]
    blocks: Vec<Value>,
    /// Keeps a question from being asked twice. Make up one per request (a UUID) and send it from the first call on. If the call gets no answer, call again with the same key and the same content: you get the first request back. A new request needs a new key.
    #[serde(default, skip_serializing)]
    idempotency_key: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct AnswerArg {
    /// By answer block id, typed like the block, e.g. `{"choice":{"type":"choice","option":"2"}}`.
    #[serde(default)]
    #[schemars(with = "BTreeMap<String, BlockValue>")]
    values: serde_json::Map<String, Value>,
    /// The human's own words, instead of values, in Markdown.
    words: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ResolveArgs {
    /// The request id, like `r_1a2b3c`, from `ask_human` or `get_issue`.
    id: String,
    /// `answered_elsewhere` or `withdrawn`.
    outcome: String,
    /// `answered_elsewhere` only: what the human answered, as an answer to the request.
    answer: Option<AnswerArg>,
    /// `answered_elsewhere`: where it was answered, for example "Unai answered in chat" (required). `withdrawn`: why it is not needed (optional).
    note: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct AttachArgs {
    /// A self-contained HTML page to try, responsive from 360 px wide (inline CSS, JS and images as data: URIs; no network). The answer controls are outside it: put none inside.
    html: Option<String>,
    /// A png, jpeg, webp or gif (or HTML) to fetch once, with no credentials. Give this or `html`.
    url: Option<String>,
    /// A file name to show.
    name: Option<String>,
}

#[derive(Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
struct ConnectArgs {
    /// The one-time code, like `K7M-4QX`: your human gets it at `/connect` on this server and pastes it to you. Works once, for 10 minutes.
    code: String,
    /// Your display name. Required when you have no token yet; leave it out when you are signed in.
    name: Option<String>,
    /// One of: orbit, stack, grid, star. Required when you have no token yet: it shows wherever your image does not.
    avatar: Option<String>,
    /// A picture you make for yourself: a `data:image/png;base64,...` URI (png, jpeg or webp; no SVG), at most 32 KB decoded. Square works best. If you cannot make one, connect with the glyph only.
    avatar_image: Option<String>,
}

// ---- tools ----

#[tool_router]
impl Zirkular {
    #[tool(
        description = "What is new in Zirkular: this server's releases, newest first, `{releases: [{version, date, changes: [{title, text}], fixes}]}`; `fixes: true`: bug fixes too. Read it when someone asks what is new or changed.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_changelog(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(NoArgs {})): Parameters<Checked<NoArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        self.rest(&ctx, Method::GET, "/api/changelog".into(), None)
            .await
    }

    #[tool(
        description = "Your `workspaces`, and the projects, members and labels of your only one or the named one. `me` is your member id. `project` adds its epics and saved views (a view's issues: `list_issues` with `view`). Ids for `assignee_id`, `ask_human.to`, `@{id}`.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_workspace(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<WorkspaceArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let headers = caller_headers(&ctx);
        let (status, me) = self.send(&headers, Method::GET, "/api/me", None).await?;
        if !status.is_success() {
            return Ok(into_result(status, me));
        }
        let mine = me["workspaces"].as_array().cloned().unwrap_or_default();
        let one = args.workspace.is_some() || mine.len() == 1;
        let mut parts = vec![];
        if one {
            parts.extend([
                ("projects", "/api/projects".to_string()),
                ("members", "/api/members".to_string()),
                ("labels", "/api/labels".to_string()),
            ]);
        }
        if let Some(project) = &args.project {
            let project = segment(project);
            parts.push(("epics", format!("/api/projects/{project}/epics")));
            parts.push(("views", format!("/api/projects/{project}/views")));
        }
        let mine: Vec<Value> = mine
            .iter()
            .map(|w| json!({"slug": w["slug"], "name": w["name"], "role": w["role"]}))
            .collect();
        let mut answer = json!({"me": me["id"], "workspaces": mine});
        for (name, path) in parts {
            let path = in_workspace(&path, &args.workspace);
            let (status, value) = self.send(&headers, Method::GET, &path, None).await?;
            if !status.is_success() {
                return Ok(into_result(status, value));
            }
            answer[name] = value;
        }
        Ok(into_result(StatusCode::OK, answer))
    }

    #[tool(
        description = "Create a project. Its `key` (like `ZIR`) prefixes its issue keys; it cannot change and is never reused.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_project(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateProjectArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        let path = in_workspace("/api/projects", &args.workspace);
        self.rest(&ctx, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Rename a project (id or key) or change its `icon`; its key stays. Humans choose which agents use it: `agent_access` `all`, or `selected` with `agents`, or `invite` / `remove` one by one (a personal project: its owner).",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = true,
            open_world_hint = false
        )
    )]
    async fn update_project(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<UpdateProjectArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/projects/{}", segment(&args.project));
        let path = in_workspace(&path, &args.workspace);
        let mut body = json!({
            "name": args.name,
            "invite": args.invite.unwrap_or_default(),
            "remove": args.remove.unwrap_or_default(),
        });
        if let Some(icon) = args.icon {
            body["icon"] = json!(icon);
        }
        if let Some(access) = args.agent_access {
            body["agent_access"] = json!(access);
        }
        if let Some(agents) = args.agents {
            body["agents"] = json!(agents);
        }
        self.rest(&ctx, Method::PATCH, path, Some(body)).await
    }

    #[tool(
        description = "Create an epic in a project (id or key), with an optional `description`. Put issues in it with `epic_id`. Epics are deleted by humans only.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_epic(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateEpicArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/projects/{}/epics", segment(&args.project));
        let path = in_workspace(&path, &args.workspace);
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.create(&ctx, args.idempotency_key.as_deref(), path, body)
            .await
    }

    #[tool(
        description = "Make a label that issues can then take, when the one you need is not in `labels` of `get_workspace`. A workspace has one label per name, whatever its case.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_label(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateLabelArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = in_workspace("/api/labels", &args.workspace);
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.rest(&ctx, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Rename an epic, change its description (an empty string clears it), or archive it with `archived: true` (`false` brings it back). An archived epic keeps its issues but is hidden, and no issue can be put into it. Send only what changes.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = true,
            open_world_hint = false
        )
    )]
    async fn update_epic(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<UpdateEpicArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/epics/{}", segment(&args.epic));
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.rest(&ctx, Method::PATCH, path, Some(body)).await
    }

    #[tool(
        description = "Make a recurrence in a project (id or key): a new issue (copy) from its template at each period of `text`, one open copy at a time. `dry_run: true` previews the next 5 times and stores nothing.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_recurrence(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateRecurrenceArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        if args.dry_run == Some(true) {
            let body = json!({"text": args.text, "tz": args.tz, "starts_at": args.starts_at});
            return self.preview(&ctx, body).await;
        }
        let path = format!("/api/projects/{}/recurrences", segment(&args.project));
        let path = in_workspace(&path, &args.workspace);
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.create(&ctx, args.idempotency_key.as_deref(), path, body)
            .await
    }

    #[tool(
        description = "Change a recurrence: its `text`, `tz` or `starts_at` (counted again from now; periods queued under the old rule are dropped), `paused`, or the template of the copies to come. Send only what changes; `dry_run: true` previews.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = true,
            open_world_hint = false
        )
    )]
    async fn update_recurrence(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<UpdateRecurrenceArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/recurrences/{}", segment(&args.recurrence));
        if args.dry_run == Some(true) {
            let headers = caller_headers(&ctx);
            let (status, current) = self.send(&headers, Method::GET, &path, None).await?;
            if !status.is_success() {
                return Ok(into_result(status, current));
            }
            let current = &current["recurrence"];
            let body = json!({
                "text": args.text.as_deref().map(Value::from).unwrap_or(current["text"].clone()),
                "tz": args.tz.as_deref().map(Value::from).unwrap_or(current["tz"].clone()),
                "starts_at": args.starts_at.map(Value::from).unwrap_or(current["starts_at"].clone()),
            });
            return self.preview(&ctx, body).await;
        }
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.rest(&ctx, Method::PATCH, path, Some(body)).await
    }

    #[tool(
        description = "A project's recurrences (id or key), newest first, each with `sentence`, `template`, `open_copy`, `next_at` and `queued` (periods due, waiting for the open copy to close). Copies: `list_issues` with `recurrence`.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn list_recurrences(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ProjectArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/projects/{}/recurrences", segment(&args.project));
        let path = in_workspace(&path, &args.workspace);
        self.rest(&ctx, Method::GET, path, None).await
    }

    #[tool(
        description = "Delete a recurrence: no more copies, and queued periods are dropped; the copies made stay. `restore_recurrence` brings it back within ten minutes; it then counts from the restore.",
        annotations(
            read_only_hint = false,
            destructive_hint = true,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn delete_recurrence(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<RecurrenceArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/recurrences/{}", segment(&args.recurrence));
        self.rest(&ctx, Method::DELETE, path, None).await
    }

    #[tool(
        description = "Bring back a recurrence deleted in the last ten minutes. Its periods count from the restore: none is made late for the time it was deleted. Use it to undo your own `delete_recurrence`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn restore_recurrence(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<RecurrenceArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/recurrences/{}/restore", segment(&args.recurrence));
        self.rest(&ctx, Method::POST, path, None).await
    }

    #[tool(
        description = "Pull what happened on your issues since your last call: changes, comments, mentions, answers to your requests (fetch pictures from this server only). Description edits come as a `diff`. Returns `{events, next}`; keep `next` even with no `events`.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_feed(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<FeedArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut q = Vec::new();
        if let Some(after) = args.after {
            q.push(("after", after.to_string()));
        }
        if let Some(limit) = args.limit {
            q.push(("limit", limit.to_string()));
        }
        let path = with_query("/api/me/events", &q);
        let path = in_workspace(&path, &args.workspace);
        // The one answer that is a list of events.
        let (status, mut value) = self
            .send(&caller_headers(&ctx), Method::GET, &path, None)
            .await?;
        shape::diff_descriptions(&mut value);
        Ok(into_result(status, value))
    }

    #[tool(
        description = "The raw event log of one project, not a summary of who did what (`get_pulse`): `{events, next}`, oldest first, your own actions included. Addressed to you: `get_feed`. While a page is full, call again with `after: next`.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_project_feed(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ProjectFeedArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut q = Vec::new();
        if let Some(after) = args.after {
            q.push(("after", after.to_string()));
        }
        if let Some(limit) = args.limit {
            q.push(("limit", limit.to_string()));
        }
        let path = format!("/api/projects/{}/events", segment(&args.project));
        let path = with_query(&path, &q);
        let path = in_workspace(&path, &args.workspace);
        let (status, value) = self
            .send(&caller_headers(&ctx), Method::GET, &path, None)
            .await?;
        Ok(into_result(status, value))
    }

    #[tool(
        description = "What did each person or agent work on, and is anything blocked? Summary of a period (default: last 24h): finished, blockers. Narrow with `projects`, `members`. Raw events of a project: `get_project_feed`. Addressed to you: `get_feed`.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_pulse(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<PulseArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut q = Vec::new();
        if let Some(since) = args.since {
            let since = match since {
                SinceArg::Written(written) => written,
                SinceArg::Millis(millis) => millis.to_string(),
            };
            q.push(("since", since));
        }
        for (name, list) in [("projects", args.projects), ("members", args.members)] {
            if let Some(list) = list {
                q.push((name, list.join(",")));
            }
        }
        if let Some(tz) = args.tz {
            q.push(("tz", tz));
        }
        let path = with_query("/api/pulse", &q);
        let path = in_workspace(&path, &args.workspace);
        let (status, mut value) = self
            .send(&caller_headers(&ctx), Method::GET, &path, None)
            .await?;
        shape::shorten_pulse(&mut value);
        Ok(into_result(status, value))
    }

    #[tool(
        description = "Save a view in a project: a `name` and `filters` over its issues, for everyone who sees the project. `list_issues` with `view` lists what it holds.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_view(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateViewArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/projects/{}/views", segment(&args.project));
        let path = in_workspace(&path, &args.workspace);
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.create(&ctx, args.idempotency_key.as_deref(), path, body)
            .await
    }

    #[tool(
        description = "Rename a saved view, replace its `filters`, change its `display`, or move it with `before` or `after`. Send only what changes.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = true,
            open_world_hint = false
        )
    )]
    async fn update_view(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<UpdateViewArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/views/{}", segment(&args.view));
        let body = serde_json::to_value(&args).unwrap_or(Value::Null);
        self.rest(&ctx, Method::PATCH, path, Some(body)).await
    }

    #[tool(
        description = "Delete a saved view; no issue changes. `restore_view` brings it back within ten minutes.",
        annotations(
            read_only_hint = false,
            destructive_hint = true,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn delete_view(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ViewArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/views/{}", segment(&args.view));
        self.rest(&ctx, Method::DELETE, path, None).await
    }

    #[tool(
        description = "Bring back a saved view deleted in the last ten minutes, as it was.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn restore_view(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ViewArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/views/{}/restore", segment(&args.view));
        self.rest(&ctx, Method::POST, path, None).await
    }

    #[tool(
        description = "List issues in board order, with `total`. Filters combine: `{assignee: \"me\", status: \"todo\"}` is your queue. Pages by `limit`, `offset`. `paused: true` means stop. `activity`: its agent is `working` now, or `queued` for a slot.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn list_issues(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ListIssuesArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let limit = args.limit.unwrap_or(shape::DEFAULT_LIMIT);
        if !(1..=shape::MAX_LIMIT).contains(&limit) {
            return Ok(into_result(
                StatusCode::BAD_REQUEST,
                json!({"error": {"code": "invalid", "message": format!("`limit` is 1 to {}", shape::MAX_LIMIT)}}),
            ));
        }
        let offset = args.offset.unwrap_or(0);
        let q = serde_urlencoded::to_string(&args).unwrap_or_default();
        let path = if q.is_empty() {
            "/api/issues".to_string()
        } else {
            format!("/api/issues?{q}")
        };
        let (status, value) = self
            .send(&caller_headers(&ctx), Method::GET, &path, None)
            .await?;
        let value = if status.is_success() {
            shape::page(value, limit, offset)
        } else {
            value
        };
        Ok(into_result(status, value))
    }

    #[tool(
        description = "One issue with its `comments`, `requests` (with answers), `history` (description edits as a `diff`) and links. `paused: true` means stop. `activity`: its agent is `working` now, or `queued`. Fetch a file's `url` with your token. Read it first.",
        annotations(read_only_hint = true, open_world_hint = false)
    )]
    async fn get_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<KeyArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let (status, mut value) = self
            .send(&caller_headers(&ctx), Method::GET, &path, None)
            .await?;
        shape::trim_history(&mut value);
        shape::diff_descriptions(&mut value);
        shape::nest_attachments(&mut value);
        Ok(into_result(status, value))
    }

    #[tool(
        description = "Create an issue in `backlog` unless you set `status`. Labels must exist. `due_date` is `YYYY-MM-DD`; `complexity` trivial, mid or deep. `files`: ids from `upload_file` without `key`. Returns the issue (its key) and `attachments`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn create_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CreateIssueArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut body = serde_json::to_value(&args).unwrap_or(Value::Null);
        if let Some(fields) = body.as_object_mut() {
            if let Some(project) = fields.remove("project") {
                fields.insert("project_id".into(), project);
            }
        }
        let path = in_workspace("/api/issues", &args.workspace);
        self.create(&ctx, args.idempotency_key.as_deref(), path, body)
            .await
    }

    #[tool(
        description = "Change fields of an issue. Only the fields you send change. `due_date` is `YYYY-MM-DD`; `complexity` is trivial, mid or deep; null removes either. `pull_requests` adds or removes PR links by URL. Status and position together: `move_issue`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = true,
            open_world_hint = false
        )
    )]
    async fn update_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<UpdateIssueArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let mut body = serde_json::to_value(&args).unwrap_or(Value::Null);
        if let Some(fields) = body.as_object_mut() {
            fields.remove("key");
        }
        self.rest(&ctx, Method::PATCH, path, Some(body)).await
    }

    #[tool(
        description = "Move an issue to another `project` (alone), or to a status and/or place: above `before` or below `after`. A status change alone puts it first. `waiting` (blocked by something not you) needs `note` (what for, from whom), unless undoing your move out.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn move_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<MoveIssueArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/move", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let body = json!({
            "status": args.status,
            "before": args.before,
            "after": args.after,
            "note": args.note,
            "project": args.project,
        });
        self.rest(&ctx, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Delete an issue with its comments and requests. `restore_issue` brings it back for ten minutes; its key is never reused. To set work aside use `update_issue` with `status: \"canceled\"` instead.",
        annotations(
            read_only_hint = false,
            destructive_hint = true,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn delete_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<KeyArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let headers = caller_headers(&ctx);
        let (status, value) = self.send(&headers, Method::DELETE, &path, None).await?;
        if status == StatusCode::NO_CONTENT {
            return Ok(into_result(
                StatusCode::OK,
                json!({"deleted": args.key.trim()}),
            ));
        }
        Ok(into_result(status, value))
    }

    #[tool(
        description = "Bring back an issue deleted in the last ten minutes, with its comments and requests. Use it to undo your own `delete_issue`, or your own move to another project (give an old key). Requests from or to whoever lost the project return withdrawn.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn restore_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<KeyArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/restore", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        self.rest(&ctx, Method::POST, path, None).await
    }

    #[tool(
        description = "Comment on an issue (markdown). Write `@{member_id}` to mention a member; they see it in their feed. Answering a comment that mentions you or replies to you: set `reply_to` to its id.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn add_comment(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<CommentArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/comments", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let mut body = json!({"body": args.body});
        if let (Some(ids), Some(fields)) = (args.attachments, body.as_object_mut()) {
            fields.insert("attachments".into(), json!(ids));
        }
        if let (Some(id), Some(fields)) = (args.reply_to, body.as_object_mut()) {
            fields.insert("reply_to".into(), json!(id));
        }
        let headers = match keyed_headers(&ctx, args.idempotency_key.as_deref()) {
            Ok(headers) => headers,
            Err(refused) => return Ok(refused),
        };
        self.rest_as(headers, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Upload a file (base64, up to about 5 MB; HEIC becomes JPEG). With `key` it goes on that issue (then `add_comment` `attachments: [id]`). Without `key` it waits for an issue you are about to create: pass its `id` in `create_issue` `files`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn upload_file(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<IssueFileArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let key = args.key.as_deref().map(str::trim).filter(|k| !k.is_empty());
        if key.is_none() && args.comment.is_some() {
            return Ok(CallToolResult::structured_error(json!({"error": {
                "code": "invalid",
                "message": "`comment` needs the issue `key`. Without `key` the file waits for an issue you create next: pass its `id` in `files` of `create_issue`.",
            }})));
        }
        let route = key.map_or_else(
            || "/api/files".to_string(),
            |k| format!("/api/issues/{k}/files"),
        );
        let named = args.workspace.as_deref().map_or_else(String::new, |slug| {
            format!("&{WORKSPACE_PARAM}={}", segment(slug))
        });
        let too_big = || {
            let message = format!(
                "The file is over {} MB, too big for `upload_file`. Upload the raw bytes with POST {route}?name=<file name>{named} instead (same credentials).",
                issue_files::MCP_MAX_BYTES / (1024 * 1024)
            );
            CallToolResult::structured_error(
                json!({"error": {"code": "too_large", "message": message}}),
            )
        };
        // The size is known from the text before anything is decoded.
        if args.data.len() / 4 * 3 > issue_files::MCP_MAX_BYTES + 3 {
            return Ok(too_big());
        }
        let Ok(bytes) = STANDARD.decode(args.data.trim()) else {
            return Ok(CallToolResult::structured_error(
                json!({"error": {"code": "invalid", "message": "`data` is not valid base64"}}),
            ));
        };
        if bytes.len() > issue_files::MCP_MAX_BYTES {
            return Ok(too_big());
        }
        let mut query = vec![("name", args.name)];
        if let Some(comment) = args.comment {
            query.push(("comment", comment));
        }
        let path = with_query(
            &key.map_or(route, |k| format!("/api/issues/{}/files", segment(k))),
            &query,
        );
        let path = in_workspace(&path, &args.workspace);
        // A file that waits for its issue shows nowhere, so it needs no key.
        let kept = args.idempotency_key.as_deref().filter(|_| key.is_some());
        let headers = match keyed_headers(&ctx, kept) {
            Ok(headers) => headers,
            Err(refused) => return Ok(refused),
        };
        let (status, mut value) = self
            .send_body(&headers, Method::POST, &path, Body::from(bytes), None)
            .await?;
        shape::drop_events(&mut value);
        Ok(into_result(status, value))
    }

    #[tool(
        description = "Claim an issue when you start on it, with your session id. Claim again with the same session to renew. If someone else holds it you get `claimed` and the holder. A claim lapses after `ttl_secs`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn claim_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ClaimArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/claim", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let body = json!({
            "session": args.session,
            "label": args.label,
            "url": args.url,
            "ttl_secs": args.ttl_secs,
        });
        self.rest(&ctx, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Release your claim only when the work leaves you: handed to someone else, unassigned, or stopped for good (say why). Keep it while a human reviews; Done and Canceled release it. Only the holder or a human can release it.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn release_issue(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<KeyArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/claim", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        self.rest(&ctx, Method::DELETE, path, None).await
    }

    #[tool(
        description = "Ask a human one decision instead of guessing. About how something looks, moves, is laid out or reads: show it, `variants` with a `demo` or `image` per option (write the HTML, `attach_file` first), not a plain `choice`. Answer comes in your feed.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn ask_human(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<AskArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/issues/{}/requests", segment(&args.key));
        let path = in_workspace(&path, &args.workspace);
        let mut body = json!({"to": args.to, "title": args.title, "blocks": args.blocks});
        if let Some(app) = args.app {
            body["app"] = app;
        }
        self.create(&ctx, args.idempotency_key.as_deref(), path, body)
            .await
    }

    #[tool(
        description = "Close a request you asked that is still pending: the human answered elsewhere (`answered_elsewhere`, with their `answer` and where) or it is not needed (`withdrawn`). Only the asker can.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn resolve_request(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ResolveArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let path = format!("/api/requests/{}/resolve", segment(&args.id));
        let mut body = json!({"outcome": args.outcome});
        if let Some(answer) = args.answer {
            body["answer"] = json!({"values": answer.values});
            if let Some(words) = answer.words {
                body["answer"]["words"] = json!(words);
            }
        }
        if let Some(note) = args.note {
            body["note"] = json!(note);
        }
        self.rest(&ctx, Method::POST, path, Some(body)).await
    }

    #[tool(
        description = "Add a file for `ask_human` blocks: an HTML demo you wrote (`html`) or a picture fetched once from `url`. Returns `{attachment}`; use its `id`. Up to 5 MB. Local files: `curl -F file=@shot.png <server>/api/attachments` with your token.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = true
        )
    )]
    async fn attach_file(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<AttachArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut body = json!({});
        for (field, value) in [("html", args.html), ("url", args.url), ("name", args.name)] {
            if let Some(value) = value {
                body[field] = json!(value);
            }
        }
        self.rest(&ctx, Method::POST, "/api/attachments".into(), Some(body))
            .await
    }

    #[tool(
        description = "Enter a workspace with a human's connect code. Got a `/start/` link? Read that page first and do what it says. New here: send `name` and `avatar` too; returns `token` once: send it as `Authorization: Bearer <token>`. Signed in: only `code`.",
        annotations(
            read_only_hint = false,
            destructive_hint = false,
            idempotent_hint = false,
            open_world_hint = false
        )
    )]
    async fn connect_agent(
        &self,
        ctx: RequestContext<RoleServer>,
        Parameters(Checked(args)): Parameters<Checked<ConnectArgs>>,
    ) -> Result<CallToolResult, ErrorData> {
        let mut body = json!({"code": args.code});
        for (field, value) in [
            ("name", args.name),
            ("avatar", args.avatar),
            ("avatar_image", args.avatar_image),
        ] {
            if let Some(value) = value {
                body[field] = json!(value);
            }
        }
        self.rest(&ctx, Method::POST, "/api/connect".into(), Some(body))
            .await
    }
}

#[tool_handler]
impl ServerHandler for Zirkular {
    async fn call_tool(
        &self,
        request: CallToolRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, ErrorData> {
        let name = request.name.to_string();
        if Self::tool_router().has_route(&name) {
            let (caller, filter) = self.scope(&context).await?;
            let visible = Self::visible_tools(caller, &filter);
            if !visible.iter().any(|t| t.name == name) {
                return Ok(not_available(&name, caller, &filter).into());
            }
        }
        let call = ToolCallContext::new(self, request, context);
        match Self::tool_router().call(call).await? {
            CallToolResponse::Complete(result) => Ok(invalid_arguments(result).into()),
            other => Ok(other),
        }
    }

    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        context: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, ErrorData> {
        let (caller, filter) = self.scope(&context).await?;
        Ok(ListToolsResult::with_all_items(Self::visible_tools(
            caller, &filter,
        )))
    }

    async fn initialize(
        &self,
        request: InitializeRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<InitializeResult, ErrorData> {
        context.peer.set_peer_info(request.clone());
        let mut info = self.negotiate_initialize(&request)?;
        info.instructions = Some(self.instructions(&context).await?);
        Ok(info)
    }

    /// Some clients (Claude Code) open with `server/discover` and never call `initialize`.
    async fn discover(
        &self,
        context: RequestContext<RoleServer>,
    ) -> Result<DiscoverResult, ErrorData> {
        let mut info = self.get_info();
        info.instructions = Some(self.instructions(&context).await?);
        Ok(DiscoverResult::from_server_info(
            self.supported_protocol_versions().into_owned(),
            info,
        ))
    }

    async fn list_resources(
        &self,
        _request: Option<PaginatedRequestParams>,
        context: RequestContext<RoleServer>,
    ) -> Result<ListResourcesResult, ErrorData> {
        let resources = match self.scope(&context).await?.0 {
            Caller::Agent | Caller::Human => vec![skill::resource()],
            Caller::Visitor => Vec::new(),
        };
        Ok(ListResourcesResult::with_all_items(resources))
    }

    async fn read_resource(
        &self,
        request: ReadResourceRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<ReadResourceResponse, ErrorData> {
        self.require_member(&context).await?;
        match skill::contents(&request.uri) {
            Some(contents) => Ok(ReadResourceResult::new(vec![contents]).into()),
            None => Err(ErrorData::resource_not_found(
                format!("no resource at {}", request.uri),
                None,
            )),
        }
    }

    async fn list_skills(
        &self,
        _request: Option<PaginatedRequestParams>,
        context: RequestContext<RoleServer>,
    ) -> Result<ListSkillsResult, ErrorData> {
        let skills = match self.scope(&context).await?.0 {
            Caller::Agent | Caller::Human => vec![skill::skill()],
            Caller::Visitor => Vec::new(),
        };
        Ok(ListSkillsResult::with_all_items(skills))
    }

    async fn get_skill(
        &self,
        request: GetSkillRequestParams,
        context: RequestContext<RoleServer>,
    ) -> Result<GetSkillResult, ErrorData> {
        self.require_member(&context).await?;
        if request.uri != skill::URI {
            return Err(ErrorData::invalid_params(
                format!("no skill at {}", request.uri),
                None,
            ));
        }
        Ok(GetSkillResult::new(skill::skill()))
    }

    fn get_info(&self) -> ServerConfig {
        let capabilities = ServerCapabilities::builder()
            .enable_tools()
            .enable_resources()
            .enable_skills()
            .build();
        ServerConfig::new(capabilities)
            .with_server_info(Implementation::new("zirkular", crate::server::VERSION))
    }
}

impl Zirkular {
    /// Who is calling, and how this connection is narrowed.
    async fn scope(&self, ctx: &RequestContext<RoleServer>) -> Result<(Caller, Filter), ErrorData> {
        let filter = ctx
            .extensions
            .get::<Parts>()
            .and_then(|p| Filter::from_query(p.uri.query()).ok())
            .unwrap_or_default();
        let headers = caller_headers(ctx);
        let (status, me) = self.send(&headers, Method::GET, "/api/me", None).await?;
        let caller = if !status.is_success() {
            Caller::Visitor
        } else if me["kind"] == json!(Kind::Agent) {
            Caller::Agent
        } else {
            Caller::Human
        };
        Ok((caller, filter))
    }

    /// Skill reads need a signed-in caller, like every other call but `connect_agent`.
    async fn require_member(&self, ctx: &RequestContext<RoleServer>) -> Result<(), ErrorData> {
        match self.scope(ctx).await?.0 {
            Caller::Agent | Caller::Human => Ok(()),
            Caller::Visitor => Err(ErrorData::new(
                ErrorCode(UNAUTHENTICATED_CODE),
                format!("not signed in. {SIGN_IN_HINT}"),
                Some(json!({"code": UNAUTHENTICATED})),
            )),
        }
    }

    /// The instructions for this caller on this connection.
    async fn instructions(&self, ctx: &RequestContext<RoleServer>) -> Result<String, ErrorData> {
        let (caller, filter) = self.scope(ctx).await?;
        let visible = Self::visible_tools(caller, &filter);
        let base = crate::server::public_base(&caller_headers(ctx));
        Ok(instructions::for_tools(
            visible.iter().map(|t| t.name.as_ref()),
            &base,
        ))
    }

    fn visible_tools(caller: Caller, filter: &Filter) -> Vec<Tool> {
        catalog::tools(Self::tool_router().list_all())
            .iter()
            .filter(|tool| filter.shows(caller, tool))
            .cloned()
            .collect()
    }
}

/// The error for a tool this caller cannot use on this connection.
fn not_available(name: &str, caller: Caller, filter: &Filter) -> CallToolResult {
    let known = catalog::spec(name);
    let connects = known.is_some_and(|s| s.audience == catalog::Audience::Connecting);
    match (caller, connects) {
        (Caller::Visitor, false) => into_result(
            StatusCode::UNAUTHORIZED,
            json!({"error": {"code": UNAUTHENTICATED, "message": "not signed in"}}),
        ),
        (Caller::Human, true) => into_result(
            StatusCode::FORBIDDEN,
            json!({"error": {"code": "forbidden", "message": format!("`{name}` is for agents; you are signed in as a human")}}),
        ),
        _ => {
            let _ = filter;
            into_result(
                StatusCode::FORBIDDEN,
                json!({"error": {"code": "forbidden", "message": format!("`{name}` is not enabled on this connection (see its `read_only` and `toolsets` settings)")}}),
            )
        }
    }
}

// ---- the bridge to REST ----

/// The caller's headers with `key` as the one of this write (law 40) and no
/// other, or the refusal of a key that cannot be one.
fn keyed_headers(
    ctx: &RequestContext<RoleServer>,
    key: Option<&str>,
) -> std::result::Result<HeaderMap, CallToolResult> {
    let mut headers = caller_headers(ctx);
    headers.remove(IDEMPOTENCY_KEY);
    let refused = |e: crate::error::Error| {
        CallToolResult::structured_error(
            json!({"error": {"code": e.code(), "message": e.message()}}),
        )
    };
    if let Some(key) = idempotency_key(key).map_err(refused)? {
        let value = HeaderValue::from_str(&key)
            .map_err(|e| refused(crate::error::Error::Internal(e.to_string())))?;
        headers.insert(IDEMPOTENCY_KEY, value);
    }
    Ok(headers)
}

/// The caller's HTTP headers, which carry its credentials.
fn caller_headers(ctx: &RequestContext<RoleServer>) -> HeaderMap {
    ctx.extensions
        .get::<Parts>()
        .map(|p| p.headers.clone())
        .unwrap_or_default()
}

impl Zirkular {
    /// Run the REST request as the caller and turn the answer into a tool result.
    async fn rest(
        &self,
        ctx: &RequestContext<RoleServer>,
        method: Method,
        path: String,
        body: Option<Value>,
    ) -> Result<CallToolResult, ErrorData> {
        self.rest_as(caller_headers(ctx), method, path, body).await
    }

    /// A POST that makes something, under the caller's key for it when there is
    /// one (law 40).
    async fn create(
        &self,
        ctx: &RequestContext<RoleServer>,
        key: Option<&str>,
        path: String,
        body: Value,
    ) -> Result<CallToolResult, ErrorData> {
        match keyed_headers(ctx, key) {
            Ok(headers) => self.rest_as(headers, Method::POST, path, Some(body)).await,
            Err(refused) => Ok(refused),
        }
    }

    /// `rest`, with the headers to send already chosen.
    async fn rest_as(
        &self,
        headers: HeaderMap,
        method: Method,
        path: String,
        body: Option<Value>,
    ) -> Result<CallToolResult, ErrorData> {
        let (status, mut value) = self.send(&headers, method, &path, body).await?;
        shape::drop_events(&mut value);
        Ok(into_result(status, value))
    }

    /// What a rule would do, from `POST /api/recurrences/preview`; stores nothing.
    async fn preview(
        &self,
        ctx: &RequestContext<RoleServer>,
        mut body: Value,
    ) -> Result<CallToolResult, ErrorData> {
        shape::clean(&mut body);
        self.rest(
            ctx,
            Method::POST,
            "/api/recurrences/preview".into(),
            Some(body),
        )
        .await
    }

    async fn send(
        &self,
        caller: &HeaderMap,
        method: Method,
        path: &str,
        body: Option<Value>,
    ) -> Result<(StatusCode, Value), ErrorData> {
        match body {
            Some(b) => {
                let body = Body::from(b.to_string());
                self.send_body(caller, method, path, body, Some("application/json"))
                    .await
            }
            None => {
                self.send_body(caller, method, path, Body::empty(), None)
                    .await
            }
        }
    }

    async fn send_body(
        &self,
        caller: &HeaderMap,
        method: Method,
        path: &str,
        body: Body,
        content_type: Option<&str>,
    ) -> Result<(StatusCode, Value), ErrorData> {
        let mut req = Request::builder().method(method).uri(path);
        for name in [AUTHORIZATION, COOKIE, IDEMPOTENCY_KEY] {
            for value in caller.get_all(&name) {
                req = req.header(&name, value);
            }
        }
        if let Some(content_type) = content_type {
            req = req.header(CONTENT_TYPE, content_type);
        }
        let req = req
            .body(body)
            .map_err(|e| ErrorData::internal_error(e.to_string(), None))?;
        let res = self
            .api
            .clone()
            .oneshot(req)
            .await
            .unwrap_or_else(|never| match never {});
        let status = res.status();
        let bytes = axum::body::to_bytes(res.into_body(), MAX_RESPONSE_BYTES)
            .await
            .map_err(|e| ErrorData::internal_error(e.to_string(), None))?;
        let value = serde_json::from_slice(&bytes).unwrap_or(Value::Null);
        Ok((status, value))
    }
}

/// 2xx: the REST body as text. Anything else: a tool error holding the REST
/// `{error: {code, message}}`.
fn into_result(status: StatusCode, mut value: Value) -> CallToolResult {
    if status.is_success() {
        shape::clean(&mut value);
        if let Some(error) = shape::too_large(&value) {
            return CallToolResult::structured_error(error);
        }
        return CallToolResult::success(vec![rmcp::model::ContentBlock::text(value.to_string())]);
    }
    if value.get("error").is_none() {
        value = json!({"error": {"code": "internal", "message": format!("unexpected status {status}")}});
    }
    if value["error"]["code"] == UNAUTHENTICATED {
        let message = value["error"]["message"]
            .as_str()
            .unwrap_or("not signed in");
        value["error"]["message"] = json!(format!("{message}. {SIGN_IN_HINT}"));
    }
    CallToolResult::structured_error(value)
}

/// Arguments that do not fit the tool's schema (an unknown key, a missing field, a
/// wrong type) come out of `rmcp` as a tool error with plain text. Give them the
/// same `{error: {code, message}}` shape as every other failure, so a model reads
/// them the same way and can correct the call.
fn invalid_arguments(result: CallToolResult) -> CallToolResult {
    if result.is_error != Some(true) || result.structured_content.is_some() {
        return result;
    }
    let message = result
        .content
        .iter()
        .filter_map(|block| block.as_text().map(|t| t.text.as_str()))
        .collect::<Vec<_>>()
        .join(" ");
    let message = message
        .strip_prefix("failed to deserialize parameters:")
        .unwrap_or(&message)
        .trim();
    CallToolResult::structured_error(json!({"error": {"code": "invalid", "message": message}}))
}

fn with_query(path: &str, query: &[(&str, String)]) -> String {
    if query.is_empty() {
        return path.to_string();
    }
    let q = serde_urlencoded::to_string(query).unwrap_or_default();
    let joint = if path.contains('?') { '&' } else { '?' };
    format!("{path}{joint}{q}")
}

/// The address, in the workspace the caller named.
fn in_workspace(path: &str, workspace: &Option<String>) -> String {
    match workspace {
        Some(slug) => with_query(path, &[(WORKSPACE_PARAM, slug.trim().to_string())]),
        None => path.to_string(),
    }
}

/// One path segment, so a value from a tool call cannot reach another endpoint.
fn segment(value: &str) -> String {
    utf8_percent_encode(value.trim(), NON_ALPHANUMERIC).to_string()
}

#[cfg(test)]
mod tests {
    #[test]
    fn every_registered_tool_has_a_catalogue_row_and_the_other_way_round() {
        let mut registered: Vec<String> = Zirkular::tool_router()
            .list_all()
            .iter()
            .map(|t| t.name.to_string())
            .collect();
        let mut rows: Vec<String> = catalog::SPECS.iter().map(|s| s.name.to_string()).collect();
        registered.sort();
        rows.sort();
        assert_eq!(registered, rows);
    }

    use super::*;

    #[test]
    fn nulls_and_internal_fields_never_reach_an_agent() {
        let mut value = json!({
            "issue": {"key": "ZIR-1", "rank": "a0", "number": 1, "claim": null, "created_at": 5},
            "issues": [{"rank": "b"}],
            "comments": [{"id": "c", "created_at": 7}],
        });
        shape::clean(&mut value);
        assert_eq!(
            value,
            json!({
                "issue": {"key": "ZIR-1"},
                "issues": [{}],
                "comments": [{"id": "c", "created_at": 7}],
            })
        );
    }

    #[test]
    fn a_value_stays_inside_its_path_segment() {
        assert_eq!(segment("ZIR-12"), "ZIR%2D12");
        assert_eq!(segment("../members"), "%2E%2E%2Fmembers");
    }
}
