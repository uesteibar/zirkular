//! What an agent gets back: REST's answer without what only a screen needs, and
//! never more than a model can sensibly read.

use serde_json::{json, Map, Value};

/// A result larger than this is an error that says how to narrow the call.
pub const MAX_RESULT_BYTES: usize = 200 * 1024;
pub const DEFAULT_LIMIT: usize = 100;
pub const MAX_LIMIT: usize = 500;
/// `get_issue` keeps this many of the latest history entries.
pub const HISTORY_KEPT: usize = 50;

/// Fields the UI or the store needs and an agent does not: an ordering key, a
/// number the key already holds, a glyph or a picture, a counter, a timestamp next to `paused_by`.
const INTERNAL_KEYS: [&str; 8] = [
    "rank",
    "number",
    "next_number",
    "short",
    "avatar",
    "avatar_image",
    "paused_at",
    "created_at",
];
/// Where an issue sits in a result. An issue says whether it is paused, always:
/// an agent must check that before it acts, and must not have to infer it from
/// a field that is dropped when empty.
const ISSUE_PARENTS: [&str; 2] = ["issue", "issues"];
const PAUSED: &str = "paused";
const PAUSED_BY: &str = "paused_by";
/// Where `created_at` is kept: a comment or a request has no other time.
const TIMED_PARENTS: [&str; 2] = ["comments", "requests"];

/// Drops `null` fields and the internal keys, at every depth. Absent means null
/// or empty; the instructions say so once.
pub fn clean(value: &mut Value) {
    clean_under(value, "");
}

fn clean_under(value: &mut Value, parent: &str) {
    match value {
        Value::Object(map) => {
            if ISSUE_PARENTS.contains(&parent) && map.contains_key(PAUSED_BY) {
                let paused = !map[PAUSED_BY].is_null();
                map.insert(PAUSED.into(), Value::Bool(paused));
            }
            map.retain(|key, child| {
                let internal = INTERNAL_KEYS.contains(&key.as_str())
                    && !(key == "created_at" && TIMED_PARENTS.contains(&parent));
                !child.is_null() && !internal
            });
            for (key, child) in map.iter_mut() {
                clean_under(child, key);
            }
        }
        Value::Array(items) => items.iter_mut().for_each(|v| clean_under(v, parent)),
        _ => {}
    }
}

/// A write returns what it wrote. The log of what happened is the feed's.
pub fn drop_events(value: &mut Value) {
    if let Some(map) = value.as_object_mut() {
        map.remove("events");
    }
}

/// A page of issues and how many there are in all.
pub fn page(issues: Value, limit: usize, offset: usize) -> Value {
    let all = issues.as_array().cloned().unwrap_or_default();
    let total = all.len();
    let page: Vec<Value> = all.into_iter().skip(offset).take(limit).collect();
    json!({"issues": page, "total": total})
}

/// Keeps the latest history entries, and says how many came before them.
pub fn trim_history(value: &mut Value) {
    let Some(map) = value.as_object_mut() else {
        return;
    };
    let Some(Value::Array(history)) = map.get_mut("history") else {
        return;
    };
    if history.len() > HISTORY_KEPT {
        let omitted = history.len() - HISTORY_KEPT;
        history.drain(..omitted);
        map.insert("history_omitted".into(), json!(omitted));
    }
}

/// A file on a comment is shown with that comment, as the comment's `attachments`;
/// the issue's own `attachments` keeps only the files not on any comment yet.
pub fn nest_attachments(value: &mut Value) {
    let Some(map) = value.as_object_mut() else {
        return;
    };
    let Some(Value::Array(files)) = map.remove("attachments") else {
        return;
    };
    let (linked, loose): (Vec<Value>, Vec<Value>) = files
        .into_iter()
        .partition(|f| f.get("comment_id").is_some_and(|c| !c.is_null()));
    if let Some(Value::Array(comments)) = map.get_mut("comments") {
        for comment in comments {
            let id = comment["id"].clone();
            let mine: Vec<Value> = linked
                .iter()
                .filter(|f| f["comment_id"] == id)
                .cloned()
                .collect();
            if let (false, Some(fields)) = (mine.is_empty(), comment.as_object_mut()) {
                fields.insert("attachments".into(), Value::Array(mine));
            }
        }
    }
    if !loose.is_empty() {
        map.insert("attachments".into(), Value::Array(loose));
    }
}

/// The error for a result over the cap, or `None` when it fits.
pub fn too_large(value: &Value) -> Option<Value> {
    let bytes = value.to_string().len();
    (bytes > MAX_RESULT_BYTES).then(|| {
        let mut error = Map::new();
        error.insert("code".into(), json!("too_large"));
        error.insert(
            "message".into(),
            json!(format!(
                "The result is {} KB, over the {} KB limit. Call again with a smaller `limit`. On `get_feed` and `get_project_feed` that loses nothing: keep the same `after`, then read on with `after: next` until `events` is empty. `list_issues` can also filter by `status`, `assignee` or `epic`.",
                bytes / 1024,
                MAX_RESULT_BYTES / 1024
            )),
        );
        json!({"error": error})
    })
}
