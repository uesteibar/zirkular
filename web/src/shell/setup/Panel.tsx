import type { ReactNode } from 'react'
import { useLocation } from 'react-router'
import { Mark, Icon } from '../../ui/icons'
import { Av } from '../../ui/people'
import { foldPanel } from './fold'
import { doing, isQuiet, nameOf, rowOf, steps, type SetUp } from './rules'
import { Fork, Screen, titleOf, useStepFocus } from './screens'
import type { SetUpNow } from './useSetUp'

const LOG_LINES = 3

/** The first steps, large, beside the app: from the first question to the first answer. */
export function SetUpPanel({ now: { s, where, place } }: { now: SetUpNow }) {
  const { pathname } = useLocation()
  const title = titleOf(s, where, pathname)
  const ref = useStepFocus(title)
  return (
    <section ref={ref} className={'su-panel' + (place === 'panel' ? ' docked' : '')} aria-label="Set up your workspace">
      <div className="su-in">
        <div className="su-top">
          <span className="mark">
            <Mark />
          </span>
          Zirkular
          <button className="su-link" onClick={foldPanel}>
            {s.agent ? 'Hide' : 'Skip the setup'}
          </button>
        </div>
        {where === 'fork' ? <Fork /> : <Steps s={s} where={where} title={title} />}
        {s.agent && <Doing s={s} waits={!s.open && where !== 'write' && !isQuiet(s, where)} />}
      </div>
      <p className="only-said" role="status">
        {title}
      </p>
    </section>
  )
}

/** The four steps: the ones behind on one line each, and the one they are in open. */
function Steps({ s, where, title }: Pick<SetUpNow, 's' | 'where'> & { title: string }) {
  const at = rowOf(where)
  return (
    <ol className="su-steps">
      {steps(s).map((name, n) => {
        if (n < at) return <Closed key={n} done mark={<Icon name="check" />} name={name} note={n === 0 ? nameOf(s) : ''} />
        if (n > at) return <Closed key={n} mark={n + 1} name={name} />
        return (
          <li key={n} className="su-now" aria-current="step">
            <i>{n + 1}</i>
            <div className="su-body" key={title}>
              <h2 tabIndex={-1}>{title}</h2>
              <Screen s={s} where={where} />
            </div>
          </li>
        )
      })}
    </ol>
  )
}

/** A step that is behind them, or still to come. */
const Closed = ({ done, mark, name, note }: { done?: boolean; mark: ReactNode; name: string; note?: string }) => (
  <li className={done ? 'done' : ''}>
    <i>{mark}</i>
    <span className="su-step-name">
      {name}
      {note && <small>{note}</small>}
    </span>
  </li>
)

/** What the agent does, from what it did on the board. */
function Doing({ s, waits }: { s: SetUp; waits: boolean }) {
  const { now, before } = doing(s)
  return (
    <div className="su-doing">
      <div className="su-who">
        <Av member={s.agent} size="s28" />
        <span>
          <b>{nameOf(s)}</b>
          <small role="status">{now}</small>
        </span>
        {waits && <span className="pulse" />}
      </div>
      <ul>
        {before.slice(-LOG_LINES).map((text, n) => (
          <li key={n}>
            <Icon name="check" />
            {text}
          </li>
        ))}
      </ul>
    </div>
  )
}
