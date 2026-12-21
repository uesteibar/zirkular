import { useReplica } from '../replica/store'
import type { Issue, Recurrence } from '../replica/types'
import { Icon } from '../ui/icons'
import { openRepeat, type RepeatTarget } from '../ui/RepeatPicker'

export const REPEAT_LABEL = 'Repeat'

/**
 * What an issue's Repeat property sets: the recurrence that made it, or the issue itself, which then becomes
 * the first copy of a new recurrence. `null` for a copy whose recurrence was deleted: the server keeps it
 * a copy of that one, so it cannot start another.
 */
export function repeatOf(issue: Pick<Issue, 'key' | 'recurrence_id'>, recurrences: Record<string, Recurrence>): RepeatTarget | null {
  if (!issue.recurrence_id) return { kind: 'issue', key: issue.key }
  return recurrences[issue.recurrence_id] ? { kind: 'recurrence', id: issue.recurrence_id, copy: issue.key } : null
}

/** An issue's Repeat property: the sentence of the recurrence that made it, or "Repeat". */
export function RepeatButton({ issue, place }: { issue: Issue; place: 'rail' | 'chips' }) {
  const recurrences = useReplica((s) => s.view.recurrences)
  const target = repeatOf(issue, recurrences)
  const rec = target?.kind === 'recurrence' ? recurrences[target.id] : undefined
  return (
    <button
      type="button"
      className={place === 'rail' ? 'pick' + (rec ? '' : ' muted') : 'chip'}
      title={rec ? 'Change how it repeats' : target ? 'Make it repeat' : 'Its recurring issue was deleted'}
      data-menu="repeat"
      disabled={!target}
      onClick={(e) => target && openRepeat(e.currentTarget, target)}
    >
      <Icon name="repeat" size="sm" />
      <span>{rec ? rec.sentence : REPEAT_LABEL}</span>
    </button>
  )
}
