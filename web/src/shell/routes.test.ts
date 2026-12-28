import { afterEach, describe, expect, it } from 'vitest'
import { groupId } from '../views/requestGroups'
import { issuesPageAt, oldInboxRedirect, path, pathIn, redirectTo, samePageIn } from './routes'
import { setCurrentWorkspace } from './workspace'

afterEach(() => setCurrentWorkspace(''))

describe('path', () => {
  it('leads to the pages of the workspace on screen', () => {
    setCurrentWorkspace('home')
    expect([path.my, path.decisions(), path.issue('ZIR-1'), path.epic('p1', 'e1'), path.view('p1', 'v1'), path.epics('p1'), path.settings]).toEqual([
      '/home/my',
      '/home/decisions',
      '/home/issue/ZIR-1',
      '/home/project/p1/epic/e1',
      '/home/project/p1/view/v1',
      '/home/project/p1/epics',
      '/home/settings',
    ])
  })

  it('leads into another workspace when asked for it', () => {
    setCurrentWorkspace('home')
    expect(pathIn('lab').inbox('LAB-2')).toBe('/lab/inbox/LAB-2')
  })
})

describe('the page of issues on screen', () => {
  it.each([
    ['/home/project/p1', { projectId: 'p1', viewId: null }],
    ['/home/project/p1/view/v1', { projectId: 'p1', viewId: 'v1' }],
    ['/home/project/p1/epics', null],
    ['/home/issue/ZIR-1', null],
  ])('at %s is %o', (pathname, page) => expect(issuesPageAt(pathname)).toEqual(page))
})

describe('redirectTo', () => {
  const MINE = ['zirkular', 'home']

  it.each([
    ['/', '/home/decisions'],
    ['/issue/ZIR-1', '/home/issue/ZIR-1'],
    ['/project/p1/epic/e1', '/home/project/p1/epic/e1'],
    ['/inbox', '/home/inbox'],
    ['/my', '/home/my'],
    ['/pulse', '/home/pulse'],
  ])('sends the old %s to the same page of the workspace used last', (from, to) => {
    expect(redirectTo(from, MINE, 'home')).toBe(to)
  })

  it.each(['/connect', '/connect/'])('leads %s to the workspace used last, and nowhere when I am in none', (from) => {
    expect(redirectTo(from, MINE, 'home')).toBe('/home/decisions')
    expect(redirectTo(from, [], null)).toBeNull()
  })

  it.each([null, 'left-long-ago'])('uses the first workspace when the last one is %s', (last) => {
    expect(redirectTo('/issue/ZIR-1', MINE, last)).toBe('/zirkular/issue/ZIR-1')
  })

  it.each(['/zirkular', '/home/issue/ZIR-1', '/home/no-such-page', '/someone-elses/my'])('leaves %s alone', (at) => {
    expect(redirectTo(at, MINE, 'home')).toBeNull()
  })

  it('tells a workspace named like a page from the old page of that name', () => {
    const mine = ['zirkular', 'inbox', 'issue']
    expect(redirectTo('/inbox', mine, 'zirkular')).toBeNull()
    expect(redirectTo('/inbox/my', mine, 'zirkular')).toBeNull()
    expect(redirectTo('/inbox/ZIR-1', mine, 'zirkular')).toBe('/zirkular/inbox/ZIR-1')
    expect(redirectTo('/issue/ZIR-1', mine, 'zirkular')).toBe('/zirkular/issue/ZIR-1')
  })

  it('has nowhere to send a person with no workspace', () => {
    expect(redirectTo('/my', [], null)).toBeNull()
  })
})

describe('samePageIn', () => {
  it.each([
    ['/home/inbox', '/lab/inbox'],
    ['/home/inbox/ZIR-1', '/lab/inbox'],
    ['/home/decisions/r_1', '/lab/decisions'],
    ['/home/projects', '/lab/projects'],
    ['/home/all', '/lab/all'],
    ['/home/members', '/lab/members'],
    ['/home/member/m1', '/lab/members'],
    ['/home/settings', '/lab/settings'],
    ['/home/my', '/lab/my'],
    ['/home/pulse', '/lab/pulse'],
  ])('goes from %s to %s', (from, to) => expect(samePageIn('lab', from)).toBe(to))

  it.each(['/home/issue/ZIR-1', '/home/project/p1', '/home/nothing'])('goes from %s to My issues: the other workspace has no such page', (from) => {
    expect(samePageIn('lab', from)).toBe('/lab/my')
  })
})

describe('oldInboxRedirect', () => {
  it.each([
    ['a request', 'r_8f2k1'],
    ['the latest group of an issue', groupId('ZIR-4')],
    ['an older group of an issue', groupId('ZIR-4', 'r_1a')],
  ])('sends an old Inbox link to %s on to Decisions', (_, id) => {
    setCurrentWorkspace('home')
    expect(oldInboxRedirect(id)).toBe('/home/decisions/' + id)
  })

  it.each(['ZIR-12', 'AB2-1', 'zir-12'])('keeps %s in the Inbox: it is an issue', (key) => {
    expect(oldInboxRedirect(key)).toBeNull()
  })
})
