use serde_json::{json, Value};

use super::*;

fn blocks(value: Value) -> Vec<Block> {
    serde_json::from_value(value).expect("blocks parse")
}

fn checked(value: Value) -> Result<Vec<Block>> {
    checked_blocks(blocks(value))
}

fn refusal(value: Value) -> String {
    match checked(value) {
        Err(Error::Invalid(message)) => message,
        other => panic!("expected a refusal, got {other:?}"),
    }
}

fn answer(value: Value) -> AnswerDraft {
    serde_json::from_value(value).expect("answer parses")
}

fn fit(blocks_json: Value, answer_json: Value) -> Result<AnswerDraft> {
    let blocks = checked(blocks_json).expect("blocks are valid");
    fitted_answer(&blocks, &answer(answer_json))
}

fn fit_refusal(blocks_json: Value, answer_json: Value) -> String {
    match fit(blocks_json, answer_json) {
        Err(Error::Invalid(message)) => message,
        other => panic!("expected a refusal, got {other:?}"),
    }
}

fn choice() -> Value {
    json!([{"type": "text", "text": "Context"},
           {"type": "choice", "options": [{"label": "Ship"}, {"label": "Wait", "recommended": true}]}])
}

fn approval() -> Value {
    json!([{"type": "approval", "label": "Deploy v2"}])
}

fn draft() -> Value {
    json!([{"type": "draft", "text": "Hello team,\nv2 is out.", "format": "email",
            "meta": [{"label": "To", "value": "team@example.com"}]}])
}

#[test]
fn answer_blocks_and_options_get_ids_when_the_asker_gives_none() {
    let out = checked(choice()).unwrap();
    assert_eq!(out[1].answer_id(), Some("choice"));
    let Block::Choice { options, .. } = &out[1] else {
        panic!("a choice")
    };
    let ids: Vec<&str> = options.iter().map(|o| o.id.as_str()).collect();
    assert_eq!(ids, ["1", "2"]);
}

#[test]
fn a_request_needs_one_decision_to_answer() {
    assert!(refusal(json!([{"type": "text", "text": "FYI"}])).contains("needs a block to answer"));
    let five: Vec<Value> = (0..5)
        .map(|i| json!({"type": "free_text", "id": format!("q{i}")}))
        .collect();
    assert!(refusal(Value::Array(five)).contains("one decision per request"));
    let mixed = json!([{"type": "approval"}, {"type": "free_text"}]);
    assert!(refusal(mixed).contains("only block to answer"));
}

#[test]
fn a_draft_with_an_approval_is_refused_saying_the_draft_is_approved_itself() {
    let both = json!([{"type": "draft", "text": "v2 is out."}, {"type": "approval"}]);
    assert!(refusal(both).contains("a draft is approved by itself"));
}

#[test]
fn a_draft_needs_text_to_approve_and_short_meta_lines() {
    assert!(refusal(json!([{"type": "draft", "text": "  "}]))
        .contains("text is required: the draft to approve"));
    let long = "x".repeat(MAX_TEXT_CHARS + 1);
    assert!(
        refusal(json!([{"type": "draft", "text": long}])).contains(&format!(
            "text must have at most {MAX_TEXT_CHARS} characters"
        ))
    );
    let lines: Vec<Value> = (0..=MAX_META)
        .map(|n| json!({"label": format!("L{n}"), "value": "v"}))
        .collect();
    assert!(
        refusal(json!([{"type": "draft", "text": "x", "meta": lines}])).contains(&format!(
            "at most {MAX_META} meta lines; you sent {}",
            MAX_META + 1
        ))
    );
    assert!(refusal(
        json!([{"type": "draft", "text": "x", "meta": [{"label": " ", "value": "v"}]}])
    )
    .contains("meta label is required"));
    assert!(refusal(
        json!([{"type": "draft", "text": "x", "meta": [{"label": "To", "value": ""}]}])
    )
    .contains("meta value is required"));
}

#[test]
fn two_answer_blocks_cannot_share_an_id() {
    let twice = json!([{"type": "free_text", "id": "why"}, {"type": "number", "id": "why", "min": 1, "max": 2}]);
    assert!(refusal(twice).contains("\"why\""));
}

#[test]
fn scales_teach_what_was_wrong() {
    let backwards = json!([{"type": "range", "min": 10, "max": 5}]);
    assert_eq!(
        refusal(backwards),
        "blocks[0] (range): a range needs min < max; you sent min 10, max 5"
    );
    let off_step = json!([{"type": "number", "min": 0, "max": 100, "step": 5, "suggested": 12}]);
    assert!(refusal(off_step).contains("suggested 12 is not on the step"));
    let outside = json!([{"type": "range", "min": 0, "max": 10, "suggested": [2, 11]}]);
    assert!(refusal(outside).contains("suggested 11 is outside 0..10"));
    let upside_down = json!([{"type": "range", "min": 0, "max": 10, "suggested": [6, 2]}]);
    assert!(refusal(upside_down).contains("low <= high"));
    let big_step = json!([{"type": "number", "min": 0, "max": 1, "step": 2}]);
    assert!(refusal(big_step).contains("step must be above 0"));
}

#[test]
fn fractional_steps_count_as_on_step() {
    let fine = json!([{"type": "number", "min": 0, "max": 1, "step": 0.1, "suggested": 0.3}]);
    assert!(checked(fine).is_ok());
}

#[test]
fn options_have_two_to_nine_and_one_recommendation_at_most() {
    let one = json!([{"type": "choice", "options": [{"label": "Only"}]}]);
    assert!(refusal(one).contains("needs 2 to 9 options; you sent 1"));
    let two_picks = json!([{"type": "choice", "options": [
        {"label": "A", "recommended": true}, {"label": "B", "recommended": true}]}]);
    assert!(refusal(two_picks).contains("at most one option recommended"));
    let multi = json!([{"type": "multi", "min": 3, "options": [{"label": "A"}, {"label": "B"}]}]);
    assert!(refusal(multi).contains("1 <= min <= max <= 2"));
}

#[test]
fn a_variant_shows_an_image_or_a_demo() {
    let bare = json!([{"type": "variants", "options": [
        {"label": "A", "image": "att_1"}, {"label": "B"}]}]);
    assert!(refusal(bare).contains("image or a demo"));
    let both = json!([{"type": "variants", "options": [
        {"label": "A", "image": "att_1", "demo": "att_2"}, {"label": "B", "image": "att_3"}]}]);
    assert!(refusal(both).contains("image or a demo"));
}

#[test]
fn a_demo_variant_keeps_the_width_it_was_made_for() {
    let phone = checked(json!([{"type": "variants", "options": [
        {"label": "A", "demo": "att_1", "frame": "phone"}, {"label": "B", "demo": "att_2"}]}]))
    .expect("frames are valid");
    let Block::Variants { options, .. } = &phone[0] else {
        panic!("variants")
    };
    assert_eq!(options[0].frame, Some(Frame::Phone));
    assert_eq!(options[1].frame, None);
    let pictured = json!([{"type": "variants", "options": [
        {"label": "A", "image": "att_1", "frame": "phone"}, {"label": "B", "image": "att_2"}]}]);
    assert!(refusal(pictured).contains("frame"));
}

#[test]
fn a_variant_option_needs_a_label_and_a_sound_id() {
    assert_eq!(
        refusal(json!([{"type": "variants", "id": "look", "options": [
            {"label": " ", "image": "att_1"}, {"label": "B", "image": "att_2"}]}])),
        "blocks[0] (variants \"look\") options[0]: label is required"
    );
    assert_eq!(
        refusal(json!([{"type": "variants", "id": "look", "options": [
            {"id": "bad id", "label": "A", "image": "att_1"}, {"label": "B", "image": "att_2"}]}])),
        "blocks[0] (variants \"look\") options[0]: id \"bad id\" must be at most 40 letters, digits, _ or -"
    );
}

#[test]
fn unknown_block_types_and_fields_are_refused() {
    let typo: std::result::Result<Vec<Block>, _> =
        serde_json::from_value(json!([{"type": "choice", "choices": []}]));
    assert!(typo.is_err());
    let kind: std::result::Result<Vec<Block>, _> =
        serde_json::from_value(json!([{"type": "slider"}]));
    assert!(kind.is_err());
}

#[test]
fn the_app_is_a_host_name_and_names_itself_after_it() {
    let app = checked_app(Some(App {
        domain: "WWW.Linear.app".into(),
        name: None,
    }))
    .unwrap()
    .unwrap();
    assert_eq!(app.domain, "www.linear.app");
    assert_eq!(app.name.as_deref(), Some("linear.app"));
    let url = checked_app(Some(App {
        domain: "https://linear.app/x".into(),
        name: None,
    }));
    assert!(matches!(url, Err(Error::Invalid(m)) if m.contains("not a URL")));
}

#[test]
fn attachments_are_listed_with_what_they_are_used_as() {
    let out = checked(json!([
        {"type": "image", "attachment": "att_a"},
        {"type": "compare", "a": {"label": "Before", "attachment": "att_b"}, "b": {"label": "After", "attachment": "att_c"}},
        {"type": "demo", "attachment": "att_d"},
        {"type": "variants", "options": [{"label": "1", "image": "att_e"}, {"label": "2", "demo": "att_f"}]}
    ]))
    .unwrap();
    assert_eq!(
        attachment_uses(&out),
        vec![
            ("att_a", Use::Image),
            ("att_b", Use::Image),
            ("att_c", Use::Image),
            ("att_d", Use::Demo),
            ("att_e", Use::Image),
            ("att_f", Use::Demo),
        ]
    );
}

#[test]
fn every_answer_block_takes_a_value_of_its_own_type() {
    let all = json!([
        {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "multi", "options": [{"label": "X"}, {"label": "Y"}, {"label": "Z"}], "max": 2},
        {"type": "number", "min": 1, "max": 60, "unit": "s"},
        {"type": "range", "min": 0, "max": 100, "step": 10}
    ]);
    let fitted = fit(
        all.clone(),
        json!({"values": {
            "choice": {"type": "choice", "option": "2"},
            "multi": {"type": "multi", "options": ["3", "1"]},
            "number": {"type": "number", "value": 30},
            "range": {"type": "range", "min": 20, "max": 40}
        }}),
    )
    .unwrap();
    assert_eq!(
        serde_json::to_value(&fitted).unwrap(),
        json!({"values": {
            "choice": {"type": "choice", "option": "2", "label": "B"},
            "multi": {"type": "multi", "options": ["1", "3"], "labels": ["X", "Z"]},
            "number": {"type": "number", "value": 30, "unit": "s"},
            "range": {"type": "range", "min": 20, "max": 40}
        }})
    );
    let wrong_type = fit_refusal(
        all.clone(),
        json!({"values": {"choice": {"type": "free_text", "text": "B"}}}),
    );
    assert!(wrong_type.contains("values.choice is a choice block"));
}

#[test]
fn answers_must_sit_inside_their_blocks() {
    let number = json!([{"type": "number", "min": 1, "max": 10, "step": 1}]);
    assert!(fit_refusal(
        number.clone(),
        json!({"values": {"number": {"type": "number", "value": 11}}})
    )
    .contains("outside 1..10"));
    assert!(fit_refusal(number, json!({"values": {}})).contains("needs values"));
    let multi = json!([{"type": "multi", "options": [{"label": "X"}, {"label": "Y"}]}]);
    assert!(fit_refusal(
        multi.clone(),
        json!({"values": {"multi": {"type": "multi", "options": []}}})
    )
    .contains("pick 1 to 2"));
    assert!(fit_refusal(
        multi,
        json!({"values": {"multi": {"type": "multi", "options": ["9"]}}})
    )
    .contains("option \"9\" is not one of 1, 2"));
    let two = json!([{"type": "free_text", "id": "why"}, {"type": "free_text", "id": "when"}]);
    assert!(fit_refusal(
        two.clone(),
        json!({"values": {"why": {"type": "free_text", "text": "x"}}})
    )
    .contains("values.when is missing"));
    assert!(fit_refusal(
        two,
        json!({"values": {
        "why": {"type": "free_text", "text": "x"}, "when": {"type": "free_text", "text": "y"},
        "who": {"type": "free_text", "text": "z"}}})
    )
    .contains("values.who: no block to answer has that id"));
}

#[test]
fn a_free_text_may_be_marked_optional_and_old_blocks_stay_required() {
    let optional = checked(json!([
        {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "note", "label": "Anything else (optional)", "optional": true}
    ]))
    .unwrap();
    assert!(matches!(&optional[1], Block::FreeText { .. }));
    assert_eq!(
        serde_json::to_value(&optional[1]).unwrap()["optional"],
        true
    );

    let plain = blocks(json!([{"type": "free_text"}]));
    assert!(matches!(&plain[0], Block::FreeText { .. }));
    assert!(serde_json::to_value(&plain[0])
        .unwrap()
        .get("optional")
        .is_none());
}

#[test]
fn a_request_needs_at_least_one_required_answer_block() {
    assert_eq!(
        refusal(json!([{"type": "free_text", "id": "why", "optional": true}])),
        "a request needs at least one block to answer that is required; an optional free_text alone leaves nothing to answer"
    );
    assert_eq!(
        refusal(json!([
            {"type": "free_text", "id": "why", "optional": true},
            {"type": "free_text", "id": "when", "optional": true}
        ])),
        "a request needs at least one block to answer that is required; an optional free_text alone leaves nothing to answer"
    );
    assert!(checked(json!([
        {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "note", "optional": true}
    ]))
    .is_ok());
}

#[test]
fn a_free_text_that_says_optional_without_the_flag_is_refused_with_both_ways_out() {
    assert_eq!(
        refusal(json!([
            {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
            {"type": "free_text", "id": "note", "label": "Anything else (optional)"}
        ])),
        "blocks[1] (free_text \"note\"): it says \"(optional)\" but the person must write in it before they can send. Add \"optional\": true, or take \"(optional)\" out if the answer is required"
    );
}

#[test]
fn the_optional_words_in_a_placeholder_or_any_letter_case_or_spanish_need_the_flag() {
    let choice = json!({"type": "choice", "options": [{"label": "A"}, {"label": "B"}]});
    for (free_text, word) in [
        (
            json!({"type": "free_text", "id": "note", "placeholder": "Anything else (optional)"}),
            "(optional)",
        ),
        (
            json!({"type": "free_text", "id": "note", "label": "Anything else (OPTIONAL)"}),
            "(optional)",
        ),
        (
            json!({"type": "free_text", "id": "note", "label": "Algo más (Opcional)"}),
            "(opcional)",
        ),
    ] {
        let refused = refusal(json!([choice.clone(), free_text]));
        assert!(
            refused.starts_with("blocks[1] (free_text \"note\")"),
            "{refused}"
        );
        assert!(
            refused.contains(&format!("it says \"{word}\"")),
            "{refused}"
        );
    }
}

#[test]
fn the_flag_makes_an_optional_label_fine_and_optional_without_parentheses_is_not_matched() {
    assert!(checked(json!([
        {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "note", "label": "Anything else (optional)", "optional": true}
    ]))
    .is_ok());
    assert!(checked(json!([
        {"type": "choice", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "features", "label": "Which optional features do you want?"}
    ]))
    .is_ok());
}

fn optional_with_choice() -> Value {
    json!([
        {"type": "choice", "id": "pick", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "note", "optional": true}
    ])
}

#[test]
fn an_optional_free_text_may_be_missing_blank_or_written() {
    let blocks_json = optional_with_choice();
    let pick = json!({"type": "choice", "option": "1"});
    let missing = fit(blocks_json.clone(), json!({"values": {"pick": pick}})).unwrap();
    assert_eq!(
        serde_json::to_value(&missing).unwrap(),
        json!({"values": {"pick": {"type": "choice", "option": "1", "label": "A"}}})
    );

    let blank = fit(
        blocks_json.clone(),
        json!({"values": {
            "pick": pick,
            "note": {"type": "free_text", "text": "  \n\t "}
        }}),
    )
    .unwrap();
    assert_eq!(
        serde_json::to_value(&blank).unwrap(),
        json!({"values": {"pick": {"type": "choice", "option": "1", "label": "A"}}})
    );

    let wrong = fit_refusal(
        blocks_json.clone(),
        json!({"values": {
            "pick": pick,
            "note": {"type": "choice", "option": "1"}
        }}),
    );
    assert!(
        wrong.contains("values.note is a free_text block"),
        "{wrong}"
    );

    let written = fit(
        blocks_json,
        json!({"values": {
            "pick": pick,
            "note": {"type": "free_text", "text": "  slow down  "}
        }}),
    )
    .unwrap();
    assert_eq!(
        serde_json::to_value(&written).unwrap(),
        json!({"values": {
            "pick": {"type": "choice", "option": "1", "label": "A"},
            "note": {"type": "free_text", "text": "slow down"}
        }})
    );
}

#[test]
fn a_required_free_text_is_still_refused_when_missing_or_blank() {
    let blocks_json = json!([
        {"type": "choice", "id": "pick", "options": [{"label": "A"}, {"label": "B"}]},
        {"type": "free_text", "id": "why"}
    ]);
    let pick = json!({"type": "choice", "option": "1"});
    let missing = fit_refusal(blocks_json.clone(), json!({"values": {"pick": pick}}));
    assert!(missing.contains("values.why is missing"), "{missing}");
    let blank = fit_refusal(
        blocks_json,
        json!({"values": {
            "pick": pick,
            "why": {"type": "free_text", "text": "   "}
        }}),
    );
    assert!(blank.contains("values.why: text is required"), "{blank}");
}

#[test]
fn own_words_answer_any_request_but_an_approval() {
    assert_eq!(
        fit(choice(), json!({"words": "  neither, ask Ana  "})).unwrap(),
        AnswerDraft::words("neither, ask Ana")
    );
    assert!(fit_refusal(approval(), json!({"words": "fine"})).contains("own words go in the note"));
    assert!(fit_refusal(draft(), json!({"words": "fine"})).contains("own words go in the note"));
    assert!(fit_refusal(
        choice(),
        json!({"words": "x", "values": {"choice": {"type": "choice", "option": "1"}}})
    )
    .contains("not both"));
}

#[test]
fn an_approval_carries_own_words_as_its_note() {
    let fitted = fit(
        approval(),
        json!({"values": {"approval": {"type": "approval", "approved": false, "note": " after the freeze "}}}),
    )
    .unwrap();
    assert_eq!(
        fitted,
        AnswerDraft::value(
            "approval",
            BlockValue::Approval {
                approved: false,
                note: Some("after the freeze".into())
            }
        )
    );
}

#[test]
fn a_draft_answer_carries_the_final_text_and_whether_it_changed() {
    let kept = fit(
        draft(),
        json!({"values": {"draft": {"type": "draft", "approved": true}}}),
    )
    .unwrap();
    assert_eq!(
        kept.values["draft"],
        BlockValue::Draft {
            approved: true,
            text: Some("Hello team,\nv2 is out.".into()),
            changed: false,
            note: None
        }
    );
    let edited = fit(
        draft(),
        json!({"values": {"draft": {"type": "draft", "approved": true, "text": "Hi all,\nv2 is out.", "changed": false}}}),
    )
    .unwrap();
    assert!(matches!(
        edited.values["draft"],
        BlockValue::Draft { changed: true, .. }
    ));
    assert!(fit_refusal(
        draft(),
        json!({"values": {"draft": {"type": "draft", "approved": true, "text": "  "}}})
    )
    .contains("approved draft cannot be empty"));
}

#[test]
fn labels_fill_in_from_the_blocks_when_an_answer_has_none() {
    let blocks = checked(choice()).unwrap();
    let old = AnswerDraft::value(
        "choice",
        BlockValue::Choice {
            option: "2".into(),
            label: String::new(),
        },
    );
    assert_eq!(
        labelled(&blocks, old).values["choice"],
        BlockValue::Choice {
            option: "2".into(),
            label: "Wait".into()
        }
    );
}

#[test]
fn numbers_and_ranges_carry_their_unit_and_the_side_a_currency_goes_on() {
    let blocks_json = json!([
        {"type": "number", "id": "wait", "min": 0, "max": 60, "unit": "s"},
        {"type": "range", "id": "band", "min": 0, "max": 100, "unit": "€"},
        {"type": "number", "id": "bare", "min": 0, "max": 10}
    ]);
    let fitted = fit(
        blocks_json.clone(),
        json!({"values": {
            "wait": {"type": "number", "value": 45, "unit": "years"},
            "band": {"type": "range", "min": 10, "max": 30},
            "bare": {"type": "number", "value": 3}
        }}),
    )
    .unwrap();
    assert_eq!(
        serde_json::to_value(&fitted).unwrap(),
        json!({"values": {
            "wait": {"type": "number", "value": 45, "unit": "s"},
            "band": {"type": "range", "min": 10, "max": 30, "unit": "€", "unit_first": true},
            "bare": {"type": "number", "value": 3}
        }})
    );
    // An answer recorded before units were kept gets them on replay.
    let old = answer(json!({"values": {"wait": {"type": "number", "value": 45}}}));
    assert_eq!(
        serde_json::to_value(labelled(&checked(blocks_json).unwrap(), old)).unwrap(),
        json!({"values": {"wait": {"type": "number", "value": 45, "unit": "s"}}})
    );
}

fn hint_for(title: &str, blocks_json: Value) -> Option<&'static str> {
    visual_hint(title, &blocks(blocks_json))
}

fn plain_choice() -> Value {
    json!({"type": "choice", "options": [{"label": "A"}, {"label": "B"}]})
}

#[test]
fn a_text_and_choice_request_about_how_something_looks_gets_the_design_hint() {
    let by_title = hint_for("Which layout for settings?", json!([plain_choice()]));
    assert_eq!(by_title, Some(VISUAL_HINT));
    let by_text = hint_for(
        "Pick one",
        json!([{"type": "text", "text": "The Icon set is too busy."}, plain_choice()]),
    );
    assert_eq!(by_text, Some(VISUAL_HINT));
}

#[test]
fn a_text_and_choice_request_that_is_not_visual_gets_no_hint() {
    let blocks_json = json!([{"type": "text", "text": "The PR is green."}, plain_choice()]);
    assert_eq!(hint_for("Merge the PR now?", blocks_json), None);
}

#[test]
fn visual_words_match_whole_words_only() {
    let blocks_json =
        json!([{"type": "text", "text": "Somewhere in the lookup table."}, plain_choice()]);
    assert_eq!(hint_for("Redesigned? Showcase it", blocks_json), None);
}

#[test]
fn a_request_with_rich_or_other_blocks_gets_no_hint() {
    let with_variants = json!([{"type": "variants", "options": [
        {"label": "Dense", "image": "att_1"}, {"label": "Airy", "image": "att_2"}
    ]}]);
    assert_eq!(hint_for("Which layout?", with_variants), None);
    let with_demo = json!([{"type": "demo", "attachment": "att_1"}, plain_choice()]);
    assert_eq!(hint_for("Which layout?", with_demo), None);
    let with_number = json!([plain_choice(), {"type": "number", "min": 0, "max": 9}]);
    assert_eq!(hint_for("Which layout?", with_number), None);
    let approval = json!([{"type": "approval"}]);
    assert_eq!(hint_for("Ship the new design?", approval), None);
}
