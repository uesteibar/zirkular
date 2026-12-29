import { useContext, useEffect, useRef, useState } from 'react'
import { unsentOf, useBackToUnsent } from './decision/draft'
import { useShallow } from 'zustand/react/shallow'
import { useReplica } from '../replica/store'
import type { AgentRequest } from '../replica/types'
import { Icon } from '../ui/icons'
import { Av, AvLink, Mention, NameLink, useMember } from '../ui/people'
import { usePhone } from '../ui/state'
import { abs, rel, useNow } from '../ui/time'
import { keyedBlock } from './decision/blocks'
import { DecisionBody } from './decision/Detail'
import { kindOf } from './decision/kind'
import { LineOpen, Recommended, Reveal, REVEAL_MS } from './inboxGroup/Agenda'
import { AnsweredBy, Pips, requestsLabel } from './inboxGroup/shared'
import { answeredCount, answerNote, answerSummary, askers } from './requestGroups'
import { AnswerText } from './requests'

/** Asks the bundle that holds a request to open its line. A jump link sends it from the line's own element. */
export const OPEN_LINE = 'zk:open-line'
/** The attribute that marks a line of a bundle, whose id is the request's. */
export const LINE_ATTR = 'data-line'
/** Askers whose avatars are drawn; the rest are counted. */
const AVATARS_SHOWN = 2

/** A line to bring into view once it opens: a jump from a link (`jump`) or a person's own press. */
type Reveal = { id: string; jump: boolean }

const recommendedLabel = (r: AgentRequest) => keyedBlock(r)?.options.find((o) => o.recommended)?.label

/**
 * Requests asked together, as one card on the Activity: a line per request, one open at a time.
 * Which line is open lives here by request id, so a request that joins or an answer that arrives changes nothing.
 */
export function BundleCard({ ids, me }: { ids: string[]; me: string }) {
  useNow()
  const rs = useReplica(useShallow((s) => ids.flatMap((id) => (s.view.requests[id] ? [s.view.requests[id]!] : []))))
  const mine = rs[0]?.to === me
  const [open, setOpen] = useState<string | null>(() => (mine ? (unsentOf(rs) ?? rs.find((r) => r.state === 'pending')?.id ?? null) : null))
  const root = useRef<HTMLDivElement>(null)
  // Set on every opening, so that a press on a line that is open already scrolls again. Arriving on the page sets nothing.
  const [reveal, setReveal] = useState<Reveal | null>(null)

  const show = (id: string | null, jump = false) => {
    setReveal(id ? { id, jump } : null)
    setOpen(id)
  }
  useBackToUnsent(ids, show)
  useEffect(() => {
    const el = root.current
    if (!el) return
    const on = (e: Event) => show((e as CustomEvent<{ id: string }>).detail.id, true)
    el.addEventListener(OPEN_LINE, on)
    return () => el.removeEventListener(OPEN_LINE, on)
  }, [])
  // The line that was opened stays in view, however long the bundle. A jump shows its top, so a card taller than the screen shows its title.
  useEffect(() => {
    if (!reveal) return
    const el = root.current?.querySelector<HTMLElement>(`[${LINE_ATTR}="${reveal.id}"]`)
    const t = setTimeout(() => el?.scrollIntoView({ block: reveal.jump ? 'start' : 'nearest', behavior: 'smooth' }), REVEAL_MS)
    return () => clearTimeout(t)
  }, [reveal])

  if (!rs.length) return null
  const first = rs[0]!
  const from = askers(rs)
  // After an answer its line folds and the next pending one opens.
  const answered = (r: AgentRequest) => {
    const at = rs.findIndex((x) => x.id === r.id)
    const next = [...rs.slice(at + 1), ...rs.slice(0, at)].find((x) => x.state === 'pending')
    show(next && mine ? next.id : null)
  }
  return (
    <div className="block" data-bundle={first.id} ref={root}>
      <Gutter ids={from} />
      <div className="card bd">
        <div className="card-h">
          <span className="ev-in">
            <Names ids={from} /> {from.length > 1 ? 'ask' : 'asks'} <Mention id={first.to} /> · {requestsLabel(rs.length)}{' '}
            <span data-tip={abs(first.created_at)}>· {rel(first.created_at)}</span>
          </span>
          <BundleChip rs={rs} />
        </div>
        <div className="bd-lines">
          {rs.map((r) => (
            <Line
              key={r.id}
              r={r}
              on={open === r.id}
              answerable={r.to === me}
              onToggle={() => show(open === r.id ? null : r.id)}
              onSent={answered}
            />
          ))}
        </div>
      </div>
    </div>
  )
}

/** Where the bundle stands: waiting, how far along, or answered. */
function BundleChip({ rs }: { rs: AgentRequest[] }) {
  const done = answeredCount(rs)
  const chip = (icon: string, label: string, dark?: boolean) => (
    <span className={'chip ' + (dark ? 'dark' : 'soft')}>
      <Icon name={icon} />
      <span>{label}</span>
    </span>
  )
  if (done === rs.length) return chip('check', 'Answered')
  return done ? chip('inbox', `${done} of ${rs.length} answered`) : chip('inbox', 'Waiting', true)
}

function Names({ ids }: { ids: string[] }) {
  return (
    <>
      {ids.map((id, i) => (
        <span key={id}>
          {i > 0 && (i === ids.length - 1 ? ' and ' : ', ')}
          <NameLink id={id} />
        </span>
      ))}
    </>
  )
}

/** The gutter avatar. Several askers stack like a group in the inbox: two avatars, and the rest counted. */
function Gutter({ ids }: { ids: string[] }) {
  const second = useMember(ids[1])
  if (!second) return <AvLink id={ids[0]!} />
  const more = ids.length - AVATARS_SHOWN
  return (
    <span className="bd-stack">
      <AvLink id={ids[0]!} />
      <Av member={second} size="s16" />
      {more > 0 && <span className="bd-more">+{more}</span>}
    </span>
  )
}

function Line({ r, on, answerable, onToggle, onSent }: { r: AgentRequest; on: boolean; answerable: boolean; onToggle: () => void; onSent: (r: AgentRequest) => void }) {
  const done = r.state === 'answered'
  const rec = recommendedLabel(r)
  return (
    <div className={'bd-line' + (on ? ' on' : '') + (done ? ' done' : '')} id={`req-${r.id}`} {...{ [LINE_ATTR]: r.id }}>
      <button className="bd-head" onClick={onToggle} aria-expanded={on}>
        <Pips rs={[r]} />
        <Icon name={kindOf(r).icon} size="sm" className="bd-type" />
        <span className="bd-main">
          <span className="bd-q">{r.title}</span>
          {!on && (
            <>
              <span className="bd-gap" />
              {done ? <Said r={r} /> : rec && <Recommended label={rec} />}
            </>
          )}
        </span>
      </button>
      <Reveal open={on}>{done ? <Given r={r} /> : <Open r={r} answerable={answerable} onSent={onSent} />}</Reveal>
    </div>
  )
}

/** What an answered line says on its right: the answer in ink, who and when behind it. */
function Said({ r }: { r: AgentRequest }) {
  return (
    <span className="ag-meta bd-meta ans-l">
      <span className="ag-a">{answerSummary(r)}</span>
      {answerNote(r) && <span className="ag-n">{answerNote(r)}</span>}
      <AnsweredBy r={r} />
    </span>
  )
}

/** The open line: only it owns the keys, and what is typed in it outlives the fold. */
function Open({ r, answerable, onSent }: { r: AgentRequest; answerable: boolean; onSent: (r: AgentRequest) => void }) {
  const open = useContext(LineOpen)
  const phone = usePhone()
  return (
    <div className="bd-body rq-d rq-embed">
      <DecisionBody r={r} phone={phone} keys={open && answerable} readOnly={!answerable} onSent={onSent} remember />
    </div>
  )
}

/** An answered line opened: what the request showed, then the answer as given. */
function Given({ r }: { r: AgentRequest }) {
  const phone = usePhone()
  return (
    <div className="bd-body rq-d rq-embed">
      <DecisionBody r={r} phone={phone} keys={false} readOnly />
      <div className="ag-given">
        <div className="ag-given-t">
          <AnswerText r={r} />
        </div>
        <AnsweredBy r={r} />
      </div>
    </div>
  )
}
