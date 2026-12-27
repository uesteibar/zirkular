import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useSession } from '../session'
import { useReplica } from '../replica/store'
import { pictureFor, PICTURE_WAIT_MS } from './desktopPicture'
import { drawMember } from './picture'

vi.mock('./picture', () => ({ drawMember: vi.fn() }))
const drawn = vi.mocked(drawMember)
const bo = { id: 'm_bo' }
const show = (actorId?: string) => ({ workspace: 'acme', newest: { actor_id: actorId } })
const MAC = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15'
const LINUX = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15'

beforeEach(() => {
  drawn.mockReset().mockResolvedValue('data:drawn')
  useReplica.setState({ base: { members: { m_bo: bo } } } as never)
  useSession.setState({ member: { id: 'm_me' } } as never)
  vi.stubGlobal('navigator', { userAgent: LINUX })
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('the picture the desktop app is handed', () => {
  it.each([
    ['with the icon on it on Linux', LINUX, true],
    ['clean on macOS, which shows the icon itself', MAC, false],
  ])('is the author of the newest item, %s', async (_name, userAgent, marked) => {
    vi.stubGlobal('navigator', { userAgent })
    expect(await pictureFor(show('m_bo'))).toBe('data:drawn')
    expect(drawn).toHaveBeenCalledWith(bo, marked)
  })

  it.each([
    ['with the mark on it on Linux', LINUX, '/icons/clock-mark.png'],
    ['clean on macOS', MAC, '/icons/clock.png'],
  ])('is the clock for a reminder, %s', async (_name, userAgent, path) => {
    vi.stubGlobal('navigator', { userAgent })
    const fetch = vi.fn(async () => new Response('PNG'))
    vi.stubGlobal('fetch', fetch)
    expect(await pictureFor({ workspace: 'acme', newest: { kind: 'due', actor_id: '' } })).toBe(`data:image/png;base64,${btoa('PNG')}`)
    expect(fetch).toHaveBeenCalledWith(path)
    expect(drawn).not.toHaveBeenCalled()
  })

  it('is none when the server does not serve the clock', async () => {
    vi.stubGlobal('fetch', async () => new Response('not found', { status: 404 }))
    expect(await pictureFor({ workspace: 'acme', newest: { kind: 'due' } })).toBeUndefined()
  })

  it.each([
    ['nobody this page knows', show('m_who')],
    ['a server that names no id', show()],
    ['a message with no newest item', { workspace: 'acme' }],
  ])('is none for %s', async (_name, message) => {
    expect(await pictureFor(message as never)).toBeUndefined()
    expect(drawn).not.toHaveBeenCalled()
  })

  it('is none when it cannot be drawn', async () => {
    drawn.mockRejectedValue(new Error('no canvas'))
    expect(await pictureFor(show('m_bo'))).toBeUndefined()
  })

  it('is none when drawing takes too long', async () => {
    vi.useFakeTimers()
    drawn.mockReturnValue(new Promise(() => {}))
    const picture = pictureFor(show('m_bo'))
    await vi.advanceTimersByTimeAsync(PICTURE_WAIT_MS)
    expect(await picture).toBeUndefined()
  })
})
