import type { NewRecurrence, RecurrencePreview } from '../api'
import { assignablePeople } from '../replica/agentAccess'
import type { Complexity, Replica, Status } from '../replica/types'
import type { NewIssueDraft } from '../views/unsent'
import { dayIn } from '../ui/repeat'
import type { RepeatDraft } from '../ui/RepeatPicker'
import { keptDue, type DueChoice } from './newIssueDue'
import { keptRepeat, type RepeatChoice } from './newIssueRepeat'
import { isAt, ROUTE } from './routes'

/** On My issues a new issue starts assigned to me; everywhere else it starts unassigned. */
export function defaultAssignee(pathname: string, memberId: string | null | undefined): string | null {
  return isAt(ROUTE.my, pathname) ? memberId ?? null : null
}

type Fields = { title: string; description: string; assignee: string | null; epic: string | null; complexity: Complexity | null; labels: string[] }

/** The recurrence a new issue becomes once it is set to repeat: the dialog's fields are its template. */
export function recurrenceOf(repeat: RepeatDraft, f: Fields): NewRecurrence {
  return {
    text: repeat.text,
    ...(repeat.tz ? { tz: repeat.tz } : {}),
    title: f.title,
    ...(f.description ? { description: f.description } : {}),
    ...(f.assignee ? { assignee_id: f.assignee } : {}),
    ...(f.epic ? { epic_id: f.epic } : {}),
    ...(f.complexity ? { complexity: f.complexity } : {}),
    ...(f.labels.length ? { labels: f.labels } : {}),
  }
}

/** The day the first copy is due: its period's calendar day in the rule's zone. */
export function firstDay(preview: RecurrencePreview): string | null {
  const [first] = preview.next
  return first === undefined ? null : dayIn(first, preview.tz)
}

/** What the dialog's chips pick. */
export type Picks = Pick<NewIssueDraft, 'project' | 'epic' | 'status' | 'assignee' | 'complexity' | 'labels'> & { dueChoice: DueChoice; repeatChoice: RepeatChoice }
type KeptPicks = Omit<Picks, 'dueChoice' | 'repeatChoice'> & Pick<NewIssueDraft, 'due' | 'dueChoice' | 'repeat' | 'repeatChoice'>

/**
 * The picks a kept draft opens with, over those of a `fresh` dialog: it keeps its own project, and the status, day or
 * project and assignee the opening button asks for win. A project, epic or assignee that is gone by now falls back
 * without a word.
 */
export function keptPicks(saved: KeptPicks, fresh: Picks, asked: { status?: Status; day?: string; pick?: { project: string; assignee: string } }, r: Replica): Picks {
  const there = !!r.projects[saved.project]
  const project = asked.pick?.project ?? (there ? saved.project : fresh.project)
  const epic = saved.epic && r.epics[saved.epic]?.project_id === project ? saved.epic : there || asked.pick ? null : fresh.epic
  const assignee = asked.pick?.assignee ?? saved.assignee
  const who = assignablePeople(r, project)
  const assignable = !!assignee && !!r.members[assignee] && (!who || who.some((m) => m.id === assignee))
  const { complexity, labels } = saved
  return { project, epic, status: asked.status ?? saved.status, assignee: assignable ? assignee : null, complexity, labels, dueChoice: keptDue(saved, asked.day), repeatChoice: keptRepeat(saved) }
}
