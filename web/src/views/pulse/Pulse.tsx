import { useRef, useState } from 'react'
import { useReplica } from '../../replica/store'
import { path } from '../../shell/routes'
import { NewIssueButton, Topbar } from '../../shell/Topbar'
import { Icon } from '../../ui/icons'
import { AvById } from '../../ui/people'
import { useSheetEntry } from '../../ui/sheetEntry'
import { isMobile, usePhone } from '../../ui/state'
import { useNow } from '../../ui/time'
import { useKeptScroll } from '../inbox/SegmentBar'
import { usePulseFeed } from './feed'
import { known, offlineLabel, whenLabel, type FactKind, type Piece, type PulseAnswer, type PulseFact, type PulseMember } from './pulse'
import { Selector, useSelectorMenu } from './Selector'
import { InlineIssues, IssueSheet, openedIn, OpenedIssues, Sentence, type Opened } from './Sentence'
import { refreshPulse, showOnly, usePulse } from './store'

const FACT_ICON: Record<FactKind, string> = {
  activity: 'activity',
  review: 'undo-2',
  slow: 'gauge',
  now: 'circle-dot',
  blocked: 'ban',
  waiting: 'pause',
  needs_you: 'split',
}

const HEADLINE = 'headline'
const LIST_STATE = 'pulseIssues'

/** `/pulse`: what happened in this workspace, said in sentences. Its three selectors are words of the first one. */
export function Pulse() {
  usePulseFeed()
  const answer = usePulse((s) => s.answer)
  const offline = usePulse((s) => s.offline)
  const failed = usePulse((s) => s.failed)
  const now = useNow()
  return (
    <>
      <Topbar
        crumbs={
          <>
            <b>Pulse</b>
            <span className="pu-offline" role="status">
              {offline && answer && offlineLabel(answer.until, now)}
            </span>
          </>
        }
        root
        right={<NewIssueButton iconOnly />}
      />
      {answer ? <PulsePage answer={answer} /> : (offline || failed) && <Unread offline={offline} />}
    </>
  )
}

/** The first answer did not come, and there is none from before. */
function Unread({ offline }: { offline: boolean }) {
  return (
    <div className="content">
      <div className="empty" role="alert">
        <div>
          <Icon name="activity" />
          <h2>{offline ? 'You are offline' : 'Cannot load the Pulse'}</h2>
          <p>{offline ? 'The Pulse shows here once you are back.' : 'The server did not answer as expected.'}</p>
          <button type="button" className="btn" onClick={() => void refreshPulse()}>
            Try again
          </button>
        </div>
      </div>
    </div>
  )
}

export function PulsePage({ answer }: { answer: PulseAnswer }) {
  const [opened, setOpened] = useState<Opened>(null)
  const openMenu = useSelectorMenu(answer)
  const list = useRef<HTMLDivElement>(null)
  useKeptScroll(path.pulse, list)
  const entry = useSheetEntry(LIST_STATE, () => setOpened(null))
  const now = useNow()

  const toggle = (at: NonNullable<Opened>) => {
    if (opened?.sentence === at.sentence && opened.piece === at.piece) return setOpened(null)
    setOpened(at)
    if (isMobile()) entry.enter()
  }
  const closeList = () => {
    if (!entry.leave()) setOpened(null)
  }

  return (
    <OpenedIssues.Provider value={{ opened, toggle }}>
      <div className="content" ref={list}>
        <div className="pu">
          <h1 className="pu-headline">
            <Sentence id={HEADLINE} pieces={answer.headline.pieces} selector={(p) => <Selector key={p.slot} slot={p.slot!} words={p} answer={answer} onOpen={openMenu} />} />
          </h1>
          <Listed id={HEADLINE} pieces={answer.headline.pieces} onClose={closeList} />
          {answer.members.map((m) => (
            <Person key={m.id} member={m} now={now} onCloseList={closeList} onOnly={() => list.current?.scrollTo({ top: 0 })} />
          ))}
          {!answer.members.length && <p className="pu-empty">Nobody changed anything here in this period.</p>}
          <Quiet members={answer.quiet} now={now} />
        </div>
      </div>
    </OpenedIssues.Provider>
  )
}

/** The issues of the words that are open in a sentence: under it on a desktop, in a sheet on a phone. */
function Listed({ id, pieces, onClose }: { id: string; pieces: Piece[]; onClose: () => void }) {
  const phone = usePhone()
  return (
    <OpenedIssues.Consumer>
      {({ opened }) => {
        const list = openedIn(opened, id, pieces)
        if (!list) return null
        return phone ? <IssueSheet {...list} onClose={onClose} /> : <InlineIssues keys={list.keys} />
      }}
    </OpenedIssues.Consumer>
  )
}

function Person({ member: m, now, onCloseList, onOnly }: { member: PulseMember; now: number; onCloseList: () => void; onOnly: () => void }) {
  const picked = usePulse((s) => s.picks.members)
  const members = useReplica((s) => s.view.members)
  const shown = known(picked, members)
  const alone = shown.length === 1 && shown[0] === m.id
  const name = m.you ? 'You' : m.name
  const result = `${m.id}:result`
  return (
    <section className="pu-person" aria-label={name}>
      <AvById id={m.id} size="s28" />
      <div className="pu-said">
        <div className="pu-result">
          <button
            type="button"
            className="pu-name"
            aria-pressed={alone}
            title={alone ? 'Show everyone' : `Show only ${name}`}
            onClick={() => {
              showOnly(m.id)
              onOnly()
            }}
          >
            {name}
          </button>{' '}
          <Sentence id={result} pieces={m.result.pieces} />
          {m.last_at !== null && (
            <>
              {/* A wide space, not a margin: it goes away when the time starts a line. */}
              <span className="pu-gap"> </span>
              <time dateTime={new Date(m.last_at).toISOString()}>{whenLabel(m.last_at, now)}</time>
            </>
          )}
        </div>
        <Listed id={result} pieces={m.result.pieces} onClose={onCloseList} />
        {m.facts.length > 0 && (
          <ul className="pu-facts">
            {m.facts.map((f, i) => (
              <Fact key={i} id={`${m.id}:${i}`} fact={f} onCloseList={onCloseList} />
            ))}
          </ul>
        )}
      </div>
    </section>
  )
}

function Fact({ id, fact, onCloseList }: { id: string; fact: PulseFact; onCloseList: () => void }) {
  return (
    <li className={fact.kind === 'needs_you' ? 'hot' : undefined}>
      <Icon name={FACT_ICON[fact.kind]} />
      <div>
        <Sentence id={id} pieces={fact.pieces} starts />
        <Listed id={id} pieces={fact.pieces} onClose={onCloseList} />
      </div>
    </li>
  )
}

/** Who did nothing in the period, and when they last did. */
function Quiet({ members, now }: { members: PulseAnswer['quiet']; now: number }) {
  if (!members.length) return null
  return (
    <p className="pu-quiet">
      Quiet: {members.map((q) => `${q.name}, last seen ${whenLabel(q.last_at, now)}`).join('\u00a0· ')}.
    </p>
  )
}
