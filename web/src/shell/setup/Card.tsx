import { useEffect, useRef, useState } from 'react'
import { Icon } from '../../ui/icons'
import { openMenu, type MenuItem } from '../../ui/menu'
import { GET_STARTED, HIDE_STEPS } from '../getStarted'
import { hideSteps } from '../useGetStarted'
import { closeSteps, copyLine, openRow } from './actions'
import { CopyLine } from './CopyLine'
import { focusWorkspaceButton } from './fold'
import { after, rows, type Row } from './rules'
import type { SetUpNow } from './useSetUp'

const ALL_SET = 'You are set up'
/** At the end the four ticks show for a moment, then they give way to the last words: a small window has no room for both. */
const TICKS_MS = 2_600
const ROW = 'step:'
const HIDE_ROW = 'hide'
const DONE_ROW = 'done'

function hide() {
  hideSteps()
  focusWorkspaceButton()
}

function done() {
  closeSteps()
  focusWorkspaceButton()
}

/** The steps at the bottom of the sidebar: the card, or one button when the sidebar is folded. */
export function SetUpCard({ now }: { now: SetUpNow }) {
  const { s, where } = now
  const all = rows(s)
  const ended = where === 'end'
  const over = useOver(ended)
  const current = all.find((r) => r.state === 'next' || r.state === 'busy')
  return (
    <>
      <section className="gs-card su-card" aria-label={GET_STARTED}>
        <div className="gs-head">
          <h2 tabIndex={-1}>{ended ? ALL_SET : GET_STARTED}</h2>
          <button className="icon-btn ghost" aria-label="Hide" data-tip={HIDE_STEPS} onClick={ended ? done : hide}>
            <Icon name="x" size="sm" />
          </button>
        </div>
        {over ? <LastWords text={after(s)} /> : <Rows rows={all} now={now} />}
      </section>
      <button className="nav-item gs-rail" aria-haspopup="menu" aria-label={GET_STARTED} data-tip={GET_STARTED} data-tip-side="right" onClick={(e) => openRowsMenu(e.currentTarget, now)}>
        <Icon name="list-checks" />
        <i className="gs-dot" />
      </button>
      <p className="only-said" role="status">
        {ended ? `${ALL_SET}. ${after(s)}` : current && said(current)}
      </p>
    </>
  )
}

/** A row as sentences, for whoever hears it. */
const said = ({ text, detail }: Row) => `${text}${text.endsWith('?') ? '' : '.'} ${detail ?? ''}`

function useOver(ended: boolean) {
  const [over, setOver] = useState(false)
  useEffect(() => {
    if (!ended) return setOver(false)
    const timer = setTimeout(() => setOver(true), TICKS_MS)
    return () => clearTimeout(timer)
  }, [ended])
  return over
}

const LastWords = ({ text }: { text: string }) => (
  <div className="su-end">
    <p>{text}</p>
    <button className="btn primary" onClick={done}>
      Done
    </button>
  </div>
)

function Rows({ rows, now }: { rows: Row[]; now: SetUpNow }) {
  // A step ticked before the card showed stays still.
  const before = useRef(rows.map((r) => r.state === 'done'))
  return rows.map((row, n) => (
    <div key={n}>
      <Step row={row} isNew={!before.current[n]} onOpen={() => openRow(now, row.opens!)} />
      {row.detail && <p className="su-detail">{row.detail}</p>}
      {row.copy && <CopyLine line={row.copy} />}
    </div>
  ))
}

/** One step: a button where it leads somewhere, else only its name. */
function Step({ row, isNew, onOpen }: { row: Row; isNew: boolean; onOpen: () => void }) {
  const isDone = row.state === 'done'
  const face = (
    <>
      <i className={isDone && isNew ? 'gs-new' : ''}>{isDone && <Icon name="check" />}</i>
      <span>
        {row.text}
        {isDone && <span className="only-said">, done</span>}
      </span>
    </>
  )
  if (!row.opens) return <div className={`gs-step ${row.state}`}>{face}</div>
  return (
    <button className={`gs-step ${row.state}`} onClick={onOpen}>
      {face}
      <Icon name="chevron-right" size="sm" className="su-go" />
    </button>
  )
}

const LEADS = { done: 'check', next: 'arrow-right', busy: 'circle-dot', todo: 'minus' } as const

/** The rows of the card, as a menu. A row with a line to paste copies it. */
export function rowItems(now: SetUpNow): MenuItem[] {
  const ended = now.where === 'end'
  const items = rows(now.s).map((row, n) => ({
    id: ROW + n,
    label: row.text,
    sub: row.copy ? `${row.detail} “${row.copy}”` : row.detail,
    wraps: true,
    lead: <Icon name={LEADS[row.state]} size="sm" />,
    disabled: !row.opens && !row.copy,
  }))
  if (ended) return [...items, { id: DONE_ROW, label: 'Done', sub: after(now.s), wraps: true, divided: true }]
  return [...items, { id: HIDE_ROW, label: HIDE_STEPS, lead: <Icon name="x" size="sm" />, divided: true }]
}

function pickRow(now: SetUpNow, id: string) {
  if (id === HIDE_ROW) return hide()
  if (id === DONE_ROW) return done()
  const row = rows(now.s)[Number(id.slice(ROW.length))]
  if (row?.opens) openRow(now, row.opens)
  else if (row?.copy) void copyLine(row.copy)
}

function openRowsMenu(anchor: Element, now: SetUpNow) {
  openMenu(anchor, { sig: 'get-started', kind: 'pick', title: now.where === 'end' ? ALL_SET : GET_STARTED, search: false, items: rowItems(now), selected: () => [], onPick: (id) => pickRow(now, id) })
}
