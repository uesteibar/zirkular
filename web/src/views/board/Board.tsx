import { ActivityMark, useActivity } from '../AgentActivity'
import { ClaimDot } from '../Claim'
import { Fragment, useLayoutEffect, useRef } from 'react'
import { useNavigate } from 'react-router'
import { useSession } from '../../session'
import { byRank, doneRecent, pendingOnIssue, STATUS_LABEL } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Issue, Status } from '../../replica/types'
import { path } from '../../shell/routes'
import { requestNewIssue } from '../../shell/Topbar'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvById, useMember } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { isMobile, useUi } from '../../ui/state'
import type { PageDisplay } from '../saved/usePage'
import { useNow } from '../../ui/time'
import { DueChip } from '../DueChip'
import { MenuButton, PausedMark, WaitingMark } from '../IssueRow'
import { ParentCrumb, RelationMarks, useHasMarks } from '../issue/RelationMarks'
import { LaneHeader } from './LaneHeader'
import { BOARD_COLUMNS, laneData, laneDefs, laneKey, openingColumn } from './lanes'

/** Done sits narrow until opened. */
const CANCELED: Status = 'canceled'

/** Without a `projectId` the board shows every project the member sees. */
type Props = { projectId?: string; issues: Issue[]; display: PageDisplay }

export function Board({ projectId, issues, display }: Props) {
  const { scope, doneOpen, toggleDone, canceledOpen, toggleCanceled } = display
  const by = display.settings.group
  // Under its epic's header a card does not say its epic again.
  const hideEpic = by === 'epic'
  const view = useReplica((s) => s.view)
  const closedLanes = useUi((s) => s.laneClosed)
  const toggleLane = useUi((s) => s.toggleLane)
  const now = useNow()
  const me = useSession((s) => s.member?.id)
  const shown = canceledOpen ? issues : issues.filter((i) => i.status !== CANCELED)
  const lanes = laneDefs(view, projectId, shown, by, me)
  // Cards of different projects share a lane unless the lanes are the projects.
  const withProject = !projectId && by !== 'project'
  const columns = canceledOpen ? [...BOARD_COLUMNS, CANCELED] : BOARD_COLUMNS
  const template = columns.map((s) => (s === 'done' && !doneOpen ? 'var(--donew)' : 'minmax(var(--colmin), var(--colmax))')).join(' ')
  const open = columns.length - (doneOpen ? 0 : 1)
  const minWidth = `calc(${open} * var(--colmin) + ${doneOpen ? 0 : 1} * var(--donew) + ${columns.length - 1} * var(--colgap) + 2 * var(--pad))`
  const canceled = issues.length - shown.length

  // A phone shows one column: open on the first that has something. Only as the board opens, so nothing
  // that changes later moves it.
  const board = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const el = board.current
    if (!el || !isMobile()) return
    const at = openingColumn(columns, issues)
    const head = el.querySelectorAll<HTMLElement>('.kh')[at]
    el.scrollLeft = at && head ? head.offsetLeft - parseFloat(getComputedStyle(head).scrollMarginLeft) : 0
  }, [scope])

  return (
    <div className="board" id="board" ref={board}>
      <div className={'bgrid' + (by === 'none' ? ' single' : '')} style={{ gridTemplateColumns: template, minWidth }}>
        {columns.map((s) => {
          const n = issues.filter((i) => i.status === s).length
          if (s === 'done') return <ClosedHead key={s} status={s} count={n} open={doneOpen} onToggle={toggleDone} />
          if (s === CANCELED) return <ClosedHead key={s} status={s} count={n} open onToggle={toggleCanceled} />
          return <OpenHead key={s} status={s} count={n} />
        })}
        {lanes.map((lane) => {
          const items = shown.filter(lane.match)
          const lk = laneKey(scope, by, lane.id)
          const closed = !!closedLanes[lk]
          return (
            <Fragment key={lane.id}>
              {by !== 'none' && (
                <LaneHeader
                  lane={lane}
                  by={by}
                  count={items.length}
                  closed={closed}
                  onToggle={() => toggleLane(lk)}
                  onAdd={lane.project ? () => requestNewIssue(undefined, lane.project) : undefined}
                />
              )}
              {!closed &&
                columns.map((s) => {
                  const cell = items.filter((i) => i.status === s).sort(byRank)
                  if (s === 'done' && !doneOpen)
                    return (
                      <div key={s} className="kcell kcell-done" data-status="done" data-lane={lane.id} {...laneData(lane)}>
                        {cell.length > 0 && (
                          <button className="done-sum" onClick={toggleDone}>
                            {cell.length} done
                            {doneRecent(cell, now) > 0 && <span>{doneRecent(cell, now)} in the last 24h</span>}
                          </button>
                        )}
                      </div>
                    )
                  return (
                    <div key={s} className="kcell" data-status={s} data-lane={lane.id} {...laneData(lane)}>
                      {cell.map((i) => (
                        <KCard key={i.key} issue={i} hideEpic={hideEpic} withProject={withProject} />
                      ))}
                    </div>
                  )
                })}
            </Fragment>
          )
        })}
      </div>
      {canceled > 0 && (
        <button className="k-foot" onClick={toggleCanceled}>
          Show {canceled} canceled
        </button>
      )}
    </div>
  )
}

/** What pressing the header of Done or Canceled does. */
const foldTitle = (status: Status, open: boolean) => (status === CANCELED ? 'Hide Canceled' : `${open ? 'Collapse' : 'Expand'} Done`)

/** The header of a column that folds or goes. With no `onToggle` a filter asks for it by name, and it stays. */
function ClosedHead({ status, count, open, onToggle }: { status: Status; count: number; open: boolean; onToggle?: () => void }) {
  return (
    <div className="kh kh-done">
      <button className="kh-toggle" aria-expanded={open} title={onToggle && foldTitle(status, open)} disabled={!onToggle} onClick={onToggle}>
        <StatusIcon status={status} />
        <span>{STATUS_LABEL[status]}</span>
        <span className="n">{count}</span>
        {onToggle && <Icon name={open ? 'chevron-right' : 'chevron-down'} size="sm" />}
      </button>
    </div>
  )
}

function OpenHead({ status, count }: { status: Status; count: number }) {
  const label = `New issue in ${STATUS_LABEL[status]}`
  return (
    <div className="kh" data-status={status}>
      <StatusIcon status={status} />
      <span>{STATUS_LABEL[status]}</span>
      <span className="n">{count}</span>
      <button className="icon-btn" data-act="new-issue" data-status={status} data-tip={label} aria-label={label} onClick={() => requestNewIssue(status)}>
        <Icon name="plus" size="sm" />
      </button>
    </div>
  )
}

export function KCard({ issue, hideEpic, withProject }: { issue: Issue; hideEpic: boolean; /** Draw the project icon by the key, where the lane does not say the project. */ withProject?: boolean }) {
  const navigate = useNavigate()
  const waiting = useReplica((s) => pendingOnIssue(s.view, issue.key).length > 0)
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const label = STATUS_LABEL[issue.status as Status]
  const showEpic = !!epic && !hideEpic
  const hasMarks = useHasMarks(issue.key, true)
  const active = !!useActivity(issue)
  const hasMeta = active || !!issue.paused_by || waiting || hasMarks || showEpic || !!issue.due_date || issue.labels.length > 0
  return (
    <div
      className="kcard"
      role="link"
      tabIndex={0}
      data-key={issue.key}
      onClick={(e) => {
        if (!(e.target as Element).closest('a')) void navigate(path.issue(issue.key))
      }}
    >
      <div className="k-top">
        <span className="key">
          {withProject && <ProjectIcon id={issue.project_id} size="sm" />}
          {issue.key}
        </span>
        <ParentCrumb issueKey={issue.key} />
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
      </div>
      <div className="k-main">
        <MenuButton
          kind="status"
          issueKey={issue.key}
          className="hit st-btn"
          title={`Status: ${label} (S)`}
          label={`Status: ${label}. Change`}
        >
          <StatusIcon status={issue.status} />
        </MenuButton>
        <div className="k-title">{issue.title}</div>
      </div>
      {hasMeta && (
        <div className="k-meta">
          <RelationMarks issueKey={issue.key} hidePullRequests />
          {issue.paused_by && <PausedMark issue={issue} />}
          <ActivityMark issue={issue} />
          {waiting && <WaitingMark issueKey={issue.key} />}
          {showEpic && (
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
        </div>
      )}
    </div>
  )
}
