import { describe, expect, it } from 'vitest'
import { KIND } from '../../replica/reducer'
import type { LogEvent } from '../../replica/types'
import {
  applyMarks,
  archiveMark,
  bulkTargets,
  byNewest,
  forYou,
  moreCount,
  nextAfterArchive,
  previousMark,
  readMark,
  touchesInbox,
  unreadCount,
  unreadMark,
  type InboxRow,
  type Notice,
} from './rows'

const notice = (seq: number, over: Partial<Notice> = {}): Notice => ({ seq, at: seq * 1000, actor: 'm_b', kind: 'mention', comment_id: 'c' + seq, ...over })

const row = (key: string, latest: number, over: Partial<InboxRow> = {}): InboxRow => ({
  issue_key: key,
  latest: notice(latest),
  text: 'hi',
  count: 1,
  unread: true,
  read_through: 0,
  archived_through: 0,
  notifications: [notice(latest)],
  ...over,
})

const keys = (rows: InboxRow[]) => rows.map((r) => r.issue_key)

describe('byNewest', () => {
  it('puts the row with the newest notification first', () => {
    expect(keys(byNewest([row('A-1', 3), row('A-2', 9), row('A-3', 5)]))).toEqual(['A-2', 'A-3', 'A-1'])
  })
})

describe('moreCount', () => {
  it('counts the notifications behind the one the row shows', () => {
    expect(moreCount(row('A-1', 3, { count: 4 }))).toBe(3)
  })

  it('is zero for a row with one notification', () => {
    expect(moreCount(row('A-1', 3))).toBe(0)
  })
})

describe('unreadCount', () => {
  it('counts unread rows, not notifications', () => {
    expect(unreadCount([row('A-1', 3, { count: 5 }), row('A-2', 4, { unread: false })])).toBe(1)
  })
})

describe('nextAfterArchive', () => {
  const list = [row('A-1', 9), row('A-2', 8), row('A-3', 7)]

  it('opens the row that took the archived one’s place', () => {
    expect(nextAfterArchive(list, 'A-1')).toBe('A-2')
  })

  it('opens the one above when the archived row was last', () => {
    expect(nextAfterArchive(list, 'A-3')).toBe('A-2')
  })

  it('opens nothing when it was the only row', () => {
    expect(nextAfterArchive([row('A-1', 9)], 'A-1')).toBeNull()
  })
})

describe('marks', () => {
  const r = row('A-1', 9, { read_through: 4, archived_through: 2 })

  it('reads through the newest notification and keeps the archive mark', () => {
    expect(readMark(r)).toEqual({ issue_key: 'A-1', read_through: 9, archived_through: 2 })
  })

  it('marks unread by reading through nothing', () => {
    expect(unreadMark(r)).toEqual({ issue_key: 'A-1', read_through: 0, archived_through: 2 })
  })

  it('archives by reading and archiving through the newest notification', () => {
    expect(archiveMark(r)).toEqual({ issue_key: 'A-1', read_through: 9, archived_through: 9 })
  })

  it('takes back with the exact marks the row had', () => {
    expect(previousMark(r)).toEqual({ issue_key: 'A-1', read_through: 4, archived_through: 2 })
  })
})

describe('bulkTargets', () => {
  const list = [row('A-1', 9), row('A-2', 8, { unread: false }), row('A-3', 7)]

  it('marks all read: the unread rows', () => {
    expect(keys(bulkTargets(list, 'read-all'))).toEqual(['A-1', 'A-3'])
  })

  it('archives all read: the read rows', () => {
    expect(keys(bulkTargets(list, 'archive-read'))).toEqual(['A-2'])
  })

  it('archives all: every row', () => {
    expect(keys(bulkTargets(list, 'archive-all'))).toEqual(['A-1', 'A-2', 'A-3'])
  })

  it('has nothing to do where no row qualifies, so the item is off', () => {
    const read = [row('A-1', 9, { unread: false })]
    expect(bulkTargets(read, 'read-all')).toEqual([])
    expect(bulkTargets([row('A-1', 9)], 'archive-read')).toEqual([])
    expect(bulkTargets([], 'archive-all')).toEqual([])
  })
})

describe('applyMarks', () => {
  it('shows a row read once its read mark reaches the newest notification', () => {
    const [r] = applyMarks([row('A-1', 9)], [{ issue_key: 'A-1', read_through: 9, archived_through: 0 }])
    expect(r).toMatchObject({ unread: false, read_through: 9 })
  })

  it('drops a row archived through its newest notification', () => {
    expect(applyMarks([row('A-1', 9), row('A-2', 8)], [{ issue_key: 'A-1', read_through: 9, archived_through: 9 }]).map((r) => r.issue_key)).toEqual(['A-2'])
  })

  it('brings an archived row back from the rows it had, in its place', () => {
    const before = row('A-1', 9, { unread: false, read_through: 9 })
    const now = [row('A-2', 10), row('A-3', 8)]
    const back = applyMarks(now, [previousMark(before)], [before])
    expect(keys(back)).toEqual(['A-2', 'A-1', 'A-3'])
    expect(back[1]).toMatchObject({ unread: false })
  })

  it('keeps the current copy of a row over the one it had', () => {
    const before = row('A-1', 9)
    const newer = row('A-1', 12, { count: 2 })
    expect(applyMarks([newer], [previousMark(before)], [before])[0]!.count).toBe(2)
  })
})

describe('forYou', () => {
  it('names the comments that reached me and whether the description did', () => {
    const r = row('A-1', 9, { notifications: [notice(3, { kind: 'description', comment_id: null }), notice(5), notice(9, { kind: 'reply' })] })
    expect(forYou(r)).toEqual({ comments: new Set(['c5', 'c9']), description: true, newest: 'c9' })
  })

  it('points at the description when it is the newest', () => {
    const desc = notice(9, { kind: 'description', comment_id: null })
    const r = row('A-1', 9, { latest: desc, notifications: [notice(5), desc] })
    expect(forYou(r).newest).toBeNull()
  })
})

describe('touchesInbox', () => {
  const me = 'm_me'
  const ev = (kind: string, payload: unknown = {}, actor = 'm_b'): LogEvent => ({ seq: 1, at: 1, actor, kind, issue_key: 'A-1', payload })

  it.each([
    ['my own marks from another device', ev(KIND.inboxMarked, { marks: [] }, me)],
    ['a comment that mentions me', ev(KIND.commentCreated, { mentions: [me] })],
    ['a reply to me', ev(KIND.commentCreated, { mentions: [], reply_to_author: me })],
    ['a description that settled with me in it', ev(KIND.issueTextSettled, { field: 'description', mentions: [me] })],
    ['an issue deleted', ev(KIND.issueDeleted)],
    ['an issue restored', ev(KIND.issueRestored)],
    ['an issue moved here from another project', ev(KIND.issueMoved)],
    ['a project deleted', ev(KIND.projectDeleted)],
    ['an agent’s access changed', ev(KIND.projectAgentAccess)],
  ])('refetches on %s', (_, e) => expect(touchesInbox(e, me)).toBe(true))

  it.each([
    ['a comment for someone else', ev(KIND.commentCreated, { mentions: ['m_c'] })],
    ['a title that settled', ev(KIND.issueTextSettled, { field: 'title', mentions: [me] })],
    ['an issue update', ev(KIND.issueUpdated, {})],
  ])('leaves the rows alone on %s', (_, e) => expect(touchesInbox(e, me)).toBe(false))
})
