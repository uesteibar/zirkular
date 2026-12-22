import { useEffect } from 'react'
import { onLogEvents, useReplica } from '../../replica/store'
import { useSession } from '../../session'
import { useWorkspace } from '../../shell/workspaces'
import { inBack, leavePulse, lostPulse, openPulse, pulseEvents, refreshPulse, usePulse } from './store'

/** While the Pulse is open: follows the log, the connection, and the tab coming back to the front. */
export function usePulseFeed() {
  const owner = useSession((s) => s.member?.id)
  const workspace = useWorkspace()?.id
  useEffect(() => {
    if (!owner || !workspace) return
    openPulse(owner, workspace)
    const refresh = () => {
      if (!inBack()) void refreshPulse()
    }
    const offLog = onLogEvents(pulseEvents)
    const troubled = () => usePulse.getState().offline || usePulse.getState().failed
    // The stream drops when the server goes away: asking says whether it is gone. When it is back, the page is no longer offline.
    const offLive = useReplica.subscribe((s, before) => {
      if (s.live !== before.live && (!s.live || troubled())) refresh()
    })
    document.addEventListener('visibilitychange', refresh)
    window.addEventListener('online', refresh)
    window.addEventListener('offline', lostPulse)
    return () => {
      offLog()
      offLive()
      document.removeEventListener('visibilitychange', refresh)
      window.removeEventListener('online', refresh)
      window.removeEventListener('offline', lostPulse)
      leavePulse()
    }
  }, [owner, workspace])
}
