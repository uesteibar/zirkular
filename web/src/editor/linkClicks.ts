/** A link in the text itself. A chip's anchor is inside a part that is not editable, and keeps its own behaviour. */
const textLink = (event: MouseEvent) => {
  const a = (event.target as Element).closest('a')
  return a && !a.closest('[contenteditable="false"]') ? a : null
}

/** Shift+click and Alt+click stay the browser's, so that the text of a link can still be selected. */
const followed = (event: MouseEvent) => (event.button === 0 && !event.shiftKey && !event.altKey ? textLink(event) : null)

/** A press that travels further than this is a drag, not a click. */
const DRAG_PX = 4

export const openLink = (href: string) => void window.open(href, '_blank', 'noreferrer noopener')

/**
 * A click on a link opens it instead of editing: `preventDefault` on the press keeps focus and caret where
 * they were, and a phone's keyboard closed. Returning true keeps the editor out of it, so nothing opens twice.
 */
export const linkClicks = (open: (href: string) => void = openLink) => {
  let pressed = { x: 0, y: 0 }
  return {
    mousedown: (_view: unknown, event: MouseEvent) => {
      if (!followed(event)) return false
      event.preventDefault()
      pressed = { x: event.clientX, y: event.clientY }
      return true
    },
    click: (_view: unknown, event: MouseEvent) => {
      const a = followed(event)
      if (!a) return false
      event.preventDefault()
      if (Math.hypot(event.clientX - pressed.x, event.clientY - pressed.y) <= DRAG_PX) open(a.href)
      return true
    },
  }
}
