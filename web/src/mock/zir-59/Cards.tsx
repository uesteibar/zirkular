import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { Av, AvLink, Mention, NameLink, useMember } from '../../ui/people'
import { usePhone } from '../../ui/state'
import { abs, rel, useNow } from '../../ui/time'
import { keyedBlock } from '../../views/decision/blocks'
import { DecisionBody } from '../../views/decision/Detail'
import { kindOf } from '../../views/decision/kind'
import { Recommended } from '../../views/inboxGroup/Agenda'
import { AnsweredBy, Pips, requestsLabel } from '../../views/inboxGroup/shared'
import { answeredCount, answerNote, answerSummary, askers } from '../../views/requestGroups'
import { AnswerText, StateChip } from '../../views/requests'

export type Variant = 'a' | 'b'
export type Deliver = (r: AgentRequest, a: AnswerDraft) => void

/** How long a line takes to open or fold; matches `--zb-reveal` in the stylesheet. */
const REVEAL_MS = 150
/** Asks a bundle to open one of its lines: what the banner's Answer sends after it scrolls. */
export const OPEN_LINE = 'zk-mock:open-line'

const recommendedLabel = (r: AgentRequest) => keyedBlock(r)?.options.find((o) => o.recommended)?.label

/** A single request, as `ReqCard` draws it today, from the data it is given. */
export function SingleCard({ r, me, deliver }: { r: AgentRequest; me: string; deliver: Deliver }) {
  useNow()
  const phone = usePhone()
  const answerable = r.state === 'pending' && r.to === me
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
          <div className="rq-d rq-embed">
            <DecisionBody r={r} phone={phone} keys={false} readOnly={!answerable} deliver={deliver} />
          </div>
        </div>
        {tail}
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

/** The gutter avatar; with two askers, two overlapping. */
function Gutter({ ids }: { ids: string[] }) {
  const second = useMember(ids[1])
  if (!second) return <AvLink id={ids[0]!} />
  return (
    <span className="zb-stack">
      <AvLink id={ids[0]!} />
      <Av member={second} size="s16" />
    </span>
  )
}

/** Several requests asked together, as one card on the activity. */
export function BundleCard({ rs, variant, deliver }: { rs: AgentRequest[]; variant: Variant; deliver: Deliver }) {
  useNow()
  const ids = askers(rs)
  const first = rs[0]!
  return (
    <div className="block" id={`req-${first.id}`} data-bundle={first.id}>
      <Gutter ids={ids} />
      <div className={'card zb zb-' + variant}>
        <div className="card-h">
          <span className="ev-in">
            <Names ids={ids} /> {ids.length > 1 ? 'ask' : 'asks'} <Mention id={first.to} /> · {requestsLabel(rs.length)}{' '}
            <span data-tip={abs(first.created_at)}>· {rel(first.created_at)}</span>
          </span>
          <BundleChip rs={rs} />
        </div>
        {variant === 'a' ? <Lines rs={rs} deliver={deliver} /> : <Sections rs={rs} deliver={deliver} />}
      </div>
    </div>
  )
}

/* ── Variant A: a line per request, one opens in place ── */

function Lines({ rs, deliver }: { rs: AgentRequest[]; deliver: Deliver }) {
  // Which lines are open lives here, by request id: a request that joins the bundle changes nothing.
  const [open, setOpen] = useState<ReadonlySet<string>>(new Set())
  const list = useRef<HTMLDivElement>(null)
  const first = rs[0]!.id

  useEffect(() => {
    const on = (e: Event) => {
      const { bundle, id } = (e as CustomEvent<{ bundle: string; id: string }>).detail
      if (bundle !== first) return
      setOpen((s) => new Set(s).add(id))
      const el = list.current?.querySelector<HTMLElement>(`[data-line="${id}"]`)
      setTimeout(() => el?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }), REVEAL_MS + 350)
    }
    window.addEventListener(OPEN_LINE, on)
    return () => window.removeEventListener(OPEN_LINE, on)
  }, [first])

  const toggle = (id: string) =>
    setOpen((s) => {
      const next = new Set(s)
      if (!next.delete(id)) next.add(id)
      return next
    })
  const answer: Deliver = (r, a) => {
    setOpen((s) => {
      const next = new Set(s)
      next.delete(r.id)
      return next
    })
    deliver(r, a)
  }

  return (
    <div className="zb-lines" ref={list}>
      {rs.map((r) => (
        <Line key={r.id} r={r} on={open.has(r.id)} onToggle={() => toggle(r.id)} deliver={answer} />
      ))}
    </div>
  )
}

function Line({ r, on, onToggle, deliver }: { r: AgentRequest; on: boolean; onToggle: () => void; deliver: Deliver }) {
  const done = r.state === 'answered'
  const rec = recommendedLabel(r)
  return (
    <div className={'zb-line' + (on ? ' on' : '') + (done ? ' done' : '')} data-line={r.id}>
      <button className="zb-head" onClick={onToggle} aria-expanded={on}>
        <Pips rs={[r]} />
        <Icon name={kindOf(r).icon} size="sm" className="zb-type" />
        <span className="zb-main">
          <span className="zb-q">{r.title}</span>
          {!on && (done ? <Said r={r} /> : rec && <Recommended label={rec} />)}
        </span>
      </button>
      <Reveal open={on}>{done ? <Given r={r} /> : <Open r={r} deliver={deliver} />}</Reveal>
    </div>
  )
}

/** What an answered line says on its right: the answer in ink, who and when behind it. */
function Said({ r }: { r: AgentRequest }) {
  return (
    <span className="ag-meta ans-l">
      <span className="ag-a">{answerSummary(r)}</span>
      {answerNote(r) && <span className="ag-n">{answerNote(r)}</span>}
      <AnsweredBy r={r} />
    </span>
  )
}

/** Opens and folds its content with a short height transition; it keeps the last content while it folds. */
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
    <div className={'zb-reveal' + (open ? '' : ' out')} inert={!open || undefined}>
      <div className="zb-reveal-in">
        {last.current}
      </div>
    </div>
  )
}

function Open({ r, deliver }: { r: AgentRequest; deliver: Deliver }) {
  const phone = usePhone()
  return (
    <div className="zb-body rq-d rq-embed">
      <DecisionBody r={r} phone={phone} keys={false} deliver={deliver} />
    </div>
  )
}

/** An answered line opened: what the request showed, then the answer as given. */
function Given({ r }: { r: AgentRequest }) {
  const phone = usePhone()
  return (
    <div className="zb-body rq-d rq-embed">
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

/* ── Variant B: every request open in one frame ── */

function Sections({ rs, deliver }: { rs: AgentRequest[]; deliver: Deliver }) {
  const phone = usePhone()
  return (
    <div className="zb-secs">
      {rs.map((r) => {
        const done = r.state === 'answered'
        return (
          <section className={'zb-sec' + (done ? ' done' : '')} key={r.id} data-line={r.id}>
            <h3 className="zb-sec-h">
              <Pips rs={[r]} />
              <span className="zb-q">{r.title}</span>
              <span className="zb-kind">
                <Icon name={kindOf(r).icon} size="sm" />
                <span>{kindOf(r).label}</span>
              </span>
            </h3>
            <div className="zb-body rq-d rq-embed">
              <DecisionBody r={r} phone={phone} keys={false} readOnly={r.state !== 'pending'} deliver={deliver} />
              {done && r.answer && (
                <div className="ag-given">
                  <div className="ag-given-t">
                    <AnswerText r={r} />
                  </div>
                  <AnsweredBy r={r} />
                </div>
              )}
            </div>
          </section>
        )
      })}
    </div>
  )
}
