//! What a push says (wire contract §4): the JSON a device decrypts, kept
//! small enough for the relay.

use serde::Serialize;
use serde_json::{json, Value};

use crate::auth;
use crate::model::{IssueId, IssueKey};

/// The wire version clients check; they ignore any other.
pub const VERSION: u8 = 1;
/// The plaintext stays under this, so the encrypted body stays under the
/// relay's 3000 bytes.
pub const MAX_PLAINTEXT: usize = 2800;
/// `newest.text` is one line of at most this many characters.
pub const MAX_TEXT_CHARS: usize = 140;
/// The longest `Topic` header a relay takes (RFC 8030, 5.4).
const MAX_TOPIC_CHARS: usize = 32;
const ELLIPSIS: char = '…';
const MENTION_OPEN: &str = "@{";
const MENTION_CLOSE: char = '}';
const FENCE: &str = "```";
const SHOW: &str = "show";
const CLEAR: &str = "clear";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Request,
    /// A comment that mentions them, or a description that newly does.
    Mention,
    Reply,
    /// The issue's due time came.
    Due,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Newest {
    pub kind: Kind,
    /// The name of who asked, mentioned or answered.
    pub actor: String,
    /// Their member id, by which a device finds their picture. The push never
    /// carries the picture.
    pub actor_id: String,
    pub text: String,
    /// The moment the issue is due, only with `Kind::Due`: a device writes the
    /// time in its own zone.
    pub due_at: Option<i64>,
}

/// Where tapping the notification goes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Open {
    Issue(IssueKey),
    Request(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Show {
    pub issue: IssueId,
    /// The slug of the workspace the issue is in: a key alone may name two.
    pub workspace: String,
    pub title: String,
    pub count: usize,
    pub alert: bool,
    pub newest: Newest,
    pub open: Open,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Message {
    /// Put up or replace the issue's notification.
    Show(Show),
    /// Take the issue's notification down.
    Clear { issue: IssueId, workspace: String },
}

impl Message {
    pub fn issue(&self) -> &IssueId {
        match self {
            Message::Show(show) => &show.issue,
            Message::Clear { issue, .. } => issue,
        }
    }

    pub fn workspace(&self) -> &str {
        match self {
            Message::Show(show) => &show.workspace,
            Message::Clear { workspace, .. } => workspace,
        }
    }

    /// What the relay replaces an undelivered push by: one per issue. A topic
    /// takes 32 characters that are safe in a URL, which an id is not.
    pub fn topic(&self) -> String {
        let mut topic = auth::hash_secret(self.issue().as_str());
        topic.truncate(MAX_TOPIC_CHARS);
        topic
    }

    pub fn json(&self) -> Value {
        match self {
            Message::Show(show) => {
                let mut newest = json!({
                    "kind": show.newest.kind,
                    "actor": show.newest.actor,
                    "actor_id": show.newest.actor_id,
                    "text": show.newest.text,
                });
                if let Some(due_at) = show.newest.due_at {
                    newest["due_at"] = due_at.into();
                }
                json!({
                    "v": VERSION,
                    "type": SHOW,
                    "issue": show.issue.key(),
                    "workspace": show.workspace,
                    "title": show.title,
                    "count": show.count,
                    "alert": show.alert,
                    "newest": newest,
                    "open": match &show.open {
                        Open::Issue(key) => json!({ "issue": key }),
                        Open::Request(id) => json!({ "request": id }),
                    },
                })
            }
            Message::Clear { issue, workspace } => json!({
                "v": VERSION,
                "type": CLEAR,
                "issue": issue.key(),
                "workspace": workspace,
            }),
        }
    }

    /// The JSON as sent, at most [`MAX_PLAINTEXT`] bytes: a long text is
    /// shortened first, then the title.
    pub fn plaintext(&self) -> Vec<u8> {
        let Message::Show(show) = self else {
            return self.json().to_string().into_bytes();
        };
        let mut show = show.clone();
        loop {
            let bytes = Message::Show(show.clone()).json().to_string().into_bytes();
            let Some(excess) = bytes.len().checked_sub(MAX_PLAINTEXT).filter(|&n| n > 0) else {
                return bytes;
            };
            if !show.newest.text.is_empty() {
                show.newest.text = without_bytes(&show.newest.text, excess);
            } else if !show.title.is_empty() {
                show.title = without_bytes(&show.title, excess);
            } else {
                return bytes;
            }
        }
    }
}

/// `text` with at least `excess` bytes of its JSON taken off the end, and an
/// ellipsis in their place; empty when that leaves nothing.
fn without_bytes(text: &str, excess: usize) -> String {
    let escaped = |c: char| serde_json::to_string(&c).map_or(6, |s| s.len() - 2);
    let mut to_drop = excess + ELLIPSIS.len_utf8();
    let mut kept = text.chars().collect::<Vec<_>>();
    while to_drop > 0 {
        match kept.pop() {
            Some(c) => to_drop = to_drop.saturating_sub(escaped(c)),
            None => return String::new(),
        }
    }
    kept.push(ELLIPSIS);
    kept.into_iter().collect()
}

fn is_id(id: &str) -> bool {
    !id.is_empty()
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

/// The ids of the `@{id}` mentions in `text`, in order.
pub fn mentioned(text: &str) -> impl Iterator<Item = &str> {
    text.match_indices(MENTION_OPEN).filter_map(|(at, _)| {
        let rest = &text[at + MENTION_OPEN.len()..];
        let id = &rest[..rest.find(MENTION_CLOSE)?];
        is_id(id).then_some(id)
    })
}

/// The cells of a Markdown table row, or `None` when no pipe splits the line.
/// `\|` is a pipe, and a pipe inside a code span does not split. The readers'
/// rule, as in the web's `markdown.ts`.
fn cells(line: &str) -> Option<Vec<String>> {
    let line = line.trim();
    let mut cells = vec![String::new()];
    let (mut at, mut split_last) = (0, false);
    while let Some(c) = line[at..].chars().next() {
        let rest = &line[at..];
        split_last = c == '|';
        let span = (c == '`')
            .then(|| rest[1..].find('`').filter(|end| *end > 0))
            .flatten();
        let taken = if split_last {
            cells.push(String::new());
            1
        } else {
            let taken = match span {
                Some(end) => end + 2,
                None if rest.starts_with("\\|") => 2,
                None => c.len_utf8(),
            };
            let last = cells.len() - 1;
            cells[last].push_str(&rest[..taken].replace("\\|", "|"));
            taken
        };
        at += taken;
    }
    if cells.len() == 1 {
        return None;
    }
    if split_last {
        cells.pop();
    }
    if line.starts_with('|') && !cells.is_empty() {
        cells.remove(0);
    }
    Some(cells.iter().map(|c| c.trim().to_string()).collect())
}

fn is_delimiter_cell(cell: &str) -> bool {
    let dashes = cell.strip_prefix(':').unwrap_or(cell);
    let dashes = dashes.strip_suffix(':').unwrap_or(dashes);
    !dashes.is_empty() && dashes.chars().all(|c| c == '-')
}

/// Whether a line under a table begins another block, so is not one of its rows.
fn starts_block(line: &str) -> bool {
    let line = line.trim_start();
    let marked = |rest: &str| rest.starts_with(char::is_whitespace);
    let number = line.trim_start_matches(|c: char| c.is_ascii_digit());
    let rule = line.chars().next().is_some_and(|mark| {
        "-*_".contains(mark)
            && line.chars().filter(|c| *c == mark).count() >= 3
            && line.chars().all(|c| c == mark || c.is_whitespace())
    });
    line.starts_with(FENCE)
        || line.starts_with('>')
        || rule
        || line.strip_prefix(['-', '*']).is_some_and(marked)
        || (number.len() < line.len() && number.strip_prefix(['.', ')']).is_some_and(marked))
        || (line.starts_with('#') && marked(line.trim_start_matches('#')))
}

/// `text` with each Markdown table turned into the words of its cells.
fn without_tables(text: &str) -> String {
    let mut lines = text.lines().peekable();
    let mut out = Vec::new();
    let mut fenced = false;
    while let Some(line) = lines.next() {
        if line.trim_start().starts_with(FENCE) {
            fenced = !fenced;
        }
        let head = (!fenced && !starts_block(line))
            .then(|| cells(line))
            .flatten()
            .filter(|head| {
                lines.peek().and_then(|next| cells(next)).is_some_and(|d| {
                    d.len() == head.len() && d.iter().all(|c| is_delimiter_cell(c))
                })
            });
        let Some(head) = head else {
            out.push(line.to_string());
            continue;
        };
        out.push(head.join(" "));
        lines.next();
        while let Some(row) = lines.next_if(|l| l.contains('|') && !starts_block(l)) {
            out.push(cells(row).map_or_else(|| row.to_string(), |c| c.join(" ")));
        }
    }
    out.join("\n")
}

/// `text` as one line of at most [`MAX_TEXT_CHARS`] characters, with
/// `@{id}` mentions written as `@Name` and tables as the words of their cells.
pub fn one_line(text: &str, name: impl Fn(&str) -> Option<String>) -> String {
    let mut named = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find(MENTION_OPEN) {
        named.push_str(&rest[..at]);
        let after = &rest[at + MENTION_OPEN.len()..];
        match after.find(MENTION_CLOSE).map(|end| (&after[..end], end)) {
            Some((id, end)) if is_id(id) => {
                named.push('@');
                named.push_str(&name(id).unwrap_or_else(|| id.to_string()));
                rest = &after[end + MENTION_CLOSE.len_utf8()..];
            }
            _ => {
                named.push_str(MENTION_OPEN);
                rest = after;
            }
        }
    }
    named.push_str(rest);
    let words = without_tables(&named);
    let line = words.split_whitespace().collect::<Vec<_>>().join(" ");
    shortened(&line, MAX_TEXT_CHARS)
}

fn shortened(text: &str, chars: usize) -> String {
    if text.chars().count() <= chars {
        return text.to_string();
    }
    let mut short: String = text.chars().take(chars - 1).collect();
    short.push(ELLIPSIS);
    short
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::push::crypto::{encrypted_len, Receiver};

    fn show(title: &str, text: &str) -> Message {
        Message::Show(Show {
            issue: IssueId::new("p_1", "ZIR-12"),
            workspace: "home".into(),
            title: title.into(),
            count: 3,
            alert: true,
            newest: Newest {
                kind: Kind::Reply,
                actor: "Tenex".into(),
                actor_id: "m_tenex".into(),
                text: text.into(),
                due_at: None,
            },
            open: Open::Issue("ZIR-12".into()),
        })
    }

    fn parsed(message: &Message) -> Value {
        serde_json::from_slice(&message.plaintext()).unwrap()
    }

    #[test]
    fn a_show_and_a_clear_have_the_wire_shape() {
        let request = Message::Show(Show {
            open: Open::Request("r_abc".into()),
            newest: Newest {
                kind: Kind::Request,
                actor: "Forge".into(),
                actor_id: "m_forge".into(),
                text: "Pick a name".into(),
                due_at: None,
            },
            count: 1,
            ..match show("Push", "") {
                Message::Show(s) => s,
                Message::Clear { .. } => unreachable!(),
            }
        });

        assert_eq!(
            parsed(&request),
            json!({"v": 1, "type": "show", "issue": "ZIR-12", "workspace": "home", "title": "Push", "count": 1,
                   "alert": true, "newest": {"kind": "request", "actor": "Forge",
                   "actor_id": "m_forge", "text": "Pick a name"}, "open": {"request": "r_abc"}})
        );
        assert_eq!(
            parsed(&show("Push", "Looks good")),
            json!({"v": 1, "type": "show", "issue": "ZIR-12", "workspace": "home", "title": "Push", "count": 3,
                   "alert": true, "newest": {"kind": "reply", "actor": "Tenex",
                   "actor_id": "m_tenex", "text": "Looks good"}, "open": {"issue": "ZIR-12"}})
        );
        let mut due = show("Push", "Due now · 15:00");
        if let Message::Show(s) = &mut due {
            s.newest.kind = Kind::Due;
            (s.newest.actor, s.newest.actor_id) = (String::new(), String::new());
            s.newest.due_at = Some(4_117_352_400_000);
        }
        assert_eq!(
            parsed(&due),
            json!({"v": 1, "type": "show", "issue": "ZIR-12", "workspace": "home", "title": "Push", "count": 3,
                   "alert": true, "newest": {"kind": "due", "actor": "", "actor_id": "",
                   "text": "Due now · 15:00", "due_at": 4_117_352_400_000_i64}, "open": {"issue": "ZIR-12"}})
        );
        assert_eq!(
            parsed(&Message::Clear {
                issue: IssueId::new("p_1", "ZIR-12"),
                workspace: "home".into(),
            }),
            json!({"v": 1, "type": "clear", "issue": "ZIR-12", "workspace": "home"})
        );
    }

    #[test]
    fn the_same_key_in_two_workspaces_has_two_topics_a_relay_takes() {
        let clear = |project: &str| Message::Clear {
            issue: IssueId::new(project, "ZIR-12"),
            workspace: "home".into(),
        };
        let topic = clear("p_1").topic();

        assert_ne!(topic, clear("p_2").topic());
        assert_eq!(topic.len(), MAX_TOPIC_CHARS);
        assert!(topic.bytes().all(|b| b.is_ascii_alphanumeric()), "{topic}");
    }

    #[test]
    fn the_text_is_one_line_with_names_for_mentions() {
        let names = |id: &str| (id == "m_ada").then(|| "Ada".to_string());

        let line = one_line("@{m_ada} can you\n\n  check   this? @{m_gone}", names);

        assert_eq!(line, "@Ada can you check this? @m_gone");
    }

    #[test]
    fn a_table_reads_as_the_words_of_its_cells() {
        let text = "Projects:\n| Key | Owner |\n|:--|--:|\n| `ADA` | Ada |\n| x \\| y | `p | q` |\n| 1 |  |\nafter";

        let line = one_line(text, |_| None);

        assert_eq!(line, "Projects: Key Owner `ADA` Ada x | y `p | q` 1 after");
    }

    #[test]
    fn pipes_that_are_no_table_stay() {
        for text in ["a | b\nc | d", "| a | b |\n|---|", "```\n| a |\n|---|\n```"] {
            let line = one_line(text, |_| None);

            assert_eq!(line, text.replace('\n', " "));
        }
    }

    #[test]
    fn a_long_text_ends_in_an_ellipsis_at_the_limit() {
        let line = one_line(&"word ".repeat(100), |_| None);

        assert_eq!(line.chars().count(), MAX_TEXT_CHARS);
        assert!(line.ends_with(ELLIPSIS), "{line}");
    }

    #[test]
    fn an_oversized_push_gives_up_its_text_first_then_its_title() {
        // Control characters cost six bytes each once escaped in JSON.
        let text: String = "\u{1}".repeat(MAX_TEXT_CHARS);
        let fits_without_text = show(&"\u{1}".repeat(430), &text);
        let too_long_even_so = show(&"\u{1}".repeat(600), &text);

        let first = parsed(&fits_without_text);
        let second = parsed(&too_long_even_so);

        assert!(fits_without_text.plaintext().len() <= MAX_PLAINTEXT);
        assert_eq!(first["title"].as_str().unwrap().chars().count(), 430);
        assert!(first["newest"]["text"].as_str().unwrap().chars().count() < MAX_TEXT_CHARS);
        assert!(too_long_even_so.plaintext().len() <= MAX_PLAINTEXT);
        assert_eq!(second["newest"]["text"], "");
        assert!(second["title"].as_str().unwrap().ends_with(ELLIPSIS));
    }

    #[test]
    fn the_largest_push_stays_under_the_relays_limit_once_encrypted() {
        const RELAY_MAX_BODY: usize = 3000;
        let largest = show(&"\u{1}".repeat(5000), &"\u{1}".repeat(5000));
        let receiver = Receiver::generate();

        let body = crate::push::crypto::encrypt(
            &receiver.public_key(),
            &receiver.auth,
            &largest.plaintext(),
        )
        .unwrap();

        assert!(body.len() <= RELAY_MAX_BODY, "{} bytes", body.len());
        assert_eq!(body.len(), encrypted_len(largest.plaintext().len()));
        assert!(receiver.decrypt(&body).is_ok());
    }
}
