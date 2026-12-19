import { useCallback, useEffect, useRef, useState } from 'react'
import type { AgentRequest, AnswerDraft, BlockValue } from '../../replica/types'
import { keyGuard } from '../keyGuard'
import { answerBlocks, approvalOf, keyedBlock, ordered, sendsOnPick } from './blocks'
import { blockers, forgetDraft, initialDraft, payloadOf, recalledDraft, rememberDraft, type Draft } from './draft'

export type Flow = {
  r: AgentRequest
  draft: Draft
  set: (id: string, v: BlockValue | undefined) => void
  setWords: (words: string) => void
  /** Ids of the blocks still missing a value. */
  missing: string[]
  send: (override?: Record<string, BlockValue>) => void
  /** Approve or reject the approval or draft, with the own words as its note. */
  decide: (approved: boolean) => void
  /** Picks option n (0-based, recommended first) of the keyed block: toggles a multi, sends a lone choice. */
  pick: (n: number) => void
  wordsRef: React.RefObject<HTMLTextAreaElement | null>
  openWords: () => void
  wordsOpen: boolean
  /** Set once the answer went out: the pressed control shows it for the moment the request stays. `approved` for an approval. */
  sent: { approved?: boolean; values: AnswerDraft['values'] } | null
}

/**
 * One request's answer in the making. `deliver` sends it: with a toast, or quietly in a group.
 * With `remember`, what was typed outlives the component: a line of a bundle can fold and open again.
 */
export function useFlow(r: AgentRequest, sendTo: (r: AgentRequest, body: AnswerDraft) => void, remember = false): Flow {
  const [draft, setDraft] = useState<Draft>(() => (remember ? recalledDraft(r) : initialDraft(r)))
  useEffect(() => {
    if (remember) rememberDraft(r.id, draft)
  }, [remember, r.id, draft])
  const [sent, setSent] = useState<Flow['sent']>(null)
  const deliver = (req: AgentRequest, body: AnswerDraft, approved?: boolean) => {
    forgetDraft(req.id)
    setSent({ approved, values: body.values })
    sendTo(req, body)
  }
  const [wordsOpen, setWordsOpen] = useState(false)
  const wordsRef = useRef<HTMLTextAreaElement | null>(null)

  const set = useCallback((id: string, v: BlockValue | undefined) => setDraft((d) => ({ ...d, values: { ...d.values, [id]: v } })), [])
  const setWords = useCallback((words: string) => setDraft((d) => ({ ...d, words })), [])
  const missing = blockers(r, draft)

  const send = (override?: Record<string, BlockValue>) => {
    const d = override ? { ...draft, values: { ...draft.values, ...override } } : draft
    if (blockers(r, d).length) return
    deliver(r, payloadOf(r, d))
  }

  const decide = (approved: boolean) => {
    if (!approvalOf(r)) return send()
    deliver(r, payloadOf(r, draft, approved), approved)
  }

  const pick = (n: number) => {
    const b = keyedBlock(r)
    const o = b && ordered(b.options)[n]
    if (!b || !o) return
    if (b.type === 'multi') {
      const cur = draft.values[b.id]
      const ids = cur?.type === 'multi' ? cur.options : []
      if (!ids.includes(o.id) && b.max !== undefined && ids.length >= b.max) return
      set(b.id, { type: 'multi', options: ids.includes(o.id) ? ids.filter((x) => x !== o.id) : [...ids, o.id] })
    } else if (b.type === 'choice' && sendsOnPick(r) && !draft.words.trim()) {
      send({ [b.id]: { type: 'choice', option: o.id } })
    } else {
      set(b.id, b.type === 'variants' ? { type: 'variants', option: o.id } : { type: 'choice', option: o.id })
    }
  }

  const openWords = () => {
    setWordsOpen(true)
    requestAnimationFrame(() => wordsRef.current?.focus())
  }

  return { r, draft, set, setWords, missing, send, decide, pick, wordsRef, openWords, wordsOpen: wordsOpen || !!draft.words, sent }
}

export const typing = (t: EventTarget | null) => {
  const el = t as HTMLElement | null
  return !!el && (/^(input|textarea|select)$/i.test(el.tagName) || el.isContentEditable)
}

/** The request's keys, as the hint line names them. */
export const FLOW_KEY = { words: 'w', view: 'f', approve: 'a', reject: 'x' } as const

/** A plain approval, with nothing to edit, takes A and X. */
export const takesApproveKeys = (r: AgentRequest) => answerBlocks(r)[0]?.type === 'approval'

/**
 * 1–9 pick, ⌘↵ sends (or approves, with the own words as the note), W opens own words,
 * F opens the viewer, A approves and X rejects a plain approval. Inside a field only ⌘↵ and Esc count.
 */
export function useFlowKeys(flow: Flow, opts: { enabled?: boolean; onView?: () => void }) {
  const ref = useRef({ flow, opts })
  ref.current = { flow, opts }
  useEffect(() => {
    if (opts.enabled === false) return
    const onKey = (e: KeyboardEvent) => {
      const { flow: f, opts: o } = ref.current
      if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
        if (e.repeat) return
        e.preventDefault()
        if (approvalOf(f.r)) f.decide(true)
        else f.send()
        return
      }
      if (e.key === 'Escape' && typing(e.target)) {
        ;(e.target as HTMLElement).blur()
        return
      }
      if (e.metaKey || e.ctrlKey || e.altKey || typing(e.target)) return
      // A held key, or a second press right after focus moved on its own, must not answer the next question.
      if (keyGuard.blocked(Date.now(), e.repeat)) return
      const k = e.key.toLowerCase()
      if (/^[1-9]$/.test(k) && keyedBlock(f.r)) {
        e.preventDefault()
        f.pick(Number(k) - 1)
      } else if (k === FLOW_KEY.words) {
        e.preventDefault()
        f.openWords()
      } else if (k === FLOW_KEY.view && o.onView) {
        e.preventDefault()
        o.onView()
      } else if ((k === FLOW_KEY.approve || k === FLOW_KEY.reject) && takesApproveKeys(f.r)) {
        e.preventDefault()
        f.decide(k === FLOW_KEY.approve)
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [opts.enabled])
}
