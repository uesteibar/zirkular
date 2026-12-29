import { useCallback, useEffect, useRef, useState } from 'react'
import type { AgentRequest, AnswerDraft, BlockValue } from '../../replica/types'
import { keyGuard } from '../keyGuard'
import { useUploads, type Uploading } from '../../replica/fileActions'
import { fileMarkdown } from '../../replica/files'
import { BLOCK_GAP, type FieldPictures, type Focusable } from './answerField'
import { answerBlocks, approvalOf, keyTarget, ordered, sendsOnPick, type Keyed } from './blocks'
import { blockers, changeDraft, payloadOf, recalledDraft, rememberDraft, showsDraft, useUnsentAnswers, type Draft } from './draft'
import { uploadingTo, uploadPicture, uploadsOf } from './pictures'

export type Flow = {
  r: AgentRequest
  draft: Draft
  set: (id: string, v: BlockValue | undefined) => void
  setWords: (words: string) => void
  /** The pictures of the field of this block, or of the own words. */
  pictures: (block?: string) => FieldPictures
  /** Pictures on their way up: nothing is sent meanwhile. */
  uploads: Uploading[]
  /** The answer has a Send of its own: a lone choice goes on its pick, unless words replace it. */
  showsSend: boolean
  /** Ids of the blocks still missing a value. */
  missing: string[]
  send: (override?: Record<string, BlockValue>) => void
  /** Approve or reject the approval or draft, with the own words as its note. */
  decide: (approved: boolean) => void
  /** The block the keys 1–9 write into right now: the one in front of you. */
  keyed: Keyed | undefined
  /** The human is on this block: the focus, the mouse over it, a click inside it. The keys follow it. */
  touch: (id: string) => void
  /** Picks option n (0-based, recommended first) of the block the keys write into: toggles a multi, sends a lone choice. */
  pick: (n: number) => void
  /** Picks option n of this block, which then is the block the keys write into: what a click inside a control does. */
  pickIn: (b: Keyed, n: number) => void
  /** The own words' field, once it is open. */
  wordsRef: React.RefObject<Focusable | null>
  openWords: () => void
  wordsOpen: boolean
  /** Set once the answer went out: the pressed control shows it for the moment the request stays. `approved` for an approval. */
  sent: { approved?: boolean; values: AnswerDraft['values'] } | null
}

/** The draft with `more` as the last block of what is written in this block, or in the own words. */
function withMore(d: Draft, more: string, block?: string): Draft {
  const add = (text: string) => [text, more].filter(Boolean).join(BLOCK_GAP)
  if (block === undefined) return { ...d, words: add(d.words) }
  const v = d.values[block]
  return { ...d, values: { ...d.values, [block]: { type: 'free_text', text: add(v?.type === 'free_text' ? v.text : '') } } }
}

/** The pictures of the draft that `take` changes. With `remember` they stay with it past the component. */
function useDraftPictures(r: AgentRequest, take: (change: (d: Draft) => Draft) => void, remember: boolean) {
  useEffect(() => {
    if (remember) return showsDraft(r.id, take)
  }, [remember, r.id, take])
  const uploads = uploadsOf(useUploads((s) => s.items), r.id)
  const pictures = (block?: string): FieldPictures => ({
    upload: (file, inline) => uploadPicture(r, file, inline),
    append: (file) => changeDraft(r, (d) => withMore(d, fileMarkdown(file), block)),
  })
  return { pictures, uploads }
}

/** The picks of a multi with option `id` put in or taken out, or null when it takes no more. */
function toggled(b: Extract<Keyed, { type: 'multi' }>, v: BlockValue | undefined, id: string): BlockValue | null {
  const ids = v?.type === 'multi' ? v.options : []
  if (ids.includes(id)) return { type: 'multi', options: ids.filter((x) => x !== id) }
  return b.max !== undefined && ids.length >= b.max ? null : { type: 'multi', options: [...ids, id] }
}

/**
 * One request's answer in the making. `deliver` sends it: with a toast, or quietly in a group.
 * With `remember`, what was typed outlives the component: a line of a bundle can fold and open again.
 */
export function useFlow(r: AgentRequest, sendTo: (r: AgentRequest, body: AnswerDraft) => void, remember = false): Flow {
  const [draft, setDraft] = useState<Draft>(() => recalledDraft(r))
  useEffect(() => {
    if (remember) rememberDraft(r.id, draft)
  }, [remember, r.id, draft])
  const { pictures, uploads } = useDraftPictures(r, setDraft, remember)
  const showsSend = !sendsOnPick(r) || !!draft.words.trim() || uploads.length > 0
  const [sent, setSent] = useState<Flow['sent']>(null)
  // It did not go, or it was taken back: the controls take input again, with the answer in them.
  const unsent = useUnsentAnswers((s) => !!s[r.id])
  const pending = r.state === 'pending'
  const takeUp = (again: boolean) => {
    if (!again) return
    setSent(null)
    setDraft(recalledDraft(r))
  }
  useEffect(() => takeUp(unsent), [unsent]) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => takeUp(pending), [pending]) // eslint-disable-line react-hooks/exhaustive-deps
  /** `from` is the draft that goes: it is kept until the log has it. Nothing goes while a picture is on its way. */
  const deliver = (req: AgentRequest, from: Draft, body: AnswerDraft, approved?: boolean) => {
    if (uploadingTo(req.id)) return
    rememberDraft(req.id, from)
    setDraft(from)
    setSent({ approved, values: body.values })
    sendTo(req, body)
  }
  const [wordsOpen, setWordsOpen] = useState(false)
  const wordsRef = useRef<Focusable | null>(null)

  const set = useCallback((id: string, v: BlockValue | undefined) => setDraft((d) => ({ ...d, values: { ...d.values, [id]: v } })), [])
  const setWords = useCallback((words: string) => setDraft((d) => ({ ...d, words })), [])
  const missing = blockers(r, draft)
  // Which block the keys write into: the one touched last, else the first still unanswered. See keyTarget.
  const [active, setActive] = useState<string | null>(null)
  const touch = useCallback((id: string) => setActive((cur) => (cur === id ? cur : id)), [])
  const keyed = keyTarget(r, active, missing)

  const send = (override?: Record<string, BlockValue>) => {
    const d = override ? { ...draft, values: { ...draft.values, ...override } } : draft
    if (blockers(r, d).length) return
    deliver(r, d, payloadOf(r, d))
  }

  const decide = (approved: boolean) => {
    if (!approvalOf(r)) return send()
    deliver(r, draft, payloadOf(r, draft, approved), approved)
  }

  const pickIn = (b: Keyed, n: number) => {
    // A pick inside a control is being on its block: the keys come with the click.
    setActive(b.id)
    setPick(b, n)
  }

  const setPick = (b: Keyed, n: number) => {
    const o = ordered(b.options)[n]
    if (!o) return
    if (b.type === 'multi') {
      const next = toggled(b, draft.values[b.id], o.id)
      if (next) set(b.id, next)
    } else if (b.type === 'choice' && !showsSend) {
      send({ [b.id]: { type: 'choice', option: o.id } })
    } else {
      set(b.id, b.type === 'variants' ? { type: 'variants', option: o.id } : { type: 'choice', option: o.id })
    }
  }

  const pick = (n: number) => {
    if (!keyed) return
    // Answering with a key is not being on the block: a lone answer lets the keys move on to the
    // question still missing one, the one in front of you next. A multi takes several picks.
    if (keyed.type === 'multi') setActive(keyed.id)
    setPick(keyed, n)
  }

  const openWords = () => {
    setWordsOpen(true)
    requestAnimationFrame(() => wordsRef.current?.focus())
  }

  return { r, draft, set, setWords, pictures, uploads, showsSend, missing, send, decide, keyed, touch, pick, pickIn, wordsRef, openWords, wordsOpen: wordsOpen || !!draft.words, sent }
}

/** Whether one picture is open larger, over the answer. The viewer of what the request shows has the answer beside it, and the keys with it. */
export const pictureOpen = () => !!document.querySelector('.rq-viewer:not(.has-dock)')

export const typing = (t: EventTarget | null) => {
  const el = t as HTMLElement | null
  return !!el && (/^(input|textarea|select)$/i.test(el.tagName) || el.isContentEditable)
}

/** The request's keys, as the hint line names them. */
export const FLOW_KEY = { words: 'w', view: 'f', approve: 'a', reject: 'x' } as const

/** A plain approval, with nothing to edit, takes A and X. */
export const takesApproveKeys = (r: AgentRequest) => answerBlocks(r)[0]?.type === 'approval'

/** What a letter or a digit does, if anything. */
function keyAction(f: Flow, k: string, onView?: () => void): (() => void) | undefined {
  if (/^[1-9]$/.test(k)) return f.keyed && (() => f.pick(Number(k) - 1))
  if (k === FLOW_KEY.words) return f.openWords
  if (k === FLOW_KEY.view) return onView
  if ((k === FLOW_KEY.approve || k === FLOW_KEY.reject) && takesApproveKeys(f.r)) return () => f.decide(k === FLOW_KEY.approve)
}

/**
 * 1–9 pick in the block in front of you, ⌘↵ sends (or approves, with the own words as the note),
 * W opens own words, F opens the viewer, A approves and X rejects a plain approval.
 * Inside a field only ⌘↵ and Esc count, and over a picture of the answer opened larger none does.
 */
export function useFlowKeys(flow: Flow, opts: { enabled?: boolean; onView?: () => void }) {
  const ref = useRef({ flow, opts })
  ref.current = { flow, opts }
  useEffect(() => {
    if (opts.enabled === false) return
    const onKey = (e: KeyboardEvent) => {
      const { flow: f, opts: o } = ref.current
      if (pictureOpen()) return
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
      const act = keyAction(f, e.key.toLowerCase(), o.onView)
      if (!act) return
      e.preventDefault()
      act()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [opts.enabled])
}
