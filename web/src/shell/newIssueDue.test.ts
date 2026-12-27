import { describe, expect, it } from 'vitest'
import { dueEdited as edited, dueNow, freshDue, type DueChoice } from './newIssueDue'
import { accept, pick as pickDue, refuse, sentTitle } from './newIssueWords'

const SUNDAY = new Date('2026-12-27T14:00')
const day = (d: string, time: string | null = null) => ({ day: d, time })
const shown = (choice: DueChoice, text: { title?: string; description?: string }, now = SUNDAY, repeats = false) =>
  dueNow(choice, { title: '', description: '', ...text }, now, repeats)
/** What a person sees: the date that is set, the field its words are in, and the date offered. */
const seen = (...at: Parameters<typeof shown>) => {
  const { due, set, offer } = shown(...at)
  return { due, from: set?.field ?? null, offer: offer && day(offer.day, offer.time) }
}
const none = freshDue(null)

describe('the due date of a new issue', () => {
  it('is filled by the title, and only offered from the description', () => {
    expect(seen(none, { title: 'Send it friday at 3pm' })).toEqual({ due: day('2027-01-01', '15:00'), from: 'title', offer: null })
    expect(seen(none, { description: 'Send it by friday' })).toEqual({ due: null, from: null, offer: day('2027-01-01') })
  })

  it('is the one of the title when both have one, and the last one written in a field', () => {
    expect(seen(none, { title: 'Send it friday', description: 'By Jan 15' })).toEqual({ due: day('2027-01-01'), from: 'title', offer: null })
    expect(seen(none, { title: 'Draft tomorrow, send it by friday' }).due).toEqual(day('2027-01-01'))
  })

  it('comes from the description once accepted, and the title still wins', () => {
    const text = { description: 'Send it by friday' }
    const taken = accept(none, shown(none, text).offer!, text)
    expect(seen(taken, text)).toEqual({ due: day('2027-01-01'), from: 'description', offer: null })
    expect(seen(taken, { ...text, title: 'Send it tomorrow' })).toEqual({ due: day('2026-12-28'), from: 'title', offer: null })
    expect(seen(refuse(taken, 'tomorrow'), { ...text, title: 'Send it tomorrow' })).toMatchObject({ due: day('2027-01-01'), from: 'description' })
  })

  it('is not filled or offered from refused words again, in either field, but is from others', () => {
    const refused = refuse(none, 'By  Friday')
    expect(seen(refused, { title: 'Send it by friday' })).toEqual({ due: null, from: null, offer: null })
    expect(seen(refused, { description: 'Send it by friday' }).offer).toBeNull()
    expect(seen(refused, { title: 'Send it by monday' }).due).toEqual(day('2026-12-28'))
  })

  it('is the one picked by hand whatever is written, no due date included', () => {
    for (const due of [day('2027-03-09', '10:00'), null])
      expect(seen(pickDue(none, due), { title: 'Send it friday', description: 'By Jan 15' })).toEqual({ due, from: null, offer: null })
  })

  it('is the day the dialog opened with until the title says one, and again once that is undone', () => {
    const daily = freshDue(day('2026-12-30'))
    expect(seen(daily, { title: 'Send it' })).toEqual({ due: day('2026-12-30'), from: null, offer: null })
    expect(seen(daily, { title: 'Send it friday' }).due).toEqual(day('2027-01-01'))
    expect(seen(refuse(daily, 'friday'), { title: 'Send it friday' }).due).toEqual(day('2026-12-30'))
    expect(seen(daily, { description: 'By Jan 15' })).toEqual({ due: day('2026-12-30'), from: null, offer: day('2027-01-15') })
  })

  it('is not read from any words while it repeats', () => {
    const { due, set, offer } = shown(none, { title: 'Send it friday', description: 'By Jan 15' }, SUNDAY, true)
    expect({ due, set, offer }).toEqual({ due: null, set: null, offer: null })
  })

  it('follows the day it is read on', () => {
    expect(seen(none, { title: 'Send it tomorrow' }, new Date('2026-12-28T00:00')).due).toEqual(day('2026-12-29'))
  })
})

describe('an accepted date while its description is edited', () => {
  const before = 'Send it by Jan 1'
  const taken = accept(none, shown(none, { description: before }).offer!, { description: before })
  const after = (text: string, from = before) => seen(edited(taken, from, text, SUNDAY), { description: text })

  it('follows its own words', () => {
    expect(after('Send it by Jan 15')).toEqual({ due: day('2027-01-15'), from: 'description', offer: null })
    expect(after('Please send it by Jan 1')).toMatchObject({ due: day('2027-01-01'), from: 'description' })
  })

  it('stays when another date is written after it', () => {
    expect(after('Send it by Jan 1. The rest by Jan 20')).toEqual({ due: day('2027-01-01'), from: 'description', offer: null })
  })

  it('goes when its words go, and what is written then is only offered', () => {
    expect(after('Send it')).toEqual({ due: null, from: null, offer: null })
    const gone = edited(taken, before, 'Send it', SUNDAY)
    expect(seen(gone, { description: 'Send it by Jan 1' })).toEqual({ due: null, from: null, offer: day('2027-01-01') })
  })
})

describe('the title a new issue is sent with', () => {
  const sent = (choice: DueChoice, title: string, repeats = false) => sentTitle(title, shown(choice, { title }, SUNDAY, repeats))

  it('has no words that set the date', () => {
    expect(sent(none, ' Send the invoice friday ')).toBe('Send the invoice')
    expect(sent(none, 'Friday')).toBe('Friday')
  })

  it('keeps words that did not: refused, beside a date picked by hand, or under a repeat', () => {
    expect(sent(refuse(none, 'friday'), 'Send the invoice friday')).toBe('Send the invoice friday')
    expect(sent(pickDue(none, null), 'Send the invoice friday')).toBe('Send the invoice friday')
    expect(sent(none, 'Send the invoice friday', true)).toBe('Send the invoice friday')
  })

  it('keeps them too when the date came from the description', () => {
    const text = { title: 'Fix it for good', description: 'By Jan 15' }
    const taken = accept(none, shown(none, text).offer!, text)
    expect(sentTitle(text.title, shown(taken, text))).toBe('Fix it for good')
  })
})
