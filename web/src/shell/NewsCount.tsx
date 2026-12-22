import { newsVersion } from './newsVersion'
import { useElsewhere } from './waiting'

/** Version `count`: how much waits in the other workspaces, on the switcher. */
export function NewsCount() {
  const n = useElsewhere().reduce((sum, x) => sum + x.count, 0)
  if (newsVersion() !== 'count' || !n) return null
  return (
    <span className="count ws-n" title="New in other workspaces" aria-label={`${n} new in other workspaces`}>
      {n}
    </span>
  )
}
