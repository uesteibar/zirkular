import { deleteRecurrence, setRecurrencePaused } from '../../replica/recurrenceActions'
import { useReplica } from '../../replica/store'
import { Icon } from '../../ui/icons'
import { openMenu } from '../../ui/menu'
import { showToast } from '../../ui/toast'

const PAUSE = 'pause'
const DELETE = 'delete'

/** Stops the recurrence; the toast's Undo brings it back as it was. */
export function deleteWithUndo(id: string) {
  const handle = deleteRecurrence(id)
  if (handle) showToast('Recurring issue deleted', 'trash-2', () => void handle.undo())
  return !!handle
}

/** A recurring issue's `…` menu: Pause or Resume, and Delete. `onDeleted` runs once it is gone, such as leaving its page. */
export function openRecurrenceMenu(id: string, anchor: Element, onDeleted?: () => void) {
  const rec = useReplica.getState().view.recurrences[id]
  if (!rec) return
  openMenu(anchor, {
    sig: 'recurrence-' + id,
    kind: 'pick',
    title: rec.template.title,
    search: false,
    items: [
      rec.paused
        ? { id: PAUSE, label: 'Resume', lead: <Icon name="play" size="sm" /> }
        : { id: PAUSE, label: 'Pause', lead: <Icon name="pause" size="sm" />, note: 'No copies until resumed' },
      { id: DELETE, label: 'Delete', lead: <Icon name="trash-2" size="sm" />, divided: true },
    ],
    selected: () => [],
    onPick: (item) => {
      if (item === PAUSE) void setRecurrencePaused(id, !rec.paused)
      else if (deleteWithUndo(id)) onDeleted?.()
    },
  })
}
