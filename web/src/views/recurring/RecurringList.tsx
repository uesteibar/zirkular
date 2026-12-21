import { Link, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { projectRecurrences } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Member, Recurrence } from '../../replica/types'
import { path } from '../../shell/routes'
import { Topbar } from '../../shell/Topbar'
import { isoDay } from '../../ui/dueDate'
import { Icon } from '../../ui/icons'
import { Av } from '../../ui/people'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { useUi } from '../../ui/state'
import { useNow } from '../../ui/time'
import { NotFound } from '../NotFound'
import { openRecurrenceMenu } from './recurrenceMenu'
import { recurringState, type RecurringState } from './state'
import { useProjectReads } from './useReads'

const NO_ASSIGNEE = 'No assignee'
const STATE_ICON: Partial<Record<RecurringState['kind'], string>> = { paused: 'pause', queued: 'repeat' }

/** A project's recurring issues: title, rule, what comes next, assignee. A row opens its page. */
export function RecurringList() {
  const { id = '' } = useParams()
  const project = useReplica((s) => s.view.projects[id])
  const recurrences = useReplica(useShallow((s) => projectRecurrences(s.view, id)))
  const reads = useProjectReads(id)
  const members = useReplica((s) => s.view.members)
  const today = isoDay(new Date(useNow()))
  if (!project) return <NotFound />
  const crumbs = (
    <>
      <Link className="crumb-proj hide-m" to={path.project(project.id)}>
        <ProjectIcon id={project.id} size="sm" />
        {project.name}
      </Link>
      <b>Recurring</b>
    </>
  )
  const right = (
    <button className="btn" aria-label="New recurring issue" onClick={() => useUi.getState().openNewRecurring(project.id)}>
      <Icon name="plus" size="sm" />
      <span className="hide-m">New recurring issue</span>
    </button>
  )
  return (
    <>
      <Topbar crumbs={crumbs} right={right} back={path.project(project.id)} />
      <div className="content">
        <div className="page">
          <p className="page-sub rec-lead">
            Each period creates a new issue in {project.name}, due that day. One copy is open at a time; periods that pass while it is open wait in a queue.
          </p>
          {recurrences.length ? (
            <div className="m-list">
              {recurrences.map((r) => (
                <RecurringRow
                  key={r.id}
                  rec={r}
                  state={recurringState(r, reads?.[r.id], today)}
                  assignee={r.template.assignee_id ? members[r.template.assignee_id] : undefined}
                />
              ))}
            </div>
          ) : (
            <div className="m-role rec-empty">No recurring issues in {project.name}.</div>
          )}
        </div>
      </div>
    </>
  )
}

export function RecurringRow({ rec, state, assignee }: { rec: Recurrence; state: RecurringState | null; assignee: Member | undefined }) {
  return (
    <div className={'rec-row' + (rec.paused ? ' paused' : '')}>
      <Link className="rec-link" to={path.recurrence(rec.project_id, rec.id)}>
        <Icon name="repeat" size="sm" />
        <span className="rec-t">
          <span className="rec-name">{rec.template.title}</span>
          <span className="rec-sen">{rec.sentence}</span>
        </span>
        {state && (
          <span className={'rec-state ' + state.kind}>
            {STATE_ICON[state.kind] && <Icon name={STATE_ICON[state.kind]!} size="sm" />}
            {state.text}
          </span>
        )}
        <span className="rec-av" title={assignee?.name ?? NO_ASSIGNEE}>
          <Av member={assignee} size="s16" />
        </span>
      </Link>
      <button type="button" className="rec-more" aria-label="More" title="More" onClick={(e) => openRecurrenceMenu(rec.id, e.currentTarget)}>
        <Icon name="ellipsis" size="sm" />
      </button>
    </div>
  )
}
