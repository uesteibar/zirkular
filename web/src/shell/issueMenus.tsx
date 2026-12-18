import { createLabelAndAdd, toggleLabel, updateIssue } from '../replica/actions'
import { activeMembers, projectEpics, STATUS_FLOW, STATUS_LABEL } from '../replica/select'
import { lockOwner, lockReason, mayMoveTo } from '../replica/ownership'
import { useReplica } from '../replica/store'
import { useSession } from '../session'
import type { Replica } from '../replica/types'
import { Icon, StatusIcon } from '../ui/icons'
import { Av } from '../ui/people'
import { openMenu, type MenuItem } from '../ui/menu'
import { createEpicFor } from './epics'

export type IssueMenuKind = 'status' | 'assignee' | 'epic' | 'labels'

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

export function peopleItems(r: Replica): MenuItem[] {
  const person = (kind: 'human' | 'agent', group: string) =>
    activeMembers(r, kind).map((m) => ({ id: m.id, label: m.name, lead: <Av member={m} size="s16" />, group }))
  return [
    { id: NONE, label: 'No assignee', lead: <Av size="s16" /> },
    ...person('human', 'Humans'),
    ...person('agent', 'Agents'),
  ]
}

export const mentionItems = (r: Replica): MenuItem[] =>
  [...activeMembers(r, 'human'), ...activeMembers(r, 'agent')].map((m) => ({
    id: m.id,
    label: m.short,
    lead: <Av member={m} size="s16" />,
    hint: m.kind === 'agent' ? 'Agent' : '',
  }))

export const epicItems = (r: Replica, projectId: string): MenuItem[] => [
  { id: NONE, label: 'No epic', lead: <Icon name="x" size="sm" /> },
  ...projectEpics(r, projectId).map((e) => ({ id: e.id, label: e.name, lead: <Icon name="layers" size="sm" /> })),
]

export const labelItems = (r: Replica): MenuItem[] => r.labels.map((l) => ({ id: l, label: l, lead: <span className="dot" /> }))

/** The simple property menus. The full custom dropdowns replace these in the board increment. */
/** A menu opened from a board card hangs from the card's bottom edge, so the card being edited stays readable. */
const BOARD_CARD = '.kcard'

export function openIssueMenu(kind: IssueMenuKind, key: string, button: Element) {
  const anchor = button.closest(BOARD_CARD) ?? button
  const live = () => useReplica.getState().view
  const issue = live().issues[key]
  if (!issue) return
  const sig = `${kind}:${key}`
  const common = { sig, kind: 'pick' as const }
  switch (kind) {
    case 'status':
      return openMenu(anchor, {
        ...common,
        title: 'Status',
        items: issueStatusItems(live(), key),
        itemsNow: () => issueStatusItems(live(), key),
        selected: () => [live().issues[key]?.status ?? ''],
        placeholder: 'Change status…',
        shortcut: 'S',
        onPick: (v) => void updateIssue(key, { status: v as typeof issue.status }),
      })
    case 'assignee':
      return openMenu(anchor, {
        ...common,
        title: 'Assignee',
        items: peopleItems(live()),
        selected: () => [live().issues[key]?.assignee_id ?? NONE],
        placeholder: 'Assign to…',
        shortcut: 'A',
        onPick: (v) => void updateIssue(key, { assignee_id: v || null }),
      })
    case 'epic':
      return openMenu(anchor, {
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
      })
    case 'labels':
      return openMenu(anchor, {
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
      })
  }
}
