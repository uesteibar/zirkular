import type { ReactNode } from 'react'
import { useReplica } from '../replica/store'
import type { AgentRequest } from '../replica/types'
import { Icon } from '../ui/icons'
import { AvLink, Mention, NameLink } from '../ui/people'
import { usePhone } from '../ui/state'
import { abs, rel, useNow } from '../ui/time'
import { DecisionBody } from './decision/Detail'
import { noteOfAnswer, summarize, verdictOf } from './decision/draft'

/** Where a request stands, as a chip: waiting, withdrawn, or what the answer decided. */
export function StateChip({ r }: { r: AgentRequest }) {
  const chip = (icon: string, label: string, dark?: boolean) => (
    <span className={'chip ' + (dark ? 'dark' : 'soft')}>
      <Icon name={icon} />
      <span>{label}</span>
    </span>
  )
  if (r.state === 'pending') return chip('inbox', 'Waiting', true)
  if (r.state === 'withdrawn' || !r.answer) return chip('x', 'Withdrawn')
  if (r.answer.via === 'elsewhere') return chip('check', 'Answered elsewhere')
  const verdict = r.answer.words ? undefined : verdictOf(r.answer)
  if (verdict === false) return chip('x', 'Rejected')
  return chip('check', verdict ? 'Approved' : 'Answered')
}

/** The answer in a line, with the note under it. `time` closes the first line. */
export function AnswerText({ r, time }: { r: AgentRequest; time?: ReactNode }) {
  const a = r.answer
  if (!a) return null
  const said = summarize(r, a)
  if (a.via === 'elsewhere')
    return (
      <>
        <Mention id={a.by} /> recorded <Mention id={r.to} tight />’s answer: {said}
        {time}
        {a.where && <q className="sub">{a.where}</q>}
      </>
    )
  const note = a.words ? undefined : noteOfAnswer(a)
  return (
    <>
      <Mention id={a.by} /> {a.words ? 'answered in their own words' : 'answered'}
      {time}
      <q>{said}</q>
      {note && <q className="sub">{note}</q>}
    </>
  )
}

/** A request on the activity of its issue: the human it asks can answer it right there. */
export function ReqCard({ id, me }: { id: string; me: string }) {
  useNow()
  const phone = usePhone()
  const r = useReplica((s) => s.view.requests[id])
  if (!r) return null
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
            <DecisionBody r={r} phone={phone} keys={false} readOnly={!answerable} remember />
          </div>
        </div>
        {tail}
      </div>
    </div>
  )
}
