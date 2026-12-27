import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { dueWordsIn, type DueField } from './read'
import { repeatWordsIn } from './repeat'
import { titleWithout } from './titleWithout'

/* Shared with the phone's reader: both are held to the same cases. */
const fixture = fileURLToPath(new URL('../../../../android/parity/repeat-words.json', import.meta.url))
type Case = { text: string; field: DueField; now: string; rule?: string; words?: string; saved?: string }
const { cases } = JSON.parse(readFileSync(fixture, 'utf8')) as { cases: Case[] }
const named = cases.map((c) => ({ ...c, name: `${c.field} "${c.text}" on ${c.now}` }))

const lastIn = (c: Case) => repeatWordsIn(c.text, c.field, new Date(c.now)).at(-1)
const datesIn = (c: Case) => dueWordsIn(c.text, c.field, new Date(c.now))

describe('a repeat in words', () => {
  it.each(named.filter((c) => c.rule))('is read in the $name', (c) => {
    const found = lastIn(c)
    expect(found && { rule: found.rule, words: c.text.slice(found.from, found.to) }).toEqual({ rule: c.rule, words: c.words })
    if (c.field === 'title') expect(titleWithout(c.text, found!)).toBe(c.saved)
    expect(datesIn(c)).toEqual([])
  })

  it.each(named.filter((c) => !c.rule))('is not found in the $name', (c) => {
    expect(lastIn(c)).toBeUndefined()
  })

  it('reads no date from a line whose repeat it cannot read whole', () => {
    const at = new Date('2026-12-27T14:00')
    expect(dueWordsIn('Call Ane every day until friday or so', 'title', at)).toEqual([])
  })

  it('is found again and again in a long description without a wait', () => {
    const text = 'Some ordinary words of a description that go on. '.repeat(1000) + 'Water it every friday'
    const started = performance.now()
    expect(repeatWordsIn(text, 'description', new Date('2026-12-27T14:00'))).toHaveLength(1)
    expect(performance.now() - started).toBeLessThan(500)
  })
})
