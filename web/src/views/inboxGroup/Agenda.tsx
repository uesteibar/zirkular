import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { AnswerInput } from '../../replica/actions'
import type { AgentRequest } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { useMember } from '../../ui/people'
import { Rich } from '../../ui/rich'
import { useAutoGrow } from '../../ui/autogrow'
import { recommendedFirst } from '../answerOptions'
import { keyGuard } from '../keyGuard'
import { answerNote, answerSummary, askers } from '../requestGroups'
import { AnswerText, TYPE_ICON } from '../requests'
import { answerForKey, neighbour, nextOpenId, openOf, recommendedPicks } from './groupModel'
import { AnsweredBy, GroupBar, GroupHead, Pips, useAgentNames, useAnswers, useGroupKeys, type Group } from './shared'

type Field = HTMLInputElement | HTMLTextAreaElement

/** How long a line takes to open or fold; matches `--ag-reveal` in the stylesheet. */
const REVEAL_MS = 150

const recommendedLabel = (r: AgentRequest) => r.options.find((o) => o.recommended)?.label

/**
 * A · Agenda. One line per request, open one at a time: the line being answered opens in place and
 * folds back to a line when it is answered, the next open one opens after it.
 */
export function AgendaDetail({ g, onAllSent, onEdge }: { g: Group; onAllSent: () => void; onEdge: (dir: 1 | -1) => void }) {
  const rs = g.requests
  const ids = rs.map((r) => r.id)
  const { send, undo, undoable, accept } = useAnswers(rs)
  const [active, setActive] = useState<string | null>(openOf(rs)[0]?.id ?? null)
  /** The answer field of each open line, so a line that folds cannot take the focus target of the next one. */
  const fields = useRef(new Map<string, Field>())
  const fieldOf = (id: string) => (el: Field | null) => void (el ? fields.current.set(id, el) : fields.current.delete(id))
  const list = useRef<HTMLDivElement>(null)
  const names = useAgentNames(askers(rs))
  const cur = rs.find((r) => r.id === active)

  // The open line stays in view, however long the agenda.
  useEffect(() => {
    if (!active) return
    const el = list.current?.querySelector<HTMLElement>(`[data-ag="${active}"]`)
    const t = setTimeout(() => el?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }), REVEAL_MS)
    return () => clearTimeout(t)
  }, [active])

  const moveTo = (id: string | null, byKey = false) => {
    if (byKey) keyGuard.focusMoved(Date.now())
    setActive(id)
  }

  /** After answering `done`: on to the next open request, or finish when none is left. */
  const advance = (from: string, done: string[]) => {
    const left = rs.map((r) => (done.includes(r.id) ? { ...r, state: 'answered' as const } : r))
    const next = nextOpenId(left, from)
    if (next) moveTo(next, true)
    else {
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
      // Stay where you are when that request is still open, else go to the first one left.
      const still = rs.find((r) => r.id === active && !done.includes(r.id) && r.state === 'pending')
      if (still) return
      advance(active ?? ids[0]!, done)
    })

  useGroupKeys({
    move: (dir) => {
      const next = neighbour(ids, active, dir)
      if (next) moveTo(next)
      else onEdge(dir)
    },
    digit: (n) => {
      if (!cur) return
      const k = answerForKey(cur, n)
      if (k && 'send' in k) answer(cur, k.send)
      else if (k) (active ? fields.current.get(active) : undefined)?.focus()
    },
    enter: () => {
      if (!cur) return moveTo(openOf(rs)[0]?.id ?? null)
      if (cur.state !== 'pending') return
      if (cur.type === 'question') (active ? fields.current.get(active) : undefined)?.focus()
      else if (cur.type === 'choice') {
        const pick = recommendedPicks([cur])[0]
        if (pick) answer(cur, { kind: 'choose', index: pick.index })
      }
    },
  })

  const open = openOf(rs).length

  return (
    <div className="ib-detail">
      <div className="ib-inner grp ag">
        <GroupHead g={g} />
        <GroupBar rs={rs} accept={acceptAll} />
        <div className="ag-list" ref={list}>
          {rs.map((r) => (
            <Line
              key={r.id}
              r={r}
              on={r.id === active}
              undoable={undoable(r)}
              field={fieldOf(r.id)}
              onToggle={() => moveTo(r.id === active ? null : r.id)}
              onAnswer={answer}
              onUndo={(x) => {
                undo(x)
                moveTo(x.id, true)
              }}
            />
          ))}
        </div>
        {open === 0 && (
          <div className="grp-done" role="status">
            <Icon name="check" size="sm" />
            <span>{names} reads {rs.length === 1 ? 'it' : 'them'} on its next sync.</span>
          </div>
        )}
      </div>
    </div>
  )
}

function Line({
  r,
  on,
  undoable,
  field,
  onToggle,
  onAnswer,
  onUndo,
}: {
  r: AgentRequest
  on: boolean
  undoable: boolean
  field: (el: Field | null) => void
  onToggle: () => void
  onAnswer: (r: AgentRequest, a: AnswerInput) => void
  onUndo: (r: AgentRequest) => void
}) {
  const done = r.state === 'answered'
  const rec = recommendedLabel(r)
  return (
    <div className={'ag-row' + (on ? ' on' : '') + (done ? ' done' : '')} data-ag={r.id}>
      <button className="ag-head" onClick={onToggle} aria-expanded={on}>
        <Pips rs={[r]} />
        <Icon name={TYPE_ICON[r.type]} size="sm" className="ag-type" />
        <span className="ag-main">
          <span className="ag-q">{r.title}</span>
          {!on && (done ? <Answer r={r} undoable={undoable} onUndo={onUndo} /> : rec && <Recommended label={rec} />)}
        </span>
      </button>
      <Reveal open={on}>{done ? <ReadOnly r={r} undoable={undoable} onUndo={onUndo} /> : <Open r={r} field={field} onAnswer={onAnswer} />}</Reveal>
    </div>
  )
}

/** Opens and folds its content with a short height transition. It keeps the last content while it folds. */
function Reveal({ open, children }: { open: boolean; children: ReactNode }) {
  const [mounted, setMounted] = useState(open)
  const last = useRef(children)
  if (open) last.current = children
  useEffect(() => {
    if (open) return setMounted(true) as undefined
    const t = setTimeout(() => setMounted(false), REVEAL_MS)
    return () => clearTimeout(t)
  }, [open])
  if (!open && !mounted) return null
  return (
    <div className={'ag-reveal' + (open ? '' : ' out')} inert={!open || undefined}>
      <div className="ag-reveal-in">{last.current}</div>
    </div>
  )
}

export function Recommended({ label }: { label: string }) {
  return (
    <span className="ag-meta rec-l" title={`Recommended: ${label}`}>
      <i className="rec-dot" />
      <span>{label}</span>
    </span>
  )
}

/** What an answered line says on its right: the answer in ink, who and when behind it. */
function Answer({ r, undoable, onUndo }: { r: AgentRequest; undoable: boolean; onUndo: (r: AgentRequest) => void }) {
  return (
    <span className="ag-meta ans-l">
      <span className="ag-a">{answerSummary(r)}</span>
      {answerNote(r) && <span className="ag-n">{answerNote(r)}</span>}
      <AnsweredBy r={r} />
      {undoable && <UndoLink onClick={() => onUndo(r)} />}
    </span>
  )
}

function UndoLink({ onClick }: { onClick: () => void }) {
  return (
    <span
      className="ag-undo"
      role="button"
      tabIndex={0}
      onClick={(e) => (e.stopPropagation(), onClick())}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.stopPropagation()
          e.preventDefault()
          onClick()
        }
      }}
    >
      Undo
    </span>
  )
}

function Body({ r }: { r: AgentRequest }) {
  return r.body ? (
    <div className="ag-text">
      <Rich text={r.body} />
    </div>
  ) : null
}

/** The open line: the question, then the answers as a compact list. */
function Open({ r, field, onAnswer }: { r: AgentRequest; field: (el: Field | null) => void; onAnswer: (r: AgentRequest, a: AnswerInput) => void }) {
  const agent = useMember(r.from)?.short ?? 'the agent'
  const [text, setText] = useState('')
  const area = useRef<HTMLTextAreaElement>(null)
  useAutoGrow(area, text)
  const value = text.trim()

  if (r.type === 'choice') {
    const n = r.options.length
    return (
      <div className="ag-body">
        <Body r={r} />
        <div className="ag-opts" role="group" aria-label="Choose one; it sends at once">
          {recommendedFirst(r.options).map(({ option: o, index }, k) => (
            <button key={index} className="ag-opt" onClick={() => onAnswer(r, { kind: 'choose', index })}>
              <span className="opt-n">{k + 1}</span>
              <span className="ag-ol">{o.label}</span>
              {o.recommended && <span className="rec">Recommended by {agent}</span>}
            </button>
          ))}
          <div className="ag-opt other">
            <span className="opt-n">{n + 1}</span>
            <input
              ref={field}
              className="other-in"
              placeholder="Something else…"
              aria-label="Something else: write your own answer"
              autoComplete="off"
              value={text}
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && value) onAnswer(r, { kind: 'other', text: value })
                else if (e.key === 'Escape') e.currentTarget.blur()
              }}
            />
            <button className="btn primary other-send" disabled={!value} onClick={() => onAnswer(r, { kind: 'other', text: value })}>
              Send
            </button>
          </div>
        </div>
      </div>
    )
  }
  if (r.type === 'approval') {
    return (
      <div className="ag-body">
        <Body r={r} />
        <div className="ag-opts" role="group" aria-label="Approve or reject; it sends at once">
          {(['approve', 'reject'] as const).map((kind, k) => (
            <button key={kind} className="ag-opt" onClick={() => onAnswer(r, { kind, note: value })}>
              <span className="opt-n">{k + 1}</span>
              <span className="ag-ol">{kind === 'approve' ? 'Approve' : 'Reject'}</span>
            </button>
          ))}
          <div className="ag-opt other">
            <input
              ref={field}
              className="other-in"
              placeholder={`Add a note for ${agent} (optional)`}
              aria-label="Note"
              autoComplete="off"
              value={text}
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => e.key === 'Escape' && e.currentTarget.blur()}
            />
          </div>
        </div>
      </div>
    )
  }
  return (
    <div className="ag-body">
      <Body r={r} />
      <textarea
        ref={(el) => {
          area.current = el
          field(el)
        }}
        className="note ag-note"
        rows={3}
        placeholder={`Answer ${agent}`}
        aria-label="Answer"
        value={text}
        onChange={(e) => setText(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && (e.metaKey || e.ctrlKey) && value) {
            e.preventDefault()
            onAnswer(r, { kind: 'answer', text: value })
          } else if (e.key === 'Escape') e.currentTarget.blur()
        }}
      />
      <div className="ag-send">
        <span className="hint">
          <kbd>⌘</kbd>
          <kbd>↵</kbd> send
        </span>
        <button className="btn primary" disabled={!value} onClick={() => onAnswer(r, { kind: 'answer', text: value })}>
          Send answer
        </button>
      </div>
    </div>
  )
}

/** An answered line opened: the question as asked, every option with the chosen one marked, the full answer. */
function ReadOnly({ r, undoable, onUndo }: { r: AgentRequest; undoable: boolean; onUndo: (r: AgentRequest) => void }) {
  const agent = useMember(r.from)?.short ?? 'the agent'
  const a = r.answer
  return (
    <div className="ag-body ro">
      <Body r={r} />
      {r.options.length > 0 && (
        <ul className="ag-ro" aria-label="Options">
          {recommendedFirst(r.options).map(({ option, index }) => {
            const chosen = a?.kind === 'choose' && a.index === index
            return (
              <li key={index} className={chosen ? 'on' : ''}>
                <span className="mk">{chosen && <Icon name="check" size="sm" />}</span>
                <span>{option.label}</span>
                {option.recommended && <span className="rec">Recommended by {agent}</span>}
              </li>
            )
          })}
        </ul>
      )}
      <div className={'ag-given' + (a?.kind === 'choose' && !a.note && !a.via ? ' bare' : '')}>
        <div className="ag-given-t">{a?.kind === 'choose' && !a.note && !a.via ? null : <AnswerText r={r} />}</div>
        <AnsweredBy r={r} />
        {undoable && <UndoLink onClick={() => onUndo(r)} />}
      </div>
    </div>
  )
}
