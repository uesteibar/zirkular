import { useEffect, useRef } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { isMobile } from './state'

const isOn = (mark: string) => !!(window.history.state as { usr?: Record<string, unknown> } | null)?.usr?.[mark]

/**
 * A sheet on a phone sits on a history entry of its own, so Back closes it and stays on the page.
 * `mark` names the entry, and `close` runs when the page is no longer on it.
 */
export function useSheetEntry(mark: string, close: () => void) {
  const navigate = useNavigate()
  const location = useLocation()
  const latest = useRef(close)
  latest.current = close

  useEffect(() => {
    if (!location.state?.[mark] && isMobile()) latest.current()
  }, [location, mark])

  return {
    /** The sheet has opened. */
    enter: () => void navigate(location, { state: { [mark]: true } }),
    /** The sheet closed in another way than Back: its entry goes too. Says whether it had one. */
    leave: () => {
      const had = isOn(mark)
      if (had) void navigate(-1)
      return had
    },
  }
}
