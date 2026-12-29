import { useEffect, useRef } from 'react'
import { create } from 'zustand'
import { referencedFileIds } from '../../replica/files'
import type { AgentRequest, Answer, AnswerBlock, AnswerDraft, BlockValue, ChoiceOption } from '../../replica/types'
import { settledRequest, useReplica } from '../../replica/store'
import { plainLines } from '../../ui/plainText'
import { answerBlocks, approvalOf } from './blocks'
import { changeCount } from './diff'

/** What the human has set so far: one value per answer block, and their own words. */
export type Draft = { values: Record<string, BlockValue | undefined>; words: string }

const PREFIX_UNITS = new Set(['€', '$', '£'])
/** A currency goes before the number; any other unit after it. */
export const isPrefixUnit = (unit?: string) => !!unit && PREFIX_UNITS.has(unit)

export const formatValue = (v: number, unit?: string) => {
  const n = v.toLocaleString('en')
  if (!unit) return n
  return isPrefixUnit(unit) ? `${unit}${n}` : `${n} ${unit}`
}

export function initialValue(b: AnswerBlock): BlockValue | undefined {
  switch (b.type) {
    case 'number':
      return b.suggested === undefined ? undefined : { type: 'number', value: b.suggested }
    case 'range':
      return b.suggested ? { type: 'range', min: b.suggested[0], max: b.suggested[1] } : { type: 'range', min: b.min, max: b.max }
    case 'draft':
      return { type: 'draft', approved: true, text: b.text }
    default:
      return undefined
  }
}

export function initialDraft(r: AgentRequest): Draft {
  return { values: Object.fromEntries(answerBlocks(r).map((b) => [b.id, initialValue(b)])), words: '' }
}

const remembered = new Map<string, Draft>()
/**
 * The requests whose last answer did not reach the server: their flow takes the draft up again.
 * `back`: the reader is taken back to the request. `stay`: they are busy with something else.
 */
export const useUnsentAnswers = create<Record<string, 'back' | 'stay'>>(() => ({}))

export const answerSending = (id: string) => useUnsentAnswers.setState(({ [id]: _, ...rest }) => rest, true)
export const answerUnsent = (id: string, to: 'back' | 'stay') => useUnsentAnswers.setState({ [id]: to })

/** Calls `open` when an answer of one of `ids` fails and the reader is to be taken back to it. */
export function useBackToUnsent(ids: string[], open: (id: string) => void) {
  const unsent = useUnsentAnswers()
  const seen = useRef(unsent)
  useEffect(() => {
    const id = ids.find((x) => unsent[x] === 'back' && seen.current[x] !== 'back')
    seen.current = unsent
    if (id) open(id)
  }, [unsent]) // eslint-disable-line react-hooks/exhaustive-deps
}

/** The line to open first: one whose answer did not go, among those still waiting. */
export const unsentOf = (rs: AgentRequest[]) => rs.find((r) => r.state === 'pending' && useUnsentAnswers.getState()[r.id])?.id

/** Sign out: nothing typed stays on the device's memory. */
export function forgetDrafts() {
  remembered.clear()
  useUnsentAnswers.setState({}, true)
}

/** Keeps a draft past the screen that holds it: a line that folds, or a request that moves into a bundle. */
export const rememberDraft = (id: string, d: Draft) => void remembered.set(id, d)
/** What was remembered for the request, else its starting draft. */
export const recalledDraft = (r: AgentRequest): Draft => remembered.get(r.id) ?? initialDraft(r)

type Change = (d: Draft) => Draft
/** The drafts on screen, by request: each takes in what changes from outside it. */
const shown = new Map<string, (change: Change) => void>()

export function showsDraft(id: string, take: (change: Change) => void): () => void {
  shown.set(id, take)
  return () => {
    if (shown.get(id) === take) shown.delete(id)
  }
}

/** Changes the draft of a request, on screen or not: a picture can arrive after its request was left. */
export function changeDraft(r: AgentRequest, change: Change) {
  const take = shown.get(r.id)
  if (take) take(change)
  else rememberDraft(r.id, change(recalledDraft(r)))
}

/**
 * A draft outlives its send, for the Undo. It goes once the server says its request no longer waits, however it was
 * closed, and no write of this page on it is under way: an Undo on its way still finds it.
 */
export function forgetSettledDrafts() {
  const s = useReplica.getState()
  if (!s.caughtUp) return
  for (const id of remembered.keys()) {
    const r = settledRequest(s, id)
    if (r && r.state !== 'pending') remembered.delete(id)
  }
}

/**
 * The blocks still missing a value before Send can go. An approval or a draft is never listed:
 * its buttons are the send. Own words answer everything.
 */
export function blockers(r: AgentRequest, d: Draft): string[] {
  if (d.words.trim()) return []
  return answerBlocks(r)
    .filter((b) => {
      const v = d.values[b.id]
      switch (b.type) {
        case 'multi':
          return (v?.type === 'multi' ? v.options.length : 0) < (b.min ?? 1)
        case 'free_text':
          return !b.optional && !(v?.type === 'free_text' && v.text.trim())
        case 'choice':
        case 'variants':
        case 'number':
        case 'range':
          return !v
        default:
          return false
      }
    })
    .map((b) => b.id)
}

const labelOf = (options: ChoiceOption[], id: string) => options.find((o) => o.id === id)?.label ?? id
const noteOf = (words: string) => words.trim() || undefined

/** One value as the server records it: labels filled in, picks in listed order, text trimmed. */
function fitted(b: AnswerBlock, v: BlockValue): BlockValue {
  if (b.type === 'choice' && v.type === 'choice') return { ...v, label: labelOf(b.options, v.option) }
  if (b.type === 'variants' && v.type === 'variants') return { ...v, label: labelOf(b.options, v.option) }
  if (b.type === 'multi' && v.type === 'multi') {
    const picked = b.options.filter((o) => v.options.includes(o.id))
    return { type: 'multi', options: picked.map((o) => o.id), labels: picked.map((o) => o.label) }
  }
  if (v.type === 'free_text') return { type: 'free_text', text: v.text.trim() }
  if (b.type === 'draft' && v.type === 'draft') {
    const text = v.text ?? b.text
    return { type: 'draft', approved: v.approved, text, changed: text !== b.text, ...(v.note ? { note: v.note } : {}) }
  }
  return v
}

/**
 * The typed answer, identical over REST, MCP and the feed. Own words replace the controls,
 * except on an approval or a draft: there they are the note of `approved`.
 */
export function payloadOf(r: AgentRequest, d: Draft, approved?: boolean): AnswerDraft {
  const decision = approvalOf(r)
  if (decision) {
    const cur = d.values[decision.id]
    const yes = approved ?? (cur?.type === 'draft' ? cur.approved : true)
    const note = noteOf(d.words)
    const v: BlockValue =
      decision.type === 'approval'
        ? { type: 'approval', approved: yes, ...(note ? { note } : {}) }
        : { type: 'draft', approved: yes, text: cur?.type === 'draft' ? cur.text : decision.text, ...(note ? { note } : {}) }
    return { values: { [decision.id]: fitted(decision, v) } }
  }
  const words = d.words.trim()
  if (words) return { words }
  const values: Record<string, BlockValue> = {}
  for (const b of answerBlocks(r)) {
    const v = d.values[b.id]
    if (!v) continue
    if (b.type === 'free_text' && b.optional && v.type === 'free_text' && !v.text.trim()) continue
    values[b.id] = fitted(b, v)
  }
  return { values }
}

const plural = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`

/** One block's answer in a few words. */
export function blockSummary(b: AnswerBlock, v: BlockValue): string {
  if (v.type === 'choice' && b.type === 'choice') return v.label || labelOf(b.options, v.option)
  if (v.type === 'variants' && b.type === 'variants') return v.label || labelOf(b.options, v.option)
  if (v.type === 'multi' && b.type === 'multi') return v.options.map((id) => labelOf(b.options, id)).join(', ')
  if (v.type === 'number' && b.type === 'number') return formatValue(v.value, b.unit)
  if (v.type === 'range' && b.type === 'range') return `${formatValue(v.min, b.unit)}–${formatValue(v.max, b.unit)}`
  if (v.type === 'free_text') return v.text
  if (v.type === 'approval') return v.approved ? 'Approved' : 'Rejected'
  if (v.type === 'draft' && b.type === 'draft') {
    if (!v.approved) return 'Rejected'
    const n = changeCount(b.text, v.text ?? b.text)
    return n ? `Approved with ${plural(n, 'change')}` : 'Approved as written'
  }
  return ''
}

/** What a line says of a picture that has no name. */
const NAMELESS = 'Picture'

/** Written Markdown in plain words, for a line that shows the first of its lines or clips them. A picture is its name. */
export function plainAnswer(markdown: string): string {
  const { members, projects } = useReplica.getState().view
  const nameOf = (id: string) => members[id]?.short ?? projects[id]?.name
  return plainLines(markdown, nameOf) || (referencedFileIds(markdown).size ? NAMELESS : '')
}

/** The answer in one line, in plain words: for the inbox, the toast and the issue history. */
export function summarize(r: AgentRequest, a: AnswerDraft): string {
  if (a.words) return plainAnswer(a.words)
  return answerBlocks(r)
    .flatMap((b) => {
      const v = a.values?.[b.id]
      return v ? [v.type === 'free_text' ? plainAnswer(v.text) : blockSummary(b, v)] : []
    })
    .join(' · ')
}

/** The note an approval or a draft came with. */
export function noteOfAnswer(a: AnswerDraft): string | undefined {
  for (const v of Object.values(a.values ?? {})) if ((v.type === 'approval' || v.type === 'draft') && v.note) return v.note
  return undefined
}

/** Approved or rejected, when the answer decides an approval or a draft. */
export function verdictOf(a: AnswerDraft): boolean | undefined {
  for (const v of Object.values(a.values ?? {})) if (v.type === 'approval' || v.type === 'draft') return v.approved
  return undefined
}

/** How long the human who answered may take the answer back: the server's restore window. */
export const REOPEN_WINDOW_MS = 10 * 60 * 1000

/** Only the human who answered, within the window; never an answer the asker recorded from elsewhere. */
export const mayReopen = (a: Answer, me: string | undefined, now: number) => !a.via && a.by === me && now - a.at < REOPEN_WINDOW_MS
