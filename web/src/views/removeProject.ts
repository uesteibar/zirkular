import { type NavigateFunction } from 'react-router'
import { deleteProject } from '../replica/actions'
import { sortedProjects } from '../replica/select'
import { useReplica } from '../replica/store'
import { issueAt, path, projectAt } from '../shell/routes'
import { showToast } from '../ui/toast'

/** The project leaves the sidebar, "deleted" with an Undo that restores it. */
export function removeProject(id: string, navigate: NavigateFunction) {
  const view = useReplica.getState().view
  const project = view.projects[id]
  const issue = issueAt(window.location.pathname)
  const here = projectAt(window.location.pathname) === id || (!!issue && view.issues[issue]?.project_id === id)
  const pending = project && deleteProject(id)
  if (!project || !pending) return
  // Leave only when the page we are on belonged to it.
  if (here) {
    const next = sortedProjects(useReplica.getState().view)[0]
    void navigate(next ? path.project(next.id) : path.projects)
  }
  showToast(`${project.key} deleted`, 'trash-2', () => void pending.undo())
}
