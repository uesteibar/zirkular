import { useEffect, useLayoutEffect, useMemo, useSyncExternalStore } from 'react'
import { api, isUnreachable } from '../api'
import { saveText } from '../replica/actions'
import { saveRecurrenceText } from '../replica/recurrenceActions'
import { replicaWorkspace } from '../replica/store'
import type { LogEvent } from '../replica/types'
import { useSession } from '../session'
import { inWorkspace } from '../shell/workspace'
import { useWorkspaces } from '../shell/workspaces'
import { showToast } from '../ui/toast'
import type { EditField } from './editing'
import { fieldNamed, openField, TextField } from './textField'

export const SAVE_FAILED_MESSAGE = 'Could not save. Your text is still here'
export const RETRY = 'Retry'
/** A write that must outlive the page is capped by the browser (64 KB for all of them): longer text goes the normal way. */
const KEEPALIVE_MAX_CHARS = 20_000

export type Write = (to: string, opts: { keepalive: boolean }) => Promise<void>

/** Set as the page closes: what is written from then on has to outlive it. */
let closing = false

/** The write of one field of one issue, bound to the workspace it was typed in: the same key may be in another. */
export function issueWrite(key: string, field: EditField): Write {
  const made = replicaWorkspace()
  return async (to, opts) => {
    if (replicaWorkspace() === made) return saveText(key, field, to, opts)
    const slug = useWorkspaces.getState().list.find((w) => w.id === made)?.slug
    if (!slug) return
    await inWorkspace(slug, () => api.updateIssue(key, { [field]: to }, opts))
  }
}

/** The same for one field of one recurrence. */
export function recurrenceWrite(id: string, field: EditField): Write {
  const made = replicaWorkspace()
  return async (to, opts) => {
    if (replicaWorkspace() === made) return saveRecurrenceText(id, field, to, opts)
    const slug = useWorkspaces.getState().list.find((w) => w.id === made)?.slug
    if (!slug) return
    await inWorkspace(slug, () => api.updateRecurrence(id, { [field]: to }, opts))
  }
}

/** The last edit of a field by anyone else, newest first. */
const lastOtherEditor = (history: LogEvent[] | undefined, field: EditField, me: string) =>
  history && [...history].reverse().find((e) => e.actor !== me && (e.payload as Record<string, unknown>)[field])?.actor

type Options = {
  /** Names what is edited: the issue key or the recurrence id. */
  id: string
  field: EditField
  /** The text the replica holds. */
  stored: string
  write: Write
  /** The edits behind `stored`, to name who else changed it. */
  history?: LogEvent[]
}

/**
 * The text of one field, saved while it is typed: after a pause, on blur, when the person leaves the issue, and
 * when the page closes. A failure says so once, with Retry, and the text stays until it is saved.
 */
export function useTextField({ id, field, stored, write, history }: Options): TextField {
  const me = useSession((s) => s.member!.id)
  const name = [replicaWorkspace(), me, id, field].join('|')
  const text = useMemo(
    () =>
      fieldNamed(name, () => {
        // `write` is bound now: a field kept for its unsaved text outlives the component that made it.
        const made: TextField = new TextField({
          stored,
          write: (to) => write(to, { keepalive: closing && to.length < KEEPALIVE_MAX_CHARS }),
          onError: (e, retry) => showToast(isUnreachable(e) ? (e as Error).message : SAVE_FAILED_MESSAGE, 'x', () => void retry(), RETRY, `retry:${name}`),
        })
        return made
      }),
    // `name` stands for what the field writes to.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [name],
  )
  useSyncExternalStore(text.subscribe, text.snapshot, text.snapshot)
  useLayoutEffect(() => {
    text.moved(stored, lastOtherEditor(history, field, me))
  }, [text, stored, history, field, me])
  useEffect(() => {
    const close = openField(name, text)
    const onUnload = () => {
      closing = true
      void text.flush()
    }
    window.addEventListener('beforeunload', onUnload)
    return () => {
      window.removeEventListener('beforeunload', onUnload)
      close()
    }
  }, [name, text])
  return text
}
