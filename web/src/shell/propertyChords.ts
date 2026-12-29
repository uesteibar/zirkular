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

export type Mods = { mod?: boolean; shift?: boolean; alt?: boolean }

/** A key with its modifiers as the keyboard shows them: ⌘⇧A on a Mac, Ctrl+Shift+A elsewhere. `mod` is ⌘ or Ctrl. */
export function modChord(mac: boolean, key: string, { mod = false, shift = false, alt = false }: Mods = {}): string {
  if (mac) return `${mod ? '⌘' : ''}${shift ? '⇧' : ''}${alt ? '⌥' : ''}${key}`
  return `${mod ? 'Ctrl+' : ''}${shift ? 'Shift+' : ''}${alt ? 'Alt+' : ''}${key}`
}

export function chordLabel(kind: ChordKind, mac: boolean): string {
  const { key, shift } = PROPERTY_CHORDS[kind]
  return modChord(mac, key.toUpperCase(), { mod: true, shift })
}

type Press = {
  inScope: boolean
  /** A modal that is not the chord's own is on top. */
  covered: boolean
  /** A key repeat, or a press while a word is composed. */
  again: boolean
  /** The picker of a property that is open now. */
  showing: ChordKind | null
  /** The thing has this property. */
  offered: boolean
}

/** `leave`: the browser's own key. `hold`: kept from the browser and the text, with nothing to do. */
export function chordAction(kind: ChordKind, { inScope, covered, again, showing, offered }: Press): 'leave' | 'hold' | 'open' {
  if (!inScope) return 'leave'
  return covered || again || showing === kind || !offered ? 'hold' : 'open'
}

/** The property whose picker the menu `sig` is, among those `sigOf` names. */
export function showingKind(sig: string | undefined, sigOf: (kind: ChordKind) => string): ChordKind | null {
  return (Object.keys(PROPERTY_CHORDS) as ChordKind[]).find((kind) => sigOf(kind) === sig) ?? null
}
