import { useEffect, useMemo, useRef, useState } from 'react'
import { Link, Navigate, useNavigate, useParams } from 'react-router'
import { useReplica } from '../../replica/store'
import { oldInboxRedirect, path } from '../../shell/routes'
import { Topbar } from '../../shell/Topbar'
import { Icon } from '../../ui/icons'
import { menuIsOpen, openMenu } from '../../ui/menu'
import { AvById } from '../../ui/people'
import { plainText } from '../../ui/plainText'
import { columnsClass, useOneColumn } from '../../ui/room'
import { isMobile, reducedMotion } from '../../ui/state'
import { abs, rel, useNow } from '../../ui/time'
import { showUndo } from '../../ui/toast'
import { IssueBody } from '../Issue'
import { HiddenNote, ScopeSwitcher } from '../scope/Scope'
import { hiddenNote, untouched } from '../scope/scope'
import { useNarrowed } from '../scope/store'
import {
  archiveMark,
  bulkTargets,
  forYou,
  moreCount,
  nextAfterArchive,
  previousMark,
  readMark,
  unreadCount,
  unreadMark,
  WHAT_HAPPENED,
  type BulkAction,
  type InboxMark,
  type InboxRow,
} from './rows'
import { SegmentBar, useKeptScroll } from './SegmentBar'
import { markInbox, useInbox } from './store'

/** The short collapse of an archived row, as in the demo. */
const COLLAPSE_MS = 220
const MENU_SIG = 'inbox-actions'
const READ_ALL: BulkAction = 'read-all'
const ARCHIVE_READ: BulkAction = 'archive-read'
const ARCHIVE_ALL: BulkAction = 'archive-all'
const ROW_ATTR = 'data-row'

const issueKeyOfRow = (r: InboxRow) => r.issue_key

/** Where a key press goes while the Inbox is open. */
const isTyping = (t: EventTarget | null) => t instanceof HTMLElement && (/^(input|textarea|select)$/i.test(t.tagName) || t.isContentEditable)

/** `/inbox/:key?`: an old link to a request or a request group goes to Decisions. */
export function Inbox() {
  const { key } = useParams()
  const old = key ? oldInboxRedirect(key) : null
  if (old) return <Navigate to={old} replace />
  return <InboxPage selKey={key} />
}

function InboxPage({ selKey }: { selKey?: string }) {
  const navigate = useNavigate()
  const rows = useInbox((s) => s.rows)
  const loaded = useInbox((s) => s.loaded)
  // What the list shows and everything walks or changes in bulk. A link still opens what the switcher hides.
  const scope = useNarrowed('inbox', rows, issueKeyOfRow)
  const listed = scope.shown
  const issue = useReplica((s) => (selKey ? s.view.issues[selKey] : undefined))
  const { ref: columns, phone, narrow, single } = useOneColumn()
  // An archived row stays where it was while it collapses.
  const [leaving, setLeaving] = useState<{ row: InboxRow; at: number } | null>(null)
  // Each open of an unread row scrolls to what reached me and flashes it once.
  const [flash, setFlash] = useState<{ key: string; n: number }>({ key: '', n: 0 })
  const opened = useRef<string | undefined>(undefined)
  const listRef = useRef<HTMLDivElement>(null)
  useKeptScroll(path.inbox(), listRef, single && !!selKey)
  const selNow = useRef(selKey)
  selNow.current = selKey

  const shown = useMemo(() => {
    if (!leaving || listed.some((r) => r.issue_key === leaving.row.issue_key)) return listed
    const out = [...listed]
    out.splice(Math.min(leaving.at, out.length), 0, leaving.row)
    return out
  }, [listed, leaving])
  const sel = rows.find((r) => r.issue_key === selKey)
  const marks = useMemo(() => (sel ? forYou(sel) : null), [sel])
  const unread = unreadCount(listed)

  const go = (key?: string) => void navigate(path.inbox(key))
  const startFlash = (key: string) => setFlash((f) => ({ key, n: f.n + 1 }))

  // Opening a row marks it read. An open by URL (a reload, Back) counts once per key.
  useEffect(() => {
    if (!selKey) {
      opened.current = undefined
      return
    }
    if (!loaded || opened.current === selKey) return
    opened.current = selKey
    const r = useInbox.getState().rows.find((x) => x.issue_key === selKey)
    if (!r?.unread) return
    startFlash(selKey)
    void markInbox([readMark(r)])
  }, [selKey, loaded])

  /** Writes the marks at once and offers Undo, which writes back each row's marks as they were and reopens what was open. */
  const act = (message: string, changed: InboxRow[], next: InboxMark[], after?: () => void) => {
    const had = rows
    const wasSel = selKey
    const sent = markInbox(next)
    after?.()
    const undo = () => {
      void markInbox(changed.map(previousMark), had)
      if (selNow.current === wasSel) return
      opened.current = wasSel
      go(wasSel)
    }
    showUndo(message, 'check', { sent, undo })
  }

  const toggleRead = (r: InboxRow) => act(r.unread ? 'Marked as read' : 'Marked as unread', [r], [r.unread ? readMark(r) : unreadMark(r)])

  const archive = (r: InboxRow) => {
    const wasOpen = r.issue_key === selKey
    const nextKey = wasOpen && !isMobile() ? nextAfterArchive(listed, r.issue_key) : null
    const next = nextKey ? rows.find((x) => x.issue_key === nextKey) : undefined
    // The next row opens in the same write, so one Undo restores both.
    const changed = next?.unread ? [r, next] : [r]
    if (listed.includes(r)) setLeaving({ row: r, at: listed.indexOf(r) })
    act('Archived', changed, next?.unread ? [archiveMark(r), readMark(next)] : [archiveMark(r)], () => {
      if (!wasOpen) return
      opened.current = nextKey ?? undefined
      if (next?.unread) startFlash(next.issue_key)
      go(nextKey ?? undefined)
    })
    requestAnimationFrame(() => collapse(r.issue_key))
  }

  const collapse = (key: string) => {
    const finish = () => setLeaving((l) => (l?.row.issue_key === key ? null : l))
    const el = listRef.current?.querySelector<HTMLElement>(`[${ROW_ATTR}="${key}"]`)
    if (!el || !el.offsetParent || reducedMotion()) return finish()
    el.style.overflow = 'hidden'
    const anim = el.animate(
      [
        { height: el.offsetHeight + 'px', opacity: 1 },
        { height: '0px', opacity: 0, paddingTop: '0px', paddingBottom: '0px' },
      ],
      { duration: COLLAPSE_MS, easing: 'cubic-bezier(.22,1,.36,1)', fill: 'forwards' },
    )
    anim.onfinish = finish
  }

  const bulk = (action: BulkAction) => {
    const targets = bulkTargets(listed, action)
    if (!targets.length) return
    const n = targets.length
    const left = hiddenNote(untouched(rows, listed, action))
    if (action === READ_ALL) return act(`Marked ${n} as read${left}`, targets, targets.map(readMark))
    const leaves = targets.some((r) => r.issue_key === selKey)
    act((action === ARCHIVE_READ ? `Archived ${n} read` : `Archived ${n}`) + left, targets, targets.map(archiveMark), () => leaves && go())
  }

  const openActions = (anchor: Element) =>
    openMenu(anchor, {
      sig: MENU_SIG,
      kind: 'pick',
      title: 'Mentions',
      search: false,
      items: [
        { id: READ_ALL, label: 'Mark all as read', lead: <Icon name="check-check" size="sm" />, hint: '⌥U', disabled: !bulkTargets(listed, READ_ALL).length },
        { id: ARCHIVE_READ, label: 'Archive all read', lead: <Icon name="archive" size="sm" />, hint: '⇧⌫', disabled: !bulkTargets(listed, ARCHIVE_READ).length, divided: true },
        { id: ARCHIVE_ALL, label: 'Archive all', lead: <Icon name="archive" size="sm" />, disabled: !bulkTargets(listed, ARCHIVE_ALL).length },
      ],
      selected: () => [],
      onPick: (id) => bulk(id as BulkAction),
    })

  const step = (dir: 1 | -1) => {
    if (!listed.length) return
    const at = listed.findIndex((r) => r.issue_key === selKey)
    const next = at < 0 ? listed[dir > 0 ? 0 : listed.length - 1] : listed[Math.max(0, Math.min(listed.length - 1, at + dir))]
    if (next && next.issue_key !== selKey) go(next.issue_key)
  }

  // The latest handlers, for the one key listener.
  const keys = useRef({ step, toggleRead, archive, bulk, sel, selKey, go })
  keys.current = { step, toggleRead, archive, bulk, sel, selKey, go }
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.repeat || isTyping(e.target) || menuIsOpen()) return
      const { step, toggleRead, archive, bulk, sel, selKey, go } = keys.current
      const k = e.key.toLowerCase()
      // ⌥U types a dead key on a Mac: its code still says U.
      if (e.altKey && (k === 'u' || e.code === 'KeyU')) bulk(READ_ALL)
      else if (e.altKey) return
      else if (e.shiftKey && e.key === 'Backspace') bulk(ARCHIVE_READ)
      else if (k === 'j' || k === 'arrowdown') step(1)
      else if (k === 'k' || k === 'arrowup') step(-1)
      else if (k === 'u' && sel) toggleRead(sel)
      else if ((e.key === 'Backspace' || e.key === 'Delete' || k === 'e') && sel) archive(sel)
      // A layer over the page (a dialog, the palette) takes Escape first and marks it handled.
      else if (e.key === 'Escape' && selKey && !e.defaultPrevented) go()
      else return
      e.preventDefault()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const actions = (
    <button type="button" className="icon-btn ghost" onClick={(e) => openActions(e.currentTarget)} data-tip="Mentions actions" aria-label="Mentions actions" aria-haspopup="menu">
      <Icon name="ellipsis" />
    </button>
  )
  const right = (
    <>
      {sel && (
        <>
          <button type="button" className="btn ghost" onClick={() => toggleRead(sel)} data-tip={sel.unread ? 'Mark as read' : 'Mark as unread'}>
            <Icon name={sel.unread ? 'check-check' : 'circle-unread'} size="sm" />
            <span className="hide-m">{sel.unread ? 'Read' : 'Unread'}</span>
            <kbd className="hide-m">U</kbd>
          </button>
          <button type="button" className="btn ghost" onClick={() => archive(sel)} data-tip="Archive">
            <Icon name="archive" size="sm" />
            <span className="hide-m">Archive</span>
            <kbd className="hide-m">⌫</kbd>
          </button>
        </>
      )}
      {(!selKey || !phone) && actions}
    </>
  )
  const switcher = <ScopeSwitcher page="inbox" items={rows} issueKeyOf={issueKeyOfRow} />
  const crumbs =
    selKey && issue ? (
      <>
        <Link className="hide-m" to={path.inbox()}>
          Inbox
        </Link>
        <span className="sep hide-m">/</span>
        {/* It filters the list, which an open issue covers here. The bar needs its room for the issue's key. */}
        {!narrow && (
          <>
            <span className="scope-crumb hide-m">{switcher}</span>
            <span className="sep hide-m">/</span>
          </>
        )}
        <Link className="key" to={path.issue(issue.key)} data-tip="Open the issue page">
          {issue.key}
        </Link>
        <span className="crumb-title">{issue.title}</span>
      </>
    ) : (
      <>
        <b>Inbox</b>
        <span className={'sep' + (selKey ? ' hide-m' : '')}>/</span>
        <span className={'scope-crumb' + (selKey ? ' hide-m' : '')}>{switcher}</span>
      </>
    )

  return (
    <>
      <Topbar crumbs={crumbs} back={selKey && single ? path.inbox() : undefined} backInBar={narrow} right={right} root={!selKey} />
      <div className="content">
        <div className={columnsClass('inbox nb-inbox', !!selKey, narrow)} ref={columns}>
          <div className="ib-list nb-list" ref={listRef}>
            <SegmentBar segment="mentions" />
            {shown.map((r) => (
              <Row key={r.issue_key} r={r} on={r.issue_key === selKey} onToggle={() => toggleRead(r)} onArchive={() => archive(r)} />
            ))}
            {loaded && !shown.length && !scope.mayBeFilling && (
              <div className="empty nb-empty">
                <div>
                  <Icon name="inbox" />
                  <h2>{scope.filtered ? `No notifications in ${scope.name}` : "You're all caught up"}</h2>
                  {!scope.filtered && <p>Mentions and replies to you land here.</p>}
                </div>
              </div>
            )}
            <HiddenNote page="inbox" hidden={scope.hidden} />
          </div>
          <div className="ib-detail">
            {selKey && issue ? (
              <IssueBody key={issue.key} issue={issue} pane forYou={marks} flash={flash.key === selKey ? flash.n : 0} />
            ) : selKey ? (
              loaded && <Gone />
            ) : (
              loaded && !(scope.mayBeFilling && !listed.length) && <NothingOpen rows={listed.length} unread={unread} elsewhere={scope.hidden ? scope.name : null} />
            )}
          </div>
        </div>
      </div>
    </>
  )
}

/** One issue's notifications: who did what last, the issue, and one line of what they wrote. */
function Row({ r, on, onToggle, onArchive }: { r: InboxRow; on: boolean; onToggle: () => void; onArchive: () => void }) {
  const issue = useReplica((s) => s.view.issues[r.issue_key])
  const members = useReplica((s) => s.view.members)
  const projects = useReplica((s) => s.view.projects)
  const now = useNow()
  const more = moreCount(r)
  const who = members[r.latest.actor]?.name ?? 'Someone'
  const text = plainText(r.text, (id) => members[id]?.short ?? projects[id]?.name)
  // The hover buttons sit inside the link: they act and do not open the row.
  const press = (fn: () => void) => (e: React.MouseEvent) => {
    e.preventDefault()
    e.stopPropagation()
    fn()
  }
  return (
    <Link className={'ib-item nb-row' + (on ? ' on' : '') + (r.unread ? '' : ' read')} to={path.inbox(r.issue_key)} {...{ [ROW_ATTR]: r.issue_key }}>
      <i className="nb-dot" aria-hidden />
      <AvById id={r.latest.actor} size="s28" />
      <div className="nb-body">
        <div className="nb-l1">
          <b>{who}</b>
          <span className="nb-what">{WHAT_HAPPENED[r.latest.kind]}</span>
          {more > 0 && <span className="nb-more">+{more}</span>}
          <span className="nb-time" data-tip={abs(r.latest.at)}>
            {rel(r.latest.at, now)}
          </span>
          <span className="nb-acts">
            <button type="button" className="nb-act" onClick={press(onToggle)} data-tip={r.unread ? 'Mark as read  U' : 'Mark as unread  U'} aria-label={r.unread ? 'Mark as read' : 'Mark as unread'}>
              <Icon name={r.unread ? 'check-check' : 'circle-unread'} size="sm" />
            </button>
            <button type="button" className="nb-act" onClick={press(onArchive)} data-tip="Archive  ⌫" aria-label="Archive">
              <Icon name="archive" size="sm" />
            </button>
          </span>
        </div>
        <div className="nb-l2">
          <span className="nb-key">{r.issue_key}</span>
          {issue?.title ?? ''}
        </div>
        {text && <div className="nb-l3">{text}</div>}
      </div>
    </Link>
  )
}

/** The detail with nothing open. */
function NothingOpen({ rows, unread, elsewhere }: { rows: number; unread: number; elsewhere: string | null }) {
  return (
    <div className="empty">
      <div>
        <Icon name="inbox" />
        {rows ? (
          <>
            <h2>{unread ? `${unread} unread` : 'Nothing unread'}</h2>
            <p>Pick a notification, or press J to open the first one.</p>
          </>
        ) : (
          <>
            <h2>{elsewhere ? `No notifications in ${elsewhere}` : 'No mentions'}</h2>
            <p>New mentions and replies show up here.</p>
          </>
        )}
      </div>
    </div>
  )
}

/** A key the replica does not hold: deleted, or out of reach. */
function Gone() {
  return (
    <div className="empty">
      <div>
        <h2>This issue is gone</h2>
        <p>It was deleted, or you can no longer see it.</p>
      </div>
    </div>
  )
}
