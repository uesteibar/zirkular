import { describe, expect, it } from 'vitest'
import { activeClaim, claimSummary, claimTip, isStale } from './claims'
import type { Claim, Issue, Member } from './types'

const NOW = 10_000_000
const MINUTE = 60_000
const claim = (over: Partial<Claim> = {}): Claim => ({
  member: 'a1',
  session: 's1',
  label: 'PM chat',
  url: null,
  expires_at: NOW + 60 * MINUTE,
  renewed_at: NOW - 12 * MINUTE,
  ...over,
})
const tenex = { short: 'Tenex' } as Member

describe('claims', () => {
  it('is stale from the moment it expires', () => {
    expect(isStale(claim({ expires_at: NOW + 1 }), NOW)).toBe(false)
    expect(isStale(claim({ expires_at: NOW }), NOW)).toBe(true)
  })

  it('counts a stale claim as no claim', () => {
    const issue = (c: Claim | null) => ({ claim: c }) as Issue
    expect(activeClaim(issue(claim()), NOW)).toEqual(claim())
    expect(activeClaim(issue(claim({ expires_at: NOW - 1 })), NOW)).toBeNull()
    expect(activeClaim(issue(null), NOW)).toBeNull()
  })

  it('reads who, which chat and how fresh', () => {
    expect(claimSummary(claim(), tenex, NOW)).toBe('Tenex · PM chat · renewed 12m ago')
    expect(claimSummary(claim({ label: null }), tenex, NOW)).toBe('Tenex · renewed 12m ago')
    expect(claimSummary(claim({ renewed_at: NOW }), undefined, NOW)).toBe('someone · PM chat · renewed just now')
  })

  it('words the avatar tooltip as who, which chat, and how long ago it was renewed', () => {
    expect(claimTip(claim({ renewed_at: NOW - 2 * 3600_000 }), tenex, NOW)).toBe('Claimed by Tenex · PM chat · 2h')
    expect(claimTip(claim({ label: null, renewed_at: NOW - 5 * 60_000 }), tenex, NOW)).toBe('Claimed by Tenex · 5m')
  })
})
