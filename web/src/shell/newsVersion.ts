import { remember, stored } from '../ui/state'

/**
 * ZIR-188 is reviewed with two ways to say that another workspace has news: a count on the switcher (`count`), or a line
 * over the Inbox and Decisions with a dot on the switcher (`line`). `?ws-indicator=` picks one and the browser keeps it.
 * The one not chosen goes before the merge, and this file with it.
 */
const VERSIONS = ['count', 'line'] as const
export type NewsVersion = (typeof VERSIONS)[number]

const PARAM = 'ws-indicator'
const VERSION_KEY = 'zk-ws-indicator'

const versionOf = (text: string | null) => VERSIONS.find((v) => v === text)

export const chosenVersion = (search: string, before: string): NewsVersion =>
  versionOf(new URLSearchParams(search).get(PARAM)) ?? versionOf(before) ?? VERSIONS[0]

let version: NewsVersion | undefined

/** Read once: the address loses its query with the first move. */
export function newsVersion(): NewsVersion {
  if (!version) {
    version = chosenVersion(window.location.search, stored(VERSION_KEY, ''))
    remember(VERSION_KEY, version)
  }
  return version
}
