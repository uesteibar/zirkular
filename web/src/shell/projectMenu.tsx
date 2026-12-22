import { useRef } from 'react'
import { isPersonal } from '../replica/personal'
import { openPersonalMenu } from './personalProject'
import { ARCHIVED_EPICS, archivedEpicsItem, openArchivedEpics } from './archivedEpicsItem'
import { openRecurring, RECURRING, recurringItem } from './recurringItem'
import { ALLOWED_AGENTS, choosesAgents, openAgentsMenu } from './allowedAgents'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { useReplica } from '../replica/store'
import { openMenu } from '../ui/menu'
import { openIconPicker } from './IconPicker'
import { useUi } from '../ui/state'
import { openTransferMenu, targetsNow } from './TransferDialog'

const RENAME = 'rename'
const CHANGE_ICON = 'change-icon'
const DELETE = 'delete'
const AGENTS = 'agents'
const TRANSFER = 'transfer'
const FALLBACK_TITLE = 'Project'
export const LONG_PRESS_MS = 500
/** A finger that moves this far is scrolling, not pressing. */
const PRESS_SLOP_PX = 8

/** The menu of one project row: Rename, Allowed agents for a human, Transfer for an owner of two workspaces, and Delete project…, anchored at `anchor`. */
export function openProjectMenu(id: string, anchor: Element) {
  const project = useReplica.getState().view.projects[id]
  if (isPersonal(project)) return openPersonalMenu(project, anchor)
  openMenu(anchor, {
    sig: 'project-' + id,
    kind: 'pick',
    title: project?.name ?? FALLBACK_TITLE,
    search: false,
    items: [
      { id: RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
      { id: CHANGE_ICON, label: 'Change icon…', lead: <Icon name="shapes" size="sm" /> },
      ...(project && choosesAgents(project, useSession.getState().member) ? [{ id: AGENTS, label: ALLOWED_AGENTS, lead: <Icon name="plug" size="sm" /> }] : []),
      ...recurringItem(id),
      ...archivedEpicsItem(id),
      ...(targetsNow().length ? [{ id: TRANSFER, label: 'Transfer to workspace…', lead: <Icon name="move-right" size="sm" /> }] : []),
      {
        id: DELETE,
        label: 'Delete project…',
        lead: <Icon name="trash-2" size="sm" />,
      },
    ],
    selected: () => [],
    onPick: (item) => {
      const ui = useUi.getState()
      if (item === RENAME) ui.setRenaming(id)
      // The menu closes right after this runs, and would close the picker with it.
      else if (item === CHANGE_ICON) setTimeout(() => openIconPicker(id, anchor))
      else if (item === ARCHIVED_EPICS) openArchivedEpics(id)
      else if (item === RECURRING) openRecurring(id)
      // The menu closes right after this runs, and would close the picker with it.
      else if (item === AGENTS) setTimeout(() => openAgentsMenu(id, anchor))
      // The menu closes right after this runs, and would close this one with it.
      else if (item === TRANSFER) setTimeout(() => openTransferMenu(id, anchor))
      else ui.setConfirmDelete(id)
    },
  })
}

/**
 * Handlers that open a row's menu by right-click or by a long press on touch.
 * The press that opened it must not also follow the row's link.
 */
export function useRowMenu(id: string) {
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  const origin = useRef<{ x: number; y: number } | null>(null)
  const opened = useRef(false)
  const cancel = () => {
    clearTimeout(timer.current)
    origin.current = null
  }
  return {
    onContextMenu: (e: React.MouseEvent) => {
      e.preventDefault()
      openProjectMenu(id, e.currentTarget)
    },
    onPointerDown: (e: React.PointerEvent) => {
      if (e.pointerType !== 'touch') return
      const row = e.currentTarget
      opened.current = false
      origin.current = { x: e.clientX, y: e.clientY }
      timer.current = setTimeout(() => {
        opened.current = true
        openProjectMenu(id, row)
      }, LONG_PRESS_MS)
    },
    onPointerMove: (e: React.PointerEvent) => {
      const o = origin.current
      if (o && Math.hypot(e.clientX - o.x, e.clientY - o.y) > PRESS_SLOP_PX) cancel()
    },
    onPointerUp: cancel,
    onPointerCancel: cancel,
    onClickCapture: (e: React.MouseEvent) => {
      if (!opened.current) return
      opened.current = false
      e.preventDefault()
      e.stopPropagation()
    },
  }
}
