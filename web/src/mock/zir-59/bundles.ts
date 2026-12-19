import type { AgentRequest } from '../../replica/types'
import type { ActivityItem } from '../../views/activity'
import { bundlesOf } from '../../views/requestGroups'

/** Several requests shown as one card, at the place of the first one asked. */
export type BundleItem = { kind: 'bundle'; ev: Extract<ActivityItem, { kind: 'request' }>['ev']; requestIds: string[] }

export type BundledItem = ActivityItem | BundleItem

/**
 * The activity with the requests of each bundle folded into one item at the first one's place.
 * Requests that are alone, withdrawn, or not known stay as the plain items they were.
 */
export function foldBundles(items: ActivityItem[], requests: Record<string, AgentRequest>): BundledItem[] {
  const asked = items.flatMap((i) => (i.kind === 'request' && requests[i.requestId] ? [requests[i.requestId]!] : []))
  const bundleOf = new Map<string, AgentRequest[]>()
  for (const b of bundlesOf(asked)) for (const r of b) bundleOf.set(r.id, b)
  return items.flatMap((item): BundledItem[] => {
    if (item.kind !== 'request') return [item]
    const bundle = bundleOf.get(item.requestId)
    if (!bundle) return [item]
    // Only the first of a bundle makes the card; the rest are in it.
    return bundle[0]!.id === item.requestId ? [{ kind: 'bundle', ev: item.ev, requestIds: bundle.map((r) => r.id) }] : []
  })
}
