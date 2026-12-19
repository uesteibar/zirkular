import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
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
import { AgendaDetail } from './inboxGroup/Agenda'
import { GroupRow } from './inboxGroup/shared'
import { answeredCount, groupInbox, splitAnswered, type InboxEntry } from './requestGroups'
import { AnswerControls, AnswerText, ASKS, TYPE_LABEL } from './requests'

const LEAVE_MS = 240
const PAGE_SIZE = 25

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

function Detail({ r, bar, onSent, onUndo }: { r: AgentRequest; bar?: ReactNode; onSent: (r: AgentRequest) => void; onUndo: (r: AgentRequest) => void }) {
  const issue = useReplica((s) => s.view.issues[r.issue_key])
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  return (
    <div className="ib-detail">
      <div className="ib-inner">
        {bar}
        <div className="ib-from">
          <AvLink id={r.from} size="s28" />
          <span className="ev-in">
            <NameLink id={r.from} /> {ASKS[r.type]}
          </span>
          <span className="time" data-tip={abs(r.created_at)}>
            {relLong(r.created_at)}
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
                <span>{epic.name}</span>
              </span>
            )}
            <Icon name="chevron-right" size="sm" />
          </Link>
        )}
        <h1>{r.title}</h1>
        <div className="ib-body">
          <Rich text={r.body} />
        </div>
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
  const { pending, answered } = useMemo(() => groupInbox(Object.values(requests), me), [requests, me])
  const open = useUi((s) => s.answeredOpen)
  const toggleAnswered = useUi((s) => s.toggleAnswered)
  const [leaving, setLeaving] = useState<string | null>(null)
  const [pages, setPages] = useState(0)
  const listRef = useRef<HTMLDivElement>(null)
  const now = useNow()
  const { recent, older } = useMemo(() => splitAnswered(answered, now), [answered, now])
  const visibleAnswered = useMemo(() => [...recent, ...older.slice(0, PAGE_SIZE * pages)], [recent, older, pages])
  const moreAnswered = older.length > PAGE_SIZE * pages

  // An answer leaves the list with a short collapse; until then it stays where it was.
  const gone = leaving && !pending.some((e) => e.id === leaving) ? answered.find((e) => e.id === leaving) : undefined
  const shown = gone ? [...pending, gone] : pending
  const selected = id ? containing([...pending, ...answered], id) : !isMobile() ? pending[0] : undefined
  const selId = selected?.id
  const to = (target?: string) => path.inbox(target)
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

  const entryTarget = (e: InboxEntry) => e.id

  const sent = (r: AgentRequest) => {
    const next = pending.find((e) => e.id !== r.id)
    collapse(r.id, () => void navigate(next && !isMobile() ? to(next.id) : to()))
  }
  const undone = (r: AgentRequest) => void navigate(to(r.id))
  // The last answer of a group: the agenda stays, with what was answered, while the row moves to Answered.
  const groupSent = (groupId: string) => {
    void navigate(to(groupId), { replace: true })
    collapse(groupId, () => {})
  }

  const all = [...pending, ...(open ? visibleAnswered : [])]
  const step = useCallback(
    (dir: 1 | -1) => {
      if (!all.length) return
      const at = all.findIndex((x) => x.id === selId)
      const next = all[Math.max(0, Math.min(all.length - 1, at + dir))]
      if (next && next.id !== selId) void navigate(to(entryTarget(next)))
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [pending, visibleAnswered, open, selId, navigate],
  )

  useEffect(() => {
    if (selected?.kind === 'group') return // its detail takes the keys between requests
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement
      if (e.metaKey || e.ctrlKey || e.altKey || /^(input|textarea|select)$/i.test(t.tagName)) return
      const k = e.key.toLowerCase()
      const dir = k === 'j' || k === 'arrowdown' ? 1 : k === 'k' || k === 'arrowup' ? -1 : 0
      if (!dir || !all.length || e.repeat) return
      e.preventDefault()
      step(dir)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [step, selected?.kind]) // eslint-disable-line react-hooks/exhaustive-deps

  const asker = selected ? (selected.kind === 'one' ? selected.request.from : selected.requests[0]!.from) : null
  const crumbs =
    id && selected ? (
      <>
        <Link className="hide-m" to={to()}>
          Inbox
        </Link>
        <span className="sep hide-m">/</span>
        <b>{asker && <Short id={asker} />}</b>
      </>
    ) : (
      <b>Inbox</b>
    )
  const counter =
    selected?.kind === 'group' ? (
      <span className="top-count num show-m" role="status">
        {answeredCount(selected.requests)} of {selected.requests.length} answered
      </span>
    ) : undefined
  const row = (e: InboxEntry, done?: boolean) =>
    e.kind === 'one' ? (
      <Item key={e.id} r={e.request} on={e.id === selId} done={done} leaving={e.id === leaving} />
    ) : (
      <GroupRow key={e.id} g={e} on={e.id === selId} done={done} leaving={e.id === leaving} />
    )

  return (
    <>
      <Topbar
        crumbs={crumbs}
        right={counter}
        back={id ? to() : undefined}
        root={!id}
      />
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
                {open && visibleAnswered.map((e) => row(e, true))}
                {open && moreAnswered && (
                  <button className="ib-more" onClick={() => setPages((p) => p + 1)}>
                    Load more
                  </button>
                )}
              </>
            )}
          </div>
          {selected?.kind === 'one' ? (
            <Detail r={selected.request} onSent={sent} onUndo={undone} />
          ) : selected ? (
            <AgendaDetail key={selected.id} g={selected} onAllSent={() => groupSent(selected.id)} onEdge={step} />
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
