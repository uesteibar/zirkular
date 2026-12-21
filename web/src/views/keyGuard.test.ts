import { describe, expect, it } from 'vitest'
import { createKeyGuard, KEY_GUARD_MS, pageKeysBlocked } from './keyGuard'

describe('key guard', () => {
  it('lets a key through when focus has not moved by itself', () => {
    expect(createKeyGuard().blocked(1000, false)).toBe(false)
  })

  it('blocks answer keys right after focus moved by itself, then lets them through', () => {
    const guard = createKeyGuard()
    guard.focusMoved(1000)
    expect(guard.blocked(1000 + KEY_GUARD_MS - 1, false)).toBe(true)
    expect(guard.blocked(1000 + KEY_GUARD_MS, false)).toBe(false)
  })

  it('blocks a key that is held down', () => {
    expect(createKeyGuard().blocked(5000, true)).toBe(true)
  })
})

describe('page keys', () => {
  const el = (tagName: string, more: { isContentEditable?: boolean; inDialog?: boolean } = {}) => ({
    tagName,
    isContentEditable: !!more.isContentEditable,
    closest: (sel: string) => (more.inDialog && sel.includes('dialog') ? {} : null),
  })
  const none = { menuOpen: false, dialogOpen: false }

  it('go to the page when focus is on the page itself or a button in it', () => {
    expect(pageKeysBlocked(el('BODY'), none)).toBe(false)
    expect(pageKeysBlocked(el('BUTTON'), none)).toBe(false)
    expect(pageKeysBlocked(null, none)).toBe(false)
  })

  it('stay with a text field', () => {
    for (const tag of ['INPUT', 'TEXTAREA', 'SELECT']) expect(pageKeysBlocked(el(tag), none), tag).toBe(true)
    expect(pageKeysBlocked(el('DIV', { isContentEditable: true }), none)).toBe(true)
  })

  it('stay with an open menu or dialog, and with anything inside a dialog', () => {
    expect(pageKeysBlocked(el('BODY'), { menuOpen: true, dialogOpen: false })).toBe(true)
    expect(pageKeysBlocked(el('BODY'), { menuOpen: false, dialogOpen: true })).toBe(true)
    expect(pageKeysBlocked(el('BUTTON', { inDialog: true }), none)).toBe(true)
  })
})
