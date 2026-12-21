import { useShallow } from 'zustand/react/shallow'
import { Link, useNavigate, useParams } from 'react-router'
import { projectEpics, projectIssues } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Issue } from '../replica/types'
import { NewIssueButton, Sep, Topbar } from '../shell/Topbar'
import { path } from '../shell/routes'
import { AllowedAgentsHeader } from '../shell/allowedAgents'
import { ProjectIcon } from '../ui/ProjectIcon'
import { ProjectIconButton } from '../shell/IconPicker'
import { Icon } from '../ui/icons'
import { useLayout, useUi } from '../ui/state'
import { openNewEpic } from '../shell/epics'
import { EpicHeader, EpicProgress, EpicTabRename, openEpicMenu, useRenamingTab } from '../shell/EpicUi'
import { Board } from './board/Board'
import { Daily } from './daily/Daily'
import { effectiveGrouping } from './board/lanes'
import { applyFilters, NO_FILTERS, useFilters, usePageSubIssues } from './filters'
import { DisplayButton, FilterButton, FilterChips } from './ViewControls'
import { openProjectMenu } from '../shell/projectMenu'
import { useFlash } from './flash'
import { EmptyList, GroupedIssues } from './IssueRow'
import { NotFound } from './NotFound'

/** The project and epic page: breadcrumb, epic tabs with Filter and Display, and the issues in either layout. */
export function Project() {
  const { id = '', epicId } = useParams()
  const navigate = useNavigate()
  // Epic tabs share their project's layout.
  const layout = useLayout(id)
  const groupBy = useUi((s) => s.groupBy)
  const project = useReplica((s) => s.view.projects[id])
  const epic = useReplica((s) => (epicId ? s.view.epics[epicId] : undefined))
  const epics = useReplica(useShallow((s) => projectEpics(s.view, id)))
  const everyIssue = useReplica(useShallow((s) => projectIssues(s.view, id, epicId)))
  const renamingTab = useRenamingTab(epicId)
  const selected = useFilters((s) => s.byProject[id] ?? NO_FILTERS)
  const pageSubIssues = usePageSubIssues()
  useFlash()
  if (!project || (epicId && !epic)) return <NotFound />
  // Every issue on an epic page has that epic, so a project-wide epic filter does not apply there.
  // The page's epic and filters, for its issues and for the copies its recurring issues will make.
  const narrow = (list: Issue[]) =>
    pageSubIssues(applyFilters(epicId ? list.filter((i) => i.epic_id === epicId) : list, epic ? { ...selected, epic: [] } : selected))
  const issues = narrow(everyIssue)
  const menuButton = (label: string, open: (anchor: Element) => void) => (
    <button className="icon-btn ghost crumb-more" onClick={(e) => open(e.currentTarget)} data-tip="More" aria-label={label} aria-haspopup="menu">
      <Icon name="ellipsis" />
    </button>
  )
  const crumbs = epic ? (
    <>
      <Link className="crumb-proj hide-m" to={path.project(project.id)}>
        <ProjectIcon id={project.id} size="sm" />
        {project.name}
      </Link>
      <AllowedAgentsHeader project={project} />
      <Sep />
      <b>{epic.name}</b>
      {menuButton('Epic menu', (a) => openEpicMenu(epic.id, a))}
    </>
  ) : (
    <>
      <span className="crumb-proj">
        <ProjectIconButton id={project.id} className="crumb-ico">
          <ProjectIcon id={project.id} size="sm" />
        </ProjectIconButton>
        <b>{project.name}</b>
      </span>
      <AllowedAgentsHeader project={project} />
      {menuButton('Project menu', (a) => openProjectMenu(project.id, a))}
    </>
  )
  const tabs: [string, string][] = [['', 'All issues'], ...epics.map((e): [string, string] => [e.id, e.name]), ...(epic?.archived ? [[epic.id, epic.name] as [string, string]] : [])]
  const scope = project.id + (epic?.id ?? '')
  const by = effectiveGrouping(groupBy, !!epic)
  const viewHead = (
    <>
      <div className="view-head">
        <div className="tabs-scroll">
          <div className="ptabs" role="tablist">
            {tabs.map(([eid, name]) =>
              eid && eid === epicId && renamingTab && epic ? (
                <EpicTabRename key={eid} epic={epic} />
              ) : (
              <button key={eid} role="tab" aria-selected={(epicId ?? '') === eid} className={(epicId ?? '') === eid ? 'on' : ''} onClick={() => void navigate(path.project(project.id, eid))}>
                {name}
              </button>
              ),
            )}
            <button className="ptab-add" aria-label="New epic" data-tip="New epic" onClick={(e) => openNewEpic({ projectId: project.id, anchor: e.currentTarget })}>
              <Icon name="plus" size="sm" />
            </button>
          </div>
        </div>
        <div className="view-ctl">
          {epic && <EpicProgress issues={everyIssue} className="desktop-only" />}
          <FilterButton scope={project.id} noEpics={!!epic} />
          <DisplayButton scope={scope} page={project.id} onEpic={!!epic} />
        </div>
      </div>
      <FilterChips scope={project.id} noEpics={!!epic} />
    </>
  )
  const right = <NewIssueButton iconOnly />
  const header = epic && <EpicHeader epic={epic} issues={everyIssue} />
  const back = epic ? path.project(project.id) : path.projects
  if (layout === 'board')
    return (
      <>
        <Topbar crumbs={crumbs} right={right} back={back} />
        <div className="content boardc">
          {viewHead}
          {header}
          {issues.length ? <Board projectId={project.id} scope={scope} issues={issues} by={by} hideEpic={!!epic} /> : <EmptyList />}
        </div>
      </>
    )
  if (layout === 'daily')
    return (
      <>
        <Topbar crumbs={crumbs} right={right} back={back} />
        <div className="content dailyc">
          {viewHead}
          {header}
          <Daily issues={issues} scope={scope} page={project.id} hideEpic={!!epic} upcoming={{ project: project.id, narrow }} />
        </div>
      </>
    )
  return (
    <>
      <Topbar crumbs={crumbs} right={right} back={back} />
      <div className="content" id="list">
        {viewHead}
        {header}
        <GroupedIssues issues={issues} scope={scope} hideEpic={!!epic} />
      </div>
    </>
  )
}
