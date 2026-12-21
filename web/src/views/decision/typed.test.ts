import { describe, expect, it } from 'vitest'
import { commitNumber, commitRange, commitRangeTo, parseTyped, snap, typedTextToShow } from './typed'

const [MIN, MAX, STEP] = [100, 1000, 50]
const commitFrom = (n: number, hi: number) => commitRange(n, hi, MIN, MAX, STEP)[0]

describe('parseTyped', () => {
  it('parses a number only once the text is one', () => {
    expect(parseTyped('1,500')).toBe(1500)
    expect(parseTyped('12.5')).toBe(12.5)
    expect(parseTyped('')).toBeNull()
    expect(parseTyped('-')).toBeNull()
    expect(parseTyped('.')).toBeNull()
    expect(parseTyped('12abc')).toBeNull()
    expect(parseTyped('0x10')).toBeNull()
  })
})

describe('typing', () => {
  it('commits every keystroke of 150 and never rewrites the text', () => {
    let value = 500
    for (const typed of ['1', '15', '150']) {
      const before = value
      value = commitFrom(parseTyped(typed)!, 800)
      expect(typedTextToShow(typed, before, value, 'fallback', (n) => commitFrom(n, 800))).toBe(typed)
    }
    expect(value).toBe(150)
  })

  it('commits the nearest valid step for partial entries', () => {
    expect(commitFrom(1, 800)).toBe(100)
    expect(commitFrom(15, 800)).toBe(100)
    expect(commitFrom(150, 800)).toBe(150)
  })

  it('snaps an off-step value to the nearest step and clamps', () => {
    expect(commitFrom(175, 800)).toBe(200)
    expect(commitNumber(175, MIN, MAX, STEP)).toBe(200)
    expect(commitNumber(5000, MIN, MAX, STEP)).toBe(1000)
  })

  it('stops a From past the To at the To, and a To below the From at the From', () => {
    expect(commitRange(900, 500, MIN, MAX, STEP)).toEqual([500, 500])
    expect(commitRangeTo(500, 200, MIN, MAX, STEP)).toEqual([500, 500])
  })

  it('leaves no float dust', () => {
    expect(snap(0.3, 0.1, 0)).toBe(0.3)
    expect(commitNumber(0.1 + 0.2, 0, 1, 0.1)).toBe(0.3)
  })
})

describe('typedTextToShow', () => {
  it('keeps unparseable text while the value has not moved', () => {
    expect(typedTextToShow('', 500, 500, '500', (n) => n)).toBe('')
    expect(typedTextToShow('-', 500, 500, '500', (n) => n)).toBe('-')
    expect(typedTextToShow('', 500, 600, '500', (n) => n)).toBe('500')
  })

  it('lets an external change win over the typed text', () => {
    expect(typedTextToShow('150', 150, 700, '700', (n) => commitFrom(n, 800))).toBe('700')
  })
})
