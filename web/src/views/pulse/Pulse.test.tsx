import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router'
import { describe, expect, it, vi } from 'vitest'
import { setCurrentWorkspace } from '../../shell/workspace'
import type { PulseAnswer, PulseMember } from './pulse'
import { PulsePage } from './Pulse'

vi.mock('../../ui/time', async (original) => ({ ...(await original<object>()), useNow: () => 3_000 }))
vi.mock('../../ui/state', async (original) => ({ ...(await original<object>()), usePhone: () => false }))

const line = (text: string) => ({ text, pieces: [{ text }] })

const member = (over: Partial<PulseMember> = {}): PulseMember => ({
  id: 'm1',
  name: 'Lark',
  you: false,
  last_at: null,
  result: line('finished 2 issues'),
  facts: [],
  ...over,
})

const ANSWER: PulseAnswer = {
  since: 0,
  until: 1,
  period: { id: '24h', text: 'last 24 hours' },
  periods: [{ id: '24h', since: 0, text: 'Last 24 hours' }],
  selected: { projects: [], members: [] },
  choices: { projects: [], members: [], all_projects: 2, everyone: 2 },
  headline: {
    text: '',
    pieces: [
      { text: 'In the ' },
      { text: 'last 24 hours', slot: 'period' },
      { text: ', ' },
      { text: 'everyone', slot: 'members' },
      { text: ' finished ' },
      { text: '2 issues', issues: ['WEB-1', 'WEB-2'] },
      { text: ' in ' },
      { text: 'all projects', slot: 'projects' },
      { text: '.' },
    ],
  },
  members: [member()],
  quiet: [],
}

function page(over: Partial<PulseAnswer> = {}) {
  setCurrentWorkspace('acme')
  return renderToStaticMarkup(
    <MemoryRouter>
      <PulsePage answer={{ ...ANSWER, ...over }} />
    </MemoryRouter>,
  )
}

describe('the Pulse', () => {
  it('has a button for each selector, named by what it selects', () => {
    const html = page()
    for (const name of ['Period: last 24 hours', 'Members: everyone', 'Projects: all projects']) {
      expect(html).toMatch(new RegExp(`<button[^>]*aria-label="${name}"`))
    }
  })

  it('opens one issue by its address, also when the replica does not have it, and several in a list', () => {
    const html = page({ members: [member({ facts: [{ kind: 'now', text: '', pieces: [{ text: 'A new footer', issues: ['WEB-9'] }] }] })] })
    expect(html).toMatch(/<a[^>]*href="\/acme\/issue\/WEB-9"[^>]*>A new footer<\/a>/)
    expect(html).toMatch(/<button[^>]*aria-expanded="false"[^>]*>2 issues<\/button>/)
  })

  it('shows what the server wrote as plain text', () => {
    const html = page({ members: [member({ facts: [{ kind: 'slow', text: '', pieces: [{ text: '<img src=x> **bold**' }] }] })] })
    expect(html).toContain('&lt;img src=x&gt; **bold**')
  })

  it('calls the reader You, and starts each fact with a capital', () => {
    const html = page({ members: [member({ you: true, facts: [{ kind: 'activity', ...line('worked mostly on Website') }] })] })
    expect(html).toContain('>You</button>')
    expect(html).toContain('Worked mostly on Website')
  })

  it('says that nothing happened in an empty period', () => {
    expect(page({ members: [] })).toContain('Nobody changed anything here in this period.')
  })
})
