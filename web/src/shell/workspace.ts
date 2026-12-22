/**
 * The slug of the workspace on screen: every link starts with it and every API call names it. Empty while there is none
 * (signed out, or a person in no workspace). A plain variable, so that code outside a component reads it too.
 */
let current = ''

export const currentWorkspace = () => current

export const setCurrentWorkspace = (slug: string) => {
  current = slug
}

/**
 * Runs `fn` as if `slug` were still on screen. A write that waited (an Undo behind its first write) goes to the workspace
 * it was made in, even when the person has moved on. Only what `fn` does before it first awaits is covered.
 */
export function inWorkspace<T>(slug: string, fn: () => T): T {
  const before = current
  current = slug
  try {
    return fn()
  } finally {
    current = before
  }
}
