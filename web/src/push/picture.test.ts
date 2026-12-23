import { describe, expect, it } from 'vitest'
import type { Member } from '../replica/types'
import { drawMember, type Surface } from './picture'

const MARK = '/icons/icon-192.png'
const member = (over: Partial<Member> = {}): Member => ({
  id: 'm_1', kind: 'human', name: 'Tebs', short: 'Tebs', avatar: 'TE', email: null, role: null, created_at: 0, revoked_at: null, ...over,
})

/** A surface that loads everything but `broken`, and notes what was painted: images by their address, text as written. */
function surface(broken: string[] = []) {
  const painted: string[] = []
  const context = new Proxy({} as Record<string, unknown>, {
    get: (target, name: string) => {
      if (name in target) return target[name]
      if (name === 'drawImage') return (image: { src: string }) => void painted.push(image.src)
      if (name === 'fillText') return (text: string) => void painted.push(text)
      return () => {}
    },
  })
  const made: Surface = {
    canvas: () => ({ width: 0, height: 0, getContext: () => context, toDataURL: () => 'data:image/png;base64,AA==' }) as never,
    load: async (src) => {
      if (broken.includes(src)) throw new Error('does not decode')
      return { src, width: 10, height: 10 } as never
    },
  }
  return { made, painted }
}

describe('the picture of a member', () => {
  it.each([
    ['a person with no picture', member(), 'TE'],
    ['a person whose picture does not decode', member({ avatar_image: 'data:image/png;base64,bad' }), 'TE'],
  ])('is the initials for %s', async (_name, who, initials) => {
    const s = surface(['data:image/png;base64,bad'])
    await drawMember(who, false, s.made)
    expect(s.painted).toEqual([initials])
  })

  it('is the glyph for an agent whose picture does not decode', async () => {
    const s = surface(['data:image/png;base64,bad'])
    await drawMember(member({ kind: 'agent', avatar: 'orbit', avatar_image: 'data:image/png;base64,bad' }), false, s.made)
    expect(s.painted).toHaveLength(1)
    expect(s.painted[0]).toMatch(/^data:image\/svg\+xml/)
  })

  it('is their own picture, with the Zirkular icon over it only when marked', async () => {
    const who = member({ avatar_image: 'data:image/png;base64,ok' })
    const clean = surface()
    await drawMember(who, false, clean.made)
    const marked = surface()
    await drawMember(who, true, marked.made)
    expect(clean.painted).toEqual(['data:image/png;base64,ok'])
    expect(marked.painted).toEqual(['data:image/png;base64,ok', MARK])
  })

  it('is not made at all when the icon it must carry does not load', async () => {
    await expect(drawMember(member(), true, surface([MARK]).made)).rejects.toThrow()
  })
})
