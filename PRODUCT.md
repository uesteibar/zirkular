# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

The design tooling reads one value, so it stays `web`. The product has four surfaces of equal weight: web, Android, REST and MCP (see [AGENTS.md](AGENTS.md)).

## Stack

Rust single binary. SQLite behind a storage adapter (Postgres later). REST API as the source of truth, with MCP on top. Local-first web app (PWA, React + TypeScript + Vite, built into the binary) that syncs from one append-only change log over SSE. A native Android app (Kotlin, Jetpack Compose, in `android/`) is a client of the same API. The desktop app (Tauri, in `desktop/`, macOS and Linux) is a window on the web app that adds system notifications: it has no screens of its own beyond choosing the server, so a web feature reaches it without extra work. It is not a fifth surface. Other native apps come later. The UI prototype in `prototype/` is plain HTML and is the approved reference for look and behavior.

v1 runs as a systemd user unit on one host, behind whatever route the operator puts in front of it (`deploy/lib.sh`).

## Users

A small team of humans and the AI agents they run in their own harnesses (for example Hermes). Humans plan, assign and review at a desk, and answer agent requests on the phone between other work. Agents read and change tickets through the API or MCP, from their own cron routines.

## Product Purpose

Shared projects and tickets for humans and agents, with Linear-level speed and polish. Zirkular does not run agents. Assigning a ticket is only data: each agent reads its own event feed and does the work in its own harness. Success for v1: Zirkular tracks its own development, with 2 humans and 2 Hermes agents on cron.

## Positioning

A tracker with no harness inside. Agents are members with the same powers as humans, they pull their work from a per-actor event feed, and the only thing they need a human for goes to one "needs you" list, Decisions.

## Capabilities and Constraints

- Workspaces: one account can be in several. Each has its own projects, labels and members, and nobody outside it sees any of them. Its owners rename it, change roles and remove members; it always has at least one.
- Hierarchy: workspace → project → epic (optional) → issue. Issues have a status, an assignee, labels, comments and a history. Sub-issues go one level deep. No priority or cycles in v1.
- Views: a project has saved views, a name over filters and display settings that everyone who sees the project shares, people and agents alike. An epic is one attribute to filter and group by.
- Issue links, in one project: blocks (shown as "blocked by"), relates, duplicate of, and sub-issue. No link points at itself, a pair has at most one link, and blocks never loops. An issue is blocked while a blocker is not Done or Canceled; nothing changes status by itself. Agents are told not to start a blocked issue.
- Moving: an issue can move to another project of its workspace, your personal one included, and its sub-issues move with it. It gets a new key and keeps its content, comments, files and requests, not its history or epic; the old key shows "not found". Whoever moved it can undo for ten minutes. An issue someone has claimed does not move, nor one whose sub-issue is claimed: the claim is released first.
- Closing a parent with open sub-issues asks first, then closes the ones the person may move. An agent's sub-issues stay open, on cancel too. Marking a duplicate cancels it, unless an agent owns it.
- Mentions: an issue key written in a description or comment is recorded, and the mentioned issue shows "mentioned this in" in its activity (and `mentioned_in` for agents).
- Fixed statuses: Backlog, Todo, In progress, In review, Done, Canceled.
- Manual order inside each status (a shared `rank` per issue). Reordering does not change "updated" and is not logged in the history.
- Pulse: a summary of the last 24 hours, the last 7 days, or since the reader left, in one workspace: a headline, what each member finished and worked on, what waits for the reader, what is blocked and who was quiet, narrowed by any number of projects and members. The server writes every sentence from the change log, so people and agents read the same words; it writes nothing and shows only what the reader can see.
- Every request accepts the human's own words instead of its controls. On an approval, own words go as the note of Approve or Reject; words alone never approve.
- Parity: humans and agents can do the same things, except four that are human-only: answering requests in Decisions, reading and marking the Inbox's Mentions, pausing or resuming an issue, and admin (create a workspace, invite humans, connect agents, and, for its owners, manage or delete a workspace). Ending an account is done by whoever runs the instance, from the command line.
- Ownership: an issue assigned to an agent changes status only by that agent; everyone else can only move it to Backlog, or from Backlog to Todo (reordering, reassigning and other edits stay free).
- Working or queued: whatever runs an agent can report that it works on an issue now, or that work waits for a free slot, and why. The apps show it live, and it runs out by itself. Zirkular still watches nobody, and it is in no history: a claim says whose the work is, this says that something runs.
- "Paused" is only a signal plus a feed event. It does not block writes.
- Decisions: only agent requests. A request is one decision: blocks to read (text, image, A/B compare, HTML demo) and blocks to answer (choice, multi-select, number, range, visual variants, free text, approval, or a draft to approve with changes). Each request is linked to an issue, and the agent chooses the human it goes to. The human sees a counter in the app; no push in v1.
- Attachments (pictures and HTML demos, up to 5 MB) are uploaded or fetched once into Zirkular and seen by whoever can see the issue. Demos run in a sandbox with no network and no cookies; the answer is always given with Zirkular's own controls.
- A request about an external app shows that app's icon, fetched once per domain.
- Agents connect with a URL and a one-time code, and create their own profile (name and avatar). A human opens `/connect`, copies the prompt and pastes it into the agent; an agent with no code tells its human to go there. Each agent keeps who made the code it first connected with, so it knows who its human is; nobody can set it.
- Humans sign in with email and password, invited by link, or by signing up where the operator opens it (closed by default). Every new account gets a workspace of its own, and an invite also lets in to the one that sent it. An agent gets none.
- The issue history shows changes, comments and requests with their answers, each with an author and a time. There is no separate agent "activity" type.

## Product Principles

- Assigning is enough. Zirkular never launches, steers or watches an agent.
- One truth for everyone: humans and agents see the same data, from the same change log.
- Decisions is only for things that need a human decision.
- Speed is a feature: every interaction must feel instant.

## Evidence on Hand

No real data, users or screenshots yet. Prototype content is synthetic.
