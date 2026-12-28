/**
 * The rules of the "Open in app" pill: Android cannot open a self-hosted address in the app by itself, so the page
 * offers a link that does. Matches `AppLink.kt` of the Android app.
 */
import { matchPath } from 'react-router'
import { isIssueKey, ROUTE } from './routes'

const APP_SCHEME = 'zirkular'
const APP_PACKAGE = 'com.uesteibar.zirkular'
/** A display mode of the installed web app, which is an app already. */
const INSTALLED = '(display-mode: standalone), (display-mode: fullscreen)'

/** A page the app has too, under the name the app's links give it. */
type Page = { kind: 'issue' | 'request' | 'project'; id: string }

const SHAPES = [
  [ROUTE.issue, 'issue', 'key'],
  [ROUTE.decision, 'request', 'id'],
  [ROUTE.project, 'project', 'id'],
  [ROUTE.epic, 'project', 'id'],
  [ROUTE.view, 'project', 'id'],
] as const

const decoded = (step: string) => {
  try {
    return decodeURIComponent(step)
  } catch {
    return step
  }
}

/** The page at `pathname`, and the workspace it names. */
function pageAt(pathname: string): (Page & { workspace: string }) | null {
  for (const [route, kind, param] of SHAPES) {
    const params: Record<string, string | undefined> | undefined = matchPath(route, pathname)?.params
    if (params) return { kind, id: decoded(params[param]!), workspace: decoded(params.workspace!) }
  }
  return null
}

/**
 * The page a load of `pathname` lands on, also where a redirect leads there: an address from before workspaces, or
 * from when decisions were in the Inbox.
 */
function destination(pathname: string): Page | null {
  const here = pageAt(pathname) ?? pageAt(`/-${pathname}`)
  if (here) return here
  const inbox = matchPath(ROUTE.inboxEntry, pathname) ?? matchPath(ROUTE.inboxEntry, `/-${pathname}`)
  const id = inbox?.params.id
  return id && !isIssueKey(id) ? { kind: 'request', id: decoded(id) } : null
}

/**
 * The link that opens the page at `pathname` in the app, or null where there is no pill. Each step is encoded, so
 * that no part of an address can add an `#Intent` extra. `fallback` is where a phone without the app goes.
 */
export function appLink(pathname: string, fallback: string): string | null {
  const page = pageAt(pathname)
  if (!page) return null
  const steps = ['w', page.workspace, page.kind, page.id].map(encodeURIComponent).join('/')
  return `intent://${steps}#Intent;scheme=${APP_SCHEME};package=${APP_PACKAGE};S.browser_fallback_url=${encodeURIComponent(fallback)};end`
}

export const inAndroidBrowser = (userAgent: string, matches: (query: string) => { matches: boolean }) =>
  /Android/.test(userAgent) && !matches(INSTALLED).matches

/** What this document load keeps of the pill. `gone` lasts until the next load. */
export type Visit = { pathname: string; landed: Page | null; gone: boolean }

export const landing = (pathname: string): Visit => ({ pathname, landed: destination(pathname), gone: false })

const samePage = (a: Page | null, b: Page | null) => !!a && !!b && a.kind === b.kind && a.id === b.id

/** The visit after the address changed. Only a `replaced` entry that leads to the landed page is no move. */
export function follow(visit: Visit, pathname: string, replaced: boolean): Visit {
  if (pathname === visit.pathname) return visit
  const gone = visit.gone || !replaced || !samePage(visit.landed, destination(pathname))
  return { ...visit, pathname, gone }
}

export const isOffered = ({ pathname, landed, gone }: Visit) => !gone && samePage(landed, pageAt(pathname))
