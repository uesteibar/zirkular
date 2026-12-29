import { createLabelAndAdd, setComplexity, toggleLabel, updateIssue } from '../replica/actions'
import { activeMembers, COMPLEXITIES, COMPLEXITY_LABEL, COMPLEXITY_MEANING, projectEpics, sortedProjects, STATUS_FLOW, STATUS_LABEL } from '../replica/select'
import { lockOwner, lockReason, mayMoveTo } from '../replica/ownership'
import { projectsPersonalFirst } from '../replica/personal'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import { useUi } from '../ui/state'
import type { Complexity, Replica } from '../replica/types'
import { Icon, StatusIcon } from '../ui/icons'
import { ProjectIcon } from '../ui/ProjectIcon'
import { Av } from '../ui/people'
import { openMenu, type MenuConfig, type MenuItem } from '../ui/menu'
import { assignablePeople } from '../replica/agentAccess'
import { parentMenuConfig } from '../views/issue/parentMenu'
import { createEpicFor } from './epics'
import { pickProject } from './move'

export type IssueMenuKind = 'status' | 'assignee' | 'epic' | 'labels' | 'parent' | 'complexity' | 'project'

export const NONE = ''

export const statusItems = (): MenuItem[] =>
  STATUS_FLOW.map((s, k) => ({ id: s, label: STATUS_LABEL[s], lead: <StatusIcon status={s} />, hint: String(k + 1) }))

/** The statuses of an existing issue: all but Backlog are disabled while an agent owns it. */
export function issueStatusItems(r: Replica, key: string): MenuItem[] {
  const issue = r.issues[key]
  const me = useSession.getState().member?.id ?? ''
  const owner = issue && lockOwner(r, issue, me)
  return statusItems().map((item) =>
    issue && !mayMoveTo(r, issue, me, item.id as typeof issue.status)
      ? { ...item, disabled: true, reason: lockReason(owner ? owner.name : '') }
      : item,
  )
}

/** Who can be assigned: only the people who can use the project, which in an open shared one is everyone. */
export function peopleItems(r: Replica, projectId?: string): MenuItem[] {
  const only = projectId ? assignablePeople(r, projectId) : null
  const person = (kind: 'human' | 'agent', group: string) =>
    (only ? only.filter((m) => m.kind === kind) : activeMembers(r, kind)).map((m) => ({ id: m.id, label: m.name, lead: <Av member={m} size="s16" />, group }))
  return [
    { id: NONE, label: 'No assignee', lead: <Av size="s16" /> },
    ...person('human', 'Humans'),
    ...person('agent', 'Agents'),
  ]
}

const CONNECT_ROW = 'connect-agent'

/** The list of a menu that sets an assignee: the people, and at the end the way to a new agent. */
export const assigneeItems = (r: Replica, projectId?: string): MenuItem[] => [
  ...peopleItems(r, projectId),
  { id: CONNECT_ROW, label: 'Connect an agent…', lead: <Icon name="plug" size="sm" />, divided: true },
]

/** What picking a row of such a menu does: `assign` gets the member, or null for nobody. */
export function pickAssignee(row: string, assign: (id: string | null) => void) {
  if (row === CONNECT_ROW) useUi.getState().setConnect(true)
  else assign(row || null)
}

const PEOPLE_GROUP = 'People'
const PROJECTS_GROUP = 'Projects'
const ISSUES_GROUP = 'Issues'
export const ISSUE_ID_PREFIX = 'issue:'
/** Issues in a mention menu: as many as fit without drowning the people and projects. */
export const MENTION_MAX_ITEMS = 12

/** `@` lists people and agents, then projects (the ones this replica can see), then issues, found by key or by title. */
export const mentionItems = (r: Replica): MenuItem[] => {
  const people = [...activeMembers(r, 'human'), ...activeMembers(r, 'agent')]
  return [
    ...people.map((m) => ({
      id: m.id,
      // Two people with the same short name show their full names, so the list can tell them apart.
      label: people.filter((p) => p.short === m.short).length > 1 ? m.name : m.short,
      lead: <Av member={m} size="s16" />,
      hint: m.kind === 'agent' ? 'Agent' : '',
      group: PEOPLE_GROUP,
    })),
    ...sortedProjects(r).map((p) => ({
      id: p.id,
      label: p.name,
      lead: <ProjectIcon id={p.id} size="sm" />,
      hint: p.key,
      search: p.key,
      group: PROJECTS_GROUP,
    })),
    ...Object.values(r.issues)
      .sort((a, b) => b.updated_at - a.updated_at)
      .map((i) => ({ id: ISSUE_ID_PREFIX + i.key, label: `${i.key} ${i.title}`, lead: <StatusIcon status={i.status} />, group: ISSUES_GROUP })),
  ]
}

export const epicItems = (r: Replica, projectId: string): MenuItem[] => [
  { id: NONE, label: 'No epic', lead: <Icon name="x" size="sm" /> },
  ...projectEpics(r, projectId).map((e) => ({ id: e.id, label: e.name, lead: <Icon name="layers" size="sm" /> })),
]

export const complexityItems = (): MenuItem[] => [
  { id: NONE, label: 'No complexity', lead: <Icon name="x" size="sm" /> },
  ...COMPLEXITIES.map((c) => ({ id: c, label: COMPLEXITY_LABEL[c], lead: <Icon name="gauge" size="sm" />, note: COMPLEXITY_MEANING[c] })),
]

/** The projects the viewer sees, their own first, to move an issue to. */
const projectItems = (r: Replica): MenuItem[] =>
  projectsPersonalFirst(r, useSession.getState().member?.id ?? '').map((p) => ({ id: p.id, label: p.name, lead: <ProjectIcon id={p.id} size="sm" />, hint: p.key, search: p.key }))

export const labelItems = (r: Replica): MenuItem[] => r.labels.map((l) => ({ id: l, label: l, lead: <span className="dot" /> }))

/** A property menu hangs from the control that opened it, on a card as in a row or the rail. */
export function openIssueMenu(kind: IssueMenuKind, key: string, control: Element, extra?: Partial<MenuConfig>) {
  const cfg = issueMenuConfig(kind, key)
  if (cfg) openMenu(control, { ...cfg, ...extra })
}

/** The picker of one property of one issue: what the rail, the rows and the context menu all open. */
export function issueMenuConfig(kind: IssueMenuKind, key: string): MenuConfig | null {
  const live = () => useReplica.getState().view
  const issue = live().issues[key]
  if (!issue) return null
  const sig = `${kind}:${key}`
  const common = { sig, kind: 'pick' as const }
  switch (kind) {
    case 'status':
      return {
        ...common,
        title: 'Status',
        items: issueStatusItems(live(), key),
        itemsNow: () => issueStatusItems(live(), key),
        selected: () => [live().issues[key]?.status ?? ''],
        placeholder: 'Change status…',
        shortcut: 'S',
        onPick: (v) => void updateIssue(key, { status: v as typeof issue.status }),
      }
    case 'assignee':
      return {
        ...common,
        title: 'Assignee',
        items: assigneeItems(live(), issue.project_id),
        itemsNow: () => assigneeItems(live(), issue.project_id),
        selected: () => [live().issues[key]?.assignee_id ?? NONE],
        placeholder: 'Assign to…',
        shortcut: 'A',
        onPick: (v) => pickAssignee(v, (assignee_id) => void updateIssue(key, { assignee_id })),
      }
    case 'epic':
      return {
        ...common,
        title: 'Epic',
        items: epicItems(live(), issue.project_id),
        selected: () => [live().issues[key]?.epic_id ?? NONE],
        placeholder: 'Move to epic…',
        shortcut: 'E',
        onPick: (v) => void updateIssue(key, { epic_id: v || null }),
        onCreate: (name) => void createEpicFor(issue.project_id, name, '', key),
        createLabel: (name) => `Create epic “${name}”`,
        startOnSelected: true,
      }
    case 'labels':
      return {
        ...common,
        title: 'Labels',
        multi: true,
        items: labelItems(live()),
        itemsNow: () => labelItems(live()),
        selected: () => live().issues[key]?.labels ?? [],
        placeholder: 'Add labels…',
        shortcut: 'L',
        onPick: (v) => void toggleLabel(key, v),
        onCreate: (name) => void createLabelAndAdd(key, name),
      }
    case 'complexity':
      return {
        ...common,
        title: 'Complexity',
        items: complexityItems(),
        selected: () => [live().issues[key]?.complexity ?? NONE],
        placeholder: 'Set complexity…',
        onPick: (v) => void setComplexity(key, (v || null) as Complexity | null),
      }
    case 'parent':
      return parentMenuConfig(key)
    case 'project':
      return {
        ...common,
        title: `Move ${key} to…`,
        items: projectItems(live()),
        itemsNow: () => projectItems(live()),
        selected: () => [live().issues[key]?.project_id ?? ''],
        placeholder: `Move ${key} to…`,
        onPick: (v) => pickProject(key, v),
      }
  }
}
