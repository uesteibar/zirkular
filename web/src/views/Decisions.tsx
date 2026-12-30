import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { reopenRequest } from '../replica/actions'
import { useReplica } from '../replica/store'
import type { AgentRequest, AnswerDraft } from '../replica/types'
import { useSession } from '../session'
import { Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { Chevron, Icon } from '../ui/icons'
import { useMember } from '../ui/people'
import { columnsClass, useOneColumn } from '../ui/room'
import { reducedMotion, useUi } from '../ui/state'
import { useNow } from '../ui/time'
import { approvalOf } from './decision/blocks'
import { Detail, Row } from './decision/Detail'
import { useUnsentAnswers } from './decision/draft'
import { sendAnswer } from './decision/send'
import { AgendaDetail } from './inboxGroup/Agenda'
import { GroupRow } from './inboxGroup/shared'
import { answerLine, nextEntryId, takeBack, undoableUntil, type SentAnswer } from './inboxReceipt'
import { keyGuard } from './keyGuard'
import { Receipt } from './Receipt'
import { SegmentBar, useKeptScroll } from './inbox/SegmentBar'
import { HiddenNote, ScopeSwitcher } from './scope/Scope'
import { useNarrowed } from './scope/store'
import { answeredCount, askers, entryFor, groupInbox, pendingRequests, splitAnswered, type InboxEntry } from './requestGroups'

const LEAVE_MS = 240
const PAGE_SIZE = 25
/** How long the picked option shows before the request folds: a tap, an approval, a bundle's last pip. */
const HOLD_MS = { pick: 200, approval: 160, bundle: 260 } as const
const FOLD_MS = 260
/** The height a request folds down to, where the receipt takes over. */
const FOLD_TO_PX = 64

/** What stays after an item closed: the receipt, where the next request opens, and what Undo takes back. */
type Closed = {
  n: number
  entryId: string
  /** The entry that opened next, or none after the last one. */
  to: string | null
  summary: string
  title: string
  askers: string[]
  answers: SentAnswer[]
  many: boolean
}

/** An item whose answer went out and that folds away before the next one shows. */
type Closing = { entry: InboxEntry; request?: AgentRequest; holdMs: number }

const issueKeyOfEntry = (e: InboxEntry) => (e.kind === 'one' ? e.request.issue_key : e.issue_key)

const viewerOpen = () => !!document.querySelector('.rq-viewer')

const issueKeyOfRequest = (r: AgentRequest) => r.issue_key

export function Decisions() {
  const { id } = useParams()
  const navigate = useNavigate()
  const me = useSession((s) => s.member!.id)
  const requests = useReplica((s) => s.view.requests)
  const caughtUp = useReplica((s) => s.caughtUp)
  const every = useMemo(() => groupInbox(Object.values(requests), me), [requests, me])
  const everAsked = useMemo(() => Object.values(requests).some((r) => r.to === me), [requests, me])
  // What the list shows and everything walks. A link still opens what the switcher hides.
  const scope = useNarrowed('decisions', every.pending, issueKeyOfEntry)
  const pending = scope.shown
  // The numbers count requests, where the list has one row for a group.
  const waiting = useMemo(() => pendingRequests(Object.values(requests), me), [requests, me])
  const { hidden } = useNarrowed('decisions', waiting, issueKeyOfRequest)
  const answered = useNarrowed('decisions', every.answered, issueKeyOfEntry).shown
  const open = useUi((s) => s.answeredOpen)
  const toggleAnswered = useUi((s) => s.toggleAnswered)
  const [leaving, setLeaving] = useState<string | null>(null)
  const [closed, setClosed] = useState<Closed | null>(null)
  const [closing, setClosing] = useState<Closing | null>(null)
  const closes = useRef(0)
  const arrived = useRef(false)
  const [pages, setPages] = useState(0)
  const listRef = useRef<HTMLDivElement>(null)
  const { ref: folds, phone, narrow, single, measured } = useOneColumn()
  useKeptScroll(path.decisions(), listRef, single && !!id)
  const now = useNow()
  const { recent, older } = useMemo(() => splitAnswered(answered, now), [answered, now])
  const visibleAnswered = useMemo(() => [...recent, ...older.slice(0, PAGE_SIZE * pages)], [recent, older, pages])
  const moreAnswered = older.length > PAGE_SIZE * pages

  // An answer leaves the list with a short collapse; until then it stays where it was.
  const gone = leaving && !pending.some((e) => e.id === leaving) ? answered.find((e) => e.id === leaving) : undefined
  const shown = gone ? [...pending, gone] : pending
  const defaultEntry = useKeptEntry(pending, id, caughtUp)
  const selected = id ? entryFor(id, [...every.pending, ...every.answered], requests, me) : measured && !single ? defaultEntry : undefined
  const selId = selected?.id
  /** A link, from a push say, to a request that sync has not delivered yet. */
  const awaited = !!id && !selected && !caughtUp
  const to = (target?: string) => path.decisions(target)
  const collapse = (entryId: string, then: () => void) => {
    setLeaving(entryId)
    // The collapse runs on the item the list still shows.
    requestAnimationFrame(() => {
      const finish = () => {
        setLeaving(null)
        then()
      }
      const el = listRef.current?.querySelector<HTMLElement>(`[data-item="${entryId}"]`)
      if (!el || !el.offsetParent || reducedMotion()) return finish()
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

  // An answer that did not go takes its receipt with it, and the fold that was hiding its row.
  const unsent = useUnsentAnswers()
  useEffect(() => {
    if (!closed?.answers.some((a) => unsent[a.id])) return
    setClosed(null)
    setClosing(null)
    setLeaving(null)
    for (const el of listRef.current?.querySelectorAll<HTMLElement>('[data-item]') ?? []) {
      for (const a of el.getAnimations()) a.cancel()
      el.style.overflow = ''
    }
  }, [closed, unsent])

  /**
   * The item's answers are out: it leaves the list and the next one opens at once, under a receipt.
   * The write is already on its way; what follows is only how it looks.
   */
  const close = (c: Omit<Closed, 'n' | 'to'>, closingNow: Closing) => {
    const to = nextEntryId(pending, c.entryId)
    arrived.current = false
    setClosed({ ...c, n: ++closes.current, to })
    if (reducedMotion()) keyGuard.focusMoved(Date.now())
    else setClosing(closingNow)
    void navigate(to ? path.decisions(to) : single ? path.decisions(c.entryId) : path.decisions(), { replace: true })
    collapse(c.entryId, () => {})
  }
  const answerOne = (r: AgentRequest, body: AnswerDraft) => {
    const handle = sendAnswer(r, body, useReplica.getState().view.members[r.from]?.short ?? 'the agent', { quiet: true })
    if (!handle) return
    close(
      { entryId: r.id, summary: answerLine(r, body), title: r.title, askers: [r.from], answers: [{ id: r.id, handle, at: Date.now() }], many: false },
      { entry: { kind: 'one', id: r.id, request: r }, request: r, holdMs: approvalOf(r) ? HOLD_MS.approval : HOLD_MS.pick },
    )
  }
  const answerGroup = (g: Extract<InboxEntry, { kind: 'group' }>, answers: SentAnswer[]) =>
    close(
      {
        entryId: g.id,
        summary: `${g.requests.length} answers`,
        title: useReplica.getState().view.issues[g.issue_key]?.title ?? g.issue_key,
        askers: askers(g.requests),
        answers,
        many: true,
      },
      { entry: g, holdMs: HOLD_MS.bundle },
    )
  const undo = () => {
    if (!closed) return
    void takeBack(closed.answers, Date.now(), reopenRequest)
    keyGuard.focusMoved(Date.now())
    setClosed(null)
    void navigate(to(closed.entryId), { replace: true })
  }

  // Where the receipt belongs: above the entry that opened next, or on the empty inbox after the last one.
  const onReceiptPage = !!closed && (closed.to ? id === closed.to : id === closed.entryId || (!single && !id))
  // Moving to another request takes the receipt away.
  useEffect(() => {
    if (!closed) return
    if (onReceiptPage) arrived.current = true
    else if (arrived.current) {
      setClosed(null)
      setClosing(null)
    }
  }, [closed, onReceiptPage])

  const receiptGone = () => {
    setClosed(null)
    // After the last one a single column has nothing left to show but the list.
    if (narrow && id && closed && !closed.to) void navigate(to(), { replace: true })
  }

  // The answered request folds up into where the receipt goes, then the next one takes its place.
  useEffect(() => {
    if (!closing) return
    const finish = () => {
      keyGuard.focusMoved(Date.now())
      setClosing(null)
    }
    let anim: Animation | undefined
    const t = setTimeout(() => {
      const card = folds.current?.querySelector<HTMLElement>(':scope > .ib-detail > :is(.rq-a-inner, .ib-inner)')
      if (!card) return finish()
      card.style.overflow = 'hidden'
      anim = card.animate(
        [
          { height: card.offsetHeight + 'px', opacity: 1 },
          { height: FOLD_TO_PX + 'px', opacity: 0 },
        ],
        { duration: FOLD_MS, easing: 'cubic-bezier(.22,1,.36,1)', fill: 'forwards' },
      )
      anim.onfinish = finish
    }, closing.holdMs)
    return () => {
      clearTimeout(t)
      anim?.cancel()
    }
  }, [closing])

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

  // A group's detail takes these keys itself, between its requests.
  useStepKeys(step, selected?.kind !== 'group' && all.length > 0)

  // What the detail column shows: the item that is folding away, the receipt over All clear, or the selected one.
  const receiptShown = !!closed && !closing && onReceiptPage
  const view = closing ? (closing.entry.kind === 'group' ? (entryFor(closing.entry.id, [...every.pending, ...every.answered], requests, me) ?? closing.entry) : closing.entry) : receiptShown && !closed.to ? undefined : selected
  const asker = view ? (view.kind === 'one' ? view.request.from : view.requests[0]!.from) : null
  const switcher = <ScopeSwitcher page="decisions" items={waiting} issueKeyOf={issueKeyOfRequest} />
  /** Nothing shown, though the filter leaves some out. */
  const elsewhere = !pending.length && hidden > 0
  const cleared = everAsked
    ? { title: 'All clear', text: 'You answered everything.' }
    : { title: 'Nothing to answer yet', text: 'When an agent needs you, it asks here.' }
  const crumbs =
    id && view ? (
      <>
        <Link className="hide-m" to={to()}>
          Inbox
        </Link>
        <span className="sep hide-m">/</span>
        <span className="scope-crumb hide-m">{switcher}</span>
        <span className="sep hide-m">/</span>
        <b>{asker && <Short id={asker} />}</b>
      </>
    ) : (
      <>
        <b>Inbox</b>
        <span className={'sep' + (id ? ' hide-m' : '')}>/</span>
        <span className={'scope-crumb' + (id ? ' hide-m' : '')}>{switcher}</span>
      </>
    )
  const counter =
    view?.kind === 'group' ? (
      <span className="top-count num show-m" role="status">
        {answeredCount(view.requests)} of {view.requests.length} answered
      </span>
    ) : undefined
  const receipt =
    receiptShown && closed ? (
      <Receipt
        key={closed.n}
        summary={closed.summary}
        title={closed.title}
        askers={closed.askers}
        many={closed.many}
        grp={view?.kind === 'group'}
        undoUntil={undoableUntil(closed.answers)}
        onUndo={undo}
        onGone={receiptGone}
      />
    ) : undefined
  const detail =
    view?.kind === 'one' ? (
      <Detail
        key={view.id}
        r={closing?.request ?? view.request}
        phone={phone}
        keys={!closing}
        closing={!!closing}
        receipt={receipt}
        deliver={answerOne}
        remember
      />
    ) : view ? (
      <AgendaDetail key={view.id} g={view} linked={id} closing={!!closing} receipt={receipt} onAllSent={(answers) => answerGroup(view, answers)} onEdge={step} />
    ) : awaited || (scope.mayBeFilling && !pending.length) ? (
      <div className="ib-detail" aria-busy="true" />
    ) : (
      <div className={'ib-detail' + (receipt ? ' has-receipt' : '')}>
        {receipt}
        <div className="empty">
          <div>
            <Icon name="split" />
            <h2>{pending.length ? 'Pick a request' : elsewhere ? `Nothing needs you in ${scope.name}` : cleared.title}</h2>
            <p>{pending.length ? 'Use J and K to move through the list.' : elsewhere ? `${hidden} in other projects.` : cleared.text}</p>
          </div>
        </div>
      </div>
    )
  const row = (e: InboxEntry, done?: boolean) =>
    e.kind === 'one' ? (
      <Row key={e.id} r={e.request} on={e.id === selId} to={to(e.id)} leaving={e.id === leaving} />
    ) : (
      <GroupRow key={e.id} g={e} on={e.id === selId} done={done} leaving={e.id === leaving} />
    )

  return (
    <>
      <Topbar
        crumbs={crumbs}
        right={counter}
        back={id ? to() : undefined}
        backInBar={narrow}
        root={!id}
      />
      <div className="content">
        <div className={columnsClass('inbox rq-inbox', !!id, narrow)} ref={folds}>
          <div className="ib-list rq-list" id="list" ref={listRef}>
            <SegmentBar segment="decisions" />
            {shown.length ? (
              shown.map((e) => row(e))
            ) : scope.mayBeFilling ? null : (
              <div className="empty" style={{ height: 'auto', padding: '56px 24px' }}>
                <div>
                  <Icon name="split" />
                  <h2>{scope.filtered ? `Nothing needs you in ${scope.name}` : 'Nothing needs you'}</h2>
                  {!scope.filtered && <p>Agent requests land here.</p>}
                </div>
              </div>
            )}
            <HiddenNote page="decisions" hidden={hidden} />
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
          {detail}
        </div>
      </div>
    </>
  )
}

const STEP_KEYS: Record<string, 1 | -1> = { j: 1, arrowdown: 1, k: -1, arrowup: -1 }

/** Whether a key press is someone else's: a shortcut with a modifier, typing, or a key for the open viewer. */
function keyTaken(e: KeyboardEvent) {
  const t = e.target as HTMLElement
  return e.metaKey || e.ctrlKey || e.altKey || /^(input|textarea|select)$/i.test(t.tagName) || t.isContentEditable || viewerOpen()
}

/** J and K, or the arrows, step through the list while `on`. */
function useStepKeys(step: (dir: 1 | -1) => void, on: boolean) {
  useEffect(() => {
    if (!on) return
    const onKey = (e: KeyboardEvent) => {
      const dir = STEP_KEYS[e.key.toLowerCase()]
      if (!dir || e.repeat || keyTaken(e)) return
      e.preventDefault()
      step(dir)
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [step, on])
}

/** Whether a pending entry holds the request `id`: as its row, or as a member of its group. */
const holds = (e: InboxEntry, id?: string) => e.id === id || (e.kind === 'group' && e.requests.some((r) => r.id === id))

/**
 * The entry the detail shows when the address names none: the one it showed last, while it is still
 * pending, else the first. A request that arrives on top takes the top row and leaves the detail as it is.
 * Until sync has caught up it keeps nothing, so a cached list does not hold on to a request that is no longer the newest.
 */
function useKeptEntry(pending: InboxEntry[], addressed: string | undefined, caughtUp: boolean): InboxEntry | undefined {
  const [kept, setKept] = useState<string>()
  const entry = pending.find((e) => holds(e, kept)) ?? pending[0]
  useEffect(() => {
    const shown = addressed ?? (caughtUp ? entry?.id : undefined)
    if (shown) setKept(shown)
  }, [addressed, entry?.id, caughtUp])
  return entry
}

function Short({ id }: { id: string }) {
  return <>{useMember(id)?.short}</>
}
