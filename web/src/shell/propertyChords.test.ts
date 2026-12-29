import { describe, expect, it } from 'vitest'
import { chordAction, chordLabel, chordOf, PROPERTY_CHORDS } from './propertyChords'

type Keys = Parameters<typeof chordOf>[0]
const keys = (key: string, more: Partial<Keys> = {}): Keys => ({ key, metaKey: false, ctrlKey: false, shiftKey: false, altKey: false, ...more })
const CMD = { metaKey: true }
const CTRL = { ctrlKey: true }

describe('the property chords', () => {
  const table = [
    ['s', false, 'status'],
    ['A', true, 'assignee'],
    ['l', false, 'labels'],
    ['e', false, 'epic'],
    ['p', false, 'project'],
  ] as const

  it.each(table)('takes %s (Shift: %s) as %s, with ⌘ on a Mac and Ctrl elsewhere', (key, shiftKey, kind) => {
    expect(chordOf(keys(key, { ...CMD, shiftKey }), true)).toBe(kind)
    expect(chordOf(keys(key, { ...CTRL, shiftKey }), false)).toBe(kind)
    // Ctrl+A and Ctrl+E are the start and end of a line on a Mac.
    expect(chordOf(keys(key, { ...CTRL, shiftKey }), true)).toBeNull()
    expect(chordOf(keys(key, { ...CMD, shiftKey }), false)).toBeNull()
  })

  it.each([
    ['no modifier', keys('s'), false],
    ['Alt, which is AltGr', keys('s', { ...CTRL, altKey: true }), false],
    ['both modifiers', keys('s', { ...CTRL, ...CMD }), true],
    ['Shift where the chord has none', keys('S', { ...CTRL, shiftKey: true }), false],
    ['no Shift where the chord has it', keys('a', CTRL), false],
    ['a key with no chord', keys('t', CTRL), false],
  ])('leaves alone: %s', (_name, event, mac) => {
    expect(chordOf(event, mac)).toBeNull()
  })

  it.each([
    ['status', '⌘S', 'Ctrl+S'],
    ['assignee', '⌘⇧A', 'Ctrl+Shift+A'],
    ['project', '⌘P', 'Ctrl+P'],
  ] as const)('writes the chord of %s', (kind, mac, other) => {
    expect(chordLabel(kind, true)).toBe(mac)
    expect(chordLabel(kind, false)).toBe(other)
  })

  it('has one chord for each picker', () => {
    const chords = Object.values(PROPERTY_CHORDS).map((c) => `${c.shift}:${c.key}`)
    expect(new Set(chords).size).toBe(chords.length)
  })
})

describe('a chord that was pressed', () => {
  type At = Parameters<typeof chordAction>[1]
  const at = (more: Partial<At> = {}): At => ({ inScope: true, covered: false, again: false, showing: null, offered: true, ...more })
  const run = (more: Partial<At>) => chordAction('labels', at(more))

  it('opens its picker, also in place of another one', () => {
    expect(run({})).toBe('open')
    expect(run({ showing: 'status' })).toBe('open')
  })

  it('is left to the browser where it does not count', () => {
    expect(run({ inScope: false })).toBe('leave')
  })

  it.each([
    ['another modal is on top', { covered: true }],
    ['the key repeats, or a word is being composed', { again: true }],
    ['its picker is already open', { showing: 'labels' as const }],
    ['there is no such property, as the status of a recurring draft', { offered: false }],
  ])('is only kept from the browser when %s', (_name, more) => {
    expect(run(more)).toBe('hold')
  })
})
