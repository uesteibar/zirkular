import { describe, expect, it } from 'vitest'
import { DEFAULT_TAB, tabAt } from './tabs'

describe('tabAt', () => {
  it.each([
    ['/decisions', 'decisions'],
    ['/decisions/r_1', 'decisions'],
    ['/inbox', 'inbox'],
    ['/inbox/ZIR-1', 'inbox'],
    ['/my', 'my'],
    ['/projects', 'projects'],
    ['/project/p1', 'projects'],
    ['/project/p1/epic/e1', 'projects'],
    ['/members', 'members'],
    ['/member/m1', 'members'],
  ] as const)('%s belongs to the %s tab', (pathname, tab) => expect(tabAt(pathname)).toBe(tab))

  it('has no tab of its own for an issue: it is left to where the user came from', () => {
    expect(tabAt('/issue/ZIR-1')).toBeNull()
  })

  it('opens an issue under Projects when nothing else was visited', () => {
    expect(DEFAULT_TAB).toBe('projects')
  })
})
