import { useEffect, useRef, useState, type ReactNode } from 'react'
import { answerRequest, type AnswerInput, type Undoable } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { AgentRequest, Answer, AnswerKind } from '../replica/types'
import { Icon } from '../ui/icons'
import { Rich } from '../ui/rich'
import { Mention, NameLink, AvLink, useMember } from '../ui/people'
import { abs, rel, useNow } from '../ui/time'
import { showToast } from '../ui/toast'
import { useAutoGrow } from '../ui/autogrow'
import { recommendedFirst } from './answerOptions'
import { keyGuard } from './keyGuard'

export const ASKS: Record<AgentRequest['type'], string> = {
  approval: 'asks for your approval',
  choice: 'asks you to choose',
  question: 'asks you a question',
}

export const TYPE_LABEL: Record<AgentRequest['type'], string> = {
  approval: 'Approval',
  choice: 'Choice',
  question: 'Question',
}

export const TYPE_ICON: Record<AgentRequest['type'], string> = {
  approval: 'thumbs-up',
  choice: 'list',
  question: 'message-square',
}

const confirmation = (kind: AnswerKind, agent: string) =>
  ({
    approve: `Approved. ${agent} reads it on its next sync.`,
    reject: `Rejected. ${agent} reads it on its next sync.`,
    choose: `Choice sent to ${agent}.`,
    other: `Answer sent to ${agent}.`,
    answer: `Answer sent to ${agent}.`,
  })[kind]

/** Answer a request: it leaves the pending list and goes out now. Undo takes it back. */
export function sendAnswer(r: AgentRequest, a: AnswerInput, agent: string, after?: { undone: () => void; quiet?: boolean }) {
  const pending = answerRequest(r.id, a)
  if (!pending) return null
  // A form that shows each answer folded, with its own Undo, needs no toast.
  if (after?.quiet) return pending
  showToast(confirmation(a.kind, agent), 'check', () => {
    void pending.undo()
    after?.undone()
  })
  return pending
}

/** What an answer sent from a form gives back: a way to take it back while its Undo is offered. */
export type SentHandle = Undoable

/** What an answer says, in a few words, for the line that records it. */
function answerSummary(r: AgentRequest, a: Answer): string {
  switch (a.kind) {
    case 'approve':
      return 'Approved'
    case 'reject':
      return 'Rejected'
    case 'choose':
      return a.label ?? r.options[a.index ?? 0]?.label ?? ''
    default:
      return a.text ?? ''
  }
}

/** `time` closes the first line, so a note or an answer under it never leaves the time alone on a line. */
export function AnswerText({ r, time }: { r: AgentRequest; time?: ReactNode }) {
  const a = r.answer
  const options = r.options
  if (!a) return null
  if (a.via === 'elsewhere')
    return (
      <>
        <Mention id={a.by} /> recorded <Mention id={r.to} tight />’s answer: {answerSummary(r, a)}
        {time}
        {a.where && <q className="sub">{a.where}</q>}
      </>
    )
  const who = <Mention id={r.to} />
  const note = a.note ? <q>{a.note}</q> : null
  switch (a.kind) {
    case 'approve':
      return <>{who} approved{time}{note}</>
    case 'reject':
      return <>{who} rejected{time}{note}</>
    case 'choose':
      return <>{who} chose “{options[a.index ?? 0]?.label}”{time}{note}</>
    case 'other':
      return (
        <>
          {who} answered something else{time}
          <q>{a.text}</q>
          {a.note && <q className="sub">{a.note}</q>}
        </>
      )
    default:
      return (
        <>
          {who} answered{time}
          {a.text ? <q>{a.text}</q> : note}
        </>
      )
  }
}

type Keys = { keys?: boolean; /** The form shows each answer itself: no toast. */ quiet?: boolean }

/** The three kinds of answer. `keys` turns on the inbox shortcuts. */
export function AnswerControls({
  r,
  keys,
  quiet,
  onSent,
  onUndo,
}: { r: AgentRequest; onSent?: (r: AgentRequest, handle: SentHandle | null) => void; onUndo?: (r: AgentRequest) => void } & Keys) {
  const agent = useMember(r.from)?.short ?? 'the agent'
  const [note, setNote] = useState('')
  const [other, setOther] = useState('')
  const noteRef = useRef<HTMLTextAreaElement>(null)
  const otherRef = useRef<HTMLInputElement>(null)
  const latest = useRef({ note, other })
  latest.current = { note, other }

  const send = (kind: AnswerKind, index?: number) => {
    const { note, other } = latest.current
    if (kind === 'answer' && !note.trim()) return
    if (kind === 'other' && !other.trim()) return otherRef.current?.focus()
    const a: AnswerInput = { kind }
    if (index !== undefined) a.index = index
    if (kind === 'other') a.text = other.trim()
    if (kind === 'answer') a.text = note.trim()
    if (kind === 'approve' || kind === 'reject') a.note = note.trim()
    const handle = sendAnswer(r, a, agent, { undone: () => onUndo?.(r), quiet })
    onSent?.(r, handle)
  }
  useAutoGrow(noteRef, note)
  const sendRef = useRef(send)
  sendRef.current = send

  useEffect(() => {
    if (!keys) return
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement
      if (e.metaKey || e.ctrlKey || e.altKey || /^(input|textarea|select)$/i.test(t.tagName)) return
      // A held key, or a second press right after focus moved on its own, must not answer the next question.
      if (keyGuard.blocked(Date.now(), e.repeat)) return
      const k = e.key.toLowerCase()
      if (r.type === 'approval' && /^[ar12]$/.test(k)) {
        e.preventDefault()
        sendRef.current(k === 'a' || k === '1' ? 'approve' : 'reject')
      } else if (r.type === 'choice' && /^[1-9]$/.test(k)) {
        const n = Number(k) - 1
        if (n < r.options.length) sendRef.current('choose', recommendedFirst(r.options)[n]!.index)
        else if (n === r.options.length) otherRef.current?.focus()
        else return
        e.preventDefault()
      } else if (r.type === 'question' && e.key === 'Enter') {
        e.preventDefault()
        noteRef.current?.focus()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [keys, r.type, r.options.length, r.id])

  const sendOnMeta = (kind: AnswerKind) => (e: React.KeyboardEvent) => {
    if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) {
      e.preventDefault()
      sendRef.current(kind)
    }
  }

  if (r.type === 'approval') {
    return (
      <div className="ans" data-ans={r.id}>
        <textarea
          ref={noteRef}
          className="note"
          rows={2}
          placeholder={`Note for ${agent} (optional)`}
          aria-label="Note"
          value={note}
          onChange={(e) => setNote(e.target.value)}
        />
        <div className="ans-row">
          {keys && (
            <span className="hint">
              <kbd>R</kbd> or <kbd>2</kbd> reject <kbd>A</kbd> or <kbd>1</kbd> approve
            </span>
          )}
          <button className="btn lg" onClick={() => send('reject')}>
            <Icon name="x" size="sm" />
            Reject
          </button>
          <button className="btn lg primary" onClick={() => send('approve')}>
            <Icon name="check" size="sm" />
            Approve
          </button>
        </div>
      </div>
    )
  }
  if (r.type === 'choice') {
    return (
      <div className="ans" data-ans={r.id}>
        <div className={'opts' + (keys ? ' caps' : '')} role="group" aria-label="Choose one; it sends at once">
          {recommendedFirst(r.options).map(({ option: o, index }, k) => (
            <button key={index} className="opt" onClick={() => send('choose', index)}>
              {keys && <span className="opt-n">{k + 1}</span>}
              <span className="opt-l">{o.label}</span>
              {o.recommended && <span className="rec">Recommended by {agent}</span>}
              <Icon name="corner-down-left" size="sm" className="go" />
            </button>
          ))}
          <div className="opt other">
            {keys && <span className="opt-n">{r.options.length + 1}</span>}
            <input
              ref={otherRef}
              className="other-in"
              placeholder="Something else…"
              aria-label="Something else: write your own answer"
              autoComplete="off"
              value={other}
              onChange={(e) => setOther(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') {
                  e.preventDefault()
                  send('other')
                } else if (e.key === 'Escape') e.currentTarget.blur()
              }}
            />
            <button className="btn primary other-send" disabled={!other.trim()} onClick={() => send('other')}>
              Send
            </button>
          </div>
        </div>
        {keys && (
          <div className="ans-row">
            <span className="hint">
              Press <kbd>1</kbd>–<kbd>{r.options.length}</kbd> to choose. It sends at once. <kbd>{r.options.length + 1}</kbd> writes your own.
            </span>
          </div>
        )}
      </div>
    )
  }
  return (
    <div className="ans" data-ans={r.id}>
      <textarea
        ref={noteRef}
        className="note"
        rows={4}
        placeholder={`Answer ${agent}`}
        aria-label="Answer"
        value={note}
        onChange={(e) => setNote(e.target.value)}
        onKeyDown={sendOnMeta('answer')}
      />
      <div className="ans-row">
        {keys && (
          <span className="hint">
            <kbd>⌘</kbd>
            <kbd>↵</kbd> send
          </span>
        )}
        <button className="btn lg primary" disabled={!note.trim()} onClick={() => send('answer')}>
          Send answer
        </button>
      </div>
    </div>
  )
}

export function StateChip({ r }: { r: AgentRequest }) {
  if (r.state === 'pending')
    return (
      <span className="chip dark">
        <Icon name="inbox" />
        <span>Waiting</span>
      </span>
    )
  if (r.state === 'withdrawn')
    return (
      <span className="chip soft">
        <Icon name="x" />
        <span>Withdrawn</span>
      </span>
    )
  const kind = r.answer?.kind
  if (r.answer?.via === 'elsewhere')
    return (
      <span className="chip soft">
        <Icon name="check" />
        <span>Answered elsewhere</span>
      </span>
    )
  return (
    <span className="chip soft">
      <Icon name={kind === 'reject' ? 'x' : 'check'} />
      <span>{kind === 'reject' ? 'Rejected' : kind === 'approve' ? 'Approved' : 'Answered'}</span>
    </span>
  )
}

/** A request on the activity of its issue. */
export function ReqCard({ id, me }: { id: string; me: string }) {
  useNow()
  const r = useReplica((s) => s.view.requests[id])
  if (!r) return null
  const tail: ReactNode =
    r.state === 'answered' && r.answer ? (
      <div className="req-ans">
        <div>
          <AnswerText r={r} time={<span className="t" data-tip={abs(r.answer.at)}> · {rel(r.answer.at)}</span>} />
        </div>
      </div>
    ) : r.state === 'withdrawn' && r.withdrawal ? (
      <div className="req-ans">
        <div>
          <Mention id={r.withdrawal.by} /> withdrew the request
          {r.withdrawal.reason && <q>{r.withdrawal.reason}</q>}{' '}
          <span className="t" data-tip={abs(r.withdrawal.at)}>· {rel(r.withdrawal.at)}</span>
        </div>
      </div>
    ) : r.state === 'pending' && r.to === me ? (
      <AnswerControls r={r} />
    ) : null
  return (
    <div className="block" id={`req-${r.id}`}>
      <AvLink id={r.from} />
      <div className="card req">
        <div className="card-h">
          <span className="ev-in">
            <NameLink id={r.from} /> asks <Mention id={r.to} /> <span data-tip={abs(r.created_at)}>· {rel(r.created_at)}</span>
          </span>
          <StateChip r={r} />
        </div>
        <div className="card-b">
          <div className="req-title">{r.title}</div>
          <div className="req-body">
            <Rich text={r.body} />
          </div>
        </div>
        {tail}
      </div>
    </div>
  )
}
