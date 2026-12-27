import { describe, expect, it } from 'vitest'
import type { RecurrencePreview } from '../api'
import { freshDue } from './newIssueDue'
import { chooseRepeat, freshRepeat, holdsRepeat, keptRepeat, repeatEdited, repeatNow, repeatShown, type ReadRule, type RepeatChoice } from './newIssueRepeat'
import { accept, pick as pickDue, refuse, sentTitle, type NewIssueText } from './newIssueWords'

const SUNDAY = new Date('2026-12-27T14:00')
const written = (text: Partial<NewIssueText>): NewIssueText => ({ title: '', description: '', ...text })
const wanted = (choice: RepeatChoice, text: Partial<NewIssueText>, held = false) => repeatNow(choice, written(text), SUNDAY, held)
/** The rule that is set and the one offered, each with the field of its words. */
const seen = (...at: Parameters<typeof wanted>) => {
  const { set, offer } = wanted(...at)
  return { set: set && `${set.field}: ${set.rule}`, offer: offer && `${offer.field}: ${offer.rule}` }
}
const none = freshRepeat()
const preview = (sentence: string) => ({ sentence, tz: 'UTC', next: [] }) as unknown as RecurrencePreview
const read = (rule: string, words: string, field: ReadRule['field'] = 'title'): ReadRule => ({ rule, words, field, preview: preview(rule) })
const picked = { text: 'every friday', tz: 'Europe/Madrid', preview: preview('Every Friday') }

describe('the repeat of a new issue', () => {
  it('is set by the title, and only offered from the description', () => {
    expect(seen(none, { title: 'Water the plants every sunday' })).toEqual({ set: 'title: every sunday', offer: null })
    expect(seen(none, { description: 'Do it every sunday' })).toEqual({ set: null, offer: 'description: every sunday' })
  })

  it('is the one of the title when both have one, and the last one written in a field', () => {
    expect(seen(none, { title: 'Water every sunday', description: 'Do it every monday' })).toEqual({ set: 'title: every sunday', offer: null })
    expect(seen(none, { description: 'Every day\nevery monday' }).offer).toBe('description: every monday')
  })

  it('is only offered by the title when setting it unasked would drop something', () => {
    expect(seen(none, { title: 'Water every sunday' }, true)).toEqual({ set: null, offer: 'title: every sunday' })
  })

  it('comes from offered words once accepted', () => {
    const text = written({ title: 'Water every sunday' })
    const taken = accept(none, wanted(none, text, true).offer!, text)
    expect(seen(taken, text, true)).toEqual({ set: 'title: every sunday', offer: null })
    const described = written({ description: 'Do it every monday' })
    expect(seen(accept(none, wanted(none, described).offer!, described), described).set).toBe('description: every monday')
  })

  it('follows accepted words through an edit, and goes when they go', () => {
    const before = 'Water every sunday'
    const taken = accept(none, wanted(none, { title: before }, true).offer!, written({ title: before }))
    const after = 'Water every sunday at 9am'
    expect(seen(repeatEdited(taken, 'title', before, after, SUNDAY), { title: after }, true).set).toBe('title: every sunday at 09:00')
    expect(repeatEdited(taken, 'title', before, 'Water', SUNDAY).accepted).toBeNull()
  })

  it('is not set or offered from refused words again, in either field, but is from others', () => {
    const refused = refuse(none, 'Every  Sunday')
    expect(seen(refused, { title: 'Water every sunday', description: 'every sunday' })).toEqual({ set: null, offer: null })
    expect(seen(refused, { title: 'Water every monday' }).set).toBe('title: every monday')
  })

  it('is not read from any words once picked by hand', () => {
    const hand = chooseRepeat(none, null, picked, written({}))
    expect(seen(hand, { title: 'Water every sunday', description: 'every monday' })).toEqual({ set: null, offer: null })
  })
})

describe('the repeat picker of a new issue', () => {
  it('refuses the words of a repeat it removes, and leaves other words free', () => {
    const text = written({ title: 'Water every sunday' })
    const removed = chooseRepeat(none, wanted(none, text).set, null, text)
    expect(removed).toMatchObject({ byHand: false, refused: ['every sunday'] })
    expect(seen(removed, { title: 'Water every monday' }).set).toBe('title: every monday')
  })

  it('counts removing a repeat picked there as a pick: no words count after it', () => {
    const removed = chooseRepeat(chooseRepeat(none, null, picked, written({})), null, null, written({}))
    expect(removed).toMatchObject({ byHand: true, own: null })
    expect(seen(removed, { title: 'Water every sunday' }).set).toBeNull()
  })
})

describe('what holds a repeat back to an offer', () => {
  it('is a due date picked by hand, one that was accepted, or a file', () => {
    const due = freshDue(null)
    const day = { day: '2027-01-15', time: null }
    expect(holdsRepeat(due, false)).toBe(false)
    expect(holdsRepeat(pickDue(due, day), false)).toBe(true)
    expect(holdsRepeat({ ...due, accepted: 'by friday' }, false)).toBe(true)
    expect(holdsRepeat(due, true)).toBe(true)
  })

  it('is not the day Daily opened with, nor No due date', () => {
    expect(holdsRepeat(freshDue({ day: '2026-12-30', time: null }), false)).toBe(false)
    expect(holdsRepeat(pickDue(freshDue(null), null), false)).toBe(false)
  })
})

describe('the repeat on screen', () => {
  const text = written({ title: 'Water every sunday' })
  const answer = read('every sunday', 'every sunday')
  const shown = (t: NewIssueText, r: ReadRule | null, held = false, choice = none) => repeatShown(choice, repeatNow(choice, t, SUNDAY, held), r, t)

  it('is nothing until the server has read the rule', () => {
    expect(shown(text, null)).toEqual({ repeat: null, set: null, offer: null })
  })

  it('is what a create sends once read, with the zone left to the server', () => {
    const { repeat, set } = shown(text, answer)
    expect(repeat).toEqual({ text: 'every sunday', tz: null, preview: answer.preview })
    expect(sentTitle(text.title, { set })).toBe('Water')
  })

  it('is offered, and sends nothing, while held back', () => {
    const { repeat, offer } = shown(text, answer, true)
    expect(repeat).toBeNull()
    expect(offer).toMatchObject({ rule: 'every sunday', preview: answer.preview })
  })

  it('keeps the last answer on its own words while newer words are read', () => {
    const more = written({ title: 'Water every sunday at 9am' })
    const { repeat, set } = shown(more, answer)
    expect(repeat!.text).toBe('every sunday')
    expect(more.title.slice(set!.from, set!.to)).toBe('every sunday')
  })

  it('moves the last answer to the new words when its own are gone', () => {
    const other = written({ title: 'Water every monday' })
    const { set } = shown(other, answer)
    expect(other.title.slice(set!.from, set!.to)).toBe('every monday')
  })

  it('drops the last answer when its field no longer has the words', () => {
    expect(shown(written({ description: 'every monday' }), answer)).toEqual({ repeat: null, set: null, offer: null })
    expect(shown(written({ title: 'Water' }), answer)).toEqual({ repeat: null, set: null, offer: null })
  })

  it('is the one picked by hand, whatever was read', () => {
    const hand = chooseRepeat(none, null, picked, text)
    expect(shown(text, answer, false, hand)).toEqual({ repeat: picked, set: null, offer: null })
  })
})

describe('a kept draft', () => {
  it('counts the repeat of an older version as picked by hand', () => {
    expect(keptRepeat({ repeat: picked })).toEqual({ ...none, byHand: true, own: picked })
    expect(keptRepeat({ repeat: null })).toEqual(none)
  })

  it('reads a repeat that came from words again', () => {
    expect(keptRepeat({ repeat: picked, repeatChoice: none })).toEqual(none)
  })
})
