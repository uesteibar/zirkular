import { create } from 'zustand'
import { createEpic, updateIssue } from '../replica/actions'
import { useReplica } from '../replica/store'
import { showToast } from '../ui/toast'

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
  /** Header fields of the epic page. */
  editing: { id: string; field: EpicField } | null
  /** The sidebar row being renamed. */
  renaming: string | null
}>(() => ({ creating: null, deleting: null, editing: null, renaming: null }))

export const openNewEpic = (req: NewEpicRequest) => useEpicUi.setState({ creating: req })
export const closeNewEpic = () => useEpicUi.setState({ creating: null })
export const askDeleteEpic = (id: string) => useEpicUi.setState({ deleting: id })
export const closeDeleteEpic = () => useEpicUi.setState({ deleting: null })
export const editEpicField = (id: string, field: EpicField) => useEpicUi.setState({ editing: { id, field } })
export const stopEditingEpic = () => useEpicUi.setState({ editing: null })
export const renameEpicRow = (id: string | null) => useEpicUi.setState({ renaming: id })

/** Make an epic and, when `assignKey` is given, put that issue into it. Resolves to the new id. */
export async function createEpicFor(projectId: string, name: string, description: string, assignKey?: string): Promise<string | null> {
  const id = await createEpic(projectId, name, description)
  if (id && assignKey && (await updateIssue(assignKey, { epic_id: id }))) showToast(`Moved to ${name.trim()}`, 'layers')
  return id
}

/** How many issues an epic holds, for the confirmation. */
export const epicIssueCount = (id: string) => Object.values(useReplica.getState().view.issues).filter((i) => i.epic_id === id).length
