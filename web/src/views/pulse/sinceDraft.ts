import { create } from 'zustand'
import { onDay, sinceStart } from './pulse'

/** The moment in the period menu while it is being picked. `at` is null while the picker is not shown. */
export const useSinceDraft = create<{ at: number | null; changed: boolean }>(() => ({ at: null, changed: false }))

/** Shows the picker where a period that began at `from` starts. */
export const openSince = (from: number, now: number, changed: boolean) => useSinceDraft.setState({ at: sinceStart(from, now), changed })

export const dropSince = () => useSinceDraft.setState({ at: null, changed: false })

const move = (to: (at: number) => number) => {
  const { at } = useSinceDraft.getState()
  if (at !== null) useSinceDraft.setState({ at: to(at), changed: true })
}

export const sinceDayPicked = (day: number, now: number) => move((at) => onDay(at, day, now))

/** `time` is the ruler's "HH:MM", on the day already picked. */
export const sinceTimePicked = (time: string, now: number) =>
  move((at) => {
    const [hours, minutes] = time.split(':').map(Number) as [number, number]
    return onDay(new Date(at).setHours(hours, minutes, 0, 0), at, now)
  })

/** Closes the picker. Gives the moment to apply, or null when nothing changed. */
export function endSince(): number | null {
  const { at, changed } = useSinceDraft.getState()
  dropSince()
  return changed ? at : null
}
