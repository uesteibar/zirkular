import { describe, expect, it } from 'vitest'
import { nextAfterArchive, bulkTargets, type InboxRow } from '../inbox/rows'
import { nextEntryId } from '../inboxReceipt'
import type { InboxEntry } from '../requestGroups'
import { cleared, heldOrder, hiddenNote, knownPicks, narrow, offeredProjects, scopeName, toggled, untouched, waitingLine } from './scope'

const PROJECTS = { a: { name: 'Apple' }, b: { name: 'Berry' }, c: { name: 'Cherry' } }
type Item = { id: string; project?: string }
const items: Item[] = [{ id: '1', project: 'a' }, { id: '2', project: 'b' }, { id: '3', project: 'c' }, { id: '4', project: 'b' }]
const of = (i: Item) => i.project
const ids = (xs: Item[]) => xs.map((x) => x.id)

describe('narrow', () => {
  it('shows everything when none is picked', () => {
    const r = narrow(items, of, knownPicks([], PROJECTS))
    expect(ids(r.shown)).toEqual(['1', '2', '3', '4'])
    expect(r.hidden).toBe(0)
  })
  it('shows the picked projects, several at once, and counts the rest', () => {
    const r = narrow(items, of, knownPicks(['a', 'c'], PROJECTS))
    expect(ids(r.shown)).toEqual(['1', '3'])
    expect(r.hidden).toBe(2)
  })
  it('ignores stored ids that are not in the data', () => {
    expect(ids(narrow(items, of, knownPicks(['gone', 'a'], PROJECTS)).shown)).toEqual(['1'])
    expect(narrow(items, of, knownPicks(['gone'], PROJECTS)).hidden).toBe(0)
  })
  it('does not hide an item whose project is not known yet', () => {
    const r = narrow([...items, { id: '5' }], of, knownPicks(['a'], PROJECTS))
    expect(ids(r.shown)).toEqual(['1', '5'])
    expect(r.hidden).toBe(3)
  })
})

describe('picking', () => {
  it('turns one project on and off and keeps ids it does not know', () => {
    expect(toggled(['gone'], 'a')).toEqual(['gone', 'a'])
    expect(toggled(['gone', 'a'], 'a')).toEqual(['gone'])
  })
  it('clears the known picks only', () => {
    expect(cleared(['gone', 'a', 'b'], PROJECTS)).toEqual(['gone'])
  })
  it('names the control after what is picked', () => {
    expect(scopeName(knownPicks([], PROJECTS), PROJECTS)).toBe('All projects')
    expect(scopeName(knownPicks(['b'], PROJECTS), PROJECTS)).toBe('Berry')
    expect(scopeName(knownPicks(['b', 'a'], PROJECTS), PROJECTS)).toBe('2 projects')
  })
  it('offers every project, those with something waiting first, each group in the order given', () => {
    expect(offeredProjects(['a', 'd', 'c', 'b'], items.slice(1), of)).toEqual([
      { id: 'c', count: 1 },
      { id: 'b', count: 2 },
      { id: 'a', count: 0 },
      { id: 'd', count: 0 },
    ])
  })
  it('keeps the rows of an open list where they are, with their new counts', () => {
    const before = offeredProjects(['a', 'b', 'c'], items.slice(1, 2), of)
    const now = offeredProjects(['a', 'b', 'd'], items.slice(0, 1), of)
    expect(heldOrder(before, now)).toEqual([
      { id: 'b', count: 0 },
      { id: 'a', count: 1 },
      { id: 'd', count: 0 },
    ])
  })
  it('says what waits behind a row', () => {
    expect([0, 1, 3].map((n) => waitingLine(n, 'decisions'))).toEqual(['No decisions', '1 decision', '3 decisions'])
    expect([0, 1, 3].map((n) => waitingLine(n, 'inbox'))).toEqual(['No notifications', '1 notification', '3 notifications'])
  })
})

const row = (key: string, unread: boolean): InboxRow => ({ issue_key: key, unread }) as InboxRow
const rows = [row('A-1', true), row('B-1', true), row('A-2', false), row('B-2', false)]
const rowProject = (r: InboxRow) => r.issue_key[0]!.toLowerCase()
const onlyA = narrow(rows, rowProject, knownPicks(['a'], PROJECTS)).shown

describe('bulk actions and the next item walk the shown rows', () => {
  it('targets shown rows and counts the hidden ones left as they were', () => {
    expect(bulkTargets(onlyA, 'read-all').map((r) => r.issue_key)).toEqual(['A-1'])
    expect(untouched(rows, onlyA, 'read-all')).toBe(1)
    expect(untouched(rows, onlyA, 'archive-read')).toBe(1)
    expect(untouched(rows, onlyA, 'archive-all')).toBe(2)
    expect(hiddenNote(2)).toBe(' · 2 hidden not touched')
    expect(hiddenNote(0)).toBe('')
  })
  it('opens the next shown row after an archive, also from a row the filter hides', () => {
    expect(nextAfterArchive(onlyA, 'A-1')).toBe('A-2')
    expect(nextAfterArchive(onlyA, 'B-1')).toBe('A-1')
  })
  it('opens the next shown request after an answer, also from a hidden one', () => {
    const entries = onlyA.map((r) => ({ id: r.issue_key }) as InboxEntry)
    expect(nextEntryId(entries, 'A-1')).toBe('A-2')
    expect(nextEntryId(entries, 'B-1')).toBe('A-1')
  })
})
