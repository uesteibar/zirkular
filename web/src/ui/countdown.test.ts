import { describe, expect, it } from 'vitest'
import { countdown } from './countdown'

const NOW = 10_000_000_000
const SEC = 1000
const MIN = 60 * SEC

describe('countdown', () => {
  it.each([
    [10 * MIN, '10:00'],
    [9 * MIN + 59 * SEC + 400, '9:59'],
    [5 * SEC, '0:05'],
  ])('%i ms before the end reads %s and is still running', (ms, text) => {
    expect(countdown(NOW + ms, NOW)).toEqual({ left: ms, text, expired: false })
  })

  it('has expired at the end and after it, and never counts below zero', () => {
    expect(countdown(NOW, NOW)).toEqual({ left: 0, text: '0:00', expired: true })
    expect(countdown(NOW - 3 * SEC, NOW)).toEqual({ left: 0, text: '0:00', expired: true })
  })
})
