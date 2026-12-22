import { path } from './routes'

/** The two halves of the Inbox. */
export type Segment = 'decisions' | 'mentions'

export const segmentPath = (segment: Segment) => (segment === 'mentions' ? path.inbox() : path.decisions())

/** The one badge of the Inbox, as on Android: the open decisions, else a dot for unread mentions. */
export function inboxBadge(open: number, unread: number) {
  const name = ['Inbox', ...(open ? [`${open} open`] : []), ...(unread ? ['unread mentions'] : [])].join(', ')
  return { count: open, dot: !open && unread > 0, name }
}
