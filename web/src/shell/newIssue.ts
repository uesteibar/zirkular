import type { NewRecurrence, RecurrencePreview } from '../api'
import { assignablePeople } from '../replica/agentAccess'
import type { Lane } from '../replica/move'
import { activeMembers, COMPLEXITIES } from '../replica/select'
import type { Complexity, FilterField, Replica, Status, ViewFilter } from '../replica/types'
import { isClosed } from '../ui/dueDate'
import { DUE, ME, sameLabel } from '../views/filters'
import type { NewIssueDraft } from '../views/unsent'
import { dayIn } from '../ui/repeat'
import type { RepeatDraft } from '../ui/RepeatPicker'
import { freshDue, keptDue, type DueChoice } from './newIssueDue'
import { freshRepeat, keptRepeat, type RepeatChoice } from './newIssueRepeat'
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

/** What the button that opened the dialog asks for: a column's status, a lane's epic or assignee, Daily's day, or all of `pick`. */
export type Asked = { status?: Status; day?: string; lane?: Lane; pick?: { project: string; assignee: string } }

/** What a page's filters give a new issue. */
export type Start = Partial<Pick<Picks, 'status' | 'assignee' | 'epic' | 'complexity' | 'labels'>> & { day?: string }

const DEFAULT_STATUS: Status = 'todo'

type StartPage = { projectId: string; filters: ViewFilter[]; me: string; today: string }

/** What each filter gives for its one value; nothing for a value no new issue can start with. */
const GIVES: Record<FilterField, (value: string, r: Replica, page: StartPage) => Start> = {
  status: (v) => (isClosed(v as Status) ? {} : { status: v as Status }),
  assignee: (v, r, { projectId, me }) => {
    const id = v === ME ? me : v
    const people = assignablePeople(r, projectId) ?? [...activeMembers(r, 'human'), ...activeMembers(r, 'agent')]
    return people.some((m) => m.id === id) ? { assignee: id } : {}
  },
  epic: (v, r, { projectId }) => {
    const epic = r.epics[v]
    return epic?.project_id === projectId && !epic.archived ? { epic: v } : {}
  },
  label: (v, r) => {
    const label = r.labels.find((l) => sameLabel(l, v))
    return label ? { labels: [label] } : {}
  },
  due: (v, _, { today }) => (v === DUE.today ? { day: today } : {}),
  complexity: (v) => (COMPLEXITIES.includes(v as Complexity) ? { complexity: v as Complexity } : {}),
}

/** A new issue starts with what the filters of its page say of it: each "is" that names one value. */
export const startOf = (r: Replica, page: StartPage): Start =>
  Object.assign({}, ...page.filters.filter((f) => f.op === 'is' && f.values.length === 1).map((f) => GIVES[f.field](f.values[0]!, r, page))) as Start

/** The picks of a dialog with no draft behind it. What `asked` says wins over the page's filters. */
export function freshPicks({ project, assignee, asked, start }: { project: string; assignee: string | null; asked: Asked; start: Start }): Picks {
  const day = asked.day ?? start.day
  const { epic_id = start.epic ?? null, assignee_id = start.assignee ?? assignee } = asked.lane ?? {}
  return {
    project,
    epic: epic_id,
    status: asked.status ?? start.status ?? DEFAULT_STATUS,
    assignee: assignee_id,
    complexity: start.complexity ?? null,
    labels: start.labels ?? [],
    dueChoice: freshDue(day ? { day, time: null } : null),
    repeatChoice: freshRepeat(),
    ...(asked.pick ? { ...asked.pick, epic: null } : {}),
  }
}

/**
 * The picks a kept draft opens with, over those of a `fresh` dialog: it keeps its own project, and the status, day or
 * project and assignee the opening button asks for win. A project, epic or assignee that is gone by now falls back
 * without a word.
 */
export function keptPicks(saved: KeptPicks, fresh: Picks, asked: Asked, r: Replica): Picks {
  const there = !!r.projects[saved.project]
  const project = asked.pick?.project ?? (there ? saved.project : fresh.project)
  // A lane is of the project on screen: it says nothing to a draft for another one.
  const lane = (project === fresh.project && asked.lane) || {}
  const { epic_id: wanted = there || asked.pick ? saved.epic : fresh.epic, assignee_id = asked.pick?.assignee ?? saved.assignee } = lane
  const epic = wanted && r.epics[wanted]?.project_id === project ? wanted : null
  const who = assignablePeople(r, project)
  const assignable = !!assignee_id && !!r.members[assignee_id] && (!who || who.some((m) => m.id === assignee_id))
  const { complexity, labels } = saved
  return { project, epic, status: asked.status ?? saved.status, assignee: assignable ? assignee_id : null, complexity, labels, dueChoice: keptDue(saved, asked.day), repeatChoice: keptRepeat(saved) }
}
