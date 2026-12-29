import { describe, expect, it } from 'vitest'
import { shortcutGroups, THEN, type Platform, type ShortcutRow } from './shortcutsList'

const MAC: Platform = { mac: true, desktop: false }
const LINUX: Platform = { mac: false, desktop: false }
const MAC_APP: Platform = { mac: true, desktop: true }
const LINUX_APP: Platform = { mac: false, desktop: true }

const rowsOf = (platform: Platform, title: string): ShortcutRow[] => shortcutGroups(platform).find((g) => g.title === title)!.rows
const rowNamed = (platform: Platform, title: string, label: string): ShortcutRow => rowsOf(platform, title).find((r) => r.label === label)!

describe('the chords while typing', () => {
  it('are the property chords with ⌘ and ⇧ on a Mac', () => {
    expect(rowNamed(MAC, 'While typing', 'Status').keys).toEqual(['⌘S'])
    expect(rowNamed(MAC, 'While typing', 'Assignee').keys).toEqual(['⌘⇧A'])
  })

  it('are the same chords with Ctrl and Shift elsewhere', () => {
    expect(rowNamed(LINUX, 'While typing', 'Status').keys).toEqual(['Ctrl+S'])
    expect(rowNamed(LINUX, 'While typing', 'Assignee').keys).toEqual(['Ctrl+Shift+A'])
  })
})

describe('the workspaces', () => {
  it('take Cmd or Ctrl with 1–9 in the desktop app', () => {
    expect(rowNamed(MAC_APP, 'Go to', 'Workspace 1–9').keys).toEqual(['⌘1–9'])
    expect(rowNamed(LINUX_APP, 'Go to', 'Workspace 1–9').keys).toEqual(['Ctrl+1–9'])
  })

  it('take G then 1–9 in a browser, which keeps Cmd and Ctrl with digits for its tabs', () => {
    expect(rowNamed(MAC, 'Go to', 'Workspace 1–9').keys).toEqual(['G', THEN, '1–9'])
    expect(rowNamed(LINUX, 'Go to', 'Workspace 1–9').keys).toEqual(['G', THEN, '1–9'])
  })
})

describe('the Mentions keys', () => {
  it('mark all as read with Alt+U, which is ⌥U on a Mac', () => {
    expect(rowNamed(MAC, 'Mentions', 'Mark all as read').keys).toEqual(['⌥U'])
    expect(rowNamed(LINUX, 'Mentions', 'Mark all as read').keys).toEqual(['Alt+U'])
  })

  it('archive all read with Shift+Backspace', () => {
    expect(rowNamed(MAC, 'Mentions', 'Archive all read').keys).toEqual(['⇧⌫'])
    expect(rowNamed(LINUX, 'Mentions', 'Archive all read').keys).toEqual(['Shift+⌫'])
  })
})

describe('the plain keys of the property menus', () => {
  it('are the letters of the chords, without the modifier', () => {
    expect(rowNamed(MAC, 'Lists and boards', 'Status').keys).toEqual(['S'])
    expect(rowNamed(MAC, 'Lists and boards', 'Assignee').keys).toEqual(['A'])
    expect(rowNamed(MAC, 'Lists and boards', 'Labels').keys).toEqual(['L'])
    expect(rowNamed(MAC, 'Lists and boards', 'Epic').keys).toEqual(['E'])
  })
})
