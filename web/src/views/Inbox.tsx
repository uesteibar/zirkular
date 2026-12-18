import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useReplica } from '../replica/store'
import type { AgentRequest } from '../replica/types'
import { useSession } from '../session'
import { Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { Chevron, Icon, StatusIcon } from '../ui/icons'
import { Av, AvLink, NameLink, useMember } from '../ui/people'
import { Rich } from '../ui/rich'
import { isMobile, useUi } from '../ui/state'
import { abs, rel, relLong, useNow } from '../ui/time'
import { GroupDetail, GroupItem } from './RequestGroup'
import { groupInbox, groupMemberIds, type InboxEntry } from './requestGroups'
import { AnswerControls, AnswerText, ASKS, TYPE_LABEL } from './requests'

const LEAVE_MS = 240

/** Requests seen as part of a group stay in it for the session, so a form does not fall apart as it is answered. */
const remembered = new Set<string>()

const containing = (entries: InboxEntry[], id: string) =>
  entries.find((e) => e.id === id) ?? entries.find((e) => e.kind === 'group' && e.requests.some((r) => r.id === id))

function Item({ r, on, done, leaving }: { r: AgentRequest; on: boolean; done?: boolean; leaving?: boolean }) {
  const from = useMember(r.from)
  const issue = useReplica((s) => s.view.issues[r.issue_key])
  const at = done && r.answer ? r.answer.at : r.created_at
  return (
    <Link
      className={'ib-item' + (on ? ' on' : '') + (done ? ' done' : '')}
      to={path.inbox(r.id)}
      data-item={r.id}
      aria-hidden={leaving || undefined}
    >
      <Av member={from} size="s28" />
      <div style={{ minWidth: 0 }}>
        <div className="ib-l1">
          <b>{from?.short}</b>
          <span>{TYPE_LABEL[r.type]}</span>
          <span className="time" data-tip={abs(at)}>
            {rel(at)}
          </span>
        </div>
        <div className="ib-l2">{r.title}</div>
        {issue && (
          <div className="ib-l3">
            <StatusIcon status={issue.status} />
            <span className="key">{issue.key}</span>
            <span>{issue.title}</span>
          </div>
        )}
      </div>
    </Link>
  )
}

function Detail({ r, onSent, onUndo }: { r: AgentRequest; onSent: (r: AgentRequest) => void; onUndo: (r: AgentRequest) => void }) {
  const issue = useReplica((s) => s.view.issues[r.issue_key])
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  return (
    <div className="ib-detail">
      <div className="ib-inner">
        <div className="ib-from">
          <AvLink id={r.from} size="s28" />
          <span className="ev-in">
            <NameLink id={r.from} /> {ASKS[r.type]}
          </span>
          <span className="time" data-tip={abs(r.created_at)}>
            {relLong(r.created_at)}
          </span>
        </div>
        <h1>{r.title}</h1>
        <div className="ib-body">
          <Rich text={r.body} />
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
        {r.state === 'pending' ? (
          <AnswerControls key={r.id} r={r} keys onSent={onSent} onUndo={onUndo} />
        ) : (
          r.answer && (
            <div className="ib-answered">
              <div>
                <AnswerText r={r} />{' '}
                <span style={{ color: 'var(--t3)' }} data-tip={abs(r.answer.at)}>
                  · {relLong(r.answer.at)}
                </span>
              </div>
            </div>
          )
        )}
      </div>
    </div>
  )
}

export function Inbox() {
  const { id } = useParams()
  const navigate = useNavigate()
  const me = useSession((s) => s.member!.id)
  const requests = useReplica((s) => s.view.requests)
  const { pending, answered } = useMemo(() => groupInbox(Object.values(requests), me, remembered), [requests, me])
  for (const rid of groupMemberIds([...pending, ...answered])) remembered.add(rid)
  const open = useUi((s) => s.answeredOpen)
  const toggleAnswered = useUi((s) => s.toggleAnswered)
  const [leaving, setLeaving] = useState<string | null>(null)
  const [position, setPosition] = useState<{ at: number; of: number } | null>(null)
  const listRef = useRef<HTMLDivElement>(null)
  useNow()

  // An answer leaves the list with a short collapse; until then it stays where it was.
  const gone = leaving && !pending.some((e) => e.id === leaving) ? answered.find((e) => e.id === leaving) : undefined
  const shown = gone ? [...pending, gone] : pending
  const selected = id ? containing([...pending, ...answered], id) : !isMobile() ? pending[0] : undefined
  const selId = selected?.id

  const collapse = (entryId: string, then: () => void) => {
    setLeaving(entryId)
    // The collapse runs on the item the list still shows.
    requestAnimationFrame(() => {
      const finish = () => {
        setLeaving(null)
        then()
      }
      const el = listRef.current?.querySelector<HTMLElement>(`[data-item="${entryId}"]`)
      if (!el || !el.offsetParent) return finish()
      el.style.overflow = 'hidden'
      const anim = el.animate(
        [
          { height: el.offsetHeight + 'px', opacity: 1 },
          { height: '0px', opacity: 0, paddingTop: '0px', paddingBottom: '0px' },
        ],
        { duration: LEAVE_MS, easing: 'cubic-bezier(.22,1,.36,1)', fill: 'forwards' },
      )
      anim.onfinish = finish
    })
  }

  const sent = (r: AgentRequest) => {
    const next = pending.find((e) => e.id !== r.id)
    collapse(r.id, () => void navigate(next && !isMobile() ? path.inbox(next.id) : path.inbox()))
  }
  const undone = (r: AgentRequest) => void navigate(path.inbox(r.id))
  // The last answer of a group: the form stays, with its note, while the row moves to Answered.
  const groupSent = (groupId: string) => {
    void navigate(path.inbox(groupId), { replace: true })
    collapse(groupId, () => {})
  }

  const all = [...pending, ...(open ? answered : [])]
  const step = useCallback(
    (dir: 1 | -1) => {
      if (!all.length) return
      const at = all.findIndex((x) => x.id === selId)
      const next = all[Math.max(0, Math.min(all.length - 1, at + dir))]
      if (next && next.id !== selId) void navigate(path.inbox(next.id))
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [pending, answered, open, selId, navigate],
  )

  useEffect(() => {
    if (selected?.kind === 'group') return // its form takes J and K between sections
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement
      if (e.metaKey || e.ctrlKey || e.altKey || /^(input|textarea|select)$/i.test(t.tagName)) return
      const k = e.key.toLowerCase()
      if (k !== 'j' && k !== 'k') return
      if (!all.length) return
      e.preventDefault()
      step(k === 'j' ? 1 : -1)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [step, selected?.kind]) // eslint-disable-line react-hooks/exhaustive-deps

  const asker = selected ? (selected.kind === 'one' ? selected.request.from : selected.requests[0]!.from) : null
  const crumbs =
    id && selected ? (
      <>
        <Link className="hide-m" to={path.inbox()}>
          Inbox
        </Link>
        <span className="sep hide-m">/</span>
        <b>{asker && <Short id={asker} />}</b>
      </>
    ) : (
      <b>Inbox</b>
    )
  const progress =
    selected?.kind === 'group' && position ? (
      <span className="top-count num show-m" aria-label={`Question ${position.at} of ${position.of}`}>
        {position.at} of {position.of}
      </span>
    ) : undefined

  const row = (e: InboxEntry, done?: boolean) =>
    e.kind === 'one' ? (
      <Item key={e.id} r={e.request} on={e.id === selId} done={done} leaving={e.id === leaving} />
    ) : (
      <GroupItem key={e.id} g={e} on={e.id === selId} done={done} leaving={e.id === leaving} />
    )

  return (
    <>
      <Topbar crumbs={crumbs} right={progress} back={id ? path.inbox() : undefined} root={!id} />
      <div className="content">
        <div className={'inbox' + (id ? ' has-sel' : '')}>
          <div className="ib-list" id="list" ref={listRef}>
            {shown.length ? (
              shown.map((e) => row(e))
            ) : (
              <div className="empty" style={{ height: 'auto', padding: '56px 24px' }}>
                <div>
                  <Icon name="inbox" />
                  <h2>Nothing needs you</h2>
                  <p>Agent requests land here.</p>
                </div>
              </div>
            )}
            {answered.length > 0 && (
              <>
                <button className="ib-sec" onClick={toggleAnswered} aria-expanded={open}>
                  <Chevron open={open} small />
                  Answered <span className="num" style={{ fontWeight: 400 }}>{answered.length}</span>
                </button>
                {open && answered.map((e) => row(e, true))}
              </>
            )}
          </div>
          {selected?.kind === 'one' ? (
            <Detail r={selected.request} onSent={sent} onUndo={undone} />
          ) : selected ? (
            <GroupDetail
              key={selected.id}
              g={selected}
              onAllSent={() => groupSent(selected.id)}
              onPosition={setPosition}
              onEdge={step}
            />
          ) : (
            <div className="ib-detail">
              <div className="empty">
                <div>
                  <Icon name="inbox" />
                  <h2>{pending.length ? 'Pick a request' : 'All clear'}</h2>
                  <p>{pending.length ? 'Use J and K to move through the list.' : 'You answered everything.'}</p>
                </div>
              </div>
            </div>
          )}
        </div>
      </div>
    </>
  )
}

function Short({ id }: { id: string }) {
  return <>{useMember(id)?.short}</>
}
