/**
 * The keys that changed in a move made here. A write typed under an old key goes to the key the issue has now:
 * the server takes the old one no more.
 */
const came = new Map<string, string>()

const named = (workspace: string, key: string) => `${workspace}/${key}`

export function keyMoved(workspace: string, from: string, to: string) {
  // An undo brings a key back: it names itself again.
  came.delete(named(workspace, to))
  came.set(named(workspace, from), to)
}

export function keyNow(workspace: string, key: string): string {
  let now = key
  for (let next = came.get(named(workspace, now)); next; next = came.get(named(workspace, now))) now = next
  return now
}
