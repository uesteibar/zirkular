/**
 * The slug of the workspace on screen: every link starts with it and every API call names it. Empty while there is none
 * (signed out, or a person in no workspace). A plain variable, so that code outside a component reads it too.
 */
let current = ''
/** How many times the workspace on screen was left. A new slug for it is not leaving it. */
let left = 0
/** Inside `inWorkspace` for a workspace that is not on screen. */
let elsewhere = false

export const currentWorkspace = () => current

export const setCurrentWorkspace = (slug: string) => {
  if (!slug && current) left++
  current = slug
}

/** Ask when a request goes out: the answer says, when it arrives, whether the workspace it was made in was left. */
export function workspaceLeft(): () => boolean {
  const before = left
  const away = elsewhere
  return () => away || left !== before
}

/**
 * Runs `fn` as if `slug` were still on screen. A write that waited (an Undo behind its first write) goes to the workspace
 * it was made in, even when the person has moved on. Only what `fn` does before it first awaits is covered.
 */
export function inWorkspace<T>(slug: string, fn: () => T): T {
  const before = current
  const wasElsewhere = elsewhere
  elsewhere ||= slug !== before
  current = slug
  try {
    return fn()
  } finally {
    current = before
    elsewhere = wasElsewhere
  }
}
