import { matchPath, type NavigateFunction } from 'react-router'
import { deleteProject } from '../replica/actions'
import { sortedProjects } from '../replica/select'
import { useReplica } from '../replica/store'
import { path } from '../shell/routes'
import { showToast } from '../ui/toast'

/** The project leaves the sidebar, "deleted" with an Undo that restores it. */
export function removeProject(id: string, navigate: NavigateFunction) {
  const view = useReplica.getState().view
  const project = view.projects[id]
  const issue = matchPath('/issue/:key', window.location.pathname)
  const here =
    window.location.pathname.startsWith(path.project(id)) ||
    (!!issue && view.issues[issue.params.key!]?.project_id === id)
  const pending = project && deleteProject(id)
  if (!project || !pending) return
  // Leave only when the page we are on belonged to it.
  if (here) {
    const next = sortedProjects(useReplica.getState().view)[0]
    void navigate(next ? path.project(next.id) : path.projects)
  }
  showToast(`${project.key} deleted`, 'trash-2', () => void pending.undo())
}
