/** A link in the text itself. A chip's anchor is inside a part that is not editable, and keeps its own behaviour. */
const textLink = (event: MouseEvent) => {
  const a = (event.target as Element).closest('a')
  return a && !a.closest('[contenteditable="false"]') ? a : null
}

/** Shift+click and Alt+click stay the browser's, so that the text of a link can still be selected. */
const followed = (event: MouseEvent) => (event.button === 0 && !event.shiftKey && !event.altKey ? textLink(event) : null)

export const openLink = (href: string) => void window.open(href, '_blank', 'noreferrer noopener')

/**
 * A click on a link opens it instead of editing: `preventDefault` on the press keeps focus and caret where
 * they were, and a phone's keyboard closed. Returning true keeps the editor out of it, so nothing opens twice.
 */
export const linkClicks = (open: (href: string) => void = openLink) => ({
  mousedown: (_view: unknown, event: MouseEvent) => {
    if (!followed(event)) return false
    event.preventDefault()
    return true
  },
  click: (_view: unknown, event: MouseEvent) => {
    const a = followed(event)
    if (!a) return false
    event.preventDefault()
    open(a.href)
    return true
  },
})
