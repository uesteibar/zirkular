import type { NavigateFunction } from 'react-router'
import { deleteIssue } from '../replica/actions'
import { useReplica } from '../replica/store'
import { path } from '../shell/routes'
import { showToast } from '../ui/toast'

/** Delete from the issue page: back to its project, "deleted" with an Undo that restores it. */
export function removeIssue(key: string, navigate: NavigateFunction) {
  const issue = useReplica.getState().view.issues[key]
  const pending = issue && deleteIssue(key)
  if (!issue || !pending) return
  void navigate(path.project(issue.project_id))
  showToast(`${key} deleted`, 'trash-2', () => void pending.undo())
}
