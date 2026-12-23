type Chord = Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'shiftKey' | 'altKey'>

/** Cmd+Shift+C or Ctrl+Shift+C: copy the link of the page on screen. Cmd+C stays the native copy. */
export function isCopyLinkChord(e: Chord): boolean {
  return (e.metaKey || e.ctrlKey) && e.shiftKey && !e.altKey && e.key.toLowerCase() === 'c'
}
