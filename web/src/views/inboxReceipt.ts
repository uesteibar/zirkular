import { UNDO_WINDOW_MS, type Undoable } from '../replica/actions'
import type { AgentRequest, AnswerDraft } from '../replica/types'
import { summarize } from './decision/draft'
import type { InboxEntry } from './requestGroups'

/** How long the receipt of an answer stays above the next request. */
export const RECEIPT_MS = 6000

/**
 * The entry that opens after `closedId` leaves the pending list: the one that took its place,
 * else the one before it, else none.
 */
export function nextEntryId(pending: InboxEntry[], closedId: string): string | null {
  const at = pending.findIndex((e) => e.id === closedId)
  const left = pending.filter((e) => e.id !== closedId)
  return (left[at < 0 ? 0 : at] ?? left[at - 1])?.id ?? null
}

/** An answer that closed an item, with the handle its write came back with. */
export type SentAnswer = { id: string; handle: Undoable; at: number }

/**
 * Takes back every answer that closed an item. Inside the Undo window the answer's own handle
 * undoes it; after it, the request is reopened, which the server allows for longer.
 */
export function takeBack(answers: SentAnswer[], now: number, reopen: (id: string) => Promise<boolean>): Promise<boolean[]> {
  return Promise.all(answers.map((a) => (now - a.at < UNDO_WINDOW_MS ? a.handle.undo() : reopen(a.id))))
}

/** What an answer says on the receipt: its first line. */
export const answerLine = (r: AgentRequest, a: AnswerDraft) => summarize(r, a).split('\n')[0] || 'Answered'
