import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { togglePause } from '../../replica/actions'
import { COMPLEXITY_LABEL, pauseOffered, STATUS_LABEL } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Issue } from '../../replica/types'
import { path } from '../../shell/routes'
import { Icon, StatusIcon } from '../../ui/icons'
import { ProjectIcon } from '../../ui/ProjectIcon'
import { openDuePicker } from '../../ui/DueDatePicker'
import { dueLabel, dueOf } from '../../ui/dueDate'
import { AvById, useMember } from '../../ui/people'
import { useNow } from '../../ui/time'
import { ActivityLine } from '../AgentActivity'
import { ClaimLine } from '../Claim'
import { MenuButton } from '../IssueRow'
import { RepeatButton } from '../RepeatButton'

const PAUSE_TIP = 'Agents get issue.paused in their feed and stop working on it.'
const RESUME_TIP = 'Agents get issue.resumed in their feed when you resume.'

/**
 * One block of the rail: a small title over rows. More sections are appended as children of `Rail`.
 * `aside` sits at the right of the title (a mock pill, a plus).
 */
export function RailSection({ title, aside, className, children }: { title: string; aside?: ReactNode; className?: string; children: ReactNode }) {
  return (
    <section className={['rail-sec', className].filter(Boolean).join(' ')} aria-label={title}>
      {aside ? (
        <div className="rail-hd">
          <h3 className="rail-h">{title}</h3>
          {aside}
        </div>
      ) : (
        <h3 className="rail-h">{title}</h3>
      )}
      {children}
    </section>
  )
}

export function LabelChips({ issue }: { issue: Issue }) {
  return (
    <>
      {issue.labels.map((l) => (
        <MenuButton key={l} kind="labels" issueKey={issue.key} className="chip">
          <span className="dot" />
          <span>{l}</span>
        </MenuButton>
      ))}
    </>
  )
}

/**
 * The properties of an issue, as sections without field names.
 * `children` are extra sections that go after Project and before the pause row.
 */
export function Rail({ issue, children }: { issue: Issue; children?: ReactNode }) {
  const project = useReplica((s) => s.view.projects[issue.project_id])
  const epic = useReplica((s) => (issue.epic_id ? s.view.epics[issue.epic_id] : undefined))
  const canPause = useReplica((s) => pauseOffered(s.view, issue.key))
  const assignee = useMember(issue.assignee_id)
  const paused = !!issue.paused_by
  const now = new Date(useNow())
  const due = dueOf(issue)
  if (!project) return null
  return (
    <aside className="props rail" aria-label="Properties">
      <RailSection title="Properties">
        <MenuButton kind="status" issueKey={issue.key} className="pick" title="Change status (S)">
          <StatusIcon status={issue.status} />
          <span>{STATUS_LABEL[issue.status]}</span>
        </MenuButton>
        <MenuButton kind="assignee" issueKey={issue.key} className={'pick' + (assignee ? '' : ' muted')} title="Change assignee (A)">
          <AvById id={issue.assignee_id} size="s16" />
          <span>{assignee ? assignee.name : 'No assignee'}</span>
        </MenuButton>
        <button type="button" className={'pick' + (due ? '' : ' muted')} title="Change due date" data-menu="due" onClick={(e) => openDuePicker(issue.key, e.currentTarget)}>
          <Icon name="calendar" size="sm" />
          <span>{due ? `Due ${dueLabel(due, now)}` : 'No due date'}</span>
        </button>
        <RepeatButton issue={issue} place="rail" />
        <MenuButton kind="complexity" issueKey={issue.key} className={'pick' + (issue.complexity ? '' : ' muted')} title="Change complexity">
          <Icon name="gauge" size="sm" />
          <span>{issue.complexity ? COMPLEXITY_LABEL[issue.complexity] : 'No complexity'}</span>
        </MenuButton>
        <ActivityLine issue={issue} />
        <ClaimLine issue={issue} />
      </RailSection>
      <RailSection title="Labels">
        <div className="labels">
          <LabelChips issue={issue} />
          <MenuButton kind="labels" issueKey={issue.key} className="chip add-chip on" title="Add label (L)" label="Add label">
            <Icon name="plus" />
            {!issue.labels.length && <span>Add label</span>}
          </MenuButton>
        </div>
      </RailSection>
      <RailSection title="Project">
        <Link className="pick" data-menu="project" to={path.project(project.id)}>
          <ProjectIcon id={project.id} size="sm" />
          <span>{project.name}</span>
        </Link>
        <div className="rail-tree">
          <MenuButton kind="epic" issueKey={issue.key} className={'pick' + (epic ? '' : ' muted')} title="Change epic (E)">
            <Icon name="layers" size="sm" />
            <span>{epic ? epic.name + (epic.archived ? ' (archived)' : '') : 'No epic'}</span>
          </MenuButton>
        </div>
      </RailSection>
      {children}
      {canPause && (
        <button type="button" className="pick rail-pause" onClick={() => void togglePause(issue.key)} data-tip={paused ? RESUME_TIP : PAUSE_TIP}>
          <Icon name={paused ? 'play' : 'pause'} size="sm" />
          <span>{paused ? 'Resume issue' : 'Pause issue'}</span>
          <kbd>P</kbd>
        </button>
      )}
    </aside>
  )
}
