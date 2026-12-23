import { STATUS_LABEL } from '../../replica/select'
import type { LogEvent } from '../../replica/types'
import { activityItems, CREATED_BY_RECURRENCE, type ActivityItem, type Change } from '../activity'

/** `actor` is null for what nobody did, and `what` then stands on its own. */
export type Activity = { actor: string | null; at: number; what: string }

function changeText(c: Change): string {
  switch (c.t) {
    case 'created':
      return 'created the issue'
    case 'createdByRecurrence':
      return CREATED_BY_RECURRENCE
    case 'status':
      return `moved it to ${STATUS_LABEL[c.to]}`
    case 'assign':
      return c.to ? 'changed the assignee' : 'removed the assignee'
    case 'epic':
      return c.to ? 'set the epic' : 'removed the epic'
    case 'due':
      return !c.to ? 'removed the due date' : c.from ? 'changed the due date' : 'set the due date'
    case 'complexity':
      return !c.to ? 'removed complexity' : c.from ? 'changed complexity' : 'set complexity'
    case 'label':
      return `${c.removed ? 'removed' : 'added'} the label ${c.label}`
    case 'pr':
      return c.removed ? 'unlinked a pull request' : 'linked a pull request'
    case 'link':
      return `${c.removed ? 'unlinked' : 'linked'} ${c.to}`
    case 'title':
      return 'renamed it'
    case 'description':
      return 'edited the description'
    case 'paused':
      return 'paused it'
    case 'resumed':
      return 'resumed it'
    case 'claimed':
      return 'claimed it'
    case 'released':
      return 'released the claim'
    case 'restored':
      return 'restored it'
    case 'moveUndone':
      return 'undid the move'
    case 'moved':
      return `moved it from ${c.from}`
    case 'reopened':
      return 'took back an answer'
    case 'file':
      return `${c.how === 'added' ? 'attached' : c.how} ${c.name}`
  }
}

const itemText = (item: ActivityItem): string =>
  item.kind === 'comment' ? 'commented' : item.kind === 'request' ? 'asked for a decision' : item.kind === 'bundle' ? 'asked for decisions' : changeText(item.change)

/** The last thing that happened on the issue, apart from the request being read. */
export function latestActivity(history: LogEvent[], requestId: string): Activity | null {
  const items = activityItems(history).filter((i) => !(i.kind === 'request' && i.requestId === requestId))
  const last = items[items.length - 1]
  if (!last) return null
  const nobody = last.kind === 'line' && last.change.t === 'createdByRecurrence'
  return { actor: nobody ? null : last.ev.actor, at: last.ev.at, what: itemText(last) }
}

const HEADING = /^#{1,6}\s/
const plain = (line: string) =>
  line
    .replace(/^\s*(?:>|[-*+]|\d+\.)\s+/, '')
    .replace(/!?\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/(\*\*|__|\*|_|`)(.+?)\1/g, '$2')
    .trim()

/** The first paragraph of an issue's description, as plain text; headings are skipped. */
export function descriptionHead(md: string): string {
  const paragraph = md
    .split(/\n\s*\n/)
    .map((p) => p.trim())
    .find((p) => p && !HEADING.test(p))
  return paragraph ? paragraph.split('\n').map(plain).filter(Boolean).join(' ') : ''
}
