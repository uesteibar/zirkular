import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { UNDO_WINDOW_MS } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { AgentRequest } from '../replica/types'
import { path } from '../shell/routes'
import { Icon, StatusIcon } from '../ui/icons'
import { Av, AvLink, NameLink, useMember } from '../ui/people'
import { Rich } from '../ui/rich'
import { abs, rel, relLong } from '../ui/time'
import { recommendedFirst } from './answerOptions'
import { keyGuard } from './keyGuard'
import { answerNote, answerSummary, answeredCount, askers, previewTitles, type InboxEntry } from './requestGroups'
import { AnswerControls, TYPE_LABEL, type SentHandle } from './requests'

type Group = Extract<InboxEntry, { kind: 'group' }>

const noun = (n: number) => (n === 1 ? 'question' : 'questions')

function useAgentNames(ids: string[]) {
  const members = useReplica((s) => s.view.members)
  const names = ids.map((id) => members[id]?.short ?? 'An agent')
  if (names.length <= 2) return names.join(' and ')
  return `${names[0]} and ${names.length - 1} more`
}

/** The inbox row for several requests on one issue. */
export function GroupItem({ g, on, done, leaving }: { g: Group; on: boolean; done?: boolean; leaving?: boolean }) {
  const issue = useReplica((s) => s.view.issues[g.issue_key])
  const from = askers(g.requests)
  const first = useMember(from[0])
  const second = useMember(from[1])
  const names = useAgentNames(from)
  const newest = Math.max(...g.requests.map((r) => (done ? (r.answer?.at ?? r.created_at) : r.created_at)))
  const { title, more } = previewTitles(g.requests)
  return (
    <Link
      className={'ib-item group' + (on ? ' on' : '') + (done ? ' done' : '')}
      to={path.inbox(g.id)}
      data-item={g.id}
      aria-hidden={leaving || undefined}
    >
      {second ? (
        <span className="ib-stack">
          <Av member={first} size="s16" />
          <Av member={second} size="s16" />
        </span>
      ) : (
        <Av member={first} size="s28" />
      )}
      <div style={{ minWidth: 0 }}>
        <div className="ib-l1">
          <b>{names}</b>
          <span>
            {g.requests.length} {noun(g.requests.length)}
          </span>
          <span className="time" data-tip={abs(newest)}>
            {rel(newest)}
          </span>
        </div>
        <div className="ib-l2">{issue?.title ?? g.issue_key}</div>
        <div className="ib-l3 pv">
          {issue && <StatusIcon status={issue.status} />}
          <span className="key">{g.issue_key}</span>
          <span className="pv-t">{title}</span>
          {more > 0 && <span className="more">+{more}</span>}
        </div>
      </div>
    </Link>
  )
}

type Sent = { handle: SentHandle | null; at: number }

/** One form for the issue: a section per request, in the order they were asked. */
export function GroupDetail({
  g,
  onAllSent,
  onProgress,
  onEdge,
}: {
  g: Group
  onAllSent: () => void
  onProgress: (progress: { done: number; of: number } | null) => void
  onEdge: (dir: 1 | -1) => void
}) {
  const issue = useReplica((s) => s.view.issues[g.issue_key])
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const rs = g.requests
  const open = rs.filter((r) => r.state === 'pending')
  const names = useAgentNames(askers(rs))
  const [active, setActive] = useState<string | undefined>(open[0]?.id)
  const [focusId, setFocusId] = useState<string | null>(null)
  const sent = useRef(new Map<string, Sent>())
  const secs = useRef(new Map<string, HTMLElement>())
  const [, bump] = useState(0)
  const cur = open.some((r) => r.id === active) ? active : open[0]?.id
  const newest = Math.max(...rs.map((r) => r.created_at))
  const done = answeredCount(rs)

  // The Undo link on a folded section goes away when the window closes.
  useEffect(() => {
    const live = [...sent.current.values()].map((s) => s.at + UNDO_WINDOW_MS - Date.now()).filter((ms) => ms > 0)
    if (!live.length) return
    const t = setTimeout(() => bump((n) => n + 1), Math.min(...live) + 30)
    return () => clearTimeout(t)
  })

  useEffect(() => {
    onProgress({ done, of: rs.length })
    return () => onProgress(null)
  }, [done, rs.length, onProgress])

  useEffect(() => {
    if (!focusId) return
    const el = secs.current.get(focusId)
    el?.focus({ preventScroll: true })
    el?.scrollIntoView({ block: 'nearest', behavior: 'smooth' })
    setFocusId(null)
  }, [focusId])

  const move = (id: string | undefined) => {
    if (!id) return
    setActive(id)
    setFocusId(id)
  }

  const answered = (r: AgentRequest, handle: SentHandle | null) => {
    sent.current.set(r.id, { handle, at: Date.now() })
    const after = open.filter((x) => x.id !== r.id)
    if (!after.length) {
      setActive(undefined)
      onAllSent()
      return
    }
    keyGuard.focusMoved(Date.now())
    move((after.find((x) => rs.indexOf(x) > rs.indexOf(r)) ?? after[0])!.id)
  }

  const undo = (r: AgentRequest) => {
    sent.current.get(r.id)?.handle?.cancel()
    sent.current.delete(r.id)
    keyGuard.focusMoved(Date.now())
    move(r.id)
    bump((n) => n + 1)
  }

  const stepRef = useRef((_: 1 | -1) => {})
  stepRef.current = (dir) => {
    const at = open.findIndex((r) => r.id === cur)
    const next = open[at + dir]
    if (next) move(next.id)
    else onEdge(dir)
  }
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement
      if (e.metaKey || e.ctrlKey || e.altKey || /^(input|textarea|select)$/i.test(t.tagName)) return
      const k = e.key.toLowerCase()
      if (k !== 'j' && k !== 'k') return
      e.preventDefault()
      stepRef.current(k === 'j' ? 1 : -1)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const askerIds = askers(rs)
  const counter = `${done} of ${rs.length} answered`

  return (
    <div className="ib-detail">
      <div className="ib-inner gq-form">
        <div className="ib-from">
          <AvLink id={askerIds[0]!} size="s28" />
          <span className="ev-in">
            {askerIds.map((id, i) => (
              <span key={id}>
                {i > 0 && ', '}
                <NameLink id={id} />
              </span>
            ))}{' '}
            {askerIds.length > 1 ? 'have' : 'has'} {rs.length} {noun(rs.length)}
          </span>
          <span className="time" data-tip={abs(newest)}>
            {relLong(newest)}
          </span>
        </div>
        {issue && (
          <Link className="ib-issue" to={path.issue(issue.key)}>
            <StatusIcon status={issue.status} />
            <span className="key">{issue.key}</span>
            <span className="r-title">
              <span>{issue.title}</span>
            </span>
            {epic && (
              <span className="chip">
                <Icon name="layers" />
                {epic.name}
              </span>
            )}
            <Icon name="chevron-right" size="sm" />
          </Link>
        )}
        {open.length === 0 ? (
          <div className="gq-all" role="status">
            <Icon name="check" size="sm" />
            <span>
              <span className="hide-m">All {rs.length} answered. </span>
              {names} reads them on its next sync.
            </span>
          </div>
        ) : (
          <div className="gq-count hide-m" aria-live="polite">
            {counter}
          </div>
        )}
        <div className="gq-list">
          {rs.map((r, i) => (
            <Section
              key={r.id}
              r={r}
              n={i + 1}
              total={rs.length}
              newest={newest}
              on={r.id === cur}
              undoable={r.state === 'answered' && !!sent.current.get(r.id)?.handle && Date.now() - sent.current.get(r.id)!.at < UNDO_WINDOW_MS}
              reg={(el) => (el ? secs.current.set(r.id, el) : secs.current.delete(r.id))}
              onFocus={() => r.state === 'pending' && setActive(r.id)}
              onSent={answered}
              onUndo={undo}
            />
          ))}
        </div>
      </div>
    </div>
  )
}

type SectionProps = {
  r: AgentRequest
  n: number
  total: number
  newest: number
  on: boolean
  undoable: boolean
  reg: (el: HTMLElement | null) => void
  onFocus: () => void
  onSent: (r: AgentRequest, h: SentHandle | null) => void
  onUndo: (r: AgentRequest) => void
}

function Section(p: SectionProps) {
  const { r, n, total, newest, on, reg, onFocus, onSent, onUndo } = p
  if (r.state === 'answered') return <DoneSection r={r} undoable={p.undoable} reg={reg} onUndo={onUndo} />
  // The time shows only when it tells something the header does not.
  const own = rel(r.created_at)
  return (
    <section className={'gq' + (on ? ' on' : '')} ref={reg} tabIndex={-1} data-sec={r.id} onFocusCapture={onFocus} onPointerDownCapture={onFocus}>
      <div className="gq-h">
        <span>
          {n} of {total} · {TYPE_LABEL[r.type]}
        </span>
        {own !== rel(newest) && (
          <span className="time" data-tip={abs(r.created_at)}>
            {own}
          </span>
        )}
      </div>
      <h2 className="gq-t">{r.title}</h2>
      <div className="ib-body gq-body">
        <Rich text={r.body} />
      </div>
      <AnswerControls r={r} keys={on} quiet onSent={onSent} onUndo={onUndo} />
    </section>
  )
}

/** A text that does not fit the folded line, so the opened section shows it whole. */
const clipped = (text: string) => text.includes('\n') || text.length > 90

/** An answered section: the question, what was answered, by whom and when. A click opens it read-only. */
function DoneSection({ r, undoable, reg, onUndo }: { r: AgentRequest; undoable: boolean; reg: SectionProps['reg']; onUndo: SectionProps['onUndo'] }) {
  const [open, setOpen] = useState(false)
  const agent = useMember(r.from)?.short ?? 'the agent'
  const by = useMember(r.answer?.by)?.short
  const a = r.answer
  const note = answerNote(r)
  const text = a?.kind === 'answer' || a?.kind === 'other' ? (a.text ?? '') : ''
  const toggle = (e: React.MouseEvent) => {
    const t = e.target as Element
    if (t.closest('.gq-undo, .gq-full') || window.getSelection()?.toString()) return
    setOpen((v) => !v)
  }
  return (
    <section className={'gq done' + (open ? ' open' : '')} ref={reg} tabIndex={-1} data-sec={r.id} onClick={toggle}>
      <div className="gq-l1">
        <button className="gq-q" aria-expanded={open}>
          {r.title}
        </button>
        {a && (
          <span className="gq-by">
            {by} · {rel(a.at)}
          </span>
        )}
      </div>
      <div className="gq-l2">
        <span className="gq-a">{answerSummary(r)}</span>
        {note && <span className="gq-note">{note}</span>}
        {undoable && (
          <button className="gq-undo" onClick={() => onUndo(r)}>
            Undo
          </button>
        )}
      </div>
      {open && (
        <div className="gq-full">
          {r.body && (
            <div className="ib-body gq-body">
              <Rich text={r.body} />
            </div>
          )}
          {r.options.length > 0 && (
            <ul className="gq-opts" aria-label="Options">
              {recommendedFirst(r.options).map(({ option, index }) => {
                const chosen = a?.kind === 'choose' && a.index === index
                return (
                  <li key={index} className={chosen ? 'on' : ''}>
                    <span className="mk">{chosen && <Icon name="check" size="sm" />}</span>
                    <span>{option.label}</span>
                    {option.recommended && <span className="rec">Recommended by {agent}</span>}
                  </li>
                )
              })}
            </ul>
          )}
          {clipped(text) && <p className="gq-fullans">{text}</p>}
          {clipped(note) && <p className="gq-fullans sub">{note}</p>}
        </div>
      )}
    </section>
  )
}
