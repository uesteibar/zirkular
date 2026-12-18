import { useRef } from 'react'
import { Icon } from '../ui/icons'
import { useReplica } from '../replica/store'
import { openMenu } from '../ui/menu'
import { useUi } from '../ui/state'

const RENAME = 'rename'
const DELETE = 'delete'
const FALLBACK_TITLE = 'Project'
export const LONG_PRESS_MS = 500
/** A finger that moves this far is scrolling, not pressing. */
const PRESS_SLOP_PX = 8

/** The menu of one project row: Rename and Delete project…, anchored at `anchor`. */
export function openProjectMenu(id: string, anchor: Element) {
  openMenu(anchor, {
    sig: 'project-' + id,
    kind: 'pick',
    title: useReplica.getState().view.projects[id]?.name ?? FALLBACK_TITLE,
    search: false,
    items: [
      { id: RENAME, label: 'Rename', lead: <Icon name="pencil" size="sm" /> },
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
      else ui.setConfirmDelete(id)
    },
  })
}

/**
 * Handlers that open a row's menu by right-click or by a long press on touch.
 * The press that opened it must not also follow the row's link.
 */
export function useRowMenu(id: string, open: (id: string, anchor: Element) => void = openProjectMenu) {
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
      open(id, e.currentTarget)
    },
    onPointerDown: (e: React.PointerEvent) => {
      if (e.pointerType !== 'touch') return
      const row = e.currentTarget
      opened.current = false
      origin.current = { x: e.clientX, y: e.clientY }
      timer.current = setTimeout(() => {
        opened.current = true
        open(id, row)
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
