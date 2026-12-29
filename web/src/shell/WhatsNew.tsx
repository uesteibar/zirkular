import { useLayoutEffect, useRef, useState, type CSSProperties } from 'react'
import { Icon } from '../ui/icons'
import type { MenuItem } from '../ui/menu'
import { Panel } from '../ui/popover'
import type { Item, News, Source } from './news'
import { ReleaseNotes, releaseTitle } from './ReleaseNotes'
import { closeWhatsNew, hasReleases, markAllSeen, openWhatsNew, useAskForReleases, useCard, useWhatsNew } from './useWhatsNew'

const WHATS_NEW = 'What’s new'
const ROW = 'whats-new'

/** The row of the account menu and of a phone's More menu; none while no list is known. */
export const whatsNewItems = (): MenuItem[] => (hasReleases() ? [{ id: ROW, label: WHATS_NEW, lead: <Icon name="gift" size="sm" /> }] : [])

/** Whether the picked row was that one, and opened the list. */
export function pickWhatsNew(row: string): boolean {
  if (row !== ROW) return false
  openWhatsNew()
  return true
}

const NAMES: Record<Source, string> = { server: 'Version', mac: 'Mac app' }

const Notes = ({ items }: { items: Item[] }) =>
  items.map(({ source, release }) => <ReleaseNotes key={source + release.version} title={releaseTitle(NAMES[source], release)} release={release} />)

function List({ list, earlier }: Pick<News, 'list' | 'earlier'>) {
  const [all, setAll] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const showAll = () => {
    setAll(true)
    // The button goes, and the focus with it.
    box.current?.focus({ preventScroll: true })
  }
  return (
    <>
      {/* A phone's sheet has its own heading. */}
      <h2 className="wn-title">{WHATS_NEW}</h2>
      {/* Takes the focus, so that the keyboard scrolls it. */}
      <div ref={box} className="wn-list" tabIndex={0}>
        <Notes items={list} />
        {all && <Notes items={earlier} />}
        {!all && earlier.length > 0 && (
          <button className="wn-earlier" onClick={showAll}>
            Earlier versions
          </button>
        )}
      </div>
    </>
  )
}

function Card({ card: { item, title, text } }: { card: NonNullable<News['card']> }) {
  return (
    <section className="wn-card" aria-label={WHATS_NEW}>
      <button className="wn-open" aria-haspopup="dialog" onClick={openWhatsNew}>
        <span>
          {WHATS_NEW} in {item.source === 'mac' && `${NAMES.mac} `}
          {item.release.version}
        </span>
        <b>{title}</b>
        <span className="wn-more">{text}</span>
      </button>
      <button className="icon-btn ghost" aria-label="Dismiss" onClick={markAllSeen}>
        <Icon name="x" size="sm" />
      </button>
    </section>
  )
}

/** The height of the sidebar's foot, which the card stands on; 0 on a phone, where the sidebar is not drawn. */
function useFootHeight() {
  const [height, setHeight] = useState(0)
  useLayoutEffect(() => {
    const foot = document.querySelector<HTMLElement>('.side-foot')
    if (!foot) return
    const measure = () => setHeight(foot.offsetHeight)
    measure()
    const watch = new ResizeObserver(measure)
    watch.observe(foot)
    return () => watch.disconnect()
  }, [])
  return height
}

/** What is new after an update: a small card over the foot of the sidebar or over a phone's tab bar, and the list it opens there. */
export function WhatsNewHost() {
  useAskForReleases()
  const place = useRef<HTMLDivElement>(null)
  const foot = useFootHeight()
  const card = useCard()
  const opened = useWhatsNew((s) => s.opened)
  return (
    <div ref={place} className="wn-place" style={{ '--foot': `${foot}px` } as CSSProperties}>
      {!opened && card && <Card card={card} />}
      {opened && (
        <Panel anchor={place} title={WHATS_NEW} onClose={closeWhatsNew} className="wn-panel" above>
          <List {...opened} />
        </Panel>
      )}
    </div>
  )
}
