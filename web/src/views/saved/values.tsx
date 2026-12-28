import type { ReactNode } from 'react'
import { activeMembers, archivedEpics, COMPLEXITIES, COMPLEXITY_LABEL, projectEpics, STATUS_FLOW, STATUS_LABEL } from '../../replica/select'
import type { Complexity, FilterField, Replica, Status, ViewFilter } from '../../replica/types'
import { Icon, StatusIcon } from '../../ui/icons'
import { Av } from '../../ui/people'
import { DUE, ME, NONE, sameLabel } from '../filters'

export const FIELD: Record<FilterField, { label: string; icon: string; many: string }> = {
  status: { label: 'Status', icon: 'circle-dot', many: 'statuses' },
  assignee: { label: 'Assignee', icon: 'user-round', many: 'people' },
  epic: { label: 'Epic', icon: 'layers', many: 'epics' },
  label: { label: 'Label', icon: 'tag', many: 'labels' },
  due: { label: 'Due date', icon: 'calendar', many: 'dates' },
  complexity: { label: 'Complexity', icon: 'gauge', many: 'values' },
}

/** A chip names this many values; it counts more. */
const NAMED = 2

const NONE_LABEL: Partial<Record<FilterField, string>> = { assignee: 'No assignee', epic: 'No epic', label: 'No label', due: 'No due date', complexity: 'No complexity' }
const DUE_LABEL: Record<string, string> = { [DUE.overdue]: 'Overdue', [DUE.today]: 'Today', [DUE.week]: 'Next 7 days' }
const DELETED_EPIC = 'Deleted epic'
const LEFT = 'Someone who left'

const activeMember = (r: Replica, id: string) => (r.members[id]?.revoked_at ? undefined : r.members[id])
const epicOf = (r: Replica, id: string, projectId?: string) => (r.epics[id]?.project_id === projectId ? r.epics[id] : undefined)

/** What a value is called, also when what it names is gone. */
export function valueName(r: Replica, field: FilterField, value: string, projectId?: string): string {
  if (value === NONE) return NONE_LABEL[field] ?? value
  const name: Record<FilterField, () => string | undefined> = {
    status: () => STATUS_LABEL[value as Status],
    assignee: () => (value === ME ? 'Me' : (activeMember(r, value)?.name ?? LEFT)),
    epic: () => epicOf(r, value, projectId)?.name ?? DELETED_EPIC,
    label: () => value,
    due: () => DUE_LABEL[value],
    complexity: () => COMPLEXITY_LABEL[value as Complexity],
  }
  return name[field]() ?? value
}

export function valueText(r: Replica, { field, values }: ViewFilter, projectId?: string): string {
  if (values.length > NAMED) return `${values.length} ${FIELD[field].many}`
  return values.map((v) => valueName(r, field, v, projectId)).join(', ')
}

export function opText({ op, values }: Pick<ViewFilter, 'op' | 'values'>): string {
  if (values.length > 1) return op === 'is' ? 'is any of' : 'is none of'
  return op === 'is' ? 'is' : 'is not'
}

/** A value as the menu lists it. */
export type Value = { value: string; label: string; lead: ReactNode; note?: string }

const icon = (name: string) => <Icon name={name} size="sm" />
const dot = <span className="dot" />

/** What a project, or with no `projectId` the whole workspace, offers for a field. */
const OFFERED: Record<FilterField, (r: Replica, projectId?: string) => Omit<Value, 'label'>[]> = {
  status: () => STATUS_FLOW.map((s) => ({ value: s, lead: <StatusIcon status={s} /> })),
  assignee: (r) => [
    { value: ME, lead: icon('user-round'), note: 'whoever is looking' },
    { value: NONE, lead: <Av size="s16" /> },
    ...[...activeMembers(r, 'human'), ...activeMembers(r, 'agent')].map((m) => ({ value: m.id, lead: <Av member={m} size="s16" /> })),
  ],
  epic: (r, projectId = '') => [{ value: NONE, lead: icon('x') }, ...[...projectEpics(r, projectId), ...archivedEpics(r, projectId)].map((e) => ({ value: e.id, lead: icon('layers') }))],
  label: (r) => [{ value: NONE, lead: icon('x') }, ...r.labels.map((l) => ({ value: l, lead: dot }))],
  due: () => [...Object.values(DUE), NONE].map((value) => ({ value, lead: icon('calendar') })),
  complexity: () => [...COMPLEXITIES, NONE].map((value) => ({ value, lead: icon(value === NONE ? 'x' : 'gauge') })),
}

const goneLead: Partial<Record<FilterField, ReactNode>> = { assignee: <Av size="s16" />, epic: icon('layers'), label: dot }

/** The values of a field, in the menu's order; what `chosen` names and is gone comes last. */
export function fieldValues(r: Replica, field: FilterField, chosen: string[], projectId?: string): Value[] {
  // A label is ticked in whatever case the filter holds it.
  const same = (value: string) => (field === 'label' ? chosen.find((c) => sameLabel(c, value)) : undefined) ?? value
  const offered = OFFERED[field](r, projectId).map((v) => ({ ...v, value: same(v.value), label: valueName(r, field, v.value, projectId) }))
  const gone = chosen.filter((c) => !offered.some((o) => o.value === c)).map((value) => ({ value, label: valueName(r, field, value, projectId), lead: goneLead[field] }))
  const archived = (id: string) => field === 'epic' && epicOf(r, id, projectId)?.archived
  return [...offered, ...gone].map((v) => (archived(v.value) ? { ...v, label: `${v.label} (archived)` } : v))
}
