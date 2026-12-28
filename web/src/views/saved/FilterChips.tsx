import { useReplica } from '../../replica/store'
import type { ViewFilter } from '../../replica/types'
import { Icon } from '../../ui/icons'
import { withoutField, withOp } from '../filters'
import { openFilterMenu, openValuesMenu, type FilterTarget } from './filterMenu'
import { keepFocus } from './focus'
import { FIELD, opText, valueText } from './values'

const ADD_CLASS = 'fadd'

/** One filter: its field, "is" or "is not", its values, and the way to take it out. */
function Chip({ filter, target }: { filter: ViewFilter; target: FilterTarget }) {
  const { field, op } = filter
  const { label, icon } = FIELD[field]
  const values = useReplica((s) => valueText(s.view, filter, target.projectId))
  const opposite = op === 'is' ? 'is_not' : 'is'
  const said = opText(filter)
  return (
    <span className="vchip" role="group" aria-label={`${label} ${said} ${values}`}>
      <span className="vk">
        <Icon name={icon} size="sm" />
        {label}
      </span>
      <button type="button" className="vo" aria-label={`${label} ${said}: change to ${opText({ ...filter, op: opposite })}`} onClick={() => target.set(withOp(target.get(), field, opposite))}>
        {said}
      </button>
      <button type="button" className="vv" aria-haspopup="dialog" aria-label={`${label}: ${values}`} onClick={(e) => openValuesMenu(e.currentTarget, target, field)}>
        {values}
      </button>
      <button
        type="button"
        className="vx"
        aria-label={`Remove filter ${label}`}
        onClick={(e) => {
          keepFocus(e.currentTarget.closest('.vchips')?.querySelector<HTMLElement>(`.${ADD_CLASS}`))
          target.set(withoutField(target.get(), field))
        }}
      >
        <Icon name="x" size="sm" />
      </button>
    </span>
  )
}

/** The filters in force as chips, and the way to add one. `labeled` spells the button out, where there may be no chip beside it. */
export function FilterChips({ filters, target, labeled }: { filters: ViewFilter[]; target: FilterTarget; labeled?: boolean }) {
  return (
    <div className="vchips" role="group" aria-label="Filters">
      {filters.map((f) => (
        <Chip key={f.field} filter={f} target={target} />
      ))}
      <button type="button" className={`${ADD_CLASS} ${labeled ? 'btn ghost' : 'icon-btn ghost'}`} aria-label="Add filter" aria-haspopup="dialog" data-tip={labeled ? undefined : 'Add filter'} onClick={(e) => openFilterMenu(e.currentTarget, target)}>
        <Icon name="plus" size="sm" />
        {labeled && 'Filter'}
      </button>
    </div>
  )
}
