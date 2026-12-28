import type { KeyboardEvent } from 'react'
import { create } from 'zustand'
import { createEpic, updateIssue, patchLeft } from '../replica/actions'
import { useReplica } from '../replica/store'
import { showToast } from '../ui/toast'
import { startAction } from './action'

/** The server's limit, in Unicode characters of the trimmed Markdown (`MAX_EPIC_DESCRIPTION_CHARS`). */
const DESCRIPTION_MAX = 1000

/** What the server would answer to this description, in its words, or nothing when it takes it. */
export const descriptionRefusal = (markdown: string): string | undefined =>
  [...markdown.trim()].length > DESCRIPTION_MAX ? `description must have at most ${DESCRIPTION_MAX} characters` : undefined

export type NewEpicRequest = {
  projectId: string
  /** Where the popover hangs from. */
  anchor: Element | null
  /** Set when the epic is made from an issue's picker: the issue goes into it. */
  assignKey?: string
}
export type EpicField = 'name' | 'description'

/** What the epic surfaces are showing: the create popover, the delete confirmation, and what is being edited in place. */
export const useEpicUi = create<{
  creating: NewEpicRequest | null
  deleting: string | null
  /** The field edited in place, on the Epics page or on the header of the epic's group. */
  editing: { id: string; field: EpicField } | null
}>(() => ({ creating: null, deleting: null, editing: null }))

export const openNewEpic = (req: NewEpicRequest) => useEpicUi.setState({ creating: req })
export const closeNewEpic = () => useEpicUi.setState({ creating: null })
export const askDeleteEpic = (id: string) => useEpicUi.setState({ deleting: id })
export const closeDeleteEpic = () => useEpicUi.setState({ deleting: null })
export const editEpicField = (id: string, field: EpicField) => useEpicUi.setState({ editing: { id, field } })
export const stopEditingEpic = () => useEpicUi.setState({ editing: null })

/** Make an epic and, when `assignKey` is given, put that issue into it. Resolves to the new id. */
export async function createEpicFor(projectId: string, name: string, description: string, assignKey?: string, key?: string): Promise<string | null> {
  const act = startAction()
  const id = await createEpic(projectId, name, description, key)
  if (!id || !assignKey) return id
  if (act.left()) await patchLeft(act, assignKey, { epic_id: id })
  else if (await updateIssue(assignKey, { epic_id: id })) showToast(`Moved to ${name.trim()}`, 'layers')
  return id
}

/** How many issues an epic holds, for the confirmation. */
export const epicIssueCount = (id: string) => Object.values(useReplica.getState().view.issues).filter((i) => i.epic_id === id).length

/** Escape closes this, and nothing under it hears the key. */
export function onEscape(close: () => void) {
  return (e: KeyboardEvent) => {
    if (e.key !== 'Escape') return
    e.preventDefault()
    e.stopPropagation()
    close()
  }
}
