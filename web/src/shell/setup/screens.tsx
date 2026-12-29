import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useLocation } from 'react-router'
import { useSession } from '../../session'
import { Icon } from '../../ui/icons'
import { TWO_COLUMNS_MIN_PX } from '../../ui/room'
import { goTo } from '../navigator'
import { path } from '../routes'
import { addIssue, copyLine, giveIssues, lineFor, nameProject } from './actions'
import { CopyLine } from './CopyLine'
import { keep } from './device'
import { GO_ON, isQuiet, isSilent, nameOf, quiet, WAY, type At, type SetUp, type Way } from './rules'
import { useCode } from './useCode'
import { useClock } from './useSetUp'

/** An agent that asks its person before it goes on writes nothing here: after this long, its chat is the place to look. */
const LATE_MS = 60_000

const inInbox = (pathname: string) => pathname === path.decisions() || pathname.startsWith(`${path.decisions()}/`)

/** The heading of the open step. */
export function titleOf(s: SetUp, where: At, pathname: string): string {
  const agent = nameOf(s)
  if (isQuiet(s, where)) return quiet(s).title
  if (where === 'ask1') return inInbox(pathname) ? 'This is your Inbox' : `${agent} has a question for you`
  if (where === 'sent1') return isSilent(s) ? `${agent} has not reacted to your answer yet` : 'Your answer is sent'
  return TITLES[where]?.(agent) ?? ''
}

const TITLES: Partial<Record<At, (agent: string) => string>> = {
  name: () => 'What are you working on?',
  paste: () => 'Paste this in your agent’s chat',
  look: () => 'Your agent is here',
  propose: (agent) => `${agent} proposes the first issues`,
  write: () => 'What needs doing?',
}

export const Wait = ({ late, children }: { late?: boolean; children: ReactNode }) => (
  <div className={'su-wait' + (late ? ' late' : '')}>
    <span className="pulse" />
    <span>{children}</span>
  </div>
)

export type WayCard = { way: Way; icon: ReactNode; title: string; text: string }
export type ForkWords = { lead: string; ways: WayCard[] }

const DESKTOP_WORDS: ForkWords = {
  lead: 'Either way you paste one line in your agent’s chat, and nothing starts until you say yes.',
  ways: [
    { way: WAY.agent, icon: <Icon name="sparkles" />, title: 'Let your agent do it', text: 'You paste one line. It proposes issues from what you are working on, and you pick.' },
    { way: WAY.self, icon: <Icon name="user-round" />, title: 'Set it up yourself', text: 'You name a project, connect your agent and write the first issues.' },
  ],
}

/** The question at the start. */
export function Fork({ words = DESKTOP_WORDS }: { words?: ForkWords }) {
  const name = useSession((s) => s.member?.short)
  return (
    <div className="su-fork">
      <h2 tabIndex={-1}>Welcome{name ? `, ${name}` : ''}. Who sets up your workspace?</h2>
      <p>{words.lead}</p>
      {words.ways.map(({ way, icon, title, text }) => (
        <button key={way} className={`su-way ${way}`} onClick={() => keep({ way })}>
          <span className="su-tile">{icon}</span>
          <span className="su-way-text">
            <b>{title}</b>
            <small>{text}</small>
          </span>
          <Icon name="chevron-right" />
        </button>
      ))}
    </div>
  )
}

export const Back = () => (
  <button className="su-link su-back" onClick={() => keep({ way: undefined })}>
    Back
  </button>
)

/** The form that names the first project. */
export function useName() {
  const [name, setName] = useState('')
  const [state, setState] = useState<'' | 'sending' | 'refused'>('')
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!name.trim() || state === 'sending') return
    setState('sending')
    // Taken, the next step is here and this one is gone.
    if (!(await nameProject(name.trim()))) setState('refused')
  }
  return { name, setName, submit, refused: state === 'refused', isOff: !name.trim() || state === 'sending' }
}

export const Refused = () => (
  <p className="su-fine" role="alert">
    Zirkular did not take this name. Try another one.
  </p>
)

function Name() {
  const { name, setName, submit, refused, isOff } = useName()
  return (
    <>
      <p>It becomes your first project: a place for the issues that belong together.</p>
      <form onSubmit={submit}>
        <input className="su-name" aria-label="Project name" placeholder="Ortega Bikes" autoComplete="off" autoFocus value={name} onChange={(e) => setName(e.target.value)} />
        {refused && <Refused />}
        <button className="btn primary su-do" disabled={isOff}>
          Continue
        </button>
      </form>
      <Back />
    </>
  )
}

function Paste({ way }: { way: Way | null }) {
  const { code, copiedAt, stale, failed, retry } = useCode()
  const copy = async () => {
    if (code && (await copyLine(lineFor(code, way)))) keep({ copiedAt: Date.now() })
  }
  return (
    <>
      <p>Your agent keeps working in its own app. Here you see what it does, and it asks you when it needs you.</p>
      {code || !failed ? <Line line={code ? lineFor(code, way) : ''} copied={!!copiedAt} onCopy={copy} /> : <NoCode retry={retry} />}
      {stale && code && !copiedAt && (
        <p className="su-fine" role="status">
          The line from before stopped working. Copy this new one.
        </p>
      )}
      {copiedAt && code ? <WaitForAgent since={copiedAt} /> : <BeforeCopy way={way} />}
      {!copiedAt && <Back />}
    </>
  )
}

const Line = ({ line, copied, onCopy }: { line: string; copied: boolean; onCopy: () => void }) => (
  <div className="su-paste" aria-busy={!line}>
    <span>{line ? <Unbroken line={line} /> : 'Making your line…'}</span>
    <button className="btn primary" disabled={!line} onClick={onCopy}>
      <Icon name={copied ? 'check' : 'copy'} size="sm" />
      {copied ? 'Copied' : 'Copy'}
    </button>
  </div>
)

/** The line with its address in one piece: a code that breaks at its hyphen reads as two. */
export function Unbroken({ line }: { line: string }) {
  const [before, address = '', after] = line.split(/(https?:\/\/\S+)/)
  const code = address.lastIndexOf('/') + 1
  return (
    <>
      {before}
      <b>
        {address.slice(0, code)}
        {/* Where the address has to break, the code goes down whole. */}
        <wbr />
        {address.slice(code)}
      </b>
      {after}
    </>
  )
}

export const NoCode = ({ retry }: { retry: () => void }) => (
  <div className="su-paste failed" role="alert">
    <span>Zirkular could not make your line. Check your connection.</span>
    <button className="btn" onClick={retry}>
      Try again
    </button>
  </div>
)

export function WaitForAgent({ since }: { since: number }) {
  const late = useClock((s) => s.now - since > LATE_MS)
  return <Wait late={late}>{late ? 'Look at its chat: it may be waiting for you to allow something' : 'Waiting for your agent'}</Wait>
}

const BeforeCopy = ({ way }: { way: Way | null }) => (
  <p className="su-fine">Best in a chat that is open in your project’s folder: your agent {way === WAY.self ? 'works there later' : 'reads it to propose issues, and works there later'}.</p>
)

function Look({ s }: { s: SetUp }) {
  return (
    <>
      <p>
        It calls itself <b>{nameOf(s)}</b>. First it looks at what you are working on, and makes a project for it. If it cannot tell, it asks you in its chat.
      </p>
    </>
  )
}

const Propose = () => (
  <>
    <p>An issue is one piece of work. Nothing goes on the board until you pick it.</p>
  </>
)

/** The field for one issue after the other, and the button that gives them to the agent. */
export function useWrite(s: SetUp) {
  const [text, setText] = useState('')
  const [giving, setGiving] = useState(false)
  const add = async (e: FormEvent) => {
    e.preventDefault()
    const title = text.trim()
    if (!title || !s.project) return
    setText('')
    // Not made: they get their words back, unless they wrote others meanwhile.
    if (!(await addIssue(s.project.id, title))) setText((now) => now || title)
  }
  const give = async () => {
    setGiving(true)
    await giveIssues(s)
    setGiving(false)
  }
  return { text, setText, add, give, isOff: !s.written.length || giving }
}

function Write({ s }: { s: SetUp }) {
  const { text, setText, add, give, isOff } = useWrite(s)
  const agent = nameOf(s)
  return (
    <>
      <p>
        Write one thing at a time. Each one becomes an issue in <b>Backlog</b>, where work waits. Nothing starts from there.
      </p>
      <form className="su-add" onSubmit={add}>
        <Icon name="plus" size="sm" />
        <input aria-label="New issue" placeholder="Write it and press Enter" autoComplete="off" autoFocus value={text} onChange={(e) => setText(e.target.value)} />
      </form>
      {s.written.length > 0 && <p>When you have a few, give them to {agent}. It asks you one thing before it starts any.</p>}
      <button className="btn primary su-do" disabled={isOff} onClick={() => void give()}>
        Give them to {agent}
      </button>
    </>
  )
}

/** Whether the Inbox shows the question next to its list. It goes by the room of the page, as the Inbox does. */
function useRoomForTwo() {
  const [fits, setFits] = useState(true)
  useEffect(() => {
    const main = document.getElementById('main')
    if (!main || typeof ResizeObserver === 'undefined') return
    const measure = () => setFits(!main.clientWidth || main.clientWidth >= TWO_COLUMNS_MIN_PX)
    measure()
    const watch = new ResizeObserver(measure)
    watch.observe(main)
    return () => watch.disconnect()
  }, [])
  return fits
}

function FirstQuestion() {
  const { pathname } = useLocation()
  const fits = useRoomForTwo()
  const list = path.decisions()
  if (!inInbox(pathname)) {
    return (
      <>
        <p>When an agent needs you, it asks in your Inbox. That is the only place you have to watch.</p>
        <button className="btn primary su-do" onClick={() => goTo(list)}>
          Open Inbox
        </button>
      </>
    )
  }
  return (
    <>
      <p>Questions from your agents wait here until you answer. {fits || pathname !== list ? 'Pick what you want and send your answer.' : 'Open this one.'}</p>
    </>
  )
}

function Sent({ s }: { s: SetUp }) {
  if (isSilent(s)) {
    return (
      <>
        <p>Its chat may have stopped. Paste this there and it goes on from here.</p>
        <CopyLine line={GO_ON} />
      </>
    )
  }
  return (
    <>
      <p>{nameOf(s)} puts the issues on your board. You do not have to repeat it in its chat.</p>
      <Wait>Waiting for {nameOf(s)}</Wait>
    </>
  )
}

function Quiet({ s }: { s: SetUp }) {
  const { text, line } = quiet(s)
  return (
    <>
      <p>{text}</p>
      <CopyLine line={line} />
    </>
  )
}

/** What the open step of the panel shows. */
export function Screen({ s, where }: { s: SetUp; where: At }) {
  if (isQuiet(s, where)) return <Quiet s={s} />
  if (where === 'name') return <Name />
  if (where === 'paste') return <Paste way={s.way} />
  if (where === 'look') return <Look s={s} />
  if (where === 'propose') return <Propose />
  if (where === 'write') return <Write s={s} />
  if (where === 'ask1') return <FirstQuestion />
  if (where === 'sent1') return <Sent s={s} />
  return null
}

/** Gives the focus to a new step when the control that led to it is gone. A step with a field takes it there. */
export function useStepFocus(title: string) {
  const ref = useRef<HTMLElement>(null)
  useEffect(() => {
    if (document.activeElement && document.activeElement !== document.body) return
    ref.current?.querySelector<HTMLElement>('h2')?.focus({ preventScroll: true })
  }, [title])
  return ref
}
