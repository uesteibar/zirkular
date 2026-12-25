export const RETRY_MIN_MS = 1_000
export const RETRY_MAX_MS = 15_000

/**
 * Runs `attempt` until it answers true: after a moment, then less and less often, and at
 * once when the browser says the line is back. Returns how to stop.
 */
export function keepTrying(attempt: () => Promise<boolean>): () => void {
  let delay = RETRY_MIN_MS
  let timer: ReturnType<typeof setTimeout> | undefined
  let running = false
  let stopped = false
  const stop = () => {
    stopped = true
    clearTimeout(timer)
    if (typeof window !== 'undefined') window.removeEventListener('online', now)
  }
  const run = async () => {
    if (running || stopped) return
    clearTimeout(timer)
    running = true
    const done = await attempt().catch(() => false)
    running = false
    if (done) return stop()
    if (stopped) return
    timer = setTimeout(run, delay)
    delay = Math.min(delay * 2, RETRY_MAX_MS)
  }
  const now = () => {
    delay = RETRY_MIN_MS
    void run()
  }
  if (typeof window !== 'undefined') window.addEventListener('online', now)
  timer = setTimeout(run, delay)
  delay = Math.min(delay * 2, RETRY_MAX_MS)
  return stop
}
