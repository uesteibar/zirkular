import { create } from 'zustand'
import type { Issue, Status } from './types'

export const WAITING: Status = 'waiting'

/** What the prompt asks, word for word: the answer is the `note` the server posts as a comment. */
export const WAITING_QUESTION = 'What are you waiting for, and from whom?'

/** Whether a change of status is a move into Waiting, the only one that carries a note. */
export const entersWaiting = (issue: Pick<Issue, 'status'>, to: Status | undefined) => to === WAITING && issue.status !== WAITING

export type WaitingAsk = { key: string; send: (note: string) => Promise<boolean> }

type AskStore = { ask: WaitingAsk | null }
export const useWaitingAsk = create<AskStore>(() => ({ ask: null }))

/** Every way into Waiting stops here first: `send` is the same move again, with the note. */
export const askWaitingNote = (ask: WaitingAsk) => useWaitingAsk.setState({ ask })
export const dismissWaitingAsk = () => useWaitingAsk.setState({ ask: null })
