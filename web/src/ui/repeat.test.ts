import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, type RecurrencePreview } from '../api'
import { canSet, createPreviewer, dayIn, formOf, nextRows, PREVIEW_DEBOUNCE_MS, readTeaching, repeatPresets, type PreviewState } from './repeat'

const EXAMPLES =
  'Write it in English, such as "every weekday at 9"; as cron, such as "0 9 * * 1-5"; or as an RRULE, such as "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9".'

describe('the teaching error of a rule', () => {
  it('splits what went wrong from the examples, each with its form', () => {
    expect(readTeaching(`could not understand "blursday" in "every blursday". ${EXAMPLES}`)).toEqual({
      headline: 'Could not understand "blursday" in "every blursday".',
      examples: [
        { form: 'English', text: 'every weekday at 9' },
        { form: 'cron', text: '0 9 * * 1-5' },
        { form: 'RRULE', text: 'FREQ=WEEKLY;BYDAY=MO;BYHOUR=9' },
      ],
    })
  })

  it('a message of one sentence is all headline: its quoted words stay where they are', () => {
    const message = 'text "every minute" repeats 1 minutes apart: two periods must be at least 15 minutes apart, such as "every 15 minutes" or "*/15 * * * *"'
    expect(readTeaching(message)).toEqual({ headline: 'Text "every minute" repeats 1 minutes apart: two periods must be at least 15 minutes apart, such as "every 15 minutes" or "*/15 * * * *"', examples: [] })
  })
})

describe('what a rule text is read as', () => {
  it.each([
    ['every weekday at 9', undefined, 'English'],
    ['0 9 * * 1-5', undefined, 'cron'],
    ['*/15 9-17 * * mon-fri', undefined, 'cron'],
    ['FREQ=WEEKLY;BYDAY=MO', undefined, 'RRULE'],
    ['RRULE:FREQ=DAILY', 'rrule', 'RRULE'],
    ['every day', 'rrule', 'English'],
    ['0 9 * * *', 'cron', 'cron'],
  ] as const)('%s', (text, kind, form) => {
    expect(formOf(text, kind)).toBe(form)
  })
})

describe('the presets of an empty field', () => {
  it('name today in each, and fill the field with English the server reads', () => {
    expect(repeatPresets(new Date(2026, 11, 21))).toEqual([
      { label: 'Every day', text: 'every day' },
      { label: 'Every weekday', text: 'every weekday' },
      { label: 'Every week on Monday', text: 'every monday' },
      { label: 'Every month on the 21st', text: 'every month on the 21st' },
      { label: 'Every year on 21 December', text: 'every year on 21 december' },
    ])
  })

  it.each([
    [1, '1st'],
    [2, '2nd'],
    [3, '3rd'],
    [11, '11th'],
    [12, '12th'],
    [13, '13th'],
    [22, '22nd'],
    [31, '31st'],
  ])('day %i of the month is the %s', (day, ordinal) => {
    expect(repeatPresets(new Date(2026, 0, day))[3]!.text).toBe(`every month on the ${ordinal}`)
  })
})

describe('the next periods', () => {
  it("read in the rule's zone: weekday, day and time", () => {
    expect(nextRows([Date.UTC(2026, 11, 22, 8, 0)], 'Europe/Madrid')).toEqual([{ at: Date.UTC(2026, 11, 22, 8, 0), weekday: 'Tue', day: 'Dec 22', time: '09:00' }])
    expect(nextRows([Date.UTC(2026, 11, 22, 8, 0)], 'America/New_York')[0]).toMatchObject({ weekday: 'Tue', day: 'Dec 22', time: '03:00' })
  })

  describe('a zone this browser does not know', () => {
    const home = process.env.TZ
    afterEach(() => {
      if (home === undefined) delete process.env.TZ
      else process.env.TZ = home
    })

    it('is read in UTC, not in the reader zone', () => {
      process.env.TZ = 'America/New_York'
      const at = Date.UTC(2026, 11, 22, 2, 0) // Dec 22 02:00 UTC; Dec 21 21:00 in New York
      expect(dayIn(at, 'Mars/Olympus')).toBe('2026-12-22')
      expect(nextRows([at], 'Mars/Olympus')).toEqual(nextRows([at], 'UTC'))
      expect(nextRows([at], 'Mars/Olympus')).toEqual([{ at, weekday: 'Tue', day: 'Dec 22', time: '02:00' }])
    })
  })
})

describe('the preview as you type', () => {
  const preview: RecurrencePreview = { rule: 'FREQ=DAILY', rule_kind: 'rrule', sentence: 'Every day', tz: 'Europe/Madrid', next: [1, 2, 3, 4, 5] }
  let states: PreviewState[]
  const last = () => states[states.length - 1]!

  beforeEach(() => {
    vi.useFakeTimers()
    states = []
  })
  afterEach(() => vi.useRealTimers())

  it('asks once the typing pauses, with only the last text', async () => {
    const read = vi.fn().mockResolvedValue(preview)
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('e', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS - 10)
    p.type('every', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS - 10)
    p.type('every day', null)
    expect(read).not.toHaveBeenCalled()
    expect(canSet(last())).toBe(false)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    expect(read).toHaveBeenCalledTimes(1)
    expect(read.mock.calls[0]![0]).toEqual({ text: 'every day' })
    expect(last()).toMatchObject({ text: 'every day', reading: false, preview, problem: null })
    expect(canSet(last())).toBe(true)
  })

  it('sends the zone once one is chosen', async () => {
    const read = vi.fn().mockResolvedValue(preview)
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('every day', 'Asia/Tokyo')
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    expect(read.mock.calls[0]![0]).toEqual({ text: 'every day', tz: 'Asia/Tokyo' })
  })

  it("a rule the server cannot read shows its teaching error, and Set waits for a rule it can", async () => {
    const read = vi.fn().mockRejectedValue(new ApiError(400, 'invalid_input', `could not understand "blursday" in "every blursday". ${EXAMPLES}`))
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('every blursday', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    expect(last().problem?.headline).toBe('Could not understand "blursday" in "every blursday".')
    expect(last().problem?.examples).toHaveLength(3)
    expect(last().preview).toBeNull()
    expect(canSet(last())).toBe(false)
  })

  it('an answer to an older text never replaces a newer one', async () => {
    let answerOld: (p: RecurrencePreview) => void = () => {}
    const read = vi
      .fn()
      .mockImplementationOnce(() => new Promise<RecurrencePreview>((resolve) => (answerOld = resolve)))
      .mockResolvedValueOnce({ ...preview, sentence: 'Every weekday' })
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('every day', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    p.type('every weekday', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    answerOld(preview)
    await vi.advanceTimersByTimeAsync(0)
    expect(last().preview?.sentence).toBe('Every weekday')
  })

  it('an empty field asks nothing and shows nothing', async () => {
    const read = vi.fn().mockResolvedValue(preview)
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('every day', null)
    p.type('  ', null)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    expect(read).not.toHaveBeenCalled()
    expect(last()).toMatchObject({ reading: false, preview: null, problem: null })
  })

  it('Enter does not wait for the pause: it asks at once and answers what the server read', async () => {
    const read = vi.fn().mockResolvedValue(preview)
    const p = createPreviewer(read, (s) => states.push(s))
    p.type('every day', null)
    const settled = await p.now()
    expect(read).toHaveBeenCalledTimes(1)
    expect(canSet(settled)).toBe(true)
    await vi.advanceTimersByTimeAsync(PREVIEW_DEBOUNCE_MS)
    expect(read).toHaveBeenCalledTimes(1)
  })
})
