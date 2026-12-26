import { Fragment, type CSSProperties, type MouseEvent, type ReactNode } from 'react'
import { useNavigate } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { pendingOnIssue, byRank, waitingOn, doneRecent, LIST_ORDER, STATUS_LABEL } from '../replica/select'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import type { Issue, Status } from '../replica/types'
import { openIssueMenu, type IssueMenuKind } from '../shell/issueMenus'
import { path } from '../shell/routes'
import { requestNewIssue } from '../shell/Topbar'
import { Chevron, Icon, StatusIcon } from '../ui/icons'
import { AvById, useMember } from '../ui/people'
import { useUi } from '../ui/state'
import { abs, shortDate, useNow } from '../ui/time'
import { LaneHeader } from './board/LaneHeader'
import { ALL_LANE, canceledKey, doneKey, laneKey, type Lane } from './board/lanes'
import { ClaimDot } from './Claim'
import { DueChip } from './DueChip'
import { ParentCrumb, RelationMarks } from './issue/RelationMarks'

/** A button that opens a property menu and swallows the click so the row does not open. */
export function MenuButton({
  kind,
  issueKey,
  className,
  title,
  label,
  children,
}: {
  kind: IssueMenuKind
  issueKey: string
  className: string
  title?: string
  label?: string
  children: ReactNode
}) {
  return (
    <button
      className={className}
      title={title}
      aria-label={label}
      data-menu={kind}
      onClick={(e: MouseEvent<HTMLButtonElement>) => {
        e.preventDefault()
        e.stopPropagation()
        openIssueMenu(kind, issueKey, e.currentTarget)
      }}
    >
      {children}
    </button>
  )
}

export function PausedMark({ issue }: { issue: Issue }) {
  const by = useMember(issue.paused_by)
  return (
    <span className="paused-mark" title={`Paused by ${by?.short ?? 'someone'}`}>
      <Icon name="pause" />
      <span>Paused</span>
    </span>
  )
}

/** Solid when the user has to answer; an outline with the person's name when someone else does. */
export function WaitingMark({ issueKey }: { issueKey: string }) {
  const me = useSession((s) => s.member!.id)
  const waiting = useReplica(useShallow((s) => waitingOn(s.view, issueKey, me)))
  const who = useMember(waiting?.who)
  if (!waiting) return null
  return (
    <span
      className={'waiting-mark' + (waiting.mine ? ' mine' : '')}
      title={waiting.mine ? 'An agent is waiting for your answer' : `An agent is waiting for ${who?.short ?? 'someone'}`}
    >
      <Icon name="inbox" />
      <span>{waiting.mine ? 'Waiting' : `Waiting · ${who?.short ?? ''}`}</span>
    </span>
  )
}

function IssueRow({ issue, hideEpic }: { issue: Issue; hideEpic?: boolean }) {
  const navigate = useNavigate()
  const waiting = useReplica((s) => pendingOnIssue(s.view, issue.key).length > 0)
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const label = STATUS_LABEL[issue.status]
  return (
    <div
      className="row"
      role="link"
      tabIndex={-1}
      data-key={issue.key}
      onClick={(e) => {
        if (!(e.target as Element).closest('a')) void navigate(path.issue(issue.key))
      }}
    >
      <span className="key">
        {issue.key}
        <ParentCrumb issueKey={issue.key} />
      </span>
      <MenuButton
        kind="status"
        issueKey={issue.key}
        className="hit st-btn"
        title={`Status: ${label} (S)`}
        label={`Status: ${label}. Change`}
      >
        <StatusIcon status={issue.status} />
      </MenuButton>
      <span className="r-title">
        <span className="r-text">{issue.title}</span>
        <ParentCrumb issueKey={issue.key} />
        {issue.paused_by && <PausedMark issue={issue} />}
        {waiting && <WaitingMark issueKey={issue.key} />}
        <RelationMarks issueKey={issue.key} />
      </span>
      <span className="r-meta">
        {epic && !hideEpic && (
          <MenuButton kind="epic" issueKey={issue.key} className="chip" title="Epic (E)">
            <Icon name="layers" />
            <span>{epic.name}{epic.archived && ' (archived)'}</span>
          </MenuButton>
        )}
        <DueChip issue={issue} />
        {issue.labels.map((l) => (
          <MenuButton key={l} kind="labels" issueKey={issue.key} className="chip" title="Labels (L)">
            <span className="dot" />
            <span>{l}</span>
          </MenuButton>
        ))}
        <MenuButton kind="labels" issueKey={issue.key} className="chip add-chip" title="Add label (L)" label="Add label">
          <Icon name="plus" />
        </MenuButton>
      </span>
      <MenuButton
        kind="assignee"
        issueKey={issue.key}
        className="hit av-btn"
        title={(assignee ? 'Assignee: ' + assignee.name : 'Assign') + ' (A)'}
        label={assignee ? `Assignee: ${assignee.name}. Change` : 'Assign'}
      >
        <AvById id={issue.assignee_id} />
        <ClaimDot issue={issue} />
      </MenuButton>
      <span className="time" data-tip={'Created ' + abs(issue.created_at)}>
        {shortDate(issue.created_at)}
      </span>
    </div>
  )
}

export function EmptyList() {
  return (
    <div className="empty">
      <div>
        <Icon name="list-todo" />
        <h2>No issues here</h2>
        <p className="by-key">
          Press <kbd>C</kbd> to create one.
        </p>
        <p className="by-touch">Tap + to create one.</p>
      </div>
    </div>
  )
}

/** Issues by status, like the prototype's list. Done is collapsed. With `lanes` (the projects), each lane is a block of its own. */
export function GroupedIssues({ issues, scope, hideEpic, lanes }: { issues: Issue[]; scope: string; hideEpic?: boolean; lanes?: Lane[] }) {
  const canceledOpen = useUi((s) => !!s.canceledOpen[canceledKey(scope)])
  const toggleCanceled = useUi((s) => s.toggleCanceled)
  const closedLanes = useUi((s) => s.laneClosed)
  const toggleLane = useUi((s) => s.toggleLane)
  if (!issues.length) return <EmptyList />
  const canceled = issues.filter((i) => i.status === 'canceled').length
  // One key column for the whole list, as wide as its widest key.
  const keyColumn = { '--keyw': `calc(${Math.max(...issues.map((i) => i.key.length))}ch + 2px)` } as CSSProperties
  return (
    <>
      {lanes ? (
        lanes.map((lane) => {
          const mine = issues.filter(lane.match)
          const lk = laneKey(scope, 'project', lane.id)
          const closed = !!closedLanes[lk]
          return (
            <Fragment key={lane.id}>
              <LaneHeader
                lane={lane}
                by="project"
                count={mine.filter((i) => canceledOpen || i.status !== 'canceled').length}
                closed={closed}
                onToggle={() => toggleLane(lk)}
                onAdd={() => requestNewIssue(undefined, lane.project)}
              />
              {!closed && <StatusGroups issues={mine} scope={scope} hideEpic={hideEpic} keyColumn={keyColumn} project={lane.project} />}
            </Fragment>
          )
        })
      ) : (
        <StatusGroups issues={issues} scope={scope} hideEpic={hideEpic} keyColumn={keyColumn} />
      )}
      {canceled > 0 && !canceledOpen && (
        <button className="list-foot" onClick={() => toggleCanceled(canceledKey(scope))}>
          Show {canceled} canceled
        </button>
      )}
    </>
  )
}

type GroupsProps = { issues: Issue[]; scope: string; hideEpic?: boolean; keyColumn: CSSProperties; /** The project of a project lane: a drop here stays in it. */ project?: string }

function StatusGroups({ issues, scope, hideEpic, keyColumn, project }: GroupsProps) {
  const doneOpen = useUi((s) => !!s.doneOpen[doneKey(scope)])
  const toggleDone = useUi((s) => s.toggleDone)
  const canceledOpen = useUi((s) => !!s.canceledOpen[canceledKey(scope)])
  const toggleCanceled = useUi((s) => s.toggleCanceled)
  const now = useNow()
  return (
    <>
      {LIST_ORDER.filter((s) => canceledOpen || s !== 'canceled').map((s: Status) => {
        const items = issues.filter((i) => i.status === s).sort(byRank)
        const isDone = s === 'done'
        const isCanceled = s === 'canceled'
        const open = !isDone || doneOpen
        return (
          <section key={s} className={'lgroup' + (items.length ? '' : ' empty')} data-status={s}>
            <div className="group-h">
              {isDone || isCanceled ? (
                <button
                  className="group-fold"
                  aria-expanded={open}
                  onClick={() => (isDone ? toggleDone(doneKey(scope)) : toggleCanceled(canceledKey(scope)))}
                >
                  <Chevron open={open} small />
                  <StatusIcon status={s} />
                  {STATUS_LABEL[s]} <span className="n">{items.length}</span>
                </button>
              ) : (
                <span className="group-fold">
                  <Chevron open small />
                  <StatusIcon status={s} />
                  {STATUS_LABEL[s]} <span className="n">{items.length}</span>
                </span>
              )}
              {isDone && doneRecent(items, now) > 0 && (
                <span className="group-sum">{doneRecent(items, now)} in the last 24h</span>
              )}
              {!isDone && !isCanceled && (
                <button
                  className="icon-btn group-add"
                  data-act="new-issue"
                  data-status={s}
                  data-tip={`New issue in ${STATUS_LABEL[s]}`}
                  aria-label={`New issue in ${STATUS_LABEL[s]}`}
                  onClick={() => requestNewIssue(s, project)}
                >
                  <Icon name="plus" size="sm" />
                </button>
              )}
            </div>
            <div className={'lrows' + (open ? '' : ' collapsed')} data-status={s} data-lane={ALL_LANE} data-project={project} style={keyColumn}>
              {open && items.map((i) => <IssueRow key={i.key} issue={i} hideEpic={hideEpic} />)}
            </div>
          </section>
        )
      })}
    </>
  )
}
