import { describe, expect, it } from 'vitest'
import { createKeyGuard, KEY_GUARD_MS } from './keyGuard'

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
