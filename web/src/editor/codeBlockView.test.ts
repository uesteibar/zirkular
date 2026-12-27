// @vitest-environment jsdom
import { Editor } from '@tiptap/core'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { resetToasts, useToast } from '../ui/toast'
import { descriptionExtensions } from './extensions'
import { readMarkdown } from './readMarkdown'
import { writeMarkdown } from './writeMarkdown'

const writeText = vi.fn<(text: string) => Promise<void>>()
const open: Editor[] = []

beforeEach(() => {
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
  writeText.mockReset().mockResolvedValue()
  resetToasts()
})
afterEach(() => {
  open.splice(0).forEach((editor) => editor.destroy())
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

function edit(markdown: string) {
  const outer = vi.fn()
  const element = document.body.appendChild(document.createElement('div'))
  element.addEventListener('click', outer)
  const editor = new Editor({ element, extensions: descriptionExtensions(), content: readMarkdown(markdown) })
  open.push(editor)
  const button = () => element.querySelector<HTMLButtonElement>('button[aria-label="Copy code"]')!
  return { editor, element, outer, button }
}

const MD = '```ts\nlet a = 1\n```\n\nAfter.'

describe('the copy button of a code block in the editor', () => {
  it('copies the code as it is in the editor now, without the closing line break', async () => {
    const { editor, button } = edit(MD)
    editor.commands.insertContentAt(10, '\nlet b = 2\n')
    button().click()
    await vi.waitFor(() => expect(useToast.getState().toasts.map((t) => t.message)).toEqual(['Code copied']))
    expect(writeText).toHaveBeenCalledExactlyOnceWith('let a = 1\nlet b = 2')
  })

  it('is hidden while the block has nothing to copy', () => {
    const { editor, button } = edit('```\n```\n\nAfter.')
    expect(button().hidden).toBe(true)
    editor.commands.insertContentAt(1, 'x')
    expect(button().hidden).toBe(false)
  })

  it('is no part of the document or of its Markdown', () => {
    const { editor, element } = edit(MD)
    expect(writeMarkdown(editor.getJSON())).toBe(MD)
    expect(editor.getText()).toBe('let a = 1\n\nAfter.')
    expect(element.querySelector('button')!.contentEditable).toBe('false')
  })

  it('takes its press for itself: the caret, the focus and what is around stay as they were', () => {
    const { editor, outer, button } = edit(MD)
    const before = editor.state.selection.toJSON()
    const down = new MouseEvent('mousedown', { bubbles: true, cancelable: true })
    button().dispatchEvent(down)
    button().click()
    expect(down.defaultPrevented).toBe(true)
    expect(outer).not.toHaveBeenCalled()
    expect(editor.state.selection.toJSON()).toEqual(before)
  })

  it('keeps the language label on the block, and typing goes into the code', () => {
    const { editor, element } = edit(MD)
    expect(element.querySelector('.md-code')!.getAttribute('data-language')).toBe('ts')
    editor.commands.insertContentAt(10, '0')
    expect(element.querySelector('.md-code code')!.textContent).toBe('let a = 10')
    expect(element.querySelector('.md-code')!.querySelectorAll('button')).toHaveLength(1)
  })
})
