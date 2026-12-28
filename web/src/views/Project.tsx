import { useEffect, useRef, type ReactNode } from 'react'
import { useNavigate, useParams } from 'react-router'
import { useShallow } from 'zustand/react/shallow'
import { projectIssues } from '../replica/select'
import { useReplica } from '../replica/store'
import type { Project as ProjectRecord } from '../replica/types'
import { AllowedAgentsHeader } from '../shell/allowedAgents'
import { ProjectIconButton } from '../shell/IconPicker'
import { openProjectMenu } from '../shell/projectMenu'
import { path } from '../shell/routes'
import { NewIssueButton, Topbar } from '../shell/Topbar'
import { Icon } from '../ui/icons'
import { ProjectIcon } from '../ui/ProjectIcon'
import { showToast } from '../ui/toast'
import { useFlash } from './flash'
import { IssueLayouts } from './IssueLayouts'
import { NotFound } from './NotFound'
import { cancelForm, rememberPage, useViews, type PageRef } from './saved/page'
import { targetOf, usePage, type Page } from './saved/usePage'
import { useUnsaved, ViewBar } from './saved/ViewBar'
import { ViewFormPanel } from './saved/ViewFormPanel'
import { isDeletedHere } from './saved/viewMenu'
import { ViewPills } from './saved/ViewPills'
import { DisplayButton, FilterButton } from './ViewControls'

/** A project: all its issues, or those of one of its views, in the layout and with the filters of either. */
export function Project() {
  const { id = '', viewId = null } = useParams()
  const project = useReplica((s) => s.view.projects[id])
  const there = useReplica((s) => !viewId || s.view.views[viewId]?.project_id === id)
  if (!project) return <NotFound />
  return there ? <ProjectIssues project={project} viewId={viewId} /> : <GoneView project={project} viewId={viewId!} />
}

function ProjectTopbar({ project }: { project: ProjectRecord }) {
  const crumbs = (
    <>
      <span className="crumb-proj">
        <ProjectIconButton id={project.id} className="crumb-ico">
          <ProjectIcon id={project.id} size="sm" />
        </ProjectIconButton>
        <b>{project.name}</b>
      </span>
      <AllowedAgentsHeader project={project} />
      <button className="icon-btn ghost crumb-more" onClick={(e) => openProjectMenu(project.id, e.currentTarget)} data-tip="More" aria-label="Project menu" aria-haspopup="menu">
        <Icon name="ellipsis" />
      </button>
    </>
  )
  return <Topbar crumbs={crumbs} right={<NewIssueButton iconOnly />} back={path.projects} />
}

/** A view that is not in the replica: not here yet, until the app has caught up; then it is gone, and All issues shows. */
function GoneView({ project, viewId }: { project: ProjectRecord; viewId: string }) {
  const caughtUp = useReplica((s) => s.caughtUp)
  const navigate = useNavigate()
  const said = useRef(false)
  useEffect(() => {
    if (!caughtUp || said.current) return
    said.current = true
    if (!isDeletedHere(viewId)) showToast('This view was deleted', 'trash-2')
    void navigate(path.project(project.id), { replace: true })
  }, [caughtUp, viewId, project.id, navigate])
  return (
    <>
      <ProjectTopbar project={project} />
      <div className="content" aria-busy={!caughtUp} />
    </>
  )
}

function ProjectIssues({ project, viewId }: { project: ProjectRecord; viewId: string | null }) {
  const ref: PageRef = { projectId: project.id, viewId }
  const page = usePage(ref)
  const every = useReplica(useShallow((s) => projectIssues(s.view, project.id)))
  useFlash()
  useEffect(() => {
    rememberPage({ projectId: project.id, viewId })
    return () => {
      const { form } = useViews.getState()
      if (form?.projectId === project.id && form.viewId === viewId) cancelForm()
    }
  }, [project.id, viewId])
  return (
    <>
      <ProjectTopbar project={project} />
      <IssueLayouts page={page} projectId={project.id} every={every} head={<ViewHead at={ref} page={page} count={every.filter(page.holds).length} />} />
    </>
  )
}

/** The pills with Filter and Display, and under them what is not saved yet: the form, or the bar. */
function ViewHead({ at, page, count }: { at: PageRef; page: Page; count: number }) {
  const form = useViews((s) => (s.form?.projectId === at.projectId && s.form.viewId === at.viewId ? s.form : null))
  const unsaved = useUnsaved(at, page.filters)
  let below: ReactNode = null
  if (form) below = <ViewFormPanel key={form.mode} form={form} count={count} />
  else if (unsaved) below = <ViewBar page={at} filters={page.filters} />
  return (
    <>
      <div className="view-head">
        <ViewPills page={at} />
        <div className="view-ctl">
          <FilterButton target={targetOf(at)} count={!form && unsaved ? page.filters.length : 0} />
          <DisplayButton display={page.display} />
        </div>
      </div>
      {below}
    </>
  )
}
