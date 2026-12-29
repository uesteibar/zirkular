//! What each tool belongs to, and how its schema looks on the wire.
//!
//! The tools themselves are declared in `mcp.rs`. This table says which toolset
//! each one is in and who may see it; a unit test fails when a tool has no row.

use std::sync::OnceLock;

use rmcp::model::Tool;
use serde_json::{json, Map, Value};

/// A group of tools a connection can ask for with `?toolsets=`.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Toolset {
    Workspace,
    Issues,
    Feed,
    Claims,
    Requests,
}

impl Toolset {
    pub const ALL: [Toolset; 5] = [
        Toolset::Workspace,
        Toolset::Issues,
        Toolset::Feed,
        Toolset::Claims,
        Toolset::Requests,
    ];

    pub fn name(self) -> &'static str {
        match self {
            Toolset::Workspace => "workspace",
            Toolset::Issues => "issues",
            Toolset::Feed => "feed",
            Toolset::Claims => "claims",
            Toolset::Requests => "requests",
        }
    }
}

/// Who may see a tool.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Audience {
    /// Whoever a connect code lets in: a caller with no credentials, to get
    /// some, or an agent, to enter one more workspace.
    Connecting,
    /// Anyone signed in, agent or human.
    Member,
}

pub struct Spec {
    pub name: &'static str,
    /// `None` for a tool outside every toolset.
    pub toolset: Option<Toolset>,
    pub audience: Audience,
}

const fn member(name: &'static str, toolset: Toolset) -> Spec {
    Spec {
        name,
        toolset: Some(toolset),
        audience: Audience::Member,
    }
}

pub const SPECS: [Spec; 34] = [
    member("get_workspace", Toolset::Workspace),
    member("create_project", Toolset::Workspace),
    member("update_project", Toolset::Workspace),
    member("create_epic", Toolset::Workspace),
    member("create_label", Toolset::Workspace),
    member("update_epic", Toolset::Workspace),
    member("create_recurrence", Toolset::Workspace),
    member("update_recurrence", Toolset::Workspace),
    member("list_recurrences", Toolset::Workspace),
    member("delete_recurrence", Toolset::Workspace),
    member("restore_recurrence", Toolset::Workspace),
    member("create_view", Toolset::Workspace),
    member("update_view", Toolset::Workspace),
    member("delete_view", Toolset::Workspace),
    member("restore_view", Toolset::Workspace),
    member("get_changelog", Toolset::Workspace),
    member("list_issues", Toolset::Issues),
    member("get_issue", Toolset::Issues),
    member("create_issue", Toolset::Issues),
    member("update_issue", Toolset::Issues),
    member("move_issue", Toolset::Issues),
    member("delete_issue", Toolset::Issues),
    member("restore_issue", Toolset::Issues),
    member("add_comment", Toolset::Issues),
    member("upload_file", Toolset::Issues),
    member("get_feed", Toolset::Feed),
    member("get_project_feed", Toolset::Feed),
    member("get_pulse", Toolset::Feed),
    member("claim_issue", Toolset::Claims),
    member("release_issue", Toolset::Claims),
    member("ask_human", Toolset::Requests),
    member("resolve_request", Toolset::Requests),
    member("attach_file", Toolset::Requests),
    Spec {
        name: "connect_agent",
        toolset: None,
        audience: Audience::Connecting,
    },
];

pub fn spec(name: &str) -> Option<&'static Spec> {
    SPECS.iter().find(|s| s.name == name)
}

/// Input properties where `null` means something (it clears the field). Every
/// other optional property is left out instead of sent as `null`.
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

/// The tools as a client sees them, sorted by name: schemas made flat and strict.
pub fn tools(all: Vec<Tool>) -> &'static [Tool] {
    static TOOLS: OnceLock<Vec<Tool>> = OnceLock::new();
    TOOLS.get_or_init(|| {
        all.into_iter()
            .map(|mut tool| {
                let name = tool.name.to_string();
                tool.input_schema = std::sync::Arc::new(tidy_schema(&name, &tool.input_schema));
                tool
            })
            .collect()
    })
}

/// No `$schema`, no `$ref`, no `["T", "null"]` unless null is meaningful, and
/// `additionalProperties: false` on every object.
fn tidy_schema(tool: &str, schema: &Map<String, Value>) -> Map<String, Value> {
    let defs = schema
        .get("$defs")
        .and_then(Value::as_object)
        .cloned()
        .unwrap_or_default();
    let mut out = schema.clone();
    out.remove("$schema");
    out.remove("$defs");
    let mut value = Value::Object(out);
    inline_refs(&mut value, &defs);
    collapse_nullable(&mut value, tool);
    strict_objects(&mut value);
    // A tool that takes no arguments still has its (empty) list of them: some
    // clients refuse an object schema without one.
    if let Some(object) = value.as_object_mut() {
        object.entry("properties").or_insert_with(|| json!({}));
    }
    match value {
        Value::Object(map) => map,
        _ => Map::new(),
    }
}

fn inline_refs(value: &mut Value, defs: &Map<String, Value>) {
    match value {
        Value::Object(map) => {
            let target = map
                .get("$ref")
                .and_then(Value::as_str)
                .and_then(|r| r.strip_prefix("#/$defs/"))
                .and_then(|name| defs.get(name))
                .cloned();
            if let Some(Value::Object(def)) = target {
                map.remove("$ref");
                map.extend(def);
            }
            map.values_mut().for_each(|v| inline_refs(v, defs));
        }
        Value::Array(items) => items.iter_mut().for_each(|v| inline_refs(v, defs)),
        _ => {}
    }
}

fn collapse_nullable(schema: &mut Value, tool: &str) {
    if let Some(items) = schema.get_mut("items") {
        collapse_nullable(items, "");
    }
    if let Some(Value::Array(variants)) = schema.get_mut("oneOf") {
        variants.iter_mut().for_each(|v| collapse_nullable(v, ""));
    }
    let Some(props) = schema.get_mut("properties").and_then(Value::as_object_mut) else {
        return;
    };
    for (name, prop) in props.iter_mut() {
        // An optional object or enum is `anyOf: [{..}, {type: null}]`: keep the `{..}`.
        let null = json!({"type": "null"});
        let kept = prop
            .get("anyOf")
            .and_then(Value::as_array)
            .filter(|any| any.len() == 2 && any.contains(&null))
            .and_then(|any| any.iter().find(|v| **v != null))
            .and_then(Value::as_object)
            .cloned();
        if let (Some(kept), Some(map)) = (kept, prop.as_object_mut()) {
            map.remove("anyOf");
            map.extend(kept);
        }
        collapse_nullable(prop, "");
        let Some(types) = prop.get("type").and_then(Value::as_array) else {
            continue;
        };
        let nullable = types.iter().any(|t| t == "null");
        let rest: Vec<Value> = types.iter().filter(|t| *t != "null").cloned().collect();
        let [only] = rest.as_slice() else {
            continue;
        };
        let only = only.clone();
        if nullable && NULLABLE.contains(&(tool, name.as_str())) {
            // `null` means something here, spelled so that a single-`type` dialect reads it.
            if let Some(map) = prop.as_object_mut() {
                map.remove("type");
                map.insert("anyOf".into(), json!([{"type": only}, {"type": "null"}]));
            }
        } else {
            prop["type"] = only;
        }
    }
}

fn strict_objects(value: &mut Value) {
    match value {
        Value::Object(map) => {
            if map.get("type") == Some(&json!("object")) {
                map.insert("additionalProperties".into(), json!(false));
            }
            map.values_mut().for_each(strict_objects);
        }
        Value::Array(items) => items.iter_mut().for_each(strict_objects),
        _ => {}
    }
}

/// What a caller is: it decides which audience's tools it sees.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Caller {
    Visitor,
    Agent,
    Human,
}

/// The opt-in narrowing of a connection, from its query string.
#[derive(Clone, Default, PartialEq, Eq, Debug)]
pub struct Filter {
    read_only: bool,
    toolsets: Option<Vec<Toolset>>,
}

pub const READ_ONLY_PARAM: &str = "read_only";
pub const TOOLSETS_PARAM: &str = "toolsets";

impl Filter {
    pub fn from_query(query: Option<&str>) -> Result<Filter, String> {
        let mut filter = Filter::default();
        let pairs: Vec<(String, String)> =
            serde_urlencoded::from_str(query.unwrap_or_default()).map_err(|e| e.to_string())?;
        for (key, value) in pairs {
            match key.as_str() {
                READ_ONLY_PARAM => {
                    filter.read_only = match value.as_str() {
                        "true" | "1" => true,
                        "false" | "0" | "" => false,
                        other => {
                            return Err(format!(
                                "`{READ_ONLY_PARAM}` is `true` or `false`, not `{other}`"
                            ))
                        }
                    }
                }
                TOOLSETS_PARAM => {
                    let mut sets = Vec::new();
                    for name in value.split(',').map(str::trim).filter(|n| !n.is_empty()) {
                        let set =
                            Toolset::ALL
                                .iter()
                                .find(|t| t.name() == name)
                                .ok_or_else(|| {
                                    let valid: Vec<&str> =
                                        Toolset::ALL.iter().map(|t| t.name()).collect();
                                    format!(
                                        "unknown toolset `{name}`; valid toolsets: {}",
                                        valid.join(", ")
                                    )
                                })?;
                        sets.push(*set);
                    }
                    filter.toolsets = Some(sets);
                }
                _ => {}
            }
        }
        Ok(filter)
    }

    /// Whether `caller` may see `tool` on a connection narrowed like this.
    pub fn shows(&self, caller: Caller, tool: &Tool) -> bool {
        let Some(spec) = spec(&tool.name) else {
            return false;
        };
        match (caller, spec.audience) {
            (Caller::Visitor, audience) => audience == Audience::Connecting,
            (Caller::Human, Audience::Connecting) => false,
            _ => {
                let read_only = tool
                    .annotations
                    .as_ref()
                    .and_then(|a| a.read_only_hint)
                    .unwrap_or(false);
                let in_set = match (&self.toolsets, spec.toolset) {
                    (None, _) => true,
                    (Some(sets), Some(own)) => sets.contains(&own),
                    (Some(_), None) => false,
                };
                in_set && (!self.read_only || read_only)
            }
        }
    }
}
