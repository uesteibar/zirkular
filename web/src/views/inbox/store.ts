import { create } from 'zustand'
import { api } from '../../api'
import { KIND } from '../../replica/reducer'
import type { LogEvent } from '../../replica/types'
import { showToast } from '../../ui/toast'
import { applyMarks, byNewest, touchesInbox, type InboxMark, type InboxRow } from './rows'

/** Events come in bursts (a catch-up after a reconnect): one fetch covers them. */
export const INBOX_REFETCH_MS = 300

type InboxStore = {
  rows: InboxRow[]
  /** False until the first answer: the page shows nothing rather than "all caught up". */
  loaded: boolean
}

export const useInbox = create<InboxStore>(() => ({ rows: [], loaded: false }))

let member = ''
/** Bumps on every write and on start or stop: an answer to an older request must not overwrite what came after. */
let generation = 0
/** The newest `inbox.marked` this tab wrote and already has the answer to. */
let answeredSeq = 0
let refetchTimer: ReturnType<typeof setTimeout> | undefined

async function load() {
  const gen = generation
  try {
    const { rows } = await api.inbox()
    if (gen === generation) useInbox.setState({ rows: byNewest(rows), loaded: true })
  } catch {
    // The next event that touches the rows, or the next start, fetches again.
  }
}

export function startInbox(me: string) {
  stopInbox()
  member = me
  void load()
}

export function stopInbox() {
  member = ''
  generation++
  answeredSeq = 0
  clearTimeout(refetchTimer)
  useInbox.setState({ rows: [], loaded: false })
}

/** Events from the log: any that can change my rows fetches them again, once per burst. */
export function inboxEvents(events: LogEvent[]) {
  if (!member) return
  const mine = (e: LogEvent) => e.kind === KIND.inboxMarked && e.seq <= answeredSeq
  if (!events.some((e) => touchesInbox(e, member) && !mine(e))) return
  clearTimeout(refetchTimer)
  refetchTimer = setTimeout(() => void load(), INBOX_REFETCH_MS)
}

/**
 * Shows the marks at once and writes them in one request; the server's answer then replaces the rows.
 * `had` holds the rows as they were before an action, so an Undo can bring back a row it archived.
 */
export async function markInbox(marks: InboxMark[], had: InboxRow[] = []): Promise<boolean> {
  const gen = ++generation
  useInbox.setState((s) => ({ rows: applyMarks(s.rows, marks, had) }))
  try {
    const { rows, events } = await api.markInbox(marks)
    answeredSeq = Math.max(answeredSeq, ...events.map((e) => e.seq))
    if (gen === generation) useInbox.setState({ rows: byNewest(rows) })
    return true
  } catch (e) {
    showToast(e instanceof Error ? e.message : 'Could not update the Inbox', 'x')
    void load()
    return false
  }
}
