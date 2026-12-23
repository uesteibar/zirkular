import { LAST_STEP, stepOf } from '../../ui/dueTime'
import { TimeRuler } from '../../ui/TimeRuler'
import { closeMenu } from '../../ui/menu'
import { useNow } from '../../ui/time'
import { sameDay, sinceDays } from './pulse'
import { sinceDayPicked, sinceTimePicked, useSinceDraft } from './sinceDraft'

const LOCALE = 'en-GB'
const WEEKDAY_LETTERS = 2

const clockTime = (at: number) => new Date(at).toLocaleTimeString(LOCALE, { hour: '2-digit', minute: '2-digit' })

/** Under the periods: the last seven days, the time of that day on the ruler, and Done. */
export function SincePicker() {
  const at = useSinceDraft((s) => s.at)
  const now = useNow()
  if (at === null) return null
  const today = sameDay(at, now)
  return (
    <div className="since">
      <div className="since-days" role="group" aria-label="Day">
        {sinceDays(now).map((day) => {
          const d = new Date(day)
          const on = sameDay(at, day)
          return (
            <button
              key={day}
              type="button"
              className={'since-day' + (sameDay(day, now) ? ' today' : '') + (on ? ' on' : '')}
              aria-label={d.toLocaleDateString(LOCALE, { weekday: 'long', day: 'numeric', month: 'long' })}
              aria-pressed={on}
              data-foot-focus={on || undefined}
              onClick={() => sinceDayPicked(day, Date.now())}
            >
              {d.toLocaleDateString(LOCALE, { weekday: 'short' }).slice(0, WEEKDAY_LETTERS)}
              <span>{d.getDate()}</span>
            </button>
          )
        })}
      </div>
      <TimeRuler time={clockTime(at)} open onTime={(time) => sinceTimePicked(time, Date.now())} onEnter={closeMenu} last={today ? stepOf(clockTime(now)) : LAST_STEP} />
      <div className="due-foot since-foot">
        <button type="button" className="btn primary" onClick={closeMenu}>
          Done
        </button>
      </div>
    </div>
  )
}
