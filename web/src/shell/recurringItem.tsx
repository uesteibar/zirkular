import { projectRecurrences } from '../replica/select'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import type { MenuItem } from '../ui/menu'
import { goTo } from './navigator'
import { path } from './routes'

export const RECURRING = 'recurring'

/** "Recurring (N)" for a project's `…` menu: the way to its recurring issues. Shown at 0 too, so a member finds where they live. */
export function recurringItem(projectId: string): MenuItem[] {
  const count = projectRecurrences(useReplica.getState().view, projectId).length
  return [{ id: RECURRING, label: `Recurring (${count})`, lead: <Icon name="repeat" size="sm" /> }]
}

export const openRecurring = (projectId: string) => goTo(path.recurring(projectId))
