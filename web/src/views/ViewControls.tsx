import { useShallow } from 'zustand/react/shallow'
import { activeMembers, projectEpics } from '../replica/select'
import { useReplica } from '../replica/store'
import { Icon } from '../ui/icons'
import { Av } from '../ui/people'
import { openMenu, type MenuItem } from '../ui/menu'
import { PopoverButton } from '../ui/popover'
import { dailyGroupings, pageLayouts, useDailyGroup, useLayout, useUi, type Layout } from '../ui/state'
import { ALL_GROUPINGS, ALL_SCOPE, GROUPINGS, GROUPING_LABEL, type Grouping } from './board/lanes'
import { doneKey, canceledKey } from './board/lanes'
import { DAILY_GROUPING_LABEL } from './daily/grouping'
import { FILTER_KINDS, hasFilters, NO_FILTERS, NONE, useFilters, type FilterKind } from './filters'

const LAYOUTS: { id: Layout; icon: string; label: string }[] = [
  { id: 'list', icon: 'list', label: 'List' },
  { id: 'board', icon: 'kanban', label: 'Board' },
  { id: 'daily', icon: 'calendar-check', label: 'Daily' },
]

const FILTER_MENU_SIG = 'filter'
const KIND_SEPARATOR = ':'
const KIND_GROUP: Record<FilterKind, string> = { epic: 'Epic', assignee: 'Assignee', label: 'Label' }

type DisplayProps = {
  /** Where the Done, Canceled and lane state live: a project (with its epic), `all` or `my`. */
  scope: string
  /** Whose layout it sets: a project's id (its epic tabs share it), `all` or `my`. */
  page: string
  onEpic: boolean
  /** My issues lists every issue of mine, so the sub-issue switch has nothing to do there. */
  noSubIssues?: boolean
}

/** The Display button: layout, board rows or Daily grouping, and the Done and Canceled settings, the things that exist. */
export function DisplayButton(props: DisplayProps) {
  return (
    <PopoverButton icon="sliders-horizontal" label="Display" title="Display">
      {() => <DisplayPanel {...props} />}
    </PopoverButton>
  )
}

function DisplayPanel({ scope, page, onEpic, noSubIssues }: DisplayProps) {
  const layout = useLayout(page)
  const setLayout = useUi((s) => s.setLayout)
  const dailyGroup = useDailyGroup(page)
  const offered = LAYOUTS.filter((l) => pageLayouts(page).includes(l.id))
  const onAll = scope === ALL_SCOPE
  const groupBy = useUi((s) => (onAll ? s.groupByAll : s.groupBy))
  const setGroupBy = useUi((s) => (onAll ? s.setGroupByAll : s.setGroupBy))
  const done = useUi((s) => !!s.doneOpen[doneKey(scope)])
  const canceled = useUi((s) => !!s.canceledOpen[canceledKey(scope)])
  const subs = useUi((s) => s.showSubIssues)
  const groupings: readonly Grouping[] = onAll ? ALL_GROUPINGS : GROUPINGS.filter((g) => !(g === 'epic' && onEpic))
  const active: Grouping = groupings.includes(groupBy) ? groupBy : groupings[0]!
  return (
    <div className="disp">
      <div className="disp-layout" role="radiogroup" aria-label="Layout">
        {offered.map((l) => (
          <button key={l.id} role="radio" aria-checked={layout === l.id} className={layout === l.id ? 'on' : ''} onClick={() => setLayout(page, l.id)}>
            <Icon name={l.icon} />
            {l.label}
          </button>
        ))}
      </div>
      {layout === 'board' && (
        <div className="disp-row">
          <span>Rows</span>
          <div className="disp-opts" role="radiogroup" aria-label="Rows">
            {groupings.map((g) => (
              <button key={g} role="radio" aria-checked={active === g} className={active === g ? 'on' : ''} onClick={() => setGroupBy(g)}>
                {GROUPING_LABEL[g]}
              </button>
            ))}
          </div>
        </div>
      )}
      {layout === 'daily' && (
        <div className="disp-row">
          <span>Grouping</span>
          <div className="disp-opts" role="radiogroup" aria-label="Grouping">
            {dailyGroupings(page).map((g) => (
              <button
                key={g}
                role="radio"
                aria-checked={dailyGroup === g}
                className={dailyGroup === g ? 'on' : ''}
                onClick={() => useUi.getState().setDailyGroup(page, g)}
              >
                {DAILY_GROUPING_LABEL[g]}
              </button>
            ))}
          </div>
        </div>
      )}
      <div className="disp-sep" />
      <Switch label="Show done issues" on={done} onChange={() => useUi.getState().toggleDone(doneKey(scope))} />
      {/* Daily never lists canceled issues. */}
      {layout !== 'daily' && (
        <Switch label="Show canceled issues" on={canceled} onChange={() => useUi.getState().toggleCanceled(canceledKey(scope))} />
      )}
      {!noSubIssues && <Switch label="Show sub-issues" on={subs} onChange={() => useUi.getState().toggleSubIssues()} />}
    </div>
  )
}

function Switch({ label, on, onChange }: { label: string; on: boolean; onChange: () => void }) {
  return (
    <button className="disp-row disp-switch" role="switch" aria-checked={on} onClick={onChange}>
      <span>{label}</span>
      <span className={'sw' + (on ? ' on' : '')} aria-hidden="true" />
    </button>
  )
}

/** The Filter button opens one multi-select list: epics, assignees and labels, searchable. */
/** `scope` is a project's id, or `all`; with `noEpics` the epic filter is not offered. */
export function FilterButton({ scope, noEpics }: { scope: string; noEpics: boolean }) {
  const count = useFilters((s) => FILTER_KINDS.reduce((n, k) => n + (s.byProject[scope] ?? NO_FILTERS)[k].length, 0))
  return (
    <button
      className={'btn ghost view-btn' + (count ? ' has' : '')}
      aria-haspopup="dialog"
      aria-label="Filter"
      onClick={(e) => {
        ;(document.activeElement as HTMLElement | null)?.blur?.()
        openFilterMenu(e.currentTarget, scope, noEpics)
      }}
    >
      <Icon name="funnel" size="sm" />
      <span className="lbl">Filter</span>
      {count > 0 && <span className="view-badge">{count}</span>}
    </button>
  )
}

const valueId = (kind: FilterKind, value: string) => kind + KIND_SEPARATOR + value

function filterItems(scope: string, noEpics: boolean): MenuItem[] {
  const r = useReplica.getState().view
  const group = (kind: FilterKind) => KIND_GROUP[kind]
  const epics: MenuItem[] = noEpics
    ? []
    : [
        { id: valueId('epic', NONE), label: 'No epic', lead: <Icon name="x" size="sm" />, group: group('epic') },
        ...projectEpics(r, scope).map((e) => ({ id: valueId('epic', e.id), label: e.name, lead: <Icon name="layers" size="sm" />, group: group('epic') })),
      ]
  const people: MenuItem[] = [
    { id: valueId('assignee', NONE), label: 'No assignee', lead: <Av size="s16" />, group: group('assignee') },
    ...[...activeMembers(r, 'human'), ...activeMembers(r, 'agent')].map((m) => ({
      id: valueId('assignee', m.id),
      label: m.name,
      lead: <Av member={m} size="s16" />,
      group: group('assignee'),
    })),
  ]
  const labels: MenuItem[] = r.labels.map((l) => ({ id: valueId('label', l), label: l, lead: <span className="dot" />, group: group('label') }))
  return [...epics, ...people, ...labels]
}

function openFilterMenu(anchor: Element, scope: string, noEpics: boolean) {
  openMenu(anchor, {
    sig: FILTER_MENU_SIG,
    kind: 'pick',
    title: 'Filter',
    placeholder: 'Filter…',
    multi: true,
    items: filterItems(scope, noEpics),
    selected: () => {
      const f = useFilters.getState().byProject[scope] ?? NO_FILTERS
      return FILTER_KINDS.flatMap((k) => f[k].map((v) => valueId(k, v)))
    },
    onPick: (id) => {
      const at = id.indexOf(KIND_SEPARATOR)
      useFilters.getState().toggle(scope, id.slice(0, at) as FilterKind, id.slice(at + 1))
    },
  })
}

/** Removable chips for the active filters, under the header. */
export function FilterChips({ scope, noEpics }: { scope: string; noEpics: boolean }) {
  const f = useFilters((s) => s.byProject[scope] ?? NO_FILTERS)
  const names = useReplica(
    useShallow((s) => {
      const out: Record<string, string> = { [valueId('assignee', NONE)]: 'No assignee', [valueId('epic', NONE)]: 'No epic' }
      for (const m of Object.values(s.view.members)) out[valueId('assignee', m.id)] = m.name
      for (const e of Object.values(s.view.epics)) out[valueId('epic', e.id)] = e.name
      return out
    }),
  )
  const shown = FILTER_KINDS.filter((k) => !(k === 'epic' && noEpics))
  if (!hasFilters(f)) return null
  return (
    <div className="fchips" role="group" aria-label="Active filters">
      {shown.flatMap((k) =>
        f[k].map((v) => {
          const name = k === 'label' ? v : (names[valueId(k, v)] ?? v)
          return (
            <button key={valueId(k, v)} className="chip fchip" aria-label={`Remove filter ${KIND_GROUP[k]}: ${name}`} onClick={() => useFilters.getState().toggle(scope, k, v)}>
              <span className="fchip-k">{KIND_GROUP[k]}</span>
              <span>{name}</span>
              <Icon name="x" />
            </button>
          )
        }),
      )}
      <button className="fchip-clear" onClick={() => useFilters.getState().clear(scope)}>
        Clear
      </button>
    </div>
  )
}
