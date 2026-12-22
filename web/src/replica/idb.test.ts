import { describe, expect, it } from 'vitest'
import { usableCache } from './idb'
import { EMPTY_REPLICA } from './types'

describe('usableCache', () => {
  const cached = { owner: 'u1', workspace: 'w1', build: 'abc', replica: EMPTY_REPLICA }

  it('is used by the same sign-in on the same build', () => expect(usableCache(cached, 'u1', 'abc')).toBe(EMPTY_REPLICA))
  it('is ignored by another build, which may reduce events differently', () => expect(usableCache(cached, 'u1', 'def')).toBeNull())
  it('is ignored by another sign-in', () => expect(usableCache(cached, 'u2', 'abc')).toBeNull())
  it('is ignored when there is none', () => expect(usableCache(undefined, 'u1', 'abc')).toBeNull())
})
