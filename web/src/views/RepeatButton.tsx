import { useReplica } from '../replica/store'
import type { Issue } from '../replica/types'
import { Icon } from '../ui/icons'
import { openRepeat } from '../ui/RepeatPicker'

export const REPEAT_LABEL = 'Repeat'

/**
 * An issue's Repeat property: the sentence of the recurrence that made it, or "Repeat".
 * Setting it on an issue that does not repeat makes that issue the first copy of a new recurrence.
 */
export function RepeatButton({ issue, place }: { issue: Issue; place: 'rail' | 'chips' }) {
  const rec = useReplica((s) => (issue.recurrence_id ? s.view.recurrences[issue.recurrence_id] : undefined))
  return (
    <button
      type="button"
      className={place === 'rail' ? 'pick' + (rec ? '' : ' muted') : 'chip'}
      title={rec ? 'Change how it repeats' : 'Make it repeat'}
      data-menu="repeat"
      onClick={(e) => openRepeat(e.currentTarget, rec ? { kind: 'recurrence', id: rec.id, copy: issue.key } : { kind: 'issue', key: issue.key })}
    >
      <Icon name="repeat" size="sm" />
      <span>{rec ? rec.sentence : REPEAT_LABEL}</span>
    </button>
  )
}
