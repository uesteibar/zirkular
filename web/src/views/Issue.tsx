import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { togglePause } from '../replica/actions'
import { pauseOffered, pendingOnIssue, STATUS_LABEL } from '../replica/select'
import { loadHistory, useReplica } from '../replica/store'
import type { Issue as IssueT, LogEvent } from '../replica/types'
import { Sep, Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { copyText } from '../ui/clipboard'
import { Icon, StatusIcon } from '../ui/icons'
import { openMenu } from '../ui/menu'
import { Av, AvById, AvLink, Mention, NameLink, useMember } from '../ui/people'
import { Rich } from '../ui/rich'
import { isMobile, useUi } from '../ui/state'
import { abs, rel, relLong, useNow } from '../ui/time'
import { showToast } from '../ui/toast'
import { MenuButton } from './IssueRow'
import { ClaimLine } from './Claim'
import { NotFound } from './NotFound'
import { Composer } from './Composer'
import { ReqCard, ASKS } from './requests'
import { removeIssue } from './removeIssue'
import { activityItems, type ActivityItem } from './activity'
import { DescriptionEdit, TitleEdit } from './IssueEdit'
import { stopEditing } from '../editor/editing'
import { useSession } from '../session'

const MORE_COPY = 'copy-link'
const MORE_PAUSE = 'pause'
const MORE_DELETE = 'delete'
const PAUSE_TIP = 'Agents get issue.paused in their feed and stop working on it.'
const RESUME_TIP = 'Agents get issue.resumed in their feed when you resume.'

const Time = ({ at }: { at: number }) => <span className="t" data-tip={abs(at)}>· {rel(at)}</span>

function Line({ item }: { item: Extract<ActivityItem, { kind: 'line' }> }) {
  const { ev, change } = item
  const epicName = useReplica((s) => {
    const to = change.t === 'epic' ? change.to : null
    return to ? s.view.epics[to]?.name : undefined
  })
  const who = <NameLink id={ev.actor} />
  const [showPrevious, setShowPrevious] = useState(false)
  let lead = <AvLink id={ev.actor} />
  let body: React.ReactNode
  switch (change.t) {
    case 'created':
      body = <>{who} created the issue</>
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
    case 'label':
      body = (
        <>
          {who} {change.removed ? 'removed' : 'added'} the label{' '}
          <span className="chip">
            <span className="dot" />
            {change.label}
          </span>
        </>
      )
      break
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
          <button type="button" className="linkish" aria-expanded={showPrevious} onClick={() => setShowPrevious((v) => !v)}>
            description
          </button>
        </>
      )
      break
    case 'claimed':
      lead = <AvLink id={ev.actor} />
      body = (
        <>
          {who} claimed this{change.label ? ` · ${change.label}` : ''}
        </>
      )
      break
    case 'released':
      body = <>{who} released the claim</>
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
      {change.t === 'description' && showPrevious && (
        <div className="ev-prev desc">{change.from ? <Rich text={change.from} /> : <p className="no-desc">Nothing before</p>}</div>
      )}
    </>
  )
}

function CommentCard({ ev }: { ev: LogEvent }) {
  return (
    <div className="block">
      <AvLink id={ev.actor} />
      <div className="card">
        <div className="card-h">
          <NameLink id={ev.actor} />
          <span data-tip={abs(ev.at)}>· {rel(ev.at)}</span>
        </div>
        <div className="card-b">
          <Rich text={ev.payload.body} />
        </div>
      </div>
    </div>
  )
}

function jumpToRequest(id: string) {
  const block = document.getElementById(`req-${id}`)
  if (!block) return
  block.scrollIntoView({ block: 'center', behavior: 'smooth' })
  block.querySelector('.card')?.animate([{ boxShadow: '0 0 0 4px #e4e4e8' }, { boxShadow: '0 0 0 0 #e4e4e8' }], {
    duration: 1200,
    easing: 'cubic-bezier(.22,1,.36,1)',
  })
}

function Banners({ issue, me }: { issue: IssueT; me: string }) {
  const waiting = useReplica(useShallow((s) => pendingOnIssue(s.view, issue.key).filter((r) => r.to === me)))
  const pausedBy = useMember(issue.paused_by)
  return (
    <>
      {issue.paused_by && issue.paused_at && (
        <div className="banner">
          <Icon name="pause" />
          <span className="ev-in">
            Paused by {pausedBy ? <Mention id={pausedBy.id} /> : 'someone'}{' '}
            <span data-tip={abs(issue.paused_at)}>· {relLong(issue.paused_at)}</span>
          </span>
          <button className="btn" onClick={() => void togglePause(issue.key)}>
            <Icon name="play" size="sm" />
            Resume
          </button>
        </div>
      )}
      {waiting.map((r) => (
        <div className="banner" key={r.id}>
          <span className="ev-in">
            <Mention id={r.from} /> {ASKS[r.type]} <span data-tip={abs(r.created_at)}>· {relLong(r.created_at)}</span>
          </span>
          <button className="btn" onClick={() => jumpToRequest(r.id)}>
            Answer
          </button>
        </div>
      ))}
    </>
  )
}

export function Issue() {
  const { key = '' } = useParams()
  const navigate = useNavigate()
  const me = useSession((s) => s.member!.id)
  const issue = useReplica((s) => s.view.issues[key])
  const history = useReplica((s) => s.view.history[key])
  const project = useReplica((s) => (issue ? s.view.projects[issue.project_id] : undefined))
  const epic = useReplica((s) => (issue?.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue?.assignee_id)
  const canPause = useReplica((s) => pauseOffered(s.view, key))
  const tlOrder = useUi((s) => s.tlOrder)
  const toggleOrder = useUi((s) => s.toggleTlOrder)
  useNow()
  useEffect(() => {
    void loadHistory(key)
    return stopEditing
  }, [key])
  if (!issue || !project) return <NotFound />

  const newest = tlOrder === 'newest'
  const items = activityItems(history ?? [], tlOrder)
  const created = (history ?? [])[0]?.at ?? issue.created_at
  const back = epic ? path.project(project.id, epic.id) : path.project(project.id)
  const paused = !!issue.paused_by
  const labelChips = issue.labels.map((l) => (
    <MenuButton key={l} kind="labels" issueKey={issue.key} className="chip">
      <span className="dot" />
      {l}
    </MenuButton>
  ))
  const pause = () => void togglePause(issue.key)
  const remove = () => removeIssue(issue.key, navigate)
  const crumbs = (
    <>
      <Link className="crumb-project" to={path.project(project.id)}>
        {project.name}
      </Link>
      <Sep />
      <span className="show-m crumb-dot">·</span>
      {epic && (
        <>
          <Link className="hide-m" to={path.project(project.id, epic.id)}>
            {epic.name}
          </Link>
          <Sep />
        </>
      )}
      <b className="key" style={{ color: 'var(--t1)' }}>
        {issue.key}
      </b>
    </>
  )
  const copyLink = () => {
    void copyText(window.location.href).then((ok) => showToast(ok ? 'Link copied' : 'Copy failed', ok ? 'link' : 'x'))
  }
  // Copy link, Delete, and on a phone Pause live here, away from the properties.
  const openMore = (anchor: Element) => {
    const phone = isMobile()
    openMenu(anchor, {
      sig: 'issue-more',
      kind: 'pick',
      title: issue.key,
      search: false,
      items: [
        { id: MORE_COPY, label: 'Copy link', lead: <Icon name="link" size="sm" /> },
        ...(phone && canPause
          ? [{ id: MORE_PAUSE, label: paused ? 'Resume issue' : 'Pause issue', lead: <Icon name={paused ? 'play' : 'pause'} size="sm" /> }]
          : []),
        { id: MORE_DELETE, label: 'Delete issue', lead: <Icon name="trash-2" size="sm" />, hint: phone ? undefined : '⌘⌫' },
      ],
      selected: () => [],
      onPick: (id) => {
        if (id === MORE_COPY) copyLink()
        else if (id === MORE_PAUSE) pause()
        else if (id === MORE_DELETE) remove()
      },
    })
  }
  const prop = (label: string, node: React.ReactNode) => (
    <div className="prop">
      <span className="prop-l">{label}</span>
      {node}
    </div>
  )
  const orderLabel = newest ? 'Newest first' : 'Oldest first'
  const composer = <Composer issueKey={issue.key} />

  return (
    <>
      <Topbar
        crumbs={crumbs}
        back={back}
        right={
          <button className="icon-btn more" onClick={(e) => openMore(e.currentTarget)} title="More" aria-label="More" aria-haspopup="menu">
            <Icon name="ellipsis" />
          </button>
        }
      />
      <div className="content">
        <div className="issue">
          <div className="issue-main">
            <div className="issue-inner">
              <Banners issue={issue} me={me} />
              <TitleEdit key={`title-${issue.key}`} issue={issue} />
              <div className="mprops">
                <MenuButton kind="status" issueKey={issue.key} className="chip">
                  <StatusIcon status={issue.status} />
                  {STATUS_LABEL[issue.status]}
                </MenuButton>
                <MenuButton kind="assignee" issueKey={issue.key} className="chip">
                  <Av member={assignee} size="s16" />
                  {assignee ? assignee.short : 'Assignee'}
                </MenuButton>
                <MenuButton kind="epic" issueKey={issue.key} className="chip">
                  <Icon name="layers" />
                  {epic ? epic.name : 'Epic'}
                </MenuButton>
                {labelChips}
                <MenuButton kind="labels" issueKey={issue.key} className="chip">
                  <Icon name="plus" />
                  Label
                </MenuButton>
              </div>
              <DescriptionEdit key={`description-${issue.key}`} issue={issue} />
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
                    {orderLabel}
                  </button>
                </div>
                {newest && composer}
                <div className={'tl-list' + (newest ? ' newest' : '')}>
                  {items.map((item, k) =>
                    item.kind === 'comment' ? (
                      <CommentCard key={item.ev.seq || `l${k}`} ev={item.ev} />
                    ) : item.kind === 'request' ? (
                      <ReqCard key={item.requestId} id={item.requestId} me={me} />
                    ) : (
                      <Line key={`${item.ev.seq || 'l' + k}-${item.change.t}-${k}`} item={item} />
                    ),
                  )}
                </div>
                {!newest && composer}
              </section>
            </div>
          </div>
          <aside className="props" aria-label="Properties">
            {prop(
              'Status',
              <MenuButton kind="status" issueKey={issue.key} className="pick" title="Change status (S)">
                <StatusIcon status={issue.status} />
                <span>{STATUS_LABEL[issue.status]}</span>
              </MenuButton>,
            )}
            {prop(
              'Assignee',
              <MenuButton
                kind="assignee"
                issueKey={issue.key}
                className={'pick' + (assignee ? '' : ' muted')}
                title="Change assignee (A)"
              >
                <AvById id={issue.assignee_id} />
                <span>{assignee ? assignee.name : 'No assignee'}</span>
              </MenuButton>,
            )}
            <ClaimLine issue={issue} />
            {prop(
              'Project',
              <Link className="pick" to={path.project(project.id)}>
                <Icon name="box" size="sm" />
                <span>{project.name}</span>
              </Link>,
            )}
            {prop(
              'Epic',
              <MenuButton kind="epic" issueKey={issue.key} className={'pick' + (epic ? '' : ' muted')} title="Change epic (E)">
                <Icon name="layers" size="sm" />
                <span>{epic ? epic.name : 'No epic'}</span>
              </MenuButton>,
            )}
            <div className="prop" style={{ alignItems: 'start' }}>
              <span className="prop-l" style={{ paddingTop: 8 }}>
                Labels
              </span>
              <div className="labels">
                {labelChips}
                <MenuButton kind="labels" issueKey={issue.key} className="chip add-chip on" title="Add label (L)">
                  <Icon name="plus" />
                  {issue.labels.length ? '' : 'Add label'}
                </MenuButton>
              </div>
            </div>
            <hr />
            {canPause && (
              <>
                <button className="pick" onClick={pause} data-tip={paused ? RESUME_TIP : PAUSE_TIP}>
                  <Icon name={paused ? 'play' : 'pause'} size="sm" />
                  <span>{paused ? 'Resume issue' : 'Pause issue'}</span>
                  <kbd style={{ marginLeft: 'auto' }}>P</kbd>
                </button>
                <hr />
              </>
            )}
            {prop(
              'Created',
              <span className="pick static" data-tip={abs(created)}>
                <Mention id={issue.creator_id} />
                <span className="muted">{rel(created)} ago</span>
              </span>,
            )}
            {prop(
              'Updated',
              <span className="pick static num" data-tip={abs(issue.updated_at)}>
                <span>{relLong(issue.updated_at)}</span>
              </span>,
            )}
          </aside>
        </div>
      </div>
    </>
  )
}
