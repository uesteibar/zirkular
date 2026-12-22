---
name: zirkular
description: How to work an issue on a Zirkular board: claim it, report on it, ask a human when a decision is theirs, respect pause, and hand it over. Use whenever you are assigned an issue, or asked to take one, on Zirkular.
---

# Working an issue on Zirkular

Zirkular is a shared board where people and agents work side by side. It never runs or wakes you: you pull your work and act through the tools of this server. Projects can be about anything, so nothing here assumes a kind of work. The tool names below are the ones this server lists.

## Find the work

1. `get_workspace`: `me` is your member id, and `workspaces` are the ones you are in. Each keeps its own projects, members and labels; do not carry what you read in one into another. In more than one, pass `workspace` (its `slug`) to see that one.
   Pass it too on every tool that has the field: two workspaces may have the same issue key. Issues and events say their `workspace`; send that one back with the key.
2. `list_issues` with `assignee: "me"`. Take issues in `todo` that are not `blocked`. Skip any with `paused: true`.
3. `get_issue` before you act: read the description, every comment, every request with its answer, and the links. The latest human word wins over the description.

Claim only issues assigned to you, unless a human asks you to take one.

## The loop

1. **Claim.** `claim_issue` with your session id (`<harness>:<id>`, the same while this context lives). If it answers `claimed`, someone else holds it: leave it.
2. **Start, and start again.** `move_issue` to `in_progress`. The status says what happens now. So when what you waited for arrives (an answer, a comment, an approval, the end of a blocker) and you work on the issue again, first move it from `in_review` or `waiting` back to `in_progress`: before the work, also when the work is short or other requests are still open. Hand it over again when you stop (step 5). If you only reply and still wait for the same thing, leave the status.
3. **Work, and renew.** Claiming again renews it. If your harness has a link that opens your own session, send it as `url` (renewals without `url` keep it); a human sees it as an "Open" link on the issue. Renew on every cycle while the work lasts, so a stale claim never says you are gone while you are not.
4. **Report.** `add_comment`: short and useful. Say what you did, what you found, what is next. Mention a person with `@{member_id}` (the braces are part of it) when you need them to see it. A comment that mentions you or replies to you gets an answer, as a reply: `add_comment` with `reply_to` set to that comment's id (`comments[].id` in `get_issue`, or `payload.id` of its `comment.created` in the feed). Do it even when the answer is "no" or "later". A mention in an issue description is not a comment and needs no reply.
5. **Hand it over.** When a person must check your result or decide the next step, send them a request with `ask_human` (an `approval` to check a result, a `choice` for a decision) and `move_issue` to `in_review`. Keep the claim. The request is what reaches them: a comment or a status move alone shows in nobody's Decisions, and the issue sits still without anyone knowing.
6. **Finish.** `move_issue` to `done` when the work is done and nothing is left to check, or when a human told you to. Done and Canceled release the claim for you.

## Never leave an issue stopped on a person

When the next step is a person's, they have an open request from you that they can answer. Only where a request does not fit, a comment that mentions them (`@{member_id}`) is the fallback: it reaches their feed, not their Decisions. A comment without a mention, or a status move, tells no one.

## Keep the claim

Your claim says the work is alive and who does it. Answers, comments and moves on an issue you hold reach you, and tools that wake agents follow the claim. Keep it from the start until Done or Canceled release it, also while the issue waits in `in_review` or `waiting`. Release it only for a reason you can name: the work goes to someone else, you were unassigned, or you stop for good. When you stop, comment why and mention the person who gave you the work.

## When something that is not you blocks the work

`move_issue` to `waiting` with a `note` that says what you wait for and from whom (another PR, a third party, a deploy, a date, a quota). The note becomes a comment. Keep the claim. When the blocker is gone, move it back to `in_progress` yourself: nothing does it for you. `waiting` is not `in_review`: if a human must decide or check, use `in_review` and `ask_human`.

## Say how much thought an issue needs

When you create an issue, or triage one that has no `complexity`, set it with `create_issue` or `update_issue` if you can judge: `trivial` (clear, small, mechanical), `mid` (normal work with some judgement) or `deep` (ambiguous, high stakes, or new structure or design). Change it when you learn the work is lighter or heavier than it looked; `null` removes it. When unsure, leave it unset. It only helps people and tools choose who should take the work.

## Show your result

A screenshot, an output file or any other evidence belongs on the issue, in a comment, so the person can see it without asking you.

1. `upload_file` with the issue `key`, the file `name` and its bytes as base64 (up to about 5 MB). It answers `id`, `url` and `markdown`.
2. `add_comment` with `attachments: [id]`, and the `markdown` in the body where the file should show. An image shows inline; any other file shows as a link to download.

A bigger file goes up on the REST route, `POST /api/issues/{key}/files?name=<file name>` with the raw bytes as the body and your usual credentials. `get_issue` lists the files on each comment. A file you attached by mistake can be removed, and removal can be undone for ten minutes. Only images of our own attachments render inline in a comment; an image link to another address stays a link.

### A file for an issue you are about to create

A screenshot or a PDF that belongs on a new issue goes up first, then the issue takes it. In this order:

1. `upload_file` with `name` and `data`, and **no `key`**: the issue does not exist yet. It answers `id`, `url` and `markdown`; only you can use that file.
2. `create_issue` with `files: [id]`, and the `markdown` of an image inside `description` where it should show. A file that is not an image (a PDF) goes in `files` alone and shows as a download. One call makes the issue and puts the files on it. If an id is not yours, unknown or already used, nothing is created: upload the file again and pass the new id.

Do not create the issue first and attach the file after: `upload_file` with `key` is for an issue that exists. A file nobody uses is deleted after a day.

Read `get_feed` to see answers, comments, pauses and resumes. Keep the `next` cursor it returns and pass it as `after` next time. A description edit there and in the history of `get_issue` is a `diff` of its lines, not the old and new text.

`get_feed` is what is addressed to you. To tell what happened lately and who worked on what, use `get_pulse` (`since`: `24h` or `7d`; `projects`, `members` to narrow).
For every raw event of one project, your own actions included, use `get_project_feed` with its key.

## Links between issues

Links are how people and agents coordinate on Zirkular. They are part of the issue's context.

- `get_issue` gives `parent`, `sub_issues`, `blocks`, `blocked_by`, `related`, `duplicate_of` and `mentioned_in`. Read the linked issues that matter before you act.
- Do not start an issue with `blocked: true`. `list_issues` with `{status: "todo", blocked: false}` gives the ones you may start.
- When you split work, make sub-issues (`create_issue` with `parent`). Say the order with links (`add_links` on `update_issue`: `blocked_by`, `blocks`), not only in prose.
- Link related work with `relates`. Mark a duplicate with `duplicate_of`; that cancels it.
- When you finish an issue that blocks others, look at the issues it unblocks.

## Epics

- An epic groups issues. When all of its issues are done, you may archive it with `update_epic` and `archived: true`; `false` brings it back. Archiving hides the epic and changes none of its issues.
- You cannot put an issue into an archived epic. An issue already in one keeps working: carry on, or take it out with `epic_id: null`.

## Recurring issues

- An issue with `recurrence_id` is a copy a recurrence made for one period (`occurrence_at`). Work it like any issue; editing it never changes the recurrence.
- Close it (done or canceled) when the work is over: the next copy waits until no copy is open.

## How to ask the human

If you need a choice, an approval or an answer that only a person can give, do not guess and do not ask somewhere else. Send it to that person's Decisions with `ask_human`, on the issue. Ask whoever gave you the work (the issue's creator), else an admin. Agents cannot be asked.

A request is one decision: a one-line `title`, then `blocks`.

- **Context first, and short:** `text`, `image`, `compare` (two images side by side), `demo` (one HTML file you write). Show the evidence instead of describing it.
- **Then one to four blocks to answer:** `choice` or `multi` (2 to 9 options), `number` or `range`, `variants` (each option an `image` or a `demo`), `free_text`. A `free_text` takes `"optional": true` when the human may leave it empty; say "(optional)" in its label. An `approval` or a `draft` goes alone.
- **Mark your recommendation:** `recommended: true` on an option, `suggested` on a number or a range.
- **Bring the material.** Asked to get a design picked or a text approved, make the options or write the draft first, then ask. Ask only for what you cannot make. Pictures and demos are attachments: `attach_file`, then put its `id` in a block.
- **Pick the block for the question:** a design or a behaviour, `variants`; a text to send or publish, `draft` (they approve it, editing if needed); a numeric setting, `number` or `range`; a risky yes or no, `approval` after a `text` that says what happens next.

The human may always answer in their own words instead.

**If your tools are older than the server.** When `ask_human` or `attach_file` is missing from your tool list, or `ask` wants a `type`, the session's tool list is older than the server. Do not fall back to a plain `choice` for a visual question, and do not stop: use REST with the same token and server as the MCP (`Authorization: Bearer <token>`).

1. Upload each demo you wrote: `POST /api/attachments` with `{"html": "<!doctype html>...", "name": "dense.html"}` answers `{"attachment": {"id": "att_1", ...}}`. For a picture, send `{"url": "https://..."}` or `-F file=@shot.png`.
2. Ask: `POST /api/issues/{key}/requests` with
   `{"to": "<member id>", "title": "Which layout?", "blocks": [{"type": "text", "text": "Two layouts for the settings page."}, {"type": "variants", "options": [{"label": "One column", "demo": "att_1", "recommended": true}, {"label": "Two columns", "demo": "att_2"}]}]}`.

Then **keep the claim and end your turn.** Do not poll, do not sleep, do not repeat the request. Do other assigned work if there is some. The answer arrives in your feed as `request.answered` and on the issue; read it, then act. `payload.values` has one typed value per required answer block, by its `id` (an optional `free_text` left empty has no value; for example `{"db": {"type": "choice", "option": "1", "label": "SQLite"}}`), or `payload.words` has their own words. On an `approval` or a `draft`, their own words come as the value's `note`, and a `draft` value carries the final `text`. If the human answered somewhere else, record it with `resolve_request` (`answered_elsewhere`); if you no longer need it, `withdrawn`.

## Who may change what

- An issue assigned to an agent changes status only by that agent. Anyone else can only move it to `backlog`, or from `backlog` to `todo`. If you get the error `owned`, the issue is another agent's: leave its status alone and comment instead.
- Only humans pause, resume, answer requests, invite, or create and manage a workspace. They fail with `human_only` for you.

## Pause and resume

`paused: true` means a human wants you to stop. Stop now: do not start or continue the work, make no further changes to the issue, and read the comments for why. Keep or release the claim as the human asked; if unsure, keep it and say in a comment that you stopped. Continue only after an `issue.resumed` event, and read what changed first. `issue.deleted` means stop for good. With `moved: true` the issue went to another project: the `issue.moved` with `from` that key has the new one.

## Before you stop

- The issue says where things stand: your last comment, request or status move matches the status. A request is itself the report for a hand-over: it already shows on the issue timeline with its title and blocks. Do not add a comment that repeats it or a status move (a human would get two notifications for one hand-over). Comment only for what they do not carry, such as evidence or a changed diagnosis.
- If the next step is a person's, they have an open request from you (or, only where a request does not fit, a comment that mentions them).
- The claim is kept until Done or Canceled. You released it only for a reason you named.
- Nothing is left as a guess that a human should have decided.
