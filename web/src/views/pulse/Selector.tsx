import { useEffect, useRef, useState, type ReactNode } from 'react'
import { useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { Icon } from '../../ui/icons'
import { closeMenu, menuSig, openMenu, type MenuItem } from '../../ui/menu'
import { AvById } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { useSheetEntry } from '../../ui/sheetEntry'
import { isMobile } from '../../ui/state'
import { ALL_LABEL } from '../scope/scope'
import { everyoneLabel, finishedLabel, known, menuChoices, PERIOD, pickedMoment, pictured, sinceStart, sinceWords, SLOT, type FilterSlot, type PulseAnswer, type PulseChoice, type Slot, type Spoken } from './pulse'
import { dropSince, endSince, openSince, useSinceDraft } from './sinceDraft'
import { SincePicker } from './SincePicker'
import { clearPicks, pickPeriod, togglePick, usePulse } from './store'

const LABEL: Record<Slot, string> = { period: 'Period', members: 'Members', projects: 'Projects' }
const YOU = 'You'
const SINCE_UNPICKED = 'Since a time…'
/** Menus with more rows than this get a field that filters them by name. */
export const ROWS_WITHOUT_SEARCH = 8

const ALL_ID = 'all'
const ALL: Record<FilterSlot, { label: (c: PulseAnswer['choices']) => string; icon: string; finished: (c: PulseAnswer['choices']) => number }> = {
  projects: { label: () => ALL_LABEL, icon: 'layers', finished: (c) => c.all_projects },
  members: { label: everyoneLabel, icon: 'users', finished: (c) => c.everyone },
}

const MENU_SIG = 'pulse'
const MENU_STATE = 'pulseMenu'
const sigOf = (slot: Slot) => `${MENU_SIG}:${slot}`

/** A small picture beside words. It takes its size from them. */
const Tile = ({ children }: { children: ReactNode }) => <span className="pu-tile">{children}</span>

/** A clock that shows a time of the day. */
function ClockTile({ at }: { at: number }) {
  const d = new Date(at)
  const minutes = d.getMinutes()
  return (
    <Tile>
      <svg className="pu-clock" viewBox="0 0 24 24" aria-hidden="true">
        <circle cx="12" cy="12" r="8.6" />
        <path d="M12 12V8.4" transform={`rotate(${(d.getHours() % 12) * 30 + minutes / 2} 12 12)`} />
        <path d="M12 12V6.6" transform={`rotate(${minutes * 6} 12 12)`} />
      </svg>
    </Tile>
  )
}

const WeekTile = () => (
  <Tile>
    <span className="pu-week" aria-hidden="true">
      7
    </span>
  </Tile>
)

function PeriodTile({ id, answer }: { id: string; answer: PulseAnswer }) {
  if (id === PERIOD.week) return <WeekTile />
  const since = answer.periods.find((p) => p.id === id)?.since
  if (id === PERIOD.since) return <ClockTile at={answer.since} />
  return <ClockTile at={id === PERIOD.left && since ? since : answer.until} />
}

export const ChoiceTile = ({ slot, id }: { slot: FilterSlot; id: string }) => (
  <Tile>
    {slot === SLOT.members ? (
      <AvById id={id} />
    ) : (
      <span className="pu-proj">
        <ProjectIcon id={id} />
      </span>
    )}
  </Tile>
)

function Tiles({ slot, ids, answer }: { slot: Slot; ids?: string[]; answer: PulseAnswer }) {
  if (slot === SLOT.period) return <PeriodTile id={answer.period.id} answer={answer} />
  return pictured(answer.selected[slot], answer.choices[slot], ids).map((id) => <ChoiceTile key={id} slot={slot} id={id} />)
}

/** The rows of a menu that takes several picks, the row for all of them first. */
function filterRows(slot: FilterSlot, answer: PulseAnswer, choices: PulseChoice[]): MenuItem[] {
  const me = useSession.getState().member?.id
  const all = ALL[slot]
  return [
    { id: ALL_ID, label: all.label(answer.choices), sub: finishedLabel(all.finished(answer.choices)), lead: <Icon name={all.icon} /> },
    ...choices.map((c) => ({
      id: c.id,
      label: c.id === me ? YOU : c.name,
      search: [c.name, c.key].filter(Boolean).join(' '),
      sub: finishedLabel(c.finished),
      lead: <ChoiceTile slot={slot} id={c.id} />,
    })),
  ]
}

/** The row of a moment of the reader's own. It follows the picker while the moment moves. */
function sinceRow(answer: PulseAnswer): MenuItem {
  const now = Date.now()
  const picked = pickedMoment(usePulse.getState().picks.period, now)
  const draft = useSinceDraft.getState()
  const at = draft.changed || picked === null ? draft.at : picked
  return {
    id: PERIOD.since,
    label: at === null ? SINCE_UNPICKED : `Since ${sinceWords(at, now)}`,
    lead: <ClockTile at={at ?? sinceStart(answer.since, now)} />,
    stays: true,
  }
}

const periodRows = (answer: PulseAnswer): MenuItem[] => [
  ...answer.periods.map(({ id, text }) => ({ id, label: text, lead: <PeriodTile id={id} answer={answer} /> })),
  sinceRow(answer),
]

/** What the page holds for a menu, read when the menu draws: a pick shows its check before the server answers. */
function filterMenu(slot: FilterSlot, first: PulseAnswer) {
  let choices: PulseChoice[] = []
  const rows = () => {
    const answer = usePulse.getState().answer ?? first
    choices = menuChoices(choices, answer.choices[slot])
    return filterRows(slot, answer, choices)
  }
  return {
    multi: true,
    itemsNow: rows,
    onItemsChange: (changed: () => void) => usePulse.subscribe(changed),
    selected: () => {
      const now = known(usePulse.getState().picks[slot], useReplica.getState().view[slot])
      return now.length ? now : [ALL_ID]
    },
    onPick: (id: string) => {
      if (id !== ALL_ID) return togglePick(slot, id)
      clearPicks(slot)
      closeMenu()
    },
  }
}

const periodMenu = (answer: PulseAnswer) => ({
  itemsNow: () => periodRows(answer),
  onItemsChange: (changed: () => void) => useSinceDraft.subscribe(changed),
  selected: () => {
    const { period } = usePulse.getState().picks
    if (useSinceDraft.getState().at !== null) return [PERIOD.since]
    return [answer.periods.some((p) => p.id === period) ? period : answer.period.id]
  },
  onPick: (id: string) => {
    if (id !== PERIOD.since) {
      dropSince()
      return pickPeriod(id)
    }
    if (useSinceDraft.getState().at !== null) return
    openSince(answer.since, Date.now(), true)
    // The row was chosen: the keyboard goes on in the picker, once it is drawn.
    requestAnimationFrame(() => document.querySelector<HTMLElement>('.menu-foot [data-foot-focus]')?.focus({ preventScroll: true }))
  },
  footer: () => (useSinceDraft.getState().at === null ? null : <SincePicker />),
  onEscape: dropSince,
  startOnSelected: true,
})

/** With a picked moment the menu opens with its picker, and nothing has changed yet. */
function showPicked() {
  dropSince()
  const now = Date.now()
  const picked = pickedMoment(usePulse.getState().picks.period, now)
  if (picked !== null) openSince(picked, now, false)
}

/** Opens the menu of a selector: under its words, or as a sheet on a phone. */
export function useSelectorMenu(answer: PulseAnswer) {
  // Back discards, as it does for the due date picker.
  const entry = useSheetEntry(MENU_STATE, () => {
    if (!menuSig()?.startsWith(MENU_SIG)) return
    dropSince()
    closeMenu()
  })
  return (slot: Slot, anchor: HTMLElement) => {
    const sheet = isMobile()
    if (slot === SLOT.period) showPicked()
    const menu = slot === SLOT.period ? periodMenu(answer) : filterMenu(slot, answer)
    const items = menu.itemsNow()
    openMenu(anchor, {
      sig: sigOf(slot),
      kind: 'pick',
      title: LABEL[slot],
      items,
      search: items.length > ROWS_WITHOUT_SEARCH,
      ...menu,
      onClose: () => {
        const moment = slot === SLOT.period ? endSince() : null
        if (moment !== null) pickPeriod(String(moment))
        if (sheet) entry.leave()
        else anchor.focus({ preventScroll: true })
      },
    })
    if (sheet && menuSig() === sigOf(slot)) entry.enter()
  }
}

/** Words that come in softly when they replace others, and are just there when the page opens. */
function Fresh({ soft, children }: { soft: boolean; children: ReactNode }) {
  const [enters] = useState(soft)
  return <span className={'pu-face' + (enters ? ' enters' : '')}>{children}</span>
}

/** A part of the sentence that is also a menu: its pictures, its words, and what must stay beside them. */
export function Selector({ slot, words, answer, onOpen }: { slot: Slot; words: Spoken; answer: PulseAnswer; onOpen: (slot: Slot, anchor: HTMLElement) => void }) {
  const shown = useRef(false)
  useEffect(() => {
    shown.current = true
  }, [])
  return (
    <span className="pu-nb">
      <button type="button" className="pu-sel" aria-haspopup="listbox" aria-label={`${LABEL[slot]}: ${words.text}`} onClick={(e) => onOpen(slot, e.currentTarget)}>
        <Fresh key={words.text} soft={shown.current}>
          <span className="pu-tiles">
            <Tiles slot={slot} ids={words.ids} answer={answer} />
          </span>
          <span className="pu-words">{words.text}</span>
        </Fresh>
        <Icon name="chevron-down" />
      </button>
      {words.tail}
    </span>
  )
}
