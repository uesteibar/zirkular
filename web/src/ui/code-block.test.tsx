// @vitest-environment jsdom
import { act } from 'react'
import { createRoot } from 'react-dom/client'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Rich } from './rich'
import { resetToasts, useToast } from './toast'

vi.mock('../replica/store', () => ({ useReplica: () => undefined }))

const writeText = vi.fn<(text: string) => Promise<void>>()

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true)
  vi.stubGlobal('navigator', { clipboard: { writeText } })
  writeText.mockReset().mockResolvedValue()
  resetToasts()
})
afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

/** The page with `text` on it, inside something that reacts to a press of its own, as a description does. */
function show(text: string) {
  const outer = vi.fn()
  const host = document.body.appendChild(document.createElement('div'))
  act(() =>
    createRoot(host).render(
      <div onClick={outer}>
        <Rich text={text} />
      </div>,
    ),
  )
  return { host, outer }
}

const press = (host: HTMLElement) => act(async () => host.querySelector<HTMLButtonElement>('button[aria-label="Copy code"]')!.click())
const said = () => useToast.getState().toasts.map((t) => t.message)

describe('the copy button of a code block', () => {
  it('copies the code alone: no language, no closing line break', async () => {
    const { host } = show('```ts\nconst a = 1\n\nconst b = 2\n```')
    await press(host)
    expect(writeText).toHaveBeenCalledExactlyOnceWith('const a = 1\n\nconst b = 2')
    expect(said()).toEqual(['Code copied'])
  })

  it('says when the browser does not allow the copy', async () => {
    writeText.mockRejectedValue(new Error('denied'))
    const { host } = show('```\nx\n```')
    await press(host)
    expect(said()).toEqual(['Copy failed'])
  })

  it('is not there on a block with nothing to copy', () => {
    const { host } = show('```\n\n```')
    expect(host.querySelector('.md-code')).not.toBeNull()
    expect(host.querySelector('button')).toBeNull()
  })

  it('does not press what is around the block', async () => {
    const { host, outer } = show('```\nx\n```')
    await press(host)
    expect(outer).not.toHaveBeenCalled()
  })
})
