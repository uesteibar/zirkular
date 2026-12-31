import { RETRY_MAX_MS, RETRY_MIN_MS } from '../retry'
import type { AgentActivity } from './agentActivity'
import type { LogEvent } from './types'

const SYNC_PATH = '/api/sync'
/** The stream does not say where its replay ends: open and quiet this long, it has caught up. */
export const SETTLE_MS = 1_000

export type SyncHandlers = {
  /** The seq to resume after. */
  seq: () => number
  onEvents: (events: LogEvent[]) => void
  /** What agents do now: the whole set each time. It is no part of the log. */
  onActivities: (activities: AgentActivity[]) => void
  onLive: (live: boolean) => void
  /** Whether what the server had on connect has arrived. */
  onCaughtUp: (caughtUp: boolean) => void
  /** Called after a drop, to find out whether the session is gone. */
  onDropped: () => void
}

/**
 * Follow the log. An EventSource cannot change its URL on its own reconnect, and
 * the server prefers `?after=` over `Last-Event-ID`, so a drop closes the source
 * and the retry opens a new one after the last seq applied. A browser does not
 * always fail an open stream when the network goes, so its own word counts too.
 */
export function followLog(h: SyncHandlers): () => void {
  let source: EventSource | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let flush: ReturnType<typeof setTimeout> | undefined
  let buffer: LogEvent[] = []
  let delay = RETRY_MIN_MS
  let stopped = false
  let settle: ReturnType<typeof setTimeout> | undefined
  let caughtUp = false
  let open = false

  const awaitQuiet = () => {
    clearTimeout(settle)
    settle = setTimeout(() => {
      caughtUp = true
      h.onCaughtUp(true)
    }, SETTLE_MS)
  }

  const deliver = () => {
    flush = undefined
    const batch = buffer
    buffer = []
    if (batch.length) h.onEvents(batch)
  }

  const connect = () => {
    if (stopped) return
    source = new EventSource(`${SYNC_PATH}?after=${h.seq()}&activity=1`)
    source.onopen = () => {
      open = true
      delay = RETRY_MIN_MS
      h.onLive(true)
      awaitQuiet()
    }
    source.onmessage = (m) => {
      if (!caughtUp) awaitQuiet()
      buffer.push(JSON.parse(m.data) as LogEvent)
      // A replay arrives as a burst: apply it in one go.
      flush ??= setTimeout(deliver, 0)
    }
    source.addEventListener('activity', (m: MessageEvent<string>) => {
      h.onActivities((JSON.parse(m.data) as { activities: AgentActivity[] }).activities)
    })
    source.onerror = drop
  }

  /** Closes the stream and sets the next try. */
  const drop = () => {
    source?.close()
    source = null
    open = false
    h.onLive(false)
    clearTimeout(settle)
    if (caughtUp) h.onCaughtUp(false)
    caughtUp = false
    h.onDropped()
    timer = setTimeout(connect, delay)
    delay = Math.min(delay * 2, RETRY_MAX_MS)
  }

  const online = () => {
    if (open) return
    clearTimeout(timer)
    source?.close()
    delay = RETRY_MIN_MS
    connect()
  }
  const offline = () => {
    if (source) drop()
  }

  const line = typeof window === 'undefined' ? null : window
  line?.addEventListener('online', online)
  line?.addEventListener('offline', offline)
  connect()
  return () => {
    stopped = true
    line?.removeEventListener('online', online)
    line?.removeEventListener('offline', offline)
    source?.close()
    clearTimeout(timer)
    clearTimeout(flush)
    clearTimeout(settle)
  }
}
