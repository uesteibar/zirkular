import { ProjectIcon } from '../ui/ProjectIcon'
import { useShallow } from 'zustand/react/shallow'
import { Link } from 'react-router'
import { projectsPersonalFirst } from '../replica/personal'
import { issuesOf, projectEpics, projectIssues } from '../replica/select'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { NewIssueButton, Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { Icon } from '../ui/icons'
import { MY_PAGE, useUi } from '../ui/state'
import type { Issue, Project } from '../replica/types'
import { openProjectMenu, useRowMenu } from '../shell/projectMenu'
import { GroupedIssues } from './IssueRow'
import { Daily } from './daily/Daily'
import { usePage } from './saved/usePage'
import { DisplayButton } from './ViewControls'
import { useFlash } from './flash'

const MINE = { projectId: MY_PAGE, viewId: null }

export function MyIssues() {
  const me = useSession((s) => s.member!.id)
  // Mine: assigned to me, as an issue or as the template of the copies a recurring issue will make.
  const narrow = (list: Issue[]) => list.filter((i) => i.assignee_id === me)
  const issues = useReplica(useShallow((s) => narrow(issuesOf(s.view))))
  const { display } = usePage(MINE)
  useFlash()
  const right = (
    <>
      <DisplayButton display={display} />
      <NewIssueButton iconOnly />
    </>
  )
  return (
    <>
      <Topbar crumbs={<b>My issues</b>} right={right} root />
      {display.settings.layout === 'daily' ? (
        <div className="content dailyc">
          <Daily issues={issues} display={display} upcoming={{ narrow }} />
        </div>
      ) : (
        <div className="content" id="list">
          <GroupedIssues issues={issues} display={display} />
        </div>
      )}
    </>
  )
}

export function Projects() {
  const view = useReplica((s) => s.view)
  const me = useSession((s) => s.member!.id)
  const projects = projectsPersonalFirst(view, me)
  return (
    <>
      <Topbar
        root
        crumbs={<b>Projects</b>}
        right={
          <>
            <button className="btn" onClick={() => useUi.getState().setNewProject(true)}>
              <Icon name="plus" size="sm" />
              <span className="lbl">New project</span>
            </button>
          </>
        }
      />
      <div className="content">
        <div className="page">
          {/* All projects is a card of its own at the top: a view over the projects, not one of them. */}
          <div className="m-list">
            <Link className="m-row proj" to={path.all}>
              <span className="proj-icon"><Icon name="kanban" /></span>
              <span>
                <span className="m-name">All projects</span>
                <div className="m-role">{projects.length} projects</div>
              </span>
            </Link>
          </div>
          {/* The personal project is its own card at the top, set apart from the shared ones. */}
          {[projects.filter((p) => p.owner_id === me), projects.filter((p) => p.owner_id !== me)]
            .filter((group) => group.length)
            .map((group) => (
              <div className="m-list" key={group[0].id}>
                {group.map((p) => (
                  <ProjectItem key={p.id} project={p} />
                ))}
              </div>
            ))}
          {!projects.length && <div className="m-role">No projects yet.</div>}
        </div>
      </div>
    </>
  )
}

/** On a phone the sidebar is gone: a long press on the row opens the same menu. */
function ProjectItem({ project: p }: { project: Project }) {
  const view = useReplica((s) => s.view)
  const menu = useRowMenu(p.id)
  const open = projectIssues(view, p.id).filter((i) => i.status !== 'done' && i.status !== 'canceled').length
  const epics = projectEpics(view, p.id).length
  return (
    <Link className="m-row proj" to={path.project(p.id)} {...menu}>
      <span className="proj-icon"><ProjectIcon id={p.id} /></span>
      <span>
        <span className="m-name">
          {p.name}
        </span>
        <div className="m-role">{epics} {epics === 1 ? 'epic' : 'epics'}</div>
      </span>
      <span className="m-stat">{open} open</span>
      <button
        className="icon-btn row-menu"
        aria-label={`${p.name} menu`}
        onClick={(e) => {
          e.preventDefault()
          e.stopPropagation()
          openProjectMenu(p.id, e.currentTarget)
        }}
      >
        <Icon name="ellipsis" />
      </button>
    </Link>
  )
}
