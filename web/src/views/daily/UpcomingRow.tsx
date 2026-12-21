import { useNavigate } from 'react-router'
import { useReplica } from '../../replica/store'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { AvById, useMember } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { type UpcomingIssue, upcomingNote, upcomingTip } from './upcoming'

type Props = {
  /** An upcoming copy, as `upcomingIssues` makes it. */
  issue: UpcomingIssue
  today: string
  hideProject: boolean
  hideEpic?: boolean
}

/**
 * A copy a recurring issue will make on this day, as the row it will be, marked only by a repeat icon after its
 * title. A rule with several periods that day shows once, with their count in the meta.
 * It cannot be acted on yet: no tick, no swipe, no date button, no menus. A click opens the recurring issue.
 */
export function UpcomingRow({ issue, today, hideProject, hideEpic }: Props) {
  const navigate = useNavigate()
  const recurrenceId = issue.recurrence_id!
  const rec = useReplica((s) => s.view.recurrences[recurrenceId])
  const project = useReplica((s) => s.view.projects[issue.project_id])
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const assignee = useMember(issue.assignee_id)
  const projectName = hideProject ? undefined : project?.name
  const tip = rec ? upcomingTip(issue, rec.tz, today) : ''
  const note = rec ? upcomingNote(issue, rec.sentence, today) : null
  const hasSub = projectName !== undefined || !!note

  return (
    <div className="drow upcoming" data-k={issue.key}>
      <div
        className={'row daily-row' + (hasSub ? ' has-sub' : '')}
        role="link"
        aria-label={[issue.title, note, tip].filter(Boolean).join('. ')}
        tabIndex={-1}
        onClick={() => void navigate(path.recurrence(issue.project_id, recurrenceId))}
      >
        {hasSub && (
          <span className="d-line">
            {projectName !== undefined && <span className="d-sub">{projectName}</span>}
            {note && <span className="d-sub">{note}</span>}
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
          {note && <span className="d-count">{note}</span>}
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
