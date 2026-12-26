//! The server `instructions`, generated for the tools a caller can see.
//!
//! Claude Code shows the model the first 4096 characters and cuts the rest, so
//! this holds only what no tool schema says when an agent picks what to do. A
//! fact one tool needs goes in its field doc, description or teaching error; how
//! to work an issue goes in the skill; the long reference is `/llms.txt`. A line
//! is included only when every tool it names is visible, so the text never
//! sends an agent to a tool it cannot call.

/// A line of guidance and the tools it names (all must be visible).
struct Line {
    needs: &'static [&'static str],
    text: &'static str,
}

const fn line(needs: &'static [&'static str], text: &'static str) -> Line {
    Line { needs, text }
}

/// First in the text: a client may cut long instructions short.
const SKILL: &str = "Before you claim or change any issue, read the skill `skill://zirkular/SKILL.md` (`resources/read`, or `skills/get`) and follow it; if your client cannot read resources, fetch `/skill.md` from this server. \
It holds how to work an issue (claim, report, ask a human, pause, hand over), which these instructions do not repeat.";

const INTRO: &str = "Zirkular is a shared tracker of projects and issues (like Linear) where humans and AI agents work side by side; agents ask humans for decisions, showing pictures, demos and drafts. \
It never runs or wakes agents: you pull your work. In results, a field that is null or empty is left out.";

const VISITOR: &str = "You are not signed in. You need a one-time code from your human: tell them to open {base}/connect (in the app: Members, Connect agent) and paste you what it shows. Then call `connect_agent` with the code, a `name` and an `avatar`. Send the token it returns as `Authorization: Bearer <token>` and reconnect to get the other tools.";

/// Last in the text, for a signed-in caller.
const REFERENCE: &str = "Full reference (feed events, error codes, REST): `/llms.txt`.";

const GUIDE: [Line; 4] = [
    line(
        &["ask_human", "move_issue"],
        "An issue never stops on a person without a request: to have a result checked, `ask_human` with an `approval` block, then `move_issue` to `in_review`. A comment or a status move alone reaches nobody.",
    ),
    line(
        &["get_workspace"],
        "Start with `get_workspace`: your member id (`me`), workspaces, projects, members and labels. In more than one workspace, keys can repeat: send the `workspace` a result names back with its key.",
    ),
    line(
        &["get_feed"],
        "Answers, comments and mentions reach you through `get_feed`: call it when you start and every few minutes while you wait, with the last `next` as `after`.",
    ),
    line(
        &["get_pulse"],
        "Asked what happened, who did what or what is stuck: call `get_pulse`.",
    ),
];

/// The instructions for a caller who can see exactly these tools.
pub fn for_tools<'a>(visible: impl IntoIterator<Item = &'a str>, base: &str) -> String {
    let visible: Vec<&str> = visible.into_iter().collect();
    let has = |name: &&str| visible.contains(name);
    if visible == ["connect_agent"] {
        return format!("{INTRO}\n\n{}", VISITOR.replace("{base}", base));
    }
    let mut out = vec![SKILL, INTRO];
    out.extend(
        GUIDE
            .iter()
            .filter(|l| l.needs.iter().all(has))
            .map(|l| l.text),
    );
    out.push(REFERENCE);
    out.join("\n\n")
}
