import { useEffect, useState } from 'react'
import { api, type RecurrenceCopy } from '../../api'
import { projectRecurrences } from '../../replica/select'
import { useReplica } from '../../replica/store'
import type { Replica, RecurrenceRead } from '../../replica/types'

/**
 * What changes a recurrence's progress: the recurrence itself, and its copies being made or closed.
 * The server derives `next_at` and `queued` from those, so a new signature means asking again.
 */
const signature = (r: Replica, ids: Set<string>) =>
  [
    ...[...ids].map((id) => `${id}:${r.recurrences[id]?.updated_at ?? '-'}`),
    ...Object.values(r.issues)
      .filter((i) => i.recurrence_id && ids.has(i.recurrence_id))
      .map((i) => `${i.key}:${i.status}`),
  ].join(',')

/** Reads `load` again each time `key` changes; an answer that comes after a newer question is dropped. */
export function useRead<T>(key: string, load: () => Promise<T>): T | undefined {
  const [value, setValue] = useState<T>()
  useEffect(() => {
    let current = true
    load().then(
      (v) => current && setValue(v),
      // Offline or refused: what was read last stays.
      () => {},
    )
    return () => {
      current = false
    }
    // `key` stands for everything `load` reads.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key])
  return value
}

/** The server's read of each recurrence of a project, by id: `next_at`, `queued`, `ended`, `open_copy`. */
export function useProjectReads(projectId: string): Record<string, RecurrenceRead> | undefined {
  const key = useReplica((s) => projectId + '|' + signature(s.view, new Set(projectRecurrences(s.view, projectId).map((r) => r.id))))
  return useRead(key, async () => Object.fromEntries((await api.recurrences(projectId)).recurrences.map((r) => [r.id, r])))
}

/** One recurrence as the server reads it, with its copies, newest first. */
export function useRecurrenceRead(id: string): { recurrence: RecurrenceRead; copies: RecurrenceCopy[] } | undefined {
  const key = useReplica((s) => signature(s.view, new Set([id])))
  return useRead(key, () => api.recurrence(id))
}
