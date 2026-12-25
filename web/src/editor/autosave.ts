export const SAVE_DELAY_MS = 500

type Options<T> = {
  /** Writes the value, unless what it writes to already holds it. */
  write: (value: T) => void | Promise<void>
  /** Called with the failure and a function that writes what is still unsaved. */
  onError: (error: unknown, retry: () => Promise<void>) => void
  delay?: number
}

/** Debounced writes for text that is saved while it is typed. A value is pending until a write of it succeeds. */
export function createAutosave<T>({ write, onError, delay = SAVE_DELAY_MS }: Options<T>) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let latest: { value: T } | null = null

  const attempt = async (): Promise<void> => {
    const next = latest
    if (!next) return
    try {
      await write(next.value)
      if (latest === next) latest = null
    } catch (e) {
      // Taken back while it was on its way: there is no text left to speak of.
      if (latest) onError(e, run)
    }
  }

  // One write at a time, each reading the newest text when its turn comes: the last text typed is the last one saved.
  let inflight: Promise<void> | null = null
  const run = (): Promise<void> => {
    clearTimeout(timer)
    timer = undefined
    const turn: Promise<void> = inflight ? inflight.then(attempt) : attempt()
    inflight = turn
    void turn.then(() => {
      if (inflight === turn) inflight = null
    })
    return turn
  }

  return {
    change(value: T) {
      latest = { value }
      clearTimeout(timer)
      timer = setTimeout(() => void run(), delay)
    },
    /** Forget what is waiting: no later flush or retry writes it. */
    drop() {
      latest = null
      clearTimeout(timer)
      timer = undefined
    },
    flush: run,
    /** The value not saved yet. */
    pending: () => latest?.value,
  }
}
