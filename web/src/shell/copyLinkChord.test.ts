import { describe, expect, it } from 'vitest'
import { isCopyLinkChord } from './copyLinkChord'

const press = (key: string, mods: { meta?: boolean; ctrl?: boolean; shift?: boolean; alt?: boolean } = {}) => ({
  key,
  metaKey: !!mods.meta,
  ctrlKey: !!mods.ctrl,
  shiftKey: !!mods.shift,
  altKey: !!mods.alt,
})

describe('copy link chord', () => {
  it('is Cmd+Shift+C and Ctrl+Shift+C, whatever the case the key reports', () => {
    expect(isCopyLinkChord(press('C', { meta: true, shift: true }))).toBe(true)
    expect(isCopyLinkChord(press('c', { ctrl: true, shift: true }))).toBe(true)
  })

  it('is not the native copy, a plain c, or a Shift+C without the modifier', () => {
    expect(isCopyLinkChord(press('c', { meta: true }))).toBe(false)
    expect(isCopyLinkChord(press('c'))).toBe(false)
    expect(isCopyLinkChord(press('C', { shift: true }))).toBe(false)
  })

  it('leaves Alt chords alone', () => {
    expect(isCopyLinkChord(press('C', { meta: true, shift: true, alt: true }))).toBe(false)
  })
})
