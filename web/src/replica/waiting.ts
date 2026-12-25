import { create } from 'zustand'
import { ApiError } from '../api'
import type { Issue, Status } from './types'

export const WAITING: Status = 'waiting'

/** What the prompt asks, word for word: the answer is the `note` the server posts as a comment. */
export const WAITING_QUESTION = 'What are you waiting for, and from whom?'

/** Whether a change of status is a move into Waiting, the only one that carries a note. */
export const entersWaiting = (issue: Pick<Issue, 'status'>, to: Status | undefined) => to === WAITING && issue.status !== WAITING

/** What the person reads when an Undo cannot put an issue back: the server's own words are for agents. */
const notBackInWaiting = (key: string) => `Could not put ${key} back in Waiting. Move it there with a note.`

/**
 * The answer to an Undo that sets a status. Back into Waiting it went without a note, which the server takes for a
 * short while from whoever moved the issue out; when it wants one after all, the failure says so for a person.
 */
export function answerToUndo<T>(key: string, to: Status | undefined, sent: Promise<T>): Promise<T> {
  if (to !== WAITING) return sent
  return sent.catch((e) => {
    throw e instanceof ApiError && e.code === 'invalid' ? new Error(notBackInWaiting(key)) : e
  })
}

/** A move names its issue by `key`. A create has none yet, only the `title` typed; `note` is what a failed one was sent with. */
export type WaitingAsk = ({ key: string } | { title: string; note?: string }) & { send: (note: string) => Promise<boolean> }

type AskStore = { ask: WaitingAsk | null }
export const useWaitingAsk = create<AskStore>(() => ({ ask: null }))

/** Every way into Waiting stops here first: `send` is the same move again, with the note. */
export const askWaitingNote = (ask: WaitingAsk) => useWaitingAsk.setState({ ask })
export const dismissWaitingAsk = () => useWaitingAsk.setState({ ask: null })
