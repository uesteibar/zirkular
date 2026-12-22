import { describe, expect, it } from 'vitest'
import { newsPageIn } from './NewsLine'

const waiting = (unread: number, pending: number) => ({ slug: 'acme', unread, pending })

describe('where "Also new in" leads', () => {
  it.each([
    ['Inbox stays Inbox when that is where it is', '/home/inbox/ZIR-1', waiting(1, 1), '/acme/inbox'],
    ['Decisions stays Decisions when that is where it is', '/home/decisions', waiting(1, 1), '/acme/decisions'],
    ['from the Inbox to a request', '/home/inbox', waiting(0, 1), '/acme/decisions'],
    ['from Decisions to a mention', '/home/decisions', waiting(2, 0), '/acme/inbox'],
  ])('%s', (_, pathname, news, to) => {
    expect(newsPageIn(news, pathname)).toBe(to)
  })
})
