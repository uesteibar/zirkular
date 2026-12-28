import { useEffect, useRef, type ReactNode } from 'react'
import { Navigate, useLocation } from 'react-router'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { isRestored, listInstead } from './latestView'

/**
 * A page that a switch restored, and that may be gone since. Until the replica is caught up, one that the cache lacks
 * shows nothing; then it gives way to its list. Judged once: a page that goes while it is on screen says so itself.
 */
export function RestoredPage({ children }: { children: ReactNode }) {
  const { pathname, state, key } = useLocation()
  const view = useReplica((s) => s.view)
  const caughtUp = useReplica((s) => s.caughtUp)
  const me = useSession((s) => s.member?.id ?? '')
  const judged = useRef('')
  const open = isRestored(state) && judged.current !== key
  const list = open ? listInstead(view, me, pathname) : null

  useEffect(() => {
    if (open && caughtUp && !list) judged.current = key
  }, [open, caughtUp, list, key])

  if (!list) return <>{children}</>
  return caughtUp ? <Navigate to={`/${pathname.split('/')[1]}/${list}`} replace /> : null
}
