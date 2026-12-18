import { useEffect, useMemo, useRef } from 'react'
import { saveText } from '../replica/actions'
import { showToast } from '../ui/toast'
import { createAutosave } from './autosave'
import type { EditField } from './editing'

export const SAVE_FAILED_MESSAGE = 'Could not save. Your text is still here'
export const RETRY = 'Retry'
/** A write that must outlive the page is capped by the browser (64 KB for all of them): longer text goes the normal way. */
const KEEPALIVE_MAX_CHARS = 20_000

/**
 * The text of one field of one issue, saved while it is typed: after a pause, on blur (`flush`),
 * when the person leaves the issue, and when the page closes. A failure says so once, with Retry.
 */
export function useTextAutosave(key: string, field: EditField, onFailed?: (failed: boolean) => void) {
  const closing = useRef(false)
  const failed = useRef(onFailed)
  failed.current = onFailed
  const save = useMemo(
    () =>
      createAutosave<string>({
        write: async (to) => {
          failed.current?.(false)
          try {
            await saveText(key, field, to, { keepalive: closing.current && to.length < KEEPALIVE_MAX_CHARS })
          } catch (e) {
            failed.current?.(true)
            throw e
          }
        },
        onError: (_e, retry) => showToast(SAVE_FAILED_MESSAGE, 'x', () => void retry(), RETRY),
      }),
    [key, field],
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
