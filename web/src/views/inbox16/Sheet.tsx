import { useEffect, useRef, useState, type RefObject } from 'react'
import type { AnswerInput } from '../../replica/actions'
import type { AgentRequest } from '../../replica/types'
import { Chevron, Icon } from '../../ui/icons'
import { useMember } from '../../ui/people'
import { Rich } from '../../ui/rich'
import { useAutoGrow } from '../../ui/autogrow'
import { recommendedFirst } from '../answerOptions'
import { keyGuard } from '../keyGuard'
import { askers } from '../requestGroups'
import { answerForKey, neighbour, nextOpenId, openOf, recommendedPicks } from './groupModel'
import { AnsweredBy, GroupBar, GroupHead, Pips, useAgentNames, useAnswers, useGroupKeys, type Group } from './shared'

type Field = HTMLInputElement | HTMLTextAreaElement

/**
 * B · Decision sheet. Every request is answered where it sits: its answers are pills under the
 * question, so the sheet reads top to bottom like a form and nothing opens or moves.
 */
export function SheetDetail({ g, onAllSent, onEdge }: { g: Group; onAllSent: () => void; onEdge: (dir: 1 | -1) => void }) {
  const rs = g.requests
  const ids = rs.map((r) => r.id)
  const { send, undo, undoable, accept } = useAnswers(rs)
  const [active, setActive] = useState<string | null>(openOf(rs)[0]?.id ?? null)
  const field = useRef<Field>(null)
  const list = useRef<HTMLDivElement>(null)
  const names = useAgentNames(askers(rs))
  const cur = rs.find((r) => r.id === active)

  useEffect(() => {
    if (!active) return
    const el = list.current?.querySelector<HTMLElement>(`[data-sh="${active}"]`)
    const t = setTimeout(() => el?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }), 30)
    return () => clearTimeout(t)
  }, [active])

  const advance = (from: string, done: string[]) => {
    const left = rs.map((r) => (done.includes(r.id) ? { ...r, state: 'answered' as const } : r))
    const next = nextOpenId(left, from)
    if (next) {
      keyGuard.focusMoved(Date.now())
      setActive(next)
    } else {
      setActive(null)
      onAllSent()
    }
  }
  const answer = (r: AgentRequest, a: AnswerInput) => {
    if (send(r, a)) advance(r.id, [r.id])
  }
  const acceptAll = () =>
    accept((picked) => {
      const done = picked.map((r) => r.id)
      if (rs.find((r) => r.id === active && !done.includes(r.id) && r.state === 'pending')) return
      advance(active ?? ids[0]!, done)
    })

  useGroupKeys({
    move: (dir) => {
      const next = neighbour(ids, active, dir)
      if (next) setActive(next)
      else onEdge(dir)
    },
    digit: (n) => {
      if (!cur) return
      const k = answerForKey(cur, n)
      if (k && 'send' in k) answer(cur, k.send)
      else if (k) field.current?.focus()
    },
    enter: () => {
      if (!cur) return setActive(openOf(rs)[0]?.id ?? null)
      if (cur.state !== 'pending') return
      if (cur.type === 'question') field.current?.focus()
      else if (cur.type === 'choice') {
        const pick = recommendedPicks([cur])[0]
        if (pick) answer(cur, { kind: 'choose', index: pick.index })
      }
    },
  })

  return (
    <div className="ib-detail">
      <div className="ib-inner grp sh">
        <GroupHead g={g} />
        <GroupBar rs={rs} accept={acceptAll} />
        <div className="sh-list" ref={list}>
          {rs.map((r) => (
            <Row
              key={r.id}
              r={r}
              on={r.id === active}
              undoable={undoable(r)}
              field={field}
              onActive={() => r.state === 'pending' && setActive(r.id)}
              onAnswer={answer}
              onUndo={(x) => {
                undo(x)
                keyGuard.focusMoved(Date.now())
                setActive(x.id)
              }}
            />
          ))}
        </div>
        {openOf(rs).length === 0 && (
          <div className="grp-done" role="status">
            <Icon name="check" size="sm" />
            <span>{names} reads {rs.length === 1 ? 'it' : 'them'} on its next sync.</span>
          </div>
        )}
      </div>
    </div>
  )
}

function Row({
  r,
  on,
  undoable,
  field,
  onActive,
  onAnswer,
  onUndo,
}: {
  r: AgentRequest
  on: boolean
  undoable: boolean
  field: RefObject<Field | null>
  onActive: () => void
  onAnswer: (r: AgentRequest, a: AnswerInput) => void
  onUndo: (r: AgentRequest) => void
}) {
  const [details, setDetails] = useState(false)
  const done = r.state === 'answered'
  return (
    <div className={'sh-row' + (on ? ' on' : '') + (done ? ' done' : '')} data-sh={r.id} onPointerDownCapture={onActive} onFocusCapture={onActive}>
      <div className="sh-top">
        <Pips rs={[r]} />
        <span className="sh-q">{r.title}</span>
        {done ? (
          <span className="sh-meta">
            <AnsweredBy r={r} />
            {undoable && (
              <button className="sh-undo" onClick={() => onUndo(r)}>
                Undo
              </button>
            )}
          </span>
        ) : (
          r.body && (
            <button className="sh-more" aria-expanded={details} onClick={() => setDetails((v) => !v)}>
              Details
              <Chevron open={details} small />
            </button>
          )
        )}
      </div>
      {details && !done && (
        <div className="sh-text">
          <Rich text={r.body} />
        </div>
      )}
      {done ? <Chosen r={r} /> : <Answers r={r} on={on} field={field} onAnswer={onAnswer} />}
    </div>
  )
}

const label = (k: string) => (k === 'approve' ? 'Approve' : 'Reject')

/** An answered row: the pills as they were, the chosen one filled. A written answer is the one filled pill. */
function Chosen({ r }: { r: AgentRequest }) {
  const a = r.answer
  if (!a) return null
  const note = a.kind === 'approve' || a.kind === 'reject' || a.kind === 'choose' ? (a.note ?? '') : ''
  if (r.type === 'choice' && a.kind === 'choose') {
    return (
      <div className="sh-pills">
        {recommendedFirst(r.options).map(({ option, index }) => (
          <span key={index} className={'pill' + (option.recommended ? ' rec' : '') + (a.index === index ? ' chosen' : ' dim')}>
            {option.recommended && <i className="rec-dot" />}
            {option.label}
          </span>
        ))}
        {note && <span className="sh-note">{note}</span>}
      </div>
    )
  }
  if (r.type === 'approval') {
    return (
      <div className="sh-pills">
        {(['approve', 'reject'] as const).map((k) => (
          <span key={k} className={'pill ' + (a.kind === k ? 'chosen' : 'dim')}>
            {label(k)}
          </span>
        ))}
        {note && <span className="sh-note">{note}</span>}
      </div>
    )
  }
  return (
    <div className="sh-pills">
      <span className="pill chosen text">{a.text}</span>
    </div>
  )
}

function Answers({ r, on, field, onAnswer }: { r: AgentRequest; on: boolean; field: RefObject<Field | null>; onAnswer: (r: AgentRequest, a: AnswerInput) => void }) {
  const agent = useMember(r.from)?.short ?? 'the agent'
  const [text, setText] = useState('')
  const area = useRef<HTMLTextAreaElement>(null)
  useAutoGrow(area, text)
  const value = text.trim()
  const mine = on ? field : undefined
  const typed = (e: React.KeyboardEvent<Field>, send: () => void) => {
    if (e.key === 'Enter' && !e.shiftKey && value) {
      e.preventDefault()
      send()
    } else if (e.key === 'Escape') e.currentTarget.blur()
  }

  if (r.type === 'question') {
    const send = () => onAnswer(r, { kind: 'answer', text: value })
    return (
      <div className="sh-write">
        <textarea
          ref={(el) => {
            area.current = el
            if (mine) (mine as { current: Field | null }).current = el
          }}
          className="sh-field"
          rows={1}
          placeholder={`Answer ${agent}`}
          aria-label="Answer"
          value={text}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => typed(e, send)}
        />
        <button className="pill send" disabled={!value} onClick={send}>
          Send
        </button>
      </div>
    )
  }

  const approval = r.type === 'approval'
  const shown = approval
    ? (['approve', 'reject'] as const).map((k) => ({ key: k, text: label(k), rec: false, input: { kind: k } as AnswerInput }))
    : recommendedFirst(r.options).map(({ option, index }) => ({
        key: String(index),
        text: option.label,
        rec: !!option.recommended,
        input: { kind: 'choose', index } as AnswerInput,
      }))
  const sendOther = () => onAnswer(r, approval ? { kind: 'approve', note: value } : { kind: 'other', text: value })
  return (
    <div className="sh-pills" role="group" aria-label={approval ? 'Approve or reject; it sends at once' : 'Choose one; it sends at once'}>
      {shown.map((p, k) => (
        <button
          key={p.key}
          className={'pill' + (p.rec ? ' rec' : '')}
          onClick={() => onAnswer(r, approval ? { ...p.input, note: value } : p.input)}
        >
          <span className="opt-n pn">{k + 1}</span>
          {p.rec && <i className="rec-dot" />}
          {p.text}
        </button>
      ))}
      <input
        ref={mine as RefObject<HTMLInputElement> | undefined}
        className={'pill-in' + (value ? ' has' : '')}
        placeholder={approval ? 'Add a note' : 'Something else…'}
        aria-label={approval ? 'Note for the answer' : 'Something else: write your own answer'}
        autoComplete="off"
        value={text}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={(e) => (approval ? e.key === 'Escape' && e.currentTarget.blur() : typed(e, sendOther))}
      />
      {!approval && value && (
        <button className="pill send" onClick={sendOther}>
          Send
        </button>
      )}
    </div>
  )
}
