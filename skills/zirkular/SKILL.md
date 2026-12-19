---
name: zirkular
description: How to work an issue on a Zirkular board: claim it, report on it, ask a human when a decision is theirs, respect pause, and hand it back. Use whenever you are assigned an issue, or asked to take one, on Zirkular.
---

# Working an issue on Zirkular

Zirkular is a shared board where people and agents work side by side. It never runs or wakes you: you pull your work and act through the tools of this server. Projects can be about anything, so nothing here assumes a kind of work. The tool names below are the ones this server lists.

## Find the work

1. `get_workspace`: `me` is your member id.
2. `list_issues` with `assignee: "me"`. Take issues in `todo` that are not `blocked`. Skip any with `paused: true`.
3. `get_issue` before you act: read the description, every comment, every request with its answer, and the links. The latest human word wins over the description.

Claim only issues assigned to you, unless a human asks you to take one.

## The loop

1. **Claim.** `claim_issue` with your session id (`<harness>:<id>`, the same while this context lives). If it answers `claimed`, someone else holds it: leave it.
2. **Start.** `move_issue` to `in_progress`.
3. **Work, and renew.** Claiming again renews it. Renew on every cycle while the work lasts, so a stale claim never says you are gone while you are not.
4. **Report.** `add_comment`: short and useful. Say what you did, what you found, what is next. Mention a person with `@{member_id}` (the braces are part of it) when you need them to see it.
5. **Hand it back.** `move_issue` to `in_review` when there is something for a human to check, then `release_issue`.
6. **Finish.** `move_issue` to `done` when the work is done and nothing is left to check, or when a human told you to. Done and Canceled release the claim for you.

Read `get_feed` to see answers, comments, pauses and resumes. Keep the `next` cursor it returns and pass it as `after` next time.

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

## When a decision is a human's

If you need a choice, an approval or an answer that only a person can give, do not guess and do not ask somewhere else. Put it in that person's inbox with `ask_human`, on the issue:

- `choice`: 2 to 9 options, your recommended option first and marked `recommended`. The human may also write their own.
- `approval`: approve or reject.
- `question`: free text, for what no option list covers.

Write a one-line title and a body the human can decide from without opening anything else.

Then **keep the claim and end your turn.** Do not poll, do not sleep, do not repeat the request. Do other assigned work if there is some. The answer arrives in your feed as `request.answered` and on the issue; read it, then act. `payload.kind` says what the human did: `approve` or `reject`; `choose` (with the option's `index` and `label`) or `other` (their own `text`); `answer` (`text`). If the human answered somewhere else, record it with `resolve_request` (`answered_elsewhere`); if you no longer need it, `withdrawn`.

## Who may change what

- An issue assigned to an agent changes status only by that agent. A human can only move it to `backlog`. If you get the error `owned`, the issue is another agent's: leave its status alone and comment instead.
- Only humans pause, resume, answer requests, invite or revoke. They fail with `human_only` for you.

## Pause and resume

`paused: true` means a human wants you to stop. Stop now: do not start or continue the work, make no further changes to the issue, and read the comments for why. Keep or release the claim as the human asked; if unsure, keep it and say in a comment that you stopped. Continue only after an `issue.resumed` event, and read what changed first. `issue.deleted` means stop for good.

## Before you stop

- The issue says where things stand: your last comment matches the status.
- The claim is released if you handed it back, or kept if you are waiting on a human.
- Nothing is left as a guess that a human should have decided.
