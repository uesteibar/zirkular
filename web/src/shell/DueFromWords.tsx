import { useLayoutEffect, useRef, type MouseEvent } from 'react'
import type { Due } from '../ui/dueDate'
import { Icon } from '../ui/icons'
import { dayTitle, longDay } from '../views/daily/days'
import type { DueNow, NewIssueText } from './newIssueDue'

const withTime = (day: string, { time }: Due) => (time ? `${day}, ${time}` : day)
const label = (due: Due, today: string) => withTime(dayTitle(due.day, today), due)

/** A press here leaves the caret, and a phone's keyboard, where they are. */
const keepFocus = (e: MouseEvent) => e.preventDefault()

type Props = {
  now: DueNow
  today: string
  /** Whether Tab accepts the offer right now. */
  tabAccepts: boolean
  onOpen: (chip: Element) => void
  onAccept: () => void
  onRefuse: () => void
}

/** The due date of a new issue: what is sent, blue while it comes from words, and a date its description only offers. */
export function DueFromWords({ now: { due, set, offer }, today, tabAccepts, onOpen, onAccept, onRefuse }: Props) {
  const chip = useRef<HTMLButtonElement>(null)
  // The keyboard was on a part of the offer, which is gone: it goes on from the chip in its place.
  const byKey = useRef(false)
  useLayoutEffect(() => {
    if (byKey.current && !offer) chip.current?.focus()
    byKey.current = false
  }, [offer])
  const answer = (say: () => void) => (e: MouseEvent) => {
    byKey.current = e.detail === 0
    say()
  }
  return (
    <>
      {(due || !offer) && (
        <button ref={chip} className={'chip' + (set ? ' from-words' : due ? '' : ' muted')} data-menu="ni-due" onClick={(e) => onOpen(e.currentTarget)}>
          <Icon name="calendar" />
          {due ? `Due ${label(due, today)}` : 'Due date'}
        </button>
      )}
      {offer && (
        <span className="due-offer" role="group" aria-label="Suggested due date">
          <button type="button" className="due-yes" title="Set due date" aria-label={`Due ${label(offer, today)}? Set it`} onMouseDown={keepFocus} onClick={answer(onAccept)}>
            <Icon name="calendar" />
            <span>Due {label(offer, today)}?</span>
            {tabAccepts && <kbd className="key-hint">Tab</kbd>}
          </button>
          <button type="button" className="due-no" title="Not a due date" aria-label="Not a due date" onMouseDown={keepFocus} onClick={answer(onRefuse)}>
            <Icon name="x" />
          </button>
        </span>
      )}
    </>
  )
}

/** Says a date that words set or offer, once, to who does not see the colour. */
export function DueSaid({ now: { set, offer }, text, today }: { now: DueNow; text: NewIssueText; today: string }) {
  const long = (due: Due) => withTime(longDay(due.day, today), due)
  return (
    <span className="only-said" role="status">
      {set ? `Due date set: ${long(set)}, from “${text[set.field].slice(set.from, set.to)}”` : offer ? `Due date suggested: ${long(offer)}` : ''}
    </span>
  )
}
