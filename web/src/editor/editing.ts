import { create } from 'zustand'

export type EditField = 'title' | 'description'
export type CaretAt = 'start' | 'end'

/** A request to put the caret in the title or the description: from the palette, the T and D keys, or Enter in the title. */
export const useEditing = create<{ field: EditField | null; at: CaretAt }>(() => ({ field: null, at: 'end' }))

export const startEditing = (field: EditField, at: CaretAt = 'end') => useEditing.setState({ field, at })
export const stopEditing = () => useEditing.setState({ field: null })
