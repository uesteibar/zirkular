import { matchPath } from 'react-router'
import { path } from './routes'

export type Tab = 'decisions' | 'inbox' | 'my' | 'projects' | 'members'

/** Where an issue opened from nowhere in particular is filed. */
export const DEFAULT_TAB: Tab = 'projects'

const TAB_PATHS: [Tab, string[]][] = [
  ['decisions', [path.decisions()]],
  ['inbox', [path.inbox()]],
  ['my', [path.my]],
  ['projects', [path.projects, '/project', path.all]],
  ['members', [path.members, '/member']],
]

/** The root tab a page belongs to; null for pages that borrow one (an issue). */
export function tabAt(pathname: string): Tab | null {
  const hit = TAB_PATHS.find(([, ps]) => ps.some((p) => !!matchPath({ path: p, end: false }, pathname)))
  return hit ? hit[0] : null
}
