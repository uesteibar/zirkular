/** What a device has not seen of the releases. The Android app keeps the same rules: android/parity/whats-new.json. */
import type { Release } from '../api'

/** `mac`: the Mac app, whose releases have versions of their own. */
export type Source = 'server' | 'mac'
export type Item = { source: Source; release: Release }
/** One platform's releases, newest first, and the newest one this device has seen: null when it never kept one. */
export type Track = { source: Source; releases: Release[]; seen: string | null }

type Card = { item: Item; title: string; text: string }
export type News = {
  card: Card | null
  /** What opens: all that is new, or the newest when nothing is. */
  list: Item[]
  earlier: Item[]
}

function isNewer(version: string, than: string): boolean {
  const [a, b] = [version, than].map((v) => v.split('.').map(Number))
  const at = a!.findIndex((n, i) => n !== b![i])
  return at >= 0 && a![at]! > b![at]!
}

const newest = ({ releases }: Track) => releases.slice(0, 1)
const unseen = (track: Track) => (track.seen === null ? newest(track) : track.releases.filter((r) => isNewer(r.version, track.seen!)))

const items = (tracks: Track[], pick: (track: Track) => Release[]): Item[] => tracks.flatMap((track) => pick(track).map((release) => ({ source: track.source, release })))

/** The newest release that changed something names the card; one with only fixes raises none. */
function cardOf(fresh: Item[]): Card | null {
  const item = fresh.find((i) => i.release.changes.length)
  if (!item) return null
  const { title, text } = item.release.changes[0]!
  const more = fresh.reduce((n, i) => n + i.release.changes.length, -1)
  return { item, title, text: more ? `and ${more} more change${more === 1 ? '' : 's'}` : text }
}

export function newsOf(tracks: Track[]): News {
  const fresh = items(tracks, unseen)
  const list = fresh.length ? fresh : items(tracks, newest)
  const listed = new Set(list.map((i) => i.release))
  return { card: cardOf(fresh), list, earlier: items(tracks, (t) => t.releases.filter((r) => !listed.has(r))) }
}
