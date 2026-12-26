//! What an agent gets back: REST's answer without what only a screen needs, and
//! never more than a model can sensibly read.

use std::time::{Duration, Instant};

use serde_json::{json, Map, Value};
use similar::{capture_diff_slices_deadline, Algorithm, DiffTag};

use crate::events;

/// A result larger than this is an error that says how to narrow the call.
pub const MAX_RESULT_BYTES: usize = 200 * 1024;
pub const DEFAULT_LIMIT: usize = 100;
pub const MAX_LIMIT: usize = 500;
/// `get_issue` keeps this many of the latest history entries.
pub const HISTORY_KEPT: usize = 50;
/// Past this a diff is coarser instead of slower.
const DIFF_DEADLINE: Duration = Duration::from_millis(200);

/// Fields the UI or the store needs and an agent does not: an ordering key, a
/// number the key already holds, a glyph or a picture, a counter, a timestamp next to `paused_by`,
/// the hash a keyed write is compared by.
const INTERNAL_KEYS: [&str; 9] = [
    "rank",
    "number",
    "next_number",
    "short",
    "avatar",
    "avatar_image",
    "paused_at",
    "created_at",
    events::SENT_SHA256_FIELD,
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

/// `issue.updated` events tell a description change as a unified line diff, not as
/// both whole texts: an agent reads what changed, not the description twice.
pub fn diff_descriptions(value: &mut Value) {
    for list in ["history", "events"] {
        let Some(Value::Array(entries)) = value.get_mut(list) else {
            continue;
        };
        for event in entries {
            if event["kind"] != events::ISSUE_UPDATED {
                continue;
            }
            let Some(change) = event["payload"].get_mut("description") else {
                continue;
            };
            let (Some(from), Some(to)) = (change["from"].as_str(), change["to"].as_str()) else {
                continue;
            };
            *change = json!({"diff": unified_diff(from, to)});
        }
    }
}

/// The lines of a text. An empty text has none; line endings and empty lines at
/// the end do not count, as in the apps' diff.
fn lines(text: &str) -> Vec<&str> {
    let text = text.trim_end_matches(['\r', '\n']);
    if text.is_empty() {
        return Vec::new();
    }
    text.split('\n')
        .map(|line| line.strip_suffix('\r').unwrap_or(line))
        .collect()
}

/// Hunks of `-` and `+` lines, each with the unchanged lines around it out to the
/// nearest one that is not blank. Empty when nothing changed.
fn unified_diff(from: &str, to: &str) -> String {
    let (old, new) = (lines(from), lines(to));
    // Each line of the diff: its sign, its text, and the lines before it in each text.
    let mut all: Vec<(char, &str, usize, usize)> = Vec::new();
    let (mut i, mut j) = (0, 0);
    let ops = capture_diff_slices_deadline(
        Algorithm::Myers,
        &old,
        &new,
        Some(Instant::now() + DIFF_DEADLINE),
    );
    for op in ops {
        let (tag, was, is) = op.as_tag_tuple();
        if tag == DiffTag::Equal {
            for line in &old[was] {
                all.push((' ', line, i, j));
                i += 1;
                j += 1;
            }
            continue;
        }
        for line in &old[was] {
            all.push(('-', line, i, j));
            i += 1;
        }
        for line in &new[is] {
            all.push(('+', line, i, j));
            j += 1;
        }
    }

    let mut shown: Vec<bool> = all.iter().map(|l| l.0 != ' ').collect();
    let context = |shown: &mut Vec<bool>, k: usize| {
        let (sign, text, ..) = all[k];
        if sign != ' ' {
            return false;
        }
        shown[k] = true;
        text.trim().is_empty()
    };
    for at in (0..all.len()).filter(|&k| all[k].0 != ' ') {
        for k in (0..at).rev() {
            if !context(&mut shown, k) {
                break;
            }
        }
        for k in at + 1..all.len() {
            if !context(&mut shown, k) {
                break;
            }
        }
    }

    let mut out: Vec<String> = Vec::new();
    let mut start = 0;
    while start < all.len() {
        if !shown[start] {
            start += 1;
            continue;
        }
        let end = (start..all.len()).find(|&k| !shown[k]).unwrap_or(all.len());
        let hunk = &all[start..end];
        let (_, _, old_before, new_before) = hunk[0];
        out.push(format!(
            "@@ -{} +{} @@",
            range(old_before, hunk.iter().filter(|l| l.0 != '+').count()),
            range(new_before, hunk.iter().filter(|l| l.0 != '-').count()),
        ));
        out.extend(hunk.iter().map(|(sign, text, ..)| format!("{sign}{text}")));
        start = end;
    }
    out.join("\n")
}

/// A hunk header's `start,count`: lines count from 1, and an empty side names the
/// line before it.
fn range(before: usize, count: usize) -> String {
    match count {
        0 => format!("{before},0"),
        1 => format!("{}", before + 1),
        _ => format!("{},{count}", before + 1),
    }
}

/// A list of keys in a Pulse longer than this is cut to this many and a count.
const PULSE_KEYS_KEPT: usize = 12;
/// The lists of issue keys a Pulse holds: per member, per blocked issue and per
/// fact.
const PULSE_KEY_LISTS: [&str; 6] = [
    "finished",
    "in_progress",
    "in_review",
    "waiting",
    "by",
    "issues",
];
/// What a screen draws a Pulse with: the parts of each sentence, and what its
/// selectors offer.
const PULSE_FOR_SCREENS: [&str; 3] = ["pieces", "choices", "periods"];

/// A Pulse as an agent reads it: the sentences as plain text, each fact with the
/// issues it is about, and long lists of keys as a count and the first of them.
pub fn shorten_pulse(value: &mut Value) {
    match value {
        Value::Object(map) => {
            // Before the pieces go: they hold the keys.
            if let Some(Value::Array(facts)) = map.get_mut("facts") {
                facts.iter_mut().for_each(keep_issues);
            }
            map.retain(|key, _| !PULSE_FOR_SCREENS.contains(&key.as_str()));
            for (key, child) in map.iter_mut() {
                match child {
                    Value::Array(keys)
                        if PULSE_KEY_LISTS.contains(&key.as_str())
                            && keys.len() > PULSE_KEYS_KEPT =>
                    {
                        let count = keys.len();
                        keys.truncate(PULSE_KEYS_KEPT);
                        *child = json!({"count": count, "first": keys});
                    }
                    _ => shorten_pulse(child),
                }
            }
        }
        Value::Array(items) => items.iter_mut().for_each(shorten_pulse),
        _ => {}
    }
}

/// Moves the keys behind a fact's words up to the fact, once each and in order,
/// so "1 decision waiting for Nadia" still says which issue.
fn keep_issues(fact: &mut Value) {
    let mut keys: Vec<Value> = Vec::new();
    for piece in fact["pieces"].as_array().into_iter().flatten() {
        for key in piece["issues"].as_array().into_iter().flatten() {
            if !keys.contains(key) {
                keys.push(key.clone());
            }
        }
    }
    if let (false, Some(fields)) = (keys.is_empty(), fact.as_object_mut()) {
        fields.insert("issues".into(), Value::Array(keys));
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

#[cfg(test)]
mod tests {
    use super::*;

    fn told(from: &str, to: &str) -> Value {
        let mut value = json!({"events": [{"kind": "issue.updated", "payload": {
            "title": {"from": "a", "to": "b"},
            "description": {"from": from, "to": to},
        }}]});
        diff_descriptions(&mut value);
        value["events"][0]["payload"].clone()
    }

    #[test]
    fn a_description_change_is_a_unified_diff_and_a_title_keeps_from_and_to() {
        let from = "# T\n\nKept.\n\nOld line.\n\nAfter.\n\nFar.";
        let to = "# T\n\nKept.\n\nNew line.\n\nAfter.\n\nFar.";
        assert_eq!(
            told(from, to),
            json!({
                "title": {"from": "a", "to": "b"},
                "description": {"diff": "@@ -3,5 +3,5 @@\n Kept.\n \n-Old line.\n+New line.\n \n After."},
            })
        );
    }

    #[test]
    fn each_changed_place_is_a_hunk_of_its_own() {
        assert_eq!(
            told("one\nb\nc\nd\ntwo", "ONE\nb\nc\nd\ntwo\nthree")["description"]["diff"],
            "@@ -1,2 +1,2 @@\n-one\n+ONE\n b\n@@ -5 +5,2 @@\n two\n+three"
        );
    }

    #[test]
    fn a_first_and_an_emptied_description_are_all_added_and_all_removed() {
        assert_eq!(
            told("", "a\nb")["description"]["diff"],
            "@@ -0,0 +1,2 @@\n+a\n+b"
        );
        assert_eq!(
            told("a\nb", "")["description"]["diff"],
            "@@ -1,2 +0,0 @@\n-a\n-b"
        );
        assert_eq!(told("a\r\n", "a")["description"]["diff"], "");
    }

    #[test]
    fn history_entries_change_too_and_other_events_do_not() {
        let settled = json!({"kind": "issue.text_settled", "payload": {"field": "description"}});
        let mut value = json!({"history": [
            {"kind": "issue.updated", "payload": {"description": {"from": "x", "to": "y"}}},
            settled,
        ]});
        diff_descriptions(&mut value);
        assert_eq!(
            value["history"][0]["payload"]["description"],
            json!({"diff": "@@ -1 +1 @@\n-x\n+y"})
        );
        assert_eq!(value["history"][1], settled);
    }

    #[test]
    fn a_pulse_fact_names_each_of_its_issues_once_and_in_order() {
        let mut pulse = json!({"facts": [
            {"text": "2 on Docs and WEB-2", "pieces": [
                {"text": "2 on Docs", "issues": ["WEB-2", "WEB-1"]},
                {"text": " and "},
                {"text": "WEB-2", "issues": ["WEB-2"]},
            ]},
            {"text": "Nothing to open", "pieces": [{"text": "Nothing to open"}]},
        ]});
        shorten_pulse(&mut pulse);
        assert_eq!(
            pulse,
            json!({"facts": [
                {"text": "2 on Docs and WEB-2", "issues": ["WEB-2", "WEB-1"]},
                {"text": "Nothing to open"},
            ]})
        );
    }
}
