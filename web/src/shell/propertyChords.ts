/** The chords that open a property's picker while someone types: ⌘ on a Mac, Ctrl elsewhere. */

export type ChordKind = 'status' | 'assignee' | 'labels' | 'epic' | 'project'

/** The whole mapping: a chord changes here. */
export const PROPERTY_CHORDS: Record<ChordKind, { key: string; shift: boolean }> = {
  status: { key: 's', shift: false },
  assignee: { key: 'a', shift: true },
  labels: { key: 'l', shift: false },
  epic: { key: 'e', shift: false },
  project: { key: 'p', shift: false },
}

type Keys = Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'shiftKey' | 'altKey'>

/** The picker a key press asks for. Never with Alt (AltGr); on a Mac the Ctrl chords are left to the text. */
export function chordOf(e: Keys, mac: boolean): ChordKind | null {
  const held = mac ? e.metaKey && !e.ctrlKey : e.ctrlKey && !e.metaKey
  if (!held || e.altKey) return null
  const key = e.key.toLowerCase()
  const found = (Object.keys(PROPERTY_CHORDS) as ChordKind[]).find((kind) => PROPERTY_CHORDS[kind].key === key && PROPERTY_CHORDS[kind].shift === e.shiftKey)
  return found ?? null
}

export function chordLabel(kind: ChordKind, mac: boolean): string {
  const { key, shift } = PROPERTY_CHORDS[kind]
  const name = key.toUpperCase()
  if (mac) return `⌘${shift ? '⇧' : ''}${name}`
  return `Ctrl+${shift ? 'Shift+' : ''}${name}`
}
