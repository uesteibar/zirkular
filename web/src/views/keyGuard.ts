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
