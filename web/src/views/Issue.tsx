import { createContext, useContext, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { togglePause } from '../replica/actions'
import { COMPLEXITY_LABEL, pauseOffered, STATUS_LABEL } from '../replica/select'
import { showHistory, useReplica } from '../replica/store'
import { MOVE_ICON, MOVE_LABEL, moveHold } from '../shell/move'
import { usePageChords } from '../shell/usePageChords'
import { openIssueMenu } from '../shell/issueMenus'
import type { CommentPayload, Issue as IssueT, LinkKind, LogEvent } from '../replica/types'
import { Sep, Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { copyPageLink, copyText } from '../ui/clipboard'
import { Clamp, COMMENT_LINES } from '../ui/Clamp'
import { Icon, StatusIcon } from '../ui/icons'
import { ProjectIcon } from '../ui/ProjectIcon'
import { openMenu, type MenuItem } from '../ui/menu'
import { Av, AvLink, Mention, NameLink, useMember } from '../ui/people'
import { plainText } from '../ui/plainText'
import { Rich } from '../ui/rich'
import { DiffPieces } from './decision/controls'
import { editDiff } from './issue/editDiff'
import { isMobile, reducedMotion, usePhone, useUi } from '../ui/state'
import { openDuePicker } from '../ui/DueDatePicker'
import { dueLabel, dueOf } from '../ui/dueDate'
import { abs, rel, relLong, useNow } from '../ui/time'
import { orderedActivity } from './activityOrder'
import { showToast } from '../ui/toast'
import { ActivityLine } from './AgentActivity'
import { ClaimLine } from './Claim'
import { MenuButton } from './IssueRow'
import { RepeatButton } from './RepeatButton'
import { NotFound } from './NotFound'
import { wayBack } from './saved/page'
import { Composer } from './Composer'
import { flashCard } from './flash'
import { useReply } from './replyTarget'
import { KIND } from '../replica/reducer'
import { BundleCard, LINE_ATTR, OPEN_LINE } from './BundleCard'
import { ReqCard } from './requests'
import { askers, waitingBanners } from './requestGroups'
import { removeIssue } from './removeIssue'
import { activityItems, CREATED_BY_RECURRENCE, type ActivityItem } from './activity'
import { LabelChips, Rail } from './issue/Rail'
import { DescriptionEdit, TitleEdit } from './IssueEdit'
import { stopEditing } from '../editor/editing'
import { useSession } from '../session'
import { openPasteRow, PullRequestsRail } from './pullRequests/PullRequests'
import { describePullRequest } from './pullRequests/links'
import { mentionsOf } from '../replica/relations'
import { MentionLine } from './issue/MentionLine'
import { addRelation, RelationsRail } from './issue/RelationsRail'
import { RelationsTop } from './issue/RelationsTop'
import { SubIssues } from './issue/SubIssues'
import { Attachments, CommentFiles } from './issue/Attachments'
import { uploadFiles, useUploads } from '../replica/fileActions'
import { pickFiles } from '../ui/pickFiles'
import type { ForYou } from './inbox/rows'

const MORE_COPY_LINK = 'copy-link'
const MORE_COPY_KEY = 'copy-key'
const MORE_MOVE = 'move'
const MORE_PAUSE = 'pause'
const MORE_ADD_RELATION = 'add-relation'
const MORE_LINK_PR = 'link-pr'
const MORE_ATTACH = 'attach'
const MORE_DELETE = 'delete'
/** Keeps a banner's time on the line of the word before it, so it never starts a line alone. */
const NBSP = '\u00a0'
const FILE_VERB = { added: 'attached', removed: 'removed', restored: 'restored' } as const

const Time = ({ at }: { at: number }) => <span className="t" data-tip={abs(at)}>· {rel(at)}</span>

/** The link was written from this issue's side: `to` is the other one. */
function linkVerb(kind: LinkKind, removed: boolean): string {
  const verbs: Record<LinkKind, [string, string]> = {
    blocks: ['marked it as blocking', 'no longer blocks'],
    relates: ['related it to', 'unrelated it from'],
    duplicate_of: ['marked it a duplicate of', 'removed the duplicate mark of'],
    parent: ['made it a sub-issue of', 'removed it from'],
  }
  return verbs[kind][removed ? 1 : 0]
}

/** The link was written from the other issue: the line is worded from this one, which it points at. */
function incomingLinkBody(kind: LinkKind, removed: boolean, other: React.ReactNode, who: React.ReactNode): React.ReactNode {
  switch (kind) {
    case 'blocks':
      return <>{who} {removed ? 'marked it as no longer blocked by' : 'marked it as blocked by'} {other}</>
    case 'relates':
      return <>{who} {removed ? 'unrelated it from' : 'related it to'} {other}</>
    case 'duplicate_of':
      return <>{who} {removed ? 'removed the duplicate mark from' : 'marked'} {other} {removed ? '' : 'as a duplicate of this'}</>
    case 'parent':
      return <>{who} {removed ? 'removed sub-issue' : 'added sub-issue'} {other}</>
  }
}

function Line({ item }: { item: Extract<ActivityItem, { kind: 'line' }> }) {
  const { ev, change } = item
  const epicName = useReplica((s) => {
    const to = change.t === 'epic' ? change.to : null
    return to ? s.view.epics[to]?.name : undefined
  })
  const requestTitle = useReplica((s) => (change.t === 'reopened' ? s.view.requests[change.requestId]?.title : undefined))
  const who = <NameLink id={ev.actor} />
  const [showDiff, setShowDiff] = useState(false)
  let lead = <AvLink id={ev.actor} size="s16" />
  let body: React.ReactNode
  switch (change.t) {
    case 'created':
      body = <>{who} created the issue</>
      break
    case 'createdByRecurrence':
      lead = (
        <span className="ic">
          <Icon name="repeat" />
        </span>
      )
      body = <>{CREATED_BY_RECURRENCE}</>
      break
    case 'assign':
      body = change.to ? (
        change.to === ev.actor ? (
          <>{who} assigned it to themself</>
        ) : (
          <>
            {who} assigned it to <Mention id={change.to} />
          </>
        )
      ) : (
        <>{who} removed the assignee</>
      )
      break
    case 'status':
      body = (
        <>
          {who} moved it from{' '}
          <span className="ev-in">
            <StatusIcon status={change.from} />
            {STATUS_LABEL[change.from]}
          </span>{' '}
          to{' '}
          <span className="ev-in">
            <StatusIcon status={change.to} />
            <b>{STATUS_LABEL[change.to]}</b>
          </span>
        </>
      )
      break
    case 'epic':
      body = change.to ? (
        <>
          {who} set the epic to <b>{epicName}</b>
        </>
      ) : (
        <>{who} removed the epic</>
      )
      break
    case 'due':
      body = !change.to ? (
        <>{who} removed the due date</>
      ) : change.from ? (
        <>
          {who} changed the due date from {dueLabel(change.from)} to <b>{dueLabel(change.to)}</b>
        </>
      ) : (
        <>
          {who} set the due date to <b>{dueLabel(change.to)}</b>
        </>
      )
      break
    case 'complexity':
      body = !change.to ? (
        <>{who} removed complexity</>
      ) : change.from ? (
        <>
          {who} changed complexity from {COMPLEXITY_LABEL[change.from]} to <b>{COMPLEXITY_LABEL[change.to]}</b>
        </>
      ) : (
        <>
          {who} set complexity to <b>{COMPLEXITY_LABEL[change.to]}</b>
        </>
      )
      break
    case 'label':
      body = (
        <>
          {who} {change.removed ? 'removed' : 'added'} the label{' '}
          <span className="chip">
            <span className="dot" />
            <span>{change.label}</span>
          </span>
        </>
      )
      break
    case 'pr': {
      const pr = describePullRequest(change.url)
      body = (
        <>
          {who} {change.removed ? 'unlinked' : 'linked'} PR{' '}
          <a className="pr-ev" href={pr.url} target="_blank" rel="noopener noreferrer">
            {pr.label}
          </a>
        </>
      )
      break
    }
    case 'link': {
      const other = <Link to={path.issue(change.to)} className="pr-ev">{change.to}</Link>
      body = change.incoming ? (
        incomingLinkBody(change.kind, change.removed, other, who)
      ) : (
        <>
          {who} {linkVerb(change.kind, change.removed)} {other}
        </>
      )
      break
    }
    case 'title':
      body = (
        <>
          {who} renamed it from <span className="ev-was">“{change.from}”</span>
        </>
      )
      break
    case 'description':
      body = (
        <>
          {who} edited the{' '}
          <button type="button" className="linkish" aria-expanded={showDiff} onClick={() => setShowDiff((v) => !v)}>
            description
          </button>
        </>
      )
      break
    case 'claimed':
      body = (
        <>
          {who} claimed this{change.label ? ` · ${change.label}` : ''}
        </>
      )
      break
    case 'released':
      body = <>{who} released the claim</>
      break
    case 'moveUndone':
      body = <>{who} undid the move</>
      break
    case 'restored':
      body = <>{who} restored the issue after deleting it</>
      break
    case 'moved':
      // The old key opens nothing, so it is not a link.
      body = (
        <>
          {who} moved this from <b>{change.from}</b>
        </>
      )
      break
    case 'file':
      body = (
        <>
          {who} {FILE_VERB[change.how]} <span className="ev-was">{change.name}</span>
        </>
      )
      break
    case 'reopened':
      body = (
        <>
          {who} took back the answer{requestTitle ? <> to <span className="ev-was">“{requestTitle}”</span></> : null}
        </>
      )
      break
    case 'paused':
    case 'resumed':
      lead = (
        <span className="ic">
          <Icon name={change.t === 'paused' ? 'pause' : 'play'} />
        </span>
      )
      body = (
        <>
          <Mention id={ev.actor} /> {change.t} the issue
        </>
      )
      break
  }
  return (
    <>
      <div className="ev">
        {lead}
        <span className="ev-in">
          {body} <Time at={ev.at} />
        </span>
      </div>
      {change.t === 'description' && showDiff && <DescriptionDiff from={change.from} to={change.to} />}
    </>
  )
}

/** What one edit of the description changed, over its Markdown source. */
function DescriptionDiff({ from, to }: { from: string; to: string }) {
  const rows = useMemo(() => editDiff(from, to), [from, to])
  return (
    <div className="ev-diff">
      {rows.length === 0 && <div className="ev-fold">No changes</div>}
      {rows.map((row, i) =>
        row === 'gap' ? (
          <div key={i} className="ev-fold" role="separator" aria-label="Unchanged lines">
            ⋯
          </div>
        ) : (
          <div key={i}>
            <DiffPieces pieces={row} />
          </div>
        ),
      )}
    </div>
  )
}

const COMMENT_ID_PREFIX = 'cm-'
/** The description's id on the page when it reached the viewer, so it can be scrolled to. */
const FOR_YOU_DESCRIPTION_ID = 'for-you-description'

/** What on this issue reached the viewer, when the page shows in the Inbox. */
const ForYouContext = createContext<ForYou | null>(null)

function ForYouTag() {
  return (
    <span className="for-you-tag">
      <i />
      For you
    </span>
  )
}

/** Scrolls to a comment and flashes its card. */
function jumpToComment(id: string) {
  const el = document.getElementById(COMMENT_ID_PREFIX + id)
  if (!el) return
  scrollToCard(el, 'smooth')
  flashCard(el)
}

/** Centres a card, or shows its top when it is taller than most of the screen. It never opens a cut comment. */
function scrollToCard(el: HTMLElement, behavior: ScrollBehavior) {
  el.scrollIntoView({ block: el.offsetHeight > window.innerHeight * 0.7 ? 'start' : 'center', behavior })
}

/** One line on a reply: who it answers and the start of that comment. A comment the replica lacks shows no link. */
function ReplyQuote({ replyTo, author, original }: { replyTo: string; author: string; original: LogEvent | undefined }) {
  const members = useReplica((s) => s.view.members)
  const projects = useReplica((s) => s.view.projects)
  const who = members[author]?.short ?? 'someone'
  if (!original) {
    return (
      <div className="quote">
        <span className="who">{who}</span>
      </div>
    )
  }
  const text = plainText(original.payload.body, (id) => members[id]?.short ?? projects[id]?.name)
  return (
    <button type="button" className="quote" onClick={() => jumpToComment(replyTo)} title={`Go to ${who}'s comment`}>
      <span className="who">{who}</span>
      <span className="txt">{text}</span>
    </button>
  )
}

function CommentCard({ ev }: { ev: LogEvent }) {
  const p: CommentPayload & { local?: boolean } = ev.payload
  const members = useReplica((s) => s.view.members)
  const projects = useReplica((s) => s.view.projects)
  const original = useReplica((s) =>
    p.reply_to ? s.view.history[ev.issue_key ?? '']?.find((e) => e.kind === KIND.commentCreated && e.payload.id === p.reply_to) : undefined,
  )
  const name = members[ev.actor]?.short ?? 'someone'
  const forYou = !!useContext(ForYouContext)?.comments.has(p.id)
  const reply = () =>
    useReply.getState().reply({
      issueKey: ev.issue_key ?? '',
      id: p.id,
      author: ev.actor,
      text: plainText(p.body, (id) => members[id]?.short ?? projects[id]?.name),
    })
  return (
    <div className="block" id={COMMENT_ID_PREFIX + p.id}>
      <AvLink id={ev.actor} size="s28" />
      <div className={'card' + (forYou ? ' for-you' : '')}>
        <div className="card-h cm">
          <NameLink id={ev.actor} />
          <span data-tip={abs(ev.at)}>· {rel(ev.at)}</span>
          {forYou && <ForYouTag />}
          {!p.local && (
            <button type="button" className="reply-btn" aria-label={`Reply to ${name}`} data-tip="Reply" onClick={reply}>
              <Icon name="reply" />
            </button>
          )}
        </div>
        <div className="card-b">
          {p.reply_to && <ReplyQuote replyTo={p.reply_to} author={original?.actor ?? p.reply_to_author ?? ''} original={original} />}
          <Clamp lines={COMMENT_LINES}>
            <Rich text={p.body} />
          </Clamp>
          <CommentFiles comment={p.id} body={p.body} />
        </div>
      </div>
    </div>
  )
}

/**
 * Opens a request and brings it into view, its title as far up as the page scrolls. A request inside a bundle is opened
 * and scrolled to by the bundle. A request that is not on the page yet (its history still loads) opens on its own page.
 */
export function jumpToRequest(id: string, navigate: (to: string) => void) {
  const el = document.getElementById(`req-${id}`)
  if (!el) return void navigate(path.decisions(id))
  if (el.hasAttribute(LINE_ATTR)) {
    el.dispatchEvent(new CustomEvent(OPEN_LINE, { bubbles: true, detail: { id } }))
    flashCard(el.closest('.block'))
    return
  }
  el.scrollIntoView({ block: 'start', behavior: 'smooth' })
  flashCard(el)
}

function Banners({ issue, me }: { issue: IssueT; me: string }) {
  const navigate = useNavigate()
  const issueRequests = useReplica(useShallow((s) => Object.values(s.view.requests).filter((r) => r.issue_key === issue.key)))
  const waiting = waitingBanners(issueRequests, me)
  const pausedBy = useMember(issue.paused_by)
  return (
    <>
      {issue.paused_by && issue.paused_at && (
        <div className="banner">
          <Icon name="pause" />
          <span className="ev-in">
            Paused by {pausedBy ? <Mention id={pausedBy.id} /> : 'someone'}
            {NBSP}
            <span data-tip={abs(issue.paused_at)}>· {relLong(issue.paused_at)}</span>
          </span>
          <button className="btn" onClick={() => void togglePause(issue.key)}>
            <Icon name="play" size="sm" />
            Resume
          </button>
        </div>
      )}
      {waiting.map((b) => {
        const from = askers(b.waiting)
        const first = b.waiting[0]!
        return (
          <div className="banner" key={b.id}>
            <span className="ev-in">
              {from.map((id, i) => (
                <span key={id}>
                  {i > 0 && (i === from.length - 1 ? ' and ' : ', ')}
                  <Mention id={id} />
                </span>
              ))}{' '}
              {from.length > 1 ? 'ask' : 'asks'} you to decide{b.waiting.length > 1 ? ` ${b.waiting.length} requests` : `: ${first.title}`}
              {NBSP}
              <span data-tip={abs(first.created_at)}>· {relLong(first.created_at)}</span>
            </span>
            <button className="btn" onClick={() => jumpToRequest(b.answer, navigate)}>
              Answer
            </button>
          </div>
        )
      })}
    </>
  )
}

export function Issue() {
  const { key = '' } = useParams()
  const navigate = useNavigate()
  usePageChords(key)
  const issue = useReplica((s) => s.view.issues[key])
  const project = useReplica((s) => (issue ? s.view.projects[issue.project_id] : undefined))
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const canPause = useReplica((s) => pauseOffered(s.view, key))
  if (!issue || !project) return <NotFound />

  const back = wayBack(project.id)
  const paused = !!issue.paused_by
  const pause = () => void togglePause(issue.key)
  const remove = () => removeIssue(issue.key, navigate)
  const projectIcon = <ProjectIcon id={project.id} size="sm" />
  // `[project icon] Project › Epic › ZIR-26 Title ⋯`. A phone has no room for the epic and the title.
  const crumbs = (
    <>
      <Link className="crumb-proj" to={path.project(project.id)}>
        {projectIcon}
        <span className="crumb-name">{project.name}</span>
      </Link>
      <Sep />
      <span className="show-m crumb-dot">·</span>
      {epic && (
        <>
          <Link className="hide-m" to={path.epic(project.id, epic.id)}>
            {epic.name}
          </Link>
          <Sep />
        </>
      )}
      <b className="key" style={{ color: 'var(--t1)' }}>
        {issue.key}
      </b>
      <span className="crumb-title hide-m">{issue.title}</span>
      <button
        type="button"
        className="icon-btn ghost crumb-more"
        onClick={(e) => openMore(e.currentTarget)}
        data-tip="More"
        aria-label="More"
        aria-haspopup="menu"
      >
        <Icon name="ellipsis" />
      </button>
    </>
  )
  const copy = (text: string, done: string) =>
    void copyText(text).then((ok) => showToast(ok ? done : 'Copy failed', ok ? 'link' : 'x'))
  const copyLink = () => void copyPageLink()
  const copyKey = () => copy(issue.key, 'Key copied')
  // Copy actions, Pause and Delete. A phone has no rail, so its sheet also holds the two links the rail would show when empty.
  const openMore = (anchor: Element) => {
    const phone = isMobile()
    // Read each time the menu draws: a claim that lands while it is open closes the move.
    const move = (): MenuItem => {
      const hold = moveHold(useReplica.getState().view, issue.key, Date.now())
      const item = { id: MORE_MOVE, label: MOVE_LABEL, lead: <Icon name={MOVE_ICON} size="sm" /> }
      return hold ? { ...item, disabled: true, reason: hold, note: phone ? hold : undefined } : item
    }
    const items = (): MenuItem[] => [
      { id: MORE_COPY_LINK, label: 'Copy link', lead: <Icon name="link" size="sm" />, hint: phone ? undefined : '⌘⇧C' },
      { id: MORE_COPY_KEY, label: 'Copy key', lead: <Icon name="hash" size="sm" /> },
      move(),
      ...(phone
        ? [
            { id: MORE_ADD_RELATION, label: 'Add relation', lead: <Icon name="plus" size="sm" /> },
            { id: MORE_LINK_PR, label: 'Link pull request', lead: <Icon name="plus" size="sm" /> },
          ]
        : []),
      { id: MORE_ATTACH, label: 'Attach file', lead: <Icon name="paperclip" size="sm" /> },
      ...(canPause
        ? [{ id: MORE_PAUSE, label: paused ? 'Resume issue' : 'Pause issue', lead: <Icon name={paused ? 'play' : 'pause'} size="sm" />, hint: phone ? undefined : 'P' }]
        : []),
      { id: MORE_DELETE, label: 'Delete issue', lead: <Icon name="trash-2" size="sm" />, hint: phone ? undefined : '⌘⌫' },
    ]
    openMenu(anchor, {
      sig: 'issue-more',
      kind: 'pick',
      title: `${issue.key} ${issue.title}`,
      search: false,
      items: items(),
      itemsNow: items,
      selected: () => [],
      onPick: (id) => {
        if (id === MORE_COPY_LINK) copyLink()
        else if (id === MORE_COPY_KEY) copyKey()
        // The picker closes itself after this returns, so a second one waits a beat.
        else if (id === MORE_MOVE) setTimeout(() => openIssueMenu('project', issue.key, anchor))
        else if (id === MORE_ADD_RELATION) setTimeout(() => addRelation(anchor, issue.key))
        else if (id === MORE_LINK_PR) openPasteRow(issue.key)
        else if (id === MORE_ATTACH) void pickFiles().then((files) => uploadFiles(issue.key, files))
        else if (id === MORE_PAUSE) pause()
        else if (id === MORE_DELETE) remove()
      },
    })
  }
  const copyButton = (icon: string, label: string, onClick: () => void) => (
    <button type="button" className="icon-btn ghost hide-m copy-btn" onClick={onClick} data-tip={label} aria-label={label}>
      <Icon name={icon} />
    </button>
  )

  return (
    <>
      <Topbar
        crumbs={crumbs}
        back={back}
        right={
          <>
            {copyButton('link', 'Copy link', copyLink)}
            {copyButton('hash', 'Copy key', copyKey)}
          </>
        }
      />
      <div className="content">
        <IssueBody issue={issue} />
      </div>
    </>
  )
}

/**
 * Scrolls to the newest of what reached the viewer and flashes all of it once, for each new `flash`.
 * It waits until the activity holds the newest one.
 */
function useForYouFlash(forYou: ForYou | null, flash: number, history: LogEvent[] | undefined) {
  const done = useRef(0)
  useEffect(() => {
    if (!forYou || !flash || done.current === flash) return
    const at = (comment: string | null) => document.getElementById(comment ? COMMENT_ID_PREFIX + comment : FOR_YOU_DESCRIPTION_ID)
    const frame = requestAnimationFrame(() => {
      const newest = at(forYou.newest)
      if (!newest) return
      done.current = flash
      scrollToCard(newest, reducedMotion() ? 'auto' : 'smooth')
      const hits = [...forYou.comments].map(at)
      if (forYou.description) hits.push(at(null))
      for (const el of hits) if (el) flashCard(el)
    })
    return () => cancelAnimationFrame(frame)
  }, [forYou, flash, history])
}

/**
 * The issue under its top bar: title, properties, description, sub-issues and activity, all editable.
 * In a pane (the Inbox) it is one column with the properties as chips, as on a phone. There, what reached
 * the viewer is marked For you, and each new `flash` scrolls to the newest of it and flashes it once.
 */
export function IssueBody({ issue, pane = false, forYou = null, flash = 0 }: { issue: IssueT; pane?: boolean; forYou?: ForYou | null; flash?: number }) {
  const key = issue.key
  const me = useSession((s) => s.member!.id)
  const history = useReplica((s) => s.view.history[key])
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const replica = useReplica((s) => s.view)
  const phone = usePhone()
  const narrow = phone || pane
  const tlOrder = useUi((s) => s.tlOrder)
  const toggleOrder = useUi((s) => s.toggleTlOrder)
  useNow()
  const heldFiles = useUploads((s) => s.held)
  useEffect(() => {
    const hide = showHistory(key)
    return () => {
      hide()
      stopEditing()
    }
  }, [key])
  useForYouFlash(forYou, flash, history)

  const newest = tlOrder === 'newest'
  const orderLabel = newest ? 'Newest first' : 'Oldest first'
  const items = orderedActivity(activityItems(history ?? [], key, new Set(Object.keys(heldFiles)), replica.requests), mentionsOf(replica, key), tlOrder)
  // Keyed: what is typed for one issue must not be sent to the next one the page shows.
  const composer = <Composer key={issue.key} issueKey={issue.key} />
  const due = dueOf(issue)
  const description = <DescriptionEdit key={`description-${issue.key}`} issue={issue} />

  return (
    <ForYouContext.Provider value={forYou}>
      <div className={'issue' + (pane ? ' pane' : '')}>
        <div className="issue-main">
          <div className="issue-inner">
            <Banners issue={issue} me={me} />
            <RelationsTop issueKey={issue.key} />
            <TitleEdit key={`title-${issue.key}`} issue={issue} />
            <div className="mprops">
              <MenuButton kind="status" issueKey={issue.key} className="chip">
                <StatusIcon status={issue.status} />
                <span>{STATUS_LABEL[issue.status]}</span>
              </MenuButton>
              <MenuButton kind="assignee" issueKey={issue.key} className="chip">
                <Av member={assignee} size="s16" />
                <span>{assignee ? assignee.short : 'Assignee'}</span>
              </MenuButton>
              <MenuButton kind="epic" issueKey={issue.key} className="chip">
                <Icon name="layers" />
                <span>{epic ? epic.name + (epic.archived ? ' (archived)' : '') : 'Epic'}</span>
              </MenuButton>
              <button type="button" className="chip" data-menu="due" onClick={(e) => openDuePicker(issue.key, e.currentTarget)}>
                <Icon name="calendar" />
                <span>{due ? `Due ${dueLabel(due)}` : 'Due date'}</span>
              </button>
              <RepeatButton issue={issue} place="chips" />
              <MenuButton kind="complexity" issueKey={issue.key} className="chip">
                <Icon name="gauge" />
                <span>{issue.complexity ? COMPLEXITY_LABEL[issue.complexity] : 'Complexity'}</span>
              </MenuButton>
              <LabelChips issue={issue} />
              <MenuButton kind="labels" issueKey={issue.key} className="chip">
                <Icon name="plus" />
                <span>Label</span>
              </MenuButton>
            </div>
            {narrow && (
              <>
                <ActivityLine issue={issue} />
                <ClaimLine issue={issue} />
              </>
            )}
            {forYou?.description ? (
              <div className="block for-you-desc" id={FOR_YOU_DESCRIPTION_ID}>
                <div className="card for-you">
                  <ForYouTag />
                  {description}
                </div>
              </div>
            ) : (
              description
            )}
            <Attachments issueKey={issue.key} />
            <SubIssues issueKey={issue.key} />
            {narrow && (
              <div className="rl-mobile">
                <RelationsRail issueKey={issue.key} hideEmpty />
                <PullRequestsRail issueKey={issue.key} place={phone ? 'phone' : 'rail'} />
              </div>
            )}
            <section className="tl" aria-label="Activity">
              <div className="tl-h">
                <h2>Activity</h2>
                <button
                  className="btn ghost tl-order"
                  onClick={toggleOrder}
                  aria-label={`Order: ${orderLabel.toLowerCase()}. Change for every issue`}
                  title="Change the order for every issue"
                >
                  <Icon name="arrow-down-up" size="sm" />
                  <span>{orderLabel}</span>
                </button>
              </div>
              {newest && composer}
              <div className={'tl-list' + (newest ? ' newest' : '')}>
                {items.map((item, k) =>
                  item.kind === 'mention' ? (
                    <MentionLine key={`m-${item.mention.from}`} mention={item.mention} />
                  ) : item.kind === 'comment' ? (
                    <CommentCard key={item.ev.seq || `l${k}`} ev={item.ev} />
                  ) : item.kind === 'request' ? (
                    <ReqCard key={item.requestId} id={item.requestId} me={me} />
                  ) : item.kind === 'bundle' ? (
                    <BundleCard key={`bundle-${item.requestIds[0]}`} ids={item.requestIds} me={me} />
                  ) : (
                    <Line key={`${item.ev.seq || 'l' + k}-${item.change.t}-${k}`} item={item} />
                  ),
                )}
              </div>
              {!newest && composer}
            </section>
          </div>
        </div>
        {!pane && (
          <Rail issue={issue}>
            {!phone && (
              <>
                <RelationsRail issueKey={issue.key} />
                <PullRequestsRail issueKey={issue.key} place="rail" />
              </>
            )}
          </Rail>
        )}
      </div>
    </ForYouContext.Provider>
  )
}
