import { describe, expect, it } from 'vitest'
import { DEFAULT_TAB, tabAt } from './tabs'

describe('tabAt', () => {
  it.each([
    ['/home/decisions', 'decisions'],
    ['/home/decisions/r_1', 'decisions'],
    ['/home/inbox', 'inbox'],
    ['/home/inbox/ZIR-1', 'inbox'],
    ['/home/my', 'my'],
    ['/home/projects', 'projects'],
    ['/home/all', 'projects'],
    ['/home/settings', 'members'],
    ['/home/project/p1', 'projects'],
    ['/home/project/p1/epic/e1', 'projects'],
    ['/home/members', 'members'],
    ['/home/member/m1', 'members'],
  ] as const)('%s belongs to the %s tab', (pathname, tab) => expect(tabAt(pathname)).toBe(tab))

  it('has no tab of its own for an issue: it is left to where the user came from', () => {
    expect(tabAt('/home/issue/ZIR-1')).toBeNull()
  })

  it('opens an issue under Projects when nothing else was visited', () => {
    expect(DEFAULT_TAB).toBe('projects')
  })
})
