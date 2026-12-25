import { api, isUnreachable, type NewRecurrence, type RecurrencePatch, type RecurrencePreview } from '../api'
import { useSession } from '../session'
import { startAction, type Action } from '../shell/action'
import { showToast } from '../ui/toast'
import { deleting, ensureLabels, notCreated, saveFailure, undoable, untilConfirmed, type Undoable } from './actions'
import { KIND } from './reducer'
import { commit, commitAfter, localEvent, receiveAnswer, useReplica, type Quiet } from './store'
import type { LogEvent, Recurrence, RecurrenceRead, RecurrenceTemplate, Replica } from './types'

const me = () => useSession.getState().member!.id
const view = () => useReplica.getState().view

type Answer = { recurrence: RecurrenceRead; events: LogEvent[] }

/**
 * A recurrence write answers the recurrence, and its events may come only through the log: the local copy stays
 * on screen until the confirmed state shows `landed`, so nothing flickers back in between.
 */
function landing(send: () => Promise<Answer>, landed: (r: Replica) => boolean) {
  return async () => {
    const { events } = await send()
    if (events.length) receiveAnswer(events)
    else await untilConfirmed(landed)
    return { events }
  }
}

const TEMPLATE_FIELDS = ['title', 'description', 'labels', 'assignee_id', 'epic_id', 'complexity'] as const satisfies readonly (keyof RecurrenceTemplate)[]
const RULE_FIELDS = ['text', 'tz', 'starts_at', 'paused'] as const satisfies readonly (keyof RecurrencePatch & keyof Recurrence)[]

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b)

/** The `recurrence.updated` payload for a patch, `from` read off the recurrence as it shows now. */
function delta(r: Recurrence, p: RecurrencePatch, preview?: RecurrencePreview) {
  const out: Record<string, unknown> = { id: r.id }
  const put = (field: string, from: unknown, to: unknown) => to !== undefined && !same(from, to) && (out[field] = { from, to })
  for (const f of RULE_FIELDS) put(f, r[f], p[f])
  for (const f of TEMPLATE_FIELDS) put(f, r.template[f], p[f])
  if (preview && p.text !== undefined) {
    put('rule', r.rule, preview.rule)
    put('rule_kind', r.rule_kind, preview.rule_kind)
    put('sentence', r.sentence, preview.sentence)
  }
  return out
}

/** Every field of the patch reads as sent in the confirmed recurrence. */
const shows = (id: string, p: RecurrencePatch) => (r: Replica) => {
  const rec = r.recurrences[id]
  if (!rec) return false
  const fields: Record<string, unknown> = { ...rec, ...rec.template }
  return Object.entries(p).every(([k, v]) => same(fields[k], v))
}

/**
 * Shows the change at once and sends only what changed. `preview` is what the popover read of a new `text`, so its
 * sentence shows before the server answers. `quiet` leaves the failure to the caller.
 */
export async function updateRecurrence(id: string, p: RecurrencePatch, preview?: RecurrencePreview, opts?: { keepalive?: boolean; quiet?: Quiet; act?: Action }) {
  const act = opts?.act ?? startAction()
  const request = async () => {
    await ensureLabels(p.labels ?? [], act)
    return act.send(() => api.updateRecurrence(id, p, opts?.keepalive ? { keepalive: true } : undefined))
  }
  // Left before anything was sent: the replica no longer holds it, and the change is still the person's.
  if (act.left()) return commit([], request, opts?.quiet)
  const r = view().recurrences[id]
  if (!r) return false
  const payload = delta(r, p, preview)
  if (Object.keys(payload).length === 1) return true
  const local = localEvent(me(), KIND.recurrenceUpdated, null, payload)
  return commit([local], landing(request, shows(id, p)), opts?.quiet)
}

/** Save a title or description typed in place. Throws on failure: the text on screen is the person's. */
export async function saveRecurrenceText(id: string, field: 'title' | 'description', to: string, opts?: { keepalive?: boolean }) {
  let why: unknown
  const ok = await updateRecurrence(id, { [field]: to }, undefined, { keepalive: opts?.keepalive, quiet: (e) => (why = e) })
  if (!ok) throw saveFailure(why)
}

export const setRecurrencePaused = (id: string, paused: boolean) => updateRecurrence(id, { paused })

/** It leaves every list and Daily at once and the DELETE goes out. Undo restores it, once per delete. */
export function deleteRecurrence(id: string): Undoable | null {
  const r = view().recurrences[id]
  if (!r) return null
  const sent = commit([localEvent(me(), KIND.recurrenceDeleted, null, r)], deleting(() => api.deleteRecurrence(id), (s) => !!s.recurrences[id]))
  return undoable(sent, (sent) =>
    commitAfter(sent, [localEvent(me(), KIND.recurrenceRestored, null, r)], landing(() => api.restoreRecurrence(id), (s) => !!s.recurrences[id])),
  )
}

/**
 * Make a recurrence, or with `from_issue` make that issue its first copy. Resolves to it once the replica holds it,
 * so a page that opens on it finds it, or to `null` after a toast.
 */
export async function createRecurrence(projectId: string, body: NewRecurrence, act: Action = startAction()): Promise<RecurrenceRead | null> {
  try {
    await ensureLabels(body.labels ?? [], act)
    const answer = await act.send(() => api.createRecurrence(projectId, body))
    // The replica of another workspace will never show it: there is nothing to wait for.
    if (!act.left()) await landing(async () => answer, (s) => !!s.recurrences[answer.recurrence.id])()
    return answer.recurrence
  } catch (e) {
    // From an issue nothing was typed, so there is no text to speak of.
    const typed = isUnreachable(e) && !body.from_issue
    showToast(typed ? notCreated('the recurring issue', e, act) : e instanceof Error ? e.message : 'Could not make it repeat', 'x')
    return null
  }
}
