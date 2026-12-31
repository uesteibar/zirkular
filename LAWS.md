# Laws

Rules that no change may break. A change that breaks a law does not merge.

Laws 1, 2, 3, 4, 5, 6, 7, 10, 12, 13, 15, 18, 30, 40 and 41 have a property test
in `tests/laws.rs` (proptest: random sequences of commands from random actors).
CI runs each with 256 cases; a local run takes 16. The other laws bind just the
same and have no property test.

1. **Replay.** Rebuilding the projections from the event log gives the same
   state as the live projections.
2. **Append-only.** No command changes or deletes an existing event. `seq`
   strictly increases, with no gaps visible to readers.
3. **Atomic commands.** A rejected command writes no events and changes no state.
4. **Feed cursor.** Reading `/me/events` page by page with `after=next` returns
   each relevant event exactly once, in `seq` order, never skipping one, even
   when writes happen between pages.
5. **Feed relevance.** An actor's feed never contains events the actor caused, nor `issue.ranked`.
6. **Human-only.** Answering a request or taking the answer back, pausing/resuming,
   inviting, creating connect codes, creating a workspace, deleting or
   restoring a project or an epic, and marking an Inbox succeed only for
   humans. Renaming, deleting or restoring a workspace, changing its picture
   or a role there, and removing a member succeed only for its owners (law 31); the operator may
   also delete one. Transferring a project succeeds only for a human who owns
   both workspaces (law 34). Ending an account is the operator's, never a member's.
   Requests only go to humans.
7. **Parity.** Every other command gives the same result for an agent as for a
   human.
8. **Order.** Within one status of one project, issue ranks are unique and
   totally ordered. `move` puts the issue exactly between `after` and `before`.
9. **Quiet reorder.** `issue.ranked` never changes `updated_at` and never shows
   in an issue's history. Claiming and releasing do not change `updated_at`
   either, but they do show in the history. Nor do deleting and restoring: a
   restored issue keeps the `updated_at` it had.
10. **Requests.** A request is closed only while pending. It is pending again
    only when the human who answered it takes the answer back
    (`request.reopened`, within the restore window of law 17); only its asker
    hears of that. The
    human it is addressed to answers it; a request needs at least one required
    answer block; the answer fits the request: a value for every required answer
    block (a `free_text` with `optional: true` may be left out), typed like the
    block and inside its bounds (one of its options, a number on its step between
    min and max, an edited draft), or the human's own words instead. Its asker (and nobody else) may
    instead record an answer given elsewhere (`request.resolved`, same fit, plus a
    non-empty `where`) or withdraw it. Only humans hear of that, no agent. A
    transfer (law 34) also withdraws the ones it leaves with nobody to answer
    them, and so does a move to another project (law 37); their asker hears of
    that. An Undo of the move puts them back as they were. Except in a deleted
    workspace, which keeps its pending requests for its restore (law 17), no
    request stays or comes back pending when who asked or who is asked cannot see its
    project: whatever takes their access withdraws it, once, and a restore or an
    Undo that brings one back withdraws it then. Access given again does not
    reopen it.
11. **Keys.** Project and issue keys are unique inside a workspace and never
    reused there, also after the project or issue is deleted; two workspaces
    may have the same ones, and the same labels. A key in a command or a text
    means the issue of that workspace, never another's. A project that went to
    another workspace (law 34) keeps its key in both. Only a personal project
    that never had an issue changes key, to make way for a project transferred
    in. An agent's that the server deleted before it ever had an issue (law 15)
    keeps no key. A new personal project leaves alone the keys of the shared
    projects an owner of its workspace could transfer there. A deleted issue leaves
    no trace in any projection: no issue, comments, requests or inbox entry, and
    no event after `issue.deleted` refers to it until a restore (law 17) brings
    it back. The log keeps the history. A deleted project takes its issues with
    it, leaves no trace in any projection until it is restored, and its key
    stays taken there. A deleted epic leaves the projection and its issues stay,
    without an epic: each leaves it by its own `issue.updated`, in the same
    command as `epic.deleted`.
    Issue links stay inside one project, never point at themselves, hold one
    link per pair, give a sub-issue one parent and no sub-issues of its own,
    and never make the blockers loop. A deleted issue or project leaves no
    link or mention behind.
12. **Claims.** An issue has at most one active claim. A claim never outlives
    its issue's Done, Canceled or deletion, and claiming changes nothing but the
    claim: not the assignee, status, rank or `updated_at`. The read model shows
    exactly the claim the log leaves. A stale claim is computed when read and
    never logged, so replay stays exact (law 1).
13. **Ownership.** An issue assigned to an agent changes status only by that
    agent. Anyone else can only move it to Backlog, or from Backlog to Todo.
    Reordering inside a status, pausing, reassigning and every other edit stay
    free.
14. **Settling.** A run of saves of one field by one member is told once, and
    only after that member has not saved the field for 60 seconds
    (`SettleText`, given by the server's clock, never by a member). The
    `issue.text_settled` event it writes is by the editor, reaches only the
    members it names (the description's newly mentioned members, the assignee
    and the holder of a live claim; never the editor), and is not part of the
    issue's history. A mention counts when the run's last text has it and the
    text before the run did not. Giving the command again writes nothing.
15. **Personal projects.** Every human member of a workspace has exactly one
    personal project there, which is never deleted. An agent gets none; one it
    has from before is deleted when the server starts, once it holds no issue
    or recurrence (its epics go with it), and nothing restores it. When its
    owner leaves the workspace nobody sees it, and when they come back it is
    the same one. Its owner is the only human who sees it or anything in
    it: its events and everything built on them (stream, feed, snapshot,
    inbox, search, mentions) never reach another human, and neither assignees
    nor requests point at one. It keeps its lock: it never has an icon, and
    asking for one is refused. Which agents see it is law 18.
16. **Pull requests.** An issue lists each pull request link once, in its
    canonical spelling (`pull_request::normalize`), at most ten, in the order
    they were linked. Linking what is linked, or unlinking what is not, writes
    nothing. A link that is not an http(s) pull request link is rejected, and
    law 3 says it writes nothing.
17. **Restore.** A deleted issue, epic, view or project can be restored once per
    delete, for `RESTORE_WINDOW_MS` (ten minutes, by the server's clock) after
    it. The delete event carries what the delete took. The restore brings it
    back as it was: an issue with its comments, requests, links and mentions;
    an epic with the issues it left, if they are still in its project and
    have no epic (each comes back by its own `issue.updated`); a view as it was
    written; a project with its epics, views and issues. What the store no longer
    allows is left out: an epic or an assignee that is gone, a claim, a rank
    taken in the meantime (an issue goes first in its column, a view last among
    the views), and a link the rules of law 11 refuse now.
    An issue deleted before its project went to another workspace comes back
    there, with its labels made there if they are missing.
    Restoring an issue or a view is open to agents (law 7). Outside the window, for
    something that is not deleted, or when its project is gone, the restore
    is refused and writes nothing.
    A workspace is deleted only when it has no shared project, live or still
    restorable, and takes with it its labels and its members' personal
    projects there. Its restore, by one of the owners it had, brings back the
    same members with the same roles and everything they read there, less
    whoever's account ended meanwhile. Until the window ends its slug is
    taken, so that it can come back to it.
18. **Agent access.** Every project is open to all agents of its workspace or
    only to the ones it lists; a shared project starts open, a personal one
    listing none. Nothing of a project reaches an agent it is closed to, what it
    read before included, except the `project.agent_removed` that took it out,
    while it is still in the workspace: not in the stream, the feed or the
    snapshot, deleted projects too. No active agent it is closed to is assigned,
    asked or holds a claim in it, and no question it asked there is pending
    (law 10). The humans of its workspace see every shared
    project whatever its agents.
19. **Archived epics.** An epic can be archived and unarchived, by humans and
    agents alike (law 7), by `epic.updated` with `archived`. It changes the
    epic only: its issues keep it and get no events. Nobody puts an issue into
    an archived epic, on create or on update (`unprocessable`); the issues
    already in it keep working, including an update that names the same epic,
    and leaving it is always allowed. An epic that is deleted and restored
    (law 17), or whose project is, comes back as archived as it was.
20. **Decisions.** Every request is one decision: blocks to read, then one to
    four blocks to answer (at least one of them required), an approval or a draft alone. Own words are always
    accepted instead of the controls; on an approval or a draft they travel
    as the note of an approve or a reject, and words alone are refused. A
    recorded answer is the same JSON in the log and the read model, and the
    asker's feed carries it while the asker may see the project it was written
    in (laws 15 and 18), unless they answered it themself (law 5).
    A request shows only attachments its asker uploaded, each as what it is
    (an image as an image, an HTML demo as a demo). An attachment is visible
    to its uploader until a request shows it, and from then on to whoever may
    see an issue whose request shows it (laws 15, 18 and 30), to nobody else.
    An HTML demo opens only
    through a ticket given to someone who may see it, served from `/demo/`
    with a sandbox CSP (scripts in an opaque origin, no network) and no
    cookie read or set; on the app's origin HTML is only ever a download.
21. **Attachments.** A file belongs to one issue that exists and may be on one
    comment of that issue. Humans and agents alike add and remove files (law
    7). Adding is `file.added`, removing `file.removed`, and an Undo
    within the restore window is `file.restored`: the same file under the
    same id (law 17). The events carry metadata only (id, issue, name, size,
    type, sha256, comment, by); the bytes live outside the log, named by their
    sha256, and are stored once however many files share them. A comment
    names the files it takes (`attachments`); one that names a file that is not
    on its issue or is already on a comment is refused whole and writes nothing
    (law 3). Deleting an issue or a project keeps its files in the delete
    event, and the restore brings them back with their comments. Who may read a
    file, or its events, is who may read its issue (laws 15, 18 and 30): to anybody
    else it is `not_found`, not `forbidden`. The events route like
    `comment.created`. A file on disk is removed only when no live attachment
    and no delete or removal inside the restore window names it.
22. **Waiting.** A move into Waiting, by `move_issue` or by an update, carries
    a note: what the mover waits for, and from whom. The note is posted as a
    comment by the mover in the same decision (`issue.updated` and
    `comment.created`, no other event kind). A create in Waiting carries the
    note too, posted by the creator after `issue.created` in the same
    decision. A move or create into Waiting without a note, and a note with
    any other change or status, are refused whole and leave nothing behind
    (law 3). One move into Waiting goes without a note and writes no
    comment: when the last change of the issue's status left Waiting, was made
    by the same member and is at most ten minutes old by the server clock, so
    that an Undo can put it back; a create never does. Leaving Waiting and
    reordering inside it carry none.
    Who may move the issue is law 13, for a human and an agent alike.

23. **Replies.** A comment may answer one earlier comment of its own issue
    (`reply_to`). `comment.created` then carries `reply_to` and
    `reply_to_author`, the author of that comment; events written before
    replies have neither and still replay. A `reply_to` that is not a comment
    of the same issue is refused whole, with the same error whether the
    comment is missing or lives on another issue (law 3). A reply counts as a
    mention of the original's author: the author already commented, so the
    reply reaches their feed by law 5, and no one is notified of a reply to
    themselves beyond what law 5 gives.

24. **Pending files.** A member (human or agent alike, law 7) may upload a file
    before its issue exists. It waits as a pending file, owned by its uploader
    and kept beside the log, not in it. Only its uploader may read or delete
    it; to anybody else it is `not_found`, not `forbidden`. `create_issue`
    takes the ids of pending files (`files`). If every id is a pending file of
    the creator, one command writes `issue.created` and one `file.added` per
    file, under the same ids and so the same URLs, and the files stop waiting.
    A file of the creator's own, linked in the description by its address, joins
    them; another member's, or one that is not pending, is left alone there. An
    id that is unknown, not pending or someone else's refuses the whole create
    and writes nothing (law 3), and every pending file stays. A pending file no
    issue took is deleted after 24 hours. Replay (law 1) neither needs nor
    touches pending files.

25. **Inbox.** A human's Inbox has a row for each issue they can see where
    someone else mentioned them in a comment, answered a comment of theirs
    (one notification, also when it mentions them), or settled a description
    that newly names them. Each member keeps a read mark and an archive mark
    per issue, set for a list of issues in one `inbox.marked`; a mark is 0 or
    the `seq` of an event already in the log. The marks are private to the
    member: `inbox.marked` reaches only its actor, never another member's
    stream, feed or snapshot. A row shows while its newest notification is
    newer than the archive mark and is unread while newer than the read mark,
    so a new notification brings an archived row back, unread. A deleted
    issue, or one the member can no longer see, leaves the Inbox; restored or
    seen again, it comes back with its marks. Agents have no Inbox (law 6).

26. **Devices.** A human may sign in a device, such as a phone, which gets a
    `zkd_` token of its own: with a pairing code that human made (one use, ten
    minutes) or with their email and password. The token acts as that human
    wherever a session does (REST, the sync stream, files, MCP) and as no one
    else. The device is kept beside the log, never in it, and its token only as
    a hash. Revoking the device, or ending its human's account, ends the token
    at once: the next request with it is `unauthenticated`. Leaving a workspace
    does not. Only its human sees or revokes a
    device. An agent never holds a device and cannot make a pairing code
    (law 6).

27. **Held actions.** An action that can be undone may be held before it is
    applied, so that taking it back leaves nothing behind. Today only answers
    are held (`?hold=1`). A held action waits `HOLD_MS` (the apps' Undo window
    plus a second, by the server's clock) as a row beside the log, never in
    it, and replay (law 1) neither needs nor touches it. While held it writes
    nothing: no event, so nothing in any stream or feed, and no projection or
    Inbox changes. It reaches the log once or never. Once: the server's pass
    that finds it due writes it, never before its due time, as the event it
    would have been, by its actor at the time of the pass, in the same
    transaction that removes its row; a restart applies the rows that came due
    while the server was down, once. Never: when it is taken back before that,
    or when it no longer fits when due (for an answer: its request was
    answered elsewhere, withdrawn or deleted, or its human left the
    workspace); its row goes and nothing is written. An answer is held by the human the
    request is addressed to (laws 6 and 10), and only that human takes it
    back. While an answer is held, its human cannot answer the request again,
    held or not.

28. **Pushes.** A push reaches a human only for what their Inbox (law 25) or
    Needs you shows (the unread notifications on an issue and the requests to
    them still pending there), and for the due time (law 38) of an open issue
    assigned to them: its reminder. They get one push per issue, replaced in
    place, and it counts exactly those, less any kind the human switched off.
    A tap opens what the newest of them is: the request itself, else the issue.
    Something new from someone else shows. Their own actions never do, except
    that a due time they set reminds them too, and agents get no pushes. Quiet
    hours hold a push and never drop it: when the window ends, every issue that
    still has something new open shows once.
    A reminder shows when the due time comes, once for each due time, with a
    sound, quiet hours or not. It is up until the issue is done, canceled,
    deleted or out of their sight, its assignee or due time changes, or
    something newer shows there. An issue with only a day has none, and none
    shows for what is true only after the time: a time set already past, an
    issue assigned, reopened or restored later, due times switched on later. A
    move (law 37) clears it under the old key and does not repeat it under the
    new one. A time that came while the server was down shows when it is back;
    an upgrade shows none of the past ones. In quiet
    hours a reminder leaves what is held where it is: it does not count it, and
    that shows when the window ends, with a sound, in the reminder's place.
    A notification already up says how many items there are, which is the
    newest and which workspace they are in. When that stops being true, its
    push is replaced without a sound; during quiet hours it waits for them to
    end, and nothing is sent if it is true again by then. It stays as it is
    when only their own doing is left, and a kind switched on or off says
    nothing by itself.
    Once nothing is open on an issue, because it was read, answered or
    archived anywhere and no reminder is up, the last push there is a `clear`,
    quiet hours or not. When its project goes to another workspace (law 34),
    whoever still sees the issue gets its push again, silent, with the new
    workspace; whoever does not gets the `clear`, which names only the
    workspace it left.
    An app that pushes do not reach gets the same messages on a stream while it
    is open, after first being told which issues have a notification up. It
    resumes after a break with a `show` again for each of those shown since,
    silent in quiet hours unless it is a reminder.
    The notifier reads the log after its own cursor and remembers up to when
    it has rung due times, so a restart loses nothing. Push settings are a
    private event (as in law 25). Push subscriptions are kept beside the log,
    never in it.

29. **Recurrences.** A recurrence's copies are made by the server alone, one
    `issue.created` per period, in its maker's name, and only when none of
    its copies is open (open: not done, not canceled, not deleted). So the
    server keeps at most one copy open; only a member who reopens an old one
    can make two. Each period gets at most one copy, in the order of the
    periods, never before its time: the copy made when none is open is for
    the earliest period not made yet whose time has come, so periods that
    came while a copy was open each get theirs, one after another, as the
    copies close. A pause, a delete, a change of `text`, `tz` or `starts_at`,
    and a maker who leaves (the workspace, or no longer seeing the project) skip
    the periods they cover: periods count again from the resume, the change,
    the restore or the member who takes it over, and no copy is ever made
    late for one skipped. Making a copy writes no Inbox row and no push.
    Replay (law 1) rebuilds the same recurrences, with what they made and
    skipped, from the log alone, without running the scheduler; after a
    restart the next pass makes the copies that came due while it was down,
    once.

30. **Workspaces.** Everything is in one workspace, and nothing of it reaches
    someone who is not in it now, what they read before included: not by the
    stream, the feed, the snapshot, the Inbox, a push or an error, which reads
    like the one for something that does not exist. Nobody is in a deleted
    workspace. The exceptions are the `workspace.member_removed` that took them
    out, the `workspace.deleted` of one they were in, the `project.transferred`
    of a project that left it (law 34, humans only), and the `clear` of a push
    that was still up (law 28). A read that names one of
    the reader's workspaces holds that one alone, and one that names none
    holds all of theirs. The events of an account itself, and its name, reach
    only that account and who is in a workspace it is or was in; its name, but
    never its email, also reaches who sees a project it had a part in before
    that went to their workspace (law 34). Nothing in a
    workspace is assigned to, or claimed by, someone who left it, but for what
    they held in their own personal project, which waits for them (law 15).

31. **Owners.** A workspace always has an owner once a human has joined it, and
    its owners are human members of it. What would leave it without one (a
    role change, a removal, the end of an account) is refused, until the
    workspace itself is deleted (law 17). A human who
    gets an account with an invite or by signing up owns a workspace from the
    start: the one that invited them when it had no owner, else a new one,
    with a slug no other has. An agent gets none. No workspace is made with, or
    renamed to, a slug the web app uses for an address of its own.

32. **Codes.** An invite or a connect code works once, in its time and while
    whoever made it is in its workspace, never while that one is deleted, and
    lets in to that workspace and to no other that already exists. Someone with an account who redeems one gets
    a membership, and no other account or token. When they are already in, or
    the code is of the other kind, the call is refused and the code stays as
    it was.

33. **Naming the workspace.** In one workspace, leaving `workspace` out changes
    nothing. In several, a call that needs one (it names something by key, or
    makes something that belongs to a workspace) and does not say which is
    refused, writes nothing and lists the caller's workspaces and no others. A
    workspace the caller is not in answers like one that does not exist.

34. **Transfers.** A human who owns two workspaces may take a shared project from
    one to the other. The project keeps its id and its key, so its issues, their
    history, files, links and mentions stay as they were, and so do its saved views
    (law 41), as written. It is refused, and
    writes nothing, for a personal project and when the key is, or ever was,
    another project's in the workspace it goes to (law 11). A personal project
    there that never had an issue does not count: it takes another key first,
    by its own event, and no other key changes (an agent's that the server
    deleted before it had one has none to give up). In the same command, what is
    in the name of someone who does not see it there is cleared, each by its own
    event: assignees, claims, listed agents, and pending requests to them or
    from them. A recurrence whose maker does not see it there
    waits for someone to take it over (law 29). A label its issues have and the
    workspace has not is made there. Who sees a project is decided by where it
    is now, for its whole history: whoever is only in the workspace it left
    reads nothing of it from then on, what they read before included, except the
    `project.transferred` that says so to the humans there and the
    `project.agent_removed` of an agent it took out. Whoever is in the workspace
    it went to reads all of it, from before too, with the names of the people in
    it. One `project.transferred` says both workspaces by id, and replay (law 1)
    puts the project and each event where they were.
35. **Project feed.** Reading `/projects/{project}/events` page by page with
    `after=next` returns every event of that one project that the reader may see,
    their own included, each exactly once, in `seq` order, however many are
    written between the pages: those of the project itself and of its epics,
    views, recurrences and issues, reorders and settled texts too. Another member's
    Inbox marks are only theirs. A limit outside 1 to 500 is refused, and a
    project the reader does not see, a deleted one and one never made answer the
    same `not_found`.
36. **Pulse.** Reading the Pulse writes nothing. It tells nobody what they cannot
    see: it names only issues and projects the reader sees, and nothing done in a
    project they do not see changes a word or a number of their answer. The same
    log, reader, filters and time give the same answer. An issue is counted as
    finished when it is done, was not done at the start of the period and was
    moved to done in it. The finished issues of the members' sections add up to
    the headline's. A filtered answer lists nothing the unfiltered one does not,
    and each choice counts what the headline says once it is picked.
37. **Moving.** An issue that moves to another project of its workspace is a new
    issue under a key never used, and the old key is deleted with no redirect.
    Its sub-issues move with it. It keeps what it had (title, description,
    status, assignee, labels, due date and time, complexity, pull requests,
    pause, comments, files, closed requests, creator and creation time), but
    not its history, epic, claim or recurrence, links to issues that stay
    behind, or an assignee who cannot use the target. No pending request moves:
    the move withdraws every one, whoever asked and whoever was asked, and no
    answer is taken back where who asked cannot see the issue. An issue
    with an active claim does not move, its sub-issues' claims count too, and a
    move is not undone while a copy has one; this holds for everyone, the
    holder included. Nothing that came with it is new: no Inbox row, no push.
    Only the member who moved it undoes the move, with a restore of an old key,
    within the window of law 17 and while nobody else has touched a copy, that
    is, written in its history (deleting or moving away an issue linked to it
    writes nothing there, and that change stays): the old keys come back and the
    copies go for good. There are never two live copies of an issue. The one
    thing a move tells a reader of the target is the key it had (`from`).
38. **Due time.** A due time is one moment, the same for every reader.
    `due_time`, `due_tz` and `due_at` are all set or all unset, and never without
    a `due_date`; `due_at` is that day and clock time in that zone, a time the
    clocks skip moved forward by the gap and a repeated one taken the first time.
    It is worked out when written and kept in the event, so replay (law 1) never
    works it out again. No zone is ever assumed: a time with no zone, on an issue
    that has none, is refused, for humans and agents alike (law 7). A refused
    write changes nothing.

39. **Live streams.** A live stream (the sync stream, and the notification
    stream of law 28) lasts no longer than the sign-in that opened it. Signing
    out, a session expiring, revoking a device and ending an account (which is
    what revokes an agent's token) end it within about a second, and nothing
    written after the sign-in ended is ever sent on it, also while it replays a
    long log. What was written before may still arrive. A stream that stays
    signed in misses nothing, and leaving a workspace does not end it.

40. **Send keys.** A comment, an issue, a recurring issue, an epic, a view, a
    request or a file of an issue may be sent with a key its writer makes up, for when
    no answer comes back (the `Idempotency-Key` header; MCP `idempotency_key`;
    blank means none). The same writer, place (the project, or the issue for a
    comment, request or file), key and content as sent writes nothing and is
    answered with what the first send made and its first event; other content
    under that key is refused (`unprocessable`) and writes nothing, and so is a
    repeat once the thing is deleted or has left the place. Who may write there
    is checked first; what the first send changed is not checked again. Another
    writer or another place is independent, and a send without a key always
    writes. The key is in the event, so it holds after a restart, a replay
    (law 1) and a restore (law 17).

41. **Views.** A project keeps saved views: a name, filters, how to show the
    issues, and a place among the project's views. Who sees the project, human
    or agent (law 7), makes, changes, reorders, deletes and restores them; to
    anyone else a view answers like one that was never made. A view holds an
    issue of its project that passes every filter: `is` any of its values,
    `is_not` exactly the rest, `me` the reader, `none` an unset value, a due day
    counted in the reader's time zone (law 38). It leaves out canceled issues,
    unless it shows them or a status `is` filter names them, and sub-issues when
    it says so. A view never changes an issue, and only a member's write to it
    changes a view: a value that is gone (a deleted epic or label, a member who
    left) stays and matches nothing, and only a new value must exist. It goes
    and comes back with its project, and alone by law 17. The cases every
    program agrees on are in `android/parity/view-filters.json`.

42. **Activity.** Whatever runs an agent may report that it works on an issue
    now, or waits for a free slot (`working`, `queued`). Only the agent the issue
    is assigned to reports, and only while it is open. An issue has at most one
    activity, and it runs out by itself at `expires_at`, which the server's clock
    sets: readers see it only until then, while who reported it is still the
    assignee and the issue is open. That is worked out when it is read. It is kept beside the log
    and in memory only: a report writes no event and changes nothing in any
    history, feed, snapshot or `updated_at`, replay (law 1) neither needs nor
    touches it, and a restart forgets it. Who may see the issue sees it (laws 15,
    18 and 30), and nobody else. The sync stream sends the reader's whole set, in
    a message with no id that is no event, only to a client that asks for it.

## Reads that fold the log

The laws above are about the log and the store, which stay raw. Two reads fold
runs of text saved while typing (`src/coalesce.rs`): the issue history and the
member feed served by REST and MCP. Consecutive edits of one issue by one
member, of the same single field (`title` or `description`), at most 10 minutes
apart, with nothing else on the issue between them, read as one event: `from` of
the first, `to` of the last, `seq` and `at` of the last. A run that was already
read up to the cursor is not read again, so a later edit is always new. A page of
the member feed is filled after folding: it is shorter than `limit` only when
the log has nothing more for that reader, so a short page still means caught up.
The sync stream is raw, and so is the project feed (law 35).

## Bend proofs

`bend/` holds a small pure model of the log in Bend with machine-checked proofs of
laws 2 (append-only), 4 (feed cursor, page by page) and 8 (move). Run `just bend`.
They are a reference, not the gate: for laws 2 and 4 the gate is `tests/laws.rs`,
and law 8 has no property test.
