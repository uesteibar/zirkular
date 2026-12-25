//! Issue keys named in a text: `ZIR-12` in a description or a comment.

/// Longest project key, as `project_key` allows it.
const MAX_PROJECT_KEY_CHARS: usize = 8;
const KEY_SEPARATOR: char = '-';

/// The distinct issue keys in `text`, in order of first appearance.
///
/// A key is a project key, a dash and a number that stands alone: `XZIR-1` or
/// `ZIR-1-2` name nothing, and neither does a key glued to other letters.
pub fn issue_keys(text: &str) -> Vec<String> {
    let chars: Vec<char> = text.chars().collect();
    let mut keys: Vec<String> = Vec::new();
    let mut at = 0;
    while at < chars.len() {
        if !chars[at].is_ascii_uppercase() || (at > 0 && is_glue(chars[at - 1])) {
            at += 1;
            continue;
        }
        let mut end = at;
        while end < chars.len() && (chars[end].is_ascii_uppercase() || chars[end].is_ascii_digit())
        {
            end += 1;
        }
        let prefix_len = end - at;
        let digits_from = end + 1;
        let mut digits_to = digits_from;
        while digits_to < chars.len() && chars[digits_to].is_ascii_digit() {
            digits_to += 1;
        }
        let well_formed = (2..=MAX_PROJECT_KEY_CHARS).contains(&prefix_len)
            && chars.get(end) == Some(&KEY_SEPARATOR)
            && digits_to > digits_from
            && !chars.get(digits_to).is_some_and(|c| is_glue(*c));
        if well_formed {
            let key: String = chars[at..digits_to].iter().collect();
            if !keys.contains(&key) {
                keys.push(key);
            }
        }
        at = end.max(at + 1);
    }
    keys
}

fn is_glue(c: char) -> bool {
    c.is_alphanumeric() || c == '_' || c == KEY_SEPARATOR
}

/// How often each of `names` is written as `@Name`, without braces, in the
/// markdown `text`: plain words that tell nobody. Code and email addresses are
/// not counted, and where one name is the start of another the longer one is.
pub fn written_names(text: &str, names: &[&str]) -> Vec<usize> {
    let lower: Vec<Vec<char>> = names.iter().map(|n| folded(n)).collect();
    let prose = folded(&prose(text));
    let mut counts = vec![0; names.len()];
    for at in 0..prose.len() {
        let glued = at > 0 && (is_glue(prose[at - 1]) || ".+/".contains(prose[at - 1]));
        if prose[at] != '@' || glued {
            continue;
        }
        let rest = &prose[at + 1..];
        let here = |name: &[char]| {
            let after = &rest[name.len().min(rest.len())..];
            // A dot ends a sentence, or carries on into a domain.
            let goes_on = after.first().is_some_and(|c| is_glue(*c))
                || (after.first() == Some(&'.') && after.get(1).is_some_and(|c| is_glue(*c)));
            !name.is_empty() && rest.starts_with(name) && !goes_on
        };
        let longest = lower.iter().filter(|n| here(n)).map(Vec::len).max();
        for (count, name) in counts.iter_mut().zip(&lower) {
            if Some(name.len()) == longest && here(name) {
                *count += 1;
            }
        }
    }
    counts
}

fn folded(text: &str) -> Vec<char> {
    text.chars().flat_map(char::to_lowercase).collect()
}

/// The markdown `text` without its code: fenced blocks, indented blocks and
/// spans between backticks.
fn prose(text: &str) -> String {
    let mut kept = String::new();
    let mut fence: Option<(char, usize)> = None;
    let mut may_indent = true;
    let mut paragraph = String::new();
    for line in text.lines() {
        let trimmed = line.trim_start();
        let mark = trimmed.chars().next().filter(|c| matches!(c, '`' | '~'));
        let run = mark.map_or(0, |m| trimmed.chars().take_while(|c| *c == m).count());
        if let Some((open, len)) = fence {
            if mark == Some(open) && run >= len && trimmed[run..].trim().is_empty() {
                fence = None;
                may_indent = true;
            }
            continue;
        }
        let indented = line.starts_with("    ") || line.starts_with('\t');
        if run >= 3 {
            fence = mark.map(|m| (m, run));
        } else if !(indented && may_indent) && !trimmed.is_empty() {
            may_indent = false;
            paragraph.push_str(line);
            paragraph.push('\n');
            continue;
        } else {
            may_indent = true;
        }
        without_spans(&paragraph, &mut kept);
        paragraph.clear();
    }
    without_spans(&paragraph, &mut kept);
    kept
}

/// Appends `paragraph` less its code spans: a run of backticks up to the next
/// run of the same length.
fn without_spans(paragraph: &str, kept: &mut String) {
    let ticks = |from: &str| from.len() - from.trim_start_matches('`').len();
    let mut rest = paragraph;
    while let Some(at) = rest.find('`') {
        kept.push_str(&rest[..at]);
        let len = ticks(&rest[at..]);
        let inside = &rest[at + len..];
        let mut from = 0;
        let end = loop {
            let Some(next) = inside[from..].find('`').map(|n| n + from) else {
                break None;
            };
            let run = ticks(&inside[next..]);
            if run == len {
                break Some(next + run);
            }
            from = next + run;
        };
        match end {
            Some(end) => {
                kept.push(' ');
                rest = &inside[end..];
            }
            None => {
                kept.push_str(&rest[at..at + len]);
                rest = inside;
            }
        }
    }
    kept.push_str(rest);
    kept.push('\n');
}

#[cfg(test)]
mod tests {
    use super::{issue_keys, written_names};

    #[test]
    fn counts_names_written_in_prose_only() {
        let names = ["Ane", "Ane Lopez", "Scout"];
        for (text, counts) in [
            ("@Ane, (@scout) and @ANE.", [2, 0, 1]),
            ("@Ane Lopez's turn", [0, 1, 0]),
            ("`@Ane` ``a ` @Ane`` @Scout", [0, 0, 1]),
            ("a lone ` then @Ane", [1, 0, 0]),
            ("```rust\n@Ane\n````\n@Scout", [0, 0, 1]),
            ("    @Ane\n\n- item\n    @Scout", [0, 0, 1]),
            ("x@Ane x.@Ane @Ane.example @Anex @Ane_b @{Ane}", [0, 0, 0]),
        ] {
            assert_eq!(written_names(text, &names), counts, "{text:?}");
        }
    }

    #[test]
    fn finds_each_key_once_in_order() {
        let text = "See ZIR-12, then (ABC-3) and ZIR-12 again.";
        assert_eq!(issue_keys(text), ["ZIR-12", "ABC-3"]);
    }

    #[test]
    fn a_key_glued_to_other_text_names_nothing() {
        for text in [
            "XZIR-1x", "zir-1", "ZIR-", "ZIR-1-2", "a_ZIR-1", "ZIR-1a", "Z-1", "-ZIR-1",
        ] {
            assert!(issue_keys(text).is_empty(), "{text}");
        }
    }

    #[test]
    fn punctuation_and_line_ends_around_a_key_are_fine() {
        assert_eq!(issue_keys("ZIR-1\nZIR-2."), ["ZIR-1", "ZIR-2"]);
        assert_eq!(issue_keys("[ZIR-7](/x) `ZIR-8`"), ["ZIR-7", "ZIR-8"]);
    }
}
