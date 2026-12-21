/** How long answer keys are ignored after focus moved to the next question by itself. */
export const KEY_GUARD_MS = 400

/**
 * A held or doubled key must not answer the question that just took focus.
 * Keys are ignored while held (auto-repeat) and for a moment after focus moves on its own.
 */
export function createKeyGuard() {
  let movedAt = Number.NEGATIVE_INFINITY
  return {
    focusMoved: (now: number) => {
      movedAt = now
    },
    blocked: (now: number, repeating: boolean) => repeating || now - movedAt < KEY_GUARD_MS,
  }
}

/** The one guard of the inbox form. */
export const keyGuard = createKeyGuard()

const TYPING = /^(input|textarea|select)$/i
const DIALOG = '[role="dialog"], [role="alertdialog"]'

type Focused = { tagName: string; isContentEditable: boolean; closest: (selector: string) => unknown } | null

/**
 * Whether a page's plain keys (arrows, letters) must leave a key press alone: it belongs to the text field,
 * the open menu or the dialog that has it.
 */
export function pageKeysBlocked(target: Focused, open: { menuOpen: boolean; dialogOpen: boolean }): boolean {
  if (open.menuOpen || open.dialogOpen) return true
  if (!target) return false
  return TYPING.test(target.tagName) || target.isContentEditable || !!target.closest(DIALOG)
}
