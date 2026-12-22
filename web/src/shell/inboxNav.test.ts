import { describe, expect, it } from 'vitest'
import { inboxBadge, segmentPath } from './inboxNav'
import { path } from './routes'

describe('the Inbox badge', () => {
  it.each([
    ['open decisions', 2, 0, { count: 2, dot: false, name: 'Inbox, 2 open' }],
    ['open decisions and unread mentions', 2, 3, { count: 2, dot: false, name: 'Inbox, 2 open, unread mentions' }],
    ['unread mentions only', 0, 3, { count: 0, dot: true, name: 'Inbox, unread mentions' }],
    ['nothing', 0, 0, { count: 0, dot: false, name: 'Inbox' }],
  ] as const)('with %s', (_, open, unread, badge) => expect(inboxBadge(open, unread)).toEqual(badge))
})

describe('where the Inbox opens', () => {
  it('is the segment shown last', () => {
    expect(segmentPath('decisions')).toBe(path.decisions())
    expect(segmentPath('mentions')).toBe(path.inbox())
  })
})
