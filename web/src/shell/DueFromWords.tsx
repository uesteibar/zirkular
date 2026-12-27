import { useLayoutEffect, useRef, type MouseEvent, type RefObject } from 'react'
import type { Due } from '../ui/dueDate'
import { Icon } from '../ui/icons'
import { dayTitle, longDay } from '../views/daily/days'
import type { DueNow } from './newIssueDue'
import type { RepeatNow } from './newIssueRepeat'
import type { NewIssueText } from './newIssueWords'

const withTime = (day: string, { time }: Due) => (time ? `${day}, ${time}` : day)
const label = (due: Due, today: string) => withTime(dayTitle(due.day, today), due)

/** A press here leaves the caret, and a phone's keyboard, where they are. */
const keepFocus = (e: MouseEvent) => e.preventDefault()

/** With the keyboard, a part of the offer that was pressed is gone after: the focus goes on to the chip in its place. */
function useOfferFocus(chip: RefObject<HTMLButtonElement | null>, offered: boolean) {
  const byKey = useRef(false)
  useLayoutEffect(() => {
    if (byKey.current && !offered) chip.current?.focus()
    byKey.current = false
  }, [chip, offered])
  const answer = (say: () => void) => (e: MouseEvent) => {
    byKey.current = e.detail === 0
    say()
  }
  return answer
}

type Offered = {
  /** What the pair of buttons is, what it asks, and what each of them is called. */
  offer: { group: string; icon: 'calendar' | 'repeat'; asks: string; accept: string; refuse: string }
  /** Whether Tab accepts it right now. */
  tabAccepts: boolean
  onAccept: (e: MouseEvent) => void
  onRefuse: (e: MouseEvent) => void
}

/** What the words of a description only suggest. */
function Offer({ offer, tabAccepts, onAccept, onRefuse }: Offered) {
  return (
    <span className="due-offer" role="group" aria-label={offer.group}>
      <button type="button" className="due-yes" title={offer.accept} aria-label={`${offer.asks} Set it`} onMouseDown={keepFocus} onClick={onAccept}>
        <Icon name={offer.icon} />
        <span>{offer.asks}</span>
        {tabAccepts && <kbd className="key-hint">Tab</kbd>}
      </button>
      <button type="button" className="due-no" title={offer.refuse} aria-label={offer.refuse} onMouseDown={keepFocus} onClick={onRefuse}>
        <Icon name="x" />
      </button>
    </span>
  )
}

type Answers = {
  /** Whether Tab accepts the offer right now. */
  tabAccepts: boolean
  onOpen: (chip: Element) => void
  onAccept: () => void
  onRefuse: () => void
}

/** The due date of a new issue: what is sent, blue while it comes from words, and a date its description only offers. */
export function DueFromWords({ now: { due, set, offer }, today, tabAccepts, onOpen, onAccept, onRefuse }: Answers & { now: DueNow; today: string }) {
  const chip = useRef<HTMLButtonElement>(null)
  const answer = useOfferFocus(chip, !!offer)
  return (
    <>
      {(due || !offer) && (
        <button ref={chip} className={'chip' + (set ? ' from-words' : due ? '' : ' muted')} data-menu="ni-due" onClick={(e) => onOpen(e.currentTarget)}>
          <Icon name="calendar" />
          {due ? `Due ${label(due, today)}` : 'Due date'}
        </button>
      )}
      {offer && (
        <Offer
          offer={{ group: 'Suggested due date', icon: 'calendar', asks: `Due ${label(offer, today)}?`, accept: 'Set due date', refuse: 'Not a due date' }}
          tabAccepts={tabAccepts}
          onAccept={answer(onAccept)}
          onRefuse={answer(onRefuse)}
        />
      )}
    </>
  )
}

type RepeatProps = Answers & { chip: RefObject<HTMLButtonElement | null>; now: RepeatNow }

/** The repeat of a new issue, as the due date: in the server's words, blue while it comes from the text. */
export function RepeatFromWords({ chip, now: { repeat, set, offer }, tabAccepts, onOpen, onAccept, onRefuse }: RepeatProps) {
  const answer = useOfferFocus(chip, !!offer)
  return (
    <>
      {(repeat || !offer) && (
        <button ref={chip} className={'chip' + (set ? ' from-words' : repeat ? '' : ' muted')} data-menu="ni-repeat" title="Repeat" onClick={(e) => onOpen(e.currentTarget)}>
          <Icon name="repeat" />
          {repeat ? repeat.preview.sentence : 'Repeat'}
        </button>
      )}
      {offer && (
        <Offer
          offer={{ group: 'Suggested repeat', icon: 'repeat', asks: `${offer.preview.sentence}?`, accept: 'Set repeat', refuse: 'Not a repeat' }}
          tabAccepts={tabAccepts}
          onAccept={answer(onAccept)}
          onRefuse={answer(onRefuse)}
        />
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

/** The same for a repeat. */
export function RepeatSaid({ now: { repeat, set, offer }, text }: { now: RepeatNow; text: NewIssueText }) {
  return (
    <span className="only-said" role="status">
      {set && repeat ? `Repeat set: ${repeat.preview.sentence}, from “${text[set.field].slice(set.from, set.to)}”` : offer ? `Repeat suggested: ${offer.preview.sentence}` : ''}
    </span>
  )
}
