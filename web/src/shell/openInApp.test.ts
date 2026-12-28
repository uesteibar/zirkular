import { describe, expect, it } from 'vitest'
import { appLink, follow, inAndroidBrowser, isOffered, landing } from './openInApp'

const HERE = 'https://zk.example/a?x=1&y=2#people'
const intent = (page: string, href = HERE) =>
  `intent://w/${page}#Intent;scheme=zirkular;package=com.uesteibar.zirkular;S.browser_fallback_url=${encodeURIComponent(href)};end`

describe('the link into the app', () => {
  it.each([
    ['/home/issue/ZIR-12', 'home/issue/ZIR-12'],
    ['/home/decisions/r_1', 'home/request/r_1'],
    ['/home/decisions/issue:ZIR-1', 'home/request/issue%3AZIR-1'],
    ['/home/project/p_1', 'home/project/p_1'],
    ['/home/project/p_1/epic/e_2', 'home/project/p_1'],
    ['/home/project/p_1/view/v_2', 'home/project/p_1'],
  ])('opens %s at the same page', (pathname, page) => {
    expect(appLink(pathname, HERE)).toBe(intent(page))
  })

  it('keeps a path step from ending the address or adding an extra', () => {
    const link = appLink('/h%23Intent;S.x=1/issue/K%23Intent;package=evil;end%2F..', HERE)!
    expect(link).toBe(intent('h%23Intent%3BS.x%3D1/issue/K%23Intent%3Bpackage%3Devil%3Bend%2F..'))
    expect(link.split('#')).toHaveLength(2)
  })

  it('encodes a step once, and takes one that is not a valid escape as it is', () => {
    expect(appLink('/home/issue/a%20b', HERE)).toBe(intent('home/issue/a%20b'))
    expect(appLink('/home/issue/100%', HERE)).toBe(intent('home/issue/100%25'))
  })

  it.each(['/', '/home', '/home/decisions', '/home/inbox/ZIR-1', '/home/my', '/home/project/p_1/recurring', '/home/project/p_1/archived', '/issue/ZIR-1', '/invite/abc', '/signup'])(
    'has none for %s',
    (pathname) => expect(appLink(pathname, HERE)).toBeNull(),
  )
})

describe('where the pill is offered', () => {
  const ANDROID = 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36'
  const media = (mode: string) => (query: string) => ({ matches: query.includes(`display-mode: ${mode})`) })

  it('is an Android browser', () => {
    expect(inAndroidBrowser(ANDROID, media('browser'))).toBe(true)
  })

  it.each(['standalone', 'fullscreen'])('is not the installed web app (%s)', (mode) => {
    expect(inAndroidBrowser(ANDROID, media(mode))).toBe(false)
  })

  it.each([
    'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/140.0 Safari/537.36',
    'Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1',
    'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Safari/605.1.15',
  ])('is nothing else: %s', (userAgent) => {
    expect(inAndroidBrowser(userAgent, media('browser'))).toBe(false)
  })

  /** A load of the first path, then each move; `replaced` is a redirect or a replace, the others push or go back. */
  const after = (first: string, ...moves: [pathname: string, replaced?: boolean][]) =>
    isOffered(moves.reduce((visit, [pathname, replaced = false]) => follow(visit, pathname, replaced), landing(first)))

  it('is the page the load landed on', () => {
    expect(after('/home/issue/ZIR-1')).toBe(true)
    expect(after('/home/my')).toBe(false)
  })

  it.each([
    ['/issue/ZIR-1', '/home/issue/ZIR-1'],
    ['/old/issue/ZIR-1', '/home/issue/ZIR-1'],
    ['/project/p_1/epic/e_1', '/home/project/p_1/epic/e_1'],
    ['/decisions/r_1', '/home/decisions/r_1'],
    ['/home/inbox/r_1', '/home/decisions/r_1'],
    ['/inbox/r_1', '/home/decisions/r_1'],
    ['/home/project/p_1/epic/e_1', '/home/project/p_1'],
  ])('stays when %s is redirected to %s', (from, to) => {
    expect(after(from, [to, true])).toBe(true)
  })

  it('stays through a query or hash change, and a sheet that goes back on the same path', () => {
    expect(after('/home/issue/ZIR-1', ['/home/issue/ZIR-1'])).toBe(true)
  })

  it('does not come back after a move to another page, even back to the first', () => {
    expect(after('/home/issue/ZIR-1', ['/home/issue/ZIR-2'])).toBe(false)
    expect(after('/home/issue/ZIR-1', ['/home/my'], ['/home/issue/ZIR-1'])).toBe(false)
    expect(after('/home/project/p_1', ['/home/project/p_1/epic/e_1'])).toBe(false)
  })

  it('goes when a replace puts another page there, as an answered decision does', () => {
    expect(after('/home/decisions/r_1', ['/home/decisions/r_2', true])).toBe(false)
  })

  it('is not won by a page that a replace leads to from elsewhere', () => {
    expect(after('/home/pulse', ['/home/issue/ZIR-1', true])).toBe(false)
  })
})
