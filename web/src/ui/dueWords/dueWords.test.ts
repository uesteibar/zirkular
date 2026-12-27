import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { dueWordsIn, type DueField } from './read'
import { titleWithout } from './titleWithout'

/* Shared with the phone's reader: both are held to the same cases. */
const fixture = fileURLToPath(new URL('../../../../android/parity/due-words.json', import.meta.url))
type Case = { text: string; field: DueField; now: string; day?: string; time?: string | null; words?: string; saved?: string }
const { cases } = JSON.parse(readFileSync(fixture, 'utf8')) as { cases: Case[] }
const named = cases.map((c) => ({ ...c, name: `${c.field} "${c.text}" on ${c.now}` }))

const lastIn = (c: Case) => dueWordsIn(c.text, c.field, new Date(c.now)).at(-1)

describe('a due date in words', () => {
  it.each(named.filter((c) => c.day))('is read in the $name', (c) => {
    const found = lastIn(c)
    expect(found && { day: found.day, time: found.time, words: c.text.slice(found.from, found.to) }).toEqual({ day: c.day, time: c.time, words: c.words })
    if (c.field === 'title') expect(titleWithout(c.text, found!)).toBe(c.saved)
  })

  it.each(named.filter((c) => !c.day))('is not found in the $name', (c) => {
    expect(lastIn(c)).toBeUndefined()
  })

  it('is found again and again in a long description without a wait', () => {
    const text = 'Some ordinary words of a description that go on. '.repeat(1000) + 'Send it by friday'
    const started = performance.now()
    expect(dueWordsIn(text, 'description', new Date('2026-12-27T14:00'))).toHaveLength(1)
    expect(performance.now() - started).toBeLessThan(500)
  })
})
