import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { UNDO_WINDOW_MS } from '../../replica/actions'
import { useReplica } from '../../replica/store'
import type { AgentRequest, AnswerDraft } from '../../replica/types'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { Av, AvLink, NameLink, useMember } from '../../ui/people'
import { abs, rel, relLong } from '../../ui/time'
import { showUndo } from '../../ui/toast'
import { keyGuard } from '../keyGuard'
import type { SentAnswer } from '../inboxReceipt'
import { answeredCount, askers, type InboxEntry } from '../requestGroups'
import { pictureOpen, typing } from '../decision/flow'
import { sendAnswer } from '../decision/send'
import { appName } from '../decision/kind'
import { AppLogo } from '../decision/parts'
import { acceptLabel, openLabel, openOf, pickAnswer, recommendedPicks, sharedApp } from './groupModel'

export type Group = Extract<InboxEntry, { kind: 'group' }>

const noun = (n: number) => (n === 1 ? 'request' : 'requests')
export const requestsLabel = (n: number) => `${n} ${noun(n)}`

export function useAgentNames(ids: string[]) {
  const members = useReplica((s) => s.view.members)
  const names = ids.map((id) => members[id]?.short ?? 'An agent')
  if (names.length <= 2) return names.join(' and ')
  return `${names[0]} and ${names.length - 1} more`
}

/** One pip per request: hollow while open, filled once answered. */
export function Pips({ rs }: { rs: AgentRequest[] }) {
  return (
    <span className="pips" aria-hidden="true">
      {rs.map((r) => (
        <i key={r.id} className={'pip' + (r.state === 'answered' ? ' on' : '')} />
      ))}
    </span>
  )
}

/** The inbox row for several requests on one issue. */
export function GroupRow({ g, on, done, leaving }: { g: Group; on: boolean; done?: boolean; leaving?: boolean }) {
  const issue = useReplica((s) => s.view.issues[g.issue_key])
  const from = askers(g.requests)
  const first = useMember(from[0])
  const second = useMember(from[1])
  const names = useAgentNames(from)
  const app = sharedApp(g.requests)
  const newest = Math.max(...g.requests.map((r) => (done ? (r.answer?.at ?? r.created_at) : r.created_at)))
  return (
    <div className="ib-group" data-item={g.id} aria-hidden={leaving || undefined}>
      <Link className={'ib-item group' + (on ? ' on' : '') + (done ? ' done' : '')} to={path.decisions(g.id)}>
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
            {app && <AppLogo app={app} size={16} />}
            <span>{requestsLabel(g.requests.length)}</span>
            <span className="time" data-tip={abs(newest)}>
              {rel(newest)}
            </span>
          </div>
          <div className="ib-l2">{issue?.title ?? g.issue_key}</div>
          <div className="ib-l3 pv">
            <Pips rs={g.requests} />
            <span className="pv-n">{openLabel(g.requests)}</span>
            <span className="key">{g.issue_key}</span>
          </div>
        </div>
      </Link>
    </div>
  )
}

/** Who asks, how many, and the issue it is about: the top of every group detail. */
export function GroupHead({ g }: { g: Group }) {
  const issue = useReplica((s) => s.view.issues[g.issue_key])
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const rs = g.requests
  const ids = askers(rs)
  const app = sharedApp(rs)
  const newest = Math.max(...rs.map((r) => r.created_at))
  return (
    <>
      <div className="ib-from">
        <AvLink id={ids[0]!} size="s28" />
        <span className="ev-in">
          {ids.map((id, i) => (
            <span key={id}>
              {i > 0 && ', '}
              <NameLink id={id} />
            </span>
          ))}{' '}
          {ids.length > 1 ? 'have' : 'has'} {requestsLabel(rs.length)}
        </span>
        {app && (
          <span className="rq-app" title={app.domain}>
            <AppLogo app={app} size={18} />
            <span>{appName(app)}</span>
          </span>
        )}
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
              <span>{epic.name}{epic.archived && ' (archived)'}</span>
            </span>
          )}
          <Icon name="chevron-right" size="sm" />
        </Link>
      )}
    </>
  )
}

/** "2 of 4 answered" on the left, the one quiet bulk action on the right. */
export function GroupBar({ rs, accept }: { rs: AgentRequest[]; accept: () => void }) {
  const picks = recommendedPicks(rs).length
  const open = openOf(rs).length
  return (
    <div className="grp-bar">
      <span className="grp-count" role="status">
        {open ? `${answeredCount(rs)} of ${rs.length} answered` : `All ${rs.length} answered`}
      </span>
      {picks > 0 && <AcceptRecommended n={picks} accept={accept} />}
    </div>
  )
}

export function AcceptRecommended({ n, accept }: { n: number; accept: () => void }) {
  return (
    <button className="grp-accept" onClick={accept}>
      <Icon name="check" size="sm" />
      {acceptLabel(n)}
    </button>
  )
}

/** "Unai · 2m": who answered and when. */
export function AnsweredBy({ r }: { r: AgentRequest }) {
  const by = useMember(r.answer?.by)?.short
  if (!r.answer) return null
  return (
    <span className="by" data-tip={abs(r.answer.at)}>
      {by} · {rel(r.answer.at)}
    </span>
  )
}

type Sent = Omit<SentAnswer, 'id'>

/**
 * Sending from a form that shows each answer itself: no toast per answer, an Undo on the line for
 * the length of the window, and one toast with one Undo for "Accept recommended".
 */
export function useAnswers(rs: AgentRequest[]) {
  const sent = useRef(new Map<string, Sent>())
  const [, bump] = useState(0)
  const rsRef = useRef(rs)
  rsRef.current = rs

  // The Undo on a line goes away when its window closes.
  useEffect(() => {
    const live = [...sent.current.values()].map((s) => s.at + UNDO_WINDOW_MS - Date.now()).filter((ms) => ms > 0)
    if (!live.length) return
    const t = setTimeout(() => bump((n) => n + 1), Math.min(...live) + 30)
    return () => clearTimeout(t)
  })

  const agentOf = (r: AgentRequest) => useReplica.getState().view.members[r.from]?.short ?? 'the agent'

  const send = (r: AgentRequest, a: AnswerDraft) => {
    const handle = sendAnswer(r, a, agentOf(r), { quiet: true })
    if (handle) sent.current.set(r.id, { handle, at: Date.now() })
    return handle
  }
  const undo = (r: AgentRequest) => {
    void sent.current.get(r.id)?.handle.undo()
    sent.current.delete(r.id)
    keyGuard.focusMoved(Date.now())
    bump((n) => n + 1)
  }
  const undoable = (r: AgentRequest) => {
    const s = sent.current.get(r.id)
    return r.state === 'answered' && !!s && Date.now() - s.at < UNDO_WINDOW_MS
  }
  /**
   * What the receipt of the closed group takes back: every answer sent during this visit that still
   * stands, by hand or by "accept all", not only the last one. Its Undo ends with the window of the
   * oldest (`undoableUntil`). The Android app covers the same answers.
   */
  const sentInVisit = (): SentAnswer[] =>
    [...sent.current]
      .filter(([id]) => useReplica.getState().view.requests[id]?.state === 'answered')
      .map(([id, s]) => ({ id, ...s }))
  /** Sends every recommended pick; `after` says whether that closed the group, which then shows a receipt instead of the toast. */
  const accept = (after?: (picked: AgentRequest[]) => boolean) => {
    const picks = recommendedPicks(rsRef.current)
    const done = picks.flatMap((p) => {
      const h = send(p.request, pickAnswer(p))
      return h ? [{ r: p.request, h }] : []
    })
    if (!done.length) return
    if (after?.(done.map((d) => d.r))) return
    // It goes only when the server took none of them: one that stands can still be taken back.
    const sent = Promise.all(done.map((d) => d.h.sent)).then((taken) => taken.includes(true))
    showUndo(`${done.length} recommended ${done.length === 1 ? 'answer' : 'answers'} sent`, 'check', { sent, undo: () => done.forEach((d) => undo(d.r)) })
  }
  return { send, undo, undoable, accept, sentInVisit }
}

const CLICKABLE = /^(button|a)$/i
/** A focused button or link keeps its Enter, except the row of the group being read: the list keeps focus after a click. */
const ownsEnter = (t: HTMLElement) => CLICKABLE.test(t.tagName) && !t.matches('.ib-item.on')

export type KeyHandlers = {
  /** ↑ ↓ J K. */
  move: (dir: 1 | -1) => void
  /** 1–9. */
  digit?: (n: number) => void
  enter?: () => void
}

/**
 * The keys of the agenda. Held keys are ignored, and so are answer keys for a moment after
 * focus moved on by itself, so a second press cannot answer the next question. Esc is the
 * shell's: it closes the group. Over a picture of an answer opened larger none counts.
 */
export function useGroupKeys(h: KeyHandlers) {
  const ref = useRef(h)
  ref.current = h
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || e.shiftKey || pictureOpen()) return
      const t = e.target as HTMLElement
      if (typing(t)) return
      const k = e.key.toLowerCase()
      const move = k === 'arrowdown' || k === 'j' ? 1 : k === 'arrowup' || k === 'k' ? -1 : 0
      if (move) {
        e.preventDefault()
        if (!e.repeat) ref.current.move(move)
      } else if (/^[1-9]$/.test(k) && ref.current.digit) {
        if (keyGuard.blocked(Date.now(), e.repeat)) return
        e.preventDefault()
        ref.current.digit(Number(k))
      } else if (k === 'enter' && ref.current.enter && !ownsEnter(t)) {
        if (keyGuard.blocked(Date.now(), e.repeat)) return
        e.preventDefault()
        ref.current.enter()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])
}
