import type { MouseEvent } from 'react'
import { isClosed, isOverdue, dueLabel, dueLong } from '../ui/dueDate'
import { Icon } from '../ui/icons'
import { useNow } from '../ui/time'
import { openDuePicker } from '../ui/DueDatePicker'
import type { Issue } from '../replica/types'

/**
 * The due date of an issue as a chip, in a card or a row: a calendar and the short day.
 * Overdue reads in the strong text colour, a closed issue is muted; pressing it opens the date picker.
 */
export function DueChip({ issue }: { issue: Issue }) {
  // The clock ticks, so a chip turns overdue by itself when the day changes.
  const now = new Date(useNow())
  if (!issue.due_date) return null
  const overdue = isOverdue(issue.due_date, issue.status, now)
  const state = overdue ? 'Overdue' : isClosed(issue.status) ? '' : 'Due'
  return (
    <button
      type="button"
      className={'chip due-chip' + (overdue ? ' overdue' : '') + (isClosed(issue.status) ? ' closed' : '')}
      title={`${state ? state + ' ' : 'Was due '}${dueLong(issue.due_date)}`}
      aria-label={`${state || 'Was due'} ${dueLong(issue.due_date)}. Change`}
      data-due={issue.due_date}
      onClick={(e: MouseEvent<HTMLButtonElement>) => {
        e.preventDefault()
        e.stopPropagation()
        openDuePicker(issue.key, e.currentTarget)
      }}
    >
      <Icon name="calendar" />
      <span>{dueLabel(issue.due_date, now)}</span>
    </button>
  )
}
