//! What a page says about a notification, checked. Nothing in it is trusted: a
//! workspace, issue or request the server could not have made drops the whole
//! message, long text is cut, and the address is built from what passed.

use serde::Deserialize;

use super::picture::Picture;

/// One notification per issue and workspace: two workspaces may use one key.
#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct Key {
    workspace: String,
    issue: String,
}

impl Key {
    pub fn new(workspace: &str, issue: &str) -> Option<Self> {
        (is_slug(workspace) && is_issue_key(issue)).then(|| Self {
            workspace: workspace.to_string(),
            issue: issue.to_string(),
        })
    }

    #[cfg(target_os = "macos")]
    pub fn identifier(&self) -> String {
        format!("{}/{}", self.workspace, self.issue)
    }
}

/// What `clear_notification` and `notifications_up` name.
#[derive(Deserialize)]
pub struct Named {
    pub workspace: String,
    pub issue: String,
}

/// A `show` of `GET /api/me/notifications/stream`, as the page got it.
#[derive(Deserialize)]
pub struct Show {
    v: u64,
    workspace: String,
    issue: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    count: u64,
    alert: bool,
    newest: Newest,
    #[serde(default)]
    open: Open,
}

#[derive(Deserialize)]
struct Newest {
    #[serde(default)]
    kind: String,
    #[serde(default)]
    actor: String,
    #[serde(default)]
    text: String,
}

#[derive(Default, Deserialize)]
struct Open {
    request: Option<String>,
}

const WIRE_VERSION: u64 = 1;
/// The `newest.kind` of a reminder: an issue's due time came.
const DUE_KIND: &str = "due";
const SLUG_LENGTH: std::ops::RangeInclusive<usize> = 2..=32;
const PROJECT_KEY_LENGTH: std::ops::RangeInclusive<usize> = 2..=8;
const MAX_NUMBER_DIGITS: usize = 10;
const REQUEST_PREFIX: &str = "r_";
const REQUEST_HEX: usize = 12;
/// What the web app listens for: `OPEN_EVENT` in web/src/push/desktop.ts.
const OPEN_EVENT: &str = "zirkular:open";
// The longest a server sends: more is cut, not dropped.
const MAX_TITLE: usize = 300;
const MAX_ACTOR: usize = 80;
const MAX_TEXT: usize = 200;

/// A notification ready for the system.
#[derive(Debug, PartialEq, Eq)]
pub struct Note {
    pub key: Key,
    pub title: String,
    pub body: String,
    pub sound: bool,
    /// The page a click opens, on the chosen server.
    pub path: String,
    /// Of who wrote the newest item. Not in the message: see `picture`.
    pub picture: Option<Picture>,
}

impl Show {
    pub fn note(self) -> Option<Note> {
        if self.v != WIRE_VERSION {
            return None;
        }
        let key = Key::new(&self.workspace, &self.issue)?;
        let path = match self.open.request {
            Some(request) => {
                is_request_id(&request).then_some(())?;
                format!("/{}/decisions/{request}", key.workspace)
            }
            None => format!("/{}/issue/{}", key.workspace, key.issue),
        };
        // The words of `notificationOf` in web/public/sw.js. A reminder is nobody's words:
        // its title goes without the key, which follows when it was due.
        let mut title = line(&self.title, MAX_TITLE);
        let actor = line(&self.newest.actor, MAX_ACTOR);
        let mut body = line(&self.newest.text, MAX_TEXT);
        if self.newest.kind == DUE_KIND {
            body = format!("{body} \u{b7} {}", key.issue);
        } else {
            title = format!("{} {title}", key.issue);
        }
        if !actor.is_empty() {
            body = format!("{actor}: {body}");
        }
        if self.count > 1 {
            body = format!("{body} \u{b7} {} new", self.count);
        }
        Some(Note {
            key,
            title,
            body,
            sound: self.alert,
            path,
            picture: None,
        })
    }
}

/// A workspace slug: `valid_slug` in the server.
fn is_slug(slug: &str) -> bool {
    SLUG_LENGTH.contains(&slug.len())
        && slug
            .chars()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')
        && !slug.starts_with('-')
        && !slug.ends_with('-')
}

/// A project key and a number, such as `ZIR-22`.
fn is_issue_key(issue: &str) -> bool {
    let Some((project, number)) = issue.split_once('-') else {
        return false;
    };
    PROJECT_KEY_LENGTH.contains(&project.len())
        && project.starts_with(|c: char| c.is_ascii_uppercase())
        && project
            .chars()
            .all(|c| c.is_ascii_uppercase() || c.is_ascii_digit())
        && (1..=MAX_NUMBER_DIGITS).contains(&number.len())
        && number.chars().all(|c| c.is_ascii_digit())
        && !number.starts_with('0')
}

fn is_request_id(id: &str) -> bool {
    id.strip_prefix(REQUEST_PREFIX).is_some_and(|hex| {
        hex.len() == REQUEST_HEX && hex.chars().all(|c| matches!(c, '0'..='9' | 'a'..='f'))
    })
}

/// `text` on one line, at most `max` characters.
fn line(text: &str, max: usize) -> String {
    let mut chars = text.chars().map(|c| if c.is_control() { ' ' } else { c });
    let mut line: String = chars.by_ref().take(max).collect();
    if chars.next().is_some() {
        line.pop();
        line.push('…');
    }
    line
}

/// Opens `path` in the page without a reload: the web app cancels the event and
/// routes there itself. A page that does not is taken to the address. The app
/// needs no event access and no text is spliced into the script unescaped.
pub fn open_script(address: &str, path: &str) -> String {
    let quoted = |text: &str| serde_json::Value::from(text).to_string();
    format!(
        "(() => {{ const open = new CustomEvent('{OPEN_EVENT}', \
         {{ cancelable: true, detail: {path} }}); \
         if (window.dispatchEvent(open)) location.assign({address}) }})()",
        path = quoted(path),
        address = quoted(address),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};

    fn wire() -> Value {
        json!({
            "v": 1, "type": "show", "workspace": "home", "issue": "ZIR-22",
            "title": "Ship it", "count": 1, "alert": true,
            "newest": {"kind": "mention", "actor": "Ana", "text": "can you look?"},
            "open": {"issue": "ZIR-22"},
        })
    }

    fn note(change: impl FnOnce(&mut Value)) -> Option<Note> {
        let mut message = wire();
        change(&mut message);
        serde_json::from_value::<Show>(message).ok()?.note()
    }

    #[test]
    fn says_what_the_web_push_says() {
        let one = note(|_| {}).unwrap();
        assert_eq!(one.title, "ZIR-22 Ship it");
        assert_eq!(one.body, "Ana: can you look?");
        assert!(one.sound);
        let more = note(|m| {
            m["count"] = json!(3);
            m["alert"] = json!(false);
            m["newest"]["actor"] = json!("");
        })
        .unwrap();
        assert_eq!(more.body, "can you look? \u{b7} 3 new");
        assert!(!more.sound);
    }

    /// A reminder as the page hands it: `text` is the server's, or the page's with this computer's time.
    fn reminder(m: &mut Value, text: &str) {
        m["issue"] = json!("HOM-14");
        m["title"] = json!("Water the plants");
        m["newest"] = json!({"kind": "due", "actor": "", "actor_id": "", "text": text, "due_at": 1_798_380_000_000_u64});
        m["open"] = json!({"issue": "HOM-14"});
    }

    #[test]
    fn a_reminder_puts_the_key_after_when_it_was_due() {
        let one = note(|m| reminder(m, "Was due Dec 26, 23:00")).unwrap();
        assert_eq!(one.title, "Water the plants");
        assert_eq!(one.body, "Was due Dec 26, 23:00 \u{b7} HOM-14");
        assert_eq!(one.path, "/home/issue/HOM-14");
        assert!(one.sound);
        let more = note(|m| {
            reminder(m, "Due now \u{b7} 15:00");
            m["count"] = json!(3);
        })
        .unwrap();
        assert_eq!(more.body, "Due now \u{b7} 15:00 \u{b7} HOM-14 \u{b7} 3 new");
    }

    #[test]
    fn a_click_opens_the_request_or_else_the_issue() {
        assert_eq!(note(|_| {}).unwrap().path, "/home/issue/ZIR-22");
        let asked = note(|m| m["open"] = json!({"request": "r_0123456789ab"})).unwrap();
        assert_eq!(asked.path, "/home/decisions/r_0123456789ab");
    }

    #[test]
    fn drops_what_the_server_could_not_have_sent() {
        for (field, bad) in [
            (
                "workspace",
                vec!["", "a", "Home", "-ab", "ab-", "a/b", "..", "a b"],
            ),
            ("workspace", vec![&"a".repeat(33)]),
            (
                "issue",
                vec![
                    "ZIR",
                    "ZIR-",
                    "-1",
                    "zir-1",
                    "Z-1",
                    "1AB-2",
                    "ABCDEFGHI-1",
                    "ZIR-0",
                    "ZIR-01",
                    "ZIR-1/..",
                    "ZIR-1?x",
                    "ZIR-12345678901",
                ],
            ),
        ] {
            for value in bad {
                assert_eq!(note(|m| m[field] = json!(value)), None, "{field} {value}");
            }
        }
        for request in [
            "",
            "r_",
            "r_XYZ",
            "x_0123456789ab",
            "r_0123456789abc",
            "r_012345/789ab",
        ] {
            let message = note(|m| m["open"] = json!({ "request": request }));
            assert_eq!(message, None, "request {request}");
        }
        assert_eq!(note(|m| m["v"] = json!(2)), None, "an unknown version");
        assert_eq!(note(|m| m["count"] = json!(-1)), None, "a negative count");
    }

    #[test]
    fn takes_the_shortest_and_longest_names_the_server_allows() {
        assert!(Key::new("ab", "ME-1").is_some());
        let longest = "a-".repeat(15) + "zz";
        assert_eq!(longest.len(), 32);
        assert!(Key::new(&longest, "ABCDEFG8-1234567890").is_some());
    }

    #[test]
    fn cuts_long_text_and_keeps_one_line() {
        let long = note(|m| {
            m["title"] = json!("é".repeat(5000));
            m["newest"]["actor"] = json!("a".repeat(5000));
            m["newest"]["text"] = json!("one\ntwo\u{0}three".to_string() + &"x".repeat(5000));
        })
        .unwrap();
        assert_eq!(long.title.chars().count(), "ZIR-22 ".len() + MAX_TITLE);
        assert!(long.title.ends_with('…'));
        assert!(long.body.chars().count() <= MAX_ACTOR + ": ".len() + MAX_TEXT);
        assert!(long.body.contains("one two three"));
    }

    #[test]
    fn the_script_carries_the_path_as_data() {
        let script = open_script("https://z.example.com/\"+alert(1)+\"", "/a\");alert(1);(\"");
        assert!(script.contains(r#""/a\");alert(1);(\"""#), "{script}");
        assert!(script.contains(r#"\"+alert(1)+\""#), "{script}");
    }
}
