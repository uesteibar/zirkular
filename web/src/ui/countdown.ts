import { useEffect, useState } from 'react'

const TICK_MS = 1000

export type Countdown = { left: number; text: string; expired: boolean }

/** Time left until `until`, as m:ss. */
export function countdown(until: number, now: number): Countdown {
  const left = Math.max(0, until - now)
  const ss = String(Math.floor(left / 1000) % 60).padStart(2, '0')
  return { left, text: `${Math.floor(left / 60000)}:${ss}`, expired: left <= 0 }
}

/** A countdown that re-renders every second; null while there is nothing to count down to. */
export function useCountdown(until: number | null): Countdown | null {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), TICK_MS)
    return () => clearInterval(t)
  }, [])
  return until === null ? null : countdown(until, now)
}
