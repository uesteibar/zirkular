import { isAt, ROUTE } from './routes'

export type Tab = 'decisions' | 'inbox' | 'my' | 'projects' | 'members'

/** Where an issue opened from nowhere in particular is filed. */
export const DEFAULT_TAB: Tab = 'projects'

const TAB_ROUTES: [Tab, string[]][] = [
  ['decisions', [ROUTE.decisions]],
  ['inbox', [ROUTE.inbox]],
  ['my', [ROUTE.my]],
  ['projects', [ROUTE.projects, ROUTE.project, ROUTE.all]],
  ['members', [ROUTE.members, ROUTE.member, ROUTE.settings]],
]

/** The root tab a page belongs to; null for pages that borrow one (an issue). */
export function tabAt(pathname: string): Tab | null {
  const hit = TAB_ROUTES.find(([, routes]) => routes.some((r) => isAt(r, pathname, true)))
  return hit ? hit[0] : null
}
