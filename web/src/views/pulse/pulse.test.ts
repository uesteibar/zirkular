import { describe, expect, it } from 'vitest'
import { capitalized, everyoneLabel, finishedLabel, known, menuChoices, offlineLabel, only, pictured, pulseQuery, readPicks, refreshWait, shownIssues, spoken, whenLabel, type Picks, type Piece } from './pulse'

const picks = (over: Partial<Picks> = {}): Picks => ({ period: '24h', projects: [], members: [], ...over })
const at = (day: number, hour: number, minute: number) => new Date(2026, 2, day, hour, minute).getTime()

describe('everyoneLabel', () => {
  it.each([
    ['the words of the server', { everyone_label: 'You and your agents' }, 'You and your agents'],
    ['an answer without them, from a cache or an older server', {}, 'Everyone'],
  ])('is %s', (_, choices, label) => {
    expect(everyoneLabel(choices)).toBe(label)
  })
})

describe('only', () => {
  it.each([
    ['one member out of everyone', [], ['m1']],
    ['one member out of several', ['m1', 'm2'], ['m1']],
    ['another member than the one shown', ['m2'], ['m1']],
    ['the only one shown, which brings everyone back', ['m1'], []],
  ])('a name picks %s', (_, now, next) => expect(only(now, 'm1')).toEqual(next))
})

describe('known', () => {
  it('leaves out the ids the data does not have, in the order they were picked', () => {
    expect(known(['p3', 'gone', 'p1'], { p1: {}, p2: {}, p3: {} })).toEqual(['p3', 'p1'])
  })
})

describe('readPicks', () => {
  it.each([
    ['nothing kept', ''],
    ['text that is not JSON', '{'],
    ['another shape', '{"period":7,"projects":"p1","members":[1]}'],
  ])('starts from the last 24 hours of everything with %s', (_, kept) => expect(readPicks(kept)).toEqual(picks()))

  it('gives back what was kept', () => {
    const kept = picks({ period: '7d', projects: ['p1', 'p2'], members: ['m1'] })
    expect(readPicks(JSON.stringify(kept))).toEqual(kept)
  })
})

describe('pulseQuery', () => {
  const data = { projects: { p1: {}, p2: {} }, members: { m1: {} } }

  it('asks for all when nothing is picked', () => {
    expect(pulseQuery(picks(), data, 'Europe/Madrid')).toEqual({ since: '24h', tz: 'Europe/Madrid' })
  })

  it('names the picks, and not the ones that are gone', () => {
    expect(pulseQuery(picks({ period: 'left', projects: ['p1', 'gone', 'p2'], members: ['gone', 'm1'] }), data, 'UTC')).toEqual({
      since: 'left',
      tz: 'UTC',
      projects: 'p1,p2',
      members: 'm1',
    })
  })

  it('names every pick while the data is not here yet', () => {
    expect(pulseQuery(picks({ projects: ['p1'], members: ['m1'] }), { projects: {}, members: {} }, 'UTC')).toEqual({ since: '24h', tz: 'UTC', projects: 'p1', members: 'm1' })
  })

  it('asks for all when every pick is gone', () => {
    expect(pulseQuery(picks({ projects: ['gone'] }), data, 'UTC')).toEqual({ since: '24h', tz: 'UTC' })
  })
})

describe('menuChoices', () => {
  const choice = (id: string, finished = 0) => ({ id, name: id, finished })

  it('keeps every row where it was while the menu is open, with its new count', () => {
    expect(menuChoices([choice('a', 1), choice('b', 2), choice('c', 3)], [choice('c', 9), choice('a', 4)])).toEqual([choice('a', 4), choice('b', 2), choice('c', 9)])
  })

  it('adds what is new at the end', () => {
    expect(menuChoices([choice('b')], [choice('a'), choice('b')]).map((c) => c.id)).toEqual(['b', 'a'])
  })
})

describe('pictured', () => {
  const choices = ['a', 'b', 'c', 'd'].map((id) => ({ id }))

  it('shows the first three choices when none is selected', () => expect(pictured([], choices)).toEqual(['a', 'b', 'c']))
  it('shows the selected ones, three at most', () => {
    expect(pictured(['d'], choices)).toEqual(['d'])
    expect(pictured(['d', 'c', 'b', 'a'], choices)).toEqual(['d', 'c', 'b'])
  })
})

describe('spoken', () => {
  const tails = (pieces: Piece[]) => spoken(pieces).map((p) => [p.text, p.tail])

  it('keeps what touches a selector or an issue on its line', () => {
    expect(tails([{ text: 'In the ' }, { text: 'last 24 hours', slot: 'period' }, { text: ', ' }, { text: 'WEB-1', issues: ['WEB-1'] }, { text: '. Next, ' }, { text: 'Lark', slot: 'members' }, { text: '’s work' }])).toEqual([
      ['In the ', ''],
      ['last 24 hours', ','],
      [' ', ''],
      ['WEB-1', '.'],
      [' Next, ', ''],
      ['Lark', '’s'],
      [' work', ''],
    ])
  })

  it('leaves no empty piece behind', () => {
    expect(tails([{ text: 'all projects', slot: 'projects' }, { text: '.' }])).toEqual([['all projects', '.']])
  })

  it('ties a separator to the words before it, so no line starts with one', () => {
    expect(tails([{ text: 'A title', issues: ['WEB-1'] }, { text: ' · ' }, { text: 'one · two' }])).toEqual([
      ['A title', '\u00a0·'],
      [' ', ''],
      ['one\u00a0· two', ''],
    ])
  })

  it('keeps what a piece opens', () => {
    expect(spoken([{ text: '2 issues', issues: ['WEB-1', 'WEB-2'] }, { text: 'everyone', slot: 'members' }])).toEqual([
      { text: '2 issues', tail: '', issues: ['WEB-1', 'WEB-2'] },
      { text: 'everyone', tail: '', slot: 'members' },
    ])
  })
})

describe('shownIssues', () => {
  const keys = Array.from({ length: 11 }, (_, i) => `WEB-${i}`)

  it('cuts a long list, and says how many it has', () => expect(shownIssues(keys, false)).toEqual({ shown: keys.slice(0, 8), more: 11 }))
  it('shows all of them once asked', () => expect(shownIssues(keys, true)).toEqual({ shown: keys, more: 0 }))
  it('does not cut a list to hide a single row', () => expect(shownIssues(keys.slice(0, 9), false).more).toBe(0))
})

describe('capitalized', () => {
  it('starts a line of the page with a capital', () => expect(capitalized('issues in review')).toBe('Issues in review'))
})

describe('finishedLabel', () => {
  it.each([
    [0, 'Nothing finished'],
    [1, '1 issue finished'],
    [12, '12 issues finished'],
  ])('%i', (n, label) => expect(finishedLabel(n)).toBe(label))
})

describe('whenLabel', () => {
  const now = at(18, 16, 0)
  it.each([
    ['today', at(18, 9, 5), '09:05'],
    ['yesterday', at(17, 23, 59), 'Tue 23:59'],
    ['six days ago', at(12, 8, 0), 'Thu 08:00'],
    ['a week ago, when the weekday would read as today', at(11, 8, 0), '11 Mar, 08:00'],
  ])('%s', (_, when, label) => expect(whenLabel(when, now)).toBe(label))
})

describe('offlineLabel', () => {
  it('says how old the page is', () => expect(offlineLabel(at(18, 14, 5), at(18, 16, 0))).toBe('Offline · as of 14:05'))
  it('names the day when it is not from today', () => expect(offlineLabel(at(17, 14, 5), at(18, 16, 0))).toBe('Offline · as of Tue 14:05'))
})

describe('refreshWait', () => {
  it.each([
    ['at once when it never asked', 0, 1_000_000, 0],
    ['what is left of five seconds after it asked', 1_000_000, 1_002_000, 3000],
    ['at once when five seconds went by', 1_000_000, 1_005_000, 0],
  ])('waits %s', (_, last, now, wait) => expect(refreshWait(last, now)).toBe(wait))
})
