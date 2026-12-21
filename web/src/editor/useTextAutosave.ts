import { useEffect, useMemo, useRef } from 'react'
import { saveText } from '../replica/actions'
import { showToast } from '../ui/toast'
import { createAutosave } from './autosave'
import type { EditField } from './editing'

export const SAVE_FAILED_MESSAGE = 'Could not save. Your text is still here'
export const RETRY = 'Retry'
/** A write that must outlive the page is capped by the browser (64 KB for all of them): longer text goes the normal way. */
const KEEPALIVE_MAX_CHARS = 20_000

export type Write = (to: string, opts: { keepalive: boolean }) => Promise<void>

/**
 * The text of one field of one issue, saved while it is typed: after a pause, on blur (`flush`),
 * when the person leaves the issue, and when the page closes. A failure says so once, with Retry.
 */
export function useTextAutosave(key: string, field: EditField, onFailed?: (failed: boolean) => void) {
  return useAutosave(key + '|' + field, (to, opts) => saveText(key, field, to, opts), onFailed)
}

/** The same for any text: `write` saves it, and `id` names what it saves, so a new `id` starts a new autosave. */
export function useAutosave(id: string, write: Write, onFailed?: (failed: boolean) => void) {
  const closing = useRef(false)
  const failed = useRef(onFailed)
  failed.current = onFailed
  const writer = useRef(write)
  writer.current = write
  const save = useMemo(
    () =>
      createAutosave<string>({
        write: async (to) => {
          failed.current?.(false)
          try {
            await writer.current(to, { keepalive: closing.current && to.length < KEEPALIVE_MAX_CHARS })
          } catch (e) {
            failed.current?.(true)
            throw e
          }
        },
        onError: (_e, retry) => showToast(SAVE_FAILED_MESSAGE, 'x', () => void retry(), RETRY),
      }),
    // `id` stands for what `write` writes to.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [id],
  )
  useEffect(() => {
    const onUnload = () => {
      closing.current = true
      void save.flush()
    }
    window.addEventListener('beforeunload', onUnload)
    return () => {
      window.removeEventListener('beforeunload', onUnload)
      void save.flush()
    }
  }, [save])
  return save
}
