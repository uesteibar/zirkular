export const SAVE_DELAY_MS = 500

type Options<T> = {
  write: (value: T) => void | Promise<void>
  /** Called with the failure and a function that writes the same value again. */
  onError: (error: unknown, retry: () => Promise<void>) => void
  delay?: number
}

/** Debounced writes for text that is saved while it is typed. */
export function createAutosave<T>({ write, onError, delay = SAVE_DELAY_MS }: Options<T>) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let latest: { value: T } | null = null
  let saved: { value: T } | null = null

  const attempt = async (): Promise<void> => {
    const next = latest
    if (!next || (saved && Object.is(saved.value, next.value))) return
    try {
      await write(next.value)
      saved = next
    } catch (e) {
      onError(e, run)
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
    flush: run,
    isPending: () => timer !== undefined,
  }
}
