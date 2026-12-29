import { api, nameFiles, ApiError, isUnreachable, OFFLINE_CLAUSE, type IssuePatch, type MoveBody, type Written } from '../api'
import { useSession } from '../session'
import { answerHeld, answerTakenBack } from '../shell/waiting'
import { startAction, type Action } from '../shell/action'
import { currentWorkspace } from '../shell/workspace'
import { dismissKey, showToast, showUndo } from '../ui/toast'
import { commit, commitAfter, localEvent, receiveAnswer, resettle, told, useReplica, replicaWorkspace } from './store'
import { keyNow } from './renames'
import { alreadyGone, deletedBy, type Answer, type Delivered } from './settle'
import { standingHandler } from './standing'
import { COMPLEXITY_LABEL, projectIssues, projectViews } from './select'
import { planMove, type Drop, type Lane } from './move'
import { placeOf, topRanks, wayBack, type Place } from './place'
import { answerToUndo, askWaitingNote, entersWaiting } from './waiting'
import { KIND, labelsAfter, type IssueSlice } from './reducer'
import { lockOwner, mayMoveTo, ownedMessage } from './ownership'
import type { AgentAccess, AnswerDraft, Complexity, Issue, LogEvent, Replica, Status } from './types'
import { ASKER_GONE, agentAccess, agentPickMessage, lostWork as lostWorkOf, planAgentPick } from './agentAccess'
import type { NewIssue } from '../api'
import { dueLabel, dueOf, dueWrite, localMoment, sameDue, type Due } from '../ui/dueDate'
import { changePullRequests } from '../views/pullRequests/links'

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

/**
 * The `issue.updated` payload for a patch, with `from` read off the issue as it shows now. `dueAt` is the moment of the
 * patch's due time: the server resolves it from the zone, here the caller knows it.
 */
function delta(issue: Issue, p: IssuePatch, dueAt: number | null = null) {
  const d: Record<string, { from: unknown; to: unknown }> = {}
  if (p.title !== undefined) d.title = { from: issue.title, to: p.title }
  if (p.description !== undefined) d.description = { from: issue.description, to: p.description }
  if (p.status !== undefined) d.status = { from: issue.status, to: p.status }
  if (p.assignee_id !== undefined) d.assignee = { from: issue.assignee_id, to: p.assignee_id }
  if (p.epic_id !== undefined) d.epic = { from: issue.epic_id, to: p.epic_id }
  if (p.due_date !== undefined) d.due_date = { from: issue.due_date, to: p.due_date }
  if (p.due_date === null || p.due_time !== undefined) {
    d.due_time = { from: issue.due_time ?? null, to: p.due_time ?? null }
    d.due_tz = { from: issue.due_tz ?? null, to: p.due_tz ?? null }
    d.due_at = { from: issue.due_at ?? null, to: dueAt }
  }
  if (p.complexity !== undefined) d.complexity = { from: issue.complexity, to: p.complexity }
  if (p.add_labels || p.remove_labels) {
    const change = { add: p.add_labels, remove: p.remove_labels }
    d.labels = { from: issue.labels, to: labelsAfter(issue.labels, change), ...change }
  }
  if (p.pull_requests) {
    const to = changePullRequests(issue.pull_requests, p.pull_requests.add ?? [], p.pull_requests.remove ?? [])
    if (to) d.pull_requests = { from: issue.pull_requests, to }
  }
  return d
}

/** A status the server would refuse as `owned` is never shown: say why and change nothing. */
function refusedAsOwned(issue: Issue, status: Status | undefined): boolean {
  if (status === undefined || mayMoveTo(view(), issue, me(), status)) return false
  showToast(ownedMessage(lockOwner(view(), issue, me())!.name), 'x')
  return true
}

/**
 * A seam: a feature may take a status change over to ask first (closing a parent with open sub-issues).
 * Returns true when it did, and then nothing is sent from here.
 */
export const statusGate: { current: ((key: string, status: Status) => boolean) | null } = { current: null }

/** A move into Waiting waits for its note: the prompt sends the same move again with it. */
function askForNote(key: string, send: (note: string) => Promise<boolean>): false {
  askWaitingNote({ key, send })
  return false
}

/** After a move into Waiting: Undo is a real move back to where it was, in the `lane` it had if it left that too. The comment stays. */
function offerBack(key: string, from: Place, lane?: Lane) {
  showToast(`${key} moved to Waiting`, 'check', () => void putBack(key, from, lane && laneBack(key, lane)))
}

/** What `patch` changes of the lane of a card, as it is now. */
function laneOf(issue: Issue, patch: Lane | null): Lane | undefined {
  if (!patch) return undefined
  return { ...('epic_id' in patch && { epic_id: issue.epic_id }), ...('assignee_id' in patch && { assignee_id: issue.assignee_id }) }
}

/**
 * An Undo's message can outlive the issue, which was deleted or moved to another project since: then there is
 * nothing to write to, and it says so.
 */
function saidGone(key: string): boolean {
  if (view().issues[key]) return false
  showToast(`${key} is deleted or moved, so this cannot be undone`, 'x')
  return true
}

/** The write of an Undo of a field. */
export function undoUpdate(key: string, p: IssuePatch, dueAt: number | null = null): Promise<boolean> {
  return saidGone(key) ? Promise.resolve(false) : updateIssue(key, p, dueAt)
}

/** No epic, or nobody: the lane of a card whose own is gone. */
const noLane = (lane: Lane): Lane => ({ ...('epic_id' in lane && { epic_id: null }), ...('assignee_id' in lane && { assignee_id: null }) })

/** The way back to a lane, or to none when its epic or its person can take no card any more. */
function laneBack(key: string, was: Lane): Also | undefined {
  const { issues, epics, members } = view()
  const issue = issues[key]
  if (!issue) return undefined
  const epic = was.epic_id && epics[was.epic_id]
  const person = was.assignee_id && members[was.assignee_id]
  const lane: Lane = {}
  if ('epic_id' in was) lane.epic_id = epic && !epic.archived ? epic.id : null
  if ('assignee_id' in was) lane.assignee_id = person && !person.revoked_at ? person.id : null
  return { lane, events: [localEvent(me(), KIND.issueUpdated, key, delta(issue, lane))] }
}

/** Where an issue stands now, for the Undo of what is about to move it. */
export function standing(key: string): Place | null {
  const issue = view().issues[key]
  return issue ? placeOf(view(), issue) : null
}

/** What a status change shows: the fields that change, and the place in the new column. */
const arrival = (key: string, changes: ReturnType<typeof delta>, rank: string | null): LogEvent[] => [
  localEvent(me(), KIND.issueUpdated, key, changes),
  localEvent(me(), KIND.issueRanked, key, { rank }),
]

/** What shows when issues go to one status together: each on top of the one before it. */
export function arrivals(issues: Issue[], to: Status): LogEvent[] {
  const ranks = topRanks(view(), issues, to)
  return issues.flatMap((i, n) => arrival(i.key, delta(i, { status: to }), ranks[n]!))
}

/** What else a change did and goes back with the status, and how it shows. */
type Also = { patch?: IssuePatch; lane?: Lane; events: LogEvent[] }

/**
 * The Undo of a status change: the old status, beside the card it stood next to if one of the two is still there. Back
 * into Waiting it asks for no note.
 */
export async function putBack(key: string, place: Place, also?: Also): Promise<boolean> {
  if (saidGone(key)) return false
  const issue = view().issues[key]!
  const lane = also?.lane
  if (issue.status === place.status) return !also || commit(also.events, () => (lane ? toLane(key, lane) : api.updateIssue(key, also.patch!)))
  if (refusedAsOwned({ ...issue, ...lane }, place.status)) return false
  if (statusGate.current?.(key, place.status)) return false
  const { move, rank } = planMove(view(), key, wayBack(view(), issue, place))!
  const { status, ...beside } = move!
  const local = [...arrival(key, delta(issue, { status }), rank), ...(also?.events ?? [])]
  const onTop = () => api.updateIssue(key, { status, ...also?.patch })
  const back = Object.keys(beside).length ? () => moveThen(key, move!, also?.patch, onTop) : onTop
  const send = lane ? () => laneThen(key, lane, back) : back
  return commit(local, () => answerToUndo(key, status, send()), false, { names: Object.values(beside) })
}

/** The lane goes before the status: a card in the lane of an agent is only the agent's to move. */
async function laneThen(key: string, lane: Lane, back: () => Promise<Written>): Promise<Written> {
  const act = startAction()
  const laned = await toLane(key, lane)
  const moved = await act.send(back)
  return { ...moved, events: [...laned.events, ...moved.events] }
}

/** The server may be the first to know that the epic or the person is gone. */
async function toLane(key: string, lane: Lane): Promise<Written> {
  const act = startAction()
  try {
    return await api.updateIssue(key, lane)
  } catch (e) {
    if (e instanceof ApiError && e.status === UNPROCESSABLE) return act.send(() => api.updateIssue(key, noLane(lane)))
    throw e
  }
}

/** The server's word for a neighbour, an epic or a person that is not there. */
const UNPROCESSABLE = 422

/** One `move`, then the patch of what a move does not say. `unplaced`: what to send when the neighbour has just left. */
async function moveThen(key: string, move: MoveBody, patch?: IssuePatch | null, unplaced?: () => Promise<Written>): Promise<Written> {
  const act = startAction()
  let moved: Written
  try {
    moved = await api.moveIssue(key, move)
  } catch (e) {
    if (unplaced && e instanceof ApiError && e.status === UNPROCESSABLE) return act.send(unplaced)
    throw e
  }
  if (!patch) return moved
  const patched = await act.send(() => api.updateIssue(key, patch))
  return { ...patched, events: [...moved.events, ...patched.events] }
}

/** Says what an agent does with an issue that it just got. */
function sayAssigned(id: string | null | undefined) {
  const to = id && view().members[id]
  if (to && to.kind === 'agent') showToast(`Assigned to ${to.short}. It sees it in its next feed read.`)
}

/** `quiet`: the caller says itself what an assignment means. */
export async function updateIssue(key: string, p: IssuePatch, dueAt: number | null = null, { quiet = false } = {}): Promise<boolean> {
  const issue = view().issues[key]
  if (!issue) return false
  if (refusedAsOwned(issue, p.status)) return false
  if (p.status && statusGate.current?.(key, p.status)) return false
  if (p.note === undefined && entersWaiting(issue, p.status)) return askForNote(key, (note) => updateIssue(key, { ...p, note }))
  const d = delta(issue, p, dueAt)
  // Only what really changes goes out, like the server's own no-op rule.
  for (const f of Object.keys(d)) if (JSON.stringify(d[f]!.from) === JSON.stringify(d[f]!.to)) delete d[f]
  if (!Object.keys(d).length) return true
  const place = placeOf(view(), issue)
  const local = d.status ? arrival(key, d, topRanks(view(), [issue], p.status!)[0]!) : [localEvent(me(), KIND.issueUpdated, key, d)]
  const ok = await commit(local, () => api.updateIssue(key, p))
  if (ok && p.note !== undefined) offerBack(key, place)
  if (ok && !quiet) sayAssigned(p.assignee_id)
  return ok
}

const hasDueTime = (key: string) => view().issues[key]?.due_at != null

/** Set or clear the due date and its time, and offer to put them back: the inverse is a real write too. */
export async function setDueDate(key: string, to: Due | null): Promise<boolean> {
  const issue = view().issues[key]
  const before = issue ? dueOf(issue) : null
  if (!issue || sameDue(before, to)) return true
  const ok = await updateIssue(key, dueWrite(to, hasDueTime(key)), to?.time ? localMoment(to.day, to.time) : null)
  if (ok) showToast(to ? `Due ${dueLabel(to)}` : 'Due date removed', 'calendar', () => void restoreDue(key, issue))
  return ok
}

/** A time goes back in the zone it was set in, which may not be the zone of this device. */
function restoreDue(key: string, { due_date, due_time, due_tz, due_at }: Issue): Promise<boolean> {
  if (due_time && due_tz) return undoUpdate(key, { due_date, due_time, due_tz }, due_at)
  return undoUpdate(key, dueWrite(dueOf({ due_date }), hasDueTime(key)))
}

/** Set or clear the complexity, and offer to put it back: the inverse is a real write too. */
export async function setComplexity(key: string, to: Complexity | null): Promise<boolean> {
  const before = view().issues[key]?.complexity ?? null
  if (before === to) return true
  const ok = await updateIssue(key, { complexity: to })
  if (ok) showToast(to ? `Complexity set to ${COMPLEXITY_LABEL[to]}` : 'Complexity removed', 'gauge', () => void undoUpdate(key, { complexity: before }))
  return ok
}

export const SAVE_FAILED = 'Could not save'

/** A save the server never heard keeps its own words: the app is offline. */
export const saveFailure = (why: unknown) => (isUnreachable(why) ? (why as Error) : new Error(SAVE_FAILED))

/**
 * Save a title or description that is typed in place. The failure is the caller's to report, and it throws:
 * the text on screen is the person's, so nothing here puts the old text back.
 */
export async function saveText(typedOn: string, field: 'title' | 'description', to: string, opts?: { keepalive?: boolean }): Promise<void> {
  const workspace = replicaWorkspace()
  const key = keyNow(workspace, typedOn)
  const issue = view().issues[key]
  if (!issue || issue[field] === to) return
  const local = localEvent(me(), KIND.issueUpdated, key, delta(issue, { [field]: to }))
  let why: unknown
  const ok = await commit([local], () => api.updateIssue(keyNow(workspace, key), { [field]: to }, opts), (e) => (why = e), { now: opts?.keepalive })
  if (!ok) throw saveFailure(why)
}

export const setStatus = (key: string, status: Status) => updateIssue(key, { status })

export function toggleLabel(key: string, label: string) {
  const issue = view().issues[key]
  if (!issue) return
  return updateIssue(key, issue.labels.includes(label) ? { remove_labels: [label] } : { add_labels: [label] })
}

/**
 * A later write of an action whose workspace was left: it goes there, and nothing shows but a failure. The replica on
 * screen is another one, where the same key is another issue.
 */
export const patchLeft = (act: Action, key: string, p: IssuePatch) => commit([], () => api.updateIssue(key, p), false, { names: [key], act })

/** A label must exist before an issue can carry it. */
export async function createLabelAndAdd(key: string, name: string) {
  const act = startAction()
  try {
    await api.createLabel(name)
  } catch (e) {
    // Created by someone else a moment ago: fine, use it.
    if (!(e instanceof ApiError && e.status === 409)) {
      showToast(e instanceof Error ? e.message : 'Could not create the label', 'x')
      return
    }
  }
  const add = { add_labels: [name] }
  return act.left() ? patchLeft(act, key, add) : updateIssue(key, add)
}

let localComment = 0

/**
 * `attachments`: ids of files already uploaded to this issue, which the comment takes along. `reply`: the comment it answers,
 * and its author. `sendKey`: the same one with the same content posts one comment, however often it is sent.
 */
export async function addComment(key: string, body: string, attachments: string[] = [], reply?: { id: string; author: string }, sendKey?: string, failed?: (error: unknown) => void) {
  const id = `local-${++localComment}`
  const answers = reply ? { reply_to: reply.id, reply_to_author: reply.author } : {}
  let error: unknown
  const ok = await commit(
    [localEvent(me(), KIND.commentCreated, key, { id, body, mentions: [], attachments, local: true, ...answers })],
    () =>
      api.comment(key, body, attachments, reply?.id, sendKey).catch((e: unknown) => {
        error = e
        throw e
      }),
    !!failed,
  )
  if (!ok) failed?.(error)
  return ok
}

export async function togglePause(key: string) {
  const issue = view().issues[key]
  if (!issue) return
  const paused = !!issue.paused_by
  const ok = await commit([localEvent(me(), paused ? KIND.issueResumed : KIND.issuePaused, key, {})], () =>
    paused ? api.resume(key) : api.pause(key),
  )
  if (ok) showToast(`${key} ${paused ? 'resumed' : 'paused'}`, paused ? 'play' : 'pause')
}

/** A human hands the issue back: the claim leaves at once, the server confirms it. */
export async function releaseClaim(key: string) {
  if (!view().issues[key]?.claim) return
  const ok = await commit([localEvent(me(), KIND.issueReleased, key, { reason: 'released' })], () => api.releaseClaim(key))
  if (ok) showToast(`${key} released`)
}

/**
 * How long the Undo of a delete or an answer is offered. The server holds an answer a second longer
 * (`HOLD_MS` in `src/apply/queue.rs`), so an Undo sent at the last instant still finds it held; the
 * Android app offers the same window. `tests/queue_api.rs` checks the three agree.
 */
export const UNDO_WINDOW_MS = 5000

/** Names the message of an answer: it goes when the answer is taken back by any way. */
export const answerToast = (requestId: string) => `answer:${requestId}`

/** A write that went out at once, and its Undo: the inverse write, sent once the first is in. */
export type Undoable = { sent: Promise<boolean>; undo: () => Promise<boolean> }

export function undoable(sent: Promise<boolean>, inverse: (sent: Promise<boolean>) => Promise<boolean>): Undoable {
  let undone: Promise<boolean> | null = null
  return { sent, undo: () => (undone ??= inverse(sent)) }
}

/**
 * When the server is asked what became of a held answer the log has not brought: well after it was due there. It counts
 * from when the hold was taken, because the clock of this device may be wrong.
 */
const ASK_HELD_AFTER_MS = UNDO_WINDOW_MS + 5_000

/** How often the server must say `pending` before a held answer counts as taken back: a busy server may be late with it once. */
const PENDING_READS = 2

/**
 * An answer on its way, by request: whether the server took the hold, and how to let its local copy go.
 * Both the receipt's Undo and the ordinary Reopen take it back through it.
 */
type HeldAnswer = { accepted: Promise<boolean>; release: () => void }
const heldAnswers = new Map<string, HeldAnswer>()

/** `taken`: the server has the answer. `failed`: it does not, and the caller says so itself. */
export type AnswerHooks = { taken: () => void; failed: (error: unknown) => void }

/**
 * The request leaves the pending list and the answer goes out at once, held: the server
 * writes it to the log a few seconds later. Undo before that drops it on the server and
 * nothing reaches the log; after that it is the usual reopen. The local copy stays until
 * the log has the answer, or until Undo has taken it back.
 */
export function answerRequest(id: string, body: AnswerDraft, hooks?: AnswerHooks): Undoable | null {
  const r = view().requests[id]
  if (!r) return null
  let released = false
  const delivered: Delivered = (_, told, seen) =>
    released || told.requests[id]?.state !== 'pending' || seen.some((e) => e.kind === KIND.requestAnswered && e.payload.id === id)
  let error: unknown
  const send = async () => {
    const { events } = await api.answer(id, body, { hold: true })
    hooks?.taken()
    return { events, delivered, unwritten: true }
  }
  const accepted = commit([localEvent(me(), KIND.requestAnswered, r.issue_key, { id, ...body })], send, hooks && ((e) => (error = e)))
  const forget = () => heldAnswers.get(id) === answer && heldAnswers.delete(id)
  const release = () => {
    released = true
    forget()
    answerTakenBack(id)
    resettle()
  }
  const answer: HeldAnswer = { accepted, release }
  heldAnswers.set(id, answer)
  answerHeld(id)
  void accepted.then((ok) => {
    if (!ok) return release(), hooks?.failed(error)
    // Taken back elsewhere: the answer is no longer on screen, and its message has nothing to undo.
    const lost = () => (dismissKey(answerToast(id)), release())
    void askHeld(id, r.issue_key, delivered, lost).then(forget)
  })
  return undoable(accepted, () => takeBack(id, r.issue_key, answer))
}

/** A held answer taken back on another device never reaches the log: past its time, the server says whether it stands. */
async function askHeld(id: string, issueKey: string, delivered: Delivered, release: () => void) {
  const waits = () => useReplica.getState().overlays.some((o) => o.delivered === delivered)
  let pending = 0
  for (;;) {
    await new Promise((resolve) => setTimeout(resolve, ASK_HELD_AFTER_MS))
    if (!waits()) return
    try {
      const { requests } = await api.issue(issueKey)
      if (requests.find((q) => q.id === id)?.state !== 'pending' || !waits()) return
      if (++pending === PENDING_READS) return release()
    } catch (e) {
      if (e instanceof ApiError && e.status === 404) return release()
    }
  }
}

/**
 * Takes a held answer back once the server has it. When the reopen is in, the answer's local copy goes
 * first and the reopen's after it, so the request never shows answered again on its way to pending.
 */
function takeBack(id: string, issueKey: string, answer: HeldAnswer): Promise<boolean> {
  dismissKey(answerToast(id))
  return commitAfter(answer.accepted, [localEvent(me(), KIND.requestReopened, issueKey, { id })], async () => {
    const written = await api.reopenRequest(id)
    answer.release()
    return written
  })
}

/**
 * Takes an answer back: the request is pending again. One still on its way goes like its Undo; one
 * already in the log is reopened, which the server allows for a while.
 */
export function reopenRequest(id: string): Promise<boolean> {
  const r = view().requests[id]
  if (!r) return Promise.resolve(false)
  const held = heldAnswers.get(id)
  if (held) return takeBack(id, r.issue_key, held)
  dismissKey(answerToast(id))
  return commit([localEvent(me(), KIND.requestReopened, r.issue_key, { id })], () => api.reopenRequest(id))
}

/** How long a page waits for the log to bring the thing it is about to open. */
const OPEN_WAIT_MS = 8_000

/** Resolves when what the server told, by the stream or an answer, shows `landed` (or after a while). */
export function untilConfirmed(landed: (r: Replica) => boolean) {
  return new Promise<void>((resolve) => {
    const done = () => (unsubscribe(), clearTimeout(timer), resolve())
    const unsubscribe = useReplica.subscribe((s) => !landed(told(s)) || done())
    const timer = setTimeout(done, OPEN_WAIT_MS)
    if (landed(told(useReplica.getState()))) done()
  })
}

/**
 * A DELETE answers 204 with no events: the local removal (`kind`, of `id`) stays until the log
 * has brought the delete. One someone made first meets the goal.
 */
export function deleting(kind: string, id: string, request: () => Promise<Written | void>) {
  return async (): Promise<Answer> => {
    try {
      const { events = [] } = (await request()) ?? {}
      return { events, delivered: deletedBy(me(), kind, id) }
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 404)) throw e
      return { events: [], delivered: alreadyGone(kind, id) }
    }
  }
}

/** What the replica holds of an issue, in the shape `issue.restored` carries it. */
function sliceOf(r: Replica, key: string): IssueSlice {
  return {
    issue: r.issues[key]!,
    requests: Object.values(r.requests).filter((x) => x.issue_key === key),
    links: r.links.filter((l) => l.from === key || l.to === key),
    mentions: r.mentions.filter((m) => m.from === key || m.to === key),
  }
}

/** The issue leaves every list and the DELETE goes out at once. Undo restores it. */
export function deleteIssue(key: string): Undoable | null {
  const issue = view().issues[key]
  if (!issue) return null
  const was = sliceOf(view(), key)
  const payload = { key, title: issue.title, project_id: issue.project_id }
  const sent = commit(
    [localEvent(me(), KIND.issueDeleted, key, payload)],
    deleting(KIND.issueDeleted, key, () => api.deleteIssue(key)),
  )
  return undoable(sent, (sent) => commitAfter(sent, [localEvent(me(), KIND.issueRestored, key, was)], () => api.restoreIssue(key)))
}

/** Take a member out of the workspace on screen. What was theirs in it is unassigned; what they wrote stays. */
export async function removeMember(id: string): Promise<boolean> {
  const m = view().members[id]
  if (!m) return false
  const ok = await commit([localEvent(me(), KIND.workspaceMemberRemoved, null, { member: id })], () => api.removeFromWorkspace(currentWorkspace(), id))
  if (ok) showToast(`${m.short} removed`, 'user-round')
  return ok
}

/** The text the person sees for a write the server refused, kept for the control that asked. */
const reasonOf = (e: unknown) => (e instanceof Error ? e.message : 'Could not save the picture')

/**
 * Set the signed-in person's picture (`null` removes it): shown at once, sent at
 * once. Answers `null`, or the reason it was refused, for the control to show.
 */
export async function setPicture(to: string | null): Promise<string | null> {
  const id = me()
  if ((view().members[id]?.avatar_image ?? null) === to) return null
  let refusal: string | null = null
  const ok = await commit(
    [localEvent(id, KIND.memberUpdated, null, { id, avatar_image: { to: to ?? '' } })],
    async () => {
      try {
        return await api.updateMember(id, { avatar_image: to })
      } catch (e) {
        refusal = reasonOf(e)
        throw e
      }
    },
    true,
  )
  return ok ? null : (refusal ?? 'Could not save the picture')
}

/** Remove the picture at once, and offer to put it back: the inverse is a real write that sends the old image again. */
export async function removePicture(): Promise<string | null> {
  const before = view().members[me()]?.avatar_image ?? null
  const refusal = await setPicture(null)
  if (!refusal && before) showToast('Picture removed', 'user-round', () => void setPicture(before))
  return refusal
}

/**
 * A drop on the board or the list: one `move` call for status and place, and a
 * PATCH when the lane also changes the epic or the assignee. Shown at once.
 */
export async function moveIssue(key: string, drop: Drop, note?: string): Promise<boolean> {
  const issue = view().issues[key]
  const plan = issue && planMove(view(), key, drop)
  if (!issue || !plan) return false
  if (refusedAsOwned(issue, plan.move?.status)) return false
  if (plan.move?.status && statusGate.current?.(key, plan.move.status)) return false
  if (note === undefined && entersWaiting(issue, plan.move?.status)) return askForNote(key, (n) => moveIssue(key, drop, n))
  const local = []
  const changes = delta(issue, { ...plan.patch, ...(plan.move?.status ? { status: plan.move.status } : {}) })
  if (Object.keys(changes).length) local.push(localEvent(me(), KIND.issueUpdated, key, changes))
  if (plan.move && plan.rank !== null) local.push(localEvent(me(), KIND.issueRanked, key, { rank: plan.rank }))
  const place = placeOf(view(), issue)
  const { move, patch } = plan
  const send = () => (move ? moveThen(key, note === undefined ? move : { ...move, note }, patch) : api.updateIssue(key, patch!))
  const ok = await commit(local, send, false, { names: [plan.move?.before, plan.move?.after] })
  // One message for one drop: the one with the Undo.
  if (ok && note !== undefined) return offerBack(key, place, laneOf(issue, patch)), true
  if (ok) sayAssigned(plan.patch?.assignee_id)
  return ok
}

/** Labels are made on the server before anything names them. Throws what the server refused. */
export async function ensureLabels(names: string[], act: Action) {
  for (const name of names) {
    // After a switch the labels on screen are another workspace's: ask the server, which refuses one it has.
    if (!act.left() && view().labels.includes(name)) continue
    await act.send(() => api.createLabel(name)).catch((e) => {
      // Created by someone else a moment ago: fine, use it.
      if (!(e instanceof ApiError && e.status === 409)) throw e
    })
  }
}

/** A new thing that did not get there. A dialog left with its workspace no longer holds what was typed. */
export const notCreated = (what: string, e: unknown, act: Action) =>
  `Could not create ${what}${isUnreachable(e) ? `. ${OFFLINE_CLAUSE}` : ''}${act.left() ? '' : '. Your text is still here'}`

/**
 * Create an issue. Resolves to its key once the server has made it, or `null` after a toast. No toast of a refusal
 * when `onRefused` says it told the person why.
 */
export async function createIssue(input: NewIssue, act: Action = startAction(), onRefused?: () => Promise<boolean>, key?: string): Promise<string | null> {
  const standing = standingHandler()
  if (standing?.ownsProject(input.project_id)) return standing.createIssue(input)
  // From now, not from when the request goes out: it may wait for its turn.
  const refusedFiles = nameFiles(input.files ?? [])
  try {
    await ensureLabels(input.labels ?? [], act)
    const { issue, events } = await act.send(() => api.createIssue(input, key))
    receiveAnswer(events)
    return issue.key
  } catch (e) {
    // A refusal says why. Anything else did not get there.
    const refused = e instanceof ApiError && e.status >= 400 && e.status < 500
    if (refused) refusedFiles()
    if (refused && (await onRefused?.())) return null
    showToast(refused ? e.message : notCreated('the issue', e, act), 'x')
    return null
  }
}

/** Create a project. Resolves to its id once the server has made it, or `null` after a toast. */
export async function createProject(name: string, key: string): Promise<string | null> {
  try {
    const { project, events } = await api.createProject({ name, key })
    receiveAnswer(events)
    return project.id
  } catch (e) {
    showToast(e instanceof Error ? e.message : 'Could not create the project', 'x')
    return null
  }
}

export async function renameProject(id: string, name: string): Promise<boolean> {
  const project = view().projects[id]
  const next = name.trim()
  if (!project || !next || next === project.name) return !!project
  return commit([localEvent(me(), KIND.projectUpdated, null, { id, name: { from: project.name, to: next } })], () =>
    api.renameProject(id, next),
  )
}

/** Change a shared project's icon (a name of `PROJECT_ICONS`; empty puts the default back). */
export async function setProjectIcon(id: string, icon: string): Promise<boolean> {
  const project = view().projects[id]
  if (!project) return false
  const from = project.icon ?? ''
  if (icon === from) return true
  return commit([localEvent(me(), KIND.projectUpdated, null, { id, icon: { from, to: icon } })], () =>
    api.setProjectIcon(id, icon),
  )
}

/**
 * One pick in the Allowed agents picker goes out at once, with a toast that says what an agent taken out lost and
 * offers Undo. Undo sends the inverse write: it lets the agent back in, and leaves unassigned what was unassigned.
 */
export function pickAllowedAgent(projectId: string, pick: string): Undoable | null {
  const r = view()
  const project = r.projects[projectId]
  if (!project) return null
  const plan = planAgentPick(r, project, pick)
  const access = (agent_access: AgentAccess, agents: string[]) =>
    localEvent(me(), KIND.projectAgentAccess, null, { id: projectId, key: project.key, access: agent_access, agents })
  // What the server takes from an agent let out shows at once too; the log brings the rest.
  const lostWork = plan.lost.flatMap((agent) => {
    const work = lostWorkOf(r, projectId, agent.id)
    return [
      ...work.unassigned.map((key) => localEvent(me(), KIND.issueUpdated, key, { assignee: { from: agent.id, to: null } })),
      ...[...work.unassigned, ...work.released]
        .filter((key) => r.issues[key]?.claim?.member === agent.id)
        .map((key) => localEvent(me(), KIND.issueReleased, key, { member: agent.id, reason: 'released' })),
      ...work.withdrawn.map((q) => localEvent(me(), KIND.requestResolved, q.issue_key, { id: q.id, outcome: 'withdrawn', reason: ASKER_GONE })),
    ]
  })
  const sent = commit([access(plan.access, plan.agents), ...lostWork], () => api.updateProjectAgents(projectId, plan.body))
  const before = access(agentAccess(project), project.agents ?? [])
  const handle = undoable(sent, (sent) => commitAfter(sent, [before], () => api.updateProjectAgents(projectId, plan.undo)))
  showUndo(agentPickMessage(r, project, plan), 'plug', handle)
  return handle
}

/** Make an epic. Resolves to its id once the server has made it, or `null` after a toast. */
export async function createEpic(projectId: string, name: string, description = '', key?: string): Promise<string | null> {
  const standing = standingHandler()
  if (standing?.ownsProject(projectId)) return standing.createEpic(projectId, name.trim(), description.trim())
  try {
    const { epic, events } = await api.createEpic(projectId, { name: name.trim(), description: description.trim() }, key)
    receiveAnswer(events)
    return epic.id
  } catch (e) {
    showToast(e instanceof Error ? e.message : 'Could not create the epic', 'x')
    return null
  }
}

/** Rename and describe send only what changed. */
async function changeEpic(id: string, field: 'name' | 'description', to: string): Promise<boolean> {
  const epic = view().epics[id]
  const next = to.trim()
  if (!epic || next === epic[field] || (field === 'name' && !next)) return !!epic
  return commit([localEvent(me(), KIND.epicUpdated, null, { id, [field]: { from: epic[field], to: next } })], () =>
    api.updateEpic(id, { [field]: next }),
  )
}

export const renameEpic = (id: string, name: string) => changeEpic(id, 'name', name)
export const describeEpic = (id: string, description: string) => changeEpic(id, 'description', description)

/**
 * The epic leaves the lists and pickers (or comes back to them) and the write
 * goes out at once, never after the toast. Undo sends the opposite write.
 */
export function setEpicArchived(id: string, archived: boolean): Undoable | null {
  const epic = view().epics[id]
  if (!epic || !!epic.archived === archived) return null
  const set = (to: boolean) => localEvent(me(), KIND.epicUpdated, null, { id, archived: to })
  const sent = commit([set(archived)], () => api.updateEpic(id, { archived }))
  return undoable(sent, (sent) => commitAfter(sent, [set(!archived)], () => api.updateEpic(id, { archived: !archived })))
}

/**
 * The epic leaves the sidebar and its issues lose it, as the server will log
 * it, and the DELETE goes out at once. Undo restores it with its issues.
 */
export function deleteEpic(id: string): Undoable | null {
  const epic = view().epics[id]
  if (!epic) return null
  const members = Object.values(view().issues).filter((i) => i.epic_id === id)
  const setEpic = (from: string | null, to: string | null) =>
    members.map((i) => localEvent(me(), KIND.issueUpdated, i.key, { epic: { from, to } }))
  const sent = commit(
    [...setEpic(id, null), localEvent(me(), KIND.epicDeleted, null, { id, project_id: epic.project_id, name: epic.name, issues: members.length })],
    deleting(KIND.epicDeleted, id, () => api.deleteEpic(id)),
  )
  const back = [localEvent(me(), KIND.epicRestored, null, epic), ...setEpic(null, id)]
  return undoable(sent, (sent) => commitAfter(sent, back, () => api.restoreEpic(id)))
}

/** The project leaves the sidebar and the DELETE goes out at once. Undo restores it with its epics, views and issues. */
export function deleteProject(id: string): Undoable | null {
  const project = view().projects[id]
  if (!project) return null
  const issues = projectIssues(view(), id)
  const contents = {
    id,
    project,
    epics: Object.values(view().epics).filter((e) => e.project_id === id),
    views: projectViews(view(), id),
    issues: issues.map((i) => sliceOf(view(), i.key)),
  }
  const local = localEvent(me(), KIND.projectDeleted, null, { id, key: project.key, name: project.name, issues: issues.length })
  const sent = commit([local], deleting(KIND.projectDeleted, id, () => api.deleteProject(id)))
  return undoable(sent, (sent) => commitAfter(sent, [localEvent(me(), KIND.projectRestored, null, contents)], () => api.restoreProject(id)))
}
