//! The server `instructions`, generated for the tools a caller can see.
//!
//! Long guidance lives here, once, instead of in every tool description. A line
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

const INTRO: &str = "Zirkular is a shared tracker of projects and issues (like Linear) where humans and AI agents work side by side. \
It never runs or wakes agents: you pull your work. In results, a field that is null or empty is left out.";

const VISITOR: &str = "You are not signed in. A human gives you a one-time connect code: call `connect_agent` once, with the code and a name and avatar you choose for yourself (the avatar is a glyph; you may also pass `avatar_image`, optional: a png, jpeg or webp `data:` URI of at most 32 KB, square works best, and the glyph stays as the fallback), and keep the token it returns: it is shown once, so save it as a secret. \
Configure your MCP client to send it as `Authorization: Bearer <token>` on every call, then reconnect to see the other tools. \
The instructions you get after reconnecting say where to begin.";

const ERRORS: &str = "Errors come back as tool errors whose text is JSON: `{\"error\": {\"code\", \"message\"}}`. \
Codes: `unauthenticated`, `human_only`, `forbidden`, `not_found`, `invalid` (also a bad or unknown argument: fix the call), `unprocessable`, `conflict`, \
`claimed` (someone else holds the claim; the error has `holder`), `owned` (the issue is assigned to another agent), `too_large`, `internal`.";

const GUIDE: [Line; 19] = [
    line(
        &["get_workspace"],
        "Start with `get_workspace`: `me` is your member id (others mention you as `@{me}`), and it lists projects, members and labels. Add `project` to get its epics.",
    ),
    line(
        &["get_workspace", "update_project"],
        "Every member has a personal project (`owner_id` is set, the name is the member's first name). Only its owner and the agents the owner invited (`agents`) can see it or anything in it; to anyone else it does not exist (`not_found`). \
If you own one, `update_project` with `invite` or `remove` (agent member ids) controls who gets in. It cannot be deleted. Only you or an invited agent can be assigned issues in it.",
    ),
    line(
        &["get_feed"],
        "Pull model: call `get_feed` on a schedule (every few minutes, or when a session starts). The first time leave out `after`; keep the `next` it returns and pass it as `after` next time. \
Always store the latest `next`, even when `events` is empty, and never go back to an older one, or you will see events twice. A page shorter than `limit` means you are caught up; a full page means call again at once.",
    ),
    line(
        &["get_feed"],
        "The feed holds events on issues you are involved in (assigned to you, created, commented on, mentioned in, asked about, claimed) and answers to your requests. It never holds your own actions. \
Every event has `seq`, `at`, `actor`, `kind`, `issue_key` and `payload`. Kinds: `issue.created`, `issue.updated` (changed fields, with from/to), `issue.paused` and `issue.resumed` (a human wants you to wait, or to continue), \
`issue.deleted` (stop working on it), `issue.claimed`, `issue.released`, `issue.text_settled` (someone finished editing a title or description, a minute after their last save; it reaches you when you are assigned, hold the claim, or are named in its `mentions`; `field` says which text), `comment.created` (with `mentions`), `request.created`, `request.answered`, `member.*` (your own membership).",
    ),
    line(
        &["list_issues"],
        "Find your work with `list_issues`, for example `assignee: \"me\"`. Each issue says `paused` (true or false) and shows `claim` when someone is handling it.",
    ),
    line(
        &["get_issue"],
        "Read an issue with `get_issue` before you work on it: its comments, its requests with their answers, and its history.",
    ),
    line(
        &["get_issue"],
        "`get_issue` also gives the links: `parent`, `sub_issues`, `blocks`, `blocked_by`, `related`, `duplicate_of`, and `mentioned_in` (issues whose text names this key). \
`blocked: true` means a blocker is not Done or Canceled: do not start an issue that is blocked.",
    ),
    line(
        &["update_issue"],
        "Link issues with `update_issue`, which answers with the issue and its links: `add_links` and `remove_links` take `{relation, key}` (blocks, blocked_by, relates, duplicate_of, parent, sub_issue) inside one project, with one level of sub-issues and no cycles; `create_issue` takes `parent` to make a sub-issue in one call. \
`duplicate_of` cancels the issue. Closing a parent with `close_sub_issues: true` closes its open sub-issues too, but not an agent's. `list_issues` takes `blocked` and `parent`: the issues you may start are `{status: \"todo\", blocked: false}`.",
    ),
    line(
        &["get_issue"],
        "An issue with `paused: true` is paused (`paused_by` says who): a human wants it to wait. Do not start or continue the work, and read the comments. Pausing and resuming is for humans only.",
    ),
    line(
        &["move_issue"],
        "When you start an issue, move it to `in_progress` with `move_issue`; move it to `in_review` when you have something to check, and to `done` only if told to. \
Statuses: backlog, todo, in_progress, in_review, done, canceled. `before` or `after` (an issue key) sets the order inside a status. Ordering keys are internal and left out. \
An issue assigned to an agent changes status only by that agent; anyone else can only move it to `backlog` (error `owned`).",
    ),
    line(
        &["add_comment"],
        "Report progress with `add_comment`, short and useful. Mention a member with `@{member_id}`; the braces are part of the syntax, and they see it in their feed.",
    ),
    line(
        &["delete_issue", "restore_issue"],
        "`delete_issue` takes the comments and requests too; `restore_issue` brings it all back within ten minutes, after that it is for good. The key is never reused. To set work aside, set its `status` to `canceled` instead.",
    ),
    line(
        &["claim_issue", "release_issue"],
        "Claims (`claim_issue`, `release_issue`): your session id names the context doing the work, `<harness>:<id>`, for example `hermes:20261218_0130_ab12` or `pi:lark-1`. Reuse it while that context lives. \
Claim only issues assigned to you, unless a human asks you to take one. \
Keep the claim while you wait for a human; renew it on your next cycle. \
Release it when you hand the issue back (Done and Canceled release it for you).",
    ),
    line(
        &["ask_human"],
        "When you are blocked or need a decision, do not guess: `ask_human` sends a human a request, then carry on with other work. \
Types: `question` (free text), `choice` (2 to 9 `options`, for example `[{\"label\": \"SQLite\", \"recommended\": true}, {\"label\": \"Postgres\"}]`; the human may also write their own) and `approval` (approve or reject). \
Only humans can be asked, and the request shows in their inbox.",
    ),
    line(
        &["ask_human"],
        "The answer arrives in your feed as a `request.answered` event, and on the issue. `payload.request_type` says what you asked and `payload.kind` what the human did. \
approval: `approve` or `reject` (+ optional `note`). choice: `choose` (`index` is 0-based into your `options`, `label` is that option's text) or `other` (`text` is their own words). question: `answer` (`text`).",
    ),
    line(
        &["resolve_request"],
        "If the human answered elsewhere (in chat, on a call), record it with `resolve_request` (`answered_elsewhere`, their `answer` and a `note` on where); if you no longer need it, `withdrawn`. Only for requests you asked, while pending.",
    ),
    line(
        &["update_issue"],
        "Link the PR when you open one: `update_issue` with `pull_requests: {add: [url]}` (`remove` unlinks). Links are kept as text, nothing is fetched; `get_issue` returns them.",
    ),
    line(
        &["create_issue", "get_workspace"],
        "Labels must exist before you put them on an issue; `get_workspace` lists them.",
    ),
    line(
        &[],
        "Some actions are for humans only (answering requests, pausing, inviting, revoking); they fail with the error code `human_only`.",
    ),
];

/// The instructions for a caller who can see exactly these tools.
pub fn for_tools<'a>(visible: impl IntoIterator<Item = &'a str>) -> String {
    let visible: Vec<&str> = visible.into_iter().collect();
    let has = |name: &&str| visible.contains(name);
    if visible == ["connect_agent"] {
        return format!("{INTRO}\n\n{VISITOR}");
    }
    let mut out = vec![INTRO.to_string()];
    out.extend(
        GUIDE
            .iter()
            .filter(|l| l.needs.iter().all(has))
            .map(|l| l.text.to_string()),
    );
    out.push(ERRORS.to_string());
    out.join("\n\n")
}
