import { describe, expect, it } from 'vitest'
import { DEFAULT_VARIANT, inboxTo, parseVariant } from './variant'

describe('parseVariant', () => {
  it('reads a, b and c in either case', () => {
    expect(parseVariant('b')).toBe('b')
    expect(parseVariant('C')).toBe('c')
  })

  it('falls back to the given variant, then to the default, for anything else', () => {
    expect(parseVariant('z', 'c')).toBe('c')
    expect(parseVariant(null)).toBe(DEFAULT_VARIANT)
  })
})

describe('inboxTo', () => {
  it('keeps the variant on every inbox link', () => {
    expect(inboxTo('b', 'r_1')).toBe('/inbox/r_1?v=b')
    expect(inboxTo('c')).toBe('/inbox?v=c')
  })
})
