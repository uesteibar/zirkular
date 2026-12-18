# Laws

Rules that no change may break. Each law has a property test in
`tests/laws.rs` (proptest: random sequences of commands from random actors).
`just verify` runs them. A change that breaks a law does not merge.

1. **Replay.** Rebuilding the projections from the event log gives the same
   state as the live projections.
2. **Append-only.** No command changes or deletes an existing event. `seq`
   strictly increases, with no gaps visible to readers.
3. **Atomic commands.** A rejected command writes no events and changes no state.
4. **Feed cursor.** Reading `/me/events` page by page with `after=next` returns
   each relevant event exactly once, in `seq` order, never skipping one, even
   when writes happen between pages.
5. **Feed relevance.** An actor's feed never contains events the actor caused, nor `issue.ranked`.
6. **Human-only.** Answering a request, pausing/resuming, inviting, creating
   connect codes, revoking and deleting a project or an epic succeed only for humans. Requests only go to humans.
7. **Parity.** Every other command gives the same result for an agent as for a
   human.
8. **Order.** Within one status of one project, issue ranks are unique and
   totally ordered. `move` puts the issue exactly between `after` and `before`.
9. **Quiet reorder.** `issue.ranked` never changes `updated_at` and never shows
   in an issue's history. Claiming and releasing do not change `updated_at`
   either, but they do show in the history.
10. **Requests.** A request is closed at most once, and only while pending. The
    human it is addressed to answers it; a choice answer is either one of its
    options or `other` with non-empty text. Its asker (and nobody else) may
    instead record an answer given elsewhere (`request.resolved`, same fit, plus a
    non-empty `where`) or withdraw it. Only humans hear of that, no agent.
11. **Keys.** Issue keys in a project are unique and never reused, also after
    the issue is deleted. A deleted issue leaves no trace in any projection:
    no issue, comments, requests or inbox entry, and no event after
    `issue.deleted` refers to it. The log keeps the history. Project keys are
    never reused either: a deleted project takes its issues with it, leaves no
    trace in any projection, and its key stays taken. A deleted epic leaves the
    projection and its issues stay, without an epic: each leaves it by its own
    `issue.updated`, in the same command as `epic.deleted`.
12. **Claims.** An issue has at most one active claim. A claim never outlives
    its issue's Done, Canceled or deletion, and claiming changes nothing but the
    claim: not the assignee, status, rank or `updated_at`. The read model shows
    exactly the claim the log leaves. A stale claim is computed when read and
    never logged, so replay stays exact (law 1).
13. **Ownership.** An issue assigned to an agent changes status only by that
    agent. Anyone else can only move it to Backlog. Reordering inside a status,
    pausing, reassigning and every other edit stay free.
14. **Settling.** A run of saves of one field by one member is told once, and
    only after that member has not saved the field for 60 seconds
    (`SettleText`, given by the server's clock, never by a member). The
    `issue.text_settled` event it writes is by the editor, reaches only the
    members it names (the description's newly mentioned members, the assignee
    and the holder of a live claim; never the editor), and is not part of the
    issue's history. A mention counts when the run's last text has it and the
    text before the run did not. Giving the command again writes nothing.

## Reads that fold the log

The laws above are about the log and the store, which stay raw. Two reads fold
runs of text saved while typing (`src/coalesce.rs`): the issue history and the
member feed served by REST and MCP. Consecutive edits of one issue by one
member, of the same single field (`title` or `description`), at most 10 minutes
apart, with nothing else on the issue between them, read as one event: `from` of
the first, `to` of the last, `seq` and `at` of the last. A run that was already
read up to the cursor is not read again, so a later edit is always new. The sync
stream is raw.

## Bend proofs

`bend/` holds a small pure model of the log in Bend with machine-checked proofs of
laws 2 (append-only), 4 (feed cursor, page by page) and 8 (move). Run `just bend`.
They are a reference, not the gate: the gate is `tests/laws.rs`.
