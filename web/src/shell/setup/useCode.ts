import { useCallback, useEffect, useRef, useState } from 'react'
import { api } from '../../api'
import { keep, keptAt, keptKey, useKept, type Kept } from './device'

/** A new code lasts at least this long here, so that a device with a wrong clock does not ask for one after the other. */
const LEAST_MS = 60_000
/** A timer may fire a moment early. */
const AFTER_MS = 50

const isValid = (kept: Kept | null) => !!kept?.code && (kept.until ?? 0) > Date.now()

/**
 * The code of the line to paste. It lasts 10 minutes, so a new one is made when it runs out before an agent came. That
 * waits while nobody looks at the page. `stale`: a line that was copied before stopped working.
 */
export function useCode() {
  const kept = useKept()
  const [stale, setStale] = useState(false)
  const [failed, setFailed] = useState(false)
  const asking = useRef(false)

  const renew = useCallback(async () => {
    const key = keptKey()
    if (asking.current || document.hidden || isValid(keptAt(key))) return
    asking.current = true
    const hadOne = !!keptAt(key)?.code
    try {
      const { code, expires_at } = await api.createConnectCode()
      keep({ code, until: Math.max(expires_at, Date.now() + LEAST_MS), copiedAt: undefined }, key)
      setStale(hadOne)
      setFailed(false)
    } catch {
      setFailed(true)
    } finally {
      asking.current = false
    }
  }, [])

  const until = kept?.until ?? 0
  useEffect(() => {
    void renew()
    const timer = setTimeout(() => void renew(), Math.max(0, until - Date.now()) + AFTER_MS)
    const look = () => void renew()
    document.addEventListener('visibilitychange', look)
    return () => {
      clearTimeout(timer)
      document.removeEventListener('visibilitychange', look)
    }
  }, [renew, until])

  return { code: isValid(kept) ? kept!.code! : null, copiedAt: kept?.copiedAt, stale, failed, retry: () => void renew() }
}
