/** Signs that joined the words to the rest, and join nothing once the words are gone. */
const HANGING = '\\s,;:–—\\-'
const HANGING_END = new RegExp(`[${HANGING}]+$`)
const HANGING_START = new RegExp(`^[${HANGING}.!?…]+`)
const OPENS_WITH_SIGN = /^\s*[,;:.!?…–—-]/
const BRACKETS = ['()', '[]', '{}']
const SAYS_SOMETHING = /[\p{L}\p{N}]/u

/** The title as it is sent, without the words that set the due date. A title that is only those words stays as typed. */
export function titleWithout(title: string, words: { from: number; to: number }): string {
  let before = title.slice(0, words.from)
  let after = title.slice(words.to)
  if (BRACKETS.includes(before.slice(-1) + after.slice(0, 1))) {
    before = before.slice(0, -1)
    after = after.slice(1)
  }
  if (!after.trim() || OPENS_WITH_SIGN.test(after)) before = before.replace(HANGING_END, '')
  before = before.trimEnd()
  if (!before.trim()) after = after.replace(HANGING_START, '')
  const left = (before + (before && /^\s/.test(after) ? ' ' : '') + after.trimStart()).replace(HANGING_END, '').trim()
  return SAYS_SOMETHING.test(left) ? left : title.trim()
}
