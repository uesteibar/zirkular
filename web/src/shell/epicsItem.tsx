import { projectEpics } from '../replica/select'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import type { MenuItem } from '../ui/menu'
import { goTo } from './navigator'
import { path } from './routes'

export const EPICS = 'epics'

/** "Epics (N)" for a project's `…` menu, N counting the live ones. Shown at 0 too: the page behind it is where a first one is made. */
export function epicsItem(projectId: string): MenuItem[] {
  const count = projectEpics(useReplica.getState().view, projectId).length
  return [{ id: EPICS, label: `Epics (${count})`, lead: <Icon name="layers" size="sm" /> }]
}

export const openEpics = (projectId: string) => goTo(path.epics(projectId))
