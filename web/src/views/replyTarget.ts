import { create } from 'zustand'

/** The comment the box is about to answer. */
export type ReplyTarget = { issueKey: string; id: string; author: string; text: string }

type ReplyStore = {
  target: ReplyTarget | null
  /** A second choice replaces the first: a comment answers one comment. */
  reply: (target: ReplyTarget) => void
  cancel: () => void
}

export const useReply = create<ReplyStore>((set) => ({
  target: null,
  reply: (target) => set({ target }),
  cancel: () => set({ target: null }),
}))
