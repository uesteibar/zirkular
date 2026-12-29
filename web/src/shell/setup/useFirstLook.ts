import { useRef } from 'react'
import { useReplica } from '../../replica/store'

/** Asks, in an effect, whether what was on the board before this visit still comes in: that is no news. */
export function useFirstLook(): () => boolean {
  const caughtUp = useReplica((s) => s.caughtUp)
  const heard = useRef(false)
  return () => {
    const isFirst = !heard.current
    heard.current ||= caughtUp
    return isFirst
  }
}
