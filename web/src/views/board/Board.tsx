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
import { useNow } from '../../ui/time'
import { DueChip } from '../DueChip'
import { MenuButton, PausedMark, WaitingMark } from '../IssueRow'
import { ParentCrumb, RelationMarks, useHasMarks } from '../issue/RelationMarks'
import { LaneHeader } from './LaneHeader'
import { BOARD_COLUMNS, canceledKey, doneKey, laneDefs, laneKey, openingColumn, type Grouping, type Lane } from './lanes'

/** Done sits narrow until opened. */
const CANCELED: Status = 'canceled'

/** Without a `projectId` the board shows every project the member sees. */
type Props = { projectId?: string; scope: string; issues: Issue[]; by: Grouping; hideEpic: boolean }

export function Board({ projectId, scope, issues, by, hideEpic }: Props) {
  const view = useReplica((s) => s.view)
  const doneOpen = useUi((s) => !!s.doneOpen[doneKey(scope)])
  const closedLanes = useUi((s) => s.laneClosed)
  const toggleDone = useUi((s) => s.toggleDone)
  const canceledOpen = useUi((s) => !!s.canceledOpen[canceledKey(scope)])
  const toggleCanceled = useUi((s) => s.toggleCanceled)
  const toggleLane = useUi((s) => s.toggleLane)
  const now = useNow()
  const doneId = doneKey(scope)
  const me = useSession((s) => s.member?.id)
  const lanes = laneDefs(view, projectId, issues, by, me)
  // Cards of different projects share a lane unless the lanes are the projects.
  const withProject = !projectId && by !== 'project'
  const columns = canceledOpen ? [...BOARD_COLUMNS, CANCELED] : BOARD_COLUMNS
  const template = columns.map((s) => (s === 'done' && !doneOpen ? 'var(--donew)' : 'minmax(var(--colmin), var(--colmax))')).join(' ')
  const open = columns.length - (doneOpen ? 0 : 1)
  const minWidth = `calc(${open} * var(--colmin) + ${doneOpen ? 0 : 1} * var(--donew) + ${columns.length - 1} * var(--colgap) + 2 * var(--pad))`
  const canceled = issues.filter((i) => i.status === 'canceled').length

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
          return s === 'done' ? (
            <div key={s} className="kh kh-done">
              <button
                className="kh-toggle"
                aria-expanded={doneOpen}
                title={`${doneOpen ? 'Collapse' : 'Expand'} Done`}
                onClick={() => toggleDone(doneId)}
              >
                <StatusIcon status={s} />
                <span>{STATUS_LABEL[s]}</span>
                <span className="n">{n}</span>
                <Icon name={doneOpen ? 'chevron-right' : 'chevron-down'} size="sm" />
              </button>
            </div>
          ) : s === CANCELED ? (
            <div key={s} className="kh kh-done">
              <button
                className="kh-toggle"
                aria-expanded
                title="Hide Canceled"
                onClick={() => toggleCanceled(canceledKey(scope))}
              >
                <StatusIcon status={s} />
                <span>{STATUS_LABEL[s]}</span>
                <span className="n">{n}</span>
                <Icon name="chevron-right" size="sm" />
              </button>
            </div>
          ) : (
            <div key={s} className="kh">
              <StatusIcon status={s} />
              <span>{STATUS_LABEL[s]}</span>
              <span className="n">{n}</span>
              <button
                className="icon-btn"
                data-act="new-issue"
                data-status={s}
                data-tip={`New issue in ${STATUS_LABEL[s]}`}
                aria-label={`New issue in ${STATUS_LABEL[s]}`}
                onClick={() => requestNewIssue(s)}
              >
                <Icon name="plus" size="sm" />
              </button>
            </div>
          )
        })}
        {lanes.map((lane) => {
          const items = issues.filter((i) => (canceledOpen || i.status !== 'canceled') && lane.match(i))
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
                          <button className="done-sum" onClick={() => toggleDone(doneId)}>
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
      {canceled > 0 && !canceledOpen && (
        <button className="k-foot" onClick={() => toggleCanceled(canceledKey(scope))}>
          Show {canceled} canceled
        </button>
      )}
    </div>
  )
}

/** What a drop on a lane's cells sets (the epic or the assignee the lane stands for), or stays within (its project). */
function laneData(lane: Lane) {
  const [field, value] = Object.entries(lane.set ?? {})[0] ?? []
  if (lane.project) return { 'data-project': lane.project }
  return field ? { 'data-set-field': field, 'data-set-value': (value as string | null) ?? '' } : {}
}

export function KCard({ issue, hideEpic, withProject }: { issue: Issue; hideEpic: boolean; /** Draw the project icon by the key, where the lane does not say the project. */ withProject?: boolean }) {
  const navigate = useNavigate()
  const waiting = useReplica((s) => pendingOnIssue(s.view, issue.key).length > 0)
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const label = STATUS_LABEL[issue.status as Status]
  const showEpic = !!epic && !hideEpic
  const hasMarks = useHasMarks(issue.key, true)
  const hasMeta = !!issue.paused_by || waiting || hasMarks || showEpic || !!issue.due_date || issue.labels.length > 0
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
