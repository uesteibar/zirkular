import { useEffect } from 'react'
import { create } from 'zustand'
import { api, isUnreachable, type Release } from '../api'
import { keepTrying } from '../retry'
import { useSession } from '../session'
import { remember, stored } from '../ui/state'
import { macReleases } from './appWindow'
import { newsOf, type News, type Source } from './news'

/** The newest release of each that this device has seen. */
const SEEN_KEYS: Record<Source, string> = { server: 'zk-whats-new', mac: 'zk-whats-new-mac' }
/** In place of a version: signed in here before the list came, so all that is in it counts as seen. */
const ALL = 'all'
const SOURCES: Source[] = ['server', 'mac']

type State = {
  releases: Record<Source, Release[]>
  /** Written here so that the card goes at once; the device keeps it. */
  seen: Partial<Record<Source, string>>
  /** What the open panel lists: by then it counts as seen. */
  opened: Pick<News, 'list' | 'earlier'> | null
}

export const useWhatsNew = create<State>(() => ({ releases: { server: [], mac: [] }, seen: {}, opened: null }))

const markOf = ({ seen }: State, source: Source) => seen[source] ?? stored(SEEN_KEYS[source], '')

function seenOf(state: State, source: Source): string | null {
  const mark = markOf(state, source)
  return (mark === ALL ? state.releases[source][0]?.version : mark) || null
}

const newsIn = (state: State) => newsOf(SOURCES.map((source) => ({ source, releases: state.releases[source], seen: seenOf(state, source) })))

export const useCard = () => newsIn(useWhatsNew()).card

function mark(source: Source, version: string) {
  remember(SEEN_KEYS[source], version)
  useWhatsNew.setState(({ seen }) => ({ seen: { ...seen, [source]: version } }))
}

/** Dismisses the card: all that is there now counts as seen. */
export function markAllSeen() {
  const { releases } = useWhatsNew.getState()
  for (const source of SOURCES) if (releases[source][0]) mark(source, releases[source][0].version)
}

/** For a menu: whether there is a list to open. */
export const hasReleases = () => SOURCES.some((source) => useWhatsNew.getState().releases[source].length)

export function openWhatsNew() {
  const { list, earlier } = newsIn(useWhatsNew.getState())
  markAllSeen()
  useWhatsNew.setState({ opened: { list, earlier } })
}
export const closeWhatsNew = () => useWhatsNew.setState({ opened: null })

/** Someone signed in here: nothing before that is news to them. A page that loads with a session comes from `loading`. */
useSession.subscribe(({ status }, before) => {
  if (status !== 'signed-in' || before.status !== 'signed-out') return
  mark('server', ALL)
  const app = macReleases()[0]
  if (app) mark('mac', app.version)
})

/** True when the server answered, whatever it said. */
async function ask(): Promise<boolean> {
  try {
    const { releases } = await api.changelog()
    useWhatsNew.setState({ releases: { server: releases, mac: macReleases() } })
  } catch (e) {
    return !isUnreachable(e)
  }
  const state = useWhatsNew.getState()
  const newest = state.releases.server[0]
  // From here on the mark is a version, so that the next release is news.
  if (newest && markOf(state, 'server') === ALL) mark('server', newest.version)
  return true
}

/** Asks on load. The list is part of the running build: a page left open learns of a newer one when it loads again. */
export function useAskForReleases() {
  useEffect(() => {
    let gone = false
    let stop = () => {}
    void ask().then((answered) => {
      if (!answered && !gone) stop = keepTrying(ask)
    })
    return () => {
      gone = true
      stop()
    }
  }, [])
}
