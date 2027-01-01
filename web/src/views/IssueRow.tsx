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
import { isClosed } from '../ui/dueDate'
import { useUi } from '../ui/state'
import { abs, shortDate, useNow } from '../ui/time'
import { LaneHeader } from './board/LaneHeader'
import { laneData, laneDefs, laneKey, type Lane } from './board/lanes'
import type { PageDisplay } from './saved/usePage'
import { ActivityBadge, useActivity } from './AgentActivity'
import { assigneeState } from './assigneeState'
import { DueChip } from './DueChip'
import { ParentCrumb, RelationMarks } from './issue/RelationMarks'

/** A button that opens a property menu and swallows the click so the row does not open. */
export function MenuButton({
  kind,
  issueKey,
  className,
  title,
  label,
  tip,
  children,
}: {
  kind: IssueMenuKind
  issueKey: string
  className: string
  title?: string
  label?: string
  /** The app's tooltip, in place of the browser's `title`. */
  tip?: string
  children: ReactNode
}) {
  return (
    <button
      className={className}
      title={title}
      aria-label={label}
      data-tip={tip}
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

/**
 * The assignee's avatar on a card or row: a ring while the issue is claimed, a badge while its agent works or waits.
 * With either one, the tooltip and the label say it in words.
 */
export function AssigneeButton({ issue }: { issue: Issue }) {
  const now = useNow()
  const assignee = useMember(issue.assignee_id)
  const reported = useActivity(issue)
  const members = useReplica((s) => s.view.members)
  const { claimed, activity, words } = assigneeState(issue, reported, members, now)
  const plain = assignee ? `Assignee: ${assignee.name}. Change` : 'Assign'
  const said = words && (assignee ? `Assignee: ${words}. Change` : `${words}. Assign`)
  return (
    <MenuButton
      kind="assignee"
      issueKey={issue.key}
      className="hit av-btn"
      title={words ? undefined : (assignee ? 'Assignee: ' + assignee.name : 'Assign') + ' (A)'}
      label={said ?? plain}
      tip={words ?? undefined}
    >
      <AvById id={issue.assignee_id} />
      {claimed && <span className="claim-ring" />}
      {activity && <ActivityBadge state={activity} />}
    </MenuButton>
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
      <AssigneeButton issue={issue} />
      <span className="time" data-tip={'Created ' + abs(issue.created_at)}>
        {shortDate(issue.created_at)}
      </span>
    </div>
  )
}

/** Nothing to list. `filtered` says that the page's filters are why. */
export function EmptyList({ filtered }: { filtered?: boolean }) {
  return (
    <div className="empty">
      <div>
        <Icon name="list-todo" />
        <h2>{filtered ? 'No issues match' : 'No issues here'}</h2>
        {filtered ? (
          <p>Change or clear a filter.</p>
        ) : (
          <>
            <p className="by-key">
              Press <kbd>C</kbd> to create one.
            </p>
            <p className="by-touch">Tap + to create one.</p>
          </>
        )}
      </div>
    </div>
  )
}

/** Issues by status, like the prototype's list, in one block for each lane when the page groups them: by project, epic or assignee. */
export function GroupedIssues({ projectId, issues, display }: { projectId?: string; issues: Issue[]; display: PageDisplay }) {
  const { scope, canceledOpen, toggleCanceled } = display
  const by = display.settings.group
  const view = useReplica((s) => s.view)
  const me = useSession((s) => s.member?.id)
  const closedLanes = useUi((s) => s.laneClosed)
  const toggleLane = useUi((s) => s.toggleLane)
  if (!issues.length) return <EmptyList />
  const shown = canceledOpen ? issues : issues.filter((i) => i.status !== 'canceled')
  const canceled = issues.length - shown.length
  // One key column for the whole list, as wide as its widest key.
  const keyColumn = { '--keyw': `calc(${Math.max(...issues.map((i) => i.key.length))}ch + 2px)` } as CSSProperties
  return (
    <>
      {laneDefs(view, projectId, shown, by, me).map((lane) => {
        const mine = shown.filter(lane.match)
        const lk = laneKey(scope, by, lane.id)
        const closed = !!closedLanes[lk]
        return (
          <Fragment key={lane.id}>
            {by !== 'none' && (
              <LaneHeader
                lane={lane}
                by={by}
                count={mine.length}
                closed={closed}
                onToggle={() => toggleLane(lk)}
                onAdd={lane.project ? () => requestNewIssue(undefined, lane.project) : undefined}
              />
            )}
            {!closed && <StatusGroups issues={mine} display={display} lane={lane} keyColumn={keyColumn} />}
          </Fragment>
        )
      })}
      {canceled > 0 && (
        <button className="list-foot" onClick={toggleCanceled}>
          Show {canceled} canceled
        </button>
      )}
    </>
  )
}

/** What the header of a status group does when pressed: Done folds, Canceled goes. The others, and one a filter asks for, stay open. */
const foldOf = (status: Status, { toggleDone, toggleCanceled }: PageDisplay) => (status === 'done' ? toggleDone : status === 'canceled' ? toggleCanceled : undefined)

function StatusGroups({ issues, display, lane, keyColumn }: { issues: Issue[]; display: PageDisplay; lane: Lane; keyColumn: CSSProperties }) {
  const now = useNow()
  return (
    <>
      {LIST_ORDER.filter((s) => display.canceledOpen || s !== 'canceled').map((s: Status) => {
        const items = issues.filter((i) => i.status === s).sort(byRank)
        const open = s !== 'done' || display.doneOpen
        const recent = s === 'done' ? doneRecent(items, now) : 0
        return (
          <section key={s} className={'lgroup' + (items.length ? '' : ' vacant')} data-status={s}>
            <div className="group-h">
              <GroupName status={s} count={items.length} open={open} onFold={foldOf(s, display)} />
              {recent > 0 && <span className="group-sum">{recent} in the last 24h</span>}
              {!isClosed(s) && <GroupAdd status={s} lane={lane} />}
            </div>
            <div className={'lrows' + (open ? '' : ' collapsed')} data-status={s} data-lane={lane.id} {...laneData(lane)} style={keyColumn}>
              {open && items.map((i) => <IssueRow key={i.key} issue={i} hideEpic={display.settings.group === 'epic'} />)}
            </div>
          </section>
        )
      })}
    </>
  )
}

function GroupName({ status, count, open, onFold }: { status: Status; count: number; open: boolean; onFold?: () => void }) {
  const name = (
    <>
      <Chevron open={open} small />
      <StatusIcon status={status} />
      {STATUS_LABEL[status]} <span className="n">{count}</span>
    </>
  )
  if (!onFold) return <span className="group-fold">{name}</span>
  return (
    <button className="group-fold" aria-expanded={open} onClick={onFold}>
      {name}
    </button>
  )
}

/** Starts an issue with this status, in the lane's project, epic or assignee. */
function GroupAdd({ status, lane }: { status: Status; lane: Lane }) {
  const label = `New issue in ${STATUS_LABEL[status]}`
  return (
    <button className="icon-btn group-add" data-act="new-issue" data-status={status} data-tip={label} aria-label={label} onClick={() => useUi.getState().openNewIssue(status, lane.project, lane.set)}>
      <Icon name="plus" size="sm" />
    </button>
  )
}
