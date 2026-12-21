import { afterEach, describe, expect, it, vi } from 'vitest'
import { api } from './api'

const draft = { values: { free_text: { type: 'free_text' as const, text: 'Because' } } }

function sent() {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ events: [] }), { status: 200 }))
  vi.stubGlobal('fetch', fetch)
  return fetch
}

describe('api.answer', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('asks the server to hold the answer with ?hold=1, the body the same as a direct answer', async () => {
    const fetch = sent()
    await api.answer('r 1', draft, { hold: true })
    const [path, init] = fetch.mock.calls[0]!
    expect(path).toBe('/api/requests/r%201/answer?hold=1')
    expect(JSON.parse(init.body)).toEqual(draft)
  })

  it('without hold, the answer is the direct one, with no query', async () => {
    const fetch = sent()
    await api.answer('r1', draft)
    const [path, init] = fetch.mock.calls[0]!
    expect(path).toBe('/api/requests/r1/answer')
    expect(JSON.parse(init.body)).toEqual(draft)
  })
})

describe('recurrences', () => {
  afterEach(() => vi.unstubAllGlobals())
  const answer = (body: string, status = 200) => vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(body, { status })))

  it('a write that answers only the recurrence still says which events it wrote: none', async () => {
    answer(JSON.stringify({ recurrence: { id: 'rec1' } }), 201)
    expect(await api.createRecurrence('p1', { text: 'every day', title: 'Water the plants' })).toEqual({ recurrence: { id: 'rec1' }, events: [] })
  })

  it('a delete answered with an empty 200 resolves', async () => {
    answer('')
    await expect(api.deleteRecurrence('rec1')).resolves.toBeUndefined()
  })

  it('asks for the upcoming periods of a range of days, of one project when given', async () => {
    const fetch = vi.fn().mockImplementation(async () => new Response(JSON.stringify({ occurrences: [] }), { status: 200 }))
    vi.stubGlobal('fetch', fetch)
    await api.occurrences('2026-12-21', '2027-01-31')
    await api.occurrences('2026-12-21', '2026-12-27', 'p 1')
    expect(fetch.mock.calls.map((c) => c[0])).toEqual([
      '/api/occurrences?from=2026-12-21&to=2027-01-31',
      '/api/occurrences?from=2026-12-21&to=2026-12-27&project=p+1',
    ])
  })
})
