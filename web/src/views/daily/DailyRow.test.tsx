import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { applyEvents } from '../../replica/reducer'
import { useReplica } from '../../replica/store'
import { EMPTY_REPLICA, type LogEvent } from '../../replica/types'
import { DailyRow } from './DailyRow'

// No window here: a still clock stands in.
vi.mock('../../ui/time', async (original) => ({ ...(await original<object>()), useNow: () => 3_000 }))

const created = (number: number, more: Record<string, unknown> = {}): LogEvent => ({
  seq: number,
  at: 1_000,
  actor: 'u1',
  kind: 'issue.created',
  issue_key: `ZIR-${number}`,
  payload: { project_id: 'p1', number, epic_id: null, title: 'Wanikani', description: '', status: 'todo', assignee_id: null, labels: [], rank: 'V', ...more },
})

/** The row's markup. A static render reads the store's initial state, so the replica goes there. */
function row(more: Record<string, unknown> = {}) {
  const view = applyEvents(EMPTY_REPLICA, [created(1, more)])
  Object.assign(useReplica.getInitialState(), { view })
  return renderToStaticMarkup(
    <MemoryRouter>
      <DailyRow issue={view.issues['ZIR-1']!} today="2026-12-22" leaving={null} onToggle={() => {}} onGone={() => {}} hideProject />
    </MemoryRouter>,
  )
}

describe('a Daily row', () => {
  it('marks a copy a recurrence made with the repeat icon after its title', () => {
    const html = row({ recurrence_id: 'rec1', occurrence_at: 1_000 })
    expect(html).toMatch(/<span class="r-title"><span class="r-text">Wanikani<\/span><svg class="i d-rep"/)
    expect(html).toContain('aria-label="Wanikani. Recurring"')
  })

  it('leaves any other issue unmarked', () => {
    const html = row()
    expect(html).not.toContain('d-rep')
    expect(html).toContain('aria-label="Wanikani"')
  })
})
