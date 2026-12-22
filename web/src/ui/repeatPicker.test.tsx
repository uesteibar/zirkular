import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { NO_PREVIEW, readTeaching, type PreviewState } from './repeat'
import { RepeatForm, type Extra } from './RepeatPicker'

const TODAY = new Date(2026, 11, 21, 10)
const DAY = 24 * 60 * 60_000
const FIRST = Date.UTC(2026, 11, 22, 8)
const read = (text: string): PreviewState => ({
  ...NO_PREVIEW,
  text,
  preview: { rule: 'FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9', rule_kind: 'rrule', sentence: 'Every weekday at 09:00', tz: 'Europe/Madrid', next: [FIRST, FIRST + DAY] },
})
const render = (state: PreviewState, extras: Extra[] = []) =>
  renderToStaticMarkup(
    <RepeatForm state={state} today={TODAY} sheet={false} extras={extras} onText={() => {}} onFill={() => {}} onZones={() => {}} onSet={() => {}} onCancel={() => {}} />,
  )
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/\s+/g, ' ')
const setButton = (html: string) => html.match(/<button[^>]*>Set /)![0]

describe('the Repeat form', () => {
  it('offers the presets for today while the field is empty, and Set waits', () => {
    const html = render({ ...NO_PREVIEW })
    expect(text(html)).toContain('Every weekday')
    expect(text(html)).toContain('Every month on the 21st')
    expect(setButton(html)).toContain('disabled')
  })

  it('shows what the server read: the sentence, its zone, the form and the next days, and Set is ready', () => {
    const html = render(read('every weekday at 9'))
    const shown = text(html)
    expect(shown).toContain('Every weekday at 09:00')
    expect(shown).toContain('Europe/Madrid')
    expect(shown).toContain('Read as English')
    expect(shown).toContain('Tue Dec 22 09:00')
    expect(shown).toContain('Wed Dec 23 09:00')
    expect(setButton(html)).not.toContain('disabled')
  })

  it('shows a teaching error with each example as a row to pick, and Set stays off', () => {
    const problem = readTeaching(
      'could not understand "blursday" in "every blursday". Write it in English, such as "every weekday at 9"; as cron, such as "0 9 * * 1-5"; or as an RRULE, such as "FREQ=WEEKLY;BYDAY=MO;BYHOUR=9".',
    )
    const html = render({ ...NO_PREVIEW, text: 'every blursday', problem })
    expect(html).toContain('role="alert"')
    expect(text(html)).toContain('Could not understand "blursday" in "every blursday"')
    const rows = [...html.matchAll(/<button[^>]*class="mi rep-row"[^>]*>(.*?)<\/button>/g)].map((m) => text(m[1]).trim())
    expect(rows).toEqual(['every weekday at 9 English', '0 9 * * 1-5 cron', 'FREQ=WEEKLY;BYDAY=MO;BYHOUR=9 RRULE'])
    expect(setButton(html)).toContain('disabled')
  })

  it("names a zone this browser does not know as the rule's own, and reads its next days in UTC", () => {
    const state: PreviewState = {
      ...NO_PREVIEW,
      text: 'every day at 2',
      preview: { rule: 'FREQ=DAILY;BYHOUR=2', rule_kind: 'rrule', sentence: 'Every day at 02:00', tz: 'Mars/Olympus', next: [Date.UTC(2026, 11, 22, 2, 0)] },
    }
    const shown = text(render(state))
    expect(shown).toContain('Mars/Olympus')
    expect(shown).toContain('Tue Dec 22 02:00')
  })

  it('lists what else the opener offers, such as removing the rule', () => {
    const html = render(read('every weekday at 9'), [{ icon: 'x', label: 'Remove repeat', run: () => {} }])
    expect(text(html)).toContain('Remove repeat')
  })
})
