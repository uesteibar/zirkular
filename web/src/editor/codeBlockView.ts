import type { NodeViewRenderer } from '@tiptap/core'
import { copyCode } from '../ui/clipboard'
import { CODE_BLOCK_CLASS, COPY_CODE_CLASS, COPY_CODE_LABEL } from '../ui/codeBlockNames'
import { ICONS } from '../ui/icon-paths'

/** The `Icon` of `ui/icons.tsx`, for a button that React does not draw. */
const COPY_ICON = `<svg class="i sm" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${ICONS.copy}</svg>`

/**
 * A code block with its copy button. The button is no part of the document: the editor sees only what is in `code`,
 * and every event on the button is the button's alone. The language label is the node decoration on `dom`.
 */
export const codeBlockView: NodeViewRenderer = ({ node }) => {
  let current = node
  const dom = document.createElement('div')
  dom.className = CODE_BLOCK_CLASS
  const contentDOM = dom.appendChild(document.createElement('pre')).appendChild(document.createElement('code'))
  const button = dom.appendChild(document.createElement('button'))
  button.type = 'button'
  button.className = COPY_CODE_CLASS
  button.contentEditable = 'false'
  button.setAttribute('aria-label', COPY_CODE_LABEL)
  button.innerHTML = COPY_ICON
  // The press keeps the focus and the caret where they are.
  button.addEventListener('mousedown', (e) => e.preventDefault())
  button.addEventListener('click', (e) => {
    e.stopPropagation()
    void copyCode(current.textContent)
  })
  // As on Android: a block with nothing in it has nothing to copy.
  const offer = () => (button.hidden = !current.textContent.trim())
  offer()
  return {
    dom,
    contentDOM,
    stopEvent: (event) => button.contains(event.target as Node),
    ignoreMutation: (mutation) => mutation.type !== 'selection' && !contentDOM.contains(mutation.target),
    update: (next) => {
      if (next.type !== current.type) return false
      current = next
      offer()
      return true
    },
  }
}
