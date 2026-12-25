/**
 * "Offline", small, while the stream of the log stays down. Android has a banner for it; here
 * nothing moves when it comes or goes: it takes room that is free in the bar, or at 390 in the
 * header of the page. The Pulse says it itself, with as of when.
 */
import { useLocation } from 'react-router'
import { create } from 'zustand'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { Icon } from '../ui/icons'
import { isAt, ROUTE } from './routes'

/** A drop shorter than this is not worth a word: a normal load, a restart of the stream. */
export const OFFLINE_GRACE_MS = 2_500

const useOffline = create(() => false)
let timer: ReturnType<typeof setTimeout> | undefined

function reset() {
  clearTimeout(timer)
  timer = undefined
  useOffline.setState(false, true)
}

useReplica.subscribe(({ live, phase }) => {
  if (live) return reset()
  // While a workspace opens there is no stream yet: whatever was said stays.
  if (phase !== 'ready' || timer || useOffline.getState()) return
  timer = setTimeout(() => {
    timer = undefined
    useOffline.setState(true, true)
  }, OFFLINE_GRACE_MS)
})

useSession.subscribe(({ status }) => {
  if (status !== 'signed-in') reset()
})

export function OfflineSign({ at }: { at: 'bar' | 'top' }) {
  const offline = useOffline()
  const { pathname } = useLocation()
  if (!offline || isAt(ROUTE.pulse, pathname)) return null
  return (
    <span className={`offline-sign in-${at}`} role="status">
      <Icon name="wifi-off" size="sm" />
      Offline
    </span>
  )
}
