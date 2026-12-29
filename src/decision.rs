//! What a request asks: one decision, as a short list of blocks to read and
//! blocks to answer, and the answer, typed per block. Every request also takes
//! the human's own words instead of its controls; an approval takes them as
//! the note of an approve or a reject.

use std::collections::{BTreeMap, BTreeSet};

use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use serde_json::Number;

use crate::error::{Error, Result};

pub mod legacy;

pub const MIN_OPTIONS: usize = 2;
pub const MAX_OPTIONS: usize = 9;
pub const MAX_BLOCKS: usize = 12;
/// One decision per request: a few things to set at most.
pub const MAX_ANSWER_BLOCKS: usize = 4;
const MAX_LABEL_CHARS: usize = 300;
const MAX_DETAIL_CHARS: usize = 1_000;
const MAX_TEXT_CHARS: usize = 100_000;
const MAX_UNIT_CHARS: usize = 16;
const MAX_ID_CHARS: usize = 40;
const MAX_META: usize = 6;
const MAX_APP_NAME_CHARS: usize = 60;
const MAX_DOMAIN_CHARS: usize = 253;
/// How far a number may sit off its step and still count as on it.
const STEP_TOLERANCE: f64 = 1e-9;
const WWW: &str = "www.";
/// Words that say a free_text may be left empty. Without `optional: true` the person must write in it to send.
const OPTIONAL_WORDS: [&str; 2] = ["(optional)", "(opcional)"];

/// The external app a request is about. Its icon is shown beside the request.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct App {
    /// Host name, like mail.google.com.
    pub domain: String,
    /// Defaults to the domain.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
}

/// One block of a request: something to read, or something to answer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
pub enum Block {
    /// Markdown context. Keep it short.
    Text { text: String },
    /// A picture (image attachment id).
    Image {
        attachment: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        caption: Option<String>,
    },
    /// Two pictures side by side, like before and after.
    Compare {
        a: Pane,
        b: Pane,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        caption: Option<String>,
    },
    /// A self-contained HTML file to try (HTML attachment id). It runs
    /// sandboxed: no network, no cookies.
    Demo {
        attachment: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        title: Option<String>,
        /// The width it was made for. Default desktop.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        frame: Option<Frame>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        caption: Option<String>,
    },
    /// Pick one option.
    Choice {
        /// Key of this block's value in the answer. Defaults to the type.
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        options: Vec<ChoiceOption>,
    },
    /// Pick several options: at least `min` (default 1), at most `max`.
    Multi {
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        options: Vec<ChoiceOption>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        min: Option<usize>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        max: Option<usize>,
    },
    /// One number between min and max, on step.
    Number {
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        unit: Option<String>,
        min: Number,
        max: Number,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        step: Option<Number>,
        /// Your recommendation.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        suggested: Option<Number>,
    },
    /// A band [low, high] between min and max, on step.
    Range {
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        unit: Option<String>,
        min: Number,
        max: Number,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        step: Option<Number>,
        /// Your recommended [low, high].
        #[serde(default, skip_serializing_if = "Option::is_none")]
        suggested: Option<[Number; 2]>,
    },
    /// Pick one design or behaviour: cards, each with an image or a demo.
    Variants {
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        options: Vec<VariantOption>,
    },
    /// A written answer.
    FreeText {
        #[serde(default)]
        id: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        placeholder: Option<String>,
        /// The human may leave it empty: it then has no value in the answer. Say "(optional)" in the label so they know, and set this flag with it: a "(optional)" label without it is refused.
        #[serde(default, skip_serializing_if = "is_false")]
        optional: bool,
    },
    /// Approve or reject, with an optional note. The only answer block of its request.
    Approval {
        #[serde(default)]
        id: String,
        /// What approving does, like "Deploy v2.3 to production". For a text to
        /// approve, use a `draft` instead: they may edit it.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
    },
    /// Text the human may edit, then approve or reject: the answer carries the
    /// final text. The only answer block of its request.
    Draft {
        #[serde(default)]
        id: String,
        /// What approving the text does, like "Publish". A draft is approved by
        /// itself: no `approval` block with it.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        label: Option<String>,
        text: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        format: Option<DraftFormat>,
        /// Read-only lines shown above the text, like To and Subject.
        #[serde(default, skip_serializing_if = "Vec::is_empty")]
        meta: Vec<Meta>,
    },
}

/// One picture of a compare.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Pane {
    pub label: String,
    /// Image attachment id.
    pub attachment: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(rename_all = "lowercase")]
pub enum Frame {
    Desktop,
    Phone,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(rename_all = "lowercase")]
pub enum DraftFormat {
    Markdown,
    Email,
    Plain,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct Meta {
    pub label: String,
    pub value: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct ChoiceOption {
    /// Defaults to its position, from "1".
    #[serde(default)]
    pub id: String,
    pub label: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
    #[serde(default, skip_serializing_if = "is_false")]
    pub recommended: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(deny_unknown_fields)]
pub struct VariantOption {
    /// Defaults to its position, from "1".
    #[serde(default)]
    pub id: String,
    pub label: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
    #[serde(default, skip_serializing_if = "is_false")]
    pub recommended: bool,
    /// Image attachment id. Give this or `demo`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub image: Option<String>,
    /// HTML attachment id. Give this or `image`.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub demo: Option<String>,
    /// The width the demo was made for. Default desktop.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub frame: Option<Frame>,
}

/// Units that go before the number.
const PREFIX_UNITS: [&str; 3] = ["€", "$", "£"];

/// The unit as an answer records it: the block's, and whether it goes first.
fn unit_of(unit: &Option<String>) -> (Option<String>, bool) {
    let first = unit.as_deref().is_some_and(|u| PREFIX_UNITS.contains(&u));
    (unit.clone(), first)
}

fn is_false(b: &bool) -> bool {
    !b
}

/// One answer block's value, typed like the block.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
#[serde(tag = "type", rename_all = "snake_case", deny_unknown_fields)]
pub enum BlockValue {
    Choice {
        /// The option's id.
        option: String,
        /// Filled in by Zirkular.
        #[serde(default, skip_serializing_if = "String::is_empty")]
        label: String,
    },
    Multi {
        options: Vec<String>,
        #[serde(default, skip_serializing_if = "Vec::is_empty")]
        labels: Vec<String>,
    },
    Number {
        value: Number,
        /// Filled in by Zirkular from the block.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        unit: Option<String>,
        /// Filled in by Zirkular: a currency goes before the number.
        #[serde(default, skip_serializing_if = "is_false")]
        unit_first: bool,
    },
    Range {
        min: Number,
        max: Number,
        /// Filled in by Zirkular from the block.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        unit: Option<String>,
        /// Filled in by Zirkular: a currency goes before the numbers.
        #[serde(default, skip_serializing_if = "is_false")]
        unit_first: bool,
    },
    Variants {
        option: String,
        #[serde(default, skip_serializing_if = "String::is_empty")]
        label: String,
    },
    FreeText {
        /// Markdown.
        text: String,
    },
    Approval {
        approved: bool,
        /// Markdown.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        note: Option<String>,
    },
    Draft {
        approved: bool,
        /// The final text. Leave out to keep the draft as written.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        text: Option<String>,
        /// Filled in by Zirkular: whether the text differs from the draft.
        #[serde(default)]
        changed: bool,
        /// Markdown.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        note: Option<String>,
    },
}

/// An answer: a value for every answer block, or the human's own words
/// instead. On an approval or a draft, own words go in the value's note.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize, JsonSchema)]
pub struct AnswerDraft {
    /// By answer block id.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub values: BTreeMap<String, BlockValue>,
    /// The human's own words, in Markdown.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub words: Option<String>,
}

impl AnswerDraft {
    pub fn words(text: &str) -> AnswerDraft {
        AnswerDraft {
            values: BTreeMap::new(),
            words: Some(text.to_string()),
        }
    }

    pub fn value(id: &str, value: BlockValue) -> AnswerDraft {
        AnswerDraft {
            values: BTreeMap::from([(id.to_string(), value)]),
            words: None,
        }
    }
}

/// What an attachment is used as, which decides the types it may have.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Use {
    Image,
    Demo,
}

impl Block {
    pub fn type_name(&self) -> &'static str {
        match self {
            Block::Text { .. } => "text",
            Block::Image { .. } => "image",
            Block::Compare { .. } => "compare",
            Block::Demo { .. } => "demo",
            Block::Choice { .. } => "choice",
            Block::Multi { .. } => "multi",
            Block::Number { .. } => "number",
            Block::Range { .. } => "range",
            Block::Variants { .. } => "variants",
            Block::FreeText { .. } => "free_text",
            Block::Approval { .. } => "approval",
            Block::Draft { .. } => "draft",
        }
    }

    /// The id of an answer block; `None` for a block to read.
    pub fn answer_id(&self) -> Option<&str> {
        match self {
            Block::Choice { id, .. }
            | Block::Multi { id, .. }
            | Block::Number { id, .. }
            | Block::Range { id, .. }
            | Block::Variants { id, .. }
            | Block::FreeText { id, .. }
            | Block::Approval { id, .. }
            | Block::Draft { id, .. } => Some(id.as_str()),
            _ => None,
        }
    }

    /// Approve or reject: an approval or a draft.
    pub fn is_approval(&self) -> bool {
        matches!(self, Block::Approval { .. } | Block::Draft { .. })
    }
}

fn invalid(message: String) -> Error {
    Error::Invalid(message)
}

/// `blocks[2] (number "timeout")`, to say where a rule broke.
fn place(i: usize, block: &Block) -> String {
    match block.answer_id().filter(|id| !id.is_empty()) {
        Some(id) => format!("blocks[{i}] ({} {id:?})", block.type_name()),
        None => format!("blocks[{i}] ({})", block.type_name()),
    }
}

fn trimmed(value: &str) -> String {
    value.trim().to_string()
}

/// A trimmed optional text of at most `max` characters; empty reads as absent.
fn short(value: &Option<String>, field: &str, max: usize, at: &str) -> Result<Option<String>> {
    let Some(value) = value.as_deref().map(str::trim).filter(|v| !v.is_empty()) else {
        return Ok(None);
    };
    if value.chars().count() > max {
        return Err(invalid(format!(
            "{at}: {field} must have at most {max} characters"
        )));
    }
    Ok(Some(value.to_string()))
}

fn required_short(value: &str, field: &str, max: usize, at: &str) -> Result<String> {
    short(&Some(value.to_string()), field, max, at)?
        .ok_or_else(|| invalid(format!("{at}: {field} is required")))
}

/// The word that says a free_text may be left empty, when its label or placeholder has one.
fn optional_word(label: Option<&str>, placeholder: Option<&str>) -> Option<&'static str> {
    [label, placeholder].into_iter().flatten().find_map(|text| {
        let text = text.to_lowercase();
        OPTIONAL_WORDS.into_iter().find(|word| text.contains(*word))
    })
}

/// A free_text that is not `optional` but says "(optional)": the person would have to write in it to send.
fn refuse_optional_word(
    at: &str,
    optional: bool,
    label: Option<&str>,
    placeholder: Option<&str>,
) -> Result<()> {
    let Some(word) = optional_word(label, placeholder).filter(|_| !optional) else {
        return Ok(());
    };
    Err(invalid(format!(
        "{at}: it says \"{word}\" but the person must write in it before they can send. Add \"optional\": true, or take \"{word}\" out if the answer is required"
    )))
}

fn id_field(id: &str, fallback: &str, at: &str) -> Result<String> {
    let id = id.trim();
    let id = if id.is_empty() { fallback } else { id };
    let fits = id.chars().count() <= MAX_ID_CHARS
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-');
    if !fits {
        return Err(invalid(format!(
            "{at}: id {id:?} must be at most {MAX_ID_CHARS} letters, digits, _ or -"
        )));
    }
    Ok(id.to_string())
}

fn attachment_field(id: &str, field: &str, at: &str) -> Result<String> {
    let id = id.trim();
    if id.is_empty() {
        return Err(invalid(format!(
            "{at}: {field} needs an attachment id from POST /api/attachments"
        )));
    }
    Ok(id.to_string())
}

fn float(n: &Number) -> f64 {
    n.as_f64().unwrap_or(f64::NAN)
}

/// Whether `value` is `min` plus a whole number of steps.
fn on_step(value: f64, min: f64, step: Option<&Number>) -> bool {
    let Some(step) = step.map(float) else {
        return true;
    };
    let steps = (value - min) / step;
    (steps - steps.round()).abs() <= STEP_TOLERANCE * steps.abs().max(1.0)
}

struct Scale<'a> {
    min: &'a Number,
    max: &'a Number,
    step: Option<&'a Number>,
}

impl Scale<'_> {
    fn check(&self, at: &str, kind: &str) -> Result<()> {
        let (min, max) = (float(self.min), float(self.max));
        if min >= max {
            return Err(invalid(format!(
                "{at}: a {kind} needs min < max; you sent min {}, max {}",
                self.min, self.max
            )));
        }
        if let Some(step) = self.step {
            let s = float(step);
            if s <= 0.0 || s > max - min {
                return Err(invalid(format!(
                    "{at}: step must be above 0 and at most max - min ({}); you sent {step}",
                    max - min
                )));
            }
        }
        Ok(())
    }

    /// Why `n` is not a value of this scale, if it is not.
    fn misfit(&self, n: &Number) -> Option<String> {
        let v = float(n);
        let (min, max) = (float(self.min), float(self.max));
        if !(min..=max).contains(&v) {
            return Some(format!("{n} is outside {}..{}", self.min, self.max));
        }
        if !on_step(v, min, self.step) {
            let step = self.step.map(ToString::to_string).unwrap_or_default();
            return Some(format!(
                "{n} is not on the step: use {} plus a multiple of {step}",
                self.min
            ));
        }
        None
    }
}

fn checked_options(options: &[ChoiceOption], at: &str) -> Result<Vec<ChoiceOption>> {
    if !(MIN_OPTIONS..=MAX_OPTIONS).contains(&options.len()) {
        return Err(invalid(format!(
            "{at}: needs {MIN_OPTIONS} to {MAX_OPTIONS} options; you sent {}",
            options.len()
        )));
    }
    let out = options
        .iter()
        .enumerate()
        .map(|(n, o)| {
            let here = format!("{at} options[{n}]");
            Ok(ChoiceOption {
                id: id_field(&o.id, &(n + 1).to_string(), &here)?,
                label: required_short(&o.label, "label", MAX_LABEL_CHARS, &here)?,
                detail: short(&o.detail, "detail", MAX_DETAIL_CHARS, &here)?,
                recommended: o.recommended,
            })
        })
        .collect::<Result<Vec<_>>>()?;
    unique_option_ids(out.iter().map(|o| o.id.as_str()), at)?;
    Ok(out)
}

fn unique_option_ids<'a>(ids: impl Iterator<Item = &'a str>, at: &str) -> Result<()> {
    let mut seen = BTreeSet::new();
    for id in ids {
        if !seen.insert(id) {
            return Err(invalid(format!(
                "{at}: two options have id {id:?}; give each its own"
            )));
        }
    }
    Ok(())
}

fn one_recommended(count: usize, at: &str) -> Result<()> {
    if count > 1 {
        return Err(invalid(format!(
            "{at}: mark at most one option recommended; you marked {count}"
        )));
    }
    Ok(())
}

fn checked_variant(n: usize, o: &VariantOption, at: &str) -> Result<VariantOption> {
    let here = format!("{at} options[{n}]");
    let image = o.image.as_deref().map(str::trim).filter(|s| !s.is_empty());
    let demo = o.demo.as_deref().map(str::trim).filter(|s| !s.is_empty());
    if image.is_some() == demo.is_some() {
        return Err(invalid(format!(
            "{here}: a variant needs an image or a demo attachment, one of them; for options without pictures use a choice block"
        )));
    }
    if image.is_some() && o.frame.is_some() {
        return Err(invalid(format!(
            "{here}: frame is the width a demo was made for; an image variant has none"
        )));
    }
    Ok(VariantOption {
        id: id_field(&o.id, &(n + 1).to_string(), &here)?,
        label: required_short(&o.label, "label", MAX_LABEL_CHARS, &here)?,
        detail: short(&o.detail, "detail", MAX_DETAIL_CHARS, &here)?,
        recommended: o.recommended,
        image: image.map(str::to_string),
        demo: demo.map(str::to_string),
        frame: o.frame,
    })
}

/// A range's recommended [low, high]: both on the scale, and low not above high.
fn checked_band(scale: &Scale<'_>, band: &[Number; 2], at: &str) -> Result<()> {
    let [lo, hi] = band;
    if let Some(why) = scale.misfit(lo).or_else(|| scale.misfit(hi)) {
        return Err(invalid(format!("{at}: suggested {why}")));
    }
    if float(lo) > float(hi) {
        return Err(invalid(format!(
            "{at}: suggested needs [low, high] with low <= high; you sent [{lo}, {hi}]"
        )));
    }
    Ok(())
}

/// The draft to approve: not blank, and within the length a request takes.
fn checked_draft_text(at: &str, text: &str) -> Result<()> {
    if text.trim().is_empty() {
        return Err(invalid(format!(
            "{at}: text is required: the draft to approve"
        )));
    }
    if text.chars().count() > MAX_TEXT_CHARS {
        return Err(invalid(format!(
            "{at}: text must have at most {MAX_TEXT_CHARS} characters"
        )));
    }
    Ok(())
}

/// The read-only lines above a draft: at most `MAX_META`, each with a label and a value.
fn checked_meta(at: &str, meta: Vec<Meta>) -> Result<Vec<Meta>> {
    if meta.len() > MAX_META {
        return Err(invalid(format!(
            "{at}: at most {MAX_META} meta lines; you sent {}",
            meta.len()
        )));
    }
    meta.iter()
        .map(|m| {
            Ok(Meta {
                label: required_short(&m.label, "meta label", MAX_LABEL_CHARS, at)?,
                value: required_short(&m.value, "meta value", MAX_LABEL_CHARS, at)?,
            })
        })
        .collect::<Result<Vec<_>>>()
}

fn checked_block(i: usize, block: Block) -> Result<Block> {
    let at = place(i, &block);
    let at = at.as_str();
    let fallback = block.type_name();
    Ok(match block {
        Block::Text { text } => {
            let text = trimmed(&text);
            if text.is_empty() {
                return Err(invalid(format!("{at}: text is required")));
            }
            if text.chars().count() > MAX_TEXT_CHARS {
                return Err(invalid(format!(
                    "{at}: text must have at most {MAX_TEXT_CHARS} characters"
                )));
            }
            Block::Text { text }
        }
        Block::Image {
            attachment,
            caption,
        } => Block::Image {
            attachment: attachment_field(&attachment, "attachment", at)?,
            caption: short(&caption, "caption", MAX_LABEL_CHARS, at)?,
        },
        Block::Compare { a, b, caption } => {
            let pane = |p: Pane, side: &str| -> Result<Pane> {
                Ok(Pane {
                    label: required_short(&p.label, &format!("{side}.label"), MAX_LABEL_CHARS, at)?,
                    attachment: attachment_field(&p.attachment, &format!("{side}.attachment"), at)?,
                })
            };
            Block::Compare {
                a: pane(a, "a")?,
                b: pane(b, "b")?,
                caption: short(&caption, "caption", MAX_LABEL_CHARS, at)?,
            }
        }
        Block::Demo {
            attachment,
            title,
            frame,
            caption,
        } => Block::Demo {
            attachment: attachment_field(&attachment, "attachment", at)?,
            title: short(&title, "title", MAX_LABEL_CHARS, at)?,
            frame,
            caption: short(&caption, "caption", MAX_LABEL_CHARS, at)?,
        },
        Block::Choice { id, label, options } => {
            let options = checked_options(&options, at)?;
            one_recommended(options.iter().filter(|o| o.recommended).count(), at)?;
            Block::Choice {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                options,
            }
        }
        Block::Multi {
            id,
            label,
            options,
            min,
            max,
        } => {
            let options = checked_options(&options, at)?;
            let (lo, hi) = (min.unwrap_or(1), max.unwrap_or(options.len()));
            if !(1 <= lo && lo <= hi && hi <= options.len()) {
                return Err(invalid(format!(
                    "{at}: needs 1 <= min <= max <= {} (the options); you sent min {lo}, max {hi}",
                    options.len()
                )));
            }
            Block::Multi {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                options,
                min,
                max,
            }
        }
        Block::Number {
            id,
            label,
            unit,
            min,
            max,
            step,
            suggested,
        } => {
            let scale = Scale {
                min: &min,
                max: &max,
                step: step.as_ref(),
            };
            scale.check(at, "number")?;
            if let Some(why) = suggested.as_ref().and_then(|s| scale.misfit(s)) {
                return Err(invalid(format!("{at}: suggested {why}")));
            }
            Block::Number {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                unit: short(&unit, "unit", MAX_UNIT_CHARS, at)?,
                min,
                max,
                step,
                suggested,
            }
        }
        Block::Range {
            id,
            label,
            unit,
            min,
            max,
            step,
            suggested,
        } => {
            let scale = Scale {
                min: &min,
                max: &max,
                step: step.as_ref(),
            };
            scale.check(at, "range")?;
            if let Some(band) = &suggested {
                checked_band(&scale, band, at)?;
            }
            Block::Range {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                unit: short(&unit, "unit", MAX_UNIT_CHARS, at)?,
                min,
                max,
                step,
                suggested,
            }
        }
        Block::Variants { id, label, options } => {
            if !(MIN_OPTIONS..=MAX_OPTIONS).contains(&options.len()) {
                return Err(invalid(format!(
                    "{at}: needs {MIN_OPTIONS} to {MAX_OPTIONS} options; you sent {}",
                    options.len()
                )));
            }
            let options = options
                .iter()
                .enumerate()
                .map(|(n, o)| checked_variant(n, o, at))
                .collect::<Result<Vec<_>>>()?;
            unique_option_ids(options.iter().map(|o| o.id.as_str()), at)?;
            one_recommended(options.iter().filter(|o| o.recommended).count(), at)?;
            Block::Variants {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                options,
            }
        }
        Block::FreeText {
            id,
            label,
            placeholder,
            optional,
        } => {
            refuse_optional_word(at, optional, label.as_deref(), placeholder.as_deref())?;
            Block::FreeText {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                placeholder: short(&placeholder, "placeholder", MAX_LABEL_CHARS, at)?,
                optional,
            }
        }
        Block::Approval { id, label } => Block::Approval {
            id: id_field(&id, fallback, at)?,
            label: short(&label, "label", MAX_LABEL_CHARS, at)?,
        },
        Block::Draft {
            id,
            label,
            text,
            format,
            meta,
        } => {
            checked_draft_text(at, &text)?;
            let meta = checked_meta(at, meta)?;
            Block::Draft {
                id: id_field(&id, fallback, at)?,
                label: short(&label, "label", MAX_LABEL_CHARS, at)?,
                text,
                format,
                meta,
            }
        }
    })
}

/// The blocks as stored: trimmed, every answer block and option with an id,
/// or the first rule they break, said so the asker can fix it.
pub fn checked_blocks(blocks: Vec<Block>) -> Result<Vec<Block>> {
    if blocks.len() > MAX_BLOCKS {
        return Err(invalid(format!(
            "a request takes at most {MAX_BLOCKS} blocks; you sent {}",
            blocks.len()
        )));
    }
    let blocks = blocks
        .into_iter()
        .enumerate()
        .map(|(i, b)| checked_block(i, b))
        .collect::<Result<Vec<_>>>()?;
    let answers: Vec<&Block> = blocks.iter().filter(|b| b.answer_id().is_some()).collect();
    if answers.is_empty() {
        return Err(invalid(
            "a request needs a block to answer: choice, multi, number, range, variants, free_text, approval or draft".into(),
        ));
    }
    if answers
        .iter()
        .all(|b| matches!(b, Block::FreeText { optional: true, .. }))
    {
        return Err(invalid(
            "a request needs at least one block to answer that is required; an optional free_text alone leaves nothing to answer".into(),
        ));
    }
    if answers.len() > MAX_ANSWER_BLOCKS {
        return Err(invalid(format!(
            "one decision per request: at most {MAX_ANSWER_BLOCKS} blocks to answer; you sent {}. Ask the rest in another request",
            answers.len()
        )));
    }
    let has_draft = answers.iter().any(|b| matches!(b, Block::Draft { .. }));
    if has_draft && answers.iter().any(|b| matches!(b, Block::Approval { .. })) {
        return Err(invalid(
            "a draft is approved by itself (they may edit it first): drop the approval block"
                .into(),
        ));
    }
    if answers.len() > 1 && answers.iter().any(|b| b.is_approval()) {
        return Err(invalid(
            "an approval or a draft is the only block to answer in its request; ask the rest in another request".into(),
        ));
    }
    let mut seen = BTreeSet::new();
    for id in answers.iter().filter_map(|b| b.answer_id()) {
        if !seen.insert(id) {
            return Err(invalid(format!(
                "two blocks to answer have id {id:?}; give each its own id"
            )));
        }
    }
    Ok(blocks)
}

/// The app as stored: a host name, lowercased, and a name (the domain when
/// none is given).
pub fn checked_app(app: Option<App>) -> Result<Option<App>> {
    let Some(app) = app else {
        return Ok(None);
    };
    let domain = app.domain.trim().trim_end_matches('.').to_ascii_lowercase();
    let label_ok = |l: &str| {
        !l.is_empty()
            && l.len() <= 63
            && !l.starts_with('-')
            && !l.ends_with('-')
            && l.chars().all(|c| c.is_ascii_alphanumeric() || c == '-')
    };
    if domain.len() > MAX_DOMAIN_CHARS || !domain.split('.').all(label_ok) {
        return Err(invalid(format!(
            "app.domain must be a host name like mail.google.com, not a URL; you sent {:?}",
            app.domain
        )));
    }
    let name = short(&app.name, "app.name", MAX_APP_NAME_CHARS, "app")?
        .unwrap_or_else(|| domain.strip_prefix(WWW).unwrap_or(&domain).to_string());
    Ok(Some(App {
        domain,
        name: Some(name),
    }))
}

/// Every attachment the blocks name, with what it is used as.
pub fn attachment_uses(blocks: &[Block]) -> Vec<(&str, Use)> {
    let mut out = Vec::new();
    for block in blocks {
        match block {
            Block::Image { attachment, .. } => out.push((attachment.as_str(), Use::Image)),
            Block::Compare { a, b, .. } => {
                out.push((a.attachment.as_str(), Use::Image));
                out.push((b.attachment.as_str(), Use::Image));
            }
            Block::Demo { attachment, .. } => out.push((attachment.as_str(), Use::Demo)),
            Block::Variants { options, .. } => {
                for o in options {
                    if let Some(image) = &o.image {
                        out.push((image.as_str(), Use::Image));
                    }
                    if let Some(demo) = &o.demo {
                        out.push((demo.as_str(), Use::Demo));
                    }
                }
            }
            _ => {}
        }
    }
    out
}

fn note_of(note: &Option<String>) -> Option<String> {
    note.as_deref()
        .map(str::trim)
        .filter(|n| !n.is_empty())
        .map(str::to_string)
}

fn label_of<'a>(ids: impl Iterator<Item = (&'a str, &'a str)>, option: &str) -> Option<String> {
    ids.into_iter()
        .find(|(id, _)| *id == option)
        .map(|(_, label)| label.to_string())
}

fn mismatch(id: &str, block: &Block, value: &BlockValue) -> Error {
    let sent = serde_json::to_value(value)
        .ok()
        .and_then(|v| v.get("type").and_then(|t| t.as_str().map(str::to_string)))
        .unwrap_or_default();
    invalid(format!(
        "values.{id} is a {} block: send {{\"type\":\"{}\", ...}}; you sent type {sent:?}",
        block.type_name(),
        block.type_name()
    ))
}

/// One block's value as recorded, or why it does not fit the block.
fn fitted_value(id: &str, block: &Block, value: &BlockValue) -> Result<BlockValue> {
    let at = format!("values.{id}");
    let unknown_option = |option: &str, known: Vec<&str>| {
        invalid(format!(
            "{at}: option {option:?} is not one of {}",
            known.join(", ")
        ))
    };
    Ok(match (block, value) {
        (Block::Choice { options, .. }, BlockValue::Choice { option, .. }) => {
            let pairs = || options.iter().map(|o| (o.id.as_str(), o.label.as_str()));
            let label = label_of(pairs(), option)
                .ok_or_else(|| unknown_option(option, pairs().map(|p| p.0).collect()))?;
            BlockValue::Choice {
                option: option.clone(),
                label,
            }
        }
        (Block::Variants { options, .. }, BlockValue::Variants { option, .. }) => {
            let pairs = || options.iter().map(|o| (o.id.as_str(), o.label.as_str()));
            let label = label_of(pairs(), option)
                .ok_or_else(|| unknown_option(option, pairs().map(|p| p.0).collect()))?;
            BlockValue::Variants {
                option: option.clone(),
                label,
            }
        }
        (
            Block::Multi {
                options, min, max, ..
            },
            BlockValue::Multi {
                options: picked, ..
            },
        ) => {
            let known: Vec<&str> = options.iter().map(|o| o.id.as_str()).collect();
            let chosen: BTreeSet<&str> = picked.iter().map(String::as_str).collect();
            if chosen.len() != picked.len() {
                return Err(invalid(format!("{at}: an option is picked twice")));
            }
            if let Some(stray) = chosen.iter().find(|p| !known.contains(p)) {
                return Err(unknown_option(stray, known));
            }
            let (lo, hi) = (min.unwrap_or(1), max.unwrap_or(options.len()));
            if !(lo..=hi).contains(&chosen.len()) {
                return Err(invalid(format!(
                    "{at}: pick {lo} to {hi} options; you picked {}",
                    chosen.len()
                )));
            }
            // In the order the block lists them.
            let ordered: Vec<&ChoiceOption> = options
                .iter()
                .filter(|o| chosen.contains(o.id.as_str()))
                .collect();
            BlockValue::Multi {
                options: ordered.iter().map(|o| o.id.clone()).collect(),
                labels: ordered.iter().map(|o| o.label.clone()).collect(),
            }
        }
        (
            Block::Number {
                min,
                max,
                step,
                unit,
                ..
            },
            BlockValue::Number { value: n, .. },
        ) => {
            let scale = Scale {
                min,
                max,
                step: step.as_ref(),
            };
            if let Some(why) = scale.misfit(n) {
                return Err(invalid(format!("{at}: {why}")));
            }
            let (unit, unit_first) = unit_of(unit);
            BlockValue::Number {
                value: n.clone(),
                unit,
                unit_first,
            }
        }
        (
            Block::Range {
                min,
                max,
                step,
                unit,
                ..
            },
            BlockValue::Range {
                min: lo, max: hi, ..
            },
        ) => {
            let scale = Scale {
                min,
                max,
                step: step.as_ref(),
            };
            if let Some(why) = scale.misfit(lo).or_else(|| scale.misfit(hi)) {
                return Err(invalid(format!("{at}: {why}")));
            }
            if float(lo) > float(hi) {
                return Err(invalid(format!(
                    "{at}: needs min <= max; you sent min {lo}, max {hi}"
                )));
            }
            let (unit, unit_first) = unit_of(unit);
            BlockValue::Range {
                min: lo.clone(),
                max: hi.clone(),
                unit,
                unit_first,
            }
        }
        (Block::FreeText { .. }, BlockValue::FreeText { text }) => {
            let text = trimmed(text);
            if text.is_empty() {
                return Err(invalid(format!("{at}: text is required")));
            }
            BlockValue::FreeText { text }
        }
        (Block::Approval { .. }, BlockValue::Approval { approved, note }) => BlockValue::Approval {
            approved: *approved,
            note: note_of(note),
        },
        (
            Block::Draft { text: written, .. },
            BlockValue::Draft {
                approved,
                text,
                note,
                ..
            },
        ) => {
            let text = text.clone().unwrap_or_else(|| written.clone());
            if *approved && text.trim().is_empty() {
                return Err(invalid(format!("{at}: an approved draft cannot be empty")));
            }
            if text.chars().count() > MAX_TEXT_CHARS {
                return Err(invalid(format!(
                    "{at}: text must have at most {MAX_TEXT_CHARS} characters"
                )));
            }
            BlockValue::Draft {
                approved: *approved,
                changed: text != *written,
                text: Some(text),
                note: note_of(note),
            }
        }
        _ => return Err(mismatch(id, block, value)),
    })
}

/// The answer as recorded, or why it does not fit the blocks: a value of the
/// right type for every required block to answer (an optional `free_text` may
/// be absent or blank and then has no value), or own words instead. An approval
/// or a draft takes own words only as the note of its value.
pub fn fitted_answer(blocks: &[Block], answer: &AnswerDraft) -> Result<AnswerDraft> {
    let words = answer
        .words
        .as_deref()
        .map(str::trim)
        .filter(|w| !w.is_empty());
    let approval = blocks.iter().find(|b| b.is_approval());
    match (words, answer.values.is_empty()) {
        (Some(_), false) => Err(invalid(
            "send values or words, not both: words answer instead of the controls".into(),
        )),
        (Some(words), true) => match approval {
            Some(block) => Err(invalid(format!(
                "this is an approval: own words go in the note, like {{\"values\":{{\"{}\":{{\"type\":\"{}\",\"approved\":true,\"note\":\"...\"}}}}}}",
                block.answer_id().unwrap_or_default(),
                block.type_name()
            ))),
            None => Ok(AnswerDraft::words(words)),
        },
        (None, true) => Err(invalid(
            "an answer needs values (one per block to answer, by id) or words".into(),
        )),
        (None, false) => {
            let by_id: BTreeMap<&str, &Block> = blocks
                .iter()
                .filter_map(|b| b.answer_id().map(|id| (id, b)))
                .collect();
            if let Some(stray) = answer.values.keys().find(|k| !by_id.contains_key(k.as_str())) {
                return Err(invalid(format!(
                    "values.{stray}: no block to answer has that id; the ids are {}",
                    by_id.keys().copied().collect::<Vec<_>>().join(", ")
                )));
            }
            let mut values = BTreeMap::new();
            for (id, block) in by_id {
                let optional = matches!(block, Block::FreeText { optional: true, .. });
                let Some(value) = answer.values.get(id) else {
                    if optional {
                        continue;
                    }
                    return Err(invalid(format!(
                        "values.{id} is missing: every block to answer needs a value ({} {id:?})",
                        block.type_name()
                    )));
                };
                if optional
                    && matches!(value, BlockValue::FreeText { text } if text.trim().is_empty())
                {
                    continue;
                }
                values.insert(id.to_string(), fitted_value(id, block, value)?);
            }
            Ok(AnswerDraft {
                values,
                words: None,
            })
        }
    }
}

/// The answer with the option labels and units its blocks give, where it has
/// none: old answers kept only the option's position and the bare number.
pub fn labelled(blocks: &[Block], mut answer: AnswerDraft) -> AnswerDraft {
    for (id, value) in answer.values.iter_mut() {
        if let (
            BlockValue::Number {
                unit, unit_first, ..
            }
            | BlockValue::Range {
                unit, unit_first, ..
            },
            Some(Block::Number { unit: given, .. } | Block::Range { unit: given, .. }),
        ) = (
            &mut *value,
            blocks.iter().find(|b| b.answer_id() == Some(id)),
        ) {
            if unit.is_none() {
                (*unit, *unit_first) = unit_of(given);
            }
            continue;
        }
        let options: Vec<(&str, &str)> = match blocks.iter().find(|b| b.answer_id() == Some(id)) {
            Some(Block::Choice { options, .. } | Block::Multi { options, .. }) => options
                .iter()
                .map(|o| (o.id.as_str(), o.label.as_str()))
                .collect(),
            Some(Block::Variants { options, .. }) => options
                .iter()
                .map(|o| (o.id.as_str(), o.label.as_str()))
                .collect(),
            _ => continue,
        };
        match value {
            BlockValue::Choice { option, label } | BlockValue::Variants { option, label }
                if label.is_empty() =>
            {
                *label = label_of(options.into_iter(), option).unwrap_or_default();
            }
            _ => {}
        }
    }
    answer
}

/// Said in the answer to a request that asks about a design in words only.
pub const VISUAL_HINT: &str =
    "If this is about a design, `variants` with a `demo` or `image` lets the human see it.";

/// Words that mark a question as being about how something looks, moves or reads.
const VISUAL_WORDS: [&str; 20] = [
    "layout",
    "layouts",
    "design",
    "designs",
    "where",
    "look",
    "looks",
    "show",
    "screen",
    "screens",
    "copy",
    "colour",
    "colours",
    "color",
    "colors",
    "icon",
    "icons",
    "animation",
    "animations",
    "spacing",
];

fn mentions_visual_word(text: &str) -> bool {
    text.split(|c: char| !c.is_alphanumeric())
        .any(|word| VISUAL_WORDS.contains(&word.to_lowercase().as_str()))
}

/// A nudge for a request made only of `text` and `choice` blocks whose title or
/// text is about something to look at. It never changes what is stored.
pub fn visual_hint(title: &str, blocks: &[Block]) -> Option<&'static str> {
    let only_text_and_choice = blocks
        .iter()
        .all(|b| matches!(b, Block::Text { .. } | Block::Choice { .. }));
    let has_choice = blocks.iter().any(|b| matches!(b, Block::Choice { .. }));
    if !only_text_and_choice || !has_choice {
        return None;
    }
    let in_text = blocks.iter().any(|b| match b {
        Block::Text { text } => mentions_visual_word(text),
        _ => false,
    });
    (mentions_visual_word(title) || in_text).then_some(VISUAL_HINT)
}

#[cfg(test)]
mod tests;
