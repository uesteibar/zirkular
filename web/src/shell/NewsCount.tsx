import { useElsewhere } from './waiting'

/** How much waits in the other workspaces, on the switcher. */
export function NewsCount() {
  const n = useElsewhere().reduce((sum, x) => sum + x.count, 0)
  if (!n) return null
  return (
    <span className="count ws-n" title="New in other workspaces" aria-label={`${n} new in other workspaces`}>
      {n}
    </span>
  )
}
