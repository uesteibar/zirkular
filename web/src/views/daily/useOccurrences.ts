import { useEffect, useMemo, useRef, useState } from 'react'
import { api, type Occurrence } from '../../api'
import { useReplica } from '../../replica/store'
import type { Replica } from '../../replica/types'
import { isClosed } from '../../ui/dueDate'
import { addDays, mondayOf } from './days'

const DAYS_IN_WEEK = 7

/** Inclusive calendar days, `YYYY-MM-DD`. The strip shows at most six weeks, under the server's limit of 62 days. */
export type DayRange = { from: string; to: string }

/**
 * What the server's upcoming periods depend on: each recurrence, and which copies exist and are closed. A new stamp
 * means asking again; other edits, a copy's move between open statuses among them, do not.
 */
export const occurrencesStamp = (r: Pick<Replica, 'recurrences' | 'issues'>) =>
  [
    ...Object.values(r.recurrences).map((x) => `${x.id}:${x.updated_at}:${x.paused}`),
    ...Object.values(r.issues)
      .filter((i) => i.recurrence_id)
      .map((i) => `${i.key}:${isClosed(i.status)}`),
  ].join(',')

/** The strip's days, and the selected day's week too when the strip was paged away from it: the list shows that day. */
export function rangesToAsk(shown: DayRange, day: string): DayRange[] {
  if (day >= shown.from && day <= shown.to) return [shown]
  const monday = mondayOf(day)
  return [shown, { from: monday, to: addDays(monday, DAYS_IN_WEEK - 1) }]
}

const rangeKey = (r: DayRange) => `${r.from}|${r.to}`
const periodKey = (o: Occurrence) => `${o.recurrence_id}@${o.at}`

/**
 * The periods not created yet in `ranges`, from `GET /api/occurrences`. Each range is asked once per stamp (the
 * recurrences and copies, the local day, the project) and the last answer stays on screen while the next is on its
 * way. Offline, or when the server cannot answer, there are none: the real issues still show.
 */
export function useOccurrences(ranges: DayRange[], projectId: string | undefined, today: string): Occurrence[] {
  const live = useReplica((s) => s.live)
  const changes = useReplica((s) => occurrencesStamp(s.view))
  const stamp = `${projectId ?? ''}|${today}|${changes}`
  const [answers, setAnswers] = useState<Record<string, { stamp: string; list: Occurrence[] }>>({})
  const asked = useRef(new Map<string, string>())
  const latest = useRef(stamp)
  latest.current = stamp
  const keys = ranges.map(rangeKey)
  const wanted = keys.join(',')

  useEffect(() => {
    if (!live) return
    for (const key of new Set(keys)) {
      if (asked.current.get(key) === stamp) continue
      asked.current.set(key, stamp)
      const [from, to] = key.split('|') as [string, string]
      const settle = (list: Occurrence[]) => {
        if (latest.current === stamp) setAnswers((a) => ({ ...a, [key]: { stamp, list } }))
      }
      api.occurrences(from, to, projectId).then(
        (r) => settle(r.occurrences),
        () => settle([]),
      )
    }
    // `wanted` stands for `keys`.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [live, stamp, wanted, projectId])
  // Back online, every range is asked again.
  useEffect(() => {
    if (!live) asked.current.clear()
  }, [live])

  return useMemo(() => {
    if (!live) return []
    const seen = new Set<string>()
    return keys
      .flatMap((k) => answers[k]?.list ?? [])
      .filter((o) => {
        const k = periodKey(o)
        if (seen.has(k)) return false
        seen.add(k)
        return true
      })
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [live, answers, wanted])
}
