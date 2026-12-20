//! Before decisions (ZIR-34) a request was a question, a choice or an
//! approval, and its answer a kind with an index or a text. The log keeps
//! those events as written; these functions read them in today's shape, so old
//! requests replay, migrate and render like new ones. Migration 0015 converts
//! the stored rows with the same mapping, so replay and the rows agree.

use serde_json::{Map, Value};

use super::{AnswerDraft, Block, BlockValue, ChoiceOption};
use crate::events;

const OLD_TYPE: &str = "type";
const OLD_KIND: &str = "kind";
const OLD_REQUEST_TYPE: &str = "request_type";
const OLD_ANSWER_FIELDS: [&str; 6] = [OLD_KIND, "index", "text", "note", OLD_REQUEST_TYPE, "label"];
const CHOICE: &str = "choice";
const APPROVAL: &str = "approval";
const FREE_TEXT: &str = "free_text";

fn text<'a>(map: &'a Map<String, Value>, key: &str) -> &'a str {
    map.get(key).and_then(Value::as_str).unwrap_or_default()
}

/// An old request's blocks: its body as text, then what it asked.
pub fn blocks(kind: &str, body: &str, options: &[Value]) -> Vec<Block> {
    let mut out = Vec::new();
    if !body.trim().is_empty() {
        out.push(Block::Text {
            text: body.to_string(),
        });
    }
    out.push(match kind {
        CHOICE => Block::Choice {
            id: CHOICE.into(),
            label: None,
            options: options
                .iter()
                .enumerate()
                .map(|(i, o)| ChoiceOption {
                    id: (i + 1).to_string(),
                    label: o
                        .get("label")
                        .and_then(Value::as_str)
                        .unwrap_or_default()
                        .into(),
                    detail: None,
                    recommended: o
                        .get("recommended")
                        .and_then(Value::as_bool)
                        .unwrap_or(false),
                })
                .collect(),
        },
        APPROVAL => Block::Approval {
            id: APPROVAL.into(),
            label: None,
        },
        _ => Block::FreeText {
            id: FREE_TEXT.into(),
            label: None,
            placeholder: None,
            optional: false,
        },
    });
    out
}

/// An old answer (kind, index, text, note) as today's values or words. A
/// choice's label comes from `label` when the old answer kept one.
pub fn answer(old: &Map<String, Value>, label: Option<&str>) -> AnswerDraft {
    let note = Some(text(old, "note").trim())
        .filter(|n| !n.is_empty())
        .map(str::to_string);
    match text(old, OLD_KIND) {
        kind @ ("approve" | "reject") => AnswerDraft::value(
            APPROVAL,
            BlockValue::Approval {
                approved: kind == "approve",
                note,
            },
        ),
        "choose" | CHOICE => {
            let index = old.get("index").and_then(Value::as_u64).unwrap_or(0);
            AnswerDraft::value(
                CHOICE,
                BlockValue::Choice {
                    option: (index + 1).to_string(),
                    label: label.unwrap_or_default().to_string(),
                },
            )
        }
        "other" => AnswerDraft::words(text(old, "text")),
        _ => AnswerDraft::value(
            FREE_TEXT,
            BlockValue::FreeText {
                text: text(old, "text").to_string(),
            },
        ),
    }
}

/// Replaces an old answer's fields in `map` with today's values or words.
fn swap_answer(map: &mut Map<String, Value>, label: Option<String>) {
    let draft = answer(map, label.as_deref());
    for field in OLD_ANSWER_FIELDS {
        map.remove(field);
    }
    if let Ok(Value::Object(new)) = serde_json::to_value(draft) {
        map.extend(new);
    }
}

fn is_old_request(map: &Map<String, Value>) -> bool {
    map.contains_key(OLD_TYPE) && !map.contains_key("blocks")
}

/// Turns an old request's `type`, `body` and `options` into `blocks`.
fn swap_blocks(map: &mut Map<String, Value>) -> Vec<Block> {
    let options = match map.remove("options") {
        Some(Value::Array(options)) => options,
        _ => Vec::new(),
    };
    let kind = map
        .remove(OLD_TYPE)
        .and_then(|v| v.as_str().map(str::to_string))
        .unwrap_or_default();
    let body = map
        .remove("body")
        .and_then(|v| v.as_str().map(str::to_string))
        .unwrap_or_default();
    let blocks = blocks(&kind, &body, &options);
    map.insert(
        "blocks".into(),
        serde_json::to_value(&blocks).unwrap_or(Value::Array(vec![])),
    );
    blocks
}

/// The label of option `index` (from 0) of the blocks' choice.
fn choice_label(blocks: &[Block], old: &Map<String, Value>) -> Option<String> {
    let index = old.get("index").and_then(Value::as_u64)? as usize;
    blocks.iter().find_map(|b| match b {
        Block::Choice { options, .. } => options.get(index).map(|o| o.label.clone()),
        _ => None,
    })
}

/// An old stored request (as rows and slices kept it) in today's shape.
pub fn request_row(row: &mut Value) {
    let Some(map) = row.as_object_mut().filter(|m| is_old_request(m)) else {
        return;
    };
    let blocks = swap_blocks(map);
    if let Some(Value::Object(answer)) = map.get_mut("answer") {
        let label = answer
            .get("label")
            .and_then(Value::as_str)
            .map(str::to_string)
            .or_else(|| choice_label(&blocks, answer));
        swap_answer(answer, label);
    }
}

fn slice_requests(slice: Option<&mut Value>) {
    if let Some(Value::Array(requests)) = slice.and_then(|s| s.get_mut("requests")) {
        requests.iter_mut().for_each(request_row);
    }
}

fn issue_slices(issues: Option<&mut Value>) {
    if let Some(Value::Array(issues)) = issues {
        issues.iter_mut().for_each(|s| slice_requests(Some(s)));
    }
}

/// An event payload as written before decisions, read in today's shape.
/// Payloads already in today's shape come back unchanged.
pub fn upcast(kind: &str, mut payload: Value) -> Value {
    match kind {
        events::REQUEST_CREATED => {
            if let Some(map) = payload.as_object_mut().filter(|m| is_old_request(m)) {
                swap_blocks(map);
            }
        }
        events::REQUEST_ANSWERED => {
            if let Some(map) = payload.as_object_mut().filter(|m| m.contains_key(OLD_KIND)) {
                let label = map.get("label").and_then(Value::as_str).map(str::to_string);
                swap_answer(map, label);
            }
        }
        events::REQUEST_RESOLVED => {
            if let Some(map) = payload
                .as_object_mut()
                .filter(|m| m.contains_key(OLD_REQUEST_TYPE))
            {
                map.remove(OLD_REQUEST_TYPE);
                let label = map
                    .remove("label")
                    .and_then(|v| v.as_str().map(str::to_string));
                if let Some(Value::Object(answer)) = map.get_mut("answer") {
                    swap_answer(answer, label);
                }
            }
        }
        events::ISSUE_DELETED => slice_requests(payload.get_mut("slice")),
        events::ISSUE_RESTORED => slice_requests(Some(&mut payload)),
        events::PROJECT_DELETED => issue_slices(payload.pointer_mut("/contents/issues")),
        events::PROJECT_RESTORED => issue_slices(payload.get_mut("issues")),
        _ => {}
    }
    payload
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn an_old_choice_reads_as_its_body_and_a_choice_with_numbered_options() {
        let old = json!({"id": "r_1", "to": "u_bo", "type": "choice", "title": "Which?",
            "body": "Because", "options": [{"label": "A", "recommended": true}, {"label": "B"}]});
        assert_eq!(
            upcast(events::REQUEST_CREATED, old),
            json!({"id": "r_1", "to": "u_bo", "title": "Which?", "blocks": [
                {"type": "text", "text": "Because"},
                {"type": "choice", "id": "choice", "options": [
                    {"id": "1", "label": "A", "recommended": true},
                    {"id": "2", "label": "B"}]}]})
        );
    }

    #[test]
    fn an_old_question_or_approval_without_a_body_is_one_answer_block() {
        let question = json!({"id": "r_1", "to": "u", "type": "question", "title": "T", "body": "", "options": []});
        let approval = json!({"id": "r_2", "to": "u", "type": "approval", "title": "T", "body": "", "options": []});
        assert_eq!(
            upcast(events::REQUEST_CREATED, question)["blocks"],
            json!([{"type": "free_text", "id": "free_text"}])
        );
        assert_eq!(
            upcast(events::REQUEST_CREATED, approval)["blocks"],
            json!([{"type": "approval", "id": "approval"}])
        );
    }

    #[test]
    fn old_answers_read_as_typed_values_and_something_else_as_own_words() {
        let cases = [
            (
                json!({"id": "r", "request_type": "approval", "kind": "reject", "note": "not yet"}),
                json!({"id": "r", "values": {"approval": {"type": "approval", "approved": false, "note": "not yet"}}}),
            ),
            (
                json!({"id": "r", "request_type": "choice", "label": "B", "kind": "choose", "index": 1}),
                json!({"id": "r", "values": {"choice": {"type": "choice", "option": "2", "label": "B"}}}),
            ),
            (
                json!({"id": "r", "kind": "choice", "index": 0}),
                json!({"id": "r", "values": {"choice": {"type": "choice", "option": "1"}}}),
            ),
            (
                json!({"id": "r", "kind": "other", "text": "neither"}),
                json!({"id": "r", "words": "neither"}),
            ),
            (
                json!({"id": "r", "kind": "answer", "text": "Tuesday"}),
                json!({"id": "r", "values": {"free_text": {"type": "free_text", "text": "Tuesday"}}}),
            ),
        ];
        for (old, new) in cases {
            assert_eq!(upcast(events::REQUEST_ANSWERED, old), new);
        }
    }

    #[test]
    fn an_old_resolution_carries_its_answer_in_todays_shape() {
        let old = json!({"id": "r", "outcome": "answered_elsewhere", "request_type": "choice",
            "answer": {"kind": "choose", "index": 0}, "label": "A", "where": "on Slack"});
        assert_eq!(
            upcast(events::REQUEST_RESOLVED, old),
            json!({"id": "r", "outcome": "answered_elsewhere", "where": "on Slack",
                "answer": {"values": {"choice": {"type": "choice", "option": "1", "label": "A"}}}})
        );
        let withdrawn = json!({"id": "r", "outcome": "withdrawn", "request_type": "question", "reason": "done"});
        assert_eq!(
            upcast(events::REQUEST_RESOLVED, withdrawn),
            json!({"id": "r", "outcome": "withdrawn", "reason": "done"})
        );
    }

    #[test]
    fn a_kept_request_in_a_deleted_issue_reads_in_todays_shape_with_its_label() {
        let old = json!({"key": "ZIR-1", "title": "T", "project_id": "p", "slice": {"requests": [{
            "seq": 4, "id": "r", "issue_key": "ZIR-1", "from": "u_a", "to": "u_bo",
            "type": "choice", "title": "Which?", "body": "", "options": [{"label": "A"}, {"label": "B"}],
            "state": "answered", "answer": {"kind": "choose", "index": 1, "at": 9, "by": "u_bo"},
            "withdrawal": null, "created_at": 3}]}});
        let new = upcast(events::ISSUE_DELETED, old);
        let row = &new["slice"]["requests"][0];
        assert_eq!(row["blocks"][0]["type"], "choice");
        assert_eq!(
            row["answer"],
            json!({"values": {"choice": {"type": "choice", "option": "2", "label": "B"}}, "at": 9, "by": "u_bo"})
        );
        assert!(row.get("type").is_none() && row.get("options").is_none());
    }

    #[test]
    fn todays_payloads_come_back_unchanged() {
        let created = json!({"id": "r", "to": "u", "title": "T", "blocks": [{"type": "approval", "id": "approval"}]});
        let answered = json!({"id": "r", "words": "hm"});
        let resolved = json!({"id": "r", "outcome": "withdrawn"});
        assert_eq!(upcast(events::REQUEST_CREATED, created.clone()), created);
        assert_eq!(upcast(events::REQUEST_ANSWERED, answered.clone()), answered);
        assert_eq!(upcast(events::REQUEST_RESOLVED, resolved.clone()), resolved);
    }
}
