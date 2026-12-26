import { updateRecurrence } from '../../replica/recurrenceActions'
import { useReplica } from '../../replica/store'
import type { Complexity } from '../../replica/types'
import { assigneeItems, complexityItems, epicItems, labelItems, NONE, pickAssignee } from '../../shell/issueMenus'
import { Icon } from '../../ui/icons'
import { openMenu, type MenuConfig } from '../../ui/menu'
import { TIME_ZONES } from '../../ui/repeat'

export type RecurrencePropKind = 'assignee' | 'epic' | 'labels' | 'complexity' | 'tz'

/** A zone list is long: the filter does the work. */
const MAX_ZONES = 60

const toggled = (labels: string[], label: string) => (labels.includes(label) ? labels.filter((l) => l !== label) : [...labels, label])

/** The picker of one property of a recurring issue. Each choice changes the recurrence, so every later copy. */
export function openRecurrenceProp(kind: RecurrencePropKind, id: string, control: Element) {
  const cfg = recurrencePropConfig(kind, id)
  if (cfg) openMenu(control, cfg)
}

export function recurrencePropConfig(kind: RecurrencePropKind, id: string): MenuConfig | null {
  const live = () => useReplica.getState().view
  const rec = live().recurrences[id]
  if (!rec) return null
  const now = () => live().recurrences[id] ?? rec
  const common = { sig: `rec-${kind}:${id}`, kind: 'pick' as const }
  switch (kind) {
    case 'assignee':
      return {
        ...common,
        title: 'Assignee',
        items: assigneeItems(live(), rec.project_id),
        selected: () => [now().template.assignee_id ?? NONE],
        placeholder: 'Assign each copy to…',
        onPick: (v) => pickAssignee(v, (assignee_id) => void updateRecurrence(id, { assignee_id })),
      }
    case 'epic':
      return {
        ...common,
        title: 'Epic',
        items: epicItems(live(), rec.project_id),
        selected: () => [now().template.epic_id ?? NONE],
        placeholder: 'Put each copy in epic…',
        onPick: (v) => void updateRecurrence(id, { epic_id: v || null }),
        startOnSelected: true,
      }
    case 'labels':
      return {
        ...common,
        title: 'Labels',
        multi: true,
        items: labelItems(live()),
        itemsNow: () => labelItems(live()),
        selected: () => now().template.labels,
        placeholder: 'Add labels…',
        onPick: (v) => void updateRecurrence(id, { labels: toggled(now().template.labels, v) }),
        onCreate: (name) => void updateRecurrence(id, { labels: toggled(now().template.labels, name) }),
      }
    case 'complexity':
      return {
        ...common,
        title: 'Complexity',
        items: complexityItems(),
        selected: () => [now().template.complexity ?? NONE],
        placeholder: 'Set complexity…',
        onPick: (v) => void updateRecurrence(id, { complexity: (v || null) as Complexity | null }),
      }
    case 'tz':
      return {
        ...common,
        title: 'Time zone',
        // The current zone leads, so it shows before anything is typed.
        items: [rec.tz, ...TIME_ZONES.filter((z) => z !== rec.tz)].map((z) => ({ id: z, label: z.replace(/_/g, ' '), search: z, lead: <Icon name="globe" size="sm" /> })),
        selected: () => [now().tz],
        placeholder: 'Search time zones…',
        maxItems: MAX_ZONES,
        startOnSelected: true,
        onPick: (v) => void updateRecurrence(id, { tz: v }),
      }
  }
}
