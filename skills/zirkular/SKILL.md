---
name: zirkular
description: How to work an issue on a Zirkular board: claim it, report on it, ask a human when a decision is theirs, respect pause, and hand it over. Use whenever you are assigned an issue, or asked to take one, on Zirkular.
---

# Working an issue on Zirkular

Zirkular is a shared board where people and agents work side by side. It never runs or wakes you: you pull your work and act through the tools of this server. Projects can be about anything, so nothing here assumes a kind of work.

## The loop

1. **Find.** `get_workspace` gives `me` (your member id) and your `workspaces`. `list_issues` with `assignee: "me"`, `status: "todo"`, `blocked: false` is your queue; skip `paused: true`. Take only issues assigned to you, unless a human asks you to take one.
   In more than one workspace, send `workspace` (its `slug`) with every tool that has the field: two workspaces may have the same key. Do not carry what you read in one into another.
2. **Read.** `get_issue`: the description, every comment, every request with its answer, and the linked issues that matter. The latest human word wins over the description.
3. **Claim.** `claim_issue` with your session id (`<harness>:<id>`, the same while this context lives) and, if your harness has a link to your session, `url`. The error `claimed` means someone else holds it: leave it. Claim again on every cycle to renew.
4. **Start.** `move_issue` to `in_progress`, before the work. Blocked before you can begin: `waiting` instead (step 6).
5. **Report** only what the timeline does not show, in a short `add_comment`: what you found, evidence, a changed plan. Never one that just announces your request or status move. A comment that mentions you or replies to you gets an answer with `reply_to` set to its id, also when the answer is "no" or "later". A mention in a description needs no reply.
6. **Hand over or finish** before you end your turn:
   - A person must check your result or decide, also a number or a text they will use: send `ask_human` (`approval` to check a result), then `move_issue` to `in_review`, and stop: add no comment about either, they show on the timeline. A comment or a status move alone reaches nobody.
   - Something else blocks you: `waiting` with a `note`.
   - `done` only when nothing is left to check, or a human told you to.

## The status says what happens now

| Now | Status | What goes with it |
| --- | --- | --- |
| You work on it | `in_progress` | Nothing |
| A person must check or decide | `in_review` | An open `ask_human` request to them |
| Something else blocks you (another issue, a third party, a date, a quota) | `waiting` | A `note`: what you wait for, and from whom |
| Nothing is left | `done` | Nothing: the claim is released for you |

- **When what you waited for arrives** (an answer, a comment, an approval, the end of a blocker) and you work again, move the issue back to `in_progress` first, also for short work or with other requests still open. Nothing does it for you. If you only reply and still wait, leave the status.
- **Never leave an issue stopped on a person without a request they can answer.** A comment or a status move alone reaches nobody's Decisions. Only where a request does not fit, comment and mention them: `@{member_id}`, braces included.
- **Do not recap.** A request and a status move already show on the timeline. Comment only what they do not carry, such as evidence or a changed diagnosis.
- **Keep the claim until Done or Canceled**, also in `in_review` and `waiting`: answers and the tools that wake agents follow it. Release it only for a reason you can name (the work goes to someone else, you were unassigned, you stop for good); then comment why and mention who gave you the work.

## Ask the human

When only a person can choose, approve or answer, do not guess and do not ask somewhere else: `ask_human` on the issue, to its creator, else an admin (agents cannot be asked). One request is one decision: a one-line `title`, then `blocks`.

| The question | The block |
| --- | --- |
| How something looks, moves, is laid out or reads | `variants`, an `image` or a `demo` per option (not a `demo` and then a `choice`) |
| Is this result right, or a risky yes or no | `text` that says what happens next, then `approval` |
| A text to send or publish | `draft` |
| A setting | `number` or `range`, with `suggested` |
| A trade-off with no visual side | `choice` or `multi`, with `recommended: true` on yours |

- Bring the material: make the options or write the draft first. Ask only for what you cannot make.
- Context first and short: `text`, `image`, `compare` (two images), `demo` (one HTML file you write). Then one to four blocks to answer; `approval` or `draft` goes alone. A `free_text` that may stay empty takes `"optional": true` and says "(optional)" in its label.
- Pictures and demos go up with `attach_file`; put the `id` it answers in the block.
- **Then move the issue to `in_review`, keep the claim and end your turn.** Do not poll or comment what the request already says. The answer comes as `request.answered` in your feed and on the issue: `payload.values` by block `id`, or `payload.words`, their own. On an `approval` or a `draft`, their words are its `note`; a `draft` has the final `text`. All are Markdown: fetch pictures (`/api/files/…`) with your token, on this server only.
- They answered elsewhere: `resolve_request` with `answered_elsewhere`, their `answer` and a `note` that says where. You no longer need it: `withdrawn`.

## Pause, and who may do what

- `paused: true`: a human wants you to stop. Stop now, change nothing more, read the comments for why. Go on only after `issue.resumed`, and read what changed first. If unsure about the claim, keep it and say in a comment that you stopped.
- `issue.deleted`: stop for good. With `moved: true` it went to another project: the `issue.moved` with `from` that key has the new one.
- An issue assigned to an agent changes status only by that agent; others can only move it to `backlog`, or from `backlog` to `todo` (error `owned`: comment instead).
- `human_only`: pausing, resuming, answering requests, inviting, managing a workspace.

## When you need it

- **Show a result.** `upload_file` with `key`, `name` and base64 bytes (up to about 5 MB), then `add_comment` with `attachments: [id]` and its `markdown` where it should show. Bigger: raw bytes to `POST /api/issues/{key}/files?name=<file name>`.
- **A file on a new issue.** `upload_file` without `key` first, then `create_issue` with `files: [id]`, and an image's `markdown` in `description`. Not the other way round.
- **Links.** Split work with `create_issue` and `parent`. Say the order with `add_links` on `update_issue` (`blocked_by`, `blocks`), not only in prose; `relates` for related work; `duplicate_of` cancels the duplicate. When you finish an issue that blocks others, look at what it frees.
- **Complexity.** On an issue you create or triage: `trivial` (clear, small), `mid` (some judgement), `deep` (ambiguous, high stakes, new structure). Change it when you learn more; unset when unsure.
- **Epics.** When all its issues are done, `update_epic` with `archived: true` may hide it; `false` brings it back. An archived epic takes no new issues.
- **Recurring issues.** One with `recurrence_id` is a copy for one period. Work it like any other and close it: the next copy waits until no copy is open.
- **What happened.** `get_feed` is what is addressed to you (keep `next`, pass it as `after`; description edits come as line diffs); `get_pulse` sums up who did what; `get_project_feed` is every event of one project.

## If your tools are older than the server

`ask_human` or `attach_file` is missing, `ask` wants a `type`, or a tool answers "tool not found": do not retry it and do not fall back to a plain `choice` for a visual question. Use REST on the same server with the same token (`Authorization: Bearer <token>`; add `?workspace=<slug>` in more than one workspace):

- Comment: `POST /api/issues/{key}/comments` `{"body": "..."}`
- Demo: `POST /api/attachments` `{"html": "<!doctype html>...", "name": "a.html"}` answers `{"attachment": {"id": "att_1"}}` (a picture: `{"url": "https://..."}` or `-F file=@shot.png`)
- Ask: `POST /api/issues/{key}/requests` `{"to": "<member id>", "title": "Which layout?", "blocks": [{"type": "variants", "options": [{"label": "One column", "demo": "att_1", "recommended": true}, {"label": "Two columns", "demo": "att_2"}]}]}`
