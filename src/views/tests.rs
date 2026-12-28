use std::collections::HashSet;

use serde::Deserialize;
use serde_json::{json, Value};

use super::*;
use crate::model::{Issue, LinkKind};

#[derive(Deserialize)]
struct Cases {
    now: i64,
    zone: String,
    reader: String,
    issues: Vec<Value>,
    links: Vec<Value>,
    cases: Vec<Case>,
}

#[derive(Deserialize)]
struct Case {
    name: String,
    filters: Vec<Filter>,
    display: Display,
    keys: Vec<String>,
}

/// An issue of the file, with what no filter reads filled in.
fn issue(written: &Value) -> Issue {
    let mut whole = json!({
        "project_id": "p_acme", "number": 1, "title": "Acme", "description": "",
        "pull_requests": [], "rank": "V", "creator_id": "m_bo", "created_at": 0,
        "updated_at": 0, "paused_by": null, "paused_at": null,
    });
    for (name, value) in written.as_object().unwrap() {
        whole[name] = value.clone();
    }
    serde_json::from_value(whole).unwrap()
}

#[test]
fn the_shared_cases_hold() {
    let file: Cases =
        serde_json::from_str(include_str!("../../android/parity/view-filters.json")).unwrap();
    let issues: Vec<Issue> = file.issues.iter().map(issue).collect();
    let subs: HashSet<&str> = (file.links.iter())
        .filter(|l| l["kind"] == LinkKind::Parent.as_str())
        .filter_map(|l| l["from"].as_str())
        .collect();
    let mut wrong = vec![];
    for case in &file.cases {
        let reading = Reading::new(
            &case.filters,
            case.display,
            &file.reader,
            file.now,
            Some(&file.zone),
        )
        .unwrap();
        let held: Vec<&str> = (issues.iter())
            .filter(|i| reading.holds(i, subs.contains(i.key.as_str())))
            .map(|i| i.key.as_str())
            .collect();
        if held != case.keys {
            wrong.push(format!(
                "{}: holds {held:?}, not {:?}",
                case.name, case.keys
            ));
        }
    }
    assert!(wrong.is_empty(), "{}", wrong.join("\n"));
}

fn filter(field: Field, op: Op, values: &[&str]) -> Filter {
    Filter {
        field,
        op,
        values: values.iter().map(|v| v.to_string()).collect(),
    }
}

fn refused(sent: Value) -> String {
    read_filters(&sent).unwrap_err().to_string()
}

#[test]
fn filters_are_read_as_small_models_send_them_too() {
    assert_eq!(
        read_filters(&json!([
            {"field": "status", "op": "is not", "values": "done"},
            {"field": "label", "op": "is", "values": ["bug", "ui"]},
        ]))
        .unwrap(),
        [
            filter(Field::Status, Op::IsNot, &["done"]),
            filter(Field::Label, Op::Is, &["bug", "ui"]),
        ]
    );
    // The example every refusal shows is one that is taken.
    let example: Value = serde_json::from_str(EXAMPLE).unwrap();
    assert_eq!(read_filters(&example).unwrap().len(), 3);
}

#[test]
fn filters_of_another_shape_are_refused_with_one_that_works() {
    for (sent, says) in [
        (json!({"status": ["todo"]}), "filters"),
        (json!("status:todo"), "filters"),
        (
            json!([{"field": "priority", "op": "is", "values": ["a"]}]),
            "complexity",
        ),
        (
            json!([{"field": "status", "op": "equals", "values": ["todo"]}]),
            "is_not",
        ),
        (json!([{"field": "status", "values": ["todo"]}]), "op"),
        (
            json!([{"field": "status", "op": "is", "value": "todo"}]),
            "value",
        ),
        (
            json!([{"field": "status", "op": "is", "values": [3]}]),
            "values",
        ),
    ] {
        let why = refused(sent.clone());
        assert!(why.contains(says) && why.contains(EXAMPLE), "{sent}: {why}");
    }
}

#[test]
fn a_display_is_read_by_the_keys_it_carries() {
    let patch = read_display(&json!({"layout": "daily", "sub_issues": false})).unwrap();
    assert_eq!(
        patch.over(Display::default()),
        Display {
            layout: Layout::Daily,
            sub_issues: false,
            ..Display::default()
        }
    );
    for (sent, says) in [
        (json!({"layout": "grid"}), "board"),
        (json!({"group": "status"}), "assignee"),
        (json!({"grouping": "epic"}), "sub_issues"),
        (json!({"done": "yes"}), "done"),
        (json!("list"), "daily_group"),
    ] {
        let why = read_display(&sent).unwrap_err().to_string();
        assert!(why.contains(says), "{sent}: {why}");
    }
}
