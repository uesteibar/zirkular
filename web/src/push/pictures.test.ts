import { describe, expect, it, vi } from 'vitest'
import { clearCache, savePictures, wipes } from '../replica/idb'
import type { Member } from '../replica/types'
import { picturesOf, type Pictures } from './pictures'

const member = (id: string, over: Partial<Member> = {}): Member => ({
  id, kind: 'human', name: id, short: id, avatar: 'AA', email: null, role: null, created_at: 0, revoked_at: null, ...over,
})
const draw = () => vi.fn(async (m: Member) => `data:${m.id}/${m.avatar}/${m.avatar_image ?? ''}`)
const BUILD = 'b1'

async function made(members: Member[], before?: Pictures, build = BUILD, how = draw()) {
  const after = await picturesOf(members, before, build, how, 5)
  return { after, drawn: how.mock.calls.map(([m]) => m.id) }
}

describe('the pictures kept for the service worker', () => {
  const two = [member('m_a'), member('m_b')]

  it('draws everyone the first time, and nothing when nothing changed', async () => {
    const first = await made(two)
    expect(first.drawn).toEqual(['m_a', 'm_b'])
    expect(await made(two, first.after!)).toEqual({ after: null, drawn: [] })
    expect(await made([member('m_a', { name: 'Renamed' }), two[1]!], first.after!)).toEqual({ after: null, drawn: [] })
  })

  it.each([
    ['kind', { kind: 'agent' as const }],
    ['initials or glyph', { avatar: 'BB' }],
    ['picture', { avatar_image: 'data:new' }],
  ])('draws again only who changed their %s', async (_what, change) => {
    const first = await made(two)
    expect((await made([member('m_a', change), two[1]!], first.after!)).drawn).toEqual(['m_a'])
  })

  it('draws everyone again for another web build: the icon may be new', async () => {
    const first = await made(two)
    expect((await made(two, first.after!, 'b2')).drawn).toEqual(['m_a', 'm_b'])
  })

  it('keeps no picture of who cannot be drawn, not even the old one, and tries them again', async () => {
    const first = await made(two)
    const failing = vi.fn(async (m: Member) => {
      if (m.id === 'm_a') throw new Error('no canvas')
      return 'data:x'
    })
    const changed = [member('m_a', { avatar: 'BB' }), two[1]!]
    const second = await made(changed, first.after!, BUILD, failing)
    expect(Object.keys(second.after!.members)).toEqual(['m_b'])
    expect((await made(changed, second.after!)).drawn).toEqual(['m_a'])
  })

  it('forgets who is no longer there', async () => {
    const first = await made(two)
    const second = await made([two[0]!], first.after!)
    expect(Object.keys(second.after!.members)).toEqual(['m_a'])
    expect(second.drawn).toEqual([])
  })
})

describe('a sign-out while pictures are being drawn', () => {
  it('leaves nothing to be written after it', async () => {
    const opened = vi.fn(() => {
      const request: Record<string, any> = {}
      queueMicrotask(() => request.onerror())
      return request
    })
    vi.stubGlobal('indexedDB', { open: opened })
    const since = wipes()
    await clearCache()
    opened.mockClear()
    await savePictures('w1', { build: BUILD, members: {} }, since)
    expect(opened).not.toHaveBeenCalled()
    vi.unstubAllGlobals()
  })
})
