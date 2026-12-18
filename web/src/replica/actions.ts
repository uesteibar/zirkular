import { api, ApiError, type IssuePatch } from '../api'
import { useSession } from '../session'
import { showToast } from '../ui/toast'
import { commit, commitAfter, localEvent, receiveEvents, useReplica } from './store'
import { projectIssues } from './select'
import { planMove, type Drop } from './move'
import { KIND } from './reducer'
import { lockOwner, mayMoveTo, ownedMessage } from './ownership'
import type { AnswerKind, Issue, Replica, Status } from './types'
import type { NewIssue } from '../api'

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

/** The `issue.updated` payload for a patch, with `from` read off the issue as it shows now. */
function delta(issue: Issue, p: IssuePatch) {
  const d: Record<string, { from: unknown; to: unknown }> = {}
  if (p.title !== undefined) d.title = { from: issue.title, to: p.title }
  if (p.description !== undefined) d.description = { from: issue.description, to: p.description }
  if (p.status !== undefined) d.status = { from: issue.status, to: p.status }
  if (p.assignee_id !== undefined) d.assignee = { from: issue.assignee_id, to: p.assignee_id }
  if (p.epic_id !== undefined) d.epic = { from: issue.epic_id, to: p.epic_id }
  if (p.labels !== undefined) d.labels = { from: issue.labels, to: p.labels }
  return d
}

/** A status the server would refuse as `owned` is never shown: say why and change nothing. */
function refusedAsOwned(issue: Issue, status: Status | undefined): boolean {
  if (status === undefined || mayMoveTo(view(), issue, me(), status)) return false
  showToast(ownedMessage(lockOwner(view(), issue, me())!.name), 'x')
  return true
}

export async function updateIssue(key: string, p: IssuePatch): Promise<boolean> {
  const issue = view().issues[key]
  if (!issue) return false
  if (refusedAsOwned(issue, p.status)) return false
  const d = delta(issue, p)
  // Only what really changes goes out, like the server's own no-op rule.
  for (const f of Object.keys(d)) if (JSON.stringify(d[f]!.from) === JSON.stringify(d[f]!.to)) delete d[f]
  if (!Object.keys(d).length) return true
  const ok = await commit([localEvent(me(), KIND.issueUpdated, key, d)], () => api.updateIssue(key, p))
  const to = p.assignee_id && view().members[p.assignee_id]
  if (ok && to && to.kind === 'agent') showToast(`Assigned to ${to.short}. It sees it in its next feed read.`)
  return ok
}

export const SAVE_FAILED = 'Could not save'

/**
 * Save a title or description that is typed in place. The failure is the caller's to report, and it throws:
 * the text on screen is the person's, so nothing here puts the old text back.
 */
export async function saveText(key: string, field: 'title' | 'description', to: string, opts?: { keepalive?: boolean }): Promise<void> {
  const issue = view().issues[key]
  if (!issue || issue[field] === to) return
  const local = localEvent(me(), KIND.issueUpdated, key, delta(issue, { [field]: to }))
  const ok = await commit([local], () => api.updateIssue(key, { [field]: to }, opts), true)
  if (!ok) throw new Error(SAVE_FAILED)
}

export const setStatus = (key: string, status: Status) => updateIssue(key, { status })

export function toggleLabel(key: string, label: string) {
  const issue = view().issues[key]
  if (!issue) return
  const labels = issue.labels.includes(label) ? issue.labels.filter((l) => l !== label) : [...issue.labels, label]
  return updateIssue(key, { labels })
}

/** A label must exist before an issue can carry it. */
export async function createLabelAndAdd(key: string, name: string) {
  try {
    await api.createLabel(name)
  } catch (e) {
    // Created by someone else a moment ago: fine, use it.
    if (!(e instanceof ApiError && e.status === 409)) {
      showToast(e instanceof Error ? e.message : 'Could not create the label', 'x')
      return
    }
  }
  return toggleLabel(key, name)
}

let localComment = 0

export function addComment(key: string, body: string) {
  const id = `local-${++localComment}`
  return commit(
    [localEvent(me(), KIND.commentCreated, key, { id, body, mentions: [], local: true })],
    () => api.comment(key, body),
  )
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

export type AnswerInput = { kind: AnswerKind; index?: number; text?: string; note?: string }

/** How long an answer waits for an Undo before it goes to the server. */
export const UNDO_WINDOW_MS = 5000

const waiting = new Set<{ flush: () => Promise<boolean> }>()

/** A change waiting out its Undo window: `cancel` drops it unsent, `flush` sends it now. */
function holdForUndo(pending: ReturnType<typeof commitAfter>) {
  waiting.add(pending)
  const forget = () => waiting.delete(pending)
  return {
    cancel: () => (forget(), pending.cancel()),
    flush: () => (forget(), pending.flush()),
  }
}
if (typeof window !== 'undefined') {
  // Closing the tab inside the window must not lose the answer.
  window.addEventListener('pagehide', () => waiting.forEach((w) => void w.flush()))
}

/**
 * The request leaves the pending list at once. The answer is sent after the
 * Undo window, unless `cancel` is called first.
 */
export function answerRequest(id: string, a: AnswerInput) {
  const r = view().requests[id]
  if (!r) return null
  const body: AnswerInput = { kind: a.kind }
  if (a.index !== undefined) body.index = a.index
  if (a.text) body.text = a.text
  if (a.note) body.note = a.note
  const pending = commitAfter(
    [localEvent(me(), KIND.requestAnswered, r.issue_key, { id, ...body })],
    () => api.answer(id, body, true),
    UNDO_WINDOW_MS,
  )
  return holdForUndo(pending)
}

/** How long to wait for the log to show a delete the server has accepted. */
const DELETE_SETTLE_MS = 8_000

/** Resolves when the confirmed state no longer holds the issue (or after a while). */
function untilGone(held: (r: Replica) => boolean) {
  return new Promise<void>((resolve) => {
    const done = () => (unsubscribe(), clearTimeout(timer), resolve())
    const unsubscribe = useReplica.subscribe((s) => held(s.base) || done())
    const timer = setTimeout(done, DELETE_SETTLE_MS)
    if (!held(useReplica.getState().base)) done()
  })
}

/**
 * The issue leaves every list now. The DELETE goes out after the Undo window,
 * unless `cancel` is called first. The server answers 204 with no events, so
 * the local removal stays until the log has delivered `issue.deleted`.
 */
export function deleteIssue(key: string) {
  const issue = view().issues[key]
  if (!issue) return null
  const payload = { key, title: issue.title, project_id: issue.project_id }
  const send = async () => {
    try {
      await api.deleteIssue(key)
    } catch (e) {
      // Someone deleted it first: the goal is met.
      if (!(e instanceof ApiError && e.status === 404)) throw e
    }
    await untilGone((r) => !!r.issues[key])
    return { events: [] }
  }
  return holdForUndo(commitAfter([localEvent(me(), KIND.issueDeleted, key, payload)], send, UNDO_WINDOW_MS))
}

export async function revokeMember(id: string) {
  const m = view().members[id]
  if (!m) return
  const ok = await commit([localEvent(me(), KIND.memberRevoked, null, { id })], () => api.revokeMember(id))
  if (ok) showToast(`${m.short} revoked`, 'x')
}

/**
 * A drop on the board or the list: one `move` call for status and place, and a
 * PATCH when the lane also changes the epic or the assignee. Shown at once.
 */
export async function moveIssue(key: string, drop: Drop): Promise<boolean> {
  const issue = view().issues[key]
  const plan = issue && planMove(view(), key, drop)
  if (!issue || !plan) return false
  if (refusedAsOwned(issue, plan.move?.status)) return false
  const local = []
  const changes = delta(issue, { ...plan.patch, ...(plan.move?.status ? { status: plan.move.status } : {}) })
  if (Object.keys(changes).length) local.push(localEvent(me(), KIND.issueUpdated, key, changes))
  if (plan.move && plan.rank !== null) local.push(localEvent(me(), KIND.issueRanked, key, { rank: plan.rank }))
  const send = async () => {
    const events = plan.move ? (await api.moveIssue(key, plan.move)).events : []
    if (plan.patch) events.push(...(await api.updateIssue(key, plan.patch)).events)
    return { events }
  }
  const ok = await commit(local, send)
  const to = plan.patch?.assignee_id && view().members[plan.patch.assignee_id]
  if (ok && to && to.kind === 'agent') showToast(`Assigned to ${to.short}. It sees it in its next feed read.`)
  return ok
}

/** Create an issue. Resolves to its key once the server has made it, or `null` after a toast. */
export async function createIssue(input: NewIssue): Promise<string | null> {
  try {
    for (const name of input.labels ?? []) {
      if (view().labels.includes(name)) continue
      await api.createLabel(name).catch((e) => {
        // Created by someone else a moment ago: fine, use it.
        if (!(e instanceof ApiError && e.status === 409)) throw e
      })
    }
    const { issue, events } = await api.createIssue(input)
    receiveEvents(events)
    return issue.key
  } catch (e) {
    showToast(e instanceof Error ? e.message : 'Could not create the issue', 'x')
    return null
  }
}

/** Create a project. Resolves to its id once the server has made it, or `null` after a toast. */
export async function createProject(name: string, key: string): Promise<string | null> {
  try {
    const { project, events } = await api.createProject({ name, key })
    receiveEvents(events)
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

/** Make an epic. Resolves to its id once the server has made it, or `null` after a toast. */
export async function createEpic(projectId: string, name: string, description = ''): Promise<string | null> {
  try {
    const { epic, events } = await api.createEpic(projectId, { name: name.trim(), description: description.trim() })
    receiveEvents(events)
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
 * The epic leaves the sidebar now and its issues lose it, as the server will
 * log it. The DELETE goes out after the Undo window, unless `cancel` is called
 * first. The server answers 204, so the removal stays until the log has
 * delivered `epic.deleted`.
 */
export function deleteEpic(id: string) {
  const epic = view().epics[id]
  if (!epic) return null
  const members = Object.values(view().issues).filter((i) => i.epic_id === id)
  const local = [
    ...members.map((i) => localEvent(me(), KIND.issueUpdated, i.key, { epic: { from: id, to: null } })),
    localEvent(me(), KIND.epicDeleted, null, { id, project_id: epic.project_id, name: epic.name, issues: members.length }),
  ]
  const send = async () => {
    try {
      await api.deleteEpic(id)
    } catch (e) {
      // Someone deleted it first: the goal is met.
      if (!(e instanceof ApiError && e.status === 404)) throw e
    }
    await untilGone((r) => !!r.epics[id])
    return { events: [] }
  }
  return holdForUndo(commitAfter(local, send, UNDO_WINDOW_MS))
}

/**
 * The project leaves the sidebar now. The DELETE goes out after the Undo
 * window, unless `cancel` is called first. The server answers 204 with no
 * events, so the removal stays until the log has delivered `project.deleted`.
 */
export function deleteProject(id: string) {
  const project = view().projects[id]
  if (!project) return null
  const issues = projectIssues(view(), id).length
  const send = async () => {
    try {
      await api.deleteProject(id)
    } catch (e) {
      // Someone deleted it first: the goal is met.
      if (!(e instanceof ApiError && e.status === 404)) throw e
    }
    await untilGone((r) => !!r.projects[id])
    return { events: [] }
  }
  const local = localEvent(me(), KIND.projectDeleted, null, { id, key: project.key, name: project.name, issues })
  return holdForUndo(commitAfter([local], send, UNDO_WINDOW_MS))
}
