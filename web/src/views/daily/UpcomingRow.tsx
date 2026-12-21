import { useNavigate } from 'react-router'
import { useReplica } from '../../replica/store'
import type { Issue } from '../../replica/types'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvById, useMember } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { nextRows } from '../../ui/repeat'
import { shortDay } from './days'

type Props = {
  /** An upcoming copy, as `upcomingIssues` makes it. */
  issue: Issue
  today: string
  hideProject: boolean
  hideEpic?: boolean
}

/**
 * A copy a recurring issue will make on this day, as the row it will be, marked only by a repeat icon after its
 * title. It cannot be acted on yet: no tick, no swipe, no date button, no menus. A click opens the recurring issue.
 */
export function UpcomingRow({ issue, today, hideProject, hideEpic }: Props) {
  const navigate = useNavigate()
  const recurrenceId = issue.recurrence_id!
  const tz = useReplica((s) => s.view.recurrences[recurrenceId]?.tz)
  const project = useReplica((s) => s.view.projects[issue.project_id])
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const projectName = hideProject ? undefined : project?.name
  const time = tz ? nextRows([issue.occurrence_at!], tz)[0]!.time : ''
  const tip = `Repeats · created ${shortDay(issue.due_date!, today)} at ${time}`

  return (
    <div className="drow upcoming" data-k={issue.key}>
      <div
        className={'row daily-row' + (projectName !== undefined ? ' has-sub' : '')}
        role="link"
        aria-label={`${issue.title}. ${tip}`}
        tabIndex={-1}
        onClick={() => void navigate(path.recurrence(issue.project_id, recurrenceId))}
      >
        {projectName !== undefined && (
          <span className="d-line">
            <span className="d-sub">{projectName}</span>
          </span>
        )}
        <span className="hit st-btn" aria-hidden>
          <StatusIcon status={issue.status} />
        </span>
        <span className="r-title" data-tip={tip}>
          <span className="r-text">{issue.title}</span>
          <Icon name="repeat" className="d-rep" />
        </span>
        <span className="r-meta">
          {projectName !== undefined && project && (
            <span className="chip proj-chip">
              <ProjectIcon id={project.id} size="sm" />
              <span>{project.name}</span>
            </span>
          )}
          {epic && !hideEpic && (
            <span className="chip">
              <Icon name="layers" />
              <span>{epic.name}</span>
            </span>
          )}
          {issue.labels.map((l) => (
            <span key={l} className="chip">
              <span className="dot" />
              <span>{l}</span>
            </span>
          ))}
        </span>
        <span className="hit av-btn" title={assignee ? 'Assignee: ' + assignee.name : 'No assignee'}>
          <AvById id={issue.assignee_id} />
        </span>
      </div>
    </div>
  )
}
