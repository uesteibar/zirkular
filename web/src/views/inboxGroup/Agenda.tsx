import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from 'react'
import { unsentOf, useBackToUnsent } from '../decision/draft'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { usePhone } from '../../ui/state'
import { keyedBlock } from '../decision/blocks'
import { DecisionBody } from '../decision/Detail'
import { kindOf } from '../decision/kind'
import { AppLogo } from '../decision/parts'
import { keyGuard } from '../keyGuard'
import { answerNote, answerSummary, askers } from '../requestGroups'
import { AnswerText } from '../requests'
import { neighbour, nextOpenId, openOf, pickAnswer, recommendedPicks } from './groupModel'
import type { SentAnswer } from '../inboxReceipt'
import { AnsweredBy, GroupBar, GroupHead, Pips, useAgentNames, useAnswers, useGroupKeys, type Group } from './shared'

/** How long a line takes to open or fold; matches `--ag-reveal` in the stylesheet. */
export const REVEAL_MS = 150

const recommendedLabel = (r: AgentRequest) => keyedBlock(r)?.options.find((o) => o.recommended)?.label

/** Whether the line around a part is open: a line that is folding keeps its content but not the keys. */
export const LineOpen = createContext(false)

/**
 * A · Agenda. One line per request, open one at a time: the line being answered opens in place and
 * folds back to a line when it is answered, the next open one opens after it.
 */
export function AgendaDetail({
  g,
  linked,
  onAllSent,
  onEdge,
  receipt,
  closing,
}: {
  g: Group
  /** The id in the address: a request of the group opens its line, however the others stand. */
  linked?: string
  /** The last open line was answered, by hand or by "accept all": every answer the visit sent that still stands. */
  onAllSent: (closing: SentAnswer[]) => void
  onEdge: (dir: 1 | -1) => void
  /** The receipt of the answer that opened this group, above it. */
  receipt?: ReactNode
  /** The group is folding away: nothing in it takes input. */
  closing?: boolean
}) {
  const rs = g.requests
  const ids = rs.map((r) => r.id)
  const { send, undo, undoable, accept, sentInVisit } = useAnswers(rs)
  const linkedId = linked && ids.includes(linked) ? linked : undefined
  const [active, setActive] = useState<string | null>(linkedId ?? unsentOf(rs) ?? openOf(rs)[0]?.id ?? null)
  // Only a new link moves the open line: answering goes on from there, under the same address.
  useEffect(() => {
    if (linkedId) setActive(linkedId)
  }, [linkedId])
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

  useBackToUnsent(ids, (id) => moveTo(id, true))

  /** After answering `done`: on to the next open request, or finish when none is left. Whether it finished. */
  const advance = (from: string, done: string[]) => {
    const left = rs.map((r) => (done.includes(r.id) ? { ...r, state: 'answered' as const } : r))
    const next = nextOpenId(left, from)
    if (next) {
      moveTo(next, true)
      return false
    }
    setActive(null)
    onAllSent(sentInVisit())
    return true
  }

  const answer = (r: AgentRequest, a: AnswerDraft) => {
    if (send(r, a)) advance(r.id, [r.id])
  }
  const acceptAll = () =>
    accept((picked) => {
      const done = picked.map((r) => r.id)
      // Stay where you are when that request is still open, else go to the first one left.
      const still = rs.find((r) => r.id === active && !done.includes(r.id) && r.state === 'pending')
      if (still) return false
      return advance(active ?? ids[0]!, done)
    })

  useGroupKeys({
    move: (dir) => {
      const next = neighbour(ids, active, dir)
      if (next) moveTo(next)
      else onEdge(dir)
    },
    // 1–9, ⌘↵, W, A and X belong to the open line; Enter takes its recommendation.
    enter: () => {
      if (!cur) return moveTo(openOf(rs)[0]?.id ?? null)
      if (cur.state !== 'pending') return
      const pick = recommendedPicks([cur])[0]
      if (pick) answer(cur, pickAnswer(pick))
    },
  })

  const open = openOf(rs).length

  return (
    <div className={'ib-detail' + (receipt ? ' has-receipt' : '')} inert={closing || undefined}>
      {receipt}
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
  onToggle,
  onAnswer,
  onUndo,
}: {
  r: AgentRequest
  on: boolean
  undoable: boolean
  onToggle: () => void
  onAnswer: (r: AgentRequest, a: AnswerDraft) => void
  onUndo: (r: AgentRequest) => void
}) {
  const done = r.state === 'answered'
  const rec = recommendedLabel(r)
  return (
    <div className={'ag-row' + (on ? ' on' : '') + (done ? ' done' : '')} data-ag={r.id}>
      <button className="ag-head" onClick={onToggle} aria-expanded={on}>
        <Pips rs={[r]} />
        <Icon name={kindOf(r).icon} size="sm" className="ag-type" />
        <span className="ag-main">
          <span className="ag-title">
            <span className="ag-q">{r.title}</span>
            {r.app && <AppLogo app={r.app} size={16} />}
          </span>
          {!on && (done ? <Answer r={r} undoable={undoable} onUndo={onUndo} /> : rec && <Recommended label={rec} />)}
        </span>
      </button>
      <Reveal open={on}>{done ? <ReadOnly r={r} undoable={undoable} onUndo={onUndo} /> : <Open r={r} onAnswer={onAnswer} />}</Reveal>
    </div>
  )
}

/** Opens and folds its content with a short height transition. It keeps the last content while it folds. */
export function Reveal({ open, children }: { open: boolean; children: ReactNode }) {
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
      <div className="ag-reveal-in">
        <LineOpen.Provider value={open}>{last.current}</LineOpen.Provider>
      </div>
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

/** The open line: what to look at and the controls, as in the inbox, without its head. */
function Open({ r, onAnswer }: { r: AgentRequest; onAnswer: (r: AgentRequest, a: AnswerDraft) => void }) {
  const open = useContext(LineOpen)
  const phone = usePhone()
  return (
    <div className="ag-body rq-d rq-embed">
      <DecisionBody r={r} phone={phone} keys={open} deliver={onAnswer} remember />
    </div>
  )
}

/** An answered line opened: what the request showed, then the answer as given. */
function ReadOnly({ r, undoable, onUndo }: { r: AgentRequest; undoable: boolean; onUndo: (r: AgentRequest) => void }) {
  const phone = usePhone()
  return (
    <div className="ag-body ro rq-d rq-embed">
      <DecisionBody r={r} phone={phone} keys={false} readOnly />
      <div className="ag-given">
        <div className="ag-given-t">
          <AnswerText r={r} />
        </div>
        <AnsweredBy r={r} />
        {undoable && <UndoLink onClick={() => onUndo(r)} />}
      </div>
    </div>
  )
}
