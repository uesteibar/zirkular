import { GO_TO, PROPERTY_KEYS, TOGGLE_SIDEBAR_KEY } from './keyBindings'
import { chordLabel, modChord, PROPERTY_CHORDS, type ChordKind, type Mods } from './propertyChords'

/** What the keyboard has: a Mac shows ⌘ ⇧ ⌥, the others Ctrl Shift Alt. The desktop app takes Cmd or Ctrl with 1–9 itself. */
export type Platform = { mac: boolean; desktop: boolean }
export type ShortcutRow = { label: string; keys: string[] }
export type ShortcutGroup = { title: string; rows: ShortcutRow[] }

/** Between the keys of a sequence: G then D. */
export const THEN = 'then'

const MENU_NAMES: Record<ChordKind, string> = { status: 'Status', assignee: 'Assignee', labels: 'Labels', epic: 'Epic', project: 'Project' }
const ARROWS = ['↓', '↑']
const PLAIN_MENUS = Object.keys(PROPERTY_KEYS)

/**
 * The keys of the app, grouped, for the Keyboard shortcuts dialog. Every row is checked against the handler that
 * takes the key (the file is named in the report). Editor formatting and the keys every dialog has are left out.
 */
export function shortcutGroups({ mac, desktop }: Platform): ShortcutGroup[] {
  const chord = (key: string, mods?: Mods) => modChord(mac, key, mods)
  const plainMenu = (kind: string) => PLAIN_MENUS.find((letter) => PROPERTY_KEYS[letter] === kind)!.toUpperCase()
  const menuKinds = Object.keys(PROPERTY_CHORDS) as ChordKind[]

  return [
    {
      title: 'Anywhere',
      rows: [
        { label: 'Search and commands', keys: [chord('K', { mod: true })] },
        { label: 'Create issue', keys: ['C'] },
        { label: 'Show or hide the sidebar', keys: [TOGGLE_SIDEBAR_KEY] },
        { label: 'Copy the link of this page', keys: [chord('C', { mod: true, shift: true })] },
      ],
    },
    {
      title: 'Go to',
      rows: [
        ...Object.entries(GO_TO).map(([letter, { name }]) => ({ label: name, keys: ['G', THEN, letter.toUpperCase()] })),
        { label: 'Workspace 1–9', keys: desktop ? [chord('1–9', { mod: true })] : ['G', THEN, '1–9'] },
      ],
    },
    {
      title: 'Lists and boards',
      rows: [
        { label: 'Move down and up', keys: ['J', 'K', ...ARROWS] },
        { label: 'Open the row or card', keys: ['↵'] },
        { label: 'Move between the columns of a board', keys: ['←', '→'] },
        { label: 'Row menu', keys: [chord('F10', { shift: true }), 'Menu'] },
        { label: 'Switch between board and list', keys: [chord('B', { mod: true })] },
        { label: 'Status', keys: [plainMenu('status')] },
        { label: 'Assignee', keys: [plainMenu('assignee')] },
        { label: 'Labels', keys: [plainMenu('labels')] },
        { label: 'Epic', keys: [plainMenu('epic')] },
        { label: 'Daily: the day before and after', keys: ['←', '→'] },
        { label: 'Daily: today', keys: ['T'] },
      ],
    },
    {
      title: 'Issue',
      rows: [
        { label: 'Edit title', keys: ['T'] },
        { label: 'Edit description', keys: ['D'] },
        { label: 'Pause or resume', keys: ['P'] },
        { label: 'Delete issue', keys: [chord('⌫', { mod: true })] },
        { label: 'Back from the issue or decision', keys: ['Esc'] },
      ],
    },
    {
      title: 'While typing',
      rows: [
        ...menuKinds.map((kind) => ({ label: MENU_NAMES[kind], keys: [chordLabel(kind, mac)] })),
        { label: 'Send a comment, or create an issue', keys: [chord('↵', { mod: true })] },
        { label: 'Save the name of an epic', keys: ['↵'] },
      ],
    },
    {
      title: 'Decisions',
      rows: [
        { label: 'Next and previous request', keys: ['J', 'K', ...ARROWS] },
        { label: 'Pick an answer', keys: ['1–9'] },
        { label: 'Approve or reject a plain approval', keys: ['A', 'X'] },
        { label: 'Send the answer, or approve it', keys: [chord('↵', { mod: true })] },
        { label: 'Own words', keys: ['W'] },
        { label: 'View the pictures', keys: ['F'] },
        { label: 'Next and previous picture', keys: ['←', '→'] },
        { label: 'Show the facts of the issue', keys: ['I'] },
        { label: 'Open the issue', keys: ['O'] },
        { label: 'Take the recommended answer', keys: ['↵'] },
      ],
    },
    {
      title: 'Mentions',
      rows: [
        { label: 'Next and previous mention', keys: ['J', 'K', ...ARROWS] },
        { label: 'Read or unread', keys: ['U'] },
        { label: 'Archive', keys: ['E', '⌫'] },
        { label: 'Archive all read', keys: [chord('⌫', { shift: true })] },
        { label: 'Mark all as read', keys: [chord('U', { alt: true })] },
      ],
    },
  ]
}
