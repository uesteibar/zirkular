import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { describe, expect, it } from 'vitest'
import type { Member } from '../../api'
import type { Recurrence } from '../../replica/types'
import { RecurringRow } from './RecurringList'
import type { RecurringState } from './state'

const rec: Recurrence = {
  id: 'rec1',
  project_id: 'p1',
  text: 'every weekday at 9',
  rule: 'FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR;BYHOUR=9',
  rule_kind: 'rrule',
  sentence: 'Every weekday at 09:00',
  tz: 'Europe/Madrid',
  starts_at: 1_000,
  template: { title: 'Daily report', description: '', labels: [], assignee_id: 'u1', epic_id: null, complexity: null },
  paused: false,
  maker_id: 'u1',
  created_at: 1_000,
  updated_at: 1_000,
}
const ana = { id: 'u1', kind: 'human', name: 'Ana Ruiz', short: 'Ana', avatar: 'AR' } as Member

const render = (r: Recurrence, state: RecurringState | null) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <RecurringRow rec={r} state={state} assignee={ana} />
    </MemoryRouter>,
  )
const text = (html: string) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim()

describe('a row of the Recurring list', () => {
  it('reads as title, rule, what comes next and who gets each copy, and opens the recurring issue', () => {
    const html = render(rec, { kind: 'next', text: 'Next Tue 22 Dec' })
    expect(text(html)).toBe('Daily report Every weekday at 09:00 Next Tue 22 Dec AR')
    expect(html).toContain('href="/project/p1/recurring/rec1"')
    expect(html).toContain('title="Ana Ruiz"')
  })

  it('says how many periods wait while a copy is open, and that it is paused', () => {
    expect(text(render(rec, { kind: 'queued', text: '2 queued' }))).toContain('2 queued')
    const paused = render({ ...rec, paused: true }, { kind: 'paused', text: 'Paused' })
    expect(text(paused)).toContain('Paused')
    expect(paused).toContain('rec-row paused')
  })
})
