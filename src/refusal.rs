//! Refused input in plain words: which field, what was sent, what is valid.
//! REST bodies and queries and MCP tool arguments all go through here, so none
//! of the parser's own words reach a caller. The first broken field is enough.

use std::borrow::Cow;

use serde::de::DeserializeOwned;
use serde_json::{json, Value};

/// What a message calls the input as a whole.
pub const BODY: &str = "the body";
pub const ARGUMENTS: &str = "the arguments";
const QUERY: &str = "the query";

/// A value nobody sends, put in place of another to find out which one broke.
const PROBE: &str = "\u{1}probe";
/// The most places tried before the message settles for the one it has.
const MAX_PROBES: usize = 64;
/// How much of what was sent a message quotes.
const MAX_QUOTED: usize = 60;

/// Where the right one is found, for a member, an epic or a label nobody has.
pub const FIND_MEMBERS: &str =
    "`get_workspace` or `GET /api/members` lists the members and their ids";
pub const FIND_EPICS: &str = "`get_workspace` with `project`, or `GET /api/projects/{id}/epics`, \
                              lists a project's epics and their ids";
pub const FIND_VIEWS: &str = "`get_workspace` with `project`, or `GET /api/projects/{id}/views`, \
                              lists a project's views and their ids";
pub const FIND_LABELS: &str = "`get_workspace` or `GET /api/labels` lists the labels";

/// What was sent, quoted where it would not read on its own: blank, or spaced.
pub fn shown(sent: &str) -> Cow<'_, str> {
    if sent.is_empty() || sent.contains(char::is_whitespace) {
        quoted(&Value::from(sent)).into()
    } else {
        sent.into()
    }
}

/// A member id nobody the caller knows of has.
pub fn no_member(id: &str) -> String {
    format!("member {} not found; {FIND_MEMBERS}", shown(id))
}

/// The moment as a human reads it: `2026-12-26 14:00 UTC`.
pub fn utc_minute(ms: i64) -> String {
    jiff::Timestamp::from_millisecond(ms).map_or_else(
        |_| "further on than a date can say".into(),
        |at| at.strftime("%Y-%m-%d %H:%M UTC").to_string(),
    )
}

/// The words for a name that is none of the ones a field takes.
pub fn not_one_of(field: &str, sent: &str, valid: &[&str]) -> String {
    let sent = quoted(&Value::from(sent));
    format!("{field}: {sent} is not one of {}", valid.join(", "))
}

/// A JSON request body as a `T`.
pub fn body<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, String> {
    let mut json = serde_json::Deserializer::from_slice(bytes);
    let read: Result<T, _> = serde_path_to_error::deserialize(&mut json)
        .map_err(|e| e.into_inner())
        .and_then(|read| json.end().map(|()| read));
    let error = match read {
        Ok(read) => return Ok(read),
        Err(error) => error,
    };
    match serde_json::from_slice::<Value>(bytes) {
        Err(broken) => Err(not_json(&broken)),
        // A key sent twice is gone from the `Value`, which then reads.
        Ok(sent) => Err(value::<T>(&sent, BODY)
            .err()
            .unwrap_or_else(|| plain(&error.to_string(), BODY))),
    }
}

/// JSON that is already parsed, like a tool's arguments, as a `T`.
pub fn value<T: DeserializeOwned>(sent: &Value, whole: &str) -> Result<T, String> {
    serde_path_to_error::deserialize(sent).map_err(|e| {
        let path = steps(e.path());
        explain::<T>(sent, path, &e.into_inner().to_string(), whole)
    })
}

/// A query string as a `T`.
pub fn query<T: DeserializeOwned>(query: &str) -> Result<T, String> {
    let pairs = form_urlencoded::parse(query.as_bytes());
    let read = serde_urlencoded::Deserializer::new(pairs);
    serde_path_to_error::deserialize(read).map_err(|e| {
        let field = match steps(e.path()).first() {
            Some(Step::Key(field)) => field.clone(),
            _ => QUERY.to_string(),
        };
        let message = e.into_inner().to_string();
        let sent = form_urlencoded::parse(query.as_bytes())
            .find(|(name, _)| *name == field)
            .map(|(_, sent)| quoted(&Value::from(sent)))
            .unwrap_or_default();
        let wanted = match message.as_str() {
            "provided string was not `true` or `false`" => "true or false",
            "invalid float literal" => "a number",
            "invalid digit found in string" | "cannot parse integer from empty string" => {
                "a whole number"
            }
            "number too large to fit in target type" => "a number this small",
            _ => return plain(&message, &field),
        };
        format!("{field}: {sent} is not {wanted}")
    })
}

#[derive(Debug, Clone, PartialEq)]
enum Step {
    Key(String),
    Index(usize),
}

fn steps(path: &serde_path_to_error::Path) -> Vec<Step> {
    use serde_path_to_error::Segment;
    path.iter()
        .filter_map(|segment| match segment {
            Segment::Seq { index } => Some(Step::Index(*index)),
            Segment::Map { key } => Some(Step::Key(key.clone())),
            Segment::Enum { .. } | Segment::Unknown => None,
        })
        .collect()
}

/// The path as the caller wrote it: `blocks[0].options[1]`.
fn named(path: &[Step], whole: &str) -> String {
    let mut name = String::new();
    for step in path {
        match step {
            Step::Key(key) if name.is_empty() => name.push_str(key),
            Step::Key(key) => {
                name.push('.');
                name.push_str(key);
            }
            Step::Index(index) => name.push_str(&format!("[{index}]")),
        }
    }
    if name.is_empty() {
        whole.to_string()
    } else {
        name
    }
}

fn at<'a>(sent: &'a Value, path: &[Step]) -> Option<&'a Value> {
    path.iter().try_fold(sent, |value, step| match step {
        Step::Key(key) => value.get(key),
        Step::Index(index) => value.get(index),
    })
}

fn at_mut<'a>(sent: &'a mut Value, path: &[Step]) -> Option<&'a mut Value> {
    path.iter().try_fold(sent, |value, step| match step {
        Step::Key(key) => value.get_mut(key),
        Step::Index(index) => value.get_mut(index),
    })
}

/// Why `sent` does not read as a `T`, if it does not.
fn failure<T: DeserializeOwned>(sent: &Value) -> Option<String> {
    serde_path_to_error::deserialize::<_, T>(sent)
        .err()
        .map(|e| e.into_inner().to_string())
}

/// The place that broke. The parser loses the path inside an enum told apart by
/// a field, like a decision block, so this changes one candidate under `under`
/// at a time: the one whose change changes the failure is the one.
fn locate<T: DeserializeOwned>(
    sent: &Value,
    under: &[Step],
    message: &str,
    candidate: impl Fn(&Value) -> bool,
    change: impl Fn(&mut Value),
) -> Option<Vec<Step>> {
    let mut found = vec![];
    collect(at(sent, under)?, under.to_vec(), &candidate, &mut found);
    found.into_iter().find(|path| {
        let mut changed = sent.clone();
        if let Some(value) = at_mut(&mut changed, path) {
            change(value);
        }
        failure::<T>(&changed).as_deref() != Some(message)
    })
}

fn collect(
    value: &Value,
    path: Vec<Step>,
    candidate: &impl Fn(&Value) -> bool,
    found: &mut Vec<Vec<Step>>,
) {
    if found.len() >= MAX_PROBES {
        return;
    }
    if candidate(value) {
        found.push(path.clone());
    }
    let below: Vec<(Step, &Value)> = match value {
        Value::Object(fields) => fields
            .iter()
            .map(|(key, value)| (Step::Key(key.clone()), value))
            .collect(),
        Value::Array(items) => items
            .iter()
            .enumerate()
            .map(|(index, value)| (Step::Index(index), value))
            .collect(),
        _ => vec![],
    };
    for (step, value) in below {
        let mut path = path.clone();
        path.push(step);
        collect(value, path, candidate, found);
    }
}

fn explain<T: DeserializeOwned>(
    sent: &Value,
    mut path: Vec<Step>,
    message: &str,
    whole: &str,
) -> String {
    if let Some((field, valid)) = unknown(message, "unknown field `") {
        if path.last() == Some(&Step::Key(field.to_string())) {
            path.pop();
        }
        let has = |v: &Value| v.get(field).is_some();
        let without = |v: &mut Value| {
            if let Some(fields) = v.as_object_mut() {
                fields.remove(field);
            }
        };
        let mut path = locate::<T>(sent, &path, message, has, without).unwrap_or(path);
        path.push(Step::Key(field.to_string()));
        return not_a_field(&named(&path, whole), &valid);
    }
    if let Some(field) = between(message, "missing field `", "`") {
        let lacks = |v: &Value| v.is_object() && v.get(field).is_none();
        let with = |v: &mut Value| {
            if let Some(fields) = v.as_object_mut() {
                fields.insert(field.to_string(), PROBE.into());
            }
        };
        let mut path = locate::<T>(sent, &path, message, lacks, with).unwrap_or(path);
        path.push(Step::Key(field.to_string()));
        return format!("`{}` is missing", named(&path, whole));
    }
    let replace = |v: &mut Value| *v = PROBE.into();
    if let Some((variant, valid)) = unknown(message, "unknown variant `") {
        let is = |v: &Value| v.as_str() == Some(variant);
        let path = locate::<T>(sent, &path, message, is, replace).unwrap_or(path);
        return not_one_of(&named(&path, whole), variant, &valid);
    }
    let Some((got, expected)) = mismatch(message) else {
        return plain(message, &named(&path, whole));
    };
    let path = match got {
        Some(got) => locate::<T>(sent, &path, message, |v| got.is(v), replace).unwrap_or(path),
        None => path,
    };
    let mut wanted = wanted(expected).to_string();
    if expected.starts_with("struct ") {
        // The parser lists a struct's fields only when it meets one it does not know.
        let mut probe = sent.clone();
        if let Some(value) = at_mut(&mut probe, &path) {
            *value = json!({ PROBE: null });
        }
        let listed = failure::<T>(&probe);
        if let Some((_, fields)) = listed
            .as_deref()
            .and_then(|m| unknown(m, "unknown field `"))
        {
            wanted = format!("{wanted} with {}", ticked(&fields));
        }
    }
    let sent = at(sent, &path).map(quoted).unwrap_or_default();
    format!("{}: {sent} is not {wanted}", named(&path, whole))
}

/// What the parser says it got, to find it again.
enum Got<'a> {
    Exactly(Value),
    Text(&'a str),
    Object,
    List,
}

impl Got<'_> {
    fn is(&self, value: &Value) -> bool {
        match self {
            Got::Exactly(exact) => value == exact,
            Got::Text(text) => value.as_str() == Some(text),
            Got::Object => value.is_object(),
            Got::List => value.is_array(),
        }
    }
}

/// `invalid type: <got>, expected <expected>` and its two siblings.
fn mismatch(message: &str) -> Option<(Option<Got<'_>>, &str)> {
    let rest = ["invalid type: ", "invalid value: ", "invalid length "]
        .iter()
        .find_map(|prefix| message.strip_prefix(prefix));
    let Some(rest) = rest else {
        return message
            .starts_with("data did not match")
            .then_some((None, ""));
    };
    let (got, expected) = rest.rsplit_once(", expected ")?;
    let number = |text: &str| serde_json::from_str::<Value>(text).ok().map(Got::Exactly);
    let got = if let Some(text) = between(got, "string \"", "\"") {
        Some(Got::Text(text))
    } else if let Some(n) = between(got, "integer `", "`") {
        number(n)
    } else if let Some(n) = between(got, "floating point `", "`") {
        number(n)
    } else if let Some(b) = between(got, "boolean `", "`") {
        number(b)
    } else {
        match got {
            "null" => Some(Got::Exactly(Value::Null)),
            "map" => Some(Got::Object),
            "sequence" => Some(Got::List),
            _ => None,
        }
    };
    Some((got, expected))
}

/// The parser's name for what a field takes, in ours.
fn wanted(expected: &str) -> &'static str {
    let starts = |prefixes: &[&str]| prefixes.iter().any(|p| expected.starts_with(p));
    match expected {
        "a string" | "a borrowed string" | "string" => "text",
        "a boolean" => "true or false",
        "f32" | "f64" | "a JSON number" | "a number" => "a number",
        "i8" | "i16" | "i32" | "i64" | "isize" => "a whole number",
        "u8" | "u16" | "u32" | "u64" | "usize" => "a whole number of 0 or more",
        _ if starts(&[
            "struct ",
            "a map",
            "map",
            "internally tagged",
            "adjacently tagged",
        ]) =>
        {
            "an object"
        }
        _ if starts(&["a sequence", "sequence", "an array", "a tuple", "tuple"]) => "a list",
        _ => "a value this field takes",
    }
}

fn not_a_field(name: &str, valid: &[&str]) -> String {
    if valid.is_empty() {
        format!("{name} is not a field here; there are none")
    } else {
        format!(
            "{name} is not a field here; the fields are {}",
            ticked(valid)
        )
    }
}

fn ticked(names: &[&str]) -> String {
    let names: Vec<String> = names.iter().map(|n| format!("`{n}`")).collect();
    names.join(", ")
}

/// The name after `prefix`, and the ones the message says would have done.
fn unknown<'a>(message: &'a str, prefix: &str) -> Option<(&'a str, Vec<&'a str>)> {
    let rest = message.strip_prefix(prefix)?;
    let (name, rest) = rest.split_once("`, ")?;
    Some((name, rest.split('`').skip(1).step_by(2).collect()))
}

fn between<'a>(text: &'a str, open: &str, close: &str) -> Option<&'a str> {
    text.strip_prefix(open)?.strip_suffix(close)
}

/// What is left: a duplicate, or a message written by our own code.
fn plain(message: &str, name: &str) -> String {
    let message = without_position(message);
    if let Some(field) = between(&message, "duplicate field `", "`") {
        return format!("{field} is there more than once");
    }
    if let Some(field) = between(&message, "missing field `", "`") {
        return format!("`{field}` is missing");
    }
    if let Some((field, valid)) = unknown(&message, "unknown field `") {
        return not_a_field(field, &valid);
    }
    if let Some((variant, valid)) = unknown(&message, "unknown variant `") {
        return not_one_of(name, variant, &valid);
    }
    format!("{name}: {message}")
}

fn without_position(message: &str) -> Cow<'_, str> {
    match message.rsplit_once(" at line ") {
        Some((before, _)) => before.into(),
        None => message.into(),
    }
}

fn not_json(error: &serde_json::Error) -> String {
    let what = match error.classify() {
        serde_json::error::Category::Eof => "it ends too early".into(),
        _ => without_position(&error.to_string()).into_owned(),
    };
    format!(
        "{BODY} is not valid JSON: {what} (line {}, character {})",
        error.line(),
        error.column()
    )
}

fn quoted(sent: &Value) -> String {
    let text = sent.to_string();
    match text.char_indices().nth(MAX_QUOTED) {
        Some((end, _)) => format!("{}…", &text[..end]),
        None => text,
    }
}
