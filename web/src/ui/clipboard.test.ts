import { afterEach, describe, expect, it, vi } from 'vitest'
import { copyPageLink } from './clipboard'
import { useToast } from './toast'

const PAGE = 'https://zirkular.example/acme/issues/ZIR-1'

function stubClipboard(writeText: (text: string) => Promise<void>) {
  vi.stubGlobal('window', { location: { href: PAGE } })
  vi.stubGlobal('navigator', { clipboard: { writeText } })
}

describe('copy page link', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('copies the address of the page on screen and says so', async () => {
    const writeText = vi.fn(async () => {})
    stubClipboard(writeText)

    await copyPageLink()

    expect(writeText).toHaveBeenCalledWith(PAGE)
    expect(useToast.getState().toast).toMatchObject({ message: 'Link copied', icon: 'link' })
  })

  it('says so when the clipboard refuses', async () => {
    stubClipboard(async () => {
      throw new Error('permission denied')
    })

    await copyPageLink()

    expect(useToast.getState().toast).toMatchObject({ message: 'Copy failed', icon: 'x' })
  })
})
