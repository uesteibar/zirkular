import type { MouseEvent } from 'react'
import { dueLabel, dueLong, dueOf, isClosed, isOverdue, type Due } from '../ui/dueDate'
import { Icon } from '../ui/icons'
import { useNow } from '../ui/time'
import { openDuePicker } from '../ui/DueDatePicker'
import type { Issue } from '../replica/types'

/** The due date in full with what it means now, for a tooltip and for a screen reader: "Overdue Sunday, December 20, 2026, 15:00". */
export function dueTip(issue: Issue, due: Due, now: Date): string {
  const state = isClosed(issue.status) ? 'Was due' : isOverdue(issue, now) ? 'Overdue' : 'Due'
  return `${state} ${dueLong(due)}`
}

/**
 * The due date of an issue as a chip, in a card or a row: a calendar and the short day, and the time when it has one.
 * Overdue reads in the strong text colour, a closed issue is muted; pressing it opens the date picker.
 */
export function DueChip({ issue }: { issue: Issue }) {
  // The clock ticks, so a chip turns overdue by itself when its minute passes or the day changes.
  const now = new Date(useNow())
  const due = dueOf(issue)
  if (!due) return null
  const tip = dueTip(issue, due, now)
  return (
    <button
      type="button"
      className={'chip due-chip' + (isOverdue(issue, now) ? ' overdue' : '') + (isClosed(issue.status) ? ' closed' : '')}
      title={tip}
      aria-label={`${tip}. Change`}
      data-due={due.day}
      onClick={(e: MouseEvent<HTMLButtonElement>) => {
        e.preventDefault()
        e.stopPropagation()
        openDuePicker(issue.key, e.currentTarget)
      }}
    >
      <Icon name="calendar" />
      <span>{dueLabel(due, now)}</span>
    </button>
  )
}
