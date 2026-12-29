// The first steps on a phone: a page of their own, over the page area. What it says goes by the same rules as the panel
// and the card of a computer.
import { useEffect, useLayoutEffect } from 'react'
import { useSession } from '../../session'
import { Icon, GLYPHS, StatusIcon } from '../../ui/icons'
import { LAYER } from '../../ui/layers'
import { trackKeyboard } from '../../ui/viewport'
import { GET_STARTED } from '../getStarted'
import { goTo } from '../navigator'
import { path } from '../routes'
import { closeSteps, dismissPage, leavePage, lineFor, openRow } from './actions'
import { keep, useKept } from './device'
import { after, isQuiet, nameOf, rowOf, rows, WAY, type At, type Opens, type Row, type SetUp } from './rules'
import { ALL_DONE } from './row'
import { Back, Fork, NoCode, Refused, useName, useStepFocus, useWrite, Wait, WaitForAgent, type ForkWords } from './screens'
import { SendLine } from './SendLine'
import { useCode } from './useCode'
import type { SetUpNow } from './useSetUp'

const Orbit = () => <svg viewBox="0 0 20 20" aria-hidden="true" dangerouslySetInnerHTML={{ __html: GLYPHS.orbit! }} />

const WORDS: ForkWords = {
  lead: 'Either way you send one line to your agent, and nothing starts until you say yes.',
  ways: [
    { way: WAY.agent, icon: <Orbit />, title: 'Let your agent do it', text: 'It proposes issues from what you are working on, and you pick.' },
    { way: WAY.self, icon: <Icon name="user-round" />, title: 'Set it up yourself', text: 'You name a project, connect your agent and write the first issues.' },
  ],
}

const TITLES: Partial<Record<At, string>> = {
  name: 'What are you working on?',
  paste: 'Send this to your agent',
  write: 'What needs doing?',
  ask1: 'Pick your first issues',
}

/** The heading of the page: the question, the open step, or the end. */
function headingOf(s: SetUp, where: At, name: string | undefined): string {
  if (where === 'fork') return `Welcome${name ? `, ${name}` : ''}. Who sets up your workspace?`
  if (where === 'end') return ALL_DONE
  return (!isQuiet(s, where) && TITLES[where]) || rows(s)[rowOf(where)]!.text
}

export function SetUpPage({ now }: { now: SetUpNow }) {
  const { s, where } = now
  const name = useSession((x) => x.member?.short)
  const title = headingOf(s, where, name)
  const ref = usePage(title)
  return (
    <section ref={ref} className="su-page" aria-label={GET_STARTED}>
      <header>
        <b>{GET_STARTED}</b>
        <button onClick={dismissPage}>{where === 'fork' ? 'Skip' : 'Close'}</button>
      </header>
      <div className="su-page-body">
        {where === 'fork' && <Fork words={WORDS} />}
        {where === 'end' && <End s={s} />}
        {where !== 'fork' && where !== 'end' && <Steps now={now} title={title} />}
      </div>
      <p className="only-said" role="status">
        {title}
      </p>
    </section>
  )
}

/** Where the focus goes when the page goes: where they were, or the More tab, which has its row. */
function focusBack(page: HTMLElement, from: Element | null) {
  const at = document.activeElement
  if (at && at !== document.body && !page.contains(at)) return
  const was = from instanceof HTMLElement && from.isConnected && from !== document.body && !from.closest(LAYER) ? from : null
  ;(was ?? document.querySelector<HTMLElement>('.tabbar button'))?.focus({ preventScroll: true })
}

/** While the page is open, what is under it is out of reach, its heading has the focus, and it ends above the keyboard. */
function usePage(title: string) {
  const ref = useStepFocus(title)
  useLayoutEffect(() => {
    const page = ref.current!
    const from = document.activeElement
    const main = document.getElementById('main')
    main?.setAttribute('inert', '')
    const untrack = trackKeyboard(page)
    page.querySelector<HTMLElement>('h2')?.focus({ preventScroll: true })
    return () => {
      untrack()
      main?.removeAttribute('inert')
      focusBack(page, from)
    }
  }, [ref])
  useKeepInView()
  return ref
}

/** The keyboard takes room from below: the field they type in stays in sight. */
function useKeepInView() {
  useEffect(() => {
    const view = window.visualViewport
    if (!view) return
    const show = () => document.activeElement?.closest('.su-page input') && document.activeElement.scrollIntoView({ block: 'nearest' })
    view.addEventListener('resize', show)
    return () => view.removeEventListener('resize', show)
  }, [])
}

/** The four steps: those behind and ahead by their name, the one they are in open. */
function Steps({ now, title }: { now: SetUpNow; title: string }) {
  return (
    <>
      <ol className="su-page-steps">
        {rows(now.s).map((row, n) => (
          <Step key={n} now={now} row={row} n={n} title={title} />
        ))}
      </ol>
      <BackUnder where={now.where} />
    </>
  )
}

function Step({ now, row, n, title }: { now: SetUpNow; row: Row; n: number; title: string }) {
  if (n !== rowOf(now.where)) {
    const isDone = row.state === 'done'
    return (
      <li className={isDone ? 'done' : undefined}>
        <i>{isDone ? <Icon name="check" /> : n + 1}</i>
        <span>{row.text}</span>
      </li>
    )
  }
  return (
    <li className="su-now" aria-current="step">
      <i>{n + 1}</i>
      <div key={title}>
        <h2 tabIndex={-1}>{title}</h2>
        <Open now={now} row={row} />
      </div>
    </li>
  )
}

/** Back to the step before, for as long as no line is sent. */
function BackUnder({ where }: { where: At }) {
  const sent = !!useKept()?.copiedAt
  return where === 'name' || (where === 'paste' && !sent) ? <Back /> : null
}

/** What the open step shows: its own screen for the first ones, and the words of the card after. */
function Open({ now, row }: { now: SetUpNow; row: Row }) {
  const { s, where } = now
  if (isQuiet(s, where)) return <Later now={now} row={row} />
  if (where === 'name') return <Name />
  if (where === 'paste') return <Paste s={s} />
  if (where === 'look') return <Look s={s} />
  if (where === 'propose') return <Propose s={s} />
  if (where === 'write') return <Write s={s} />
  if (where === 'ask1') return <FirstQuestion s={s} />
  return <Later now={now} row={row} />
}

function Name() {
  const { name, setName, submit, refused, isOff } = useName()
  return (
    <>
      <p>Name what you work on. It becomes your first project: a place for the issues that belong together.</p>
      <form onSubmit={submit}>
        <input aria-label="Project name" placeholder="Ortega Bikes" autoComplete="off" enterKeyHint="done" value={name} onChange={(e) => setName(e.target.value)} />
        {refused && <Refused />}
        <button className="btn primary su-wide" disabled={isOff}>
          Continue
        </button>
      </form>
    </>
  )
}

function Paste({ s }: { s: SetUp }) {
  const { code, copiedAt, stale, failed, retry } = useCode()
  const isSent = () => keep({ copiedAt: Date.now() })
  return (
    <>
      <p>
        {stale && !copiedAt
          ? 'The first line ran out. This is a new one: send it again, and paste it in your agent’s chat.'
          : 'It works on a computer, so send this line there, for example in a message to yourself. Then paste it in your agent’s chat.'}
      </p>
      {code || !failed ? <SendLine line={code ? lineFor(code, s.way) : ''} onSent={isSent} /> : <NoCode retry={retry} />}
      {copiedAt && code && <WaitForAgent since={copiedAt} />}
      <p className="su-fine">
        The line works for 10 minutes. {copiedAt ? 'You can close this page: it goes on when your agent is in.' : 'At your computer now? Open Zirkular there, and go on with these steps.'}
      </p>
    </>
  )
}

const Look = ({ s }: { s: SetUp }) => (
  <>
    <p>
      <b>{nameOf(s)}</b> is here. First it looks at what you are working on. If it cannot tell, it asks you in its chat.
    </p>
    <Wait>{nameOf(s)} looks around</Wait>
  </>
)

const Propose = ({ s }: { s: SetUp }) => (
  <>
    <p>{nameOf(s)} proposes them. An issue is one piece of work. Nothing goes on the board until you pick it.</p>
    <Wait>{nameOf(s)} writes its proposals</Wait>
  </>
)

function Write({ s }: { s: SetUp }) {
  const { text, setText, add, give, isOff } = useWrite(s)
  const agent = nameOf(s)
  return (
    <>
      <p>
        Write one thing at a time. Each becomes an issue in <b>Backlog</b>, where work waits. Nothing starts from there.
      </p>
      <ul>
        {s.written.map((issue) => (
          <li key={issue.key}>
            <StatusIcon status={issue.status} />
            {issue.title}
          </li>
        ))}
      </ul>
      <form className="su-add" onSubmit={add}>
        <input aria-label="New issue" placeholder="What needs doing?" autoComplete="off" enterKeyHint="done" value={text} onChange={(e) => setText(e.target.value)} />
        {/* The focus stays in the field, and with it the keyboard. */}
        <button aria-label="Add" onPointerDown={(e) => e.preventDefault()}>
          <Icon name="plus" />
        </button>
      </form>
      {s.written.length > 0 && <p className="su-fine">{agent} asks you one thing before it starts any.</p>}
      <button className="btn primary su-wide" disabled={isOff} onClick={() => void give()}>
        Give them to {agent}
      </button>
    </>
  )
}

const FirstQuestion = ({ s }: { s: SetUp }) => (
  <>
    <p>
      {nameOf(s)} has a question for you. When an agent needs you, it asks in your <b>Inbox</b>. That is the only place you have to watch.
    </p>
    <button
      className="btn primary su-wide"
      onClick={() => {
        leavePage()
        goTo(path.decisions())
      }}
    >
      Open Inbox
    </button>
  </>
)

const OPEN_LABEL: Partial<Record<Opens['what'], string>> = { request: 'Open the question', board: 'Open the board', issue: 'Open the issue' }

/** The words of the card: what happens now, the line for the agent's chat, and where to go. */
function Later({ now, row }: { now: SetUpNow; row: Row }) {
  const label = row.opens && OPEN_LABEL[row.opens.what]
  return (
    <>
      <p>{row.detail}</p>
      {row.copy && <SendLine line={row.copy} />}
      {label && (
        <button
          className={'btn su-wide' + (row.state === 'busy' ? '' : ' primary')}
          onClick={() => {
            leavePage()
            openRow(now, row.opens!)
          }}
        >
          {label}
        </button>
      )}
    </>
  )
}

/** A status that the sentence names is set apart. */
const NAMED = /(Todo)/

function End({ s }: { s: SetUp }) {
  return (
    <div className="su-end">
      <i>
        <Icon name="check" />
      </i>
      <h2 tabIndex={-1}>{ALL_DONE}</h2>
      <p>
        {after(s)
          .split(NAMED)
          .map((part, n) => (n % 2 ? <b key={n}>{part}</b> : part))}
      </p>
      <button className="btn primary su-wide" onClick={closeSteps}>
        Done
      </button>
    </div>
  )
}
