import { Icon } from '../ui/icons'
import { PopoverButton } from '../ui/popover'
import { Switch } from '../ui/Switch'
import { ALL_PAGE, dailyGroupings, MY_PAGE, pageLayouts, type Layout } from '../ui/state'
import { ALL_GROUPINGS, GROUPINGS, GROUPING_LABEL, type Grouping } from './board/lanes'
import { DAILY_GROUPING_LABEL } from './daily/grouping'
import { openFilterMenu, type FilterTarget } from './saved/filterMenu'
import type { PageDisplay } from './saved/usePage'

const LAYOUTS: { id: Layout; icon: string; label: string }[] = [
  { id: 'list', icon: 'list', label: 'List' },
  { id: 'board', icon: 'kanban', label: 'Board' },
  { id: 'daily', icon: 'calendar-check', label: 'Daily' },
]

/** The Display button: layout, grouping, and the Done, Canceled and sub-issues settings, the things that exist. */
export function DisplayButton({ display }: { display: PageDisplay }) {
  return (
    <PopoverButton icon="sliders-horizontal" label="Display" title="Display">
      {() => <DisplayPanel display={display} />}
    </PopoverButton>
  )
}

/** How the lanes of a page can be split. All projects always lists its projects apart; only its board has a choice. */
function groupingsOf(page: string, layout: Layout): readonly Grouping[] {
  if (layout === 'daily' || page === MY_PAGE) return []
  if (page === ALL_PAGE) return layout === 'board' ? ALL_GROUPINGS : []
  return GROUPINGS
}

type Option<T extends string> = { id: T; label: string }

function Options<T extends string>({ label, options, on, onPick }: { label: string; options: Option<T>[]; on: T; onPick: (id: T) => void }) {
  if (!options.length) return null
  return (
    <div className="disp-row">
      <span>{label}</span>
      <div className="disp-opts" role="radiogroup" aria-label={label}>
        {options.map((o) => (
          <button key={o.id} role="radio" aria-checked={on === o.id} className={on === o.id ? 'on' : ''} onClick={() => onPick(o.id)}>
            {o.label}
          </button>
        ))}
      </div>
    </div>
  )
}

function DisplayPanel({ display: { scope, settings, change } }: { display: PageDisplay }) {
  const { layout, group, daily_group, done, canceled, sub_issues } = settings
  const daily = layout === 'daily'
  return (
    <div className="disp">
      <div className="disp-layout" role="radiogroup" aria-label="Layout">
        {LAYOUTS.filter((l) => pageLayouts(scope).includes(l.id)).map((l) => (
          <button key={l.id} role="radio" aria-checked={layout === l.id} className={layout === l.id ? 'on' : ''} onClick={() => change({ layout: l.id })}>
            <Icon name={l.icon} />
            {l.label}
          </button>
        ))}
      </div>
      <Options label="Group" options={groupingsOf(scope, layout).map((id) => ({ id, label: GROUPING_LABEL[id] }))} on={group} onPick={(to) => change({ group: to })} />
      {daily && <Options label="Group" options={dailyGroupings(scope).map((id) => ({ id, label: DAILY_GROUPING_LABEL[id] }))} on={daily_group} onPick={(to) => change({ daily_group: to })} />}
      <div className="disp-sep" />
      <Switch label="Show done issues" on={done} onChange={() => change({ done: !done })} />
      {/* Daily never lists canceled issues. */}
      {!daily && <Switch label="Show canceled issues" on={canceled} onChange={() => change({ canceled: !canceled })} />}
      {/* My issues lists every issue of mine, so this has nothing to do there. */}
      {scope !== MY_PAGE && <Switch label="Show sub-issues" on={sub_issues} onChange={() => change({ sub_issues: !sub_issues })} />}
    </div>
  )
}

/** The Filter button opens the fields to filter by. `count` is how many filters show as chips. */
export function FilterButton({ target, count }: { target: FilterTarget; count: number }) {
  return (
    <button className={'btn ghost view-btn' + (count ? ' has' : '')} aria-haspopup="dialog" aria-label="Filter" onClick={(e) => openFilterMenu(e.currentTarget, target)}>
      <Icon name="funnel" size="sm" />
      <span className="lbl">Filter</span>
      {count > 0 && <span className="view-badge">{count}</span>}
    </button>
  )
}
